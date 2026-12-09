package com.wordway.shared.core.speech

import com.wordway.shared.core.LanguageCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Platform-specific neural TTS runner backed by ONNX Runtime (Android & iOS).
 */
interface NeuralTtsRunner {
    suspend fun speak(
        pack: ResolvedSpeechPack,
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    )

    fun stop()

    fun evictSessions()
}

/**
 * Platform-specific neural ASR runner backed by ONNX Runtime (Android & iOS).
 */
interface NeuralAsrRunner {
    suspend fun listenOnce(
        pack: ResolvedSpeechPack,
        language: LanguageCode,
        languageTag: String,
        onPartial: (String) -> Unit = {},
        onRmsChanged: (Float) -> Unit = {},
    ): SpeechRecognitionResult

    fun stopListening()

    fun cancel()

    fun evictSessions()
}

/**
 * Shared KMP composite TTS adapter (ADR-0010, ADR-0013) combining:
 * 1. Installed ONNX pack routing via [OnnxSpeechPackRouter.resolveTtsPack].
 * 2. RAM-safe eviction & low-RAM mid-inference gating via [SpeechMemoryGate].
 * 3. Instant fallback to OS [fallbackPort] with explicit diagnostic telemetry (never silent swallow).
 */
class CompositeNeuralTextToSpeechPort(
    private val neuralRunner: NeuralTtsRunner,
    private val fallbackPort: TextToSpeechPort,
    private val directoryLookup: (packId: String) -> String?,
    private val speechMemoryGate: SpeechMemoryGate,
    private val preferredPackIdProvider: () -> String? = { null },
    private val onFallbackDiagnostic: ((String) -> Unit)? = null,
) : TextToSpeechPort {
    private val _lastOnnxTtsFallbackReason = MutableStateFlow<String?>(null)
    val lastOnnxTtsFallbackReason: StateFlow<String?> = _lastOnnxTtsFallbackReason.asStateFlow()

    private val _lastTtsEngineUsed = MutableStateFlow<String?>(null)
    val lastTtsEngineUsed: StateFlow<String?> = _lastTtsEngineUsed.asStateFlow()

    init {
        speechMemoryGate.registerEvictionListener {
            neuralRunner.evictSessions()
        }
    }

    override fun hasVoiceFor(language: LanguageCode): Boolean {
        val resolved = resolveIfAllowed(language)
        return resolved != null || fallbackPort.hasVoiceFor(language)
    }

    override suspend fun speak(
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        if (speechMemoryGate.tryAcquireSpeechExecution()) {
            var spokenByNeural = false
            var failureDiagnostic: String? = null
            try {
                val resolved =
                    OnnxSpeechPackRouter.resolveTtsPack(
                        language = language,
                        preferredPackId = preferredPackIdProvider(),
                        directoryLookup = directoryLookup,
                    )
                if (resolved != null) {
                    try {
                        neuralRunner.speak(
                            pack = resolved,
                            text = text,
                            language = language,
                            speechRate = speechRate,
                            voiceId = voiceId,
                        )
                        _lastOnnxTtsFallbackReason.value = null
                        _lastTtsEngineUsed.value = resolved.packId
                        spokenByNeural = true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        failureDiagnostic = formatThrowableDiagnostic(resolved.packId, error)
                        runCatching { neuralRunner.evictSessions() }
                    }
                }
            } finally {
                speechMemoryGate.releaseSpeechExecution()
            }
            if (spokenByNeural) return
            recordFallback(failureDiagnostic)
        } else {
            recordFallback(LOW_RAM_TTS_FALLBACK_REASON_VI)
        }
        _lastTtsEngineUsed.value = ENGINE_SYSTEM_TTS
        fallbackPort.speak(
            text = text,
            language = language,
            speechRate = speechRate,
            voiceId = voiceId,
        )
    }

    override fun stop() {
        runCatching { neuralRunner.stop() }
        runCatching { fallbackPort.stop() }
    }

    private fun recordFallback(reason: String?) {
        _lastOnnxTtsFallbackReason.value = reason
        if (reason != null) {
            runCatching { onFallbackDiagnostic?.invoke(reason) }
        }
    }

    private fun resolveIfAllowed(language: LanguageCode): ResolvedSpeechPack? {
        if (!speechMemoryGate.canLoadOnnxSpeech()) return null
        return OnnxSpeechPackRouter.resolveTtsPack(
            language = language,
            preferredPackId = preferredPackIdProvider(),
            directoryLookup = directoryLookup,
        )
    }

    companion object {
        const val ENGINE_SYSTEM_TTS = "system"
        const val LOW_RAM_TTS_FALLBACK_REASON_VI =
            "RAM đang ưu tiên AI trên máy — tạm dùng giọng hệ thống."
    }
}

/**
 * Shared KMP composite ASR adapter (ADR-0010, ADR-0013) combining:
 * 1. Installed ONNX pack routing via [OnnxSpeechPackRouter.resolveAsrPack].
 * 2. RAM-safe eviction & low-RAM mid-inference gating via [SpeechMemoryGate].
 * 3. Instant fallback to OS [fallbackPort] with explicit diagnostic telemetry (never silent swallow).
 */
class CompositeNeuralSpeechRecognizerPort(
    private val neuralRunner: NeuralAsrRunner,
    private val fallbackPort: SpeechRecognizerPort,
    private val directoryLookup: (packId: String) -> String?,
    private val speechMemoryGate: SpeechMemoryGate,
    private val onFallbackDiagnostic: ((String) -> Unit)? = null,
) : SpeechRecognizerPort {
    private val _lastOnnxAsrFallbackReason = MutableStateFlow<String?>(null)
    val lastOnnxAsrFallbackReason: StateFlow<String?> = _lastOnnxAsrFallbackReason.asStateFlow()

    private val _lastAsrEngineUsed = MutableStateFlow<String?>(null)
    val lastAsrEngineUsed: StateFlow<String?> = _lastAsrEngineUsed.asStateFlow()

    init {
        speechMemoryGate.registerEvictionListener {
            neuralRunner.evictSessions()
        }
    }

    override fun isAvailable(language: LanguageCode): Boolean {
        val resolved = resolveIfAllowed(language)
        return resolved != null || fallbackPort.isAvailable(language)
    }

    override suspend fun listenOnce(
        languageTag: String,
        onPartial: (String) -> Unit,
        onRmsChanged: (Float) -> Unit,
    ): SpeechRecognitionResult {
        val language = OnnxSpeechPackRouter.parseLanguageTag(languageTag)
        var fallbackDiagnostic: String? = null
        if (language != null) {
            if (speechMemoryGate.tryAcquireSpeechExecution()) {
                var resolvedPackId: String? = null
                val neuralOutcome =
                    try {
                        val resolved =
                            OnnxSpeechPackRouter.resolveAsrPack(
                                language = language,
                                directoryLookup = directoryLookup,
                            )
                        resolvedPackId = resolved?.packId
                        if (resolved == null) {
                            null
                        } else {
                            try {
                                neuralRunner.listenOnce(
                                    pack = resolved,
                                    language = language,
                                    languageTag = languageTag,
                                    onPartial = onPartial,
                                    onRmsChanged = onRmsChanged,
                                )
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Throwable) {
                                fallbackDiagnostic = formatThrowableDiagnostic(resolved.packId, error)
                                runCatching { neuralRunner.evictSessions() }
                                null
                            }
                        }
                    } finally {
                        speechMemoryGate.releaseSpeechExecution()
                    }
                when (neuralOutcome) {
                    is SpeechRecognitionResult.Transcript,
                    SpeechRecognitionResult.Cancelled,
                    is SpeechRecognitionResult.Failed,
                    -> {
                        _lastOnnxAsrFallbackReason.value = null
                        _lastAsrEngineUsed.value = resolvedPackId
                        return neuralOutcome
                    }

                    is SpeechRecognitionResult.Unavailable -> {
                        val packLabel = resolvedPackId ?: "onnx-asr"
                        fallbackDiagnostic = "$packLabel: Unavailable — ${neuralOutcome.reason}"
                    }

                    null -> Unit
                }
            } else {
                fallbackDiagnostic = LOW_RAM_ASR_FALLBACK_REASON_VI
            }
        }
        recordFallback(fallbackDiagnostic)
        _lastAsrEngineUsed.value = ENGINE_SYSTEM_ASR
        return fallbackPort.listenOnce(
            languageTag = languageTag,
            onPartial = onPartial,
            onRmsChanged = onRmsChanged,
        )
    }

    override fun stopListening() {
        runCatching { neuralRunner.stopListening() }
        runCatching { fallbackPort.stopListening() }
    }

    override fun cancel() {
        runCatching { neuralRunner.cancel() }
        runCatching { fallbackPort.cancel() }
    }

    private fun recordFallback(reason: String?) {
        _lastOnnxAsrFallbackReason.value = reason
        if (reason != null) {
            runCatching { onFallbackDiagnostic?.invoke(reason) }
        }
    }

    private fun resolveIfAllowed(language: LanguageCode): ResolvedSpeechPack? {
        if (!speechMemoryGate.canLoadOnnxSpeech()) return null
        return OnnxSpeechPackRouter.resolveAsrPack(
            language = language,
            directoryLookup = directoryLookup,
        )
    }

    companion object {
        const val ENGINE_SYSTEM_ASR = "system"
        const val LOW_RAM_ASR_FALLBACK_REASON_VI =
            "RAM đang ưu tiên AI trên máy — tạm dùng nhận dạng giọng nói hệ thống."
    }
}

private fun formatThrowableDiagnostic(
    packId: String,
    error: Throwable,
): String =
    buildString {
        append(packId)
        append(": ")
        append(error::class.simpleName ?: "Error")
        error.message?.trim()?.takeIf { it.isNotEmpty() }?.let { msg ->
            append(" — ")
            append(msg)
        }
    }
