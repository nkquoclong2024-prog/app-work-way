package com.wordway.android.platform

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Process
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
import com.wordway.shared.core.engine.ImageResizerPort
import com.wordway.shared.core.engine.LiteRtOnDeviceInferencePort
import com.wordway.shared.core.engine.NativeBenchmarkSample
import com.wordway.shared.core.engine.NativeLiteRtRuntimePort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import com.google.ai.edge.litertlm.Engine as LiteRtEngine

internal object LiteRtBackendPolicy {
    private val OPENCL_LIBRARY_PATHS =
        listOf(
            "/vendor/lib64/libOpenCL.so",
            "/system/vendor/lib64/libOpenCL.so",
            "/system/lib64/libOpenCL.so",
            "/vendor/lib/libOpenCL.so",
        )

    private val WEAK_GPU_MARKERS =
        listOf(
            "mt67",
            "mt68",
            "helio",
            "mali-g52",
            "mali-g57",
            "mali-g72",
            "ranchu",
            "goldfish",
            "cutf",
        )

    fun computeCpuThreadCount(availableCores: Int = Runtime.getRuntime().availableProcessors()): Int =
        (availableCores - 2).coerceIn(2, 4)

    fun hasSystemOpenClLibrary(): Boolean =
        OPENCL_LIBRARY_PATHS.any { path ->
            runCatching { File(path).isFile }.getOrDefault(false)
        }

    fun shouldAvoidGpuBackend(
        hardware: String,
        socModel: String,
        board: String,
        hasOpenClLib: Boolean,
    ): Boolean {
        if (!hasOpenClLib) return true
        val combined = "$hardware $socModel $board".lowercase()
        return WEAK_GPU_MARKERS.any { marker -> combined.contains(marker) }
    }

    fun shouldAvoidGpuOnCurrentDevice(): Boolean {
        val hardware = runCatching { Build.HARDWARE.orEmpty() }.getOrDefault("")
        val board = runCatching { Build.BOARD.orEmpty() }.getOrDefault("")
        val socModel =
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Build.SOC_MODEL.orEmpty()
                } else {
                    ""
                }
            }.getOrDefault("")
        return shouldAvoidGpuBackend(
            hardware = hardware,
            socModel = socModel,
            board = board,
            hasOpenClLib = hasSystemOpenClLibrary(),
        )
    }
}

private inline fun <T> runAtLowerThreadPriority(block: () -> T): T {
    val tid = runCatching { Process.myTid() }.getOrNull()
    val previousPriority = tid?.let { runCatching { Process.getThreadPriority(it) }.getOrNull() }
    if (tid != null) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_LESS_FAVORABLE) }
    }
    return try {
        block()
    } finally {
        if (tid != null && previousPriority != null) {
            runCatching { Process.setThreadPriority(tid, previousPriority) }
        }
    }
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
 * Thin Android [NativeLiteRtRuntimePort] wrapping Google AI Edge LiteRT-LM 0.20.1 for Gemma 4 E2B
 * multimodal inference behind KMP [LiteRtOnDeviceInferencePort].
 *
 * - Caches the initialized [LiteRtEngine] per on-disk model file signature to avoid reloading
 *   ~2.5 GB weights across consecutive Asks.
 * - Prefers [Backend.GPU] for text + vision acceleration and retries with [Backend.CPU] when
 *   GPU delegates are unavailable on mid-range SoCs or emulators.
 * - Automatically evicts the cached engine slot on non-cancellation inference errors while keeping
 *   the adapter open for subsequent Asks.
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
) : NativeLiteRtRuntimePort {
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
    private var scopeCancelled: Boolean = false
    private var initializing: Boolean = false
    private var activeLeaseCount: Int = 0
    private var pendingCloseTasks: Int = 0
    private var initWaiter: CompletableDeferred<Unit>? = null
    private var currentSlot: EngineSlot? = null
    private val activeConversations = mutableMapOf<String, LiteRtNativeConversation>()
    private val cancelledAskIds = LinkedHashSet<String>()
    private val closeScope = CoroutineScope(SupervisorJob() + closeDispatcher)

    @Volatile
    private var preferredBackend: BackendStrategy? = null

    private enum class BackendStrategy {
        GPU,
        CPU_WITH_AUDIO,
        CPU_VISION_ONLY,
    }

    internal fun cancelledAskCount(): Int = synchronized(stateLock) { cancelledAskIds.size }

    internal fun isCloseScopeActive(): Boolean = closeScope.isActive

    private fun markAskCancelledLocked(askId: String) {
        cancelledAskIds.remove(askId)
        cancelledAskIds.add(askId)
        while (cancelledAskIds.size > MAX_CANCELLED_ASK_IDS) {
            val iterator = cancelledAskIds.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            } else {
                break
            }
        }
    }

    private fun isAskCancelled(askId: String): Boolean = synchronized(stateLock) { askId in cancelledAskIds }

    private fun consumeCancelledAsk(askId: String): Boolean = synchronized(stateLock) { cancelledAskIds.remove(askId) }

    private fun claimCloseScopeForCancelLocked(): Boolean {
        if (!scopeCancelled && closed && !initializing && activeLeaseCount == 0 && pendingCloseTasks == 0) {
            scopeCancelled = true
            return true
        }
        return false
    }

    private fun reserveCloseTaskLocked(): Boolean {
        if (scopeCancelled) return false
        pendingCloseTasks += 1
        return true
    }

    private fun dispatchReservedCloseTask(block: () -> Unit) {
        closeScope.launch {
            try {
                block()
            } finally {
                val cancelScopeNow =
                    synchronized(stateLock) {
                        pendingCloseTasks = (pendingCloseTasks - 1).coerceAtLeast(0)
                        claimCloseScopeForCancelLocked()
                    }
                if (cancelScopeNow) {
                    closeScope.cancel()
                }
            }
        }
    }

    override suspend fun prewarm(modelPath: String) {
        val prewarmId = "prewarm-${System.currentTimeMillis()}"
        try {
            val slot = acquireEngineLease(modelFile = File(modelPath), askId = prewarmId)
            releaseEngineLease(slot)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            Unit
        }
    }

    override suspend fun generateStreaming(
        modelPath: String,
        prompt: String,
        photoBytes: ByteArray?,
        audioBytes: ByteArray?,
        askId: String,
        onChunk: (String) -> Unit,
    ): String =
        withConversation(modelPath = modelPath, askId = askId) { conversation ->
            collectConversationResponse(
                conversation = conversation,
                prompt = prompt,
                photoBytes = photoBytes,
                audioBytes = audioBytes,
                askId = askId,
                onChunk = onChunk,
            )
        }

    override suspend fun runBenchmark(
        modelPath: String,
        prompt: String,
        askId: String,
    ): NativeBenchmarkSample =
        withConversation(modelPath = modelPath, askId = askId) { conversation ->
            val promptStartMs = System.currentTimeMillis()
            val output =
                collectConversationResponse(
                    conversation = conversation,
                    prompt = prompt,
                    photoBytes = null,
                    audioBytes = null,
                    askId = askId,
                )
            val promptEndMs = System.currentTimeMillis()
            val snap = conversation.benchmarkSnapshot()
            val initMs =
                snap
                    ?.initTimeSec
                    ?.takeIf { it.isFinite() && it > 0.0 }
                    ?.let { (it * 1000.0).toLong() }
            val ttftMs =
                snap
                    ?.ttftSec
                    ?.takeIf { it.isFinite() && it > 0.0 }
                    ?.let { (it * 1000.0).toLong() }
            val prefillTps = snap?.prefillTokensPerSec?.takeIf { it.isFinite() && it > 0.0 }
            val decodeTps = snap?.decodeTokensPerSec?.takeIf { it.isFinite() && it > 0.0 }
            NativeBenchmarkSample(
                outputText = output,
                wallElapsedMs = (promptEndMs - promptStartMs).coerceAtLeast(1L),
                ramUsedMb = readProcessRssMb(),
                initTimeMs = initMs,
                ttftMs = ttftMs,
                prefillTokensPerSec = prefillTps,
                decodeTokensPerSec = decodeTps,
            )
        }

    override fun cancel(askId: String) {
        var conversation: LiteRtNativeConversation? = null
        var reservedTask = false
        synchronized(stateLock) {
            markAskCancelledLocked(askId)
            val active = activeConversations[askId]
            if (active != null && reserveCloseTaskLocked()) {
                conversation = active
                reservedTask = true
            }
        }
        val target = conversation
        if (target != null && reservedTask) {
            dispatchReservedCloseTask {
                runCatching { target.cancelProcess() }
            }
        }
    }

    override fun close() {
        val conversationsToCancel: List<LiteRtNativeConversation>
        val engineToCloseImmediately: LiteRtNativeEngine?
        val reservedTask: Boolean
        val cancelScopeNow: Boolean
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
            val hasWork = conversationsToCancel.isNotEmpty() || engineToCloseImmediately != null
            reservedTask = hasWork && reserveCloseTaskLocked()
            cancelScopeNow = if (!reservedTask) claimCloseScopeForCancelLocked() else false
        }

        if (reservedTask) {
            dispatchReservedCloseTask {
                conversationsToCancel.forEach { conversation ->
                    runCatching { conversation.cancelProcess() }
                }
                if (engineToCloseImmediately != null) {
                    runCatching { engineToCloseImmediately.close() }
                }
            }
        } else if (cancelScopeNow) {
            closeScope.cancel()
        }
    }

    private suspend fun <T> withConversation(
        modelPath: String,
        askId: String,
        block: suspend (LiteRtNativeConversation) -> T,
    ): T {
        if (consumeCancelledAsk(askId)) {
            throw CancellationException("LiteRT Ask $askId cancelled before inference")
        }

        val slot = acquireEngineLease(modelFile = File(modelPath), askId = askId)
        var conversation: LiteRtNativeConversation? = null
        var shouldEvictOnError = false
        try {
            if (isAskCancelled(askId)) {
                throw CancellationException("LiteRT Ask $askId cancelled before conversation")
            }

            conversation = runAtLowerThreadPriority { slot.engine.createConversation() }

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

            return block(conversation)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Throwable) {
            shouldEvictOnError = synchronized(stateLock) { askId !in cancelledAskIds && !closed }
            throw err
        } finally {
            if (conversation != null) {
                synchronized(stateLock) {
                    if (activeConversations[askId] === conversation) {
                        activeConversations.remove(askId)
                    }
                }
                runCatching { conversation.close() }
            }
            consumeCancelledAsk(askId)
            if (shouldEvictOnError) {
                evictEngineSlot(slot)
            }
            releaseEngineLease(slot)
        }
    }

    private fun evictEngineSlot(failedSlot: EngineSlot) {
        val conversationsToCancel: List<LiteRtNativeConversation>
        val engineToCloseImmediately: LiteRtNativeEngine?
        val reservedTask: Boolean
        synchronized(stateLock) {
            failedSlot.pendingClose = true
            if (currentSlot === failedSlot) {
                currentSlot = null
                conversationsToCancel = activeConversations.values.toList()
            } else {
                conversationsToCancel = emptyList()
            }
            engineToCloseImmediately = if (failedSlot.inFlightCount == 0) failedSlot.engine else null
            val hasWork = conversationsToCancel.isNotEmpty() || engineToCloseImmediately != null
            reservedTask = hasWork && reserveCloseTaskLocked()
        }

        if (reservedTask) {
            dispatchReservedCloseTask {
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
            var retiredTaskReserved = false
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
                    activeLeaseCount += 1
                    return existing
                }
                if (initializing) {
                    waiterToAwait = initWaiter
                } else {
                    if (existing != null) {
                        currentSlot = null
                        existing.pendingClose = true
                        if (existing.inFlightCount == 0 && reserveCloseTaskLocked()) {
                            retiredEngineToClose = existing.engine
                            retiredTaskReserved = true
                        }
                    }
                    initializing = true
                    initWaiter = CompletableDeferred()
                    shouldInitializeHere = true
                }
            }

            if (retiredEngineToClose != null && retiredTaskReserved) {
                val engine = retiredEngineToClose
                dispatchReservedCloseTask {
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
                        runAtLowerThreadPriority {
                            initializeEngine(modelPath = modelFile.absolutePath, cacheDir = cacheDir)
                        }
                    } catch (err: Throwable) {
                        val waiterToComplete: CompletableDeferred<Unit>?
                        val cancelScopeNow: Boolean
                        synchronized(stateLock) {
                            initializing = false
                            waiterToComplete = initWaiter
                            initWaiter = null
                            cancelScopeNow = claimCloseScopeForCancelLocked()
                        }
                        waiterToComplete?.complete(Unit)
                        if (cancelScopeNow) {
                            closeScope.cancel()
                        }
                        throw err
                    }

                var abortClosed = false
                var abortCancelled = false
                var reservedAbortClose = false
                var cancelScopeNow = false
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
                            reservedAbortClose = reserveCloseTaskLocked()
                            if (!reservedAbortClose) {
                                cancelScopeNow = claimCloseScopeForCancelLocked()
                            }
                        }
                        askId in cancelledAskIds -> {
                            abortCancelled = true
                            newSlot = null
                            reservedAbortClose = reserveCloseTaskLocked()
                            if (!reservedAbortClose) {
                                cancelScopeNow = claimCloseScopeForCancelLocked()
                            }
                        }
                        else -> {
                            val created = EngineSlot(key = key, engine = initializedEngine, inFlightCount = 1)
                            activeLeaseCount += 1
                            currentSlot = created
                            newSlot = created
                        }
                    }
                }
                waiterToComplete?.complete(Unit)

                if (abortClosed || abortCancelled) {
                    if (reservedAbortClose) {
                        dispatchReservedCloseTask {
                            runCatching { initializedEngine.close() }
                        }
                    } else {
                        runCatching { initializedEngine.close() }
                        if (cancelScopeNow) {
                            closeScope.cancel()
                        }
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
        val engineToClose: LiteRtNativeEngine?
        val reservedTask: Boolean
        val cancelScopeNow: Boolean
        synchronized(stateLock) {
            slot.inFlightCount = (slot.inFlightCount - 1).coerceAtLeast(0)
            activeLeaseCount = (activeLeaseCount - 1).coerceAtLeast(0)
            engineToClose =
                if (slot.pendingClose && slot.inFlightCount == 0) {
                    slot.engine
                } else {
                    null
                }
            reservedTask = engineToClose != null && reserveCloseTaskLocked()
            cancelScopeNow = if (!reservedTask) claimCloseScopeForCancelLocked() else false
        }
        if (engineToClose != null && reservedTask) {
            dispatchReservedCloseTask {
                runCatching { engineToClose.close() }
            }
        } else {
            if (engineToClose != null) {
                runCatching { engineToClose.close() }
            }
            if (cancelScopeNow) {
                closeScope.cancel()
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
        val cpuThreads = LiteRtBackendPolicy.computeCpuThreadCount()
        val skipGpu = preferredBackend == null && LiteRtBackendPolicy.shouldAvoidGpuOnCurrentDevice()
        val candidates =
            when {
                preferredBackend == BackendStrategy.CPU_WITH_AUDIO || skipGpu ->
                    listOf(BackendStrategy.CPU_WITH_AUDIO, BackendStrategy.CPU_VISION_ONLY)
                preferredBackend == BackendStrategy.CPU_VISION_ONLY ->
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
                                audioBackend = Backend.CPU(threadCount = cpuThreads),
                                cacheDir = cacheDir,
                            )
                        BackendStrategy.CPU_WITH_AUDIO ->
                            createAndInitializeEngine(
                                modelPath = modelPath,
                                backend = Backend.CPU(threadCount = cpuThreads),
                                visionBackend = Backend.CPU(threadCount = cpuThreads),
                                audioBackend = Backend.CPU(threadCount = cpuThreads),
                                cacheDir = cacheDir,
                            )
                        BackendStrategy.CPU_VISION_ONLY ->
                            createAndInitializeEngine(
                                modelPath = modelPath,
                                backend = Backend.CPU(threadCount = cpuThreads),
                                visionBackend = Backend.CPU(threadCount = cpuThreads),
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
                "LiteRT $strategy backend init unavailable " +
                    "(${err?.javaClass?.simpleName}: ${err?.message}); trying next fallback.",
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
                val reservedTask =
                    synchronized(stateLock) {
                        markAskCancelledLocked(askId)
                        reserveCloseTaskLocked()
                    }
                if (reservedTask) {
                    dispatchReservedCloseTask {
                        runCatching { conversation.cancelProcess() }
                    }
                }
            }

            try {
                runAtLowerThreadPriority {
                    conversation.sendMessageAsync(
                        prompt = prompt,
                        photoBytes = photoBytes,
                        audioBytes = audioBytes,
                        onChunk = { chunk ->
                            synchronized(buffer) {
                                buffer.append(chunk)
                            }
                            if (!finished.get() && !isAskCancelled(askId)) {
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
                }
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
        internal const val MAX_CANCELLED_ASK_IDS = 128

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
 * Android `BitmapFactory`-backed [ImageResizerPort] that downscales oversized images and transcodes
 * non-native formats (such as WebP/HEIF) to JPEG for LiteRT-LM's `stb_image_preprocessor`.
 */
object AndroidImageResizerAdapter : ImageResizerPort {
    override fun resizeToJpeg(
        rawBytes: ByteArray,
        maxLongEdgePx: Int,
        jpegQuality: Int,
    ): ByteArray? {
        if (rawBytes.isEmpty() || maxLongEdgePx <= 0) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        // Fast-path: if already JPEG/PNG/BMP and <= maxLongEdgePx on long edge, pass raw bytes without re-encoding
        if (LiteRtOnDeviceInferencePort.isSupportedLiteRtImageBytes(rawBytes) &&
            maxOf(bounds.outWidth, bounds.outHeight) <= maxLongEdgePx
        ) {
            return rawBytes
        }

        val decodeOpts =
            BitmapFactory.Options().apply {
                inSampleSize =
                    AndroidPhotoCompressor.computeInSampleSize(
                        width = bounds.outWidth,
                        height = bounds.outHeight,
                        maxLongEdgePx = maxLongEdgePx,
                    )
            }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts) ?: return null
        val target =
            AndroidPhotoCompressor.computeTargetDimensions(
                width = decoded.width,
                height = decoded.height,
                maxLongEdgePx = maxLongEdgePx,
            )
        val scaled =
            if (target.width != decoded.width || target.height != decoded.height) {
                Bitmap.createScaledBitmap(decoded, target.width, target.height, true).also {
                    if (it != decoded) decoded.recycle()
                }
            } else {
                decoded
            }
        val quality = jpegQuality.coerceIn(1, 100)
        return try {
            val out = ByteArrayOutputStream()
            if (!scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
                null
            } else {
                out.toByteArray().takeIf { it.isNotEmpty() }
            }
        } finally {
            scaled.recycle()
        }
    }
}
