package com.example

import com.example.core.AdaptiveWeightTracker
import com.example.core.ApexDirection
import com.example.core.BacktestEngine
import com.example.core.BackupPayload
import com.example.core.BackupSerializer
import com.example.core.BasisCalibrator
import com.example.core.Candle
import com.example.core.ConfluenceStatus
import com.example.core.DualEngineComparison
import com.example.core.DualEngineConfluence
import com.example.core.EngineSnapshot
import com.example.core.FeedSource
import com.example.core.GlobalSafetyCheck
import com.example.core.Indicators
import com.example.core.LiveQuote
import com.example.core.MacroSnapshot
import com.example.core.MarketRegime
import com.example.core.MarketSession
import com.example.core.PlaybookType
import com.example.core.RelValSpreadEngine
import com.example.core.RuntimeStateCodec
import com.example.core.PersistedRuntimeState
import com.example.core.ShadowPositionEvaluator
import com.example.core.ShadowPositionRecord
import com.example.core.ShadowStepResult
import com.example.core.SignalAutoResolver
import com.example.core.SignalDirection
import com.example.core.SignalStatus
import com.example.core.SimpleActionVerdict
import com.example.core.SmtDivergenceState
import com.example.core.ApexQuantSignal
import com.example.core.TradingSignal
import com.example.data.FreeMarketClient
import com.example.data.local.SettingsStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecurityAndQuantAuditTest {

    private fun sampleSignal(
        key: String = "AUDIT-001",
        dir: SignalDirection = SignalDirection.BUY,
        entry: Double = 3000.0,
        sl: Double = 2990.0,
        tp1: Double = 3020.0,
        spread: Double = 0.50,
        ts: Long = 1_766_400_000_000L
    ) = TradingSignal(
        idempotencyKey = key,
        timestampMs = ts,
        expiresAtMs = ts + 900_000L,
        playbook = PlaybookType.A_TREND,
        direction = dir,
        entryPrice = entry,
        stopLoss = sl,
        tp1Price = tp1,
        tp2Price = entry + 30.0,
        netRr = 1.9,
        grossRr = 2.0,
        suggestedLots = 0.05,
        riskPctUsed = 0.5,
        atrM15 = 5.0,
        spreadAtSignal = spread,
        sRawAtSignal = 0.8,
        sNormAtSignal = 0.4,
        regime = MarketRegime.TRENDING,
        session = MarketSession.LDN_NY_OVERLAP,
        htfBias = "BULLISH",
        smtState = SmtDivergenceState.NONE,
        status = SignalStatus.ACTIVE,
        rationale = "Audit regression signal"
    )

    private fun quote(mid: Double, spread: Double = 0.40, ts: Long = 1_766_400_000_000L) = LiveQuote(
        bid = mid - spread / 2.0,
        ask = mid + spread / 2.0,
        mid = mid,
        spreadPrice = spread,
        quoteTimestampMs = ts,
        receivedAtMs = ts,
        source = FeedSource.YAHOO_GCF
    )

    @Test
    fun backupSerializer_verifiesFullSha256AndRejectsTamperedOrInvalidInputs() {
        val valid = BackupPayload(
            version = BackupSerializer.SUPPORTED_VERSION,
            exportedAtMs = 1_766_400_000_000L,
            signals = listOf(sampleSignal()),
            adaptiveWeightsJson = AdaptiveWeightTracker.serialize(AdaptiveWeightTracker.emptyMap()),
            shadowWins = 3,
            shadowLosses = 2,
            shadowNetR = 1.4,
            equityUsd = 5000.0,
            baseRiskPct = 0.5,
            brokerSpreadOffsetUsd = 0.0,
            brokerPriceOffsetUsd = 0.0,
            minConfluenceAlerts = 3
        )
        val encoded = BackupSerializer.encode(valid)
        val root = JSONObject(encoded)
        val hash = root.getString("integritySha256")
        assertEquals(64, hash.length)
        assertTrue(hash.all { it in '0'..'9' || it in 'a'..'f' })

        val decoded = BackupSerializer.decode(encoded)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.signals.size)

        // Tamper equity without updating SHA-256 -> MUST be rejected
        val tampered = JSONObject(encoded).put("equityUsd", 99999.0).toString()
        assertNull(BackupSerializer.decode(tampered))

        // Remove SHA-256 -> MUST be rejected
        val noHash = JSONObject(encoded).apply { remove("integritySha256") }.toString()
        assertNull(BackupSerializer.decode(noHash))

        // Oversized payload -> MUST be rejected
        val huge = "x".repeat(BackupSerializer.MAX_BACKUP_BYTES + 16)
        assertNull(BackupSerializer.decode(huge))

        // Re-sign invalid domain signal (sl == entry) -> MUST be rejected by domain check
        val badSig = BackupSerializer.encode(valid.copy(signals = listOf(sampleSignal(sl = 3000.0))))
        assertNull(BackupSerializer.decode(badSig))
    }

    @Test
    fun adaptiveWeightTracker_strictParserRejectsCorruptedJson() {
        assertNull(AdaptiveWeightTracker.deserializeStrict("{broken"))
        assertNull(AdaptiveWeightTracker.deserializeStrict("""{"ZF":"not-an-object"}"""))
        assertNull(AdaptiveWeightTracker.deserializeStrict("""{"ZF":{"w":-1,"l":0,"b":0,"r":0.0}}"""))
        val ok = AdaptiveWeightTracker.deserializeStrict("""{"ZF":{"w":2,"l":1,"b":0,"r":1.2}}""")
        assertNotNull(ok)
        assertEquals(2, ok!!["ZF"]?.wins)
    }

    @Test
    fun indicators_sha256HexReturnsFullDigest() {
        val full = Indicators.sha256Hex("zuhri-audit")
        assertEquals(64, full.length)
        assertEquals(full.take(12), Indicators.sha256Short("zuhri-audit"))
    }

    @Test
    fun settingsStore_computeIsoWeekKeyHandlesYearRollover() {
        // 2024-12-30 is Monday of ISO week 2025-W01 (not 2024-W01!)
        assertEquals("2025-W01", SettingsStore.computeIsoWeekKey("2024-12-30"))
        // 2026-01-01 is Thursday of ISO week 2026-W01
        assertEquals("2026-W01", SettingsStore.computeIsoWeekKey("2026-01-01"))
        // 2027-01-01 is Friday of ISO week 2026-W53
        assertEquals("2026-W53", SettingsStore.computeIsoWeekKey("2027-01-01"))
    }

    @Test
    fun signalAutoResolver_skipsMidBarEntryCandleAndDeductsCostConsistently() {
        val barOpen = 1_766_400_000_000L
        val midBarEntry = barOpen + 5 * 60_000L // fired 5 min after bar opened
        val sig = sampleSignal(entry = 3000.0, sl = 2990.0, tp1 = 3020.0, spread = 0.50, ts = midBarEntry)

        // Pre-entry wick inside entry candle MUST NOT falsely resolve SL (no lookahead!)
        val entryCandle = Candle(barOpen, 3000.0, 3002.0, 2985.0, 3001.0, 100.0)
        val noLookahead = SignalAutoResolver.evaluateSignal(
            signal = sig,
            quote = null,
            candlesM15AfterSignal = listOf(entryCandle),
            nowMs = barOpen + 16 * 60_000L,
            alreadyMovedToBe = false,
            costPerOzUsd = 0.50
        )
        assertNull(noLookahead)

        // Post-entry candle hitting SL deducts costR (0.50 / 10.0 = 0.05R) -> -1.05R
        val nextCandle = Candle(barOpen + 15 * 60_000L, 3000.0, 3001.0, 2988.0, 2990.0, 100.0)
        val loss = SignalAutoResolver.evaluateSignal(
            signal = sig,
            quote = null,
            candlesM15AfterSignal = listOf(entryCandle, nextCandle),
            nowMs = barOpen + 31 * 60_000L,
            alreadyMovedToBe = false,
            costPerOzUsd = 0.50
        )
        assertEquals(SignalStatus.LOSS, loss?.newStatus)
        assertEquals(-1.05, loss?.realizedR ?: 0.0, 1e-6)

        // BE exit also deducts costR (-0.05R)
        val be = SignalAutoResolver.evaluateSignal(
            signal = sig,
            quote = quote(mid = 2999.8, spread = 0.4, ts = midBarEntry + 60_000L),
            candlesM15AfterSignal = emptyList(),
            nowMs = midBarEntry + 60_000L,
            alreadyMovedToBe = true,
            costPerOzUsd = 0.50
        )
        assertEquals(SignalStatus.BREAKEVEN, be?.newStatus)
        assertEquals(-0.05, be?.realizedR ?: 0.0, 1e-6)
    }

    @Test
    fun shadowEvaluator_deductsCostAndTriggersTimeStopAndPersistsOpenedAt() {
        val openTs = 1_766_400_000_000L
        val rec = ShadowPositionRecord(
            key = "SH-1",
            dir = SignalDirection.BUY,
            entry = 3000.0,
            sl = 2990.0,
            tp1 = 3020.0,
            engines = setOf("ZF", "APEX"),
            movedToBe = false,
            openedAtMs = openTs
        )

        // SL hit with $0.50/oz cost on $10 SL -> -1.05R
        val slRes = ShadowPositionEvaluator.step(rec, quote(mid = 2989.5, spread = 0.40), costPerOzUsd = 0.50)
        assertTrue(slRes is ShadowStepResult.HitSl)
        assertEquals(-1.05, (slRes as ShadowStepResult.HitSl).realizedR, 1e-6)

        // Timeout after 6 hours -> TimeStop with cost deducted
        val tsRes = ShadowPositionEvaluator.step(
            rec,
            quote(mid = 3002.2, spread = 0.40),
            costPerOzUsd = 0.50,
            nowMs = openTs + ShadowPositionEvaluator.DEFAULT_MAX_HOLD_MS
        )
        assertTrue(tsRes is ShadowStepResult.TimeStop)
        // Bid = 3002.0 -> +0.20R - 0.05R = +0.15R
        assertEquals(0.15, (tsRes as ShadowStepResult.TimeStop).realizedR, 1e-6)

        // RuntimeStateCodec round-trips openedAtMs
        val encoded = RuntimeStateCodec.encode(PersistedRuntimeState(activeShadows = listOf(rec)))
        val decoded = RuntimeStateCodec.decode(encoded)
        assertEquals(openTs, decoded.activeShadows.first().openedAtMs)
    }

    @Test
    fun backtestEngine_includesEntropyKAndReportsIsOosMetrics() {
        val baseTs = 1_766_400_000_000L
        val m15 = (0 until 220).map { i ->
            val drift = i * 0.25 + sin(i * 0.3) * 2.0
            val o = 3000.0 + drift
            val c = o + (if (i % 3 == 0) -0.8 else 0.9)
            Candle(baseTs + i * 900_000L, o, maxOf(o, c) + 1.2, minOf(o, c) - 1.2, c, 150.0)
        }
        val h1 = (0 until 60).map { i ->
            val o = 3000.0 + i * 0.9
            val c = o + 0.8
            Candle(baseTs + i * 3_600_000L, o, c + 2.5, o - 1.5, c, 600.0)
        }
        val report = BacktestEngine.run(m15, h1)
        assertTrue(report.rows.any { it.engineName == "ENTROPY-K V1" })
        assertTrue(report.rows.any { it.engineName == "Konsensus ≥2/7" })
        assertNotNull(report.inSampleRow)
        assertNotNull(report.outOfSampleRow)
        assertTrue(report.walkForwardSummary.contains("IS "))
        assertTrue(report.walkForwardSummary.contains("OOS "))
        assertTrue(report.walkForwardSummary.contains("PF "))
    }

    @Test
    fun relValSpreadEngine_treatsZeroUpdatedAtTimestampAsStale() {
        val nowMs = 1_766_400_000_000L
        val m15 = (0 until 40).map { i ->
            val c = 3000.0 + i * 0.3
            Candle(nowMs - (40 - i) * 900_000L, c - 0.2, c + 0.5, c - 0.5, c, 100.0)
        }
        val macroZeroTs = MacroSnapshot(
            dxyChangePct = -0.8,
            us10yChangePct = -0.9,
            xagChangePct = 1.2,
            updatedAtMs = 0L
        )
        val signal = RelValSpreadEngine.evaluate(nowMs, quote(3012.0, ts = nowMs), m15, macroZeroTs)
        assertFalse(signal.isActionable)
        assertEquals(ApexDirection.NEUTRAL, signal.direction)
        assertTrue(signal.summary.contains("usang", ignoreCase = true))
    }

    @Test
    fun basisCalibrator_preservesSafetyWarningOnConfluenceWhenMainSignalExists() {
        val sig = sampleSignal()
        val conf = DualEngineComparison(
            status = ConfluenceStatus.CONFLUENCE_BUY,
            direction = SignalDirection.BUY,
            agreementCount = 5,
            totalEngines = 10,
            weightedConfidencePct = 55,
            familyCount = 4,
            totalFamilies = 7,
            summary = "KONFLUENSI KUAT 5/10 searah BUY."
        )
        val card = BasisCalibrator.buildSimpleVerdict(
            EngineSnapshot(
                activeSignal = sig,
                confluence = conf,
                globalSafety = GlobalSafetyCheck(false, "Berita USD High-Impact 3m lagi")
            )
        )
        assertEquals(SimpleActionVerdict.PENTA_BUY, card.verdict)
        assertFalse(card.verdict.headline.contains("/9"))
        assertTrue(card.verdict.headline.contains("5/10"))
        assertTrue(card.oneLineReason.contains("Berita USD High-Impact"))
    }

    @Test
    fun backupSerializer_rejectsInvertedDirectionalLevels() {
        val base = BackupPayload(
            version = BackupSerializer.SUPPORTED_VERSION,
            exportedAtMs = 1_766_400_000_000L,
            signals = emptyList(),
            adaptiveWeightsJson = AdaptiveWeightTracker.serialize(AdaptiveWeightTracker.emptyMap()),
            shadowWins = 0,
            shadowLosses = 0,
            shadowNetR = 0.0,
            equityUsd = 5000.0,
            baseRiskPct = 0.5,
            brokerSpreadOffsetUsd = 0.0,
            brokerPriceOffsetUsd = 0.0,
            minConfluenceAlerts = 3
        )
        // BUY with stopLoss above entry
        val badBuySl = sampleSignal(dir = SignalDirection.BUY, entry = 3000.0, sl = 3010.0, tp1 = 3020.0)
        assertNull(BackupSerializer.decode(BackupSerializer.encode(base.copy(signals = listOf(badBuySl)))))
        // BUY with tp1 below entry
        val badBuyTp = sampleSignal(dir = SignalDirection.BUY, entry = 3000.0, sl = 2990.0, tp1 = 2995.0)
        assertNull(BackupSerializer.decode(BackupSerializer.encode(base.copy(signals = listOf(badBuyTp)))))
        // SELL with stopLoss below entry
        val badSellSl = sampleSignal(dir = SignalDirection.SELL, entry = 3000.0, sl = 2990.0, tp1 = 2980.0).copy(tp2Price = 2970.0)
        assertNull(BackupSerializer.decode(BackupSerializer.encode(base.copy(signals = listOf(badSellSl)))))
        // SELL valid ordering -> accepted
        val okSell = sampleSignal(dir = SignalDirection.SELL, entry = 3000.0, sl = 3010.0, tp1 = 2980.0).copy(tp2Price = 2970.0)
        assertNotNull(BackupSerializer.decode(BackupSerializer.encode(base.copy(signals = listOf(okSell)))))
    }

    @Test
    fun indicators_rsi14ReturnsNeutralOnFlatSeriesAnd100OnPureGain() {
        val flat = List(20) { 3000.0 }
        assertEquals(50.0, Indicators.rsi14(flat), 1e-6)
        val pureGain = List(20) { 3000.0 + it }
        assertEquals(100.0, Indicators.rsi14(pureGain), 1e-6)
    }

    @Test
    fun signalAutoResolver_deductsExcessLiveCostOnWinOutcomes() {
        val sig = sampleSignal(entry = 3000.0, sl = 2990.0, tp1 = 3020.0, spread = 0.50)
        // Baseline costPerOzUsd == spreadAtSignal (0.50) -> preserves netRr 1.90
        val winBase = SignalAutoResolver.evaluateSignal(
            signal = sig,
            quote = quote(mid = 3020.5, spread = 0.40, ts = sig.timestampMs + 60_000L),
            candlesM15AfterSignal = emptyList(),
            nowMs = sig.timestampMs + 60_000L,
            alreadyMovedToBe = false,
            costPerOzUsd = 0.50
        )
        assertEquals(SignalStatus.WIN, winBase?.newStatus)
        assertEquals(1.90, winBase?.realizedR ?: 0.0, 1e-6)

        // Higher live costPerOzUsd = 1.50 -> excessCostR = (1.50 - 0.50) / 10.0 = 0.10R -> 1.80R
        val winExcess = SignalAutoResolver.evaluateSignal(
            signal = sig,
            quote = quote(mid = 3020.5, spread = 0.40, ts = sig.timestampMs + 60_000L),
            candlesM15AfterSignal = emptyList(),
            nowMs = sig.timestampMs + 60_000L,
            alreadyMovedToBe = false,
            costPerOzUsd = 1.50
        )
        assertEquals(SignalStatus.WIN, winExcess?.newStatus)
        assertEquals(1.80, winExcess?.realizedR ?: 0.0, 1e-6)
    }

    @Test
    fun dualEngineConfluence_conflictSetsAgreementCountToZero() {
        val buyMain = sampleSignal(dir = SignalDirection.BUY)
        val sellApex = ApexQuantSignal(
            idempotencyKey = "APEX-SELL-1",
            timestampMs = buyMain.timestampMs,
            direction = ApexDirection.SELL,
            convictionPct = 82,
            entryPrice = 3000.0,
            stopLoss = 3010.0,
            tp1Price = 2980.0,
            tp2Price = 2970.0,
            netRr = 1.9,
            supertrendM15Bull = false,
            supertrendH1Bull = false,
            hmaSlope = -0.4,
            linRegSlope = -0.3,
            linRegR2 = 0.72,
            donchianPosPct = 15.0,
            clvOrderflowImbalance = -0.5,
            factors = emptyList(),
            summary = "Sell setup",
            isActionable = true
        )
        val conflict = DualEngineConfluence.compare(
            mainSignal = buyMain,
            mainHtfBias = "BULLISH",
            companion = sellApex
        )
        assertEquals(ConfluenceStatus.CONFLICT, conflict.status)
        assertEquals(0, conflict.agreementCount)
        assertEquals(0, conflict.weightedConfidencePct)
        assertEquals(0, conflict.calibratedEdgeScore)
    }

    @Test
    fun freeMarketClient_normalizesSwissquoteTsAndTracksPaxgKlinesSeparately() {
        val client = FreeMarketClient()
        val healthNames = client.getHealthSnapshot().map { it.name }
        assertTrue(healthNames.any { it.contains("Klines", ignoreCase = true) })

        val epochSec = 1_766_400_000L
        val bodySec = """[{"ts":$epochSec,"spreadProfilePrices":[{"spreadProfile":"prime","bid":3000.1,"ask":3000.4}]}]"""
        val qSec = client.parseSwissquoteBbo(bodySec, latencyMs = 45L)
        assertNotNull(qSec)
        assertEquals(epochSec * 1000L, qSec!!.quoteTimestampMs)

        val bodyZero = """[{"ts":0,"spreadProfilePrices":[{"spreadProfile":"prime","bid":3000.1,"ask":3000.4}]}]"""
        val qZero = client.parseSwissquoteBbo(bodyZero, latencyMs = 45L)
        assertNotNull(qZero)
        assertTrue(qZero!!.quoteTimestampMs > 1_000_000_000_000L)
    }
}
