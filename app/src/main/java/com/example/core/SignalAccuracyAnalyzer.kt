package com.example.core

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure on-device signal accuracy diagnostics covering the 3 highest-impact quant feedback loops:
 * 1. Audit MAE/MFE (Maximum Adverse / Favorable Excursion) -> detects tight SL noise-stops & late exits
 * 2. Regime x Session Matrix -> identifies exact weather pockets to stay active vs stand-down
 * 3. Shadow / Live vs OOS Drift Monitor -> detects real-world edge decay early
 */
@Immutable
data class MaeMfeSummary(
    val sampleTrades: Int,
    val scopeLabel: String,
    val winCount: Int,
    val lossCount: Int,
    val winMaeMedianR: Double,
    val winMaeP75R: Double,
    val winMfeMedianR: Double,
    val lossMfeMedianR: Double,
    val lossMfeP75R: Double,
    val tightSlRiskPct: Double,
    val prematureReversalPct: Double,
    val verdict: String,
    val insight: String
)

@Immutable
data class RegimeSessionCell(
    val regime: String,
    val session: String,
    val trades: Int,
    val wins: Int,
    val losses: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val netR: Double,
    val expectancyR: Double,
    val status: String // "HIDUP", "NETRAL", "HINDARI", "KURANG"
)

@Immutable
data class RegimeSessionMatrix(
    val scopeLabel: String,
    val totalTrades: Int,
    val cells: List<RegimeSessionCell>,
    val bestCell: RegimeSessionCell?,
    val worstAvoidCell: RegimeSessionCell?,
    val summary: String
)

@Immutable
data class ShadowDriftReport(
    val liveTrades: Int,
    val liveWins: Int,
    val liveLosses: Int,
    val liveWinRatePct: Double,
    val liveNetR: Double,
    val liveExpectancyR: Double,
    val liveMaxDrawdownR: Double,
    val oosTrades: Int,
    val oosWinRatePct: Double,
    val oosExpectancyR: Double,
    val oosMaxDrawdownR: Double,
    val expectancyDeltaR: Double,
    val winRateDeltaPct: Double,
    val verdict: String, // "WARMUP", "OUTPERFORM", "ALIGNED", "WATCH", "DECAY"
    val reason: String
)

object SignalAccuracyAnalyzer {

    const val MIN_MAE_MFE_SAMPLES = 8
    const val MIN_CELL_SAMPLES = 5
    const val MIN_DRIFT_LIVE_TRADES = 10

    /**
     * Strictly causal regime label using ONLY bars at or before [idx].
     * Reuses simple Kaufman Efficiency Ratio (14) + ATR ratio (14 vs 56 baseline).
     */
    fun classifyBarRegime(bars: List<Candle>, idx: Int): String {
        if (idx < 15 || idx >= bars.size) return "NETRAL"
        val start = idx - 14
        val netMove = abs(bars[idx].close - bars[start].close)
        var pathLen = 0.0
        var trSum14 = 0.0
        for (k in (start + 1)..idx) {
            val c = bars[k]
            val p = bars[k - 1].close
            pathLen += abs(c.close - p)
            trSum14 += max(c.high - c.low, max(abs(c.high - p), abs(c.low - p)))
        }
        val er = if (pathLen > 1e-6) (netMove / pathLen).coerceIn(0.0, 1.0) else 0.0
        val atr14 = trSum14 / 14.0

        val baseStart = max(1, idx - 56)
        var trSumBase = 0.0
        var baseCnt = 0
        for (k in baseStart..idx) {
            val c = bars[k]
            val p = bars[k - 1].close
            trSumBase += max(c.high - c.low, max(abs(c.high - p), abs(c.low - p)))
            baseCnt++
        }
        val atrBase = if (baseCnt > 0) trSumBase / baseCnt else atr14
        val volRatio = if (atrBase > 1e-6) atr14 / atrBase else 1.0

        return when {
            er >= 0.42 -> "TREND"
            er <= 0.22 && volRatio > 1.25 -> "CHOPPY"
            volRatio >= 1.45 -> "EXPAND"
            else -> "RANGE"
        }
    }

    fun compactSessionLabel(session: MarketSession): String = when (session) {
        MarketSession.ASIA_ACCUMULATION -> "ASIA"
        MarketSession.LONDON_KILLZONE -> "LONDON"
        MarketSession.LDN_NY_OVERLAP -> "OVERLAP"
        MarketSession.NY_LATE_DRAIN -> "NY"
        MarketSession.ROLLOVER_BLACKOUT -> "ROLLOVER"
        MarketSession.WEEKEND_STANDBY -> "WEEKEND"
        MarketSession.INTER_SESSION -> "TRANSISI"
    }

    fun analyzeMaeMfe(
        trades: List<BacktestTradeRecord>,
        scopeLabel: String
    ): MaeMfeSummary {
        val valid = trades.filter { it.maeR.isFinite() && it.mfeR.isFinite() && it.maeR >= 0.0 && it.mfeR >= 0.0 }
        if (valid.isEmpty()) {
            return MaeMfeSummary(
                sampleTrades = 0,
                scopeLabel = scopeLabel,
                winCount = 0,
                lossCount = 0,
                winMaeMedianR = 0.0,
                winMaeP75R = 0.0,
                winMfeMedianR = 0.0,
                lossMfeMedianR = 0.0,
                lossMfeP75R = 0.0,
                tightSlRiskPct = 0.0,
                prematureReversalPct = 0.0,
                verdict = "KURANG",
                insight = "Belum ada sampel MAE/MFE pada $scopeLabel."
            )
        }
        val wins = valid.filter { it.rawNetR > 0.0 }
        val losses = valid.filter { it.rawNetR <= 0.0 }
        val winMaes = wins.map { it.maeR }.sorted()
        val winMfes = wins.map { it.mfeR }.sorted()
        val lossMfes = losses.map { it.mfeR }.sorted()

        val winMaeMed = percentile(winMaes, 50.0)
        val winMaeP75 = percentile(winMaes, 75.0)
        val winMfeMed = percentile(winMfes, 50.0)
        val lossMfeMed = percentile(lossMfes, 50.0)
        val lossMfeP75 = percentile(lossMfes, 75.0)

        val tightSlRiskPct = if (wins.isNotEmpty()) {
            (wins.count { it.maeR >= 0.75 }.toDouble() / wins.size) * 100.0
        } else 0.0
        val prematureReversalPct = if (losses.isNotEmpty()) {
            (losses.count { it.mfeR >= 0.60 }.toDouble() / losses.size) * 100.0
        } else 0.0

        val (verdict, insight) = when {
            valid.size < MIN_MAE_MFE_SAMPLES -> {
                "KURANG" to "Sampel ${valid.size} trade (<$MIN_MAE_MFE_SAMPLES) — belum cukup untuk vonis MAE/MFE."
            }
            prematureReversalPct >= 45.0 -> {
                "TP/BE KETAT" to String.format(
                    Locale.US,
                    "%.0f%% trade rugi sempat untung ≥+0.60R lalu berbalik — pertimbangkan geser BE lebih awal / TP1 lebih realistis.",
                    prematureReversalPct
                )
            }
            tightSlRiskPct >= 40.0 -> {
                "SL SEMPIT" to String.format(
                    Locale.US,
                    "%.0f%% pemenang sempat terseret ≥0.75R (P75 %.2fR) — SL mepet noise XAU, perbesar jarak SL atau perketat entry.",
                    tightSlRiskPct, winMaeP75
                )
            }
            lossMfeP75 < 0.35 && losses.size >= 4 -> {
                "ENTRY TELAT" to String.format(
                    Locale.US,
                    "75%% trade rugi tidak pernah tembus +%.2fR — masalah utama ada pada timing entry/arah.",
                    max(lossMfeP75, 0.01)
                )
            }
            else -> {
                "SEHAT" to String.format(
                    Locale.US,
                    "Proporsi SL/TP seimbang: pemenang ditarik median %.2fR, rugi sempat naik median +%.2fR.",
                    winMaeMed, lossMfeMed
                )
            }
        }

        return MaeMfeSummary(
            sampleTrades = valid.size,
            scopeLabel = scopeLabel,
            winCount = wins.size,
            lossCount = losses.size,
            winMaeMedianR = winMaeMed,
            winMaeP75R = winMaeP75,
            winMfeMedianR = winMfeMed,
            lossMfeMedianR = lossMfeMed,
            lossMfeP75R = lossMfeP75,
            tightSlRiskPct = tightSlRiskPct,
            prematureReversalPct = prematureReversalPct,
            verdict = verdict,
            insight = insight
        )
    }

    fun buildRegimeSessionMatrix(
        trades: List<BacktestTradeRecord>,
        scopeLabel: String
    ): RegimeSessionMatrix {
        if (trades.isEmpty()) {
            return RegimeSessionMatrix(
                scopeLabel = scopeLabel,
                totalTrades = 0,
                cells = emptyList(),
                bestCell = null,
                worstAvoidCell = null,
                summary = "Belum ada trade untuk matriks Rezim × Sesi."
            )
        }
        val grouped = trades.groupBy { t ->
            val reg = t.regimeLabel.ifBlank { "NETRAL" }
            val ses = t.sessionLabel.ifBlank { compactSessionLabel(MarketSessionClock.currentSession(t.openTsMs)) }
            reg to ses
        }
        val cells = grouped.entries.map { (key, list) ->
            val wins = list.count { it.rawNetR > 0.0 }
            val losses = list.size - wins
            val sumWin = list.filter { it.rawNetR > 0.0 }.sumOf { it.rawNetR }
            val sumLoss = list.filter { it.rawNetR <= 0.0 }.sumOf { abs(it.rawNetR) }
            val netR = list.sumOf { it.rawNetR }
            val wr = (wins.toDouble() / list.size) * 100.0
            val pf = when {
                sumLoss > 1e-6 -> sumWin / sumLoss
                sumWin > 0.0 -> 9.99
                else -> 0.0
            }
            val expR = netR / list.size
            val status = when {
                list.size < MIN_CELL_SAMPLES -> "KURANG"
                netR > 0.0 && pf >= 1.25 -> "HIDUP"
                netR < 0.0 && pf < 0.90 -> "HINDARI"
                else -> "NETRAL"
            }
            RegimeSessionCell(
                regime = key.first,
                session = key.second,
                trades = list.size,
                wins = wins,
                losses = losses,
                winRatePct = wr,
                profitFactor = pf,
                netR = netR,
                expectancyR = expR,
                status = status
            )
        }.sortedWith(compareByDescending<RegimeSessionCell> { it.status == "HIDUP" }
            .thenByDescending { it.trades >= MIN_CELL_SAMPLES }
            .thenByDescending { it.netR })

        val qualified = cells.filter { it.trades >= MIN_CELL_SAMPLES }
        val best = qualified.filter { it.status == "HIDUP" }.maxByOrNull { it.netR }
        val worst = qualified.filter { it.status == "HINDARI" }.minByOrNull { it.netR }
        val summary = when {
            best != null && worst != null -> String.format(
                Locale.US,
                "Terkuat: %s×%s (%+.1fR, PF %.2f) · Hindari: %s×%s (%+.1fR, PF %.2f)",
                best.regime, best.session, best.netR, best.profitFactor,
                worst.regime, worst.session, worst.netR, worst.profitFactor
            )
            best != null -> String.format(
                Locale.US,
                "Terkuat: %s×%s (%+.1fR, PF %.2f) · belum ada zona HINDARI jelas.",
                best.regime, best.session, best.netR, best.profitFactor
            )
            worst != null -> String.format(
                Locale.US,
                "No-Trade Zone: %s×%s (%+.1fR, PF %.2f) — layak dimatikan sementara.",
                worst.regime, worst.session, worst.netR, worst.profitFactor
            )
            else -> "Belum ada kantong Rezim × Sesi dengan ≥$MIN_CELL_SAMPLES trade."
        }
        return RegimeSessionMatrix(
            scopeLabel = scopeLabel,
            totalTrades = trades.size,
            cells = cells,
            bestCell = best,
            worstAvoidCell = worst,
            summary = summary
        )
    }

    /**
     * Compares live resolved/shadow signals against the active backtest Out-of-Sample expectation.
     */
    fun evaluateShadowDrift(
        signals: List<TradingSignal>,
        oosRow: BacktestRow?
    ): ShadowDriftReport {
        val resolved = signals
            .filter { it.realizedR != null && it.realizedR.isFinite() }
            .sortedBy { it.timestampMs }
        val liveTrades = resolved.size
        var liveWins = 0
        var liveLosses = 0
        var eq = 0.0
        var peak = 0.0
        var maxDd = 0.0
        for (s in resolved) {
            val r = s.realizedR ?: continue
            if (r > 0.0) liveWins++ else liveLosses++
            eq += r
            if (eq > peak) peak = eq
            val dd = peak - eq
            if (dd > maxDd) maxDd = dd
        }
        val liveWr = if (liveTrades > 0) (liveWins.toDouble() / liveTrades) * 100.0 else 0.0
        val liveExp = if (liveTrades > 0) eq / liveTrades else 0.0

        val oosTrades = oosRow?.totalTrades ?: 0
        val oosWr = oosRow?.winRatePct ?: 0.0
        val oosExp = oosRow?.expectancyR ?: 0.0
        val oosDd = oosRow?.maxDrawdownR ?: 0.0
        val expDelta = liveExp - oosExp
        val wrDelta = liveWr - oosWr

        val (verdict, reason) = when {
            oosRow == null || oosTrades < 5 -> {
                "WARMUP" to "Jalankan backtest dulu agar pembanding OOS tersedia."
            }
            liveTrades < MIN_DRIFT_LIVE_TRADES -> {
                "WARMUP" to "Butuh $MIN_DRIFT_LIVE_TRADES sinyal live selesai (saat ini $liveTrades) untuk uji drift."
            }
            expDelta <= -0.30 || (oosDd > 0.5 && maxDd > oosDd * 1.50 && eq < 0.0) -> {
                "DECAY" to String.format(
                    Locale.US,
                    "Drift negatif tajam: ekspektasi live %+.2fR vs OOS %+.2fR (DD %.2fR vs %.2fR) — tahan/kurangi lot setengah.",
                    liveExp, oosExp, maxDd, oosDd
                )
            }
            expDelta <= -0.15 || wrDelta <= -12.0 -> {
                "WATCH" to String.format(
                    Locale.US,
                    "Performa live melambat (%+.2fR/trade vs OOS %+.2fR/trade) — pantau ketat slippage & rezim.",
                    liveExp, oosExp
                )
            }
            expDelta >= 0.15 && liveExp > 0.0 -> {
                "OUTPERFORM" to String.format(
                    Locale.US,
                    "Live melampaui OOS (%+.2fR vs %+.2fR/trade) — tetap disiplin risiko, jangan over-leverage.",
                    liveExp, oosExp
                )
            }
            else -> {
                "ALIGNED" to String.format(
                    Locale.US,
                    "Live selaras dengan OOS (%+.2fR vs %+.2fR/trade, WR %.0f%% vs %.0f%%).",
                    liveExp, oosExp, liveWr, oosWr
                )
            }
        }

        return ShadowDriftReport(
            liveTrades = liveTrades,
            liveWins = liveWins,
            liveLosses = liveLosses,
            liveWinRatePct = liveWr,
            liveNetR = eq,
            liveExpectancyR = liveExp,
            liveMaxDrawdownR = maxDd,
            oosTrades = oosTrades,
            oosWinRatePct = oosWr,
            oosExpectancyR = oosExp,
            oosMaxDrawdownR = oosDd,
            expectancyDeltaR = expDelta,
            winRateDeltaPct = wrDelta,
            verdict = verdict,
            reason = reason
        )
    }

    fun maeMfeToJson(m: MaeMfeSummary): JSONObject = JSONObject()
        .put("sampleTrades", m.sampleTrades)
        .put("scopeLabel", m.scopeLabel)
        .put("winCount", m.winCount)
        .put("lossCount", m.lossCount)
        .put("winMaeMedianR", m.winMaeMedianR)
        .put("winMaeP75R", m.winMaeP75R)
        .put("winMfeMedianR", m.winMfeMedianR)
        .put("lossMfeMedianR", m.lossMfeMedianR)
        .put("lossMfeP75R", m.lossMfeP75R)
        .put("tightSlRiskPct", m.tightSlRiskPct)
        .put("prematureReversalPct", m.prematureReversalPct)
        .put("verdict", m.verdict)
        .put("insight", m.insight)

    fun matrixToJson(matrix: RegimeSessionMatrix): JSONObject {
        val arr = JSONArray()
        matrix.cells.forEach { c ->
            arr.put(
                JSONObject()
                    .put("regime", c.regime)
                    .put("session", c.session)
                    .put("trades", c.trades)
                    .put("wins", c.wins)
                    .put("losses", c.losses)
                    .put("winRatePct", c.winRatePct)
                    .put("profitFactor", c.profitFactor)
                    .put("netR", c.netR)
                    .put("expectancyR", c.expectancyR)
                    .put("status", c.status)
            )
        }
        return JSONObject()
            .put("scopeLabel", matrix.scopeLabel)
            .put("totalTrades", matrix.totalTrades)
            .put("summary", matrix.summary)
            .put("cells", arr)
    }

    private fun percentile(sorted: List<Double>, p: Double): Double {
        if (sorted.isEmpty()) return 0.0
        if (sorted.size == 1) return sorted[0]
        val idx = ((p / 100.0) * (sorted.size - 1)).coerceIn(0.0, (sorted.size - 1).toDouble())
        val lo = idx.toInt()
        val hi = min(lo + 1, sorted.size - 1)
        val frac = idx - lo
        return sorted[lo] + (sorted[hi] - sorted[lo]) * frac
    }
}
