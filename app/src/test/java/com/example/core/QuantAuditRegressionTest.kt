package com.example.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class QuantAuditRegressionTest {

    private fun utcMs(year: Int, monthZeroBased: Int, day: Int, hour: Int, min: Int): Long {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.set(year, monthZeroBased, day, hour, min, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    private fun quote(mid: Double, spread: Double = 0.40, ts: Long = 1_766_400_000_000L): LiveQuote = LiveQuote(
        bid = mid - spread / 2.0,
        ask = mid + spread / 2.0,
        mid = mid,
        spreadPrice = spread,
        quoteTimestampMs = ts,
        receivedAtMs = ts,
        source = FeedSource.SWISSQUOTE_BBO
    )

    @Test
    fun shadowEvaluator_doesNotCapCostRAtHalfAndDoesNotClipTailLossOnTimeStop() {
        val openTs = 1_766_400_000_000L
        val rec = ShadowPositionRecord(
            key = "AUDIT-TAIL",
            dir = SignalDirection.BUY,
            entry = 3000.0,
            sl = 2998.0, // $2.0 SL
            tp1 = 3004.0,
            engines = setOf("ZF"),
            movedToBe = false,
            openedAtMs = openTs
        )
        // Cost $1.60 on $2.0 SL -> costR = 0.80R (must NOT be capped at 0.50R)
        val slRes = ShadowPositionEvaluator.step(rec, quote(mid = 2997.0, spread = 0.20), costPerOzUsd = 1.60)
        assertTrue(slRes is ShadowStepResult.HitSl)
        assertEquals(-1.80, (slRes as ShadowStepResult.HitSl).realizedR, 1e-6)

        // TimeStop while price is still above SL (exit bid = 2999.0): rawR = -0.50R, minus 0.80R cost = -1.30R (costR NOT capped at 0.50R)
        val tsRes = ShadowPositionEvaluator.step(
            rec,
            quote(mid = 2999.1, spread = 0.20),
            costPerOzUsd = 1.60,
            nowMs = openTs + ShadowPositionEvaluator.DEFAULT_MAX_HOLD_MS
        )
        assertTrue(tsRes is ShadowStepResult.TimeStop)
        assertEquals(-1.30, (tsRes as ShadowStepResult.TimeStop).realizedR, 1e-6)
    }

    @Test
    fun signalAutoResolver_sellCandleDoesNotDoubleChargeSpreadAndDoesNotClipTimeStop() {
        val openTs = 1_766_400_000_000L
        val sellSig = TradingSignal(
            idempotencyKey = "AUDIT-SELL-SYM",
            timestampMs = openTs,
            expiresAtMs = openTs + 3_600_000L,
            playbook = PlaybookType.A_TREND,
            direction = SignalDirection.SELL,
            entryPrice = 3000.0,
            stopLoss = 3010.0,
            tp1Price = 2980.0,
            tp2Price = 2970.0,
            netRr = 1.9,
            grossRr = 2.0,
            suggestedLots = 0.05,
            riskPctUsed = 0.5,
            atrM15 = 4.0,
            spreadAtSignal = 2.00,
            sRawAtSignal = 0.8,
            sNormAtSignal = 0.4,
            regime = MarketRegime.TRENDING,
            session = MarketSession.LDN_NY_OVERLAP,
            htfBias = "BEARISH",
            smtState = SmtDivergenceState.NONE,
            status = SignalStatus.ACTIVE
        )

        // High is 3009.0 (below SL 3010.0). With old +spreadRef (2.0), exitHigh became 3011.0 and falsely hit SL!
        val bar = Candle(openTs + 900_000L, 3000.0, 3009.0, 2995.0, 2998.0, 100.0)
        val noFalseSl = SignalAutoResolver.evaluateSignal(
            signal = sellSig,
            quote = null,
            candlesM15AfterSignal = listOf(bar),
            nowMs = openTs + 1_800_000L,
            alreadyMovedToBe = false,
            costPerOzUsd = 2.00
        )
        assertEquals(null, noFalseSl)

        // Adverse move at time-stop: close = 3025.0 => rawR = -2.5R, costR = 0.20R => -2.70R (unclipped!)
        val gapBar = Candle(openTs + 900_000L, 3000.0, 3005.0, 2999.0, 3025.0, 100.0)
        val timeStop = SignalAutoResolver.evaluateSignal(
            signal = sellSig,
            quote = null,
            candlesM15AfterSignal = listOf(gapBar),
            nowMs = openTs + 10 * 900_000L,
            alreadyMovedToBe = false,
            costPerOzUsd = 2.00
        )
        assertNotNull(timeStop)
        assertEquals(SignalStatus.TIME_STOP, timeStop!!.newStatus)
        assertEquals(-2.70, timeStop.realizedR, 1e-6)
    }

    @Test
    fun chronoFix_removesDoubleCountedTodGuardAndIsDstAwareForNyRollover() {
        val bars = (0 until 36).map { i ->
            val ts = utcMs(2026, Calendar.JUNE, 10, 5, 0) + i * 900_000L
            val o = 3600.0 + i * 0.2
            Candle(ts, o, o + 1.5, o - 1.0, o + 0.5, 120.0)
        }
        // June (EDT, UTC-4): 17:15 ET == 21:15 UTC -> rollover blackout
        val juneRollover = utcMs(2026, Calendar.JUNE, 10, 21, 15)
        val juneSig = ChronoFixEngine.evaluate(juneRollover, quote(3607.0, ts = juneRollover), bars)!!
        assertFalse("June 21:15 UTC (17:15 EDT) must be rollover", juneSig.isPrimeWindow)
        assertEquals("ROLLOVER", juneSig.windowLabel)

        // Nov (EST, UTC-5): 17:15 ET == 22:15 UTC -> rollover blackout
        val novRollover = utcMs(2026, Calendar.NOVEMBER, 18, 22, 15)
        val novSig = ChronoFixEngine.evaluate(novRollover, quote(3607.0, ts = novRollover), bars)!!
        assertFalse("Nov 22:15 UTC (17:15 EST) must be rollover", novSig.isPrimeWindow)
        assertEquals("ROLLOVER", novSig.windowLabel)

        // Nov (EST, UTC-5): 16:15 ET == 21:15 UTC -> NOT rollover blackout (old UTC 21..22 bug falsely blocked it!)
        val novActive = utcMs(2026, Calendar.NOVEMBER, 18, 21, 15)
        val novActiveSig = ChronoFixEngine.evaluate(novActive, quote(3607.0, ts = novActive), bars)!!
        assertTrue("Nov 21:15 UTC (16:15 EST) must NOT be rollover blackout", novActiveSig.windowLabel != "ROLLOVER")

        val guard = novActiveSig.factors.first { it.id == "tod_guard" }
        assertEquals(0, guard.vote)
        assertEquals(0.0, guard.weight, 1e-9)
        assertEquals(1.0, novActiveSig.factors.sumOf { it.weight }, 1e-9)
    }

    @Test
    fun relValSpread_removesDoubleCountedDispersionVote() {
        val baseTs = utcMs(2026, Calendar.JUNE, 10, 14, 0)
        val xauBars = (0 until 32).map { i ->
            val o = 3550.0 + i * 1.90
            Candle(baseTs - (32 - i) * 900_000L, o, o + 2.2, o - 0.8, o + 1.90, 100.0)
        }
        val macro = MacroSnapshot(
            dxyPrice = 103.7,
            dxyChangePct = -0.60,
            us10yYield = 4.40,
            us10yChangePct = 0.55,
            xagPrice = 34.0,
            xagChangePct = 1.25,
            updatedAtMs = baseTs
        )
        val sig = RelValSpreadEngine.evaluate(baseTs, quote(xauBars.last().close, ts = baseTs), xauBars, macro, basisOffsetUsd = -2.0)
        val disp = sig.factors.first { it.id == "rv_disp" }
        assertEquals(0, disp.vote)
        assertEquals(0.0, disp.weight, 1e-9)
        assertEquals(1.0, sig.factors.sumOf { it.weight }, 1e-9)
    }

    @Test
    fun dualEngineConfluence_doesNotCountNullApexAsPresent() {
        val comp = DualEngineConfluence.compare(
            mainSignal = null,
            mainHtfBias = "NEUTRAL",
            companion = null
        )
        assertEquals(1, comp.totalEngines)
        assertEquals(1, comp.totalFamilies)
    }

    @Test
    fun entropyKalman_constantSeriesHasMaxPermutationEntropyInsteadOfZero() {
        val flat = DoubleArray(24) { 3000.0 }
        assertEquals(1.0, EntropyKalmanEngine.computePermutationEntropyM3(flat, 24), 1e-9)
    }

    @Test
    fun vortexMicro_orderBlockDoesNotChaseFarAwayBreakout() {
        val baseTs = utcMs(2026, Calendar.JUNE, 10, 14, 0)
        val bars = ArrayList<Candle>(40)
        var p = 3500.0
        for (i in 0 until 40) {
            val step = if (i == 20) 10.0 else if (i == 19) -1.5 else 3.0
            val o = p
            val c = o + step
            bars.add(Candle(baseTs + i * 900_000L, o, maxOf(o, c) + 0.5, minOf(o, c) - 0.5, c, 200.0))
            p = c
        }
        val sig = VortexMicroEngine.evaluate(baseTs + 41 * 900_000L, quote(p, ts = baseTs + 41 * 900_000L), bars)
        assertNotNull(sig)
        assertFalse("OB must not emit late-chasing DI ATAS OB", sig!!.orderBlockState.contains("DI ATAS"))
        assertFalse("OB must not emit late-chasing DI BAWAH OB", sig.orderBlockState.contains("DI BAWAH"))
    }

    @Test
    fun backtestEngine_rollingWalkForwardIsPurgedAndExportsCompleteAuditMetrics() {
        val baseTs = utcMs(2026, Calendar.OCTOBER, 1, 0, 0)
        val m15 = (0 until 420).map { i ->
            val drift = if ((i / 60) % 2 == 0) 0.7 else -0.55
            val wave = sin(i * 0.35) * 1.5
            val o = 3600.0 + i * 0.05 + drift * (i % 10) + wave
            val c = o + drift + (if (i % 4 == 0) -0.9 else 0.7)
            Candle(baseTs + i * 900_000L, o, maxOf(o, c) + 1.4, minOf(o, c) - 1.3, c, 150.0 + (i % 7) * 20.0)
        }
        val h1 = (0 until 120).map { i ->
            val o = 3600.0 + sin(i * 0.4) * 5.0
            val c = o + (if (i % 2 == 0) 1.5 else -1.2)
            Candle(baseTs + i * 3_600_000L, o, maxOf(o, c) + 2.0, minOf(o, c) - 2.0, c, 600.0)
        }

        val report = BacktestEngine.run(m15, h1, spreadUsd = 0.25, slippageUsd = 0.20, commissionPerOzUsd = 0.07)
        val json = BacktestEngine.toMetricsJson(report)
        assertTrue(json.contains("expectancyR"))
        assertTrue(json.contains("worstTradeR"))
        assertTrue(json.contains("cvar5R"))
        assertTrue(json.contains("tp1Wins"))
        assertTrue(json.contains("beProfitFactor"))

        // Verify raw SELL vs BUY cost symmetry: raw_net_r == (pnl/slDist) - cost_r for every single logged trade!
        report.trades.forEach { t ->
            val slDist = abs(t.entryPrice - t.stopLoss)
            assertTrue("SL dist positive", slDist > 0.0)
            if (t.exitReason == "SL") {
                assertEquals("SL rawNetR must equal -(1 + costR)", -(1.0 + t.costR), t.rawNetR, 1e-4)
            } else if (t.exitReason == "TP1") {
                val rewardR = abs(t.tp1Price - t.entryPrice) / slDist
                assertEquals("TP1 rawNetR must equal rewardR - costR", rewardR - t.costR, t.rawNetR, 1e-4)
            }
        }

        val wf = BacktestEngine.runRollingWalkForward(m15, h1, foldCount = 3, maxBarsToHold = 24)
        assertTrue("Expected purged rolling WF folds", wf.folds.isNotEmpty())
        wf.folds.forEach { fold ->
            assertTrue("Embargo gap must hold between trainEnd and testStart", fold.trainEndBar <= fold.testStartBar)
        }
        assertTrue(wf.summary.contains("CVaR5"))
    }
}
