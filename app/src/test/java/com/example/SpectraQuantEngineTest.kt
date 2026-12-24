package com.example

import com.example.core.ApexDirection
import com.example.core.ApexQuantSignal
import com.example.core.BasisCalibrator
import com.example.core.Candle
import com.example.core.ConfluenceStatus
import com.example.core.DualEngineConfluence
import com.example.core.EngineSnapshot
import com.example.core.FeedSource
import com.example.core.GlobalSafetyCheck
import com.example.core.KeyPriceLevels
import com.example.core.LiveQuote
import com.example.core.MacroEngineSignal
import com.example.core.MarketRegime
import com.example.core.MarketSession
import com.example.core.PlaybookType
import com.example.core.PulseVolSignal
import com.example.core.SignalDirection
import com.example.core.SignalStatus
import com.example.core.SimpleActionVerdict
import com.example.core.SmtDivergenceState
import com.example.core.SpectraQuantEngine
import com.example.core.SpectraQuantSignal
import com.example.core.StratStructSignal
import com.example.core.TradingSignal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectraQuantEngineTest {

    private val baseTs = 1_778_544_000_000L

    private fun buildTrendCandles(
        count: Int,
        stepMs: Long,
        startPrice: Double,
        slopePerBar: Double,
        barRange: Double = 4.0,
        startTs: Long = baseTs
    ): List<Candle> {
        val list = ArrayList<Candle>(count)
        var price = startPrice
        for (i in 0 until count) {
            val open = price
            val close = price + slopePerBar
            val high = maxOf(open, close) + barRange * 0.25
            val low = minOf(open, close) - barRange * 0.25
            list.add(
                Candle(
                    timestampMs = startTs + i * stepMs,
                    open = open,
                    high = high,
                    low = low,
                    close = close,
                    volume = 120.0 + (i % 5) * 10.0
                )
            )
            price = close
        }
        return list
    }

    private fun quoteAt(price: Double, spread: Double = 0.25, ts: Long = baseTs + 99 * 900_000L): LiveQuote =
        LiveQuote(
            bid = price - spread / 2.0,
            ask = price + spread / 2.0,
            mid = price,
            spreadPrice = spread,
            quoteTimestampMs = ts,
            receivedAtMs = ts,
            source = FeedSource.SWISSQUOTE_BBO,
            spreadProfile = "prime",
            latencyMs = 45L,
            isEstimatedSpread = false
        )

    @Test
    fun evaluateDetectsBullishTrendAsActionableBuy() {
        val m15 = buildTrendCandles(count = 40, stepMs = 15L * 60_000L, startPrice = 3580.0, slopePerBar = 0.85, barRange = 4.0)
        val h1 = buildTrendCandles(count = 30, stepMs = 60L * 60_000L, startPrice = 3550.0, slopePerBar = 1.6, barRange = 8.0)
        val m5StartTs = m15.last().timestampMs - 29L * 5L * 60_000L
        val m5 = buildTrendCandles(count = 30, stepMs = 5L * 60_000L, startPrice = 3602.0, slopePerBar = 0.45, barRange = 2.0, startTs = m5StartTs)
        val lastPrice = m15.last().close
        val keyLevels = KeyPriceLevels(
            prevDayHigh = 3605.0,
            prevDayLow = 3575.0,
            asianHigh = 3598.0,
            asianLow = 3582.0
        )

        val signal = SpectraQuantEngine.evaluate(
            nowMs = m15.last().timestampMs,
            quote = quoteAt(lastPrice, ts = m15.last().timestampMs),
            candlesM15 = m15,
            candlesH1 = h1,
            candlesM5 = m5,
            keyLevels = keyLevels
        )

        assertNotNull(signal)
        signal!!
        assertEquals(ApexDirection.BUY, signal.direction)
        assertTrue("Expected actionable BUY, got ${signal.convictionPct}% / ${signal.summary}", signal.isActionable)
        assertTrue(signal.convictionPct >= SpectraQuantEngine.ACTIONABLE_CONVICTION_THRESHOLD)
        assertTrue(signal.stopLoss < signal.entryPrice)
        assertTrue(signal.tp1Price > signal.entryPrice)
        assertEquals("M5 BULL", signal.m5MicroState)
    }

    @Test
    fun evaluateDetectsBearishTrendAsActionableSell() {
        val m15 = buildTrendCandles(count = 40, stepMs = 15L * 60_000L, startPrice = 3640.0, slopePerBar = -0.85, barRange = 4.0)
        val h1 = buildTrendCandles(count = 30, stepMs = 60L * 60_000L, startPrice = 3670.0, slopePerBar = -1.6, barRange = 8.0)
        val m5StartTs = m15.last().timestampMs - 29L * 5L * 60_000L
        val m5 = buildTrendCandles(count = 30, stepMs = 5L * 60_000L, startPrice = 3618.0, slopePerBar = -0.45, barRange = 2.0, startTs = m5StartTs)
        val lastPrice = m15.last().close
        val keyLevels = KeyPriceLevels(
            prevDayHigh = 3645.0,
            prevDayLow = 3615.0,
            asianHigh = 3638.0,
            asianLow = 3622.0
        )

        val signal = SpectraQuantEngine.evaluate(
            nowMs = m15.last().timestampMs,
            quote = quoteAt(lastPrice, ts = m15.last().timestampMs),
            candlesM15 = m15,
            candlesH1 = h1,
            candlesM5 = m5,
            keyLevels = keyLevels
        )

        assertNotNull(signal)
        signal!!
        assertEquals(ApexDirection.SELL, signal.direction)
        assertTrue("Expected actionable SELL, got ${signal.convictionPct}% / ${signal.summary}", signal.isActionable)
        assertTrue(signal.convictionPct >= SpectraQuantEngine.ACTIONABLE_CONVICTION_THRESHOLD)
        assertTrue(signal.stopLoss > signal.entryPrice)
        assertTrue(signal.tp1Price < signal.entryPrice)
        assertEquals("M5 BEAR", signal.m5MicroState)
    }

    @Test
    fun evaluateFallsBackToM15MicroVelocityWhenM5IsMissing() {
        val m15Bull = buildTrendCandles(count = 40, stepMs = 15L * 60_000L, startPrice = 3580.0, slopePerBar = 0.85, barRange = 4.0)
        val h1Bull = buildTrendCandles(count = 30, stepMs = 60L * 60_000L, startPrice = 3550.0, slopePerBar = 1.6, barRange = 8.0)

        val signal = SpectraQuantEngine.evaluate(
            nowMs = m15Bull.last().timestampMs,
            quote = quoteAt(m15Bull.last().close, ts = m15Bull.last().timestampMs),
            candlesM15 = m15Bull,
            candlesH1 = h1Bull,
            candlesM5 = emptyList()
        )

        assertNotNull(signal)
        signal!!
        assertEquals("MIKRO BULL", signal.m5MicroState)
        assertEquals(5, signal.factors.size)
        assertTrue(signal.factors.last().readout.contains("M15"))
    }

    @Test
    fun hexaConfluenceSixOfSixProducesHexaBuyVerdict() {
        val ts = baseTs + 40L * 900_000L
        val zf = TradingSignal(
            idempotencyKey = "ZF-B-1",
            timestampMs = ts,
            expiresAtMs = ts + 3_600_000L,
            playbook = PlaybookType.A_TREND,
            direction = SignalDirection.BUY,
            entryPrice = 3604.48,
            stopLoss = 3598.48,
            tp1Price = 3614.98,
            tp2Price = 3621.48,
            netRr = 1.70,
            grossRr = 1.75,
            suggestedLots = 0.05,
            riskPctUsed = 0.5,
            atrM15 = 4.0,
            spreadAtSignal = 0.25,
            sRawAtSignal = 0.8,
            sNormAtSignal = 0.4,
            regime = MarketRegime.TRENDING,
            session = MarketSession.LONDON_KILLZONE,
            htfBias = "BULLISH",
            smtState = SmtDivergenceState.NONE,
            status = SignalStatus.ACTIVE,
            rationale = "Trend pullback"
        )
        val apex = ApexQuantSignal(
            idempotencyKey = "APX-B-1",
            timestampMs = ts,
            direction = ApexDirection.BUY,
            convictionPct = 82,
            entryPrice = 3604.48,
            stopLoss = 3598.48,
            tp1Price = 3614.98,
            tp2Price = 3621.48,
            netRr = 1.70,
            supertrendM15Bull = true,
            supertrendH1Bull = true,
            hmaSlope = 0.5,
            linRegSlope = 0.4,
            linRegR2 = 0.85,
            donchianPosPct = 78.0,
            clvOrderflowImbalance = 0.45,
            factors = emptyList(),
            summary = "APEX-Q BUY",
            isActionable = true
        )
        val strat = StratStructSignal(
            idempotencyKey = "STR-B-1",
            timestampMs = ts,
            direction = ApexDirection.BUY,
            convictionPct = 76,
            entryPrice = 3604.48,
            stopLoss = 3598.48,
            tp1Price = 3614.98,
            tp2Price = 3621.48,
            netRr = 1.70,
            structureState = "BOS UP",
            ichimokuState = "ABOVE",
            macdHistogram = 0.6,
            stochK = 55.0,
            stochD = 48.0,
            h1StructureState = "BULL",
            factors = emptyList(),
            summary = "STRAT-X BUY",
            isActionable = true
        )
        val pulse = PulseVolSignal(
            idempotencyKey = "PLS-B-1",
            timestampMs = ts,
            direction = ApexDirection.BUY,
            convictionPct = 74,
            entryPrice = 3604.48,
            stopLoss = 3598.48,
            tp1Price = 3614.98,
            tp2Price = 3621.48,
            netRr = 1.70,
            squeezeState = "RELEASE",
            fvgState = "BULL FVG",
            rocPct = 0.25,
            impulseRatio = 1.3,
            h1ExpansionState = "EXPANSION",
            factors = emptyList(),
            summary = "PULSE-V BUY",
            isActionable = true
        )
        val macro = MacroEngineSignal(
            idempotencyKey = "MAC-B-1",
            timestampMs = ts,
            direction = ApexDirection.BUY,
            convictionPct = 72,
            dxyVote = 1,
            yieldVote = 1,
            silverVote = 1,
            smtVote = 0,
            factors = emptyList(),
            summary = "MACRO-X BUY: DXY dan US10Y melemah.",
            isActionable = true,
            isLiquidityHealthy = true
        )
        val spectra = SpectraQuantSignal(
            idempotencyKey = "SPC-B-1",
            timestampMs = ts,
            direction = ApexDirection.BUY,
            convictionPct = 80,
            entryPrice = 3604.48,
            stopLoss = 3598.48,
            tp1Price = 3614.98,
            tp2Price = 3621.48,
            netRr = 1.70,
            aroonOsc = 88.0,
            cci20 = 112.0,
            fisherValue = 0.85,
            pivotBiasLabel = "TERIMA ATAS",
            m5MicroState = "M5 BULL",
            factors = emptyList(),
            summary = "SPECTRA-Z BUY",
            isActionable = true
        )

        val confluence = DualEngineConfluence.compare(
            mainSignal = zf,
            mainHtfBias = "BULLISH",
            companion = apex,
            thirdEngine = strat,
            fourthEngine = pulse,
            fifthEngine = macro,
            regime = MarketRegime.TRENDING,
            sixthEngine = spectra
        )

        assertTrue(confluence.isHexaConfluence)
        assertEquals(6, confluence.agreementCount)
        assertEquals(6, confluence.totalEngines)
        assertEquals(ConfluenceStatus.CONFLUENCE_BUY, confluence.status)

        val snapshot = EngineSnapshot(
            activeSignal = zf,
            apexSignal = apex,
            stratSignal = strat,
            pulseSignal = pulse,
            macroSignal = macro,
            spectraSignal = spectra,
            confluence = confluence,
            globalSafety = GlobalSafetyCheck(true, null)
        )
        val simpleCard = BasisCalibrator.buildSimpleVerdict(snapshot)
        assertEquals(SimpleActionVerdict.HEXA_BUY, simpleCard.verdict)
        assertTrue(simpleCard.checklistSummary.contains("SPC:BUY"))
    }
}
