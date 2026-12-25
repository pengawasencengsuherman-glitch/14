package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ZuhriApp
import com.example.core.AuditLogItem
import com.example.core.BacktestEngine
import com.example.core.BacktestHypothesisRecord
import com.example.core.BacktestPreset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import com.example.core.BacktestReport
import com.example.core.BasisCalibrator
import com.example.core.HypothesisRegistryCodec
import com.example.core.ChartTimeframe
import com.example.core.EngineConfig
import com.example.core.EngineSnapshot
import com.example.core.LotCalculationResult
import com.example.core.MonteCarloResult
import com.example.core.ResonanceMismatchResult
import com.example.core.SignalDirection
import com.example.core.SignalRecapSummary
import com.example.core.SignalStatus
import com.example.core.TradingSignal
import com.example.core.ZfCoreEngine
import com.example.data.ai.AiCompanionRepository
import com.example.data.ai.AiInsightResult
import com.example.data.ai.GeminiAiAnalyst
import com.example.data.ai.GeminiAnalystUiState
import com.example.data.ai.OfflineDisciplineEvaluator
import com.example.service.ZuhriSignalService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class NavTab(val label: String) {
    LIVE("Live"),
    SIGNALS("Sinyal"),
    ENGINE("Engine"),
    CALC("Kalkulator"),
    CONTROL("Kontrol")
}

class ZuhriViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ZuhriApp
    private val repo = app.repository
    private val aiRepository: AiCompanionRepository = OfflineDisciplineEvaluator()
    private val geminiAnalyst = GeminiAiAnalyst()
    private var geminiJob: Job? = null

    val snapshot: StateFlow<EngineSnapshot> = repo.snapshot
    val config: StateFlow<EngineConfig> = repo.configFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = EngineConfig()
    )
    val signals: StateFlow<List<TradingSignal>> = repo.signalsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )
    val auditLogs: StateFlow<List<AuditLogItem>> = repo.auditLogsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    private val _selectedTab = MutableStateFlow(NavTab.LIVE)
    val selectedTab: StateFlow<NavTab> = _selectedTab.asStateFlow()

    private val _selectedTimeframe = MutableStateFlow(ChartTimeframe.M15)
    val selectedTimeframe: StateFlow<ChartTimeframe> = _selectedTimeframe.asStateFlow()

    private val _showBlueprintSheet = MutableStateFlow(false)
    val showBlueprintSheet: StateFlow<Boolean> = _showBlueprintSheet.asStateFlow()

    private val _nowTickMs = MutableStateFlow(System.currentTimeMillis())
    val nowTickMs: StateFlow<Long> = _nowTickMs.asStateFlow()

    private val _monteCarloResult = MutableStateFlow<MonteCarloResult?>(null)
    val monteCarloResult: StateFlow<MonteCarloResult?> = _monteCarloResult.asStateFlow()

    private val _isRunningMc = MutableStateFlow(false)
    val isRunningMc: StateFlow<Boolean> = _isRunningMc.asStateFlow()

    private val _backtestReport = MutableStateFlow<BacktestReport?>(null)
    val backtestReport: StateFlow<BacktestReport?> = _backtestReport.asStateFlow()

    private val _backtestPreset = MutableStateFlow(BacktestPreset.NO_NY_WHIPSAW)
    val backtestPreset: StateFlow<BacktestPreset> = _backtestPreset.asStateFlow()

    private val _backtestUseAtrTrail = MutableStateFlow(true)
    val backtestUseAtrTrail: StateFlow<Boolean> = _backtestUseAtrTrail.asStateFlow()

    private val _isRunningBacktest = MutableStateFlow(false)
    val isRunningBacktest: StateFlow<Boolean> = _isRunningBacktest.asStateFlow()

    private val _aiInsight = MutableStateFlow<AiInsightResult?>(null)
    val aiInsight: StateFlow<AiInsightResult?> = _aiInsight.asStateFlow()

    private val _geminiState = MutableStateFlow<GeminiAnalystUiState>(GeminiAnalystUiState.Idle)
    val geminiState: StateFlow<GeminiAnalystUiState> = _geminiState.asStateFlow()

    private val _hypothesisHistory = MutableStateFlow<List<BacktestHypothesisRecord>>(emptyList())
    val hypothesisHistory: StateFlow<List<BacktestHypothesisRecord>> = _hypothesisHistory.asStateFlow()

    val resonanceMismatch: StateFlow<ResonanceMismatchResult> = combine(signals, config) { sigs, cfg ->
        val closed = sigs.filter {
            it.status == SignalStatus.WIN || it.status == SignalStatus.LOSS ||
                it.status == SignalStatus.BREAKEVEN || it.status == SignalStatus.TIME_STOP
        }
        val wins = closed.count { it.status == SignalStatus.WIN }
        val liveWr = if (closed.isNotEmpty()) (wins.toDouble() / closed.size) * 100.0 else cfg.oosBenchmarkWrPct
        ZfCoreEngine.computeResonanceMismatch(cfg.oosBenchmarkWrPct, liveWr, closed.size)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = ZfCoreEngine.computeResonanceMismatch(52.0, 52.0, 0)
    )

    init {
        repo.startEngineLoop()
        viewModelScope.launch {
            while (true) {
                _nowTickMs.value = System.currentTimeMillis()
                delay(1000L)
            }
        }
        viewModelScope.launch {
            _hypothesisHistory.value = repo.loadHypothesisRegistry()
        }
        viewModelScope.launch {
            val savedCfg = runCatching { repo.configFlow.first() }.getOrDefault(EngineConfig())
            runMonteCarlo(
                winRatePct = savedCfg.oosBenchmarkWrPct.coerceIn(20.0, 90.0),
                avgRewardR = 1.65,
                riskPct = savedCfg.baseRiskPct.coerceIn(0.1, 3.0),
                costDragR = 0.08,
                iterations = 1000
            )
        }
    }

    fun selectTab(tab: NavTab) {
        _selectedTab.value = tab
    }

    fun selectTimeframe(tf: ChartTimeframe) {
        _selectedTimeframe.value = tf
    }

    fun setBlueprintSheetVisible(visible: Boolean) {
        _showBlueprintSheet.value = visible
    }

    fun refreshNow() {
        viewModelScope.launch {
            repo.refreshAllNow()
        }
    }

    fun setServiceEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repo.saveConfig { it.copy(serviceEnabled = enabled) }
            if (enabled) {
                ZuhriSignalService.start(app)
            } else {
                ZuhriSignalService.stop(app)
                repo.startEngineLoop()
            }
        }
    }

    fun startServiceIfConfigured() {
        viewModelScope.launch {
            val enabled = runCatching { repo.configFlow.first().serviceEnabled }.getOrDefault(false)
            if (enabled) {
                ZuhriSignalService.start(app)
            }
        }
    }

    fun triggerManualCooldown(minutes: Int) {
        viewModelScope.launch {
            repo.triggerCooldown(minutes, "Mode Dingin diaktifkan manual oleh operator.")
        }
    }

    fun unlockCooldown() {
        viewModelScope.launch {
            repo.unlockCooldownIfAllowed()
        }
    }

    fun resetDrawdown(period: String) {
        viewModelScope.launch {
            repo.resetDrawdownPeriod(period)
        }
    }

    fun updateSignalOutcome(signal: TradingSignal, status: SignalStatus, realizedR: Double?) {
        viewModelScope.launch {
            repo.updateSignalOutcome(signal, status, realizedR)
        }
    }

    fun updateConfig(transform: (EngineConfig) -> EngineConfig) {
        viewModelScope.launch {
            repo.saveConfig(transform)
        }
    }

    fun testVoiceAlert(direction: SignalDirection) {
        repo.testVoiceAlert(direction)
    }

    fun resetAdaptiveAndShadow() {
        viewModelScope.launch {
            repo.resetAdaptiveAndShadow()
        }
    }

    fun exportBackupJson(onReady: (String) -> Unit) {
        viewModelScope.launch {
            val json = withContext(Dispatchers.IO) {
                repo.exportBackupJson()
            }
            onReady(json)
        }
    }

    fun importBackupJson(rawJson: String, onDone: (Result<Int>) -> Unit) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                repo.importBackupJson(rawJson)
            }
            onDone(result)
        }
    }

    fun getAllSignalsForCsv(onReady: (List<TradingSignal>) -> Unit) {
        viewModelScope.launch {
            val all = withContext(Dispatchers.IO) {
                runCatching { repo.getAllSignalsOnce() }.getOrDefault(signals.value)
            }
            onReady(all)
        }
    }

    fun requestAiJournalReview(recap: SignalRecapSummary) {
        viewModelScope.launch {
            _aiInsight.value = aiRepository.reviewPerformance(recap)
        }
    }

    fun requestAiMacroSummary() {
        viewModelScope.launch {
            _aiInsight.value = aiRepository.summarizeMacroRisk(snapshot.value)
        }
    }

    fun dismissAiInsight() {
        _aiInsight.value = null
    }

    fun requestGeminiJournalReview(recap: SignalRecapSummary) {
        val stamp = "Jurnal ${recap.period.label} · ${recap.closedCount} trade tertutup"
        launchGeminiStream("Review Jurnal AI", geminiAnalyst.buildJournalPrompt(recap), stamp)
    }

    fun requestGeminiMacroBrief() {
        val snap = snapshot.value
        val stamp = "Makro · ${snap.session.label} · ${snap.regime.shortLabel}"
        launchGeminiStream("Ringkasan Makro USD", geminiAnalyst.buildMacroPrompt(snap), stamp)
    }

    fun requestGeminiSignalExplain() {
        val snap = snapshot.value
        val stamp = "Sinyal · ${snap.gate.status} · Meta ${snap.metaQualityPct}%"
        launchGeminiStream("Bedah Sinyal Live", geminiAnalyst.buildSignalExplanationPrompt(snap), stamp)
    }

    fun dismissGeminiState() {
        geminiJob?.cancel()
        geminiJob = null
        _geminiState.value = GeminiAnalystUiState.Idle
    }

    private fun launchGeminiStream(topic: String, prompt: String, stamp: String) {
        geminiJob?.cancel()
        geminiJob = viewModelScope.launch {
            geminiAnalyst.streamAnalysis(topic, prompt, stamp).collect { state ->
                _geminiState.value = state
            }
        }
    }

    fun computeLotPreview(
        equityUsd: Double,
        riskPct: Double,
        entry: Double,
        stopLoss: Double,
        slippageUsd: Double,
        contractSize: Double,
        commissionRt: Double,
        lotStep: Double,
        minLot: Double,
        openCorrRiskPct: Double
    ): LotCalculationResult {
        return ZfCoreEngine.calculateSafeLotSize(
            equityUsd = equityUsd,
            riskPct = riskPct,
            entry = entry,
            stopLoss = stopLoss,
            slippageBufferUsd = slippageUsd,
            contractSizeOz = contractSize,
            commissionRtPerLot = commissionRt,
            lotStep = lotStep,
            minLot = minLot,
            openCorrelatedRiskPct = openCorrRiskPct
        )
    }

    fun runMonteCarlo(
        winRatePct: Double,
        avgRewardR: Double,
        riskPct: Double,
        costDragR: Double,
        iterations: Int = 1000
    ) {
        if (_isRunningMc.value) return
        _isRunningMc.value = true
        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                ZfCoreEngine.runMonteCarloSimulation(
                    winRatePct = winRatePct,
                    avgRewardR = avgRewardR,
                    riskPerTradePct = riskPct,
                    costDragR = costDragR,
                    iterations = iterations
                )
            }
            _monteCarloResult.value = result
            _isRunningMc.value = false
        }
    }

    fun selectBacktestPreset(preset: BacktestPreset) {
        _backtestPreset.value = preset
    }

    fun setBacktestUseAtrTrail(useTrail: Boolean) {
        _backtestUseAtrTrail.value = useTrail
    }

    fun runHistoricalBacktest() {
        if (_isRunningBacktest.value) return
        _isRunningBacktest.value = true
        val preset = _backtestPreset.value
        val useAtrTrail = _backtestUseAtrTrail.value
        viewModelScope.launch {
            val snap = snapshot.value
            val cfg = config.value
            val effectiveSpread = (snap.quote?.spreadPrice ?: 0.25) + cfg.brokerSpreadOffsetUsd.coerceAtLeast(0.0)
            val commPerOz = cfg.commissionRtPerLot / cfg.contractSizeOz.coerceAtLeast(1.0)
            var wasAnomaly = false
            val report = withContext(Dispatchers.Default) {
                val sourceM15 = if (app.repository.warmupM15Cache.size > snap.candlesM15.size) {
                    app.repository.warmupM15Cache
                } else snap.candlesM15
                val sourceH1 = if (app.repository.warmupH1Cache.size > snap.candlesH1.size) {
                    app.repository.warmupH1Cache
                } else snap.candlesH1
                val calResM15 = BasisCalibrator.alignToSpot(sourceM15, snap.quote)
                wasAnomaly = calResM15.wasSkippedAnomaly
                val calM15 = calResM15.candles
                val calH1 = when {
                    sourceM15.isEmpty() -> BasisCalibrator.alignToSpot(sourceH1, snap.quote).candles
                    calResM15.wasSkippedAnomaly -> sourceH1
                    else -> BasisCalibrator.applyOffset(sourceH1, calResM15.offsetUsd)
                }
                val effectiveDailySwap = if (cfg.isSwapFree) 0.0 else cfg.dailySwapUsdPerOz.coerceIn(0.0, 5.0)
                val rawReport = BacktestEngine.run(
                    candlesM15 = calM15,
                    candlesH1 = calH1,
                    spreadUsd = effectiveSpread,
                    slippageUsd = cfg.slippageBufferUsd,
                    commissionPerOzUsd = commPerOz,
                    basisOffsetUsd = calResM15.offsetUsd,
                    minSlPct = preset.minSlPct,
                    minConsensusEngines = preset.minConsensusEngines,
                    includePulseV = preset.includePulseV,
                    onlyPrimeSessions = preset.onlyPrimeSessions,
                    disableBeEngines = preset.disableBeEngines,
                    profileLabel = preset.shortLabel,
                    blockNyOpenWhipsaw = preset.blockNyOpenWhipsaw,
                    closeBeforeGap = true,
                    skipHighVoteExhaustion = preset.skipHighVoteExhaustion,
                    useOrthogonalV2 = preset == BacktestPreset.ORTHOGONAL_V2,
                    useAcademicV3 = preset == BacktestPreset.ACADEMIC_V3,
                    useAllEnginesRecap = preset == BacktestPreset.ALL_ENGINES_RECAP,
                    useTop5Proven = preset == BacktestPreset.TOP5_PROVEN,
                    useAtrTrailingStop = useAtrTrail,
                    dailySwapUsdPerOz = effectiveDailySwap
                )
                if (calResM15.wasSkippedAnomaly) {
                    rawReport.copy(
                        note = "PERINGATAN: Basis anomali dilewati (selisih raw ${String.format(Locale.US, "%+.0f", calResM15.rawOffsetUsd)} USD). ${rawReport.note}"
                    )
                } else {
                    rawReport
                }
            }
            _backtestReport.value = report
            val isRow = report.inSampleRow
            val oosRow = report.outOfSampleRow
            if (report.barsTested >= 65 && isRow != null && oosRow != null) {
                val nowMs = System.currentTimeMillis()
                val idFmt = SimpleDateFormat("yyMMdd-HHmmss-SSS", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val rec = BacktestHypothesisRecord(
                    id = "HYP-${idFmt.format(Date(nowMs))}",
                    timestampMs = nowMs,
                    barsTested = report.barsTested,
                    spreadUsd = effectiveSpread,
                    slippageUsd = cfg.slippageBufferUsd,
                    commissionPerOzUsd = commPerOz,
                    isNetR = isRow.totalNetR,
                    oosNetR = oosRow.totalNetR,
                    oosWinRatePct = oosRow.winRatePct,
                    oosProfitFactor = oosRow.profitFactor,
                    oosMaxDdR = oosRow.maxDrawdownR,
                    costDragPerTradeR = report.costDragPerTradeR,
                    sourceTag = snap.ohlcvSource.shortLabel,
                    basisAnomalySkipped = wasAnomaly
                )
                val updated = (listOf(rec) + _hypothesisHistory.value).take(HypothesisRegistryCodec.MAX_RECORDS)
                _hypothesisHistory.value = updated
                runCatching { repo.saveHypothesisRegistry(updated) }
            }
            _isRunningBacktest.value = false
        }
    }

    fun clearHypothesisHistory() {
        viewModelScope.launch {
            _hypothesisHistory.value = emptyList()
            runCatching { repo.saveHypothesisRegistry(emptyList()) }
        }
    }

    fun warmupM15CacheSize(): Int = maxOf(app.repository.warmupM15Cache.size, snapshot.value.candlesM15.size)

    fun warmupH1CacheSize(): Int = maxOf(app.repository.warmupH1Cache.size, snapshot.value.candlesH1.size)
}