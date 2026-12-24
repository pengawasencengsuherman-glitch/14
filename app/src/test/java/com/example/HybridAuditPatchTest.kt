package com.example

import com.example.core.BacktestEngine
import com.example.core.BasisCalibrator
import com.example.core.Candle
import com.example.core.FeedSource
import com.example.core.LiveQuote
import com.example.core.MarketGuards
import com.example.core.MarketRegime
import com.example.core.MarketSession
import com.example.core.PlaybookType
import com.example.core.SignalAutoResolver
import com.example.core.SignalDirection
import com.example.core.SignalStatus
import com.example.core.SmtDivergenceState
import com.example.core.StressTier
import com.example.core.SystemState
import com.example.core.TradingSignal
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HybridAuditPatchTest {

    @Test
    fun cp02_sharedBasisOffsetPreventsM15H1Drift() {
        val ts = 1_766_400_000_000L
        val m15 = listOf(Candle(ts, 2980.0, 2985.0, 2979.0, 2982.0, 100.0))
        // H1 last close differs by $4 because bar closed earlier — shared offset must shift H1 by M15's exact +18.0 offset
        val h1 = listOf(Candle(ts - 3_600_000L, 2975.0, 2980.0, 2974.0, 2978.0, 400.0))
        val spot = LiveQuote(
            bid = 2999.8,
            ask = 3000.2,
            mid = 3000.0,
            spreadPrice = 0.4,
            quoteTimestampMs = ts,
            receivedAtMs = ts,
            source = FeedSource.GOLD_API
        )
        val calM15 = BasisCalibrator.alignToSpot(m15, spot)
        val alignedH1 = BasisCalibrator.applyOffset(h1, calM15.offsetUsd)
        assertEquals(18.0, calM15.offsetUsd, 1e-6)
        assertEquals(3000.0, calM15.candles.first().close, 1e-6)
        assertEquals(2996.0, alignedH1.first().close, 1e-6)
        // NaN or tiny offset leaves series untouched
        assertEquals(h1, BasisCalibrator.applyOffset(h1, Double.NaN))
        assertEquals(h1, BasisCalibrator.applyOffset(h1, 0.01))
    }

    @Test
    fun cp03_signalAutoResolverRemovesSilentHalfRCap() {
        val ts = 1_766_400_000_000L
        val sig = TradingSignal(
            idempotencyKey = "COST-TEST",
            timestampMs = ts,
            expiresAtMs = ts + 900_000L,
            playbook = PlaybookType.A_TREND,
            direction = SignalDirection.BUY,
            entryPrice = 3000.0,
            stopLoss = 2998.0, // $2 SL distance
            tp1Price = 3006.0,
            tp2Price = 3008.0,
            netRr = 2.0,
            grossRr = 3.0,
            suggestedLots = 0.05,
            riskPctUsed = 0.5,
            atrM15 = 3.0,
            spreadAtSignal = 0.40,
            sRawAtSignal = 0.5,
            sNormAtSignal = 0.2,
            regime = MarketRegime.TRENDING,
            session = MarketSession.LDN_NY_OVERLAP,
            htfBias = "BULLISH",
            smtState = SmtDivergenceState.NONE,
            status = SignalStatus.ACTIVE,
            rationale = "Cost cap regression"
        )
        // costPerOzUsd = 1.60 on $2.0 SL -> costR = 0.80 (must NOT be capped at 0.50!)
        val hitSl = LiveQuote(
            bid = 2997.9,
            ask = 2998.3,
            mid = 2998.1,
            spreadPrice = 0.4,
            quoteTimestampMs = ts + 60_000L,
            receivedAtMs = ts + 60_000L,
            source = FeedSource.GOLD_API
        )
        val loss = SignalAutoResolver.evaluateSignal(
            signal = sig,
            quote = hitSl,
            candlesM15AfterSignal = emptyList(),
            nowMs = ts + 60_000L,
            alreadyMovedToBe = false,
            costPerOzUsd = 1.60
        )
        assertEquals(SignalStatus.LOSS, loss?.newStatus)
        assertEquals(-1.80, loss?.realizedR ?: 0.0, 1e-6)

        val be = SignalAutoResolver.evaluateSignal(
            signal = sig,
            quote = LiveQuote(
                bid = 2999.9,
                ask = 3000.3,
                mid = 3000.1,
                spreadPrice = 0.4,
                quoteTimestampMs = ts + 60_000L,
                receivedAtMs = ts + 60_000L,
                source = FeedSource.GOLD_API
            ),
            candlesM15AfterSignal = emptyList(),
            nowMs = ts + 60_000L,
            alreadyMovedToBe = true,
            costPerOzUsd = 1.60
        )
        assertEquals(SignalStatus.BREAKEVEN, be?.newStatus)
        assertEquals(-0.80, be?.realizedR ?: 0.0, 1e-6)
    }

    @Test
    fun cp01_and_cp03_backtestEnforcesRolloverVetoAndExportsCsvAndMetricsJson() {
        // Start on a Wednesday in NY so 16:50-18:15 ET rollover blackout definitely falls inside the 160 bars
        val cal = Calendar.getInstance(TimeZone.getTimeZone("America/New_York")).apply {
            set(2026, Calendar.DECEMBER, 16, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val baseTs = cal.timeInMillis
        val m15 = (0 until 160).map { i ->
            val drift = i * 0.25 + sin(i * 0.35) * 2.5
            val o = 3000.0 + drift
            val c = o + (if (i % 3 == 0) -0.9 else 1.0)
            Candle(baseTs + i * 900_000L, o, maxOf(o, c) + 1.3, minOf(o, c) - 1.3, c, 150.0)
        }
        val h1 = (0 until 45).map { i ->
            val o = 3000.0 + i * 0.9
            val c = o + 0.8
            Candle(baseTs + i * 3_600_000L, o, c + 2.5, o - 1.5, c, 600.0)
        }

        val vetoed = BacktestEngine.run(m15, h1, enforceRolloverVeto = true, basisOffsetUsd = 14.5)
        val unvetoed = BacktestEngine.run(m15, h1, enforceRolloverVeto = false)
        assertTrue(vetoed.rolloverSkippedBars > 0)
        assertEquals(0, unvetoed.rolloverSkippedBars)
        assertTrue(vetoed.note.contains("veto rollover NY aktif"))
        assertTrue(vetoed.note.contains("basis statis +14.50 USD"))
        assertTrue(vetoed.costStressSummary.contains("Uji Stres Biaya"))
        assertTrue(unvetoed.note.contains("rollover NY spread 1.8×"))

        val csv = BacktestEngine.toTradesCsv(vetoed)
        val csvLines = csv.trim().lines()
        assertTrue(csvLines.first().startsWith("engine,segment,open_ts_ms,close_ts_ms,dir,entry,sl,tp1,spread_usd,slippage_usd,comm_usd,cost_r,exit_reason,raw_net_r,be_net_r,bars_held"))
        assertEquals(vetoed.trades.size + 1, csvLines.size)

        val json = JSONObject(BacktestEngine.toMetricsJson(vetoed))
        assertEquals(vetoed.barsTested, json.getInt("barsTested"))
        assertEquals(14.5, json.getDouble("basisOffsetUsd"), 1e-6)
        assertEquals(vetoed.rolloverSkippedBars, json.getInt("rolloverSkippedBars"))
        assertEquals(vetoed.trades.size, json.getInt("tradeCount"))
        assertEquals(BacktestEngine.MAX_TRADE_LOG, json.getInt("tradeLogCap"))
        assertTrue(vetoed.trades.size <= BacktestEngine.MAX_TRADE_LOG)
        val stressObj = json.getJSONObject("costStress")
        assertTrue(stressObj.has("mult_1_0x"))
        assertTrue(stressObj.has("mult_1_5x"))
        assertTrue(stressObj.has("mult_2_0x"))
        assertEquals(8, json.getJSONArray("rows").length())
        val isObj = json.getJSONObject("inSampleRow")
        assertTrue(isObj.has("breakevens"))
        assertTrue(isObj.has("timeStops"))
        assertTrue(isObj.has("beMaxDrawdownR"))
        assertTrue(isObj.has("maxLossStreak"))
        assertTrue(isObj.has("top3WinSharePct"))
        assertTrue(isObj.has("highCostTrades"))
    }

    @Test
    fun liveGuardsBlockNarrowSlAndOptionalWeakSessions() {
        val narrow = MarketGuards.evaluateGlobalAlertSafety(
            session = MarketSession.LONDON_KILLZONE,
            minutesToHighImpactNews = null,
            spreadPrice = 0.25,
            atrM5 = 3.0,
            systemState = SystemState.ACTIVE,
            stressTier = StressTier.NORMAL,
            refEntryPrice = 3700.0,
            refStopLoss = 3692.0, // $8 = 0.216% < 0.27%
            minSlPct = 0.27,
            onlyPrimeSessions = false
        )
        assertEquals(false, narrow.isSafeForConfluenceAlert)
        assertTrue(narrow.blockingReason?.contains("SL terlalu sempit") == true)

        val wideLondon = MarketGuards.evaluateGlobalAlertSafety(
            session = MarketSession.LONDON_KILLZONE,
            minutesToHighImpactNews = null,
            spreadPrice = 0.25,
            atrM5 = 3.0,
            systemState = SystemState.ACTIVE,
            stressTier = StressTier.NORMAL,
            refEntryPrice = 3700.0,
            refStopLoss = 3685.0, // $15 = 0.405% >= 0.27%
            minSlPct = 0.27,
            onlyPrimeSessions = true
        )
        assertEquals(true, wideLondon.isSafeForConfluenceAlert)

        val blockedAsia = MarketGuards.evaluateGlobalAlertSafety(
            session = MarketSession.ASIA_ACCUMULATION,
            minutesToHighImpactNews = null,
            spreadPrice = 0.25,
            atrM5 = 3.0,
            systemState = SystemState.ACTIVE,
            stressTier = StressTier.NORMAL,
            refEntryPrice = 3700.0,
            refStopLoss = 3685.0,
            minSlPct = 0.27,
            onlyPrimeSessions = true
        )
        assertEquals(false, blockedAsia.isSafeForConfluenceAlert)
        assertTrue(blockedAsia.blockingReason?.contains("Filter sesi aktif") == true)

        val allowedAsiaDefault = MarketGuards.evaluateGlobalAlertSafety(
            session = MarketSession.ASIA_ACCUMULATION,
            minutesToHighImpactNews = null,
            spreadPrice = 0.25,
            atrM5 = 3.0,
            systemState = SystemState.ACTIVE,
            stressTier = StressTier.NORMAL,
            refEntryPrice = 3700.0,
            refStopLoss = 3685.0,
            minSlPct = 0.27,
            onlyPrimeSessions = false
        )
        assertEquals(true, allowedAsiaDefault.isSafeForConfluenceAlert)
    }

    @Test
    fun backtestAbPresetFiltersAndExportsMetadata() {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("America/New_York")).apply {
            set(2026, Calendar.DECEMBER, 14, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val baseTs = cal.timeInMillis
        val m15 = (0 until 180).map { i ->
            val drift = i * 0.30 + sin(i * 0.4) * 3.0
            val o = 3700.0 + drift
            val c = o + (if (i % 3 == 0) -1.2 else 1.4)
            Candle(baseTs + i * 900_000L, o, maxOf(o, c) + 2.0, minOf(o, c) - 2.0, c, 200.0)
        }
        val h1 = (0 until 50).map { i ->
            val o = 3700.0 + i * 1.1
            val c = o + 1.0
            Candle(baseTs + i * 3_600_000L, o, c + 3.0, o - 2.0, c, 800.0)
        }

        val guarded = BacktestEngine.run(
            candlesM15 = m15,
            candlesH1 = h1,
            minSlPct = 0.27,
            minConsensusEngines = 3,
            includePulseV = false,
            onlyPrimeSessions = true,
            disableBeEngines = setOf("STRAT-X V1"),
            profileLabel = "Uji Guarded"
        )
        assertEquals("Konsensus ≥3/6", guarded.consensusRowName)
        assertTrue(guarded.walkForwardSummary.contains("≥3/6"))
        assertTrue(guarded.walkForwardSummary.contains("Uji Guarded"))
        assertTrue(guarded.note.contains("SL ≥0.27%"))
        assertTrue(guarded.note.contains("sesi London/NY Akhir"))
        assertTrue(guarded.note.contains("tanpa PULSE-V"))
        assertTrue(guarded.note.contains("BE selektif"))
        guarded.trades.forEach { t ->
            val slPct = kotlin.math.abs(t.entryPrice - t.stopLoss) / t.entryPrice * 100.0
            assertTrue(slPct >= 0.2699)
        }

        val json = JSONObject(BacktestEngine.toMetricsJson(guarded))
        assertEquals("Uji Guarded", json.getString("profileLabel"))
        assertEquals(0.27, json.getDouble("minSlPct"), 1e-6)
        assertEquals(3, json.getInt("minConsensusEngines"))
        assertEquals(false, json.getBoolean("includePulseV"))
        assertEquals(true, json.getBoolean("onlyPrimeSessions"))
        assertEquals(true, json.getBoolean("medianConsensusGeometry"))
        assertEquals(true, json.getBoolean("closeBeforeGap"))
        assertEquals(1, json.getJSONArray("disableBeEngines").length())
        assertTrue(json.has("oosGatePassed"))
        assertTrue(json.has("corePairRow"))
    }

    @Test
    fun medianTradeGeometryIgnoresWideOutlierStop() {
        // Two tight engines ($13, $14 SL) + one wide Supertrend outlier ($48 SL) -> median MUST be $14, not $48!
        val candidates = listOf(
            Triple(3700.0, 3652.0, 3786.4), // $48 SL, $86.4 TP
            Triple(3700.0, 3687.0, 3723.4), // $13 SL, $23.4 TP
            Triple(3700.0, 3686.0, 3725.2)  // $14 SL, $25.2 TP
        )
        val geom = MarketGuards.buildMedianTradeGeometry(isBuy = true, anchorEntry = 3705.0, candidates = candidates)
        assertTrue(geom != null)
        assertEquals(3, geom!!.sourceCount)
        assertEquals(14.0, geom.slDistance, 1e-6)
        assertEquals(25.2, geom.tp1Distance, 1e-6)
        assertEquals(3691.0, geom.stopLoss, 1e-6)
        assertEquals(3730.2, geom.tp1Price, 1e-6)
    }

    @Test
    fun nyOpenWhipsawGuardBlocksMacroWindowAndAllowsAsiaAndLondon() {
        val nyTz = TimeZone.getTimeZone("America/New_York")
        val ny0830 = Calendar.getInstance(nyTz).apply {
            set(2026, Calendar.DECEMBER, 16, 8, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val ny1400 = Calendar.getInstance(nyTz).apply {
            set(2026, Calendar.DECEMBER, 16, 14, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val fri1640 = Calendar.getInstance(nyTz).apply {
            set(2026, Calendar.DECEMBER, 18, 16, 40, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        assertTrue(com.example.core.MarketSessionClock.isNyOpenWhipsawWindow(ny0830))
        assertEquals(false, com.example.core.MarketSessionClock.isNyOpenWhipsawWindow(ny1400))
        assertTrue(com.example.core.MarketSessionClock.isFridayPreClose(fri1640))

        val blocked = MarketGuards.evaluateGlobalAlertSafety(
            session = MarketSession.LDN_NY_OVERLAP,
            minutesToHighImpactNews = null,
            spreadPrice = 0.25,
            atrM5 = 3.0,
            systemState = SystemState.ACTIVE,
            stressTier = StressTier.NORMAL,
            refEntryPrice = 3700.0,
            refStopLoss = 3685.0,
            minSlPct = 0.27,
            onlyPrimeSessions = false,
            epochMs = ny0830,
            blockNyOpenWhipsaw = true
        )
        assertEquals(false, blocked.isSafeForConfluenceAlert)
        assertTrue(blocked.blockingReason?.contains("NY Open") == true)

        val bypassed = MarketGuards.evaluateGlobalAlertSafety(
            session = MarketSession.LDN_NY_OVERLAP,
            minutesToHighImpactNews = null,
            spreadPrice = 0.25,
            atrM5 = 3.0,
            systemState = SystemState.ACTIVE,
            stressTier = StressTier.NORMAL,
            refEntryPrice = 3700.0,
            refStopLoss = 3685.0,
            minSlPct = 0.27,
            onlyPrimeSessions = false,
            epochMs = ny0830,
            blockNyOpenWhipsaw = false
        )
        assertEquals(true, bypassed.isSafeForConfluenceAlert)

        val asiaOk = MarketGuards.evaluateGlobalAlertSafety(
            session = MarketSession.ASIA_ACCUMULATION,
            minutesToHighImpactNews = null,
            spreadPrice = 0.25,
            atrM5 = 3.0,
            systemState = SystemState.ACTIVE,
            stressTier = StressTier.NORMAL,
            refEntryPrice = 3700.0,
            refStopLoss = 3685.0,
            minSlPct = 0.27,
            onlyPrimeSessions = false,
            epochMs = ny1400,
            blockNyOpenWhipsaw = true
        )
        assertEquals(true, asiaOk.isSafeForConfluenceAlert)
    }

    @Test
    fun backtestSkipsNyOpenWhipsawAndClosesBeforeWeekendGap() {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("America/New_York")).apply {
            set(2026, Calendar.DECEMBER, 17, 0, 0, 0) // Thursday
            set(Calendar.MILLISECOND, 0)
        }
        val baseTs = cal.timeInMillis
        val m15 = ArrayList<Candle>(210)
        var t = baseTs
        for (i in 0 until 210) {
            if (i == 130) {
                t += 48L * 60L * 60L * 1000L // Simulate a 48h weekend gap
            }
            val drift = i * 0.35 + sin(i * 0.35) * 4.0
            val o = 3700.0 + drift
            val c = o + (if (i % 4 == 0) -1.5 else 2.2)
            m15.add(Candle(t, o, maxOf(o, c) + 2.5, minOf(o, c) - 2.5, c, 250.0))
            t += 900_000L
        }
        val h1 = (0 until 130).map { i ->
            val o = 3700.0 + i * 0.8
            val c = o + 0.9
            Candle(baseTs + i * 3_600_000L, o, c + 3.0, o - 2.0, c, 800.0)
        }

        val noNy = BacktestEngine.run(
            candlesM15 = m15,
            candlesH1 = h1,
            blockNyOpenWhipsaw = true,
            closeBeforeGap = true,
            skipHighVoteExhaustion = true,
            profileLabel = "!NY Test"
        )
        assertTrue(noNy.nyOpenSkippedBars > 0)
        assertTrue(noNy.note.contains("!NY Open 07–11 ET"))
        assertTrue(noNy.note.contains("window penuh 160 M15 / 120 H1"))
        val json = JSONObject(BacktestEngine.toMetricsJson(noNy))
        assertEquals(true, json.getBoolean("blockNyOpenWhipsaw"))
        assertTrue(json.getInt("nyOpenSkippedBars") > 0)
        assertEquals(true, json.getBoolean("skipHighVoteExhaustion"))
        assertEquals(true, json.getBoolean("closeBeforeGap"))
        assertEquals(8, json.getJSONArray("rows").length())
    }
}
