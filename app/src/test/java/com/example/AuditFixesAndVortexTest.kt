package com.example

import com.example.core.AdaptiveWeightTracker
import com.example.core.ApexDirection
import com.example.core.ApexQuantSignal
import com.example.core.BadTickFilter
import com.example.core.BasisCalibrator
import com.example.core.Candle
import com.example.core.ConfluenceStatus
import com.example.core.CsvSanitizer
import com.example.core.DualEngineConfluence
import com.example.core.EngineSnapshot
import com.example.core.FeedSource
import com.example.core.GlobalSafetyCheck
import com.example.core.LiveQuote
import com.example.core.MacroEngineSignal
import com.example.core.MacroIntermarketEngine
import com.example.core.MacroSnapshot
import com.example.core.MarketRegime
import com.example.core.MarketSession
import com.example.core.OutcomeAccounting
import com.example.core.PersistedRuntimeState
import com.example.core.PlaybookType
import com.example.core.PulseVolSignal
import com.example.core.RuntimeStateCodec
import com.example.core.ShadowPositionRecord
import com.example.core.SignalAutoResolver
import com.example.core.SignalDirection
import com.example.core.SignalStatus
import com.example.core.SimpleActionVerdict
import com.example.core.SmtDivergenceState
import com.example.core.SpectraQuantSignal
import com.example.core.StratStructSignal
import com.example.core.TradingSignal
import com.example.core.VortexMicroEngine
import com.example.core.ZfCoreEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuditFixesAndVortexTest {

    private fun sampleSignal(
        key: String = "SIG-1",
        dir: SignalDirection = SignalDirection.SELL,
        entry: Double = 3600.0,
        sl: Double = 3606.0,
        tp1: Double = 3591.0,
        lots: Double = 0.05,
        status: SignalStatus = SignalStatus.EXECUTED,
        spread: Double = 0.50,
        tsMs: Long = 1_766_400_000_000L
    ) = TradingSignal(
        idempotencyKey = key,
        timestampMs = tsMs,
        expiresAtMs = tsMs + 30 * 60_000L,
        playbook = PlaybookType.A_TREND,
        direction = dir,
        entryPrice = entry,
        stopLoss = sl,
        tp1Price = tp1,
        tp2Price = if (dir == SignalDirection.BUY) entry + 18.0 else entry - 18.0,
        netRr = 1.50,
        grossRr = 1.60,
        suggestedLots = lots,
        riskPctUsed = 1.0,
        atrM15 = 3.5,
        spreadAtSignal = spread,
        sRawAtSignal = 1.0,
        sNormAtSignal = 0.7,
        regime = MarketRegime.TRENDING,
        session = MarketSession.LONDON_KILLZONE,
        htfBias = "BEARISH",
        smtState = SmtDivergenceState.NONE,
        status = status,
        rationale = "Audit test"
    )

    private fun sampleQuote(mid: Double, spread: Double = 0.30, receivedAtMs: Long = 1_766_400_100_000L) =
        LiveQuote(
            source = FeedSource.SWISSQUOTE_BBO,
            bid = mid - spread / 2.0,
            ask = mid + spread / 2.0,
            mid = mid,
            spreadPrice = spread,
            quoteTimestampMs = receivedAtMs,
            receivedAtMs = receivedAtMs,
            latencyMs = 40L
        )

    @Test
    fun outcomeAccounting_reversesPnlOnEditAndGuardsZeroLotAndStreak() {
        // First mark LOSS (-1R on $1000 entry equity at 1% => -$10)
        val loss1 = OutcomeAccounting.computeDelta(
            previousStatus = SignalStatus.EXECUTED,
            previousAppliedPnlUsd = 0.0,
            newStatus = SignalStatus.LOSS,
            newRealizedR = -1.0,
            riskPctUsed = 1.0,
            suggestedLots = 0.05,
            entryEquityUsd = 1000.0,
            currentConsecutiveLosses = 1
        )
        assertFalse(loss1.skippedZeroLot)
        assertEquals(-10.0, loss1.pnlDeltaUsd, 1e-6)
        assertEquals(-10.0, loss1.newAppliedPnlUsd, 1e-6)
        assertEquals(2, loss1.nextConsecutiveLosses)

        // Edit same LOSS -> WIN (+1.5R => +$15; delta = +$25, streak reset to 0)
        val editedWin = OutcomeAccounting.computeDelta(
            previousStatus = SignalStatus.LOSS,
            previousAppliedPnlUsd = loss1.newAppliedPnlUsd,
            newStatus = SignalStatus.WIN,
            newRealizedR = 1.5,
            riskPctUsed = 1.0,
            suggestedLots = 0.05,
            entryEquityUsd = 1000.0,
            currentConsecutiveLosses = loss1.nextConsecutiveLosses
        )
        assertEquals(25.0, editedWin.pnlDeltaUsd, 1e-6)
        assertEquals(15.0, editedWin.newAppliedPnlUsd, 1e-6)
        assertEquals(0, editedWin.nextConsecutiveLosses)

        // Re-saving same LOSS does not inflate consecutiveLosses
        val repeatLoss = OutcomeAccounting.computeDelta(
            previousStatus = SignalStatus.LOSS,
            previousAppliedPnlUsd = -10.0,
            newStatus = SignalStatus.LOSS,
            newRealizedR = -1.0,
            riskPctUsed = 1.0,
            suggestedLots = 0.05,
            entryEquityUsd = 1000.0,
            currentConsecutiveLosses = 2
        )
        assertEquals(0.0, repeatLoss.pnlDeltaUsd, 1e-6)
        assertEquals(2, repeatLoss.nextConsecutiveLosses)

        // Zero-lot signals never mutate equity or streak
        val zeroLot = OutcomeAccounting.computeDelta(
            previousStatus = SignalStatus.EXECUTED,
            previousAppliedPnlUsd = 0.0,
            newStatus = SignalStatus.LOSS,
            newRealizedR = -1.0,
            riskPctUsed = 1.0,
            suggestedLots = 0.0,
            entryEquityUsd = 1000.0,
            currentConsecutiveLosses = 1
        )
        assertTrue(zeroLot.skippedZeroLot)
        assertEquals(0.0, zeroLot.pnlDeltaUsd, 1e-6)
        assertEquals(1, zeroLot.nextConsecutiveLosses)
    }

    @Test
    fun badTickFilter_quarantinesIsolatedSpikeAndConfirmsBreakout() {
        val filter = BadTickFilter()
        val base = sampleQuote(3600.0, receivedAtMs = 1_000L)
        assertTrue(filter.evaluate(base, null, atrM5 = 2.0))

        // Isolated $20 spike (> 4.5 * 2.0 = 9.0) rejected even 500ms later
        val spike = sampleQuote(3620.0, receivedAtMs = 1_500L)
        assertFalse(filter.evaluate(spike, base, atrM5 = 2.0))

        // Reverts back to normal band => spike stays discarded
        val normal = sampleQuote(3601.0, receivedAtMs = 2_000L)
        assertTrue(filter.evaluate(normal, base, atrM5 = 2.0))

        // Real breakout: two consecutive quotes near 3622 accepted on second quote
        val b1 = sampleQuote(3622.0, receivedAtMs = 3_000L)
        val b2 = sampleQuote(3623.0, receivedAtMs = 4_000L)
        assertFalse(filter.evaluate(b1, normal, atrM5 = 2.0))
        assertTrue(filter.evaluate(b2, normal, atrM5 = 2.0))
    }

    @Test
    fun runtimeStateCodec_roundTripsMultiShadowAndMaps() {
        val state = PersistedRuntimeState(
            activeShadows = listOf(
                ShadowPositionRecord("K1", SignalDirection.BUY, 3600.0, 3594.0, 3609.0, setOf("ZF", "VORTEX"), false),
                ShadowPositionRecord("K2", SignalDirection.SELL, 3610.0, 3610.0, 3600.0, setOf("APEX", "VORTEX"), true)
            ),
            lastNotifiedConfluenceKey = "CONF-1",
            lastConfluenceAlertAtMs = 123456L,
            lastConfluenceAlertDir = SignalDirection.BUY,
            lastMilestoneTp1Key = "TP1-1",
            lastMilestoneSlKey = "SL-1",
            lastMilestoneBeKey = "BE-1",
            rollingSpreads = listOf(0.20, 0.25, 0.30),
            rangingZDrifts = listOf(1.1, 1.4, 1.8),
            entryEquityMap = mapOf("SIG-1" to 1250.0),
            appliedPnlMap = mapOf("SIG-1" to -12.5)
        )
        val encoded = RuntimeStateCodec.encode(state)
        val decoded = RuntimeStateCodec.decode(encoded)
        assertEquals(2, decoded.activeShadows.size)
        assertEquals(setOf("ZF", "VORTEX"), decoded.activeShadows[0].engines)
        assertTrue(decoded.activeShadows[1].movedToBe)
        assertEquals("CONF-1", decoded.lastNotifiedConfluenceKey)
        assertEquals(SignalDirection.BUY, decoded.lastConfluenceAlertDir)
        assertEquals(1250.0, decoded.entryEquityMap["SIG-1"]!!, 1e-6)
        assertEquals(-12.5, decoded.appliedPnlMap["SIG-1"]!!, 1e-6)
    }

    @Test
    fun csvSanitizer_neutralizesSpreadsheetFormulas() {
        assertEquals("'=SUM(A1:A2)", CsvSanitizer.escape("=SUM(A1:A2)"))
        assertEquals("'+cmd", CsvSanitizer.escape("+cmd"))
        assertEquals("'-100", CsvSanitizer.escape("-100"))
        assertEquals("'@foo", CsvSanitizer.escape("@foo"))
        assertEquals("\"'=1,2\"", CsvSanitizer.escape("=1,2"))
        assertEquals("NORMAL", CsvSanitizer.escape("NORMAL"))
    }

    @Test
    fun macroIntermarketEngine_returnsNeutralDxyVoteOnConflict() {
        val baseTs = 1_766_400_000_000L
        // Rising DXY candles => slopeVote = -1 (bearish XAU)
        val dxyRising = (0 until 10).map { i ->
            val p = 104.0 + i * 0.05
            Candle(baseTs + i * 900_000L, p, p + 0.02, p - 0.02, p + 0.01, 100.0)
        }
        // Negative day change => dayVote = +1 (bullish XAU) -> conflict must yield 0!
        val macro = MacroSnapshot(
            dxyPrice = 104.5,
            dxyChangePct = -0.35,
            dxyCandles = dxyRising,
            updatedAtMs = baseTs
        )
        val res = MacroIntermarketEngine.evaluate(
            nowMs = baseTs,
            macro = macro,
            quote = sampleQuote(3600.0, receivedAtMs = baseTs),
            atrM5 = 2.0,
            session = MarketSession.LONDON_KILLZONE
        )
        val dxyFactor = res.factors.first { it.id == "dxy" }
        assertEquals(0, dxyFactor.vote)
    }

    @Test
    fun smtDivergence_alignsByTimestampBuckets() {
        val baseTs = 1_766_400_000_000L
        val xau = (0 until 30).map { i ->
            val c = 3600.0 + i * 0.8
            Candle(baseTs + i * 900_000L, c, c + 1.0, c - 1.0, c, 100.0)
        }
        // Completely disjoint timestamps => must return NONE (no false divergence)
        val dxyDisjoint = (0 until 30).map { i ->
            val c = 105.0 - i * 0.05
            Candle(baseTs + 100_000_000L + i * 900_000L, c, c + 0.1, c - 0.1, c, 100.0)
        }
        assertEquals(SmtDivergenceState.UNAVAILABLE, ZfCoreEngine.computeSmtDivergence(xau, dxyDisjoint))
    }

    @Test
    fun signalAutoResolver_symmetricSellCatchUpSkipsStaleQuoteAndDeductsTimeStopCost() {
        val ts = 1_766_400_000_000L
        val sig = sampleSignal(dir = SignalDirection.SELL, entry = 3600.0, sl = 3606.0, tp1 = 3591.0, spread = 0.80, tsMs = ts)
        // High = 3605.40 < SL 3606.0: symmetric mid-basis candle check must NOT double-charge spread to falsely trigger SL
        val barBelowSl = Candle(ts + 900_000L, 3603.0, 3605.40, 3602.0, 3604.0, 100.0)
        val resNoSl = SignalAutoResolver.evaluateSignal(
            signal = sig,
            quote = null,
            candlesM15AfterSignal = listOf(barBelowSl),
            nowMs = ts + 1_800_000L,
            alreadyMovedToBe = false,
            costPerOzUsd = 0.80
        )
        assertEquals(null, resNoSl)

        // Bar high = 3606.10 >= SL 3606.0 => must trigger LOSS with full costR deducted once
        val barHitSl = Candle(ts + 900_000L, 3603.0, 3606.10, 3602.0, 3604.0, 100.0)
        val resSl = SignalAutoResolver.evaluateSignal(
            signal = sig,
            quote = null,
            candlesM15AfterSignal = listOf(barHitSl),
            nowMs = ts + 1_800_000L,
            alreadyMovedToBe = false,
            costPerOzUsd = 0.80
        )
        assertNotNull(resSl)
        assertEquals(SignalStatus.LOSS, resSl!!.newStatus)

        // Stale quote (> 20s old) must be ignored
        val staleQuote = sampleQuote(mid = 3610.0, receivedAtMs = ts)
        val resStale = SignalAutoResolver.evaluateSignal(
            signal = sig,
            quote = staleQuote,
            candlesM15AfterSignal = emptyList(),
            nowMs = ts + 60_000L,
            alreadyMovedToBe = false,
            costPerOzUsd = 0.80
        )
        assertEquals(null, resStale)

        // Time-stop deducts costR
        val freshQuoteAtEntry = sampleQuote(mid = 3600.0, spread = 0.40, receivedAtMs = ts + 5 * 3_600_000L)
        val resTs = SignalAutoResolver.evaluateSignal(
            signal = sig,
            quote = freshQuoteAtEntry,
            candlesM15AfterSignal = emptyList(),
            nowMs = ts + 5 * 3_600_000L,
            alreadyMovedToBe = false,
            costPerOzUsd = 0.60
        )
        assertNotNull(resTs)
        assertEquals(SignalStatus.TIME_STOP, resTs!!.newStatus)
        assertTrue(resTs.realizedR < 0.0)
    }

    @Test
    fun vortexMicroEngine_isFastBoundedAndProducesFiveUniqueFactors() {
        val baseTs = 1_766_400_000_000L
        val m15 = (0 until 60).map { i ->
            val o = 3580.0 + i * 0.75 + sin(i * 0.35) * 0.8
            val c = o + 0.65
            Candle(baseTs + i * 900_000L, o, maxOf(o, c) + 0.5, minOf(o, c) - 0.5, c, 120.0 + i * 5.0)
        }
        val q = sampleQuote(m15.last().close, spread = 0.25, receivedAtMs = baseTs + 60 * 900_000L)
        val startNs = System.nanoTime()
        val sig = VortexMicroEngine.evaluate(q.receivedAtMs, q, m15, extraCostPerOzUsd = 0.27)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0

        assertNotNull(sig)
        sig!!
        assertEquals(5, sig.factors.size)
        assertEquals(listOf("vr4", "psar", "mfi14", "ob", "poc"), sig.factors.map { it.id })
        assertTrue("VORTEX-M should stay ultra-fast (<50ms in JVM), got ${elapsedMs}ms", elapsedMs < 50.0)
        assertTrue(AdaptiveWeightTracker.ENGINE_IDS.contains("VORTEX"))
    }

    @Test
    fun dualEngineConfluence_detectsHeptaSevenOfSevenAndVerdict() {
        val ts = 1_766_400_000_000L
        val zf = sampleSignal(key = "ZF-H", dir = SignalDirection.BUY, entry = 3600.0, sl = 3594.0, tp1 = 3610.0, tsMs = ts)
        val apex = ApexQuantSignal(
            idempotencyKey = "APX-H",
            timestampMs = ts,
            direction = ApexDirection.BUY,
            convictionPct = 80,
            entryPrice = 3600.0,
            stopLoss = 3594.0,
            tp1Price = 3610.0,
            tp2Price = 3618.0,
            netRr = 1.6,
            supertrendM15Bull = true,
            supertrendH1Bull = true,
            hmaSlope = 0.5,
            linRegSlope = 0.4,
            linRegR2 = 0.85,
            donchianPosPct = 78.0,
            clvOrderflowImbalance = 0.45,
            factors = emptyList(),
            summary = "APX",
            isActionable = true
        )
        val strat = StratStructSignal(
            idempotencyKey = "STR-H",
            timestampMs = ts,
            direction = ApexDirection.BUY,
            convictionPct = 78,
            entryPrice = 3600.0,
            stopLoss = 3594.0,
            tp1Price = 3610.0,
            tp2Price = 3618.0,
            netRr = 1.6,
            structureState = "BOS",
            ichimokuState = "BULL",
            macdHistogram = 0.6,
            stochK = 55.0,
            stochD = 48.0,
            h1StructureState = "BULL",
            factors = emptyList(),
            summary = "STR",
            isActionable = true
        )
        val pulse = PulseVolSignal(
            idempotencyKey = "PLS-H",
            timestampMs = ts,
            direction = ApexDirection.BUY,
            convictionPct = 76,
            entryPrice = 3600.0,
            stopLoss = 3594.0,
            tp1Price = 3610.0,
            tp2Price = 3618.0,
            netRr = 1.6,
            squeezeState = "SQZ",
            fvgState = "FVG",
            rocPct = 0.25,
            impulseRatio = 1.3,
            h1ExpansionState = "EXPANSION",
            factors = emptyList(),
            summary = "PLS",
            isActionable = true
        )
        val macro = MacroEngineSignal(
            idempotencyKey = "MAC-H",
            timestampMs = ts,
            direction = ApexDirection.BUY,
            convictionPct = 72,
            dxyVote = 1,
            yieldVote = 1,
            silverVote = 1,
            smtVote = 0,
            factors = emptyList(),
            summary = "MAC",
            isActionable = true,
            isLiquidityHealthy = true
        )
        val spectra = SpectraQuantSignal("SPC-H", ts, ApexDirection.BUY, 74, 3600.0, 3594.0, 3610.0, 3618.0, 1.6, 80.0, 110.0, 0.9, "ABOVE", "M5 BULL", emptyList(), "SPC", true)
        val vortex = VortexMicroEngine.evaluate(
            nowMs = ts,
            quote = sampleQuote(3600.0, receivedAtMs = ts),
            candlesM15 = (0 until 45).map { i ->
                val o = 3560.0 + i * 0.9
                Candle(ts + i * 900_000L, o, o + 1.2, o - 0.3, o + 0.85, 120.0 + i * 6.0)
            }
        )!!.copy(
            idempotencyKey = "VTX-H",
            direction = ApexDirection.BUY,
            convictionPct = 82,
            entryPrice = 3600.0,
            stopLoss = 3594.0,
            tp1Price = 3610.0,
            isActionable = true
        )

        val conf = DualEngineConfluence.compare(
            mainSignal = zf,
            mainHtfBias = "BULLISH",
            companion = apex,
            thirdEngine = strat,
            fourthEngine = pulse,
            fifthEngine = macro,
            regime = MarketRegime.TRENDING,
            sixthEngine = spectra,
            seventhEngine = vortex
        )
        assertTrue(conf.isHeptaConfluence)
        assertEquals(7, conf.agreementCount)
        assertEquals(7, conf.totalEngines)
        assertEquals(ConfluenceStatus.CONFLUENCE_BUY, conf.status)

        val snap = EngineSnapshot(
            activeSignal = zf,
            apexSignal = apex,
            stratSignal = strat,
            pulseSignal = pulse,
            macroSignal = macro,
            spectraSignal = spectra,
            vortexSignal = vortex,
            confluence = conf,
            globalSafety = GlobalSafetyCheck(true, null)
        )
        val card = BasisCalibrator.buildSimpleVerdict(snap)
        assertEquals(SimpleActionVerdict.HEPTA_BUY, card.verdict)
        assertTrue(card.checklistSummary.contains("VTX:BUY"))
    }
}
