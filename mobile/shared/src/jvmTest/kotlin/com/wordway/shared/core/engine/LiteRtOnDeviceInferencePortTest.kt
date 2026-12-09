package com.wordway.shared.core.engine

import com.wordway.shared.core.FakeClock
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.Level
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.ask.ThinkingStage
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LiteRtOnDeviceInferencePortTest {
    private val validJpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x01, 0x02)
    private val validPngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00)
    private val validBmpBytes = byteArrayOf(0x42, 0x4D, 0x00, 0x01)
    private val unsupportedWebpBytes =
        byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x00, 0x00, 0x00, 0x00, 0x57, 0x45, 0x42, 0x50)
    private val fakeWavBytes = byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x24, 0x00, 0x00, 0x00, 0x57, 0x41, 0x56, 0x45)

    private fun sampleInput(
        askId: String = "ask-litert-1",
        questionText: String? = "Cái này là gì?",
        photoUri: String? = "file:///photos/mug.jpg",
        audioUri: String? = null,
        scenarioId: String? = null,
        batterySaver: Boolean = false,
    ): OnDeviceInferenceInput =
        OnDeviceInferenceInput(
            request =
                EngineAskRequest(
                    askId = askId,
                    idempotencyKey = "idem-$askId",
                    trackId = "track-en",
                    processingMode = ProcessingMode.OFFLINE,
                    nativeLanguage = LanguageCode.VI,
                    targetLanguage = TargetLanguage.EN,
                    level = Level.A2,
                    questionText = questionText,
                    audioUri = audioUri,
                    photoUri = photoUri,
                    scenarioId = scenarioId,
                    batterySaver = batterySaver,
                ),
            effectivePhotoUri = photoUri,
            followUpHistory = emptyList(),
        )

    private class FakeNativeLiteRtRuntimePort(
        private val onGenerate: suspend (
            modelPath: String,
            prompt: String,
            photoBytes: ByteArray?,
            audioBytes: ByteArray?,
            askId: String,
            onChunk: (String) -> Unit,
        ) -> String = { _, _, _, _, _, _ -> "" },
        private val onBenchmark: suspend (
            modelPath: String,
            prompt: String,
            askId: String,
        ) -> NativeBenchmarkSample? = { _, _, _ -> null },
    ) : NativeLiteRtRuntimePort {
        val prewarmedPaths = mutableListOf<String>()
        val cancelledIds = mutableListOf<String>()
        var closedCount = 0
        var lastModelPath: String? = null
        var lastPrompt: String? = null
        var lastPhotoBytes: ByteArray? = null
        var lastAudioBytes: ByteArray? = null

        override suspend fun prewarm(modelPath: String) {
            prewarmedPaths.add(modelPath)
        }

        override suspend fun generateStreaming(
            modelPath: String,
            prompt: String,
            photoBytes: ByteArray?,
            audioBytes: ByteArray?,
            askId: String,
            onChunk: (String) -> Unit,
        ): String {
            lastModelPath = modelPath
            lastPrompt = prompt
            lastPhotoBytes = photoBytes
            lastAudioBytes = audioBytes
            return onGenerate(modelPath, prompt, photoBytes, audioBytes, askId, onChunk)
        }

        override suspend fun runBenchmark(
            modelPath: String,
            prompt: String,
            askId: String,
        ): NativeBenchmarkSample? {
            lastModelPath = modelPath
            lastPrompt = prompt
            return onBenchmark(modelPath, prompt, askId)
        }

        override fun cancel(askId: String) {
            cancelledIds.add(askId)
        }

        override fun close() {
            closedCount++
        }
    }

    @Test
    fun enforcesBatterySaver384vs448PxVisionSizingAndMagicByteValidation() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val observedMaxEdges = mutableListOf<Int>()
            val observedQualities = mutableListOf<Int>()
            val fakeRuntime =
                FakeNativeLiteRtRuntimePort(
                    onGenerate = { _, _, _, _, _, onChunk ->
                        val tagged =
                            "OBJ: mug | cốc sứ | /mʌɡ/\n" +
                                "VI: Đây là cốc sứ.\n" +
                                "EN: mug — A ceramic mug.\n" +
                                "CARD: noun | Đồ dùng | A1 | A ceramic mug. | Một chiếc cốc sứ.\n"
                        onChunk(tagged)
                        tagged
                    },
                )
            val resizer =
                ImageResizerPort { _, maxLongEdgePx, jpegQuality ->
                    observedMaxEdges.add(maxLongEdgePx)
                    observedQualities.add(jpegQuality)
                    validJpegBytes
                }

            val port =
                LiteRtOnDeviceInferencePort(
                    modelPathProvider = { "/models/gemma4.litertlm" },
                    nativeRuntime = fakeRuntime,
                    imageResizer = resizer,
                    localMediaLoader = { uri ->
                        when {
                            uri.endsWith(".webp") -> unsupportedWebpBytes
                            else -> validPngBytes
                        }
                    },
                    ioDispatcher = dispatcher,
                )

            // 1. Standard mode -> 448 px, JPEG quality 80
            val stdEvents = port.streamInference(sampleInput(askId = "ask-std", batterySaver = false)).toList()
            assertTrue(stdEvents.any { it is EngineAskEvent.ResponseCompleted })
            assertEquals(listOf(448), observedMaxEdges)
            assertEquals(listOf(80), observedQualities)
            assertContentEquals(validJpegBytes, fakeRuntime.lastPhotoBytes)

            // 2. BatterySaver -> 384 px, JPEG quality 80 (fixes Android 448 px drift!)
            port.streamInference(sampleInput(askId = "ask-bs", batterySaver = true)).toList()
            assertEquals(listOf(448, 384), observedMaxEdges)

            // 3. Unsupported WebP where resizer fails (returns null) -> dropped (null) instead of crashing native stb_image
            val failingResizerPort =
                LiteRtOnDeviceInferencePort(
                    modelPathProvider = { "/models/gemma4.litertlm" },
                    nativeRuntime = fakeRuntime,
                    imageResizer = ImageResizerPort { _, _, _ -> null },
                    localMediaLoader = { unsupportedWebpBytes },
                    ioDispatcher = dispatcher,
                )
            failingResizerPort.streamInference(sampleInput(askId = "ask-webp", photoUri = "file:///a.webp")).toList()
            assertNull(fakeRuntime.lastPhotoBytes)

            // 4. Scenario turns and demo:// URIs skip photo loading completely
            port.streamInference(sampleInput(askId = "ask-demo", photoUri = "demo://mug.jpg")).toList()
            assertNull(fakeRuntime.lastPhotoBytes)
            port.streamInference(sampleInput(askId = "ask-scen", scenarioId = "order_restaurant")).toList()
            assertNull(fakeRuntime.lastPhotoBytes)

            // 5. Magic byte verifier recognizes JPEG, PNG, BMP only
            assertTrue(LiteRtOnDeviceInferencePort.isSupportedLiteRtImageBytes(validJpegBytes))
            assertTrue(LiteRtOnDeviceInferencePort.isSupportedLiteRtImageBytes(validPngBytes))
            assertTrue(LiteRtOnDeviceInferencePort.isSupportedLiteRtImageBytes(validBmpBytes))
            assertFalse(LiteRtOnDeviceInferencePort.isSupportedLiteRtImageBytes(unsupportedWebpBytes))
        }

    @Test
    fun enforcesAdr0007AudioFallbackGatingOnlyWhenQuestionTextIsBlank() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fakeRuntime =
                FakeNativeLiteRtRuntimePort(
                    onGenerate = { _, _, _, _, _, _ ->
                        "OBJ: tea | trà | /tiː/\nVI: Trà nóng.\nEN: hot tea.\n"
                    },
                )
            val port =
                LiteRtOnDeviceInferencePort(
                    modelPathProvider = { "/models/gemma4.litertlm" },
                    nativeRuntime = fakeRuntime,
                    localMediaLoader = { fakeWavBytes },
                    ioDispatcher = dispatcher,
                )

            // Text transcript present -> audio bytes MUST NOT be sent (ADR-0007)
            port
                .streamInference(
                    sampleInput(
                        askId = "ask-asr-ok",
                        questionText = "Cái này là gì?",
                        photoUri = null,
                        audioUri = "file:///audio/voice.wav",
                    ),
                ).toList()
            assertNull(fakeRuntime.lastAudioBytes)

            // Text transcript blank + real WAV file -> audio bytes forwarded to Gemma 4!
            port
                .streamInference(
                    sampleInput(
                        askId = "ask-asr-fallback",
                        questionText = "   ",
                        photoUri = null,
                        audioUri = "file:///audio/voice.wav",
                    ),
                ).toList()
            assertContentEquals(fakeWavBytes, fakeRuntime.lastAudioBytes)

            // demo:// audio URI skipped even when questionText is blank
            port
                .streamInference(
                    sampleInput(
                        askId = "ask-demo-audio",
                        questionText = null,
                        photoUri = null,
                        audioUri = "demo://voice.wav",
                    ),
                ).toList()
            assertNull(fakeRuntime.lastAudioBytes)
        }

    @Test
    fun streamsLiveChunksAndFlushesTrailingOutputWhenNativeReturnsNonChunkedText() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fullTagged =
                "OBJ: kettle | ấm đun nước | /ˈket.əl/\n" +
                    "VI: Đây là ấm đun nước.\n" +
                    "EN: electric kettle — Boil water in the kettle.\n" +
                    "CARD: noun | Nhà bếp | A2 | Boil water in the kettle. | Đun nước trong ấm.\n"

            // Case 1: Native runtime streams chunk-by-chunk -> ObjectDetected + TextDelta arrive live!
            val streamingRuntime =
                FakeNativeLiteRtRuntimePort(
                    onGenerate = { _, _, _, _, _, onChunk ->
                        fullTagged.chunked(24).forEach { onChunk(it) }
                        fullTagged
                    },
                )
            val streamingPort =
                LiteRtOnDeviceInferencePort(
                    modelPathProvider = { "/models/gemma4.litertlm" },
                    nativeRuntime = streamingRuntime,
                    ioDispatcher = dispatcher,
                )
            val liveEvents = streamingPort.streamInference(sampleInput(askId = "ask-stream", photoUri = null)).toList()
            assertEquals(
                listOf(ThinkingStage.PREPARING_MEDIA, ThinkingStage.RUNNING_ON_DEVICE),
                liveEvents.filterIsInstance<EngineAskEvent.StageChanged>().map { it.stage },
            )
            val detected =
                assertIs<EngineAskEvent.ObjectDetected>(liveEvents.first { it is EngineAskEvent.ObjectDetected })
            assertEquals("kettle", detected.term)
            assertTrue(liveEvents.any { it is EngineAskEvent.TextDelta })
            val completed =
                assertIs<EngineAskEvent.ResponseCompleted>(liveEvents.first { it is EngineAskEvent.ResponseCompleted })
            assertEquals("gemma-4-e2b-litert-lm", completed.response.modelVersion)
            val cards = assertIs<EngineAskEvent.CardCandidatesReady>(liveEvents.last())
            assertEquals("kettle", cards.candidates.single().canonicalTerm)

            // Case 2: Native runtime returns full text without calling onChunk -> trailing flush still emits everything!
            val batchRuntime =
                FakeNativeLiteRtRuntimePort(
                    onGenerate = { _, _, _, _, _, _ -> fullTagged },
                )
            val batchPort =
                LiteRtOnDeviceInferencePort(
                    modelPathProvider = { "/models/gemma4.litertlm" },
                    nativeRuntime = batchRuntime,
                    ioDispatcher = dispatcher,
                )
            val batchEvents = batchPort.streamInference(sampleInput(askId = "ask-batch", photoUri = null)).toList()
            assertTrue(batchEvents.any { it is EngineAskEvent.ResponseCompleted })
            assertTrue(batchEvents.any { it is EngineAskEvent.CardCandidatesReady })
        }

    @Test
    fun classifiesOomAndUnavailableErrorsAndPropagatesRuntimeFallbackIntoAskSession() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val oomRuntime =
                FakeNativeLiteRtRuntimePort(
                    onGenerate = { _, _, _, _, _, _ -> throw OutOfMemoryError("Jetsam limit exceeded") },
                )

            // 1. allowDemoFallback = true -> emits RuntimeFallback with OOM notice + streams Demo fallback
            val fallbackPort =
                LiteRtOnDeviceInferencePort(
                    modelPathProvider = { "/models/gemma4.litertlm" },
                    nativeRuntime = oomRuntime,
                    allowDemoFallback = true,
                    ioDispatcher = dispatcher,
                )
            val events = fallbackPort.streamInference(sampleInput(askId = "ask-oom", photoUri = null)).toList()
            assertEquals(
                listOf(ThinkingStage.PREPARING_MEDIA, ThinkingStage.RUNNING_ON_DEVICE),
                events.filterIsInstance<EngineAskEvent.StageChanged>().map { it.stage },
            )
            val fallbackEvent =
                assertIs<EngineAskEvent.RuntimeFallback>(events.first { it is EngineAskEvent.RuntimeFallback })
            assertEquals(LiteRtOnDeviceInferencePort.OOM_FALLBACK_NOTICE_VI, fallbackEvent.noticeVi)
            assertTrue(events.any { it is EngineAskEvent.ResponseCompleted })

            // Verify end-to-end propagation into AskSessionState.runtimeFallbackNoticeVi!
            createInMemorySqlDriver().use { driver ->
                val engine =
                    LocalEngine(
                        inferencePort = fallbackPort,
                        isCorePackReady = { true },
                        allowDemoFallback = true,
                    )
                val core =
                    WordwayCore(
                        driver = driver,
                        clock = FakeClock(utcMs = 1_796_700_000_000L),
                        engine = engine,
                        sessionScope = this,
                    )
                core.learner.createTrack(TargetLanguage.EN, Level.A2)
                core.ask.askFollowUp("Cái cốc này là gì?")
                advanceUntilIdle()
                assertEquals(
                    LiteRtOnDeviceInferencePort.OOM_FALLBACK_NOTICE_VI,
                    core.ask.state.value.runtimeFallbackNoticeVi,
                )
                core.close()
            }

            // 2. allowDemoFallback = false -> fails cleanly with ModelUnavailable when model missing,
            //    and InvalidRequest(runtime notice) when runtime crashes!
            val strictMissingPort =
                LiteRtOnDeviceInferencePort(
                    modelPathProvider = { null },
                    nativeRuntime = oomRuntime,
                    allowDemoFallback = false,
                    ioDispatcher = dispatcher,
                )
            val missingEvent =
                assertIs<EngineAskEvent.Failed>(
                    strictMissingPort
                        .streamInference(
                            sampleInput(askId = "ask-no-model", photoUri = null),
                        ).toList()
                        .single(),
                )
            assertIs<EngineFailure.ModelUnavailable>(missingEvent.failure)

            val runtimeErrPort =
                LiteRtOnDeviceInferencePort(
                    modelPathProvider = { "/models/gemma4.litertlm" },
                    nativeRuntime =
                        FakeNativeLiteRtRuntimePort(
                            onGenerate = { _, _, _, _, _, _ -> error("Delegate init failed") },
                        ),
                    allowDemoFallback = false,
                    ioDispatcher = dispatcher,
                )
            val failedEvent =
                assertIs<EngineAskEvent.Failed>(
                    runtimeErrPort.streamInference(sampleInput(askId = "ask-err", photoUri = null)).toList().last(),
                )
            val invalidReq = assertIs<EngineFailure.InvalidRequest>(failedEvent.failure)
            assertEquals(LiteRtOnDeviceInferencePort.RUNTIME_UNAVAILABLE_FALLBACK_NOTICE_VI, invalidReq.message)
        }

    @Test
    fun gatesPreCancellationActiveCancellationAndCloseCleanly() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val enteredRuntime = CompletableDeferred<Unit>()
            val releaseRuntime = CompletableDeferred<Unit>()
            val runtime =
                FakeNativeLiteRtRuntimePort(
                    onGenerate = { _, _, _, _, _, _ ->
                        enteredRuntime.complete(Unit)
                        releaseRuntime.await()
                        "OBJ: late | muộn | /leɪt/\nVI: Muộn.\nEN: late.\n"
                    },
                )
            val port =
                LiteRtOnDeviceInferencePort(
                    modelPathProvider = { "/models/gemma4.litertlm" },
                    nativeRuntime = runtime,
                    ioDispatcher = dispatcher,
                )

            // 1. Pre-cancelled ask never invokes native runtime
            port.cancel("ask-pre-cancel")
            val preEvents = port.streamInference(sampleInput(askId = "ask-pre-cancel", photoUri = null)).toList()
            val preFailed = assertIs<EngineAskEvent.Failed>(preEvents.single())
            assertIs<EngineFailure.Cancelled>(preFailed.failure)
            assertNull(runtime.lastPrompt)

            // 2. Active cancel forwards cancel(askId) to native runtime and emits Cancelled
            val activeEvents = mutableListOf<EngineAskEvent>()
            val job =
                launch {
                    port.streamInference(sampleInput(askId = "ask-in-flight", photoUri = null)).collect {
                        activeEvents.add(it)
                    }
                }
            advanceUntilIdle()
            assertTrue(enteredRuntime.isCompleted)
            port.cancel("ask-in-flight")
            releaseRuntime.complete(Unit)
            advanceUntilIdle()
            job.join()
            assertTrue("ask-in-flight" in runtime.cancelledIds)
            val activeFailed = assertIs<EngineAskEvent.Failed>(activeEvents.last())
            assertIs<EngineFailure.Cancelled>(activeFailed.failure)

            // 3. Closed port rejects subsequent asks & forwards close() to native runtime
            port.close()
            assertEquals(1, runtime.closedCount)
            val closedEvents = port.streamInference(sampleInput(askId = "ask-after-close", photoUri = null)).toList()
            assertIs<EngineFailure.Cancelled>(assertIs<EngineAskEvent.Failed>(closedEvents.single()).failure)
        }

    @Test
    fun prewarmAndCanonicalBenchmarkScoringProduceUnifiedMetrics() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fakeClock = FakeClock(utcMs = 1_796_800_000_000L)
            val runtime =
                FakeNativeLiteRtRuntimePort(
                    onBenchmark = { _, _, _ ->
                        NativeBenchmarkSample(
                            outputText = "A cup of coffee is delicious in the morning.",
                            wallElapsedMs = 1_000L,
                            ramUsedMb = 2_400,
                            initTimeMs = null,
                            ttftMs = null,
                            prefillTokensPerSec = null,
                            decodeTokensPerSec = null,
                        )
                    },
                )
            val port =
                LiteRtOnDeviceInferencePort(
                    modelPathProvider = { "/models/core-offline-v1.litertlm" },
                    nativeRuntime = runtime,
                    clock = fakeClock,
                    ioDispatcher = dispatcher,
                )

            port.prewarmIfReady()
            assertEquals(listOf("/models/core-offline-v1.litertlm"), runtime.prewarmedPaths)

            val metrics =
                assertNotNull(
                    port.runBenchmark(
                        modelPath = "/models/core-offline-v1.litertlm",
                        packId = ModelPackCatalog.CORE_OFFLINE_PACK_ID,
                    ),
                )
            assertEquals(LiteRtOnDeviceInferencePort.CANONICAL_BENCHMARK_PROMPT, runtime.lastPrompt)
            assertEquals(ModelPackCatalog.CORE_OFFLINE_PACK_ID, metrics.packId)
            assertEquals(333L, metrics.initTimeMs)
            assertEquals(1_000L, metrics.ttftMs)
            assertEquals(16.0, metrics.prefillTokensPerSec)
            assertTrue(metrics.decodeTokensPerSec > 10.0)
            assertEquals(2_400, metrics.ramUsedMb)
            assertEquals(fakeClock.utcMs, metrics.recordedAtUtcMs)
        }
}
