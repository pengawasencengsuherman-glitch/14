package com.example.service

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.util.Log
import com.example.core.SignalDirection
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * On-device, zero-API-key TextToSpeech speaker announcing aligned BUY/SELL confluence signals.
 */
class VoiceAlertSpeaker(private val context: Context) : TextToSpeech.OnInitListener {

    companion object {
        private const val TAG = "VoiceAlertSpeaker"
        private const val UTTERANCE_CONFLUENCE = "zuhri_confluence_alert"
        private const val UTTERANCE_TEST = "zuhri_voice_test"
        private const val INITIAL_RETRY_MS = 5_000L
        private const val MAX_RETRY_MS = 300_000L
    }

    private var tts: TextToSpeech? = null
    private val isReady = AtomicBoolean(false)
    private var isIndonesianSupported = true
    private val pendingMessages = ArrayDeque<Triple<String, String, String>>()
    private var initFailures = 0
    private var nextRetryAtMs = 0L

    @Synchronized
    private fun ensureInitialized() {
        if (tts != null) return
        val nowMs = System.currentTimeMillis()
        if (nowMs < nextRetryAtMs) return
        try {
            tts = TextToSpeech(context.applicationContext, this)
        } catch (e: Exception) {
            recordInitFailure("Failed to initialize TextToSpeech", e)
        }
    }

    private fun recordInitFailure(msg: String, error: Throwable? = null) {
        initFailures = (initFailures + 1).coerceAtMost(7)
        val backoffMs = (INITIAL_RETRY_MS shl (initFailures - 1)).coerceAtMost(MAX_RETRY_MS)
        nextRetryAtMs = System.currentTimeMillis() + backoffMs
        if (error != null) {
            Log.e(TAG, "$msg (retry in ${backoffMs / 1000}s)", error)
        } else {
            Log.w(TAG, "$msg (retry in ${backoffMs / 1000}s)")
        }
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            isReady.set(false)
            synchronized(this) {
                runCatching { tts?.shutdown() }
                    .onFailure { Log.w(TAG, "TTS shutdown after failed init threw", it) }
                tts = null
                pendingMessages.clear()
                recordInitFailure("TTS init failed with status=$status")
            }
            return
        }
        synchronized(this) {
            initFailures = 0
            nextRetryAtMs = 0L
        }
        val engine = tts ?: return
        try {
            val idLocale = Locale.Builder().setLanguage("id").setRegion("ID").build()
            val langResult = engine.setLanguage(idLocale)
            if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                isIndonesianSupported = false
                engine.language = Locale.US
            } else {
                isIndonesianSupported = true
            }

            engine.setSpeechRate(0.95f)
            engine.setPitch(1.02f)
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            isReady.set(true)

            synchronized(this) {
                while (pendingMessages.isNotEmpty()) {
                    val (idText, enText, id) = pendingMessages.removeFirst()
                    val finalText = if (isIndonesianSupported) idText else enText
                    speakNow(engine, finalText, id, flush = false)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error configuring TTS", e)
        }
    }

    fun speakConfluence(
        direction: SignalDirection,
        playbookCode: String,
        agreementCount: Int,
        totalEngines: Int
    ) {
        val dirWord = if (direction == SignalDirection.BUY) "BUY" else "SELL"
        val idText = when {
            agreementCount >= 10 -> "Perhatian. Konfluensi tinggi sepuluh dari sepuluh XAUUSD searah $dirWord. Seluruh 10 mesin searah $dirWord. Patuhi manajemen risiko."
            agreementCount >= 8 -> "Perhatian. Konfluensi tinggi $agreementCount dari $totalEngines mesin XAUUSD searah $dirWord."
            agreementCount >= 5 -> "Perhatian. Konfluensi kuat $agreementCount dari $totalEngines mesin XAUUSD searah $dirWord."
            agreementCount >= 3 -> "Perhatian. Sinyal kuat $agreementCount dari $totalEngines mesin independen XAUUSD searah $dirWord."
            else -> "Perhatian. Sinyal XAUUSD searah $dirWord. $agreementCount dari $totalEngines mesin sepakat."
        }
        val enText = when {
            agreementCount >= 10 -> "High confluence alert. All 10 engines aligned XAUUSD $dirWord. Follow risk limits."
            agreementCount >= 8 -> "High confluence alert. $agreementCount of $totalEngines engines aligned XAUUSD $dirWord."
            agreementCount >= 5 -> "Strong confluence alert. $agreementCount of $totalEngines engines aligned XAUUSD $dirWord."
            agreementCount >= 3 -> "Strong alert. $agreementCount of $totalEngines engines aligned XAUUSD $dirWord."
            else -> "Alert. $agreementCount of $totalEngines engines aligned XAUUSD $dirWord."
        }
        enqueueSpeech(idText, enText, UTTERANCE_CONFLUENCE)
    }

    fun speakTest(direction: SignalDirection) {
        val dirWord = if (direction == SignalDirection.BUY) "BUY" else "SELL"
        val idText = "Tes suara aktif. Sinyal emas searah $dirWord."
        val enText = "Voice test active. Aligned gold $dirWord signal."
        enqueueSpeech(idText, enText, UTTERANCE_TEST, flush = true)
    }

    fun speakTradeMilestone(idText: String, enText: String) {
        enqueueSpeech(idText, enText, "zuhri_trade_milestone", flush = false)
    }

    @Synchronized
    private fun enqueueSpeech(idText: String, enText: String, utteranceId: String, flush: Boolean = false) {
        ensureInitialized()
        val engine = tts
        if (engine != null && isReady.get()) {
            val message = if (isIndonesianSupported) idText else enText
            speakNow(engine, message, utteranceId, flush)
        } else {
            if (flush) pendingMessages.clear()
            while (pendingMessages.size >= 3) pendingMessages.removeFirst()
            pendingMessages.addLast(Triple(idText, enText, utteranceId))
        }
    }

    private fun speakNow(engine: TextToSpeech, text: String, utteranceId: String, flush: Boolean) {
        try {
            val mode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            engine.speak(text, mode, null, utteranceId)
        } catch (e: Exception) {
            Log.e(TAG, "TTS speak failed", e)
        }
    }

    @Synchronized
    fun shutdown() {
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (e: Exception) {
            Log.w(TAG, "TTS shutdown failed", e)
        } finally {
            tts = null
            isReady.set(false)
            pendingMessages.clear()
            initFailures = 0
            nextRetryAtMs = 0L
        }
    }
}