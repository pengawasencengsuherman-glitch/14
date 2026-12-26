package com.example.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalAccuracyAnalyzerTest {

    private fun makeTrade(
        netR: Double,
        maeR: Double,
        mfeR: Double,
        regime: String = "TREND",
        session: String = "LONDON",
        openTs: Long = 1_700_000_000_000L
    ): BacktestTradeRecord = BacktestTradeRecord(
        engineName = "Konsensus",
        segment = "OOS",
        openTsMs = openTs,
        closeTsMs = openTs + 3_600_000L,
        direction = "BUY",
        entryPrice = 2900.0,
        stopLoss = 2895.0,
        tp1Price = 2908.0,
        spreadUsd = 0.25,
        slippageUsd = 0.15,
        commissionPerOzUsd = 0.05,
        costR = 0.09,
        exitReason = if (netR > 0.0) "TP1" else "SL",
        rawNetR = netR,
        beProtectedNetR = netR,
        barsHeld = 4,
        maeR = maeR,
        mfeR = mfeR,
        regimeLabel = regime,
        sessionLabel = session
    )

    private fun makeSignal(idx: Int, realizedR: Double): TradingSignal = TradingSignal(
        idempotencyKey = "SIG-$idx",
        timestampMs = 1_700_000_000_000L + idx * 900_000L,
        expiresAtMs = 1_700_000_900_000L + idx * 900_000L,
        playbook = PlaybookType.A_TREND,
        direction = SignalDirection.BUY,
        entryPrice = 2900.0,
        stopLoss = 2895.0,
        tp1Price = 2910.0,
        tp2Price = 2915.0,
        netRr = 1.9,
        grossRr = 2.0,
        suggestedLots = 0.05,
        riskPctUsed = 0.5,
        atrM15 = 3.0,
        spreadAtSignal = 0.25,
        sRawAtSignal = 0.5,
        sNormAtSignal = 0.3,
        regime = MarketRegime.TRENDING,
        session = MarketSession.LONDON_KILLZONE,
        htfBias = "BULLISH",
        smtState = SmtDivergenceState.NONE,
        realizedR = realizedR
    )

    @Test
    fun analyzeMaeMfe_requiresMinSampleAndDetectsTightSlAndPrematureReversal() {
        val few = listOf(makeTrade(1.5, 0.2, 1.6), makeTrade(-1.0, 1.0, 0.8))
        assertEquals("KURANG", SignalAccuracyAnalyzer.analyzeMaeMfe(few, "OOS").verdict)

        val premature = listOf(
            makeTrade(-1.0, 1.0, 0.75),
            makeTrade(-1.0, 1.0, 0.90),
            makeTrade(-1.0, 1.0, 0.65),
            makeTrade(-1.0, 1.0, 0.20),
            makeTrade(1.5, 0.2, 1.6),
            makeTrade(1.5, 0.3, 1.7),
            makeTrade(1.5, 0.1, 1.5),
            makeTrade(1.5, 0.25, 1.8)
        )
        val pRes = SignalAccuracyAnalyzer.analyzeMaeMfe(premature, "OOS")
        assertEquals("TP/BE KETAT", pRes.verdict)
        assertEquals(75.0, pRes.prematureReversalPct, 0.01)

        val tightSl = listOf(
            makeTrade(1.5, 0.85, 1.6),
            makeTrade(1.5, 0.80, 1.7),
            makeTrade(1.5, 0.30, 1.5),
            makeTrade(1.5, 0.40, 1.8),
            makeTrade(-1.0, 1.0, 0.10),
            makeTrade(-1.0, 1.0, 0.20),
            makeTrade(-1.0, 1.0, 0.15),
            makeTrade(-1.0, 1.0, 0.25)
        )
        val tRes = SignalAccuracyAnalyzer.analyzeMaeMfe(tightSl, "OOS")
        assertEquals("SL SEMPIT", tRes.verdict)
        assertEquals(50.0, tRes.tightSlRiskPct, 0.01)
    }

    @Test
    fun buildRegimeSessionMatrix_identifiesLiveAndAvoidPockets() {
        val trades = buildList {
            repeat(5) { add(makeTrade(if (it == 0) -1.0 else 1.5, 0.2, 1.6, "TREND", "OVERLAP")) }
            repeat(5) { add(makeTrade(if (it == 0) 0.5 else -1.0, 1.0, 0.2, "CHOPPY", "ASIA")) }
            repeat(2) { add(makeTrade(1.0, 0.1, 1.2, "RANGE", "NY")) }
        }
        val matrix = SignalAccuracyAnalyzer.buildRegimeSessionMatrix(trades, "OOS")
        assertEquals(3, matrix.cells.size)
        val best = matrix.bestCell
        val worst = matrix.worstAvoidCell
        assertNotNull(best)
        assertNotNull(worst)
        assertEquals("TREND", best?.regime)
        assertEquals("OVERLAP", best?.session)
        assertEquals("HIDUP", best?.status)
        assertEquals("CHOPPY", worst?.regime)
        assertEquals("ASIA", worst?.session)
        assertEquals("HINDARI", worst?.status)
        val smallCell = matrix.cells.first { it.regime == "RANGE" && it.session == "NY" }
        assertEquals("KURANG", smallCell.status)
    }

    @Test
    fun appHealthMonitor_redactsTokensKeysAndPathsInCrashSummary() {
        val redacted = AppHealthMonitor.redactSensitive(
            "HTTP fail api_key=AIzaSyDummySecretKey1234567890 token=abc999 path=/data/user/0/com.aistudio.zuhrixau/files/secret.json"
        )
        assertTrue(redacted.contains("[REDACTED]"))
        assertTrue(redacted.contains("[APP_DIR]"))
        assertTrue(!redacted.contains("AIzaSyDummySecretKey1234567890"))
        assertTrue(!redacted.contains("abc999"))
    }

    @Test
    fun analyzeMaeMfe_ignoresNonFiniteValuesAndZeroBarTradesSafely() {
        val bad = listOf(
            makeTrade(1.0, Double.NaN, 1.0),
            makeTrade(-1.0, Double.POSITIVE_INFINITY, -0.5)
        )
        val res = SignalAccuracyAnalyzer.analyzeMaeMfe(bad, "BAD")
        assertEquals(0, res.sampleTrades)
        assertEquals("KURANG", res.verdict)
    }

    @Test
    fun evaluateShadowDrift_classifiesWarmupAlignedWatchDecayAndOutperform() {
        val oos = BacktestRow(
            engineName = "OOS",
            totalTrades = 20,
            wins = 10,
            losses = 10,
            winRatePct = 50.0,
            profitFactor = 1.6,
            totalNetR = 6.0,
            maxDrawdownR = 3.0,
            expectancyR = 0.30
        )
        val warmup = SignalAccuracyAnalyzer.evaluateShadowDrift((1..5).map { makeSignal(it, 1.0) }, oos)
        assertEquals("WARMUP", warmup.verdict)

        val aligned = SignalAccuracyAnalyzer.evaluateShadowDrift(
            (1..10).map { makeSignal(it, if (it % 2 == 0) 1.6 else -1.0) },
            oos
        )
        assertEquals("ALIGNED", aligned.verdict)

        val decay = SignalAccuracyAnalyzer.evaluateShadowDrift(
            (1..10).map { makeSignal(it, if (it <= 2) 1.0 else -1.0) },
            oos
        )
        assertEquals("DECAY", decay.verdict)
        assertTrue(decay.liveExpectancyR < 0.0)

        val outperform = SignalAccuracyAnalyzer.evaluateShadowDrift(
            (1..10).map { makeSignal(it, if (it <= 7) 1.5 else -1.0) },
            oos
        )
        assertEquals("OUTPERFORM", outperform.verdict)
    }

    @Test
    fun classifyBarRegime_distinguishesTrendAndReturnsValidLabel() {
        val t0 = 1_700_000_000_000L
        val trendBars = (0..60).map { i ->
            val p = 2900.0 + i * 2.0
            Candle(t0 + i * 900_000L, p - 0.5, p + 1.0, p - 1.0, p, 100.0)
        }
        assertEquals("TREND", SignalAccuracyAnalyzer.classifyBarRegime(trendBars, 60))
        assertEquals("NETRAL", SignalAccuracyAnalyzer.classifyBarRegime(trendBars, 5))
    }
}
