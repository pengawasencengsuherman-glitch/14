package com.example

import com.example.core.AdaptiveWeightTracker
import com.example.core.ApexDirection
import com.example.core.ApexQuantSignal
import com.example.core.BasisCalibrator
import com.example.core.Candle
import com.example.core.ChronoFixSignal
import com.example.core.ConfluenceStatus
import com.example.core.DualEngineConfluence
import com.example.core.EngineSnapshot
import com.example.core.EntropyKalmanSignal
import com.example.core.FeedSource
import com.example.core.GlobalSafetyCheck
import com.example.core.LiveQuote
import com.example.core.MacroEngineSignal
import com.example.core.MarketRegime
import com.example.core.MarketSession
import com.example.core.PlaybookType
import com.example.core.PulseVolSignal
import com.example.core.RelValSpreadSignal
import com.example.core.ShadowPositionEvaluator
import com.example.core.ShadowPositionRecord
import com.example.core.ShadowStepResult
import com.example.core.SignalDirection
import com.example.core.SignalStatus
import com.example.core.SimpleActionVerdict
import com.example.core.SmtDivergenceState
import com.example.core.SpectraQuantSignal
import com.example.core.StratStructSignal
import com.example.core.TradingSignal
import com.example.core.VortexMicroSignal
import com.example.data.FreeMarketClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class P0FixesAndDecaConfluenceTest {

    private fun quote(mid: Double, spread: Double = 0.20, ts: Long = 1_760_000_000_000L) = LiveQuote(
        bid = mid - spread / 2.0,
        ask = mid + spread / 2.0,
        mid = mid,
        spreadPrice = spread,
        quoteTimestampMs = ts,
        receivedAtMs = ts,
        source = FeedSource.SWISSQUOTE_BBO
    )

    @Test
    fun shadowBe_preservesInitialSlDistForAccurateTp1RMultiple() {
        // Entry 3000.0, original SL 2994.0 (initialSlDist = 6.0), TP1 3010.5 (tpDist = 10.5 => exact +1.75R)
        val initial = ShadowPositionRecord(
            key = "TEST-BE-R",
            dir = SignalDirection.BUY,
            entry = 3000.0,
            sl = 2994.0,
            tp1 = 3010.5,
            engines = setOf("ZF", "ENTROPY"),
            movedToBe = false
        )

        // Step 1: Bid reaches +1.0R (3006.1) -> moves to BE, MUST retain original sl = 2994.0!
        val afterOneR = ShadowPositionEvaluator.step(initial, quote(mid = 3006.2, spread = 0.20))
        assertTrue(afterOneR is ShadowStepResult.Keep)
        val beRecord = (afterOneR as ShadowStepResult.Keep).record
        assertTrue(afterOneR.justMovedToBe)
        assertTrue(beRecord.movedToBe)
        assertEquals(2994.0, beRecord.sl, 1e-6)

        // Step 2: Bid reaches TP1 (3010.6) -> realizedR MUST be 10.5 / 6.0 = 1.75R (NOT 21.0R!)
        val hitTp = ShadowPositionEvaluator.step(beRecord, quote(mid = 3010.7, spread = 0.20))
        assertTrue(hitTp is ShadowStepResult.HitTp1)
        assertEquals(1.75, (hitTp as ShadowStepResult.HitTp1).realizedR, 1e-6)

        // Step 3: Pullback to entry (2999.9) after BE still closes cleanly as 0.0R BE!
        val hitBe = ShadowPositionEvaluator.step(beRecord, quote(mid = 3000.0, spread = 0.20))
        assertTrue(hitBe is ShadowStepResult.HitSl)
        assertTrue((hitBe as ShadowStepResult.HitSl).wasBe)
        assertEquals(0.0, hitBe.realizedR, 1e-6)
    }

    @Test
    fun yahooDailyChangePct_prioritizesPreviousCloseAndNeverUsesChartPreviousClose() {
        val client = FreeMarketClient()

        // 1. Explicit previousClose wins over chartPreviousClose
        val metaWithPrev = JSONObject()
            .put("previousClose", 100.0)
            .put("chartPreviousClose", 80.0)
        assertEquals(2.0, client.computeYahooDailyChangePct(102.0, metaWithPrev, emptyList()), 1e-6)

        // 2. Fallback to last candle close of previous America/New_York trading day
        val nyTz = TimeZone.getTimeZone("America/New_York")
        val prevDayTs = Calendar.getInstance(nyTz).apply {
            set(2026, Calendar.JUNE, 9, 16, 45, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val currDayTs = Calendar.getInstance(nyTz).apply {
            set(2026, Calendar.JUNE, 10, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val candles = listOf(
            Candle(prevDayTs - 900_000L, 99.0, 99.5, 98.5, 99.2, 10.0),
            Candle(prevDayTs, 99.2, 100.5, 99.0, 100.0, 10.0), // prev NY day close = 100.0
            Candle(currDayTs - 900_000L, 101.0, 101.5, 100.8, 101.2, 10.0),
            Candle(currDayTs, 101.2, 103.5, 101.0, 103.0, 10.0)
        )
        val metaNoPrev = JSONObject().put("chartPreviousClose", 50.0)
        assertEquals(3.0, client.computeYahooDailyChangePct(103.0, metaNoPrev, candles), 1e-6)

        // 3. No previousClose and no previous-day candle -> 0.0 (never multi-day chartPreviousClose)
        val sameDayOnly = listOf(
            Candle(currDayTs - 900_000L, 101.0, 101.5, 100.8, 101.2, 10.0),
            Candle(currDayTs, 101.2, 103.5, 101.0, 103.0, 10.0)
        )
        assertEquals(0.0, client.computeYahooDailyChangePct(103.0, metaNoPrev, sameDayOnly), 1e-6)
    }

    @Test
    fun decaConfluence_tenOfTenEnginesAcrossSevenFamilies() {
        val ts = 1_760_000_000_000L
        val zf = TradingSignal(
            "ZF-10", ts, ts + 1_800_000L, PlaybookType.A_TREND, SignalDirection.BUY,
            3600.0, 3594.0, 3610.5, 3618.0, 1.65, 1.75, 0.05, 0.5, 3.2, 0.25, 0.8, 0.4,
            MarketRegime.TRENDING, MarketSession.LDN_NY_OVERLAP, "BULLISH", SmtDivergenceState.NONE,
            SignalStatus.ACTIVE
        )
        val apex = ApexQuantSignal("APX-10", ts, ApexDirection.BUY, 82, 3600.0, 3594.0, 3610.5, 3618.0, 1.65, true, true, 0.5, 0.4, 0.82, 75.0, 0.4, emptyList(), "APX", true)
        val strat = StratStructSignal("STR-10", ts, ApexDirection.BUY, 78, 3600.0, 3594.0, 3610.5, 3618.0, 1.65, "BOS", "BULL", 0.5, 55.0, 48.0, "BULL", emptyList(), "STR", true)
        val pulse = PulseVolSignal("PLS-10", ts, ApexDirection.BUY, 76, 3600.0, 3594.0, 3610.5, 3618.0, 1.65, "SQZ", "FVG", 0.3, 1.2, "EXP", emptyList(), "PLS", true)
        val macro = MacroEngineSignal("MAC-10", ts, ApexDirection.BUY, 74, 1, 1, 1, 0, emptyList(), "MAC online", true, true)
        val spectra = SpectraQuantSignal("SPC-10", ts, ApexDirection.BUY, 75, 3600.0, 3594.0, 3610.5, 3618.0, 1.65, 80.0, 108.0, 0.8, "ABOVE", "M5 BULL", emptyList(), "SPC", true)
        val vortex = VortexMicroSignal("VTX-10", ts, ApexDirection.BUY, 80, 3600.0, 3594.0, 3610.5, 3618.0, 1.65, 1.18, true, 62.0, "OB BULL", 3597.5, emptyList(), "VTX", true)
        val chrono = ChronoFixSignal("CHR-10", ts, ApexDirection.BUY, 78, 3600.0, 3594.0, 3610.5, 3618.0, 1.65, "LDN PM FIX", "SWEEP LOW", "ORB UP", true, emptyList(), "CHR", true)
        val relVal = RelValSpreadSignal("RVL-10", ts, ApexDirection.BUY, 74, 3600.0, 3594.0, 3610.5, 3618.0, 1.65, 0.4, 0.3, -2.0, 4, emptyList(), "RVL", true)
        val entropy = EntropyKalmanSignal(
            idempotencyKey = "ENT-B-10", timestampMs = ts, direction = ApexDirection.BUY, convictionPct = 81,
            entryPrice = 3600.0, stopLoss = 3594.0, tp1Price = 3610.5, tp2Price = 3618.0, netRr = 1.65,
            hurstExponent = 0.72, permEntropy = 0.58, kalmanVelocityBps = 4.5, innovationZ = 0.6,
            phUp = true, phDown = false, changePointLabel = "SHIFT UP",
            gkVarianceRatio = 1.12, tailSkewness = 0.45, regimeMode = "PERSISTEN",
            summary = "ENTROPY-K BUY", isActionable = true
        )

        val deca = DualEngineConfluence.compare(
            mainSignal = zf,
            mainHtfBias = "BULLISH",
            companion = apex,
            thirdEngine = strat,
            fourthEngine = pulse,
            fifthEngine = macro,
            regime = MarketRegime.TRENDING,
            adaptiveMultipliers = AdaptiveWeightTracker.multipliers(emptyMap()),
            sixthEngine = spectra,
            seventhEngine = vortex,
            eighthEngine = chrono,
            ninthEngine = relVal,
            tenthEngine = entropy
        )

        assertTrue(deca.isDecaConfluence)
        assertTrue(deca.isNonaConfluence)
        assertEquals(10, deca.agreementCount)
        assertEquals(10, deca.totalEngines)
        assertEquals(7, deca.familyCount)
        assertEquals(7, deca.totalFamilies)
        assertEquals(100, deca.weightedConfidencePct)
        assertEquals(100, deca.calibratedEdgeScore)
        assertFalse(deca.sameFamilyDampened)
        assertEquals(ConfluenceStatus.CONFLUENCE_BUY, deca.status)
        assertTrue(deca.summary.contains("10/10"))

        val verdict = BasisCalibrator.buildSimpleVerdict(
            EngineSnapshot(
                activeSignal = zf,
                apexSignal = apex,
                stratSignal = strat,
                pulseSignal = pulse,
                macroSignal = macro,
                spectraSignal = spectra,
                vortexSignal = vortex,
                chronoSignal = chrono,
                relValSignal = relVal,
                entropySignal = entropy,
                confluence = deca,
                globalSafety = GlobalSafetyCheck(true, null)
            )
        )
        assertEquals(SimpleActionVerdict.DECA_BUY, verdict.verdict)
        assertTrue(verdict.checklistSummary.contains("ENT:BUY"))
    }
}
