package com.wordway.shared.core.speech

import com.wordway.shared.core.LanguageCode
import kotlinx.coroutines.CancellationException

/**
 * Platform-specific neural TTS runner backed by ONNX Runtime / sherpa-onnx (Android & iOS).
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
 * Platform-specific neural ASR runner backed by ONNX Runtime / sherpa-onnx (Android & iOS).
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
 * Shared KMP composite TTS adapter (ADR-0010) combining:
 * 1. Installed ONNX pack routing via [OnnxSpeechPackRouter.resolveTtsPack].
 * 2. RAM-safe eviction & low-RAM mid-inference gating via [SpeechMemoryGate].
 * 3. Instant fallback to OS [fallbackPort] when packs are absent, RAM-gated, or runtime fails.
 */
class CompositeNeuralTextToSpeechPort(
    private val neuralRunner: NeuralTtsRunner,
    private val fallbackPort: TextToSpeechPort,
    private val directoryLookup: (packId: String) -> String?,
    private val speechMemoryGate: SpeechMemoryGate,
    private val preferredPackIdProvider: () -> String? = { null },
) : TextToSpeechPort {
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
                        spokenByNeural = true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        runCatching { neuralRunner.evictSessions() }
                    }
                }
            } finally {
                speechMemoryGate.releaseSpeechExecution()
            }
            if (spokenByNeural) return
        }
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

    private fun resolveIfAllowed(language: LanguageCode): ResolvedSpeechPack? {
        if (!speechMemoryGate.canLoadOnnxSpeech()) return null
        return OnnxSpeechPackRouter.resolveTtsPack(
            language = language,
            preferredPackId = preferredPackIdProvider(),
            directoryLookup = directoryLookup,
        )
    }
}

/**
 * Shared KMP composite ASR adapter (ADR-0010) combining:
 * 1. Installed ONNX pack routing via [OnnxSpeechPackRouter.resolveAsrPack].
 * 2. RAM-safe eviction & low-RAM mid-inference gating via [SpeechMemoryGate].
 * 3. Instant fallback to OS [fallbackPort] when packs are absent, RAM-gated, unavailable, or throwing.
 */
class CompositeNeuralSpeechRecognizerPort(
    private val neuralRunner: NeuralAsrRunner,
    private val fallbackPort: SpeechRecognizerPort,
    private val directoryLookup: (packId: String) -> String?,
    private val speechMemoryGate: SpeechMemoryGate,
) : SpeechRecognizerPort {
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
        if (language != null && speechMemoryGate.tryAcquireSpeechExecution()) {
            val neuralOutcome =
                try {
                    val resolved =
                        OnnxSpeechPackRouter.resolveAsrPack(
                            language = language,
                            directoryLookup = directoryLookup,
                        )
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
                        } catch (_: Throwable) {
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
                -> return neuralOutcome

                is SpeechRecognitionResult.Unavailable,
                null,
                -> Unit
            }
        }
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

    private fun resolveIfAllowed(language: LanguageCode): ResolvedSpeechPack? {
        if (!speechMemoryGate.canLoadOnnxSpeech()) return null
        return OnnxSpeechPackRouter.resolveAsrPack(
            language = language,
            directoryLookup = directoryLookup,
        )
    }
}
