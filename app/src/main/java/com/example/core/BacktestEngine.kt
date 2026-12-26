package com.example.core

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@Immutable
data class BacktestRow(
    val engineName: String,
    val totalTrades: Int,
    val wins: Int,
    val losses: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val totalNetR: Double,
    val maxDrawdownR: Double,
    val beProtectedNetR: Double = totalNetR,
    val breakevens: Int = 0,
    val timeStops: Int = 0,
    val beMaxDrawdownR: Double = maxDrawdownR,
    val maxLossStreak: Int = 0,
    val top3WinSharePct: Double = 0.0,
    val highCostTrades: Int = 0,
    val expectancyR: Double = if (totalTrades > 0) totalNetR / totalTrades else 0.0,
    val worstTradeR: Double = 0.0,
    val p5R: Double = 0.0,
    val p1R: Double = 0.0,
    val cvar5R: Double = 0.0,
    val tp1Wins: Int = 0,
    val beWinRatePct: Double = winRatePct,
    val beProfitFactor: Double = profitFactor,
    val beExpectancyR: Double = if (totalTrades > 0) beProtectedNetR / totalTrades else 0.0,
    val beWorstTradeR: Double = worstTradeR
) {
    val isHealthy: Boolean
        get() = totalTrades >= 5 && profitFactor >= 1.15 && winRatePct >= 40.0
}

@Immutable
data class WalkForwardFoldResult(
    val foldIndex: Int,
    val trainStartBar: Int,
    val trainEndBar: Int,
    val purgeEndBar: Int,
    val testStartBar: Int,
    val testEndBar: Int,
    val trainRow: BacktestRow,
    val testRow: BacktestRow
)

@Immutable
data class RollingWalkForwardReport(
    val folds: List<WalkForwardFoldResult>,
    val totalOosTrades: Int,
    val oosNetR: Double,
    val oosExpectancyR: Double,
    val oosWinRatePct: Double,
    val oosProfitFactor: Double,
    val oosMaxDrawdownR: Double,
    val oosWorstTradeR: Double,
    val oosP5R: Double,
    val oosP1R: Double,
    val oosCvar5R: Double,
    val oosBeNetR: Double,
    val oosBeProfitFactor: Double,
    val summary: String
)

@Immutable
data class BacktestTradeRecord(
    val engineName: String,
    val segment: String,
    val openTsMs: Long,
    val closeTsMs: Long,
    val direction: String,
    val entryPrice: Double,
    val stopLoss: Double,
    val tp1Price: Double,
    val spreadUsd: Double,
    val slippageUsd: Double,
    val commissionPerOzUsd: Double,
    val costR: Double,
    val exitReason: String,
    val rawNetR: Double,
    val beProtectedNetR: Double,
    val barsHeld: Int,
    val maeR: Double = 0.0,
    val mfeR: Double = 0.0,
    val regimeLabel: String = "",
    val sessionLabel: String = ""
)

@Immutable
data class BacktestReport(
    val barsTested: Int,
    val costDragPerTradeR: Double,
    val rows: List<BacktestRow>,
    val note: String,
    val walkForwardSummary: String = "",
    val bestHoursWib: String = "—",
    val worstHoursWib: String = "—",
    val spectraSummary: String = "",
    val inSampleRow: BacktestRow? = null,
    val outOfSampleRow: BacktestRow? = null,
    val trades: List<BacktestTradeRecord> = emptyList(),
    val rolloverSkippedBars: Int = 0,
    val highCostTrades: Int = 0,
    val costStressSummary: String = "",
    val basisOffsetUsd: Double = 0.0,
    val profileLabel: String = "Standar",
    val minSlPct: Double = 0.0,
    val minConsensusEngines: Int = 2,
    val includePulseV: Boolean = true,
    val onlyPrimeSessions: Boolean = false,
    val disableBeEngines: Set<String> = emptySet(),
    val oosGatePassed: Boolean = false,
    val consensusRowName: String = "Konsensus ≥2/7",
    val blockNyOpenWhipsaw: Boolean = false,
    val nyOpenSkippedBars: Int = 0,
    val closeBeforeGap: Boolean = true,
    val gapClosedCount: Int = 0,
    val skipHighVoteExhaustion: Boolean = false,
    val exhaustionSkippedBars: Int = 0,
    val medianConsensusGeometry: Boolean = true,
    val corePairRow: BacktestRow? = null,
    val corePairSummary: String = "",
    val leaderboardEntries: List<EngineLeaderboardEntry> = emptyList(),
    val exitModeLabel: String = "Fixed TP1",
    val dailySwapUsdPerOz: Double = 0.0,
    val maeMfeSummary: MaeMfeSummary? = null,
    val regimeSessionMatrix: RegimeSessionMatrix? = null
)

enum class BacktestPreset(
    val shortLabel: String,
    val minSlPct: Double,
    val minConsensusEngines: Int,
    val includePulseV: Boolean,
    val onlyPrimeSessions: Boolean,
    val blockNyOpenWhipsaw: Boolean,
    val skipHighVoteExhaustion: Boolean,
    val disableBeEngines: Set<String>
) {
    BASELINE("Standar", 0.0, 2, true, false, false, false, emptySet()),
    SL_FLOOR_TRI("SL ≥0.27% · ≥3", 0.27, 3, true, false, false, false, emptySet()),
    NO_NY_WHIPSAW("!NY Open · ≥3", 0.27, 3, true, false, true, true, emptySet()),
    SELECTIVE_CORE("Core + !NY", 0.35, 2, false, false, true, true, setOf("STRAT-X V1", "VORTEX-M V1", "APEX-Q V1")),
    ORTHOGONAL_V2("V2 Ortogonal", 0.0, 2, true, false, false, false, emptySet()),
    ACADEMIC_V3("Riset V3", 0.0, 2, true, false, false, false, emptySet()),
    ALL_ENGINES_RECAP("Rekap Semua (17)", 0.0, 2, true, false, false, false, emptySet()),
    TOP5_PROVEN("Fokus Top-5", 0.0, 2, true, false, false, false, emptySet())
}

/**
 * Free, zero-API-key, conservative on-device walk-forward historical backtester.
 * - Supports up to 1,400 real M15 bars (from cached 60-day Yahoo GC=F warmup vault)
 * - Zero lookahead on BOTH M15 and H1 (H1 bars included only after full H1 close; evaluated at m15CloseMs)
 * - Conservative same-bar tie-breaker (SL hit first when both SL & TP touch same bar)
 * - Bid/Ask exit symmetry (SELL exits shifted by spread) and uncapped truthful costR accounting
 * - Optional NY rollover veto parity with live MarketGuards.evaluateGlobalAlertSafety
 * - Exports deterministic trades.csv and metrics.json for offline/CI auditing
 */
object BacktestEngine {

    private const val M15_MS = 15L * 60_000L
    private const val H1_MS = 60L * 60_000L
    private const val HIGH_COST_WARN_R = 0.50
    private const val GAP_EXIT_THRESHOLD_MS = 2L * 60L * 60L * 1000L
    private const val M15_WINDOW_BARS = 160
    private const val H1_WINDOW_BARS = 120
    const val MAX_TRADE_LOG = 2_500

    private data class SimOutcome(
        val netR: Double,
        val barsHeld: Int,
        val costR: Double,
        val exitReason: String,
        val maeR: Double = 0.0,
        val mfeR: Double = 0.0
    )

    fun run(
        candlesM15: List<Candle>,
        candlesH1: List<Candle>,
        spreadUsd: Double = 0.25,
        slippageUsd: Double = 0.20,
        commissionPerOzUsd: Double = 0.07,
        maxBarsToHold: Int = 24,
        enforceRolloverVeto: Boolean = true,
        basisOffsetUsd: Double = 0.0,
        minSlPct: Double = 0.0,
        minConsensusEngines: Int = 2,
        includePulseV: Boolean = true,
        onlyPrimeSessions: Boolean = false,
        disableBeEngines: Set<String> = emptySet(),
        profileLabel: String = "Standar",
        blockNyOpenWhipsaw: Boolean = false,
        closeBeforeGap: Boolean = true,
        skipHighVoteExhaustion: Boolean = false,
        useOrthogonalV2: Boolean = false,
        useAcademicV3: Boolean = false,
        useAllEnginesRecap: Boolean = false,
        useTop5Proven: Boolean = false,
        useAtrTrailingStop: Boolean = true,
        dailySwapUsdPerOz: Double = 0.08
    ): BacktestReport {
        if (useAllEnginesRecap || useTop5Proven) {
            val recap = AllEnginesRecap.buildAllEnginesRecap(
                candlesM15 = candlesM15,
                candlesH1 = candlesH1,
                spreadUsd = spreadUsd,
                slippageUsd = slippageUsd,
                commissionPerOzUsd = commissionPerOzUsd,
                basisOffsetUsd = basisOffsetUsd,
                useAtrTrailForAll = useAtrTrailingStop,
                dailySwapUsdPerOz = dailySwapUsdPerOz,
                equalUnitRiskForVolTgt = true
            )
            val fullReport = AllEnginesRecap.toBacktestReport(recap, max(0.10, spreadUsd + slippageUsd + commissionPerOzUsd))
            if (!useTop5Proven) return fullReport
            val filteredEntries = fullReport.leaderboardEntries.filter { it.engineName in AcademicQuantEngines.TOP5_PROVEN_NAMES }
            val filteredRows = fullReport.rows.filter { row ->
                AcademicQuantEngines.TOP5_PROVEN_NAMES.any { row.engineName.startsWith(it) }
            }
            val top5Summary = if (filteredEntries.isNotEmpty()) {
                val sumR = filteredEntries.sumOf { it.totalNetR }
                val avgPf = filteredEntries.map { it.profitFactor }.average()
                String.format(
                    Locale.US,
                    "Fokus Top-5 TERBUKTI (%s · swap $%.2f/hr): %d mesin · Total %+.1fR · Avg PF %.2f (mesin lama tetap aman)",
                    recap.exitModeLabel, recap.dailySwapUsdPerOz, filteredEntries.size, sumR, avgPf
                )
            } else fullReport.walkForwardSummary
            return fullReport.copy(
                rows = filteredRows,
                leaderboardEntries = filteredEntries,
                profileLabel = "Fokus Top-5 TERBUKTI",
                walkForwardSummary = top5Summary
            )
        }
        if (useAcademicV3) {
            val preferred = if (candlesH1.size > AcademicQuantEngines.MIN_WARMUP_BARS + 20) candlesH1 else candlesM15
            val gapMs = if (preferred === candlesH1) 6L * H1_MS else 3L * H1_MS
            return AllEnginesRecap.runAcademic(
                candles = preferred,
                spreadUsd = spreadUsd,
                slippageUsd = slippageUsd,
                commissionPerOzUsd = commissionPerOzUsd,
                maxBarsToHold = 120,
                gapThresholdMs = gapMs,
                useAtrTrail = useAtrTrailingStop,
                basisOffsetUsd = basisOffsetUsd,
                profileLabel = profileLabel,
                dailySwapUsdPerOz = dailySwapUsdPerOz,
                equalUnitRisk = false
            )
        }
        if (useOrthogonalV2) {
            val preferred = if (candlesH1.size > OrthogonalQuantEngines.MIN_WARMUP_BARS + 20) candlesH1 else candlesM15
            val gapMs = if (preferred === candlesH1) 6L * H1_MS else 3L * H1_MS
            val maxHold = 120
            return OrthogonalQuantBacktest.run(
                candles = preferred,
                spreadUsd = spreadUsd,
                slippageUsd = slippageUsd,
                commissionPerOzUsd = commissionPerOzUsd,
                maxBarsToHold = maxHold,
                gapThresholdMs = gapMs,
                useAtrTrailingStop = useAtrTrailingStop,
                minConsensusEngines = minConsensusEngines,
                basisOffsetUsd = basisOffsetUsd,
                profileLabel = profileLabel,
                dailySwapUsdPerOz = dailySwapUsdPerOz
            )
        }
        val rawSortedM15 = candlesM15.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
        val safeBasisOffset = if (basisOffsetUsd.isFinite()) basisOffsetUsd else 0.0
        val applyBasis = abs(safeBasisOffset) in 0.05..150.0
        val sortedM15 = if (applyBasis) BasisCalibrator.applyOffset(rawSortedM15, safeBasisOffset) else rawSortedM15
        if (sortedM15.size < 65) {
            return BacktestReport(
                barsTested = sortedM15.size,
                costDragPerTradeR = 0.0,
                rows = emptyList(),
                note = "Data historis M15 belum cukup (minimal 65 bar). Segarkan feed terlebih dahulu."
            )
        }

        val safeMinSlPct = if (minSlPct.isFinite()) minSlPct.coerceIn(0.0, 5.0) else 0.0
        val totalConsEngines = if (includePulseV) 7 else 6
        val safeMinCons = minConsensusEngines.coerceIn(2, totalConsEngines)
        val consName = "Konsensus ≥$safeMinCons/$totalConsEngines"
        val totalCostUsd = max(0.10, spreadUsd + slippageUsd + commissionPerOzUsd)
        val startIdx = max(45, sortedM15.size - 1400)
        val endIdx = sortedM15.size - 3
        val splitIdx = startIdx + ((endIdx - startIdx) * 60) / 100

        val apexStats = TradeAccumulator("APEX-Q V1")
        val stratStats = TradeAccumulator("STRAT-X V1")
        val pulseStats = TradeAccumulator("PULSE-V V1")
        val spectraStats = TradeAccumulator("SPECTRA-Z V1")
        val vortexStats = TradeAccumulator("VORTEX-M V1")
        val chronoStats = TradeAccumulator("CHRONO-F V1")
        val entropyStats = TradeAccumulator("ENTROPY-K V1")
        val consStats = TradeAccumulator(consName)
        val corePairStats = TradeAccumulator("STRAT-X+ENTROPY-K")
        val isStats = TradeAccumulator("Konsensus IS (60%)")
        val oosStats = TradeAccumulator("Konsensus OOS (40%)")

        val tradeLog = ArrayList<BacktestTradeRecord>()
        val rawSortedH1 = candlesH1.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
        val sortedH1 = if (applyBasis) BasisCalibrator.applyOffset(rawSortedH1, safeBasisOffset) else rawSortedH1
        var h1EndIdx = 0
        var rolloverSkippedBars = 0
        var nyOpenSkippedBars = 0
        var gapClosedCount = 0
        var exhaustionSkippedBars = 0
        var totalHighCostTrades = 0

        val hourPnlMap = HashMap<Int, Pair<Int, Double>>()
        val wibCal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Jakarta"))

        var avgCostDragSum = 0.0
        var avgCostDragCount = 0

        for (i in startIdx until endIdx) {
            // Match live engine maximum lookback (EntropyKalman=160 M15, ApexQuant=120 H1) to avoid warmup starvation
            val m15Slice = sortedM15.subList(max(0, i - (M15_WINDOW_BARS - 1)), i + 1)
            val bar = sortedM15[i]
            val m15CloseMs = bar.timestampMs + M15_MS
            // Strict zero-lookahead O(N+M) pointer: include only H1 bars already closed at m15CloseMs
            while (h1EndIdx < sortedH1.size && sortedH1[h1EndIdx].timestampMs + H1_MS <= m15CloseMs) {
                h1EndIdx++
            }
            val h1Slice = if (h1EndIdx > 0) sortedH1.subList(max(0, h1EndIdx - H1_WINDOW_BARS), h1EndIdx) else emptyList()
            val futureBars = sortedM15.subList(i + 1, min(sortedM15.size, i + 1 + maxBarsToHold))
            if (futureBars.size < 3) break
            // Never simulate opening an intraday trade directly across a >2h weekend/maintenance gap
            if (closeBeforeGap && (futureBars.first().timestampMs - bar.timestampMs) > GAP_EXIT_THRESHOLD_MS) {
                continue
            }

            val barSession = MarketSessionClock.currentSession(m15CloseMs)
            val isRolloverWindow = barSession == MarketSession.ROLLOVER_BLACKOUT
            if (enforceRolloverVeto && isRolloverWindow) {
                rolloverSkippedBars++
                continue
            }
            if (blockNyOpenWhipsaw && MarketSessionClock.isNyOpenWhipsawWindow(m15CloseMs)) {
                nyOpenSkippedBars++
                continue
            }
            if (onlyPrimeSessions && barSession != MarketSession.LONDON_KILLZONE && barSession != MarketSession.NY_LATE_DRAIN) {
                continue
            }
            val barRegimeLabel = SignalAccuracyAnalyzer.classifyBarRegime(sortedM15, i)
            val barSessionLabel = SignalAccuracyAnalyzer.compactSessionLabel(barSession)

            val extraCostPerOz = slippageUsd + commissionPerOzUsd
            val barSpreadUsd = if (isRolloverWindow) spreadUsd * 1.8 else spreadUsd
            val barTotalCostUsd = max(0.10, barSpreadUsd + extraCostPerOz)

            val quote = LiveQuote(
                bid = bar.close - barSpreadUsd / 2.0,
                ask = bar.close + barSpreadUsd / 2.0,
                mid = bar.close,
                spreadPrice = barSpreadUsd,
                quoteTimestampMs = m15CloseMs,
                receivedAtMs = m15CloseMs,
                source = FeedSource.CACHE
            )

            val apex = ApexQuantEngine.evaluate(m15CloseMs, quote, m15Slice, h1Slice, extraCostPerOz)
            val strat = StratStructEngine.evaluate(m15CloseMs, quote, m15Slice, h1Slice, extraCostPerOz)
            val pulse = PulseVolEngine.evaluate(m15CloseMs, quote, m15Slice, h1Slice, extraCostPerOz)
            val spectra = SpectraQuantEngine.evaluate(m15CloseMs, quote, m15Slice, h1Slice, extraCostPerOzUsd = extraCostPerOz)
            val vortex = VortexMicroEngine.evaluate(m15CloseMs, quote, m15Slice, extraCostPerOz)
            val chrono = ChronoFixEngine.evaluate(m15CloseMs, quote, m15Slice, extraCostPerOzUsd = extraCostPerOz)
            val entropy = EntropyKalmanEngine.evaluate(m15CloseMs, quote, m15Slice, extraCostPerOzUsd = extraCostPerOz)

            fun passesSlFloor(entry: Double, sl: Double): Boolean {
                if (safeMinSlPct <= 0.0) return true
                if (!entry.isFinite() || !sl.isFinite() || entry <= 0.0) return false
                return (abs(entry - sl) / entry) * 100.0 >= safeMinSlPct
            }

            fun recordEngine(
                stats: TradeAccumulator,
                dir: ApexDirection,
                entry: Double,
                sl: Double,
                tp1: Double
            ) {
                if (!passesSlFloor(entry, sl)) return
                val raw = simulateTrade(dir, entry, sl, tp1, barSpreadUsd, barTotalCostUsd, futureBars, false, bar.timestampMs, closeBeforeGap)
                val be = if (stats.name in disableBeEngines) raw else simulateTrade(dir, entry, sl, tp1, barSpreadUsd, barTotalCostUsd, futureBars, true, bar.timestampMs, closeBeforeGap)
                if (raw.exitReason == "GAP_EXIT") gapClosedCount++
                val closeIdx = i + raw.barsHeld
                val closeTs = sortedM15.getOrNull(closeIdx)?.timestampMs?.plus(M15_MS) ?: (m15CloseMs + raw.barsHeld * M15_MS)
                val seg = when {
                    closeIdx <= splitIdx -> "IS"
                    i >= splitIdx -> "OOS"
                    else -> "STRADDLE"
                }
                stats.record(raw, be, closeIdx)
                if (raw.costR > HIGH_COST_WARN_R) totalHighCostTrades++
                avgCostDragSum += raw.costR
                avgCostDragCount++
                if (tradeLog.size < MAX_TRADE_LOG) {
                    tradeLog.add(
                        BacktestTradeRecord(
                            engineName = stats.name,
                            segment = seg,
                            openTsMs = m15CloseMs,
                            closeTsMs = closeTs,
                            direction = dir.name,
                            entryPrice = entry,
                            stopLoss = sl,
                            tp1Price = tp1,
                            spreadUsd = barSpreadUsd,
                            slippageUsd = slippageUsd,
                            commissionPerOzUsd = commissionPerOzUsd,
                            costR = raw.costR,
                            exitReason = raw.exitReason,
                            rawNetR = raw.netR,
                            beProtectedNetR = be.netR,
                            barsHeld = raw.barsHeld,
                            maeR = raw.maeR,
                            mfeR = raw.mfeR,
                            regimeLabel = barRegimeLabel,
                            sessionLabel = barSessionLabel
                        )
                    )
                }
            }

            if (apex != null && apex.isActionable && i > apexStats.busyUntilIdx) {
                recordEngine(apexStats, apex.direction, apex.entryPrice, apex.stopLoss, apex.tp1Price)
            }
            if (strat != null && strat.isActionable && i > stratStats.busyUntilIdx) {
                recordEngine(stratStats, strat.direction, strat.entryPrice, strat.stopLoss, strat.tp1Price)
            }
            if (pulse != null && pulse.isActionable && i > pulseStats.busyUntilIdx) {
                recordEngine(pulseStats, pulse.direction, pulse.entryPrice, pulse.stopLoss, pulse.tp1Price)
            }
            if (spectra != null && spectra.isActionable && i > spectraStats.busyUntilIdx) {
                recordEngine(spectraStats, spectra.direction, spectra.entryPrice, spectra.stopLoss, spectra.tp1Price)
            }
            if (vortex != null && vortex.isActionable && i > vortexStats.busyUntilIdx) {
                recordEngine(vortexStats, vortex.direction, vortex.entryPrice, vortex.stopLoss, vortex.tp1Price)
            }
            if (chrono != null && chrono.isActionable && i > chronoStats.busyUntilIdx) {
                recordEngine(chronoStats, chrono.direction, chrono.entryPrice, chrono.stopLoss, chrono.tp1Price)
            }
            if (entropy.isActionable && i > entropyStats.busyUntilIdx) {
                recordEngine(entropyStats, entropy.direction, entropy.entryPrice, entropy.stopLoss, entropy.tp1Price)
            }

            if (i > corePairStats.busyUntilIdx) {
                val coreDirs = listOfNotNull(
                    strat?.takeIf { it.isActionable },
                    entropy.takeIf { it.isActionable }
                )
                val sDir = strat?.takeIf { it.isActionable }?.direction
                val eDir = entropy.takeIf { it.isActionable }?.direction
                val coreDir = when {
                    sDir != null && eDir != null && sDir == eDir -> sDir
                    sDir != null && eDir == null -> sDir
                    eDir != null && sDir == null -> eDir
                    else -> null
                }
                if (coreDir != null && coreDirs.isNotEmpty()) {
                    val coreCands = buildList {
                        if (strat?.isActionable == true && strat.direction == coreDir) add(Triple(strat.entryPrice, strat.stopLoss, strat.tp1Price))
                        if (entropy.isActionable && entropy.direction == coreDir) add(Triple(entropy.entryPrice, entropy.stopLoss, entropy.tp1Price))
                    }
                    val coreGeom = MarketGuards.buildMedianTradeGeometry(coreDir == ApexDirection.BUY, bar.close, coreCands)
                    if (coreGeom != null && passesSlFloor(coreGeom.entryPrice, coreGeom.stopLoss)) {
                        val cRaw = simulateTrade(coreDir, coreGeom.entryPrice, coreGeom.stopLoss, coreGeom.tp1Price, barSpreadUsd, barTotalCostUsd, futureBars, false, bar.timestampMs, closeBeforeGap)
                        val cBe = if ("STRAT-X V1" in disableBeEngines && coreCands.size == 1 && sDir != null) cRaw
                        else simulateTrade(coreDir, coreGeom.entryPrice, coreGeom.stopLoss, coreGeom.tp1Price, barSpreadUsd, barTotalCostUsd, futureBars, true, bar.timestampMs, closeBeforeGap)
                        corePairStats.record(cRaw, cBe, i + cRaw.barsHeld)
                    }
                }
            }

            if (i > consStats.busyUntilIdx) {
                val activeVotes = buildList {
                    if (apex?.isActionable == true) add(Triple(apex.direction, Triple(apex.entryPrice, apex.stopLoss, apex.tp1Price), "APEX-Q V1"))
                    if (strat?.isActionable == true) add(Triple(strat.direction, Triple(strat.entryPrice, strat.stopLoss, strat.tp1Price), "STRAT-X V1"))
                    if (includePulseV && pulse?.isActionable == true) add(Triple(pulse.direction, Triple(pulse.entryPrice, pulse.stopLoss, pulse.tp1Price), "PULSE-V V1"))
                    if (spectra?.isActionable == true) add(Triple(spectra.direction, Triple(spectra.entryPrice, spectra.stopLoss, spectra.tp1Price), "SPECTRA-Z V1"))
                    if (vortex?.isActionable == true) add(Triple(vortex.direction, Triple(vortex.entryPrice, vortex.stopLoss, vortex.tp1Price), "VORTEX-M V1"))
                    if (chrono?.isActionable == true) add(Triple(chrono.direction, Triple(chrono.entryPrice, chrono.stopLoss, chrono.tp1Price), "CHRONO-F V1"))
                    if (entropy.isActionable) add(Triple(entropy.direction, Triple(entropy.entryPrice, entropy.stopLoss, entropy.tp1Price), "ENTROPY-K V1"))
                }
                val buys = activeVotes.count { it.first == ApexDirection.BUY }
                val sells = activeVotes.count { it.first == ApexDirection.SELL }
                val dir = when {
                    buys >= safeMinCons && sells == 0 -> ApexDirection.BUY
                    sells >= safeMinCons && buys == 0 -> ApexDirection.SELL
                    else -> null
                }
                val agreeingCount = max(buys, sells)
                if (dir != null) {
                    val isLateChase = if (skipHighVoteExhaustion && agreeingCount >= 5) {
                        val barRange = max(bar.high - bar.low, 0.0)
                        val atr14 = Indicators.wilderAtr(m15Slice, 14).coerceAtLeast(0.5)
                        barRange > atr14 * 1.8 || agreeingCount >= 6
                    } else false
                    if (isLateChase) {
                        exhaustionSkippedBars++
                    } else {
                        val agreeingCandidates = activeVotes.filter { it.first == dir }.map { it.second }
                        val geom = MarketGuards.buildMedianTradeGeometry(
                            isBuy = dir == ApexDirection.BUY,
                            anchorEntry = bar.close,
                            candidates = agreeingCandidates
                        )
                        if (geom != null && passesSlFloor(geom.entryPrice, geom.stopLoss)) {
                            val raw = simulateTrade(dir, geom.entryPrice, geom.stopLoss, geom.tp1Price, barSpreadUsd, barTotalCostUsd, futureBars, false, bar.timestampMs, closeBeforeGap)
                            val be = simulateTrade(dir, geom.entryPrice, geom.stopLoss, geom.tp1Price, barSpreadUsd, barTotalCostUsd, futureBars, true, bar.timestampMs, closeBeforeGap)
                            val closeIdx = i + raw.barsHeld
                            val closeTs = sortedM15.getOrNull(closeIdx)?.timestampMs?.plus(M15_MS) ?: (m15CloseMs + raw.barsHeld * M15_MS)
                            consStats.record(raw, be, closeIdx)
                            // Strict boundary isolation: IS trades must close at or before splitIdx to avoid leakage into OOS.
                            val seg = when {
                                closeIdx <= splitIdx -> {
                                    isStats.record(raw, be, closeIdx)
                                    "IS"
                                }
                                i >= splitIdx -> {
                                    oosStats.record(raw, be, closeIdx)
                                    "OOS"
                                }
                                else -> "STRADDLE"
                            }
                            if (raw.costR > HIGH_COST_WARN_R) totalHighCostTrades++
                            if (tradeLog.size < MAX_TRADE_LOG) {
                                tradeLog.add(
                                    BacktestTradeRecord(
                                        engineName = consStats.name,
                                        segment = seg,
                                        openTsMs = m15CloseMs,
                                        closeTsMs = closeTs,
                                        direction = dir.name,
                                        entryPrice = geom.entryPrice,
                                        stopLoss = geom.stopLoss,
                                        tp1Price = geom.tp1Price,
                                        spreadUsd = barSpreadUsd,
                                        slippageUsd = slippageUsd,
                                        commissionPerOzUsd = commissionPerOzUsd,
                                        costR = raw.costR,
                                        exitReason = raw.exitReason,
                                        rawNetR = raw.netR,
                                        beProtectedNetR = be.netR,
                                        barsHeld = raw.barsHeld,
                                        maeR = raw.maeR,
                                        mfeR = raw.mfeR,
                                        regimeLabel = barRegimeLabel,
                                        sessionLabel = barSessionLabel
                                    )
                                )
                            }
                            wibCal.timeInMillis = m15CloseMs
                            val h = wibCal.get(Calendar.HOUR_OF_DAY)
                            val prev = hourPnlMap[h] ?: (0 to 0.0)
                            hourPnlMap[h] = (prev.first + 1) to (prev.second + raw.netR)
                        }
                    }
                }
            }
        }

        val rows = listOf(
            apexStats.toRow(),
            stratStats.toRow(),
            pulseStats.toRow(),
            spectraStats.toRow(),
            vortexStats.toRow(),
            chronoStats.toRow(),
            entropyStats.toRow(),
            consStats.toRow()
        )
        val isRow = isStats.toRow()
        val oosRow = oosStats.toRow()
        val avgCostR = if (avgCostDragCount > 0) avgCostDragSum / avgCostDragCount else 0.08
        val barsTested = endIdx - startIdx

        val wfSummary = String.format(
            Locale.US,
            "Walk-Forward ≥%d/%d (%s): IS %+.2fR (BE %+.2fR · %dt · WR %.0f%% · PF %.2f · DD %.2fR · Streak %d) | OOS %+.2fR (BE %+.2fR · %dt · WR %.0f%% · PF %.2f · DD %.2fR · Top3 %.0f%%)",
            safeMinCons, totalConsEngines, profileLabel,
            isRow.totalNetR, isRow.beProtectedNetR, isRow.totalTrades, isRow.winRatePct, isRow.profitFactor, isRow.maxDrawdownR, isRow.maxLossStreak,
            oosRow.totalNetR, oosRow.beProtectedNetR, oosRow.totalTrades, oosRow.winRatePct, oosRow.profitFactor, oosRow.maxDrawdownR, oosRow.top3WinSharePct
        )
        val oosGatePassed = oosRow.totalTrades >= 10 && oosRow.profitFactor >= 1.15 && oosRow.winRatePct >= 40.0 && oosRow.totalNetR > 0.0

        val validHours = hourPnlMap.entries.filter { it.value.first >= 2 }
        val bestHours = validHours.sortedByDescending { it.value.second }.take(3)
            .filter { it.value.second > 0.0 }
            .joinToString(", ") { String.format(Locale.US, "%02d:00 (%+.1fR)", it.key, it.value.second) }
            .ifBlank { "Belum cukup sampel" }
        val worstHours = validHours.sortedBy { it.value.second }.take(3)
            .filter { it.value.second < 0.0 }
            .joinToString(", ") { String.format(Locale.US, "%02d:00 (%+.1fR)", it.key, it.value.second) }
            .ifBlank { "Belum ada jam negatif" }

        val sp = spectraStats.toRow()
        val spSummary = String.format(
            Locale.US,
            "SPECTRA-Z V1 (fallback M15): %dt (%dW/%dL) · WR %.0f%% · PF %.2f · Net %+.2fR (BE %+.2fR)",
            sp.totalTrades, sp.wins, sp.losses, sp.winRatePct, sp.profitFactor, sp.totalNetR, sp.beProtectedNetR
        )

        val coreRow = corePairStats.toRow()
        val coreSummary = if (coreRow.totalTrades > 0) {
            String.format(
                Locale.US,
                "Pasangan Inti STRAT-X+ENTROPY-K: %dt (%dW/%dL) · WR %.0f%% · PF %.2f · Net %+.2fR (BE %+.2fR)",
                coreRow.totalTrades, coreRow.wins, coreRow.losses, coreRow.winRatePct, coreRow.profitFactor, coreRow.totalNetR, coreRow.beProtectedNetR
            )
        } else {
            ""
        }

        val rolloverNote = if (enforceRolloverVeto) {
            "veto rollover NY aktif ($rolloverSkippedBars bar dilewati)"
        } else {
            "rollover NY spread 1.8×"
        }
        val highCostNote = if (totalHighCostTrades > 0) " · ⚠ $totalHighCostTrades trade biaya >0.50R" else ""
        val basisNote = if (abs(safeBasisOffset) >= 0.05) {
            String.format(Locale.US, " · basis statis %+.2f USD", safeBasisOffset)
        } else ""
        val filterParts = buildList {
            if (safeMinSlPct > 0.0) add(String.format(Locale.US, "SL ≥%.2f%%", safeMinSlPct))
            if (blockNyOpenWhipsaw) add("!NY Open 07–11 ET ($nyOpenSkippedBars bar)")
            if (onlyPrimeSessions) add("sesi London/NY Akhir")
            if (!includePulseV) add("tanpa PULSE-V")
            if (skipHighVoteExhaustion) add("guard exhaustion ($exhaustionSkippedBars dilewati)")
            if (closeBeforeGap) add("tutup pra-gap ($gapClosedCount exit)")
            if (disableBeEngines.isNotEmpty()) add("BE selektif")
        }
        val filterNote = if (filterParts.isNotEmpty()) " · filter: ${filterParts.joinToString(", ")}" else ""
        val stressScope = tradeLog.filter { it.engineName == consStats.name && it.segment == "OOS" }
            .ifEmpty { tradeLog.filter { it.engineName == consStats.name } }
        val stressLabel = if (tradeLog.any { it.engineName == consStats.name && it.segment == "OOS" }) "OOS" else "Konsensus"
        val stress10 = computeCostStress(stressScope, 1.0)
        val stress15 = computeCostStress(stressScope, 1.5)
        val stress20 = computeCostStress(stressScope, 2.0)
        val stressSummary = if (stressScope.isNotEmpty()) {
            String.format(
                Locale.US,
                "Uji Stres Biaya (%s, %dt): 1.0× %+.2fR (PF %.2f) | 1.5× %+.2fR (PF %.2f) | 2.0× %+.2fR (PF %.2f)",
                stressLabel, stressScope.size,
                stress10.first, stress10.second,
                stress15.first, stress15.second,
                stress20.first, stress20.second
            )
        } else {
            "Uji Stres Biaya: belum cukup sampel trade konsensus."
        }

        val consEnginesText = if (includePulseV) {
            "APEX-Q, STRAT-X, PULSE-V, SPECTRA-Z, VORTEX-M, CHRONO-F & ENTROPY-K"
        } else {
            "APEX-Q, STRAT-X, SPECTRA-Z, VORTEX-M, CHRONO-F & ENTROPY-K"
        }

        return BacktestReport(
            barsTested = barsTested,
            costDragPerTradeR = avgCostR,
            rows = rows,
            note = String.format(
                Locale.US,
                "Uji konservatif %d bar M15 bebas lookahead (window penuh 160 M15 / 120 H1, geometri median SL/TP, SL duluan, biaya simetris BUY/SELL tanpa double-charge spread, tanpa clip tail-loss, %s, biaya dasar $%.2f/oz tanpa cap 0.5R%s%s%s). %s mencakup %s. (ZF-Core, RELVAL-G & MACRO-X khusus live.)",
                barsTested, rolloverNote, totalCostUsd, highCostNote, basisNote, filterNote, consName, consEnginesText
            ),
            walkForwardSummary = wfSummary,
            bestHoursWib = bestHours,
            worstHoursWib = worstHours,
            spectraSummary = spSummary,
            inSampleRow = isRow,
            outOfSampleRow = oosRow,
            trades = tradeLog,
            rolloverSkippedBars = rolloverSkippedBars,
            highCostTrades = totalHighCostTrades,
            costStressSummary = stressSummary,
            basisOffsetUsd = safeBasisOffset,
            profileLabel = profileLabel,
            minSlPct = safeMinSlPct,
            minConsensusEngines = safeMinCons,
            includePulseV = includePulseV,
            onlyPrimeSessions = onlyPrimeSessions,
            disableBeEngines = disableBeEngines,
            oosGatePassed = oosGatePassed,
            consensusRowName = consName,
            blockNyOpenWhipsaw = blockNyOpenWhipsaw,
            nyOpenSkippedBars = nyOpenSkippedBars,
            closeBeforeGap = closeBeforeGap,
            gapClosedCount = gapClosedCount,
            skipHighVoteExhaustion = skipHighVoteExhaustion,
            exhaustionSkippedBars = exhaustionSkippedBars,
            medianConsensusGeometry = true,
            corePairRow = coreRow,
            corePairSummary = coreSummary,
            maeMfeSummary = SignalAccuracyAnalyzer.analyzeMaeMfe(stressScope, stressLabel),
            regimeSessionMatrix = SignalAccuracyAnalyzer.buildRegimeSessionMatrix(stressScope, stressLabel)
        )
    }

    private fun computeCostStress(trades: List<BacktestTradeRecord>, multiplier: Double): Pair<Double, Double> {
        var net = 0.0
        var grossWin = 0.0
        var grossLoss = 0.0
        val extraMult = (multiplier - 1.0).coerceAtLeast(0.0)
        trades.forEach { t ->
            val stressedR = t.rawNetR - extraMult * t.costR
            net += stressedR
            if (stressedR > 0.0) grossWin += stressedR else grossLoss += abs(stressedR)
        }
        val pf = when {
            grossLoss > 1e-6 -> grossWin / grossLoss
            grossWin > 0.0 -> 9.99
            else -> 0.0
        }
        return net to pf
    }

    fun toTradesCsv(report: BacktestReport): String = buildString {
        appendLine("engine,segment,open_ts_ms,close_ts_ms,dir,entry,sl,tp1,spread_usd,slippage_usd,comm_usd,cost_r,exit_reason,raw_net_r,be_net_r,bars_held,mae_r,mfe_r,regime,session")
        report.trades.forEach { t ->
            appendLine(
                String.format(
                    Locale.US,
                    "%s,%s,%d,%d,%s,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.4f,%s,%.4f,%.4f,%d,%.3f,%.3f,%s,%s",
                    t.engineName.replace(",", " "),
                    t.segment,
                    t.openTsMs,
                    t.closeTsMs,
                    t.direction,
                    t.entryPrice,
                    t.stopLoss,
                    t.tp1Price,
                    t.spreadUsd,
                    t.slippageUsd,
                    t.commissionPerOzUsd,
                    t.costR,
                    t.exitReason,
                    t.rawNetR,
                    t.beProtectedNetR,
                    t.barsHeld,
                    t.maeR,
                    t.mfeR,
                    t.regimeLabel,
                    t.sessionLabel
                )
            )
        }
    }

    fun toMetricsJson(report: BacktestReport): String {
        fun rowToJson(r: BacktestRow): JSONObject = JSONObject()
            .put("engineName", r.engineName)
            .put("totalTrades", r.totalTrades)
            .put("wins", r.wins)
            .put("losses", r.losses)
            .put("breakevens", r.breakevens)
            .put("timeStops", r.timeStops)
            .put("winRatePct", r.winRatePct)
            .put("profitFactor", r.profitFactor)
            .put("totalNetR", r.totalNetR)
            .put("beProtectedNetR", r.beProtectedNetR)
            .put("maxDrawdownR", r.maxDrawdownR)
            .put("beMaxDrawdownR", r.beMaxDrawdownR)
            .put("maxLossStreak", r.maxLossStreak)
            .put("top3WinSharePct", r.top3WinSharePct)
            .put("highCostTrades", r.highCostTrades)
            .put("expectancyR", r.expectancyR)
            .put("worstTradeR", r.worstTradeR)
            .put("p5R", r.p5R)
            .put("p1R", r.p1R)
            .put("cvar5R", r.cvar5R)
            .put("tp1Wins", r.tp1Wins)
            .put("beWinRatePct", r.beWinRatePct)
            .put("beProfitFactor", r.beProfitFactor)
            .put("beExpectancyR", r.beExpectancyR)
            .put("beWorstTradeR", r.beWorstTradeR)

        val rowsArr = JSONArray()
        report.rows.forEach { rowsArr.put(rowToJson(it)) }
        val stressScope = report.trades.filter { it.engineName == report.consensusRowName && it.segment == "OOS" }
            .ifEmpty { report.trades.filter { it.engineName == report.consensusRowName } }
        val stressLabel = if (report.trades.any { it.engineName == report.consensusRowName && it.segment == "OOS" }) "OOS" else "Konsensus"
        fun stressObj(mult: Double): JSONObject {
            val (net, pf) = computeCostStress(stressScope, mult)
            return JSONObject().put("netR", net).put("profitFactor", pf).put("trades", stressScope.size)
        }
        val costStressJson = JSONObject()
            .put("scope", stressLabel)
            .put("mult_1_0x", stressObj(1.0))
            .put("mult_1_5x", stressObj(1.5))
            .put("mult_2_0x", stressObj(2.0))
        val disabledBeArr = JSONArray()
        report.disableBeEngines.sorted().forEach { disabledBeArr.put(it) }
        val leaderboardArr = JSONArray()
        report.leaderboardEntries.forEachIndexed { idx, e ->
            leaderboardArr.put(
                JSONObject()
                    .put("rank", idx + 1)
                    .put("engineName", e.engineName)
                    .put("group", e.group)
                    .put("verdict", e.verdict)
                    .put("totalTrades", e.totalTrades)
                    .put("wins", e.wins)
                    .put("losses", e.losses)
                    .put("winRatePct", e.winRatePct)
                    .put("profitFactor", e.profitFactor)
                    .put("totalNetR", e.totalNetR)
                    .put("expectancyR", e.expectancyR)
                    .put("maxDrawdownR", e.maxDrawdownR)
                    .put("worstTradeR", e.worstTradeR)
                    .put("cvar5R", e.cvar5R)
                    .put("tStat", e.tStat)
                    .put("dsrPct", e.dsrPct)
                    .put("buyTrades", e.buyTrades)
                    .put("buyNetR", e.buyNetR)
                    .put("buyPf", e.buyPf)
                    .put("sellTrades", e.sellTrades)
                    .put("sellNetR", e.sellNetR)
                    .put("sellPf", e.sellPf)
            )
        }
        return JSONObject()
            .put("profileLabel", report.profileLabel)
            .put("exitModeLabel", report.exitModeLabel)
            .put("dailySwapUsdPerOz", report.dailySwapUsdPerOz)
            .put("minSlPct", report.minSlPct)
            .put("minConsensusEngines", report.minConsensusEngines)
            .put("includePulseV", report.includePulseV)
            .put("onlyPrimeSessions", report.onlyPrimeSessions)
            .put("blockNyOpenWhipsaw", report.blockNyOpenWhipsaw)
            .put("nyOpenSkippedBars", report.nyOpenSkippedBars)
            .put("closeBeforeGap", report.closeBeforeGap)
            .put("gapClosedCount", report.gapClosedCount)
            .put("skipHighVoteExhaustion", report.skipHighVoteExhaustion)
            .put("exhaustionSkippedBars", report.exhaustionSkippedBars)
            .put("medianConsensusGeometry", report.medianConsensusGeometry)
            .put("disableBeEngines", disabledBeArr)
            .put("oosGatePassed", report.oosGatePassed)
            .put("barsTested", report.barsTested)
            .put("costDragPerTradeR", report.costDragPerTradeR)
            .put("basisOffsetUsd", report.basisOffsetUsd)
            .put("rolloverSkippedBars", report.rolloverSkippedBars)
            .put("highCostTrades", report.highCostTrades)
            .put("tradeCount", report.trades.size)
            .put("tradeLogCap", MAX_TRADE_LOG)
            .put("costStress", costStressJson)
            .put("rows", rowsArr)
            .put("leaderboard", leaderboardArr)
            .put("corePairRow", report.corePairRow?.let(::rowToJson) ?: JSONObject.NULL)
            .put("inSampleRow", report.inSampleRow?.let(::rowToJson) ?: JSONObject.NULL)
            .put("outOfSampleRow", report.outOfSampleRow?.let(::rowToJson) ?: JSONObject.NULL)
            .put("maeMfe", report.maeMfeSummary?.let(SignalAccuracyAnalyzer::maeMfeToJson) ?: JSONObject.NULL)
            .put("regimeSessionMatrix", report.regimeSessionMatrix?.let(SignalAccuracyAnalyzer::matrixToJson) ?: JSONObject.NULL)
            .toString(2)
    }

    /**
     * Purged rolling walk-forward evaluation across sequential OOS folds.
     * Leaves an embargo gap of [maxBarsToHold] bars between each train end and test start
     * so no open position can leak across fold boundaries.
     */
    fun runRollingWalkForward(
        candlesM15: List<Candle>,
        candlesH1: List<Candle>,
        foldCount: Int = 4,
        trainFraction: Double = 0.50,
        spreadUsd: Double = 0.25,
        slippageUsd: Double = 0.20,
        commissionPerOzUsd: Double = 0.07,
        maxBarsToHold: Int = 24,
        enforceRolloverVeto: Boolean = true,
        minSlPct: Double = 0.0,
        minConsensusEngines: Int = 2,
        includePulseV: Boolean = true
    ): RollingWalkForwardReport {
        val sortedM15 = candlesM15.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
        val sortedH1 = candlesH1.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
        val warmup = 45
        val usable = sortedM15.size - warmup - 3
        val safeFolds = foldCount.coerceIn(1, 8)
        if (usable < 120) {
            return RollingWalkForwardReport(
                folds = emptyList(),
                totalOosTrades = 0,
                oosNetR = 0.0,
                oosExpectancyR = 0.0,
                oosWinRatePct = 0.0,
                oosProfitFactor = 0.0,
                oosMaxDrawdownR = 0.0,
                oosWorstTradeR = 0.0,
                oosP5R = 0.0,
                oosP1R = 0.0,
                oosCvar5R = 0.0,
                oosBeNetR = 0.0,
                oosBeProfitFactor = 0.0,
                summary = "Data M15 tidak cukup untuk rolling walk-forward (butuh ≥168 bar)."
            )
        }
        val baseReport = run(
            candlesM15 = sortedM15,
            candlesH1 = sortedH1,
            spreadUsd = spreadUsd,
            slippageUsd = slippageUsd,
            commissionPerOzUsd = commissionPerOzUsd,
            maxBarsToHold = maxBarsToHold,
            enforceRolloverVeto = enforceRolloverVeto,
            minSlPct = minSlPct,
            minConsensusEngines = minConsensusEngines,
            includePulseV = includePulseV
        )
        val consTrades = baseReport.trades.filter { it.engineName == baseReport.consensusRowName }.sortedBy { it.openTsMs }
        val startIdx = max(warmup, sortedM15.size - 1400)
        val endIdx = sortedM15.size - 3
        val span = endIdx - startIdx
        val trainSize = (span * trainFraction.coerceIn(0.30, 0.75)).toInt()
        val remaining = (span - trainSize).coerceAtLeast(1)
        val testStep = max(24, remaining / safeFolds)

        val folds = ArrayList<WalkForwardFoldResult>()
        val allOosRaw = ArrayList<Double>()
        val allOosBe = ArrayList<Double>()
        var oosWins = 0
        var oosLosses = 0
        var oosSumWin = 0.0
        var oosSumLoss = 0.0
        var oosBeSumWin = 0.0
        var oosBeSumLoss = 0.0
        var eq = 0.0
        var peak = 0.0
        var maxDd = 0.0
        var beEq = 0.0

        for (f in 0 until safeFolds) {
            val testStartBar = startIdx + trainSize + f * testStep
            val testEndBar = if (f == safeFolds - 1) endIdx else min(endIdx, testStartBar + testStep)
            if (testStartBar >= endIdx - 3) break
            val purgeEndBar = testStartBar
            val trainEndBar = max(startIdx + 1, testStartBar - maxBarsToHold)
            val trainStartBar = max(startIdx, trainEndBar - trainSize)

            val trStartTs = sortedM15[trainStartBar].timestampMs
            val trEndTs = sortedM15[trainEndBar].timestampMs
            val teStartTs = sortedM15[testStartBar].timestampMs
            val teEndTs = sortedM15[min(testEndBar, sortedM15.lastIndex)].timestampMs + M15_MS

            val trainAcc = TradeAccumulator("Fold${f + 1}-IS")
            val testAcc = TradeAccumulator("Fold${f + 1}-OOS")

            for (t in consTrades) {
                if (t.openTsMs >= trStartTs && t.closeTsMs <= trEndTs) {
                    trainAcc.record(
                        SimOutcome(t.rawNetR, t.barsHeld, t.costR, t.exitReason),
                        SimOutcome(t.beProtectedNetR, t.barsHeld, t.costR, t.exitReason),
                        0
                    )
                } else if (t.openTsMs >= teStartTs && t.closeTsMs <= teEndTs) {
                    testAcc.record(
                        SimOutcome(t.rawNetR, t.barsHeld, t.costR, t.exitReason),
                        SimOutcome(t.beProtectedNetR, t.barsHeld, t.costR, t.exitReason),
                        0
                    )
                    allOosRaw.add(t.rawNetR)
                    allOosBe.add(t.beProtectedNetR)
                    if (t.rawNetR > 0.0) {
                        oosWins++
                        oosSumWin += t.rawNetR
                    } else {
                        oosLosses++
                        oosSumLoss += abs(t.rawNetR)
                    }
                    if (t.beProtectedNetR > 0.0) oosBeSumWin += t.beProtectedNetR else oosBeSumLoss += abs(t.beProtectedNetR)
                    eq += t.rawNetR
                    if (eq > peak) peak = eq
                    val dd = peak - eq
                    if (dd > maxDd) maxDd = dd
                    beEq += t.beProtectedNetR
                }
            }
            folds.add(
                WalkForwardFoldResult(
                    foldIndex = f + 1,
                    trainStartBar = trainStartBar,
                    trainEndBar = trainEndBar,
                    purgeEndBar = purgeEndBar,
                    testStartBar = testStartBar,
                    testEndBar = testEndBar,
                    trainRow = trainAcc.toRow(),
                    testRow = testAcc.toRow()
                )
            )
        }

        val totalOos = allOosRaw.size
        val oosWr = if (totalOos > 0) (oosWins.toDouble() / totalOos) * 100.0 else 0.0
        val oosExp = if (totalOos > 0) eq / totalOos else 0.0
        val oosPf = when {
            oosSumLoss > 1e-6 -> oosSumWin / oosSumLoss
            oosSumWin > 0.0 -> 9.99
            else -> 0.0
        }
        val oosBePf = when {
            oosBeSumLoss > 1e-6 -> oosBeSumWin / oosBeSumLoss
            oosBeSumWin > 0.0 -> 9.99
            else -> 0.0
        }
        val tail = computeTailStats(allOosRaw)
        val summary = String.format(
            Locale.US,
            "Rolling WF (%d fold, embargo %d bar): N=%d · Net %+.2fR (BE %+.2fR) · Exp %+.3fR · WR %.1f%% · PF %.2f · DD %.2fR · Worst %.2fR · P5 %.2fR · CVaR5 %.2fR",
            folds.size, maxBarsToHold, totalOos, eq, beEq, oosExp, oosWr, oosPf, maxDd, tail.worst, tail.p5, tail.cvar5
        )
        return RollingWalkForwardReport(
            folds = folds,
            totalOosTrades = totalOos,
            oosNetR = eq,
            oosExpectancyR = oosExp,
            oosWinRatePct = oosWr,
            oosProfitFactor = oosPf,
            oosMaxDrawdownR = maxDd,
            oosWorstTradeR = tail.worst,
            oosP5R = tail.p5,
            oosP1R = tail.p1,
            oosCvar5R = tail.cvar5,
            oosBeNetR = beEq,
            oosBeProfitFactor = oosBePf,
            summary = summary
        )
    }

    private data class TailStats(val worst: Double, val p5: Double, val p1: Double, val cvar5: Double)

    private fun computeTailStats(values: List<Double>): TailStats {
        if (values.isEmpty()) return TailStats(0.0, 0.0, 0.0, 0.0)
        val sorted = values.sorted()
        val n = sorted.size
        fun pct(p: Double): Double {
            if (n == 1) return sorted[0]
            val idx = ((p / 100.0) * (n - 1)).coerceIn(0.0, (n - 1).toDouble())
            val lo = idx.toInt()
            val hi = min(lo + 1, n - 1)
            val frac = idx - lo
            return sorted[lo] + (sorted[hi] - sorted[lo]) * frac
        }
        val k = max(1, (n * 0.05).toInt())
        val cvar5 = sorted.take(k).average()
        return TailStats(
            worst = sorted.first(),
            p5 = pct(5.0),
            p1 = pct(1.0),
            cvar5 = cvar5
        )
    }

    private fun simulateTrade(
        dir: ApexDirection,
        entry: Double,
        sl: Double,
        tp1: Double,
        @Suppress("UNUSED_PARAMETER") barSpreadUsd: Double,
        totalCostUsd: Double,
        futureBars: List<Candle>,
        enableBeAtOneR: Boolean,
        openBarTsMs: Long,
        closeBeforeGap: Boolean
    ): SimOutcome {
        val slDist = abs(entry - sl).coerceAtLeast(0.5)
        val tpDist = abs(tp1 - entry).coerceAtLeast(0.5)
        val rewardR = tpDist / slDist
        // Symmetric mid-basis cost model: full round-trip spread + slippage + commission deducted ONCE via costR for both BUY and SELL.
        val costR = if (totalCostUsd.isFinite()) (totalCostUsd / slDist).coerceAtLeast(0.0) else 0.0
        var currentSl = sl
        var movedToBe = false
        var prevTsMs = openBarTsMs
        var maxFavR = 0.0
        var maxAdvR = 0.0

        for (idx in futureBars.indices) {
            val b = futureBars[idx]
            if (closeBeforeGap && idx > 0 && (b.timestampMs - prevTsMs) > GAP_EXIT_THRESHOLD_MS) {
                val gapExitPrice = futureBars[idx - 1].close
                val rawPnl = if (dir == ApexDirection.BUY) gapExitPrice - entry else entry - gapExitPrice
                val exitR = (rawPnl / slDist) - costR
                return SimOutcome(
                    netR = exitR,
                    barsHeld = idx,
                    costR = costR,
                    exitReason = "GAP_EXIT",
                    maeR = maxAdvR,
                    mfeR = maxFavR
                )
            }
            prevTsMs = b.timestampMs

            val exitHigh = b.high
            val exitLow = b.low
            val barFavR = if (dir == ApexDirection.BUY) (exitHigh - entry) / slDist else (entry - exitLow) / slDist
            val barAdvR = if (dir == ApexDirection.BUY) (entry - exitLow) / slDist else (exitHigh - entry) / slDist
            if (barFavR > maxFavR) maxFavR = barFavR
            if (barAdvR > maxAdvR) maxAdvR = barAdvR

            val hitSl = if (dir == ApexDirection.BUY) exitLow <= currentSl else exitHigh >= currentSl
            val hitTp = if (dir == ApexDirection.BUY) exitHigh >= tp1 else exitLow <= tp1
            if (hitSl) {
                return if (movedToBe) SimOutcome(-costR, idx + 1, costR, "BE", maxAdvR.coerceAtLeast(0.0), maxFavR)
                else SimOutcome(-(1.0 + costR), idx + 1, costR, "SL", maxAdvR.coerceAtLeast(1.0), maxFavR)
            }
            if (hitTp) return SimOutcome(rewardR - costR, idx + 1, costR, "TP1", maxAdvR, maxFavR.coerceAtLeast(rewardR))
            if (enableBeAtOneR && !movedToBe) {
                val oneRPrice = if (dir == ApexDirection.BUY) entry + slDist else entry - slDist
                val hitOneR = if (dir == ApexDirection.BUY) exitHigh >= oneRPrice else exitLow <= oneRPrice
                if (hitOneR) {
                    movedToBe = true
                    currentSl = entry
                }
            }
        }
        val lastExit = futureBars.last().close
        val rawPnl = if (dir == ApexDirection.BUY) lastExit - entry else entry - lastExit
        val exitR = (rawPnl / slDist) - costR
        return SimOutcome(
            netR = exitR,
            barsHeld = futureBars.size,
            costR = costR,
            exitReason = "TIME_STOP",
            maeR = maxAdvR,
            mfeR = maxFavR
        )
    }

    private class TradeAccumulator(val name: String) {
        var busyUntilIdx: Int = -1
        private var trades = 0
        private var wins = 0
        private var tp1Wins = 0
        private var losses = 0
        private var breakevens = 0
        private var timeStops = 0
        private var sumWinR = 0.0
        private var sumLossR = 0.0
        private var equityR = 0.0
        private var beWins = 0
        private var beSumWinR = 0.0
        private var beSumLossR = 0.0
        private var beEquityR = 0.0
        private var peakR = 0.0
        private var maxDdR = 0.0
        private var bePeakR = 0.0
        private var beMaxDdR = 0.0
        private var currentLossStreak = 0
        private var maxLossStreak = 0
        private var highCostTrades = 0
        private val winRs = ArrayList<Double>()
        private val allRawRs = ArrayList<Double>()
        private val allBeRs = ArrayList<Double>()

        fun record(raw: SimOutcome, be: SimOutcome, closeIdx: Int) {
            trades++
            busyUntilIdx = closeIdx
            if (raw.costR > HIGH_COST_WARN_R) highCostTrades++
            if (raw.exitReason == "TIME_STOP") timeStops++
            if (raw.exitReason == "TP1") tp1Wins++
            if (be.exitReason == "BE") breakevens++
            allRawRs.add(raw.netR)
            allBeRs.add(be.netR)
            if (raw.netR > 0.0) {
                wins++
                sumWinR += raw.netR
                winRs.add(raw.netR)
                currentLossStreak = 0
            } else {
                losses++
                sumLossR += abs(raw.netR)
                currentLossStreak++
                if (currentLossStreak > maxLossStreak) maxLossStreak = currentLossStreak
            }
            if (be.netR > 0.0) {
                beWins++
                beSumWinR += be.netR
            } else {
                beSumLossR += abs(be.netR)
            }
            equityR += raw.netR
            if (equityR > peakR) peakR = equityR
            val dd = peakR - equityR
            if (dd > maxDdR) maxDdR = dd

            beEquityR += be.netR
            if (beEquityR > bePeakR) bePeakR = beEquityR
            val beDd = bePeakR - beEquityR
            if (beDd > beMaxDdR) beMaxDdR = beDd
        }

        fun toRow(): BacktestRow {
            val wr = if (trades > 0) (wins.toDouble() / trades) * 100.0 else 0.0
            val pf = when {
                sumLossR > 1e-6 -> sumWinR / sumLossR
                sumWinR > 0.0 -> 9.99
                else -> 0.0
            }
            val beWr = if (trades > 0) (beWins.toDouble() / trades) * 100.0 else 0.0
            val bePf = when {
                beSumLossR > 1e-6 -> beSumWinR / beSumLossR
                beSumWinR > 0.0 -> 9.99
                else -> 0.0
            }
            val top3Sum = winRs.sortedDescending().take(3).sum()
            val top3Share = if (sumWinR > 1e-6) (top3Sum / sumWinR) * 100.0 else 0.0
            val rawTail = computeTailStats(allRawRs)
            val beTail = computeTailStats(allBeRs)
            return BacktestRow(
                engineName = name,
                totalTrades = trades,
                wins = wins,
                losses = losses,
                winRatePct = wr,
                profitFactor = pf,
                totalNetR = equityR,
                maxDrawdownR = maxDdR,
                beProtectedNetR = beEquityR,
                breakevens = breakevens,
                timeStops = timeStops,
                beMaxDrawdownR = beMaxDdR,
                maxLossStreak = maxLossStreak,
                top3WinSharePct = top3Share,
                highCostTrades = highCostTrades,
                expectancyR = if (trades > 0) equityR / trades else 0.0,
                worstTradeR = rawTail.worst,
                p5R = rawTail.p5,
                p1R = rawTail.p1,
                cvar5R = rawTail.cvar5,
                tp1Wins = tp1Wins,
                beWinRatePct = beWr,
                beProfitFactor = bePf,
                beExpectancyR = if (trades > 0) beEquityR / trades else 0.0,
                beWorstTradeR = beTail.worst
            )
        }
    }
}