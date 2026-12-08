package com.wordway.shared.core.engine

import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.LanguageCode
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.ConsentDecision
import com.wordway.shared.core.ConsentType
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.FakeClock
import com.wordway.shared.core.Learner
import com.wordway.shared.core.LearnerMutationOutcome
import com.wordway.shared.core.LearnerSlice
import com.wordway.shared.core.Level
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.Track
import com.wordway.shared.core.TrackMutationOutcome
import com.wordway.shared.core.TripMutationOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.ask.AskCancelOutcome
import com.wordway.shared.core.ask.AskDirectSubmissionOutcome
import com.wordway.shared.core.ask.AskSessionState
import com.wordway.shared.core.ask.DeleteQueuedAskOutcome
import com.wordway.shared.core.ask.DrainQueuedAsksOutcome
import com.wordway.shared.core.ask.PronunciationAssessOutcome
import com.wordway.shared.core.ask.ScenarioSessionOutcome
import com.wordway.shared.core.cards.AutoSaveOutcome
import com.wordway.shared.core.cards.AutoSaveSkipReason
import com.wordway.shared.core.cards.Trip
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WordwayEngineQueueTest {
    private fun TrackMutationOutcome.requireTrack(): Track = assertIs<TrackMutationOutcome.Succeeded>(this).track

    private fun LearnerMutationOutcome.requireLearner(): Learner =
        assertIs<LearnerMutationOutcome.Succeeded>(this).learner

    private fun TripMutationOutcome.requireTrip(): Trip = assertIs<TripMutationOutcome.Succeeded>(this).trip

    private fun AskDirectSubmissionOutcome.requireOutcome(): AskSubmissionOutcome =
        assertIs<AskDirectSubmissionOutcome.Succeeded>(this).outcome

    private fun PronunciationAssessOutcome.requireAssessment(): PronunciationAssessmentContract =
        assertIs<PronunciationAssessOutcome.Assessed>(this).assessment

    private fun DrainQueuedAsksOutcome.requireDrained(): DrainQueuedAsksOutcome.Drained =
        assertIs<DrainQueuedAsksOutcome.Drained>(this)

    private fun AskCancelOutcome.requireCancelled(): AskRecord = assertIs<AskCancelOutcome.Cancelled>(this).ask

    private fun ScenarioSessionOutcome.requireSession(): ScenarioSession =
        assertIs<ScenarioSessionOutcome.Updated>(this).session

    @Test
    fun blocksCloudAskAndPronunciationWithoutConsentAndDispatchesWhenConsented() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_765_000_000_000L, tzOffsetMinutes = 420)
                val engine = FakeEngine()
                val cloudCompleted =
                    WordwayCore(driver = it, clock = clock, engine = engine).use { core ->
                        val enTrack = core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()

                        // AC-03.1: Cloud Ask without active CLOUD_PROCESSING consent fails with ZERO Engine calls.
                        val blockedAsk =
                            core.ask.submitDirectAsk(
                                questionText = "Cái này gọi là gì?",
                                photoUri = "file:///photos/cup.jpg",
                                processingMode = ProcessingMode.CLOUD,
                            )
                        assertEquals(
                            CoreError.CloudConsentRequired,
                            assertIs<AskDirectSubmissionOutcome.Failed>(blockedAsk).error,
                        )
                        assertEquals(0, engine.submittedAsks.size)

                        // AC-03.1: Cloud offline enqueue without consent is also blocked with ZERO Engine calls.
                        val blockedOfflineCloudAsk =
                            core.ask.submitDirectAsk(
                                questionText = "Cái này gọi là gì?",
                                photoUri = "file:///photos/cup.jpg",
                                processingMode = ProcessingMode.CLOUD,
                                isOffline = true,
                            )
                        assertEquals(
                            CoreError.CloudConsentRequired,
                            assertIs<AskDirectSubmissionOutcome.Failed>(blockedOfflineCloudAsk).error,
                        )
                        assertEquals(0, engine.submittedAsks.size)
                        assertEquals(0, core.ask.state.value.queuedAskCount)

                        // AC-03.1: Cloud PronunciationAttempt without consent fails with ZERO Engine calls.
                        val blockedPronunciation =
                            core.ask.assessPronunciation(
                                referenceTerm = "cup",
                                audioUri = "file:///audio/cup.wav",
                                processingMode = ProcessingMode.CLOUD,
                            )
                        assertEquals(
                            CoreError.CloudConsentRequired,
                            assertIs<PronunciationAssessOutcome.Failed>(blockedPronunciation).error,
                        )
                        assertEquals(0, engine.pronunciationRequests.size)

                        // Offline Ask and Offline PronunciationAttempt work without Cloud consent.
                        val offlineOutcome =
                            core.ask
                                .submitDirectAsk(
                                    questionText = "Cái này gọi là gì?",
                                    photoUri = "file:///photos/cup.jpg",
                                ).requireOutcome()
                        val offlineCompleted = assertIs<AskSubmissionOutcome.Completed>(offlineOutcome)
                        assertEquals(ProcessingMode.OFFLINE, offlineCompleted.ask.processingMode)
                        assertEquals(AskStatus.COMPLETED, offlineCompleted.ask.status)
                        assertEquals(enTrack.id, offlineCompleted.ask.trackId)
                        assertEquals(3, offlineCompleted.response.segments.size)
                        assertEquals(listOf("cup"), offlineCompleted.cardCandidates.map { candidate -> candidate.term })
                        assertEquals(1, engine.submittedAsks.size)
                        assertEquals(ProcessingMode.OFFLINE, engine.submittedAsks.single().processingMode)

                        val offlineAssessment =
                            core.ask
                                .assessPronunciation(
                                    referenceTerm = "cup",
                                    audioUri = "file:///audio/cup-offline.wav",
                                ).requireAssessment()
                        assertEquals(Band.GOOD, offlineAssessment.band)
                        assertEquals(1, engine.pronunciationRequests.size)
                        assertEquals(ProcessingMode.OFFLINE, engine.pronunciationRequests.single().processingMode)

                        // Granting CLOUD_PROCESSING unlocks Cloud Ask and Cloud PronunciationAttempt.
                        clock.advanceMinutes(1)
                        core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                        core.learner.setProcessingMode(ProcessingMode.CLOUD).requireLearner()

                        val cloudOutcome =
                            core.ask
                                .submitDirectAsk(
                                    questionText = "Cái cốc này dùng thế nào?",
                                    photoUri = "file:///photos/cup-cloud.jpg",
                                ).requireOutcome()
                        val cloudCompleted = assertIs<AskSubmissionOutcome.Completed>(cloudOutcome)
                        assertEquals(ProcessingMode.CLOUD, cloudCompleted.ask.processingMode)
                        assertEquals(AskStatus.COMPLETED, cloudCompleted.ask.status)
                        assertEquals(2, engine.submittedAsks.size)
                        assertEquals(ProcessingMode.CLOUD, engine.submittedAsks.last().processingMode)
                        assertEquals(cloudCompleted.ask.idempotencyKey, engine.submittedAsks.last().idempotencyKey)

                        val cloudAssessment =
                            core.ask
                                .assessPronunciation(
                                    referenceTerm = "cup",
                                    audioUri = "file:///audio/cup-cloud.wav",
                                ).requireAssessment()
                        assertEquals(Band.GOOD, cloudAssessment.band)
                        assertEquals(2, engine.pronunciationRequests.size)
                        assertEquals(ProcessingMode.CLOUD, engine.pronunciationRequests.last().processingMode)
                        cloudCompleted
                    }

                // Completed Ask and Response + CardCandidates persist cleanly across restart.
                WordwayCore(driver = it, clock = clock, engine = engine).use { restarted ->
                    val persistedAsk = restarted.ask.askById(cloudCompleted.ask.id)
                    assertNotNull(persistedAsk)
                    assertEquals(AskStatus.COMPLETED, persistedAsk.status)
                    assertEquals(cloudCompleted.ask.idempotencyKey, persistedAsk.idempotencyKey)

                    val persistedResponse = restarted.ask.responseForAsk(cloudCompleted.ask.id)
                    assertNotNull(persistedResponse)
                    assertEquals(cloudCompleted.response, persistedResponse.response)
                    assertEquals(cloudCompleted.cardCandidates, persistedResponse.cardCandidates)

                    // Engine.streamAskEvents emits ordered F-08 segments, completed Response, and F-10 CardCandidates.
                    val streamEvents = engine.streamAskEvents(engine.submittedAsks.last()).toList()
                    assertEquals(5, streamEvents.size)
                    assertTrue(streamEvents.take(3).all { event -> event is EngineAskEvent.Segment })
                    assertIs<EngineAskEvent.ResponseCompleted>(streamEvents[3])
                    val candidatesEvent = assertIs<EngineAskEvent.CardCandidatesReady>(streamEvents[4])
                    assertEquals(listOf("cup"), candidatesEvent.candidates.map { candidate -> candidate.term })
                }
            }
        }

    @Test
    fun capturesThreeOfflineCloudAsksAndDrainsSequentiallyFifoWithStableIdempotencyKeys() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val baseTime = 1_765_100_000_000L
                val clock = FakeClock(utcMs = baseTime, tzOffsetMinutes = 420)
                val dispatchOrder = mutableListOf<String>()
                val engine =
                    FakeEngine(
                        onSubmitAsk = { request ->
                            dispatchOrder.add(request.questionText ?: "")
                            FakeEngine.defaultAskSuccess(
                                request,
                                term = "term-${dispatchOrder.size}",
                                sense = "nghĩa-${dispatchOrder.size}",
                            )
                        },
                    )
                val (enTrack, queuedItems) =
                    WordwayCore(driver = it, clock = clock, engine = engine).use { core ->
                        val enTrack = core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()
                        val jaTrack =
                            core.learner
                                .createTrack(
                                    TargetLanguage.JA,
                                    Level.B1,
                                    activate = false,
                                ).requireTrack()

                        core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                        core.learner.setProcessingMode(ProcessingMode.CLOUD).requireLearner()

                        // Capture 2 offline Cloud asks on EN track and 1 on JA track (AC-03.2, EC-14).
                        val q1 =
                            assertIs<AskSubmissionOutcome.Queued>(
                                core.ask
                                    .submitDirectAsk(
                                        questionText = "First EN ask",
                                        photoUri = "file:///photos/1.jpg",
                                        isOffline = true,
                                    ).requireOutcome(),
                            ).queuedAsk

                        // Same millisecond capture tests deterministic FIFO ordering via seq!
                        val q2 =
                            assertIs<AskSubmissionOutcome.Queued>(
                                core.ask
                                    .submitDirectAsk(
                                        questionText = "Second EN ask",
                                        photoUri = "file:///photos/2.jpg",
                                        isOffline = true,
                                    ).requireOutcome(),
                            ).queuedAsk

                        core.learner.switchActiveTrack(jaTrack.id).requireTrack()
                        clock.advanceMinutes(1)
                        val q3 =
                            assertIs<AskSubmissionOutcome.Queued>(
                                core.ask
                                    .submitDirectAsk(
                                        questionText = "Third JA ask",
                                        photoUri = "file:///photos/3.jpg",
                                        isOffline = true,
                                    ).requireOutcome(),
                            ).queuedAsk

                        // Zero Engine calls occurred while offline; all 3 QueuedAsks visible in AskSession state.
                        assertEquals(0, engine.submittedAsks.size)
                        assertEquals(3, core.ask.state.value.queuedAskCount)
                        assertEquals(
                            listOf(q1.id, q2.id, q3.id),
                            core.ask.state.value.queuedAsks
                                .map { item -> item.id },
                        )
                        assertEquals(baseTime + 7L * 24 * 60 * 60 * 1000L, q1.expiresAtUtcMs)
                        assertEquals(3, setOf(q1.idempotencyKey, q2.idempotencyKey, q3.idempotencyKey).size)
                        assertEquals(
                            listOf(q1.id, q2.id),
                            core.ask.queuedAsks(trackId = enTrack.id).map { item ->
                                item.id
                            },
                        )
                        assertEquals(listOf(q3.id), core.ask.queuedAsks(trackId = jaTrack.id).map { item -> item.id })
                        enTrack to Triple(q1, q2, q3)
                    }
                val (q1, q2, q3) = queuedItems

                // Restarting WordwayCore preserves the 3 QueuedAsks and their Idempotency-Keys.
                WordwayCore(driver = it, clock = clock, engine = engine).use { restarted ->
                    assertEquals(3, restarted.ask.state.value.queuedAskCount)
                    assertEquals(
                        listOf(q1.idempotencyKey, q2.idempotencyKey, q3.idempotencyKey),
                        restarted.ask.queuedAsks().map { item -> item.idempotencyKey },
                    )

                    // Reconnect and drain sequentially FIFO; switch back to EN first to verify JA ask still uses JA track!
                    restarted.learner.switchActiveTrack(enTrack.id).requireTrack()
                    val drainResult = restarted.ask.drainQueuedAsks().requireDrained()

                    assertEquals(3, drainResult.completedCount)
                    assertEquals(emptyList(), drainResult.expiredIds)
                    assertEquals(emptyList(), drainResult.failedIds)
                    assertEquals(0, drainResult.remainingQueuedCount)
                    assertEquals(0, restarted.ask.state.value.queuedAskCount)
                    assertEquals(listOf("First EN ask", "Second EN ask", "Third JA ask"), dispatchOrder)

                    // Verify each item was dispatched exactly once with its stable persisted Idempotency-Key & originating Track.
                    assertEquals(3, engine.submittedAsks.size)
                    assertEquals(listOf(q1.id, q2.id, q3.id), engine.submittedAsks.map { req -> req.askId })
                    assertEquals(
                        listOf(q1.idempotencyKey, q2.idempotencyKey, q3.idempotencyKey),
                        engine.submittedAsks.map { req -> req.idempotencyKey },
                    )
                    assertEquals(
                        listOf(TargetLanguage.EN, TargetLanguage.EN, TargetLanguage.JA),
                        engine.submittedAsks.map { req -> req.targetLanguage },
                    )
                    assertEquals(
                        listOf(Level.A2, Level.A2, Level.B1),
                        engine.submittedAsks.map { req -> req.level },
                    )

                    // Responses are persisted for all 3 asks and draining again is an idempotent no-op.
                    listOf(q1.id, q2.id, q3.id).forEach { id ->
                        assertEquals(AskStatus.COMPLETED, restarted.ask.askById(id)?.status)
                        assertNotNull(restarted.ask.responseForAsk(id))
                    }

                    val secondDrain = restarted.ask.drainQueuedAsks().requireDrained()
                    assertEquals(0, secondDrain.completedCount)
                    assertEquals(3, engine.submittedAsks.size)
                }
            }
        }

    @Test
    fun queuesTransientCloudFailuresWithSameIdempotencyKeyStopsDrainOnOutageAndSkipsPermanentErrors() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val baseTime = 1_765_200_000_000L
                val clock = FakeClock(utcMs = baseTime, tzOffsetMinutes = 420)
                var nextAction: (EngineAskRequest) -> EngineAskResult = { req ->
                    EngineAskResult.Failure(
                        req.askId,
                        req.idempotencyKey,
                        EngineFailure.ServerUnavailable(retryAfterSeconds = 30),
                    )
                }
                val engine = FakeEngine(onSubmitAsk = { req -> nextAction(req) })
                WordwayCore(driver = it, clock = clock, engine = engine).use { core ->
                    core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()
                    core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    core.learner.setProcessingMode(ProcessingMode.CLOUD).requireLearner()

                    // 1. Transient 503 during online Cloud submitDirectAsk enqueues the Ask preserving its Idempotency-Key (EC-21, F-39).
                    val transientOutcome =
                        core.ask
                            .submitDirectAsk(
                                questionText = "Transient 503 ask",
                                photoUri = "file:///photos/503.jpg",
                            ).requireOutcome()
                    val queuedFrom503 = assertIs<AskSubmissionOutcome.Queued>(transientOutcome)
                    assertIs<EngineFailure.ServerUnavailable>(queuedFrom503.reason)
                    assertEquals(1, engine.submittedAsks.size)
                    val originalIdempotencyKey = engine.submittedAsks.single().idempotencyKey
                    assertEquals(originalIdempotencyKey, queuedFrom503.queuedAsk.idempotencyKey)
                    assertEquals(baseTime + 7L * 24 * 60 * 60 * 1000L, queuedFrom503.queuedAsk.expiresAtUtcMs)
                    assertEquals(1, core.ask.state.value.queuedAskCount)

                    // 2. Permanent failure (PolicyViolation) is NEVER enqueued in Cloud mode (EC-26).
                    nextAction = { req ->
                        EngineAskResult.Failure(req.askId, req.idempotencyKey, EngineFailure.PolicyViolation())
                    }
                    val permanentResult =
                        core.ask.submitDirectAsk(
                            questionText = "Unsafe photo ask",
                            photoUri = "file:///photos/unsafe.jpg",
                        )
                    assertIs<AskDirectSubmissionOutcome.Failed>(permanentResult)
                    val engineErr = assertIs<CoreError.EngineRequestFailed>(permanentResult.error)
                    assertIs<EngineFailure.PolicyViolation>(engineErr.failure)
                    assertEquals(1, core.ask.state.value.queuedAskCount)

                    // 3. Offline mode failure is NEVER enqueued into Cloud QueuedAsk queue.
                    nextAction = { req ->
                        EngineAskResult.Failure(req.askId, req.idempotencyKey, EngineFailure.NetworkUnavailable())
                    }
                    val offlineFailure =
                        core.ask.submitDirectAsk(
                            questionText = "Local failure",
                            processingMode = ProcessingMode.OFFLINE,
                        )
                    assertIs<AskDirectSubmissionOutcome.Failed>(offlineFailure)
                    assertEquals(1, core.ask.state.value.queuedAskCount)

                    // 4. Add 2 more offline Cloud asks so queue has [q1 (from 503), q2, q3].
                    clock.advanceMinutes(1)
                    val q2 =
                        assertIs<AskSubmissionOutcome.Queued>(
                            core.ask.submitDirectAsk(questionText = "Second queued", isOffline = true).requireOutcome(),
                        ).queuedAsk
                    clock.advanceMinutes(1)
                    val q3 =
                        assertIs<AskSubmissionOutcome.Queued>(
                            core.ask.submitDirectAsk(questionText = "Third queued", isOffline = true).requireOutcome(),
                        ).queuedAsk
                    assertEquals(3, core.ask.state.value.queuedAskCount)

                    // 5. During drain: q1 succeeds, q2 hits Timeout -> drain stops immediately leaving q2 & q3 QUEUED!
                    engine.submittedAsks.clear()
                    nextAction = { req ->
                        when (req.askId) {
                            queuedFrom503.queuedAsk.id ->
                                FakeEngine.defaultAskSuccess(
                                    req,
                                    term = "bottle",
                                    sense = "cái chai",
                                )
                            q2.id -> EngineAskResult.Failure(req.askId, req.idempotencyKey, EngineFailure.Timeout())
                            else -> FakeEngine.defaultAskSuccess(req)
                        }
                    }
                    val partialDrain = core.ask.drainQueuedAsks().requireDrained()
                    assertEquals(1, partialDrain.completedCount)
                    assertEquals(AskStatus.COMPLETED, core.ask.askById(queuedFrom503.queuedAsk.id)?.status)
                    assertNotNull(core.ask.responseForAsk(queuedFrom503.queuedAsk.id))
                    assertIs<EngineFailure.Timeout>(partialDrain.stoppedByTransientFailure)
                    assertEquals(2, partialDrain.remainingQueuedCount)
                    assertEquals(listOf(q2.id, q3.id), core.ask.queuedAsks().map { item -> item.id })
                    // q1 forwarded its EXACT original Idempotency-Key from the initial 503 attempt; q3 was NOT sent!
                    assertEquals(
                        listOf(queuedFrom503.queuedAsk.id, q2.id),
                        engine.submittedAsks.map { req ->
                            req.askId
                        },
                    )
                    assertEquals(originalIdempotencyKey, engine.submittedAsks[0].idempotencyKey)
                    assertEquals(q2.idempotencyKey, engine.submittedAsks[1].idempotencyKey)

                    // 6. Next drain: q2 fails permanently (PolicyViolation) -> marked FAILED, q3 still succeeds!
                    engine.submittedAsks.clear()
                    nextAction = { req ->
                        when (req.askId) {
                            q2.id ->
                                EngineAskResult.Failure(
                                    req.askId,
                                    req.idempotencyKey,
                                    EngineFailure.PolicyViolation(),
                                )
                            else -> FakeEngine.defaultAskSuccess(req, term = "plate", sense = "cái đĩa")
                        }
                    }
                    val finalDrain = core.ask.drainQueuedAsks().requireDrained()
                    assertEquals(1, finalDrain.completedCount)
                    assertEquals(listOf(q2.id), finalDrain.failedIds)
                    assertEquals(0, finalDrain.remainingQueuedCount)
                    assertEquals(AskStatus.FAILED, core.ask.askById(q2.id)?.status)
                    assertEquals(AskStatus.COMPLETED, core.ask.askById(q3.id)?.status)
                    // Retry of q2 forwarded the exact same persisted Idempotency-Key!
                    assertEquals(q2.idempotencyKey, engine.submittedAsks[0].idempotencyKey)
                    assertEquals(q3.idempotencyKey, engine.submittedAsks[1].idempotencyKey)
                }
            }
        }

    @Test
    fun enforcesTenItemQueuedAskCapAndAllowsDeletingQueuedItemToFreeCapacity() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_765_300_000_000L, tzOffsetMinutes = 420)
                val engine =
                    FakeEngine(
                        onSubmitAsk = { req ->
                            EngineAskResult.Failure(req.askId, req.idempotencyKey, EngineFailure.NetworkUnavailable())
                        },
                    )
                WordwayCore(driver = it, clock = clock, engine = engine).use { core ->
                    core.learner.createTrack(TargetLanguage.EN, Level.A1).requireTrack()
                    core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    core.learner.setProcessingMode(ProcessingMode.CLOUD).requireLearner()

                    // Enqueue exactly 10 QueuedAsks (cap = 10 per F-39).
                    val queued =
                        (1..10).map { index ->
                            clock.advanceMinutes(1)
                            assertIs<AskSubmissionOutcome.Queued>(
                                core.ask
                                    .submitDirectAsk(
                                        questionText = "Offline ask #$index",
                                        photoUri = "file:///photos/$index.jpg",
                                        isOffline = true,
                                    ).requireOutcome(),
                            ).queuedAsk
                        }
                    assertEquals(10, core.ask.state.value.queuedAskCount)
                    assertEquals(10, core.ask.queuedAsks().size)

                    // 11th explicit offline Cloud Ask returns QueuedAskLimitReached without persisting.
                    val eleventhOffline =
                        core.ask.submitDirectAsk(
                            questionText = "Overflow offline ask #11",
                            isOffline = true,
                        )
                    assertEquals(
                        CoreError.QueuedAskLimitReached(10),
                        assertIs<AskDirectSubmissionOutcome.Failed>(eleventhOffline).error,
                    )
                    assertEquals(10, core.ask.state.value.queuedAskCount)

                    // 11th online Cloud Ask failing transiently ALSO returns QueuedAskLimitReached without persisting!
                    val eleventhTransient =
                        core.ask.submitDirectAsk(
                            questionText = "Overflow transient ask #11",
                            isOffline = false,
                        )
                    assertEquals(
                        CoreError.QueuedAskLimitReached(10),
                        assertIs<AskDirectSubmissionOutcome.Failed>(eleventhTransient).error,
                    )
                    assertEquals(10, core.ask.state.value.queuedAskCount)
                    val transientAskId = engine.submittedAsks.single().askId
                    assertEquals(null, core.ask.askById(transientAskId))

                    // Deleting an unknown ask returns QueuedAskNotFound.
                    assertEquals(
                        CoreError.QueuedAskNotFound("missing-ask-id"),
                        assertIs<DeleteQueuedAskOutcome.Failed>(
                            core.ask.deleteQueuedAsk("missing-ask-id"),
                        ).error,
                    )

                    // Deleting the 3rd queued item frees 1 slot so a new item can be enqueued before drain.
                    assertIs<DeleteQueuedAskOutcome.Deleted>(core.ask.deleteQueuedAsk(queued[2].id))
                    assertEquals(9, core.ask.state.value.queuedAskCount)
                    assertEquals(null, core.ask.askById(queued[2].id))

                    // Deleting the same ID again fails with QueuedAskNotFound.
                    assertEquals(
                        CoreError.QueuedAskNotFound(queued[2].id),
                        assertIs<DeleteQueuedAskOutcome.Failed>(
                            core.ask.deleteQueuedAsk(queued[2].id),
                        ).error,
                    )

                    clock.advanceMinutes(1)
                    val replacement =
                        assertIs<AskSubmissionOutcome.Queued>(
                            core.ask
                                .submitDirectAsk(
                                    questionText = "Replacement ask #11",
                                    isOffline = true,
                                ).requireOutcome(),
                        ).queuedAsk
                    assertEquals(10, core.ask.state.value.queuedAskCount)
                    assertEquals(
                        replacement.id,
                        core.ask
                            .queuedAsks()
                            .last()
                            .id,
                    )

                    // Reconnect and drain: only the 10 active items (excluding deleted #3) are processed!
                    engine.submittedAsks.clear()
                    engine.onSubmitAsk = { req -> FakeEngine.defaultAskSuccess(req) }
                    val drained = core.ask.drainQueuedAsks().requireDrained()
                    assertEquals(10, drained.completedCount)
                    assertEquals(0, core.ask.state.value.queuedAskCount)
                    assertTrue(queued[2].id !in engine.submittedAsks.map { req -> req.askId })
                    assertTrue(replacement.id in engine.submittedAsks.map { req -> req.askId })

                    // Deleting an already-completed ask fails with QueuedAskNotFound.
                    assertEquals(
                        CoreError.QueuedAskNotFound(replacement.id),
                        assertIs<DeleteQueuedAskOutcome.Failed>(
                            core.ask.deleteQueuedAsk(replacement.id),
                        ).error,
                    )
                }
            }
        }

    @Test
    fun expiresQueuedAsksAfterSevenDaysSkipsThemOnDrainAndFreesCapCapacity() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val baseTime = 1_765_400_000_000L
                val sevenDaysMs = 7L * 24 * 60 * 60 * 1000L
                val clock = FakeClock(utcMs = baseTime, tzOffsetMinutes = 420)
                val engine = FakeEngine()
                WordwayCore(driver = it, clock = clock, engine = engine).use { core ->
                    core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()
                    core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    core.learner.setProcessingMode(ProcessingMode.CLOUD).requireLearner()

                    // Capture staleAsk at T0 and freshAsk at T0 + 3 days.
                    val staleAsk =
                        assertIs<AskSubmissionOutcome.Queued>(
                            core.ask.submitDirectAsk(questionText = "Stale ask", isOffline = true).requireOutcome(),
                        ).queuedAsk
                    assertEquals(baseTime + sevenDaysMs, staleAsk.expiresAtUtcMs)

                    clock.advanceDays(3)
                    val freshAsk =
                        assertIs<AskSubmissionOutcome.Queued>(
                            core.ask.submitDirectAsk(questionText = "Fresh ask", isOffline = true).requireOutcome(),
                        ).queuedAsk

                    // At T0 + 7 days - 1 ms, staleAsk is still active (not yet expired).
                    clock.utcMs = baseTime + sevenDaysMs - 1L
                    assertEquals(listOf(staleAsk.id, freshAsk.id), core.ask.queuedAsks().map { item -> item.id })

                    // Advance 1 ms to exact 7-day boundary: staleAsk expires, freshAsk stays valid.
                    clock.utcMs = baseTime + sevenDaysMs
                    val drainResult = core.ask.drainQueuedAsks().requireDrained()
                    assertEquals(listOf(staleAsk.id), drainResult.expiredIds)
                    assertEquals(1, drainResult.completedCount)
                    assertEquals(0, drainResult.remainingQueuedCount)
                    assertEquals(AskStatus.EXPIRED, core.ask.askById(staleAsk.id)?.status)
                    assertEquals(AskStatus.COMPLETED, core.ask.askById(freshAsk.id)?.status)
                    // Engine MUST ONLY receive freshAsk — never staleAsk!
                    assertEquals(listOf(freshAsk.id), engine.submittedAsks.map { req -> req.askId })

                    // Verify 10 expired items free capacity for new captures and are marked EXPIRED on read/enqueue.
                    val batchStart = clock.utcMs
                    val tenStale =
                        (1..10).map { i ->
                            assertIs<AskSubmissionOutcome.Queued>(
                                core.ask
                                    .submitDirectAsk(questionText = "Batch stale #$i", isOffline = true)
                                    .requireOutcome(),
                            ).queuedAsk
                        }
                    assertEquals(10, core.ask.state.value.queuedAskCount)

                    clock.utcMs = batchStart + sevenDaysMs + 1_000L
                    // Reading queuedAsks() sweeps stale rows to EXPIRED and updates state.
                    assertEquals(emptyList(), core.ask.queuedAsks())
                    assertEquals(0, core.ask.state.value.queuedAskCount)
                    tenStale.forEach { item ->
                        assertEquals(AskStatus.EXPIRED, core.ask.askById(item.id)?.status)
                    }

                    // Enqueuing a new item now succeeds because all 10 previous items expired.
                    val newAfterExpiry =
                        assertIs<AskSubmissionOutcome.Queued>(
                            core.ask.submitDirectAsk(questionText = "After expiry", isOffline = true).requireOutcome(),
                        ).queuedAsk
                    assertEquals(
                        listOf(newAfterExpiry.id),
                        core.ask.state.value.queuedAsks
                            .map { item -> item.id },
                    )

                    // Verify an item that expires mid-drain is marked EXPIRED and skipped instead of sent!
                    engine.submittedAsks.clear()
                    clock.advanceDays(2)
                    val soonToExpire =
                        assertIs<AskSubmissionOutcome.Queued>(
                            core.ask.submitDirectAsk(questionText = "Second item", isOffline = true).requireOutcome(),
                        ).queuedAsk
                    engine.onSubmitAsk = { req ->
                        // Simulate clock passing soonToExpire's TTL while first item is processing!
                        clock.utcMs = soonToExpire.expiresAtUtcMs
                        FakeEngine.defaultAskSuccess(req)
                    }
                    val midDrainExpiry = core.ask.drainQueuedAsks().requireDrained()
                    assertEquals(1, midDrainExpiry.completedCount)
                    assertEquals(AskStatus.COMPLETED, core.ask.askById(newAfterExpiry.id)?.status)
                    assertEquals(listOf(soonToExpire.id), midDrainExpiry.expiredIds)
                    assertEquals(AskStatus.EXPIRED, core.ask.askById(soonToExpire.id)?.status)
                    assertEquals(listOf(newAfterExpiry.id), engine.submittedAsks.map { req -> req.askId })
                }
            }
        }

    @Test
    fun withdrawingCloudConsentCancelsInFlightAskAndHaltsQueuedDispatches() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_765_500_000_000L, tzOffsetMinutes = 420)
                var startedSignal = CompletableDeferred<EngineAskRequest>()
                var releaseSignal = CompletableDeferred<Unit>()
                val engine =
                    FakeEngine(
                        onSubmitAsk = { req ->
                            startedSignal.complete(req)
                            releaseSignal.await()
                            FakeEngine.defaultAskSuccess(req)
                        },
                    )
                WordwayCore(driver = it, clock = clock, engine = engine).use { core ->
                    core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()
                    core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    core.learner.setProcessingMode(ProcessingMode.CLOUD).requireLearner()

                    // Case 1: suspend withdrawCloudConsent() cancels an in-flight Cloud ask (EC-27).
                    val askDeferred1 =
                        async {
                            core.ask.submitDirectAsk(
                                questionText = "In-flight Cloud ask #1",
                                photoUri = "file:///photos/c1.jpg",
                            )
                        }
                    val inFlightReq1 = startedSignal.await()
                    val withdrawalRecord = core.learner.withdrawCloudConsent()
                    assertEquals(ConsentDecision.WITHDRAWN, withdrawalRecord.decision)
                    assertFalse(core.learner.hasActiveConsent(ConsentType.CLOUD_PROCESSING))
                    assertEquals(ProcessingMode.OFFLINE, core.learner.state.value.processingMode)

                    val result1 = askDeferred1.await()
                    assertEquals(
                        CoreError.CloudConsentRequired,
                        assertIs<AskDirectSubmissionOutcome.Failed>(result1).error,
                    )
                    assertEquals(listOf(inFlightReq1.askId), engine.cancelledAskIds)
                    assertEquals(AskStatus.CANCELLED, core.ask.askById(inFlightReq1.askId)?.status)
                    assertNull(core.ask.responseForAsk(inFlightReq1.askId))

                    // Case 2: synchronous recordConsent(CLOUD_PROCESSING, WITHDRAWN) also triggers engine.cancelAsk exactly once!
                    core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    core.learner.setProcessingMode(ProcessingMode.CLOUD).requireLearner()
                    startedSignal = CompletableDeferred()
                    releaseSignal = CompletableDeferred()

                    val askDeferred2 =
                        async {
                            core.ask.submitDirectAsk(
                                questionText = "In-flight Cloud ask #2",
                                photoUri = "file:///photos/c2.jpg",
                            )
                        }
                    val inFlightReq2 = startedSignal.await()
                    core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.WITHDRAWN)

                    val result2 = askDeferred2.await()
                    assertEquals(
                        CoreError.CloudConsentRequired,
                        assertIs<AskDirectSubmissionOutcome.Failed>(result2).error,
                    )
                    assertEquals(listOf(inFlightReq1.askId, inFlightReq2.askId), engine.cancelledAskIds)
                    assertEquals(AskStatus.CANCELLED, core.ask.askById(inFlightReq2.askId)?.status)
                    assertNull(core.ask.responseForAsk(inFlightReq2.askId))

                    // Case 3: Withdrawing Cloud consent mid-drain cancels the active queued ask and halts remaining items!
                    core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    core.learner.setProcessingMode(ProcessingMode.CLOUD).requireLearner()
                    val q1 =
                        assertIs<AskSubmissionOutcome.Queued>(
                            core.ask.submitDirectAsk(questionText = "Queued #1", isOffline = true).requireOutcome(),
                        ).queuedAsk
                    val q2 =
                        assertIs<AskSubmissionOutcome.Queued>(
                            core.ask.submitDirectAsk(questionText = "Queued #2", isOffline = true).requireOutcome(),
                        ).queuedAsk
                    val q3 =
                        assertIs<AskSubmissionOutcome.Queued>(
                            core.ask.submitDirectAsk(questionText = "Queued #3", isOffline = true).requireOutcome(),
                        ).queuedAsk

                    engine.submittedAsks.clear()
                    engine.cancelledAskIds.clear()
                    startedSignal = CompletableDeferred()
                    releaseSignal = CompletableDeferred()

                    val drainDeferred = async { core.ask.drainQueuedAsks() }
                    val drainingFirst = startedSignal.await()
                    assertEquals(q1.id, drainingFirst.askId)

                    core.learner.withdrawCloudConsent()
                    val drainResult = drainDeferred.await().requireDrained()

                    assertTrue(drainResult.haltedByConsentWithdrawal)
                    assertEquals(0, drainResult.completedCount)
                    assertEquals(2, drainResult.remainingQueuedCount)
                    assertEquals(listOf(q1.id), engine.cancelledAskIds)
                    assertEquals(listOf(q1.id), engine.submittedAsks.map { req -> req.askId })
                    assertEquals(AskStatus.CANCELLED, core.ask.askById(q1.id)?.status)
                    assertNull(core.ask.responseForAsk(q1.id))
                    assertEquals(listOf(q2.id, q3.id), core.ask.queuedAsks().map { item -> item.id })

                    // Subsequent drainQueuedAsks() while consent is withdrawn returns CloudConsentRequired with ZERO Engine calls.
                    val blockedDrain = core.ask.drainQueuedAsks()
                    assertEquals(
                        CoreError.CloudConsentRequired,
                        assertIs<DrainQueuedAsksOutcome.Failed>(blockedDrain).error,
                    )
                    assertEquals(listOf(q1.id), engine.submittedAsks.map { req -> req.askId })

                    // Case 4: Explicit cancelAsk(askId) cancels an active ask cleanly.
                    core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    core.learner.setProcessingMode(ProcessingMode.CLOUD).requireLearner()
                    engine.cancelledAskIds.clear()
                    startedSignal = CompletableDeferred()
                    releaseSignal = CompletableDeferred()

                    val askDeferred4 =
                        async {
                            core.ask.submitDirectAsk(questionText = "Explicit cancel ask")
                        }
                    val inFlightReq4 = startedSignal.await()
                    val cancelledRecord = core.ask.cancelAsk(inFlightReq4.askId).requireCancelled()
                    assertEquals(AskStatus.CANCELLED, cancelledRecord.status)

                    val result4 = askDeferred4.await()
                    assertIs<AskDirectSubmissionOutcome.Failed>(result4)
                    assertEquals(listOf(inFlightReq4.askId), engine.cancelledAskIds)
                    assertNull(core.ask.responseForAsk(inFlightReq4.askId))
                }
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun emitsQueuedAsksAndLearnerStateThroughScopedModulesAndValidatesGuards() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_765_600_000_000L, tzOffsetMinutes = 420)

                // Guard checks with default engine = null (100% backwards-compatible constructor).
                val coreWithoutEngine = WordwayCore(driver = it, clock = clock)
                // Missing active track returns NoActiveTrack.
                assertEquals(
                    CoreError.NoActiveTrack,
                    assertIs<AskDirectSubmissionOutcome.Failed>(
                        coreWithoutEngine.ask.submitDirectAsk(questionText = "No track yet"),
                    ).error,
                )
                // Cloud consent check fires BEFORE EngineNotConfigured or NoActiveTrack.
                assertEquals(
                    CoreError.CloudConsentRequired,
                    assertIs<AskDirectSubmissionOutcome.Failed>(
                        coreWithoutEngine.ask.submitDirectAsk(
                            questionText = "Cloud no consent",
                            processingMode = ProcessingMode.CLOUD,
                        ),
                    ).error,
                )
                coreWithoutEngine.learner.createTrack(TargetLanguage.EN, Level.A1).requireTrack()
                // Blank question + null audio returns InvalidAsk.
                assertIs<CoreError.InvalidAsk>(
                    assertIs<AskDirectSubmissionOutcome.Failed>(
                        coreWithoutEngine.ask.submitDirectAsk(questionText = "   ", audioUri = null),
                    ).error,
                )
                // Missing engine returns EngineNotConfigured.
                assertEquals(
                    CoreError.EngineNotConfigured,
                    assertIs<AskDirectSubmissionOutcome.Failed>(
                        coreWithoutEngine.ask.submitDirectAsk(questionText = "Offline with no engine"),
                    ).error,
                )
                coreWithoutEngine.close()

                // Now wire FakeEngine and observe live emissions through core.ask.state and core.learner.state.
                val engine = FakeEngine()
                val core = WordwayCore(driver = it, clock = clock, engine = engine)
                val askEmissions = mutableListOf<AskSessionState>()
                val learnerEmissions = mutableListOf<LearnerSlice>()
                val askCollectJob =
                    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                        core.ask.state.collect { snapshot -> askEmissions.add(snapshot) }
                    }
                val learnerCollectJob =
                    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                        core.learner.state.collect { snapshot -> learnerEmissions.add(snapshot) }
                    }

                try {
                    // Submitting Cloud Ask without consent returns CloudConsentRequired without queueing.
                    val blocked =
                        core.ask.submitDirectAsk(questionText = "Blocked", processingMode = ProcessingMode.CLOUD)
                    val blockedFailure = assertIs<AskDirectSubmissionOutcome.Failed>(blocked)
                    assertEquals(CoreError.CloudConsentRequired, blockedFailure.error)
                    assertTrue(blockedFailure.messageVi.isNotBlank())
                    assertEquals(0, askEmissions.last().queuedAskCount)

                    // Grant Cloud consent, switch to Cloud, capture 2 offline asks -> ask.state emits live counts.
                    core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    core.learner.setProcessingMode(ProcessingMode.CLOUD).requireLearner()
                    val q1 =
                        assertIs<AskSubmissionOutcome.Queued>(
                            core.ask
                                .submitDirectAsk(questionText = "Slice offline 1", isOffline = true)
                                .requireOutcome(),
                        ).queuedAsk
                    assertEquals(1, askEmissions.last().queuedAskCount)

                    core.ask.submitDirectAsk(questionText = "Slice offline 2", isOffline = true).requireOutcome()
                    assertEquals(2, askEmissions.last().queuedAskCount)

                    // Deleting q1 updates ask.state.queuedAskCount to 1.
                    assertIs<DeleteQueuedAskOutcome.Deleted>(core.ask.deleteQueuedAsk(q1.id))
                    assertEquals(1, askEmissions.last().queuedAskCount)

                    // Draining completes the remaining queued ask and emits queuedAskCount == 0.
                    val drained = core.ask.drainQueuedAsks().requireDrained()
                    assertEquals(1, drained.completedCount)
                    assertEquals(0, askEmissions.last().queuedAskCount)

                    // Withdrawing non-Cloud consent does NOT cancel an in-flight Cloud ask!
                    val started = CompletableDeferred<Unit>()
                    val release = CompletableDeferred<Unit>()
                    engine.onSubmitAsk = { req ->
                        started.complete(Unit)
                        release.await()
                        FakeEngine.defaultAskSuccess(req)
                    }
                    val inFlight = async { core.ask.submitDirectAsk(questionText = "Should stay alive") }
                    started.await()
                    core.learner.recordConsent(ConsentType.ANONYMOUS_ANALYTICS, ConsentDecision.WITHDRAWN)
                    release.complete(Unit)
                    assertIs<AskSubmissionOutcome.Completed>(inFlight.await().requireOutcome())
                    assertEquals(emptyList(), engine.cancelledAskIds)

                    // Withdrawing Cloud consent via LearnerModule reverts to OFFLINE.
                    core.learner.withdrawCloudConsent()
                    assertFalse(learnerEmissions.last().isCloudConsentActive)
                    assertEquals(ProcessingMode.OFFLINE, learnerEmissions.last().processingMode)
                } finally {
                    askCollectJob.cancel()
                    learnerCollectJob.cancel()
                    core.close()
                }
            }
        }

    @Test
    fun tracksScenarioSessionLifecycleLinksAsksViaForeignKeyAndIncrementsTurnCount() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_765_700_000_000L, tzOffsetMinutes = 420)
                val engine = FakeEngine()
                val (enTrack, session, turn1) =
                    WordwayCore(driver = it, clock = clock, engine = engine).use { core ->
                        val enTrack = core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()
                        val jaTrack =
                            core.learner
                                .createTrack(
                                    TargetLanguage.JA,
                                    Level.A1,
                                    activate = false,
                                ).requireTrack()

                        // Blank scenario_code is rejected cleanly.
                        assertIs<CoreError.InvalidScenarioSession>(
                            assertIs<ScenarioSessionOutcome.Failed>(core.ask.startScenarioSession("   ")).error,
                        )

                        // Start an active ScenarioSession on EN track.
                        val session = core.ask.startScenarioSession("cafe_order").requireSession()
                        assertEquals(enTrack.id, session.trackId)
                        assertEquals("cafe_order", session.scenarioCode)
                        assertEquals(0, session.turnCount)
                        assertEquals(ScenarioSessionStatus.ACTIVE, session.status)

                        // Unknown scenarioId fails cleanly instead of leaking raw FK error.
                        assertEquals(
                            CoreError.ScenarioSessionNotFound("unknown-scenario"),
                            assertIs<AskDirectSubmissionOutcome.Failed>(
                                core.ask.submitDirectAsk(questionText = "Hello", scenarioId = "unknown-scenario"),
                            ).error,
                        )

                        // Using EN scenario session on JA track is also rejected cleanly.
                        assertEquals(
                            CoreError.ScenarioSessionNotFound(session.id),
                            assertIs<AskDirectSubmissionOutcome.Failed>(
                                core.ask.submitDirectAsk(
                                    questionText = "こんにちは",
                                    scenarioId = session.id,
                                    trackId = jaTrack.id,
                                ),
                            ).error,
                        )

                        // Submitting an Ask linked to the ScenarioSession succeeds and increments turnCount.
                        clock.advanceMinutes(1)
                        val turn1 =
                            assertIs<AskSubmissionOutcome.Completed>(
                                core.ask
                                    .submitDirectAsk(
                                        questionText = "Can I order a latte?",
                                        scenarioId = session.id,
                                    ).requireOutcome(),
                            )
                        assertEquals(session.id, turn1.ask.scenarioId)
                        assertEquals(session.id, engine.submittedAsks.single().scenarioId)
                        assertEquals(1, core.ask.scenarioSession(session.id)?.turnCount)

                        // Complete session and verify persistence across restart.
                        clock.advanceMinutes(2)
                        val completed = core.ask.completeScenarioSession(session.id).requireSession()
                        assertEquals(ScenarioSessionStatus.COMPLETED, completed.status)
                        assertEquals(1, completed.turnCount)
                        Triple(enTrack, session, turn1)
                    }

                WordwayCore(driver = it, clock = clock, engine = engine).use { restarted ->
                    val persisted = assertNotNull(restarted.ask.scenarioSession(session.id))
                    assertEquals(ScenarioSessionStatus.COMPLETED, persisted.status)
                    assertEquals(1, persisted.turnCount)
                    assertEquals(session.id, restarted.ask.askById(turn1.ask.id)?.scenarioId)

                    // Abandoning a second session persists ABANDONED status cleanly.
                    val second = restarted.ask.startScenarioSession("hotel_checkin").requireSession()
                    val abandoned = restarted.ask.abandonScenarioSession(second.id).requireSession()
                    assertEquals(ScenarioSessionStatus.ABANDONED, abandoned.status)
                    assertEquals(2, restarted.ask.scenarioSessions(enTrack.id).size)
                }
            }
        }

    @Test
    fun streamsLanguageSegmentedResponsesProgressivelyRespectsConsentPersistsAndTriggersAutoSave() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_765_800_000_000L, tzOffsetMinutes = 420)
                val firstSegmentObserved = CompletableDeferred<Unit>()
                val releaseRemainingSegments = CompletableDeferred<Unit>()
                val engine =
                    FakeStreamingEngine(
                        onStreamAsk = { req ->
                            flow {
                                val success = FakeEngine.defaultAskSuccess(req, term = "kettle", sense = "ấm đun nước")
                                // Emit segment 0 immediately and pause before segment 1 to prove progressive streaming!
                                emit(
                                    EngineAskEvent.Segment(
                                        req.askId,
                                        success.response.responseId,
                                        success.response.segments[0],
                                    ),
                                )
                                releaseRemainingSegments.await()
                                emit(
                                    EngineAskEvent.Segment(
                                        req.askId,
                                        success.response.responseId,
                                        success.response.segments[1],
                                    ),
                                )
                                emit(
                                    EngineAskEvent.Segment(
                                        req.askId,
                                        success.response.responseId,
                                        success.response.segments[2],
                                    ),
                                )
                                emit(EngineAskEvent.ResponseCompleted(success.response))
                                emit(
                                    EngineAskEvent.CardCandidatesReady(
                                        req.askId,
                                        success.response.responseId,
                                        success.cardCandidates,
                                    ),
                                )
                            }
                        },
                    )
                WordwayCore(driver = it, clock = clock, engine = engine).use { core ->
                    core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()
                    core.learner.setAutoSave(true)

                    // 1. AC-03.1: Cloud streamAsk without consent fails immediately with ZERO engine calls.
                    val blockedEvents =
                        core.ask
                            .streamAsk(
                                questionText = "Cái này là gì?",
                                processingMode = ProcessingMode.CLOUD,
                            ).toList()
                    assertEquals(listOf(AskStreamEvent.Failed(CoreError.CloudConsentRequired)), blockedEvents)
                    assertEquals(0, engine.streamedAsks.size)

                    // 2. Offline streamAsk emits Segment 0 progressively BEFORE stream completes, then persists & auto-saves!
                    val observed = mutableListOf<AskStreamEvent>()
                    val collectorJob =
                        async {
                            core.ask
                                .streamAsk(
                                    questionText = "Cái ấm này gọi là gì?",
                                    photoUri = "file:///photos/kettle.jpg",
                                ).collect { event ->
                                    observed.add(event)
                                    if (event is AskStreamEvent.Segment && event.segment.seq == 0) {
                                        firstSegmentObserved.complete(Unit)
                                    }
                                }
                        }

                    // Prove Segment 0 reached caller BEFORE remaining segments were even produced!
                    firstSegmentObserved.await()
                    assertEquals(1, observed.size)
                    val seg0 = assertIs<AskStreamEvent.Segment>(observed.single())
                    assertEquals(LanguageCode.VI, seg0.segment.lang)
                    assertNull(core.ask.responseForAsk(seg0.askId))

                    // Release remaining segments and await stream completion.
                    releaseRemainingSegments.complete(Unit)
                    collectorJob.await()

                    assertEquals(6, observed.size)
                    assertEquals(
                        listOf(LanguageCode.VI, LanguageCode.EN, LanguageCode.VI),
                        observed.take(3).map { (it as AskStreamEvent.Segment).segment.lang },
                    )
                    assertIs<AskStreamEvent.ResponseCompleted>(observed[3])
                    assertIs<AskStreamEvent.CardCandidatesReady>(observed[4])
                    val completedEvent = assertIs<AskStreamEvent.Completed>(observed[5])
                    assertEquals(AskStatus.COMPLETED, completedEvent.outcome.ask.status)
                    val autoSaved = assertIs<AutoSaveOutcome.AutoSaved>(completedEvent.outcome.autoSaveOutcome)
                    assertEquals("kettle", autoSaved.card.canonicalTerm)
                    assertEquals("file:///photos/kettle.jpg", autoSaved.card.coverPhoto?.uri)
                    assertEquals(1, core.cards.savedCardCount())
                    assertNotNull(core.ask.responseForAsk(completedEvent.outcome.ask.id))

                    // 3. EC-27: Withdrawing Cloud consent mid-stream cancels engine and persists ZERO Response!
                    core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    core.learner.setProcessingMode(ProcessingMode.CLOUD).requireLearner()

                    val cloudSeg0Observed = CompletableDeferred<String>()
                    val neverRelease = CompletableDeferred<Unit>()
                    engine.onStreamAsk = { req ->
                        flow {
                            val success = FakeEngine.defaultAskSuccess(req, term = "mug", sense = "ca uống nước")
                            emit(
                                EngineAskEvent.Segment(
                                    req.askId,
                                    success.response.responseId,
                                    success.response.segments[0],
                                ),
                            )
                            neverRelease.await()
                        }
                    }

                    val cloudEvents = mutableListOf<AskStreamEvent>()
                    val cloudStreamJob =
                        async {
                            core.ask.streamAsk(questionText = "In-flight streaming Cloud ask").collect { event ->
                                cloudEvents.add(event)
                                if (event is AskStreamEvent.Segment) {
                                    cloudSeg0Observed.complete(event.askId)
                                }
                            }
                        }

                    val inFlightStreamAskId = cloudSeg0Observed.await()
                    core.learner.withdrawCloudConsent()
                    cloudStreamJob.await()

                    assertEquals(listOf(inFlightStreamAskId), engine.cancelledAskIds)
                    assertEquals(AskStatus.CANCELLED, core.ask.askById(inFlightStreamAskId)?.status)
                    assertNull(core.ask.responseForAsk(inFlightStreamAskId))
                    assertEquals(AskStreamEvent.Failed(CoreError.CloudConsentRequired), cloudEvents.last())
                    assertEquals(1, core.cards.savedCardCount())
                }
            }
        }

    @Test
    fun autoSavesSingleUniqueCandidateOnSubmitAskAndDrainQueuedAsksWhenEnabled() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_765_900_000_000L, tzOffsetMinutes = 420)
                var nextCandidates: (EngineAskRequest) -> List<CardCandidateContract> = { req ->
                    FakeEngine.defaultAskSuccess(req, term = "teapot", sense = "ấm trà").cardCandidates
                }
                val engine =
                    FakeEngine(
                        onSubmitAsk = { req ->
                            val base = FakeEngine.defaultAskSuccess(req, term = "teapot", sense = "ấm trà")
                            base.copy(cardCandidates = nextCandidates(req))
                        },
                    )
                WordwayCore(driver = it, clock = clock, engine = engine).use { core ->
                    val enTrack = core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()
                    val jaTrack = core.learner.createTrack(TargetLanguage.JA, Level.A1, activate = false).requireTrack()
                    val enTrip = core.cards.createTrip("Hanoi Walk", "2026-12-01", "2026-12-10").requireTrip()

                    // 1. With autoSave OFF (default), submitDirectAsk completes with autoSaveOutcome = null and saves 0 cards.
                    val manualOutcome =
                        assertIs<AskSubmissionOutcome.Completed>(
                            core.ask
                                .submitDirectAsk(
                                    questionText = "What is this?",
                                    photoUri = "file:///photos/teapot-0.jpg",
                                ).requireOutcome(),
                        )
                    assertNull(manualOutcome.autoSaveOutcome)
                    assertEquals(0, core.cards.savedCardCount())

                    // 2. Enable autoSave -> single unique candidate auto-saves with Photo & active Trip!
                    core.learner.setAutoSave(true)
                    val autoOutcome =
                        assertIs<AskSubmissionOutcome.Completed>(
                            core.ask
                                .submitDirectAsk(
                                    questionText = "What is this?",
                                    photoUri = "file:///photos/teapot-1.jpg",
                                ).requireOutcome(),
                        )
                    val saved = assertIs<AutoSaveOutcome.AutoSaved>(autoOutcome.autoSaveOutcome).card
                    assertEquals("teapot", saved.canonicalTerm)
                    assertEquals("file:///photos/teapot-1.jpg", saved.coverPhoto?.uri)
                    assertEquals(enTrip.id, saved.tripId)
                    assertEquals(1, core.cards.savedCardCount())
                    assertEquals(1, core.cards.state.value.savedCardCount)
                    assertEquals(1, core.learner.streak().currentCount)

                    // 3. Repeating same term collides -> ManualConfirmationRequired, no duplicate created.
                    val collisionOutcome =
                        assertIs<AskSubmissionOutcome.Completed>(
                            core.ask
                                .submitDirectAsk(
                                    questionText = "Another teapot",
                                    photoUri = "file:///photos/teapot-2.jpg",
                                ).requireOutcome(),
                        )
                    val collision =
                        assertIs<AutoSaveOutcome.ManualConfirmationRequired>(collisionOutcome.autoSaveOutcome)
                    assertEquals(AutoSaveSkipReason.CANONICAL_TERM_COLLISION, collision.reason)
                    assertEquals(1, core.cards.savedCardCount())

                    // 4. Multi-candidate response -> ManualConfirmationRequired (MULTIPLE_CANDIDATES), never auto-saves.
                    nextCandidates = { req ->
                        listOf(
                            CardCandidateContract(
                                term = "pho",
                                canonicalTerm = "pho",
                                partOfSpeech = PartOfSpeech.NOUN,
                                sense = "phở",
                                phonetic = "/fɜː/",
                                example = CardExample("I love pho.", "Tôi thích phở."),
                                topic = "Food",
                                difficulty = Difficulty.A1,
                                targetLanguage = req.targetLanguage,
                                nativeLanguage = LanguageCode.VI,
                            ),
                            CardCandidateContract(
                                term = "banh mi",
                                canonicalTerm = "banh mi",
                                partOfSpeech = PartOfSpeech.NOUN,
                                sense = "bánh mì",
                                phonetic = "/bɑːn miː/",
                                example = CardExample("This banh mi is crisp.", "Ổ bánh mì này giòn."),
                                topic = "Food",
                                difficulty = Difficulty.A1,
                                targetLanguage = req.targetLanguage,
                                nativeLanguage = LanguageCode.VI,
                            ),
                        )
                    }
                    val multiOutcome =
                        assertIs<AskSubmissionOutcome.Completed>(
                            core.ask.submitDirectAsk(questionText = "Read menu").requireOutcome(),
                        )
                    val multiSkip = assertIs<AutoSaveOutcome.ManualConfirmationRequired>(multiOutcome.autoSaveOutcome)
                    assertEquals(AutoSaveSkipReason.MULTIPLE_CANDIDATES, multiSkip.reason)
                    assertEquals(1, core.cards.savedCardCount())

                    // 5. Draining a QueuedAsk captured on JA track while EN is active auto-saves onto JA track!
                    core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    core.learner.setProcessingMode(ProcessingMode.CLOUD).requireLearner()
                    core.learner.switchActiveTrack(jaTrack.id).requireTrack()
                    core.ask
                        .submitDirectAsk(
                            questionText = "これは何ですか",
                            photoUri = "file:///photos/ocha.jpg",
                            isOffline = true,
                        ).requireOutcome()

                    // Switch back to EN before draining!
                    core.learner.switchActiveTrack(enTrack.id).requireTrack()
                    nextCandidates = { req ->
                        FakeEngine.defaultAskSuccess(req, term = "お茶", sense = "trà").cardCandidates
                    }
                    val drainResult = core.ask.drainQueuedAsks().requireDrained()
                    assertEquals(1, drainResult.completedCount)
                    assertEquals(1, drainResult.autoSavedCardIds.size)
                    val autoSavedCardId = drainResult.autoSavedCardIds.single()
                    // EN track still has only 1 card; JA track has the auto-saved card!
                    assertEquals(1, core.cards.savedCardCount())
                    core.learner.switchActiveTrack(jaTrack.id).requireTrack()
                    assertEquals(1, core.cards.savedCardCount())
                    val drainedCard = assertNotNull(core.cards.card(autoSavedCardId))
                    assertEquals(jaTrack.id, drainedCard.trackId)
                    assertEquals("お茶", drainedCard.canonicalTerm)
                    assertEquals("file:///photos/ocha.jpg", drainedCard.coverPhoto?.uri)
                }
            }
        }

    @Test
    fun withdrawingCloudConsentCancelsInFlightCloudPronunciationAssessmentImmediately() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_765_950_000_000L, tzOffsetMinutes = 420)
                var pronStarted = CompletableDeferred<EnginePronunciationRequest>()
                var pronRelease = CompletableDeferred<Unit>()
                val engine =
                    FakeEngine(
                        onAssessPronunciation = { req ->
                            pronStarted.complete(req)
                            pronRelease.await()
                            FakeEngine.defaultPronunciationSuccess(req)
                        },
                    )
                WordwayCore(driver = it, clock = clock, engine = engine).use { core ->
                    core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()
                    core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    core.learner.setProcessingMode(ProcessingMode.CLOUD).requireLearner()

                    // Case 1: suspend withdrawCloudConsent() cancels in-flight Cloud assessPronunciation immediately (EC-27).
                    val pronDeferred1 =
                        async {
                            core.ask.assessPronunciation(
                                referenceTerm = "three",
                                audioUri = "file:///audio/three-cloud-1.wav",
                            )
                        }
                    val inFlightPron1 = pronStarted.await()
                    core.learner.withdrawCloudConsent()

                    val pronResult1 = pronDeferred1.await()
                    assertEquals(
                        CoreError.CloudConsentRequired,
                        assertIs<PronunciationAssessOutcome.Failed>(pronResult1).error,
                    )
                    assertEquals(listOf(inFlightPron1.attemptId), engine.cancelledPronunciationIds)
                    assertEquals(ProcessingMode.OFFLINE, core.learner.state.value.processingMode)

                    // Case 2: synchronous recordConsent(CLOUD_PROCESSING, WITHDRAWN) also cancels in-flight Cloud pronunciation!
                    core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    core.learner.setProcessingMode(ProcessingMode.CLOUD).requireLearner()
                    pronStarted = CompletableDeferred()
                    pronRelease = CompletableDeferred()

                    val pronDeferred2 =
                        async {
                            core.ask.assessPronunciation(
                                referenceTerm = "cup",
                                audioUri = "file:///audio/cup-cloud-2.wav",
                            )
                        }
                    val inFlightPron2 = pronStarted.await()
                    core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.WITHDRAWN)

                    val pronResult2 = pronDeferred2.await()
                    assertEquals(
                        CoreError.CloudConsentRequired,
                        assertIs<PronunciationAssessOutcome.Failed>(pronResult2).error,
                    )
                    assertEquals(
                        listOf(inFlightPron1.attemptId, inFlightPron2.attemptId),
                        engine.cancelledPronunciationIds,
                    )

                    // Case 3: Withdrawing Cloud consent does NOT cancel an in-flight OFFLINE pronunciation assessment!
                    core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    pronStarted = CompletableDeferred()
                    pronRelease = CompletableDeferred()
                    engine.cancelledPronunciationIds.clear()

                    val offlinePronDeferred =
                        async {
                            core.ask.assessPronunciation(
                                referenceTerm = "cup",
                                audioUri = "file:///audio/cup-offline.wav",
                                processingMode = ProcessingMode.OFFLINE,
                            )
                        }
                    pronStarted.await()
                    core.learner.withdrawCloudConsent()
                    pronRelease.complete(Unit)

                    val offlineResult = offlinePronDeferred.await().requireAssessment()
                    assertEquals(Band.GOOD, offlineResult.band)
                    assertEquals(emptyList(), engine.cancelledPronunciationIds)
                }
            }
        }
}
