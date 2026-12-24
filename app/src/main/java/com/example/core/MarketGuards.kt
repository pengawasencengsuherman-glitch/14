package com.example.core

import androidx.compose.runtime.Immutable
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@Immutable
data class OverextensionCheck(
    val isOverextended: Boolean,
    val distanceAtr: Double,
    val reason: String? = null
)

@Immutable
data class PullbackEntryZone(
    val zoneLow: Double,
    val zoneHigh: Double,
    val invalidationPrice: Double,
    val label: String
)

@Immutable
data class GlobalSafetyCheck(
    val isSafeForConfluenceAlert: Boolean,
    val blockingReason: String? = null
)

@Immutable
data class MedianTradeGeometry(
    val entryPrice: Double,
    val stopLoss: Double,
    val tp1Price: Double,
    val slDistance: Double,
    val tp1Distance: Double,
    val sourceCount: Int
)

/**
 * Shared institutional safety & anti-chasing guards across ALL 10 independent engines.
 */
object MarketGuards {

    /**
     * Computes robust median SL & TP1 distances across agreeing actionable engines so a single
     * wide-stop engine (e.g. Supertrend outlier) cannot hijack consensus geometry in live or backtest.
     */
    fun buildMedianTradeGeometry(
        isBuy: Boolean,
        anchorEntry: Double,
        candidates: List<Triple<Double, Double, Double>>
    ): MedianTradeGeometry? {
        if (!anchorEntry.isFinite() || anchorEntry <= 0.0 || candidates.isEmpty()) return null
        val slDists = ArrayList<Double>(candidates.size)
        val tpDists = ArrayList<Double>(candidates.size)
        for ((entry, sl, tp1) in candidates) {
            if (!entry.isFinite() || !sl.isFinite() || !tp1.isFinite()) continue
            val sd = abs(entry - sl)
            val td = abs(tp1 - entry)
            if (sd > 0.1 && td > 0.1) {
                slDists.add(sd)
                tpDists.add(td)
            }
        }
        if (slDists.isEmpty() || tpDists.isEmpty()) return null
        val medSl = medianOf(slDists)
        val medTp = medianOf(tpDists)
        val sl = if (isBuy) anchorEntry - medSl else anchorEntry + medSl
        val tp1 = if (isBuy) anchorEntry + medTp else anchorEntry - medTp
        return MedianTradeGeometry(
            entryPrice = anchorEntry,
            stopLoss = sl,
            tp1Price = tp1,
            slDistance = medSl,
            tp1Distance = medTp,
            sourceCount = slDists.size
        )
    }

    private fun medianOf(values: List<Double>): Double {
        val sorted = values.sorted()
        val n = sorted.size
        return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2.0
    }

    /**
     * Prevents companion engines (APEX-Q, STRAT-X, PULSE-V) from screaming BUY/SELL
     * right after a blow-off spike candle or a sharp rejection wick (trap at top/bottom),
     * while still permitting healthy sustained trends.
     */
    fun checkOverextension(
        candlesM15: List<Candle>,
        entryPrice: Double,
        direction: ApexDirection,
        atr: Double,
        maxBlowoffRangeAtr: Double = 2.4
    ): OverextensionCheck {
        if (candlesM15.size < 22 || !atr.isFinite() || atr <= 0.1 || !entryPrice.isFinite() || direction == ApexDirection.NEUTRAL) {
            return OverextensionCheck(false, 0.0, null)
        }
        val startIdx = max(0, candlesM15.size - 60)
        val alpha = 2.0 / (20.0 + 1.0)
        var ema20 = candlesM15[startIdx].close
        for (i in (startIdx + 1) until candlesM15.size) {
            ema20 = alpha * candlesM15[i].close + (1.0 - alpha) * ema20
        }
        val signedDistAtr = (entryPrice - ema20) / atr

        val last = candlesM15.last()
        val liveJumpAtr = abs(entryPrice - last.close) / atr
        if (liveJumpAtr > 1.8) {
            return OverextensionCheck(
                true, abs(signedDistAtr),
                String.format(Locale.US, "Lonjakan live %.1f× ATR dari close M15 — rawan spike berita, tunggu retest!", liveJumpAtr)
            )
        }

        val range = max(last.high - last.low, 0.05)
        val body = abs(last.close - last.open)
        val upperWickRatio = (last.high - max(last.open, last.close)) / range
        val lowerWickRatio = (min(last.open, last.close) - last.low) / range

        val isBlowoffUp = direction == ApexDirection.BUY && last.close > last.open &&
            range >= atr * maxBlowoffRangeAtr && body >= atr * 1.8
        val isBlowoffDn = direction == ApexDirection.SELL && last.close < last.open &&
            range >= atr * maxBlowoffRangeAtr && body >= atr * 1.8

        if (isBlowoffUp || isBlowoffDn) {
            return OverextensionCheck(
                true, abs(signedDistAtr),
                String.format(Locale.US, "Candle lonjakan ekstrem (%.1f× ATR) — rawan koreksi tajam, tunggu retest!", range / atr)
            )
        }

        if (direction == ApexDirection.BUY && upperWickRatio > 0.58 && range > atr * 0.9) {
            return OverextensionCheck(
                true, abs(signedDistAtr),
                "Ekor penolakan atas ${(upperWickRatio * 100).toInt()}% — rawan jebakan pucuk!"
            )
        }
        if (direction == ApexDirection.SELL && lowerWickRatio > 0.58 && range > atr * 0.9) {
            return OverextensionCheck(
                true, abs(signedDistAtr),
                "Ekor penolakan bawah ${(lowerWickRatio * 100).toInt()}% — rawan jebakan dasar!"
            )
        }

        return OverextensionCheck(false, abs(signedDistAtr), null)
    }

    /**
     * Two-stage institutional entry zone: computes a realistic pullback discount band
     * so the trader does not chase market tops/bottoms blindly.
     */
    fun buildPullbackZone(
        direction: SignalDirection,
        entryPrice: Double,
        stopLoss: Double,
        atrM15: Double
    ): PullbackEntryZone {
        val safeAtr = atrM15.coerceAtLeast(1.5)
        return if (direction == SignalDirection.BUY) {
            val low = max(stopLoss + safeAtr * 0.35, entryPrice - safeAtr * 0.55)
            val high = entryPrice + safeAtr * 0.10
            PullbackEntryZone(
                zoneLow = min(low, high),
                zoneHigh = max(low, high),
                invalidationPrice = stopLoss,
                label = String.format(Locale.US, "Area BUY ideal: %.2f – %.2f", min(low, high), max(low, high))
            )
        } else {
            val low = entryPrice - safeAtr * 0.10
            val high = min(stopLoss - safeAtr * 0.35, entryPrice + safeAtr * 0.55)
            PullbackEntryZone(
                zoneLow = min(low, high),
                zoneHigh = max(low, high),
                invalidationPrice = stopLoss,
                label = String.format(Locale.US, "Area SELL ideal: %.2f – %.2f", min(low, high), max(low, high))
            )
        }
    }

    /**
     * Hard Global Safety Gate applied to ALL confluence push/voice alerts (including companion-only).
     * Eliminates false-alarm signals during NFP/CPI news spikes, rollover, weekend, cooldown,
     * narrow-SL noise, optional NY Open whipsaw window, or wide spreads.
     */
    fun evaluateGlobalAlertSafety(
        session: MarketSession,
        minutesToHighImpactNews: Double?,
        spreadPrice: Double,
        atrM5: Double,
        systemState: SystemState,
        stressTier: StressTier,
        refEntryPrice: Double? = null,
        refStopLoss: Double? = null,
        minSlPct: Double = 0.0,
        onlyPrimeSessions: Boolean = false,
        epochMs: Long? = null,
        blockNyOpenWhipsaw: Boolean = false
    ): GlobalSafetyCheck {
        val slPct = if (
            minSlPct > 0.0 &&
            refEntryPrice != null && refStopLoss != null &&
            refEntryPrice.isFinite() && refStopLoss.isFinite() &&
            refEntryPrice > 0.0
        ) {
            (abs(refEntryPrice - refStopLoss) / refEntryPrice) * 100.0
        } else null

        val inNyWhipsaw = blockNyOpenWhipsaw && epochMs != null && MarketSessionClock.isNyOpenWhipsawWindow(epochMs)

        return when {
            session == MarketSession.WEEKEND_STANDBY ->
                GlobalSafetyCheck(false, "Pasar tutup akhir pekan (Standby 24/5).")
            session == MarketSession.ROLLOVER_BLACKOUT ->
                GlobalSafetyCheck(false, "Jam Rollover Blackout — alert ditahan agar bebas spread ekstrem.")
            systemState == SystemState.COOLDOWN || systemState == SystemState.HALTED_LOCK ->
                GlobalSafetyCheck(false, "Proteksi ${systemState.label} aktif — alert baru dibekukan.")
            stressTier == StressTier.FRACTURE ->
                GlobalSafetyCheck(false, "Stres pasar ekstrem (Fracture ≥ P95) — alert dibekukan.")
            minutesToHighImpactNews != null && minutesToHighImpactNews in -15.0..15.0 ->
                GlobalSafetyCheck(false, String.format(Locale.US, "Berita USD High-Impact (%.0f mnt) — alert ditahan!", minutesToHighImpactNews))
            !spreadPrice.isFinite() || spreadPrice < 0.0 ->
                GlobalSafetyCheck(false, "Data spread tidak valid — alert ditahan.")
            atrM5 > 0.25 && (spreadPrice / atrM5) > 0.22 ->
                GlobalSafetyCheck(false, String.format(Locale.US, "Spread melebar (%.0f%% ATR_M5) — alert ditahan.", (spreadPrice / atrM5) * 100.0))
            inNyWhipsaw ->
                GlobalSafetyCheck(false, "Guard Whipsaw NY Open (07:00–11:00 ET) aktif — alert ditahan saat sapuan macro/COMEX.")
            onlyPrimeSessions && session != MarketSession.LONDON_KILLZONE && session != MarketSession.NY_LATE_DRAIN ->
                GlobalSafetyCheck(false, "Filter sesi aktif (${session.label}) — tunggu London Killzone / NY Akhir.")
            slPct != null && slPct < minSlPct ->
                GlobalSafetyCheck(false, String.format(Locale.US, "SL terlalu sempit (%.2f%% < %.2f%%) — rawan tersapu noise M15!", slPct, minSlPct))
            else -> GlobalSafetyCheck(true, null)
        }
    }
}
