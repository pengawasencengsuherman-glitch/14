package com.example.core

import com.example.data.PaxgWebSocketStream
import com.example.data.ai.GeminiAiAnalyst
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class SpeedAndBrainUpgradeTest {

    @Test
    fun paxgWebSocket_ingestsValidTicksAndDetectsSurgeBuyAndSell() {
        val stream = PaxgWebSocketStream()
        val t0 = 1_700_000_000_000L

        // Reject malformed or out-of-range ticks
        assertFalse(stream.ingestBookTickerJson("{bad", t0))
        assertFalse(stream.ingestBookTickerJson("""{"b":"100.0","a":"101.0"}""", t0))
        assertFalse(stream.ingestBookTickerJson("""{"b":"3100.0","a":"3099.0"}""", t0))

        // Simulate rapid upward burst (>=$1.60 in <=10s with >=1.2 ticks/s)
        for (i in 0..7) {
            val px = 3100.0 + i * 0.35
            val ok = stream.ingestBookTickerJson("""{"b":"$px","a":"${px + 0.2}"}""", t0 + i * 500L)
            assertTrue(ok)
        }
        val buySnap = stream.snapshot(t0 + 3_600L)
        assertTrue(buySnap.isConnected)
        assertEquals("SURGE BUY", buySnap.burstLabel)
        assertTrue(buySnap.isBurstActive)
        assertTrue(buySnap.delta10sUsd >= 1.60)

        // Simulate downward burst in fresh stream
        val sellStream = PaxgWebSocketStream()
        for (i in 0..7) {
            val px = 3120.0 - i * 0.40
            assertTrue(sellStream.ingestBookTickerJson("""{"b":"$px","a":"${px + 0.2}"}""", t0 + i * 500L))
        }
        val sellSnap = sellStream.snapshot(t0 + 3_600L)
        assertEquals("SURGE SELL", sellSnap.burstLabel)
        assertTrue(sellSnap.isBurstActive)
        assertTrue(sellSnap.delta10sUsd <= -1.60)

        // Backward timestamp must be rejected
        val guardStream = PaxgWebSocketStream()
        assertTrue(guardStream.ingestBookTickerJson("""{"b":"3100.0","a":"3100.2"}""", t0 + 1_000L))
        assertFalse(guardStream.ingestBookTickerJson("""{"b":"3101.0","a":"3101.2"}""", t0 + 500L))
        // Isolated >3% spike inside 5s must be quarantined on first tick, accepted only if confirmed
        assertFalse(guardStream.ingestBookTickerJson("""{"b":"3250.0","a":"3250.2"}""", t0 + 1_500L))
        assertEquals(3100.1, guardStream.snapshot(t0 + 1_600L).lastMid ?: 0.0, 0.01)
        assertTrue(guardStream.ingestBookTickerJson("""{"b":"3251.0","a":"3251.2"}""", t0 + 2_000L))
        assertEquals(3251.1, guardStream.snapshot(t0 + 2_100L).lastMid ?: 0.0, 0.01)
    }

    @Test
    fun adaptiveRegimeBrain_recordsRoundtripsAndBoundsMultipliers() {
        var global = AdaptiveWeightTracker.emptyMap()
        var regimeStats = emptyMap<String, EnginePerfStat>()

        repeat(6) {
            global = AdaptiveWeightTracker.recordOutcome(global, setOf("APEX", "ZF"), 1.5)
            regimeStats = AdaptiveWeightTracker.recordRegimeOutcome(
                regimeStats,
                setOf("APEX", "ZF"),
                MarketRegime.TRENDING,
                1.5
            )
            regimeStats = AdaptiveWeightTracker.recordRegimeOutcome(
                regimeStats,
                setOf("APEX"),
                MarketRegime.RANGING,
                -1.0
            )
        }

        val multTrend = AdaptiveWeightTracker.regimeMultipliers(global, regimeStats, MarketRegime.TRENDING)
        val multRange = AdaptiveWeightTracker.regimeMultipliers(global, regimeStats, MarketRegime.RANGING)

        assertTrue((multTrend["APEX"] ?: 0.0) in 0.50..1.55)
        assertTrue((multRange["APEX"] ?: 0.0) in 0.50..1.55)
        assertTrue((multTrend["APEX"] ?: 0.0) > (multRange["APEX"] ?: 0.0))

        val encoded = AdaptiveWeightTracker.serializeRegimeStats(regimeStats)
        val decoded = AdaptiveWeightTracker.deserializeRegimeStats(encoded)
        assertEquals(6, decoded["APEX_TRENDING"]?.wins)
        assertEquals(6, decoded["APEX_RANGING"]?.losses)

        val summary = AdaptiveWeightTracker.formatBrainSummary(global, regimeStats, MarketRegime.TRENDING)
        assertTrue(summary.contains("Rezim"))
    }

    @Test
    fun metaSetupQuality_boostsAlignedAndPenalizesOpposedExtremeStress() {
        val bullTape = FastTapeSnapshot(isConnected = true, delta10sUsd = 1.8, ticksPerSec = 2.0, burstLabel = "SURGE BUY", isBurstActive = true)
        val bearTape = FastTapeSnapshot(isConnected = true, delta10sUsd = -1.9, ticksPerSec = 2.0, burstLabel = "SURGE SELL", isBurstActive = true)

        val (strongPct, strongNote) = AdaptiveWeightTracker.metaSetupQuality(
            direction = SignalDirection.BUY,
            votesAligned = 6,
            activeRegime = MarketRegime.TRENDING,
            stressTier = StressTier.NORMAL,
            fastTape = bullTape
        )
        val (weakPct, weakNote) = AdaptiveWeightTracker.metaSetupQuality(
            direction = SignalDirection.BUY,
            votesAligned = 1,
            activeRegime = MarketRegime.CHOPPY,
            stressTier = StressTier.FRACTURE,
            fastTape = bearTape
        )

        assertTrue(strongPct in 5..95)
        assertTrue(weakPct in 5..95)
        assertTrue(strongPct > weakPct + 30)
        assertTrue(strongNote.contains("Tape searah"))
        assertTrue(weakNote.contains("Tape melawan"))

        val (idlePct, idleNote) = AdaptiveWeightTracker.metaSetupQuality(
            direction = null,
            votesAligned = 0,
            activeRegime = MarketRegime.RANGING,
            stressTier = StressTier.NORMAL,
            fastTape = FastTapeSnapshot()
        )
        assertEquals(0, idlePct)
        assertTrue(idleNote.contains("menunggu"))
    }

    @Test
    fun geminiAnalyst_promptBuildersContainRealMetricsWithoutErrors() {
        val analyst = GeminiAiAnalyst()
        val snap = EngineSnapshot(
            quote = LiveQuote(
                bid = 3100.50,
                ask = 3100.75,
                quoteTimestampMs = 1_700_000_000_000L,
                receivedAtMs = 1_700_000_000_000L,
                source = FeedSource.SWISSQUOTE_BBO
            ),
            fastTape = FastTapeSnapshot(isConnected = true, delta10sUsd = 1.25, ticksPerSec = 1.8, burstLabel = "DORONG NAIK"),
            metaQualityPct = 67,
            metaQualityNote = "Meta-Skor 67% (LAYAK)",
            researchConsensusLabel = "V3 EWMAC-C BUY"
        )
        val macroPrompt = analyst.buildMacroPrompt(snap)
        val explainPrompt = analyst.buildSignalExplanationPrompt(snap)
        val journalPrompt = analyst.buildJournalPrompt(SignalRecapSummary(period = RecapPeriod.DAYS_30))

        assertTrue(macroPrompt.contains("3100.50"))
        assertTrue(explainPrompt.contains("DORONG NAIK"))
        assertTrue(explainPrompt.contains("V3 EWMAC-C BUY"))
        assertTrue(journalPrompt.contains("30"))
    }
}
