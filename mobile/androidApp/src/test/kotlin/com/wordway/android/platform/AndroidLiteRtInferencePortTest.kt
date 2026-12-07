package com.wordway.android.platform

import com.wordway.shared.contracts.ContractCodec
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.Level
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.engine.DemoOnDeviceInferencePort
import com.wordway.shared.core.engine.EngineAskEvent
import com.wordway.shared.core.engine.EngineAskRequest
import com.wordway.shared.core.engine.EngineFailure
import com.wordway.shared.core.engine.LocalEngine
import com.wordway.shared.core.engine.OnDeviceInferenceInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakeLiteRtRuntimeAdapter(
    private val onGenerate: suspend (
        modelFile: File,
        prompt: String,
        photoBytes: ByteArray?,
        askId: String,
    ) -> String = { _, _, _, _ ->
        error("FakeLiteRtRuntimeAdapter.onGenerate was not configured")
    },
    private val onCancel: (String) -> Unit = {},
) : LiteRtRuntimeAdapter {
    val generateCallCount = AtomicInteger(0)
    val closeCallCount = AtomicInteger(0)
    val cancelledAskIds = mutableListOf<String>()
    var lastModelFile: File? = null
    var lastPrompt: String? = null
    var lastPhotoBytes: ByteArray? = null
    var lastAudioBytes: ByteArray? = null
    var lastAskId: String? = null

    override suspend fun generate(
        modelFile: File,
        prompt: String,
        photoBytes: ByteArray?,
        askId: String,
        audioBytes: ByteArray?,
    ): String {
        generateCallCount.incrementAndGet()
        lastModelFile = modelFile
        lastPrompt = prompt
        lastPhotoBytes = photoBytes
        lastAudioBytes = audioBytes
        lastAskId = askId
        return onGenerate(modelFile, prompt, photoBytes, askId)
    }

    override fun cancel(askId: String) {
        cancelledAskIds.add(askId)
        onCancel(askId)
    }

    override fun close() {
        closeCallCount.incrementAndGet()
    }
}

class AndroidLiteRtInferencePortTest {
    private fun sampleInput(
        askId: String = "ask-1",
        questionText: String = "Cái này tiếng Anh gọi là gì?",
        effectivePhotoUri: String? = "demo://photos/cup.jpg",
        scenarioId: String? = null,
        targetLanguage: TargetLanguage = TargetLanguage.EN,
        level: Level = Level.A2,
    ): OnDeviceInferenceInput =
        OnDeviceInferenceInput(
            request =
                EngineAskRequest(
                    askId = askId,
                    idempotencyKey = "idem-$askId",
                    trackId = "track-en",
                    processingMode = ProcessingMode.OFFLINE,
                    nativeLanguage = LanguageCode.VI,
                    targetLanguage = targetLanguage,
                    level = level,
                    questionText = questionText,
                    photoUri = effectivePhotoUri,
                    scenarioId = scenarioId,
                ),
            effectivePhotoUri = effectivePhotoUri,
            followUpHistory = emptyList(),
        )

    private fun createTempModelFile(): File {
        val dir = Files.createTempDirectory("wordway-litert-test").toFile()
        dir.deleteOnExit()
        val modelFile = File(dir, "core-offline-v1.litertlm")
        modelFile.writeBytes("litertlm-mock-weights".toByteArray())
        modelFile.deleteOnExit()
        return modelFile
    }

    @Test
    fun missingModelFileFallsBackCleanlyToDemoPort() =
        runBlocking {
            val fakeAdapter = FakeLiteRtRuntimeAdapter()
            val port =
                AndroidLiteRtInferencePort(
                    modelFileProvider = { null },
                    runtimeAdapter = fakeAdapter,
                    fallbackPort = DemoOnDeviceInferencePort(),
                )

            val events = port.streamInference(sampleInput(askId = "ask-missing")).toList()

            assertEquals(0, fakeAdapter.generateCallCount.get())
            assertTrue(events.any { it is EngineAskEvent.Segment })
            val completed =
                assertIs<EngineAskEvent.ResponseCompleted>(events.first { it is EngineAskEvent.ResponseCompleted })
            assertEquals(ProcessingMode.OFFLINE, completed.response.processingMode)
            assertTrue(events.any { it is EngineAskEvent.CardCandidatesReady })

            port.close()
            assertEquals(1, fakeAdapter.closeCallCount.get())
        }

    @Test
    fun installedModelFileRunsRuntimeAdapterAndEmitsContractValidatedEvents() =
        runBlocking<Unit> {
            val modelFile = createTempModelFile()
            val gemmaJson =
                """
                {
                  "segments": [
                    {"seq": 0, "lang": "vi", "text": "Trong ảnh là một chiếc cốc sứ."},
                    {"seq": 1, "lang": "en", "text": "This is a ceramic mug."}
                  ],
                  "follow_up_suggestion": "Bạn muốn biết cách gọi các loại cốc khác không?",
                  "is_low_confidence": false,
                  "confidence": 0.93,
                  "card_candidates": [
                    {
                      "term": "ceramic mug",
                      "canonical_term": "ceramic mug",
                      "part_of_speech": "noun",
                      "sense": "cốc sứ có quai cầm",
                      "phonetic": "/səˈræm.ɪk mʌɡ/",
                      "example": {
                        "target": "I drink hot coffee from a ceramic mug.",
                        "native": "Tôi uống cà phê nóng từ một chiếc cốc sứ."
                      },
                      "topic": "Food & Drink",
                      "difficulty": "A2",
                      "confidence": 0.92
                    }
                  ]
                }
                """.trimIndent()
            val fakeAdapter =
                FakeLiteRtRuntimeAdapter(
                    onGenerate = { _, _, _, _ -> gemmaJson },
                )
            val port =
                AndroidLiteRtInferencePort(
                    modelFileProvider = { modelFile },
                    runtimeAdapter = fakeAdapter,
                    fallbackPort = DemoOnDeviceInferencePort(),
                )

            val events = port.streamInference(sampleInput(askId = "ask-gemma")).toList()

            assertEquals(1, fakeAdapter.generateCallCount.get())
            assertEquals(modelFile, fakeAdapter.lastModelFile)
            assertEquals("ask-gemma", fakeAdapter.lastAskId)
            assertTrue(fakeAdapter.lastPrompt.orEmpty().contains("Cái này tiếng Anh gọi là gì?"))

            val segments = events.filterIsInstance<EngineAskEvent.Segment>()
            assertEquals(2, segments.size)
            assertEquals(LanguageCode.VI, segments[0].segment.lang)
            assertEquals(LanguageCode.EN, segments[1].segment.lang)

            val completed = assertIs<EngineAskEvent.ResponseCompleted>(events[2])
            assertEquals(ProcessingMode.OFFLINE, completed.response.processingMode)
            assertEquals("gemma-4-e2b-litert-lm", completed.response.modelVersion)
            assertEquals("ask-gemma", completed.response.askId)
            val roundTrippedResponse = ContractCodec.decodeResponse(ContractCodec.encodeResponse(completed.response))
            assertEquals(completed.response, roundTrippedResponse)

            val candidatesReady = assertIs<EngineAskEvent.CardCandidatesReady>(events[3])
            assertEquals(1, candidatesReady.candidates.size)
            val candidate = candidatesReady.candidates.first()
            assertEquals("ceramic mug", candidate.term)
            assertNotNull(ContractCodec.decodeCardCandidate(ContractCodec.encodeCardCandidate(candidate)))
        }

    @Test
    fun forwardsRealLocalPhotoBytesAndSkipsDemoUrisAndScenarioTurns() =
        runBlocking<Unit> {
            val modelFile = createTempModelFile()
            val photoFile = File(modelFile.parentFile, "captured-coffee.jpg")
            val expectedBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x11, 0x22)
            photoFile.writeBytes(expectedBytes)
            photoFile.deleteOnExit()

            val minimalJson =
                """
                {
                  "segments": [{"seq": 0, "lang": "vi", "text": "Đây là ly cà phê."}],
                  "is_low_confidence": false,
                  "confidence": 0.9,
                  "card_candidates": []
                }
                """.trimIndent()
            val fakeAdapter = FakeLiteRtRuntimeAdapter(onGenerate = { _, _, _, _ -> minimalJson })
            val port =
                AndroidLiteRtInferencePort(
                    modelFileProvider = { modelFile },
                    runtimeAdapter = fakeAdapter,
                    fallbackPort = DemoOnDeviceInferencePort(),
                )

            // 1. Real file:// URI forwards exact photo bytes
            port
                .streamInference(
                    sampleInput(
                        askId = "ask-real-photo",
                        effectivePhotoUri = photoFile.toURI().toString(),
                    ),
                ).toList()
            assertContentEquals(expectedBytes, fakeAdapter.lastPhotoBytes)

            // 2. demo:// URI passes null photo bytes
            port
                .streamInference(
                    sampleInput(
                        askId = "ask-demo-photo",
                        effectivePhotoUri = "demo://photos/cup.jpg",
                    ),
                ).toList()
            assertNull(fakeAdapter.lastPhotoBytes)

            // 3. Scenario turn (even if photo URI is accidentally present) passes null photo bytes
            port
                .streamInference(
                    sampleInput(
                        askId = "ask-scenario",
                        effectivePhotoUri = photoFile.toURI().toString(),
                        scenarioId = "cafe-order",
                    ),
                ).toList()
            assertNull(fakeAdapter.lastPhotoBytes)
        }

    @Test
    fun cancelBeforeAndDuringInferenceEmitsCancelledFailure() =
        runBlocking<Unit> {
            val modelFile = createTempModelFile()

            // Case A: cancelled before streamInference begins
            val preCancelAdapter = FakeLiteRtRuntimeAdapter()
            val preCancelPort =
                AndroidLiteRtInferencePort(
                    modelFileProvider = { modelFile },
                    runtimeAdapter = preCancelAdapter,
                    fallbackPort = DemoOnDeviceInferencePort(),
                )
            preCancelPort.cancel("ask-pre-cancel")
            val preEvents = preCancelPort.streamInference(sampleInput(askId = "ask-pre-cancel")).toList()
            assertEquals(0, preCancelAdapter.generateCallCount.get())
            assertEquals(1, preEvents.size)
            val preFailed = assertIs<EngineAskEvent.Failed>(preEvents.single())
            assertEquals("ask-pre-cancel", preFailed.askId)
            assertIs<EngineFailure.Cancelled>(preFailed.failure)

            // Case B: cancelled while runtimeAdapter.generate is in-flight
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<String>()
            val inFlightAdapter =
                FakeLiteRtRuntimeAdapter(
                    onGenerate = { _, _, _, _ ->
                        started.complete(Unit)
                        gate.await()
                    },
                )
            val inFlightPort =
                AndroidLiteRtInferencePort(
                    modelFileProvider = { modelFile },
                    runtimeAdapter = inFlightAdapter,
                    fallbackPort = DemoOnDeviceInferencePort(),
                )

            val collected = async { inFlightPort.streamInference(sampleInput(askId = "ask-mid-cancel")).toList() }
            started.await()
            inFlightPort.cancel("ask-mid-cancel")

            val midEvents = collected.await()
            assertTrue("ask-mid-cancel" in inFlightAdapter.cancelledAskIds)
            assertEquals(1, midEvents.size)
            val midFailed = assertIs<EngineAskEvent.Failed>(midEvents.single())
            assertEquals("ask-mid-cancel", midFailed.askId)
            assertIs<EngineFailure.Cancelled>(midFailed.failure)
        }

    @Test
    fun runtimeOomAndJniLinkErrorsCloseAdapterAndFallBackToDemoWithoutThrowing() =
        runBlocking<Unit> {
            val modelFile = createTempModelFile()
            val failures =
                listOf<Throwable>(
                    OutOfMemoryError("Simulated Tier-C native allocation OOM"),
                    UnsatisfiedLinkError("Simulated missing liblitertlm_jni.so on JVM"),
                    IllegalStateException("Simulated LiteRT delegate failure"),
                )

            for ((index, failure) in failures.withIndex()) {
                val logged = mutableListOf<Throwable>()
                val fakeAdapter =
                    FakeLiteRtRuntimeAdapter(
                        onGenerate = { _, _, _, _ -> throw failure },
                    )
                val port =
                    AndroidLiteRtInferencePort(
                        modelFileProvider = { modelFile },
                        runtimeAdapter = fakeAdapter,
                        fallbackPort = DemoOnDeviceInferencePort(),
                        onRuntimeFallback = { logged.add(it) },
                    )

                val events = port.streamInference(sampleInput(askId = "ask-err-$index")).toList()

                assertEquals(1, fakeAdapter.generateCallCount.get())
                assertEquals(1, fakeAdapter.closeCallCount.get(), "Failed adapter must be closed safely")
                assertEquals(1, logged.size)
                assertEquals(failure::class, logged.single()::class)
                assertEquals(failure.message, logged.single().message)
                assertTrue(events.any { it is EngineAskEvent.Segment })
                val completed =
                    assertIs<EngineAskEvent.ResponseCompleted>(
                        events.first { it is EngineAskEvent.ResponseCompleted },
                    )
                assertEquals(ProcessingMode.OFFLINE, completed.response.processingMode)
                assertTrue(events.any { it is EngineAskEvent.CardCandidatesReady })
            }
        }

    @Test
    fun zeroRestartHotSwitchActivatesLiteRtImmediatelyAfterPackDownloadFinishes() =
        runBlocking<Unit> {
            val dir = Files.createTempDirectory("wordway-litert-hotswitch").toFile()
            dir.deleteOnExit()
            val modelFile = File(dir, "core-offline-v1.litertlm")
            modelFile.deleteOnExit()

            val gemmaJson =
                """
                {
                  "segments": [
                    {"seq": 0, "lang": "vi", "text": "Từ điển offline đã sẵn sàng."},
                    {"seq": 1, "lang": "en", "text": "Offline model active."}
                  ],
                  "is_low_confidence": false,
                  "confidence": 0.95,
                  "card_candidates": []
                }
                """.trimIndent()
            val fakeAdapter = FakeLiteRtRuntimeAdapter(onGenerate = { _, _, _, _ -> gemmaJson })
            val port =
                AndroidLiteRtInferencePort(
                    modelFileProvider = { modelFile.takeIf { it.isFile && it.length() > 0L } },
                    runtimeAdapter = fakeAdapter,
                    fallbackPort = DemoOnDeviceInferencePort(),
                )
            val localEngine =
                LocalEngine(
                    inferencePort = port,
                    isCorePackReady = { modelFile.isFile && modelFile.length() > 0L },
                    allowDemoFallback = true,
                )

            // Ask 1: pack not on disk yet -> demo fallback
            val beforeEvents =
                localEngine
                    .streamAsk(sampleInput(askId = "ask-before").request)
                    .toList()
            val beforeResp =
                assertIs<EngineAskEvent.ResponseCompleted>(
                    beforeEvents.first { it is EngineAskEvent.ResponseCompleted },
                )
            assertEquals(0, fakeAdapter.generateCallCount.get())
            assertTrue(beforeResp.response.modelVersion != AndroidLiteRtInferencePort.DEFAULT_MODEL_VERSION)

            // Simulate downloader finishing core-offline-v1.litertlm atomically
            modelFile.writeBytes("gemma-4-e2b-weights".toByteArray())

            // Ask 2: same LocalEngine instance immediately uses Gemma 4 LiteRT-LM without restart
            val afterEvents =
                localEngine
                    .streamAsk(sampleInput(askId = "ask-after").request)
                    .toList()
            val afterResp =
                assertIs<EngineAskEvent.ResponseCompleted>(
                    afterEvents.first { it is EngineAskEvent.ResponseCompleted },
                )
            assertEquals(1, fakeAdapter.generateCallCount.get())
            assertEquals("gemma-4-e2b-litert-lm", afterResp.response.modelVersion)
            assertEquals(ProcessingMode.OFFLINE, afterResp.response.processingMode)
        }

    @Test
    fun concurrentCloseWhileInferenceInFlightDoesNotBlockOrCrash() =
        runBlocking<Unit> {
            val modelFile = createTempModelFile()
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<String>()
            val fakeAdapter =
                FakeLiteRtRuntimeAdapter(
                    onGenerate = { _, _, _, _ ->
                        started.complete(Unit)
                        gate.await()
                    },
                )
            val port =
                AndroidLiteRtInferencePort(
                    modelFileProvider = { modelFile },
                    runtimeAdapter = fakeAdapter,
                    fallbackPort = DemoOnDeviceInferencePort(),
                )

            val collected = async { port.streamInference(sampleInput(askId = "ask-close-inflight")).toList() }
            started.await()

            val startNs = System.nanoTime()
            port.close()
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertTrue(elapsedMs < 250L, "port.close() must return non-blocking (took ${elapsedMs}ms)")

            val events = collected.await()
            assertEquals(1, fakeAdapter.closeCallCount.get())
            assertEquals(1, events.size)
            val failed = assertIs<EngineAskEvent.Failed>(events.single())
            assertIs<EngineFailure.Cancelled>(failed.failure)
        }

    @Test
    fun googleAiEdgeAdapterCloseIsNonBlockingDuringSlowInitializeAndDefersEngineCloseUntilInFlightDrains() =
        runBlocking<Unit> {
            val modelFile = createTempModelFile()

            // Case 1: close() called while engine.initialize() is blocked -> must NOT block caller thread!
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
                        slowAdapter.generate(
                            modelFile = modelFile,
                            prompt = "hello",
                            photoBytes = null,
                            askId = "ask-slow-init",
                        )
                    }
                }
            assertTrue(initEntered.await(5, TimeUnit.SECONDS), "Initializer should start")

            val closeStartNs = System.nanoTime()
            slowAdapter.close()
            val closeElapsedMs = (System.nanoTime() - closeStartNs) / 1_000_000L
            assertTrue(
                closeElapsedMs < 200L,
                "GoogleAiEdgeLiteRtAdapter.close() must NOT block on engine.initialize() (took ${closeElapsedMs}ms)",
            )

            releaseInit.countDown()
            val initResult = initJob.await()
            assertTrue(initResult.isFailure, "Closed adapter must reject post-init generation")
            assertTrue(
                slowEngineClosed.await(5, TimeUnit.SECONDS),
                "Initialized native engine must still be closed once slow init returns",
            )

            // Case 2: close() called while sendMessageAsync() is in-flight -> engine.close() MUST wait
            // until conversation completes & conversation.close() finishes (no native use-after-free!).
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
                        inFlightAdapter.generate(
                            modelFile = modelFile,
                            prompt = "hello",
                            photoBytes = null,
                            askId = "ask-inflight-drain",
                        )
                    }
                }
            assertTrue(sendStarted.await(5, TimeUnit.SECONDS))

            val t0 = System.nanoTime()
            inFlightAdapter.close()
            val closeMs = (System.nanoTime() - t0) / 1_000_000L
            assertTrue(closeMs < 200L, "close() during in-flight generation must be non-blocking")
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

    @Test
    fun emitsRuntimeFallbackNoticeOnOomAndInitFailureAndClearsOnDismissOrMissingPack() =
        runBlocking<Unit> {
            val modelFile = createTempModelFile()

            // Missing model pack falls back to demo WITHOUT emitting a runtime-error fallback notice.
            val missingPackPort =
                AndroidLiteRtInferencePort(
                    modelFileProvider = { null },
                    runtimeAdapter = FakeLiteRtRuntimeAdapter(),
                    fallbackPort = DemoOnDeviceInferencePort(),
                )
            assertNull(missingPackPort.runtimeFallbackNotice.value)
            missingPackPort.streamInference(sampleInput(askId = "ask-no-pack")).toList()
            assertNull(missingPackPort.runtimeFallbackNotice.value)

            // Installed pack hitting OOM emits concise Vietnamese RAM fallback notice.
            val oomPort =
                AndroidLiteRtInferencePort(
                    modelFileProvider = { modelFile },
                    runtimeAdapter =
                        FakeLiteRtRuntimeAdapter(
                            onGenerate = { _, _, _, _ -> throw OutOfMemoryError("Not enough RAM") },
                        ),
                    fallbackPort = DemoOnDeviceInferencePort(),
                    onRuntimeFallback = {},
                )
            oomPort.streamInference(sampleInput(askId = "ask-oom-notice")).toList()
            assertEquals(AndroidLiteRtInferencePort.OOM_FALLBACK_NOTICE_VI, oomPort.runtimeFallbackNotice.value)
            assertTrue(
                oomPort.runtimeFallbackNotice.value
                    .orEmpty()
                    .contains("RAM"),
            )
            assertTrue(
                oomPort.runtimeFallbackNotice.value
                    .orEmpty()
                    .contains("Gemma 4"),
            )

            oomPort.dismissRuntimeFallbackNotice()
            assertNull(oomPort.runtimeFallbackNotice.value)

            // Installed pack hitting generic init failure emits concise Vietnamese fallback notice.
            val initErrPort =
                AndroidLiteRtInferencePort(
                    modelFileProvider = { modelFile },
                    runtimeAdapter =
                        FakeLiteRtRuntimeAdapter(
                            onGenerate = { _, _, _, _ -> throw IllegalStateException("Delegate init failed") },
                        ),
                    fallbackPort = DemoOnDeviceInferencePort(),
                    onRuntimeFallback = {},
                )
            initErrPort.streamInference(sampleInput(askId = "ask-init-notice")).toList()
            assertEquals(
                AndroidLiteRtInferencePort.RUNTIME_UNAVAILABLE_FALLBACK_NOTICE_VI,
                initErrPort.runtimeFallbackNotice.value,
            )
        }

    @Test
    fun transcodesWebpPhotosToJpegBeforePassingToLiteRtAndDropsCorruptNonImageBytes() =
        runBlocking<Unit> {
            val modelFile = createTempModelFile()
            val webpPhotoFile = File(modelFile.parentFile, "captured-mug.webp")
            // Valid RIFF....WEBP header (rejected by LiteRT-LM native stb_image unless transcoded)
            val webpBytes =
                byteArrayOf(
                    'R'.code.toByte(),
                    'I'.code.toByte(),
                    'F'.code.toByte(),
                    'F'.code.toByte(),
                    0x10,
                    0x00,
                    0x00,
                    0x00,
                    'W'.code.toByte(),
                    'E'.code.toByte(),
                    'B'.code.toByte(),
                    'P'.code.toByte(),
                    'V'.code.toByte(),
                    'P'.code.toByte(),
                    '8'.code.toByte(),
                    ' '.code.toByte(),
                )
            webpPhotoFile.writeBytes(webpBytes)
            webpPhotoFile.deleteOnExit()

            val transcodedJpeg =
                byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, 0x4A, 0x46)
            val encoderInputs = mutableListOf<ByteArray>()
            val minimalJson =
                """
                {
                  "segments": [{"seq": 0, "lang": "vi", "text": "Đây là chiếc cốc."}],
                  "is_low_confidence": false,
                  "confidence": 0.91,
                  "card_candidates": []
                }
                """.trimIndent()
            val fakeAdapter = FakeLiteRtRuntimeAdapter(onGenerate = { _, _, _, _ -> minimalJson })
            val port =
                AndroidLiteRtInferencePort(
                    modelFileProvider = { modelFile },
                    runtimeAdapter = fakeAdapter,
                    fallbackPort = DemoOnDeviceInferencePort(),
                    photoNormalizer = { raw ->
                        encoderInputs.add(raw)
                        if (raw.contentEquals(webpBytes)) transcodedJpeg else null
                    },
                )

            port
                .streamInference(
                    sampleInput(
                        askId = "ask-webp-transcode",
                        effectivePhotoUri = webpPhotoFile.toURI().toString(),
                    ),
                ).toList()

            assertEquals(1, encoderInputs.size, "WebP bytes must be passed through photoNormalizer")
            assertContentEquals(transcodedJpeg, fakeAdapter.lastPhotoBytes)

            // Unrecognized/corrupt bytes that cannot be transcoded must drop to null rather than crashing stb_image
            val corruptFile = File(modelFile.parentFile, "corrupt.bin")
            corruptFile.writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04))
            corruptFile.deleteOnExit()

            port
                .streamInference(
                    sampleInput(
                        askId = "ask-corrupt-photo",
                        effectivePhotoUri = corruptFile.toURI().toString(),
                    ),
                ).toList()
            assertNull(fakeAdapter.lastPhotoBytes)
        }

    @Test
    fun adapterRemainsReusableAfterPerRequestInferenceFailureAndOnlyPermanentlyClosesOnPortClose() =
        runBlocking<Unit> {
            val modelFile = createTempModelFile()
            val initCalls = AtomicInteger(0)
            val engineCloses = AtomicInteger(0)
            val sendCalls = AtomicInteger(0)

            val successJson =
                """
                {
                  "segments": [
                    {"seq": 0, "lang": "vi", "text": "Đây là cuốn sách."},
                    {"seq": 1, "lang": "en", "text": "This is a book."}
                  ],
                  "is_low_confidence": false,
                  "confidence": 0.94,
                  "card_candidates": []
                }
                """.trimIndent()

            val realAdapter =
                GoogleAiEdgeLiteRtAdapter(
                    closeDispatcher = Dispatchers.IO,
                    engineInitializer = { _, _ ->
                        initCalls.incrementAndGet()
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
                                        if (sendCalls.incrementAndGet() == 1) {
                                            onError(
                                                IllegalArgumentException(
                                                    "INVALID_ARGUMENT: Failed to decode image. Reason: unknown image type",
                                                ),
                                            )
                                        } else {
                                            onChunk(successJson)
                                            onDone()
                                        }
                                    }

                                    override fun cancelProcess() = Unit

                                    override fun close() = Unit
                                }

                            override fun close() {
                                if (engineClosed.compareAndSet(false, true)) {
                                    engineCloses.incrementAndGet()
                                }
                            }
                        }
                    },
                )

            val port =
                AndroidLiteRtInferencePort(
                    modelFileProvider = { modelFile },
                    runtimeAdapter = realAdapter,
                    fallbackPort = DemoOnDeviceInferencePort(),
                    onRuntimeFallback = {},
                )

            // Ask 1 fails inside LiteRT native conversation -> falls back to demo safely
            val firstEvents = port.streamInference(sampleInput(askId = "ask-fail-once")).toList()
            val firstCompleted =
                assertIs<EngineAskEvent.ResponseCompleted>(
                    firstEvents.first { it is EngineAskEvent.ResponseCompleted },
                )
            assertTrue(firstCompleted.response.modelVersion != AndroidLiteRtInferencePort.DEFAULT_MODEL_VERSION)
            assertNotNull(port.runtimeFallbackNotice.value)

            // Ask 2 MUST still run Gemma 4 LiteRT-LM (must NOT fail with "LiteRT adapter is closed"!)
            val secondEvents = port.streamInference(sampleInput(askId = "ask-recover")).toList()
            val secondCompleted =
                assertIs<EngineAskEvent.ResponseCompleted>(
                    secondEvents.first { it is EngineAskEvent.ResponseCompleted },
                )
            assertEquals(AndroidLiteRtInferencePort.DEFAULT_MODEL_VERSION, secondCompleted.response.modelVersion)
            assertNull(port.runtimeFallbackNotice.value)
            assertEquals(2, sendCalls.get())

            // Explicit port.close() (MainActivity.onDestroy) permanently shuts down the adapter
            port.close()
            assertTrue(
                runCatching {
                    realAdapter.generate(modelFile, "after-close", null, "ask-after-close")
                }.isFailure,
            )
        }

    @Test
    fun forwardsAudioBytesOnlyWhenTranscriptBlankAndRunsNativeBenchmarkSnapshot() =
        runBlocking<Unit> {
            val modelFile = createTempModelFile()
            val wavFile = File(modelFile.parentFile, "spoken-question.wav")
            val wavBytes =
                byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(), 0x24, 0x00)
            wavFile.writeBytes(wavBytes)
            wavFile.deleteOnExit()

            val minimalJson =
                """
                {
                  "segments": [{"seq": 0, "lang": "vi", "text": "Đây là quả bóng."}],
                  "is_low_confidence": false,
                  "confidence": 0.9,
                  "card_candidates": []
                }
                """.trimIndent()
            val fakeAdapter = FakeLiteRtRuntimeAdapter(onGenerate = { _, _, _, _ -> minimalJson })
            val port =
                AndroidLiteRtInferencePort(
                    modelFileProvider = { modelFile },
                    runtimeAdapter = fakeAdapter,
                    fallbackPort = DemoOnDeviceInferencePort(),
                )

            // 1. OS ASR produced a transcript -> audioBytes is NOT sent redundantly
            val withTranscript =
                sampleInput(askId = "ask-with-asr", questionText = "Cái này là gì?").let {
                    it.copy(request = it.request.copy(audioUri = wavFile.toURI().toString()))
                }
            port.streamInference(withTranscript).toList()
            assertNull(fakeAdapter.lastAudioBytes)

            // 2. OS ASR unavailable (questionText == null) -> WAV bytes forwarded via Content.AudioBytes (ADR-0007)
            val audioFallback =
                sampleInput(askId = "ask-audio-fallback", questionText = "").let {
                    it.copy(request = it.request.copy(questionText = null, audioUri = wavFile.toURI().toString()))
                }
            port.streamInference(audioFallback).toList()
            assertContentEquals(wavBytes, fakeAdapter.lastAudioBytes)

            // 3. Benchmark runner returns structured metrics from LiteRtNativeConversation.benchmarkSnapshot()
            val benchmarkAdapter =
                GoogleAiEdgeLiteRtAdapter(
                    closeDispatcher = Dispatchers.IO,
                    engineInitializer = { _, _ ->
                        object : LiteRtNativeEngine {
                            override fun isInitialized(): Boolean = true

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
                                        onChunk("Coffee cup.")
                                        onDone()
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

                            override fun close() = Unit
                        }
                    },
                )
            val metrics = benchmarkAdapter.runBenchmark(modelFile, "core-offline-v1")
            assertEquals("core-offline-v1", metrics.packId)
            assertEquals(1400L, metrics.initTimeMs)
            assertEquals(850L, metrics.ttftMs)
            assertEquals(42.0, metrics.prefillTokensPerSec)
            assertEquals(11.5, metrics.decodeTokensPerSec)
            assertTrue(metrics.ramUsedMb > 0)
            benchmarkAdapter.close()
        }

    @Test
    fun failClosedWhenAllowDemoFallbackIsFalseEmitsFailuresInsteadOfDemo() =
        runBlocking<Unit> {
            val missingModelPort =
                AndroidLiteRtInferencePort(
                    modelFileProvider = { null },
                    runtimeAdapter = FakeLiteRtRuntimeAdapter(),
                    allowDemoFallback = false,
                )
            val missingEvents = missingModelPort.streamInference(sampleInput(askId = "ask-missing")).toList()
            val missingFailed = assertIs<EngineAskEvent.Failed>(missingEvents.single())
            assertIs<EngineFailure.ModelUnavailable>(missingFailed.failure)

            val modelFile = createTempModelFile()
            val crashingPort =
                AndroidLiteRtInferencePort(
                    modelFileProvider = { modelFile },
                    runtimeAdapter =
                        FakeLiteRtRuntimeAdapter(
                            onGenerate = { _, _, _, _ -> error("Simulated native crash") },
                        ),
                    allowDemoFallback = false,
                )
            val crashEvents = crashingPort.streamInference(sampleInput(askId = "ask-crash")).toList()
            val crashFailed = assertIs<EngineAskEvent.Failed>(crashEvents.single())
            assertIs<EngineFailure.InvalidRequest>(crashFailed.failure)
        }

    @Test
    fun streamsEventsBeforeOnDoneAndDownscalesOversizedJpegForVision() =
        runBlocking<Unit> {
            val modelFile = createTempModelFile()
            val sawEventBeforeDone = AtomicBoolean(false)
            val allowDoneLatch = CountDownLatch(1)
            val receivedPreDoneCount = AtomicInteger(0)

            val streamingAdapter =
                GoogleAiEdgeLiteRtAdapter(
                    closeDispatcher = Dispatchers.IO,
                    engineInitializer = { _, _ ->
                        object : LiteRtNativeEngine {
                            override fun isInitialized(): Boolean = true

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
                                        Thread {
                                            onChunk("OBJ: coffee mug | cốc cà phê | /ˈkɒf.i mʌɡ/\n")
                                            onChunk("VI: Đây là ")
                                            onChunk("cốc cà phê nóng.\n")
                                            onChunk("EN: coffee mug\n")
                                            // Wait up to 400ms to prove downstream received live events BEFORE onDone()
                                            allowDoneLatch.await(400, TimeUnit.MILLISECONDS)
                                            onChunk(
                                                "CARD: noun | Đồ uống | A1 | I love this coffee mug. | Tôi thích chiếc cốc cà phê này.\n",
                                            )
                                            onChunk("NEXT: Bạn muốn học thêm từ nào?\n")
                                            onDone()
                                        }.start()
                                    }

                                    override fun cancelProcess() = Unit

                                    override fun close() = Unit
                                }

                            override fun close() = Unit
                        }
                    },
                )

            val normalizerCalled = AtomicBoolean(false)
            val oversizedPhotoFile = File(modelFile.parentFile, "oversized-960.jpg")
            // Valid JPEG header + payload > 0 simulating a 960x960 cropped JPEG on disk
            val oversizedJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
            oversizedPhotoFile.writeBytes(oversizedJpeg)
            oversizedPhotoFile.deleteOnExit()
            val downscaledJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 9, 9)

            val port =
                AndroidLiteRtInferencePort(
                    modelFileProvider = { modelFile },
                    runtimeAdapter = streamingAdapter,
                    photoNormalizer = { bytes ->
                        normalizerCalled.set(true)
                        if (bytes.contentEquals(oversizedJpeg)) downscaledJpeg else bytes
                    },
                    allowDemoFallback = false,
                )

            val events = mutableListOf<EngineAskEvent>()
            port
                .streamInference(
                    sampleInput(
                        askId = "ask-live-stream",
                        effectivePhotoUri = oversizedPhotoFile.toURI().toString(),
                    ),
                ).collect { event ->
                    events.add(event)
                    if (allowDoneLatch.count > 0L) {
                        sawEventBeforeDone.set(true)
                        receivedPreDoneCount.incrementAndGet()
                        allowDoneLatch.countDown()
                    }
                }

            streamingAdapter.close()

            assertTrue(
                sawEventBeforeDone.get(),
                "Expected real-time streaming events BEFORE LiteRT onDone(), but 0 events arrived before completion",
            )
            assertTrue(
                normalizerCalled.get(),
                "Expected vision photo normalizer/downscaler to run on JPEG photos instead of bypassing resizing",
            )
            assertIs<EngineAskEvent.ObjectDetected>(events.first())
            assertTrue(events.any { it is EngineAskEvent.TextDelta })
            assertTrue(events.any { it is EngineAskEvent.Segment })
            assertTrue(events.any { it is EngineAskEvent.ResponseCompleted })
            val cardsReady = assertIs<EngineAskEvent.CardCandidatesReady>(events.last())
            assertEquals("coffee mug", cardsReady.candidates.single().canonicalTerm)
        }
}
