package com.wordway.android.platform

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.speech.TextToSpeechPort
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Thread-safe continuation tracker bridging [UtteranceProgressListener] callbacks (`onDone`,
 * `onError`, and `onStop` for `QUEUE_FLUSH` interruptions) back to suspending callers cleanly.
 */
internal class TtsUtteranceContinuationRegistry {
    private val pending = ConcurrentHashMap<String, CancellableContinuation<Unit>>()

    fun register(
        utteranceId: String,
        continuation: CancellableContinuation<Unit>,
    ) {
        pending[utteranceId] = continuation
    }

    fun remove(utteranceId: String) {
        pending.remove(utteranceId)
    }

    fun onDone(utteranceId: String?) {
        complete(utteranceId)
    }

    fun onError(utteranceId: String?) {
        complete(utteranceId)
    }

    fun onStop(
        utteranceId: String?,
        @Suppress("UNUSED_PARAMETER") interrupted: Boolean,
    ) {
        complete(utteranceId)
    }

    fun clearAndCompleteAll() {
        val keys = pending.keys.toList()
        keys.forEach { key -> complete(key) }
    }

    fun pendingCount(): Int = pending.size

    private fun complete(utteranceId: String?) {
        val id = utteranceId ?: return
        val cont = pending.remove(id) ?: return
        if (cont.isActive) {
            cont.resume(Unit)
        }
    }
}

/**
 * Native Android TextToSpeech adapter satisfying KMP TextToSpeechPort (F-16..F-20, EC-09).
 */
class AndroidTextToSpeechAdapter(
    context: Context,
) : TextToSpeechPort {
    private val registry = TtsUtteranceContinuationRegistry()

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
                        registry.onDone(utteranceId)
                    }

                    override fun onStop(
                        utteranceId: String?,
                        interrupted: Boolean,
                    ) {
                        registry.onStop(utteranceId, interrupted)
                    }

                    // Required abstract method on Android UtteranceProgressListener despite API 21 deprecation.
                    @Deprecated("Deprecated in Android SDK", ReplaceWith("onError(utteranceId, errorCode)"))
                    @Suppress("OVERRIDE_DEPRECATION")
                    override fun onError(utteranceId: String?) {
                        registry.onError(utteranceId)
                    }

                    override fun onError(
                        utteranceId: String?,
                        errorCode: Int,
                    ) {
                        registry.onError(utteranceId)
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
            registry.register(utteranceId, cont)
            cont.invokeOnCancellation {
                registry.remove(utteranceId)
                engine.stop()
            }
            val queued = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            if (queued != TextToSpeech.SUCCESS) {
                registry.onError(utteranceId)
            }
        }
    }

    override fun stop() {
        engine.stop()
        registry.clearAndCompleteAll()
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
