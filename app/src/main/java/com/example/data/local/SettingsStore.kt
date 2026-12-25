package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.core.EngineConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "zuhri_engine_prefs_v3")

class SettingsStore(private val context: Context) {

    @Volatile
    private var lastCheckedDayKey: String? = null

    private object Keys {
        val EQUITY = doublePreferencesKey("equity_usd")
        val BASE_RISK = doublePreferencesKey("base_risk_pct")
        val CONTRACT_SIZE = doublePreferencesKey("contract_size_oz")
        val COMMISSION = doublePreferencesKey("commission_rt_per_lot")
        val SLIPPAGE = doublePreferencesKey("slippage_buffer_usd")
        val LOT_STEP = doublePreferencesKey("lot_step")
        val MIN_LOT = doublePreferencesKey("min_lot")
        val OPEN_CORR_RISK = doublePreferencesKey("open_corr_risk_pct")
        val OOS_WR = doublePreferencesKey("oos_benchmark_wr_pct")
        val POLL_SEC = intPreferencesKey("polling_interval_sec")
        val SERVICE_ENABLED = booleanPreferencesKey("service_enabled")
        val NOTIFY_SIGNAL = booleanPreferencesKey("notify_on_signal")
        val NOTIFY_CONFLUENCE = booleanPreferencesKey("notify_on_confluence")
        val VOICE_ALERT_CONFLUENCE = booleanPreferencesKey("voice_alert_on_confluence")
        val BROKER_PRESET = stringPreferencesKey("broker_preset")
        val DAILY_START_EQ = doublePreferencesKey("daily_start_eq")
        val WEEKLY_START_EQ = doublePreferencesKey("weekly_start_eq")
        val MONTHLY_START_EQ = doublePreferencesKey("monthly_start_eq")
        val DAILY_REALIZED = doublePreferencesKey("daily_realized_pnl")
        val WEEKLY_REALIZED = doublePreferencesKey("weekly_realized_pnl")
        val MONTHLY_REALIZED = doublePreferencesKey("monthly_realized_pnl")
        val FLOATING_PNL = doublePreferencesKey("floating_pnl")
        val COOLDOWN_UNTIL = longPreferencesKey("cooldown_until_ms")
        val CONSEC_LOSSES = intPreferencesKey("consec_losses")
        val LAST_DAY_KEY = stringPreferencesKey("last_day_key")
        val LAST_WEEK_KEY = stringPreferencesKey("last_week_key")
        val LAST_MONTH_KEY = stringPreferencesKey("last_month_key")
        val SHADOW_WINS = intPreferencesKey("shadow_wins")
        val SHADOW_LOSSES = intPreferencesKey("shadow_losses")
        val SHADOW_NET_R = doublePreferencesKey("shadow_net_r")
        val BROKER_SPREAD_OFFSET = doublePreferencesKey("broker_spread_offset_usd")
        val BROKER_PRICE_OFFSET = doublePreferencesKey("broker_price_offset_usd")
        val ADAPTIVE_WEIGHTS_JSON = stringPreferencesKey("adaptive_weights_json")
        val MIN_CONFLUENCE_ALERTS = intPreferencesKey("min_confluence_alerts")
        val BE_PROTECTED_KEYS = stringPreferencesKey("be_protected_signal_keys")
        val QUIET_HOURS_ENABLED = booleanPreferencesKey("quiet_hours_enabled")
        val QUIET_START_WIB = intPreferencesKey("quiet_start_hour_wib")
        val QUIET_END_WIB = intPreferencesKey("quiet_end_hour_wib")
        val RUNTIME_STATE_JSON = stringPreferencesKey("engine_runtime_state_json")
        val HYPOTHESIS_REGISTRY_JSON = stringPreferencesKey("xau_hypothesis_registry_json")
        val MIN_STOP_FLOOR_PCT = doublePreferencesKey("min_stop_floor_pct")
        val ONLY_PRIME_SESSIONS_ALERT = booleanPreferencesKey("only_prime_sessions_alert")
        val BLOCK_NY_OPEN_WHIPSAW = booleanPreferencesKey("block_ny_open_whipsaw")
        val DAILY_SWAP_USD_PER_OZ = doublePreferencesKey("daily_swap_usd_per_oz")
        val IS_SWAP_FREE = booleanPreferencesKey("is_swap_free")
        val ADAPTIVE_REGIME_STATS_JSON = stringPreferencesKey("adaptive_regime_stats_json")
    }

    private fun finiteDouble(raw: Double?, fallback: Double, min: Double, max: Double): Double {
        return if (raw != null && raw.isFinite()) raw.coerceIn(min, max) else fallback
    }

    private fun readConfig(p: Preferences): EngineConfig {
        val equity = finiteDouble(p[Keys.EQUITY], 1000.0, 10.0, 100_000_000.0)
        return EngineConfig(
            equityUsd = equity,
            baseRiskPct = finiteDouble(p[Keys.BASE_RISK], 1.0, 0.1, 5.0),
            contractSizeOz = finiteDouble(p[Keys.CONTRACT_SIZE], 100.0, 1.0, 10_000.0),
            commissionRtPerLot = finiteDouble(p[Keys.COMMISSION], 7.0, 0.0, 500.0),
            slippageBufferUsd = finiteDouble(p[Keys.SLIPPAGE], 0.20, 0.0, 20.0),
            lotStep = finiteDouble(p[Keys.LOT_STEP], 0.01, 0.001, 10.0),
            minLot = finiteDouble(p[Keys.MIN_LOT], 0.01, 0.001, 10.0),
            openCorrelatedRiskPct = finiteDouble(p[Keys.OPEN_CORR_RISK], 0.0, 0.0, 10.0),
            oosBenchmarkWrPct = finiteDouble(p[Keys.OOS_WR], 52.0, 5.0, 95.0),
            pollingIntervalSec = (p[Keys.POLL_SEC] ?: 3).coerceIn(2, 30),
            serviceEnabled = p[Keys.SERVICE_ENABLED] ?: true,
            notifyOnSignal = p[Keys.NOTIFY_SIGNAL] ?: true,
            notifyOnConfluence = p[Keys.NOTIFY_CONFLUENCE] ?: true,
            voiceAlertOnConfluence = p[Keys.VOICE_ALERT_CONFLUENCE] ?: true,
            brokerPreset = (p[Keys.BROKER_PRESET] ?: "ECN_RAW").takeIf { it == "ECN_RAW" || it == "STANDARD" } ?: "ECN_RAW",
            dailyStartEquityUsd = finiteDouble(p[Keys.DAILY_START_EQ], equity, 10.0, 100_000_000.0),
            weeklyStartEquityUsd = finiteDouble(p[Keys.WEEKLY_START_EQ], equity, 10.0, 100_000_000.0),
            monthlyStartEquityUsd = finiteDouble(p[Keys.MONTHLY_START_EQ], equity, 10.0, 100_000_000.0),
            dailyRealizedPnlUsd = finiteDouble(p[Keys.DAILY_REALIZED], 0.0, -100_000_000.0, 100_000_000.0),
            weeklyRealizedPnlUsd = finiteDouble(p[Keys.WEEKLY_REALIZED], 0.0, -100_000_000.0, 100_000_000.0),
            monthlyRealizedPnlUsd = finiteDouble(p[Keys.MONTHLY_REALIZED], 0.0, -100_000_000.0, 100_000_000.0),
            currentFloatingPnlUsd = finiteDouble(p[Keys.FLOATING_PNL], 0.0, -100_000_000.0, 100_000_000.0),
            cooldownUntilMs = (p[Keys.COOLDOWN_UNTIL] ?: 0L).coerceAtLeast(0L),
            consecutiveLosses = (p[Keys.CONSEC_LOSSES] ?: 0).coerceIn(0, 100),
            brokerSpreadOffsetUsd = finiteDouble(p[Keys.BROKER_SPREAD_OFFSET], 0.0, 0.0, 2.0),
            brokerPriceOffsetUsd = finiteDouble(p[Keys.BROKER_PRICE_OFFSET], 0.0, -5.0, 5.0),
            minConfluenceAlerts = (p[Keys.MIN_CONFLUENCE_ALERTS] ?: 3).coerceIn(2, 10),
            quietHoursEnabled = p[Keys.QUIET_HOURS_ENABLED] ?: true,
            quietStartHourWib = (p[Keys.QUIET_START_WIB] ?: 23).coerceIn(0, 23),
            quietEndHourWib = (p[Keys.QUIET_END_WIB] ?: 7).coerceIn(0, 23),
            minStopFloorPct = finiteDouble(p[Keys.MIN_STOP_FLOOR_PCT], 0.27, 0.0, 2.0),
            onlyPrimeSessionsAlert = p[Keys.ONLY_PRIME_SESSIONS_ALERT] ?: false,
            blockNyOpenWhipsaw = p[Keys.BLOCK_NY_OPEN_WHIPSAW] ?: true,
            dailySwapUsdPerOz = finiteDouble(p[Keys.DAILY_SWAP_USD_PER_OZ], 0.08, 0.0, 5.0),
            isSwapFree = p[Keys.IS_SWAP_FREE] ?: false
        )
    }

    val configFlow: Flow<EngineConfig> = context.dataStore.data.map { p -> readConfig(p) }

    suspend fun updateConfig(transform: (EngineConfig) -> EngineConfig) {
        context.dataStore.edit { p ->
            val current = readConfig(p)
            val next = transform(current)
            val safeEq = finiteDouble(next.equityUsd, current.equityUsd, 10.0, 100_000_000.0)
            p[Keys.EQUITY] = safeEq
            p[Keys.BASE_RISK] = finiteDouble(next.baseRiskPct, current.baseRiskPct, 0.1, 5.0)
            p[Keys.CONTRACT_SIZE] = finiteDouble(next.contractSizeOz, current.contractSizeOz, 1.0, 10_000.0)
            p[Keys.COMMISSION] = finiteDouble(next.commissionRtPerLot, current.commissionRtPerLot, 0.0, 500.0)
            p[Keys.SLIPPAGE] = finiteDouble(next.slippageBufferUsd, current.slippageBufferUsd, 0.0, 20.0)
            p[Keys.LOT_STEP] = finiteDouble(next.lotStep, current.lotStep, 0.001, 10.0)
            p[Keys.MIN_LOT] = finiteDouble(next.minLot, current.minLot, 0.001, 10.0)
            p[Keys.OPEN_CORR_RISK] = finiteDouble(next.openCorrelatedRiskPct, current.openCorrelatedRiskPct, 0.0, 10.0)
            p[Keys.OOS_WR] = finiteDouble(next.oosBenchmarkWrPct, current.oosBenchmarkWrPct, 5.0, 95.0)
            p[Keys.POLL_SEC] = next.pollingIntervalSec.coerceIn(2, 30)
            p[Keys.SERVICE_ENABLED] = next.serviceEnabled
            p[Keys.NOTIFY_SIGNAL] = next.notifyOnSignal
            p[Keys.NOTIFY_CONFLUENCE] = next.notifyOnConfluence
            p[Keys.VOICE_ALERT_CONFLUENCE] = next.voiceAlertOnConfluence
            p[Keys.BROKER_PRESET] = next.brokerPreset.takeIf { it == "ECN_RAW" || it == "STANDARD" } ?: "ECN_RAW"
            p[Keys.DAILY_START_EQ] = finiteDouble(next.dailyStartEquityUsd, safeEq, 10.0, 100_000_000.0)
            p[Keys.WEEKLY_START_EQ] = finiteDouble(next.weeklyStartEquityUsd, safeEq, 10.0, 100_000_000.0)
            p[Keys.MONTHLY_START_EQ] = finiteDouble(next.monthlyStartEquityUsd, safeEq, 10.0, 100_000_000.0)
            p[Keys.DAILY_REALIZED] = finiteDouble(next.dailyRealizedPnlUsd, 0.0, -100_000_000.0, 100_000_000.0)
            p[Keys.WEEKLY_REALIZED] = finiteDouble(next.weeklyRealizedPnlUsd, 0.0, -100_000_000.0, 100_000_000.0)
            p[Keys.MONTHLY_REALIZED] = finiteDouble(next.monthlyRealizedPnlUsd, 0.0, -100_000_000.0, 100_000_000.0)
            p[Keys.FLOATING_PNL] = finiteDouble(next.currentFloatingPnlUsd, 0.0, -100_000_000.0, 100_000_000.0)
            p[Keys.COOLDOWN_UNTIL] = next.cooldownUntilMs.coerceAtLeast(0L)
            p[Keys.CONSEC_LOSSES] = next.consecutiveLosses.coerceIn(0, 100)
            p[Keys.BROKER_SPREAD_OFFSET] = finiteDouble(next.brokerSpreadOffsetUsd, 0.0, 0.0, 2.0)
            p[Keys.BROKER_PRICE_OFFSET] = finiteDouble(next.brokerPriceOffsetUsd, 0.0, -5.0, 5.0)
            p[Keys.MIN_CONFLUENCE_ALERTS] = next.minConfluenceAlerts.coerceIn(2, 10)
            p[Keys.QUIET_HOURS_ENABLED] = next.quietHoursEnabled
            p[Keys.QUIET_START_WIB] = next.quietStartHourWib.coerceIn(0, 23)
            p[Keys.QUIET_END_WIB] = next.quietEndHourWib.coerceIn(0, 23)
            p[Keys.MIN_STOP_FLOOR_PCT] = finiteDouble(next.minStopFloorPct, 0.27, 0.0, 2.0)
            p[Keys.ONLY_PRIME_SESSIONS_ALERT] = next.onlyPrimeSessionsAlert
            p[Keys.BLOCK_NY_OPEN_WHIPSAW] = next.blockNyOpenWhipsaw
            p[Keys.DAILY_SWAP_USD_PER_OZ] = finiteDouble(next.dailySwapUsdPerOz, 0.08, 0.0, 5.0)
            p[Keys.IS_SWAP_FREE] = next.isSwapFree
        }
    }

    suspend fun checkAndRollDailyKey(newDayKey: String) {
        if (lastCheckedDayKey == newDayKey) return
        context.dataStore.edit { p ->
            val eq = finiteDouble(p[Keys.EQUITY], 1000.0, 10.0, 100_000_000.0)
            if (p[Keys.LAST_DAY_KEY] != newDayKey) {
                p[Keys.LAST_DAY_KEY] = newDayKey
                p[Keys.DAILY_START_EQ] = eq
                p[Keys.DAILY_REALIZED] = 0.0
            }

            val monthKey = newDayKey.take(7)
            if (monthKey.length == 7 && p[Keys.LAST_MONTH_KEY] != monthKey) {
                p[Keys.LAST_MONTH_KEY] = monthKey
                p[Keys.MONTHLY_START_EQ] = eq
                p[Keys.MONTHLY_REALIZED] = 0.0
            }

            val weekKey = computeIsoWeekKey(newDayKey)
            if (weekKey != null && p[Keys.LAST_WEEK_KEY] != weekKey) {
                p[Keys.LAST_WEEK_KEY] = weekKey
                p[Keys.WEEKLY_START_EQ] = eq
                p[Keys.WEEKLY_REALIZED] = 0.0
            }
        }
        lastCheckedDayKey = newDayKey
    }

    companion object {
        /** Computes ISO-8601 week key using week-year (avoids Dec 29-31 / Jan 1-3 year mismatch). */
        internal fun computeIsoWeekKey(dayKey: String): String? {
            return runCatching {
                val tz = TimeZone.getTimeZone("America/New_York")
                val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                    timeZone = tz
                    isLenient = false
                }
                val date = fmt.parse(dayKey) ?: return@runCatching null
                val cal = Calendar.getInstance(tz).apply {
                    firstDayOfWeek = Calendar.MONDAY
                    minimalDaysInFirstWeek = 4
                    time = date
                }
                val week = cal.get(Calendar.WEEK_OF_YEAR)
                val weekYear = if (cal.isWeekDateSupported) {
                    cal.weekYear
                } else {
                    val calYear = cal.get(Calendar.YEAR)
                    val month = cal.get(Calendar.MONTH)
                    when {
                        month == Calendar.JANUARY && week >= 52 -> calYear - 1
                        month == Calendar.DECEMBER && week == 1 -> calYear + 1
                        else -> calYear
                    }
                }
                String.format(Locale.US, "%04d-W%02d", weekYear, week)
            }.getOrNull()
        }
    }

    suspend fun loadShadowStats(): Triple<Int, Int, Double> {
        val p = context.dataStore.data.first()
        return Triple(
            (p[Keys.SHADOW_WINS] ?: 0).coerceAtLeast(0),
            (p[Keys.SHADOW_LOSSES] ?: 0).coerceAtLeast(0),
            finiteDouble(p[Keys.SHADOW_NET_R], 0.0, -10_000.0, 10_000.0)
        )
    }

    suspend fun saveShadowStats(wins: Int, losses: Int, netR: Double) {
        context.dataStore.edit { p ->
            p[Keys.SHADOW_WINS] = wins.coerceAtLeast(0)
            p[Keys.SHADOW_LOSSES] = losses.coerceAtLeast(0)
            p[Keys.SHADOW_NET_R] = finiteDouble(netR, 0.0, -10_000.0, 10_000.0)
        }
    }

    suspend fun loadAdaptiveWeightsJson(): String? {
        return context.dataStore.data.first()[Keys.ADAPTIVE_WEIGHTS_JSON]
    }

    suspend fun saveAdaptiveWeightsJson(json: String) {
        context.dataStore.edit { p ->
            p[Keys.ADAPTIVE_WEIGHTS_JSON] = json
        }
    }

    suspend fun loadAdaptiveRegimeStatsJson(): String? {
        return context.dataStore.data.first()[Keys.ADAPTIVE_REGIME_STATS_JSON]
    }

    suspend fun saveAdaptiveRegimeStatsJson(json: String) {
        context.dataStore.edit { p ->
            p[Keys.ADAPTIVE_REGIME_STATS_JSON] = json
        }
    }

    suspend fun loadBeProtectedKeys(): Set<String> {
        val raw = context.dataStore.data.first()[Keys.BE_PROTECTED_KEYS].orEmpty()
        if (raw.isBlank()) return emptySet()
        return raw.split('|').filter { it.isNotBlank() }.toSet()
    }

    suspend fun saveBeProtectedKeys(keys: Set<String>) {
        context.dataStore.edit { p ->
            p[Keys.BE_PROTECTED_KEYS] = keys.toList().takeLast(50).joinToString("|")
        }
    }

    suspend fun loadRuntimeStateJson(): String? {
        return context.dataStore.data.first()[Keys.RUNTIME_STATE_JSON]
    }

    suspend fun saveRuntimeStateJson(json: String) {
        context.dataStore.edit { p ->
            p[Keys.RUNTIME_STATE_JSON] = json
        }
    }

    suspend fun loadHypothesisRegistryJson(): String? {
        return context.dataStore.data.first()[Keys.HYPOTHESIS_REGISTRY_JSON]
    }

    suspend fun saveHypothesisRegistryJson(json: String) {
        context.dataStore.edit { p ->
            p[Keys.HYPOTHESIS_REGISTRY_JSON] = json
        }
    }
}