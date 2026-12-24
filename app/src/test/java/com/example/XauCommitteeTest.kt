package com.example

import com.example.core.ApexDirection
import com.example.core.ApexQuantSignal
import com.example.core.BacktestHypothesisRecord
import com.example.core.ChronoFixSignal
import com.example.core.DeskVote
import com.example.core.EngineSnapshot
import com.example.core.EntropyKalmanSignal
import com.example.core.FeedSource
import com.example.core.GlobalSafetyCheck
import com.example.core.HypothesisRegistryCodec
import com.example.core.LiveQuote
import com.example.core.MacroEngineSignal
import com.example.core.MarketRegime
import com.example.core.MarketSession
import com.example.core.PlaybookType
import com.example.core.RecapPeriod
import com.example.core.RelValSpreadSignal
import com.example.core.SignalDirection
import com.example.core.SignalRecapSummary
import com.example.core.SignalStatus
import com.example.core.SmtDivergenceState
import com.example.core.TradingSignal
import com.example.core.XauCommittee
import com.example.data.ai.OfflineDisciplineEvaluator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class XauCommitteeTest {

    private val baseTs = 1_766_400_000_000L

    private fun apex(dir: ApexDirection, actionable: Boolean = true) = ApexQuantSignal(
        idempotencyKey = "APEX-$dir",
        timestampMs = baseTs,
        direction = dir,
        convictionPct = 78,
        entryPrice = 3000.0,
        stopLoss = if (dir == ApexDirection.SELL) 3010.0 else 2990.0,
        tp1Price = if (dir == ApexDirection.SELL) 2980.0 else 3020.0,
        tp2Price = if (dir == ApexDirection.SELL) 2970.0 else 3030.0,
        netRr = 1.9,
        supertrendM15Bull = dir == ApexDirection.BUY,
        supertrendH1Bull = dir == ApexDirection.BUY,
        hmaSlope = if (dir == ApexDirection.SELL) -0.4 else 0.4,
        linRegSlope = if (dir == ApexDirection.SELL) -0.3 else 0.3,
        linRegR2 = 0.72,
        donchianPosPct = if (dir == ApexDirection.SELL) 15.0 else 85.0,
        clvOrderflowImbalance = if (dir == ApexDirection.SELL) -0.5 else 0.5,
        factors = emptyList(),
        summary = "Apex test",
        isActionable = actionable
    )

    private fun mainSig(dir: SignalDirection = SignalDirection.BUY) = TradingSignal(
        idempotencyKey = "ZF-$dir",
        timestampMs = baseTs,
        expiresAtMs = baseTs + 900_000L,
        playbook = PlaybookType.A_TREND,
        direction = dir,
        entryPrice = 3000.0,
        stopLoss = if (dir == SignalDirection.SELL) 3010.0 else 2990.0,
        tp1Price = if (dir == SignalDirection.SELL) 2980.0 else 3020.0,
        tp2Price = if (dir == SignalDirection.SELL) 2970.0 else 3030.0,
        netRr = 1.9,
        grossRr = 2.0,
        suggestedLots = 0.05,
        riskPctUsed = 0.5,
        atrM15 = 5.0,
        spreadAtSignal = 0.40,
        sRawAtSignal = 0.8,
        sNormAtSignal = 0.4,
        regime = MarketRegime.TRENDING,
        session = MarketSession.LDN_NY_OVERLAP,
        htfBias = if (dir == SignalDirection.SELL) "BEARISH" else "BULLISH",
        smtState = SmtDivergenceState.NONE,
        status = SignalStatus.ACTIVE,
        rationale = "ZF test"
    )

    private fun macroSig(
        dir: ApexDirection = ApexDirection.BUY,
        summary: String = "DXY melemah"
    ) = MacroEngineSignal(
        idempotencyKey = "MACRO-$dir",
        timestampMs = baseTs,
        direction = dir,
        convictionPct = 70,
        dxyVote = 1,
        yieldVote = 1,
        silverVote = 0,
        smtVote = 0,
        factors = emptyList(),
        summary = summary,
        isActionable = true
    )

    private fun relValSig(
        dir: ApexDirection = ApexDirection.BUY,
        onlineInputs: Int = 2,
        summary: String = "GSR mendukung BUY"
    ) = RelValSpreadSignal(
        idempotencyKey = "RELVAL-$dir",
        timestampMs = baseTs,
        direction = dir,
        convictionPct = 68,
        entryPrice = 3000.0,
        stopLoss = 2990.0,
        tp1Price = 3020.0,
        tp2Price = 3030.0,
        netRr = 1.9,
        gsrSpreadPct = 0.5,
        dxyAlphaPct = 0.3,
        basisOffsetUsd = 1.2,
        onlineInputs = onlineInputs,
        factors = emptyList(),
        summary = summary,
        isActionable = true
    )

    private fun chronoSig(
        dir: ApexDirection = ApexDirection.BUY,
        isPrimeWindow: Boolean = true
    ) = ChronoFixSignal(
        idempotencyKey = "CHRONO-$dir",
        timestampMs = baseTs,
        direction = dir,
        convictionPct = 70,
        entryPrice = 3000.0,
        stopLoss = 2990.0,
        tp1Price = 3020.0,
        tp2Price = 3030.0,
        netRr = 1.9,
        windowLabel = "LDN-NY",
        asianSweepState = "RECLAIM",
        orbState = "BULL",
        isPrimeWindow = isPrimeWindow,
        factors = emptyList(),
        summary = "Chrono test",
        isActionable = true
    )

    private fun entropySig(
        dir: ApexDirection = ApexDirection.BUY,
        regimeMode: String = "TREND"
    ) = EntropyKalmanSignal(
        idempotencyKey = "ENT-$dir",
        timestampMs = baseTs,
        direction = dir,
        convictionPct = 72,
        entryPrice = 3000.0,
        stopLoss = 2990.0,
        tp1Price = 3020.0,
        tp2Price = 3030.0,
        netRr = 1.9,
        hurstExponent = 0.62,
        permEntropy = 0.45,
        kalmanVelocityBps = 2.1,
        innovationZ = 1.4,
        phUp = true,
        phDown = false,
        changePointLabel = "UP",
        gkVarianceRatio = 1.2,
        tailSkewness = 0.1,
        regimeMode = regimeMode,
        summary = "Entropy test",
        isActionable = true
    )

    private fun sampleQuote() = LiveQuote(
        bid = 2999.8,
        ask = 3000.2,
        mid = 3000.0,
        spreadPrice = 0.40,
        quoteTimestampMs = baseTs,
        receivedAtMs = baseTs,
        source = FeedSource.YAHOO_GCF
    )

    @Test
    fun committee_buyConsensusWithSafeRiskReturnsBuy() {
        val snapshot = EngineSnapshot(
            quote = sampleQuote(),
            apexSignal = apex(ApexDirection.BUY),
            activeSignal = mainSig(SignalDirection.BUY),
            globalSafety = GlobalSafetyCheck(true, null),
            staleTickSec = 3.0,
            vaultChecksum = "abcdef1234567890"
        )
        val verdict = XauCommittee.evaluate(snapshot)
        assertEquals(DeskVote.BUY, verdict.overallVote)
        assertEquals(4, verdict.seats.size)
        assertEquals(DeskVote.BUY, verdict.seats.first { it.id == "STRUCT" }.vote)
        assertEquals(DeskVote.BUY, verdict.seats.first { it.id == "STAT" }.vote)
        assertEquals(DeskVote.NEUTRAL, verdict.seats.first { it.id == "MACRO" }.vote)
        assertEquals(DeskVote.CLEAR, verdict.seats.first { it.id == "RISK" }.vote)
        assertTrue(verdict.evidenceStamp.contains("BUKTI XAUUSD"))
        assertTrue(verdict.evidenceStamp.contains("Vault#abcdef12"))
    }

    @Test
    fun committee_riskVetoOverridesDirectionalDesks() {
        val snapshot = EngineSnapshot(
            quote = sampleQuote(),
            apexSignal = apex(ApexDirection.BUY),
            activeSignal = mainSig(SignalDirection.BUY),
            globalSafety = GlobalSafetyCheck(false, "Berita USD High-Impact 5m lagi")
        )
        val verdict = XauCommittee.evaluate(snapshot)
        assertEquals(DeskVote.VETO, verdict.overallVote)
        assertEquals(DeskVote.VETO, verdict.seats.first { it.id == "RISK" }.vote)
        assertTrue(verdict.headline.contains("Berita USD High-Impact"))
    }

    @Test
    fun committee_conflictBetweenOrInsideDesksReturnsConflict() {
        val interDeskConflict = EngineSnapshot(
            apexSignal = apex(ApexDirection.BUY),
            activeSignal = mainSig(SignalDirection.SELL),
            globalSafety = GlobalSafetyCheck(true, null)
        )
        assertEquals(DeskVote.CONFLICT, XauCommittee.evaluate(interDeskConflict).overallVote)

        val intraDeskConflict = EngineSnapshot(
            activeSignal = mainSig(SignalDirection.BUY),
            entropySignal = entropySig(ApexDirection.SELL, regimeMode = "TREND"),
            globalSafety = GlobalSafetyCheck(true, null)
        )
        val verdict = XauCommittee.evaluate(intraDeskConflict)
        assertEquals(DeskVote.CONFLICT, verdict.seats.first { it.id == "STAT" }.vote)
        assertEquals(DeskVote.CONFLICT, verdict.overallVote)
    }

    @Test
    fun committee_excludesStaleMacroNonPrimeChronoAndStandbyEntropy() {
        val snapshot = EngineSnapshot(
            macroSignal = macroSig(ApexDirection.BUY, summary = "Ditahan: data makro usang (>4 jam)"),
            relValSignal = relValSig(ApexDirection.BUY, onlineInputs = 1),
            chronoSignal = chronoSig(ApexDirection.BUY, isPrimeWindow = false),
            entropySignal = entropySig(ApexDirection.BUY, regimeMode = "STANDBY"),
            globalSafety = GlobalSafetyCheck(true, null)
        )
        val verdict = XauCommittee.evaluate(snapshot)
        assertEquals(DeskVote.NEUTRAL, verdict.overallVote)
        assertEquals(DeskVote.NEUTRAL, verdict.seats.first { it.id == "MACRO" }.vote)
        assertEquals(DeskVote.NEUTRAL, verdict.seats.first { it.id == "STAT" }.vote)
    }

    @Test
    fun hypothesisRegistryCodec_roundTripsCapsAt10AndDropsNonFinite() {
        val records = (1..12).map { i ->
            BacktestHypothesisRecord(
                id = "HYP-$i",
                timestampMs = baseTs + i * 1_000L,
                barsTested = 200 + i,
                spreadUsd = 0.45,
                slippageUsd = 0.10,
                commissionPerOzUsd = 0.05,
                isNetR = 1.5,
                oosNetR = if (i == 1) Double.NaN else 0.8 + i * 0.1,
                oosWinRatePct = 55.0,
                oosProfitFactor = 1.45,
                oosMaxDdR = 2.5,
                costDragPerTradeR = 0.06,
                sourceTag = "YAHOO_GCF",
                basisAnomalySkipped = i % 2 == 0
            )
        }
        val encoded = HypothesisRegistryCodec.encode(records)
        val decoded = HypothesisRegistryCodec.decode(encoded)
        // records.take(10) drops HYP-1 (NaN) -> 9 valid records retained
        assertEquals(9, decoded.size)
        assertEquals("HYP-2", decoded.first().id)
        assertEquals("HYP-10", decoded.last().id)
        assertTrue(decoded.first().basisAnomalySkipped)

        // Malformed JSON or NaN/out-of-range fields handled safely
        assertTrue(HypothesisRegistryCodec.decode("{bad").isEmpty())
        val rawCorrupt = """[{"id":"X","ts":100,"bars":50,"spread":-5,"slippage":0,"comm":0,"isR":1,"oosR":1,"oosWr":150,"oosPf":2.0,"oosDd":1,"costR":0.1,"src":"GC=F","anom":false}]"""
        val sanitized = HypothesisRegistryCodec.decode(rawCorrupt)
        assertEquals(1, sanitized.size)
        assertEquals(0.0, sanitized.first().spreadUsd, 1e-6)
        assertEquals(100.0, sanitized.first().oosWinRatePct, 1e-6)
    }

    @Test
    fun offlineEvaluator_uses3of10AndIncludesGroundingStamp() = runTest {
        val evaluator = OfflineDisciplineEvaluator()
        val recap = SignalRecapSummary(
            period = RecapPeriod.DAYS_30,
            totalSignals = 10,
            closedCount = 6,
            wins = 3,
            losses = 3,
            profitFactor = 1.10,
            totalNetR = 0.4,
            expectancyR = 0.07,
            maxDrawdownR = 1.5
        )
        val perf = evaluator.reviewPerformance(recap)
        assertFalse(perf.body.contains("3/6"))
        assertTrue(perf.body.contains("≥ 3/10"))
        assertTrue(perf.groundingStamp.contains("BUKTI JURNAL"))
        assertTrue(perf.groundingStamp.contains("PF 1.10"))

        val macro = evaluator.summarizeMacroRisk(
            EngineSnapshot(
                quote = sampleQuote(),
                globalSafety = GlobalSafetyCheck(true, null),
                vaultChecksum = "9988776655"
            )
        )
        assertTrue(macro.groundingStamp.contains("BUKTI XAUUSD"))
        assertTrue(macro.groundingStamp.contains("Vault#99887766"))
    }
}
