package com.example.core

import androidx.compose.runtime.Immutable
import org.json.JSONObject
import java.util.Locale
import kotlin.math.exp

@Immutable
data class EnginePerfStat(
    val wins: Int = 0,
    val losses: Int = 0,
    val breakevens: Int = 0,
    val netR: Double = 0.0
) {
    val totalDecisive: Int get() = wins + losses
    val totalAll: Int get() = wins + losses + breakevens
    val expectancyR: Double get() = if (totalAll > 0) netR / totalAll else 0.0

    /**
     * Bounded Bayesian-shrunk Multiplicative-Weights multiplier in [0.55, 1.45].
     * Stays neutral (1.00) until at least 3 decisive shadow trades exist for this engine,
     * and applies pseudo-count shrinkage so small samples cannot swing weights violently.
     */
    fun weightMultiplier(): Double {
        if (totalDecisive < 3) return 1.0
        val priorWeight = 16.0
        val n = totalDecisive.toDouble()
        val shrunkWinRate = (wins.toDouble() + priorWeight * 0.45) / (n + priorWeight)
        val shrunkExpectancy = netR / (totalAll.toDouble() + priorWeight)
        val signal = (shrunkWinRate - 0.45) * 1.1 + shrunkExpectancy * 0.30
        return exp(signal.coerceIn(-0.6, 0.4)).coerceIn(0.55, 1.45)
    }
}

/**
 * Online lightweight adaptive weighting across all 10 orthogonal engines.
 * Zero external servers, zero heavy ML libraries — pure Bayesian/multiplicative feedback.
 */
object AdaptiveWeightTracker {
    val ENGINE_IDS = listOf("ZF", "APEX", "STRAT", "PULSE", "MACRO", "SPECTRA", "VORTEX", "CHRONO", "RELVAL", "ENTROPY")

    fun emptyMap(): Map<String, EnginePerfStat> = ENGINE_IDS.associateWith { EnginePerfStat() }

    fun recordOutcome(
        current: Map<String, EnginePerfStat>,
        participatingEngines: Set<String>,
        realizedR: Double
    ): Map<String, EnginePerfStat> {
        if (!realizedR.isFinite()) return current
        val next = current.toMutableMap()
        ENGINE_IDS.forEach { id ->
            if (id in participatingEngines) {
                val old = next[id] ?: EnginePerfStat()
                next[id] = when {
                    realizedR > 0.05 -> old.copy(wins = old.wins + 1, netR = old.netR + realizedR)
                    realizedR < -0.05 -> old.copy(losses = old.losses + 1, netR = old.netR + realizedR)
                    else -> old.copy(breakevens = old.breakevens + 1)
                }
            }
        }
        return next
    }

    fun multipliers(stats: Map<String, EnginePerfStat>): Map<String, Double> =
        ENGINE_IDS.associateWith { id -> (stats[id] ?: EnginePerfStat()).weightMultiplier() }

    fun formatSummary(stats: Map<String, EnginePerfStat>): String {
        val totalAny = stats.values.any { it.totalDecisive >= 3 }
        if (!totalAny) {
            return "Bobot adaptif: 1.00× netral (kalibrasi aktif setelah ≥3 shadow/mesin)."
        }
        return ENGINE_IDS.joinToString(" · ") { id ->
            val short = when (id) {
                "APEX" -> "APX"
                "STRAT" -> "STR"
                "PULSE" -> "PLS"
                "MACRO" -> "MAC"
                "SPECTRA" -> "SPC"
                "VORTEX" -> "VTX"
                "CHRONO" -> "CHR"
                "RELVAL" -> "RVL"
                "ENTROPY" -> "ENT"
                else -> "ZF"
            }
            val m = (stats[id] ?: EnginePerfStat()).weightMultiplier()
            String.format(Locale.US, "%s %.2f×", short, m)
        }
    }

    fun serialize(stats: Map<String, EnginePerfStat>): String {
        val root = JSONObject()
        ENGINE_IDS.forEach { id ->
            val s = stats[id] ?: EnginePerfStat()
            root.put(
                id,
                JSONObject()
                    .put("w", s.wins)
                    .put("l", s.losses)
                    .put("b", s.breakevens)
                    .put("r", if (s.netR.isFinite()) s.netR else 0.0)
            )
        }
        return root.toString()
    }

    fun deserialize(raw: String?): Map<String, EnginePerfStat> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            ENGINE_IDS.associateWith { id ->
                val obj = root.optJSONObject(id)
                if (obj == null) EnginePerfStat()
                else EnginePerfStat(
                    wins = obj.optInt("w", 0).coerceAtLeast(0),
                    losses = obj.optInt("l", 0).coerceAtLeast(0),
                    breakevens = obj.optInt("b", 0).coerceAtLeast(0),
                    netR = obj.optDouble("r", 0.0).let { if (it.isFinite()) it else 0.0 }
                )
            }
        }.getOrDefault(emptyMap())
    }

    /**
     * Strict variant for backup import: returns null on malformed JSON, wrong value types,
     * negative win/loss/BE counts, or non-finite netR values so corrupt backups are rejected
     * instead of silently wiping adaptive weights.
     */
    fun deserializeStrict(raw: String): Map<String, EnginePerfStat>? {
        return try {
            val root = JSONObject(raw)
            val result = LinkedHashMap<String, EnginePerfStat>(ENGINE_IDS.size)
            for (id in ENGINE_IDS) {
                if (!root.has(id) || root.isNull(id)) {
                    result[id] = EnginePerfStat()
                    continue
                }
                val obj = root.optJSONObject(id) ?: return null
                val wins = obj.optInt("w", 0)
                val losses = obj.optInt("l", 0)
                val breakevens = obj.optInt("b", 0)
                val netR = obj.optDouble("r", 0.0)
                if (wins < 0 || losses < 0 || breakevens < 0 || !netR.isFinite()) return null
                result[id] = EnginePerfStat(wins = wins, losses = losses, breakevens = breakevens, netR = netR)
            }
            result
        } catch (_: Exception) {
            null
        }
    }

    /** Records an outcome inside both global engine stats and `(engineId, regime)` contextual bucket. */
    fun recordRegimeOutcome(
        current: Map<String, EnginePerfStat>,
        participatingEngines: Set<String>,
        regime: MarketRegime,
        realizedR: Double
    ): Map<String, EnginePerfStat> {
        if (!realizedR.isFinite()) return current
        val next = current.toMutableMap()
        ENGINE_IDS.forEach { id ->
            if (id in participatingEngines) {
                val key = "${id}_${regime.name}"
                val old = next[key] ?: EnginePerfStat()
                next[key] = when {
                    realizedR > 0.05 -> old.copy(wins = old.wins + 1, netR = old.netR + realizedR)
                    realizedR < -0.05 -> old.copy(losses = old.losses + 1, netR = old.netR + realizedR)
                    else -> old.copy(breakevens = old.breakevens + 1)
                }
            }
        }
        return next
    }

    /**
     * Combines global Bayesian multiplier [0.55..1.45] with regime-conditional tilt (max +-15% once >=3
     * decisive regime-matched shadow trades exist), strictly bounded to [0.50..1.55].
     */
    fun regimeMultipliers(
        globalStats: Map<String, EnginePerfStat>,
        regimeStats: Map<String, EnginePerfStat>,
        activeRegime: MarketRegime
    ): Map<String, Double> = ENGINE_IDS.associateWith { id ->
        val base = (globalStats[id] ?: EnginePerfStat()).weightMultiplier()
        val regStat = regimeStats["${id}_${activeRegime.name}"] ?: return@associateWith base
        if (regStat.totalDecisive < 3) return@associateWith base
        val prior = 12.0
        val regWr = (regStat.wins.toDouble() + prior * 0.45) / (regStat.totalDecisive + prior)
        val regTilt = ((regWr - 0.45) * 0.85).coerceIn(-0.15, 0.15)
        (base * (1.0 + regTilt)).coerceIn(0.50, 1.55)
    }

    /**
     * Lightweight causal logistic meta-labeling heuristic [5..95%] estimating setup alignment quality
     * from consensus breadth, stress tier, regime clarity, and sub-second PAXG momentum alignment.
     * Displayed explicitly as a heuristic setup score (never as a guaranteed win rate).
     */
    fun metaSetupQuality(
        direction: SignalDirection?,
        votesAligned: Int,
        activeRegime: MarketRegime,
        stressTier: StressTier,
        fastTape: FastTapeSnapshot
    ): Pair<Int, String> {
        if (direction == null || votesAligned <= 0) {
            return 0 to "Meta-Skor: menunggu sinyal searah"
        }
        var logit = -0.35
        // Consensus breadth
        logit += (votesAligned.coerceAtMost(8) - 1) * 0.24
        // Regime clarity
        logit += when (activeRegime) {
            MarketRegime.TRENDING -> 0.28
            MarketRegime.RANGING -> 0.15
            MarketRegime.EARLY_EXPANSION -> 0.08
            MarketRegime.TRANSITION -> -0.10
            MarketRegime.CHOPPY -> -0.45
        }
        // Stress penalty
        logit += when (stressTier) {
            StressTier.NORMAL -> 0.20
            StressTier.MODERATE -> 0.00
            StressTier.DEFENSIVE -> -0.50
            StressTier.FRACTURE -> -1.10
        }
        // Fast tape momentum alignment
        var tapeNote = ""
        if (fastTape.isConnected) {
            val alignedBuy = direction == SignalDirection.BUY && fastTape.delta10sUsd >= 0.40
            val alignedSell = direction == SignalDirection.SELL && fastTape.delta10sUsd <= -0.40
            val opposedBuy = direction == SignalDirection.BUY && fastTape.delta10sUsd <= -1.00
            val opposedSell = direction == SignalDirection.SELL && fastTape.delta10sUsd >= 1.00
            when {
                alignedBuy || alignedSell -> {
                    logit += 0.22
                    tapeNote = " · Tape searah"
                }
                opposedBuy || opposedSell -> {
                    logit -= 0.30
                    tapeNote = " · Tape melawan"
                }
            }
        }
        val pct = ((1.0 / (1.0 + exp(-logit))) * 100.0).toInt().coerceIn(5, 95)
        val tier = when {
            pct >= 68 -> "KUAT"
            pct >= 52 -> "LAYAK"
            pct >= 38 -> "TIPIS"
            else -> "LEMAH"
        }
        return pct to "Meta-Skor $pct% ($tier · ${activeRegime.shortLabel}$tapeNote)"
    }

    fun formatBrainSummary(
        globalStats: Map<String, EnginePerfStat>,
        regimeStats: Map<String, EnginePerfStat>,
        activeRegime: MarketRegime
    ): String {
        val base = formatSummary(globalStats)
        val regCount = ENGINE_IDS.sumOf { id -> regimeStats["${id}_${activeRegime.name}"]?.totalDecisive ?: 0 }
        return if (regCount >= 3) {
            "$base · Rezim ${activeRegime.shortLabel} ($regCount data)"
        } else {
            base
        }
    }

    fun serializeRegimeStats(stats: Map<String, EnginePerfStat>): String {
        val root = JSONObject()
        stats.forEach { (key, s) ->
            if (s.totalAll > 0) {
                root.put(
                    key,
                    JSONObject()
                        .put("w", s.wins)
                        .put("l", s.losses)
                        .put("b", s.breakevens)
                        .put("r", if (s.netR.isFinite()) s.netR else 0.0)
                )
            }
        }
        return root.toString()
    }

    fun deserializeRegimeStats(raw: String?): Map<String, EnginePerfStat> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val out = LinkedHashMap<String, EnginePerfStat>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val obj = root.optJSONObject(key) ?: continue
                out[key] = EnginePerfStat(
                    wins = obj.optInt("w", 0).coerceAtLeast(0),
                    losses = obj.optInt("l", 0).coerceAtLeast(0),
                    breakevens = obj.optInt("b", 0).coerceAtLeast(0),
                    netR = obj.optDouble("r", 0.0).let { if (it.isFinite()) it else 0.0 }
                )
            }
            out
        }.getOrDefault(emptyMap())
    }
}