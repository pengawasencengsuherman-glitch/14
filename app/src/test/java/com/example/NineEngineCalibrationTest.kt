package com.example

import com.example.core.AdaptiveWeightTracker
import com.example.core.ApexDirection
import com.example.core.ApexQuantSignal
import com.example.core.BackupPayload
import com.example.core.BackupSerializer
import com.example.core.BasisCalibrator
import com.example.core.Candle
import com.example.core.ChronoFixEngine
import com.example.core.ConfluenceStatus
import com.example.core.DualEngineConfluence
import com.example.core.EngineSnapshot
import com.example.core.FeedSource
import com.example.core.GlobalSafetyCheck
import com.example.core.LiveQuote
import com.example.core.MacroEngineSignal
import com.example.core.MacroSnapshot
import com.example.core.MarketRegime
import com.example.core.MarketSession
import com.example.core.PlaybookType
import com.example.core.PulseVolSignal
import com.example.core.RelValSpreadEngine
import com.example.core.SignalDirection
import com.example.core.SignalStatus
import com.example.core.SimpleActionVerdict
import com.example.core.SmtDivergenceState
import com.example.core.SpectraQuantSignal
import com.example.core.StratStructSignal
import com.example.core.TradingSignal
import com.example.core.VortexMicroSignal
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NineEngineCalibrationTest {

    private fun utcMs(year: Int, monthZeroBased: Int, day: Int, hour: Int, minute: Int): Long {
        return Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(year, monthZeroBased, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun sampleQuote(mid: Double, ts: Long, spread: Double = 0.25) = LiveQuote(
        source = FeedSource.SWISSQUOTE_BBO,
        bid = mid - spread / 2.0,
        ask = mid + spread / 2.0,
        mid = mid,
        spreadPrice = spread,
        quoteTimestampMs = ts,
        receivedAtMs = ts,
        latencyMs = 35L
    )

    private fun sampleMainSignal(ts: Long, dir: SignalDirection = SignalDirection.BUY) = TradingSignal(
        idempotencyKey = "ZF-9E",
        timestampMs = ts,
        expiresAtMs = ts + 1_800_000L,
        playbook = PlaybookType.A_TREND,
        direction = dir,
        entryPrice = 3600.0,
        stopLoss = if (dir == SignalDirection.BUY) 3594.0 else 3606.0,
        tp1Price = if (dir == SignalDirection.BUY) 3610.5 else 3589.5,
        tp2Price = if (dir == SignalDirection.BUY) 3618.0 else 3582.0,
        netRr = 1.65,
        grossRr = 1.75,
        suggestedLots = 0.05,
        riskPctUsed = 0.5,
        atrM15 = 3.2,
        spreadAtSignal = 0.25,
        sRawAtSignal = 0.8,
        sNormAtSignal = 0.4,
        regime = MarketRegime.TRENDING,
        session = MarketSession.LDN_NY_OVERLAP,
        htfBias = if (dir == SignalDirection.BUY) "BULLISH" else "BEARISH",
        smtState = SmtDivergenceState.NONE,
        status = SignalStatus.ACTIVE
    )

    private fun sampleApex(ts: Long, dir: ApexDirection = ApexDirection.BUY) = ApexQuantSignal(
        "APX-9E", ts, dir, 80, 3600.0, 3594.0, 3610.5, 3618.0, 1.65,
        true, true, 0.5, 0.4, 0.82, 75.0, 0.4, emptyList(), "APX", true
    )

    private fun sampleStrat(ts: Long, dir: ApexDirection = ApexDirection.BUY) = StratStructSignal(
        "STR-9E", ts, dir, 78, 3600.0, 3594.0, 3610.5, 3618.0, 1.65,
        "BOS", "BULL", 0.5, 55.0, 48.0, "BULL", emptyList(), "STR", true
    )

    private fun samplePulse(ts: Long, dir: ApexDirection = ApexDirection.BUY) = PulseVolSignal(
        "PLS-9E", ts, dir, 76, 3600.0, 3594.0, 3610.5, 3618.0, 1.65,
        "SQZ", "FVG", 0.3, 1.2, "EXP", emptyList(), "PLS", true
    )

    private fun sampleMacro(ts: Long, dir: ApexDirection = ApexDirection.BUY) = MacroEngineSignal(
        "MAC-9E", ts, dir, 72, 1, 1, 1, 0, emptyList(), "MAC online", true, true
    )

    private fun sampleSpectra(ts: Long, dir: ApexDirection = ApexDirection.BUY) = SpectraQuantSignal(
        "SPC-9E", ts, dir, 75, 3600.0, 3594.0, 3610.5, 3618.0, 1.65,
        80.0, 108.0, 0.8, "ABOVE", "M5 BULL", emptyList(), "SPC", true
    )

    private fun sampleVortex(ts: Long, dir: ApexDirection = ApexDirection.BUY) = VortexMicroSignal(
        "VTX-9E", ts, dir, 80, 3600.0, 3594.0, 3610.5, 3618.0, 1.65,
        1.18, true, 62.0, "OB BULL", 3597.5, emptyList(), "VTX", true
    )

    @Test
    fun chronoFixEngine_respectsWeekendAndRolloverAndRunsUltraFast() {
        // Wednesday 2026-06-10 14:00 UTC => London 15:00 BST (LDN PM FIX) & NY 10:00 EDT
        val primeTs = utcMs(2026, Calendar.JUNE, 10, 14, 0)
        // Build 36 M15 bars ending with a bullish Asian low sweep & reclaim
        val bars = (0 until 36).map { i ->
            val ts = primeTs - (36 - i) * 900_000L
            val o = 3600.0 + (if (i < 24) 0.0 else (i - 24) * 0.25)
            val l = if (i == 33) 3594.0 else o - 1.1
            val h = o + 1.4
            val c = if (i == 35) 3605.5 else o + 0.35
            Candle(ts, o, h, l, c, 120.0 + i * 3.0)
        }
        val quote = sampleQuote(3605.5, primeTs)
        val t0 = System.nanoTime()
        val primeSig = ChronoFixEngine.evaluate(primeTs, quote, bars, asianHigh = 3604.0, asianLow = 3596.5)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0

        assertNotNull(primeSig)
        primeSig!!
        assertTrue(primeSig.isPrimeWindow)
        assertEquals(5, primeSig.factors.size)
        assertEquals(listOf("asia_sweep", "fix_window", "orb", "sess_drift", "tod_guard"), primeSig.factors.map { it.id })
        assertTrue("CHRONO-F must be ultra-fast (<50ms JVM), got ${elapsedMs}ms", elapsedMs < 50.0)

        // Saturday => must stay non-actionable & not prime
        val weekendTs = utcMs(2026, Calendar.JUNE, 13, 14, 0)
        val weekendSig = ChronoFixEngine.evaluate(weekendTs, sampleQuote(3605.5, weekendTs), bars, asianHigh = 3604.0, asianLow = 3596.5)!!
        assertFalse(weekendSig.isPrimeWindow)
        assertFalse(weekendSig.isActionable)
        assertEquals(ApexDirection.NEUTRAL, weekendSig.direction)

        // Rollover UTC 21:30 => must stay non-actionable & not prime
        val rolloverTs = utcMs(2026, Calendar.JUNE, 10, 21, 30)
        val rolloverSig = ChronoFixEngine.evaluate(rolloverTs, sampleQuote(3605.5, rolloverTs), bars, asianHigh = 3604.0, asianLow = 3596.5)!!
        assertFalse(rolloverSig.isPrimeWindow)
        assertFalse(rolloverSig.isActionable)
        assertEquals(ApexDirection.NEUTRAL, rolloverSig.direction)
    }

    @Test
    fun relValSpreadEngine_staysHonestlyOfflineAndDetectsAlignedBullishSpread() {
        val baseTs = utcMs(2026, Calendar.JUNE, 10, 14, 0)
        // Strong XAU rally (~+0.79% over 15 bars) genuinely outperforming DXY-implied return (~+0.45%)
        val xauBars = (0 until 32).map { i ->
            val o = 3550.0 + i * 1.90
            Candle(baseTs - (32 - i) * 900_000L, o, o + 2.2, o - 0.8, o + 1.90, 100.0)
        }
        val quote = sampleQuote(xauBars.last().close, baseTs)

        // Offline (<2 cross-asset inputs) must stay non-actionable
        val offline = RelValSpreadEngine.evaluate(baseTs, quote, xauBars, MacroSnapshot(), basisOffsetUsd = 0.0)
        assertTrue(offline.onlineInputs < 2)
        assertFalse(offline.isActionable)
        assertEquals(ApexDirection.NEUTRAL, offline.direction)

        // Aligned bullish: silver outperforming (+1.25% vs ~+0.79%), DXY falling (-0.36% => positive alpha ~+0.34%),
        // yields rising while gold rallies (safe-haven bid), strong spot basis (-2.0 USD)
        val dxyBars = (0 until 32).map { i ->
            val o = 104.5 - i * 0.025
            Candle(baseTs - (32 - i) * 900_000L, o, o + 0.03, o - 0.03, o - 0.02, 50.0)
        }
        val bullMacro = MacroSnapshot(
            dxyPrice = 103.7,
            dxyChangePct = -0.60,
            us10yYield = 4.40,
            us10yChangePct = 0.55,
            xagPrice = 34.0,
            xagChangePct = 1.25,
            dxyCandles = dxyBars,
            updatedAtMs = baseTs
        )
        val bull = RelValSpreadEngine.evaluate(baseTs, quote, xauBars, bullMacro, basisOffsetUsd = -2.0)
        assertTrue(bull.onlineInputs >= 3)
        assertEquals(ApexDirection.BUY, bull.direction)
        assertTrue(bull.isActionable)
        assertTrue(bull.convictionPct >= RelValSpreadEngine.ACTIONABLE_CONVICTION_THRESHOLD)

        // Conflicting inputs (silver bearish -1.1% vs falling DXY / positive yield safe-haven) => neutral veto
        val conflictMacro = bullMacro.copy(xagChangePct = -1.10)
        val conflicted = RelValSpreadEngine.evaluate(baseTs, quote, xauBars, conflictMacro, basisOffsetUsd = -2.0)
        assertEquals(ApexDirection.NEUTRAL, conflicted.direction)
        assertFalse(conflicted.isActionable)
    }

    @Test
    fun dualEngineConfluence_dampensSameFamilyExcludesOfflineAndDetectsNonaNineOfNine() {
        val ts = utcMs(2026, Calendar.JUNE, 10, 14, 0)
        val zf = sampleMainSignal(ts, SignalDirection.BUY)
        val apex = sampleApex(ts, ApexDirection.BUY)
        val strat = sampleStrat(ts, ApexDirection.BUY)
        val pulse = samplePulse(ts, ApexDirection.BUY)
        val macro = sampleMacro(ts, ApexDirection.BUY)
        val spectra = sampleSpectra(ts, ApexDirection.BUY)
        val vortex = sampleVortex(ts, ApexDirection.BUY)

        // Same-family only (APEX-Q + STRAT-X both in TREND_STRUCT) => 0.75x dampening & familyCount == 1
        val sameFamily = DualEngineConfluence.compare(
            mainSignal = null,
            mainHtfBias = "NEUTRAL",
            companion = apex,
            thirdEngine = strat,
            regime = MarketRegime.TRENDING
        )
        assertEquals(2, sameFamily.agreementCount)
        assertEquals(1, sameFamily.familyCount)
        assertTrue(sameFamily.sameFamilyDampened)
        assertTrue(sameFamily.summary.contains("redaman 0.75×"))

        // Honest offline exclusion: off-peak CHRONO-F & offline RELVAL-G do not inflate totalEngines
        val offPeakChrono = ChronoFixEngine.evaluate(
            utcMs(2026, Calendar.JUNE, 13, 14, 0),
            sampleQuote(3600.0, ts),
            (0 until 30).map { i -> Candle(ts - (30 - i) * 900_000L, 3598.0, 3601.0, 3597.0, 3600.0, 100.0) }
        )!!
        val offlineRelVal = RelValSpreadEngine.evaluate(ts, sampleQuote(3600.0, ts), emptyList(), MacroSnapshot())
        val excluded = DualEngineConfluence.compare(
            mainSignal = zf,
            mainHtfBias = "BULLISH",
            companion = apex,
            thirdEngine = strat,
            fourthEngine = pulse,
            fifthEngine = macro,
            regime = MarketRegime.TRENDING,
            sixthEngine = spectra,
            seventhEngine = vortex,
            eighthEngine = offPeakChrono,
            ninthEngine = offlineRelVal
        )
        assertEquals(7, excluded.totalEngines)
        assertEquals(7, excluded.agreementCount)
        assertTrue(excluded.chronoLabel.startsWith("SIAGA"))
        assertEquals("OFFLINE", excluded.relValLabel)

        // Full 9/9 Nona confluence across all 6 orthogonal families
        val primeChrono = offPeakChrono.copy(
            idempotencyKey = "CHR-9E",
            direction = ApexDirection.BUY,
            convictionPct = 78,
            isPrimeWindow = true,
            isActionable = true,
            entryPrice = 3600.0,
            stopLoss = 3594.0,
            tp1Price = 3610.5,
            netRr = 1.65
        )
        val onlineRelVal = offlineRelVal.copy(
            idempotencyKey = "RVL-9E",
            direction = ApexDirection.BUY,
            convictionPct = 74,
            onlineInputs = 4,
            isActionable = true,
            entryPrice = 3600.0,
            stopLoss = 3594.0,
            tp1Price = 3610.5,
            netRr = 1.65,
            summary = "RELVAL-G online 4/4 searah BUY."
        )
        val nona = DualEngineConfluence.compare(
            mainSignal = zf,
            mainHtfBias = "BULLISH",
            companion = apex,
            thirdEngine = strat,
            fourthEngine = pulse,
            fifthEngine = macro,
            regime = MarketRegime.TRENDING,
            sixthEngine = spectra,
            seventhEngine = vortex,
            eighthEngine = primeChrono,
            ninthEngine = onlineRelVal
        )
        assertTrue(nona.isNonaConfluence)
        assertEquals(9, nona.agreementCount)
        assertEquals(9, nona.totalEngines)
        assertEquals(6, nona.familyCount)
        assertEquals(6, nona.totalFamilies)
        assertEquals(100, nona.weightedConfidencePct)
        assertEquals(100, nona.calibratedEdgeScore)
        assertFalse(nona.sameFamilyDampened)
        assertEquals(ConfluenceStatus.CONFLUENCE_BUY, nona.status)

        val verdict = BasisCalibrator.buildSimpleVerdict(
            EngineSnapshot(
                activeSignal = zf,
                apexSignal = apex,
                stratSignal = strat,
                pulseSignal = pulse,
                macroSignal = macro,
                spectraSignal = spectra,
                vortexSignal = vortex,
                chronoSignal = primeChrono,
                relValSignal = onlineRelVal,
                confluence = nona,
                globalSafety = GlobalSafetyCheck(true, null)
            )
        )
        assertEquals(SimpleActionVerdict.NONA_BUY, verdict.verdict)
        assertTrue(verdict.checklistSummary.contains("CHR:BUY"))
        assertTrue(verdict.checklistSummary.contains("RVL:BUY"))

        // Direct conflict veto zeroes familyCount & calibratedEdgeScore
        val conflict = DualEngineConfluence.compare(
            mainSignal = zf,
            mainHtfBias = "BULLISH",
            companion = apex.copy(direction = ApexDirection.SELL)
        )
        assertEquals(ConfluenceStatus.CONFLICT, conflict.status)
        assertEquals(0, conflict.familyCount)
        assertEquals(0, conflict.calibratedEdgeScore)
    }

    @Test
    fun adaptiveWeightsAndBackupSupportNineEngines() {
        assertTrue(AdaptiveWeightTracker.ENGINE_IDS.contains("CHRONO"))
        assertTrue(AdaptiveWeightTracker.ENGINE_IDS.contains("RELVAL"))
        assertTrue(AdaptiveWeightTracker.ENGINE_IDS.contains("ENTROPY"))
        assertEquals(10, AdaptiveWeightTracker.ENGINE_IDS.size)

        val encoded = BackupSerializer.encode(BackupPayload(minConfluenceAlerts = 10))
        val decoded = BackupSerializer.decode(encoded)
        assertNotNull(decoded)
        assertEquals(10, decoded!!.minConfluenceAlerts)
    }
}
