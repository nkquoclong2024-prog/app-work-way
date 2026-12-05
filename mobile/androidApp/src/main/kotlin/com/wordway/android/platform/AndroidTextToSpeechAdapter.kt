package com.wordway.android.platform

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.speech.TextToSpeechPort
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume

/**
 * Native Android TextToSpeech adapter satisfying KMP TextToSpeechPort (F-16..F-20, EC-09).
 */
class AndroidTextToSpeechAdapter(
    context: Context,
) : TextToSpeechPort {
    private val pending = ConcurrentHashMap<String, Continuation<Unit>>()

    @Volatile
    private var ready: Boolean = false

    private val engine: TextToSpeech =
        TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
        }.apply {
            setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit

                    override fun onDone(utteranceId: String?) {
                        utteranceId?.let { id -> pending.remove(id)?.resume(Unit) }
                    }

                    @Deprecated("Deprecated in Android SDK", ReplaceWith("onError(utteranceId, errorCode)"))
                    @Suppress("OVERRIDE_DEPRECATION")
                    override fun onError(utteranceId: String?) {
                        utteranceId?.let { id -> pending.remove(id)?.resume(Unit) }
                    }

                    override fun onError(
                        utteranceId: String?,
                        errorCode: Int,
                    ) {
                        utteranceId?.let { id -> pending.remove(id)?.resume(Unit) }
                    }
                },
            )
        }

    override fun hasVoiceFor(language: LanguageCode): Boolean {
        if (!ready) return false
        val availability = engine.isLanguageAvailable(language.toAndroidLocale())
        return availability >= TextToSpeech.LANG_AVAILABLE
    }

    override suspend fun speak(
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        if (!ready || text.isBlank()) return

        val locale = language.toAndroidLocale()
        if (engine.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) {
            engine.language = locale
        }
        if (!voiceId.isNullOrBlank()) {
            engine.voices?.firstOrNull { it.name == voiceId }?.let { engine.voice = it }
        }
        engine.setSpeechRate(speechRate)

        val utteranceId = UUID.randomUUID().toString()
        suspendCancellableCoroutine { cont ->
            pending[utteranceId] = cont
            cont.invokeOnCancellation {
                pending.remove(utteranceId)
                engine.stop()
            }
            val queued = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (queued != TextToSpeech.SUCCESS) {
                pending.remove(utteranceId)?.resume(Unit)
            }
        }
    }

    override fun stop() {
        engine.stop()
        val remaining = pending.keys.toList()
        remaining.forEach { key -> pending.remove(key)?.resume(Unit) }
    }

    fun shutdown() {
        stop()
        engine.shutdown()
        ready = false
    }

    private fun LanguageCode.toAndroidLocale(): Locale =
        when (this) {
            LanguageCode.VI -> Locale.forLanguageTag("vi-VN")
            LanguageCode.EN -> Locale.US
            LanguageCode.JA -> Locale.JAPAN
            LanguageCode.KO -> Locale.KOREA
            LanguageCode.ZH -> Locale.SIMPLIFIED_CHINESE
            LanguageCode.FR -> Locale.FRANCE
        }
}
