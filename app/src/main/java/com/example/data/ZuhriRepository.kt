package com.example.data

import com.example.core.AcademicEngineSignal
import com.example.core.AcademicQuantEngines
import com.example.core.AdaptiveWeightTracker
import com.example.core.ApexDirection
import com.example.core.ApexQuantEngine
import com.example.core.ApexQuantSignal
import com.example.core.AppHealthMonitor
import com.example.core.AuditLogItem
import com.example.core.ChronoFixSignal
import com.example.core.OrthogonalEngineSignal
import com.example.core.OrthogonalQuantEngines
import com.example.core.PulseVolSignal
import com.example.core.RelValSpreadSignal
import com.example.core.SpectraQuantSignal
import com.example.core.StratStructSignal
import com.example.core.VortexMicroSignal
import com.example.core.BackupPayload
import com.example.core.BackupSerializer
import com.example.core.BadTickFilter
import com.example.core.BasisCalibrator
import com.example.core.Candle
import com.example.core.ChartTimeframe
import com.example.core.ChronoFixEngine
import com.example.core.DualEngineConfluence
import com.example.core.EngineConfig
import com.example.core.EnginePerfStat
import com.example.core.EngineSnapshot
import com.example.core.EntropyKalmanEngine
import com.example.core.EntropyKalmanSignal
import com.example.core.FastTapeSnapshot
import com.example.core.IndicatorSnapshot
import com.example.core.Indicators
import com.example.core.LiveQuote
import com.example.core.MacroIntermarketEngine
import com.example.core.MacroSnapshot
import com.example.core.MarketGuards
import com.example.core.MarketRegime
import com.example.core.MarketSession
import com.example.core.MarketSessionClock
import com.example.core.OutcomeAccounting
import com.example.core.OutcomeDelta
import com.example.core.PersistedRuntimeState
import com.example.core.PulseVolEngine
import com.example.core.RelValSpreadEngine
import com.example.core.RuntimeStateCodec
import com.example.core.ShadowPositionEvaluator
import com.example.core.ShadowPositionRecord
import com.example.core.ShadowStepResult
import com.example.core.SignalAutoResolver
import com.example.core.SignalDirection
import com.example.core.SignalStatus
import com.example.core.SmtDivergenceState
import com.example.core.SpectraQuantEngine
import com.example.core.StratStructEngine
import com.example.core.StressTier
import com.example.core.SystemState
import com.example.core.TradingSignal
import com.example.core.VortexMicroEngine
import com.example.core.BacktestHypothesisRecord
import com.example.core.HypothesisRegistryCodec
import com.example.core.ZfCoreEngine
import com.example.data.local.AuditLogEntity
import com.example.data.local.SessionSnapshotEntity
import com.example.data.local.SettingsStore
import com.example.data.local.SignalEntity
import com.example.data.local.VaultDatabase
import com.example.service.SignalNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max

/**
 * Single-source-of-truth 24/5 repository coordinating free live data feeds,
 * bad-tick filtering, all 10 orthogonal engines, Room Archival Vault, and alerts.
 */
class ZuhriRepository(
    private val marketClient: FreeMarketClient,
    private val database: VaultDatabase,
    private val settingsStore: SettingsStore,
    private val notifier: SignalNotifier,
    private val cacheDir: File? = null,
    private val exportCacheDir: File? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val loopLock = Any()
    private var engineJob: Job? = null
    private var slowSyncJob: Job? = null
    private val recomputeMutex = Mutex()
    private val isBootstrapping = AtomicBoolean(false)
    private val isRefreshing = AtomicBoolean(false)

    private val _snapshot = MutableStateFlow(EngineSnapshot())
    val snapshot: StateFlow<EngineSnapshot> = _snapshot.asStateFlow()

    val configFlow: Flow<EngineConfig> = settingsStore.configFlow

    val signalsFlow: Flow<List<TradingSignal>> =
        database.signalDao().observeSignals().map { list -> list.map { it.toDomain() } }

    val auditLogsFlow: Flow<List<AuditLogItem>> =
        database.auditLogDao().observeLogs().map { list -> list.map { it.toDomain() } }

    private var sRawHistory: MutableList<Double> = mutableListOf()
    private var lastConfirmedQuote: LiveQuote? = null
    private var lastEvaluatedM15BarTs: Long = 0L
    private var pendingRegime: MarketRegime? = null
    private var pendingRegimeStreak: Int = 0
    private var activeRegime: MarketRegime = MarketRegime.TRANSITION
    private var stableBarsAfterCooldown: Int = 0
    private var lastNotifiedConfluenceKey: String? = null
    private var lastConfluenceAlertAtMs: Long = 0L
    private var lastConfluenceAlertDir: SignalDirection? = null
    private var lastAutoCooldownTriggerMs: Long = 0L
    private var lastMilestoneTp1Key: String? = null
    private var lastMilestoneSlKey: String? = null
    private var lastMilestoneBeKey: String? = null
    private var lastStatusNotifMs: Long = 0L
    private var lastStatusStateKey: String = ""
    private val rollingSpreadSamples = ArrayDeque<Double>()
    private val rangingZDriftSamples = ArrayDeque<Double>()
    private val badTickFilter = BadTickFilter()
    private val entryEquityMap = LinkedHashMap<String, Double>()
    private val appliedPnlMap = LinkedHashMap<String, Double>()
    private var lastEngineEvalAtMs = 0L
    private var lastEngineEvalMid = 0.0
    private var lastEngineEvalBarTs = 0L
    private var cachedApexSignal: com.example.core.ApexQuantSignal? = null
    private var cachedStratSignal: com.example.core.StratStructSignal? = null
    private var cachedPulseSignal: com.example.core.PulseVolSignal? = null
    private var cachedMacroSignal: com.example.core.MacroEngineSignal? = null
    private var cachedSpectraSignal: com.example.core.SpectraQuantSignal? = null
    private var cachedVortexSignal: com.example.core.VortexMicroSignal? = null
    private var cachedChronoSignal: com.example.core.ChronoFixSignal? = null
    private var cachedRelValSignal: com.example.core.RelValSpreadSignal? = null
    private var cachedEntropySignal: EntropyKalmanSignal? = null
    private var cachedV2Signals: List<OrthogonalEngineSignal> = emptyList()
    private var cachedV3Signals: List<AcademicEngineSignal> = emptyList()
    private var lastLoggedResearchKey: String? = null
    private var lastNotifiedResearchKey: String? = null
    private var lastEngineEvalBasisOffset = 0.0
    private var lastEngineEvalMacroTs = 0L
    @Volatile
    private var lastHeartbeatRecordMs: Long = 0L
    @Volatile
    private var lastMaintenanceRunMs: Long = 0L
    @Volatile
    private var lastH1CachePersistMs: Long = 0L
    @Volatile
    private var lastM15CachePersistMs: Long = 0L

    @Volatile
    private var currentConfig: EngineConfig = EngineConfig()

    @Volatile
    var warmupM15Cache: List<Candle> = emptyList()
        private set

    @Volatile
    var warmupH1Cache: List<Candle> = emptyList()
        private set

    @Volatile
    private var lastWarmupFetchAttemptMs: Long = 0L

    private val activeShadows = ArrayList<ShadowPositionRecord>()
    private var shadowWins = 0
    private var shadowLosses = 0
    private var shadowNetR = 0.0
    private var adaptiveStats: Map<String, EnginePerfStat> = AdaptiveWeightTracker.emptyMap()
    private var regimeAdaptiveStats: Map<String, EnginePerfStat> = emptyMap()
    private val fastTapeStream = PaxgWebSocketStream()
    private val beProtectedKeys = mutableSetOf<String>()
    private var lastAutoResolveCheckMs = 0L

    @Volatile
    private var lastOhlcvSyncMs = 0L
    @Volatile
    private var lastMacroSyncMs = 0L
    @Volatile
    private var lastCalendarSyncMs = 0L

    private val initJob: Job

    init {
        scope.launch {
            settingsStore.configFlow.collect { cfg ->
                currentConfig = cfg
                AppHealthMonitor.setServiceEnabledMirror(cfg.serviceEnabled)
            }
        }
        initJob = scope.launch {
            recomputeMutex.withLock {
                loadVaultHistoryLocked()
                val (w, l, r) = runCatching { settingsStore.loadShadowStats() }.getOrDefault(Triple(0, 0, 0.0))
                shadowWins = w
                shadowLosses = l
                shadowNetR = r
                val weightsJson = runCatching { settingsStore.loadAdaptiveWeightsJson() }.getOrNull()
                val loadedWeights = AdaptiveWeightTracker.deserialize(weightsJson)
                if (loadedWeights.isNotEmpty()) {
                    adaptiveStats = loadedWeights
                }
                val regimeWeightsJson = runCatching { settingsStore.loadAdaptiveRegimeStatsJson() }.getOrNull()
                regimeAdaptiveStats = AdaptiveWeightTracker.deserializeRegimeStats(regimeWeightsJson)
                val loadedBe = runCatching { settingsStore.loadBeProtectedKeys() }.getOrDefault(emptySet())
                beProtectedKeys.clear()
                beProtectedKeys.addAll(loadedBe)

                val runtime = RuntimeStateCodec.decode(runCatching { settingsStore.loadRuntimeStateJson() }.getOrNull())
                activeShadows.clear()
                activeShadows.addAll(runtime.activeShadows)
                lastNotifiedConfluenceKey = runtime.lastNotifiedConfluenceKey
                lastConfluenceAlertAtMs = runtime.lastConfluenceAlertAtMs
                lastConfluenceAlertDir = runtime.lastConfluenceAlertDir
                lastMilestoneTp1Key = runtime.lastMilestoneTp1Key
                lastMilestoneSlKey = runtime.lastMilestoneSlKey
                lastMilestoneBeKey = runtime.lastMilestoneBeKey
                synchronized(rollingSpreadSamples) {
                    rollingSpreadSamples.clear()
                    runtime.rollingSpreads.forEach { rollingSpreadSamples.addLast(it) }
                }
                rangingZDriftSamples.clear()
                runtime.rangingZDrifts.forEach { rangingZDriftSamples.addLast(it) }
                entryEquityMap.clear()
                entryEquityMap.putAll(runtime.entryEquityMap)
                appliedPnlMap.clear()
                appliedPnlMap.putAll(runtime.appliedPnlMap)

                loadWarmupCachesFromDisk()
            }
        }
    }

    private suspend fun persistRuntimeStateLocked() {
        val spreads = synchronized(rollingSpreadSamples) { rollingSpreadSamples.toList() }
        val encoded = RuntimeStateCodec.encode(
            PersistedRuntimeState(
                activeShadows = activeShadows.toList(),
                lastNotifiedConfluenceKey = lastNotifiedConfluenceKey,
                lastConfluenceAlertAtMs = lastConfluenceAlertAtMs,
                lastConfluenceAlertDir = lastConfluenceAlertDir,
                lastMilestoneTp1Key = lastMilestoneTp1Key,
                lastMilestoneSlKey = lastMilestoneSlKey,
                lastMilestoneBeKey = lastMilestoneBeKey,
                rollingSpreads = spreads,
                rangingZDrifts = rangingZDriftSamples.toList(),
                entryEquityMap = entryEquityMap.toMap(),
                appliedPnlMap = appliedPnlMap.toMap()
            )
        )
        runCatching { settingsStore.saveRuntimeStateJson(encoded) }
    }

    fun startEngineLoop() = synchronized(loopLock) {
        if (engineJob?.isActive == true && slowSyncJob?.isActive == true) return@synchronized
        stopEngineLoopLocked()
        fastTapeStream.start()

        engineJob = scope.launch {
            initJob.join()
            logAudit("INFO", "Engine 24/5 Aktif", "Loop harga live + radar WebSocket PAXG + sync OHLCV/Makro terpisah.")
            refreshAllNow()

            while (isActive) {
                val now = System.currentTimeMillis()
                val session = MarketSessionClock.currentSession(now)
                val basePollMs = (currentConfig.pollingIntervalSec.coerceIn(2, 30)) * 1000L
                val pollMs = computeAdaptivePollMs(session, basePollMs, now)

                try {
                    if (now - lastHeartbeatRecordMs >= 60_000L) {
                        lastHeartbeatRecordMs = now
                        AppHealthMonitor.recordHeartbeat(now)
                    }
                    settingsStore.checkAndRollDailyKey(MarketSessionClock.nyDayKey(now))
                    tickQuote()
                    recomputeEngineState(System.currentTimeMillis())
                } catch (e: Exception) {
                    _snapshot.update { it.copy(lastError = e.message ?: "Gangguan feed harga") }
                }

                delay(pollMs)
            }
        }

        slowSyncJob = scope.launch {
            initJob.join()
            delay(4_000L)
            while (isActive) {
                val now = System.currentTimeMillis()
                val session = MarketSessionClock.currentSession(now)
                try {
                    val ohlcvInterval = if (session == MarketSession.WEEKEND_STANDBY) 300_000L else 60_000L
                    if (now - lastOhlcvSyncMs >= ohlcvInterval) {
                        refreshOhlcv()
                    }
                    if (now - lastMacroSyncMs >= 120_000L) {
                        refreshMacro()
                    }
                    if (now - lastCalendarSyncMs >= 15 * 60_000L) {
                        refreshCalendar()
                    }
                    if (sRawHistory.size < ZfCoreEngine.MIN_WARMUP_SESSIONS ||
                        ((warmupM15Cache.size < 100 || warmupH1Cache.size < 250) && now - lastWarmupFetchAttemptMs >= 10 * 60_000L)
                    ) {
                        bootstrapWarmupVault()
                    }
                    runLongevityMaintenanceIfNeeded(now)
                } catch (e: Exception) {
                    _snapshot.update { it.copy(lastError = e.message ?: "Gangguan sinkronisasi candle") }
                }
                delay(15_000L)
            }
        }
    }

    fun stopEngineLoop() = synchronized(loopLock) {
        stopEngineLoopLocked()
    }

    private fun stopEngineLoopLocked() {
        engineJob?.cancel()
        engineJob = null
        slowSyncJob?.cancel()
        slowSyncJob = null
        fastTapeStream.stop()
    }

    fun onNetworkReconnected() {
        marketClient.resetBackoff()
        fastTapeStream.reconnectNow()
        scope.launch {
            refreshAllNow()
        }
    }

    suspend fun refreshAllNow() {
        if (!isRefreshing.compareAndSet(false, true)) return
        initJob.join()
        _snapshot.update { it.copy(isSyncing = true, lastError = null) }
        try {
            coroutineScope {
                val qDef = async { tickQuote() }
                val cDef = async { refreshOhlcv() }
                val mDef = async { refreshMacro() }
                val calDef = async { refreshCalendar() }
                qDef.await()
                cDef.await()
                mDef.await()
                calDef.await()
            }
            if (sRawHistory.size < ZfCoreEngine.MIN_WARMUP_SESSIONS || warmupM15Cache.size < 100 || warmupH1Cache.size < 250) {
                bootstrapWarmupVault()
            }
            recomputeEngineState(System.currentTimeMillis())
        } catch (e: Exception) {
            _snapshot.update { it.copy(lastError = e.message ?: "Gagal menyegarkan data live") }
        } finally {
            isRefreshing.set(false)
            _snapshot.update { it.copy(isSyncing = false) }
        }
    }

    private suspend fun loadVaultHistoryLocked() = withContext(Dispatchers.IO) {
        val rows = database.sessionSnapshotDao().getAllAscending()
        if (rows.isNotEmpty()) {
            sRawHistory = rows.map { it.sRaw }.takeLast(1200).toMutableList()
            val lastChecksum = rows.last().checksum
            _snapshot.update {
                it.copy(
                    vaultSessionsCount = sRawHistory.size,
                    vaultChecksum = lastChecksum
                )
            }
        }
    }

    private suspend fun loadWarmupCachesFromDisk() = withContext(Dispatchers.IO) {
        val dir = cacheDir ?: return@withContext
        val m15 = readCandlesJson(File(dir, "warmup_m15_cache.json"))
        if (m15.size >= 100) warmupM15Cache = m15
        val h1 = readCandlesJson(File(dir, "warmup_h1_cache.json"))
        if (h1.size >= 40) warmupH1Cache = h1
    }

    private suspend fun saveWarmupCacheToDisk(fileName: String, candles: List<Candle>) = withContext(Dispatchers.IO) {
        val dir = cacheDir ?: return@withContext
        runCatching {
            val arr = JSONArray()
            candles.forEach { c ->
                val row = JSONArray()
                    .put(c.timestampMs)
                    .put(c.open)
                    .put(c.high)
                    .put(c.low)
                    .put(c.close)
                    .put(c.volume)
                arr.put(row)
            }
            val tmp = File(dir, "$fileName.tmp")
            val target = File(dir, fileName)
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(target)) {
                target.writeText(arr.toString())
                tmp.delete()
            }
        }
    }

    private fun readCandlesJson(file: File): List<Candle> {
        if (!file.exists() || !file.isFile || file.length() > 4L * 1024L * 1024L) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val out = ArrayList<Candle>(arr.length())
            for (i in 0 until arr.length()) {
                val r = arr.getJSONArray(i)
                if (r.length() < 6) continue
                val ts = r.optLong(0, -1L)
                val o = r.optDouble(1)
                val h = r.optDouble(2)
                val l = r.optDouble(3)
                val c = r.optDouble(4)
                val v = r.optDouble(5, 0.0)
                if (ts > 0L && o.isFinite() && h.isFinite() && l.isFinite() && c.isFinite() && minOf(o, h, l, c) > 0.0) {
                    val safeHigh = maxOf(h, o, c)
                    val safeLow = minOf(l, o, c)
                    out.add(Candle(ts, o, safeHigh, safeLow, c, v.coerceAtLeast(0.0)))
                }
            }
            out.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
        }.getOrDefault(emptyList())
    }

    private suspend fun bootstrapWarmupVault() {
        if (!isBootstrapping.compareAndSet(false, true)) return
        lastWarmupFetchAttemptMs = System.currentTimeMillis()
        try {
            val (history, h1History) = coroutineScope {
                val m15Def = async { marketClient.fetchWarmupHistory() }
                val h1Def = async {
                    if (warmupH1Cache.size < 250) marketClient.fetchWarmupH1History() else warmupH1Cache
                }
                m15Def.await() to h1Def.await()
            }
            if (h1History.size >= 40) {
                warmupH1Cache = h1History
                saveWarmupCacheToDisk("warmup_h1_cache.json", h1History)
            }
            if (history.size < 40) return
            if (history.size >= 100) {
                warmupM15Cache = history
                saveWarmupCacheToDisk("warmup_m15_cache.json", history)
            }

            val needVaultSeed = recomputeMutex.withLock {
                sRawHistory.size < ZfCoreEngine.MIN_WARMUP_SESSIONS
            }
            if (!needVaultSeed) return

            val vwapSeries = Indicators.sessionVwapSeries(history)
            val entities = ArrayList<SessionSnapshotEntity>(history.size)
            val computedSRaws = ArrayList<Double>(history.size)

            val startIdx = max(20, history.size - 400)
            for (i in startIdx until history.size) {
                val c = history[i]
                val window = history.subList(max(0, i - 25), i + 1)
                val atr = max(Indicators.wilderAtr(window, 14), 0.5)
                val vwap = vwapSeries[i]
                val zDrift = (c.close - vwap) / atr
                val medVol = Indicators.medianVolumeSameHour(window, c.timestampMs, 20)
                val safeVol = if (c.volume > 0.0) c.volume else max(medVol, 1.0)
                val vRatio = safeVol / max(medVol, 1.0)
                val sRaw = ZfCoreEngine.computeSRawValue(zDrift, vRatio)
                val adx = Indicators.wilderAdx(window, 14)
                val er = Indicators.kaufmanEr(window.map { it.close }, 14)
                val regime = ZfCoreEngine.classifyRegime2x2(adx, er)
                val payload = "${c.timestampMs}|${String.format(Locale.US, "%.2f", c.close)}|${String.format(Locale.US, "%.4f", sRaw)}"
                val checksum = Indicators.sha256Short(payload)

                computedSRaws.add(sRaw)
                entities.add(
                    SessionSnapshotEntity(
                        barTimestampMs = c.timestampMs,
                        closePrice = c.close,
                        atrM15 = atr,
                        sRaw = sRaw,
                        zDrift = zDrift,
                        vRatio = vRatio,
                        spreadEstimate = 0.25,
                        regime = regime.name,
                        checksum = checksum
                    )
                )
            }

            withContext(Dispatchers.IO) {
                database.sessionSnapshotDao().upsertAll(entities)
                database.sessionSnapshotDao().pruneOldest()
            }
            recomputeMutex.withLock {
                sRawHistory = computedSRaws.takeLast(1200).toMutableList()
            }
            _snapshot.update {
                it.copy(
                    vaultSessionsCount = entities.size,
                    vaultChecksum = entities.lastOrNull()?.checksum ?: "-"
                )
            }
            logAudit(
                "INFO",
                "Warmup Archival Vault Selesai",
                "Memuat ${entities.size} snapshot historis COMEX GC=F (checksum ${entities.lastOrNull()?.checksum ?: "-"})."
            )
        } finally {
            isBootstrapping.set(false)
        }
    }

    private suspend fun tickQuote() {
        val currentSpreadRef = _snapshot.value.indicators.medianSpreadSameHour.coerceIn(0.15, 1.0)
        val fetched = marketClient.fetchLiveQuote(currentSpreadRef) ?: return

        val prev = lastConfirmedQuote
        val atrM5 = _snapshot.value.indicators.atrM5
        if (!badTickFilter.evaluate(fetched, prev, atrM5)) {
            val jump = if (prev != null) abs(fetched.mid - prev.mid) else 0.0
            logAudit("GATE", "Bad-Tick Dikarantina", "Lompatan harga $${String.format(Locale.US, "%.2f", jump)} > 4.5×ATR_M5 menunggu konfirmasi tick ke-2.")
            return
        }

        if (!fetched.isEstimatedSpread && fetched.spreadPrice in 0.01..5.0) {
            synchronized(rollingSpreadSamples) {
                rollingSpreadSamples.addLast(fetched.spreadPrice)
                while (rollingSpreadSamples.size > 120) rollingSpreadSamples.removeFirst()
            }
        }

        lastConfirmedQuote = fetched
        _snapshot.update {
            it.copy(
                prevMidPrice = prev?.mid ?: fetched.mid,
                quote = fetched,
                ntpDriftMs = marketClient.lastClockDriftMs,
                lastError = null
            )
        }
    }

    private suspend fun refreshOhlcv() = coroutineScope {
        val m5Def = async { marketClient.fetchGoldCandles(ChartTimeframe.M5) }
        val m15Def = async { marketClient.fetchGoldCandles(ChartTimeframe.M15) }
        val h1Def = async { marketClient.fetchGoldCandles(ChartTimeframe.H1) }
        val m5Res = m5Def.await()
        val m15Res = m15Def.await()
        val h1Res = h1Def.await()
        lastOhlcvSyncMs = System.currentTimeMillis()

        _snapshot.update { curr ->
            curr.copy(
                candlesM5 = m5Res?.first ?: curr.candlesM5,
                candlesM15 = m15Res?.first ?: curr.candlesM15,
                candlesH1 = h1Res?.first ?: curr.candlesH1,
                ohlcvSource = m15Res?.second ?: m5Res?.second ?: h1Res?.second ?: curr.ohlcvSource
            )
        }
        // Keep 60-day warmup backtest caches fresh with incoming live M15 & H1 bars (throttled disk write)
        val nowPersist = System.currentTimeMillis()
        m15Res?.first?.takeIf { it.isNotEmpty() }?.let { freshM15 ->
            if (warmupM15Cache.isNotEmpty()) {
                val mergedM15 = (warmupM15Cache + freshM15)
                    .associateBy { it.timestampMs }
                    .values
                    .sortedBy { it.timestampMs }
                    .takeLast(2500)
                warmupM15Cache = mergedM15
                if (nowPersist - lastM15CachePersistMs >= 30L * 60_000L) {
                    lastM15CachePersistMs = nowPersist
                    saveWarmupCacheToDisk("warmup_m15_cache.json", mergedM15)
                }
            }
        }
        h1Res?.first?.takeIf { it.isNotEmpty() }?.let { freshH1 ->
            if (warmupH1Cache.isNotEmpty()) {
                val mergedH1 = (warmupH1Cache + freshH1)
                    .associateBy { it.timestampMs }
                    .values
                    .sortedBy { it.timestampMs }
                    .takeLast(6000)
                warmupH1Cache = mergedH1
                if (nowPersist - lastH1CachePersistMs >= 30L * 60_000L) {
                    lastH1CachePersistMs = nowPersist
                    saveWarmupCacheToDisk("warmup_h1_cache.json", mergedH1)
                }
            }
        }
    }

    private suspend fun refreshMacro() = coroutineScope {
        val dxyDef = async { marketClient.fetchYahooSymbol("DX-Y.NYB", "15m", "2d") }
        val xagDef = async { marketClient.fetchYahooSymbol("SI=F", "15m", "1d") }
        val tnxDef = async { marketClient.fetchYahooSymbol("^TNX", "1d", "5d") }
        val dxy = dxyDef.await()
        val xag = xagDef.await()
        val tnx = tnxDef.await()
        val anyFresh = dxy != null || xag != null || tnx != null
        val syncMs = System.currentTimeMillis()
        lastMacroSyncMs = syncMs

        _snapshot.update { curr ->
            val dxyCandles = dxy?.second?.second ?: curr.macro.dxyCandles
            curr.copy(
                macro = MacroSnapshot(
                    dxyPrice = dxy?.first ?: curr.macro.dxyPrice,
                    dxyChangePct = dxy?.second?.first ?: curr.macro.dxyChangePct,
                    dxyCandles = dxyCandles,
                    xagPrice = xag?.first ?: curr.macro.xagPrice,
                    xagChangePct = xag?.second?.first ?: curr.macro.xagChangePct,
                    us10yYield = tnx?.first ?: curr.macro.us10yYield,
                    us10yChangePct = tnx?.second?.first ?: curr.macro.us10yChangePct,
                    smtDivergence = curr.macro.smtDivergence,
                    updatedAtMs = if (anyFresh) syncMs else curr.macro.updatedAtMs
                )
            )
        }
    }

    private suspend fun refreshCalendar() {
        val events = marketClient.fetchEconomicCalendar()
        lastCalendarSyncMs = System.currentTimeMillis()
        if (events.isNotEmpty()) {
            _snapshot.update { it.copy(economicEvents = events) }
        }
    }

    private suspend fun recomputeEngineState(nowMs: Long) {
        initJob.join()
        recomputeMutex.withLock {
            val curr = _snapshot.value
            val quote = curr.quote
            val m5 = curr.candlesM5
            val m15 = curr.candlesM15
            val h1 = curr.candlesH1
            val config = currentConfig

            val session = MarketSessionClock.currentSession(nowMs)

            // Calibrate futures/proxy candles (GC=F/PAXG) onto live Spot XAUUSD price scale using one shared offset
            val calM15 = BasisCalibrator.alignToSpot(m15, quote)
            val alignedM15 = calM15.candles
            val alignedM5 = when {
                m15.isEmpty() -> BasisCalibrator.alignToSpot(m5, quote).candles
                calM15.wasSkippedAnomaly -> m5
                else -> BasisCalibrator.applyOffset(m5, calM15.offsetUsd)
            }
            val alignedH1 = when {
                m15.isEmpty() -> BasisCalibrator.alignToSpot(h1, quote).candles
                calM15.wasSkippedAnomaly -> h1
                else -> BasisCalibrator.applyOffset(h1, calM15.offsetUsd)
            }

            // Evaluate structural triggers & volume ratio ONLY on closed bars (zero repainting)
            val closedM15 = BasisCalibrator.closedBarsOnly(alignedM15, 15L * 60_000L, nowMs)
            val evalM15 = if (closedM15.size >= 25) closedM15 else alignedM15
            val closedH1 = BasisCalibrator.closedBarsOnly(alignedH1, 60L * 60_000L, nowMs)
            val evalH1 = if (closedH1.size >= 15) closedH1 else alignedH1
            val closedM5 = BasisCalibrator.closedBarsOnly(alignedM5, 5L * 60_000L, nowMs)
            val evalM5 = if (closedM5.size >= 24) closedM5 else alignedM5

            val atrM5 = if (alignedM5.size >= 15) Indicators.wilderAtr(alignedM5, 14) else max(Indicators.wilderAtr(evalM15, 14) * 0.55, 1.5)
            val atrM15 = if (evalM15.size >= 15) Indicators.wilderAtr(evalM15, 14) else 3.0
            val adx14 = if (evalM15.size >= 30) Indicators.wilderAdx(evalM15, 14) else 20.0
            val closesM15 = evalM15.map { it.close }
            val er14 = Indicators.kaufmanEr(closesM15, 14)
            val rsi14 = Indicators.rsi14(closesM15, 14)
            val bb = Indicators.bollingerBands(closesM15, 20, 2.0)
            val vwapSeries = Indicators.sessionVwapSeries(evalM15)
            val vwap = vwapSeries.lastOrNull() ?: quote?.mid ?: closesM15.lastOrNull() ?: 0.0

            val closesH1 = evalH1.map { it.close }
            val useFastHtf = closesH1.size < 180
            val ema50Htf = when {
                closesH1.size >= 20 && useFastHtf -> Indicators.emaLast(closesH1, 21)
                closesH1.size >= 20 -> Indicators.emaLast(closesH1, 50)
                else -> vwap
            }
            val ema200Htf = when {
                closesH1.size >= 55 && useFastHtf -> Indicators.emaLast(closesH1, 55)
                closesH1.size >= 60 -> Indicators.emaLast(closesH1, 200)
                else -> ema50Htf
            }
            val htfBias = when {
                ema50Htf > ema200Htf + atrM15 * 0.05 -> "BULLISH"
                ema50Htf < ema200Htf - atrM15 * 0.05 -> "BEARISH"
                else -> "NETRAL"
            }

            val (asianHigh, asianLow) = Indicators.asianSessionRange(evalM15)
            val medVol = if (evalM15.isNotEmpty()) {
                Indicators.medianVolumeSameHour(evalM15, evalM15.last().timestampMs, 20)
            } else 100.0
            val rawLastVol = evalM15.lastOrNull()?.volume ?: 0.0
            val currentVol = if (rawLastVol > 0.0) rawLastVol else medVol

            if (sRawHistory.size < ZfCoreEngine.MIN_WARMUP_SESSIONS && evalM15.size >= 60) {
                val seedSamples = ArrayList<Double>()
                val seedStart = max(20, evalM15.size - 160)
                for (idx in seedStart until evalM15.size) {
                    val bar = evalM15[idx]
                    val window = evalM15.subList(max(0, idx - 20), idx + 1)
                    val localAtr = max(Indicators.wilderAtr(window, 14), 0.5)
                    val vwapAtBar = vwapSeries.getOrNull(idx) ?: bar.close
                    val z = (bar.close - vwapAtBar) / localAtr
                    val localMedVol = Indicators.medianVolumeSameHour(evalM15.subList(0, idx + 1), bar.timestampMs, 20)
                    val vr = if (localMedVol > 1.0 && bar.volume > 0.0) bar.volume / localMedVol else 1.0
                    val s = ZfCoreEngine.computeSRawValue(z, vr)
                    if (s.isFinite()) seedSamples.add(s)
                }
                if (seedSamples.size >= ZfCoreEngine.MIN_WARMUP_SESSIONS) {
                    sRawHistory.clear()
                    sRawHistory.addAll(seedSamples.takeLast(1200))
                }
            }

            val spreadSampleList = synchronized(rollingSpreadSamples) { rollingSpreadSamples.toList() }
            val medSpread = if (spreadSampleList.size >= 20) {
                Indicators.median(spreadSampleList).coerceIn(0.08, 1.50)
            } else when (config.brokerPreset) {
                "ECN_RAW" -> 0.22
                "STANDARD" -> 0.35
                else -> 0.25
            }

            val dynamicRangingZ90 = if (rangingZDriftSamples.size >= 15) {
                max(1.8, Indicators.percentile(rangingZDriftSamples.toList(), 90.0))
            } else 1.9

            val indicators = IndicatorSnapshot(
                pAnchorVwap = vwap,
                atrM5 = atrM5,
                atrM15 = atrM15,
                adx14 = adx14,
                er14 = er14,
                rsi14 = rsi14,
                bbUpper = bb.upper,
                bbMid = bb.mid,
                bbLower = bb.lower,
                ema50Htf = ema50Htf,
                ema200Htf = ema200Htf,
                htfBias = htfBias,
                asianHigh = asianHigh,
                asianLow = asianLow,
                medianSpreadSameHour = medSpread,
                medianVolumeSameHour = medVol,
                currentVolumeM15 = currentVol,
                zDriftHistory90thRanging = dynamicRangingZ90
            )

            val pMarket = quote?.mid ?: closesM15.lastOrNull() ?: vwap
            val stress = ZfCoreEngine.computeStressMetrics(
                pMarket = pMarket,
                pAnchor = vwap,
                atrSetup = atrM15,
                vTick = currentVol,
                vMedianSameHour = medVol,
                sRawHistory = sRawHistory,
                recentSRawSeries = sRawHistory.takeLast(24)
            )

            val momentum = ZfCoreEngine.computeMomentumState(closesM15)

            val rawRegime = ZfCoreEngine.classifyRegime2x2(adx14, er14)
            val lastBarTs = evalM15.lastOrNull()?.timestampMs ?: 0L
            val isNewM15Bar = lastBarTs > 0L && lastBarTs != lastEvaluatedM15BarTs

            if (isNewM15Bar) {
                lastEvaluatedM15BarTs = lastBarTs
                if (activeRegime == MarketRegime.TRANSITION && pendingRegime == null) {
                    activeRegime = rawRegime
                    pendingRegimeStreak = ZfCoreEngine.HYSTERESIS_BARS_REQUIRED
                } else if (rawRegime == pendingRegime) {
                    pendingRegimeStreak++
                    if (pendingRegimeStreak >= ZfCoreEngine.HYSTERESIS_BARS_REQUIRED) {
                        activeRegime = rawRegime
                    }
                } else {
                    pendingRegime = rawRegime
                    pendingRegimeStreak = 1
                }

                if (stress.sRaw.isFinite()) {
                    sRawHistory.add(stress.sRaw)
                    if (sRawHistory.size > 1200) {
                        sRawHistory = sRawHistory.takeLast(1200).toMutableList()
                    }
                    val payload = "$lastBarTs|${String.format(Locale.US, "%.2f", pMarket)}|${String.format(Locale.US, "%.4f", stress.sRaw)}"
                    val checksum = Indicators.sha256Short(payload)
                    withContext(Dispatchers.IO) {
                        database.sessionSnapshotDao().upsertAll(
                            listOf(
                                SessionSnapshotEntity(
                                    barTimestampMs = lastBarTs,
                                    closePrice = pMarket,
                                    atrM15 = atrM15,
                                    sRaw = stress.sRaw,
                                    zDrift = stress.zDrift,
                                    vRatio = stress.vRatio,
                                    spreadEstimate = quote?.spreadPrice ?: medSpread,
                                    regime = activeRegime.name,
                                    checksum = checksum
                                )
                            )
                        )
                        database.sessionSnapshotDao().pruneOldest()
                    }
                }

                if (activeRegime == MarketRegime.RANGING && stress.zDrift.isFinite()) {
                    rangingZDriftSamples.addLast(abs(stress.zDrift))
                    while (rangingZDriftSamples.size > 120) rangingZDriftSamples.removeFirst()
                }

                val effSpreadCheck = (quote?.spreadPrice ?: 0.0) + config.brokerSpreadOffsetUsd.coerceAtLeast(0.0)
                if (stress.sRaw < stress.p50 && effSpreadCheck <= 0.18 * atrM5) {
                    stableBarsAfterCooldown++
                } else {
                    stableBarsAfterCooldown = 0
                }
            }

            val upcomingHigh = curr.economicEvents
                .filter { it.isHighImpactUsd && it.timestampMs >= nowMs - 20 * 60_000L }
                .minByOrNull { it.timestampMs }
            val minsToNews = upcomingHigh?.let { (it.timestampMs - nowMs) / 60_000.0 }

            val staleSec = if (quote != null) {
                ((nowMs - quote.receivedAtMs).coerceAtLeast(0L)) / 1000.0
            } else 99.0

            val effectiveSpread = (quote?.spreadPrice ?: 0.0) + config.brokerSpreadOffsetUsd.coerceAtLeast(0.0)
            val effectiveQuote = quote?.let { q ->
                if (config.brokerSpreadOffsetUsd > 0.0) {
                    q.copy(
                        bid = q.mid - effectiveSpread / 2.0,
                        ask = q.mid + effectiveSpread / 2.0,
                        spreadPrice = effectiveSpread
                    )
                } else q
            }

            val isWarmup = sRawHistory.size < ZfCoreEngine.MIN_WARMUP_SESSIONS
            val gate = ZfCoreEngine.evaluateExecutionGate(
                spreadPrice = effectiveSpread,
                atrM5 = atrM5,
                medianSpreadSameHour = medSpread,
                session = session,
                minutesToHighImpactNews = minsToNews,
                staleTickSec = staleSec,
                ntpDriftMs = marketClient.lastClockDriftMs,
                stress = stress,
                isWarmup = isWarmup,
                pollingIntervalSec = config.pollingIntervalSec
            )

            val ddLockReason = ZfCoreEngine.checkDrawdownLock(config)
            val inCooldown = config.cooldownUntilMs > nowMs
            val systemState = when {
                ddLockReason != null -> SystemState.HALTED_LOCK
                inCooldown -> SystemState.COOLDOWN
                session == MarketSession.WEEKEND_STANDBY -> SystemState.WEEKEND_STANDBY
                stress.tier == StressTier.FRACTURE && !isWarmup -> {
                    if (nowMs - lastAutoCooldownTriggerMs >= 60_000L) {
                        lastAutoCooldownTriggerMs = nowMs
                        triggerCooldown(30, "Fracture S_raw ≥ P95 terdeteksi otomatis")
                    }
                    SystemState.COOLDOWN
                }
                isWarmup -> SystemState.WARMUP
                !gate.passed -> SystemState.PAUSED_GATE
                else -> SystemState.ACTIVE
            }

            var activeSig = curr.activeSignal?.takeIf {
                it.expiresAtMs > nowMs && (it.status == SignalStatus.ACTIVE || it.status == SignalStatus.EXECUTED)
            }
            var zfDiagnosticNote = if (activeSig != null) {
                "ZF-Core aktif: ${activeSig.direction.label} Playbook ${activeSig.playbook.code}."
            } else if (!gate.passed) {
                gate.blockingReasons.firstOrNull() ?: "Filter proteksi menahan entry baru."
            } else {
                "Memindai setup candle M15…"
            }

            val freshSmt = if (curr.macro.dxyCandles.size >= 24 && evalM15.size >= 24) {
                ZfCoreEngine.computeSmtDivergence(evalM15, curr.macro.dxyCandles)
            } else curr.macro.smtDivergence
            val freshMacro = curr.macro.copy(smtDivergence = freshSmt)

            if (systemState == SystemState.ACTIVE && effectiveQuote != null && activeSig == null) {
                val zfEval = ZfCoreEngine.evaluatePlaybooksWithReason(
                    nowMs = nowMs,
                    quote = effectiveQuote,
                    candlesM15 = evalM15,
                    indicators = indicators,
                    stress = stress,
                    momentum = momentum,
                    regime = activeRegime,
                    session = session,
                    smt = freshSmt,
                    gate = gate,
                    config = config
                )
                zfDiagnosticNote = zfEval.diagnosticNote
                val candidate = zfEval.signal
                if (candidate != null) {
                    val insertedId = withContext(Dispatchers.IO) {
                        database.signalDao().insertIfAbsent(SignalEntity.fromDomain(candidate))
                    }
                    if (insertedId != -1L) {
                        activeSig = candidate
                        entryEquityMap[candidate.idempotencyKey] = config.equityUsd
                        persistRuntimeStateLocked()
                        logAudit(
                            "SIGNAL",
                            "Sinyal ${candidate.direction.label} · Playbook ${candidate.playbook.code}",
                            String.format(
                                Locale.US,
                                "Entry %.2f | SL %.2f | TP1 %.2f | Net RR %.2fR",
                                candidate.entryPrice, candidate.stopLoss, candidate.tp1Price, candidate.netRr
                            )
                        )
                        if (config.notifyOnSignal) {
                            notifier.notifyNewSignal(candidate, config.brokerPriceOffsetUsd)
                        }
                    }
                }
            }

            val quoteForEngines = effectiveQuote ?: quote
            val computedKeyLevels = Indicators.computeKeyPriceLevels(calM15.candles)
            val extraCostPerOz = config.slippageBufferUsd + config.commissionRtPerLot / config.contractSizeOz.coerceAtLeast(1.0)
            val currentMid = quoteForEngines?.mid ?: evalM15.lastOrNull()?.close ?: 0.0
            val shouldEvalCompanions = lastEngineEvalBarTs == 0L ||
                isNewM15Bar ||
                cachedVortexSignal == null ||
                cachedChronoSignal == null ||
                cachedRelValSignal == null ||
                cachedEntropySignal == null ||
                freshMacro.updatedAtMs != lastEngineEvalMacroTs ||
                abs(calM15.offsetUsd - lastEngineEvalBasisOffset) >= 0.50 ||
                abs(currentMid - lastEngineEvalMid) >= 0.35 ||
                (nowMs - lastEngineEvalAtMs) >= 8_000L

            val apexSignal = if (shouldEvalCompanions) {
                ApexQuantEngine.evaluate(
                    nowMs = nowMs,
                    quote = quoteForEngines,
                    candlesM15 = evalM15,
                    candlesH1 = evalH1,
                    extraCostPerOzUsd = extraCostPerOz
                ).also { cachedApexSignal = it }
            } else cachedApexSignal
            val stratSignal = if (shouldEvalCompanions) {
                StratStructEngine.evaluate(
                    nowMs = nowMs,
                    quote = quoteForEngines,
                    candlesM15 = evalM15,
                    candlesH1 = evalH1,
                    extraCostPerOzUsd = extraCostPerOz
                ).also { cachedStratSignal = it }
            } else cachedStratSignal
            val pulseSignal = if (shouldEvalCompanions) {
                PulseVolEngine.evaluate(
                    nowMs = nowMs,
                    quote = quoteForEngines,
                    candlesM15 = evalM15,
                    candlesH1 = evalH1,
                    extraCostPerOzUsd = extraCostPerOz
                ).also { cachedPulseSignal = it }
            } else cachedPulseSignal
            val prevMacro = cachedMacroSignal
            val macroSignal = if (shouldEvalCompanions || prevMacro == null) {
                MacroIntermarketEngine.evaluate(
                    nowMs = nowMs,
                    macro = freshMacro,
                    quote = quoteForEngines,
                    atrM5 = atrM5,
                    session = session
                ).also { cachedMacroSignal = it }
            } else prevMacro
            val spectraSignal = if (shouldEvalCompanions) {
                SpectraQuantEngine.evaluate(
                    nowMs = nowMs,
                    quote = quoteForEngines,
                    candlesM15 = evalM15,
                    candlesH1 = evalH1,
                    candlesM5 = evalM5,
                    keyLevels = computedKeyLevels,
                    extraCostPerOzUsd = extraCostPerOz
                ).also { cachedSpectraSignal = it }
            } else cachedSpectraSignal
            val vortexSignal = if (shouldEvalCompanions) {
                VortexMicroEngine.evaluate(
                    nowMs = nowMs,
                    quote = quoteForEngines,
                    candlesM15 = evalM15,
                    extraCostPerOzUsd = extraCostPerOz
                ).also { cachedVortexSignal = it }
            } else cachedVortexSignal
            val chronoSignal = if (shouldEvalCompanions) {
                ChronoFixEngine.evaluate(
                    nowMs = nowMs,
                    quote = quoteForEngines,
                    candlesM15 = evalM15,
                    asianHigh = computedKeyLevels?.asianHigh ?: 0.0,
                    asianLow = computedKeyLevels?.asianLow ?: 0.0,
                    extraCostPerOzUsd = extraCostPerOz
                ).also { cachedChronoSignal = it }
            } else cachedChronoSignal
            val prevRelVal = cachedRelValSignal
            val relValSignal = if (shouldEvalCompanions || prevRelVal == null) {
                RelValSpreadEngine.evaluate(
                    nowMs = nowMs,
                    quote = quoteForEngines,
                    candlesM15 = evalM15,
                    macro = freshMacro,
                    basisOffsetUsd = calM15.offsetUsd,
                    basisAnomalySkipped = calM15.wasSkippedAnomaly,
                    extraCostPerOzUsd = extraCostPerOz
                ).also { cachedRelValSignal = it }
            } else prevRelVal
            val prevEntropy = cachedEntropySignal
            val entropySignal = if (shouldEvalCompanions || prevEntropy == null) {
                EntropyKalmanEngine.evaluate(
                    nowMs = nowMs,
                    quote = quoteForEngines,
                    candlesM15 = evalM15,
                    extraCostPerOzUsd = extraCostPerOz
                ).also { cachedEntropySignal = it }
            } else prevEntropy

            // Evaluate Orthogonal V2 (7) & Academic V3 (3) outside suspend CFG bloat
            val researchOut = evaluateResearchShadow(
                h1 = h1,
                calOffsetUsd = calM15.offsetUsd,
                calSkippedAnomaly = calM15.wasSkippedAnomaly,
                nowMs = nowMs,
                shouldEval = shouldEvalCompanions,
                effectiveSpread = effectiveSpread,
                config = config
            )
            val v2Signals = researchOut.v2Signals
            val v3Signals = researchOut.v3Signals
            val researchConsensusLabel = researchOut.label
            if (researchOut.auditLogDetail != null) {
                logAudit("INFO", "[SHADOW V2/V3] $researchConsensusLabel", researchOut.auditLogDetail)
            }
            if (config.notifyOnConfluence && researchOut.notifyTitle != null && researchOut.notifyBody != null) {
                notifier.notifyTradeMilestone(researchOut.notifyTitle, researchOut.notifyBody)
            }

            if (shouldEvalCompanions) {
                lastEngineEvalAtMs = nowMs
                lastEngineEvalMid = currentMid
                lastEngineEvalBarTs = lastBarTs
                lastEngineEvalMacroTs = freshMacro.updatedAtMs
                lastEngineEvalBasisOffset = calM15.offsetUsd
            }

            val adaptiveMultipliers = AdaptiveWeightTracker.regimeMultipliers(
                globalStats = adaptiveStats,
                regimeStats = regimeAdaptiveStats,
                activeRegime = activeRegime
            )
            val confluence = DualEngineConfluence.compare(
                mainSignal = activeSig,
                mainHtfBias = indicators.htfBias,
                companion = apexSignal,
                thirdEngine = stratSignal,
                fourthEngine = pulseSignal,
                fifthEngine = macroSignal,
                regime = activeRegime,
                adaptiveMultipliers = adaptiveMultipliers,
                sixthEngine = spectraSignal,
                seventhEngine = vortexSignal,
                eighthEngine = chronoSignal,
                ninthEngine = relValSignal,
                tenthEngine = entropySignal
            )

            val refDir = confluence.direction ?: activeSig?.direction
            val (refEntry, refSl, refTp1) = resolveConsensusReference(
                refDir = refDir,
                activeSig = activeSig,
                anchorMid = effectiveQuote?.mid,
                apexSignal = apexSignal,
                stratSignal = stratSignal,
                pulseSignal = pulseSignal,
                spectraSignal = spectraSignal,
                vortexSignal = vortexSignal,
                chronoSignal = chronoSignal,
                relValSignal = relValSignal,
                entropySignal = entropySignal
            )

            val globalSafety = MarketGuards.evaluateGlobalAlertSafety(
                session = session,
                minutesToHighImpactNews = minsToNews,
                spreadPrice = effectiveSpread,
                atrM5 = atrM5,
                systemState = systemState,
                stressTier = stress.tier,
                refEntryPrice = refEntry,
                refStopLoss = refSl,
                minSlPct = config.minStopFloorPct,
                onlyPrimeSessions = config.onlyPrimeSessionsAlert,
                epochMs = nowMs,
                blockNyOpenWhipsaw = config.blockNyOpenWhipsaw
            )

            val pullbackZone = if (refDir != null && refEntry != null && refSl != null) {
                MarketGuards.buildPullbackZone(refDir, refEntry, refSl, atrM15)
            } else null

            val isQuietNow = config.quietHoursEnabled && MarketSessionClock.isWithinQuietHoursWib(
                epochMs = nowMs,
                startHourWib = config.quietStartHourWib,
                endHourWib = config.quietEndHourWib
            )

            val pairKey = confluence.pairIdempotencyKey
            val minReq = config.minConfluenceAlerts.coerceIn(2, 10)
            val dirCooldownPassed = confluence.direction != lastConfluenceAlertDir ||
                (nowMs - lastConfluenceAlertAtMs) >= 10L * 60_000L
            var runtimeDirty = isNewM15Bar
            if (confluence.isStrongConfluence &&
                confluence.agreementCount >= minReq &&
                globalSafety.isSafeForConfluenceAlert &&
                pairKey != null &&
                pairKey != lastNotifiedConfluenceKey &&
                dirCooldownPassed
            ) {
                lastNotifiedConfluenceKey = pairKey
                lastConfluenceAlertAtMs = nowMs
                lastConfluenceAlertDir = confluence.direction
                runtimeDirty = true
                logAudit(
                    "CONFLUENCE",
                    when {
                        confluence.isDecaConfluence -> "KONFLUENSI 10/10 · ${confluence.direction?.label}"
                        confluence.isNonaConfluence -> "KONFLUENSI 9/${confluence.totalEngines} · ${confluence.direction?.label}"
                        confluence.isOctaConfluence -> "KONFLUENSI 8/${confluence.totalEngines} · ${confluence.direction?.label}"
                        confluence.isHeptaConfluence -> "KONFLUENSI 7/${confluence.totalEngines} · ${confluence.direction?.label}"
                        confluence.isHexaConfluence -> "KONFLUENSI 6/${confluence.totalEngines} · ${confluence.direction?.label}"
                        confluence.isPentaConfluence -> "KONFLUENSI 5/${confluence.totalEngines} · ${confluence.direction?.label}"
                        confluence.isQuadConfluence -> "KONFLUENSI 4/${confluence.totalEngines} · ${confluence.direction?.label}"
                        confluence.isTripleConfluence -> "KUAT 3/${confluence.totalEngines} · ${confluence.direction?.label}"
                        else -> "SEARAH ${confluence.agreementCount}/${confluence.totalEngines} · ${confluence.direction?.label}"
                    },
                    confluence.summary
                )
                if (config.notifyOnConfluence) {
                    notifier.notifyDualConfluence(
                        mainSignal = activeSig,
                        companion = apexSignal,
                        thirdEngine = stratSignal,
                        fourthEngine = pulseSignal,
                        fifthEngine = macroSignal,
                        comparison = confluence,
                        sixthEngine = spectraSignal,
                        priceOffsetUsd = config.brokerPriceOffsetUsd,
                        seventhEngine = vortexSignal,
                        eighthEngine = chronoSignal,
                        ninthEngine = relValSignal,
                        tenthEngine = entropySignal
                    )
                }
                if (config.voiceAlertOnConfluence && !isQuietNow) {
                    notifier.speakConfluence(activeSig, confluence)
                }
                if (activeShadows.size < 3 &&
                    activeShadows.none { it.key == pairKey } &&
                    effectiveQuote != null && refDir != null && refSl != null && refTp1 != null
                ) {
                    val realisticEntry = if (refDir == SignalDirection.BUY) effectiveQuote.ask else effectiveQuote.bid
                    val participants = buildSet {
                        if (activeSig != null && activeSig.direction == refDir) add("ZF")
                        if (apexSignal?.isActionable == true && apexSignal.direction.name == refDir.name) add("APEX")
                        if (stratSignal?.isActionable == true && stratSignal.direction.name == refDir.name) add("STRAT")
                        if (pulseSignal?.isActionable == true && pulseSignal.direction.name == refDir.name) add("PULSE")
                        if (macroSignal.isActionable && macroSignal.direction.name == refDir.name) add("MACRO")
                        if (spectraSignal?.isActionable == true && spectraSignal.direction.name == refDir.name) add("SPECTRA")
                        if (vortexSignal?.isActionable == true && vortexSignal.direction.name == refDir.name) add("VORTEX")
                        if (chronoSignal?.isActionable == true && chronoSignal.direction.name == refDir.name) add("CHRONO")
                        if (relValSignal.isActionable && relValSignal.direction.name == refDir.name) add("RELVAL")
                        if (entropySignal.isActionable && entropySignal.direction.name == refDir.name) add("ENTROPY")
                    }
                    activeShadows.add(
                        ShadowPositionRecord(
                            key = pairKey,
                            dir = refDir,
                            entry = realisticEntry,
                            sl = refSl,
                            tp1 = refTp1,
                            engines = participants,
                            movedToBe = false,
                            openedAtMs = nowMs
                        )
                    )
                    runtimeDirty = true
                }
            }

            // Evaluate open Bid/Ask shadow paper trades (max 3 concurrent) against fresh live quote only
            if (activeShadows.isNotEmpty() && effectiveQuote != null && staleSec <= 20.0) {
                // Entry (Ask/Bid) and exit (Bid/Ask) already incur the full spread once — only add slippage & commission here.
                val shadowCostPerOz = extraCostPerOz
                var statsDirty = false
                val remaining = ArrayList<ShadowPositionRecord>(activeShadows.size)
                for (openShadow in activeShadows) {
                    if (openShadow.openedAtMs == nowMs) {
                        remaining.add(openShadow)
                        continue
                    }
                    when (val step = ShadowPositionEvaluator.step(openShadow, effectiveQuote, costPerOzUsd = shadowCostPerOz, nowMs = nowMs)) {
                        is ShadowStepResult.HitSl -> {
                            shadowNetR += step.realizedR
                            if (!step.wasBe) {
                                shadowLosses++
                            }
                            adaptiveStats = AdaptiveWeightTracker.recordOutcome(adaptiveStats, openShadow.engines, step.realizedR)
                            regimeAdaptiveStats = AdaptiveWeightTracker.recordRegimeOutcome(regimeAdaptiveStats, openShadow.engines, activeRegime, step.realizedR)
                            statsDirty = true
                            runtimeDirty = true
                            val label = if (step.wasBe) {
                                String.format(Locale.US, "Shadow BE (%+.2fR net)", step.realizedR)
                            } else {
                                String.format(Locale.US, "Shadow SL (%+.2fR net)", step.realizedR)
                            }
                            logAudit("INFO", label, "Total: ${shadowWins}W/${shadowLosses}L (${String.format(Locale.US, "%+.2f", shadowNetR)}R)")
                        }
                        is ShadowStepResult.HitTp1 -> {
                            shadowWins++
                            shadowNetR += step.realizedR
                            adaptiveStats = AdaptiveWeightTracker.recordOutcome(adaptiveStats, openShadow.engines, step.realizedR)
                            regimeAdaptiveStats = AdaptiveWeightTracker.recordRegimeOutcome(regimeAdaptiveStats, openShadow.engines, activeRegime, step.realizedR)
                            statsDirty = true
                            runtimeDirty = true
                            logAudit("SIGNAL", "Shadow TP1 (${String.format(Locale.US, "%+.2fR", step.realizedR)} net)", "Total: ${shadowWins}W/${shadowLosses}L (${String.format(Locale.US, "%+.2f", shadowNetR)}R)")
                        }
                        is ShadowStepResult.TimeStop -> {
                            shadowNetR += step.realizedR
                            if (step.realizedR > 0.0) shadowWins++ else if (step.realizedR < 0.0) shadowLosses++
                            adaptiveStats = AdaptiveWeightTracker.recordOutcome(adaptiveStats, openShadow.engines, step.realizedR)
                            regimeAdaptiveStats = AdaptiveWeightTracker.recordRegimeOutcome(regimeAdaptiveStats, openShadow.engines, activeRegime, step.realizedR)
                            statsDirty = true
                            runtimeDirty = true
                            logAudit("INFO", String.format(Locale.US, "Shadow TIME-STOP (%+.2fR net)", step.realizedR), "Total: ${shadowWins}W/${shadowLosses}L (${String.format(Locale.US, "%+.2f", shadowNetR)}R)")
                        }
                        is ShadowStepResult.Keep -> {
                            remaining.add(step.record)
                            if (step.justMovedToBe) {
                                runtimeDirty = true
                                logAudit("INFO", "Shadow +1.0R -> Geser SL ke BE", String.format(Locale.US, "%s @ %.2f diamankan di titik modal.", openShadow.dir.label, openShadow.entry))
                            }
                        }
                    }
                }
                activeShadows.clear()
                activeShadows.addAll(remaining)
                if (statsDirty) {
                    runCatching {
                        settingsStore.saveShadowStats(shadowWins, shadowLosses, shadowNetR)
                        settingsStore.saveAdaptiveWeightsJson(AdaptiveWeightTracker.serialize(adaptiveStats))
                        settingsStore.saveAdaptiveRegimeStatsJson(AdaptiveWeightTracker.serializeRegimeStats(regimeAdaptiveStats))
                    }
                }
            }

            val shadowTotal = shadowWins + shadowLosses
            val beCount = activeShadows.count { it.movedToBe }
            val shadowSummary = when {
                shadowTotal == 0 && activeShadows.isNotEmpty() -> {
                    val first = activeShadows.first()
                    val beTag = if (first.movedToBe) " [BE]" else ""
                    if (activeShadows.size == 1) {
                        "Aktif: ${first.dir.label}$beTag @ ${String.format(Locale.US, "%.2f", first.entry)}"
                    } else {
                        "Aktif: ${activeShadows.size} posisi (${beCount} BE)"
                    }
                }
                shadowTotal == 0 -> "Belum ada hasil shadow live (menunggu sinyal searah aman)."
                else -> {
                    val wr = (shadowWins.toDouble() / shadowTotal) * 100.0
                    val activeTag = when {
                        activeShadows.isEmpty() -> ""
                        beCount > 0 -> " · ${activeShadows.size} Aktif ($beCount BE)"
                        else -> " · ${activeShadows.size} Aktif"
                    }
                    String.format(Locale.US, "%dW/%dL (%.0f%% · %+.2fR)%s", shadowWins, shadowLosses, wr, shadowNetR, activeTag)
                }
            }
            val fastTape = fastTapeStream.snapshot(nowMs)
            val (metaPct, metaNote) = computeMetaQuality(confluence.direction ?: activeSig?.direction, confluence.agreementCount, activeRegime, stress.tier, fastTape)
            val adaptiveWeightsSummary = AdaptiveWeightTracker.formatBrainSummary(adaptiveStats, regimeAdaptiveStats, activeRegime)

            val updatedPre = curr.copy(
                macro = freshMacro,
                indicators = indicators,
                stress = stress,
                momentum = momentum,
                rawRegime = rawRegime,
                regime = activeRegime,
                regimeStreak = pendingRegimeStreak.coerceAtMost(ZfCoreEngine.HYSTERESIS_BARS_REQUIRED),
                systemState = systemState,
                session = session,
                gate = gate,
                activeSignal = activeSig,
                apexSignal = apexSignal,
                stratSignal = stratSignal,
                pulseSignal = pulseSignal,
                macroSignal = macroSignal,
                spectraSignal = spectraSignal,
                vortexSignal = vortexSignal,
                chronoSignal = chronoSignal,
                relValSignal = relValSignal,
                entropySignal = entropySignal,
                orthogonalV2Signals = v2Signals,
                academicV3Signals = v3Signals,
                researchConsensusLabel = researchConsensusLabel,
                globalSafety = globalSafety,
                pullbackZone = pullbackZone,
                keyLevels = computedKeyLevels,
                shadowSummary = shadowSummary,
                adaptiveWeightsSummary = adaptiveWeightsSummary,
                fastTape = fastTape,
                metaQualityPct = metaPct,
                metaQualityNote = metaNote,
                confluence = confluence,
                basisOffsetUsd = calM15.offsetUsd,
                basisAnomalySkipped = calM15.wasSkippedAnomaly,
                basisRawOffsetUsd = calM15.rawOffsetUsd,
                zfDiagnosticNote = zfDiagnosticNote,
                nextHighImpactNews = upcomingHigh,
                minutesToNextNews = minsToNews,
                feedHealthList = marketClient.getHealthSnapshot(),
                ntpDriftMs = marketClient.lastClockDriftMs,
                staleTickSec = staleSec,
                vaultSessionsCount = sRawHistory.size,
                stableBarsSinceCooldown = stableBarsAfterCooldown,
                lastUpdatedMs = nowMs
            )
            val updated = updatedPre.copy(simpleVerdict = BasisCalibrator.buildSimpleVerdict(updatedPre))
            _snapshot.value = updated

            // Real-time +1.0R BE / TP1 / SL milestone alert (fresh quote only; respects Quiet Hours for voice!)
            if (activeSig != null && effectiveQuote != null && staleSec <= 20.0) {
                val isBuy = activeSig.direction == SignalDirection.BUY
                val exitPrice = if (isBuy) effectiveQuote.bid else effectiveQuote.ask
                val slDist = abs(activeSig.entryPrice - activeSig.stopLoss)
                val isBeArmed = activeSig.idempotencyKey in beProtectedKeys
                val effectiveSl = if (isBeArmed) activeSig.entryPrice else activeSig.stopLoss
                val oneRPrice = if (isBuy) activeSig.entryPrice + slDist else activeSig.entryPrice - slDist
                val hitOneR = slDist >= 0.5 && if (isBuy) exitPrice >= oneRPrice else exitPrice <= oneRPrice
                val hitTp1 = if (isBuy) exitPrice >= activeSig.tp1Price else exitPrice <= activeSig.tp1Price
                val hitSl = if (isBuy) exitPrice <= effectiveSl else exitPrice >= effectiveSl
                if (hitTp1 && activeSig.idempotencyKey != lastMilestoneTp1Key) {
                    lastMilestoneTp1Key = activeSig.idempotencyKey
                    runtimeDirty = true
                    val msg = String.format(Locale.US, "TP1 %.2f tersentuh (exit %.2f)! Ambil 50%% profit & geser SL ke BE.", activeSig.tp1Price + config.brokerPriceOffsetUsd, exitPrice + config.brokerPriceOffsetUsd)
                    logAudit("SIGNAL", "TP1 TERCAPAI · ${activeSig.direction.label}", msg)
                    if (config.notifyOnSignal) notifier.notifyTradeMilestone("TP1 Tercapai · Geser SL ke BE", msg)
                    if (config.voiceAlertOnConfluence && !isQuietNow) {
                        notifier.speakTradeMilestone(
                            "Target TP1 tercapai. Ambil sebagian profit dan geser stop loss ke titik modal.",
                            "Take profit one reached. Move stop loss to breakeven."
                        )
                    }
                } else if (hitSl && activeSig.idempotencyKey != lastMilestoneSlKey) {
                    lastMilestoneSlKey = activeSig.idempotencyKey
                    runtimeDirty = true
                    val slTitle = if (isBeArmed) "Area BE Tersentuh" else "Area Stop Loss Tersentuh"
                    val msg = String.format(Locale.US, "Harga exit %.2f menyentuh level %.2f.", exitPrice + config.brokerPriceOffsetUsd, effectiveSl + config.brokerPriceOffsetUsd)
                    logAudit("GATE", "$slTitle · ${activeSig.direction.label}", msg)
                    if (config.notifyOnSignal) notifier.notifyTradeMilestone(slTitle, msg)
                    if (config.voiceAlertOnConfluence && !isQuietNow) {
                        notifier.speakTradeMilestone(
                            if (isBeArmed) "Harga kembali ke titik modal breakeven." else "Peringatan. Harga menyentuh area stop loss.",
                            if (isBeArmed) "Price returned to breakeven." else "Warning. Price touched stop loss zone."
                        )
                    }
                } else if (hitOneR && activeSig.idempotencyKey != lastMilestoneBeKey && activeSig.idempotencyKey != lastMilestoneTp1Key) {
                    lastMilestoneBeKey = activeSig.idempotencyKey
                    runtimeDirty = true
                    val msg = String.format(Locale.US, "Profit +1.0R tercapai (exit %.2f). Disarankan geser SL ke BE %.2f.", exitPrice + config.brokerPriceOffsetUsd, activeSig.entryPrice + config.brokerPriceOffsetUsd)
                    logAudit("SIGNAL", "+1.0R · Geser SL ke BE · ${activeSig.direction.label}", msg)
                    if (config.notifyOnSignal) notifier.notifyTradeMilestone("+1.0R Tercapai · Geser SL ke BE", msg)
                    if (config.voiceAlertOnConfluence && !isQuietNow) {
                        notifier.speakTradeMilestone(
                            "Profit satu R tercapai. Segera geser stop loss ke titik modal.",
                            "One R profit reached. Move stop loss to breakeven."
                        )
                    }
                }
            }

            if (runtimeDirty) {
                persistRuntimeStateLocked()
            }

            // Automatic live/catch-up outcome resolver for open archived signals (strictly closed M15 bars!)
            if (isNewM15Bar || nowMs - lastAutoResolveCheckMs >= 5_000L) {
                lastAutoResolveCheckMs = nowMs
                val openEntities = withContext(Dispatchers.IO) {
                    database.signalDao().getOpenSignals()
                }
                val totalCostPerOz = effectiveSpread + extraCostPerOz
                var beChanged = false
                for (entity in openEntities) {
                    val sig = entity.toDomain()
                    val alreadyBe = sig.idempotencyKey in beProtectedKeys
                    val res = SignalAutoResolver.evaluateSignal(
                        signal = sig,
                        quote = effectiveQuote,
                        candlesM15AfterSignal = closedM15,
                        nowMs = nowMs,
                        alreadyMovedToBe = alreadyBe,
                        costPerOzUsd = totalCostPerOz
                    ) ?: continue
                    if (res.reason == "BE_ARMED") {
                        if (beProtectedKeys.add(sig.idempotencyKey)) {
                            beChanged = true
                            logAudit("INFO", "Otomatis +1.0R -> BE Siap", "Sinyal ${sig.playbook.code} ${sig.direction.label} dilindungi di titik modal.")
                        }
                    } else {
                        if (beProtectedKeys.remove(sig.idempotencyKey)) beChanged = true
                        val wasExecutedByUser = sig.status == SignalStatus.EXECUTED
                        applySignalOutcomeLocked(sig, res.newStatus, res.realizedR, updateAccountPnl = wasExecutedByUser)
                        logAudit("SIGNAL", "Evaluasi Otomatis · ${res.newStatus.label}", res.reason)
                    }
                }
                if (beChanged) {
                    runCatching { settingsStore.saveBeProtectedKeys(beProtectedKeys.toSet()) }
                }
            }

            // Throttle status bar notification
            val statusStateKey = "${updated.systemState}|${updated.activeSignal?.idempotencyKey}|${updated.confluence.status}|${updated.confluence.agreementCount}"
            if (config.serviceEnabled && (nowMs - lastStatusNotifMs >= 10_000L || statusStateKey != lastStatusStateKey)) {
                lastStatusNotifMs = nowMs
                lastStatusStateKey = statusStateKey
                notifier.updateStatus(updated, config.brokerPriceOffsetUsd)
            }
        }
    }

    suspend fun triggerCooldown(minutes: Int, reason: String) {
        val until = System.currentTimeMillis() + minutes * 60_000L
        stableBarsAfterCooldown = 0
        settingsStore.updateConfig { it.copy(cooldownUntilMs = until, consecutiveLosses = 0) }
        logAudit("COOLDOWN", "Mode Dingin Diaktifkan ($minutes mnt)", reason)
        notifier.notifyCircuitBreaker("Mode Dingin Aktif ($minutes mnt)", reason)
    }

    suspend fun unlockCooldownIfAllowed() {
        settingsStore.updateConfig { it.copy(cooldownUntilMs = 0L, consecutiveLosses = 0) }
        logAudit("INFO", "Mode Dingin Dibuka", "Operator membuka ulang status setelah verifikasi disiplin.")
    }

    suspend fun updateSignalOutcome(
        signal: TradingSignal,
        status: SignalStatus,
        realizedR: Double?,
        updateAccountPnl: Boolean = true
    ) {
        initJob.join()
        recomputeMutex.withLock {
            applySignalOutcomeLocked(signal, status, realizedR, updateAccountPnl)
        }
    }

    private suspend fun applySignalOutcomeLocked(
        signal: TradingSignal,
        status: SignalStatus,
        realizedR: Double?,
        updateAccountPnl: Boolean
    ) {
        val prevEntity = withContext(Dispatchers.IO) {
            database.signalDao().findByKey(signal.idempotencyKey)
        }
        val prevStatus = prevEntity?.let { runCatching { SignalStatus.valueOf(it.status) }.getOrNull() }
        withContext(Dispatchers.IO) {
            database.signalDao().updateOutcome(signal.idempotencyKey, status.name, realizedR)
        }
        if (updateAccountPnl) {
            val prevApplied = appliedPnlMap[signal.idempotencyKey] ?: 0.0
            val savedEntryEq = entryEquityMap[signal.idempotencyKey]
            var computedDelta: OutcomeDelta? = null
            var shouldTriggerCooldown = false
            settingsStore.updateConfig { cfg ->
                val delta = OutcomeAccounting.computeDelta(
                    previousStatus = prevStatus,
                    previousAppliedPnlUsd = prevApplied,
                    newStatus = status,
                    newRealizedR = realizedR,
                    riskPctUsed = signal.riskPctUsed,
                    suggestedLots = signal.suggestedLots,
                    entryEquityUsd = savedEntryEq ?: cfg.equityUsd,
                    currentConsecutiveLosses = cfg.consecutiveLosses
                )
                computedDelta = delta
                if (delta.skippedZeroLot && prevApplied == 0.0) {
                    shouldTriggerCooldown = false
                    cfg
                } else {
                    shouldTriggerCooldown = !delta.skippedZeroLot && delta.nextConsecutiveLosses >= 3
                    cfg.copy(
                        equityUsd = (cfg.equityUsd + delta.pnlDeltaUsd).coerceAtLeast(10.0),
                        dailyRealizedPnlUsd = cfg.dailyRealizedPnlUsd + delta.pnlDeltaUsd,
                        weeklyRealizedPnlUsd = cfg.weeklyRealizedPnlUsd + delta.pnlDeltaUsd,
                        monthlyRealizedPnlUsd = cfg.monthlyRealizedPnlUsd + delta.pnlDeltaUsd,
                        consecutiveLosses = delta.nextConsecutiveLosses
                    )
                }
            }
            val finalDelta = computedDelta
            if (finalDelta != null && (!finalDelta.skippedZeroLot || prevApplied != 0.0)) {
                appliedPnlMap[signal.idempotencyKey] = finalDelta.newAppliedPnlUsd
                persistRuntimeStateLocked()
                if (shouldTriggerCooldown) {
                    triggerCooldown(45, "3 kekalahan beruntun dalam satu sesi (Bab 7.2).")
                }
            }
        }
        logAudit(
            "INFO",
            "Outcome Sinyal ${signal.playbook.code}: ${status.label}",
            "Key ${signal.idempotencyKey} · Realized ${realizedR?.let { String.format(Locale.US, "%.2fR", it) } ?: "-"}"
        )
        if (_snapshot.value.activeSignal?.idempotencyKey == signal.idempotencyKey &&
            status != SignalStatus.ACTIVE && status != SignalStatus.EXECUTED
        ) {
            _snapshot.update { it.copy(activeSignal = null) }
        }
    }

    suspend fun resetDrawdownPeriod(period: String) {
        var anchorEquity = currentConfig.equityUsd
        settingsStore.updateConfig { cfg ->
            anchorEquity = cfg.equityUsd
            when (period) {
                "DAILY" -> cfg.copy(dailyStartEquityUsd = cfg.equityUsd, dailyRealizedPnlUsd = 0.0)
                "WEEKLY" -> cfg.copy(weeklyStartEquityUsd = cfg.equityUsd, weeklyRealizedPnlUsd = 0.0)
                else -> cfg.copy(monthlyStartEquityUsd = cfg.equityUsd, monthlyRealizedPnlUsd = 0.0)
            }
        }
        logAudit("INFO", "Reset Drawdown $period", "Patokan ekuitas diperbarui ke $${String.format(Locale.US, "%.2f", anchorEquity)}.")
    }

    suspend fun saveConfig(transform: (EngineConfig) -> EngineConfig) {
        settingsStore.updateConfig(transform)
    }

    suspend fun resetAdaptiveAndShadow() {
        initJob.join()
        recomputeMutex.withLock {
            shadowWins = 0
            shadowLosses = 0
            shadowNetR = 0.0
            activeShadows.clear()
            lastNotifiedConfluenceKey = null
            lastConfluenceAlertAtMs = 0L
            lastConfluenceAlertDir = null
            adaptiveStats = AdaptiveWeightTracker.emptyMap()
            regimeAdaptiveStats = emptyMap()
            beProtectedKeys.clear()
            runCatching {
                settingsStore.saveShadowStats(0, 0, 0.0)
                settingsStore.saveAdaptiveWeightsJson(AdaptiveWeightTracker.serialize(adaptiveStats))
                settingsStore.saveAdaptiveRegimeStatsJson(AdaptiveWeightTracker.serializeRegimeStats(regimeAdaptiveStats))
                settingsStore.saveBeProtectedKeys(emptySet())
            }
            persistRuntimeStateLocked()
            _snapshot.update {
                it.copy(
                    shadowSummary = "Belum ada hasil shadow live (baru direset).",
                    adaptiveWeightsSummary = AdaptiveWeightTracker.formatSummary(adaptiveStats)
                )
            }
        }
        logAudit("INFO", "Reset Bobot Adaptif & Shadow", "Statistik Shadow Live dan bobot 10 mesin dikembalikan ke 1.00× netral.")
    }

    suspend fun getAllSignalsOnce(): List<TradingSignal> {
        return withContext(Dispatchers.IO) {
            database.signalDao().getAllSignalsOnce().map { it.toDomain() }
        }
    }

    suspend fun exportBackupJson(): String {
        initJob.join()
        return recomputeMutex.withLock {
            val allSignals = withContext(Dispatchers.IO) {
                database.signalDao().getAllSignalsOnce().map { it.toDomain() }
            }
            val cfg = settingsStore.configFlow.first()
            BackupSerializer.encode(
                BackupPayload(
                    version = 1,
                    exportedAtMs = System.currentTimeMillis(),
                    signals = allSignals,
                    adaptiveWeightsJson = AdaptiveWeightTracker.serialize(adaptiveStats),
                    shadowWins = shadowWins,
                    shadowLosses = shadowLosses,
                    shadowNetR = shadowNetR,
                    equityUsd = cfg.equityUsd,
                    baseRiskPct = cfg.baseRiskPct,
                    brokerSpreadOffsetUsd = cfg.brokerSpreadOffsetUsd,
                    brokerPriceOffsetUsd = cfg.brokerPriceOffsetUsd,
                    minConfluenceAlerts = cfg.minConfluenceAlerts
                )
            )
        }
    }

    suspend fun importBackupJson(rawJson: String): Result<Int> {
        val payload = BackupSerializer.decode(rawJson)
            ?: return Result.failure(IllegalArgumentException("Format, checksum SHA-256, atau rentang nilai file backup JSON tidak valid."))
        val restoredWeights = if (payload.adaptiveWeightsJson.isBlank()) {
            AdaptiveWeightTracker.emptyMap()
        } else {
            val parsed = AdaptiveWeightTracker.deserializeStrict(payload.adaptiveWeightsJson)
                ?: return Result.failure(IllegalArgumentException("Field adaptiveWeightsJson pada file backup rusak atau tidak valid."))
            parsed
        }
        initJob.join()
        val persistFailure: Throwable? = recomputeMutex.withLock {
            try {
                withContext(Dispatchers.IO) {
                    database.signalDao().insertAllIfAbsent(payload.signals.map { SignalEntity.fromDomain(it) })
                }
                settingsStore.saveShadowStats(payload.shadowWins, payload.shadowLosses, payload.shadowNetR)
                settingsStore.saveAdaptiveWeightsJson(AdaptiveWeightTracker.serialize(restoredWeights))
                settingsStore.saveBeProtectedKeys(emptySet())
                settingsStore.updateConfig { cfg ->
                    cfg.copy(
                        equityUsd = payload.equityUsd,
                        baseRiskPct = payload.baseRiskPct,
                        brokerSpreadOffsetUsd = payload.brokerSpreadOffsetUsd,
                        brokerPriceOffsetUsd = payload.brokerPriceOffsetUsd,
                        minConfluenceAlerts = payload.minConfluenceAlerts.coerceIn(2, 10)
                    )
                }

                shadowWins = payload.shadowWins
                shadowLosses = payload.shadowLosses
                shadowNetR = payload.shadowNetR
                adaptiveStats = restoredWeights
                activeShadows.clear()
                beProtectedKeys.clear()
                entryEquityMap.clear()
                appliedPnlMap.clear()
                lastNotifiedConfluenceKey = null
                lastConfluenceAlertAtMs = 0L
                lastConfluenceAlertDir = null
                lastMilestoneTp1Key = null
                lastMilestoneSlKey = null
                lastMilestoneBeKey = null
                persistRuntimeStateLocked()

                val total = shadowWins + shadowLosses
                val wr = if (total > 0) (shadowWins.toDouble() / total) * 100.0 else 0.0
                val summary = if (total == 0) {
                    "Belum ada hasil shadow live (menunggu sinyal searah aman)."
                } else {
                    String.format(Locale.US, "%dW/%dL (%.0f%% · %+.2fR)", shadowWins, shadowLosses, wr, shadowNetR)
                }
                _snapshot.value = _snapshot.value.copy(
                    shadowSummary = summary,
                    adaptiveWeightsSummary = AdaptiveWeightTracker.formatSummary(adaptiveStats)
                )
                null
            } catch (e: Exception) {
                e
            }
        }
        if (persistFailure != null) {
            logAudit("GATE", "Restore Backup Gagal", persistFailure.message ?: "Gagal menulis data ke penyimpanan lokal.")
            return Result.failure(persistFailure)
        }
        logAudit("INFO", "Restore Backup Berhasil", "Memulihkan ${payload.signals.size} sinyal, bobot adaptif, dan pengaturan risiko.")
        return Result.success(payload.signals.size)
    }

    fun testVoiceAlert(direction: SignalDirection) {
        notifier.testVoiceAlert(direction)
    }

    suspend fun loadHypothesisRegistry(): List<BacktestHypothesisRecord> {
        val raw = runCatching { settingsStore.loadHypothesisRegistryJson() }.getOrNull()
        return HypothesisRegistryCodec.decode(raw)
    }

    suspend fun saveHypothesisRegistry(records: List<BacktestHypothesisRecord>) {
        val encoded = HypothesisRegistryCodec.encode(records.take(HypothesisRegistryCodec.MAX_RECORDS))
        settingsStore.saveHypothesisRegistryJson(encoded)
    }

    suspend fun logAudit(level: String, title: String, detail: String) {
        val now = System.currentTimeMillis()
        val checksum = Indicators.sha256Short("$now|$level|$title|$detail")
        withContext(Dispatchers.IO) {
            database.auditLogDao().insert(
                AuditLogEntity(
                    timestampMs = now,
                    level = level,
                    title = title,
                    detail = detail,
                    checksum = checksum
                )
            )
            database.auditLogDao().pruneOldest()
        }
    }

    private fun resolveConsensusReference(
        refDir: SignalDirection?,
        activeSig: TradingSignal?,
        anchorMid: Double?,
        apexSignal: ApexQuantSignal?,
        stratSignal: StratStructSignal?,
        pulseSignal: PulseVolSignal?,
        spectraSignal: SpectraQuantSignal?,
        vortexSignal: VortexMicroSignal?,
        chronoSignal: ChronoFixSignal?,
        relValSignal: RelValSpreadSignal,
        entropySignal: EntropyKalmanSignal
    ): Triple<Double?, Double?, Double?> {
        if (activeSig != null) {
            return Triple(activeSig.entryPrice, activeSig.stopLoss, activeSig.tp1Price)
        }
        val candidates = ArrayList<Triple<Double, Double, Double>>(8)
        if (refDir != null) {
            val wantDir = if (refDir == SignalDirection.BUY) ApexDirection.BUY else ApexDirection.SELL
            if (apexSignal?.isActionable == true && apexSignal.direction == wantDir) candidates.add(Triple(apexSignal.entryPrice, apexSignal.stopLoss, apexSignal.tp1Price))
            if (stratSignal?.isActionable == true && stratSignal.direction == wantDir) candidates.add(Triple(stratSignal.entryPrice, stratSignal.stopLoss, stratSignal.tp1Price))
            if (pulseSignal?.isActionable == true && pulseSignal.direction == wantDir) candidates.add(Triple(pulseSignal.entryPrice, pulseSignal.stopLoss, pulseSignal.tp1Price))
            if (spectraSignal?.isActionable == true && spectraSignal.direction == wantDir) candidates.add(Triple(spectraSignal.entryPrice, spectraSignal.stopLoss, spectraSignal.tp1Price))
            if (vortexSignal?.isActionable == true && vortexSignal.direction == wantDir) candidates.add(Triple(vortexSignal.entryPrice, vortexSignal.stopLoss, vortexSignal.tp1Price))
            if (chronoSignal?.isActionable == true && chronoSignal.direction == wantDir) candidates.add(Triple(chronoSignal.entryPrice, chronoSignal.stopLoss, chronoSignal.tp1Price))
            if (relValSignal.isActionable && relValSignal.direction == wantDir) candidates.add(Triple(relValSignal.entryPrice, relValSignal.stopLoss, relValSignal.tp1Price))
            if (entropySignal.isActionable && entropySignal.direction == wantDir) candidates.add(Triple(entropySignal.entryPrice, entropySignal.stopLoss, entropySignal.tp1Price))
        }
        if (refDir != null && candidates.isNotEmpty()) {
            val anchor = anchorMid ?: candidates.first().first
            val med = MarketGuards.buildMedianTradeGeometry(refDir == SignalDirection.BUY, anchor, candidates)
            if (med != null) return Triple(med.entryPrice, med.stopLoss, med.tp1Price)
        }
        val fallback = apexSignal?.takeIf { it.isActionable }?.let { Triple(it.entryPrice, it.stopLoss, it.tp1Price) }
            ?: stratSignal?.takeIf { it.isActionable }?.let { Triple(it.entryPrice, it.stopLoss, it.tp1Price) }
            ?: pulseSignal?.takeIf { it.isActionable }?.let { Triple(it.entryPrice, it.stopLoss, it.tp1Price) }
            ?: spectraSignal?.takeIf { it.isActionable }?.let { Triple(it.entryPrice, it.stopLoss, it.tp1Price) }
            ?: vortexSignal?.takeIf { it.isActionable }?.let { Triple(it.entryPrice, it.stopLoss, it.tp1Price) }
            ?: chronoSignal?.takeIf { it.isActionable }?.let { Triple(it.entryPrice, it.stopLoss, it.tp1Price) }
            ?: relValSignal.takeIf { it.isActionable }?.let { Triple(it.entryPrice, it.stopLoss, it.tp1Price) }
            ?: entropySignal.takeIf { it.isActionable }?.let { Triple(it.entryPrice, it.stopLoss, it.tp1Price) }
        return Triple(fallback?.first, fallback?.second, fallback?.third)
    }

    private suspend fun runLongevityMaintenanceIfNeeded(nowMs: Long) {
        if (lastMaintenanceRunMs > 0L && nowMs - lastMaintenanceRunMs < 24L * 60L * 60_000L) return
        lastMaintenanceRunMs = nowMs
        var prunedFiles = 0
        withContext(Dispatchers.IO) {
            runCatching { database.signalDao().pruneOldestClosed() }
            runCatching { database.auditLogDao().pruneOldest() }
            val dirs = buildList {
                exportCacheDir?.let { add(File(it, "exports")) }
                cacheDir?.let { add(File(it, "exports")) }
            }
            if (dirs.isNotEmpty()) {
                prunedFiles = AppHealthMonitor.pruneStaleExportFiles(dirs, nowMs = nowMs)
            }
        }
        AppHealthMonitor.recordMaintenance(prunedFiles, nowMs)
    }

    private data class ResearchShadowResult(
        val v2Signals: List<OrthogonalEngineSignal>,
        val v3Signals: List<AcademicEngineSignal>,
        val label: String,
        val auditLogDetail: String?,
        val notifyTitle: String? = null,
        val notifyBody: String? = null
    )

    private fun evaluateResearchShadow(
        h1: List<Candle>,
        calOffsetUsd: Double,
        calSkippedAnomaly: Boolean,
        nowMs: Long,
        shouldEval: Boolean,
        effectiveSpread: Double,
        config: EngineConfig
    ): ResearchShadowResult {
        val researchH1Raw = if (warmupH1Cache.size > h1.size) {
            (warmupH1Cache + h1).associateBy { it.timestampMs }.values.sortedBy { it.timestampMs }
        } else h1
        val alignedH1Research = if (!calSkippedAnomaly && abs(calOffsetUsd) in 0.05..150.0) {
            BasisCalibrator.applyOffset(researchH1Raw, calOffsetUsd)
        } else researchH1Raw
        val evalH1Research = BasisCalibrator.closedBarsOnly(alignedH1Research, 60L * 60_000L, nowMs)
        val spread = effectiveSpread.coerceAtLeast(0.10)
        val comm = config.commissionRtPerLot / config.contractSizeOz.coerceAtLeast(1.0)
        val v2 = if (shouldEval || cachedV2Signals.isEmpty()) {
            OrthogonalQuantEngines.evaluateLatest(evalH1Research, spread, config.slippageBufferUsd, comm)
                .also { cachedV2Signals = it }
        } else cachedV2Signals
        val v3 = if (shouldEval || cachedV3Signals.isEmpty()) {
            AcademicQuantEngines.evaluateLatest(evalH1Research, spread, config.slippageBufferUsd, comm)
                .also { cachedV3Signals = it }
        } else cachedV3Signals
        val ready = evalH1Research.size > OrthogonalQuantEngines.MIN_WARMUP_BARS
        val label = if (!ready) {
            "Warmup H1 ${evalH1Research.size}/${OrthogonalQuantEngines.MIN_WARMUP_BARS + 1} bar"
        } else {
            val v3Act = v3.filter { it.isActionable }
            val v2Buy = v2.count { it.isActionable && it.direction == ApexDirection.BUY }
            val v2Sell = v2.count { it.isActionable && it.direction == ApexDirection.SELL }
            val ewmac = v3.firstOrNull { it.engineName == AcademicQuantEngines.NAME_EWMAC && it.isActionable }
            val parts = buildList {
                if (ewmac != null) add("EWMAC-C ${ewmac.direction.label}")
                if (v3Act.isNotEmpty() && ewmac == null) add("V3 ${v3Act.size}/3 aktif")
                if (v2Buy > 0 && v2Sell == 0) add("V2 $v2Buy/7 BUY")
                if (v2Sell > 0 && v2Buy == 0) add("V2 $v2Sell/7 SELL")
                if (v2Buy > 0 && v2Sell > 0) add("V2 campur ($v2Buy B/$v2Sell S)")
            }
            if (parts.isEmpty()) "Netral · H1 ${evalH1Research.size} bar siap"
            else parts.joinToString(" · ") + " (H1 shadow)"
        }
        var auditDetail: String? = null
        var notifyTitle: String? = null
        var notifyBody: String? = null
        if (ready) {
            val latestH1Ts = evalH1Research.last().timestampMs
            val actionableV3 = v3.filter { it.isActionable }
            val ewmacSig = actionableV3.firstOrNull { it.engineName == AcademicQuantEngines.NAME_EWMAC }
            val v3Buy = actionableV3.count { it.direction == ApexDirection.BUY }
            val v3Sell = actionableV3.count { it.direction == ApexDirection.SELL }
            val v3ConsDir = when {
                v3Buy >= 2 && v3Sell == 0 -> ApexDirection.BUY
                v3Sell >= 2 && v3Buy == 0 -> ApexDirection.SELL
                else -> null
            }
            val v2Buy = v2.count { it.isActionable && it.direction == ApexDirection.BUY }
            val v2Sell = v2.count { it.isActionable && it.direction == ApexDirection.SELL }
            val shouldLog = ewmacSig != null || actionableV3.size >= 2 || v2Buy >= 3 || v2Sell >= 3
            val rKey = "$latestH1Ts|${ewmacSig?.direction?.name ?: "N"}|${v2Buy}B${v2Sell}S"
            if (shouldLog && rKey != lastLoggedResearchKey) {
                lastLoggedResearchKey = rKey
                auditDetail = "Paper/shadow H1 (bukan auto-entry): " + (
                    actionableV3.map { "${it.engineName} ${it.direction.label}" } +
                        v2.filter { it.isActionable }.map { "${it.engineName} ${it.direction.label}" }
                    ).joinToString(", ")
            }
            val notifyKey = "$latestH1Ts|${ewmacSig?.direction?.name ?: "N"}|${v3ConsDir?.name ?: "N"}"
            if ((ewmacSig != null || v3ConsDir != null) && notifyKey != lastNotifiedResearchKey) {
                lastNotifiedResearchKey = notifyKey
                val lead = ewmacSig ?: actionableV3.firstOrNull { it.direction == v3ConsDir }
                if (lead != null) {
                    val tag = when {
                        ewmacSig != null && v3ConsDir != null -> "EWMAC-C + Konsensus V3 (${max(v3Buy, v3Sell)}/3)"
                        ewmacSig != null -> "EWMAC-C V1 (Riset V3)"
                        else -> "Konsensus V3 (${max(v3Buy, v3Sell)}/3)"
                    }
                    notifyTitle = "[SHADOW H1] $tag ${lead.direction.label}"
                    notifyBody = String.format(
                        Locale.US,
                        "Paper shadow (V1 tidak terganggu): Entry ~%.2f · SL %.2f · TP1 %.2f · Net %.2fR.",
                        lead.entryPrice, lead.stopLoss, lead.tp1Price, lead.netRr
                    )
                }
            }
        }
        return ResearchShadowResult(v2, v3, label, auditDetail, notifyTitle, notifyBody)
    }

    private fun computeAdaptivePollMs(session: MarketSession, basePollMs: Long, nowMs: Long): Long {
        if (session == MarketSession.WEEKEND_STANDBY) return 30_000L
        val fastTape = fastTapeStream.snapshot(nowMs)
        return when {
            fastTape.isBurstActive && session.isTradable -> max(2_000L, basePollMs - 1_000L)
            session == MarketSession.INTER_SESSION && _snapshot.value.stress.tier == StressTier.NORMAL ->
                (basePollMs + 2_000L).coerceAtMost(10_000L)
            else -> basePollMs
        }
    }

    private fun computeMetaQuality(
        direction: SignalDirection?,
        votesAligned: Int,
        activeRegime: MarketRegime,
        stressTier: StressTier,
        fastTape: FastTapeSnapshot
    ): Pair<Int, String> = AdaptiveWeightTracker.metaSetupQuality(
        direction = direction,
        votesAligned = votesAligned,
        activeRegime = activeRegime,
        stressTier = stressTier,
        fastTape = fastTape
    )
}