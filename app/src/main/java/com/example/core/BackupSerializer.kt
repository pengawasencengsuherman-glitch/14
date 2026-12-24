package com.example.core

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.math.abs

data class BackupPayload(
    val version: Int = 1,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val signals: List<TradingSignal> = emptyList(),
    val adaptiveWeightsJson: String = "",
    val shadowWins: Int = 0,
    val shadowLosses: Int = 0,
    val shadowNetR: Double = 0.0,
    val equityUsd: Double = 1000.0,
    val baseRiskPct: Double = 1.0,
    val brokerSpreadOffsetUsd: Double = 0.0,
    val brokerPriceOffsetUsd: Double = 0.0,
    val minConfluenceAlerts: Int = 3
)

/**
 * Zero-permission portable JSON backup serializer for signal vault, adaptive weights,
 * shadow stats, and core risk preferences.
 * Includes full 256-bit SHA-256 integrity verification and strict finite/domain validation on decode.
 */
object BackupSerializer {

    const val MAX_BACKUP_BYTES = 5 * 1024 * 1024 // 5 MB hard cap
    const val SUPPORTED_VERSION = 1
    private const val MAX_SIGNALS = 10_000

    private fun canonicalBody(payload: BackupPayload): JSONObject {
        val root = JSONObject()
        root.put("app", "ZuhriXauV3")
        root.put("version", SUPPORTED_VERSION)
        root.put("exportedAtMs", payload.exportedAtMs.coerceAtLeast(0L))
        root.put("adaptiveWeightsJson", payload.adaptiveWeightsJson)
        root.put("shadowWins", payload.shadowWins.coerceAtLeast(0))
        root.put("shadowLosses", payload.shadowLosses.coerceAtLeast(0))
        root.put("shadowNetR", sanitizeFinite(payload.shadowNetR, 0.0, -10_000.0, 10_000.0))
        root.put("equityUsd", sanitizeFinite(payload.equityUsd, 1000.0, 10.0, 100_000_000.0))
        root.put("baseRiskPct", sanitizeFinite(payload.baseRiskPct, 1.0, 0.1, 5.0))
        root.put("brokerSpreadOffsetUsd", sanitizeFinite(payload.brokerSpreadOffsetUsd, 0.0, 0.0, 2.0))
        root.put("brokerPriceOffsetUsd", sanitizeFinite(payload.brokerPriceOffsetUsd, 0.0, -5.0, 5.0))
        root.put("minConfluenceAlerts", payload.minConfluenceAlerts.coerceIn(2, 10))

        val sigArr = JSONArray()
        payload.signals.take(MAX_SIGNALS).forEach { s ->
            val obj = JSONObject()
            obj.put("key", s.idempotencyKey)
            obj.put("ts", s.timestampMs)
            obj.put("exp", s.expiresAtMs)
            obj.put("pb", s.playbook.code)
            obj.put("dir", s.direction.name)
            obj.put("entry", sanitizeFinite(s.entryPrice, 0.0, 0.0, 100_000.0))
            obj.put("sl", sanitizeFinite(s.stopLoss, 0.0, 0.0, 100_000.0))
            obj.put("tp1", sanitizeFinite(s.tp1Price, 0.0, 0.0, 100_000.0))
            obj.put("tp2", sanitizeFinite(s.tp2Price, 0.0, 0.0, 100_000.0))
            obj.put("netRr", sanitizeFinite(s.netRr, 0.0, 0.0, 50.0))
            obj.put("grossRr", sanitizeFinite(s.grossRr, 0.0, 0.0, 50.0))
            obj.put("lots", sanitizeFinite(s.suggestedLots, 0.0, 0.0, 1000.0))
            obj.put("riskPct", sanitizeFinite(s.riskPctUsed, 0.0, 0.0, 10.0))
            obj.put("atr", sanitizeFinite(s.atrM15, 3.0, 0.0, 500.0))
            obj.put("spread", sanitizeFinite(s.spreadAtSignal, 0.25, 0.0, 50.0))
            obj.put("sRaw", sanitizeFinite(s.sRawAtSignal, 0.0, 0.0, 100.0))
            obj.put("sNorm", sanitizeFinite(s.sNormAtSignal, 0.0, 0.0, 1.0))
            obj.put("regime", s.regime.name)
            obj.put("session", s.session.name)
            obj.put("htf", s.htfBias)
            obj.put("smt", s.smtState.name)
            obj.put("status", s.status.name)
            obj.put("rationale", s.rationale)
            if (s.realizedR != null && s.realizedR.isFinite()) {
                obj.put("realizedR", s.realizedR.coerceIn(-50.0, 50.0))
            }
            sigArr.put(obj)
        }
        root.put("signals", sigArr)
        return root
    }

    /** Computes the canonical integrity string for full SHA-256 verification. */
    private fun canonicalDigestInput(root: JSONObject): String {
        val parts = listOf(
            root.optString("app", ""),
            root.optInt("version", -1).toString(),
            root.optLong("exportedAtMs", -1L).toString(),
            root.optString("adaptiveWeightsJson", ""),
            root.optInt("shadowWins", -1).toString(),
            root.optInt("shadowLosses", -1).toString(),
            root.optDouble("shadowNetR", Double.NaN).toString(),
            root.optDouble("equityUsd", Double.NaN).toString(),
            root.optDouble("baseRiskPct", Double.NaN).toString(),
            root.optDouble("brokerSpreadOffsetUsd", Double.NaN).toString(),
            root.optDouble("brokerPriceOffsetUsd", Double.NaN).toString(),
            root.optInt("minConfluenceAlerts", -1).toString(),
            root.optJSONArray("signals")?.toString() ?: "[]"
        )
        return parts.joinToString("\n")
    }

    fun encode(payload: BackupPayload): String {
        val root = canonicalBody(payload)
        val digestHex = Indicators.sha256Hex(canonicalDigestInput(root))
        root.put("integritySha256", digestHex)
        return root.toString(2)
    }

    /**
     * Strictly decodes and verifies a backup JSON string.
     * Returns null if oversized, malformed, missing/invalid SHA-256 digest, unsupported version,
     * or containing any non-finite / out-of-domain values. Never silently coerces corrupt records.
     */
    fun decode(rawJson: String): BackupPayload? {
        if (rawJson.isBlank()) return null
        if (rawJson.toByteArray(Charsets.UTF_8).size > MAX_BACKUP_BYTES) return null
        return runCatching {
            val root = JSONObject(rawJson)
            if (root.optString("app") != "ZuhriXauV3") return@runCatching null
            val version = root.optInt("version", -1)
            if (version != SUPPORTED_VERSION) return@runCatching null

            val providedSha = root.optString("integritySha256", "").lowercase()
            if (providedSha.length != 64 || !providedSha.all { it in '0'..'9' || it in 'a'..'f' }) {
                return@runCatching null
            }
            val expectedSha = Indicators.sha256Hex(canonicalDigestInput(root)).lowercase()
            if (!MessageDigest.isEqual(
                    providedSha.toByteArray(Charsets.US_ASCII),
                    expectedSha.toByteArray(Charsets.US_ASCII)
                )
            ) {
                return@runCatching null
            }

            val exportedAtMs = root.optLong("exportedAtMs", -1L)
            if (exportedAtMs < 0L) return@runCatching null

            val adaptiveWeightsJson = root.optString("adaptiveWeightsJson", "")
            if (adaptiveWeightsJson.isNotBlank()) {
                // Must be a valid JSON object if provided
                JSONObject(adaptiveWeightsJson)
            }

            val shadowWins = requireIntInRange(root, "shadowWins", 0, 1_000_000) ?: return@runCatching null
            val shadowLosses = requireIntInRange(root, "shadowLosses", 0, 1_000_000) ?: return@runCatching null
            val shadowNetR = requireFiniteInRange(root, "shadowNetR", -10_000.0, 10_000.0) ?: return@runCatching null
            val equityUsd = requireFiniteInRange(root, "equityUsd", 10.0, 100_000_000.0) ?: return@runCatching null
            val baseRiskPct = requireFiniteInRange(root, "baseRiskPct", 0.1, 5.0) ?: return@runCatching null
            val brokerSpreadOffsetUsd = requireFiniteInRange(root, "brokerSpreadOffsetUsd", 0.0, 2.0) ?: return@runCatching null
            val brokerPriceOffsetUsd = requireFiniteInRange(root, "brokerPriceOffsetUsd", -5.0, 5.0) ?: return@runCatching null
            val minConfluenceAlerts = requireIntInRange(root, "minConfluenceAlerts", 2, 10) ?: return@runCatching null

            val sigArr = root.optJSONArray("signals") ?: return@runCatching null
            if (sigArr.length() > MAX_SIGNALS) return@runCatching null
            val signals = ArrayList<TradingSignal>(sigArr.length())
            for (i in 0 until sigArr.length()) {
                val o = sigArr.optJSONObject(i) ?: return@runCatching null
                val key = o.optString("key")
                if (key.isBlank() || key.length > 128) return@runCatching null
                val ts = o.optLong("ts", -1L)
                val exp = o.optLong("exp", -1L)
                if (ts <= 0L || exp < 0L) return@runCatching null

                val pb = PlaybookType.entries.firstOrNull { it.code == o.optString("pb") } ?: return@runCatching null
                val dir = when (o.optString("dir")) {
                    SignalDirection.BUY.name -> SignalDirection.BUY
                    SignalDirection.SELL.name -> SignalDirection.SELL
                    else -> return@runCatching null
                }
                val entryPrice = requireFiniteInRange(o, "entry", 10.0, 100_000.0) ?: return@runCatching null
                val stopLoss = requireFiniteInRange(o, "sl", 10.0, 100_000.0) ?: return@runCatching null
                if (abs(entryPrice - stopLoss) < 0.01) return@runCatching null
                val tp1Price = requireFiniteInRange(o, "tp1", 10.0, 100_000.0) ?: return@runCatching null
                val tp2Price = requireFiniteInRange(o, "tp2", 10.0, 100_000.0) ?: return@runCatching null
                val validDirectionLevels = when (dir) {
                    SignalDirection.BUY -> stopLoss < entryPrice && tp1Price > entryPrice && tp2Price >= tp1Price
                    SignalDirection.SELL -> stopLoss > entryPrice && tp1Price < entryPrice && tp2Price <= tp1Price
                }
                if (!validDirectionLevels) return@runCatching null
                val netRr = requireFiniteInRange(o, "netRr", 0.0, 50.0) ?: return@runCatching null
                val grossRr = requireFiniteInRange(o, "grossRr", 0.0, 50.0) ?: return@runCatching null
                val suggestedLots = requireFiniteInRange(o, "lots", 0.0, 1000.0) ?: return@runCatching null
                val riskPctUsed = requireFiniteInRange(o, "riskPct", 0.0, 10.0) ?: return@runCatching null
                val atrM15 = requireFiniteInRange(o, "atr", 0.0, 500.0) ?: return@runCatching null
                val spreadAtSignal = requireFiniteInRange(o, "spread", 0.0, 50.0) ?: return@runCatching null
                val sRaw = requireFiniteInRange(o, "sRaw", 0.0, 100.0) ?: return@runCatching null
                val sNorm = requireFiniteInRange(o, "sNorm", 0.0, 1.0) ?: return@runCatching null
                val regime = MarketRegime.entries.firstOrNull { it.name == o.optString("regime") } ?: return@runCatching null
                val session = MarketSession.entries.firstOrNull { it.name == o.optString("session") } ?: return@runCatching null
                val smt = SmtDivergenceState.entries.firstOrNull { it.name == o.optString("smt") } ?: return@runCatching null
                val status = SignalStatus.entries.firstOrNull { it.name == o.optString("status") } ?: return@runCatching null
                val realizedR = if (o.has("realizedR") && !o.isNull("realizedR")) {
                    val v = o.optDouble("realizedR", Double.NaN)
                    if (!v.isFinite() || v !in -50.0..50.0) return@runCatching null
                    v
                } else null

                signals.add(
                    TradingSignal(
                        idempotencyKey = key,
                        timestampMs = ts,
                        expiresAtMs = exp,
                        playbook = pb,
                        direction = dir,
                        entryPrice = entryPrice,
                        stopLoss = stopLoss,
                        tp1Price = tp1Price,
                        tp2Price = tp2Price,
                        netRr = netRr,
                        grossRr = grossRr,
                        suggestedLots = suggestedLots,
                        riskPctUsed = riskPctUsed,
                        atrM15 = atrM15,
                        spreadAtSignal = spreadAtSignal,
                        sRawAtSignal = sRaw,
                        sNormAtSignal = sNorm,
                        regime = regime,
                        session = session,
                        htfBias = o.optString("htf", "NETRAL").take(32),
                        smtState = smt,
                        status = status,
                        rationale = o.optString("rationale", "").take(500),
                        realizedR = realizedR
                    )
                )
            }
            BackupPayload(
                version = version,
                exportedAtMs = exportedAtMs,
                signals = signals,
                adaptiveWeightsJson = adaptiveWeightsJson,
                shadowWins = shadowWins,
                shadowLosses = shadowLosses,
                shadowNetR = shadowNetR,
                equityUsd = equityUsd,
                baseRiskPct = baseRiskPct,
                brokerSpreadOffsetUsd = brokerSpreadOffsetUsd,
                brokerPriceOffsetUsd = brokerPriceOffsetUsd,
                minConfluenceAlerts = minConfluenceAlerts
            )
        }.getOrNull()
    }

    private fun sanitizeFinite(value: Double, fallback: Double, min: Double, max: Double): Double {
        return if (value.isFinite()) value.coerceIn(min, max) else fallback
    }

    private fun requireFiniteInRange(obj: JSONObject, key: String, min: Double, max: Double): Double? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val v = obj.optDouble(key, Double.NaN)
        if (!v.isFinite() || v < min || v > max) return null
        return v
    }

    private fun requireIntInRange(obj: JSONObject, key: String, min: Int, max: Int): Int? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.opt(key)
        val v = when (raw) {
            is Number -> {
                val d = raw.toDouble()
                if (!d.isFinite() || d % 1.0 != 0.0) return null
                d.toInt()
            }
            else -> return null
        }
        if (v < min || v > max) return null
        return v
    }
}
