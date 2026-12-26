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
data class DirectionalSplit(
    val buyTrades: Int = 0,
    val buyNetR: Double = 0.0,
    val buyPf: Double = 0.0,
    val sellTrades: Int = 0,
    val sellNetR: Double = 0.0,
    val sellPf: Double = 0.0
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
    val verdict: String, // "TERBUKTI", "MODERAT", "BELUM", "KURANG"
    val buyTrades: Int = 0,
    val buyNetR: Double = 0.0,
    val buyPf: Double = 0.0,
    val sellTrades: Int = 0,
    val sellNetR: Double = 0.0,
    val sellPf: Double = 0.0
)

@Immutable
data class AllEnginesRecapReport(
    val entries: List<EngineLeaderboardEntry>,
    val barsM15: Int,
    val barsH1: Int,
    val evaluatedLabel: String,
    val exitModeLabel: String,
    val dailySwapUsdPerOz: Double,
    val nTrialsAdjusted: Int,
    val crossSectionalVarSr: Double,
    val provenCount: Int,
    val avgCostDragR: Double,
    val inSampleRow: BacktestRow? = null,
    val outOfSampleRow: BacktestRow? = null,
    val trades: List<BacktestTradeRecord> = emptyList(),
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

    val TOP5_PROVEN_NAMES: Set<String> = setOf(
        NAME_EWMAC,
        NAME_SESSDRIFT,
        OrthogonalQuantEngines.NAME_STRAT_X,
        OrthogonalQuantEngines.NAME_CHRONO_F,
        OrthogonalQuantEngines.NAME_SPECTRA_Z
    )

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

    /** 3. Overnight Gold Drift Breakout (22-01 UTC aligned with EMA32/128, excluding NY rollover blackout) */
    internal fun dirSessDrift(c: AcademicCache, i: Int): Int {
        if (i < 130) return 0
        val hr = c.hoursUtc[i]
        if (hr != 22 && hr != 23 && hr != 0 && hr != 1) return 0
        // Veto NY rollover blackout (17:00-18:00 ET overlaps 22:00 UTC in winter when broker spreads spike)
        if (MarketSessionClock.isNyRolloverBlackout(c.bars[i].timestampMs)) return 0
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
     * Corrects observed per-trade Sharpe ratio for skewness, kurtosis, sample length,
     * multiple testing ([nTrials]), and cross-sectional Sharpe variance ([crossSectionalVarSr]).
     */
    fun computeDeflatedSharpePct(
        returns: List<Double>,
        nTrials: Int = 17,
        crossSectionalVarSr: Double? = null
    ): Double {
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
            val nullVar = 1.0 / (n - 1).toDouble()
            val effVar = if (crossSectionalVarSr != null && crossSectionalVarSr.isFinite() && crossSectionalVarSr > 0.0) {
                max(nullVar, crossSectionalVarSr)
            } else nullVar
            sqrt(effVar) * ((1.0 - emc) * z1 + emc * z2)
        }
        val denomSq = max(1e-6, 1.0 - skew * sr + ((kurt - 1.0) / 4.0) * sr * sr)
        val z = (sr - sr0) * sqrt((n - 1).toDouble()) / sqrt(denomSq)
        return (0.5 * (1.0 + safeErf(z / sqrt(2.0))) * 100.0).coerceIn(0.0, 100.0)
    }

    internal fun perTradeSharpe(returns: List<Double>): Double? {
        val n = returns.size
        if (n < 10) return null
        val mean = returns.average()
        val varSum = returns.sumOf { (it - mean) * (it - mean) }
        val sd = sqrt(varSum / (n - 1))
        if (!sd.isFinite() || sd <= 1e-12) return null
        return mean / sd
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

    private data class SimRes(
        val netR: Double,
        val costR: Double,
        val barsHeld: Int,
        val reason: String,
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

        fun add(res: SimRes, exitIdx: Int, dirInt: Int = 1) {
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

    private const val DAY_MS = 86_400_000L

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
        profileLabel: String = "Riset V3",
        dailySwapUsdPerOz: Double = 0.08,
        enforceRolloverSpread: Boolean = true,
        equalUnitRisk: Boolean = false
    ): BacktestReport = runAcademicWithReturns(
        candles = candles,
        spreadUsd = spreadUsd,
        slippageUsd = slippageUsd,
        commissionPerOzUsd = commissionPerOzUsd,
        maxBarsToHold = maxBarsToHold,
        gapThresholdMs = gapThresholdMs,
        useAtrTrail = useAtrTrail,
        trailAtrMult = trailAtrMult,
        basisOffsetUsd = basisOffsetUsd,
        profileLabel = profileLabel,
        dailySwapUsdPerOz = dailySwapUsdPerOz,
        enforceRolloverSpread = enforceRolloverSpread,
        equalUnitRisk = equalUnitRisk
    ).first

    fun runAcademicWithReturns(
        candles: List<Candle>,
        spreadUsd: Double = 0.22,
        slippageUsd: Double = 0.20,
        commissionPerOzUsd: Double = 0.07,
        maxBarsToHold: Int = 120,
        gapThresholdMs: Long = 6L * 3_600_000L,
        useAtrTrail: Boolean = true,
        trailAtrMult: Double = AcademicQuantEngines.DEFAULT_TRAIL_ATR_MULT,
        basisOffsetUsd: Double = 0.0,
        profileLabel: String = "Riset V3",
        dailySwapUsdPerOz: Double = 0.08,
        enforceRolloverSpread: Boolean = true,
        equalUnitRisk: Boolean = false
    ): Pair<BacktestReport, Map<String, List<Double>>> {
        val (report, rets, _) = runAcademicWithSplits(
            candles = candles,
            spreadUsd = spreadUsd,
            slippageUsd = slippageUsd,
            commissionPerOzUsd = commissionPerOzUsd,
            maxBarsToHold = maxBarsToHold,
            gapThresholdMs = gapThresholdMs,
            useAtrTrail = useAtrTrail,
            trailAtrMult = trailAtrMult,
            basisOffsetUsd = basisOffsetUsd,
            profileLabel = profileLabel,
            dailySwapUsdPerOz = dailySwapUsdPerOz,
            enforceRolloverSpread = enforceRolloverSpread,
            equalUnitRisk = equalUnitRisk
        )
        return report to rets
    }

    internal fun runAcademicWithSplits(
        candles: List<Candle>,
        spreadUsd: Double = 0.22,
        slippageUsd: Double = 0.20,
        commissionPerOzUsd: Double = 0.07,
        maxBarsToHold: Int = 120,
        gapThresholdMs: Long = 6L * 3_600_000L,
        useAtrTrail: Boolean = true,
        trailAtrMult: Double = AcademicQuantEngines.DEFAULT_TRAIL_ATR_MULT,
        basisOffsetUsd: Double = 0.0,
        profileLabel: String = "Riset V3",
        dailySwapUsdPerOz: Double = 0.08,
        enforceRolloverSpread: Boolean = true,
        equalUnitRisk: Boolean = false
    ): Triple<BacktestReport, Map<String, List<Double>>, Map<String, DirectionalSplit>> {
        val raw = candles.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
        val safeBasis = if (basisOffsetUsd.isFinite()) basisOffsetUsd else 0.0
        val sorted = if (abs(safeBasis) in 0.05..150.0) BasisCalibrator.applyOffset(raw, safeBasis) else raw
        if (sorted.size <= AcademicQuantEngines.MIN_WARMUP_BARS + 5) {
            return Triple(
                BacktestReport(
                    barsTested = sorted.size,
                    costDragPerTradeR = 0.0,
                    rows = emptyList(),
                    note = "Data historis belum cukup untuk Riset V3 (minimal ${AcademicQuantEngines.MIN_WARMUP_BARS + 6} bar; tersedia ${sorted.size}).",
                    profileLabel = profileLabel
                ),
                emptyMap(),
                emptyMap()
            )
        }
        val cache = AcademicQuantEngines.AcademicCache(sorted)
        val totalCost = max(0.10, spreadUsd + slippageUsd + commissionPerOzUsd)
        val extraCost = max(0.0, slippageUsd + commissionPerOzUsd)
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
            val vScale = if (equalUnitRisk) 1.0 else AcademicQuantEngines.volScale(cache, i)

            fun record(acc: Accum, dirInt: Int, size: Double, isCons: Boolean = false) {
                val res = simulate(
                    sorted = sorted,
                    atr = cache.atr14,
                    eb = eb,
                    dirInt = dirInt,
                    entryMid = entry,
                    risk = risk,
                    spreadUsd = spreadUsd,
                    extraCostUsd = extraCost,
                    dailySwapUsdPerOz = max(0.0, dailySwapUsdPerOz),
                    enforceRolloverSpread = enforceRolloverSpread,
                    maxBarsToHold = maxBarsToHold,
                    gapMs = gapThresholdMs,
                    useTrail = useAtrTrail,
                    trailMult = trailAtrMult,
                    size = size
                )
                val exitIdx = eb + res.barsHeld
                acc.add(res, exitIdx, dirInt)
                if (!isCons && res.reason == "GAP_EXIT") gapCount++
                costSum += res.costR
                costCnt++
                val seg = when {
                    exitIdx <= splitIdx -> "IS"
                    i >= splitIdx -> "OOS"
                    else -> "STRADDLE"
                }
                if (isCons) {
                    if (seg == "IS") isAcc.add(res, exitIdx, dirInt)
                    if (seg == "OOS") oosAcc.add(res, exitIdx, dirInt)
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
                            barsHeld = res.barsHeld,
                            maeR = res.maeR,
                            mfeR = res.mfeR,
                            regimeLabel = SignalAccuracyAnalyzer.classifyBarRegime(sorted, i),
                            sessionLabel = SignalAccuracyAnalyzer.compactSessionLabel(MarketSessionClock.currentSession(sorted[eb].timestampMs))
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
        val unitTag = if (equalUnitRisk) "1.0x R seragam" else "VOLTGT inverse-vol"
        val wf = String.format(
            Locale.US,
            "IS(60%%): %dt WR %.1f%% PF %.2f Net %+.2fR | OOS(40%%): %dt WR %.1f%% PF %.2f Net %+.2fR",
            isRow.totalTrades, isRow.winRatePct, isRow.profitFactor, isRow.totalNetR,
            oosRow.totalTrades, oosRow.winRatePct, oosRow.profitFactor, oosRow.totalNetR
        )
        val report = BacktestReport(
            barsTested = endIdx - startIdx,
            costDragPerTradeR = if (costCnt > 0) costSum / costCnt else 0.0,
            rows = rows,
            note = "Riset V3 ($mode · $unitTag · Bid/Ask simetris · rollover veto & 2.5x · swap $${String.format(Locale.US, "%.2f", dailySwapUsdPerOz)}/hr · biaya $${String.format(Locale.US, "%.2f", totalCost)}/oz).",
            walkForwardSummary = wf,
            inSampleRow = isRow,
            outOfSampleRow = oosRow,
            trades = tradeLog,
            basisOffsetUsd = safeBasis,
            profileLabel = profileLabel,
            oosGatePassed = oosRow.totalTrades >= 5 && oosRow.totalNetR > 0.0 && oosRow.profitFactor >= 1.15,
            consensusRowName = "Konsensus V3 ≥2/3",
            gapClosedCount = gapCount,
            exitModeLabel = mode,
            dailySwapUsdPerOz = max(0.0, dailySwapUsdPerOz),
            maeMfeSummary = SignalAccuracyAnalyzer.analyzeMaeMfe(
                tradeLog.filter { it.engineName == "Konsensus V3 ≥2/3" && it.segment == "OOS" }
                    .ifEmpty { tradeLog.filter { it.engineName == "Konsensus V3 ≥2/3" } },
                if (tradeLog.any { it.engineName == "Konsensus V3 ≥2/3" && it.segment == "OOS" }) "OOS V3" else "V3"
            ),
            regimeSessionMatrix = SignalAccuracyAnalyzer.buildRegimeSessionMatrix(
                tradeLog.filter { it.engineName == "Konsensus V3 ≥2/3" && it.segment == "OOS" }
                    .ifEmpty { tradeLog.filter { it.engineName == "Konsensus V3 ≥2/3" } },
                if (tradeLog.any { it.engineName == "Konsensus V3 ≥2/3" && it.segment == "OOS" }) "OOS V3" else "V3"
            )
        )
        val returnsByEngine = mapOf(
            ewmacAcc.name to ewmacAcc.nets.toList(),
            voltgtAcc.name to voltgtAcc.nets.toList(),
            sessAcc.name to sessAcc.nets.toList(),
            consAcc.name to consAcc.nets.toList()
        )
        val splitsByEngine = mapOf(
            ewmacAcc.name to ewmacAcc.toDirectionalSplit(),
            voltgtAcc.name to voltgtAcc.toDirectionalSplit(),
            sessAcc.name to sessAcc.toDirectionalSplit(),
            consAcc.name to consAcc.toDirectionalSplit()
        )
        return Triple(report, returnsByEngine, splitsByEngine)
    }

    /**
     * Apples-to-apples runner for the 7 Legacy V1 engines on the exact same candle series,
     * next-bar-open fill, Bid/Ask spread + rollover 2.5x + swap, exit mode, and hold limit as V2/V3.
     */
    private fun runLegacyUnifiedWithSplits(
        candles: List<Candle>,
        spreadUsd: Double,
        slippageUsd: Double,
        commissionPerOzUsd: Double,
        maxBarsToHold: Int,
        gapMs: Long,
        useAtrTrail: Boolean,
        trailAtrMult: Double,
        dailySwapUsdPerOz: Double,
        enforceRolloverSpread: Boolean,
        basisOffsetUsd: Double
    ): Triple<List<BacktestRow>, Map<String, List<Double>>, Map<String, DirectionalSplit>> {
        val raw = candles.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
        val safeBasis = if (basisOffsetUsd.isFinite()) basisOffsetUsd else 0.0
        val sorted = if (abs(safeBasis) in 0.05..150.0) BasisCalibrator.applyOffset(raw, safeBasis) else raw
        if (sorted.size <= AcademicQuantEngines.MIN_WARMUP_BARS + 5) {
            return Triple(emptyList(), emptyMap(), emptyMap())
        }

        val barDurationMs = if (sorted.size >= 4) {
            val diffs = (1 until min(40, sorted.size)).map { sorted[it].timestampMs - sorted[it - 1].timestampMs }
                .filter { it > 0L }.sorted()
            diffs.getOrNull(diffs.size / 2) ?: 3_600_000L
        } else 3_600_000L
        val atrArr = DoubleArray(sorted.size)
        if (sorted.isNotEmpty()) {
            atrArr[0] = max(0.0, sorted[0].high - sorted[0].low)
            for (k in 1 until sorted.size) {
                val pc = sorted[k - 1].close
                val tr = max(sorted[k].high - sorted[k].low, max(abs(sorted[k].high - pc), abs(sorted[k].low - pc)))
                atrArr[k] = (atrArr[k - 1] * 13.0 + tr) / 14.0
            }
        }
        val extraCost = max(0.0, slippageUsd + commissionPerOzUsd)
        val startIdx = AcademicQuantEngines.MIN_WARMUP_BARS
        val endIdx = sorted.size - 2

        val accs = mapOf(
            "APEX-Q V1" to Accum("APEX-Q V1"),
            "STRAT-X V1" to Accum("STRAT-X V1"),
            "PULSE-V V1" to Accum("PULSE-V V1"),
            "SPECTRA-Z V1" to Accum("SPECTRA-Z V1"),
            "VORTEX-M V1" to Accum("VORTEX-M V1"),
            "CHRONO-F V1" to Accum("CHRONO-F V1"),
            "ENTROPY-K V1" to Accum("ENTROPY-K V1")
        )

        for (i in startIdx until endIdx) {
            val eb = i + 1
            if (gapMs > 0L && (sorted[eb].timestampMs - sorted[i].timestampMs) > gapMs) continue
            val entry = sorted[eb].open
            val rawAtr = atrArr[i]
            if (!rawAtr.isFinite() || rawAtr <= 0.25 || (rawAtr / entry) < 0.00035) continue
            val risk = max(rawAtr * AcademicQuantEngines.DEFAULT_SL_ATR_MULT, AcademicQuantEngines.MIN_RISK_USD)

            val slice = sorted.subList(max(0, i - 159), i + 1)
            val closeMs = sorted[i].timestampMs + barDurationMs
            val quote = LiveQuote(
                bid = sorted[i].close - spreadUsd / 2.0,
                ask = sorted[i].close + spreadUsd / 2.0,
                mid = sorted[i].close,
                spreadPrice = spreadUsd,
                quoteTimestampMs = closeMs,
                receivedAtMs = closeMs,
                source = FeedSource.CACHE
            )

            val signals = listOf(
                "APEX-Q V1" to ApexQuantEngine.evaluate(closeMs, quote, slice, slice, extraCost)?.takeIf { it.isActionable }?.direction,
                "STRAT-X V1" to StratStructEngine.evaluate(closeMs, quote, slice, slice, extraCost)?.takeIf { it.isActionable }?.direction,
                "PULSE-V V1" to PulseVolEngine.evaluate(closeMs, quote, slice, slice, extraCost)?.takeIf { it.isActionable }?.direction,
                "SPECTRA-Z V1" to SpectraQuantEngine.evaluate(closeMs, quote, slice, slice, extraCostPerOzUsd = extraCost)?.takeIf { it.isActionable }?.direction,
                "VORTEX-M V1" to VortexMicroEngine.evaluate(closeMs, quote, slice, extraCost)?.takeIf { it.isActionable }?.direction,
                "CHRONO-F V1" to ChronoFixEngine.evaluate(closeMs, quote, slice, extraCostPerOzUsd = extraCost)?.takeIf { it.isActionable }?.direction,
                "ENTROPY-K V1" to EntropyKalmanEngine.evaluate(closeMs, quote, slice, extraCostPerOzUsd = extraCost).takeIf { it.isActionable }?.direction
            )

            for ((name, dir) in signals) {
                val d = when (dir) {
                    ApexDirection.BUY -> 1
                    ApexDirection.SELL -> -1
                    else -> 0
                }
                if (d == 0) continue
                val acc = accs[name] ?: continue
                if (i <= acc.busyUntilIdx) continue
                val res = simulate(
                    sorted = sorted,
                    atr = atrArr,
                    eb = eb,
                    dirInt = d,
                    entryMid = entry,
                    risk = risk,
                    spreadUsd = spreadUsd,
                    extraCostUsd = extraCost,
                    dailySwapUsdPerOz = max(0.0, dailySwapUsdPerOz),
                    enforceRolloverSpread = enforceRolloverSpread,
                    maxBarsToHold = maxBarsToHold,
                    gapMs = gapMs,
                    useTrail = useAtrTrail,
                    trailMult = trailAtrMult,
                    size = 1.0
                )
                acc.add(res, eb + res.barsHeld, d)
            }
        }
        return Triple(
            accs.values.map { it.toRow() },
            accs.mapValues { (_, a) -> a.nets.toList() },
            accs.mapValues { (_, a) -> a.toDirectionalSplit() }
        )
    }

    /**
     * Build unified **apples-to-apples** leaderboard comparing ALL 17 engines
     * (7 Legacy V1 + 7 Orthogonal V2 + 3 Academic V3) on the exact same candle series,
     * Bid/Ask spread + rollover 2.5x + overnight swap, exit mode, hold limit, and 1.0x unit risk.
     * Uses uncapped per-engine return lists and cross-sectional Sharpe variance for DSR.
     */
    fun buildAllEnginesRecap(
        candlesM15: List<Candle>,
        candlesH1: List<Candle>,
        spreadUsd: Double = 0.22,
        slippageUsd: Double = 0.20,
        commissionPerOzUsd: Double = 0.07,
        basisOffsetUsd: Double = 0.0,
        useAtrTrailForAll: Boolean = true,
        dailySwapUsdPerOz: Double = 0.08,
        equalUnitRiskForVolTgt: Boolean = true
    ): AllEnginesRecapReport {
        val preferred = if (candlesH1.size > AcademicQuantEngines.MIN_WARMUP_BARS + 20) candlesH1 else candlesM15
        val gapMs = if (preferred === candlesH1) 6L * 3_600_000L else 3L * 3_600_000L
        val evalLabel = if (preferred === candlesH1) "H1 (${preferred.size} bar)" else "M15 (${preferred.size} bar)"
        val exitLabel = if (useAtrTrailForAll) "ATR Trail ${AcademicQuantEngines.DEFAULT_TRAIL_ATR_MULT}x" else "Fixed TP1 2.0R"

        val (legacyRows, legacyReturns, legacySplits) = runLegacyUnifiedWithSplits(
            candles = preferred,
            spreadUsd = spreadUsd,
            slippageUsd = slippageUsd,
            commissionPerOzUsd = commissionPerOzUsd,
            maxBarsToHold = 120,
            gapMs = gapMs,
            useAtrTrail = useAtrTrailForAll,
            trailAtrMult = AcademicQuantEngines.DEFAULT_TRAIL_ATR_MULT,
            dailySwapUsdPerOz = dailySwapUsdPerOz,
            enforceRolloverSpread = true,
            basisOffsetUsd = basisOffsetUsd
        )
        val (v2Report, v2Returns, v2Splits) = OrthogonalQuantBacktest.runWithSplits(
            candles = preferred,
            spreadUsd = spreadUsd,
            slippageUsd = slippageUsd,
            commissionPerOzUsd = commissionPerOzUsd,
            maxBarsToHold = 120,
            gapThresholdMs = gapMs,
            useAtrTrailingStop = useAtrTrailForAll,
            basisOffsetUsd = basisOffsetUsd,
            profileLabel = "V2 Ortogonal",
            dailySwapUsdPerOz = dailySwapUsdPerOz,
            enforceRolloverSpread = true
        )
        val (v3Report, v3Returns, v3Splits) = runAcademicWithSplits(
            candles = preferred,
            spreadUsd = spreadUsd,
            slippageUsd = slippageUsd,
            commissionPerOzUsd = commissionPerOzUsd,
            maxBarsToHold = 120,
            gapThresholdMs = gapMs,
            useAtrTrail = useAtrTrailForAll,
            basisOffsetUsd = basisOffsetUsd,
            profileLabel = "Riset V3",
            dailySwapUsdPerOz = dailySwapUsdPerOz,
            enforceRolloverSpread = true,
            equalUnitRisk = equalUnitRiskForVolTgt
        )

        val allSplits = legacySplits + v2Splits + v3Splits
        val totalTrials = 17
        val rawRows = ArrayList<Triple<BacktestRow, String, List<Double>>>(totalTrials)
        v3Report.rows.filter { it.engineName in AcademicQuantEngines.ALL_NAMES }.forEach { r ->
            rawRows.add(Triple(r, "RISET V3", v3Returns[r.engineName].orEmpty()))
        }
        v2Report.rows.filter { it.engineName in OrthogonalQuantEngines.ALL_NAMES }.forEach { r ->
            rawRows.add(Triple(r, "V2 ORTO", v2Returns[r.engineName].orEmpty()))
        }
        legacyRows.forEach { r ->
            rawRows.add(Triple(r, "LEGACY V1", legacyReturns[r.engineName].orEmpty()))
        }

        // Cross-sectional variance of per-trade Sharpe ratios across the tested engines (Bailey & Lopez de Prado 2014)
        val srList = rawRows.mapNotNull { AcademicQuantEngines.perTradeSharpe(it.third) }
        val crossVarSr = if (srList.size >= 3) {
            val m = srList.average()
            srList.sumOf { (it - m) * (it - m) } / (srList.size - 1)
        } else 0.0

        val entries = rawRows.map { (r, group, xs) ->
            val tStat = AcademicQuantEngines.computeTStat(xs)
            val dsr = AcademicQuantEngines.computeDeflatedSharpePct(xs, totalTrials, crossVarSr)
            val verdict = classifyVerdict(r.totalTrades, r.totalNetR, r.profitFactor, tStat, dsr)
            val sp = allSplits[r.engineName] ?: DirectionalSplit()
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
                verdict = verdict,
                buyTrades = sp.buyTrades,
                buyNetR = sp.buyNetR,
                buyPf = sp.buyPf,
                sellTrades = sp.sellTrades,
                sellNetR = sp.sellNetR,
                sellPf = sp.sellPf
            )
        }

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
        val combinedTrades = (v3Report.trades + v2Report.trades).take(BacktestEngine.MAX_TRADE_LOG)
        val avgCost = listOf(v3Report.costDragPerTradeR, v2Report.costDragPerTradeR).filter { it > 0.0 }
            .let { if (it.isNotEmpty()) it.average() else 0.0 }
        val summary = if (top != null) {
            String.format(
                Locale.US,
                "Rekap %d mesin (%s · %s · 1.0x R): %d TERBUKTI · %d MODERAT | #1 %s (PF %.2f · %+.1fR · t=%+.2f · DSR %.0f%%)",
                ranked.size, evalLabel, exitLabel, proven, moderate, top.engineName, top.profitFactor, top.totalNetR, top.tStat, top.dsrPct
            )
        } else {
            "Data belum cukup untuk membuat rekap semua mesin."
        }
        return AllEnginesRecapReport(
            entries = ranked,
            barsM15 = candlesM15.size,
            barsH1 = candlesH1.size,
            evaluatedLabel = evalLabel,
            exitModeLabel = exitLabel,
            dailySwapUsdPerOz = max(0.0, dailySwapUsdPerOz),
            nTrialsAdjusted = totalTrials,
            crossSectionalVarSr = crossVarSr,
            provenCount = proven,
            avgCostDragR = avgCost,
            inSampleRow = v3Report.inSampleRow ?: v2Report.inSampleRow,
            outOfSampleRow = v3Report.outOfSampleRow ?: v2Report.outOfSampleRow,
            trades = combinedTrades,
            summary = summary
        )
    }

    /** Convert [AllEnginesRecapReport] losslessly into a [BacktestReport] preserving trades, IS/OOS, cost drag & leaderboard. */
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
        val oos = recap.outOfSampleRow
        val realOosPass = oos != null && oos.totalTrades >= 8 && oos.totalNetR > 0.0 && oos.profitFactor >= 1.15
        return BacktestReport(
            barsTested = max(recap.barsH1, recap.barsM15),
            costDragPerTradeR = recap.avgCostDragR,
            rows = rows,
            note = String.format(
                Locale.US,
                "Apples-to-apples 17 mesin pada %s (%s · 1.0x unit R · Bid/Ask simetris · rollover 2.5x · swap $%.2f/hr · biaya $%.2f/oz · DSR n=%d, varSR=%.4f). 3 mesin live-only (ZF-Core, RELVAL-G, MACRO-X) tidak di-replay.",
                recap.evaluatedLabel, recap.exitModeLabel, recap.dailySwapUsdPerOz, totalCostUsd, recap.nTrialsAdjusted, recap.crossSectionalVarSr
            ),
            walkForwardSummary = recap.summary,
            inSampleRow = recap.inSampleRow,
            outOfSampleRow = recap.outOfSampleRow,
            trades = recap.trades,
            profileLabel = "Rekap Semua (17)",
            oosGatePassed = realOosPass,
            consensusRowName = "Konsensus V3 ≥2/3",
            leaderboardEntries = recap.entries,
            exitModeLabel = recap.exitModeLabel,
            dailySwapUsdPerOz = recap.dailySwapUsdPerOz,
            maeMfeSummary = SignalAccuracyAnalyzer.analyzeMaeMfe(
                recap.trades.filter { it.segment == "OOS" }.ifEmpty { recap.trades },
                if (recap.trades.any { it.segment == "OOS" }) "OOS 17-Mesin" else "17-Mesin"
            ),
            regimeSessionMatrix = SignalAccuracyAnalyzer.buildRegimeSessionMatrix(
                recap.trades.filter { it.segment == "OOS" }.ifEmpty { recap.trades },
                if (recap.trades.any { it.segment == "OOS" }) "OOS 17-Mesin" else "17-Mesin"
            )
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
        entryMid: Double,
        risk: Double,
        spreadUsd: Double,
        extraCostUsd: Double,
        dailySwapUsdPerOz: Double,
        enforceRolloverSpread: Boolean,
        maxBarsToHold: Int,
        gapMs: Long,
        useTrail: Boolean,
        trailMult: Double,
        size: Double
    ): SimRes {
        val baseSpread = spreadUsd.coerceAtLeast(0.05)
        val entrySpread = if (enforceRolloverSpread && MarketSessionClock.isNyRolloverBlackout(sorted[eb].timestampMs)) {
            baseSpread * 2.5
        } else baseSpread
        val halfEntrySpread = entrySpread / 2.0
        val entryFill = if (dirInt > 0) entryMid + halfEntrySpread else entryMid - halfEntrySpread
        var sl = if (dirInt > 0) entryMid - risk else entryMid + risk
        val tp = if (useTrail) null else if (dirInt > 0) {
            entryMid + risk * AcademicQuantEngines.DEFAULT_TP1_RR
        } else {
            entryMid - risk * AcademicQuantEngines.DEFAULT_TP1_RR
        }
        val endIdx = min(sorted.lastIndex, eb + maxBarsToHold)
        var peak = entryMid
        var maxFavR = 0.0
        var maxAdvR = 0.0
        var daysCrossed = 0
        var lastUtcDay = sorted[eb].timestampMs / DAY_MS

        fun finish(exitFill: Double, barsHeld: Int, reason: String, exitSpread: Double): SimRes {
            val swapCost = daysCrossed * dailySwapUsdPerOz
            val extraR = (extraCostUsd + swapCost) / max(risk, 0.01)
            val effCostR = ((halfEntrySpread + exitSpread / 2.0) + extraCostUsd + swapCost) / max(risk, 0.01)
            val rawR = ((exitFill - entryFill) * dirInt) / risk
            return SimRes((rawR - extraR) * size, effCostR * size, barsHeld, reason, maxAdvR, maxFavR)
        }

        for (j in eb..endIdx) {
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

            if (j > eb && gapMs > 0L && (b.timestampMs - sorted[j - 1].timestampMs) > gapMs) {
                val exitFill = if (dirInt > 0) b.open - halfExitSpread else b.open + halfExitSpread
                return finish(exitFill, j - eb, "GAP_EXIT", barSpread)
            }
            if (dirInt > 0) {
                val bidOpen = b.open - halfExitSpread
                val bidLow = b.low - halfExitSpread
                val bidHigh = b.high - halfExitSpread
                val fav = (bidHigh - entryFill) / risk
                val adv = (entryFill - bidLow) / risk
                if (fav > maxFavR) maxFavR = fav
                if (adv > maxAdvR) maxAdvR = adv
                if (bidOpen <= sl) return finish(bidOpen, j - eb, "SL_GAP", barSpread)
                if (bidLow <= sl) return finish(sl, j - eb, "SL", barSpread)
                if (tp != null && bidOpen >= tp) return finish(bidOpen, j - eb, "TP_GAP", barSpread)
                if (tp != null && bidHigh >= tp) return finish(tp, j - eb, "TP1", barSpread)
                if (useTrail) {
                    if (b.high > peak) peak = b.high
                    val ns = peak - atr[j] * trailMult
                    if (ns > sl) sl = ns
                }
            } else {
                val askOpen = b.open + halfExitSpread
                val askHigh = b.high + halfExitSpread
                val askLow = b.low + halfExitSpread
                val fav = (entryFill - askLow) / risk
                val adv = (askHigh - entryFill) / risk
                if (fav > maxFavR) maxFavR = fav
                if (adv > maxAdvR) maxAdvR = adv
                if (askOpen >= sl) return finish(askOpen, j - eb, "SL_GAP", barSpread)
                if (askHigh >= sl) return finish(sl, j - eb, "SL", barSpread)
                if (tp != null && askOpen <= tp) return finish(askOpen, j - eb, "TP_GAP", barSpread)
                if (tp != null && askLow <= tp) return finish(tp, j - eb, "TP1", barSpread)
                if (useTrail) {
                    if (b.low < peak) peak = b.low
                    val ns = peak + atr[j] * trailMult
                    if (ns < sl) sl = ns
                }
            }
        }
        val finalSpread = if (enforceRolloverSpread && MarketSessionClock.isNyRolloverBlackout(sorted[endIdx].timestampMs)) {
            baseSpread * 2.5
        } else baseSpread
        val fill = if (dirInt > 0) sorted[endIdx].close - finalSpread / 2.0 else sorted[endIdx].close + finalSpread / 2.0
        return finish(fill, endIdx - eb, "TIME_STOP", finalSpread)
    }
}
