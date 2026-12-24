package com.example.core

import androidx.compose.runtime.Immutable
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

@Immutable
data class RelValFactorVote(
    val id: String,
    val name: String,
    val readout: String,
    val vote: Int, // -1, 0, +1
    val weight: Double
)

@Immutable
data class RelValSpreadSignal(
    val idempotencyKey: String,
    val timestampMs: Long,
    val direction: ApexDirection,
    val convictionPct: Int,
    val entryPrice: Double,
    val stopLoss: Double,
    val tp1Price: Double,
    val tp2Price: Double,
    val netRr: Double,
    val gsrSpreadPct: Double?,
    val dxyAlphaPct: Double?,
    val basisOffsetUsd: Double,
    val onlineInputs: Int,
    val factors: List<RelValFactorVote>,
    val summary: String,
    val isActionable: Boolean
)

/**
 * RELVAL-G V1 — Ninth Strictly Orthogonal Engine (Cross-Asset Relative Value & Cointegration Proxy).
 * ZERO extra network requests: reuses already-fetched XAG, DXY, US10Y, GC=F basis, and XAU M15 bars (< 0.05 ms).
 * Strictly honest: when fewer than 2 real cross-asset inputs are online, stays OFFLINE/NEUTRAL (no fake guesses).
 *
 * Distinct tactics NOT present in MACRO-X or any other engine:
 * 1. Gold-Silver Ratio (GSR) Relative-Strength Spread (XAG% lead vs XAU% intraday move)
 * 2. Beta-Adjusted XAU vs DXY Residual Alpha (timestamp-aligned M15 bucket regression alpha vs -1.25×DXY)
 * 3. US10Y Yield Elasticity / Safe-Haven Bid (XAU resilience during rising yields or weakness on falling yields)
 * 4. Spot-vs-Futures Basis Stretch (real GC=F contango/backwardation residual when valid)
 * 5. Cross-Asset Dispersion Guard (vetoes conflicting relative-value spreads)
 */
object RelValSpreadEngine {

    const val ACTIONABLE_CONVICTION_THRESHOLD = 60
    private const val MIN_AGREEING_FACTORS = 3
    private const val MIN_NET_RR = 1.15
    private const val DXY_BETA = -1.25

    fun evaluate(
        nowMs: Long,
        quote: LiveQuote?,
        candlesM15: List<Candle>,
        macro: MacroSnapshot,
        basisOffsetUsd: Double = 0.0,
        basisAnomalySkipped: Boolean = false,
        extraCostPerOzUsd: Double = 0.0
    ): RelValSpreadSignal {
        val entry = quote?.mid ?: candlesM15.lastOrNull()?.close ?: 0.0
        val spread = quote?.spreadPrice?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.25
        val totalCostPerOz = spread + extraCostPerOzUsd.coerceAtLeast(0.0)
        val rawAtr14 = simpleAtr(candlesM15, 14)
        val atr14 = max(rawAtr14, 1.5)
        val isMacroStale = macro.updatedAtMs <= 0L || (nowMs - macro.updatedAtMs) > 25L * 60_000L

        val lookback = 96.coerceAtMost(candlesM15.size - 1)
        val xauRecentPct = if (lookback >= 16 && entry.isFinite() && entry > 0.0) {
            val base = candlesM15[candlesM15.size - 1 - lookback].close
            if (base.isFinite() && base > 0.0) ((entry - base) / base) * 100.0 else null
        } else null

        var onlineInputs = 0

        // 1. Gold-Silver Ratio (GSR) Relative Strength Spread
        val (gsrVote, gsrReadout, gsrSpread) = run {
            val xagChg = macro.xagChangePct
            if (xagChg != null && xauRecentPct != null) {
                onlineInputs++
                val spreadDiff = xagChg - xauRecentPct // positive => silver outperforming gold (risk-on metals bid)
                val v = when {
                    xagChg >= 0.35 && spreadDiff >= 0.15 -> 1
                    xagChg <= -0.35 && spreadDiff <= -0.15 -> -1
                    xagChg >= 0.55 && xauRecentPct >= 0.0 -> 1
                    xagChg <= -0.55 && xauRecentPct <= 0.0 -> -1
                    else -> 0
                }
                Triple(v, String.format(Locale.US, "XAG-XAU %+.2f%% (XAG %+.2f%%)", spreadDiff, xagChg), spreadDiff)
            } else {
                Triple(0, "Data GSR offline", null)
            }
        }

        // 2. Beta-Adjusted XAU vs DXY Residual Alpha (strictly timestamp-bucket aligned!)
        val (alphaVote, alphaReadout, alphaVal) = computeDxyResidualAlpha(candlesM15, macro.dxyCandles, macro.dxyChangePct, xauRecentPct)
        if (alphaVal != null) onlineInputs++

        // 3. US10Y Elasticity / Safe-Haven Demand Test
        val (elVote, elReadout) = run {
            val yChg = macro.us10yChangePct
            if (yChg != null && xauRecentPct != null) {
                onlineInputs++
                val v = when {
                    // Gold rallying DESPITE rising yields = strong institutional safe-haven bid
                    yChg >= 0.35 && xauRecentPct >= 0.12 -> 1
                    // Gold falling DESPITE falling yields = aggressive liquidation / distribution
                    yChg <= -0.35 && xauRecentPct <= -0.12 -> -1
                    // Classic inverse tailwind alignment when both strong
                    yChg <= -0.60 && xauRecentPct >= 0.08 -> 1
                    yChg >= 0.60 && xauRecentPct <= -0.08 -> -1
                    else -> 0
                }
                val tag = when {
                    yChg >= 0.35 && xauRecentPct >= 0.12 -> "Safe-haven bid"
                    yChg <= -0.35 && xauRecentPct <= -0.12 -> "Distribusi emas"
                    else -> "Normal"
                }
                v to String.format(Locale.US, "%s (10Y %+.2f%%)", tag, yChg)
            } else {
                0 to "Data US10Y offline"
            }
        }

        // 4. Spot-vs-Futures Basis Calibration Stretch (valid only when GC=F basis active & clean)
        val hasBasis = !basisAnomalySkipped && abs(basisOffsetUsd) >= 0.5 && abs(basisOffsetUsd) <= 120.0
        val (basisVote, basisReadout) = if (hasBasis && xauRecentPct != null) {
            onlineInputs++
            // Healthy XAU contango is typically -$25..-$5 (futures above spot => spot-futures offset negative)
            // When Spot surges closer/above futures with positive price drift => real spot demand!
            when {
                basisOffsetUsd >= -4.0 && xauRecentPct >= 0.10 -> 1 to String.format(Locale.US, "Spot kuat (%+.1f USD)", basisOffsetUsd)
                basisOffsetUsd <= -45.0 && xauRecentPct <= -0.10 -> -1 to String.format(Locale.US, "Contango berat (%+.1f)", basisOffsetUsd)
                else -> 0 to String.format(Locale.US, "Basis normal (%+.1f)", basisOffsetUsd)
            }
        } else {
            0 to if (basisAnomalySkipped) "Basis anomali (dilewati)" else "Basis futures netral"
        }

        // 5. Cross-Asset Dispersion / Agreement Guard (never fires on conflict)
        val rawVotes = listOf(gsrVote, alphaVote, elVote, basisVote)
        val posCount = rawVotes.count { it > 0 }
        val negCount = rawVotes.count { it < 0 }
        val dispVote = when {
            posCount >= 2 && negCount == 0 -> 1
            negCount >= 2 && posCount == 0 -> -1
            else -> 0
        }
        val dispReadout = when {
            onlineInputs < 2 -> "Feed lintas aset < 2"
            posCount > 0 && negCount > 0 -> "Dispersi konflik ($posCount vs $negCount)"
            dispVote != 0 -> "Selaras ($onlineInputs aset aktif)"
            else -> "Netral ($onlineInputs aset aktif)"
        }

        val factors = listOf(
            RelValFactorVote("gsr_rel", "Spread Rasio Emas/Perak", gsrReadout, gsrVote, 0.24),
            RelValFactorVote("dxy_alpha", "Alpha XAU vs DXY Beta", alphaReadout, alphaVote, 0.26),
            RelValFactorVote("yield_el", "Elastisitas Yield US10Y", elReadout, elVote, 0.20),
            RelValFactorVote("basis_z", "Basis Spot vs Futures", basisReadout, basisVote, 0.14),
            RelValFactorVote("rv_disp", "Konsistensi Lintas Aset", dispReadout, dispVote, 0.16)
        )

        val isAlive = entry.isFinite() && entry > 0.0 && (candlesM15.size < 14 || (rawAtr14 > 0.25 && rawAtr14 / entry >= 0.00035))
        val isOnline = onlineInputs >= 2 && entry.isFinite() && entry > 0.0 && !isMacroStale
        val rawScore = if (isOnline) factors.sumOf { it.vote * it.weight } else 0.0
        val convictionPct = (abs(rawScore) * 100.0).roundToInt().coerceIn(0, 100)
        val direction = when {
            !isOnline -> ApexDirection.NEUTRAL
            posCount > 0 && negCount > 0 -> ApexDirection.NEUTRAL
            rawScore >= 0.28 -> ApexDirection.BUY
            rawScore <= -0.28 -> ApexDirection.SELL
            else -> ApexDirection.NEUTRAL
        }

        val agreeingCount = factors.count { f ->
            (direction == ApexDirection.BUY && f.vote > 0) ||
                (direction == ApexDirection.SELL && f.vote < 0)
        }

        val slDist = max(atr14 * 1.60, 2.5)
        val grossTp1Dist = slDist * 1.75
        val stopLoss = if (direction == ApexDirection.SELL) entry + slDist else entry - slDist
        val tp1Price = if (direction == ApexDirection.SELL) entry - grossTp1Dist else entry + grossTp1Dist
        val tp2Price = if (direction == ApexDirection.SELL) entry - slDist * 2.65 else entry + slDist * 2.65
        val netRr = ((grossTp1Dist - totalCostPerOz).coerceAtLeast(0.0)) / (slDist + totalCostPerOz)

        val isActionable = isOnline &&
            isAlive &&
            direction != ApexDirection.NEUTRAL &&
            agreeingCount >= MIN_AGREEING_FACTORS &&
            convictionPct >= ACTIONABLE_CONVICTION_THRESHOLD &&
            netRr >= MIN_NET_RR

        val summary = when {
            isMacroStale -> "RELVAL-G data makro usang (>25 mnt) — menunggu sinkronisasi lintas aset."
            !isOnline -> "RELVAL-G menunggu data lintas aset (XAG/DXY/US10Y/basis belum mencukupi)."
            !isAlive -> "RELVAL-G tertahan: volatilitas emas terlalu sepi."
            posCount > 0 && negCount > 0 -> "RELVAL-G netral: spread lintas aset saling bertentangan ($posCount bull vs $negCount bear)."
            isActionable -> "RELVAL-G ${direction.label} ($convictionPct%): nilai relatif $onlineInputs aset sepakat | Net ${String.format(Locale.US, "%.2fR", netRr)}."
            else -> "RELVAL-G netral ($convictionPct%): belum ada dislokasi relatif kuat dari $onlineInputs aset."
        }

        val bucket = (candlesM15.lastOrNull()?.timestampMs ?: nowMs) / (15L * 60_000L)
        return RelValSpreadSignal(
            idempotencyKey = "RVL|${direction.name}|$bucket",
            timestampMs = nowMs,
            direction = direction,
            convictionPct = convictionPct,
            entryPrice = entry,
            stopLoss = stopLoss,
            tp1Price = tp1Price,
            tp2Price = tp2Price,
            netRr = netRr,
            gsrSpreadPct = gsrSpread,
            dxyAlphaPct = alphaVal,
            basisOffsetUsd = if (hasBasis) basisOffsetUsd else 0.0,
            onlineInputs = onlineInputs,
            factors = factors,
            summary = summary,
            isActionable = isActionable
        )
    }

    private fun computeDxyResidualAlpha(
        xauBars: List<Candle>,
        dxyBars: List<Candle>,
        dxyChangePct: Double?,
        xauRecentPct: Double?
    ): Triple<Int, String, Double?> {
        val bucketMs = 15L * 60_000L
        if (xauBars.size >= 16 && dxyBars.size >= 16) {
            val xWin = if (xauBars.size > 64) xauBars.subList(xauBars.size - 64, xauBars.size) else xauBars
            val dWin = if (dxyBars.size > 64) dxyBars.subList(dxyBars.size - 64, dxyBars.size) else dxyBars
            val xMap = xWin.associateBy { it.timestampMs / bucketMs }
            val dMap = dWin.associateBy { it.timestampMs / bucketMs }
            val common = xMap.keys.intersect(dMap.keys).sorted()
            if (common.size >= 12) {
                val firstB = common[max(0, common.size - 16)]
                val lastB = common.last()
                val x0 = xMap[firstB]!!.close
                val x1 = xMap[lastB]!!.close
                val d0 = dMap[firstB]!!.close
                val d1 = dMap[lastB]!!.close
                if (x0 > 0.0 && d0 > 0.0) {
                    val xRet = ((x1 - x0) / x0) * 100.0
                    val dRet = ((d1 - d0) / d0) * 100.0
                    val alpha = xRet - (DXY_BETA * dRet)
                    val v = when {
                        alpha >= 0.22 -> 1
                        alpha <= -0.22 -> -1
                        else -> 0
                    }
                    return Triple(v, String.format(Locale.US, "Alpha %+.2f%% (M15 sinkron)", alpha), alpha)
                }
            }
        }
        // Honest fallback only when intraday % change for both is present
        if (dxyChangePct != null && xauRecentPct != null) {
            val alpha = xauRecentPct - (DXY_BETA * dxyChangePct)
            val v = when {
                alpha >= 0.30 -> 1
                alpha <= -0.30 -> -1
                else -> 0
            }
            return Triple(v, String.format(Locale.US, "Alpha %+.2f%% (est. harian)", alpha), alpha)
        }
        return Triple(0, "Data DXY alpha offline", null)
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
