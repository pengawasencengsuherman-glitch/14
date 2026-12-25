package com.example

import com.example.core.AcademicQuantEngines
import com.example.core.AllEnginesRecap
import com.example.core.AppHealthMonitor
import com.example.core.BacktestEngine
import com.example.core.BacktestPreset
import com.example.core.Candle
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class LongevityAndAccuracyTest {

    private fun makeTrendingH1Series(count: Int = 600): List<Candle> {
        val baseTs = 1_700_000_000_000L
        var px = 2000.0
        val out = ArrayList<Candle>(count)
        for (i in 0 until count) {
            val drift = if (i < count / 2) 1.6 else -1.4
            val wave = sin(i * 0.25) * 4.0
            val open = px
            val close = (px + drift + wave * 0.3).coerceAtLeast(1500.0)
            val high = maxOf(open, close) + 3.2
            val low = minOf(open, close) - 3.0
            out.add(Candle(baseTs + i * 3_600_000L, open, high, low, close, 1200.0 + (i % 7) * 80.0))
            px = close
        }
        return out
    }

    @Test
    fun appHealthMonitor_persistsCrashHeartbeatAndRestartSafely() {
        val tmpDir = createTempDirectory("zuhri_health_test").toFile()
        try {
            AppHealthMonitor.resetForTest()
            AppHealthMonitor.init(tmpDir)
            AppHealthMonitor.setServiceEnabledMirror(false)
            AppHealthMonitor.recordHeartbeat(1_700_000_123_000L)
            AppHealthMonitor.recordAutoRestart(1_700_000_223_000L)
            AppHealthMonitor.recordAutoRestart(1_700_000_323_000L)
            AppHealthMonitor.recordCrash(IllegalStateException("Simulated crash"), "main", 1_700_000_423_000L)

            val snap1 = AppHealthMonitor.snapshot()
            assertEquals(2, snap1.autoRestartCount)
            assertFalse(snap1.serviceEnabledMirror)
            assertTrue(snap1.lastCrashSummary.contains("IllegalStateException"))

            // Reload from disk to verify persistence across process death
            AppHealthMonitor.resetForTest()
            AppHealthMonitor.init(tmpDir)
            val snap2 = AppHealthMonitor.snapshot()
            assertEquals(1_700_000_323_000L, snap2.lastHeartbeatMs)
            assertEquals(2, snap2.autoRestartCount)
            assertFalse(snap2.serviceEnabledMirror)
            assertEquals(1_700_000_423_000L, snap2.lastCrashTimestampMs)
            assertTrue(snap2.lastCrashSummary.contains("Simulated crash"))

            val crashFile = File(tmpDir, AppHealthMonitor.CRASH_LOG_FILE)
            assertTrue(crashFile.exists())
            assertTrue(crashFile.length() <= AppHealthMonitor.MAX_CRASH_BYTES)

            AppHealthMonitor.clearCrashLog()
            assertFalse(crashFile.exists())
            assertEquals(0L, AppHealthMonitor.snapshot().lastCrashTimestampMs)
        } finally {
            AppHealthMonitor.resetForTest()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun appHealthMonitor_prunesOnlyStaleExportFiles() {
        val tmpDir = createTempDirectory("zuhri_export_prune").toFile()
        try {
            val nowMs = 1_750_000_000_000L
            val staleFile = File(tmpDir, "old_export.csv").apply {
                writeText("old")
                setLastModified(nowMs - 48L * 60L * 60_000L)
            }
            val freshFile = File(tmpDir, "fresh_export.json").apply {
                writeText("fresh")
                setLastModified(nowMs - 60L * 60_000L)
            }

            val deleted = AppHealthMonitor.pruneStaleExportFiles(listOf(tmpDir), maxAgeMs = 24L * 60L * 60_000L, nowMs = nowMs)
            assertEquals(1, deleted)
            assertFalse(staleFile.exists())
            assertTrue(freshFile.exists())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun leaderboard_hasConsistentBuySellSplit_andExportsMetricsJson() {
        val h1 = makeTrendingH1Series(650)
        val recap = AllEnginesRecap.buildAllEnginesRecap(
            candlesM15 = emptyList(),
            candlesH1 = h1,
            useAtrTrailForAll = true,
            dailySwapUsdPerOz = 0.08
        )
        assertEquals(17, recap.entries.size)
        recap.entries.forEach { entry ->
            assertEquals(
                "Buy+Sell must equal totalTrades for ${entry.engineName}",
                entry.totalTrades,
                entry.buyTrades + entry.sellTrades
            )
        }
        val report = AllEnginesRecap.toBacktestReport(recap, 0.49)
        val json = JSONObject(BacktestEngine.toMetricsJson(report))
        val lb = json.getJSONArray("leaderboard")
        assertEquals(17, lb.length())
        val first = lb.getJSONObject(0)
        assertTrue(first.has("buyTrades"))
        assertTrue(first.has("sellTrades"))
        assertTrue(first.has("buyNetR"))
        assertTrue(first.has("sellNetR"))
        assertTrue(first.has("buyPf"))
        assertTrue(first.has("sellPf"))
    }

    @Test
    fun top5Preset_andSwapFreeToggle_workDeterministically() {
        val h1 = makeTrendingH1Series(650)
        val top5Free = BacktestEngine.run(
            candlesM15 = emptyList(),
            candlesH1 = h1,
            useTop5Proven = true,
            dailySwapUsdPerOz = 0.0,
            profileLabel = BacktestPreset.TOP5_PROVEN.shortLabel
        )
        assertEquals(5, top5Free.leaderboardEntries.size)
        assertTrue(top5Free.leaderboardEntries.all { it.engineName in AcademicQuantEngines.TOP5_PROVEN_NAMES })
        assertEquals(0.0, top5Free.dailySwapUsdPerOz, 1e-9)

        val top5Swap = BacktestEngine.run(
            candlesM15 = emptyList(),
            candlesH1 = h1,
            useTop5Proven = true,
            dailySwapUsdPerOz = 0.25,
            profileLabel = BacktestPreset.TOP5_PROVEN.shortLabel
        )
        assertEquals(0.25, top5Swap.dailySwapUsdPerOz, 1e-9)
        val sumFree = top5Free.leaderboardEntries.sumOf { it.totalNetR }
        val sumSwap = top5Swap.leaderboardEntries.sumOf { it.totalNetR }
        assertTrue("Expected swap cost ($sumSwap) <= swap-free ($sumFree)", sumSwap <= sumFree + 1e-9)
    }
}
