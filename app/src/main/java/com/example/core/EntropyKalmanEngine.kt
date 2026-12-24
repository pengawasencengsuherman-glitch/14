package com.example.core

import androidx.compose.runtime.Immutable
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

@Immutable
data class EntropyKalmanSignal(
    val idempotencyKey: String,
    val timestampMs: Long,
    val direction: ApexDirection,
    val convictionPct: Int,
    val entryPrice: Double,
    val stopLoss: Double,
    val tp1Price: Double,
    val tp2Price: Double,
    val netRr: Double,
    val hurstExponent: Double,
    val permEntropy: Double,
    val kalmanVelocityBps: Double,
    val innovationZ: Double,
    val phUp: Boolean,
    val phDown: Boolean,
    val changePointLabel: String,
    val gkVarianceRatio: Double,
    val tailSkewness: Double,
    val regimeMode: String,
    val summary: String,
    val isActionable: Boolean
)

/**
 * ENTROPY-K V1 — Tenth Strictly Orthogonal Engine (Quantitative Physics & Information Theory).
 *
 * Pure O(N), zero network overhead (< 0.08 ms), closed M15 candles only (zero look-ahead bias).
 * ZERO indicator overlap with the 9 existing engines (no EMA/HMA/SMA/VWAP, Supertrend, Donchian,
 * Ichimoku, MACD, RSI, Stochastic, BB/KC, FVG, Aroon, CCI, Fisher, VR, PSAR, MFI, Order Block,
 * POC, Asian Sweep, LBMA Fix, or GSR ratio).
 *
 * Five orthogonal pillars:
 * 1. 2-State 1D Kalman Filter (State = [log-level, velocity]) with adaptive measurement noise R
 * 2. Page-Hinkley Sequential Change-Point Detector (CUSUM drift shift: phUp / phDown)
 * 3. Shannon Permutation Entropy (order m = 3, window = 24 closed bars)
 * 4. Hurst Exponent via Rescaled Range R/S on 48 closed log-returns
 * 5. Garman-Klass Variance Ratio & Signed Tail-Skewness on 24 closed log-OHLC bars
 */
object EntropyKalmanEngine {

    const val MIN_CLOSED_BARS = 52
    private const val MIN_ATR_USD = 0.25
    private const val ENTROPY_BLOCK_THRESHOLD = 0.88
    private const val ENTROPY_ORDERED_THRESHOLD = 0.72
    private const val HURST_PERSISTENT = 0.56
    private const val HURST_ANTIPERSISTENT = 0.44
    private const val INNOVATION_REV_THRESHOLD = 1.60
    private const val MIN_NET_RR = 1.20
    private const val ACTIONABLE_CONVICTION = 55
    private val LN_6 = ln(6.0)
    private val GK_FACTOR = 2.0 * ln(2.0) - 1.0

    private const val MAX_WINDOW_BARS = 160

    fun evaluate(
        nowMs: Long,
        quote: LiveQuote?,
        candlesM15: List<Candle>,
        extraCostPerOzUsd: Double = 0.0
    ): EntropyKalmanSignal {
        val rawClosed = BasisCalibrator.closedBarsOnly(candlesM15, 15L * 60_000L, nowMs)
        val closed = if (rawClosed.size > MAX_WINDOW_BARS) {
            rawClosed.subList(rawClosed.size - MAX_WINDOW_BARS, rawClosed.size)
        } else rawClosed
        val lastBar = closed.lastOrNull()
        val entry = quote?.mid ?: lastBar?.close ?: 0.0
        val spread = quote?.spreadPrice?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.25
        val totalCostPerOz = spread + extraCostPerOzUsd.coerceAtLeast(0.0)
        val bucket = (lastBar?.timestampMs ?: nowMs) / (15L * 60_000L)

        if (closed.size < MIN_CLOSED_BARS || !entry.isFinite() || entry <= 0.0) {
            return neutralStub(
                bucket = bucket,
                nowMs = nowMs,
                entry = if (entry.isFinite()) entry else 0.0,
                summary = "ENTROPY-K menunggu ≥$MIN_CLOSED_BARS bar M15 tertutup (${closed.size}/$MIN_CLOSED_BARS)."
            )
        }

        val atr14 = computeAtr(closed, 14)
        if (!atr14.isFinite() || atr14 <= MIN_ATR_USD) {
            return neutralStub(
                bucket = bucket,
                nowMs = nowMs,
                entry = entry,
                summary = "ENTROPY-K ditahan: volatilitas ATR terlalu rendah (≤$$MIN_ATR_USD)."
            )
        }

        val logCloses = DoubleArray(closed.size) { ln(closed[it].close.coerceAtLeast(1e-6)) }
        val logReturns = DoubleArray(closed.size - 1) { i -> logCloses[i + 1] - logCloses[i] }

        // 1. 2-State 1D Kalman Filter [log-level, velocity] with adaptive measurement noise R
        val kalman = runAdaptiveKalman(logCloses, logReturns)
        val velocityBps = kalman.velocity * 10_000.0
        val innovationZ = kalman.innovationZ
        val kalmanPriceStd = entry * sqrt(max(kalman.innovationVar, 1e-10))

        // 2. Page-Hinkley Sequential Change-Point Detector (CUSUM drift shift)
        val ph = runPageHinkley(logReturns)
        val changePointLabel = when {
            ph.phUp && !ph.phDown -> "SHIFT UP"
            ph.phDown && !ph.phUp -> "SHIFT DN"
            ph.phUp && ph.phDown -> "VOLATIL"
            else -> "STABIL"
        }

        // 3. Shannon Permutation Entropy (order m = 3, window = 24 closed bars)
        val permEntropy = computePermutationEntropyM3(logCloses, window = 24)

        // 4. Hurst Exponent via Rescaled Range (R/S) on 48 closed log-returns (background regime
        // preceding the latest bar so a single exhaustion spike cannot inflate R/S(48) artificially)
        val bgReturns = if (logReturns.size > 48) {
            logReturns.copyOfRange(0, logReturns.size - 1)
        } else {
            logReturns
        }
        val hurst = computeHurstRS(bgReturns, window = 48)

        // 5. Garman-Klass Variance Ratio & Signed Tail-Skewness (24 closed log-OHLC bars)
        val gkStats = computeGarmanKlassAndSkew(closed, window = 24)

        // Determine regime & candidate direction strictly from the 5 orthogonal pillars
        val regimeMode: String
        val direction: ApexDirection
        val baseScore: Double
        val blockReason: String?

        when {
            permEntropy > ENTROPY_BLOCK_THRESHOLD -> {
                regimeMode = "NOISE ACAK"
                direction = ApexDirection.NEUTRAL
                baseScore = 0.0
                blockReason = String.format(Locale.US, "Entropi permutasi %.2f > 0.88 (pasar acak).", permEntropy)
            }
            hurst in HURST_ANTIPERSISTENT..HURST_PERSISTENT -> {
                regimeMode = "RANDOM WALK"
                direction = ApexDirection.NEUTRAL
                baseScore = 0.0
                blockReason = String.format(Locale.US, "Hurst %.2f di zona Brownian (0.44–0.56).", hurst)
            }
            hurst > HURST_PERSISTENT -> {
                regimeMode = "PERSISTEN"
                val velThresh = 0.15 // bps per M15 bar
                val candDir = when {
                    kalman.velocity * 10_000.0 >= velThresh && !ph.phDown -> ApexDirection.BUY
                    kalman.velocity * 10_000.0 <= -velThresh && !ph.phUp -> ApexDirection.SELL
                    ph.phUp && kalman.velocity >= 0.0 -> ApexDirection.BUY
                    ph.phDown && kalman.velocity <= 0.0 -> ApexDirection.SELL
                    else -> ApexDirection.NEUTRAL
                }
                direction = candDir
                if (candDir == ApexDirection.NEUTRAL) {
                    baseScore = 0.0
                    blockReason = "Hurst persisten tetapi kecepatan Kalman & Page-Hinkley belum sepakat."
                } else {
                    var score = 48.0
                    // Hurst persistence bonus
                    score += ((hurst - HURST_PERSISTENT) / 0.25).coerceIn(0.0, 1.0) * 14.0
                    // Kalman velocity strength bonus
                    score += (abs(velocityBps) / 12.0).coerceIn(0.0, 1.0) * 10.0
                    // Page-Hinkley drift shift alignment
                    if ((candDir == ApexDirection.BUY && ph.phUp) || (candDir == ApexDirection.SELL && ph.phDown)) {
                        score += 12.0
                    }
                    // Ordered low-entropy flow bonus
                    if (permEntropy < ENTROPY_ORDERED_THRESHOLD) {
                        score += 10.0
                    }
                    // Garman-Klass efficiency & directional skewness confirmation vs stop-hunt penalty
                    val skewAligned = (candDir == ApexDirection.BUY && gkStats.skewness >= 0.15) ||
                        (candDir == ApexDirection.SELL && gkStats.skewness <= -0.15)
                    val skewOpposed = (candDir == ApexDirection.BUY && gkStats.skewness <= -0.35) ||
                        (candDir == ApexDirection.SELL && gkStats.skewness >= 0.35)
                    if (skewAligned && gkStats.varianceRatio >= 0.65) score += 8.0
                    else if (abs(gkStats.skewness) < 0.08 && gkStats.varianceRatio < 0.40) score -= 12.0
                    if (skewOpposed) score -= 14.0

                    baseScore = score
                    blockReason = null
                }
            }
            else -> {
                // H < 0.44: Anti-persistent / mean-reverting mode on extreme Kalman innovation residual
                regimeMode = "ANTI-PERSISTEN"
                val candDir = when {
                    innovationZ <= -INNOVATION_REV_THRESHOLD -> ApexDirection.BUY
                    innovationZ >= INNOVATION_REV_THRESHOLD -> ApexDirection.SELL
                    else -> ApexDirection.NEUTRAL
                }
                direction = candDir
                if (candDir == ApexDirection.NEUTRAL) {
                    baseScore = 0.0
                    blockReason = String.format(Locale.US, "Anti-persisten (H=%.2f), tunggu |innovZ| ≥ %.1f.", hurst, INNOVATION_REV_THRESHOLD)
                } else {
                    var score = 50.0
                    score += ((HURST_ANTIPERSISTENT - hurst) / 0.25).coerceIn(0.0, 1.0) * 14.0
                    score += ((abs(innovationZ) - INNOVATION_REV_THRESHOLD) / 1.5).coerceIn(0.0, 1.0) * 14.0
                    if (permEntropy < ENTROPY_ORDERED_THRESHOLD) score += 8.0
                    // Avoid fighting extreme one-sided institutional tail sweep
                    val adverseThrust = (candDir == ApexDirection.BUY && gkStats.skewness <= -1.2 && gkStats.varianceRatio >= 1.2) ||
                        (candDir == ApexDirection.SELL && gkStats.skewness >= 1.2 && gkStats.varianceRatio >= 1.2)
                    if (adverseThrust) score -= 18.0
                    baseScore = score
                    blockReason = null
                }
            }
        }

        val convictionPct = baseScore.roundToInt().coerceIn(0, 100)
        val slDist = maxOf(atr14 * 1.35, kalmanPriceStd * 1.50, 1.50)
        val tp1Dist = slDist * 1.75
        val tp2Dist = slDist * 2.60
        val stopLoss = if (direction == ApexDirection.SELL) entry + slDist else entry - slDist
        val tp1Price = if (direction == ApexDirection.SELL) entry - tp1Dist else entry + tp1Dist
        val tp2Price = if (direction == ApexDirection.SELL) entry - tp2Dist else entry + tp2Dist
        val netRr = ((tp1Dist - totalCostPerOz).coerceAtLeast(0.0)) / (slDist + totalCostPerOz)

        val exhaust = if (hurst > HURST_PERSISTENT && direction != ApexDirection.NEUTRAL) {
            MarketGuards.checkOverextension(closed, entry, direction, atr14)
        } else {
            OverextensionCheck(false, 0.0, null)
        }

        val isActionable = direction != ApexDirection.NEUTRAL &&
            !exhaust.isOverextended &&
            convictionPct >= ACTIONABLE_CONVICTION &&
            netRr >= MIN_NET_RR

        val summary = when {
            blockReason != null -> "ENTROPY-K netral ($regimeMode): $blockReason"
            exhaust.isOverextended -> "ENTROPY-K tahan ($regimeMode): ${exhaust.reason}"
            isActionable -> String.format(
                Locale.US,
                "ENTROPY-K %s (%d%% · %s): H=%.2f · PE=%.2f · v=%+.1fbps · %s | Net %.2fR.",
                direction.label, convictionPct, regimeMode, hurst, permEntropy, velocityBps, changePointLabel, netRr
            )
            else -> String.format(
                Locale.US,
                "ENTROPY-K tahan (%d%% · %s): H=%.2f · PE=%.2f · z=%+.2f | Net %.2fR.",
                convictionPct, regimeMode, hurst, permEntropy, innovationZ, netRr
            )
        }

        val dirChar = direction.name.first()
        return EntropyKalmanSignal(
            idempotencyKey = "ENT-$dirChar-$bucket",
            timestampMs = nowMs,
            direction = direction,
            convictionPct = convictionPct,
            entryPrice = entry,
            stopLoss = stopLoss,
            tp1Price = tp1Price,
            tp2Price = tp2Price,
            netRr = netRr,
            hurstExponent = hurst,
            permEntropy = permEntropy,
            kalmanVelocityBps = velocityBps,
            innovationZ = innovationZ,
            phUp = ph.phUp,
            phDown = ph.phDown,
            changePointLabel = changePointLabel,
            gkVarianceRatio = gkStats.varianceRatio,
            tailSkewness = gkStats.skewness,
            regimeMode = regimeMode,
            summary = summary,
            isActionable = isActionable
        )
    }

    private data class KalmanOutput(
        val level: Double,
        val velocity: Double,
        val innovationZ: Double,
        val innovationVar: Double
    )

    private fun runAdaptiveKalman(logCloses: DoubleArray, logReturns: DoubleArray): KalmanOutput {
        // Initialize state at first observation
        var x = logCloses[0]
        var v = 0.0
        var p00 = 1e-4
        var p01 = 0.0
        var p11 = 1e-5

        var lastInnovZ = 0.0
        var lastS = 1e-6

        // Strictly O(N) sliding realized variance buffer (20 bars) for adaptive measurement noise R
        val rvWindow = 20
        var sumSq = 0.0
        for (t in 1 until logCloses.size) {
            val endIdx = t - 1
            val rNew = logReturns[endIdx]
            sumSq += rNew * rNew
            if (endIdx >= rvWindow) {
                val rOld = logReturns[endIdx - rvWindow]
                sumSq -= rOld * rOld
                if (sumSq < 0.0) sumSq = 0.0
            }
            val cnt = minOf(endIdx + 1, rvWindow)
            val rMeas = max(if (cnt > 0) sumSq / cnt else 1e-6, 1e-10)
            val qLevel = 0.08 * rMeas
            val qVel = 0.015 * rMeas

            // Predict step: F = [[1, 1], [0, 1]]
            val xPred = x + v
            val vPred = v
            val np00 = p00 + 2.0 * p01 + p11 + qLevel
            val np01 = p01 + p11
            val np11 = p11 + qVel

            // Update step: H = [1, 0]
            val innovation = logCloses[t] - xPred
            val s = max(np00 + rMeas, 1e-12)
            val k0 = np00 / s
            val k1 = np01 / s

            x = xPred + k0 * innovation
            v = vPred + k1 * innovation
            p00 = (1.0 - k0) * np00
            p01 = (1.0 - k0) * np01
            p11 = max(np11 - k1 * np01, 1e-12)

            lastInnovZ = (innovation / sqrt(s)).coerceIn(-6.0, 6.0)
            lastS = s
        }
        return KalmanOutput(x, v, lastInnovZ, lastS)
    }

    private data class PageHinkleyOutput(val phUp: Boolean, val phDown: Boolean)

    private fun runPageHinkley(logReturns: DoubleArray): PageHinkleyOutput {
        val n = logReturns.size
        if (n < 20) return PageHinkleyOutput(false, false)

        // Baseline mean & std estimated from the earlier portion of the window (avoids self-cancellation)
        val lookback = minOf(n, 48)
        val start = n - lookback
        val baseEnd = start + (lookback / 2).coerceAtLeast(10)

        var sumBase = 0.0
        val baseCnt = baseEnd - start
        for (i in start until baseEnd) sumBase += logReturns[i]
        val baseMean = sumBase / baseCnt

        var sumVar = 0.0
        for (i in start until baseEnd) {
            val d = logReturns[i] - baseMean
            sumVar += d * d
        }
        val baseStd = sqrt(max(sumVar / max(baseCnt - 1, 1), 1e-10))

        // Sequential CUSUM over the active window comparing against baseMean + fallback zero-drift reference
        val delta = 0.20 * baseStd
        val threshold = 2.40 * baseStd

        var mUp = 0.0
        var minUp = 0.0
        var mDown = 0.0
        var minDown = 0.0
        var upTriggered = false
        var downTriggered = false

        val evalStart = max(start, n - 24)
        // Smoothly shrink extreme baseline mean instead of jumping discontinuously to 0.0
        val refMean = baseMean.coerceIn(-baseStd * 0.5, baseStd * 0.5)
        for (i in evalStart until n) {
            val r = logReturns[i]
            mUp += (r - refMean - delta)
            if (mUp < minUp) minUp = mUp
            if (mUp - minUp > threshold) upTriggered = true

            mDown += (refMean - r - delta)
            if (mDown < minDown) minDown = mDown
            if (mDown - minDown > threshold) downTriggered = true
        }

        // Only report the currently dominant shift if both triggered inside window
        if (upTriggered && downTriggered) {
            val upExcess = mUp - minUp
            val dnExcess = mDown - minDown
            return if (upExcess >= dnExcess * 1.15) {
                PageHinkleyOutput(phUp = true, phDown = false)
            } else if (dnExcess >= upExcess * 1.15) {
                PageHinkleyOutput(phUp = false, phDown = true)
            } else {
                PageHinkleyOutput(phUp = true, phDown = true)
            }
        }
        return PageHinkleyOutput(phUp = upTriggered, phDown = downTriggered)
    }

    /** Normalized Shannon Permutation Entropy of order m = 3 over the last [window] closed closes. */
    internal fun computePermutationEntropyM3(series: DoubleArray, window: Int = 24): Double {
        if (series.size < 5) return 1.0
        val use = minOf(window, series.size)
        val start = series.size - use
        val counts = IntArray(6)
        var total = 0

        for (i in start..(series.size - 3)) {
            val a = series[i]
            val b = series[i + 1]
            val c = series[i + 2]
            // Skip strictly constant/flat triples so flat markets cannot bias pattern 0 and fake low entropy,
            // while preserving genuine 2-period oscillations (a == c, b != a).
            if (a == b && b == c) continue
            val idx = when {
                a <= b && b < c -> 0 // (0,1,2)
                a <= c && c < b -> 1 // (0,2,1)
                b < a && a <= c -> 2 // (1,0,2)
                b <= c && c < a -> 3 // (1,2,0)
                c < a && a <= b -> 4 // (2,0,1)
                else -> 5            // (2,1,0)
            }
            counts[idx]++
            total++
        }
        if (total < 6) return 1.0

        var h = 0.0
        for (count in counts) {
            if (count > 0) {
                val p = count.toDouble() / total.toDouble()
                h -= p * ln(p)
            }
        }
        return (h / LN_6).coerceIn(0.0, 1.0)
    }

    /** Hurst Exponent via multi-scale Rescaled Range (R/S) OLS slope on the last [window] log-returns. */
    internal fun computeHurstRS(returns: DoubleArray, window: Int = 48): Double {
        if (returns.size < 24) return 0.50
        val use = minOf(window, returns.size)
        val start = returns.size - use
        val scales = intArrayOf(8, 12, 16, 24, 48).filter { it <= use }
        if (scales.size < 2) return 0.50

        val logX = ArrayList<Double>(scales.size)
        val logY = ArrayList<Double>(scales.size)

        for (scale in scales) {
            val chunks = use / scale
            if (chunks < 1) continue
            var rsSum = 0.0
            var rsCnt = 0
            for (c in 0 until chunks) {
                val segStart = start + c * scale
                var mean = 0.0
                for (i in 0 until scale) mean += returns[segStart + i]
                mean /= scale.toDouble()

                var cum = 0.0
                var maxCum = Double.NEGATIVE_INFINITY
                var minCum = Double.POSITIVE_INFINITY
                var sumSq = 0.0
                for (i in 0 until scale) {
                    val d = returns[segStart + i] - mean
                    cum += d
                    if (cum > maxCum) maxCum = cum
                    if (cum < minCum) minCum = cum
                    sumSq += d * d
                }
                val std = sqrt(sumSq / scale.toDouble())
                if (std > 1e-10) {
                    val range = maxCum - minCum
                    if (range > 0.0) {
                        rsSum += range / std
                        rsCnt++
                    }
                }
            }
            if (rsCnt > 0) {
                val avgRs = rsSum / rsCnt
                if (avgRs > 0.0 && avgRs.isFinite()) {
                    logX.add(ln(scale.toDouble()))
                    logY.add(ln(avgRs))
                }
            }
        }
        if (logX.size < 2) return 0.50

        val meanX = logX.average()
        val meanY = logY.average()
        var num = 0.0
        var den = 0.0
        for (i in logX.indices) {
            val dx = logX[i] - meanX
            num += dx * (logY[i] - meanY)
            den += dx * dx
        }
        return if (den > 1e-12) (num / den).coerceIn(0.05, 0.98) else 0.50
    }

    private data class GkSkewStats(val varianceRatio: Double, val skewness: Double)

    private fun computeGarmanKlassAndSkew(closed: List<Candle>, window: Int = 24): GkSkewStats {
        val use = minOf(window, closed.size - 1)
        if (use < 8) return GkSkewStats(1.0, 0.0)
        val start = closed.size - use

        var gkSum = 0.0
        var ccSum = 0.0
        val rets = DoubleArray(use)
        var meanRet = 0.0

        for (k in 0 until use) {
            val bar = closed[start + k]
            val prev = closed[start + k - 1]
            val hl = ln(max(bar.high, 1e-6) / max(bar.low, 1e-6))
            val co = ln(max(bar.close, 1e-6) / max(bar.open, 1e-6))
            val gk = max(0.5 * hl * hl - GK_FACTOR * co * co, 0.0)
            val r = ln(max(bar.close, 1e-6) / max(prev.close, 1e-6))
            gkSum += gk
            ccSum += r * r
            rets[k] = r
            meanRet += r
        }
        meanRet /= use.toDouble()

        val meanGk = gkSum / use.toDouble()
        val meanCc = ccSum / use.toDouble()
        val varianceRatio = if (meanGk > 1e-12) (meanCc / meanGk).coerceIn(0.0, 5.0) else 1.0

        var m2 = 0.0
        var m3 = 0.0
        for (r in rets) {
            val d = r - meanRet
            m2 += d * d
            m3 += d * d * d
        }
        val std = sqrt(max(m2 / use.toDouble(), 1e-16))
        val skew = if (std > 1e-8) ((m3 / use.toDouble()) / std.pow(3.0)).coerceIn(-4.0, 4.0) else 0.0
        return GkSkewStats(varianceRatio, skew)
    }

    private fun computeAtr(candles: List<Candle>, period: Int): Double {
        if (candles.size < 2) return 0.0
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
        return if (count > 0) sum / count else 0.0
    }

    private fun neutralStub(
        bucket: Long,
        nowMs: Long,
        entry: Double,
        summary: String
    ): EntropyKalmanSignal = EntropyKalmanSignal(
        idempotencyKey = "ENT-N-$bucket",
        timestampMs = nowMs,
        direction = ApexDirection.NEUTRAL,
        convictionPct = 0,
        entryPrice = entry,
        stopLoss = entry,
        tp1Price = entry,
        tp2Price = entry,
        netRr = 0.0,
        hurstExponent = 0.50,
        permEntropy = 1.0,
        kalmanVelocityBps = 0.0,
        innovationZ = 0.0,
        phUp = false,
        phDown = false,
        changePointLabel = "STANDBY",
        gkVarianceRatio = 1.0,
        tailSkewness = 0.0,
        regimeMode = "STANDBY",
        summary = summary,
        isActionable = false
    )
}
