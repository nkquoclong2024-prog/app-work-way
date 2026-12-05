package com.wordway.android.platform

import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import com.wordway.shared.core.engine.DemoOnDeviceInferencePort
import com.wordway.shared.core.engine.EngineAskEvent
import com.wordway.shared.core.engine.EngineFailure
import com.wordway.shared.core.engine.LiteRtBilingualPromptCodec
import com.wordway.shared.core.engine.OnDeviceInferenceInput
import com.wordway.shared.core.engine.OnDeviceInferencePort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import com.google.ai.edge.litertlm.Engine as LiteRtEngine

/**
 * Injectable native runtime seam wrapping Google AI Edge LiteRT-LM (`com.google.ai.edge.litertlm`)
 * so JVM unit tests can exercise full orchestration, cancellation, and error fallback without
 * loading Android `.so` JNI binaries.
 */
interface LiteRtRuntimeAdapter : AutoCloseable {
    suspend fun generate(
        modelFile: File,
        prompt: String,
        photoBytes: ByteArray?,
        askId: String,
    ): String

    fun cancel(askId: String)

    override fun close()
}

private data class CachedModelKey(
    val absolutePath: String,
    val lengthBytes: Long,
    val lastModifiedMs: Long,
)

/**
 * Real Google AI Edge LiteRT-LM 0.20.1 runtime adapter for Gemma 4 E2B multimodal inference.
 *
 * - Caches the initialized [LiteRtEngine] per on-disk model file signature to avoid reloading
 *   ~2.5 GB weights across consecutive Asks.
 * - Prefers [Backend.GPU] for text + vision acceleration and retries with [Backend.CPU] when
 *   GPU delegates are unavailable on mid-range SoCs or emulators.
 * - Supports cooperative cancellation via [Conversation.cancelProcess] and explicit [close]
 *   from `MainActivity.onDestroy()`.
 */
class GoogleAiEdgeLiteRtAdapter(
    private val cacheDirProvider: () -> String? = { null },
    private val samplerConfig: SamplerConfig =
        SamplerConfig(
            topK = DEFAULT_TOP_K,
            topP = DEFAULT_TOP_P,
            temperature = DEFAULT_TEMPERATURE,
        ),
    private val maxNumTokens: Int = DEFAULT_MAX_NUM_TOKENS,
    private val diagnosticLogger: (String, Throwable?) -> Unit = { message, err ->
        runCatching {
            if (err != null) {
                Log.w(TAG, message, err)
            } else {
                Log.i(TAG, message)
            }
        }
    },
) : LiteRtRuntimeAdapter {
    private val engineLock = Any()
    private var cachedKey: CachedModelKey? = null
    private var cachedEngine: LiteRtEngine? = null
    private val activeConversations = ConcurrentHashMap<String, Conversation>()
    private val cancelledAskIds = ConcurrentHashMap.newKeySet<String>()

    override suspend fun generate(
        modelFile: File,
        prompt: String,
        photoBytes: ByteArray?,
        askId: String,
    ): String {
        if (askId in cancelledAskIds) {
            cancelledAskIds.remove(askId)
            throw CancellationException("LiteRT Ask $askId cancelled before inference")
        }

        val engine = getOrInitializeEngine(modelFile)
        val conversation =
            engine.createConversation(
                ConversationConfig(
                    samplerConfig = samplerConfig,
                ),
            )

        activeConversations[askId] = conversation
        try {
            if (askId in cancelledAskIds) {
                runCatching { conversation.cancelProcess() }
                throw CancellationException("LiteRT Ask $askId cancelled")
            }

            val contents = buildContents(prompt = prompt, photoBytes = photoBytes)
            return collectConversationResponse(
                conversation = conversation,
                contents = contents,
                askId = askId,
            )
        } finally {
            activeConversations.remove(askId, conversation)
            cancelledAskIds.remove(askId)
            runCatching { conversation.close() }
        }
    }

    override fun cancel(askId: String) {
        cancelledAskIds.add(askId)
        activeConversations[askId]?.let { conversation ->
            runCatching { conversation.cancelProcess() }
        }
    }

    override fun close() {
        val conversations = activeConversations.values.toList()
        activeConversations.clear()
        conversations.forEach { conversation ->
            runCatching { conversation.cancelProcess() }
            runCatching { conversation.close() }
        }
        synchronized(engineLock) {
            val engine = cachedEngine
            cachedEngine = null
            cachedKey = null
            if (engine != null) {
                runCatching { engine.close() }
            }
        }
    }

    private fun getOrInitializeEngine(modelFile: File): LiteRtEngine {
        val key =
            CachedModelKey(
                absolutePath = modelFile.absolutePath,
                lengthBytes = modelFile.length(),
                lastModifiedMs = modelFile.lastModified(),
            )
        synchronized(engineLock) {
            val existing = cachedEngine
            if (existing != null && cachedKey == key && existing.isInitialized()) {
                return existing
            }
            if (existing != null) {
                cachedEngine = null
                cachedKey = null
                runCatching { existing.close() }
            }

            val cacheDir = runCatching { cacheDirProvider() }.getOrNull()?.takeIf { it.isNotBlank() }
            val initialized = initializeWithBackendFallback(modelPath = modelFile.absolutePath, cacheDir = cacheDir)
            cachedEngine = initialized
            cachedKey = key
            return initialized
        }
    }

    private fun initializeWithBackendFallback(
        modelPath: String,
        cacheDir: String?,
    ): LiteRtEngine {
        val gpuAttempt =
            runCatching {
                createAndInitializeEngine(
                    modelPath = modelPath,
                    backend = Backend.GPU(),
                    visionBackend = Backend.GPU(),
                    cacheDir = cacheDir,
                )
            }
        gpuAttempt.getOrNull()?.let { return it }

        val gpuError = gpuAttempt.exceptionOrNull()
        diagnosticLogger(
            "LiteRT GPU backend init unavailable (${gpuError?.javaClass?.simpleName}: ${gpuError?.message}); retrying CPU backend.",
            gpuError,
        )

        return createAndInitializeEngine(
            modelPath = modelPath,
            backend = Backend.CPU(),
            visionBackend = Backend.CPU(),
            cacheDir = cacheDir,
        )
    }

    private fun createAndInitializeEngine(
        modelPath: String,
        backend: Backend,
        visionBackend: Backend,
        cacheDir: String?,
    ): LiteRtEngine {
        val config =
            EngineConfig(
                modelPath = modelPath,
                backend = backend,
                visionBackend = visionBackend,
                maxNumTokens = maxNumTokens,
                cacheDir = cacheDir,
            )
        val engine = LiteRtEngine(config)
        try {
            engine.initialize()
            return engine
        } catch (err: Throwable) {
            runCatching { engine.close() }
            throw err
        }
    }

    private fun buildContents(
        prompt: String,
        photoBytes: ByteArray?,
    ): Contents =
        if (photoBytes != null && photoBytes.isNotEmpty()) {
            Contents.of(
                listOf(
                    Content.ImageBytes(photoBytes),
                    Content.Text(prompt),
                ),
            )
        } else {
            Contents.of(Content.Text(prompt))
        }

    private suspend fun collectConversationResponse(
        conversation: Conversation,
        contents: Contents,
        askId: String,
    ): String =
        suspendCancellableCoroutine { cont ->
            val buffer = StringBuilder()
            val finished = AtomicBoolean(false)

            cont.invokeOnCancellation {
                cancelledAskIds.add(askId)
                runCatching { conversation.cancelProcess() }
            }

            try {
                conversation.sendMessageAsync(
                    contents,
                    object : MessageCallback {
                        override fun onMessage(message: Message) {
                            val chunk =
                                message.contents.contents
                                    .filterIsInstance<Content.Text>()
                                    .joinToString(separator = "") { it.text }
                            if (chunk.isNotEmpty()) {
                                synchronized(buffer) {
                                    buffer.append(chunk)
                                }
                            }
                        }

                        override fun onDone() {
                            if (finished.compareAndSet(false, true) && cont.isActive) {
                                val text = synchronized(buffer) { buffer.toString() }
                                cont.resume(text)
                            }
                        }

                        override fun onError(throwable: Throwable) {
                            if (finished.compareAndSet(false, true) && cont.isActive) {
                                cont.resumeWithException(throwable)
                            }
                        }
                    },
                )
            } catch (err: Throwable) {
                if (finished.compareAndSet(false, true) && cont.isActive) {
                    cont.resumeWithException(err)
                }
            }
        }

    companion object {
        private const val TAG = "WordwayLiteRtAdapter"
        const val DEFAULT_TOP_K = 40
        const val DEFAULT_TOP_P = 0.95
        const val DEFAULT_TEMPERATURE = 0.3
        const val DEFAULT_MAX_NUM_TOKENS = 2048
    }
}

/**
 * Android on-device inference port backed by LiteRT-LM 0.20.1 (`gemma-4-E2B-it.litertlm`)
 * with smooth fallback to [DemoOnDeviceInferencePort] whenever the core pack is not installed
 * or the native runtime cannot initialize on low-RAM / emulator devices.
 */
class AndroidLiteRtInferencePort(
    private val modelFileProvider: () -> File?,
    private val runtimeAdapter: LiteRtRuntimeAdapter,
    private val fallbackPort: OnDeviceInferencePort = DemoOnDeviceInferencePort(),
    private val photoBytesLoader: (String) -> ByteArray? = AndroidHttpTransport::readLocalUriBytes,
    private val modelVersion: String = DEFAULT_MODEL_VERSION,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onRuntimeFallback: (Throwable) -> Unit = { err ->
        runCatching {
            Log.w(TAG, "LiteRT-LM inference fallback triggered: ${err.javaClass.simpleName}: ${err.message}", err)
        }
    },
) : OnDeviceInferencePort,
    AutoCloseable {
    private val cancelledAskIds = ConcurrentHashMap.newKeySet<String>()
    private val activeJobs = ConcurrentHashMap<String, Job>()

    override fun streamInference(input: OnDeviceInferenceInput): Flow<EngineAskEvent> =
        flow {
            val req = input.request
            try {
                if (req.askId in cancelledAskIds) {
                    emit(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                    return@flow
                }

                val modelFile =
                    runCatching { modelFileProvider() }
                        .getOrNull()
                        ?.takeIf { it.isFile && it.canRead() && it.length() > 0L }
                if (modelFile == null) {
                    emitAll(fallbackPort.streamInference(input))
                    return@flow
                }

                val prompt = LiteRtBilingualPromptCodec.buildAskPrompt(input)
                val photoBytes =
                    withContext(ioDispatcher) {
                        loadPhotoBytesIfApplicable(input)
                    }

                if (req.askId in cancelledAskIds) {
                    emit(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                    return@flow
                }

                val rawOutput =
                    try {
                        val childJob = SupervisorJob(currentCoroutineContext()[Job])
                        activeJobs[req.askId] = childJob
                        if (req.askId in cancelledAskIds) {
                            childJob.cancel()
                            emit(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                            return@flow
                        }
                        try {
                            withContext(ioDispatcher + childJob) {
                                runtimeAdapter.generate(
                                    modelFile = modelFile,
                                    prompt = prompt,
                                    photoBytes = photoBytes,
                                    askId = req.askId,
                                )
                            }
                        } finally {
                            activeJobs.remove(req.askId, childJob)
                            childJob.complete()
                        }
                    } catch (cancelled: CancellationException) {
                        if (req.askId in cancelledAskIds && currentCoroutineContext().isActive) {
                            emit(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                            return@flow
                        }
                        throw cancelled
                    } catch (err: Throwable) {
                        if (req.askId in cancelledAskIds && currentCoroutineContext().isActive) {
                            emit(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                            return@flow
                        }
                        runCatching { runtimeAdapter.close() }
                        onRuntimeFallback(err)
                        emitAll(fallbackPort.streamInference(input))
                        return@flow
                    }

                if (req.askId in cancelledAskIds) {
                    emit(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                    return@flow
                }

                val parsed =
                    LiteRtBilingualPromptCodec.parseAskOutput(
                        rawText = rawOutput,
                        request = req,
                        modelVersion = modelVersion,
                    )
                for (segment in parsed.response.segments) {
                    if (req.askId in cancelledAskIds) {
                        emit(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                        return@flow
                    }
                    emit(
                        EngineAskEvent.Segment(
                            askId = req.askId,
                            responseId = parsed.response.responseId,
                            segment = segment,
                        ),
                    )
                }
                emit(EngineAskEvent.ResponseCompleted(parsed.response))
                emit(
                    EngineAskEvent.CardCandidatesReady(
                        askId = req.askId,
                        responseId = parsed.response.responseId,
                        candidates = parsed.cardCandidates,
                    ),
                )
            } finally {
                cancelledAskIds.remove(req.askId)
            }
        }

    override suspend fun cancel(askId: String) {
        cancelledAskIds.add(askId)
        activeJobs[askId]?.cancel()
        runtimeAdapter.cancel(askId)
        fallbackPort.cancel(askId)
    }

    override fun close() {
        val jobs = activeJobs.values.toList()
        activeJobs.clear()
        jobs.forEach { it.cancel() }
        runCatching { runtimeAdapter.close() }
    }

    private fun loadPhotoBytesIfApplicable(input: OnDeviceInferenceInput): ByteArray? {
        if (!input.request.scenarioId.isNullOrBlank()) return null
        val uri = input.effectivePhotoUri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (uri.startsWith("demo://", ignoreCase = true)) return null
        return runCatching { photoBytesLoader(uri) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    companion object {
        private const val TAG = "WordwayLiteRtPort"
        const val DEFAULT_MODEL_VERSION = "gemma-4-e2b-litert-lm"
    }
}
