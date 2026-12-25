package com.example.data.ai

import android.util.Log
import androidx.compose.runtime.Immutable
import com.example.core.EngineSnapshot
import com.example.core.MarketSessionClock
import com.example.core.SignalRecapSummary
import com.example.core.SmtDivergenceState
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import java.util.Locale

private const val TAG = "GeminiAiAnalyst"
private const val PRIMARY_MODEL_NAME = "gemini-4-hydrogen"
private const val FALLBACK_MODEL_NAME = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded"
)

@Immutable
sealed interface GeminiAnalystUiState {
    data object Idle : GeminiAnalystUiState
    data class Loading(val topic: String) : GeminiAnalystUiState
    data class Streaming(val topic: String, val text: String, val modelLabel: String) : GeminiAnalystUiState
    data class Success(val topic: String, val text: String, val modelLabel: String, val stamp: String) : GeminiAnalystUiState
    data class Error(val topic: String, val message: String) : GeminiAnalystUiState
}

/**
 * Streaming Gemini AI analyst via Firebase AI Logic (no API key hardcoded).
 * Strictly limited to qualitative explanations, macro news briefings, and journal coaching —
 * never overrides mathematical Entry/SL/TP calculations.
 */
class GeminiAiAnalyst {

    private val analystSystemInstruction = content {
        text(
            "Anda adalah analis risiko kuantitatif senior untuk aplikasi XAUUSD pribadi bernama GoldNote XAU. " +
                "Jawab ringkas, tajam, jujur, tanpa janji profit, dalam Bahasa Indonesia yang mudah dipindai (maksimal 5 poin pendek). " +
                "HANYA gunakan angka dan fakta yang diberikan dalam data pengguna; jangan pernah mengarang harga, berita, atau winrate."
        )
    }

    private fun buildModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                maxOutputTokens = 2048
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = analystSystemInstruction
        )

    private val primaryModel: GenerativeModel by lazy {
        // gemini-4-hydrogen requires ThinkingLevel.LOW or higher (MINIMAL fails with HTTP 400).
        buildModel(PRIMARY_MODEL_NAME, ThinkingLevel.LOW)
    }

    private val fallbackModel: GenerativeModel by lazy {
        buildModel(FALLBACK_MODEL_NAME, ThinkingLevel.MINIMAL)
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase(Locale.US)
            if ("app check" in msg || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg)) return false
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { it in msg }
        }
        return false
    }

    fun streamAnalysis(topic: String, prompt: String, stamp: String): Flow<GeminiAnalystUiState> = flow {
        emit(GeminiAnalystUiState.Loading(topic))
        var activeModelLabel = "Gemini Hydrogen"
        var emittedText = false
        try {
            val fullText = try {
                withTimeout(PRIMARY_TIMEOUT_MS) {
                    val acc = StringBuilder()
                    primaryModel.generateContentStream(prompt).collect { chunk ->
                        val delta = chunk.text
                        if (!delta.isNullOrEmpty()) {
                            emittedText = true
                            acc.append(delta)
                            emit(GeminiAnalystUiState.Streaming(topic, acc.toString(), activeModelLabel))
                        }
                    }
                    acc.toString()
                }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; failing over to $FALLBACK_MODEL_NAME", e)
                activeModelLabel = "Gemini Flash-Lite (Fallback)"
                withTimeout(FALLBACK_TIMEOUT_MS) {
                    val acc = StringBuilder()
                    fallbackModel.generateContentStream(prompt).collect { chunk ->
                        val delta = chunk.text
                        if (!delta.isNullOrEmpty()) {
                            emittedText = true
                            acc.append(delta)
                            emit(GeminiAnalystUiState.Streaming(topic, acc.toString(), activeModelLabel))
                        }
                    }
                    acc.toString()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (emittedText || !isTransientAiFailure(e)) throw e
                Log.w(TAG, "Primary model transient failure; failing over to $FALLBACK_MODEL_NAME", e)
                activeModelLabel = "Gemini Flash-Lite (Fallback)"
                withTimeout(FALLBACK_TIMEOUT_MS) {
                    val acc = StringBuilder()
                    fallbackModel.generateContentStream(prompt).collect { chunk ->
                        val delta = chunk.text
                        if (!delta.isNullOrEmpty()) {
                            emittedText = true
                            acc.append(delta)
                            emit(GeminiAnalystUiState.Streaming(topic, acc.toString(), activeModelLabel))
                        }
                    }
                    acc.toString()
                }
            }

            if (fullText.isNotBlank()) {
                emit(GeminiAnalystUiState.Success(topic, fullText.trim(), activeModelLabel, stamp))
            } else {
                emit(GeminiAnalystUiState.Error(topic, "Model AI mengembalikan respons kosong."))
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini streaming timed out after fallback", e)
            emit(GeminiAnalystUiState.Error(topic, "Waktu tunggu AI habis. Coba ulang beberapa saat lagi."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini analysis failed for topic=$topic", e)
            emit(GeminiAnalystUiState.Error(topic, e.localizedMessage ?: "Gagal menghubungi layanan Gemini AI."))
        }
    }

    fun buildJournalPrompt(recap: SignalRecapSummary): String = buildString {
        appendLine("Evaluasi disiplin jurnal XAUUSD berikut secara jujur:")
        appendLine("- Periode: ${recap.period.label}")
        appendLine("- Total trade tertutup: ${recap.closedCount} (Net ${fmt(recap.totalNetR)}R, PF ${fmt(recap.profitFactor)}, Exp ${fmt(recap.expectancyR)}R)")
        appendLine("- Max DD: ${fmt(recap.maxDrawdownR)}R, Streak loss terburuk: ${recap.worstLossStreak}x")
        appendLine("- BUY: ${recap.buyClosed} (${fmt(recap.buyNetR)}R) | SELL: ${recap.sellClosed} (${fmt(recap.sellNetR)}R)")
        val pb = recap.playbookRows.filter { it.totalClosed > 0 }
            .joinToString("; ") { "${it.playbook.code}:${it.totalClosed}t/${fmt(it.netR)}R" }
        if (pb.isNotBlank()) appendLine("- Playbook: $pb")
        appendLine("Berikan: (1) diagnosis risiko terbesar, (2) playbook yang layak dipertahankan vs direm, (3) aturan lot praktis berikutnya.")
    }

    fun buildMacroPrompt(snapshot: EngineSnapshot): String = buildString {
        appendLine("Rangkum risiko makro USD & kondisi pasar emas XAUUSD saat ini:")
        appendLine("- Sesi: ${snapshot.session.label} (Tradable=${snapshot.session.isTradable})")
        snapshot.quote?.let {
            appendLine("- Spot XAU: Bid ${fmt(it.bid)} / Ask ${fmt(it.ask)} (Spread $${fmt(it.spreadPrice)})")
        }
        appendLine("- Rezim: ${snapshot.regime.label} | Stres: ${snapshot.stress.tier.name} (S_raw ${fmt(snapshot.stress.sRaw)})")
        appendLine("- Proteksi Global: ${if (snapshot.globalSafety.isSafeForConfluenceAlert) "AMAN" else "DITAHAN (${snapshot.globalSafety.blockingReason ?: "filter aktif"})"}")
        snapshot.macro.dxyChangePct?.let { appendLine("- DXY change: ${fmt(it)}%") }
        snapshot.macro.us10yChangePct?.let { appendLine("- US10Y change: ${fmt(it)}%") }
        if (snapshot.macro.smtDivergence != SmtDivergenceState.NONE) {
            appendLine("- SMT Divergence: ${snapshot.macro.smtDivergence.label}")
        }
        val upcoming = snapshot.economicEvents.filter { it.isHighImpactUsd }.take(5)
        if (upcoming.isNotEmpty()) {
            appendLine("- Kalender High-Impact USD:")
            upcoming.forEach { ev ->
                appendLine("  * ${ev.title} (${MarketSessionClock.formatWibShortDateTime(ev.timestampMs)} WIB, Est ${ev.forecast}, Prev ${ev.previous})")
            }
        } else {
            appendLine("- Kalender High-Impact USD: tidak ada event terdekat tercatat.")
        }
        appendLine("Jelaskan dampak ke volatilitas emas dan kapan sebaiknya menahan entry baru.")
    }

    fun buildSignalExplanationPrompt(snapshot: EngineSnapshot): String = buildString {
        appendLine("Jelaskan secara objektif mengapa sinyal XAUUSD saat ini muncul atau diblokir:")
        appendLine("- Status Sistem: ${snapshot.systemState.label}")
        appendLine("- Rezim: ${snapshot.regime.label} (streak ${snapshot.regimeStreak})")
        appendLine("- Gate Eksekusi: ${snapshot.gate.status} (lulus=${snapshot.gate.passed})")
        if (snapshot.gate.blockingReasons.isNotEmpty()) {
            appendLine("- Alasan Gate Gagal: ${snapshot.gate.blockingReasons.joinToString("; ")}")
        }
        appendLine("- Konfluensi V1: ${snapshot.confluence.summary} (${snapshot.confluence.agreementCount}/${snapshot.confluence.totalEngines} mesin, ${snapshot.confluence.familyCount}/${snapshot.confluence.totalFamilies} keluarga)")
        appendLine("- Riset Shadow V3/V2 H1: ${snapshot.researchConsensusLabel}")
        appendLine("- Otak Adaptif: ${snapshot.adaptiveWeightsSummary}")
        if (snapshot.fastTape.isConnected) {
            appendLine("- Radar WebSocket PAXG: ${snapshot.fastTape.burstLabel} (Δ10d $${fmt(snapshot.fastTape.delta10sUsd)}, ${fmt(snapshot.fastTape.ticksPerSec)} tick/dtk)")
        }
        snapshot.activeSignal?.let { sig ->
            appendLine("- Sinyal Aktif: ${sig.playbook.code} ${sig.direction.label} Entry ${fmt(sig.entryPrice)} SL ${fmt(sig.stopLoss)} TP1 ${fmt(sig.tp1Price)} NetRR ${fmt(sig.netRr)}")
        }
        appendLine("Berikan keputusan disiplin (eksekusi kecil / tunggu / hindari) beserta alasan faktualnya.")
    }

    private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", if (v.isFinite()) v else 0.0)
}
