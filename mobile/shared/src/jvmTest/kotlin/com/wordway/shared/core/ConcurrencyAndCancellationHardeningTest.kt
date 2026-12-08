package com.wordway.shared.core

import com.wordway.shared.contracts.ContractCodec
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.engine.AppAttestationProvider
import com.wordway.shared.core.engine.CloudEngine
import com.wordway.shared.core.engine.CloudHttpRequest
import com.wordway.shared.core.engine.CloudHttpResponse
import com.wordway.shared.core.engine.CloudHttpTransport
import com.wordway.shared.core.engine.CloudSseFrame
import com.wordway.shared.core.engine.DemoOnDeviceInferencePort
import com.wordway.shared.core.engine.EngineAskEvent
import com.wordway.shared.core.engine.EngineAskRequest
import com.wordway.shared.core.engine.EngineAskResult
import com.wordway.shared.core.engine.EngineFailure
import com.wordway.shared.core.engine.EnginePronunciationRequest
import com.wordway.shared.core.engine.EnginePronunciationResult
import com.wordway.shared.core.engine.HybridEngine
import com.wordway.shared.core.engine.LiteRtOnDeviceInferencePort
import com.wordway.shared.core.engine.NativeBenchmarkSample
import com.wordway.shared.core.engine.NativeLiteRtRuntimePort
import com.wordway.shared.core.engine.OnDeviceInferenceInput
import com.wordway.shared.core.engine.StreamingEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConcurrencyAndCancellationHardeningTest {
    private fun askReq(
        askId: String,
        mode: ProcessingMode,
        scenarioId: String? = null,
    ): EngineAskRequest =
        EngineAskRequest(
            askId = askId,
            idempotencyKey = "idem-$askId",
            trackId = "track-1",
            processingMode = mode,
            nativeLanguage = LanguageCode.VI,
            targetLanguage = TargetLanguage.EN,
            level = Level.A2,
            questionText = "What is this?",
            scenarioId = scenarioId,
        )

    @Test
    fun hybridEngineRegistersRouteOnCollectionStartNotOnFlowCreation() =
        runTest {
            val localCancelled = mutableListOf<String>()
            val cloudCancelled = mutableListOf<String>()
            val local =
                object : StreamingEngine {
                    override fun streamAsk(request: EngineAskRequest): Flow<EngineAskEvent> = emptyFlow()

                    override suspend fun submitAsk(request: EngineAskRequest): EngineAskResult =
                        EngineAskResult.Failure(request.askId, request.idempotencyKey, EngineFailure.Cancelled())

                    override suspend fun cancelAsk(askId: String) {
                        localCancelled.add(askId)
                    }

                    override suspend fun assessPronunciation(
                        request: EnginePronunciationRequest,
                    ): EnginePronunciationResult =
                        EnginePronunciationResult.Failure(
                            request.attemptId,
                            request.idempotencyKey,
                            EngineFailure.Cancelled(),
                        )
                }
            val cloud =
                object : StreamingEngine {
                    override fun streamAsk(request: EngineAskRequest): Flow<EngineAskEvent> = emptyFlow()

                    override suspend fun submitAsk(request: EngineAskRequest): EngineAskResult =
                        EngineAskResult.Failure(request.askId, request.idempotencyKey, EngineFailure.Cancelled())

                    override suspend fun cancelAsk(askId: String) {
                        cloudCancelled.add(askId)
                    }

                    override suspend fun assessPronunciation(
                        request: EnginePronunciationRequest,
                    ): EnginePronunciationResult =
                        EnginePronunciationResult.Failure(
                            request.attemptId,
                            request.idempotencyKey,
                            EngineFailure.Cancelled(),
                        )
                }

            val hybrid = HybridEngine(localEngine = local, cloudEngine = cloud)
            // Construct a Flow WITHOUT collecting it. It must NOT leak into activeRequestRoutes.
            hybrid.streamAsk(askReq(askId = "uncollected-cloud-1", mode = ProcessingMode.CLOUD))
            hybrid.cancelAsk("uncollected-cloud-1")

            // Because route was never registered before collection, fallback cancels both engines.
            assertEquals(listOf("uncollected-cloud-1"), localCancelled)
            assertEquals(listOf("uncollected-cloud-1"), cloudCancelled)
        }

    @Test
    fun cloudEngineBoundsScenarioHistoriesAndClearsThemOnResetFollowUpSessions() =
        runTest {
            val recordedRequests = mutableListOf<CloudHttpRequest>()
            val transport =
                object : CloudHttpTransport {
                    override fun streamAsk(request: CloudHttpRequest): Flow<CloudSseFrame> =
                        flow {
                            recordedRequests.add(request)
                            val askId = requireNotNull(request.fields["ask_id"])
                            val resp =
                                Response(
                                    responseId = "resp-$askId",
                                    askId = askId,
                                    nativeLanguage = LanguageCode.VI,
                                    targetLanguage = TargetLanguage.EN,
                                    processingMode = ProcessingMode.CLOUD,
                                    confidence = 0.95,
                                    isLowConfidence = false,
                                    modelVersion = "gemma4-cloud",
                                    segments = listOf(ResponseSegment(0, LanguageCode.VI, "Câu trả lời cho $askId")),
                                )
                            emit(CloudSseFrame.Event("response_complete", ContractCodec.encodeResponse(resp)))
                        }

                    override suspend fun cancelAsk(request: CloudHttpRequest): CloudHttpResponse =
                        CloudHttpResponse(200, "{}")

                    override suspend fun assessPronunciation(request: CloudHttpRequest): CloudHttpResponse =
                        CloudHttpResponse(200, "{}")
                }
            val engine =
                CloudEngine(
                    transport = transport,
                    deviceIdProvider = { "dev-1" },
                    appVersion = "1.0.0",
                    attestationProvider =
                        object : AppAttestationProvider {
                            override suspend fun attestationToken(deviceId: String): String = "att-token"
                        },
                )

            // Create 20 distinct scenario histories -> oldest 4 must be evicted (FIFO cap 16).
            for (i in 1..20) {
                engine.submitAsk(askReq(askId = "s-$i", mode = ProcessingMode.CLOUD, scenarioId = "sc-$i"))
            }

            // Re-ask evicted scenario sc-1 -> must NOT carry session_context.
            recordedRequests.clear()
            engine.submitAsk(askReq(askId = "s-1-again", mode = ProcessingMode.CLOUD, scenarioId = "sc-1"))
            assertNull(recordedRequests.single().fields["session_context"])

            // Re-ask recent scenario sc-20 -> MUST carry session_context.
            recordedRequests.clear()
            engine.submitAsk(askReq(askId = "s-20-again", mode = ProcessingMode.CLOUD, scenarioId = "sc-20"))
            assertNotNull(recordedRequests.single().fields["session_context"])

            // resetFollowUpSessions() must also clear scenarioHistories!
            engine.resetFollowUpSessions()
            recordedRequests.clear()
            engine.submitAsk(askReq(askId = "s-20-after-reset", mode = ProcessingMode.CLOUD, scenarioId = "sc-20"))
            assertNull(recordedRequests.single().fields["session_context"])
        }

    @Test
    fun inferencePortsBoundCancelledAskIdsAndRethrowCancellationExceptionInRunBenchmark() =
        runTest {
            // 1. DemoOnDeviceInferencePort FIFO cap 256
            val demoPort = DemoOnDeviceInferencePort()
            for (i in 1..300) {
                demoPort.cancel("demo-cancel-$i")
            }
            val evictedEvents =
                demoPort
                    .streamInference(
                        OnDeviceInferenceInput(
                            request = askReq(askId = "demo-cancel-1", mode = ProcessingMode.OFFLINE),
                            effectivePhotoUri = "demo://photos/cup.jpg",
                            followUpHistory = emptyList(),
                        ),
                    ).toList()
            assertTrue(evictedEvents.any { it is EngineAskEvent.ResponseCompleted })

            val recentEvents =
                demoPort
                    .streamInference(
                        OnDeviceInferenceInput(
                            request = askReq(askId = "demo-cancel-300", mode = ProcessingMode.OFFLINE),
                            effectivePhotoUri = "demo://photos/cup.jpg",
                            followUpHistory = emptyList(),
                        ),
                    ).toList()
            assertTrue(recentEvents.any { it is EngineAskEvent.Failed && it.failure is EngineFailure.Cancelled })

            // 2. LiteRtOnDeviceInferencePort FIFO cap 256 + runBenchmark rethrows CancellationException
            val benchmarkStarted = CompletableDeferred<Unit>()
            val neverEnding = CompletableDeferred<NativeBenchmarkSample?>()
            val nativeRuntime =
                object : NativeLiteRtRuntimePort {
                    override suspend fun prewarm(modelPath: String) = Unit

                    override suspend fun generateStreaming(
                        modelPath: String,
                        prompt: String,
                        photoBytes: ByteArray?,
                        audioBytes: ByteArray?,
                        askId: String,
                        onChunk: (String) -> Unit,
                    ): String = "VI: Xin chào"

                    override suspend fun runBenchmark(
                        modelPath: String,
                        prompt: String,
                        askId: String,
                    ): NativeBenchmarkSample? {
                        benchmarkStarted.complete(Unit)
                        return neverEnding.await()
                    }

                    override fun cancel(askId: String) = Unit

                    override fun close() = Unit
                }

            val liteRtPort =
                LiteRtOnDeviceInferencePort(
                    modelPathProvider = { "/tmp/model.litertlm" },
                    nativeRuntime = nativeRuntime,
                    clock = FakeClock(),
                )
            for (i in 1..300) {
                liteRtPort.cancel("litert-cancel-$i")
            }
            val litertEvicted =
                liteRtPort
                    .streamInference(
                        OnDeviceInferenceInput(
                            request = askReq(askId = "litert-cancel-1", mode = ProcessingMode.OFFLINE),
                            effectivePhotoUri = null,
                            followUpHistory = emptyList(),
                        ),
                    ).toList()
            assertTrue(litertEvicted.any { it is EngineAskEvent.ResponseCompleted })

            val litertRecent =
                liteRtPort
                    .streamInference(
                        OnDeviceInferenceInput(
                            request = askReq(askId = "litert-cancel-300", mode = ProcessingMode.OFFLINE),
                            effectivePhotoUri = null,
                            followUpHistory = emptyList(),
                        ),
                    ).toList()
            assertTrue(litertRecent.any { it is EngineAskEvent.Failed && it.failure is EngineFailure.Cancelled })

            // runBenchmark MUST propagate CancellationException rather than catching it and returning null
            var caughtCancellation = false
            val benchJob =
                launch {
                    try {
                        liteRtPort.runBenchmark("/tmp/model.litertlm", "core-offline-v1")
                    } catch (e: CancellationException) {
                        caughtCancellation = true
                        throw e
                    }
                }
            benchmarkStarted.await()
            benchJob.cancel()
            benchJob.join()
            assertTrue(caughtCancellation, "runBenchmark must rethrow CancellationException")
            liteRtPort.close()
        }

    @Test
    fun sliceInvalidatorHandlesConcurrentInvalidationsAndReentrantCallbacksWithoutDeadlock() =
        runTest {
            val invalidator = SliceInvalidator()
            var learnerCalls = 0
            var cardsCalls = 0
            invalidator.bind(
                onLearner = { changes ->
                    learnerCalls += 1
                    // Re-entrant invalidate inside a refresh callback must not deadlock!
                    if (DomainChange.LEARNER_PROFILE in changes && learnerCalls == 1) {
                        invalidator.invalidate(DomainChange.CARDS)
                    }
                },
                onModelPacks = {},
                onAsk = {},
                onCards = { cardsCalls += 1 },
                onMoments = {},
            )

            invalidator.invalidate(DomainChange.LEARNER_PROFILE)
            assertEquals(1, learnerCalls)
            assertTrue(cardsCalls >= 1)

            // Concurrent multi-threaded invalidations must not throw ConcurrentModificationException.
            coroutineScope {
                val jobs =
                    (1..8).map { worker ->
                        async(Dispatchers.Default) {
                            repeat(50) {
                                invalidator.batch {
                                    invalidator.invalidate(
                                        if (worker % 2 == 0) DomainChange.CARDS else DomainChange.STREAK,
                                    )
                                }
                            }
                        }
                    }
                jobs.forEach { it.await() }
            }
            assertFalse(learnerCalls == 0)
        }
}
