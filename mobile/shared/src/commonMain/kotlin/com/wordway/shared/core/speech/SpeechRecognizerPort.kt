package com.wordway.shared.core.speech

import com.wordway.shared.core.LanguageCode

/**
 * Outcome of a single speech recognition capture turn (ADR-0010).
 */
sealed interface SpeechRecognitionResult {
    data class Transcript(
        val text: String,
    ) : SpeechRecognitionResult

    data object Cancelled : SpeechRecognitionResult

    data class Unavailable(
        val reason: String,
    ) : SpeechRecognitionResult

    data class Failed(
        val reason: String,
        val shouldFallbackToAudio: Boolean = true,
    ) : SpeechRecognitionResult
}

/**
 * Narrow OS / ONNX ASR port satisfied by Android `SpeechRecognizer`, iOS `SFSpeechRecognizer`,
 * and Spec B ONNX speech engines (ADR-0008, ADR-0010).
 */
interface SpeechRecognizerPort {
    fun isAvailable(language: LanguageCode): Boolean

    suspend fun listenOnce(
        languageTag: String,
        onPartial: (String) -> Unit = {},
        onRmsChanged: (Float) -> Unit = {},
    ): SpeechRecognitionResult

    fun stopListening()

    fun cancel()
}

object NoOpSpeechRecognizerPort : SpeechRecognizerPort {
    override fun isAvailable(language: LanguageCode): Boolean = false

    override suspend fun listenOnce(
        languageTag: String,
        onPartial: (String) -> Unit,
        onRmsChanged: (Float) -> Unit,
    ): SpeechRecognitionResult = SpeechRecognitionResult.Unavailable("Trình nhận dạng giọng nói chưa được cấu hình.")

    override fun stopListening() = Unit

    override fun cancel() = Unit
}
