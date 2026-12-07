package com.wordway.shared.core.engine

/**
 * Raw timing & memory sample returned by a platform native LiteRT-LM runtime for a single
 * benchmark prompt; KMP [LiteRtOnDeviceInferencePort] owns canonical prompt text and TPS scoring.
 */
data class NativeBenchmarkSample(
    val outputText: String,
    val wallElapsedMs: Long,
    val ramUsedMb: Int,
    val initTimeMs: Long? = null,
    val ttftMs: Long? = null,
    val prefillTokensPerSec: Double? = null,
    val decodeTokensPerSec: Double? = null,
)

/**
 * Narrow 5-method platform seam wrapping Google AI Edge LiteRT-LM (Android) or Swift LiteRT-LM (iOS).
 *
 * Implementations own native engine-handle caching, GPU->CPU backend fallback, in-flight lease
 * counting, error cache eviction, and deferred non-blocking close; KMP [LiteRtOnDeviceInferencePort]
 * owns all 8 multimodal orchestration steps above this boundary.
 */
interface NativeLiteRtRuntimePort : AutoCloseable {
    suspend fun prewarm(modelPath: String)

    suspend fun generateStreaming(
        modelPath: String,
        prompt: String,
        photoBytes: ByteArray?,
        audioBytes: ByteArray?,
        askId: String,
        onChunk: (String) -> Unit,
    ): String

    suspend fun runBenchmark(
        modelPath: String,
        prompt: String,
        askId: String,
    ): NativeBenchmarkSample?

    fun cancel(askId: String)

    override fun close()
}

/**
 * Narrow OS image downscaling & transcoding seam (`BitmapFactory` on Android, `UIImage` on iOS).
 * KMP [LiteRtOnDeviceInferencePort] owns `BatterySaver` 384/448 px sizing policy and magic-byte
 * validation (`JPEG`/`PNG`/`BMP`).
 */
fun interface ImageResizerPort {
    fun resizeToJpeg(
        rawBytes: ByteArray,
        maxLongEdgePx: Int,
        jpegQuality: Int,
    ): ByteArray?
}

object PassthroughImageResizerPort : ImageResizerPort {
    override fun resizeToJpeg(
        rawBytes: ByteArray,
        maxLongEdgePx: Int,
        jpegQuality: Int,
    ): ByteArray? = rawBytes
}
