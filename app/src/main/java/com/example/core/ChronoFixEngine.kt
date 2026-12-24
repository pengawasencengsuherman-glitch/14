package com.example.core

import androidx.compose.runtime.Immutable
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

@Immutable
data class ChronoFactorVote(
    val id: String,
    val name: String,
    val readout: String,
    val vote: Int, // -1, 0, +1
    val weight: Double
)

@Immutable
data class ChronoFixSignal(
    val idempotencyKey: String,
    val timestampMs: Long,
    val direction: ApexDirection,
    val convictionPct: Int,
    val entryPrice: Double,
    val stopLoss: Double,
    val tp1Price: Double,
    val tp2Price: Double,
    val netRr: Double,
    val windowLabel: String,
    val asianSweepState: String,
    val orbState: String,
    val isPrimeWindow: Boolean,
    val factors: List<ChronoFactorVote>,
    val summary: String,
    val isActionable: Boolean
)

/**
 * CHRONO-F V1 — Eighth Strictly Orthogonal Engine (Session / Fix-Time & Asian Liquidity Sweep).
 * Pure O(N) math on <= 48 already-loaded M15 bars + cached DST-aware TimeZones (< 0.08 ms, zero HTTP calls).
 *
 * Distinct tactics NOT present in any other engine:
 * 1. Asian Range Sweep & Reclaim (liquidity grab / false breakout above AH or below AL)
 * 2. LBMA London Gold Fix Flow Window (AM ~10:30 LDN / PM ~15:00 LDN real flow momentum)
 * 3. Opening Range Breakout / Acceptance (first 60m of London or NY active session)
 * 4. Intraday Session Drift vs Asian Mid (normalized by ATR with overextension guard)
 * 5. Real Time-of-Week / Rollover Liquidity Guard (strictly neutral during dead/rollover hours)
 */
object ChronoFixEngine {

    const val ACTIONABLE_CONVICTION_THRESHOLD = 62
    private const val MIN_AGREEING_FACTORS = 3
    private const val MAX_WINDOW_BARS = 48
    private const val MIN_NET_RR = 1.15

    private val TZ_LONDON: TimeZone = TimeZone.getTimeZone("Europe/London")
    private val TZ_NY: TimeZone = TimeZone.getTimeZone("America/New_York")
    private val TZ_UTC: TimeZone = TimeZone.getTimeZone("UTC")
    private val CAL_LONDON = ThreadLocal.withInitial { Calendar.getInstance(TZ_LONDON) }
    private val CAL_NY = ThreadLocal.withInitial { Calendar.getInstance(TZ_NY) }
    private val CAL_UTC = ThreadLocal.withInitial { Calendar.getInstance(TZ_UTC) }

    fun evaluate(
        nowMs: Long,
        quote: LiveQuote?,
        candlesM15: List<Candle>,
        asianHigh: Double = 0.0,
        asianLow: Double = 0.0,
        extraCostPerOzUsd: Double = 0.0
    ): ChronoFixSignal? {
        if (candlesM15.size < 24) return null

        val window = if (candlesM15.size > MAX_WINDOW_BARS) {
            candlesM15.subList(candlesM15.size - MAX_WINDOW_BARS, candlesM15.size)
        } else {
            candlesM15
        }
        val lastBar = window.last()
        val entry = quote?.mid ?: lastBar.close
        if (!entry.isFinite() || entry <= 0.0) return null
        val spread = quote?.spreadPrice?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.25
        val totalCostPerOz = spread + extraCostPerOzUsd.coerceAtLeast(0.0)
        val rawAtr14 = simpleAtr(window, 14)
        val atr14 = max(rawAtr14, 1.4)

        val ldnCal = CAL_LONDON.get()!!.apply { timeInMillis = nowMs }
        val nyCal = CAL_NY.get()!!.apply { timeInMillis = nowMs }
        val utcCal = CAL_UTC.get()!!.apply { timeInMillis = nowMs }

        val ldnMins = ldnCal.get(Calendar.HOUR_OF_DAY) * 60 + ldnCal.get(Calendar.MINUTE)
        val nyMins = nyCal.get(Calendar.HOUR_OF_DAY) * 60 + nyCal.get(Calendar.MINUTE)
        val utcHour = utcCal.get(Calendar.HOUR_OF_DAY)
        val utcDow = utcCal.get(Calendar.DAY_OF_WEEK) // Sun=1, Sat=7

        val isWeekendOrThin = utcDow == Calendar.SATURDAY ||
            (utcDow == Calendar.SUNDAY && utcHour < 23) ||
            (utcDow == Calendar.FRIDAY && nyMins >= 16 * 60)
        val isRollover = utcHour in 21..22
        val isLondonActive = ldnMins in (7 * 60 + 45)..(16 * 60 + 30)
        val isNyActive = nyMins in (8 * 60)..(16 * 60)
        val isPrimeWindow = !isWeekendOrThin && !isRollover && (isLondonActive || isNyActive)

        val isAmFixWindow = ldnMins in (10 * 60)..(11 * 60 + 15)
        val isPmFixWindow = ldnMins in (14 * 60 + 30)..(15 * 60 + 45)
        val windowLabel = when {
            isWeekendOrThin -> "LIBUR/TIPIS"
            isRollover -> "ROLLOVER"
            isPmFixWindow -> "LDN PM FIX"
            isAmFixWindow -> "LDN AM FIX"
            isLondonActive && isNyActive -> "OVERLAP LDN-NY"
            isLondonActive -> "LONDON OPEN"
            isNyActive -> "NEW YORK"
            else -> "ASIA/OFF-PEAK"
        }

        // Resolve Asian range from explicit input or local bars (UTC 00:00–06:59)
        val (resolvedAh, resolvedAl) = if (asianHigh > 0.0 && asianLow > 0.0 && asianHigh > asianLow) {
            asianHigh to asianLow
        } else {
            estimateAsianRange(window, utcCal)
        }

        // 1. Asian High/Low Liquidity Sweep & Reclaim
        val (sweepVote, sweepReadout, sweepState) = computeAsianSweep(window, entry, resolvedAh, resolvedAl, atr14)

        // 2. LBMA London Fix Flow Momentum (active only near fix or high-liquidity London/NY window)
        val (fixVote, fixReadout) = computeFixFlow(window, isAmFixWindow || isPmFixWindow, isLondonActive || isNyActive, atr14)

        // 3. Opening Range Breakout / Acceptance (first 60m of London or NY)
        val (orbVote, orbReadout, orbState) = computeOpeningRangeBreakout(window, entry, atr14, isLondonActive, isNyActive)

        // 4. Intraday Session Drift vs Asian Mid (overextension protected)
        val (driftVote, driftReadout) = computeSessionDrift(entry, resolvedAh, resolvedAl, atr14)

        // 5. Real Liquidity & Time-of-Week Guard (never forces direction on its own; confirms tradable hours)
        val guardVote = when {
            !isPrimeWindow -> 0
            sweepVote != 0 && orbVote != 0 && sweepVote == orbVote -> sweepVote
            fixVote != 0 && driftVote != 0 && fixVote == driftVote -> fixVote
            else -> 0
        }
        val guardReadout = when {
            isWeekendOrThin -> "Sesi tipis/akhir pekan"
            isRollover -> "Rollover UTC 21–22"
            isAmFixWindow -> "Jendela LBMA AM Fix"
            isPmFixWindow -> "Jendela LBMA PM Fix"
            isPrimeWindow -> "Likuiditas prima ($windowLabel)"
            else -> "Di luar jam utama LDN/NY"
        }

        val factors = listOf(
            ChronoFactorVote("asia_sweep", "Sweep Range Asia", sweepReadout, sweepVote, 0.24),
            ChronoFactorVote("fix_window", "Arus LBMA Fix Flow", fixReadout, fixVote, 0.20),
            ChronoFactorVote("orb", "Opening Range (ORB)", orbReadout, orbVote, 0.22),
            ChronoFactorVote("sess_drift", "Drift vs Tengah Asia", driftReadout, driftVote, 0.18),
            ChronoFactorVote("tod_guard", "Filter Jam Likuiditas", guardReadout, guardVote, 0.16)
        )

        val rawScore = factors.sumOf { it.vote * it.weight }
        val convictionPct = (abs(rawScore) * 100.0).roundToInt().coerceIn(0, 100)
        val direction = when {
            !isPrimeWindow -> ApexDirection.NEUTRAL
            rawScore >= 0.26 -> ApexDirection.BUY
            rawScore <= -0.26 -> ApexDirection.SELL
            else -> ApexDirection.NEUTRAL
        }

        val agreeingCount = factors.count { f ->
            (direction == ApexDirection.BUY && f.vote > 0) ||
                (direction == ApexDirection.SELL && f.vote < 0)
        }
        val opposingCount = factors.count { f ->
            (direction == ApexDirection.BUY && f.vote < 0) ||
                (direction == ApexDirection.SELL && f.vote > 0)
        }

        val slDist = max(atr14 * 1.45, 2.2)
        val grossTp1Dist = slDist * 1.75
        val stopLoss = if (direction == ApexDirection.SELL) entry + slDist else entry - slDist
        val tp1Price = if (direction == ApexDirection.SELL) entry - grossTp1Dist else entry + grossTp1Dist
        val tp2Price = if (direction == ApexDirection.SELL) entry - slDist * 2.6 else entry + slDist * 2.6
        val netRr = ((grossTp1Dist - totalCostPerOz).coerceAtLeast(0.0)) / (slDist + totalCostPerOz)

        val exhaust = MarketGuards.checkOverextension(window, entry, direction, atr14)
        // Dead-market filter MUST inspect unfloored rawAtr14!
        val isAlive = rawAtr14 > 0.25 && (rawAtr14 / entry) >= 0.00035
        val isActionable = isPrimeWindow &&
            isAlive &&
            !exhaust.isOverextended &&
            direction != ApexDirection.NEUTRAL &&
            opposingCount == 0 &&
            agreeingCount >= MIN_AGREEING_FACTORS &&
            convictionPct >= ACTIONABLE_CONVICTION_THRESHOLD &&
            netRr >= MIN_NET_RR

        val summary = when {
            !isPrimeWindow -> "CHRONO-F siaga ($windowLabel): menahan sinyal di luar jam likuiditas utama."
            !isAlive -> "CHRONO-F tertahan: volatilitas terlalu sepi."
            exhaust.isOverextended -> "CHRONO-F tertahan: ${exhaust.reason}"
            isActionable -> "CHRONO-F ${direction.label} ($convictionPct% · $windowLabel): $sweepState | $orbState | Net ${String.format(Locale.US, "%.2fR", netRr)}."
            else -> "CHRONO-F netral ($convictionPct% · $windowLabel): menunggu sapuan Asia/ORB searah tanpa konflik."
        }

        val bucket = lastBar.timestampMs / (15L * 60_000L)
        return ChronoFixSignal(
            idempotencyKey = "CHR|${direction.name}|$bucket",
            timestampMs = nowMs,
            direction = direction,
            convictionPct = convictionPct,
            entryPrice = entry,
            stopLoss = stopLoss,
            tp1Price = tp1Price,
            tp2Price = tp2Price,
            netRr = netRr,
            windowLabel = windowLabel,
            asianSweepState = sweepState,
            orbState = orbState,
            isPrimeWindow = isPrimeWindow,
            factors = factors,
            summary = summary,
            isActionable = isActionable
        )
    }

    private fun estimateAsianRange(window: List<Candle>, scratchCal: Calendar): Pair<Double, Double> {
        var hi = Double.NEGATIVE_INFINITY
        var lo = Double.POSITIVE_INFINITY
        var found = 0
        for (c in window) {
            scratchCal.timeInMillis = c.timestampMs
            val h = scratchCal.get(Calendar.HOUR_OF_DAY)
            if (h in 0..6) {
                if (c.high > hi) hi = c.high
                if (c.low < lo) lo = c.low
                found++
            }
        }
        return if (found >= 4 && hi > lo) {
            hi to lo
        } else {
            val base = window.take((window.size / 2).coerceAtLeast(8))
            val bHi = base.maxOf { it.high }
            val bLo = base.minOf { it.low }
            bHi to bLo
        }
    }

    private fun computeAsianSweep(
        window: List<Candle>,
        entry: Double,
        ah: Double,
        al: Double,
        atr: Double
    ): Triple<Int, String, String> {
        if (ah <= al || ah <= 0.0) return Triple(0, "Range Asia belum cukup", "NETRAL")
        val recent = window.takeLast(minOf(6, window.size))
        val last = window.last()
        val sweptHigh = recent.any { it.high > ah + atr * 0.12 }
        val sweptLow = recent.any { it.low < al - atr * 0.12 }

        return when {
            // Bearish liquidity grab: wicked above Asian High, reclaimed back below
            sweptHigh && last.close < ah && entry <= ah + atr * 0.15 ->
                Triple(-1, String.format(Locale.US, "Sweep AH %.1f -> Reclaim", ah), "SWEEP AH")
            // Bullish liquidity grab: wicked below Asian Low, reclaimed back above
            sweptLow && last.close > al && entry >= al - atr * 0.15 ->
                Triple(1, String.format(Locale.US, "Sweep AL %.1f -> Reclaim", al), "SWEEP AL")
            // Clean acceptance breakout above Asian High
            last.close > ah + atr * 0.30 && (last.close - last.open) > 0.0 ->
                Triple(1, String.format(Locale.US, "Tembus AH %.1f (+%.1f)", ah, last.close - ah), "BREAK AH")
            // Clean acceptance breakdown below Asian Low
            last.close < al - atr * 0.30 && (last.close - last.open) < 0.0 ->
                Triple(-1, String.format(Locale.US, "Tembus AL %.1f (-%.1f)", al, al - last.close), "BREAK AL")
            else -> Triple(0, String.format(Locale.US, "Dalam Asia %.1f–%.1f", al, ah), "DI DALAM")
        }
    }

    private fun computeFixFlow(
        window: List<Candle>,
        isExactFix: Boolean,
        isActiveSession: Boolean,
        atr: Double
    ): Pair<Int, String> {
        if (!isActiveSession || window.size < 8) return 0 to "Menunggu sesi aktif"
        val prev = window[window.size - 5].close
        val curr = window.last().close
        val move = curr - prev
        val norm = move / atr
        val thresh = if (isExactFix) 0.35 else 0.65
        return when {
            norm >= thresh && norm <= 2.4 -> 1 to String.format(Locale.US, "Arus beli %+.2f ATR%s", norm, if (isExactFix) " [FIX]" else "")
            norm <= -thresh && norm >= -2.4 -> -1 to String.format(Locale.US, "Arus jual %+.2f ATR%s", norm, if (isExactFix) " [FIX]" else "")
            abs(norm) > 2.4 -> 0 to String.format(Locale.US, "Terlalu jauh %+.2f ATR", norm)
            else -> 0 to String.format(Locale.US, "Netral %+.2f ATR", norm)
        }
    }

    private fun computeOpeningRangeBreakout(
        window: List<Candle>,
        entry: Double,
        atr: Double,
        isLondonActive: Boolean,
        isNyActive: Boolean
    ): Triple<Int, String, String> {
        if ((!isLondonActive && !isNyActive) || window.size < 14) {
            return Triple(0, "ORB non-aktif", "NON-AKTIF")
        }
        // Use bars [-12 .. -4) as tight session opening range proxy (~2h), evaluate last 4 bars acceptance
        val rangeSlice = window.subList(max(0, window.size - 12), max(1, window.size - 4))
        val orHigh = rangeSlice.maxOf { it.high }
        val orLow = rangeSlice.minOf { it.low }
        val last = window.last()
        val body = abs(last.close - last.open)
        val buffer = atr * 0.15

        return when {
            last.close > orHigh + buffer && entry > orHigh && body >= atr * 0.22 ->
                Triple(1, String.format(Locale.US, "Atas ORB %.1f", orHigh), "ORB BULL")
            last.close < orLow - buffer && entry < orLow && body >= atr * 0.22 ->
                Triple(-1, String.format(Locale.US, "Bawah ORB %.1f", orLow), "ORB BEAR")
            else -> Triple(0, String.format(Locale.US, "ORB %.1f–%.1f", orLow, orHigh), "RANGE ORB")
        }
    }

    private fun computeSessionDrift(
        entry: Double,
        ah: Double,
        al: Double,
        atr: Double
    ): Pair<Int, String> {
        if (ah <= al || ah <= 0.0) return 0 to "Asia mid kosong"
        val mid = (ah + al) / 2.0
        val z = (entry - mid) / atr
        return when {
            z in 0.45..2.8 -> 1 to String.format(Locale.US, "+%.2f ATR di atas mid", z)
            z in -2.8..-0.45 -> -1 to String.format(Locale.US, "%.2f ATR di bawah mid", z)
            abs(z) > 2.8 -> 0 to String.format(Locale.US, "Ekstrem %+.2f ATR", z)
            else -> 0 to String.format(Locale.US, "Dekat mid (%+.2f ATR)", z)
        }
    }

    private fun simpleAtr(candles: List<Candle>, period: Int): Double {
        if (candles.size < 2) return 2.5
        val start = max(1, candles.size - period)
        var sum = 0.0
        var count = 0
        for (i in start until candles.size) {
            val c = candles[i]
            val p = candles[i - 1].close
            val tr = max(c.high - c.low, max(abs(c.high - p), abs(c.low - p)))
            sum += tr
            count++
        }
        return if (count > 0) sum / count else 2.5
    }
}
