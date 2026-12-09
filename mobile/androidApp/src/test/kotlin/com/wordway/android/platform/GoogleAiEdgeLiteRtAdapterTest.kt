package com.wordway.android.platform

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GoogleAiEdgeLiteRtAdapterTest {
    private inline fun withTempModelFile(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("wordway-litert-adapter-test").toFile()
        try {
            val modelFile = File(dir, "core-offline-v1.litertlm")
            modelFile.writeBytes("litertlm-mock-weights".toByteArray())
            block(modelFile)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun closeIsNonBlockingDuringSlowInitializeAndDefersEngineCloseUntilInFlightDrains() =
        withTempModelFile { modelFile ->
            runBlocking<Unit> {
                // Case 1: close() called while engine.initialize() is blocked on releaseInit -> must return BEFORE
                // releaseInit is ever released (deterministic proof of non-blocking close, zero wall-clock flakes).
                val initEntered = CountDownLatch(1)
                val releaseInit = CountDownLatch(1)
                val slowEngineClosed = CountDownLatch(1)
                val slowAdapter =
                    GoogleAiEdgeLiteRtAdapter(
                        closeDispatcher = Dispatchers.IO,
                        engineInitializer = { _, _ ->
                            initEntered.countDown()
                            releaseInit.await(5, TimeUnit.SECONDS)
                            object : LiteRtNativeEngine {
                                override fun isInitialized(): Boolean = true

                                override fun createConversation(): LiteRtNativeConversation =
                                    error("Must not create conversation on closed adapter")

                                override fun close() {
                                    slowEngineClosed.countDown()
                                }
                            }
                        },
                    )

                val initJob =
                    async(Dispatchers.IO) {
                        runCatching {
                            slowAdapter.generateStreaming(
                                modelPath = modelFile.absolutePath,
                                prompt = "hello",
                                photoBytes = null,
                                audioBytes = null,
                                askId = "ask-slow-init",
                                onChunk = {},
                            )
                        }
                    }
                assertTrue(initEntered.await(5, TimeUnit.SECONDS), "Initializer should start")

                // Calling close() BEFORE releaseInit.countDown() proves close() never waits on initialize().
                withTimeout(5_000L) {
                    slowAdapter.close()
                }
                assertEquals(1L, releaseInit.count, "close() must return before slow initializer finishes")

                releaseInit.countDown()
                val initResult = initJob.await()
                assertTrue(initResult.isFailure, "Closed adapter must reject post-init generation")
                assertTrue(
                    slowEngineClosed.await(5, TimeUnit.SECONDS),
                    "Initialized native engine must still be closed once slow init returns",
                )

                // Case 2: close() called while sendMessageAsync() is in-flight -> engine.close() MUST wait
                // until conversation completes & conversation.close() finishes (no native use-after-free).
                val lifecycleOrder = CopyOnWriteArrayList<String>()
                val sendStarted = CountDownLatch(1)
                val cancelCalled = CountDownLatch(1)
                val engineClosed = CountDownLatch(1)
                val engineClosedFlag = AtomicBoolean(false)
                val onErrorHolder = arrayOfNulls<(Throwable) -> Unit>(1)

                val fakeNativeEngine =
                    object : LiteRtNativeEngine {
                        override fun isInitialized(): Boolean = !engineClosedFlag.get()

                        override fun createConversation(): LiteRtNativeConversation =
                            object : LiteRtNativeConversation {
                                override fun sendMessageAsync(
                                    prompt: String,
                                    photoBytes: ByteArray?,
                                    audioBytes: ByteArray?,
                                    onChunk: (String) -> Unit,
                                    onDone: () -> Unit,
                                    onError: (Throwable) -> Unit,
                                ) {
                                    onErrorHolder[0] = onError
                                    lifecycleOrder.add("sendStarted")
                                    sendStarted.countDown()
                                }

                                override fun cancelProcess() {
                                    lifecycleOrder.add("cancelProcess")
                                    cancelCalled.countDown()
                                }

                                override fun close() {
                                    assertFalse(
                                        engineClosedFlag.get(),
                                        "Engine must NOT be closed before conversation.close() finishes",
                                    )
                                    lifecycleOrder.add("conversationClose")
                                }
                            }

                        override fun close() {
                            engineClosedFlag.set(true)
                            lifecycleOrder.add("engineClose")
                            engineClosed.countDown()
                        }
                    }

                val inFlightAdapter =
                    GoogleAiEdgeLiteRtAdapter(
                        closeDispatcher = Dispatchers.IO,
                        engineInitializer = { _, _ -> fakeNativeEngine },
                    )

                val genJob =
                    async(Dispatchers.IO) {
                        runCatching {
                            inFlightAdapter.generateStreaming(
                                modelPath = modelFile.absolutePath,
                                prompt = "hello",
                                photoBytes = null,
                                audioBytes = null,
                                askId = "ask-inflight-drain",
                                onChunk = {},
                            )
                        }
                    }
                assertTrue(sendStarted.await(5, TimeUnit.SECONDS))

                // Calling close() before invoking onErrorHolder proves non-blocking drain deterministically.
                withTimeout(5_000L) {
                    inFlightAdapter.close()
                }
                assertTrue(cancelCalled.await(5, TimeUnit.SECONDS), "close() must cancel active conversation")
                assertFalse(
                    engineClosedFlag.get(),
                    "engine.close() MUST NOT run while in-flight conversation is still active",
                )

                // Now native callback delivers cancellation error -> conversation closes, THEN engine closes.
                onErrorHolder[0]?.invoke(CancellationException("Native generation cancelled"))
                genJob.await()
                assertTrue(
                    engineClosed.await(5, TimeUnit.SECONDS),
                    "engine.close() must fire once inFlightCount drains to 0",
                )
                val convCloseIdx = lifecycleOrder.indexOf("conversationClose")
                val engineCloseIdx = lifecycleOrder.indexOf("engineClose")
                assertTrue(convCloseIdx >= 0 && engineCloseIdx > convCloseIdx, "Order was $lifecycleOrder")
            }
        }

    @Test
    fun cachesEngineReusesAcrossAsksEvictsOnNativeErrorAndRemainsReusableUntilClose() =
        withTempModelFile { modelFile ->
            runBlocking<Unit> {
                val initCalls = AtomicInteger(0)
                val sendCalls = AtomicInteger(0)
                val firstEngineClosed = CountDownLatch(1)
                val secondEngineClosed = CountDownLatch(1)
                var lastPrompt: String? = null

                val adapter =
                    GoogleAiEdgeLiteRtAdapter(
                        closeDispatcher = Dispatchers.IO,
                        engineInitializer = { _, _ ->
                            val engineOrdinal = initCalls.incrementAndGet()
                            val engineClosed = AtomicBoolean(false)
                            object : LiteRtNativeEngine {
                                override fun isInitialized(): Boolean = !engineClosed.get()

                                override fun createConversation(): LiteRtNativeConversation =
                                    object : LiteRtNativeConversation {
                                        override fun sendMessageAsync(
                                            prompt: String,
                                            photoBytes: ByteArray?,
                                            audioBytes: ByteArray?,
                                            onChunk: (String) -> Unit,
                                            onDone: () -> Unit,
                                            onError: (Throwable) -> Unit,
                                        ) {
                                            lastPrompt = prompt
                                            when (sendCalls.incrementAndGet()) {
                                                1 -> {
                                                    onChunk("First ")
                                                    onChunk("response")
                                                    onDone()
                                                }
                                                2 -> {
                                                    onChunk("Cached response")
                                                    onDone()
                                                }
                                                3 -> {
                                                    onError(
                                                        IllegalArgumentException(
                                                            "INVALID_ARGUMENT: Failed to decode image.",
                                                        ),
                                                    )
                                                }
                                                4 -> {
                                                    onChunk("Recovered response")
                                                    onDone()
                                                }
                                                else -> {
                                                    onChunk("Coffee cup.")
                                                    onDone()
                                                }
                                            }
                                        }

                                        override fun benchmarkSnapshot(): LiteRtNativeBenchmarkSnapshot =
                                            LiteRtNativeBenchmarkSnapshot(
                                                initTimeSec = 1.4,
                                                ttftSec = 0.85,
                                                prefillTokensPerSec = 42.0,
                                                decodeTokensPerSec = 11.5,
                                            )

                                        override fun cancelProcess() = Unit

                                        override fun close() = Unit
                                    }

                                override fun close() {
                                    if (engineClosed.compareAndSet(false, true)) {
                                        if (engineOrdinal == 1) {
                                            firstEngineClosed.countDown()
                                        } else if (engineOrdinal == 2) {
                                            secondEngineClosed.countDown()
                                        }
                                    }
                                }
                            }
                        },
                    )

                // Ask 1 initializes engine and streams chunks.
                val streamedChunks = mutableListOf<String>()
                val firstOutput =
                    adapter.generateStreaming(
                        modelPath = modelFile.absolutePath,
                        prompt = "prompt-1",
                        photoBytes = null,
                        audioBytes = null,
                        askId = "ask-1",
                        onChunk = { streamedChunks.add(it) },
                    )
                assertEquals("First response", firstOutput)
                assertEquals(listOf("First ", "response"), streamedChunks)
                assertEquals(1, initCalls.get())

                // Ask 2 reuses the cached engine handle without re-initializing.
                val secondOutput =
                    adapter.generateStreaming(
                        modelPath = modelFile.absolutePath,
                        prompt = "prompt-2",
                        photoBytes = null,
                        audioBytes = null,
                        askId = "ask-2",
                        onChunk = {},
                    )
                assertEquals("Cached response", secondOutput)
                assertEquals(1, initCalls.get())

                // Ask 3 hits a native error -> rethrows AND automatically evicts & closes the cached engine slot.
                assertFailsWith<IllegalArgumentException> {
                    adapter.generateStreaming(
                        modelPath = modelFile.absolutePath,
                        prompt = "prompt-3-fail",
                        photoBytes = null,
                        audioBytes = null,
                        askId = "ask-3-fail",
                        onChunk = {},
                    )
                }
                assertTrue(
                    firstEngineClosed.await(5, TimeUnit.SECONDS),
                    "Failed Ask must automatically evict and close the cached engine slot",
                )

                // Ask 4 MUST stay open and cleanly re-initialize a fresh native engine.
                val recoveredOutput =
                    adapter.generateStreaming(
                        modelPath = modelFile.absolutePath,
                        prompt = "prompt-4-recover",
                        photoBytes = null,
                        audioBytes = null,
                        askId = "ask-4-recover",
                        onChunk = {},
                    )
                assertEquals("Recovered response", recoveredOutput)
                assertEquals(2, initCalls.get())

                // runBenchmark reuses the active engine, forwards caller-supplied prompt, and maps native snapshot.
                val sample =
                    adapter.runBenchmark(
                        modelPath = modelFile.absolutePath,
                        prompt = "Canonical prompt from KMP",
                        askId = "bench-1",
                    )
                assertEquals("Canonical prompt from KMP", lastPrompt)
                assertEquals("Coffee cup.", sample.outputText)
                assertEquals(1400L, sample.initTimeMs)
                assertEquals(850L, sample.ttftMs)
                assertEquals(42.0, sample.prefillTokensPerSec)
                assertEquals(11.5, sample.decodeTokensPerSec)
                assertTrue(sample.wallElapsedMs >= 1L)
                assertTrue(sample.ramUsedMb > 0)
                assertEquals(2, initCalls.get())

                // Explicit close() permanently shuts down the adapter and rejects subsequent Asks.
                adapter.close()
                assertTrue(
                    secondEngineClosed.await(5, TimeUnit.SECONDS),
                    "Explicit close() must release the cached native engine",
                )
                assertFailsWith<IllegalStateException> {
                    adapter.generateStreaming(
                        modelPath = modelFile.absolutePath,
                        prompt = "after-close",
                        photoBytes = null,
                        audioBytes = null,
                        askId = "ask-after-close",
                        onChunk = {},
                    )
                }
            }
        }

    @Test
    fun prewarmRethrowsCancellationExceptionAndCancelledAskIdsAreBoundedAndCloseCancelsScope() =
        withTempModelFile { modelFile ->
            runBlocking<Unit> {
                val adapter =
                    GoogleAiEdgeLiteRtAdapter(
                        closeDispatcher = Dispatchers.IO,
                        engineInitializer = { _, _ -> throw CancellationException("Prewarm cancelled") },
                    )
                assertFailsWith<CancellationException> {
                    adapter.prewarm(modelFile.absolutePath)
                }

                repeat(GoogleAiEdgeLiteRtAdapter.MAX_CANCELLED_ASK_IDS + 50) { idx ->
                    adapter.cancel("stale-ask-$idx")
                }
                assertTrue(
                    adapter.cancelledAskCount() <= GoogleAiEdgeLiteRtAdapter.MAX_CANCELLED_ASK_IDS,
                    "cancelledAskIds must remain bounded (got ${adapter.cancelledAskCount()})",
                )

                adapter.close()
                assertFalse(
                    adapter.isCloseScopeActive(),
                    "close() with zero active leases must cancel closeScope immediately",
                )
            }
        }

    @Test
    fun liteRtBackendPolicyRestoresGpuOnRealDevicesAndSkipsEmulatorsOnly() {
        assertEquals(4, LiteRtBackendPolicy.computeCpuThreadCount(availableCores = 8))
        assertEquals(4, LiteRtBackendPolicy.computeCpuThreadCount(availableCores = 6))
        assertEquals(2, LiteRtBackendPolicy.computeCpuThreadCount(availableCores = 4))
        assertEquals(2, LiteRtBackendPolicy.computeCpuThreadCount(availableCores = 2))

        // Vivo V2116 (MediaTek Helio G96 mt6781, Mali-G57 MC2) MUST attempt GPU first (ADR-0015)
        assertFalse(
            LiteRtBackendPolicy.shouldAvoidGpuBackend(
                hardware = "mt6781",
                socModel = "MT6781V/CD",
                board = "k6781v1_64",
            ),
        )
        assertFalse(
            LiteRtBackendPolicy.shouldAvoidGpuBackend(
                hardware = "mt6893",
                socModel = "Helio Mali-G57",
                board = "mali-g57",
            ),
        )
        // Flagship Qualcomm Adreno attempts GPU first
        assertFalse(
            LiteRtBackendPolicy.shouldAvoidGpuBackend(
                hardware = "qcom",
                socModel = "SM8650",
                board = "pineapple",
            ),
        )
        // Android emulators skip GPU cleanly to avoid broken virtual GPU delegates
        assertTrue(
            LiteRtBackendPolicy.shouldAvoidGpuBackend(
                hardware = "ranchu",
                socModel = "",
                board = "goldfish_arm64",
            ),
        )
        assertTrue(
            LiteRtBackendPolicy.shouldAvoidGpuBackend(
                hardware = "goldfish",
                socModel = "",
                board = "ranchu",
            ),
        )
        assertTrue(
            LiteRtBackendPolicy.shouldAvoidGpuBackend(
                hardware = "cutf_cvm",
                socModel = "",
                board = "vsoc_arm64",
            ),
        )
        assertTrue(
            LiteRtBackendPolicy.shouldAvoidGpuBackend(
                hardware = "generic",
                socModel = "",
                board = "generic",
                product = "sdk_gphone64_arm64",
            ),
        )
    }
}
