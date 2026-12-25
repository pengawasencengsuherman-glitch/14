package com.example.data

import com.example.core.Candle
import com.example.core.ChartTimeframe
import com.example.core.EconomicEvent
import com.example.core.FeedSource
import com.example.core.FeedSourceHealth
import com.example.core.LiveQuote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * 100% Free, Zero-API-Key Redundant Live Data Client for XAUUSD (24/5 resilient).
 * Uses OkHttp connection pooling, tight timeouts, exponential backoff per failing source,
 * and automatic failover so no single endpoint can ever lag or freeze the app.
 */
class FreeMarketClient {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(6, 5, TimeUnit.MINUTES))
        .retryOnConnectionFailure(true)
        .build()

    private val healthMap = ConcurrentHashMap<String, FeedSourceHealth>()
    private val backoffUntilMap = ConcurrentHashMap<String, Long>()
    private val failureCountMap = ConcurrentHashMap<String, Int>()
    private val clockDriftSamples = ArrayDeque<Long>()

    @Volatile
    var lastClockDriftMs: Long = 0L
        private set

    private val httpDateFmt = ThreadLocal.withInitial {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }
    }
    private val nyDayFmt = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("America/New_York")
        }
    }
    private val isoFormats = listOf(
        ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US) },
        ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US) },
        ThreadLocal.withInitial {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
        },
        ThreadLocal.withInitial {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
        }
    )

    init {
        registerDefault("SQ_BBO", "Swissquote MT5 BBO", "Spot Bid/Ask Primer")
        registerDefault("GOLD_API", "Gold-API Spot", "Failover Spot #1")
        registerDefault("PAXG_BBO", "Binance PAXG BBO", "Failover Proxy #2")
        registerDefault("PAXG_KLINES", "Binance PAXG Klines", "Failover OHLCV #2")
        registerDefault("YAHOO_GCF", "Yahoo COMEX GC=F", "OHLCV & Vol Proxy")
        registerDefault("YAHOO_MACRO", "Yahoo DXY/XAG/US10Y", "Filter Makro & SMT")
        registerDefault("FF_CAL", "FairEconomy Calendar", "Kalender Berita USD")
    }

    private fun registerDefault(key: String, name: String, role: String) {
        healthMap[key] = FeedSourceHealth(
            name = name,
            role = role,
            lastSuccessMs = 0L,
            latencyMs = 0L,
            isHealthy = false,
            isActive = false
        )
    }

    fun getHealthSnapshot(): List<FeedSourceHealth> = listOfNotNull(
        healthMap["SQ_BBO"],
        healthMap["GOLD_API"],
        healthMap["PAXG_BBO"],
        healthMap["PAXG_KLINES"],
        healthMap["YAHOO_GCF"],
        healthMap["YAHOO_MACRO"],
        healthMap["FF_CAL"]
    )

    private fun shouldTry(key: String, nowMs: Long): Boolean {
        val until = backoffUntilMap[key] ?: 0L
        return nowMs >= until
    }

    /** Clears all endpoint backoff timers immediately when device connectivity returns. */
    fun resetBackoff() {
        backoffUntilMap.clear()
        failureCountMap.clear()
    }

    private fun markSuccess(key: String, latencyMs: Long, isActive: Boolean) {
        failureCountMap[key] = 0
        backoffUntilMap[key] = 0L
        val old = healthMap[key] ?: return
        healthMap[key] = old.copy(
            lastSuccessMs = System.currentTimeMillis(),
            latencyMs = latencyMs,
            isHealthy = true,
            isActive = isActive,
            lastError = null
        )
    }

    private fun markFailure(key: String, error: String) {
        val fails = (failureCountMap[key] ?: 0) + 1
        failureCountMap[key] = fails
        val backoffSec = (2L shl minOf(fails, 5)).coerceAtMost(60L)
        backoffUntilMap[key] = System.currentTimeMillis() + backoffSec * 1000L
        val old = healthMap[key] ?: return
        healthMap[key] = old.copy(
            isHealthy = false,
            isActive = false,
            lastError = error.take(90)
        )
    }

    private fun readBodyBounded(body: okhttp3.ResponseBody, maxBytes: Int = MAX_HTTP_RESPONSE_BYTES): String {
        val declaredLen = body.contentLength()
        if (declaredLen > maxBytes.toLong()) {
            throw IllegalStateException("Respons HTTP melebihi batas ${maxBytes / (1024 * 1024)} MB")
        }
        body.byteStream().use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) {
                    throw IllegalStateException("Respons HTTP melebihi batas ${maxBytes / (1024 * 1024)} MB")
                }
                out.write(buf, 0, n)
            }
            if (total == 0) throw IllegalStateException("Empty body")
            return out.toString(Charsets.UTF_8.name())
        }
    }

    private fun executeGet(url: String, measureClockDrift: Boolean = false): Triple<String, Long, Long?> {
        require(url.startsWith("https://")) { "Hanya URL HTTPS yang diizinkan" }
        val start = System.currentTimeMillis()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "GoldNoteXau/4.2 (Android; OkHttp)")
            .header("Accept", "application/json")
            .build()
        client.newCall(request).execute().use { response ->
            val end = System.currentTimeMillis()
            val latency = end - start
            val serverDateHeader = response.header("Date")
            val serverEpoch = serverDateHeader?.let { parseHttpDate(it) }
            val cacheAgeSec = response.header("Age")?.toLongOrNull() ?: 0L
            // Only calibrate clock drift against uncached, fast live quote responses
            if (measureClockDrift && serverEpoch != null && cacheAgeSec == 0L && latency < 1500L) {
                val estimatedServerMidSec = serverEpoch + 500L + (latency / 2L)
                val rawDrift = (end - estimatedServerMidSec).coerceIn(-5000L, 5000L)
                synchronized(clockDriftSamples) {
                    clockDriftSamples.addLast(rawDrift)
                    while (clockDriftSamples.size > 5) clockDriftSamples.removeFirst()
                    val sorted = clockDriftSamples.sorted()
                    lastClockDriftMs = sorted[sorted.size / 2]
                }
            }
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}")
            }
            val responseBody = response.body ?: throw IllegalStateException("Empty body")
            val body = readBodyBounded(responseBody)
            return Triple(body, latency, serverEpoch)
        }
    }

    companion object {
        const val MAX_HTTP_RESPONSE_BYTES = 4 * 1024 * 1024 // 4 MB
    }

    private fun parseHttpDate(raw: String): Long? {
        return try {
            httpDateFmt.get()?.parse(raw)?.time
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Fetches real-time XAUUSD quote with instant 3-tier zero-cost failover:
     * 1. Swissquote MT5 BBO (real live bid/ask/spread)
     * 2. Gold-API Spot
     * 3. Binance PAXGUSDT BookTicker (1:1 gold token BBO proxy)
     */
    suspend fun fetchLiveQuote(preferredFallbackSpread: Double = 0.25): LiveQuote? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()

        // Tier 1: Swissquote public MT5 BBO
        if (shouldTry("SQ_BBO", now)) {
            try {
                val (body, latency, _) = executeGet(
                    "https://forex-data-feed.swissquote.com/public-quotes/bboquotes/instrument/XAU/USD",
                    measureClockDrift = true
                )
                val parsed = parseSwissquoteBbo(body, latency)
                if (parsed != null) {
                    markSuccess("SQ_BBO", latency, isActive = true)
                    deactivateOthers("SQ_BBO", listOf("GOLD_API", "PAXG_BBO"))
                    return@withContext parsed
                }
                markFailure("SQ_BBO", "JSON BBO kosong")
            } catch (e: Exception) {
                markFailure("SQ_BBO", e.message ?: "Error koneksi")
            }
        }

        // Tier 2: Gold-API Spot
        if (shouldTry("GOLD_API", now)) {
            try {
                val (body, latency, _) = executeGet(
                    "https://api.gold-api.com/price/XAU",
                    measureClockDrift = true
                )
                val parsed = parseGoldApi(body, latency, preferredFallbackSpread)
                if (parsed != null) {
                    markSuccess("GOLD_API", latency, isActive = true)
                    deactivateOthers("GOLD_API", listOf("SQ_BBO", "PAXG_BBO"))
                    return@withContext parsed
                }
                markFailure("GOLD_API", "Harga tidak valid")
            } catch (e: Exception) {
                markFailure("GOLD_API", e.message ?: "Error koneksi")
            }
        }

        // Tier 3: Binance PAXGUSDT BBO proxy
        if (shouldTry("PAXG_BBO", now)) {
            try {
                val (body, latency, _) = executeGet(
                    "https://api.binance.com/api/v3/ticker/bookTicker?symbol=PAXGUSDT",
                    measureClockDrift = true
                )
                val parsed = parseBinanceBookTicker(body, latency)
                if (parsed != null) {
                    markSuccess("PAXG_BBO", latency, isActive = true)
                    deactivateOthers("PAXG_BBO", listOf("SQ_BBO", "GOLD_API"))
                    return@withContext parsed
                }
                markFailure("PAXG_BBO", "PAXG ticker kosong")
            } catch (e: Exception) {
                markFailure("PAXG_BBO", e.message ?: "Error koneksi")
            }
        }

        null
    }

    private fun deactivateOthers(activeKey: String, keys: List<String>) {
        keys.forEach { k ->
            if (k != activeKey) {
                healthMap[k]?.let { healthMap[k] = it.copy(isActive = false) }
            }
        }
    }

    internal fun parseSwissquoteBbo(body: String, latencyMs: Long): LiveQuote? {
        val arr = JSONArray(body)
        if (arr.length() == 0) return null
        val obj = arr.getJSONObject(0)
        val nowMs = System.currentTimeMillis()
        val rawTs = obj.optLong("ts", nowMs)
        val ts = when {
            rawTs <= 0L -> nowMs
            rawTs < 1_000_000_000_000L -> rawTs * 1000L
            else -> rawTs
        }
        val profiles = obj.optJSONArray("spreadProfilePrices") ?: return null
        if (profiles.length() == 0) return null

        var bestProfile: JSONObject = profiles.getJSONObject(0)
        for (i in 0 until profiles.length()) {
            val p = profiles.getJSONObject(i)
            if (p.optString("spreadProfile").equals("prime", ignoreCase = true)) {
                bestProfile = p
                break
            }
        }
        val bid = bestProfile.optDouble("bid", Double.NaN)
        val ask = bestProfile.optDouble("ask", Double.NaN)
        if (!bid.isFinite() || !ask.isFinite() || bid <= 100.0 || ask < bid) return null

        return LiveQuote(
            bid = bid,
            ask = ask,
            mid = (bid + ask) / 2.0,
            spreadPrice = (ask - bid).coerceAtLeast(0.0),
            quoteTimestampMs = ts,
            receivedAtMs = System.currentTimeMillis(),
            source = FeedSource.SWISSQUOTE_BBO,
            spreadProfile = bestProfile.optString("spreadProfile", "prime"),
            latencyMs = latencyMs,
            isEstimatedSpread = false
        )
    }

    internal fun parseGoldApi(body: String, latencyMs: Long, fallbackSpread: Double): LiveQuote? {
        val obj = JSONObject(body)
        val price = obj.optDouble("price", Double.NaN)
        if (!price.isFinite() || price <= 100.0) return null
        val halfSpread = (fallbackSpread.coerceIn(0.10, 1.50)) / 2.0
        val updatedAtRaw = obj.optString("updatedAt", "")
        val ts = parseIsoTimestamp(updatedAtRaw) ?: System.currentTimeMillis()
        return LiveQuote(
            bid = price - halfSpread,
            ask = price + halfSpread,
            mid = price,
            spreadPrice = halfSpread * 2.0,
            quoteTimestampMs = ts,
            receivedAtMs = System.currentTimeMillis(),
            source = FeedSource.GOLD_API,
            spreadProfile = "est.",
            latencyMs = latencyMs,
            isEstimatedSpread = true
        )
    }

    private fun parseBinanceBookTicker(body: String, latencyMs: Long): LiveQuote? {
        val obj = JSONObject(body)
        val bid = obj.optString("bidPrice").toDoubleOrNull() ?: return null
        val ask = obj.optString("askPrice").toDoubleOrNull() ?: return null
        if (!bid.isFinite() || !ask.isFinite() || bid <= 100.0 || ask < bid) return null
        return LiveQuote(
            bid = bid,
            ask = ask,
            mid = (bid + ask) / 2.0,
            spreadPrice = (ask - bid).coerceAtLeast(0.0),
            quoteTimestampMs = System.currentTimeMillis(),
            receivedAtMs = System.currentTimeMillis(),
            source = FeedSource.BINANCE_PAXG,
            spreadProfile = "PAXG",
            latencyMs = latencyMs,
            isEstimatedSpread = false
        )
    }

    /**
     * Fetches OHLCV candles from Yahoo Finance COMEX GC=F (primary institutional volume proxy),
     * failing over to query2 or Binance PAXGUSDT klines.
     */
    suspend fun fetchGoldCandles(timeframe: ChartTimeframe): Pair<List<Candle>, FeedSource>? =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            if (shouldTry("YAHOO_GCF", now)) {
                val hosts = listOf("query1.finance.yahoo.com", "query2.finance.yahoo.com")
                for (host in hosts) {
                    try {
                        val url = "https://$host/v8/finance/chart/GC%3DF?interval=${timeframe.yahooInterval}&range=${timeframe.yahooRange}"
                        val (body, latency, _) = executeGet(url)
                        val candles = parseYahooCandles(body)
                        if (candles.size >= 10) {
                            markSuccess("YAHOO_GCF", latency, isActive = true)
                            return@withContext candles to FeedSource.YAHOO_GCF
                        }
                    } catch (e: Exception) {
                        if (host == hosts.last()) {
                            markFailure("YAHOO_GCF", e.message ?: "Yahoo error")
                        }
                    }
                }
            }

            // Failover: Binance PAXGUSDT klines
            if (shouldTry("PAXG_KLINES", System.currentTimeMillis())) {
                try {
                    val url = "https://api.binance.com/api/v3/klines?symbol=PAXGUSDT&interval=${timeframe.binanceInterval}&limit=360"
                    val (body, latency, _) = executeGet(url)
                    val candles = parseBinanceKlines(body)
                    if (candles.size >= 10) {
                        markSuccess("PAXG_KLINES", latency, isActive = true)
                        return@withContext candles to FeedSource.BINANCE_PAXG
                    }
                    markFailure("PAXG_KLINES", "PAXG klines < 10 bar")
                } catch (e: Exception) {
                    markFailure("PAXG_KLINES", e.message ?: "PAXG klines error")
                }
            }
            null
        }

    /** Fetches 60 days of 15m GC=F candles to bootstrap Active Memory S_raw history & backtests cleanly. */
    suspend fun fetchWarmupHistory(): List<Candle> = withContext(Dispatchers.IO) {
        val warmupKey = "YAHOO_GCF_WARMUP_M15"
        if (!shouldTry(warmupKey, System.currentTimeMillis())) return@withContext emptyList()
        val hosts = listOf("query1.finance.yahoo.com", "query2.finance.yahoo.com")
        for (host in hosts) {
            try {
                val url = "https://$host/v8/finance/chart/GC%3DF?interval=15m&range=60d"
                val (body, latency, _) = executeGet(url)
                val candles = parseYahooCandles(body)
                if (candles.isNotEmpty()) {
                    failureCountMap[warmupKey] = 0
                    backoffUntilMap[warmupKey] = 0L
                    markSuccess("YAHOO_GCF", latency, isActive = true)
                    return@withContext candles
                }
            } catch (e: Exception) {
                if (host == hosts.last()) {
                    markFailure(warmupKey, e.message ?: "Yahoo M15 warmup error")
                }
            }
        }
        emptyList()
    }

    /** Fetches 1 year of 1h GC=F candles (with Binance PAXGUSDT 1h failover) so V2/V3 live & backtests always exceed 220-bar warmup. */
    suspend fun fetchWarmupH1History(): List<Candle> = withContext(Dispatchers.IO) {
        val warmupKey = "YAHOO_GCF_WARMUP_H1"
        if (shouldTry(warmupKey, System.currentTimeMillis())) {
            val hosts = listOf("query1.finance.yahoo.com", "query2.finance.yahoo.com")
            for (host in hosts) {
                try {
                    val url = "https://$host/v8/finance/chart/GC%3DF?interval=1h&range=1y"
                    val (body, latency, _) = executeGet(url)
                    val candles = parseYahooCandles(body)
                    if (candles.isNotEmpty()) {
                        failureCountMap[warmupKey] = 0
                        backoffUntilMap[warmupKey] = 0L
                        markSuccess("YAHOO_GCF", latency, isActive = true)
                        return@withContext candles
                    }
                } catch (e: Exception) {
                    if (host == hosts.last()) {
                        markFailure(warmupKey, e.message ?: "Yahoo H1 warmup error")
                    }
                }
            }
        }
        // Failover: Binance PAXGUSDT 1h klines (limit=500 exceeds 220-bar warmup)
        if (shouldTry("PAXG_KLINES", System.currentTimeMillis())) {
            try {
                val url = "https://api.binance.com/api/v3/klines?symbol=PAXGUSDT&interval=1h&limit=500"
                val (body, latency, _) = executeGet(url)
                val candles = parseBinanceKlines(body)
                if (candles.size >= 220) {
                    markSuccess("PAXG_KLINES", latency, isActive = true)
                    return@withContext candles
                }
            } catch (e: Exception) {
                markFailure("PAXG_KLINES", e.message ?: "PAXG H1 warmup error")
            }
        }
        emptyList()
    }

    /** Fetches macro proxy quote & optional candle series (DXY, XAGUSD, US10Y). */
    suspend fun fetchYahooSymbol(
        symbol: String,
        interval: String = "15m",
        range: String = "2d"
    ): Pair<Double, Pair<Double, List<Candle>>>? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val backoffKey = "YAHOO_MACRO_$symbol"
        if (!shouldTry(backoffKey, now)) return@withContext null
        val encoded = java.net.URLEncoder.encode(symbol, "UTF-8")
        val hosts = listOf("query1.finance.yahoo.com", "query2.finance.yahoo.com")
        for (host in hosts) {
            try {
                val url = "https://$host/v8/finance/chart/$encoded?interval=$interval&range=$range"
                val (body, latency, _) = executeGet(url)
                val root = JSONObject(body)
                val chart = root.getJSONObject("chart")
                val resultArr = chart.optJSONArray("result") ?: continue
                if (resultArr.length() == 0) continue
                val result = resultArr.getJSONObject(0)
                val meta = result.getJSONObject("meta")
                val price = meta.optDouble("regularMarketPrice", Double.NaN)
                val candles = parseYahooCandlesFromResult(result)
                val changePct = computeYahooDailyChangePct(price, meta, candles)
                if (price.isFinite() && price > 0.0) {
                    failureCountMap[backoffKey] = 0
                    backoffUntilMap[backoffKey] = 0L
                    markSuccess("YAHOO_MACRO", latency, isActive = true)
                    return@withContext price to (changePct to candles)
                }
            } catch (e: Exception) {
                if (host == hosts.last()) {
                    val fails = (failureCountMap[backoffKey] ?: 0) + 1
                    failureCountMap[backoffKey] = fails
                    val backoffSec = (2L shl minOf(fails, 5)).coerceAtMost(60L)
                    backoffUntilMap[backoffKey] = System.currentTimeMillis() + backoffSec * 1000L
                    val lastMacroOk = healthMap["YAHOO_MACRO"]?.lastSuccessMs ?: 0L
                    if (System.currentTimeMillis() - lastMacroOk > 10L * 60_000L) {
                        markFailure("YAHOO_MACRO", "$symbol: ${e.message ?: "Macro error"}")
                    }
                }
            }
        }
        null
    }

    /** Fetches this week's free ForexFactory/FairEconomy economic calendar JSON. */
    suspend fun fetchEconomicCalendar(): List<EconomicEvent> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!shouldTry("FF_CAL", now)) return@withContext emptyList()
        try {
            val (body, latency, _) = executeGet("https://nfs.faireconomy.media/ff_calendar_thisweek.json")
            val arr = JSONArray(body)
            val events = ArrayList<EconomicEvent>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val country = obj.optString("country", "")
                val impact = obj.optString("impact", "")
                val isUsdRelevant = country.equals("USD", ignoreCase = true) &&
                    (impact.equals("High", ignoreCase = true) || impact.equals("Medium", ignoreCase = true))
                val isMajorHighImpact = impact.equals("High", ignoreCase = true) &&
                    country.uppercase(Locale.US) in setOf("EUR", "GBP", "JPY", "CNY")
                if (!isUsdRelevant && !isMajorHighImpact) {
                    continue
                }
                val dateRaw = obj.optString("date", "")
                val ts = parseIsoTimestamp(dateRaw) ?: continue
                events.add(
                    EconomicEvent(
                        title = obj.optString("title", "Economic Event"),
                        country = country,
                        timestampMs = ts,
                        impact = impact,
                        forecast = obj.optString("forecast", "-").ifBlank { "-" },
                        previous = obj.optString("previous", "-").ifBlank { "-" }
                    )
                )
            }
            markSuccess("FF_CAL", latency, isActive = true)
            events.sortedBy { it.timestampMs }
        } catch (e: Exception) {
            markFailure("FF_CAL", e.message ?: "Calendar error")
            emptyList()
        }
    }

    internal fun parseYahooCandles(body: String): List<Candle> {
        val root = JSONObject(body)
        val resultArr = root.getJSONObject("chart").optJSONArray("result") ?: return emptyList()
        if (resultArr.length() == 0) return emptyList()
        return parseYahooCandlesFromResult(resultArr.getJSONObject(0))
    }

    private fun parseYahooCandlesFromResult(result: JSONObject): List<Candle> {
        val timestamps = result.optJSONArray("timestamp") ?: return emptyList()
        val indicators = result.optJSONObject("indicators") ?: return emptyList()
        val quoteArr = indicators.optJSONArray("quote") ?: return emptyList()
        if (quoteArr.length() == 0) return emptyList()
        val q = quoteArr.getJSONObject(0)
        val opens = q.optJSONArray("open") ?: return emptyList()
        val highs = q.optJSONArray("high") ?: return emptyList()
        val lows = q.optJSONArray("low") ?: return emptyList()
        val closes = q.optJSONArray("close") ?: return emptyList()
        val volumes = q.optJSONArray("volume")

        val out = ArrayList<Candle>(timestamps.length())
        for (i in 0 until timestamps.length()) {
            if (opens.isNull(i) || highs.isNull(i) || lows.isNull(i) || closes.isNull(i)) continue
            val tsSec = timestamps.optLong(i, -1L)
            if (tsSec <= 0L) continue
            val o = opens.optDouble(i)
            val h = highs.optDouble(i)
            val l = lows.optDouble(i)
            val c = closes.optDouble(i)
            val v = if (volumes != null && !volumes.isNull(i)) volumes.optDouble(i, 0.0) else 0.0
            if (o.isFinite() && h.isFinite() && l.isFinite() && c.isFinite() && minOf(o, h, l, c) > 0.0) {
                val safeHigh = maxOf(h, o, c)
                val safeLow = minOf(l, o, c)
                out.add(Candle(tsSec * 1000L, o, safeHigh, safeLow, c, v.coerceAtLeast(0.0)))
            }
        }
        return out.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
    }

    private fun parseBinanceKlines(body: String): List<Candle> {
        val arr = JSONArray(body)
        val out = ArrayList<Candle>(arr.length())
        for (i in 0 until arr.length()) {
            val row = arr.getJSONArray(i)
            val ts = row.getLong(0)
            val o = row.getString(1).toDoubleOrNull() ?: continue
            val h = row.getString(2).toDoubleOrNull() ?: continue
            val l = row.getString(3).toDoubleOrNull() ?: continue
            val c = row.getString(4).toDoubleOrNull() ?: continue
            val v = row.getString(5).toDoubleOrNull() ?: 0.0
            if (o.isFinite() && h.isFinite() && l.isFinite() && c.isFinite() && minOf(o, h, l, c) > 0.0) {
                val safeHigh = maxOf(h, o, c)
                val safeLow = minOf(l, o, c)
                out.add(Candle(ts, o, safeHigh, safeLow, c, v.coerceAtLeast(0.0)))
            }
        }
        return out.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
    }

    /** API 24+ safe ISO-8601 timestamp parser supporting 'Z' and '+/-HH:mm' offsets. */
    private fun parseIsoTimestamp(raw: String): Long? {
        if (raw.isBlank()) return null
        val cleaned = raw.trim()
        for (tl in isoFormats) {
            try {
                val parsed = tl.get()?.parse(cleaned)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
                // try next pattern
            }
        }
        return null
    }

    /**
     * Computes daily % change strictly from meta.previousClose or the last candle close of the
     * previous America/New_York trading day. Never falls back to multi-day chartPreviousClose.
     */
    internal fun computeYahooDailyChangePct(
        price: Double,
        meta: JSONObject,
        candles: List<Candle>
    ): Double {
        if (!price.isFinite() || price <= 0.0) return 0.0
        val explicitPrevClose = meta.optDouble("previousClose", Double.NaN)
            .takeIf { it.isFinite() && it > 0.0 }
        val prevDayClose = explicitPrevClose ?: findPreviousNyTradingDayClose(candles)
        return if (prevDayClose != null && prevDayClose.isFinite() && abs(prevDayClose) > 1e-6) {
            ((price - prevDayClose) / prevDayClose) * 100.0
        } else {
            0.0
        }
    }

    private fun findPreviousNyTradingDayClose(candles: List<Candle>): Double? {
        if (candles.isEmpty()) return null
        val dayFmt = nyDayFmt.get() ?: return null
        val latestDay = dayFmt.format(candles.last().timestampMs)
        for (i in candles.lastIndex - 1 downTo 0) {
            val c = candles[i]
            val cDay = dayFmt.format(c.timestampMs)
            if (cDay != latestDay && c.close.isFinite() && c.close > 0.0) {
                return c.close
            }
        }
        return null
    }
}