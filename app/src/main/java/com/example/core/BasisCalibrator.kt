package com.example.core

import androidx.compose.runtime.Immutable
import kotlin.math.abs

enum class SimpleActionVerdict(val headline: String, val badge: String) {
    DECA_BUY("BUY KONFLUENSI (10/10)", "10/10 SEPAKAT"),
    DECA_SELL("SELL KONFLUENSI (10/10)", "10/10 SEPAKAT"),
    NONA_BUY("BUY KONFLUENSI (9/10)", "9/10 SEPAKAT"),
    NONA_SELL("SELL KONFLUENSI (9/10)", "9/10 SEPAKAT"),
    OCTA_BUY("BUY KONFLUENSI (8/10)", "8/10 SEPAKAT"),
    OCTA_SELL("SELL KONFLUENSI (8/10)", "8/10 SEPAKAT"),
    HEPTA_BUY("BUY KONFLUENSI (7/10)", "7/10 SEPAKAT"),
    HEPTA_SELL("SELL KONFLUENSI (7/10)", "7/10 SEPAKAT"),
    HEXA_BUY("BUY KONFLUENSI (6/10)", "6/10 SEPAKAT"),
    HEXA_SELL("SELL KONFLUENSI (6/10)", "6/10 SEPAKAT"),
    PENTA_BUY("BUY KONFLUENSI (5/10)", "5/10 SEPAKAT"),
    PENTA_SELL("SELL KONFLUENSI (5/10)", "5/10 SEPAKAT"),
    QUAD_BUY("BUY KUAT (4/10)", "4/10 SEPAKAT"),
    QUAD_SELL("SELL KUAT (4/10)", "4/10 SEPAKAT"),
    TRIPLE_BUY("BUY KUAT (3+)", "3 MESIN SEPAKAT"),
    TRIPLE_SELL("SELL KUAT (3+)", "3 MESIN SEPAKAT"),
    STRONG_BUY("BUY SEARAH (2+)", "2 MESIN SEARAH"),
    STRONG_SELL("SELL SEARAH (2+)", "2 MESIN SEARAH"),
    SINGLE_BUY("BUY (1 MESIN)", "MODERAT"),
    SINGLE_SELL("SELL (1 MESIN)", "MODERAT"),
    AVOID_CONFLICT("HINDARI (KONFLIK)", "BERLAWANAN"),
    WAIT("TUNGGU", "BELUM AMAN")
}

@Immutable
data class SimpleSignalCardState(
    val verdict: SimpleActionVerdict = SimpleActionVerdict.WAIT,
    val oneLineReason: String = "Menunggu data live dan konfirmasi 10 mesin independen (7 keluarga).",
    val entryPrice: Double? = null,
    val stopLoss: Double? = null,
    val takeProfit: Double? = null,
    val safeLots: Double? = null,
    val netRr: Double? = null,
    val zoneText: String? = null,
    val checklistSummary: String = "ZF:— · APX:— · STR:— · PLS:— · MAC:— · SPC:— · VTX:— · CHR:— · RVL:— · ENT:—"
)

/**
 * Normalizes futures/proxy OHLCV candles (e.g., COMEX GC=F) onto the live Spot XAUUSD price scale.
 * Eliminates the $10-$45 futures contango basis distortion that corrupts z_drift, VWAP, Supertrend, and SL/TP.
 */
object BasisCalibrator {

    data class CalibrationResult(
        val candles: List<Candle>,
        val offsetUsd: Double,
        val wasApplied: Boolean,
        val wasSkippedAnomaly: Boolean = false,
        val rawOffsetUsd: Double = 0.0
    )

    fun alignToSpot(candles: List<Candle>, spotQuote: LiveQuote?, maxReasonableOffsetUsd: Double = 150.0): CalibrationResult {
        if (candles.isEmpty() || spotQuote == null || spotQuote.mid <= 100.0) {
            return CalibrationResult(candles, 0.0, false)
        }
        val refClose = candles.last().close
        val rawOffset = spotQuote.mid - refClose
        if (abs(rawOffset) < 0.05) {
            return CalibrationResult(candles, 0.0, false, wasSkippedAnomaly = false, rawOffsetUsd = rawOffset)
        }
        if (abs(rawOffset) > maxReasonableOffsetUsd) {
            return CalibrationResult(candles, 0.0, false, wasSkippedAnomaly = true, rawOffsetUsd = rawOffset)
        }
        val shifted = candles.map { c ->
            c.copy(
                open = c.open + rawOffset,
                high = c.high + rawOffset,
                low = c.low + rawOffset,
                close = c.close + rawOffset
            )
        }
        return CalibrationResult(shifted, rawOffset, true, wasSkippedAnomaly = false, rawOffsetUsd = rawOffset)
    }

    /**
     * Applies a precomputed basis offset from the anchor timeframe (e.g. M15) so M5/M15/H1
     * stay strictly anchored to the exact same price scale.
     */
    fun applyOffset(candles: List<Candle>, offsetUsd: Double): List<Candle> {
        if (candles.isEmpty() || !offsetUsd.isFinite() || abs(offsetUsd) < 0.05) return candles
        return candles.map { c ->
            c.copy(
                open = c.open + offsetUsd,
                high = c.high + offsetUsd,
                low = c.low + offsetUsd,
                close = c.close + offsetUsd
            )
        }
    }

    /**
     * Returns only closed candles (drops the currently forming unclosed bar to prevent wick/signal repainting).
     */
    fun closedBarsOnly(candles: List<Candle>, barDurationMs: Long, nowMs: Long): List<Candle> {
        if (candles.size < 3) return candles
        val last = candles.last()
        val elapsedSinceOpen = nowMs - last.timestampMs
        return if (elapsedSinceOpen in 0L until (barDurationMs * 95L / 100L)) {
            candles.dropLast(1)
        } else {
            candles
        }
    }

    fun buildSimpleVerdict(
        snapshot: EngineSnapshot
    ): SimpleSignalCardState {
        val main = snapshot.activeSignal
        val apex = snapshot.apexSignal
        val strat = snapshot.stratSignal
        val pulse = snapshot.pulseSignal
        val macro = snapshot.macroSignal
        val spectra = snapshot.spectraSignal
        val vortex = snapshot.vortexSignal
        val chrono = snapshot.chronoSignal
        val relVal = snapshot.relValSignal
        val entropy = snapshot.entropySignal
        val conf = snapshot.confluence

        val zfSummary = main?.let { "ZF:${it.direction.label}" }
            ?: if (!snapshot.gate.passed) "ZF:TAHAN" else "ZF:WAIT"
        val apexSummary = apex?.let {
            if (it.isActionable) "APX:${it.direction.label}" else "APX:${it.convictionPct}%"
        } ?: "APX:—"
        val stratSummary = strat?.let {
            if (it.isActionable) "STR:${it.direction.label}" else "STR:${it.convictionPct}%"
        } ?: "STR:—"
        val pulseSummary = pulse?.let {
            if (it.isActionable) "PLS:${it.direction.label}" else "PLS:${it.convictionPct}%"
        } ?: "PLS:—"
        val macroSummary = macro?.let {
            if (it.isActionable) "MAC:${it.direction.label}" else "MAC:${it.convictionPct}%"
        } ?: "MAC:—"
        val spectraSummary = spectra?.let {
            if (it.isActionable) "SPC:${it.direction.label}" else "SPC:${it.convictionPct}%"
        } ?: "SPC:—"
        val vortexSummary = vortex?.let {
            if (it.isActionable) "VTX:${it.direction.label}" else "VTX:${it.convictionPct}%"
        } ?: "VTX:—"
        val chronoSummary = chrono?.let {
            when {
                !it.isPrimeWindow -> "CHR:SIAGA"
                it.isActionable -> "CHR:${it.direction.label}"
                else -> "CHR:${it.convictionPct}%"
            }
        } ?: "CHR:—"
        val relValSummary = relVal?.let {
            when {
                it.onlineInputs < 2 -> "RVL:OFF"
                it.isActionable -> "RVL:${it.direction.label}"
                else -> "RVL:${it.convictionPct}%"
            }
        } ?: "RVL:—"
        val entropySummary = entropy?.let {
            when {
                it.regimeMode == "STANDBY" -> "ENT:OFF"
                it.isActionable -> "ENT:${it.direction.label}"
                else -> "ENT:${it.convictionPct}%"
            }
        } ?: "ENT:—"
        val checkLine = "$zfSummary · $apexSummary · $stratSummary · $pulseSummary · $macroSummary · $spectraSummary · $vortexSummary · $chronoSummary · $relValSummary · $entropySummary"

        val safetyWarning = if (!snapshot.globalSafety.isSafeForConfluenceAlert && !snapshot.globalSafety.blockingReason.isNullOrBlank()) {
            "⚠ ${snapshot.globalSafety.blockingReason} "
        } else ""
        if (!snapshot.globalSafety.isSafeForConfluenceAlert && main == null) {
            return SimpleSignalCardState(
                verdict = SimpleActionVerdict.WAIT,
                oneLineReason = snapshot.globalSafety.blockingReason ?: "Filter keamanan global menahan alert baru.",
                checklistSummary = checkLine
            )
        }

        val refEntry = main?.entryPrice
            ?: apex?.takeIf { it.isActionable }?.entryPrice
            ?: strat?.takeIf { it.isActionable }?.entryPrice
            ?: pulse?.takeIf { it.isActionable }?.entryPrice
            ?: spectra?.takeIf { it.isActionable }?.entryPrice
            ?: vortex?.takeIf { it.isActionable }?.entryPrice
            ?: chrono?.takeIf { it.isActionable }?.entryPrice
            ?: relVal?.takeIf { it.isActionable }?.entryPrice
            ?: entropy?.takeIf { it.isActionable }?.entryPrice
        val refSl = main?.stopLoss
            ?: apex?.takeIf { it.isActionable }?.stopLoss
            ?: strat?.takeIf { it.isActionable }?.stopLoss
            ?: pulse?.takeIf { it.isActionable }?.stopLoss
            ?: spectra?.takeIf { it.isActionable }?.stopLoss
            ?: vortex?.takeIf { it.isActionable }?.stopLoss
            ?: chrono?.takeIf { it.isActionable }?.stopLoss
            ?: relVal?.takeIf { it.isActionable }?.stopLoss
            ?: entropy?.takeIf { it.isActionable }?.stopLoss
        val refTp = main?.tp1Price
            ?: apex?.takeIf { it.isActionable }?.tp1Price
            ?: strat?.takeIf { it.isActionable }?.tp1Price
            ?: pulse?.takeIf { it.isActionable }?.tp1Price
            ?: spectra?.takeIf { it.isActionable }?.tp1Price
            ?: vortex?.takeIf { it.isActionable }?.tp1Price
            ?: chrono?.takeIf { it.isActionable }?.tp1Price
            ?: relVal?.takeIf { it.isActionable }?.tp1Price
            ?: entropy?.takeIf { it.isActionable }?.tp1Price
        val refRr = main?.netRr
            ?: apex?.takeIf { it.isActionable }?.netRr
            ?: strat?.takeIf { it.isActionable }?.netRr
            ?: pulse?.takeIf { it.isActionable }?.netRr
            ?: spectra?.takeIf { it.isActionable }?.netRr
            ?: vortex?.takeIf { it.isActionable }?.netRr
            ?: chrono?.takeIf { it.isActionable }?.netRr
            ?: relVal?.takeIf { it.isActionable }?.netRr
            ?: entropy?.takeIf { it.isActionable }?.netRr
        val refLots = main?.suggestedLots?.takeIf { it > 0.0 }
        val zoneTxt = snapshot.pullbackZone?.label

        return when {
            conf.isDecaConfluence && conf.direction != null -> SimpleSignalCardState(
                verdict = if (conf.direction == SignalDirection.BUY) SimpleActionVerdict.DECA_BUY else SimpleActionVerdict.DECA_SELL,
                oneLineReason = "$safetyWarning${conf.summary}",
                entryPrice = refEntry,
                stopLoss = refSl,
                takeProfit = refTp,
                safeLots = refLots,
                netRr = refRr,
                zoneText = zoneTxt,
                checklistSummary = checkLine
            )
            conf.isNonaConfluence && conf.direction != null -> SimpleSignalCardState(
                verdict = if (conf.direction == SignalDirection.BUY) SimpleActionVerdict.NONA_BUY else SimpleActionVerdict.NONA_SELL,
                oneLineReason = "$safetyWarning${conf.summary}",
                entryPrice = refEntry,
                stopLoss = refSl,
                takeProfit = refTp,
                safeLots = refLots,
                netRr = refRr,
                zoneText = zoneTxt,
                checklistSummary = checkLine
            )
            conf.isOctaConfluence && conf.direction != null -> SimpleSignalCardState(
                verdict = if (conf.direction == SignalDirection.BUY) SimpleActionVerdict.OCTA_BUY else SimpleActionVerdict.OCTA_SELL,
                oneLineReason = "$safetyWarning${conf.summary}",
                entryPrice = refEntry,
                stopLoss = refSl,
                takeProfit = refTp,
                safeLots = refLots,
                netRr = refRr,
                zoneText = zoneTxt,
                checklistSummary = checkLine
            )
            conf.isHeptaConfluence && conf.direction != null -> SimpleSignalCardState(
                verdict = if (conf.direction == SignalDirection.BUY) SimpleActionVerdict.HEPTA_BUY else SimpleActionVerdict.HEPTA_SELL,
                oneLineReason = "$safetyWarning${conf.summary}",
                entryPrice = refEntry,
                stopLoss = refSl,
                takeProfit = refTp,
                safeLots = refLots,
                netRr = refRr,
                zoneText = zoneTxt,
                checklistSummary = checkLine
            )
            conf.isHexaConfluence && conf.direction != null -> SimpleSignalCardState(
                verdict = if (conf.direction == SignalDirection.BUY) SimpleActionVerdict.HEXA_BUY else SimpleActionVerdict.HEXA_SELL,
                oneLineReason = "$safetyWarning${conf.summary}",
                entryPrice = refEntry,
                stopLoss = refSl,
                takeProfit = refTp,
                safeLots = refLots,
                netRr = refRr,
                zoneText = zoneTxt,
                checklistSummary = checkLine
            )
            conf.isPentaConfluence && conf.direction != null -> SimpleSignalCardState(
                verdict = if (conf.direction == SignalDirection.BUY) SimpleActionVerdict.PENTA_BUY else SimpleActionVerdict.PENTA_SELL,
                oneLineReason = "$safetyWarning${conf.summary}",
                entryPrice = refEntry,
                stopLoss = refSl,
                takeProfit = refTp,
                safeLots = refLots,
                netRr = refRr,
                zoneText = zoneTxt,
                checklistSummary = checkLine
            )
            conf.isQuadConfluence && conf.direction != null -> SimpleSignalCardState(
                verdict = if (conf.direction == SignalDirection.BUY) SimpleActionVerdict.QUAD_BUY else SimpleActionVerdict.QUAD_SELL,
                oneLineReason = "$safetyWarning${conf.summary}",
                entryPrice = refEntry,
                stopLoss = refSl,
                takeProfit = refTp,
                safeLots = refLots,
                netRr = refRr,
                zoneText = zoneTxt,
                checklistSummary = checkLine
            )
            conf.isTripleConfluence && conf.direction != null -> SimpleSignalCardState(
                verdict = if (conf.direction == SignalDirection.BUY) SimpleActionVerdict.TRIPLE_BUY else SimpleActionVerdict.TRIPLE_SELL,
                oneLineReason = "$safetyWarning${conf.summary}",
                entryPrice = refEntry,
                stopLoss = refSl,
                takeProfit = refTp,
                safeLots = refLots,
                netRr = refRr,
                zoneText = zoneTxt,
                checklistSummary = checkLine
            )
            conf.status == ConfluenceStatus.CONFLUENCE_BUY && refEntry != null -> SimpleSignalCardState(
                verdict = SimpleActionVerdict.STRONG_BUY,
                oneLineReason = "$safetyWarning${conf.summary}",
                entryPrice = refEntry,
                stopLoss = refSl,
                takeProfit = refTp,
                safeLots = refLots,
                netRr = refRr,
                zoneText = zoneTxt,
                checklistSummary = checkLine
            )
            conf.status == ConfluenceStatus.CONFLUENCE_SELL && refEntry != null -> SimpleSignalCardState(
                verdict = SimpleActionVerdict.STRONG_SELL,
                oneLineReason = "$safetyWarning${conf.summary}",
                entryPrice = refEntry,
                stopLoss = refSl,
                takeProfit = refTp,
                safeLots = refLots,
                netRr = refRr,
                zoneText = zoneTxt,
                checklistSummary = checkLine
            )
            conf.status == ConfluenceStatus.CONFLICT -> SimpleSignalCardState(
                verdict = SimpleActionVerdict.AVOID_CONFLICT,
                oneLineReason = conf.summary,
                checklistSummary = checkLine
            )
            main != null -> SimpleSignalCardState(
                verdict = if (main.direction == SignalDirection.BUY) SimpleActionVerdict.SINGLE_BUY else SimpleActionVerdict.SINGLE_SELL,
                oneLineReason = "${safetyWarning}Baru ZF-Core aktif (gunakan setengah lot sampai mesin pendamping searah).",
                entryPrice = main.entryPrice,
                stopLoss = main.stopLoss,
                takeProfit = main.tp1Price,
                safeLots = refLots,
                netRr = main.netRr,
                zoneText = zoneTxt,
                checklistSummary = checkLine
            )
            refEntry != null -> {
                val leadText = when {
                    apex != null && apex.isActionable -> "APEX-Q condong ${apex.direction.label} (${apex.convictionPct}%)"
                    strat != null && strat.isActionable -> "STRAT-X condong ${strat.direction.label} (${strat.convictionPct}%)"
                    pulse != null && pulse.isActionable -> "PULSE-V condong ${pulse.direction.label} (${pulse.convictionPct}%)"
                    spectra != null && spectra.isActionable -> "SPECTRA-Z condong ${spectra.direction.label} (${spectra.convictionPct}%)"
                    vortex != null && vortex.isActionable -> "VORTEX-M condong ${vortex.direction.label} (${vortex.convictionPct}%)"
                    chrono != null && chrono.isActionable -> "CHRONO-F condong ${chrono.direction.label} (${chrono.convictionPct}%)"
                    relVal != null && relVal.isActionable -> "RELVAL-G condong ${relVal.direction.label} (${relVal.convictionPct}%)"
                    else -> "ENTROPY-K condong ${entropy?.direction?.label ?: ""} (${entropy?.convictionPct ?: 0}%)"
                }
                SimpleSignalCardState(
                    verdict = SimpleActionVerdict.WAIT,
                    oneLineReason = "$leadText. ${snapshot.zfDiagnosticNote}",
                    entryPrice = refEntry,
                    stopLoss = refSl,
                    takeProfit = refTp,
                    netRr = refRr,
                    zoneText = zoneTxt,
                    checklistSummary = checkLine
                )
            }
            !snapshot.gate.passed -> SimpleSignalCardState(
                verdict = SimpleActionVerdict.WAIT,
                oneLineReason = snapshot.gate.blockingReasons.firstOrNull() ?: "Filter keamanan menahan entry baru.",
                checklistSummary = checkLine
            )
            else -> SimpleSignalCardState(
                verdict = SimpleActionVerdict.WAIT,
                oneLineReason = snapshot.zfDiagnosticNote,
                checklistSummary = checkLine
            )
        }
    }
}