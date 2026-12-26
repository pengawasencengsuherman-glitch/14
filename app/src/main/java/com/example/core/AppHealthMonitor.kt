package com.example.core

import androidx.compose.runtime.Immutable
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@Immutable
data class AppHealthSnapshot(
    val lastHeartbeatMs: Long = 0L,
    val autoRestartCount: Int = 0,
    val lastCrashTimestampMs: Long = 0L,
    val lastCrashSummary: String = "",
    val serviceEnabledMirror: Boolean = true,
    val lastMaintenanceMs: Long = 0L,
    val prunedExportsCount: Int = 0
)

/**
 * Lightweight 24/5 APK longevity & diagnostics monitor.
 * Uses tiny atomic flat files in app-private storage (zero Room/DataStore blocking in onDestroy/crash handlers).
 */
object AppHealthMonitor {
    const val CRASH_LOG_FILE = "last_crash.log"
    const val STATE_FILE = "health_monitor_state.txt"
    const val MAX_CRASH_BYTES = 4096
    const val DEFAULT_EXPORT_MAX_AGE_MS = 24L * 60L * 60_000L

    @Volatile
    private var storageDir: File? = null
    private val crashHandlerInstalled = AtomicBoolean(false)

    private val lastHeartbeatMs = AtomicLong(0L)
    private val autoRestartCount = AtomicInteger(0)
    private val lastCrashTimestampMs = AtomicLong(0L)
    private val serviceEnabledMirror = AtomicBoolean(true)
    private val lastMaintenanceMs = AtomicLong(0L)
    private val prunedExportsCount = AtomicInteger(0)

    @Volatile
    private var lastCrashSummary: String = ""

    private val persistExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "goldnote-health-io").apply { isDaemon = true }
    }

    fun init(dir: File) {
        storageDir = dir
        runCatching { dir.mkdirs() }
        loadState(dir)
        loadCrashLog(dir)
    }

    fun installCrashHandler(dir: File) {
        init(dir)
        if (!crashHandlerInstalled.compareAndSet(false, true)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                recordCrash(throwable, thread.name, System.currentTimeMillis())
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun recordHeartbeat(nowMs: Long = System.currentTimeMillis()) {
        lastHeartbeatMs.set(nowMs)
        persistStateAsyncSafe()
    }

    fun recordAutoRestart(nowMs: Long = System.currentTimeMillis()) {
        autoRestartCount.incrementAndGet()
        lastHeartbeatMs.set(nowMs)
        persistStateAsyncSafe()
    }

    fun setServiceEnabledMirror(enabled: Boolean) {
        val changed = serviceEnabledMirror.getAndSet(enabled) != enabled
        if (changed) persistStateAsyncSafe()
    }

    fun isServiceEnabledMirror(): Boolean = serviceEnabledMirror.get()

    fun recordMaintenance(prunedCount: Int, nowMs: Long = System.currentTimeMillis()) {
        lastMaintenanceMs.set(nowMs)
        if (prunedCount > 0) {
            prunedExportsCount.addAndGet(prunedCount)
        }
        persistStateAsyncSafe()
    }

    fun recordCrash(throwable: Throwable, threadName: String = "unknown", nowMs: Long = System.currentTimeMillis()) {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val safeMsg = redactSensitive(throwable.message.orEmpty())
        val safeStack = redactSensitive(sw.toString())
        val header = "[ts=$nowMs thread=$threadName] ${throwable.javaClass.simpleName}: $safeMsg\n"
        val body = (header + safeStack).take(MAX_CRASH_BYTES)
        lastCrashTimestampMs.set(nowMs)
        lastCrashSummary = "${throwable.javaClass.simpleName}: ${safeMsg.ifBlank { "tanpa pesan" }}".take(220)
        storageDir?.let { dir ->
            atomicWriteText(File(dir, CRASH_LOG_FILE), body)
        }
        persistStateSync(storageDir)
    }

    internal fun redactSensitive(input: String): String {
        if (input.isBlank()) return ""
        return input
            .replace(Regex("AIza[0-9A-Za-z_-]{16,}"), "[REDACTED_KEY]")
            .replace(Regex("(?i)(api[_-]?key|token|secret|password|authorization)\\s*[:=]\\s*[^\\s,&]+"), "$1=[REDACTED]")
            .replace(Regex("/data/(?:user|data)/[^\\s:]+"), "[APP_DIR]")
    }

    fun clearCrashLog() {
        lastCrashTimestampMs.set(0L)
        lastCrashSummary = ""
        storageDir?.let { dir ->
            runCatching { File(dir, CRASH_LOG_FILE).delete() }
            runCatching { File(dir, "$CRASH_LOG_FILE.tmp").delete() }
        }
        persistStateAsyncSafe()
    }

    fun snapshot(): AppHealthSnapshot = AppHealthSnapshot(
        lastHeartbeatMs = lastHeartbeatMs.get(),
        autoRestartCount = autoRestartCount.get(),
        lastCrashTimestampMs = lastCrashTimestampMs.get(),
        lastCrashSummary = lastCrashSummary,
        serviceEnabledMirror = serviceEnabledMirror.get(),
        lastMaintenanceMs = lastMaintenanceMs.get(),
        prunedExportsCount = prunedExportsCount.get()
    )

    /**
     * Deletes stale temporary export files older than [maxAgeMs] without touching directories or non-file entries.
     */
    fun pruneStaleExportFiles(
        dirs: List<File>,
        maxAgeMs: Long = DEFAULT_EXPORT_MAX_AGE_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val cutoff = nowMs - maxAgeMs.coerceAtLeast(0L)
        var deleted = 0
        for (dir in dirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            val files = dir.listFiles() ?: continue
            for (f in files) {
                if (f.isFile && f.lastModified() < cutoff) {
                    if (runCatching { f.delete() }.getOrDefault(false)) {
                        deleted++
                    }
                }
            }
        }
        return deleted
    }

    internal fun resetForTest() {
        runCatching { persistExecutor.submit {}.get(2, TimeUnit.SECONDS) }
        storageDir = null
        crashHandlerInstalled.set(false)
        lastHeartbeatMs.set(0L)
        autoRestartCount.set(0)
        lastCrashTimestampMs.set(0L)
        serviceEnabledMirror.set(true)
        lastMaintenanceMs.set(0L)
        prunedExportsCount.set(0)
        lastCrashSummary = ""
    }

    private fun loadState(dir: File) {
        val file = File(dir, STATE_FILE)
        if (!file.exists() || !file.isFile) return
        runCatching {
            val lines = file.readLines(Charsets.UTF_8)
            for (line in lines) {
                val idx = line.indexOf('=')
                if (idx <= 0) continue
                val key = line.substring(0, idx)
                val value = line.substring(idx + 1)
                when (key) {
                    "hb" -> lastHeartbeatMs.set(value.toLongOrNull() ?: 0L)
                    "restarts" -> autoRestartCount.set((value.toIntOrNull() ?: 0).coerceAtLeast(0))
                    "crashTs" -> lastCrashTimestampMs.set(value.toLongOrNull() ?: 0L)
                    "svcEnabled" -> serviceEnabledMirror.set(value != "false")
                    "maintTs" -> lastMaintenanceMs.set(value.toLongOrNull() ?: 0L)
                    "pruned" -> prunedExportsCount.set((value.toIntOrNull() ?: 0).coerceAtLeast(0))
                }
            }
        }
    }

    private fun loadCrashLog(dir: File) {
        val file = File(dir, CRASH_LOG_FILE)
        if (!file.exists() || !file.isFile) return
        runCatching {
            val firstLine = file.bufferedReader(Charsets.UTF_8).use { it.readLine() }.orEmpty()
            if (firstLine.isBlank()) return@runCatching
            val tsMatch = Regex("ts=(\\d+)").find(firstLine)
            if (lastCrashTimestampMs.get() == 0L && tsMatch != null) {
                lastCrashTimestampMs.set(tsMatch.groupValues[1].toLongOrNull() ?: 0L)
            }
            val cleaned = firstLine.substringAfter("] ", firstLine).trim()
            lastCrashSummary = cleaned.take(220)
        }
    }

    private fun persistStateAsyncSafe() {
        val dir = storageDir ?: return
        val content = buildStatePayload()
        runCatching {
            persistExecutor.execute {
                atomicWriteText(File(dir, STATE_FILE), content)
            }
        }
    }

    private fun persistStateSync(dir: File?) {
        if (dir == null) return
        atomicWriteText(File(dir, STATE_FILE), buildStatePayload())
    }

    private fun buildStatePayload(): String = buildString {
        append("hb=").append(lastHeartbeatMs.get()).append('\n')
        append("restarts=").append(autoRestartCount.get()).append('\n')
        append("crashTs=").append(lastCrashTimestampMs.get()).append('\n')
        append("svcEnabled=").append(serviceEnabledMirror.get()).append('\n')
        append("maintTs=").append(lastMaintenanceMs.get()).append('\n')
        append("pruned=").append(prunedExportsCount.get()).append('\n')
    }

    private fun atomicWriteText(target: File, text: String) {
        runCatching {
            val parent = target.parentFile ?: return
            if (!parent.exists()) parent.mkdirs()
            val tmp = File(parent, "${target.name}.tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}
