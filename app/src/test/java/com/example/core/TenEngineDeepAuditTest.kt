package com.example.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.sin

class TenEngineDeepAuditTest {

    private fun primeWindowMs(): Long {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.set(2026, Calendar.MAY, 13, 13, 30, 0) // Wed 13:30 UTC (LDN-NY Overlap)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    private fun deadFlatCandles(count: Int, stepMs: Long, endMs: Long, basePrice: Double = 3000.0): List<Candle> {
        val start = endMs - (count + 1) * stepMs
        return List(count) { i ->
            val p = basePrice + (i * 0.01) // ultra-flat dead drift (~$0.05 range, ATR << $0.25)
            Candle(
                timestampMs = start + i * stepMs,
                open = p,
                high = p + 0.04,
                low = p - 0.02,
                close = p + 0.02,
                volume = 100.0
            )
        }
    }

    private fun trendingCandles(count: Int, stepMs: Long, endMs: Long, startPrice: Double = 2900.0): List<Candle> {
        val start = endMs - (count + 1) * stepMs
        var p = startPrice
        return List(count) { i ->
            val delta = 1.8 + 0.9 * sin(i * 0.25)
            val o = p
            val c = o + delta
            p = c
            Candle(
                timestampMs = start + i * stepMs,
                open = o,
                high = maxOf(o, c) + 0.7,
                low = minOf(o, c) - 0.4,
                close = c,
                volume = 500.0 + (i % 5) * 60.0
            )
        }
    }

    private fun quoteAt(mid: Double, spread: Double, nowMs: Long): LiveQuote = LiveQuote(
        bid = mid - spread / 2.0,
        ask = mid + spread / 2.0,
        mid = mid,
        spreadPrice = spread,
        quoteTimestampMs = nowMs,
        receivedAtMs = nowMs,
        source = FeedSource.SWISSQUOTE_BBO
    )

    @Test
    fun deadMarketFlatAtr_isBlockedAcrossAllPriceEngines() {
        val nowMs = primeWindowMs()
        val m15 = deadFlatCandles(80, 15L * 60_000L, nowMs)
        val h1 = deadFlatCandles(40, 60L * 60_000L, nowMs)
        val m5 = deadFlatCandles(60, 5L * 60_000L, nowMs)
        val quote = quoteAt(m15.last().close, spread = 0.25, nowMs = nowMs)
        val macro = MacroSnapshot(
            dxyPrice = 100.0,
            dxyChangePct = -0.8,
            xagPrice = 34.0,
            xagChangePct = 2.0,
            us10yYield = 4.0,
            us10yChangePct = -1.2,
            updatedAtMs = nowMs
        )

        val apex = ApexQuantEngine.evaluate(nowMs, quote, m15, h1)
        val strat = StratStructEngine.evaluate(nowMs, quote, m15, h1)
        val pulse = PulseVolEngine.evaluate(nowMs, quote, m15, h1)
        val spectra = SpectraQuantEngine.evaluate(nowMs, quote, m15, h1, m5)
        val vortex = VortexMicroEngine.evaluate(nowMs, quote, m15)
        val chrono = ChronoFixEngine.evaluate(nowMs, quote, m15)
        val relVal = RelValSpreadEngine.evaluate(nowMs, quote, m15, macro)
        val entropy = EntropyKalmanEngine.evaluate(nowMs, quote, m15)

        assertNotNull(apex)
        assertNotNull(strat)
        assertNotNull(pulse)
        assertNotNull(spectra)
        assertNotNull(vortex)
        assertNotNull(chrono)

        assertFalse("APEX-Q must block dead market", apex!!.isActionable)
        assertFalse("STRAT-X must block dead market", strat!!.isActionable)
        assertFalse("PULSE-V must block dead market", pulse!!.isActionable)
        assertFalse("SPECTRA-Z must block dead market", spectra!!.isActionable)
        assertFalse("VORTEX-M must block dead market", vortex!!.isActionable)
        assertFalse("CHRONO-F must block dead market", chrono!!.isActionable)
        assertFalse("RELVAL-G must block dead market", relVal.isActionable)
        assertFalse("ENTROPY-K must block dead market", entropy.isActionable)
    }

    @Test
    fun apexQuant_missingH1DoesNotDoubleCountM15Supertrend() {
        val nowMs = primeWindowMs()
        val m15 = trendingCandles(60, 15L * 60_000L, nowMs)
        val quote = quoteAt(m15.last().close, spread = 0.25, nowMs = nowMs)

        val apexNoH1 = ApexQuantEngine.evaluate(nowMs, quote, m15, emptyList())
        assertNotNull(apexNoH1)
        val stFactor = apexNoH1!!.factors.first { it.id == "supertrend" }
        assertEquals("Missing H1 must give neutral Supertrend vote (0)", 0, stFactor.vote)
        assertTrue("Readout should show H1:N/A", stFactor.readout.contains("H1:N/A"))
    }

    @Test
    fun extremeSpreadLowNetRr_blocksActionableSignals() {
        val nowMs = primeWindowMs()
        val m15 = trendingCandles(80, 15L * 60_000L, nowMs)
        val h1 = trendingCandles(40, 60L * 60_000L, nowMs)
        val m5 = trendingCandles(60, 5L * 60_000L, nowMs)
        val hugeSpreadQuote = quoteAt(m15.last().close, spread = 8.0, nowMs = nowMs)

        val apex = ApexQuantEngine.evaluate(nowMs, hugeSpreadQuote, m15, h1)
        val strat = StratStructEngine.evaluate(nowMs, hugeSpreadQuote, m15, h1)
        val pulse = PulseVolEngine.evaluate(nowMs, hugeSpreadQuote, m15, h1)
        val spectra = SpectraQuantEngine.evaluate(nowMs, hugeSpreadQuote, m15, h1, m5)
        val vortex = VortexMicroEngine.evaluate(nowMs, hugeSpreadQuote, m15)
        val chrono = ChronoFixEngine.evaluate(nowMs, hugeSpreadQuote, m15)
        val entropy = EntropyKalmanEngine.evaluate(nowMs, hugeSpreadQuote, m15)

        assertFalse("APEX-Q must block low netRR", apex!!.isActionable)
        assertFalse("STRAT-X must block low netRR", strat!!.isActionable)
        assertFalse("PULSE-V must block low netRR", pulse!!.isActionable)
        assertFalse("SPECTRA-Z must block low netRR", spectra!!.isActionable)
        assertFalse("VORTEX-M must block low netRR", vortex!!.isActionable)
        assertFalse("CHRONO-F must block low netRR", chrono!!.isActionable)
        assertFalse("ENTROPY-K must block low netRR", entropy.isActionable)
    }

    @Test
    fun macroAndRelVal_staleDataAndZeroTimestampBlocked() {
        val nowMs = primeWindowMs()
        val m15 = trendingCandles(110, 15L * 60_000L, nowMs)
        val quote = quoteAt(m15.last().close, spread = 0.25, nowMs = nowMs)
        val zeroTsMacro = MacroSnapshot(
            dxyPrice = 100.0,
            dxyChangePct = -0.8,
            xagPrice = 34.0,
            xagChangePct = 2.0,
            us10yYield = 4.0,
            us10yChangePct = -1.2,
            updatedAtMs = 0L
        )
        val staleMacro = zeroTsMacro.copy(updatedAtMs = nowMs - 30L * 60_000L)

        val macZero = MacroIntermarketEngine.evaluate(nowMs, zeroTsMacro, quote, atrM5 = 2.0, session = MarketSession.LDN_NY_OVERLAP)
        val macWeekend = MacroIntermarketEngine.evaluate(
            nowMs,
            zeroTsMacro.copy(updatedAtMs = nowMs),
            quote,
            atrM5 = 2.0,
            session = MarketSession.WEEKEND_STANDBY
        )
        val rvlStale = RelValSpreadEngine.evaluate(nowMs, quote, m15, staleMacro)

        assertFalse("MACRO-X must treat updatedAtMs == 0L as stale", macZero.isActionable)
        assertFalse("MACRO-X must block WEEKEND_STANDBY unhealthy liquidity", macWeekend.isActionable)
        assertFalse("RELVAL-G must block stale macro (>25m)", rvlStale.isActionable)
    }

    @Test
    fun nonFiniteQuote_isSafelyHandledWithoutNaNOrCrash() {
        val nowMs = primeWindowMs()
        val m15 = trendingCandles(70, 15L * 60_000L, nowMs)
        val h1 = trendingCandles(40, 60L * 60_000L, nowMs)
        val badQuote = quoteAt(Double.NaN, spread = -1.0, nowMs = nowMs)

        val apex = ApexQuantEngine.evaluate(nowMs, badQuote, m15, h1)
        val strat = StratStructEngine.evaluate(nowMs, badQuote, m15, h1)
        val pulse = PulseVolEngine.evaluate(nowMs, badQuote, m15, h1)
        val spectra = SpectraQuantEngine.evaluate(nowMs, badQuote, m15, h1)
        val vortex = VortexMicroEngine.evaluate(nowMs, badQuote, m15)
        val chrono = ChronoFixEngine.evaluate(nowMs, badQuote, m15)
        val entropy = EntropyKalmanEngine.evaluate(nowMs, badQuote, m15)

        assertEquals(null, apex)
        assertEquals(null, strat)
        assertEquals(null, pulse)
        assertEquals(null, spectra)
        assertEquals(null, vortex)
        assertEquals(null, chrono)
        assertFalse(entropy.isActionable)
    }

    @Test
    fun allTenEngines_stressBenchmarkOn600Bars_isUltraFast() {
        val nowMs = primeWindowMs()
        val m15 = trendingCandles(600, 15L * 60_000L, nowMs)
        val h1 = trendingCandles(200, 60L * 60_000L, nowMs)
        val m5 = trendingCandles(200, 5L * 60_000L, nowMs)
        val quote = quoteAt(m15.last().close, spread = 0.25, nowMs = nowMs)
        val macro = MacroSnapshot(
            dxyPrice = 101.2,
            dxyChangePct = -0.35,
            dxyCandles = trendingCandles(120, 15L * 60_000L, nowMs, 102.0),
            xagPrice = 33.4,
            xagChangePct = 0.85,
            us10yYield = 4.15,
            us10yChangePct = -0.60,
            updatedAtMs = nowMs
        )
        val sRawHist = List(1200) { i -> 0.5 + (i % 17) * 0.1 }

        // Warmup JVM JIT
        repeat(5) {
            ApexQuantEngine.evaluate(nowMs, quote, m15, h1)
            EntropyKalmanEngine.evaluate(nowMs, quote, m15)
            ZfCoreEngine.computeStressMetrics(quote.mid, m15.last().close - 1.0, 2.5, 400.0, 350.0, sRawHist, sRawHist.takeLast(24))
        }

        val iterations = 25
        val startNs = System.nanoTime()
        repeat(iterations) {
            val apx = ApexQuantEngine.evaluate(nowMs, quote, m15, h1)
            val str = StratStructEngine.evaluate(nowMs, quote, m15, h1)
            val pls = PulseVolEngine.evaluate(nowMs, quote, m15, h1)
            val mac = MacroIntermarketEngine.evaluate(nowMs, macro, quote, 1.8, MarketSession.LDN_NY_OVERLAP)
            val spc = SpectraQuantEngine.evaluate(nowMs, quote, m15, h1, m5)
            val vtx = VortexMicroEngine.evaluate(nowMs, quote, m15)
            val chr = ChronoFixEngine.evaluate(nowMs, quote, m15)
            val rvl = RelValSpreadEngine.evaluate(nowMs, quote, m15, macro)
            val ent = EntropyKalmanEngine.evaluate(nowMs, quote, m15)
            ZfCoreEngine.computeStressMetrics(quote.mid, m15.last().close - 1.0, 2.5, 400.0, 350.0, sRawHist, sRawHist.takeLast(24))
            val comp = DualEngineConfluence.compare(null, "BULLISH", apx, str, pls, mac, MarketRegime.TRENDING, emptyMap(), spc, vtx, chr, rvl, ent)
            assertTrue(comp.totalEngines >= 8)
        }
        val avgMs = (System.nanoTime() - startNs) / 1_000_000.0 / iterations
        assertTrue("Full 10-engine + stress + confluence sweep should average < 15ms, got ${avgMs}ms", avgMs < 15.0)
    }

    @Test
    fun staleMacroAndRelVal_areExcludedAsOfflineInConfluence() {
        val nowMs = primeWindowMs()
        val m15 = trendingCandles(110, 15L * 60_000L, nowMs)
        val quote = quoteAt(m15.last().close, spread = 0.25, nowMs = nowMs)
        val staleMacro = MacroSnapshot(
            dxyPrice = 100.0,
            dxyChangePct = -0.8,
            xagPrice = 34.0,
            xagChangePct = 2.0,
            us10yYield = 4.0,
            us10yChangePct = -1.2,
            updatedAtMs = nowMs - 30L * 60_000L
        )
        val mac = MacroIntermarketEngine.evaluate(nowMs, staleMacro, quote, atrM5 = 2.0, session = MarketSession.LDN_NY_OVERLAP)
        val rvl = RelValSpreadEngine.evaluate(nowMs, quote, m15, staleMacro)
        val comp = DualEngineConfluence.compare(
            mainSignal = null,
            mainHtfBias = "BULLISH",
            companion = null,
            fifthEngine = mac,
            ninthEngine = rvl
        )
        assertEquals("OFFLINE", comp.macroLabel)
        assertEquals("OFFLINE", comp.relValLabel)
    }

    @Test
    fun nonFiniteQuoteAndReward_doNotCorruptShadowOrAdaptiveWeights() {
        val shadow = ShadowPositionRecord(
            key = "TEST-1",
            dir = SignalDirection.BUY,
            entry = 3000.0,
            sl = 2990.0,
            tp1 = 3018.0,
            engines = setOf("ZF", "APEX")
        )
        val nanQuote = quoteAt(Double.NaN, spread = 0.25, nowMs = primeWindowMs())
        val step = ShadowPositionEvaluator.step(shadow, nanQuote)
        assertTrue(step is ShadowStepResult.Keep)

        val base = AdaptiveWeightTracker.emptyMap()
        val afterNan = AdaptiveWeightTracker.recordOutcome(base, setOf("ZF"), Double.NaN)
        assertEquals(base, afterNan)
    }

    @Test
    fun safetyWarning_surfacesOnOpenSignalWhenNewsOrInvalidSpreadHits() {
        val invalidSpread = MarketGuards.evaluateGlobalAlertSafety(
            session = MarketSession.LDN_NY_OVERLAP,
            minutesToHighImpactNews = 60.0,
            spreadPrice = Double.NaN,
            atrM5 = 2.0,
            systemState = SystemState.ACTIVE,
            stressTier = StressTier.NORMAL
        )
        assertFalse(invalidSpread.isSafeForConfluenceAlert)

        val openSignal = TradingSignal(
            idempotencyKey = "ZF-OPEN-1",
            timestampMs = primeWindowMs(),
            expiresAtMs = primeWindowMs() + 3_600_000L,
            playbook = PlaybookType.A_TREND,
            direction = SignalDirection.BUY,
            entryPrice = 3000.0,
            stopLoss = 2992.0,
            tp1Price = 3014.0,
            tp2Price = 3022.0,
            netRr = 1.65,
            grossRr = 1.75,
            suggestedLots = 0.05,
            riskPctUsed = 0.5,
            atrM15 = 3.5,
            spreadAtSignal = 0.25,
            sRawAtSignal = 0.7,
            sNormAtSignal = 0.4,
            regime = MarketRegime.TRENDING,
            session = MarketSession.LDN_NY_OVERLAP,
            htfBias = "BULLISH",
            smtState = SmtDivergenceState.NONE
        )
        val card = BasisCalibrator.buildSimpleVerdict(
            EngineSnapshot(
                activeSignal = openSignal,
                globalSafety = GlobalSafetyCheck(false, "Berita USD High-Impact (5 mnt) — alert ditahan!")
            )
        )
        assertTrue(card.oneLineReason.contains("Berita USD High-Impact"))
    }
}
