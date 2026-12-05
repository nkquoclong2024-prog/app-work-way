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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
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
    var lastAskId: String? = null

    override suspend fun generate(
        modelFile: File,
        prompt: String,
        photoBytes: ByteArray?,
        askId: String,
    ): String {
        generateCallCount.incrementAndGet()
        lastModelFile = modelFile
        lastPrompt = prompt
        lastPhotoBytes = photoBytes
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
}
