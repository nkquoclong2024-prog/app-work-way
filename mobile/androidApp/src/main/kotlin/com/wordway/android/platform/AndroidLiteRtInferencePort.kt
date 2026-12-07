package com.wordway.android.platform

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.wordway.shared.core.engine.DemoOnDeviceInferencePort
import com.wordway.shared.core.engine.EngineAskEvent
import com.wordway.shared.core.engine.EngineFailure
import com.wordway.shared.core.engine.LiteRtBilingualPromptCodec
import com.wordway.shared.core.engine.OnDeviceInferenceInput
import com.wordway.shared.core.engine.OnDeviceInferencePort
import com.wordway.shared.core.packs.OfflineBenchmarkMetrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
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
        audioBytes: ByteArray? = null,
    ): String

    suspend fun generateStreaming(
        modelFile: File,
        prompt: String,
        photoBytes: ByteArray?,
        askId: String,
        audioBytes: ByteArray? = null,
        onChunk: (String) -> Unit,
    ): String =
        generate(
            modelFile = modelFile,
            prompt = prompt,
            photoBytes = photoBytes,
            askId = askId,
            audioBytes = audioBytes,
        ).also { fullOutput ->
            if (fullOutput.isNotEmpty()) {
                onChunk(fullOutput)
            }
        }

    suspend fun prewarm(modelFile: File) = Unit

    suspend fun runBenchmark(
        modelFile: File,
        packId: String,
    ): OfflineBenchmarkMetrics =
        throw UnsupportedOperationException("Benchmark not supported by ${this::class.simpleName}")

    fun cancel(askId: String)

    /**
     * Evicts any cached native engine state after a runtime failure while keeping the adapter
     * open for subsequent Asks. Defaults to [close] for simple test doubles.
     */
    fun reset() = close()

    override fun close()
}

internal data class LiteRtNativeBenchmarkSnapshot(
    val initTimeSec: Double,
    val ttftSec: Double,
    val prefillTokensPerSec: Double,
    val decodeTokensPerSec: Double,
)

internal interface LiteRtNativeConversation {
    fun sendMessageAsync(
        prompt: String,
        photoBytes: ByteArray?,
        audioBytes: ByteArray? = null,
        onChunk: (String) -> Unit,
        onDone: () -> Unit,
        onError: (Throwable) -> Unit,
    )

    fun benchmarkSnapshot(): LiteRtNativeBenchmarkSnapshot? = null

    fun cancelProcess()

    fun close()
}

internal interface LiteRtNativeEngine {
    fun isInitialized(): Boolean

    fun createConversation(): LiteRtNativeConversation

    fun close()
}

private class RealLiteRtNativeConversation(
    private val delegate: Conversation,
) : LiteRtNativeConversation {
    override fun sendMessageAsync(
        prompt: String,
        photoBytes: ByteArray?,
        audioBytes: ByteArray?,
        onChunk: (String) -> Unit,
        onDone: () -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        val parts = mutableListOf<Content>()
        if (photoBytes != null && photoBytes.isNotEmpty()) {
            parts.add(Content.ImageBytes(photoBytes))
        }
        if (audioBytes != null && audioBytes.isNotEmpty()) {
            parts.add(Content.AudioBytes(audioBytes))
        }
        parts.add(Content.Text(prompt))
        val contents = Contents.of(parts)
        delegate.sendMessageAsync(
            contents = contents,
            callback =
                object : MessageCallback {
                    override fun onMessage(message: Message) {
                        val chunk =
                            message.contents.contents
                                .filterIsInstance<Content.Text>()
                                .joinToString(separator = "") { it.text }
                        if (chunk.isNotEmpty()) {
                            onChunk(chunk)
                        }
                    }

                    override fun onDone() = onDone()

                    override fun onError(throwable: Throwable) = onError(throwable)
                },
            thinkingConfig = ThinkingConfig(enableThinking = false),
        )
    }

    @OptIn(ExperimentalApi::class)
    override fun benchmarkSnapshot(): LiteRtNativeBenchmarkSnapshot? =
        runCatching {
            val info = delegate.getBenchmarkInfo()
            LiteRtNativeBenchmarkSnapshot(
                initTimeSec = info.initTimeInSecond,
                ttftSec = info.timeToFirstTokenInSecond,
                prefillTokensPerSec = info.lastPrefillTokensPerSecond,
                decodeTokensPerSec = info.lastDecodeTokensPerSecond,
            )
        }.getOrNull()

    override fun cancelProcess() = delegate.cancelProcess()

    override fun close() = delegate.close()
}

private class RealLiteRtNativeEngine(
    private val delegate: LiteRtEngine,
    private val topK: Int,
    private val topP: Double,
    private val temperature: Double,
) : LiteRtNativeEngine {
    override fun isInitialized(): Boolean = delegate.isInitialized()

    override fun createConversation(): LiteRtNativeConversation =
        RealLiteRtNativeConversation(
            delegate.createConversation(
                ConversationConfig(
                    samplerConfig =
                        SamplerConfig(
                            topK = topK,
                            topP = topP,
                            temperature = temperature,
                        ),
                ),
            ),
        )

    override fun close() = delegate.close()
}

private data class CachedModelKey(
    val absolutePath: String,
    val lengthBytes: Long,
    val lastModifiedMs: Long,
)

private class EngineSlot(
    val key: CachedModelKey,
    val engine: LiteRtNativeEngine,
    var inFlightCount: Int = 0,
    var pendingClose: Boolean = false,
)

/**
 * Real Google AI Edge LiteRT-LM 0.20.1 runtime adapter for Gemma 4 E2B multimodal inference.
 *
 * - Caches the initialized [LiteRtEngine] per on-disk model file signature to avoid reloading
 *   ~2.5 GB weights across consecutive Asks.
 * - Prefers [Backend.GPU] for text + vision acceleration and retries with [Backend.CPU] when
 *   GPU delegates are unavailable on mid-range SoCs or emulators.
 * - Non-blocking [close] safe for `MainActivity.onDestroy()`: marks `closed = true`, dispatches
 *   `cancelProcess()` onto [closeDispatcher], and defers native `engine.close()` until all
 *   in-flight `createConversation()` / `sendMessageAsync()` leases drain to zero (preventing
 *   both UI-thread ANR during slow `engine.initialize()` and native use-after-free crashes).
 */
class GoogleAiEdgeLiteRtAdapter internal constructor(
    private val cacheDirProvider: () -> String? = { null },
    private val topK: Int = DEFAULT_TOP_K,
    private val topP: Double = DEFAULT_TOP_P,
    private val temperature: Double = DEFAULT_TEMPERATURE,
    private val maxNumTokens: Int = DEFAULT_MAX_NUM_TOKENS,
    private val closeDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val diagnosticLogger: (String, Throwable?) -> Unit = DEFAULT_DIAGNOSTIC_LOGGER,
    private val engineInitializer: ((modelPath: String, cacheDir: String?) -> LiteRtNativeEngine)? = null,
) : LiteRtRuntimeAdapter {
    constructor(
        cacheDirProvider: () -> String? = { null },
        topK: Int = DEFAULT_TOP_K,
        topP: Double = DEFAULT_TOP_P,
        temperature: Double = DEFAULT_TEMPERATURE,
        maxNumTokens: Int = DEFAULT_MAX_NUM_TOKENS,
        diagnosticLogger: (String, Throwable?) -> Unit = DEFAULT_DIAGNOSTIC_LOGGER,
    ) : this(
        cacheDirProvider = cacheDirProvider,
        topK = topK,
        topP = topP,
        temperature = temperature,
        maxNumTokens = maxNumTokens,
        closeDispatcher = Dispatchers.IO,
        diagnosticLogger = diagnosticLogger,
        engineInitializer = null,
    )

    // Fast leaf lock guarding lifecycle state ONLY — never held across engine.initialize(),
    // createConversation(), sendMessageAsync(), conversation.close(), or engine.close().
    private val stateLock = Any()
    private var closed: Boolean = false
    private var pendingClose: Boolean = false
    private var initializing: Boolean = false
    private var initWaiter: CompletableDeferred<Unit>? = null
    private var currentSlot: EngineSlot? = null
    private val activeConversations = mutableMapOf<String, LiteRtNativeConversation>()
    private val cancelledAskIds = ConcurrentHashMap.newKeySet<String>()
    private val closeScope = CoroutineScope(SupervisorJob() + closeDispatcher)

    @Volatile
    private var preferredBackend: BackendStrategy? = null

    private enum class BackendStrategy {
        GPU,
        CPU_WITH_AUDIO,
        CPU_VISION_ONLY,
    }

    override suspend fun generate(
        modelFile: File,
        prompt: String,
        photoBytes: ByteArray?,
        askId: String,
        audioBytes: ByteArray?,
    ): String =
        generateStreaming(
            modelFile = modelFile,
            prompt = prompt,
            photoBytes = photoBytes,
            askId = askId,
            audioBytes = audioBytes,
            onChunk = {},
        )

    override suspend fun generateStreaming(
        modelFile: File,
        prompt: String,
        photoBytes: ByteArray?,
        askId: String,
        audioBytes: ByteArray?,
        onChunk: (String) -> Unit,
    ): String {
        if (askId in cancelledAskIds) {
            cancelledAskIds.remove(askId)
            throw CancellationException("LiteRT Ask $askId cancelled before inference")
        }

        val slot = acquireEngineLease(modelFile = modelFile, askId = askId)
        var conversation: LiteRtNativeConversation? = null
        try {
            if (askId in cancelledAskIds) {
                throw CancellationException("LiteRT Ask $askId cancelled before conversation")
            }

            conversation = slot.engine.createConversation()

            val abortReason =
                synchronized(stateLock) {
                    when {
                        askId in cancelledAskIds -> AbortReason.CANCELLED
                        closed || slot.pendingClose -> AbortReason.CLOSED
                        else -> {
                            activeConversations[askId] = conversation
                            AbortReason.NONE
                        }
                    }
                }
            when (abortReason) {
                AbortReason.CANCELLED -> {
                    runCatching { conversation.cancelProcess() }
                    throw CancellationException("LiteRT Ask $askId cancelled")
                }
                AbortReason.CLOSED -> {
                    runCatching { conversation.cancelProcess() }
                    throw IllegalStateException("LiteRT adapter is closed")
                }
                AbortReason.NONE -> Unit
            }

            return collectConversationResponse(
                conversation = conversation,
                prompt = prompt,
                photoBytes = photoBytes,
                audioBytes = audioBytes,
                askId = askId,
                onChunk = onChunk,
            )
        } finally {
            if (conversation != null) {
                synchronized(stateLock) {
                    if (activeConversations[askId] === conversation) {
                        activeConversations.remove(askId)
                    }
                }
                runCatching { conversation.close() }
            }
            cancelledAskIds.remove(askId)
            releaseEngineLease(slot)
        }
    }

    override suspend fun prewarm(modelFile: File) {
        val prewarmId = "prewarm-${System.currentTimeMillis()}"
        runCatching {
            val slot = acquireEngineLease(modelFile = modelFile, askId = prewarmId)
            releaseEngineLease(slot)
        }
    }

    override suspend fun runBenchmark(
        modelFile: File,
        packId: String,
    ): OfflineBenchmarkMetrics {
        val askId = "benchmark-$packId-${System.currentTimeMillis()}"
        val startWallMs = System.currentTimeMillis()
        val slot = acquireEngineLease(modelFile = modelFile, askId = askId)
        val afterInitMs = System.currentTimeMillis()
        var conversation: LiteRtNativeConversation? = null
        try {
            conversation = slot.engine.createConversation()
            val promptStartMs = System.currentTimeMillis()
            val output =
                collectConversationResponse(
                    conversation = conversation,
                    prompt = "Translate 'cốc cà phê' into English in one short sentence.",
                    photoBytes = null,
                    audioBytes = null,
                    askId = askId,
                )
            val promptEndMs = System.currentTimeMillis()
            val snap = conversation.benchmarkSnapshot()
            val initMs =
                snap?.initTimeSec?.takeIf { it.isFinite() && it > 0.0 }?.let { (it * 1000.0).toLong() }
                    ?: (afterInitMs - startWallMs).coerceAtLeast(1L)
            val ttftMs =
                snap?.ttftSec?.takeIf { it.isFinite() && it > 0.0 }?.let { (it * 1000.0).toLong() }
                    ?: (promptEndMs - promptStartMs).coerceAtLeast(1L)
            val elapsedSec = ((promptEndMs - promptStartMs).coerceAtLeast(1L)) / 1000.0
            val estimatedTokens = (output.trim().length / 4.0).coerceAtLeast(4.0)
            val prefillTps =
                snap?.prefillTokensPerSec?.takeIf { it.isFinite() && it > 0.0 }
                    ?: (16.0 / elapsedSec)
            val decodeTps =
                snap?.decodeTokensPerSec?.takeIf { it.isFinite() && it > 0.0 }
                    ?: (estimatedTokens / elapsedSec)
            val usedRamMb = readProcessRssMb()
            return OfflineBenchmarkMetrics(
                packId = packId,
                initTimeMs = initMs,
                ttftMs = ttftMs,
                prefillTokensPerSec = prefillTps,
                decodeTokensPerSec = decodeTps,
                ramUsedMb = usedRamMb,
                recordedAtUtcMs = System.currentTimeMillis(),
            )
        } finally {
            if (conversation != null) {
                runCatching { conversation.close() }
            }
            releaseEngineLease(slot)
        }
    }

    override fun cancel(askId: String) {
        cancelledAskIds.add(askId)
        val conversation =
            synchronized(stateLock) {
                activeConversations[askId]
            }
        if (conversation != null) {
            closeScope.launch {
                runCatching { conversation.cancelProcess() }
            }
        }
    }

    override fun reset() {
        val conversationsToCancel: List<LiteRtNativeConversation>
        val engineToCloseImmediately: LiteRtNativeEngine?
        synchronized(stateLock) {
            conversationsToCancel = activeConversations.values.toList()
            val slot = currentSlot
            currentSlot = null
            if (slot != null) {
                slot.pendingClose = true
                engineToCloseImmediately = if (slot.inFlightCount == 0) slot.engine else null
            } else {
                engineToCloseImmediately = null
            }
        }

        if (conversationsToCancel.isNotEmpty() || engineToCloseImmediately != null) {
            closeScope.launch {
                conversationsToCancel.forEach { conversation ->
                    runCatching { conversation.cancelProcess() }
                }
                if (engineToCloseImmediately != null) {
                    runCatching { engineToCloseImmediately.close() }
                }
            }
        }
    }

    override fun close() {
        val conversationsToCancel: List<LiteRtNativeConversation>
        val engineToCloseImmediately: LiteRtNativeEngine?
        synchronized(stateLock) {
            closed = true
            pendingClose = true
            conversationsToCancel = activeConversations.values.toList()
            val slot = currentSlot
            currentSlot = null
            if (slot != null) {
                slot.pendingClose = true
                engineToCloseImmediately = if (slot.inFlightCount == 0) slot.engine else null
            } else {
                engineToCloseImmediately = null
            }
        }

        if (conversationsToCancel.isNotEmpty() || engineToCloseImmediately != null) {
            closeScope.launch {
                conversationsToCancel.forEach { conversation ->
                    runCatching { conversation.cancelProcess() }
                }
                if (engineToCloseImmediately != null) {
                    runCatching { engineToCloseImmediately.close() }
                }
            }
        }
    }

    private suspend fun acquireEngineLease(
        modelFile: File,
        askId: String,
    ): EngineSlot {
        val key =
            CachedModelKey(
                absolutePath = modelFile.absolutePath,
                lengthBytes = modelFile.length(),
                lastModifiedMs = modelFile.lastModified(),
            )
        while (true) {
            var waiterToAwait: CompletableDeferred<Unit>? = null
            var retiredEngineToClose: LiteRtNativeEngine? = null
            var shouldInitializeHere = false

            synchronized(stateLock) {
                if (askId in cancelledAskIds) {
                    throw CancellationException("LiteRT Ask $askId cancelled")
                }
                if (closed || pendingClose) {
                    throw IllegalStateException("LiteRT adapter is closed")
                }
                val existing = currentSlot
                if (existing != null &&
                    !existing.pendingClose &&
                    existing.key == key &&
                    existing.engine.isInitialized()
                ) {
                    existing.inFlightCount += 1
                    return existing
                }
                if (initializing) {
                    waiterToAwait = initWaiter
                } else {
                    if (existing != null) {
                        currentSlot = null
                        existing.pendingClose = true
                        if (existing.inFlightCount == 0) {
                            retiredEngineToClose = existing.engine
                        }
                    }
                    initializing = true
                    initWaiter = CompletableDeferred()
                    shouldInitializeHere = true
                }
            }

            if (retiredEngineToClose != null) {
                val engine = retiredEngineToClose
                closeScope.launch {
                    runCatching { engine.close() }
                }
            }

            if (waiterToAwait != null) {
                waiterToAwait.await()
                continue
            }

            if (shouldInitializeHere) {
                val initializedEngine =
                    try {
                        val cacheDir = runCatching { cacheDirProvider() }.getOrNull()?.takeIf { it.isNotBlank() }
                        initializeEngine(modelPath = modelFile.absolutePath, cacheDir = cacheDir)
                    } catch (err: Throwable) {
                        val waiterToComplete: CompletableDeferred<Unit>?
                        synchronized(stateLock) {
                            initializing = false
                            waiterToComplete = initWaiter
                            initWaiter = null
                        }
                        waiterToComplete?.complete(Unit)
                        throw err
                    }

                var abortClosed = false
                var abortCancelled = false
                val waiterToComplete: CompletableDeferred<Unit>?
                val newSlot: EngineSlot?
                synchronized(stateLock) {
                    initializing = false
                    waiterToComplete = initWaiter
                    initWaiter = null
                    when {
                        closed || pendingClose -> {
                            abortClosed = true
                            newSlot = null
                        }
                        askId in cancelledAskIds -> {
                            abortCancelled = true
                            newSlot = null
                        }
                        else -> {
                            val created = EngineSlot(key = key, engine = initializedEngine, inFlightCount = 1)
                            currentSlot = created
                            newSlot = created
                        }
                    }
                }
                waiterToComplete?.complete(Unit)

                if (abortClosed || abortCancelled) {
                    closeScope.launch {
                        runCatching { initializedEngine.close() }
                    }
                    if (abortCancelled) {
                        throw CancellationException("LiteRT Ask $askId cancelled during engine initialization")
                    }
                    throw IllegalStateException("LiteRT adapter closed during engine initialization")
                }
                return requireNotNull(newSlot)
            }
        }
    }

    private fun releaseEngineLease(slot: EngineSlot) {
        val engineToClose: LiteRtNativeEngine? =
            synchronized(stateLock) {
                slot.inFlightCount = (slot.inFlightCount - 1).coerceAtLeast(0)
                if (slot.pendingClose && slot.inFlightCount == 0) {
                    slot.engine
                } else {
                    null
                }
            }
        if (engineToClose != null) {
            closeScope.launch {
                runCatching { engineToClose.close() }
            }
        }
    }

    private fun initializeEngine(
        modelPath: String,
        cacheDir: String?,
    ): LiteRtNativeEngine {
        val custom = engineInitializer
        if (custom != null) {
            return custom(modelPath, cacheDir)
        }
        return RealLiteRtNativeEngine(
            delegate = initializeWithBackendFallback(modelPath = modelPath, cacheDir = cacheDir),
            topK = topK,
            topP = topP,
            temperature = temperature,
        )
    }

    private fun initializeWithBackendFallback(
        modelPath: String,
        cacheDir: String?,
    ): LiteRtEngine {
        val candidates =
            when (preferredBackend) {
                BackendStrategy.CPU_WITH_AUDIO ->
                    listOf(BackendStrategy.CPU_WITH_AUDIO, BackendStrategy.CPU_VISION_ONLY)
                BackendStrategy.CPU_VISION_ONLY ->
                    listOf(BackendStrategy.CPU_VISION_ONLY)
                else ->
                    listOf(
                        BackendStrategy.GPU,
                        BackendStrategy.CPU_WITH_AUDIO,
                        BackendStrategy.CPU_VISION_ONLY,
                    )
            }

        var lastError: Throwable? = null
        for (strategy in candidates) {
            val attempt =
                runCatching {
                    when (strategy) {
                        BackendStrategy.GPU ->
                            createAndInitializeEngine(
                                modelPath = modelPath,
                                backend = Backend.GPU(),
                                visionBackend = Backend.GPU(),
                                audioBackend = Backend.CPU(),
                                cacheDir = cacheDir,
                            )
                        BackendStrategy.CPU_WITH_AUDIO ->
                            createAndInitializeEngine(
                                modelPath = modelPath,
                                backend = Backend.CPU(),
                                visionBackend = Backend.CPU(),
                                audioBackend = Backend.CPU(),
                                cacheDir = cacheDir,
                            )
                        BackendStrategy.CPU_VISION_ONLY ->
                            createAndInitializeEngine(
                                modelPath = modelPath,
                                backend = Backend.CPU(),
                                visionBackend = Backend.CPU(),
                                audioBackend = null,
                                cacheDir = cacheDir,
                            )
                    }
                }
            val engine = attempt.getOrNull()
            if (engine != null) {
                preferredBackend = strategy
                return engine
            }
            val err = attempt.exceptionOrNull()
            lastError = err
            diagnosticLogger(
                "LiteRT $strategy backend init unavailable (${err?.javaClass?.simpleName}: ${err?.message}); trying next fallback.",
                err,
            )
        }
        throw lastError ?: IllegalStateException("No LiteRT backend could be initialized")
    }

    private fun createAndInitializeEngine(
        modelPath: String,
        backend: Backend,
        visionBackend: Backend,
        audioBackend: Backend?,
        cacheDir: String?,
    ): LiteRtEngine {
        val config =
            EngineConfig(
                modelPath = modelPath,
                backend = backend,
                visionBackend = visionBackend,
                audioBackend = audioBackend,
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

    private suspend fun collectConversationResponse(
        conversation: LiteRtNativeConversation,
        prompt: String,
        photoBytes: ByteArray?,
        audioBytes: ByteArray?,
        askId: String,
        onChunk: (String) -> Unit = {},
    ): String =
        suspendCancellableCoroutine { cont ->
            val buffer = StringBuilder()
            val finished = AtomicBoolean(false)

            cont.invokeOnCancellation {
                cancelledAskIds.add(askId)
                closeScope.launch {
                    runCatching { conversation.cancelProcess() }
                }
            }

            try {
                conversation.sendMessageAsync(
                    prompt = prompt,
                    photoBytes = photoBytes,
                    audioBytes = audioBytes,
                    onChunk = { chunk ->
                        synchronized(buffer) {
                            buffer.append(chunk)
                        }
                        if (!finished.get() && askId !in cancelledAskIds) {
                            runCatching { onChunk(chunk) }
                        }
                    },
                    onDone = {
                        if (finished.compareAndSet(false, true) && cont.isActive) {
                            val text = synchronized(buffer) { buffer.toString() }
                            cont.resume(text)
                        }
                    },
                    onError = { throwable ->
                        if (finished.compareAndSet(false, true) && cont.isActive) {
                            cont.resumeWithException(throwable)
                        }
                    },
                )
            } catch (err: Throwable) {
                if (finished.compareAndSet(false, true) && cont.isActive) {
                    cont.resumeWithException(err)
                }
            }
        }

    private enum class AbortReason {
        NONE,
        CANCELLED,
        CLOSED,
    }

    companion object {
        private const val TAG = "WordwayLiteRtAdapter"
        const val DEFAULT_TOP_K = 40
        const val DEFAULT_TOP_P = 0.95
        const val DEFAULT_TEMPERATURE = 0.3
        const val DEFAULT_MAX_NUM_TOKENS = 1280

        private fun readProcessRssMb(): Int {
            val procRssKb =
                runCatching {
                    File("/proc/self/status")
                        .takeIf { it.isFile && it.canRead() }
                        ?.useLines { lines ->
                            lines
                                .firstOrNull { it.startsWith("VmRSS:") }
                                ?.substringAfter("VmRSS:")
                                ?.trim()
                                ?.substringBefore(' ')
                                ?.toLongOrNull()
                        }
                }.getOrNull()
            if (procRssKb != null && procRssKb > 0L) {
                return (procRssKb / 1024L).toInt().coerceAtLeast(1)
            }
            val runtime = Runtime.getRuntime()
            return ((runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L)).toInt().coerceAtLeast(1)
        }

        private val DEFAULT_DIAGNOSTIC_LOGGER: (String, Throwable?) -> Unit = { message, err ->
            runCatching {
                if (err != null) {
                    Log.w(TAG, message, err)
                } else {
                    Log.i(TAG, message)
                }
            }
        }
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
    private val allowDemoFallback: Boolean = true,
    private val photoBytesLoader: (String) -> ByteArray? = AndroidHttpTransport::readLocalUriBytes,
    private val photoNormalizer: (ByteArray) -> ByteArray? = ::transcodeNonNativeImageToJpeg,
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
    private val closed = AtomicBoolean(false)

    private val _runtimeFallbackNotice = MutableStateFlow<String?>(null)
    val runtimeFallbackNotice: StateFlow<String?> = _runtimeFallbackNotice.asStateFlow()

    fun dismissRuntimeFallbackNotice() {
        _runtimeFallbackNotice.value = null
    }

    override fun streamInference(input: OnDeviceInferenceInput): Flow<EngineAskEvent> =
        channelFlow {
            val req = input.request
            try {
                if (req.askId in cancelledAskIds || closed.get()) {
                    send(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                    return@channelFlow
                }

                val modelFile =
                    runCatching { modelFileProvider() }
                        .getOrNull()
                        ?.takeIf { it.isFile && it.canRead() && it.length() > 0L }
                if (modelFile == null) {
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

                val prompt = LiteRtBilingualPromptCodec.buildStreamingAskPrompt(input)
                val photoBytes =
                    withContext(ioDispatcher) {
                        loadPhotoBytesIfApplicable(input)
                    }
                val audioBytes =
                    withContext(ioDispatcher) {
                        loadAudioBytesFallbackIfApplicable(input)
                    }

                if (req.askId in cancelledAskIds || closed.get()) {
                    send(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                    return@channelFlow
                }

                val parser =
                    LiteRtBilingualPromptCodec.createStreamParser(
                        request = req,
                        modelVersion = modelVersion,
                    )
                val parserLock = Any()
                val streamedAnyChunk = AtomicBoolean(false)

                val rawOutput =
                    try {
                        val childJob = SupervisorJob(currentCoroutineContext()[Job])
                        activeJobs[req.askId] = childJob
                        if (req.askId in cancelledAskIds || closed.get()) {
                            childJob.cancel()
                            send(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                            return@channelFlow
                        }
                        try {
                            withContext(ioDispatcher + childJob) {
                                runtimeAdapter.generateStreaming(
                                    modelFile = modelFile,
                                    prompt = prompt,
                                    photoBytes = photoBytes,
                                    askId = req.askId,
                                    audioBytes = audioBytes,
                                    onChunk = { chunk ->
                                        if (chunk.isEmpty() || req.askId in cancelledAskIds || closed.get()) {
                                            return@generateStreaming
                                        }
                                        streamedAnyChunk.set(true)
                                        val liveEvents = synchronized(parserLock) { parser.pushChunk(chunk) }
                                        liveEvents.forEach { ev -> trySend(ev) }
                                    },
                                )
                            }
                        } finally {
                            activeJobs.remove(req.askId, childJob)
                            childJob.complete()
                        }
                    } catch (cancelled: CancellationException) {
                        if ((req.askId in cancelledAskIds || closed.get()) && currentCoroutineContext().isActive) {
                            send(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                            return@channelFlow
                        }
                        throw cancelled
                    } catch (err: Throwable) {
                        if ((req.askId in cancelledAskIds || closed.get()) && currentCoroutineContext().isActive) {
                            send(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                            return@channelFlow
                        }
                        val noticeVi = describeRuntimeFallbackNoticeVi(err)
                        runCatching { runtimeAdapter.reset() }
                        onRuntimeFallback(err)
                        if (allowDemoFallback) {
                            _runtimeFallbackNotice.value = noticeVi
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

                if (req.askId in cancelledAskIds || closed.get()) {
                    send(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                    return@channelFlow
                }

                _runtimeFallbackNotice.value = null
                val finalEvents =
                    synchronized(parserLock) {
                        val trailing = mutableListOf<EngineAskEvent>()
                        if (!streamedAnyChunk.get() && rawOutput.isNotEmpty()) {
                            trailing.addAll(parser.pushChunk(rawOutput))
                        }
                        trailing.addAll(parser.finish())
                        trailing
                    }
                for (event in finalEvents) {
                    if (req.askId in cancelledAskIds || closed.get()) {
                        send(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                        return@channelFlow
                    }
                    send(event)
                }
            } finally {
                cancelledAskIds.remove(req.askId)
            }
        }

    suspend fun prewarmIfReady() {
        if (closed.get()) return
        val modelFile =
            runCatching { modelFileProvider() }
                .getOrNull()
                ?.takeIf { it.isFile && it.canRead() && it.length() > 0L }
                ?: return
        withContext(ioDispatcher) {
            if (!closed.get()) {
                runtimeAdapter.prewarm(modelFile)
            }
        }
    }

    override suspend fun cancel(askId: String) {
        cancelledAskIds.add(askId)
        activeJobs[askId]?.cancel()
        runtimeAdapter.cancel(askId)
        fallbackPort.cancel(askId)
    }

    override fun close() {
        closed.set(true)
        val jobs = activeJobs.values.toList()
        activeJobs.clear()
        jobs.forEach { it.cancel() }
        runCatching { runtimeAdapter.close() }
    }

    suspend fun runBenchmark(
        modelFile: File,
        packId: String,
    ): OfflineBenchmarkMetrics =
        withContext(ioDispatcher) {
            runtimeAdapter.runBenchmark(modelFile = modelFile, packId = packId)
        }

    private fun loadPhotoBytesIfApplicable(input: OnDeviceInferenceInput): ByteArray? {
        if (!input.request.scenarioId.isNullOrBlank()) return null
        val uri = input.effectivePhotoUri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (uri.startsWith("demo://", ignoreCase = true)) return null
        val raw =
            runCatching { photoBytesLoader(uri) }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
        // Always downscale oversized JPEGs/PNGs (and transcode WebP/HEIF) to ~448px (384px under
        // BatterySaver) in-memory for fast Gemma 4 vision prefill while preserving full-res Card photos on disk.
        val normalized =
            runCatching { photoNormalizer(raw) }
                .getOrNull()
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
    private fun loadAudioBytesFallbackIfApplicable(input: OnDeviceInferenceInput): ByteArray? {
        if (!input.request.questionText.isNullOrBlank()) return null
        val audioUri =
            input.request.audioUri
                ?.trim()
                ?.takeIf { it.isNotEmpty() } ?: return null
        if (audioUri.startsWith("demo://", ignoreCase = true)) return null
        return runCatching { photoBytesLoader(audioUri) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    companion object {
        private const val TAG = "WordwayLiteRtPort"
        internal const val LITERT_VISION_MAX_LONG_EDGE_PX = 448
        private const val LITERT_VISION_JPEG_QUALITY = 80
        const val DEFAULT_MODEL_VERSION = LiteRtBilingualPromptCodec.DEFAULT_MODEL_VERSION
        const val OOM_FALLBACK_NOTICE_VI =
            "RAM thiết bị chưa đủ cho Gemma 4 — đang dùng bản mẫu ngoại tuyến"
        const val RUNTIME_UNAVAILABLE_FALLBACK_NOTICE_VI =
            "Không thể khởi chạy Gemma 4 trên máy — đang dùng bản mẫu ngoại tuyến"

        internal fun describeRuntimeFallbackNoticeVi(err: Throwable): String =
            when (err) {
                is OutOfMemoryError -> OOM_FALLBACK_NOTICE_VI
                else -> RUNTIME_UNAVAILABLE_FALLBACK_NOTICE_VI
            }

        /**
         * LiteRT-LM's native `stb_image_preprocessor` decodes JPEG, PNG, and BMP only (NOT WebP/HEIF).
         */
        internal fun isSupportedLiteRtImageBytes(bytes: ByteArray): Boolean {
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

        internal fun transcodeNonNativeImageToJpeg(rawBytes: ByteArray): ByteArray? {
            if (rawBytes.isEmpty()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            // Fast-path: if already JPEG/PNG/BMP and <= 448px on long edge, pass raw bytes without re-encoding
            if (isSupportedLiteRtImageBytes(rawBytes) &&
                maxOf(bounds.outWidth, bounds.outHeight) <= LITERT_VISION_MAX_LONG_EDGE_PX
            ) {
                return rawBytes
            }

            val decodeOpts =
                BitmapFactory.Options().apply {
                    inSampleSize =
                        AndroidPhotoCompressor.computeInSampleSize(
                            width = bounds.outWidth,
                            height = bounds.outHeight,
                            maxLongEdgePx = LITERT_VISION_MAX_LONG_EDGE_PX,
                        )
                }
            val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts) ?: return null
            val target =
                AndroidPhotoCompressor.computeTargetDimensions(
                    width = decoded.width,
                    height = decoded.height,
                    maxLongEdgePx = LITERT_VISION_MAX_LONG_EDGE_PX,
                )
            val scaled =
                if (target.width != decoded.width || target.height != decoded.height) {
                    Bitmap.createScaledBitmap(decoded, target.width, target.height, true).also {
                        if (it != decoded) decoded.recycle()
                    }
                } else {
                    decoded
                }
            return try {
                val out = ByteArrayOutputStream()
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, LITERT_VISION_JPEG_QUALITY, out)) {
                    null
                } else {
                    out.toByteArray().takeIf { it.isNotEmpty() }
                }
            } finally {
                scaled.recycle()
            }
        }
    }
}
