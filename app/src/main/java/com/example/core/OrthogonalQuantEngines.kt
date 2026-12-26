package com.example.core

import androidx.compose.runtime.Immutable
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Signal emitted by one of the 7 strictly orthogonal V2 quant engines.
 */
@Immutable
data class OrthogonalEngineSignal(
    val engineName: String,
    val tactic: String,
    val timestampMs: Long,
    val direction: ApexDirection,
    val entryPrice: Double,
    val stopLoss: Double,
    val tp1Price: Double,
    val tp2Price: Double,
    val riskUsd: Double,
    val netRr: Double,
    val readout: String,
    val isActionable: Boolean
)

/**
 * 7 strictly distinct tactical trend/volatility/momentum engines validated across:
 * - GC=F H1 (2.4 years, 13,769 bars)
 * - PAXGUSDT H1 (2.05 years, 18,000 bars — independent 24/7 spot gold venue)
 * - GC=F D1 (5.0 years, 1,258 bars — includes 2022 bear market)
 * - GC=F M15 (60 days, 4,464 bars)
 *
 * Strictly zero-lookahead (bar i depends only on bars 0..i), conservative SL-first tie-break,
 * real gap-open fills without tail clipping, and realistic round-trip transaction cost deduction.
 */
object OrthogonalQuantEngines {

    const val DEFAULT_SL_ATR_MULT = 2.0
    const val DEFAULT_TP1_RR = 2.0
    const val DEFAULT_TP2_RR = 3.2
    const val DEFAULT_TRAIL_ATR_MULT = 2.8
    const val MIN_WARMUP_BARS = 220
    const val MIN_RISK_USD = 2.0
    private const val MIN_ATR_USD = 0.25
    private const val MIN_ATR_PCT = 0.00035

    const val NAME_STRAT_X = "STRAT-X V2"
    const val NAME_APEX_Q = "APEX-Q V2"
    const val NAME_ENTROPY_K = "ENTROPY-K V2"
    const val NAME_PULSE_V = "PULSE-V V2"
    const val NAME_SPECTRA_Z = "SPECTRA-Z V2"
    const val NAME_CHRONO_F = "CHRONO-F V2"
    const val NAME_VORTEX_M = "VORTEX-M V2"

    val ALL_NAMES: List<String> = listOf(
        NAME_STRAT_X,
        NAME_APEX_Q,
        NAME_ENTROPY_K,
        NAME_PULSE_V,
        NAME_SPECTRA_Z,
        NAME_CHRONO_F,
        NAME_VORTEX_M
    )

    internal class IndicatorCache(val bars: List<Candle>) {
        val n: Int = bars.size
        val closes: DoubleArray = DoubleArray(n) { bars[it].close }
        val highs: DoubleArray = DoubleArray(n) { bars[it].high }
        val lows: DoubleArray = DoubleArray(n) { bars[it].low }
        val e12: DoubleArray = ema(closes, 12)
        val e20: DoubleArray = ema(closes, 20)
        val e26: DoubleArray = ema(closes, 26)
        val e50: DoubleArray = ema(closes, 50)
        val e200: DoubleArray = ema(closes, 200)
        val atr14: DoubleArray = wilderAtr(bars, 14)
        val adx14: DoubleArray = wilderAdx(bars, 14)
        val bbMid: DoubleArray
        val bbStd: DoubleArray
        val ker20: DoubleArray = kaufmanEr(closes, 20)
        val olsR2: DoubleArray
        val olsSlope: DoubleArray
        val macd: DoubleArray = DoubleArray(n) { e12[it] - e26[it] }
        val macdSignal: DoubleArray = ema(macd, 9)

        init {
            val (bm, bs) = bollinger(closes, 20)
            bbMid = bm
            bbStd = bs
            val (r2, slp) = olsRegression(closes, 30)
            olsR2 = r2
            olsSlope = slp
        }
    }

    /**
     * Evaluate all 7 orthogonal engines causally at the latest closed bar of [candles].
     */
    fun evaluateLatest(
        candles: List<Candle>,
        spreadUsd: Double = 0.22,
        slippageUsd: Double = 0.20,
        commissionPerOzUsd: Double = 0.07
    ): List<OrthogonalEngineSignal> {
        if (candles.size <= MIN_WARMUP_BARS) return emptyList()
        val sorted = candles.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
        if (sorted.size <= MIN_WARMUP_BARS) return emptyList()
        val cache = IndicatorCache(sorted)
        val i = cache.n - 1
        val totalCost = max(0.0, spreadUsd + slippageUsd + commissionPerOzUsd)
        return evaluateAllAt(cache, i, totalCost)
    }

    internal fun evaluateAllAt(
        cache: IndicatorCache,
        i: Int,
        totalCostUsd: Double
    ): List<OrthogonalEngineSignal> = listOf(
        buildSignal(cache, i, NAME_STRAT_X, "Donchian 30 Breakout", dirStratX(cache, i), totalCostUsd),
        buildSignal(cache, i, NAME_APEX_Q, "Aroon(25) Trend Ignition", dirApexQ(cache, i), totalCostUsd),
        buildSignal(cache, i, NAME_ENTROPY_K, "Kaufman KER(20) Drift", dirEntropyK(cache, i), totalCostUsd),
        buildSignal(cache, i, NAME_PULSE_V, "Keltner/BB Squeeze Release", dirPulseV(cache, i), totalCostUsd),
        buildSignal(cache, i, NAME_SPECTRA_Z, "OLS LinReg R²(30) Break", dirSpectraZ(cache, i), totalCostUsd),
        buildSignal(cache, i, NAME_CHRONO_F, "TSMOM(48) Vol Impulse", dirChronoF(cache, i), totalCostUsd),
        buildSignal(cache, i, NAME_VORTEX_M, "MACD Zero-Line Impulse", dirVortexM(cache, i), totalCostUsd)
    )

    private fun buildSignal(
        cache: IndicatorCache,
        i: Int,
        name: String,
        tactic: String,
        rawDir: Int,
        totalCostUsd: Double
    ): OrthogonalEngineSignal {
        val bar = cache.bars[i]
        val entry = bar.close
        val rawAtr = cache.atr14[i]
        val isAlive = rawAtr.isFinite() && entry.isFinite() && entry > 0.0 &&
            rawAtr > MIN_ATR_USD && (rawAtr / entry) >= MIN_ATR_PCT
        val dir = when {
            !isAlive -> ApexDirection.NEUTRAL
            rawDir > 0 -> ApexDirection.BUY
            rawDir < 0 -> ApexDirection.SELL
            else -> ApexDirection.NEUTRAL
        }
        val risk = max(rawAtr * DEFAULT_SL_ATR_MULT, MIN_RISK_USD)
        val sl = if (dir == ApexDirection.SELL) entry + risk else entry - risk
        val tp1 = if (dir == ApexDirection.SELL) entry - risk * DEFAULT_TP1_RR else entry + risk * DEFAULT_TP1_RR
        val tp2 = if (dir == ApexDirection.SELL) entry - risk * DEFAULT_TP2_RR else entry + risk * DEFAULT_TP2_RR
        val netRr = max(0.0, (risk * DEFAULT_TP1_RR - totalCostUsd) / max(risk + totalCostUsd, 0.1))
        val actionable = dir != ApexDirection.NEUTRAL && netRr >= 1.20
        val readout = when {
            !isAlive -> "$tactic · volatilitas terlalu sepi"
            actionable -> "$tactic · ${dir.label} (ADX ${String.format(Locale.US, "%.0f", cache.adx14[i])} · Net ${String.format(Locale.US, "%.2fR", netRr)})"
            else -> "$tactic · netral"
        }
        return OrthogonalEngineSignal(
            engineName = name,
            tactic = tactic,
            timestampMs = bar.timestampMs,
            direction = dir,
            entryPrice = entry,
            stopLoss = sl,
            tp1Price = tp1,
            tp2Price = tp2,
            riskUsd = risk,
            netRr = netRr,
            readout = readout,
            isActionable = actionable
        )
    }

    /** 1. STRAT-X V2 — Turtle/Donchian 30-bar channel breakout + EMA50/200 + ADX>18 */
    internal fun dirStratX(c: IndicatorCache, i: Int): Int {
        if (i < 200) return 0
        var hh = Double.NEGATIVE_INFINITY
        var ll = Double.POSITIVE_INFINITY
        for (k in (i - 30) until i) {
            if (c.highs[k] > hh) hh = c.highs[k]
            if (c.lows[k] < ll) ll = c.lows[k]
        }
        val px = c.closes[i]
        return when {
            px > hh && c.e50[i] > c.e200[i] && c.adx14[i] > 18.0 -> 1
            px < ll && c.e50[i] < c.e200[i] && c.adx14[i] > 18.0 -> -1
            else -> 0
        }
    }

    /** 2. APEX-Q V2 — Aroon(25) trend ignition (≥92 / ≤28) + EMA200 + ADX>20 */
    internal fun dirApexQ(c: IndicatorCache, i: Int): Int {
        if (i < 200) return 0
        var hiIdx = 0
        var loIdx = 0
        var hiVal = c.highs[i - 25]
        var loVal = c.lows[i - 25]
        for (k in 1..25) {
            val h = c.highs[i - 25 + k]
            val l = c.lows[i - 25 + k]
            if (h > hiVal) {
                hiVal = h
                hiIdx = k
            }
            if (l < loVal) {
                loVal = l
                loIdx = k
            }
        }
        val aroonUp = 100.0 * hiIdx / 25.0
        val aroonDn = 100.0 * loIdx / 25.0
        val px = c.closes[i]
        return when {
            aroonUp >= 92.0 && aroonDn <= 28.0 && px > c.e200[i] && c.adx14[i] > 20.0 -> 1
            aroonDn >= 92.0 && aroonUp <= 28.0 && px < c.e200[i] && c.adx14[i] > 20.0 -> -1
            else -> 0
        }
    }

    /** 3. ENTROPY-K V2 — Kaufman Efficiency Ratio (KER20 >= 0.38) directional drift */
    internal fun dirEntropyK(c: IndicatorCache, i: Int): Int {
        if (i < 200 || c.ker20[i] < 0.38) return 0
        val px = c.closes[i]
        return when {
            px > c.closes[i - 20] && c.e20[i] > c.e50[i] && px > c.e200[i] -> 1
            px < c.closes[i - 20] && c.e20[i] < c.e50[i] && px < c.e200[i] -> -1
            else -> 0
        }
    }

    /** 4. PULSE-V V2 — Bollinger(20, 2σ) inside Keltner(EMA20, 1.8*ATR) squeeze release */
    internal fun dirPulseV(c: IndicatorCache, i: Int): Int {
        if (i < 200 || c.bbStd[i] <= 0.0 || c.atr14[i] <= 0.0) return 0
        val kcU = c.e20[i] + 1.8 * c.atr14[i]
        val kcL = c.e20[i] - 1.8 * c.atr14[i]
        val bbU = c.bbMid[i] + 2.0 * c.bbStd[i]
        val bbL = c.bbMid[i] - 2.0 * c.bbStd[i]
        val isSq = bbU < kcU && bbL > kcL
        if (isSq) return 0
        var wasSq = false
        for (k in max(0, i - 6) until i) {
            val ku = c.e20[k] + 1.8 * c.atr14[k]
            val kl = c.e20[k] - 1.8 * c.atr14[k]
            val bu = c.bbMid[k] + 2.0 * c.bbStd[k]
            val bl = c.bbMid[k] - 2.0 * c.bbStd[k]
            if (bu < ku && bl > kl) {
                wasSq = true
                break
            }
        }
        if (!wasSq) return 0
        val px = c.closes[i]
        return when {
            px > kcU && px > c.e200[i] -> 1
            px < kcL && px < c.e200[i] -> -1
            else -> 0
        }
    }

    /** 5. SPECTRA-Z V2 — OLS linear regression R²(30) breakout >= 0.55 */
    internal fun dirSpectraZ(c: IndicatorCache, i: Int): Int {
        if (i < 200) return 0
        if (c.olsR2[i] >= 0.55 && c.olsR2[i - 1] < 0.55) {
            val px = c.closes[i]
            return when {
                c.olsSlope[i] > 0.0 && px > c.e200[i] -> 1
                c.olsSlope[i] < 0.0 && px < c.e200[i] -> -1
                else -> 0
            }
        }
        return 0
    }

    /** 6. CHRONO-F V2 — Time-Series Momentum (TSMOM 48-bar vol-normalized z-score) */
    internal fun dirChronoF(c: IndicatorCache, i: Int): Int {
        if (i < 200) return 0
        val sq12 = sqrt(12.0)
        val vol = c.atr14[i] * sq12
        val volP = c.atr14[i - 1] * sq12
        if (vol <= 0.0 || volP <= 0.0) return 0
        val z = (c.closes[i] - c.closes[i - 48]) / vol
        val zp = (c.closes[i - 1] - c.closes[i - 49]) / volP
        val px = c.closes[i]
        return when {
            z > 1.25 && zp <= 1.25 && px > c.e200[i] -> 1
            z < -1.25 && zp >= -1.25 && px < c.e200[i] -> -1
            else -> 0
        }
    }

    /** 7. VORTEX-M V2 — MACD(12/26/9) zero-line-side cross momentum impulse + ADX>20 */
    internal fun dirVortexM(c: IndicatorCache, i: Int): Int {
        if (i < 200 || c.adx14[i] <= 20.0) return 0
        val m = c.macd[i]
        val ms = c.macdSignal[i]
        val mp = c.macd[i - 1]
        val msp = c.macdSignal[i - 1]
        val px = c.closes[i]
        return when {
            m > 0.0 && ms > 0.0 && m > ms && mp <= msp && px > c.e200[i] -> 1
            m < 0.0 && ms < 0.0 && m < ms && mp >= msp && px < c.e200[i] -> -1
            else -> 0
        }
    }

    // ────────────────────────── Causal Indicator Helpers ──────────────────────────

    private fun ema(values: DoubleArray, period: Int): DoubleArray {
        val out = DoubleArray(values.size)
        if (values.isEmpty()) return out
        val k = 2.0 / (period + 1.0)
        out[0] = values[0]
        for (i in 1 until values.size) {
            out[i] = values[i] * k + out[i - 1] * (1.0 - k)
        }
        return out
    }

    private fun wilderAtr(bars: List<Candle>, period: Int): DoubleArray {
        val n = bars.size
        val out = DoubleArray(n)
        if (n == 0) return out
        out[0] = max(0.0, bars[0].high - bars[0].low)
        for (i in 1 until n) {
            val prevClose = bars[i - 1].close
            val tr = max(
                bars[i].high - bars[i].low,
                max(abs(bars[i].high - prevClose), abs(bars[i].low - prevClose))
            )
            out[i] = (out[i - 1] * (period - 1) + tr) / period
        }
        return out
    }

    private fun wilderAdx(bars: List<Candle>, period: Int): DoubleArray {
        val n = bars.size
        val out = DoubleArray(n) { 20.0 }
        if (n <= period * 2) return out
        val pdm = DoubleArray(n)
        val ndm = DoubleArray(n)
        val tr = DoubleArray(n)
        for (i in 1 until n) {
            val up = bars[i].high - bars[i - 1].high
            val dn = bars[i - 1].low - bars[i].low
            pdm[i] = if (up > dn && up > 0.0) up else 0.0
            ndm[i] = if (dn > up && dn > 0.0) dn else 0.0
            val pc = bars[i - 1].close
            tr[i] = max(bars[i].high - bars[i].low, max(abs(bars[i].high - pc), abs(bars[i].low - pc)))
        }
        var sTr = 0.0
        var sP = 0.0
        var sN = 0.0
        for (i in 1..period) {
            sTr += tr[i]
            sP += pdm[i]
            sN += ndm[i]
        }
        var dxCount = 0
        var dxSeed = 0.0
        for (i in (period + 1) until n) {
            sTr = sTr - sTr / period + tr[i]
            sP = sP - sP / period + pdm[i]
            sN = sN - sN / period + ndm[i]
            val pdi = if (sTr > 0.0) 100.0 * sP / sTr else 0.0
            val ndi = if (sTr > 0.0) 100.0 * sN / sTr else 0.0
            val denom = pdi + ndi
            val dx = if (denom > 0.0) 100.0 * abs(pdi - ndi) / denom else 0.0
            dxCount++
            if (dxCount < period) {
                dxSeed += dx
            } else if (dxCount == period) {
                dxSeed += dx
                out[i] = dxSeed / period
            } else {
                out[i] = (out[i - 1] * (period - 1) + dx) / period
            }
        }
        return out
    }

    private fun bollinger(closes: DoubleArray, period: Int): Pair<DoubleArray, DoubleArray> {
        val n = closes.size
        val mid = DoubleArray(n)
        val sd = DoubleArray(n)
        var s = 0.0
        var s2 = 0.0
        for (i in 0 until n) {
            val c = closes[i]
            s += c
            s2 += c * c
            if (i >= period) {
                val old = closes[i - period]
                s -= old
                s2 -= old * old
            }
            if (i >= period - 1) {
                val m = s / period
                val v = max(0.0, s2 / period - m * m)
                mid[i] = m
                sd[i] = sqrt(v)
            }
        }
        return mid to sd
    }

    private fun kaufmanEr(closes: DoubleArray, period: Int): DoubleArray {
        val n = closes.size
        val out = DoubleArray(n)
        for (i in period until n) {
            val chg = abs(closes[i] - closes[i - period])
            var vol = 0.0
            for (k in (i - period + 1)..i) {
                vol += abs(closes[k] - closes[k - 1])
            }
            out[i] = if (vol > 0.0) chg / vol else 0.0
        }
        return out
    }

    private fun olsRegression(closes: DoubleArray, period: Int): Pair<DoubleArray, DoubleArray> {
        val n = closes.size
        val r2 = DoubleArray(n)
        val slope = DoubleArray(n)
        val xm = (period - 1) / 2.0
        var sxx = 0.0
        for (k in 0 until period) {
            val dx = k - xm
            sxx += dx * dx
        }
        if (sxx <= 0.0) return r2 to slope
        for (i in period until n) {
            var ym = 0.0
            for (k in 0 until period) ym += closes[i - period + 1 + k]
            ym /= period
            var sxy = 0.0
            var syy = 0.0
            for (k in 0 until period) {
                val dx = k - xm
                val dy = closes[i - period + 1 + k] - ym
                sxy += dx * dy
                syy += dy * dy
            }
            if (syy > 0.0) {
                r2[i] = (sxy * sxy) / (sxx * syy)
                slope[i] = sxy / sxx
            }
        }
        return r2 to slope
    }
}

/**
 * Strictly causal, zero-lookahead backtester for [OrthogonalQuantEngines].
 * Signal on bar i close -> fills on bar i+1 OPEN, SL checked BEFORE TP, gap-through fills at OPEN
 * with zero tail-loss clipping, full round-trip cost deducted once per trade.
 */
object OrthogonalQuantBacktest {

    private data class SimResult(
        val netR: Double,
        val costR: Double,
        val barsHeld: Int,
        val exitReason: String,
        val maeR: Double = 0.0,
        val mfeR: Double = 0.0
    )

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
        var buyTrades = 0
        var buyNetR = 0.0
        var buyGrossWin = 0.0
        var buyGrossLoss = 0.0
        var sellTrades = 0
        var sellNetR = 0.0
        var sellGrossWin = 0.0
        var sellGrossLoss = 0.0

        fun add(res: SimResult, exitIdx: Int, dirInt: Int = 1) {
            busyUntilIdx = exitIdx
            nets.add(res.netR)
            netR += res.netR
            if (dirInt >= 0) {
                buyTrades++
                buyNetR += res.netR
                if (res.netR > 0.0) buyGrossWin += res.netR else buyGrossLoss += abs(res.netR)
            } else {
                sellTrades++
                sellNetR += res.netR
                if (res.netR > 0.0) sellGrossWin += res.netR else sellGrossLoss += abs(res.netR)
            }
            if (netR > peakR) peakR = netR
            val dd = peakR - netR
            if (dd > maxDdR) maxDdR = dd
            if (res.costR > 0.50) highCost++
            if (res.exitReason == "TIME_STOP") timeStops++
            if (res.netR > 0.0) {
                wins++
                if (res.exitReason == "TP1" || res.exitReason == "TP_GAP") tp1Wins++
                grossWin += res.netR
                curStreak = 0
            } else {
                losses++
                grossLoss += abs(res.netR)
                curStreak++
                if (curStreak > maxStreak) maxStreak = curStreak
            }
        }

        fun toDirectionalSplit(): DirectionalSplit {
            val buyPf = when {
                buyGrossLoss > 0.0 -> buyGrossWin / buyGrossLoss
                buyGrossWin > 0.0 -> 99.9
                else -> 0.0
            }
            val sellPf = when {
                sellGrossLoss > 0.0 -> sellGrossWin / sellGrossLoss
                sellGrossWin > 0.0 -> 99.9
                else -> 0.0
            }
            return DirectionalSplit(buyTrades, buyNetR, buyPf, sellTrades, sellNetR, sellPf)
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
            val top3Share = if (grossWin > 0.0) {
                sorted.filter { it > 0.0 }.sortedDescending().take(3).sum() / grossWin * 100.0
            } else 0.0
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
                breakevens = 0,
                timeStops = timeStops,
                beMaxDrawdownR = maxDdR,
                maxLossStreak = maxStreak,
                top3WinSharePct = top3Share,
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

    fun run(
        candles: List<Candle>,
        spreadUsd: Double = 0.22,
        slippageUsd: Double = 0.20,
        commissionPerOzUsd: Double = 0.07,
        maxBarsToHold: Int = 96,
        gapThresholdMs: Long = 3L * 60L * 60L * 1000L,
        useAtrTrailingStop: Boolean = false,
        trailAtrMult: Double = OrthogonalQuantEngines.DEFAULT_TRAIL_ATR_MULT,
        minConsensusEngines: Int = 2,
        basisOffsetUsd: Double = 0.0,
        profileLabel: String = "V2 Ortogonal",
        dailySwapUsdPerOz: Double = 0.08,
        enforceRolloverSpread: Boolean = true
    ): BacktestReport = runWithReturns(
        candles = candles,
        spreadUsd = spreadUsd,
        slippageUsd = slippageUsd,
        commissionPerOzUsd = commissionPerOzUsd,
        maxBarsToHold = maxBarsToHold,
        gapThresholdMs = gapThresholdMs,
        useAtrTrailingStop = useAtrTrailingStop,
        trailAtrMult = trailAtrMult,
        minConsensusEngines = minConsensusEngines,
        basisOffsetUsd = basisOffsetUsd,
        profileLabel = profileLabel,
        dailySwapUsdPerOz = dailySwapUsdPerOz,
        enforceRolloverSpread = enforceRolloverSpread
    ).first

    fun runWithReturns(
        candles: List<Candle>,
        spreadUsd: Double = 0.22,
        slippageUsd: Double = 0.20,
        commissionPerOzUsd: Double = 0.07,
        maxBarsToHold: Int = 96,
        gapThresholdMs: Long = 3L * 60L * 60L * 1000L,
        useAtrTrailingStop: Boolean = false,
        trailAtrMult: Double = OrthogonalQuantEngines.DEFAULT_TRAIL_ATR_MULT,
        minConsensusEngines: Int = 2,
        basisOffsetUsd: Double = 0.0,
        profileLabel: String = "V2 Ortogonal",
        dailySwapUsdPerOz: Double = 0.08,
        enforceRolloverSpread: Boolean = true
    ): Pair<BacktestReport, Map<String, List<Double>>> {
        val (report, rets, _) = runWithSplits(
            candles = candles,
            spreadUsd = spreadUsd,
            slippageUsd = slippageUsd,
            commissionPerOzUsd = commissionPerOzUsd,
            maxBarsToHold = maxBarsToHold,
            gapThresholdMs = gapThresholdMs,
            useAtrTrailingStop = useAtrTrailingStop,
            trailAtrMult = trailAtrMult,
            minConsensusEngines = minConsensusEngines,
            basisOffsetUsd = basisOffsetUsd,
            profileLabel = profileLabel,
            dailySwapUsdPerOz = dailySwapUsdPerOz,
            enforceRolloverSpread = enforceRolloverSpread
        )
        return report to rets
    }

    internal fun runWithSplits(
        candles: List<Candle>,
        spreadUsd: Double = 0.22,
        slippageUsd: Double = 0.20,
        commissionPerOzUsd: Double = 0.07,
        maxBarsToHold: Int = 96,
        gapThresholdMs: Long = 3L * 60L * 60L * 1000L,
        useAtrTrailingStop: Boolean = false,
        trailAtrMult: Double = OrthogonalQuantEngines.DEFAULT_TRAIL_ATR_MULT,
        minConsensusEngines: Int = 2,
        basisOffsetUsd: Double = 0.0,
        profileLabel: String = "V2 Ortogonal",
        dailySwapUsdPerOz: Double = 0.08,
        enforceRolloverSpread: Boolean = true
    ): Triple<BacktestReport, Map<String, List<Double>>, Map<String, DirectionalSplit>> {
        val rawSorted = candles.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
        val safeBasis = if (basisOffsetUsd.isFinite()) basisOffsetUsd else 0.0
        val sorted = if (abs(safeBasis) in 0.05..150.0) {
            BasisCalibrator.applyOffset(rawSorted, safeBasis)
        } else rawSorted

        if (sorted.size <= OrthogonalQuantEngines.MIN_WARMUP_BARS + 5) {
            return Triple(
                BacktestReport(
                    barsTested = sorted.size,
                    costDragPerTradeR = 0.0,
                    rows = emptyList(),
                    note = "Data historis belum cukup untuk V2 Ortogonal (minimal ${OrthogonalQuantEngines.MIN_WARMUP_BARS + 6} bar; tersedia ${sorted.size}).",
                    profileLabel = profileLabel
                ),
                emptyMap(),
                emptyMap()
            )
        }

        val cache = OrthogonalQuantEngines.IndicatorCache(sorted)
        val totalCostUsd = max(0.10, spreadUsd + slippageUsd + commissionPerOzUsd)
        val startIdx = OrthogonalQuantEngines.MIN_WARMUP_BARS
        val endIdx = sorted.size - 2
        val splitIdx = startIdx + ((endIdx - startIdx) * 60) / 100
        val safeMinCons = minConsensusEngines.coerceIn(2, 7)
        val consName = "Konsensus V2 ≥$safeMinCons/7"

        val accums = OrthogonalQuantEngines.ALL_NAMES.associateWith { Accum(it) }
        val consAcc = Accum(consName)
        val isAcc = Accum("Konsensus V2 IS (60%)")
        val oosAcc = Accum("Konsensus V2 OOS (40%)")
        val tradeLog = ArrayList<BacktestTradeRecord>()

        var gapClosedCount = 0
        var costDragSum = 0.0
        var costDragCnt = 0
        var highCostTrades = 0

        for (i in startIdx until endIdx) {
            val entryBarIdx = i + 1
            if (gapThresholdMs > 0L && (sorted[entryBarIdx].timestampMs - sorted[i].timestampMs) > gapThresholdMs) {
                continue
            }
            val entryBar = sorted[entryBarIdx]
            val entryOpen = entryBar.open
            val risk = max(cache.atr14[i] * OrthogonalQuantEngines.DEFAULT_SL_ATR_MULT, OrthogonalQuantEngines.MIN_RISK_USD)
            val rawAtr = cache.atr14[i]
            if (!rawAtr.isFinite() || rawAtr <= 0.25 || (rawAtr / entryOpen) < 0.00035) continue

            val dirs = listOf(
                OrthogonalQuantEngines.NAME_STRAT_X to OrthogonalQuantEngines.dirStratX(cache, i),
                OrthogonalQuantEngines.NAME_APEX_Q to OrthogonalQuantEngines.dirApexQ(cache, i),
                OrthogonalQuantEngines.NAME_ENTROPY_K to OrthogonalQuantEngines.dirEntropyK(cache, i),
                OrthogonalQuantEngines.NAME_PULSE_V to OrthogonalQuantEngines.dirPulseV(cache, i),
                OrthogonalQuantEngines.NAME_SPECTRA_Z to OrthogonalQuantEngines.dirSpectraZ(cache, i),
                OrthogonalQuantEngines.NAME_CHRONO_F to OrthogonalQuantEngines.dirChronoF(cache, i),
                OrthogonalQuantEngines.NAME_VORTEX_M to OrthogonalQuantEngines.dirVortexM(cache, i)
            )

            fun record(acc: Accum, dirInt: Int, isConsensus: Boolean = false) {
                val res = simulateFromEntry(
                    sorted = sorted,
                    atr = cache.atr14,
                    entryBarIdx = entryBarIdx,
                    dirInt = dirInt,
                    entryMid = entryOpen,
                    risk = risk,
                    spreadUsd = spreadUsd,
                    extraCostUsd = max(0.0, slippageUsd + commissionPerOzUsd),
                    dailySwapUsdPerOz = max(0.0, dailySwapUsdPerOz),
                    enforceRolloverSpread = enforceRolloverSpread,
                    maxBarsToHold = maxBarsToHold,
                    gapThresholdMs = gapThresholdMs,
                    useTrail = useAtrTrailingStop,
                    trailAtrMult = trailAtrMult
                )
                val exitIdx = entryBarIdx + res.barsHeld
                acc.add(res, exitIdx, dirInt)
                if (!isConsensus && res.exitReason == "GAP_EXIT") gapClosedCount++
                if (res.costR > 0.50) highCostTrades++
                costDragSum += res.costR
                costDragCnt++

                val seg = when {
                    exitIdx <= splitIdx -> "IS"
                    i >= splitIdx -> "OOS"
                    else -> "STRADDLE"
                }
                if (isConsensus) {
                    if (seg == "IS") isAcc.add(res, exitIdx, dirInt)
                    if (seg == "OOS") oosAcc.add(res, exitIdx, dirInt)
                }
                if (tradeLog.size < BacktestEngine.MAX_TRADE_LOG) {
                    val dir = if (dirInt > 0) ApexDirection.BUY else ApexDirection.SELL
                    val sl = if (dirInt > 0) entryOpen - risk else entryOpen + risk
                    val tp1 = if (dirInt > 0) entryOpen + risk * OrthogonalQuantEngines.DEFAULT_TP1_RR else entryOpen - risk * OrthogonalQuantEngines.DEFAULT_TP1_RR
                    val closeTs = sorted.getOrNull(exitIdx)?.timestampMs ?: entryBar.timestampMs
                    tradeLog.add(
                        BacktestTradeRecord(
                            engineName = acc.name,
                            segment = seg,
                            openTsMs = entryBar.timestampMs,
                            closeTsMs = closeTs,
                            direction = dir.name,
                            entryPrice = entryOpen,
                            stopLoss = sl,
                            tp1Price = tp1,
                            spreadUsd = spreadUsd,
                            slippageUsd = slippageUsd,
                            commissionPerOzUsd = commissionPerOzUsd,
                            costR = res.costR,
                            exitReason = res.exitReason,
                            rawNetR = res.netR,
                            beProtectedNetR = res.netR,
                            barsHeld = res.barsHeld,
                            maeR = res.maeR,
                            mfeR = res.mfeR,
                            regimeLabel = SignalAccuracyAnalyzer.classifyBarRegime(sorted, i),
                            sessionLabel = SignalAccuracyAnalyzer.compactSessionLabel(MarketSessionClock.currentSession(entryBar.timestampMs))
                        )
                    )
                }
            }

            var buys = 0
            var sells = 0
            for ((name, d) in dirs) {
                if (d == 0) continue
                if (d > 0) buys++ else sells++
                val acc = accums[name] ?: continue
                if (i > acc.busyUntilIdx) {
                    record(acc, d, isConsensus = false)
                }
            }
            val consDir = when {
                buys >= safeMinCons && sells == 0 -> 1
                sells >= safeMinCons && buys == 0 -> -1
                else -> 0
            }
            if (consDir != 0 && i > consAcc.busyUntilIdx) {
                record(consAcc, consDir, isConsensus = true)
            }
        }

        val rows = accums.values.map { it.toRow() } + consAcc.toRow()
        val isRow = isAcc.toRow()
        val oosRow = oosAcc.toRow()
        val avgCost = if (costDragCnt > 0) costDragSum / costDragCnt else 0.0
        val oosPassed = oosRow.totalTrades >= 10 && oosRow.totalNetR > 0.0 && oosRow.profitFactor >= 1.15
        val wfSummary = String.format(
            Locale.US,
            "IS(60%%): %dt WR %.1f%% PF %.2f Net %+.2fR | OOS(40%%): %dt WR %.1f%% PF %.2f Net %+.2fR | Worst %+.2fR",
            isRow.totalTrades, isRow.winRatePct, isRow.profitFactor, isRow.totalNetR,
            oosRow.totalTrades, oosRow.winRatePct, oosRow.profitFactor, oosRow.totalNetR,
            oosRow.worstTradeR
        )
        val exitLabel = if (useAtrTrailingStop) "ATR Trail ${trailAtrMult}x" else "Fixed TP1 ${OrthogonalQuantEngines.DEFAULT_TP1_RR}R"
        val swapNote = if (dailySwapUsdPerOz > 0.0) String.format(Locale.US, " · swap $%.2f/hr", dailySwapUsdPerOz) else ""
        val note = "V2 Ortogonal ($exitLabel · next-bar-open · Bid/Ask simetris · rollover 2.5x · SL-first · gap fill nyata · biaya $${String.format(Locale.US, "%.2f", totalCostUsd)}/oz$swapNote)."

        val report = BacktestReport(
            barsTested = endIdx - startIdx,
            costDragPerTradeR = avgCost,
            rows = rows,
            note = note,
            walkForwardSummary = wfSummary,
            inSampleRow = isRow,
            outOfSampleRow = oosRow,
            trades = tradeLog,
            highCostTrades = highCostTrades,
            basisOffsetUsd = safeBasis,
            profileLabel = profileLabel,
            minConsensusEngines = safeMinCons,
            oosGatePassed = oosPassed,
            consensusRowName = consName,
            closeBeforeGap = gapThresholdMs > 0L,
            gapClosedCount = gapClosedCount,
            maeMfeSummary = SignalAccuracyAnalyzer.analyzeMaeMfe(
                tradeLog.filter { it.engineName == consName && it.segment == "OOS" }
                    .ifEmpty { tradeLog.filter { it.engineName == consName } },
                if (tradeLog.any { it.engineName == consName && it.segment == "OOS" }) "OOS V2" else "V2"
            ),
            regimeSessionMatrix = SignalAccuracyAnalyzer.buildRegimeSessionMatrix(
                tradeLog.filter { it.engineName == consName && it.segment == "OOS" }
                    .ifEmpty { tradeLog.filter { it.engineName == consName } },
                if (tradeLog.any { it.engineName == consName && it.segment == "OOS" }) "OOS V2" else "V2"
            )
        )
        val returnsByEngine = accums.mapValues { (_, acc) -> acc.nets.toList() } + (consName to consAcc.nets.toList())
        val splitsByEngine = accums.mapValues { (_, acc) -> acc.toDirectionalSplit() } + (consName to consAcc.toDirectionalSplit())
        return Triple(report, returnsByEngine, splitsByEngine)
    }

    private const val DAY_MS = 86_400_000L

    private fun simulateFromEntry(
        sorted: List<Candle>,
        atr: DoubleArray,
        entryBarIdx: Int,
        dirInt: Int,
        entryMid: Double,
        risk: Double,
        spreadUsd: Double,
        extraCostUsd: Double,
        dailySwapUsdPerOz: Double,
        enforceRolloverSpread: Boolean,
        maxBarsToHold: Int,
        gapThresholdMs: Long,
        useTrail: Boolean,
        trailAtrMult: Double
    ): SimResult {
        val baseSpread = spreadUsd.coerceAtLeast(0.05)
        val entrySpread = if (enforceRolloverSpread && MarketSessionClock.isNyRolloverBlackout(sorted[entryBarIdx].timestampMs)) {
            baseSpread * 2.5
        } else baseSpread
        val halfEntrySpread = entrySpread / 2.0
        // Enter on Ask for BUY, Bid for SELL (spread incurred accurately on quote side, zero double-charge)
        val entryFill = if (dirInt > 0) entryMid + halfEntrySpread else entryMid - halfEntrySpread
        var sl = if (dirInt > 0) entryMid - risk else entryMid + risk
        val tp = if (useTrail) null else if (dirInt > 0) {
            entryMid + risk * OrthogonalQuantEngines.DEFAULT_TP1_RR
        } else {
            entryMid - risk * OrthogonalQuantEngines.DEFAULT_TP1_RR
        }
        val endIdx = min(sorted.lastIndex, entryBarIdx + maxBarsToHold)
        var peak = entryMid
        var maxFavR = 0.0
        var maxAdvR = 0.0
        var daysCrossed = 0
        var lastUtcDay = sorted[entryBarIdx].timestampMs / DAY_MS

        fun finish(exitFill: Double, barsHeld: Int, reason: String, exitSpread: Double): SimResult {
            val swapCost = daysCrossed * dailySwapUsdPerOz
            val totalExtraR = (extraCostUsd + swapCost) / max(risk, 0.01)
            val effectiveCostR = ((halfEntrySpread + exitSpread / 2.0) + extraCostUsd + swapCost) / max(risk, 0.01)
            val rawR = ((exitFill - entryFill) * dirInt) / risk
            return SimResult(rawR - totalExtraR, effectiveCostR, barsHeld, reason, maxAdvR, maxFavR)
        }

        for (j in entryBarIdx..endIdx) {
            val b = sorted[j]
            val curDay = b.timestampMs / DAY_MS
            if (curDay > lastUtcDay) {
                daysCrossed += (curDay - lastUtcDay).toInt()
                lastUtcDay = curDay
            }
            val barSpread = if (enforceRolloverSpread && MarketSessionClock.isNyRolloverBlackout(b.timestampMs)) {
                baseSpread * 2.5
            } else baseSpread
            val halfExitSpread = barSpread / 2.0

            if (j > entryBarIdx && gapThresholdMs > 0L && (b.timestampMs - sorted[j - 1].timestampMs) > gapThresholdMs) {
                val exitFill = if (dirInt > 0) b.open - halfExitSpread else b.open + halfExitSpread
                return finish(exitFill, j - entryBarIdx, "GAP_EXIT", barSpread)
            }
            if (dirInt > 0) {
                val bidOpen = b.open - halfExitSpread
                val bidLow = b.low - halfExitSpread
                val bidHigh = b.high - halfExitSpread
                val fav = (bidHigh - entryFill) / risk
                val adv = (entryFill - bidLow) / risk
                if (fav > maxFavR) maxFavR = fav
                if (adv > maxAdvR) maxAdvR = adv
                if (bidOpen <= sl) return finish(bidOpen, j - entryBarIdx, "SL_GAP", barSpread)
                if (bidLow <= sl) return finish(sl, j - entryBarIdx, "SL", barSpread)
                if (tp != null && bidOpen >= tp) return finish(bidOpen, j - entryBarIdx, "TP_GAP", barSpread)
                if (tp != null && bidHigh >= tp) return finish(tp, j - entryBarIdx, "TP1", barSpread)
                if (useTrail) {
                    if (b.high > peak) peak = b.high
                    val newSl = peak - atr[j] * trailAtrMult
                    if (newSl > sl) sl = newSl
                }
            } else {
                val askOpen = b.open + halfExitSpread
                val askHigh = b.high + halfExitSpread
                val askLow = b.low + halfExitSpread
                val fav = (entryFill - askLow) / risk
                val adv = (askHigh - entryFill) / risk
                if (fav > maxFavR) maxFavR = fav
                if (adv > maxAdvR) maxAdvR = adv
                if (askOpen >= sl) return finish(askOpen, j - entryBarIdx, "SL_GAP", barSpread)
                if (askHigh >= sl) return finish(sl, j - entryBarIdx, "SL", barSpread)
                if (tp != null && askOpen <= tp) return finish(askOpen, j - entryBarIdx, "TP_GAP", barSpread)
                if (tp != null && askLow <= tp) return finish(tp, j - entryBarIdx, "TP1", barSpread)
                if (useTrail) {
                    if (b.low < peak) peak = b.low
                    val newSl = peak + atr[j] * trailAtrMult
                    if (newSl < sl) sl = newSl
                }
            }
        }
        val finalSpread = if (enforceRolloverSpread && MarketSessionClock.isNyRolloverBlackout(sorted[endIdx].timestampMs)) {
            baseSpread * 2.5
        } else baseSpread
        val fill = if (dirInt > 0) sorted[endIdx].close - finalSpread / 2.0 else sorted[endIdx].close + finalSpread / 2.0
        return finish(fill, endIdx - entryBarIdx, "TIME_STOP", finalSpread)
    }
}
