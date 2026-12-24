package com.example.core

import androidx.compose.runtime.Immutable
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Immutable
data class VortexFactorVote(
    val id: String,
    val name: String,
    val readout: String,
    val vote: Int, // -1, 0, +1
    val weight: Double
)

@Immutable
data class VortexMicroSignal(
    val idempotencyKey: String,
    val timestampMs: Long,
    val direction: ApexDirection,
    val convictionPct: Int,
    val entryPrice: Double,
    val stopLoss: Double,
    val tp1Price: Double,
    val tp2Price: Double,
    val netRr: Double,
    val varianceRatio: Double,
    val sarIsBull: Boolean,
    val mfi14: Double,
    val orderBlockState: String,
    val pocPrice: Double,
    val factors: List<VortexFactorVote>,
    val summary: String,
    val isActionable: Boolean
)

/**
 * VORTEX-M V1 — Seventh Strictly Orthogonal Engine (Microstructure & Statistical Regime Quant).
 * Ultra-lightweight O(N) single-pass math (< 0.1 ms per tick, zero extra HTTP requests, zero lag).
 *
 * Methods NOT present in ANY of the other 6 engines (ZF-Core, APEX-Q, STRAT-X, PULSE-V, MACRO-X, SPECTRA-Z):
 * 1. Lo-MacKinlay Variance Ratio VR(q=4) — serial return autocorrelation persistence test
 * 2. Parabolic SAR (0.02, max 0.20) — discrete stop-and-reverse acceleration trend tracker
 * 3. Money Flow Index MFI(14) — volume-weighted typical-price buying vs selling pressure
 * 4. Institutional Order Block Rejection — last opposing candle prior to >=1.5x median displacement
 * 5. Volume Profile POC Migration — 12-bin Point-of-Control histogram shift (prior vs recent window)
 */
object VortexMicroEngine {

    const val ACTIONABLE_CONVICTION_THRESHOLD = 62
    private const val MIN_AGREEING_FACTORS = 3
    private const val MIN_NET_RR = 1.15
    private const val MAX_WINDOW_BARS = 48
    private const val VP_BINS = 12

    fun evaluate(
        nowMs: Long,
        quote: LiveQuote?,
        candlesM15: List<Candle>,
        extraCostPerOzUsd: Double = 0.0
    ): VortexMicroSignal? {
        if (candlesM15.size < 32) return null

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

        // 1. Lo-MacKinlay Variance Ratio VR(q=4) + signed return drift
        val (vrVote, vrReadout, vrVal) = computeVarianceRatio(window)

        // 2. Parabolic SAR (0.02, step 0.02, max 0.20)
        val (sarVote, sarReadout, sarBull, sarStop) = computeParabolicSar(window)

        // 3. Money Flow Index MFI(14) with anti-waterfall turn confirmation
        val (mfiVote, mfiReadout, mfiVal) = computeMfi14(window)

        // 4. Institutional Order Block Rejection (unmitigated only)
        val (obVote, obReadout, obState) = computeOrderBlock(window, entry, atr14)

        // 5. Volume Profile POC Migration (12-bin fast O(N) histogram)
        val (pocVote, pocReadout, pocPrice) = computeVolumeProfilePoc(window, entry, atr14)

        val factors = listOf(
            VortexFactorVote("vr4", "Variance Ratio VR(4)", vrReadout, vrVote, 0.20),
            VortexFactorVote("psar", "Parabolic SAR (.02/.20)", sarReadout, sarVote, 0.22),
            VortexFactorVote("mfi14", "Money Flow Index (14)", mfiReadout, mfiVote, 0.20),
            VortexFactorVote("ob", "Order Block Rejection", obReadout, obVote, 0.20),
            VortexFactorVote("poc", "Volume Profile POC", pocReadout, pocVote, 0.18)
        )

        val rawScore = factors.sumOf { it.vote * it.weight }
        val convictionPct = (abs(rawScore) * 100.0).roundToInt().coerceIn(0, 100)
        val direction = when {
            rawScore >= 0.24 -> ApexDirection.BUY
            rawScore <= -0.24 -> ApexDirection.SELL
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

        // Anchor SL cleanly to Parabolic SAR only when SAR sits on the matching protective side
        val sarAligned = (direction == ApexDirection.BUY && sarBull && sarStop < entry) ||
            (direction == ApexDirection.SELL && !sarBull && sarStop > entry)
        val sarDist = if (sarAligned) abs(entry - sarStop) else Double.NaN
        val slDist = if (sarDist.isFinite() && sarDist in (atr14 * 1.1)..(atr14 * 2.5)) {
            sarDist
        } else {
            max(atr14 * 1.55, 2.0)
        }
        val stopLoss = if (direction == ApexDirection.SELL) entry + slDist else entry - slDist
        val tp1Price = if (direction == ApexDirection.SELL) entry - slDist * 1.80 else entry + slDist * 1.80
        val tp2Price = if (direction == ApexDirection.SELL) entry - slDist * 2.90 else entry + slDist * 2.90
        val netRr = max(0.0, (slDist * 1.80 - totalCostPerOz) / max(slDist + totalCostPerOz, 0.1))

        // Dead-market filter MUST inspect unfloored rawAtr14!
        val isMarketAlive = rawAtr14 > 0.25 && (rawAtr14 / entry) >= 0.00035
        val exhaust = MarketGuards.checkOverextension(window, entry, direction, atr14)
        val isActionable = direction != ApexDirection.NEUTRAL &&
            isMarketAlive &&
            !exhaust.isOverextended &&
            agreeingCount >= MIN_AGREEING_FACTORS &&
            opposingCount == 0 &&
            convictionPct >= ACTIONABLE_CONVICTION_THRESHOLD &&
            netRr >= MIN_NET_RR

        val summary = when {
            !isMarketAlive -> "Volatilitas terlalu sepi — VORTEX-M menahan sinyal."
            exhaust.isOverextended -> exhaust.reason ?: "VORTEX-M menahan entry — tunggu retest OB/POC."
            isActionable -> "VORTEX-M ${direction.label} ($convictionPct%): $agreeingCount/5 pilar mikrostruktur ($obState · VR ${String.format(Locale.US, "%.2f", vrVal)} · Net ${String.format(Locale.US, "%.2fR", netRr)})."
            opposingCount > 0 && direction != ApexDirection.NEUTRAL -> "VORTEX-M tahan ${direction.label} ($agreeingCount searah vs $opposingCount lawan) — belum bersih."
            direction != ApexDirection.NEUTRAL -> "VORTEX-M condong ${direction.label} ($convictionPct%), tunggu ≥${ACTIONABLE_CONVICTION_THRESHOLD}% & 3/5 pilar."
            else -> "VORTEX-M netral (POC ${String.format(Locale.US, "%.1f", pocPrice)} · MFI ${String.format(Locale.US, "%.0f", mfiVal)})."
        }

        val idKey = "VTX-${direction.name.first()}-${lastBar.timestampMs / 900_000L}"

        return VortexMicroSignal(
            idempotencyKey = idKey,
            timestampMs = nowMs,
            direction = direction,
            convictionPct = convictionPct,
            entryPrice = entry,
            stopLoss = stopLoss,
            tp1Price = tp1Price,
            tp2Price = tp2Price,
            netRr = netRr,
            varianceRatio = vrVal,
            sarIsBull = sarBull,
            mfi14 = mfiVal,
            orderBlockState = obState,
            pocPrice = pocPrice,
            factors = factors,
            summary = summary,
            isActionable = isActionable
        )
    }

    private fun simpleAtr(candles: List<Candle>, period: Int): Double {
        if (candles.size < 2) return 2.0
        val start = max(1, candles.size - period)
        var sum = 0.0
        var cnt = 0
        for (i in start until candles.size) {
            val c = candles[i]
            val p = candles[i - 1].close
            val tr = max(c.high - c.low, max(abs(c.high - p), abs(c.low - p)))
            sum += tr
            cnt++
        }
        return if (cnt > 0) sum / cnt else 2.0
    }

    /** Lo-MacKinlay Variance Ratio VR(q=4) on log returns: >1.10 persistent trend, <0.88 choppy mean-rev. */
    private fun computeVarianceRatio(candles: List<Candle>): Triple<Int, String, Double> {
        val n = candles.size
        val q = 4
        if (n < 24) return Triple(0, "Data kurang", 1.0)

        val rets = DoubleArray(n - 1)
        var mean1 = 0.0
        var count1 = 0
        for (i in 1 until n) {
            val p0 = candles[i - 1].close
            val p1 = candles[i].close
            if (p0 > 0.0 && p1 > 0.0) {
                val r = ln(p1 / p0)
                rets[i - 1] = r
                mean1 += r
                count1++
            }
        }
        if (count1 < 16) return Triple(0, "Data kurang", 1.0)
        mean1 /= count1

        var var1 = 0.0
        for (i in 0 until n - 1) {
            if (candles[i].close > 0.0 && candles[i + 1].close > 0.0) {
                val d = rets[i] - mean1
                var1 += d * d
            }
        }
        var1 /= (count1 - 1).coerceAtLeast(1)
        if (var1 <= 1e-12) return Triple(0, "VR 1.00 (flat)", 1.0)

        var sumQ = 0.0
        var countQ = 0
        val meanQ = mean1 * q
        for (i in q until n) {
            if (candles[i - q].close > 0.0 && candles[i].close > 0.0) {
                var rq = 0.0
                for (k in (i - q) until i) rq += rets[k]
                val d = rq - meanQ
                sumQ += d * d
                countQ++
            }
        }
        if (countQ < 8) return Triple(0, "VR 1.00", 1.0)
        val varQ = sumQ / countQ
        val vr = (varQ / (q * var1)).coerceIn(0.2, 3.0)

        val recentDrift = candles.last().close - candles[max(0, n - 9)].close
        val vote = when {
            vr >= 1.12 && recentDrift > 0.0 -> 1
            vr >= 1.12 && recentDrift < 0.0 -> -1
            else -> 0
        }
        val tag = when {
            vr >= 1.12 -> "PERSIST"
            vr <= 0.88 -> "CHOP"
            else -> "ACAK"
        }
        return Triple(vote, String.format(Locale.US, "VR %.2f (%s)", vr, tag), vr)
    }

    private data class SarResult(val vote: Int, val readout: String, val isBull: Boolean, val sar: Double)

    /** Classic Wilder Parabolic SAR (AF 0.02, step 0.02, max 0.20) in single O(N) pass. */
    private fun computeParabolicSar(candles: List<Candle>): SarResult {
        if (candles.size < 10) return SarResult(0, "Data kurang", true, candles.last().close)
        var isBull = candles[1].close >= candles[0].close
        var af = 0.02
        val afStep = 0.02
        val afMax = 0.20
        var ep = if (isBull) max(candles[0].high, candles[1].high) else min(candles[0].low, candles[1].low)
        var sar = if (isBull) min(candles[0].low, candles[1].low) else max(candles[0].high, candles[1].high)
        var flippedRecently = false

        for (i in 2 until candles.size) {
            val c = candles[i]
            val prev = candles[i - 1]
            val prev2 = candles[i - 2]

            sar += af * (ep - sar)
            if (isBull) {
                sar = min(sar, min(prev.low, prev2.low))
                if (c.low < sar) {
                    isBull = false
                    sar = ep
                    ep = c.low
                    af = 0.02
                    flippedRecently = i >= candles.size - 3
                } else {
                    if (c.high > ep) {
                        ep = c.high
                        af = min(af + afStep, afMax)
                    }
                }
            } else {
                sar = max(sar, max(prev.high, prev2.high))
                if (c.high > sar) {
                    isBull = true
                    sar = ep
                    ep = c.high
                    af = 0.02
                    flippedRecently = i >= candles.size - 3
                } else {
                    if (c.low < ep) {
                        ep = c.low
                        af = min(af + afStep, afMax)
                    }
                }
            }
        }
        val vote = if (isBull) 1 else -1
        val flipTag = if (flippedRecently) " FLIP" else ""
        return SarResult(
            vote = vote,
            readout = String.format(Locale.US, "%s %.1f%s", if (isBull) "BULL" else "BEAR", sar, flipTag),
            isBull = isBull,
            sar = sar
        )
    }

    /** Money Flow Index MFI(14) — volume-weighted typical-price pressure with anti-climax guard. */
    private fun computeMfi14(candles: List<Candle>): Triple<Int, String, Double> {
        val period = 14
        if (candles.size <= period) return Triple(0, "MFI 50", 50.0)
        fun mfiAt(endExclusive: Int): Pair<Double, Boolean> {
            var posFlow = 0.0
            var negFlow = 0.0
            var hasVolume = false
            val start = max(1, endExclusive - period)
            for (i in start until endExclusive) {
                val c = candles[i]
                val p = candles[i - 1]
                val tpNow = (c.high + c.low + c.close) / 3.0
                val tpPrev = (p.high + p.low + p.close) / 3.0
                val vol = if (c.volume > 0.0) {
                    hasVolume = true
                    c.volume
                } else {
                    max(c.high - c.low, 0.25)
                }
                val mf = tpNow * vol
                if (tpNow > tpPrev) posFlow += mf
                else if (tpNow < tpPrev) negFlow += mf
            }
            val valMfi = when {
                negFlow <= 1e-9 && posFlow > 0.0 -> 95.0
                posFlow <= 1e-9 && negFlow > 0.0 -> 5.0
                posFlow + negFlow <= 1e-9 -> 50.0
                else -> 100.0 - (100.0 / (1.0 + (posFlow / negFlow)))
            }
            return valMfi to hasVolume
        }
        val (mfi, hasVolume) = mfiAt(candles.size)
        val prevMfi = if (candles.size > period + 1) mfiAt(candles.size - 1).first else mfi
        val vote = when {
            mfi in 54.0..80.0 -> 1
            mfi in 20.0..46.0 -> -1
            // Only vote reversal on confirmed turn, never blind counter-trend into a waterfall/breakout
            mfi < 20.0 && mfi > prevMfi + 1.5 -> 1
            mfi > 80.0 && mfi < prevMfi - 1.5 -> -1
            else -> 0
        }
        val src = if (hasVolume) "" else "~"
        return Triple(vote, String.format(Locale.US, "MFI%s %.0f", src, mfi), mfi)
    }

    /** Detects the last clean opposing Order Block prior to >= 1.15× ATR displacement & checks mitigation. */
    private fun computeOrderBlock(candles: List<Candle>, price: Double, atr: Double): Triple<Int, String, String> {
        if (candles.size < 16) return Triple(0, "OB belum ada", "NETRAL")
        var bullObIdx = -1
        var bullObMid = 0.0
        var bullObLow = 0.0
        var bearObIdx = -1
        var bearObMid = 0.0
        var bearObHigh = 0.0
        val scanEnd = candles.size - 2
        val scanStart = max(2, candles.size - 24)

        for (i in scanStart..scanEnd) {
            val prev = candles[i - 1]
            val disp = candles[i]
            val body = disp.close - disp.open
            val prevBody = prev.close - prev.open
            // Bullish displacement after bearish opposing candle
            if (body >= atr * 1.15 && prevBody < 0.0 && disp.close > prev.high) {
                bullObIdx = i
                bullObMid = (prev.high + prev.low) / 2.0
                bullObLow = prev.low
            }
            // Bearish displacement after bullish opposing candle
            if (body <= -atr * 1.15 && prevBody > 0.0 && disp.close < prev.low) {
                bearObIdx = i
                bearObMid = (prev.high + prev.low) / 2.0
                bearObHigh = prev.high
            }
        }

        // Discard mitigated/broken Order Blocks (later closed bar cleanly broke through far edge)
        var bullValid = bullObIdx >= 0
        if (bullValid) {
            for (k in (bullObIdx + 1) until candles.size) {
                if (candles[k].close < bullObLow - atr * 0.15) {
                    bullValid = false
                    break
                }
            }
        }
        var bearValid = bearObIdx >= 0
        if (bearValid) {
            for (k in (bearObIdx + 1) until candles.size) {
                if (candles[k].close > bearObHigh + atr * 0.15) {
                    bearValid = false
                    break
                }
            }
        }

        val nearDist = atr * 0.9
        val bullActive = bullValid && price >= bullObMid - atr * 0.35 && (price - bullObMid) <= nearDist * 2.2
        val bearActive = bearValid && price <= bearObMid + atr * 0.35 && (bearObMid - price) <= nearDist * 2.2

        return when {
            bullActive && (!bearActive || abs(price - bullObMid) <= abs(price - bearObMid)) ->
                Triple(1, String.format(Locale.US, "Bull OB %.1f", bullObMid), "BULL OB")
            bearActive ->
                Triple(-1, String.format(Locale.US, "Bear OB %.1f", bearObMid), "BEAR OB")
            bullValid && price > bullObMid + nearDist * 2.2 && (!bearValid || bearObMid < bullObMid) ->
                Triple(1, String.format(Locale.US, "Di atas OB %.1f", bullObMid), "DI ATAS OB")
            bearValid && price < bearObMid - nearDist * 2.2 && (!bullValid || bullObMid > bearObMid) ->
                Triple(-1, String.format(Locale.US, "Di bawah OB %.1f", bearObMid), "DI BAWAH OB")
            else -> Triple(0, "Tanpa OB dekat", "NETRAL")
        }
    }

    /** Fast single-pass 12-bin Volume Profile Point-of-Control (POC) migration (prior half vs recent half). */
    private fun computeVolumeProfilePoc(candles: List<Candle>, price: Double, atr: Double): Triple<Int, String, Double> {
        val slice = if (candles.size > 36) candles.subList(candles.size - 36, candles.size) else candles
        if (slice.size < 16) return Triple(0, "POC terbatas", price)

        var minP = Double.MAX_VALUE
        var maxP = -Double.MAX_VALUE
        for (c in slice) {
            if (c.low < minP) minP = c.low
            if (c.high > maxP) maxP = c.high
        }
        val span = max(maxP - minP, 1.0)
        val binSize = span / VP_BINS

        val priorBins = DoubleArray(VP_BINS)
        val recentBins = DoubleArray(VP_BINS)
        val allBins = DoubleArray(VP_BINS)
        val half = slice.size / 2

        for (i in slice.indices) {
            val c = slice[i]
            val typ = (c.high + c.low + c.close) / 3.0
            val vol = if (c.volume > 0.0) c.volume else max(c.high - c.low, 0.25)
            val idx = ((typ - minP) / binSize).toInt().coerceIn(0, VP_BINS - 1)
            allBins[idx] += vol
            if (i < half) priorBins[idx] += vol else recentBins[idx] += vol
        }

        fun maxBinPrice(bins: DoubleArray): Double {
            var bestIdx = 0
            var bestVol = -1.0
            for (i in bins.indices) {
                if (bins[i] > bestVol) {
                    bestVol = bins[i]
                    bestIdx = i
                }
            }
            return minP + (bestIdx + 0.5) * binSize
        }

        val pocAll = maxBinPrice(allBins)
        val pocPrior = maxBinPrice(priorBins)
        val pocRecent = maxBinPrice(recentBins)
        val deadband = max(atr * 0.20, 0.25)

        val vote = when {
            price > pocAll + deadband && pocRecent >= pocPrior - deadband * 0.5 -> 1
            price < pocAll - deadband && pocRecent <= pocPrior + deadband * 0.5 -> -1
            else -> 0
        }
        val arrow = when {
            pocRecent > pocPrior + deadband -> "↑"
            pocRecent < pocPrior - deadband -> "↓"
            else -> "→"
        }
        return Triple(vote, String.format(Locale.US, "POC %.1f %s", pocAll, arrow), pocAll)
    }
}
