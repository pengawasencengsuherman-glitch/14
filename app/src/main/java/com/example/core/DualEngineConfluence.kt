package com.example.core

import androidx.compose.runtime.Immutable
import kotlin.math.roundToInt

enum class ConfluenceStatus(val label: String, val shortLabel: String) {
    CONFLUENCE_BUY("KONFLUENSI SEARAH · BUY", "SEARAH BUY"),
    CONFLUENCE_SELL("KONFLUENSI SEARAH · SELL", "SEARAH SELL"),
    CONFLICT("ARAH BERLAWANAN", "KONFLIK"),
    ALIGNED_BIAS_WAIT("BIAS SEARAH (TUNGGU KONFIRMASI)", "BIAS SEARAH"),
    SINGLE_MAIN("SINYAL ZF-CORE SAJA", "ZF SAJA"),
    SINGLE_COMPANION("SINYAL PENDAMPING SAJA", "PENDAMPING"),
    NEUTRAL_WAIT("MENUNGGU SINYAL", "NETRAL")
}

@Immutable
data class DualEngineComparison(
    val status: ConfluenceStatus = ConfluenceStatus.NEUTRAL_WAIT,
    val direction: SignalDirection? = null,
    val pairIdempotencyKey: String? = null,
    val mainLabel: String = "MENUNGGU",
    val companionLabel: String = "NETRAL",
    val stratLabel: String = "NETRAL",
    val pulseLabel: String = "NETRAL",
    val macroLabel: String = "NETRAL",
    val spectraLabel: String = "NETRAL",
    val vortexLabel: String = "NETRAL",
    val chronoLabel: String = "OFFLINE",
    val relValLabel: String = "OFFLINE",
    val entropyLabel: String = "OFFLINE",
    val agreementCount: Int = 0,
    val totalEngines: Int = 10,
    val weightedConfidencePct: Int = 0,
    val familyCount: Int = 0,
    val totalFamilies: Int = 7,
    val calibratedEdgeScore: Int = 0,
    val sameFamilyDampened: Boolean = false,
    val summary: String = "Membandingkan 10 mesin ortogonal (7 keluarga strategi): ZF-Core, APEX-Q, STRAT-X, PULSE-V, MACRO-X, SPECTRA-Z, VORTEX-M, CHRONO-F, RELVAL-G, dan ENTROPY-K."
) {
    val isStrongConfluence: Boolean
        get() = status == ConfluenceStatus.CONFLUENCE_BUY || status == ConfluenceStatus.CONFLUENCE_SELL

    val isTripleConfluence: Boolean
        get() = isStrongConfluence && agreementCount >= 3

    val isQuadConfluence: Boolean
        get() = isStrongConfluence && agreementCount >= 4

    val isPentaConfluence: Boolean
        get() = isStrongConfluence && agreementCount >= 5

    val isHexaConfluence: Boolean
        get() = isStrongConfluence && agreementCount >= 6

    val isHeptaConfluence: Boolean
        get() = isStrongConfluence && agreementCount >= 7

    val isOctaConfluence: Boolean
        get() = isStrongConfluence && agreementCount >= 8

    val isNonaConfluence: Boolean
        get() = isStrongConfluence && agreementCount >= 9

    val isDecaConfluence: Boolean
        get() = isStrongConfluence && agreementCount >= 10
}

enum class StrategyFamily(val label: String) {
    STAT_MR("Statistik/MR"),
    TREND_STRUCT("Tren/Struktur"),
    VOL_PULSE("Volatilitas/FVG"),
    MACRO_RELVAL("Makro/RelVal"),
    AUCTION_MICRO("Lelang/Mikro"),
    SESSION_FIX("Sesi/Fix"),
    ENTROPY_INFO("Entropi/Kalman")
}

object DualEngineConfluence {

    fun compare(
        mainSignal: TradingSignal?,
        mainHtfBias: String,
        companion: ApexQuantSignal?,
        thirdEngine: StratStructSignal? = null,
        fourthEngine: PulseVolSignal? = null,
        fifthEngine: MacroEngineSignal? = null,
        regime: MarketRegime = MarketRegime.TRANSITION,
        adaptiveMultipliers: Map<String, Double> = emptyMap(),
        sixthEngine: SpectraQuantSignal? = null,
        seventhEngine: VortexMicroSignal? = null,
        eighthEngine: ChronoFixSignal? = null,
        ninthEngine: RelValSpreadSignal? = null,
        tenthEngine: EntropyKalmanSignal? = null
    ): DualEngineComparison {
        val apexDir = when {
            companion == null || !companion.isActionable -> null
            companion.direction == ApexDirection.BUY -> SignalDirection.BUY
            companion.direction == ApexDirection.SELL -> SignalDirection.SELL
            else -> null
        }
        val stratDir = when {
            thirdEngine == null || !thirdEngine.isActionable -> null
            thirdEngine.direction == ApexDirection.BUY -> SignalDirection.BUY
            thirdEngine.direction == ApexDirection.SELL -> SignalDirection.SELL
            else -> null
        }
        val pulseDir = when {
            fourthEngine == null || !fourthEngine.isActionable -> null
            fourthEngine.direction == ApexDirection.BUY -> SignalDirection.BUY
            fourthEngine.direction == ApexDirection.SELL -> SignalDirection.SELL
            else -> null
        }
        val macroValid = fifthEngine?.takeIf {
            !it.summary.startsWith("MACRO-X menunggu data", ignoreCase = true) &&
                !it.summary.contains("data makro usang", ignoreCase = true)
        }
        val macroOnline = macroValid != null
        val macroDir = when {
            macroValid == null || !macroValid.isActionable -> null
            macroValid.direction == ApexDirection.BUY -> SignalDirection.BUY
            macroValid.direction == ApexDirection.SELL -> SignalDirection.SELL
            else -> null
        }
        val spectraDir = when {
            sixthEngine == null || !sixthEngine.isActionable -> null
            sixthEngine.direction == ApexDirection.BUY -> SignalDirection.BUY
            sixthEngine.direction == ApexDirection.SELL -> SignalDirection.SELL
            else -> null
        }
        val vortexDir = when {
            seventhEngine == null || !seventhEngine.isActionable -> null
            seventhEngine.direction == ApexDirection.BUY -> SignalDirection.BUY
            seventhEngine.direction == ApexDirection.SELL -> SignalDirection.SELL
            else -> null
        }
        // Honest offline exclusion: CHRONO-F outside prime LDN/NY hours, RELVAL-G with <2 real feeds,
        // and ENTROPY-K in STANDBY (insufficient closed M15 bars or near-zero ATR).
        val chronoValid = eighthEngine?.takeIf { it.isPrimeWindow }
        val chronoOnline = chronoValid != null
        val chronoDir = when {
            chronoValid == null || !chronoValid.isActionable -> null
            chronoValid.direction == ApexDirection.BUY -> SignalDirection.BUY
            chronoValid.direction == ApexDirection.SELL -> SignalDirection.SELL
            else -> null
        }
        val relValValid = ninthEngine?.takeIf {
            it.onlineInputs >= 2 && !it.summary.contains("data makro usang", ignoreCase = true)
        }
        val relValOnline = relValValid != null
        val relValDir = when {
            relValValid == null || !relValValid.isActionable -> null
            relValValid.direction == ApexDirection.BUY -> SignalDirection.BUY
            relValValid.direction == ApexDirection.SELL -> SignalDirection.SELL
            else -> null
        }
        val entropyValid = tenthEngine?.takeIf { it.regimeMode != "STANDBY" }
        val entropyOnline = entropyValid != null
        val entropyDir = when {
            entropyValid == null || !entropyValid.isActionable -> null
            entropyValid.direction == ApexDirection.BUY -> SignalDirection.BUY
            entropyValid.direction == ApexDirection.SELL -> SignalDirection.SELL
            else -> null
        }

        // 10-engine Mixture-of-Experts weights per regime (each row sums strictly to 1.00)
        // Order: ZF, APEX, STRAT, PULSE, MACRO, SPECTRA, VORTEX, CHRONO, RELVAL, ENTROPY
        val baseWeights = when (regime) {
            MarketRegime.TRENDING -> doubleArrayOf(0.12, 0.14, 0.11, 0.09, 0.08, 0.09, 0.10, 0.10, 0.08, 0.09)
            MarketRegime.RANGING -> doubleArrayOf(0.16, 0.07, 0.09, 0.07, 0.10, 0.12, 0.11, 0.09, 0.09, 0.10)
            MarketRegime.EARLY_EXPANSION -> doubleArrayOf(0.11, 0.12, 0.09, 0.14, 0.07, 0.09, 0.10, 0.12, 0.07, 0.09)
            MarketRegime.CHOPPY -> doubleArrayOf(0.16, 0.06, 0.08, 0.06, 0.13, 0.09, 0.11, 0.08, 0.13, 0.10)
            MarketRegime.TRANSITION -> doubleArrayOf(0.10, 0.10, 0.10, 0.10, 0.10, 0.10, 0.10, 0.10, 0.10, 0.10)
        }
        val wZf = baseWeights[0] * (adaptiveMultipliers["ZF"] ?: 1.0).coerceIn(0.55, 1.45)
        val wApex = baseWeights[1] * (adaptiveMultipliers["APEX"] ?: 1.0).coerceIn(0.55, 1.45)
        val wStrat = baseWeights[2] * (adaptiveMultipliers["STRAT"] ?: 1.0).coerceIn(0.55, 1.45)
        val wPulse = baseWeights[3] * (adaptiveMultipliers["PULSE"] ?: 1.0).coerceIn(0.55, 1.45)
        val wMacro = baseWeights[4] * (adaptiveMultipliers["MACRO"] ?: 1.0).coerceIn(0.55, 1.45)
        val wSpectra = baseWeights[5] * (adaptiveMultipliers["SPECTRA"] ?: 1.0).coerceIn(0.55, 1.45)
        val wVortex = baseWeights[6] * (adaptiveMultipliers["VORTEX"] ?: 1.0).coerceIn(0.55, 1.45)
        val wChrono = baseWeights[7] * (adaptiveMultipliers["CHRONO"] ?: 1.0).coerceIn(0.55, 1.45)
        val wRelVal = baseWeights[8] * (adaptiveMultipliers["RELVAL"] ?: 1.0).coerceIn(0.55, 1.45)
        val wEntropy = baseWeights[9] * (adaptiveMultipliers["ENTROPY"] ?: 1.0).coerceIn(0.55, 1.45)

        val mainText = mainSignal?.let { "${it.direction.label} (${it.playbook.code})" } ?: "HTF $mainHtfBias"
        val apexText = companion?.let {
            if (it.direction == ApexDirection.NEUTRAL) "NETRAL (${it.convictionPct}%)"
            else "${it.direction.label} (${it.convictionPct}%)"
        } ?: "OFFLINE"
        val stratText = thirdEngine?.let {
            if (it.direction == ApexDirection.NEUTRAL) "NETRAL (${it.convictionPct}%)"
            else "${it.direction.label} (${it.convictionPct}%)"
        } ?: "OFFLINE"
        val pulseText = fourthEngine?.let {
            if (it.direction == ApexDirection.NEUTRAL) "NETRAL (${it.convictionPct}%)"
            else "${it.direction.label} (${it.convictionPct}%)"
        } ?: "OFFLINE"
        val macroText = macroValid?.let {
            if (it.direction == ApexDirection.NEUTRAL) "NETRAL (${it.convictionPct}%)"
            else "${it.direction.label} (${it.convictionPct}%)"
        } ?: "OFFLINE"
        val spectraText = sixthEngine?.let {
            if (it.direction == ApexDirection.NEUTRAL) "NETRAL (${it.convictionPct}%)"
            else "${it.direction.label} (${it.convictionPct}%)"
        } ?: "OFFLINE"
        val vortexText = seventhEngine?.let {
            if (it.direction == ApexDirection.NEUTRAL) "NETRAL (${it.convictionPct}%)"
            else "${it.direction.label} (${it.convictionPct}%)"
        } ?: "OFFLINE"
        val chronoText = when {
            eighthEngine == null -> "OFFLINE"
            !eighthEngine.isPrimeWindow -> "SIAGA (${eighthEngine.windowLabel})"
            eighthEngine.direction == ApexDirection.NEUTRAL -> "NETRAL (${eighthEngine.convictionPct}%)"
            else -> "${eighthEngine.direction.label} (${eighthEngine.convictionPct}%)"
        }
        val relValText = when {
            relValValid == null -> "OFFLINE"
            relValValid.direction == ApexDirection.NEUTRAL -> "NETRAL (${relValValid.convictionPct}%)"
            else -> "${relValValid.direction.label} (${relValValid.convictionPct}%)"
        }
        val entropyText = when {
            tenthEngine == null || tenthEngine.regimeMode == "STANDBY" -> "OFFLINE"
            tenthEngine.direction == ApexDirection.NEUTRAL -> "NETRAL (${tenthEngine.regimeMode})"
            else -> "${tenthEngine.direction.label} (${tenthEngine.convictionPct}%)"
        }

        data class EngineVote(
            val name: String,
            val family: StrategyFamily,
            val dir: SignalDirection,
            val key: String,
            val detail: String,
            val weight: Double
        )
        val activeVotes = buildList {
            if (mainSignal != null) add(EngineVote("ZF-Core", StrategyFamily.STAT_MR, mainSignal.direction, mainSignal.idempotencyKey, "PB ${mainSignal.playbook.code}", wZf))
            if (companion != null && apexDir != null) add(EngineVote("APEX-Q", StrategyFamily.TREND_STRUCT, apexDir, companion.idempotencyKey, "${companion.convictionPct}%", wApex))
            if (thirdEngine != null && stratDir != null) add(EngineVote("STRAT-X", StrategyFamily.TREND_STRUCT, stratDir, thirdEngine.idempotencyKey, "${thirdEngine.convictionPct}%", wStrat))
            if (fourthEngine != null && pulseDir != null) add(EngineVote("PULSE-V", StrategyFamily.VOL_PULSE, pulseDir, fourthEngine.idempotencyKey, "${fourthEngine.convictionPct}%", wPulse))
            if (macroValid != null && macroDir != null) add(EngineVote("MACRO-X", StrategyFamily.MACRO_RELVAL, macroDir, macroValid.idempotencyKey, "${macroValid.convictionPct}%", wMacro))
            if (sixthEngine != null && spectraDir != null) add(EngineVote("SPECTRA-Z", StrategyFamily.AUCTION_MICRO, spectraDir, sixthEngine.idempotencyKey, "${sixthEngine.convictionPct}%", wSpectra))
            if (seventhEngine != null && vortexDir != null) add(EngineVote("VORTEX-M", StrategyFamily.AUCTION_MICRO, vortexDir, seventhEngine.idempotencyKey, "${seventhEngine.convictionPct}%", wVortex))
            if (chronoValid != null && chronoDir != null) add(EngineVote("CHRONO-F", StrategyFamily.SESSION_FIX, chronoDir, chronoValid.idempotencyKey, "${chronoValid.convictionPct}%", wChrono))
            if (relValValid != null && relValDir != null) add(EngineVote("RELVAL-G", StrategyFamily.MACRO_RELVAL, relValDir, relValValid.idempotencyKey, "${relValValid.convictionPct}%", wRelVal))
            if (entropyValid != null && entropyDir != null) add(EngineVote("ENTROPY-K", StrategyFamily.ENTROPY_INFO, entropyDir, entropyValid.idempotencyKey, "${entropyValid.convictionPct}%", wEntropy))
        }

        val totalPresent = listOf(
            true,
            companion != null,
            thirdEngine != null,
            fourthEngine != null,
            macroOnline,
            sixthEngine != null,
            seventhEngine != null,
            chronoOnline,
            relValOnline,
            entropyOnline
        ).count { it }

        val activeFamilies = activeVotes.map { it.family }.toSet()
        val availFamilies = buildSet {
            add(StrategyFamily.STAT_MR)
            if (companion != null || thirdEngine != null) add(StrategyFamily.TREND_STRUCT)
            if (fourthEngine != null) add(StrategyFamily.VOL_PULSE)
            if (macroOnline || relValOnline) add(StrategyFamily.MACRO_RELVAL)
            if (sixthEngine != null || seventhEngine != null) add(StrategyFamily.AUCTION_MICRO)
            if (chronoOnline) add(StrategyFamily.SESSION_FIX)
            if (entropyOnline) add(StrategyFamily.ENTROPY_INFO)
        }
        val familyCount = activeFamilies.size
        val totalFamilies = availFamilies.size.coerceAtLeast(1)

        // Anti-correlation dampening: if multiple engines vote in the exact same strategy family ONLY
        // (e.g., APEX-Q + STRAT-X alone without confirmation from another family), apply 0.75x weight dampening.
        val sameFamilyOnly = activeVotes.size >= 2 && familyCount == 1
        val dampingFactor = if (sameFamilyOnly) 0.75 else 1.0

        val activeWeightSum = activeVotes.sumOf { it.weight }
        val availWeightSum = listOf(
            wZf,
            if (companion != null) wApex else 0.0,
            if (thirdEngine != null) wStrat else 0.0,
            if (fourthEngine != null) wPulse else 0.0,
            if (macroOnline) wMacro else 0.0,
            if (sixthEngine != null) wSpectra else 0.0,
            if (seventhEngine != null) wVortex else 0.0,
            if (chronoOnline) wChrono else 0.0,
            if (relValOnline) wRelVal else 0.0,
            if (entropyOnline) wEntropy else 0.0
        ).sum().coerceAtLeast(0.01)

        val buyVotes = activeVotes.count { it.dir == SignalDirection.BUY }
        val sellVotes = activeVotes.count { it.dir == SignalDirection.SELL }
        val hasDirectConflict = buyVotes > 0 && sellVotes > 0
        val rawWeightedPct = ((activeWeightSum / availWeightSum) * 100.0)
        val weightedPct = (rawWeightedPct * dampingFactor).roundToInt().coerceIn(0, 100)
        val familyDiversityPct = (familyCount.toDouble() / totalFamilies.toDouble()) * 100.0
        val calibratedEdgeScore = if (hasDirectConflict || activeVotes.isEmpty()) {
            0
        } else {
            ((rawWeightedPct * 0.60 + familyDiversityPct * 0.40) * dampingFactor).roundToInt().coerceIn(0, 100)
        }

        val famSuffix = if (sameFamilyOnly) {
            " · 1/$totalFamilies keluarga (redaman 0.75×)"
        } else {
            " · $familyCount/$totalFamilies keluarga · Edge $calibratedEdgeScore%"
        }

        fun buildAligned(prefix: String, headline: String, dir: SignalDirection): DualEngineComparison {
            val status = if (dir == SignalDirection.BUY) ConfluenceStatus.CONFLUENCE_BUY else ConfluenceStatus.CONFLUENCE_SELL
            return DualEngineComparison(
                status = status,
                direction = dir,
                pairIdempotencyKey = "$prefix|${activeVotes.joinToString("|") { it.key }}",
                mainLabel = mainText,
                companionLabel = apexText,
                stratLabel = stratText,
                pulseLabel = pulseText,
                macroLabel = macroText,
                spectraLabel = spectraText,
                vortexLabel = vortexText,
                chronoLabel = chronoText,
                relValLabel = relValText,
                entropyLabel = entropyText,
                agreementCount = activeVotes.size,
                totalEngines = totalPresent,
                weightedConfidencePct = weightedPct,
                familyCount = familyCount,
                totalFamilies = totalFamilies,
                calibratedEdgeScore = calibratedEdgeScore,
                sameFamilyDampened = sameFamilyOnly,
                summary = headline
            )
        }

        return when {
            hasDirectConflict -> DualEngineComparison(
                status = ConfluenceStatus.CONFLICT,
                direction = null,
                pairIdempotencyKey = null,
                mainLabel = mainText,
                companionLabel = apexText,
                stratLabel = stratText,
                pulseLabel = pulseText,
                macroLabel = macroText,
                spectraLabel = spectraText,
                vortexLabel = vortexText,
                chronoLabel = chronoText,
                relValLabel = relValText,
                entropyLabel = entropyText,
                agreementCount = 0,
                totalEngines = totalPresent,
                weightedConfidencePct = 0,
                familyCount = 0,
                totalFamilies = totalFamilies,
                calibratedEdgeScore = 0,
                sameFamilyDampened = false,
                summary = "Peringatan Konflik (Veto): $buyVotes mesin BUY vs $sellVotes mesin SELL. Tahan entry sampai arah sepakat."
            )

            // 10/10 DECA CONFLUENCE
            activeVotes.size >= 10 -> {
                val dir = activeVotes.first().dir
                buildAligned(
                    prefix = "DECA",
                    headline = "KONFLUENSI TINGGI 10/10 ($weightedPct%$famSuffix): seluruh 10 mesin (7/7 keluarga) searah ${dir.label}. Tetap patuhi batas risiko & SL.",
                    dir = dir
                )
            }

            // 9/N NONA CONFLUENCE
            activeVotes.size == 9 -> {
                val dir = activeVotes.first().dir
                buildAligned(
                    prefix = "NONA",
                    headline = "KONFLUENSI TINGGI 9/$totalPresent ($weightedPct%$famSuffix): ${activeVotes.joinToString(", ") { it.name }} searah ${dir.label}.",
                    dir = dir
                )
            }

            // 8/N OCTA CONFLUENCE
            activeVotes.size == 8 -> {
                val dir = activeVotes.first().dir
                buildAligned(
                    prefix = "OCTA",
                    headline = "KONFLUENSI TINGGI 8/$totalPresent ($weightedPct%$famSuffix): ${activeVotes.joinToString(", ") { it.name }} searah ${dir.label}.",
                    dir = dir
                )
            }

            // 7/N HEPTA CONFLUENCE
            activeVotes.size == 7 -> {
                val dir = activeVotes.first().dir
                buildAligned(
                    prefix = "HEPTA",
                    headline = "KONFLUENSI KUAT 7/$totalPresent ($weightedPct%$famSuffix): ${activeVotes.joinToString(", ") { it.name }} searah ${dir.label}.",
                    dir = dir
                )
            }

            // 6/N HEXA CONFLUENCE
            activeVotes.size == 6 -> {
                val dir = activeVotes.first().dir
                buildAligned(
                    prefix = "HEXA",
                    headline = "KONFLUENSI KUAT 6/$totalPresent ($weightedPct%$famSuffix): ${activeVotes.joinToString(", ") { it.name }} searah ${dir.label}.",
                    dir = dir
                )
            }

            // 5/N PENTA CONFLUENCE
            activeVotes.size == 5 -> {
                val dir = activeVotes.first().dir
                buildAligned(
                    prefix = "PENTA",
                    headline = "KONFLUENSI KUAT 5/$totalPresent ($weightedPct%$famSuffix): ${activeVotes.joinToString(", ") { it.name }} searah ${dir.label}.",
                    dir = dir
                )
            }

            // 4/N QUAD CONFLUENCE
            activeVotes.size == 4 -> {
                val dir = activeVotes.first().dir
                buildAligned(
                    prefix = "QUAD",
                    headline = "KONFLUENSI 4/$totalPresent ($weightedPct%$famSuffix): ${activeVotes.joinToString(", ") { it.name }} sepakat ${dir.label}.",
                    dir = dir
                )
            }

            // 3/N TRIPLE CONFLUENCE
            activeVotes.size == 3 -> {
                val dir = activeVotes.first().dir
                val names = activeVotes.joinToString(", ") { "${it.name} (${it.detail})" }
                buildAligned(
                    prefix = "TRI",
                    headline = "KUAT 3/$totalPresent ($weightedPct%$famSuffix): $names sepakat ${dir.label}.",
                    dir = dir
                )
            }

            // 2/N ALIGNED CONFLUENCE (dampened 0.75x when both come from the exact same family)
            activeVotes.size == 2 -> {
                val dir = activeVotes.first().dir
                val names = activeVotes.joinToString(" & ") { "${it.name} (${it.detail})" }
                val label = if (sameFamilyOnly) "SEARAH 1-KELUARGA" else "SEARAH"
                buildAligned(
                    prefix = "DUO",
                    headline = "$label 2/$totalPresent ($weightedPct%$famSuffix): $names sepakat ${dir.label}.",
                    dir = dir
                )
            }

            activeVotes.size == 1 && mainSignal != null -> DualEngineComparison(
                status = ConfluenceStatus.SINGLE_MAIN,
                direction = mainSignal.direction,
                pairIdempotencyKey = null,
                mainLabel = mainText,
                companionLabel = apexText,
                stratLabel = stratText,
                pulseLabel = pulseText,
                macroLabel = macroText,
                spectraLabel = spectraText,
                vortexLabel = vortexText,
                chronoLabel = chronoText,
                relValLabel = relValText,
                entropyLabel = entropyText,
                agreementCount = 1,
                totalEngines = totalPresent,
                weightedConfidencePct = weightedPct,
                familyCount = 1,
                totalFamilies = totalFamilies,
                calibratedEdgeScore = calibratedEdgeScore,
                summary = "Baru ZF-Core (${mainSignal.playbook.code}) aktif ${mainSignal.direction.label}. Pendamping belum mengonfirmasi."
            )

            activeVotes.size == 1 && (
                (activeVotes.first().dir == SignalDirection.BUY && mainHtfBias == "BULLISH") ||
                    (activeVotes.first().dir == SignalDirection.SELL && mainHtfBias == "BEARISH")
                ) -> {
                val lead = activeVotes.first()
                DualEngineComparison(
                    status = ConfluenceStatus.ALIGNED_BIAS_WAIT,
                    direction = lead.dir,
                    pairIdempotencyKey = null,
                    mainLabel = mainText,
                    companionLabel = apexText,
                    stratLabel = stratText,
                    pulseLabel = pulseText,
                    macroLabel = macroText,
                    spectraLabel = spectraText,
                    vortexLabel = vortexText,
                    chronoLabel = chronoText,
                    relValLabel = relValText,
                    entropyLabel = entropyText,
                    agreementCount = 1,
                    totalEngines = totalPresent,
                    weightedConfidencePct = weightedPct,
                    familyCount = 1,
                    totalFamilies = totalFamilies,
                    calibratedEdgeScore = calibratedEdgeScore,
                    summary = "${lead.name} (${lead.detail}) searah HTF $mainHtfBias. Menunggu konfirmasi keluarga strategi lain."
                )
            }

            activeVotes.size == 1 -> {
                val lead = activeVotes.first()
                DualEngineComparison(
                    status = ConfluenceStatus.SINGLE_COMPANION,
                    direction = lead.dir,
                    pairIdempotencyKey = null,
                    mainLabel = mainText,
                    companionLabel = apexText,
                    stratLabel = stratText,
                    pulseLabel = pulseText,
                    macroLabel = macroText,
                    spectraLabel = spectraText,
                    vortexLabel = vortexText,
                    chronoLabel = chronoText,
                    relValLabel = relValText,
                    entropyLabel = entropyText,
                    agreementCount = 1,
                    totalEngines = totalPresent,
                    weightedConfidencePct = weightedPct,
                    familyCount = 1,
                    totalFamilies = totalFamilies,
                    calibratedEdgeScore = calibratedEdgeScore,
                    summary = "${lead.name} (${lead.detail}) mendeteksi ${lead.dir.label} mandiri, menunggu validasi keluarga strategi lain."
                )
            }

            else -> DualEngineComparison(
                status = ConfluenceStatus.NEUTRAL_WAIT,
                direction = null,
                pairIdempotencyKey = null,
                mainLabel = mainText,
                companionLabel = apexText,
                stratLabel = stratText,
                pulseLabel = pulseText,
                macroLabel = macroText,
                spectraLabel = spectraText,
                vortexLabel = vortexText,
                chronoLabel = chronoText,
                relValLabel = relValText,
                entropyLabel = entropyText,
                agreementCount = 0,
                totalEngines = totalPresent,
                weightedConfidencePct = 0,
                familyCount = 0,
                totalFamilies = totalFamilies,
                calibratedEdgeScore = 0,
                summary = "Ke-$totalPresent mesin aktif ($totalFamilies keluarga) belum menunjukkan konfirmasi entry searah."
            )
        }
    }
}