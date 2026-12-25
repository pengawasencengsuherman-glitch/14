package com.example.data

import com.example.core.FastTapeSnapshot
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * 100% Free, Zero-API-Key sub-second public WebSocket momentum radar on Binance PAXGUSDT@bookTicker.
 * Acts strictly as a leading velocity/burst sensor alongside Swissquote MT5 spot — NEVER replaces
 * official MT5 Bid/Ask quotes or corrupts OHLCV candle history.
 */
class PaxgWebSocketStream(
    private val wsUrl: String = DEFAULT_WS_URL
) {
    companion object {
        const val DEFAULT_WS_URL = "wss://stream.binance.com:9443/ws/paxgusdt@bookTicker"
        private const val WINDOW_MS = 10_000L
        private const val MAX_SAMPLES = 240
        private const val STALE_MS = 15_000L
        private const val BURST_DELTA_USD = 1.60
        private const val BURST_TICKS_PER_SEC = 1.2
        private const val MAX_SINGLE_TICK_JUMP_PCT = 0.03
        private const val SPIKE_WINDOW_MS = 5_000L
    }

    private data class TickSample(val tsMs: Long, val mid: Double)

    private val client: OkHttpClient = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val lock = Any()
    private val samples = ArrayDeque<TickSample>(MAX_SAMPLES)
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "paxg-ws-reconnect").apply { isDaemon = true }
    }

    private val running = AtomicBoolean(false)
    private val connected = AtomicBoolean(false)
    private val reconnectAttempts = AtomicInteger(0)
    private val totalReconnects = AtomicInteger(0)
    private val lastEventMs = AtomicLong(0L)

    @Volatile
    private var activeSocket: WebSocket? = null
    @Volatile
    private var reconnectTask: ScheduledFuture<*>? = null
    @Volatile
    private var latestMid: Double = 0.0
    @Volatile
    private var latestSpread: Double = 0.0
    @Volatile
    private var lastError: String? = null
    @Volatile
    private var pendingSpikeMid: Double = 0.0
    @Volatile
    private var pendingSpikeTsMs: Long = 0L

    fun start() {
        if (!running.compareAndSet(false, true)) return
        openSocket()
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        connected.set(false)
        cancelReconnect()
        runCatching { activeSocket?.close(1000, "Service stopped") }
        activeSocket = null
    }

    fun reconnectNow() {
        if (!running.get()) return
        reconnectAttempts.set(0)
        cancelReconnect()
        runCatching { activeSocket?.cancel() }
        activeSocket = null
        openSocket()
    }

    fun snapshot(nowMs: Long = System.currentTimeMillis()): FastTapeSnapshot {
        val lastTs = lastEventMs.get()
        val isFresh = connected.get() && lastTs > 0L && (nowMs - lastTs) <= STALE_MS
        val delta10s: Double
        val tps: Double
        synchronized(lock) {
            pruneLocked(nowMs)
            if (samples.size >= 2) {
                val oldest = samples.first()
                val newest = samples.last()
                delta10s = newest.mid - oldest.mid
                val spanSec = ((newest.tsMs - oldest.tsMs).coerceAtLeast(1_000L)) / 1000.0
                tps = samples.size / spanSec
            } else {
                delta10s = 0.0
                tps = 0.0
            }
        }
        val burstDir = when {
            !isFresh -> "STANDBY"
            delta10s >= BURST_DELTA_USD && tps >= BURST_TICKS_PER_SEC -> "SURGE BUY"
            delta10s <= -BURST_DELTA_USD && tps >= BURST_TICKS_PER_SEC -> "SURGE SELL"
            abs(delta10s) >= BURST_DELTA_USD * 0.65 -> if (delta10s > 0) "DORONG NAIK" else "DORONG TURUN"
            else -> "TENANG"
        }
        val isBurst = burstDir == "SURGE BUY" || burstDir == "SURGE SELL"
        return FastTapeSnapshot(
            isConnected = isFresh,
            lastMid = if (latestMid > 0.0) latestMid else null,
            spreadUsd = latestSpread,
            delta10sUsd = delta10s,
            ticksPerSec = tps,
            lastEventMs = lastTs,
            burstLabel = burstDir,
            isBurstActive = isBurst,
            reconnectCount = totalReconnects.get(),
            lastError = lastError
        )
    }

    /** Pure tick-ingestion helper exposed for deterministic JVM unit testing without opening sockets. */
    internal fun ingestBookTickerJson(raw: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        return runCatching {
            val obj = JSONObject(raw)
            val bid = obj.optString("b", "").toDoubleOrNull() ?: obj.optDouble("b", Double.NaN)
            val ask = obj.optString("a", "").toDoubleOrNull() ?: obj.optDouble("a", Double.NaN)
            if (!bid.isFinite() || !ask.isFinite() || bid <= 500.0 || ask < bid || ask > 25_000.0) {
                return@runCatching false
            }
            val prevTs = lastEventMs.get()
            if (prevTs > 0L && nowMs < prevTs) {
                return@runCatching false
            }
            val mid = (bid + ask) * 0.5
            val spread = ask - bid
            val prevMid = latestMid
            if (prevMid > 0.0 && prevTs > 0L && (nowMs - prevTs) <= SPIKE_WINDOW_MS) {
                val jumpPct = abs(mid - prevMid) / prevMid
                if (jumpPct > MAX_SINGLE_TICK_JUMP_PCT) {
                    val sameSpikeZone = pendingSpikeMid > 0.0 &&
                        (nowMs - pendingSpikeTsMs) <= SPIKE_WINDOW_MS &&
                        (abs(mid - pendingSpikeMid) / pendingSpikeMid) <= 0.01
                    if (!sameSpikeZone) {
                        pendingSpikeMid = mid
                        pendingSpikeTsMs = nowMs
                        return@runCatching false
                    }
                }
            }
            pendingSpikeMid = 0.0
            pendingSpikeTsMs = 0L
            latestMid = mid
            latestSpread = spread
            lastEventMs.set(nowMs)
            connected.set(true)
            lastError = null
            synchronized(lock) {
                samples.addLast(TickSample(nowMs, mid))
                pruneLocked(nowMs)
            }
            true
        }.getOrDefault(false)
    }

    private fun pruneLocked(nowMs: Long) {
        val cutoff = nowMs - WINDOW_MS
        while (samples.isNotEmpty() && samples.first().tsMs < cutoff) {
            samples.removeFirst()
        }
        while (samples.size > MAX_SAMPLES) {
            samples.removeFirst()
        }
    }

    private fun openSocket() {
        if (!running.get()) return
        val req = Request.Builder().url(wsUrl).build()
        activeSocket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                connected.set(true)
                reconnectAttempts.set(0)
                lastError = null
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                ingestBookTickerJson(text, System.currentTimeMillis())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                connected.set(false)
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                connected.set(false)
                if (running.get()) scheduleReconnect()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                connected.set(false)
                lastError = t.message?.take(80) ?: "WS terputus"
                if (running.get()) scheduleReconnect()
            }
        })
    }

    private fun scheduleReconnect() {
        if (!running.get()) return
        cancelReconnect()
        val attempt = reconnectAttempts.getAndIncrement().coerceAtMost(5)
        val delaySec = (2L shl attempt).coerceAtMost(30L)
        totalReconnects.incrementAndGet()
        reconnectTask = runCatching {
            scheduler.schedule({
                if (running.get()) openSocket()
            }, delaySec, TimeUnit.SECONDS)
        }.getOrNull()
    }

    private fun cancelReconnect() {
        reconnectTask?.cancel(false)
        reconnectTask = null
    }
}
