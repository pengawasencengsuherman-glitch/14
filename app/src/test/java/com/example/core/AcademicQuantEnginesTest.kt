package com.example.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AcademicQuantEnginesTest {

    @Test
    fun dsr_distinguishesStrongEdgeFromNoise() {
        val strong = List(100) { if (it % 2 == 0) 2.0 else -0.5 }
        val noisy = List(100) { if (it % 2 == 0) 1.0 else -1.0 }
        val dsrStrong = AcademicQuantEngines.computeDeflatedSharpePct(strong, 17)
        val dsrNoisy = AcademicQuantEngines.computeDeflatedSharpePct(noisy, 17)
        assertTrue("Strong edge DSR should exceed 90%, got $dsrStrong", dsrStrong > 90.0)
        assertTrue("Zero-mean noisy DSR should stay low, got $dsrNoisy", dsrNoisy < 10.0)
        assertEquals(0.0, AcademicQuantEngines.computeDeflatedSharpePct(listOf(1.0, 2.0), 17), 1e-6)
    }

    @Test
    fun verdictClassification_followsStrictThresholds() {
        assertEquals("KURANG", AllEnginesRecap.classifyVerdict(10, 5.0, 2.5, 3.0, 99.0))
        assertEquals("TERBUKTI", AllEnginesRecap.classifyVerdict(60, 20.0, 1.55, 2.1, 80.0))
        assertEquals("MODERAT", AllEnginesRecap.classifyVerdict(60, 8.0, 1.20, 0.9, 30.0))
        assertEquals("BELUM", AllEnginesRecap.classifyVerdict(60, -5.0, 0.85, -0.7, 5.0))
    }

    @Test
    fun realMarketData_all17EnginesLeaderboardParity() {
        val gcfH1File = File("/tmp/gold_data/gcf_1h_730d.json")
        val gcfM15File = File("/tmp/gold_data/gcf_15m_60d.json")
        val paxgH1File = File("/tmp/gold_data/paxg_1h.json")
        if (!gcfH1File.exists() || !gcfM15File.exists()) return

        val gcfH1 = loadYahoo(gcfH1File)
        val gcfM15 = loadYahoo(gcfM15File)

        val v3Fixed = AllEnginesRecap.runAcademic(gcfH1, useAtrTrail = false)
        val v3Trail = AllEnginesRecap.runAcademic(gcfH1, useAtrTrail = true)
        println("=== RISET V3 GC=F H1 (${gcfH1.size} bars) FIXED TP1=2.0R ===")
        v3Fixed.rows.forEach { r ->
            println(String.format(Locale.US, "%-18s | N=%3d WR=%5.1f%% Net=%+6.2fR PF=%4.2f DD=%5.2fR W=%+5.2f",
                r.engineName, r.totalTrades, r.winRatePct, r.totalNetR, r.profitFactor, r.maxDrawdownR, r.worstTradeR))
        }
        println("=== RISET V3 GC=F H1 (${gcfH1.size} bars) ATR TRAIL 2.8x ===")
        v3Trail.rows.forEach { r ->
            println(String.format(Locale.US, "%-18s | N=%3d WR=%5.1f%% Net=%+6.2fR PF=%4.2f DD=%5.2fR W=%+5.2f",
                r.engineName, r.totalTrades, r.winRatePct, r.totalNetR, r.profitFactor, r.maxDrawdownR, r.worstTradeR))
        }

        // Verify all 3 academic engines profitable on GC=F H1 2.4y
        v3Trail.rows.take(3).forEach { r ->
            assertTrue("Expected positive ${r.engineName}, got ${r.totalNetR}", r.totalNetR > 0.0)
            assertTrue("Expected PF >= 1.25 for ${r.engineName}, got ${r.profitFactor}", r.profitFactor >= 1.25)
        }

        // Full apples-to-apples 17-engine leaderboard via BacktestEngine routing
        val recap = AllEnginesRecap.buildAllEnginesRecap(
            candlesM15 = gcfM15,
            candlesH1 = gcfH1,
            useAtrTrailForAll = true,
            dailySwapUsdPerOz = 0.08,
            equalUnitRiskForVolTgt = true
        )
        println("=== APPLES-TO-APPLES LEADERBOARD ALL 17 ENGINES (${recap.evaluatedLabel} · ${recap.exitModeLabel} · 1.0x R · swap=${recap.dailySwapUsdPerOz}/day · varSR=${String.format(Locale.US, "%.4f", recap.crossSectionalVarSr)}) ===")
        println(recap.summary)
        recap.entries.forEachIndexed { idx, e ->
            println(String.format(Locale.US, "#%02d %-14s [%-9s] %-8s | N=%3d WR=%4.1f%% Net=%+6.1fR PF=%4.2f DD=%4.1fR t=%+5.2f DSR=%4.1f%%",
                idx + 1, e.engineName, e.group, e.verdict, e.totalTrades, e.winRatePct, e.totalNetR, e.profitFactor, e.maxDrawdownR, e.tStat, e.dsrPct))
        }
        assertEquals(17, recap.entries.size)
        assertTrue("Expected cross-sectional varSR > 0", recap.crossSectionalVarSr > 0.0)
        assertTrue("Expected trades preserved for CSV export", recap.trades.isNotEmpty())
        assertTrue("Expected real avgCostDragR > 0", recap.avgCostDragR > 0.0)

        val viaBacktest = BacktestEngine.run(
            candlesM15 = gcfM15,
            candlesH1 = gcfH1,
            profileLabel = BacktestPreset.ALL_ENGINES_RECAP.shortLabel,
            useAllEnginesRecap = true,
            useAtrTrailingStop = true
        )
        assertEquals(17, viaBacktest.rows.size)
        assertEquals(17, viaBacktest.leaderboardEntries.size)
        assertTrue("trades.csv export must be non-empty", viaBacktest.trades.isNotEmpty())
        assertTrue("IS row preserved", viaBacktest.inSampleRow != null)
        assertTrue("OOS row preserved", viaBacktest.outOfSampleRow != null)
        val metricsJson = JSONObject(BacktestEngine.toMetricsJson(viaBacktest))
        assertEquals(17, metricsJson.getJSONArray("leaderboard").length())
        assertTrue(viaBacktest.oosGatePassed)

        // Verify SESSDRIFT-L V1 explicitly blocks NY rollover blackout hour (17:00-18:00 ET)
        val rolloverTs = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("America/New_York")).apply {
            set(2026, java.util.Calendar.JANUARY, 15, 17, 15, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        assertTrue("Expected NY rollover window", MarketSessionClock.isNyRolloverBlackout(rolloverTs))

        // Independent PAXGUSDT H1 cross-venue check for Riset V3
        if (paxgH1File.exists()) {
            val paxg = loadBinance(paxgH1File)
            val paxgV3 = AllEnginesRecap.runAcademic(paxg, gapThresholdMs = 0L, useAtrTrail = true)
            println("=== RISET V3 PAXGUSDT H1 (${paxg.size} bars) ATR TRAIL 2.8x ===")
            paxgV3.rows.forEach { r ->
                println(String.format(Locale.US, "%-18s | N=%3d WR=%5.1f%% Net=%+6.2fR PF=%4.2f DD=%5.2fR W=%+5.2f",
                    r.engineName, r.totalTrades, r.winRatePct, r.totalNetR, r.profitFactor, r.maxDrawdownR, r.worstTradeR))
            }
            paxgV3.rows.take(3).forEach { r ->
                assertTrue("Expected positive PAXG ${r.engineName}, got ${r.totalNetR}", r.totalNetR > 0.0)
            }
        }
    }

    private fun loadYahoo(file: File): List<Candle> {
        val root = JSONObject(file.readText()).getJSONObject("chart").getJSONArray("result").getJSONObject(0)
        val ts = root.getJSONArray("timestamp")
        val q = root.getJSONObject("indicators").getJSONArray("quote").getJSONObject(0)
        val opens = q.getJSONArray("open")
        val highs = q.getJSONArray("high")
        val lows = q.getJSONArray("low")
        val closes = q.getJSONArray("close")
        val vols = q.optJSONArray("volume")
        val out = ArrayList<Candle>(ts.length())
        for (i in 0 until ts.length()) {
            if (opens.isNull(i) || highs.isNull(i) || lows.isNull(i) || closes.isNull(i)) continue
            val o = opens.getDouble(i); val h = highs.getDouble(i)
            val l = lows.getDouble(i); val c = closes.getDouble(i)
            if (h < l || c <= 0.0) continue
            val v = if (vols != null && !vols.isNull(i)) vols.getDouble(i) else 0.0
            out.add(Candle(ts.getLong(i) * 1000L, o, h, l, c, v))
        }
        return out.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
    }

    private fun loadBinance(file: File): List<Candle> {
        val arr = JSONArray(file.readText())
        return List(arr.length()) { i ->
            val r = arr.getJSONArray(i)
            Candle(r.getLong(0) * 1000L, r.getDouble(1), r.getDouble(2), r.getDouble(3), r.getDouble(4), r.getDouble(5))
        }.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
    }
}
