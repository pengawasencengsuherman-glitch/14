package com.example

import com.example.core.AdaptiveWeightTracker
import com.example.core.BackupPayload
import com.example.core.BackupSerializer
import com.example.core.BasisCalibrator
import com.example.core.Candle
import com.example.core.FeedSource
import com.example.core.LiveQuote
import com.example.core.MarketRegime
import com.example.core.MarketSession
import com.example.core.PlaybookType
import com.example.core.SignalCopyFormatter
import com.example.core.SignalDirection
import com.example.core.SignalStatus
import com.example.core.SimpleActionVerdict
import com.example.core.SmtDivergenceState
import com.example.core.TradingSignal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CalibrationV42Test {

    @Test
    fun basisCalibrator_flagsAnomalyWhenOffsetExceedsLimit() {
        val candles = listOf(
            Candle(1_000L, 3400.0, 3405.0, 3395.0, 3400.0, 100.0),
            Candle(2_000L, 3400.0, 3408.0, 3398.0, 3402.0, 120.0)
        )
        val spotQuote = LiveQuote(
            bid = 3604.80,
            ask = 3605.20,
            quoteTimestampMs = 3_000L,
            receivedAtMs = 3_040L,
            source = FeedSource.SWISSQUOTE_BBO,
            latencyMs = 40L
        )
        val res = BasisCalibrator.alignToSpot(candles, spotQuote, maxReasonableOffsetUsd = 150.0)
        assertFalse(res.wasApplied)
        assertTrue(res.wasSkippedAnomaly)
        assertEquals(0.0, res.offsetUsd, 1e-6)
        assertEquals(203.0, res.rawOffsetUsd, 1e-6)

        val normalSpot = spotQuote.copy(bid = 3421.80, ask = 3422.20, mid = 3422.0)
        val ok = BasisCalibrator.alignToSpot(candles, normalSpot, maxReasonableOffsetUsd = 150.0)
        assertTrue(ok.wasApplied)
        assertFalse(ok.wasSkippedAnomaly)
        assertEquals(20.0, ok.offsetUsd, 1e-6)
        assertEquals(3422.0, ok.candles.last().close, 1e-6)
    }

    @Test
    fun simpleActionVerdict_usesTenEngineLabelsConsistently() {
        assertTrue(SimpleActionVerdict.DECA_BUY.headline.contains("10/10"))
        assertTrue(SimpleActionVerdict.NONA_BUY.headline.contains("9/10"))
        assertTrue(SimpleActionVerdict.NONA_SELL.badge.contains("9/10"))
        assertTrue(SimpleActionVerdict.OCTA_BUY.headline.contains("8/10"))
        assertTrue(SimpleActionVerdict.OCTA_SELL.badge.contains("8/10"))
        assertTrue(SimpleActionVerdict.HEPTA_BUY.headline.contains("7/10"))
        assertTrue(SimpleActionVerdict.HEPTA_SELL.badge.contains("7/10"))
        assertTrue(SimpleActionVerdict.HEXA_BUY.headline.contains("6/10"))
        assertTrue(SimpleActionVerdict.PENTA_BUY.headline.contains("5/10"))
        assertTrue(SimpleActionVerdict.PENTA_SELL.badge.contains("5/10"))
        assertTrue(SimpleActionVerdict.QUAD_BUY.headline.contains("4/10"))
        assertTrue(SimpleActionVerdict.QUAD_SELL.badge.contains("4/10"))
    }

    @Test
    fun signalCopyFormatter_appliesBrokerPriceOffsetAndClampsSafely() {
        val sig = TradingSignal(
            idempotencyKey = "CAL-1",
            timestampMs = 1_766_400_000_000L,
            expiresAtMs = 1_766_401_800_000L,
            playbook = PlaybookType.A_TREND,
            direction = SignalDirection.BUY,
            entryPrice = 3600.00,
            stopLoss = 3594.00,
            tp1Price = 3609.00,
            tp2Price = 3618.00,
            netRr = 1.50,
            grossRr = 1.60,
            suggestedLots = 0.05,
            riskPctUsed = 1.0,
            atrM15 = 3.5,
            spreadAtSignal = 0.25,
            sRawAtSignal = 1.0,
            sNormAtSignal = 0.7,
            regime = MarketRegime.TRENDING,
            session = MarketSession.LONDON_KILLZONE,
            htfBias = "BULLISH",
            smtState = SmtDivergenceState.NONE,
            status = SignalStatus.ACTIVE,
            rationale = "Test"
        )
        val unshifted = SignalCopyFormatter.formatSignal(sig, brokerPriceOffsetUsd = 0.0)
        assertTrue(unshifted.contains("Entry : 3600.00"))
        assertFalse(unshifted.contains("terkalibrasi"))

        val shifted = SignalCopyFormatter.formatSignal(sig, brokerPriceOffsetUsd = 1.25)
        assertTrue(shifted.contains("Entry : 3601.25"))
        assertTrue(shifted.contains("SL    : 3595.25"))
        assertTrue(shifted.contains("TP1   : 3610.25"))
        assertTrue(shifted.contains("TP2   : 3619.25"))
        assertTrue(shifted.contains("Broker: +1.25 USD (terkalibrasi)"))

        val clamped = SignalCopyFormatter.formatLevels(
            headline = "BUY MUTLAK (6/6)",
            entry = 3600.0,
            stopLoss = 3595.0,
            tp1 = 3608.0,
            brokerPriceOffsetUsd = 99.0
        )
        assertTrue(clamped.contains("Entry : 3605.00"))
        assertTrue(clamped.contains("Broker: +5.00 USD (terkalibrasi)"))
    }

    @Test
    fun backupSerializer_roundTripsBrokerPriceOffsetAndHexaAlertThreshold() {
        val payload = BackupPayload(
            equityUsd = 2500.0,
            baseRiskPct = 0.75,
            brokerSpreadOffsetUsd = 0.40,
            brokerPriceOffsetUsd = -1.30,
            minConfluenceAlerts = 6
        )
        val encoded = BackupSerializer.encode(payload)
        val decoded = BackupSerializer.decode(encoded)
        assertNotNull(decoded)
        decoded!!
        assertEquals(-1.30, decoded.brokerPriceOffsetUsd, 1e-6)
        assertEquals(6, decoded.minConfluenceAlerts)

        // Legacy unsigned backup without integritySha256 is intentionally rejected after security hardening
        val legacyJson = """{"app":"ZuhriXauV3","version":1,"signals":[],"minConfluenceAlerts":3}"""
        val legacyDecoded = BackupSerializer.decode(legacyJson)
        assertNull(legacyDecoded)
    }

    @Test
    fun adaptiveWeightTracker_bayesianShrinkageDampensSmallSampleNoise() {
        var small = AdaptiveWeightTracker.emptyMap()
        repeat(3) {
            small = AdaptiveWeightTracker.recordOutcome(small, setOf("SPECTRA"), realizedR = 1.5)
        }
        val smallMult = AdaptiveWeightTracker.multipliers(small)["SPECTRA"]!!

        var large = AdaptiveWeightTracker.emptyMap()
        repeat(18) {
            large = AdaptiveWeightTracker.recordOutcome(large, setOf("SPECTRA"), realizedR = 1.5)
        }
        val largeMult = AdaptiveWeightTracker.multipliers(large)["SPECTRA"]!!

        assertTrue("3 wins should modestly boost > 1.0", smallMult > 1.0)
        assertTrue("3 wins should stay restrained (< 1.25)", smallMult < 1.25)
        assertTrue("Larger consistent sample should earn higher multiplier", largeMult > smallMult)
        assertTrue("Multiplier remains bounded <= 1.45", largeMult <= 1.45)
    }
}
