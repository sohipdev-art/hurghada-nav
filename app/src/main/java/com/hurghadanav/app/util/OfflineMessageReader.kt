package com.hurghadanav.app.util

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Lightweight zero-bloat offline customer message reader using Android TextToSpeech
 * paired with EgyptianTextNormalizer (Franco-Arab, delivery abbreviations, numbers).
 */
class OfflineMessageReader(context: Context) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = null
    private var ready = false
    private var pendingText: String? = null
    private var currentCallback: ((Boolean) -> Unit)? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    init {
        try {
            tts = TextToSpeech(context.applicationContext, this)
        } catch (_: Exception) {
            ready = false
        }
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            ready = false
            return
        }
        val engine = tts ?: return
        try {
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            val eg = Locale("ar", "EG")
            val egRes = engine.setLanguage(eg)
            if (egRes == TextToSpeech.LANG_MISSING_DATA || egRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale("ar"))
            }
            engine.setSpeechRate(1.02f)
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    mainHandler.post { currentCallback?.invoke(true) }
                }
                override fun onDone(utteranceId: String?) {
                    mainHandler.post { currentCallback?.invoke(false) }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    mainHandler.post { currentCallback?.invoke(false) }
                }
            })
            ready = true
            val queued = pendingText
            pendingText = null
            if (!queued.isNullOrBlank()) {
                speak(queued, currentCallback)
            }
        } catch (_: Exception) {
            ready = false
        }
    }

    fun speak(rawMessage: String, onSpeakingChanged: ((Boolean) -> Unit)? = null): Boolean {
        val spoken = EgyptianTextNormalizer.normalizeForSpeech(rawMessage)
        if (spoken.isBlank()) return false
        currentCallback = onSpeakingChanged
        if (!ready) {
            pendingText = spoken
            return true
        }
        return try {
            val res = tts?.speak(spoken, TextToSpeech.QUEUE_FLUSH, null, "msg_${System.currentTimeMillis()}")
            res == TextToSpeech.SUCCESS
        } catch (_: Exception) {
            onSpeakingChanged?.invoke(false)
            false
        }
    }

    fun stop() {
        pendingText = null
        try { tts?.stop() } catch (_: Exception) {}
        currentCallback?.invoke(false)
    }

    fun isSpeaking(): Boolean = try { tts?.isSpeaking == true } catch (_: Exception) { false }

    fun shutdown() {
        stop()
        try { tts?.shutdown() } catch (_: Exception) {}
        tts = null
        ready = false
    }
}
