package com.example.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OrthogonalQuantEnginesTest {

    private fun makeTrendingCandles(count: Int = 320, startPrice: Double = 2600.0): List<Candle> {
        val baseTs = 1_760_000_000_000L
        var px = startPrice
        return List(count) { i ->
            val wave = kotlin.math.sin(i * 0.25) * 4.0
            val drift = if (i < 240) 0.9 else 2.6
            val open = px
            val close = px + drift + wave * 0.2
            val high = maxOf(open, close) + 3.0 + abs(wave) * 0.3
            val low = minOf(open, close) - 2.5 - abs(wave) * 0.2
            px = close
            Candle(
                timestampMs = baseTs + i * 3_600_000L,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = 100.0
            )
        }
    }

    @Test
    fun zeroLookahead_mutatingFutureBarsDoesNotChangeSignal() {
        val full = makeTrendingCandles(300)
        val cutoff = 260
        val baseSlice = full.subList(0, cutoff + 1)
        val sigBefore = OrthogonalQuantEngines.evaluateLatest(baseSlice)
        assertEquals(7, sigBefore.size)

        // Check via IndicatorCache that future corruption after cutoff leaves bar cutoff identical
        val corrupted = full.mapIndexed { idx, c ->
            if (idx > cutoff) c.copy(open = c.open + 500.0, high = c.high + 600.0, low = c.low + 400.0, close = c.close + 500.0)
            else c
        }
        val cleanCache = OrthogonalQuantEngines.IndicatorCache(full)
        val corruptCache = OrthogonalQuantEngines.IndicatorCache(corrupted)
        val atClean = OrthogonalQuantEngines.evaluateAllAt(cleanCache, cutoff, 0.49)
        val atCorrupt = OrthogonalQuantEngines.evaluateAllAt(corruptCache, cutoff, 0.49)
        assertEquals(atClean.map { it.direction }, atCorrupt.map { it.direction })
        assertEquals(atClean.map { it.stopLoss }, atCorrupt.map { it.stopLoss })
        assertEquals(atClean.map { it.tp1Price }, atCorrupt.map { it.tp1Price })
    }

    @Test
    fun deadFlatMarket_producesNoActionableSignals() {
        val baseTs = 1_760_000_000_000L
        val flat = List(260) { i ->
            Candle(baseTs + i * 3_600_000L, 2600.0, 2600.1, 2599.9, 2600.0, 10.0)
        }
        val sigs = OrthogonalQuantEngines.evaluateLatest(flat)
        assertEquals(7, sigs.size)
        assertTrue(sigs.none { it.isActionable })
    }

    @Test
    fun backtestEngine_routesOrthogonalV2AndExportsValidCsvJson() {
        val candles = makeTrendingCandles(360)
        val report = BacktestEngine.run(
            candlesM15 = candles,
            candlesH1 = candles,
            spreadUsd = 0.22,
            slippageUsd = 0.20,
            commissionPerOzUsd = 0.07,
            profileLabel = BacktestPreset.ORTHOGONAL_V2.shortLabel,
            useOrthogonalV2 = true
        )
        assertEquals(8, report.rows.size)
        assertTrue(report.rows.any { it.engineName == OrthogonalQuantEngines.NAME_STRAT_X })
        assertTrue(report.rows.any { it.engineName == OrthogonalQuantEngines.NAME_VORTEX_M })
        assertTrue(report.consensusRowName.startsWith("Konsensus V2"))
        assertTrue(report.walkForwardSummary.contains("OOS"))

        val csv = BacktestEngine.toTradesCsv(report)
        assertTrue(csv.startsWith("engine,segment,open_ts_ms"))
        val json = BacktestEngine.toMetricsJson(report)
        assertTrue(json.contains("expectancyR"))
        assertTrue(json.contains("cvar5R"))
    }

    @Test
    fun realMarketData_kotlinParityReport() {
        val gcfH1File = File("/tmp/gold_data/gcf_1h_730d.json")
        val paxgH1File = File("/tmp/gold_data/paxg_1h.json")
        val gcfM15File = File("/tmp/gold_data/gcf_15m_60d.json")
        if (!gcfH1File.exists()) return // Skipped cleanly when external cache is absent

        val gcfH1 = loadYahoo(gcfH1File)
        val fixedReport = OrthogonalQuantBacktest.run(
            candles = gcfH1,
            spreadUsd = 0.22,
            slippageUsd = 0.20,
            commissionPerOzUsd = 0.07,
            maxBarsToHold = 96,
            gapThresholdMs = 6L * 3_600_000L,
            useAtrTrailingStop = false
        )
        val trailReport = OrthogonalQuantBacktest.run(
            candles = gcfH1,
            spreadUsd = 0.22,
            slippageUsd = 0.20,
            commissionPerOzUsd = 0.07,
            maxBarsToHold = 120,
            gapThresholdMs = 6L * 3_600_000L,
            useAtrTrailingStop = true,
            trailAtrMult = 2.8
        )
        println("=== KOTLIN PARITY: GC=F H1 (${gcfH1.size} bars) FIXED TP1=2.0R ===")
        fixedReport.rows.forEach { r ->
            println(String.format(Locale.US, "%-18s | N=%3d WR=%5.1f%% Net=%+6.2fR Exp=%+6.3fR PF=%4.2f DD=%5.2fR W=%+5.2f CVaR5=%+5.2f",
                r.engineName, r.totalTrades, r.winRatePct, r.totalNetR, r.expectancyR, r.profitFactor, r.maxDrawdownR, r.worstTradeR, r.cvar5R))
        }
        println("WF: ${fixedReport.walkForwardSummary}")

        println("=== KOTLIN PARITY: GC=F H1 (${gcfH1.size} bars) ATR TRAIL 2.8x ===")
        trailReport.rows.forEach { r ->
            println(String.format(Locale.US, "%-18s | N=%3d WR=%5.1f%% Net=%+6.2fR Exp=%+6.3fR PF=%4.2f DD=%5.2fR W=%+5.2f CVaR5=%+5.2f",
                r.engineName, r.totalTrades, r.winRatePct, r.totalNetR, r.expectancyR, r.profitFactor, r.maxDrawdownR, r.worstTradeR, r.cvar5R))
        }
        println("WF: ${trailReport.walkForwardSummary}")

        // Verify ALL 7 fixed-TP1 V2 engines are profitable on real 2.4yr GC=F H1
        val engineRows = fixedReport.rows.filter { !it.engineName.startsWith("Konsensus") }
        assertEquals(7, engineRows.size)
        engineRows.forEach { r ->
            assertTrue("Expected positive netR for ${r.engineName}, got ${r.totalNetR}", r.totalNetR > 0.0)
            assertTrue("Expected PF > 1.05 for ${r.engineName}, got ${r.profitFactor}", r.profitFactor > 1.05)
        }
        assertTrue("Expected positive OOS gate for Konsensus V2", fixedReport.oosGatePassed)

        // Check independent PAXGUSDT H1 venue
        if (paxgH1File.exists()) {
            val paxg = loadBinance(paxgH1File)
            val paxgTrail = OrthogonalQuantBacktest.run(
                candles = paxg,
                maxBarsToHold = 120,
                gapThresholdMs = 0L,
                useAtrTrailingStop = true,
                trailAtrMult = 2.8
            )
            println("=== KOTLIN PARITY: PAXGUSDT H1 (${paxg.size} bars) ATR TRAIL 2.8x ===")
            paxgTrail.rows.forEach { r ->
                println(String.format(Locale.US, "%-18s | N=%3d WR=%5.1f%% Net=%+6.2fR Exp=%+6.3fR PF=%4.2f DD=%5.2fR W=%+5.2f",
                    r.engineName, r.totalTrades, r.winRatePct, r.totalNetR, r.expectancyR, r.profitFactor, r.maxDrawdownR, r.worstTradeR))
            }
            assertTrue("Expected positive PAXG consensus", paxgTrail.rows.last().totalNetR > 0.0)
        }

        // Check GC=F M15 60d
        if (gcfM15File.exists()) {
            val m15 = loadYahoo(gcfM15File)
            val m15Fixed = OrthogonalQuantBacktest.run(
                candles = m15,
                maxBarsToHold = 96,
                gapThresholdMs = 3L * 3_600_000L,
                useAtrTrailingStop = false
            )
            println("=== KOTLIN PARITY: GC=F M15 (${m15.size} bars) FIXED TP1=2.0R ===")
            m15Fixed.rows.forEach { r ->
                println(String.format(Locale.US, "%-18s | N=%3d WR=%5.1f%% Net=%+6.2fR Exp=%+6.3fR PF=%4.2f DD=%5.2fR W=%+5.2f",
                    r.engineName, r.totalTrades, r.winRatePct, r.totalNetR, r.expectancyR, r.profitFactor, r.maxDrawdownR, r.worstTradeR))
            }
        }
        assertFalse(fixedReport.note.isBlank())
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
            val o = opens.getDouble(i)
            val h = highs.getDouble(i)
            val l = lows.getDouble(i)
            val c = closes.getDouble(i)
            if (h < l || c <= 0.0) continue
            val v = if (vols != null && !vols.isNull(i)) vols.getDouble(i) else 0.0
            out.add(Candle(ts.getLong(i) * 1000L, o, h, l, c, v))
        }
        return out.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
    }

    private fun loadBinance(file: File): List<Candle> {
        val arr = JSONArray(file.readText())
        val out = ArrayList<Candle>(arr.length())
        for (i in 0 until arr.length()) {
            val row = arr.getJSONArray(i)
            out.add(
                Candle(
                    timestampMs = row.getLong(0) * 1000L,
                    open = row.getDouble(1),
                    high = row.getDouble(2),
                    low = row.getDouble(3),
                    close = row.getDouble(4),
                    volume = row.getDouble(5)
                )
            )
        }
        return out.sortedBy { it.timestampMs }.distinctBy { it.timestampMs }
    }
}
