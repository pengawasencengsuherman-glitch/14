package com.example.core

import androidx.compose.runtime.Immutable
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class ApexDirection(val label: String) {
    BUY("BUY"),
    SELL("SELL"),
    NEUTRAL("NETRAL")
}

@Immutable
data class ApexFactorVote(
    val id: String,
    val name: String,
    val readout: String,
    val vote: Int, // +1 bullish, -1 bearish, 0 neutral
    val weight: Double
)

@Immutable
data class ApexQuantSignal(
    val idempotencyKey: String,
    val timestampMs: Long,
    val direction: ApexDirection,
    val convictionPct: Int, // 0..100 independent conviction
    val entryPrice: Double,
    val stopLoss: Double,
    val tp1Price: Double,
    val tp2Price: Double,
    val netRr: Double,
    val supertrendM15Bull: Boolean,
    val supertrendH1Bull: Boolean,
    val hmaSlope: Double,
    val linRegSlope: Double,
    val linRegR2: Double,
    val donchianPosPct: Double, // 0..100 inside 20-bar Donchian channel
    val clvOrderflowImbalance: Double, // -1..+1 volume-weighted close location value
    val factors: List<ApexFactorVote>,
    val summary: String,
    val isActionable: Boolean
)

/**
 * APEX-Q V1 — Completely Independent Companion Signal Engine.
 * Zero dependency on ZF-Core V3.0 (no VWAP z_drift, no S_raw/S_norm, no ADX/ER matrix, no ZF cooldown).
 *
 * Uses 5 strictly orthogonal quantitative pillars reading ONLY raw OHLCV + LiveQuote:
 * 1. Dual Supertrend (ATR-10, mult 2.8) on M15 & H1
 * 2. Hull Moving Average HMA(16) low-lag slope
 * 3. Linear Regression Slope (20 bars) weighted by R² goodness-of-fit
 * 4. Donchian Channel(20) structural position & momentum break
 * 5. Volume-Weighted CLV (Close Location Value) Orderflow Imbalance (last 5 bars)
 */
object ApexQuantEngine {

    private const val SUPERTREND_ATR_PERIOD = 10
    private const val SUPERTREND_MULT = 2.8
    private const val HMA_PERIOD = 16
    private const val LINREG_PERIOD = 20
    private const val DONCHIAN_PERIOD = 20
    private const val ACTIONABLE_CONVICTION_THRESHOLD = 68
    private const val MIN_AGREEING_FACTORS = 3
    private const val MIN_NET_RR = 1.15
    private const val MAX_WINDOW_BARS = 120

    fun evaluate(
        nowMs: Long,
        quote: LiveQuote?,
        candlesM15: List<Candle>,
        candlesH1: List<Candle>,
        extraCostPerOzUsd: Double = 0.0
    ): ApexQuantSignal? {
        if (candlesM15.size < 25) return null

        val m15Win = if (candlesM15.size > MAX_WINDOW_BARS) {
            candlesM15.subList(candlesM15.size - MAX_WINDOW_BARS, candlesM15.size)
        } else candlesM15
        val h1Win = if (candlesH1.size > MAX_WINDOW_BARS) {
            candlesH1.subList(candlesH1.size - MAX_WINDOW_BARS, candlesH1.size)
        } else candlesH1

        val lastBar = m15Win.last()
        val closesM15 = m15Win.map { it.close }
        val entry = quote?.mid ?: lastBar.close
        if (!entry.isFinite() || entry <= 0.0) return null
        val spread = quote?.spreadPrice?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.25
        val totalCostPerOz = spread + extraCostPerOzUsd.coerceAtLeast(0.0)

        // Pillar 1: Supertrend(10, 2.8) M15 + H1 (single ATR pass for M15; never double-count M15 as H1)
        val atrSeriesM15 = computeAtrSeries(m15Win, SUPERTREND_ATR_PERIOD)
        val rawAtr10 = atrSeriesM15.lastRaw
        val atr10 = max(rawAtr10, 0.5)
        val stM15 = computeSupertrend(m15Win, atrSeriesM15.floored)
        val hasH1 = h1Win.size >= 15
        val stH1 = if (hasH1) {
            val atrSeriesH1 = computeAtrSeries(h1Win, SUPERTREND_ATR_PERIOD)
            computeSupertrend(h1Win, atrSeriesH1.floored)
        } else null

        val stVote = when {
            !hasH1 || stH1 == null -> 0
            stM15.isBull && stH1.isBull -> 1
            !stM15.isBull && !stH1.isBull -> -1
            else -> 0
        }

        // Pillar 2: Hull Moving Average HMA(16) low-lag slope (capped tail for speed)
        val hmaInput = if (closesM15.size > 48) closesM15.subList(closesM15.size - 48, closesM15.size) else closesM15
        val hmaSeries = computeHmaSeries(hmaInput, HMA_PERIOD)
        val hmaSlope = if (hmaSeries.size >= 3) {
            hmaSeries.last() - hmaSeries[hmaSeries.size - 2]
        } else 0.0
        val hmaPrevSlope = if (hmaSeries.size >= 4) {
            hmaSeries[hmaSeries.size - 2] - hmaSeries[hmaSeries.size - 3]
        } else hmaSlope
        val hmaNorm = hmaSlope / atr10
        val hmaVote = when {
            hmaNorm > 0.08 && hmaSlope >= hmaPrevSlope * 0.5 -> 1
            hmaNorm < -0.08 && hmaSlope <= hmaPrevSlope * 0.5 -> -1
            else -> 0
        }

        // Pillar 3: Linear Regression(20) Slope & R² Trend Quality
        val (linSlope, linR2) = computeLinRegSlopeAndR2(closesM15.takeLast(LINREG_PERIOD))
        val linNorm = linSlope / atr10
        val linVote = when {
            linR2 >= 0.30 && linNorm > 0.03 -> 1
            linR2 >= 0.30 && linNorm < -0.03 -> -1
            else -> 0
        }

        // Pillar 4: Donchian Channel(20) Position & Break
        val donchianSlice = m15Win.takeLast(DONCHIAN_PERIOD)
        val dHigh = donchianSlice.maxOf { it.high }
        val dLow = donchianSlice.minOf { it.low }
        val dSpan = max(dHigh - dLow, 0.25)
        val donchianPosPct = (((entry - dLow) / dSpan) * 100.0).coerceIn(0.0, 100.0)
        val donchianVote = when {
            donchianPosPct >= 68.0 -> 1
            donchianPosPct <= 32.0 -> -1
            else -> 0
        }

        // Pillar 5: Volume-Weighted CLV Orderflow Imbalance (last 5 bars)
        val clvFlow = computeClvOrderflow(m15Win.takeLast(5))
        val clvVote = when {
            clvFlow >= 0.18 -> 1
            clvFlow <= -0.18 -> -1
            else -> 0
        }

        val h1Readout = if (hasH1 && stH1 != null) {
            if (stH1.isBull) "BULL" else "BEAR"
        } else "N/A"
        val factors = listOf(
            ApexFactorVote(
                id = "supertrend",
                name = "Supertrend (10, 2.8)",
                readout = "M15:${if (stM15.isBull) "BULL" else "BEAR"} · H1:$h1Readout",
                vote = stVote,
                weight = 0.28
            ),
            ApexFactorVote(
                id = "hma16",
                name = "Hull MA (16) Slope",
                readout = String.format(Locale.US, "%+.2f (%+.2f ATR)", hmaSlope, hmaNorm),
                vote = hmaVote,
                weight = 0.20
            ),
            ApexFactorVote(
                id = "linreg",
                name = "LinReg(20) & R²",
                readout = String.format(Locale.US, "%+.2f · R² %.2f", linSlope, linR2),
                vote = linVote,
                weight = 0.22
            ),
            ApexFactorVote(
                id = "donchian",
                name = "Donchian Channel (20)",
                readout = String.format(Locale.US, "Pos %.0f%%", donchianPosPct),
                vote = donchianVote,
                weight = 0.15
            ),
            ApexFactorVote(
                id = "clv",
                name = "CLV Orderflow (5b)",
                readout = String.format(Locale.US, "%+.2f", clvFlow),
                vote = clvVote,
                weight = 0.15
            )
        )

        // Weighted directional score in [-1.0, +1.0]
        val rawScore = factors.sumOf { it.vote * it.weight }
        val totalWeight = factors.sumOf { it.weight }
        val normalizedScore = if (totalWeight > 0) rawScore / totalWeight else 0.0
        val absScore = abs(normalizedScore)

        val direction = when {
            normalizedScore >= 0.25 -> ApexDirection.BUY
            normalizedScore <= -0.25 -> ApexDirection.SELL
            else -> ApexDirection.NEUTRAL
        }

        val bullCount = factors.count { it.vote > 0 }
        val bearCount = factors.count { it.vote < 0 }

        // Dead-market compression filter using RAW unfloored ATR (< 0.04% of spot price or <= $0.25)
        val isMarketAlive = rawAtr10 > 0.25 && (rawAtr10 / entry) >= 0.0004
        val agreeingFactors = when (direction) {
            ApexDirection.BUY -> bullCount
            ApexDirection.SELL -> bearCount
            ApexDirection.NEUTRAL -> 0
        }
        val opposingFactors = when (direction) {
            ApexDirection.BUY -> bearCount
            ApexDirection.SELL -> bullCount
            ApexDirection.NEUTRAL -> 0
        }

        // Convert directional conviction into 0..100 integer scale
        val r2Bonus = if (linR2 >= 0.50 && direction != ApexDirection.NEUTRAL) 8.0 else 0.0
        val convictionPct = ((absScore * 100.0) + r2Bonus).roundToInt().coerceIn(0, 100)
        val exhaust = MarketGuards.checkOverextension(m15Win, entry, direction, atr10)

        // Independent SL / TP geometry anchored to Supertrend line + ATR(10)*1.6, capped at 2.2x ATR to avoid oversized TIME_STOP drag
        val slDist = max(atr10 * 1.6, abs(entry - stM15.bandPrice).coerceIn(atr10 * 1.0, atr10 * 2.2))
        val (sl, tp1, tp2) = when (direction) {
            ApexDirection.BUY -> Triple(entry - slDist, entry + slDist * 1.80, entry + slDist * 3.00)
            ApexDirection.SELL -> Triple(entry + slDist, entry - slDist * 1.80, entry - slDist * 3.00)
            ApexDirection.NEUTRAL -> Triple(entry - slDist, entry + slDist * 1.80, entry + slDist * 3.00)
        }
        val netRr = max(0.0, (abs(tp1 - entry) - totalCostPerOz) / max(abs(entry - sl) + totalCostPerOz, 0.1))

        val isActionable = isMarketAlive &&
            !exhaust.isOverextended &&
            direction != ApexDirection.NEUTRAL &&
            agreeingFactors >= MIN_AGREEING_FACTORS &&
            opposingFactors == 0 &&
            convictionPct >= ACTIONABLE_CONVICTION_THRESHOLD &&
            netRr >= MIN_NET_RR

        val summary = when {
            !isMarketAlive -> "Volatilitas terlalu sepi — APEX-Q menahan sinyal agar terhindar dari noise."
            exhaust.isOverextended -> exhaust.reason ?: "APEX-Q menahan entry — tunggu pullback."
            direction == ApexDirection.BUY && opposingFactors > 0 -> "APEX-Q tahan BUY ($bullCount bull vs $bearCount bear) — tunggu tanpa konflik."
            direction == ApexDirection.SELL && opposingFactors > 0 -> "APEX-Q tahan SELL ($bearCount bear vs $bullCount bull) — tunggu tanpa konflik."
            direction == ApexDirection.BUY -> "APEX-Q condong BUY ($bullCount/5 faktor bullish, keyakinan $convictionPct% · Net ${String.format(Locale.US, "%.2fR", netRr)})."
            direction == ApexDirection.SELL -> "APEX-Q condong SELL ($bearCount/5 faktor bearish, keyakinan $convictionPct% · Net ${String.format(Locale.US, "%.2fR", netRr)})."
            else -> "APEX-Q netral ($bullCount bull vs $bearCount bear) — tunggu dominasi arah."
        }

        val idemHash = Indicators.sha256Short("APEXQ|${lastBar.timestampMs}|${direction.name}")

        return ApexQuantSignal(
            idempotencyKey = "APX-$idemHash",
            timestampMs = nowMs,
            direction = direction,
            convictionPct = convictionPct,
            entryPrice = entry,
            stopLoss = sl,
            tp1Price = tp1,
            tp2Price = tp2,
            netRr = netRr,
            supertrendM15Bull = stM15.isBull,
            supertrendH1Bull = stH1?.isBull ?: stM15.isBull,
            hmaSlope = hmaSlope,
            linRegSlope = linSlope,
            linRegR2 = linR2,
            donchianPosPct = donchianPosPct,
            clvOrderflowImbalance = clvFlow,
            factors = factors,
            summary = summary,
            isActionable = isActionable
        )
    }

    private data class SupertrendResult(val bandPrice: Double, val isBull: Boolean)

    private data class AtrSeriesResult(val floored: DoubleArray, val lastRaw: Double)

    private fun computeSupertrend(candles: List<Candle>, atrSeries: DoubleArray): SupertrendResult {
        if (candles.size < 3) {
            val c = candles.lastOrNull()?.close ?: 0.0
            return SupertrendResult(c, true)
        }
        var upperBand = 0.0
        var lowerBand = 0.0
        var isBull = candles[1].close >= candles[0].close

        for (i in candles.indices) {
            val c = candles[i]
            val hl2 = (c.high + c.low) / 2.0
            val atr = atrSeries[i]
            val basicUpper = hl2 + SUPERTREND_MULT * atr
            val basicLower = hl2 - SUPERTREND_MULT * atr

            if (i == 0) {
                upperBand = basicUpper
                lowerBand = basicLower
                continue
            }

            val prevClose = candles[i - 1].close
            upperBand = if (basicUpper < upperBand || prevClose > upperBand) basicUpper else upperBand
            lowerBand = if (basicLower > lowerBand || prevClose < lowerBand) basicLower else lowerBand

            isBull = when {
                !isBull && c.close > upperBand -> true
                isBull && c.close < lowerBand -> false
                else -> isBull
            }
        }
        return SupertrendResult(if (isBull) lowerBand else upperBand, isBull)
    }

    private fun computeAtrSeries(candles: List<Candle>, period: Int): AtrSeriesResult {
        val n = candles.size
        val tr = DoubleArray(n)
        tr[0] = max(candles[0].high - candles[0].low, 0.0)
        for (i in 1 until n) {
            val c = candles[i]
            val pc = candles[i - 1].close
            tr[i] = max(c.high - c.low, max(abs(c.high - pc), abs(c.low - pc)))
        }
        val out = DoubleArray(n)
        var sum = 0.0
        var lastRaw = 0.0
        for (i in 0 until n) {
            sum += tr[i]
            if (i >= period) sum -= tr[i - period]
            val count = min(i + 1, period)
            val raw = sum / count.toDouble()
            lastRaw = raw
            out[i] = max(raw, 0.25)
        }
        return AtrSeriesResult(out, lastRaw)
    }

    private fun wmaAt(values: List<Double>, endIdx: Int, period: Int): Double {
        val start = max(0, endIdx - period + 1)
        var weightSum = 0.0
        var weightedTotal = 0.0
        var w = 1.0
        for (i in start..endIdx) {
            weightedTotal += values[i] * w
            weightSum += w
            w += 1.0
        }
        return if (weightSum > 0) weightedTotal / weightSum else values[endIdx]
    }

    private fun computeHmaSeries(values: List<Double>, period: Int): List<Double> {
        if (values.size < period) return values
        val half = max(2, period / 2)
        val sqrtP = max(2, sqrt(period.toDouble()).roundToInt())
        val diff = ArrayList<Double>(values.size)
        for (i in values.indices) {
            val wHalf = wmaAt(values, i, half)
            val wFull = wmaAt(values, i, period)
            diff.add(2.0 * wHalf - wFull)
        }
        return diff.indices.map { i -> wmaAt(diff, i, sqrtP) }
    }

    private fun computeLinRegSlopeAndR2(values: List<Double>): Pair<Double, Double> {
        val n = values.size
        if (n < 4) return 0.0 to 0.0
        val meanX = (n - 1) / 2.0
        val meanY = values.average()
        var sxx = 0.0
        var syy = 0.0
        var sxy = 0.0
        for (i in 0 until n) {
            val dx = i - meanX
            val dy = values[i] - meanY
            sxx += dx * dx
            syy += dy * dy
            sxy += dx * dy
        }
        if (sxx <= 1e-9 || syy <= 1e-9) return 0.0 to 0.0
        val slope = sxy / sxx
        val r = sxy / sqrt(sxx * syy)
        val r2 = (r * r).coerceIn(0.0, 1.0)
        return slope to r2
    }

    private fun computeClvOrderflow(candles: List<Candle>): Double {
        if (candles.isEmpty()) return 0.0
        var weightedSum = 0.0
        var volSum = 0.0
        for (c in candles) {
            val range = c.high - c.low
            val clv = if (range > 1e-6) {
                ((c.close - c.low) - (c.high - c.close)) / range
            } else 0.0
            val w = max(c.volume, 1.0)
            weightedSum += clv * w
            volSum += w
        }
        return if (volSum > 0.0) (weightedSum / volSum).coerceIn(-1.0, 1.0) else 0.0
    }
}
