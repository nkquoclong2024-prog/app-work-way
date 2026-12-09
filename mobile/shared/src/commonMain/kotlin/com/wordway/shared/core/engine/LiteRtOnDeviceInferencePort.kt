package com.wordway.shared.core.engine

import com.wordway.shared.core.Clock
import com.wordway.shared.core.ask.SessionLock
import com.wordway.shared.core.ask.ThinkingStage
import com.wordway.shared.core.packs.OfflineBenchmarkMetrics
import com.wordway.shared.core.systemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

/**
 * Deep KMP on-device inference orchestrator implementing all 8 multimodal LiteRT-LM steps once
 * across Android and iOS above [NativeLiteRtRuntimePort] and [ImageResizerPort]:
 *
 * 1. Pre-cancel & closed lifecycle gating.
 * 2. Installed model path resolution and demo-fallback vs `ModelUnavailable` gating.
 * 3. Streaming bilingual prompt construction via [LiteRtBilingualPromptCodec].
 * 4. Unified `BatterySaver` vision downscaling (`384 px` vs `448 px`, JPEG 80) + `JPEG`/`PNG`/`BMP`
 *    magic-byte validation (`stb_image_preprocessor` guard).
 * 5. ADR-0007 multimodal audio fallback loading (only when `questionText` is blank and non-`demo://`).
 * 6. Streaming token emission via [LiteRtIncrementalStreamParser] + trailing flush.
 * 7. OOM / runtime-unavailable classification emitting [EngineAskEvent.RuntimeFallback].
 * 8. Background prewarm and canonical benchmark prompt + TPS scoring.
 */
class LiteRtOnDeviceInferencePort(
    private val modelPathProvider: () -> String?,
    private val nativeRuntime: NativeLiteRtRuntimePort,
    private val imageResizer: ImageResizerPort = PassthroughImageResizerPort,
    private val localMediaLoader: (uri: String) -> ByteArray? = { null },
    private val fallbackPort: OnDeviceInferencePort = DemoOnDeviceInferencePort(),
    private val allowDemoFallback: Boolean = false,
    private val modelVersion: String = DEFAULT_MODEL_VERSION,
    private val clock: Clock = systemClock(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onRuntimeFallback: (Throwable) -> Unit = {},
    private val onBeforeNativeInference: () -> Unit = {},
    private val onAfterNativeInference: () -> Unit = {},
) : OnDeviceInferencePort,
    AutoCloseable {
    private val stateLock = SessionLock()
    private val cancelledAskIds = LinkedHashSet<String>()
    private val activeJobs = mutableMapOf<String, Job>()

    @Volatile
    private var closed: Boolean = false

    override fun streamInference(input: OnDeviceInferenceInput): Flow<EngineAskEvent> =
        channelFlow {
            val req = input.request
            try {
                if (isAskStopped(req.askId)) {
                    send(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                    return@channelFlow
                }

                val modelPath =
                    runCatching { modelPathProvider() }
                        .getOrNull()
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                if (modelPath == null) {
                    if (allowDemoFallback) {
                        fallbackPort.streamInference(input).collect { send(it) }
                    } else {
                        send(
                            EngineAskEvent.Failed(
                                askId = req.askId,
                                idempotencyKey = req.idempotencyKey,
                                failure =
                                    EngineFailure.ModelUnavailable(
                                        "Chưa tải mô hình ngoại tuyến Gemma 4. Hãy tải gói mô hình để hỏi ngoại tuyến.",
                                    ),
                            ),
                        )
                    }
                    return@channelFlow
                }

                send(EngineAskEvent.StageChanged(ThinkingStage.PREPARING_MEDIA))
                val prompt = LiteRtBilingualPromptCodec.buildStreamingAskPrompt(input)
                val photoBytes =
                    withContext(ioDispatcher) {
                        loadAndNormalizePhotoBytes(input)
                    }
                val audioBytes =
                    withContext(ioDispatcher) {
                        loadAudioBytesFallback(input)
                    }

                if (isAskStopped(req.askId)) {
                    send(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                    return@channelFlow
                }

                val parser =
                    LiteRtBilingualPromptCodec.createStreamParser(
                        request = req,
                        modelVersion = modelVersion,
                    )
                val parserLock = SessionLock()
                var streamedAnyChunk = false

                val rawOutput =
                    try {
                        val childJob = SupervisorJob(currentCoroutineContext()[Job])
                        val registered =
                            stateLock.withLock {
                                if (req.askId in cancelledAskIds || closed) {
                                    false
                                } else {
                                    activeJobs[req.askId] = childJob
                                    true
                                }
                            }
                        if (!registered) {
                            childJob.cancel()
                            send(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                            return@channelFlow
                        }
                        send(EngineAskEvent.StageChanged(ThinkingStage.RUNNING_ON_DEVICE))
                        runCatching { onBeforeNativeInference() }
                        try {
                            withContext(ioDispatcher + childJob) {
                                nativeRuntime.generateStreaming(
                                    modelPath = modelPath,
                                    prompt = prompt,
                                    photoBytes = photoBytes,
                                    audioBytes = audioBytes,
                                    askId = req.askId,
                                    onChunk = { chunk ->
                                        if (chunk.isEmpty() || isAskStopped(req.askId)) {
                                            return@generateStreaming
                                        }
                                        val liveEvents =
                                            parserLock.withLock {
                                                streamedAnyChunk = true
                                                parser.pushChunk(chunk)
                                            }
                                        liveEvents.forEach { ev -> trySend(ev) }
                                    },
                                )
                            }
                        } finally {
                            runCatching { onAfterNativeInference() }
                            stateLock.withLock {
                                if (activeJobs[req.askId] === childJob) {
                                    activeJobs.remove(req.askId)
                                }
                            }
                            childJob.complete()
                        }
                    } catch (cancelled: CancellationException) {
                        if (isAskStopped(req.askId) && currentCoroutineContext().isActive) {
                            send(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                            return@channelFlow
                        }
                        throw cancelled
                    } catch (err: Throwable) {
                        if (isAskStopped(req.askId) && currentCoroutineContext().isActive) {
                            send(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                            return@channelFlow
                        }
                        val noticeVi = describeRuntimeFallbackNoticeVi(err)
                        runCatching { onRuntimeFallback(err) }
                        if (allowDemoFallback) {
                            send(
                                EngineAskEvent.RuntimeFallback(
                                    askId = req.askId,
                                    reason = err::class.simpleName ?: "RuntimeError",
                                    noticeVi = noticeVi,
                                ),
                            )
                            fallbackPort.streamInference(input).collect { send(it) }
                        } else {
                            send(
                                EngineAskEvent.Failed(
                                    askId = req.askId,
                                    idempotencyKey = req.idempotencyKey,
                                    failure = EngineFailure.InvalidRequest(noticeVi),
                                ),
                            )
                        }
                        return@channelFlow
                    }

                if (isAskStopped(req.askId)) {
                    send(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                    return@channelFlow
                }

                val finalEvents =
                    parserLock.withLock {
                        val trailing = mutableListOf<EngineAskEvent>()
                        if (!streamedAnyChunk && rawOutput.isNotEmpty()) {
                            trailing.addAll(parser.pushChunk(rawOutput))
                        }
                        trailing.addAll(parser.finish())
                        trailing
                    }
                for (event in finalEvents) {
                    if (isAskStopped(req.askId)) {
                        send(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                        return@channelFlow
                    }
                    send(event)
                }
            } finally {
                stateLock.withLock {
                    cancelledAskIds.remove(req.askId)
                }
            }
        }

    suspend fun prewarmIfReady() {
        if (closed) return
        val modelPath =
            runCatching { modelPathProvider() }
                .getOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return
        prewarm(modelPath)
    }

    suspend fun prewarm(modelPath: String) {
        if (closed) return
        val normalized = modelPath.trim()
        if (normalized.isEmpty()) return
        withContext(ioDispatcher) {
            if (!closed) {
                runCatching { onBeforeNativeInference() }
                try {
                    nativeRuntime.prewarm(normalized)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Prewarm is best-effort.
                } finally {
                    runCatching { onAfterNativeInference() }
                }
            }
        }
    }

    suspend fun runBenchmark(
        modelPath: String,
        packId: String,
    ): OfflineBenchmarkMetrics? {
        if (closed) return null
        val normalizedPath = modelPath.trim()
        if (normalizedPath.isEmpty()) return null
        val askId = "benchmark-$packId-${clock.utcMs}"
        val sample =
            withContext(ioDispatcher) {
                runCatching { onBeforeNativeInference() }
                try {
                    nativeRuntime.runBenchmark(
                        modelPath = normalizedPath,
                        prompt = CANONICAL_BENCHMARK_PROMPT,
                        askId = askId,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } finally {
                    runCatching { onAfterNativeInference() }
                }
            } ?: return null

        val wallMs = sample.wallElapsedMs.coerceAtLeast(1L)
        val initMs =
            sample.initTimeMs?.takeIf { it > 0L }
                ?: (wallMs / 3L).coerceAtLeast(1L)
        val ttftMs =
            sample.ttftMs?.takeIf { it > 0L }
                ?: wallMs
        val elapsedSec = (wallMs / 1000.0).coerceAtLeast(0.05)
        val estimatedTokens = (sample.outputText.trim().length / 4.0).coerceAtLeast(4.0)
        val prefillTps =
            sample.prefillTokensPerSec?.takeIf { it.isFinite() && it > 0.0 }
                ?: (BENCHMARK_ESTIMATED_PROMPT_TOKENS / elapsedSec)
        val decodeTps =
            sample.decodeTokensPerSec?.takeIf { it.isFinite() && it > 0.0 }
                ?: (estimatedTokens / elapsedSec)

        return OfflineBenchmarkMetrics(
            packId = packId,
            initTimeMs = initMs,
            ttftMs = ttftMs,
            prefillTokensPerSec = prefillTps,
            decodeTokensPerSec = decodeTps,
            ramUsedMb = sample.ramUsedMb.coerceAtLeast(1),
            recordedAtUtcMs = clock.utcMs,
        )
    }

    override suspend fun cancel(askId: String) {
        val activeJob =
            stateLock.withLock {
                cancelledAskIds.remove(askId)
                cancelledAskIds.add(askId)
                while (cancelledAskIds.size > MAX_CANCELLED_ASK_IDS) {
                    val oldest = cancelledAskIds.firstOrNull() ?: break
                    cancelledAskIds.remove(oldest)
                }
                activeJobs[askId]
            }
        activeJob?.cancel()
        try {
            nativeRuntime.cancel(askId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Native runtime cancel is best-effort.
        }
        fallbackPort.cancel(askId)
    }

    override fun close() {
        closed = true
        val jobs =
            stateLock.withLock {
                val copy = activeJobs.values.toList()
                activeJobs.clear()
                copy
            }
        jobs.forEach { it.cancel() }
        runCatching { nativeRuntime.close() }
    }

    private fun isAskStopped(askId: String): Boolean = closed || stateLock.withLock { askId in cancelledAskIds }

    private fun loadAndNormalizePhotoBytes(input: OnDeviceInferenceInput): ByteArray? {
        if (!input.request.scenarioId.isNullOrBlank()) return null
        val uri = input.effectivePhotoUri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (uri.startsWith("demo://", ignoreCase = true)) return null
        val raw =
            runCatching { localMediaLoader(uri) }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
        val maxLongEdgePx =
            if (input.request.batterySaver) {
                BATTERY_SAVER_VISION_MAX_LONG_EDGE_PX
            } else {
                STANDARD_VISION_MAX_LONG_EDGE_PX
            }
        val normalized =
            runCatching {
                imageResizer.resizeToJpeg(
                    rawBytes = raw,
                    maxLongEdgePx = maxLongEdgePx,
                    jpegQuality = LITERT_VISION_JPEG_QUALITY,
                )
            }.getOrNull()
                ?.takeIf { it.isNotEmpty() && isSupportedLiteRtImageBytes(it) }
        if (normalized != null) {
            return normalized
        }
        return raw.takeIf { isSupportedLiteRtImageBytes(it) }
    }

    /**
     * ADR-0007 multimodal fallback: forwards recorded WAV audio bytes directly to Gemma 4 only
     * when OS on-device ASR did not produce a non-blank text transcript.
     */
    private fun loadAudioBytesFallback(input: OnDeviceInferenceInput): ByteArray? {
        if (!input.request.questionText.isNullOrBlank()) return null
        val audioUri =
            input.request.audioUri
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
        if (audioUri.startsWith("demo://", ignoreCase = true)) return null
        return runCatching { localMediaLoader(audioUri) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    companion object {
        const val DEFAULT_MODEL_VERSION = LiteRtBilingualPromptCodec.DEFAULT_MODEL_VERSION
        const val STANDARD_VISION_MAX_LONG_EDGE_PX = 448
        const val BATTERY_SAVER_VISION_MAX_LONG_EDGE_PX = 384
        const val LITERT_VISION_JPEG_QUALITY = 80
        const val CANONICAL_BENCHMARK_PROMPT =
            "Translate 'cốc cà phê' into English in one short sentence."
        private const val BENCHMARK_ESTIMATED_PROMPT_TOKENS = 16.0
        private const val MAX_CANCELLED_ASK_IDS = 256

        const val OOM_FALLBACK_NOTICE_VI =
            "RAM thiết bị chưa đủ cho Gemma 4 — đang dùng bản mẫu ngoại tuyến"
        const val RUNTIME_UNAVAILABLE_FALLBACK_NOTICE_VI =
            "Không thể khởi chạy Gemma 4 trên máy — đang dùng bản mẫu ngoại tuyến"

        fun describeRuntimeFallbackNoticeVi(err: Throwable): String {
            val simpleName = err::class.simpleName.orEmpty()
            val message = err.message.orEmpty()
            val isOom =
                simpleName.contains("OutOfMemory", ignoreCase = true) ||
                    message.contains("OutOfMemory", ignoreCase = true) ||
                    message.contains("jetsam", ignoreCase = true) ||
                    message.contains("cannot allocate memory", ignoreCase = true)
            return if (isOom) {
                OOM_FALLBACK_NOTICE_VI
            } else {
                RUNTIME_UNAVAILABLE_FALLBACK_NOTICE_VI
            }
        }

        /**
         * LiteRT-LM's native `stb_image_preprocessor` decodes JPEG, PNG, and BMP only (NOT WebP/HEIF).
         */
        fun isSupportedLiteRtImageBytes(bytes: ByteArray): Boolean {
            if (bytes.size >= 3 &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xD8.toByte() &&
                bytes[2] == 0xFF.toByte()
            ) {
                return true
            }
            if (bytes.size >= 8 &&
                bytes[0] == 0x89.toByte() &&
                bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() &&
                bytes[3] == 0x47.toByte() &&
                bytes[4] == 0x0D.toByte() &&
                bytes[5] == 0x0A.toByte() &&
                bytes[6] == 0x1A.toByte() &&
                bytes[7] == 0x0A.toByte()
            ) {
                return true
            }
            if (bytes.size >= 2 &&
                bytes[0] == 0x42.toByte() &&
                bytes[1] == 0x4D.toByte()
            ) {
                return true
            }
            return false
        }
    }
}
