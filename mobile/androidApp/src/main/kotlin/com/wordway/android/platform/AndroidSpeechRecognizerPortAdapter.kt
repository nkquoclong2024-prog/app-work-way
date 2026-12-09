package com.wordway.android.platform

import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.speech.SpeechRecognitionResult
import com.wordway.shared.core.speech.SpeechRecognizerPort
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import kotlin.coroutines.resume

internal interface SpeechDictationBridge {
    fun currentAvailability(): SpeechRecognitionAvailability

    fun isOnDeviceRecognitionAvailable(): Boolean =
        currentAvailability() == SpeechRecognitionAvailability.ON_DEVICE_READY

    fun isNetworkConnected(): Boolean = false

    fun requireOnDeviceOnly(): Boolean = false

    fun deviceDefaultLanguage(): LanguageCode? = LanguageCode.VI

    fun startListening(
        localeTag: String,
        onPartial: (String) -> Unit,
        onRmsChanged: (Float) -> Unit,
        onResult: (SpeechDictationResult) -> Unit,
    ): Boolean

    fun stopListening()

    fun cancel()
}

private class AndroidSpeechRecognizerBridge(
    private val adapter: AndroidSpeechRecognizerAdapter,
    private val isNetworkConnectedProvider: () -> Boolean = { false },
    private val requireOnDeviceOnlyProvider: () -> Boolean = { false },
) : SpeechDictationBridge {
    override fun currentAvailability(): SpeechRecognitionAvailability = adapter.currentAvailability()

    override fun isOnDeviceRecognitionAvailable(): Boolean = adapter.isOnDeviceRecognitionAvailable()

    override fun isNetworkConnected(): Boolean = runCatching { isNetworkConnectedProvider() }.getOrDefault(false)

    override fun requireOnDeviceOnly(): Boolean = runCatching { requireOnDeviceOnlyProvider() }.getOrDefault(false)

    override fun deviceDefaultLanguage(): LanguageCode? =
        runCatching { LanguageCode.fromIsoCode(Locale.getDefault().language) }.getOrNull()

    override fun startListening(
        localeTag: String,
        onPartial: (String) -> Unit,
        onRmsChanged: (Float) -> Unit,
        onResult: (SpeechDictationResult) -> Unit,
    ): Boolean =
        adapter.startListening(
            localeTag = localeTag,
            onPartial = onPartial,
            onRmsChanged = onRmsChanged,
            onResult = onResult,
        )

    override fun stopListening() {
        adapter.stopListening()
    }

    override fun cancel() {
        adapter.cancel()
    }
}

/**
 * Bridges [AndroidSpeechRecognizerAdapter] into KMP's narrow [SpeechRecognizerPort], preserving
 * [SpeechDictationPolicy.shouldFallbackToMultimodalAudio] semantics (ADR-0007, ADR-0010).
 */
class AndroidSpeechRecognizerPortAdapter internal constructor(
    private val bridge: SpeechDictationBridge,
) : SpeechRecognizerPort {
    constructor(
        adapter: AndroidSpeechRecognizerAdapter,
        isNetworkConnected: () -> Boolean = { false },
        requireOnDeviceOnly: () -> Boolean = { false },
    ) : this(AndroidSpeechRecognizerBridge(adapter, isNetworkConnected, requireOnDeviceOnly))

    private val lock = Any()
    private var activeContinuation: CancellableContinuation<SpeechRecognitionResult>? = null

    override fun isAvailable(language: LanguageCode): Boolean {
        val onlineAllowed = !bridge.requireOnDeviceOnly() && bridge.isNetworkConnected()
        return when (bridge.currentAvailability()) {
            SpeechRecognitionAvailability.ON_DEVICE_READY ->
                (bridge.isOnDeviceRecognitionAvailable() && language == bridge.deviceDefaultLanguage()) ||
                    onlineAllowed
            SpeechRecognitionAvailability.SYSTEM_READY -> onlineAllowed
            SpeechRecognitionAvailability.PERMISSION_REQUIRED,
            SpeechRecognitionAvailability.UNAVAILABLE,
            -> false
        }
    }

    override suspend fun listenOnce(
        languageTag: String,
        onPartial: (String) -> Unit,
        onRmsChanged: (Float) -> Unit,
    ): SpeechRecognitionResult {
        val avail = bridge.currentAvailability()
        if (avail == SpeechRecognitionAvailability.PERMISSION_REQUIRED) {
            return SpeechRecognitionResult.Unavailable("Cần cấp quyền Micro để nhận diện giọng nói.")
        }
        if (avail == SpeechRecognitionAvailability.UNAVAILABLE) {
            return SpeechRecognitionResult.Unavailable(
                "Thiết bị chưa có trình nhận diện giọng nói ngoại tuyến.",
            )
        }

        return suspendCancellableCoroutine { cont ->
            val previous =
                synchronized(lock) {
                    val prev = activeContinuation
                    activeContinuation = cont
                    prev
                }
            if (previous != null && previous.isActive) {
                previous.resume(SpeechRecognitionResult.Cancelled)
            }

            cont.invokeOnCancellation {
                synchronized(lock) {
                    if (activeContinuation === cont) {
                        activeContinuation = null
                    }
                }
                bridge.cancel()
            }

            val started =
                bridge.startListening(
                    localeTag = languageTag,
                    onPartial = onPartial,
                    onRmsChanged = onRmsChanged,
                ) { dictationResult ->
                    val mapped = mapDictationResult(dictationResult)
                    resumeActive(cont, mapped)
                }

            if (!started) {
                resumeActive(
                    cont,
                    SpeechRecognitionResult.Unavailable(
                        "Không thể khởi chạy trình nhận diện giọng nói.",
                    ),
                )
            }
        }
    }

    override fun stopListening() {
        bridge.stopListening()
    }

    override fun cancel() {
        val pending =
            synchronized(lock) {
                val cur = activeContinuation
                activeContinuation = null
                cur
            }
        bridge.cancel()
        if (pending != null && pending.isActive) {
            pending.resume(SpeechRecognitionResult.Cancelled)
        }
    }

    private fun resumeActive(
        cont: CancellableContinuation<SpeechRecognitionResult>,
        result: SpeechRecognitionResult,
    ) {
        val shouldResume =
            synchronized(lock) {
                if (activeContinuation === cont) {
                    activeContinuation = null
                    true
                } else {
                    false
                }
            }
        if (shouldResume && cont.isActive) {
            cont.resume(result)
        }
    }

    private fun mapDictationResult(result: SpeechDictationResult): SpeechRecognitionResult {
        val cleaned = result.transcript?.trim()?.takeIf { it.isNotEmpty() }
        if (cleaned != null) {
            return SpeechRecognitionResult.Transcript(cleaned)
        }
        val shouldFallback =
            result.errorCode?.let { code ->
                SpeechDictationPolicy.shouldFallbackToMultimodalAudio(
                    errorCode = code,
                    partialTranscript = "",
                )
            } ?: result.shouldFallbackToAudioCapture
        val reason =
            if (shouldFallback) {
                "Không thể nhận diện lời nói trực tiếp — chuyển sang thu âm đa phương thức."
            } else {
                "Chưa nghe rõ câu hỏi — thử nói lại nhé."
            }
        return SpeechRecognitionResult.Failed(
            reason = reason,
            shouldFallbackToAudio = shouldFallback,
        )
    }
}
