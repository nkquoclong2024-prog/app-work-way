package com.wordway.shared.core.ask

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.LanguageCode
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.ConsentDecision
import com.wordway.shared.core.ConsentType
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.FakeClock
import com.wordway.shared.core.Level
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.TrackMutationOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.engine.EngineAskEvent
import com.wordway.shared.core.engine.EngineAskRequest
import com.wordway.shared.core.engine.EngineAskResult
import com.wordway.shared.core.engine.EngineFailure
import com.wordway.shared.core.engine.EnginePronunciationRequest
import com.wordway.shared.core.engine.EnginePronunciationResult
import com.wordway.shared.core.engine.ScenarioSessionStatus
import com.wordway.shared.core.engine.StreamingEngine
import com.wordway.shared.core.speech.TextToSpeechPort
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class ScriptedStreamingEngine(
    private val streamHandler: suspend (EngineAskRequest, suspend (EngineAskEvent) -> Unit) -> Unit,
) : StreamingEngine {
    val receivedRequests = mutableListOf<EngineAskRequest>()
    val cancelledAskIds = mutableListOf<String>()
    var resetFollowUpCount: Int = 0

    override fun streamAsk(request: EngineAskRequest): Flow<EngineAskEvent> =
        flow {
            receivedRequests.add(request)
            streamHandler(request) { event -> emit(event) }
        }

    override suspend fun submitAsk(request: EngineAskRequest): EngineAskResult {
        var response: Response? = null
        var candidates: List<CardCandidate> = emptyList()
        var failure: EngineFailure? = null
        streamAsk(request).collect { event ->
            when (event) {
                is EngineAskEvent.ResponseCompleted -> response = event.response
                is EngineAskEvent.CardCandidatesReady -> candidates = event.candidates
                is EngineAskEvent.Failed -> failure = event.failure
                else -> Unit
            }
        }
        val err = failure
        if (err != null) {
            return EngineAskResult.Failure(request.askId, request.idempotencyKey, err)
        }
        return EngineAskResult.Success(request.askId, request.idempotencyKey, requireNotNull(response), candidates)
    }

    override suspend fun cancelAsk(askId: String) {
        cancelledAskIds.add(askId)
    }

    override suspend fun assessPronunciation(request: EnginePronunciationRequest): EnginePronunciationResult =
        EnginePronunciationResult.Failure(request.attemptId, request.idempotencyKey, EngineFailure.ModelUnavailable())

    override fun resetFollowUpSessions() {
        resetFollowUpCount += 1
    }
}

private class ControllableObjectCutoutPort : ObjectCutoutPort {
    val requests = mutableListOf<String>()
    private val gates = mutableMapOf<String, CompletableDeferred<ObjectStickerResult>>()

    fun gateFor(sourceUri: String): CompletableDeferred<ObjectStickerResult> =
        gates.getOrPut(sourceUri) { CompletableDeferred() }

    override suspend fun segmentToSticker(
        sourcePhotoUri: String,
        tapNormalizedX: Float,
        tapNormalizedY: Float,
        batterySaver: Boolean,
    ): ObjectStickerResult {
        requests.add(sourcePhotoUri)
        return gateFor(sourcePhotoUri).await()
    }
}

private class ControllableTtsPort : TextToSpeechPort {
    val spokenTexts = mutableListOf<String>()
    var stopCount: Int = 0
    var speakStarted = CompletableDeferred<Unit>()
    var releaseSpeak = CompletableDeferred<Unit>()
    var blockOnSpeak: Boolean = false

    override fun hasVoiceFor(language: LanguageCode): Boolean = true

    override suspend fun speak(
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        spokenTexts.add(text)
        if (blockOnSpeak) {
            speakStarted.complete(Unit)
            releaseSpeak.await()
        }
    }

    override fun stop() {
        stopCount += 1
    }
}

private class ToggleConnectivityPort(
    var offline: Boolean = false,
) : ConnectivityPort {
    override fun isOffline(): Boolean = offline
}

@OptIn(ExperimentalCoroutinesApi::class)
class AskSessionTest {
    private fun sampleCandidate(
        term: String = "espresso",
        sense: String = "cà phê đậm đặc",
        targetLanguage: TargetLanguage = TargetLanguage.EN,
    ): CardCandidate =
        CardCandidate(
            term = term,
            canonicalTerm = term.lowercase(),
            partOfSpeech = PartOfSpeech.NOUN,
            sense = sense,
            phonetic = "/eˈspres.oʊ/",
            example = CardExample(target = "One $term, please.", native = "Cho một ly $sense nhé."),
            topic = "Cafe",
            difficulty = Difficulty.A2,
            targetLanguage = targetLanguage,
            nativeLanguage = LanguageCode.VI,
            confidence = 0.96,
        )

    private fun sampleResponse(
        req: EngineAskRequest,
        responseId: String = "resp-${req.askId}",
    ): Response =
        Response(
            responseId = responseId,
            askId = req.askId,
            nativeLanguage = req.nativeLanguage,
            targetLanguage = req.targetLanguage,
            processingMode = req.processingMode,
            confidence = 0.96,
            isLowConfidence = false,
            modelVersion = "gemma-4-test",
            segments =
                listOf(
                    ResponseSegment(0, LanguageCode.VI, "Đây là"),
                    ResponseSegment(1, LanguageCode.fromIsoCode(req.targetLanguage.isoCode), "espresso"),
                ),
            followUpSuggestion = "Hỏi thêm cách gọi ít đường?",
        )

    private suspend fun withCore(
        testScope: TestScope,
        engine: StreamingEngine,
        cutoutPort: ObjectCutoutPort = NoOpObjectCutoutPort,
        ttsPort: TextToSpeechPort? = null,
        connectivityPort: ConnectivityPort = AlwaysOnlineConnectivityPort,
        block: suspend (WordwayCore) -> Unit,
    ) {
        createInMemorySqlDriver().use { driver ->
            WordwayCore(
                driver = driver,
                clock = FakeClock(utcMs = 1_750_000_000_000L),
                engine = engine,
                textToSpeechPort = ttsPort,
                objectCutoutPort = cutoutPort,
                connectivityPort = connectivityPort,
                sessionScope = testScope,
            ).use { core ->
                core.learner.createTrack(targetLanguage = TargetLanguage.EN, level = Level.A2, activate = true)
                block(core)
            }
        }
    }

    @Test
    fun objectStickerFinishingBeforeAutoSaveWritesCardOnceWithStickerCover() =
        runTest(StandardTestDispatcher()) {
            val cutoutPort = ControllableObjectCutoutPort()
            val candidate = sampleCandidate()
            val engineGate = CompletableDeferred<Unit>()
            val engine =
                ScriptedStreamingEngine { req, emit ->
                    emit(EngineAskEvent.ObjectDetected(req.askId, "resp-1", "espresso", "cà phê đậm đặc"))
                    engineGate.await()
                    val resp = sampleResponse(req, "resp-1")
                    resp.segments.forEach { emit(EngineAskEvent.Segment(req.askId, "resp-1", it)) }
                    emit(EngineAskEvent.ResponseCompleted(resp))
                    emit(EngineAskEvent.CardCandidatesReady(req.askId, "resp-1", listOf(candidate)))
                }

            withCore(this, engine = engine, cutoutPort = cutoutPort) { core ->
                core.learner.setAutoSave(true)

                core.ask.attachCapturedPhoto(
                    rawPhotoUri = "file:///tmp/raw-cup.jpg",
                    croppedPhotoUri = "file:///tmp/crop-cup.jpg",
                )
                // Sticker finishes BEFORE engine completes AutoSave
                cutoutPort.gateFor("file:///tmp/raw-cup.jpg").complete(
                    ObjectStickerResult(stickerUri = "file:///tmp/sticker-obj-1.png", usedOnDeviceSegmenter = true),
                )
                advanceUntilIdle()
                assertEquals("file:///tmp/sticker-obj-1.png", core.ask.state.value.stickerPhotoUri)

                val turnDeferred = async { core.ask.submitAsk(questionText = "Cái này là gì?") }
                advanceUntilIdle()
                assertIs<AskPhase.Thinking>(core.ask.state.value.phase)
                assertEquals(
                    "espresso",
                    core.ask.state.value.detectedObject
                        ?.term,
                )

                engineGate.complete(Unit)
                val outcome = turnDeferred.await()
                val completed = assertIs<AskTurnOutcome.Completed>(outcome)
                val autoSavedCardId = assertNotNull(completed.autoSavedCardId)

                val savedCard = requireNotNull(core.cards.card(autoSavedCardId))
                // Single write directly with sticker URI (no redundant crop photo row)
                assertEquals(1, savedCard.photos.size)
                assertEquals("file:///tmp/sticker-obj-1.png", savedCard.coverPhoto?.uri)
                assertEquals("file:///tmp/crop-cup.jpg", engine.receivedRequests.single().photoUri)
            }
        }

    @Test
    fun autoSaveFinishingBeforeObjectStickerUpgradesCoverAtomicallyUnlessManualCropPinned() =
        runTest(StandardTestDispatcher()) {
            val cutoutPort = ControllableObjectCutoutPort()
            val candidate = sampleCandidate(term = "matcha", sense = "trà xanh")
            val engine =
                ScriptedStreamingEngine { req, emit ->
                    val resp = sampleResponse(req, "resp-${req.askId}")
                    resp.segments.forEach { emit(EngineAskEvent.Segment(req.askId, resp.responseId, it)) }
                    emit(EngineAskEvent.ResponseCompleted(resp))
                    emit(EngineAskEvent.CardCandidatesReady(req.askId, resp.responseId, listOf(candidate)))
                }

            withCore(this, engine = engine, cutoutPort = cutoutPort) { core ->
                core.learner.setAutoSave(true)

                // Case A: AutoSave finishes first, then sticker arrives -> cover upgrades to sticker
                core.ask.attachCapturedPhoto(
                    rawPhotoUri = "file:///tmp/raw-1.jpg",
                    croppedPhotoUri = "file:///tmp/crop-1.jpg",
                )
                val outcome = assertIs<AskTurnOutcome.Completed>(core.ask.submitAsk("Cái này là gì?"))
                val cardId = requireNotNull(outcome.autoSavedCardId)
                assertEquals(
                    "file:///tmp/crop-1.jpg",
                    core.cards
                        .card(cardId)
                        ?.coverPhoto
                        ?.uri,
                )

                cutoutPort.gateFor("file:///tmp/raw-1.jpg").complete(
                    ObjectStickerResult(stickerUri = "file:///tmp/sticker-obj-late.png", usedOnDeviceSegmenter = true),
                )
                advanceUntilIdle()
                assertEquals(
                    "file:///tmp/sticker-obj-late.png",
                    core.cards
                        .card(cardId)
                        ?.coverPhoto
                        ?.uri,
                )
            }

            // Case B: Learner pins manual crop BEFORE late sticker finishes -> late sticker is dropped
            val candidate2 = sampleCandidate(term = "croissant", sense = "bánh sừng bò")
            val engine2 =
                ScriptedStreamingEngine { req, emit ->
                    val resp = sampleResponse(req, "resp-${req.askId}")
                    emit(EngineAskEvent.ResponseCompleted(resp))
                    emit(EngineAskEvent.CardCandidatesReady(req.askId, resp.responseId, listOf(candidate2)))
                }
            withCore(this, engine = engine2, cutoutPort = cutoutPort) { core2 ->
                core2.learner.setAutoSave(true)
                core2.ask.attachCapturedPhoto(
                    rawPhotoUri = "file:///tmp/raw-2.jpg",
                    croppedPhotoUri = "file:///tmp/crop-2.jpg",
                )
                val outcome2 = assertIs<AskTurnOutcome.Completed>(core2.ask.submitAsk("Bánh này là gì?"))
                val cardId2 = requireNotNull(outcome2.autoSavedCardId)

                core2.ask.applyManualCrop("file:///tmp/manual-crop-2.jpg")
                assertEquals(
                    "file:///tmp/manual-crop-2.jpg",
                    core2.cards
                        .card(cardId2)
                        ?.coverPhoto
                        ?.uri,
                )

                cutoutPort.gateFor("file:///tmp/raw-2.jpg").complete(
                    ObjectStickerResult(stickerUri = "file:///tmp/sticker-obj-stale.png", usedOnDeviceSegmenter = true),
                )
                advanceUntilIdle()
                assertNull(core2.ask.state.value.stickerPhotoUri)
                assertEquals(
                    "file:///tmp/manual-crop-2.jpg",
                    core2.cards
                        .card(cardId2)
                        ?.coverPhoto
                        ?.uri,
                )
            }
        }

    @Test
    fun staleCutoutFromPreviousPhotoEpochIsDiscarded() =
        runTest(StandardTestDispatcher()) {
            val cutoutPort = ControllableObjectCutoutPort()
            val engine = ScriptedStreamingEngine { _, _ -> }
            withCore(this, engine = engine, cutoutPort = cutoutPort) { core ->
                core.ask.attachCapturedPhoto("file:///tmp/photo-A.jpg", "file:///tmp/crop-A.jpg")
                core.ask.attachCapturedPhoto("file:///tmp/photo-B.jpg", "file:///tmp/crop-B.jpg")

                cutoutPort.gateFor("file:///tmp/photo-A.jpg").complete(
                    ObjectStickerResult(stickerUri = "file:///tmp/sticker-obj-A.png", usedOnDeviceSegmenter = true),
                )
                advanceUntilIdle()
                assertNull(core.ask.state.value.stickerPhotoUri)
                assertTrue(core.ask.state.value.isStickerInFlight)

                cutoutPort.gateFor("file:///tmp/photo-B.jpg").complete(
                    ObjectStickerResult(stickerUri = "file:///tmp/sticker-obj-B.png", usedOnDeviceSegmenter = true),
                )
                advanceUntilIdle()
                assertEquals("file:///tmp/sticker-obj-B.png", core.ask.state.value.stickerPhotoUri)
                assertFalse(core.ask.state.value.isStickerInFlight)
            }
        }

    @Test
    fun cancelAndResetMidStreamStopsTtsResetsFollowUpAndDropsStaleEvents() =
        runTest(StandardTestDispatcher()) {
            val firstGate = CompletableDeferred<Unit>()
            val ttsPort = ControllableTtsPort()
            val engine =
                ScriptedStreamingEngine { req, emit ->
                    emit(EngineAskEvent.TextDelta(req.askId, "r1", 0, LanguageCode.VI, "Đang "))
                    firstGate.await()
                    val resp = sampleResponse(req, "r1")
                    emit(EngineAskEvent.ResponseCompleted(resp))
                    emit(EngineAskEvent.CardCandidatesReady(req.askId, "r1", listOf(sampleCandidate())))
                }

            withCore(this, engine = engine, ttsPort = ttsPort) { core ->
                val turn1 = async { core.ask.submitAsk("Câu hỏi 1") }
                advanceUntilIdle()
                assertIs<AskPhase.Thinking>(core.ask.state.value.phase)
                assertEquals(
                    "Đang ",
                    core.ask.state.value.segments
                        .single()
                        .text,
                )

                core.ask.resetToViewfinder()
                advanceUntilIdle()
                firstGate.complete(Unit)
                val outcome1 = turn1.await()

                assertEquals(AskTurnOutcome.Superseded, outcome1)
                assertIs<AskPhase.Viewfinder>(core.ask.state.value.phase)
                assertTrue(engine.resetFollowUpCount >= 1)
                assertTrue(ttsPort.stopCount >= 1)
            }
        }

    @Test
    fun duplicateMatchResolutionSucceedsWhileBilingualTtsContinuesSpeaking() =
        runTest(StandardTestDispatcher()) {
            val ttsPort = ControllableTtsPort().apply { blockOnSpeak = true }
            val existingCandidate = sampleCandidate(term = "bank", sense = "ngân hàng")
            val newSenseCandidate = sampleCandidate(term = "bank", sense = "bờ sông")
            val engine =
                ScriptedStreamingEngine { req, emit ->
                    val resp = sampleResponse(req, "resp-dup")
                    resp.segments.forEach { emit(EngineAskEvent.Segment(req.askId, resp.responseId, it)) }
                    emit(EngineAskEvent.ResponseCompleted(resp))
                    emit(EngineAskEvent.CardCandidatesReady(req.askId, resp.responseId, listOf(newSenseCandidate)))
                }

            withCore(this, engine = engine, ttsPort = ttsPort) { core ->
                core.cards.saveCandidate(candidate = existingCandidate, photoUri = null)

                val turnOutcome = assertIs<AskTurnOutcome.Completed>(core.ask.submitAsk("Bank là gì?"))
                assertEquals(1, turnOutcome.candidates.size)
                ttsPort.speakStarted.await()
                assertTrue(core.ask.state.value.ttsState.isSpeaking)

                // Save while TTS is still blocked speaking segment 0 -> non-blocking duplicate dialog!
                val saveOutcome = core.ask.saveCandidate(newSenseCandidate)
                assertIs<CandidateSaveOutcome.DuplicateNeedsResolution>(saveOutcome)
                assertNotNull(core.ask.state.value.pendingDuplicate)
                assertTrue(core.ask.state.value.ttsState.isSpeaking)

                val resolved = core.ask.resolvePendingDuplicate(createSeparateSense = true)
                assertIs<DuplicateResolutionOutcome.Resolved>(resolved)
                assertNull(core.ask.state.value.pendingDuplicate)
                assertTrue(core.ask.state.value.ttsState.isSpeaking)

                ttsPort.releaseSpeak.complete(Unit)
                advanceUntilIdle()
                assertEquals(2, core.cards.collection().size)
            }
        }

    @Test
    fun trackSwitchAndCloudConsentWithdrawalCancelActiveTurnAndCleanUpState() =
        runTest(StandardTestDispatcher()) {
            val holdGate = CompletableDeferred<Unit>()
            val engine =
                ScriptedStreamingEngine { req, emit ->
                    emit(EngineAskEvent.ObjectDetected(req.askId, "r-hold", "coffee", "cà phê"))
                    holdGate.await()
                    val resp = sampleResponse(req, "r-hold")
                    emit(EngineAskEvent.ResponseCompleted(resp))
                    emit(EngineAskEvent.CardCandidatesReady(req.askId, "r-hold", listOf(sampleCandidate())))
                }

            withCore(this, engine = engine) { core ->
                val jaTrack =
                    assertIs<TrackMutationOutcome.Succeeded>(
                        core.learner.createTrack(TargetLanguage.JA, Level.A1, activate = false),
                    ).track

                val startedScenario = assertIs<ScenarioStartOutcome.Started>(core.ask.startScenario("order_coffee"))
                val activeTurn = async { core.ask.submitAsk("Gọi cà phê đá") }
                advanceUntilIdle()
                assertIs<AskPhase.Thinking>(core.ask.state.value.phase)
                // F-14: Scenario turns strip photoUri
                assertNull(engine.receivedRequests.last().photoUri)

                // Switching Track cancels active Ask, resets engine follow-up, and abandons old ScenarioSession
                core.learner.switchActiveTrack(jaTrack.id)
                advanceUntilIdle()
                assertIs<AskPhase.Viewfinder>(core.ask.state.value.phase)
                assertNull(core.ask.state.value.activeScenario)
                assertEquals(
                    ScenarioSessionStatus.ABANDONED,
                    core.ask.scenarioSession(startedScenario.session.id)?.status,
                )
                assertTrue(engine.resetFollowUpCount >= 1)
                holdGate.complete(Unit)
                assertEquals(AskTurnOutcome.Superseded, activeTurn.await())
            }

            // Now test CLOUD_PROCESSING consent withdrawal mid-Cloud-Ask
            val cloudGate = CompletableDeferred<Unit>()
            val cloudEngine =
                ScriptedStreamingEngine { req, emit ->
                    emit(EngineAskEvent.ObjectDetected(req.askId, "r-cloud", "ramen", "mì ramen"))
                    cloudGate.await()
                }
            withCore(this, engine = cloudEngine) { cloudCore ->
                cloudCore.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                cloudCore.learner.setProcessingMode(ProcessingMode.CLOUD)

                val cloudTurn = async { cloudCore.ask.submitAsk("Món này là gì?") }
                advanceUntilIdle()
                assertIs<AskPhase.Thinking>(cloudCore.ask.state.value.phase)

                cloudCore.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.WITHDRAWN)
                advanceUntilIdle()
                val failedPhase = assertIs<AskPhase.Failed>(cloudCore.ask.state.value.phase)
                assertEquals(CoreError.CloudConsentRequired, failedPhase.error)
                cloudGate.complete(Unit)
                assertEquals(AskTurnOutcome.Superseded, cloudTurn.await())
            }
        }

    @Test
    fun runtimeFallbackNoticeAndOfflineCloudQueueFlowThroughAskSession() =
        runTest(StandardTestDispatcher()) {
            val connectivity = ToggleConnectivityPort(offline = false)
            val engine =
                ScriptedStreamingEngine { req, emit ->
                    emit(
                        EngineAskEvent.RuntimeFallback(
                            askId = req.askId,
                            reason = "OutOfMemoryError",
                            noticeVi = "RAM thiết bị chưa đủ cho Gemma 4 — đang dùng bản mẫu ngoại tuyến",
                        ),
                    )
                    val resp = sampleResponse(req, "resp-${req.askId}")
                    emit(EngineAskEvent.ResponseCompleted(resp))
                    emit(EngineAskEvent.CardCandidatesReady(req.askId, resp.responseId, listOf(sampleCandidate())))
                }

            withCore(this, engine = engine, connectivityPort = connectivity) { core ->
                val turn = assertIs<AskTurnOutcome.Completed>(core.ask.submitAsk("Cái này là gì?"))
                assertEquals(1, turn.candidates.size)
                assertEquals(
                    "RAM thiết bị chưa đủ cho Gemma 4 — đang dùng bản mẫu ngoại tuyến",
                    core.ask.state.value.runtimeFallbackNoticeVi,
                )
                core.ask.dismissRuntimeFallbackNotice()
                assertNull(core.ask.state.value.runtimeFallbackNoticeVi)

                // Offline Cloud queueing via ConnectivityPort
                core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                core.learner.setProcessingMode(ProcessingMode.CLOUD)
                connectivity.offline = true

                val queuedOutcome = assertIs<AskTurnOutcome.Queued>(core.ask.submitAsk("Hỏi khi mất mạng"))
                assertIs<AskPhase.Queued>(core.ask.state.value.phase)
                assertEquals(1, core.ask.state.value.queuedAskCount)

                connectivity.offline = false
                val drained = assertIs<DrainQueuedAsksOutcome.Drained>(core.ask.drainQueuedAsks())
                assertEquals(1, drained.completedCount)
                assertEquals(0, core.ask.state.value.queuedAskCount)
                assertNotNull(queuedOutcome.queuedAsk.id)
            }
        }
}
