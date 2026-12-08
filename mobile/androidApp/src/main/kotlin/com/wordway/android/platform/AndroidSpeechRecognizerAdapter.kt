package com.wordway.android.platform

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class SpeechRecognitionAvailability {
    ON_DEVICE_READY,
    SYSTEM_READY,
    PERMISSION_REQUIRED,
    UNAVAILABLE,
}

data class SpeechDictationState(
    val isListening: Boolean = false,
    val partialTranscript: String = "",
    val finalTranscript: String? = null,
    val normalizedRmsLevel: Float = 0f,
    val availability: SpeechRecognitionAvailability = SpeechRecognitionAvailability.UNAVAILABLE,
    val errorMessageVi: String? = null,
)

data class SpeechDictationResult(
    val transcript: String?,
    val usedOnDeviceAsr: Boolean,
    val shouldFallbackToAudioCapture: Boolean,
    val errorCode: Int? = null,
)

/**
 * Pure Kotlin speech dictation helpers (RMS scaling, error-to-fallback policy, availability resolution)
 * shared with JVM unit tests per ADR-0007.
 */
object SpeechDictationPolicy {
    const val DEFAULT_SILENCE_STOP_MS = 1_500L
    const val DEFAULT_LOCALE_TAG = "vi-VN"

    fun resolveAvailability(
        hasRecordPermission: Boolean,
        isOnDeviceAvailable: Boolean,
        isSystemRecognitionAvailable: Boolean,
    ): SpeechRecognitionAvailability =
        when {
            !isOnDeviceAvailable && !isSystemRecognitionAvailable -> SpeechRecognitionAvailability.UNAVAILABLE
            !hasRecordPermission -> SpeechRecognitionAvailability.PERMISSION_REQUIRED
            isOnDeviceAvailable -> SpeechRecognitionAvailability.ON_DEVICE_READY
            else -> SpeechRecognitionAvailability.SYSTEM_READY
        }

    /**
     * Maps Android SpeechRecognizer `onRmsChanged(rmsdB)` (typically -2 dB .. +10 dB) into [0f..1f].
     */
    fun normalizeRmsDb(rmsDb: Float): Float {
        if (!rmsDb.isFinite()) return 0f
        return ((rmsDb + 2f) / 12f).coerceIn(0f, 1f)
    }

    /**
     * Determines whether a SpeechRecognizer error code should automatically fall back to raw WAV
     * capture + Gemma 4 multimodal `Content.AudioBytes` (ADR-0007) instead of blocking the learner.
     */
    fun shouldFallbackToMultimodalAudio(
        errorCode: Int,
        partialTranscript: String,
    ): Boolean {
        if (partialTranscript.trim().isNotEmpty()) {
            return false
        }
        return when (errorCode) {
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
            SpeechRecognizer.ERROR_SERVER,
            SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
            SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT,
            SpeechRecognizer.ERROR_CLIENT,
            SpeechRecognizer.ERROR_AUDIO,
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
            -> true
            else -> false
        }
    }

    fun selectBestTranscript(
        candidates: List<String>?,
        partialFallback: String,
    ): String? {
        val primary =
            candidates
                ?.firstOrNull { it.trim().isNotEmpty() }
                ?.trim()
        if (!primary.isNullOrEmpty()) return primary
        return partialFallback.trim().takeIf { it.isNotEmpty() }
    }
}

/**
 * Native Android on-device SpeechRecognizer adapter providing real-time viewfinder dictation
 * with automatic ~1.5s silence completion and seamless fallback to multimodal Gemma 4 audio
 * whenever OS offline speech packs are missing (ADR-0007).
 */
class AndroidSpeechRecognizerAdapter(
    private val context: Context,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var activeCallback: ((SpeechDictationResult) -> Unit)? = null
    private var activePartialCallback: ((String) -> Unit)? = null
    private var activeRmsCallback: ((Float) -> Unit)? = null
    private var latestPartial: String = ""
    private var activeSessionOnDevice: Boolean = false
    private var completedCurrentSession: Boolean = false

    private val _state = MutableStateFlow(SpeechDictationState(availability = currentAvailability()))
    val state: StateFlow<SpeechDictationState> = _state.asStateFlow()

    fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun isOnDeviceRecognitionAvailable(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)
        } else {
            false
        }

    fun isSystemRecognitionAvailable(): Boolean =
        runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)

    fun currentAvailability(): SpeechRecognitionAvailability =
        SpeechDictationPolicy.resolveAvailability(
            hasRecordPermission = hasRecordAudioPermission(),
            isOnDeviceAvailable = isOnDeviceRecognitionAvailable(),
            isSystemRecognitionAvailable = isSystemRecognitionAvailable(),
        )

    fun refreshAvailability(): SpeechRecognitionAvailability {
        val next = currentAvailability()
        _state.value = _state.value.copy(availability = next)
        return next
    }

    /**
     * Starts live on-device speech dictation. Returns `true` if OS SpeechRecognizer started,
     * or `false` if unavailable/unpermitted (caller should fall back to raw WAV + Gemma 4 audio).
     */
    fun startListening(
        localeTag: String = SpeechDictationPolicy.DEFAULT_LOCALE_TAG,
        onPartial: ((String) -> Unit)? = null,
        onRmsChanged: ((Float) -> Unit)? = null,
        onResult: (SpeechDictationResult) -> Unit,
    ): Boolean {
        val avail = refreshAvailability()
        if (avail != SpeechRecognitionAvailability.ON_DEVICE_READY &&
            avail != SpeechRecognitionAvailability.SYSTEM_READY
        ) {
            return false
        }

        mainHandler.post {
            startListeningOnMainThread(
                localeTag = localeTag,
                preferOnDevice = avail == SpeechRecognitionAvailability.ON_DEVICE_READY,
                onPartial = onPartial,
                onRmsChanged = onRmsChanged,
                onResult = onResult,
            )
        }
        return true
    }

    fun stopListening() {
        mainHandler.post {
            runCatching { recognizer?.stopListening() }
        }
    }

    fun cancel() {
        mainHandler.post {
            completedCurrentSession = true
            activeCallback = null
            activePartialCallback = null
            activeRmsCallback = null
            latestPartial = ""
            runCatching { recognizer?.cancel() }
            _state.value =
                _state.value.copy(
                    isListening = false,
                    normalizedRmsLevel = 0f,
                )
        }
    }

    fun shutdown() {
        mainHandler.post {
            completedCurrentSession = true
            activeCallback = null
            activePartialCallback = null
            activeRmsCallback = null
            latestPartial = ""
            runCatching {
                recognizer?.cancel()
                recognizer?.destroy()
            }
            recognizer = null
            _state.value =
                _state.value.copy(
                    isListening = false,
                    normalizedRmsLevel = 0f,
                )
        }
    }

    private fun startListeningOnMainThread(
        localeTag: String,
        preferOnDevice: Boolean,
        onPartial: ((String) -> Unit)?,
        onRmsChanged: ((Float) -> Unit)?,
        onResult: (SpeechDictationResult) -> Unit,
    ) {
        runCatching {
            recognizer?.cancel()
            recognizer?.destroy()
        }
        recognizer = null
        latestPartial = ""
        completedCurrentSession = false
        activeCallback = onResult
        activePartialCallback = onPartial
        activeRmsCallback = onRmsChanged
        activeSessionOnDevice = preferOnDevice

        val created =
            runCatching {
                if (preferOnDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                } else {
                    SpeechRecognizer.createSpeechRecognizer(context)
                }
            }.getOrNull()

        if (created == null) {
            deliverResult(
                SpeechDictationResult(
                    transcript = null,
                    usedOnDeviceAsr = false,
                    shouldFallbackToAudioCapture = true,
                ),
            )
            return
        }

        recognizer = created
        created.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    _state.value =
                        _state.value.copy(
                            isListening = true,
                            partialTranscript = "",
                            finalTranscript = null,
                            errorMessageVi = null,
                        )
                }

                override fun onBeginningOfSpeech() = Unit

                override fun onRmsChanged(rmsdB: Float) {
                    val normalized = SpeechDictationPolicy.normalizeRmsDb(rmsdB)
                    _state.value =
                        _state.value.copy(
                            normalizedRmsLevel = normalized,
                        )
                    activeRmsCallback?.invoke(normalized)
                }

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() {
                    _state.value = _state.value.copy(normalizedRmsLevel = 0f)
                    activeRmsCallback?.invoke(0f)
                }

                override fun onError(error: Int) {
                    val bestPartial = latestPartial.trim().takeIf { it.isNotEmpty() }
                    val fallbackAudio =
                        SpeechDictationPolicy.shouldFallbackToMultimodalAudio(
                            errorCode = error,
                            partialTranscript = latestPartial,
                        )
                    deliverResult(
                        SpeechDictationResult(
                            transcript = bestPartial,
                            usedOnDeviceAsr = activeSessionOnDevice,
                            shouldFallbackToAudioCapture = fallbackAudio,
                            errorCode = error,
                        ),
                    )
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val finalText = SpeechDictationPolicy.selectBestTranscript(matches, latestPartial)
                    deliverResult(
                        SpeechDictationResult(
                            transcript = finalText,
                            usedOnDeviceAsr = activeSessionOnDevice,
                            shouldFallbackToAudioCapture = finalText == null,
                        ),
                    )
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial =
                        partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull { it.isNotBlank() }
                            ?.trim()
                            .orEmpty()
                    if (partial.isNotEmpty()) {
                        latestPartial = partial
                        _state.value = _state.value.copy(partialTranscript = partial)
                        activePartialCallback?.invoke(partial)
                    }
                }

                override fun onEvent(
                    eventType: Int,
                    params: Bundle?,
                ) = Unit
            },
        )

        val intent =
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, localeTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(
                    RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                    SpeechDictationPolicy.DEFAULT_SILENCE_STOP_MS,
                )
                putExtra(
                    RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                    1_200L,
                )
            }

        _state.value =
            _state.value.copy(
                isListening = true,
                partialTranscript = "",
                finalTranscript = null,
                errorMessageVi = null,
            )

        val started = runCatching { created.startListening(intent) }.isSuccess
        if (!started) {
            deliverResult(
                SpeechDictationResult(
                    transcript = null,
                    usedOnDeviceAsr = false,
                    shouldFallbackToAudioCapture = true,
                ),
            )
        }
    }

    private fun deliverResult(result: SpeechDictationResult) {
        if (completedCurrentSession) return
        completedCurrentSession = true
        val callback = activeCallback
        activeCallback = null
        activePartialCallback = null
        activeRmsCallback = null
        _state.value =
            _state.value.copy(
                isListening = false,
                finalTranscript = result.transcript,
                normalizedRmsLevel = 0f,
                errorMessageVi =
                    if (result.transcript == null && !result.shouldFallbackToAudioCapture) {
                        "Chưa nghe rõ câu hỏi — thử nói lại nhé."
                    } else {
                        null
                    },
            )
        callback?.invoke(result)
    }
}
