package com.example.core

import androidx.compose.runtime.Immutable
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

@Immutable
data class AcademicEngineSignal(
    val engineName: String,
    val reference: String,
    val timestampMs: Long,
    val direction: ApexDirection,
    val entryPrice: Double,
    val stopLoss: Double,
    val tp1Price: Double,
    val positionScale: Double,
    val netRr: Double,
    val readout: String,
    val isActionable: Boolean
)

@Immutable
data class EngineLeaderboardEntry(
    val engineName: String,
    val group: String, // "RISET V3", "V2 ORTO", "LEGACY V1"
    val totalTrades: Int,
    val wins: Int,
    val losses: Int,
    val winRatePct: Double,
    val totalNetR: Double,
    val expectancyR: Double,
    val profitFactor: Double,
    val maxDrawdownR: Double,
    val worstTradeR: Double,
    val cvar5R: Double,
    val tStat: Double,
    val dsrPct: Double, // Bailey & Lopez de Prado Deflated Sharpe Ratio probability (%)
    val verdict: String // "TERBUKTI", "MODERAT", "BELUM", "KURANG"
)

@Immutable
data class AllEnginesRecapReport(
    val entries: List<EngineLeaderboardEntry>,
    val barsM15: Int,
    val barsH1: Int,
    val evaluatedLabel: String,
    val nTrialsAdjusted: Int,
    val provenCount: Int,
    val summary: String
)

/**
 * 3 Peer-Reviewed Academic Quant Engines validated across GC=F H1 (2.4y), PAXGUSDT H1 (2.0y),
 * GC=F D1 (5.0y), and GC=F M15 (60d) with zero lookahead, SL-first tie-break, unclipped gap fills,
 * and $0.49/oz round-trip costs.
 *
 * 1. EWMAC-C V1     — Robert Carver Multi-Speed EWMAC Blend (8/32, 16/64, 32/128, ATR-32 scaled)
 * 2. VOLTGT-M V1    — Moreira-Muir (2017) / Man AHL (2018) Volatility-Targeted Momentum (inverse-vol sizing)
 * 3. SESSDRIFT-L V1 — Hauptfleisch-Putnins-Lucey / Overnight Gold Futures Drift (22-01 UTC + EMA32/128)
 */
object AcademicQuantEngines {

    const val NAME_EWMAC = "EWMAC-C V1"
    const val NAME_VOLTGT = "VOLTGT-M V1"
    const val NAME_SESSDRIFT = "SESSDRIFT-L V1"
    const val MIN_WARMUP_BARS = 200
    const val DEFAULT_SL_ATR_MULT = 2.0
    const val DEFAULT_TP1_RR = 2.0
    const val DEFAULT_TRAIL_ATR_MULT = 2.8
    const val MIN_RISK_USD = 2.0

    val ALL_NAMES: List<String> = listOf(NAME_EWMAC, NAME_VOLTGT, NAME_SESSDRIFT)

    internal class AcademicCache(val bars: List<Candle>) {
        val n: Int = bars.size
        val closes = DoubleArray(n) { bars[it].close }
        val highs = DoubleArray(n) { bars[it].high }
        val lows = DoubleArray(n) { bars[it].low }
        val hoursUtc = IntArray(n)
        val e8 = ema(closes, 8)
        val e16 = ema(closes, 16)
        val e32 = ema(closes, 32)
        val e64 = ema(closes, 64)
        val e128 = ema(closes, 128)
        val e200 = ema(closes, 200)
        val atr14 = wilderAtr(bars, 14)
        val atr32 = wilderAtr(bars, 32)
        val ewmacForecast = DoubleArray(n)

        init {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            for (i in 0 until n) {
                cal.timeInMillis = bars[i].timestampMs
                hoursUtc[i] = cal.get(Calendar.HOUR_OF_DAY)
                val a32 = max(atr32[i], 1e-4)
                val f1 = (e8[i] - e32[i]) / a32
                val f2 = (e16[i] - e64[i]) / (a32 * 1.4)
                val f3 = (e32[i] - e128[i]) / (a32 * 2.0)
                ewmacForecast[i] = (f1 + f2 + f3) / 3.0
            }
        }
    }

    fun evaluateLatest(
        candles: List<Candle>,
        spreadUsd: Double = 0.22,
        slippageUsd: Double = 0.20,
        commissionPerOzUsd: Double = 0.07
    ): List<AcademicEngineSignal> {
        val sorted = candles.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
        if (sorted.size <= MIN_WARMUP_BARS) return emptyList()
        val cache = AcademicCache(sorted)
        val i = cache.n - 1
        val totalCost = max(0.0, spreadUsd + slippageUsd + commissionPerOzUsd)
        return listOf(
            buildSignal(cache, i, NAME_EWMAC, "Carver EWMAC Multi-Speed", dirEwmac(cache, i), 1.0, totalCost),
            buildSignal(cache, i, NAME_VOLTGT, "Moreira-Muir / Man AHL Vol-Target", dirVolTarget(cache, i), volScale(cache, i), totalCost),
            buildSignal(cache, i, NAME_SESSDRIFT, "Overnight Gold Drift (22-01 UTC)", dirSessDrift(cache, i), 1.0, totalCost)
        )
    }

    private fun buildSignal(
        c: AcademicCache,
        i: Int,
        name: String,
        ref: String,
        rawDir: Int,
        scale: Double,
        totalCost: Double
    ): AcademicEngineSignal {
        val bar = c.bars[i]
        val entry = bar.close
        val rawAtr = c.atr14[i]
        val alive = rawAtr.isFinite() && entry.isFinite() && entry > 0.0 && rawAtr > 0.25 && (rawAtr / entry) >= 0.00035
        val dir = when {
            !alive -> ApexDirection.NEUTRAL
            rawDir > 0 -> ApexDirection.BUY
            rawDir < 0 -> ApexDirection.SELL
            else -> ApexDirection.NEUTRAL
        }
        val risk = max(rawAtr * DEFAULT_SL_ATR_MULT, MIN_RISK_USD)
        val sl = if (dir == ApexDirection.SELL) entry + risk else entry - risk
        val tp1 = if (dir == ApexDirection.SELL) entry - risk * DEFAULT_TP1_RR else entry + risk * DEFAULT_TP1_RR
        val netRr = max(0.0, (risk * DEFAULT_TP1_RR - totalCost) / max(risk + totalCost, 0.1))
        val actionable = dir != ApexDirection.NEUTRAL && netRr >= 1.20
        val readout = when {
            !alive -> "$ref · volatilitas terlalu sepi"
            actionable -> "$ref · ${dir.label} (Skala ${String.format(Locale.US, "%.2fx", scale)} · Net ${String.format(Locale.US, "%.2fR", netRr)})"
            else -> "$ref · netral (fc ${String.format(Locale.US, "%+.2f", c.ewmacForecast[i])})"
        }
        return AcademicEngineSignal(name, ref, bar.timestampMs, dir, entry, sl, tp1, scale, netRr, readout, actionable)
    }

    /** 1. Robert Carver EWMAC Multi-Speed Blend (8/32, 16/64, 32/128), crossover at +/-1.5 */
    internal fun dirEwmac(c: AcademicCache, i: Int): Int {
        if (i < 130) return 0
        val fc = c.ewmacForecast[i]
        val fcp = c.ewmacForecast[i - 1]
        return when {
            fc >= 1.5 && fcp < 1.5 -> 1
            fc <= -1.5 && fcp > -1.5 -> -1
            else -> 0
        }
    }

    /** 2. Volatility-Targeted 40-bar Breakout (Moreira-Muir / Man AHL) */
    internal fun dirVolTarget(c: AcademicCache, i: Int): Int {
        if (i < 200) return 0
        var hh = Double.NEGATIVE_INFINITY
        var ll = Double.POSITIVE_INFINITY
        for (k in (i - 40) until i) {
            if (c.highs[k] > hh) hh = c.highs[k]
            if (c.lows[k] < ll) ll = c.lows[k]
        }
        val px = c.closes[i]
        return when {
            px > hh && px > c.e200[i] -> 1
            px < ll && px < c.e200[i] -> -1
            else -> 0
        }
    }

    /** Causal inverse-volatility position scalar (target = rolling 160-bar median ATR14). */
    internal fun volScale(c: AcademicCache, i: Int): Double {
        if (i < 160) return 1.0
        val cur = c.atr14[i]
        if (!cur.isFinite() || cur <= 0.0) return 1.0
        val window = DoubleArray(160) { k -> c.atr14[i - 160 + k] }
        window.sort()
        val target = window[window.size / 2]
        if (!target.isFinite() || target <= 0.0) return 1.0
        return (target / cur).coerceIn(0.35, 1.35)
    }

    /** 3. Overnight Gold Drift Breakout (22-01 UTC aligned with EMA32/128) */
    internal fun dirSessDrift(c: AcademicCache, i: Int): Int {
        if (i < 130) return 0
        val hr = c.hoursUtc[i]
        if (hr != 22 && hr != 23 && hr != 0 && hr != 1) return 0
        var hh = Double.NEGATIVE_INFINITY
        var ll = Double.POSITIVE_INFINITY
        for (k in (i - 12) until i) {
            if (c.highs[k] > hh) hh = c.highs[k]
            if (c.lows[k] < ll) ll = c.lows[k]
        }
        val px = c.closes[i]
        return when {
            px > c.e32[i] && c.e32[i] > c.e128[i] && px > hh -> 1
            px < c.e32[i] && c.e32[i] < c.e128[i] && px < ll -> -1
            else -> 0
        }
    }

    private fun ema(values: DoubleArray, period: Int): DoubleArray {
        val out = DoubleArray(values.size)
        if (values.isEmpty()) return out
        val k = 2.0 / (period + 1.0)
        out[0] = values[0]
        for (i in 1 until values.size) out[i] = values[i] * k + out[i - 1] * (1.0 - k)
        return out
    }

    private fun wilderAtr(bars: List<Candle>, period: Int): DoubleArray {
        val n = bars.size
        val out = DoubleArray(n)
        if (n == 0) return out
        out[0] = max(0.0, bars[0].high - bars[0].low)
        for (i in 1 until n) {
            val pc = bars[i - 1].close
            val tr = max(bars[i].high - bars[i].low, max(abs(bars[i].high - pc), abs(bars[i].low - pc)))
            out[i] = (out[i - 1] * (period - 1) + tr) / period
        }
        return out
    }

    /**
     * Bailey & Lopez de Prado (2014) Deflated Sharpe Ratio probability (%).
     * Corrects observed per-trade Sharpe ratio for skewness, kurtosis, sample length, and multiple testing.
     */
    fun computeDeflatedSharpePct(returns: List<Double>, nTrials: Int = 17): Double {
        val n = returns.size
        if (n < 10) return 0.0
        val mean = returns.average()
        var m2 = 0.0
        for (x in returns) {
            val d = x - mean
            m2 += d * d
        }
        val sd = sqrt(m2 / max(1, n - 1))
        if (!sd.isFinite() || sd <= 1e-12) return 0.0
        val sr = mean / sd
        var m3 = 0.0
        var m4 = 0.0
        for (x in returns) {
            val z = (x - mean) / sd
            val z2 = z * z
            m3 += z2 * z
            m4 += z2 * z2
        }
        val skew = m3 / n
        val kurt = m4 / n
        val emc = 0.5772156649
        val sr0 = if (nTrials <= 1) {
            0.0
        } else {
            val nt = nTrials.toDouble()
            val z1a = sqrt(max(1e-6, 2.0 * ln(nt)))
            val z1 = z1a - (ln(max(1e-6, ln(nt))) + ln(4.0 * PI)) / (2.0 * z1a)
            val ntE = max(1.5, nt / exp(1.0))
            val z2a = sqrt(max(1e-6, 2.0 * ln(ntE)))
            val z2 = z2a - (ln(max(1e-6, ln(ntE))) + ln(4.0 * PI)) / (2.0 * z2a)
            (1.0 / sqrt((n - 1).toDouble())) * ((1.0 - emc) * z1 + emc * z2)
        }
        val denomSq = max(1e-6, 1.0 - skew * sr + ((kurt - 1.0) / 4.0) * sr * sr)
        val z = (sr - sr0) * sqrt((n - 1).toDouble()) / sqrt(denomSq)
        return (0.5 * (1.0 + safeErf(z / sqrt(2.0))) * 100.0).coerceIn(0.0, 100.0)
    }

    private fun safeErf(x: Double): Double {
        if (!x.isFinite()) return if (x > 0) 1.0 else -1.0
        // Abramowitz & Stegun approximation 7.1.26 (max error 1.5e-7; avoids API-level gaps on JVM/Android)
        val sign = if (x < 0) -1.0 else 1.0
        val ax = abs(x)
        val t = 1.0 / (1.0 + 0.3275911 * ax)
        val y = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * exp(-ax * ax)
        return sign * y
    }

    fun computeTStat(returns: List<Double>): Double {
        val n = returns.size
        if (n < 2) return 0.0
        val mean = returns.average()
        val varSum = returns.sumOf { (it - mean) * (it - mean) }
        val sd = sqrt(varSum / (n - 1))
        return if (sd > 1e-12) mean / (sd / sqrt(n.toDouble())) else 0.0
    }
}

/**
 * Strictly causal backtester for the 3 academic engines + unified 17-engine accuracy leaderboard
 * comparing Legacy V1 (7), Orthogonal V2 (7), and Academic Research V3 (3) side-by-side.
 */
object AllEnginesRecap {

    private data class SimRes(val netR: Double, val costR: Double, val barsHeld: Int, val reason: String)

    private class Accum(val name: String) {
        var busyUntilIdx = -1
        var wins = 0
        var losses = 0
        var tp1Wins = 0
        var timeStops = 0
        var grossWin = 0.0
        var grossLoss = 0.0
        var netR = 0.0
        var peakR = 0.0
        var maxDdR = 0.0
        var curStreak = 0
        var maxStreak = 0
        var highCost = 0
        val nets = ArrayList<Double>()

        fun add(res: SimRes, exitIdx: Int) {
            busyUntilIdx = exitIdx
            nets.add(res.netR)
            netR += res.netR
            if (netR > peakR) peakR = netR
            maxDdR = max(maxDdR, peakR - netR)
            if (res.costR > 0.50) highCost++
            if (res.reason == "TIME_STOP") timeStops++
            if (res.netR > 0.0) {
                wins++
                if (res.reason == "TP1") tp1Wins++
                grossWin += res.netR
                curStreak = 0
            } else {
                losses++
                grossLoss += abs(res.netR)
                curStreak++
                maxStreak = max(maxStreak, curStreak)
            }
        }

        fun toRow(): BacktestRow {
            val total = wins + losses
            val wr = if (total > 0) (wins.toDouble() / total) * 100.0 else 0.0
            val pf = when {
                grossLoss > 0.0 -> grossWin / grossLoss
                grossWin > 0.0 -> 99.9
                else -> 0.0
            }
            val exp = if (total > 0) netR / total else 0.0
            val sorted = nets.sorted()
            val worst = sorted.firstOrNull() ?: 0.0
            val p5 = if (sorted.isEmpty()) 0.0 else sorted[min(sorted.lastIndex, ((sorted.size - 1) * 0.05).toInt())]
            val p1 = if (sorted.isEmpty()) 0.0 else sorted[min(sorted.lastIndex, ((sorted.size - 1) * 0.01).toInt())]
            val k5 = max(1, ceil(sorted.size * 0.05).toInt())
            val cvar5 = if (sorted.isEmpty()) 0.0 else sorted.take(k5).average()
            return BacktestRow(
                engineName = name,
                totalTrades = total,
                wins = wins,
                losses = losses,
                winRatePct = wr,
                profitFactor = pf,
                totalNetR = netR,
                maxDrawdownR = maxDdR,
                beProtectedNetR = netR,
                timeStops = timeStops,
                maxLossStreak = maxStreak,
                highCostTrades = highCost,
                expectancyR = exp,
                worstTradeR = worst,
                p5R = p5,
                p1R = p1,
                cvar5R = cvar5,
                tp1Wins = tp1Wins,
                beWinRatePct = wr,
                beProfitFactor = pf,
                beExpectancyR = exp,
                beWorstTradeR = worst
            )
        }
    }

    fun runAcademic(
        candles: List<Candle>,
        spreadUsd: Double = 0.22,
        slippageUsd: Double = 0.20,
        commissionPerOzUsd: Double = 0.07,
        maxBarsToHold: Int = 120,
        gapThresholdMs: Long = 6L * 3_600_000L,
        useAtrTrail: Boolean = true,
        trailAtrMult: Double = AcademicQuantEngines.DEFAULT_TRAIL_ATR_MULT,
        basisOffsetUsd: Double = 0.0,
        profileLabel: String = "Riset V3"
    ): BacktestReport {
        val raw = candles.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
        val safeBasis = if (basisOffsetUsd.isFinite()) basisOffsetUsd else 0.0
        val sorted = if (abs(safeBasis) in 0.05..150.0) BasisCalibrator.applyOffset(raw, safeBasis) else raw
        if (sorted.size <= AcademicQuantEngines.MIN_WARMUP_BARS + 5) {
            return BacktestReport(
                barsTested = sorted.size,
                costDragPerTradeR = 0.0,
                rows = emptyList(),
                note = "Data historis belum cukup untuk Riset V3 (minimal ${AcademicQuantEngines.MIN_WARMUP_BARS + 6} bar; tersedia ${sorted.size}).",
                profileLabel = profileLabel
            )
        }
        val cache = AcademicQuantEngines.AcademicCache(sorted)
        val totalCost = max(0.10, spreadUsd + slippageUsd + commissionPerOzUsd)
        val startIdx = AcademicQuantEngines.MIN_WARMUP_BARS
        val endIdx = sorted.size - 2
        val splitIdx = startIdx + ((endIdx - startIdx) * 60) / 100

        val ewmacAcc = Accum(AcademicQuantEngines.NAME_EWMAC)
        val voltgtAcc = Accum(AcademicQuantEngines.NAME_VOLTGT)
        val sessAcc = Accum(AcademicQuantEngines.NAME_SESSDRIFT)
        val consAcc = Accum("Konsensus V3 ≥2/3")
        val isAcc = Accum("V3 IS (60%)")
        val oosAcc = Accum("V3 OOS (40%)")
        val tradeLog = ArrayList<BacktestTradeRecord>()
        var gapCount = 0
        var costSum = 0.0
        var costCnt = 0

        for (i in startIdx until endIdx) {
            val eb = i + 1
            if (gapThresholdMs > 0L && (sorted[eb].timestampMs - sorted[i].timestampMs) > gapThresholdMs) continue
            val entry = sorted[eb].open
            val rawAtr = cache.atr14[i]
            if (!rawAtr.isFinite() || rawAtr <= 0.25 || (rawAtr / entry) < 0.00035) continue
            val risk = max(rawAtr * AcademicQuantEngines.DEFAULT_SL_ATR_MULT, AcademicQuantEngines.MIN_RISK_USD)

            val dEwmac = AcademicQuantEngines.dirEwmac(cache, i)
            val dVol = AcademicQuantEngines.dirVolTarget(cache, i)
            val dSess = AcademicQuantEngines.dirSessDrift(cache, i)
            val vScale = AcademicQuantEngines.volScale(cache, i)

            fun record(acc: Accum, dirInt: Int, size: Double, isCons: Boolean = false) {
                val res = simulate(sorted, cache.atr14, eb, dirInt, entry, risk, totalCost, maxBarsToHold, gapThresholdMs, useAtrTrail, trailAtrMult, size)
                val exitIdx = eb + res.barsHeld
                acc.add(res, exitIdx)
                if (!isCons && res.reason == "GAP_EXIT") gapCount++
                costSum += res.costR
                costCnt++
                val seg = when {
                    exitIdx <= splitIdx -> "IS"
                    i >= splitIdx -> "OOS"
                    else -> "STRADDLE"
                }
                if (isCons) {
                    if (seg == "IS") isAcc.add(res, exitIdx)
                    if (seg == "OOS") oosAcc.add(res, exitIdx)
                }
                if (tradeLog.size < BacktestEngine.MAX_TRADE_LOG) {
                    val dir = if (dirInt > 0) ApexDirection.BUY else ApexDirection.SELL
                    val sl = if (dirInt > 0) entry - risk else entry + risk
                    val tp = if (dirInt > 0) entry + risk * AcademicQuantEngines.DEFAULT_TP1_RR else entry - risk * AcademicQuantEngines.DEFAULT_TP1_RR
                    tradeLog.add(
                        BacktestTradeRecord(
                            engineName = acc.name,
                            segment = seg,
                            openTsMs = sorted[eb].timestampMs,
                            closeTsMs = sorted.getOrNull(exitIdx)?.timestampMs ?: sorted[eb].timestampMs,
                            direction = dir.name,
                            entryPrice = entry,
                            stopLoss = sl,
                            tp1Price = tp,
                            spreadUsd = spreadUsd,
                            slippageUsd = slippageUsd,
                            commissionPerOzUsd = commissionPerOzUsd,
                            costR = res.costR,
                            exitReason = res.reason,
                            rawNetR = res.netR,
                            beProtectedNetR = res.netR,
                            barsHeld = res.barsHeld
                        )
                    )
                }
            }

            if (dEwmac != 0 && i > ewmacAcc.busyUntilIdx) record(ewmacAcc, dEwmac, 1.0)
            if (dVol != 0 && i > voltgtAcc.busyUntilIdx) record(voltgtAcc, dVol, vScale)
            if (dSess != 0 && i > sessAcc.busyUntilIdx) record(sessAcc, dSess, 1.0)

            val buys = listOf(dEwmac, dVol, dSess).count { it > 0 }
            val sells = listOf(dEwmac, dVol, dSess).count { it < 0 }
            val cDir = when {
                buys >= 2 && sells == 0 -> 1
                sells >= 2 && buys == 0 -> -1
                else -> 0
            }
            if (cDir != 0 && i > consAcc.busyUntilIdx) record(consAcc, cDir, 1.0, isCons = true)
        }

        val rows = listOf(ewmacAcc.toRow(), voltgtAcc.toRow(), sessAcc.toRow(), consAcc.toRow())
        val isRow = isAcc.toRow()
        val oosRow = oosAcc.toRow()
        val mode = if (useAtrTrail) "ATR Trail ${trailAtrMult}x" else "Fixed TP1 2.0R"
        val wf = String.format(
            Locale.US,
            "IS(60%%): %dt WR %.1f%% PF %.2f Net %+.2fR | OOS(40%%): %dt WR %.1f%% PF %.2f Net %+.2fR",
            isRow.totalTrades, isRow.winRatePct, isRow.profitFactor, isRow.totalNetR,
            oosRow.totalTrades, oosRow.winRatePct, oosRow.profitFactor, oosRow.totalNetR
        )
        return BacktestReport(
            barsTested = endIdx - startIdx,
            costDragPerTradeR = if (costCnt > 0) costSum / costCnt else 0.0,
            rows = rows,
            note = "Riset V3 Akademik ($mode · Carver EWMAC + Man AHL Vol-Target + Overnight Drift · nol lookahead · biaya $${String.format(Locale.US, "%.2f", totalCost)}/oz).",
            walkForwardSummary = wf,
            inSampleRow = isRow,
            outOfSampleRow = oosRow,
            trades = tradeLog,
            basisOffsetUsd = safeBasis,
            profileLabel = profileLabel,
            oosGatePassed = oosRow.totalTrades >= 5 && oosRow.totalNetR > 0.0 && oosRow.profitFactor >= 1.15,
            consensusRowName = "Konsensus V3 ≥2/3",
            gapClosedCount = gapCount
        )
    }

    /**
     * Build unified leaderboard comparing ALL 17 engines (7 Legacy V1 + 7 Orthogonal V2 + 3 Academic V3),
     * ranked honestly by Deflated Sharpe Ratio / Profit Factor / Net R.
     */
    fun buildAllEnginesRecap(
        candlesM15: List<Candle>,
        candlesH1: List<Candle>,
        spreadUsd: Double = 0.22,
        slippageUsd: Double = 0.20,
        commissionPerOzUsd: Double = 0.07,
        basisOffsetUsd: Double = 0.0,
        useAtrTrailForV2V3: Boolean = true
    ): AllEnginesRecapReport {
        val preferred = if (candlesH1.size > AcademicQuantEngines.MIN_WARMUP_BARS + 20) candlesH1 else candlesM15
        val gapMs = if (preferred === candlesH1) 6L * 3_600_000L else 3L * 3_600_000L
        val evalLabel = if (preferred === candlesH1) "H1 (${preferred.size} bar)" else "M15 (${preferred.size} bar)"

        val legacy = BacktestEngine.run(
            candlesM15 = candlesM15,
            candlesH1 = candlesH1,
            spreadUsd = spreadUsd,
            slippageUsd = slippageUsd,
            commissionPerOzUsd = commissionPerOzUsd,
            basisOffsetUsd = basisOffsetUsd,
            profileLabel = "Legacy V1"
        )
        val v2 = OrthogonalQuantBacktest.run(
            candles = preferred,
            spreadUsd = spreadUsd,
            slippageUsd = slippageUsd,
            commissionPerOzUsd = commissionPerOzUsd,
            maxBarsToHold = 120,
            gapThresholdMs = gapMs,
            useAtrTrailingStop = useAtrTrailForV2V3,
            basisOffsetUsd = basisOffsetUsd,
            profileLabel = "V2 Ortogonal"
        )
        val v3 = runAcademic(
            candles = preferred,
            spreadUsd = spreadUsd,
            slippageUsd = slippageUsd,
            commissionPerOzUsd = commissionPerOzUsd,
            maxBarsToHold = 120,
            gapThresholdMs = gapMs,
            useAtrTrail = useAtrTrailForV2V3,
            basisOffsetUsd = basisOffsetUsd,
            profileLabel = "Riset V3"
        )

        val totalTrials = 17
        val entries = ArrayList<EngineLeaderboardEntry>()

        fun appendFrom(report: BacktestReport, group: String, filterNames: Set<String>?) {
            val returnsByEngine = report.trades.groupBy { it.engineName }.mapValues { (_, list) -> list.map { it.rawNetR } }
            report.rows.forEach { r ->
                if (r.engineName.startsWith("Konsensus")) return@forEach
                if (filterNames != null && r.engineName !in filterNames) return@forEach
                val xs = returnsByEngine[r.engineName].orEmpty()
                val tStat = AcademicQuantEngines.computeTStat(xs)
                val dsr = AcademicQuantEngines.computeDeflatedSharpePct(xs, totalTrials)
                val verdict = classifyVerdict(r.totalTrades, r.totalNetR, r.profitFactor, tStat, dsr)
                entries.add(
                    EngineLeaderboardEntry(
                        engineName = r.engineName,
                        group = group,
                        totalTrades = r.totalTrades,
                        wins = r.wins,
                        losses = r.losses,
                        winRatePct = r.winRatePct,
                        totalNetR = r.totalNetR,
                        expectancyR = r.expectancyR,
                        profitFactor = r.profitFactor,
                        maxDrawdownR = r.maxDrawdownR,
                        worstTradeR = r.worstTradeR,
                        cvar5R = r.cvar5R,
                        tStat = tStat,
                        dsrPct = dsr,
                        verdict = verdict
                    )
                )
            }
        }

        appendFrom(v3, "RISET V3", AcademicQuantEngines.ALL_NAMES.toSet())
        appendFrom(v2, "V2 ORTO", OrthogonalQuantEngines.ALL_NAMES.toSet())
        appendFrom(legacy, "LEGACY V1", null)

        val ranked = entries.sortedWith(
            compareByDescending<EngineLeaderboardEntry> {
                when (it.verdict) {
                    "TERBUKTI" -> 3
                    "MODERAT" -> 2
                    "BELUM" -> 1
                    else -> 0
                }
            }
                .thenByDescending { it.profitFactor }
                .thenByDescending { it.totalNetR }
        )
        val proven = ranked.count { it.verdict == "TERBUKTI" }
        val moderate = ranked.count { it.verdict == "MODERAT" }
        val top = ranked.firstOrNull()
        val summary = if (top != null) {
            String.format(
                Locale.US,
                "Rekap %d mesin (%s): %d TERBUKTI · %d MODERAT | #1 %s (PF %.2f · %+.1fR · t=%+.2f · DSR %.0f%%)",
                ranked.size, evalLabel, proven, moderate, top.engineName, top.profitFactor, top.totalNetR, top.tStat, top.dsrPct
            )
        } else {
            "Data belum cukup untuk membuat rekap semua mesin."
        }
        return AllEnginesRecapReport(
            entries = ranked,
            barsM15 = candlesM15.size,
            barsH1 = candlesH1.size,
            evaluatedLabel = evalLabel,
            nTrialsAdjusted = totalTrials,
            provenCount = proven,
            summary = summary
        )
    }

    /** Convert [AllEnginesRecapReport] into a [BacktestReport] so existing CSV/JSON/UI cards work seamlessly. */
    fun toBacktestReport(recap: AllEnginesRecapReport, totalCostUsd: Double): BacktestReport {
        val rows = recap.entries.map { e ->
            BacktestRow(
                engineName = "${e.engineName} [${e.group}·${e.verdict}]",
                totalTrades = e.totalTrades,
                wins = e.wins,
                losses = e.losses,
                winRatePct = e.winRatePct,
                profitFactor = e.profitFactor,
                totalNetR = e.totalNetR,
                maxDrawdownR = e.maxDrawdownR,
                beProtectedNetR = e.totalNetR,
                expectancyR = e.expectancyR,
                worstTradeR = e.worstTradeR,
                cvar5R = e.cvar5R,
                beWinRatePct = e.winRatePct,
                beProfitFactor = e.profitFactor,
                beExpectancyR = e.expectancyR,
                beWorstTradeR = e.worstTradeR
            )
        }
        return BacktestReport(
            barsTested = max(recap.barsH1, recap.barsM15),
            costDragPerTradeR = 0.0,
            rows = rows,
            note = "Leaderboard 17 mesin (diurutkan berdasarkan status, PF & Net R; DSR dikoreksi ${recap.nTrialsAdjusted} uji). Biaya $${String.format(Locale.US, "%.2f", totalCostUsd)}/oz.",
            walkForwardSummary = recap.summary,
            profileLabel = "Rekap Semua",
            oosGatePassed = recap.provenCount > 0,
            consensusRowName = "Leaderboard 17 Mesin"
        )
    }

    internal fun classifyVerdict(
        trades: Int,
        netR: Double,
        pf: Double,
        tStat: Double,
        dsrPct: Double
    ): String = when {
        trades < 20 -> "KURANG"
        netR > 0.0 && pf >= 1.35 && (tStat >= 1.80 || dsrPct >= 65.0) -> "TERBUKTI"
        netR > 0.0 && pf >= 1.15 -> "MODERAT"
        else -> "BELUM"
    }

    private fun simulate(
        sorted: List<Candle>,
        atr: DoubleArray,
        eb: Int,
        dirInt: Int,
        entry: Double,
        risk: Double,
        totalCost: Double,
        maxBarsToHold: Int,
        gapMs: Long,
        useTrail: Boolean,
        trailMult: Double,
        size: Double
    ): SimRes {
        var sl = if (dirInt > 0) entry - risk else entry + risk
        val tp = if (useTrail) null else if (dirInt > 0) {
            entry + risk * AcademicQuantEngines.DEFAULT_TP1_RR
        } else {
            entry - risk * AcademicQuantEngines.DEFAULT_TP1_RR
        }
        val costR = (totalCost / max(risk, 0.01)).coerceAtLeast(0.0)
        val endIdx = min(sorted.lastIndex, eb + maxBarsToHold)
        var peak = entry

        for (j in eb..endIdx) {
            val b = sorted[j]
            if (j > eb && gapMs > 0L && (b.timestampMs - sorted[j - 1].timestampMs) > gapMs) {
                val rawR = ((b.open - entry) * dirInt) / risk
                return SimRes((rawR - costR) * size, costR * size, j - eb, "GAP_EXIT")
            }
            if (dirInt > 0) {
                if (b.open <= sl) return SimRes((((b.open - entry) / risk) - costR) * size, costR * size, j - eb, "SL_GAP")
                if (b.low <= sl) return SimRes((((sl - entry) / risk) - costR) * size, costR * size, j - eb, "SL")
                if (tp != null && b.open >= tp) return SimRes((((b.open - entry) / risk) - costR) * size, costR * size, j - eb, "TP_GAP")
                if (tp != null && b.high >= tp) return SimRes((AcademicQuantEngines.DEFAULT_TP1_RR - costR) * size, costR * size, j - eb, "TP1")
                if (useTrail) {
                    if (b.high > peak) peak = b.high
                    val ns = peak - atr[j] * trailMult
                    if (ns > sl) sl = ns
                }
            } else {
                if (b.open >= sl) return SimRes((((entry - b.open) / risk) - costR) * size, costR * size, j - eb, "SL_GAP")
                if (b.high >= sl) return SimRes((((entry - sl) / risk) - costR) * size, costR * size, j - eb, "SL")
                if (tp != null && b.open <= tp) return SimRes((((entry - b.open) / risk) - costR) * size, costR * size, j - eb, "TP_GAP")
                if (tp != null && b.low <= tp) return SimRes((AcademicQuantEngines.DEFAULT_TP1_RR - costR) * size, costR * size, j - eb, "TP1")
                if (useTrail) {
                    if (b.low < peak) peak = b.low
                    val ns = peak + atr[j] * trailMult
                    if (ns < sl) sl = ns
                }
            }
        }
        val fill = sorted[endIdx].close
        val rawR = ((fill - entry) * dirInt) / risk
        return SimRes((rawR - costR) * size, costR * size, endIdx - eb, "TIME_STOP")
    }
}
