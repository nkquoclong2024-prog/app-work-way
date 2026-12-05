package com.wordway.shared.core.engine

import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.LanguageCode
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.ConsentDecision
import com.wordway.shared.core.ConsentType
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.FakeClock
import com.wordway.shared.core.Level
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayUiState
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.cards.AutoSaveOutcome
import com.wordway.shared.core.cards.AutoSaveSkipReason
import com.wordway.shared.core.getOrThrow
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
    @Test
    fun blocksCloudAskAndPronunciationWithoutConsentAndDispatchesWhenConsented() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_765_000_000_000L, tzOffsetMinutes = 420)
                val engine = FakeEngine()
                val core = WordwayCore(driver = it, clock = clock, engine = engine)
                val enTrack = core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

                // AC-03.1: Cloud Ask without active CLOUD_PROCESSING consent fails with ZERO Engine calls.
                val blockedAsk =
                    core.submitAsk(
                        questionText = "Cái này gọi là gì?",
                        photoUri = "file:///photos/cup.jpg",
                        processingMode = ProcessingMode.CLOUD,
                    )
                assertEquals(CoreResult.Failure(CoreError.CloudConsentRequired), blockedAsk)
                assertEquals(0, engine.submittedAsks.size)

                // AC-03.1: Cloud offline enqueue without consent is also blocked with ZERO Engine calls.
                val blockedOfflineCloudAsk =
                    core.submitAsk(
                        questionText = "Cái này gọi là gì?",
                        photoUri = "file:///photos/cup.jpg",
                        processingMode = ProcessingMode.CLOUD,
                        isOffline = true,
                    )
                assertEquals(CoreResult.Failure(CoreError.CloudConsentRequired), blockedOfflineCloudAsk)
                assertEquals(0, engine.submittedAsks.size)
                assertEquals(0, core.state.value.queuedAskCount)

                // AC-03.1: Cloud PronunciationAttempt without consent fails with ZERO Engine calls.
                val blockedPronunciation =
                    core.assessPronunciation(
                        referenceTerm = "cup",
                        audioUri = "file:///audio/cup.wav",
                        processingMode = ProcessingMode.CLOUD,
                    )
                assertEquals(CoreResult.Failure(CoreError.CloudConsentRequired), blockedPronunciation)
                assertEquals(0, engine.pronunciationRequests.size)

                // Offline Ask and Offline PronunciationAttempt work without Cloud consent.
                val offlineOutcome =
                    core
                        .submitAsk(
                            questionText = "Cái này gọi là gì?",
                            photoUri = "file:///photos/cup.jpg",
                        ).getOrThrow()
                val offlineCompleted = assertIs<AskSubmissionOutcome.Completed>(offlineOutcome)
                assertEquals(ProcessingMode.OFFLINE, offlineCompleted.ask.processingMode)
                assertEquals(AskStatus.COMPLETED, offlineCompleted.ask.status)
                assertEquals(enTrack.id, offlineCompleted.ask.trackId)
                assertEquals(3, offlineCompleted.response.segments.size)
                assertEquals(listOf("cup"), offlineCompleted.cardCandidates.map { candidate -> candidate.term })
                assertEquals(1, engine.submittedAsks.size)
                assertEquals(ProcessingMode.OFFLINE, engine.submittedAsks.single().processingMode)

                val offlineAssessment =
                    core
                        .assessPronunciation(
                            referenceTerm = "cup",
                            audioUri = "file:///audio/cup-offline.wav",
                        ).getOrThrow()
                assertEquals(Band.GOOD, offlineAssessment.band)
                assertEquals(1, engine.pronunciationRequests.size)
                assertEquals(ProcessingMode.OFFLINE, engine.pronunciationRequests.single().processingMode)

                // Granting CLOUD_PROCESSING unlocks Cloud Ask and Cloud PronunciationAttempt.
                clock.advanceMinutes(1)
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                core.setProcessingMode(ProcessingMode.CLOUD).getOrThrow()

                val cloudOutcome =
                    core
                        .submitAsk(
                            questionText = "Cái cốc này dùng thế nào?",
                            photoUri = "file:///photos/cup-cloud.jpg",
                        ).getOrThrow()
                val cloudCompleted = assertIs<AskSubmissionOutcome.Completed>(cloudOutcome)
                assertEquals(ProcessingMode.CLOUD, cloudCompleted.ask.processingMode)
                assertEquals(AskStatus.COMPLETED, cloudCompleted.ask.status)
                assertEquals(2, engine.submittedAsks.size)
                assertEquals(ProcessingMode.CLOUD, engine.submittedAsks.last().processingMode)
                assertEquals(cloudCompleted.ask.idempotencyKey, engine.submittedAsks.last().idempotencyKey)

                val cloudAssessment =
                    core
                        .assessPronunciation(
                            referenceTerm = "cup",
                            audioUri = "file:///audio/cup-cloud.wav",
                        ).getOrThrow()
                assertEquals(Band.GOOD, cloudAssessment.band)
                assertEquals(2, engine.pronunciationRequests.size)
                assertEquals(ProcessingMode.CLOUD, engine.pronunciationRequests.last().processingMode)

                // Completed Ask and Response + CardCandidates persist cleanly across restart.
                val restarted = WordwayCore(driver = it, clock = clock, engine = engine)
                val persistedAsk = restarted.askById(cloudCompleted.ask.id)
                assertNotNull(persistedAsk)
                assertEquals(AskStatus.COMPLETED, persistedAsk.status)
                assertEquals(cloudCompleted.ask.idempotencyKey, persistedAsk.idempotencyKey)

                val persistedResponse = restarted.responseForAsk(cloudCompleted.ask.id)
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
                val core = WordwayCore(driver = it, clock = clock, engine = engine)
                val enTrack = core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
                val jaTrack = core.createTrack(TargetLanguage.JA, Level.B1, activate = false).getOrThrow()

                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                core.setProcessingMode(ProcessingMode.CLOUD).getOrThrow()

                // Capture 2 offline Cloud asks on EN track and 1 on JA track (AC-03.2, EC-14).
                val q1 =
                    assertIs<AskSubmissionOutcome.Queued>(
                        core
                            .submitAsk(
                                questionText = "First EN ask",
                                photoUri = "file:///photos/1.jpg",
                                isOffline = true,
                            ).getOrThrow(),
                    ).queuedAsk

                // Same millisecond capture tests deterministic FIFO ordering via seq!
                val q2 =
                    assertIs<AskSubmissionOutcome.Queued>(
                        core
                            .submitAsk(
                                questionText = "Second EN ask",
                                photoUri = "file:///photos/2.jpg",
                                isOffline = true,
                            ).getOrThrow(),
                    ).queuedAsk

                core.switchActiveTrack(jaTrack.id).getOrThrow()
                clock.advanceMinutes(1)
                val q3 =
                    assertIs<AskSubmissionOutcome.Queued>(
                        core
                            .submitAsk(
                                questionText = "Third JA ask",
                                photoUri = "file:///photos/3.jpg",
                                isOffline = true,
                            ).getOrThrow(),
                    ).queuedAsk

                // Zero Engine calls occurred while offline; all 3 QueuedAsks visible in WordwayCore state.
                assertEquals(0, engine.submittedAsks.size)
                assertEquals(3, core.state.value.queuedAskCount)
                assertEquals(
                    listOf(q1.id, q2.id, q3.id),
                    core.state.value.queuedAsks
                        .map { item -> item.id },
                )
                assertEquals(baseTime + 7L * 24 * 60 * 60 * 1000L, q1.expiresAtUtcMs)
                assertEquals(3, setOf(q1.idempotencyKey, q2.idempotencyKey, q3.idempotencyKey).size)
                assertEquals(listOf(q1.id, q2.id), core.queuedAsks(trackId = enTrack.id).map { item -> item.id })
                assertEquals(listOf(q3.id), core.queuedAsks(trackId = jaTrack.id).map { item -> item.id })

                // Restarting WordwayCore preserves the 3 QueuedAsks and their Idempotency-Keys.
                val restarted = WordwayCore(driver = it, clock = clock, engine = engine)
                assertEquals(3, restarted.state.value.queuedAskCount)
                assertEquals(
                    listOf(q1.idempotencyKey, q2.idempotencyKey, q3.idempotencyKey),
                    restarted.queuedAsks().map { item -> item.idempotencyKey },
                )

                // Reconnect and drain sequentially FIFO; switch back to EN first to verify JA ask still uses JA track!
                restarted.switchActiveTrack(enTrack.id).getOrThrow()
                val drainResult = restarted.drainQueuedAsks().getOrThrow()

                assertEquals(3, drainResult.completed.size)
                assertEquals(emptyList(), drainResult.expiredIds)
                assertEquals(emptyList(), drainResult.failedIds)
                assertEquals(0, drainResult.remainingQueuedCount)
                assertEquals(0, restarted.state.value.queuedAskCount)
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
                    assertEquals(AskStatus.COMPLETED, restarted.askById(id)?.status)
                    assertNotNull(restarted.responseForAsk(id))
                }

                val secondDrain = restarted.drainQueuedAsks().getOrThrow()
                assertEquals(0, secondDrain.completed.size)
                assertEquals(3, engine.submittedAsks.size)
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
                val core = WordwayCore(driver = it, clock = clock, engine = engine)
                core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                core.setProcessingMode(ProcessingMode.CLOUD).getOrThrow()

                // 1. Transient 503 during online Cloud submitAsk enqueues the Ask preserving its Idempotency-Key (EC-21, F-39).
                val transientOutcome =
                    core
                        .submitAsk(
                            questionText = "Transient 503 ask",
                            photoUri = "file:///photos/503.jpg",
                        ).getOrThrow()
                val queuedFrom503 = assertIs<AskSubmissionOutcome.Queued>(transientOutcome)
                assertIs<EngineFailure.ServerUnavailable>(queuedFrom503.reason)
                assertEquals(1, engine.submittedAsks.size)
                val originalIdempotencyKey = engine.submittedAsks.single().idempotencyKey
                assertEquals(originalIdempotencyKey, queuedFrom503.queuedAsk.idempotencyKey)
                assertEquals(baseTime + 7L * 24 * 60 * 60 * 1000L, queuedFrom503.queuedAsk.expiresAtUtcMs)
                assertEquals(1, core.state.value.queuedAskCount)

                // 2. Permanent failure (PolicyViolation) is NEVER enqueued in Cloud mode (EC-26).
                nextAction = { req ->
                    EngineAskResult.Failure(req.askId, req.idempotencyKey, EngineFailure.PolicyViolation())
                }
                val permanentResult =
                    core.submitAsk(
                        questionText = "Unsafe photo ask",
                        photoUri = "file:///photos/unsafe.jpg",
                    )
                assertIs<CoreResult.Failure>(permanentResult)
                val engineErr = assertIs<CoreError.EngineRequestFailed>(permanentResult.error)
                assertIs<EngineFailure.PolicyViolation>(engineErr.failure)
                assertEquals(1, core.state.value.queuedAskCount)

                // 3. Offline mode failure is NEVER enqueued into Cloud QueuedAsk queue.
                nextAction = { req ->
                    EngineAskResult.Failure(req.askId, req.idempotencyKey, EngineFailure.NetworkUnavailable())
                }
                val offlineFailure =
                    core.submitAsk(
                        questionText = "Local failure",
                        processingMode = ProcessingMode.OFFLINE,
                    )
                assertIs<CoreResult.Failure>(offlineFailure)
                assertEquals(1, core.state.value.queuedAskCount)

                // 4. Add 2 more offline Cloud asks so queue has [q1 (from 503), q2, q3].
                clock.advanceMinutes(1)
                val q2 =
                    assertIs<AskSubmissionOutcome.Queued>(
                        core.submitAsk(questionText = "Second queued", isOffline = true).getOrThrow(),
                    ).queuedAsk
                clock.advanceMinutes(1)
                val q3 =
                    assertIs<AskSubmissionOutcome.Queued>(
                        core.submitAsk(questionText = "Third queued", isOffline = true).getOrThrow(),
                    ).queuedAsk
                assertEquals(3, core.state.value.queuedAskCount)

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
                val partialDrain = core.drainQueuedAsks().getOrThrow()
                assertEquals(listOf(queuedFrom503.queuedAsk.id), partialDrain.completed.map { item -> item.ask.id })
                assertIs<EngineFailure.Timeout>(partialDrain.stoppedByTransientFailure)
                assertEquals(2, partialDrain.remainingQueuedCount)
                assertEquals(listOf(q2.id, q3.id), core.queuedAsks().map { item -> item.id })
                // q1 forwarded its EXACT original Idempotency-Key from the initial 503 attempt; q3 was NOT sent!
                assertEquals(listOf(queuedFrom503.queuedAsk.id, q2.id), engine.submittedAsks.map { req -> req.askId })
                assertEquals(originalIdempotencyKey, engine.submittedAsks[0].idempotencyKey)
                assertEquals(q2.idempotencyKey, engine.submittedAsks[1].idempotencyKey)

                // 6. Next drain: q2 fails permanently (PolicyViolation) -> marked FAILED, q3 still succeeds!
                engine.submittedAsks.clear()
                nextAction = { req ->
                    when (req.askId) {
                        q2.id -> EngineAskResult.Failure(req.askId, req.idempotencyKey, EngineFailure.PolicyViolation())
                        else -> FakeEngine.defaultAskSuccess(req, term = "plate", sense = "cái đĩa")
                    }
                }
                val finalDrain = core.drainQueuedAsks().getOrThrow()
                assertEquals(listOf(q3.id), finalDrain.completed.map { item -> item.ask.id })
                assertEquals(listOf(q2.id), finalDrain.failedIds)
                assertEquals(0, finalDrain.remainingQueuedCount)
                assertEquals(AskStatus.FAILED, core.askById(q2.id)?.status)
                assertEquals(AskStatus.COMPLETED, core.askById(q3.id)?.status)
                // Retry of q2 forwarded the exact same persisted Idempotency-Key!
                assertEquals(q2.idempotencyKey, engine.submittedAsks[0].idempotencyKey)
                assertEquals(q3.idempotencyKey, engine.submittedAsks[1].idempotencyKey)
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
                val core = WordwayCore(driver = it, clock = clock, engine = engine)
                core.createTrack(TargetLanguage.EN, Level.A1).getOrThrow()
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                core.setProcessingMode(ProcessingMode.CLOUD).getOrThrow()

                // Enqueue exactly 10 QueuedAsks (cap = 10 per F-39).
                val queued =
                    (1..10).map { index ->
                        clock.advanceMinutes(1)
                        assertIs<AskSubmissionOutcome.Queued>(
                            core
                                .submitAsk(
                                    questionText = "Offline ask #$index",
                                    photoUri = "file:///photos/$index.jpg",
                                    isOffline = true,
                                ).getOrThrow(),
                        ).queuedAsk
                    }
                assertEquals(10, core.state.value.queuedAskCount)
                assertEquals(10, core.queuedAsks().size)

                // 11th explicit offline Cloud Ask returns QueuedAskLimitReached without persisting.
                val eleventhOffline =
                    core.submitAsk(
                        questionText = "Overflow offline ask #11",
                        isOffline = true,
                    )
                assertEquals(CoreResult.Failure(CoreError.QueuedAskLimitReached(10)), eleventhOffline)
                assertEquals(10, core.state.value.queuedAskCount)

                // 11th online Cloud Ask failing transiently ALSO returns QueuedAskLimitReached without persisting!
                val eleventhTransient =
                    core.submitAsk(
                        questionText = "Overflow transient ask #11",
                        isOffline = false,
                    )
                assertEquals(CoreResult.Failure(CoreError.QueuedAskLimitReached(10)), eleventhTransient)
                assertEquals(10, core.state.value.queuedAskCount)
                val transientAskId = engine.submittedAsks.single().askId
                assertEquals(null, core.askById(transientAskId))

                // Deleting an unknown ask returns QueuedAskNotFound.
                assertEquals(
                    CoreResult.Failure(CoreError.QueuedAskNotFound("missing-ask-id")),
                    core.deleteQueuedAsk("missing-ask-id"),
                )

                // Deleting the 3rd queued item frees 1 slot so a new item can be enqueued before drain.
                core.deleteQueuedAsk(queued[2].id).getOrThrow()
                assertEquals(9, core.state.value.queuedAskCount)
                assertEquals(null, core.askById(queued[2].id))

                // Deleting the same ID again fails with QueuedAskNotFound.
                assertEquals(
                    CoreResult.Failure(CoreError.QueuedAskNotFound(queued[2].id)),
                    core.deleteQueuedAsk(queued[2].id),
                )

                clock.advanceMinutes(1)
                val replacement =
                    assertIs<AskSubmissionOutcome.Queued>(
                        core
                            .submitAsk(
                                questionText = "Replacement ask #11",
                                isOffline = true,
                            ).getOrThrow(),
                    ).queuedAsk
                assertEquals(10, core.state.value.queuedAskCount)
                assertEquals(replacement.id, core.queuedAsks().last().id)

                // Reconnect and drain: only the 10 active items (excluding deleted #3) are processed!
                engine.submittedAsks.clear()
                engine.onSubmitAsk = { req -> FakeEngine.defaultAskSuccess(req) }
                val drained = core.drainQueuedAsks().getOrThrow()
                assertEquals(10, drained.completed.size)
                assertEquals(0, core.state.value.queuedAskCount)
                assertTrue(queued[2].id !in engine.submittedAsks.map { req -> req.askId })
                assertTrue(replacement.id in engine.submittedAsks.map { req -> req.askId })

                // Deleting an already-completed ask fails with QueuedAskNotFound.
                assertEquals(
                    CoreResult.Failure(CoreError.QueuedAskNotFound(replacement.id)),
                    core.deleteQueuedAsk(replacement.id),
                )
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
                val core = WordwayCore(driver = it, clock = clock, engine = engine)
                core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                core.setProcessingMode(ProcessingMode.CLOUD).getOrThrow()

                // Capture staleAsk at T0 and freshAsk at T0 + 3 days.
                val staleAsk =
                    assertIs<AskSubmissionOutcome.Queued>(
                        core.submitAsk(questionText = "Stale ask", isOffline = true).getOrThrow(),
                    ).queuedAsk
                assertEquals(baseTime + sevenDaysMs, staleAsk.expiresAtUtcMs)

                clock.advanceDays(3)
                val freshAsk =
                    assertIs<AskSubmissionOutcome.Queued>(
                        core.submitAsk(questionText = "Fresh ask", isOffline = true).getOrThrow(),
                    ).queuedAsk

                // At T0 + 7 days - 1 ms, staleAsk is still active (not yet expired).
                clock.utcMs = baseTime + sevenDaysMs - 1L
                assertEquals(listOf(staleAsk.id, freshAsk.id), core.queuedAsks().map { item -> item.id })

                // Advance 1 ms to exact 7-day boundary: staleAsk expires, freshAsk stays valid.
                clock.utcMs = baseTime + sevenDaysMs
                val drainResult = core.drainQueuedAsks().getOrThrow()
                assertEquals(listOf(staleAsk.id), drainResult.expiredIds)
                assertEquals(listOf(freshAsk.id), drainResult.completed.map { item -> item.ask.id })
                assertEquals(0, drainResult.remainingQueuedCount)
                assertEquals(AskStatus.EXPIRED, core.askById(staleAsk.id)?.status)
                assertEquals(AskStatus.COMPLETED, core.askById(freshAsk.id)?.status)
                // Engine MUST ONLY receive freshAsk — never staleAsk!
                assertEquals(listOf(freshAsk.id), engine.submittedAsks.map { req -> req.askId })

                // Verify 10 expired items free capacity for new captures and are marked EXPIRED on read/enqueue.
                val batchStart = clock.utcMs
                val tenStale =
                    (1..10).map { i ->
                        assertIs<AskSubmissionOutcome.Queued>(
                            core.submitAsk(questionText = "Batch stale #$i", isOffline = true).getOrThrow(),
                        ).queuedAsk
                    }
                assertEquals(10, core.state.value.queuedAskCount)

                clock.utcMs = batchStart + sevenDaysMs + 1_000L
                // Reading queuedAsks() sweeps stale rows to EXPIRED and updates state.
                assertEquals(emptyList(), core.queuedAsks())
                assertEquals(0, core.state.value.queuedAskCount)
                tenStale.forEach { item ->
                    assertEquals(AskStatus.EXPIRED, core.askById(item.id)?.status)
                }

                // Enqueuing a new item now succeeds because all 10 previous items expired.
                val newAfterExpiry =
                    assertIs<AskSubmissionOutcome.Queued>(
                        core.submitAsk(questionText = "After expiry", isOffline = true).getOrThrow(),
                    ).queuedAsk
                assertEquals(
                    listOf(newAfterExpiry.id),
                    core.state.value.queuedAsks
                        .map { item -> item.id },
                )

                // Verify an item that expires mid-drain is marked EXPIRED and skipped instead of sent!
                engine.submittedAsks.clear()
                clock.advanceDays(2)
                val soonToExpire =
                    assertIs<AskSubmissionOutcome.Queued>(
                        core.submitAsk(questionText = "Second item", isOffline = true).getOrThrow(),
                    ).queuedAsk
                engine.onSubmitAsk = { req ->
                    // Simulate clock passing soonToExpire's TTL while first item is processing!
                    clock.utcMs = soonToExpire.expiresAtUtcMs
                    FakeEngine.defaultAskSuccess(req)
                }
                val midDrainExpiry = core.drainQueuedAsks().getOrThrow()
                assertEquals(listOf(newAfterExpiry.id), midDrainExpiry.completed.map { item -> item.ask.id })
                assertEquals(listOf(soonToExpire.id), midDrainExpiry.expiredIds)
                assertEquals(AskStatus.EXPIRED, core.askById(soonToExpire.id)?.status)
                assertEquals(listOf(newAfterExpiry.id), engine.submittedAsks.map { req -> req.askId })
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
                val core = WordwayCore(driver = it, clock = clock, engine = engine)
                core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                core.setProcessingMode(ProcessingMode.CLOUD).getOrThrow()

                // Case 1: suspend withdrawCloudConsent() cancels an in-flight Cloud ask (EC-27).
                val askDeferred1 =
                    async {
                        core.submitAsk(questionText = "In-flight Cloud ask #1", photoUri = "file:///photos/c1.jpg")
                    }
                val inFlightReq1 = startedSignal.await()
                val withdrawalRecord = core.withdrawCloudConsent()
                assertEquals(ConsentDecision.WITHDRAWN, withdrawalRecord.decision)
                assertFalse(core.hasActiveConsent(ConsentType.CLOUD_PROCESSING))
                assertEquals(ProcessingMode.OFFLINE, core.state.value.processingMode)

                val result1 = askDeferred1.await()
                assertEquals(CoreResult.Failure(CoreError.CloudConsentRequired), result1)
                assertEquals(listOf(inFlightReq1.askId), engine.cancelledAskIds)
                assertEquals(AskStatus.CANCELLED, core.askById(inFlightReq1.askId)?.status)
                assertNull(core.responseForAsk(inFlightReq1.askId))

                // Case 2: synchronous recordConsent(CLOUD_PROCESSING, WITHDRAWN) also triggers engine.cancelAsk exactly once!
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                core.setProcessingMode(ProcessingMode.CLOUD).getOrThrow()
                startedSignal = CompletableDeferred()
                releaseSignal = CompletableDeferred()

                val askDeferred2 =
                    async {
                        core.submitAsk(questionText = "In-flight Cloud ask #2", photoUri = "file:///photos/c2.jpg")
                    }
                val inFlightReq2 = startedSignal.await()
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.WITHDRAWN)

                val result2 = askDeferred2.await()
                assertEquals(CoreResult.Failure(CoreError.CloudConsentRequired), result2)
                assertEquals(listOf(inFlightReq1.askId, inFlightReq2.askId), engine.cancelledAskIds)
                assertEquals(AskStatus.CANCELLED, core.askById(inFlightReq2.askId)?.status)
                assertNull(core.responseForAsk(inFlightReq2.askId))

                // Case 3: Withdrawing Cloud consent mid-drain cancels the active queued ask and halts remaining items!
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                core.setProcessingMode(ProcessingMode.CLOUD).getOrThrow()
                val q1 =
                    assertIs<AskSubmissionOutcome.Queued>(
                        core.submitAsk(questionText = "Queued #1", isOffline = true).getOrThrow(),
                    ).queuedAsk
                val q2 =
                    assertIs<AskSubmissionOutcome.Queued>(
                        core.submitAsk(questionText = "Queued #2", isOffline = true).getOrThrow(),
                    ).queuedAsk
                val q3 =
                    assertIs<AskSubmissionOutcome.Queued>(
                        core.submitAsk(questionText = "Queued #3", isOffline = true).getOrThrow(),
                    ).queuedAsk

                engine.submittedAsks.clear()
                engine.cancelledAskIds.clear()
                startedSignal = CompletableDeferred()
                releaseSignal = CompletableDeferred()

                val drainDeferred = async { core.drainQueuedAsks() }
                val drainingFirst = startedSignal.await()
                assertEquals(q1.id, drainingFirst.askId)

                core.withdrawCloudConsent()
                val drainResult = drainDeferred.await().getOrThrow()

                assertTrue(drainResult.haltedByConsentWithdrawal)
                assertEquals(emptyList(), drainResult.completed)
                assertEquals(2, drainResult.remainingQueuedCount)
                assertEquals(listOf(q1.id), engine.cancelledAskIds)
                assertEquals(listOf(q1.id), engine.submittedAsks.map { req -> req.askId })
                assertEquals(AskStatus.CANCELLED, core.askById(q1.id)?.status)
                assertNull(core.responseForAsk(q1.id))
                assertEquals(listOf(q2.id, q3.id), core.queuedAsks().map { item -> item.id })

                // Subsequent drainQueuedAsks() while consent is withdrawn returns CloudConsentRequired with ZERO Engine calls.
                val blockedDrain = core.drainQueuedAsks()
                assertEquals(CoreResult.Failure(CoreError.CloudConsentRequired), blockedDrain)
                assertEquals(listOf(q1.id), engine.submittedAsks.map { req -> req.askId })

                // Case 4: Explicit cancelAsk(askId) cancels an active ask cleanly.
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                core.setProcessingMode(ProcessingMode.CLOUD).getOrThrow()
                engine.cancelledAskIds.clear()
                startedSignal = CompletableDeferred()
                releaseSignal = CompletableDeferred()

                val askDeferred4 =
                    async {
                        core.submitAsk(questionText = "Explicit cancel ask")
                    }
                val inFlightReq4 = startedSignal.await()
                val cancelledRecord = core.cancelAsk(inFlightReq4.askId).getOrThrow()
                assertEquals(AskStatus.CANCELLED, cancelledRecord.status)

                val result4 = askDeferred4.await()
                assertIs<CoreResult.Failure>(result4)
                assertEquals(listOf(inFlightReq4.askId), engine.cancelledAskIds)
                assertNull(core.responseForAsk(inFlightReq4.askId))
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun emitsQueuedAsksAndErrorsThroughWordwayViewModelAndValidatesGuards() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_765_600_000_000L, tzOffsetMinutes = 420)

                // Guard checks with default engine = null (100% backwards-compatible constructor).
                val coreWithoutEngine = WordwayCore(driver = it, clock = clock)
                // Missing active track returns NoActiveTrack.
                assertEquals(
                    CoreResult.Failure(CoreError.NoActiveTrack),
                    coreWithoutEngine.submitAsk(questionText = "No track yet"),
                )
                // Cloud consent check fires BEFORE EngineNotConfigured or NoActiveTrack.
                assertEquals(
                    CoreResult.Failure(CoreError.CloudConsentRequired),
                    coreWithoutEngine.submitAsk(
                        questionText = "Cloud no consent",
                        processingMode = ProcessingMode.CLOUD,
                    ),
                )
                coreWithoutEngine.createTrack(TargetLanguage.EN, Level.A1).getOrThrow()
                // Blank question + null audio returns InvalidAsk.
                assertIs<CoreError.InvalidAsk>(
                    assertIs<CoreResult.Failure>(
                        coreWithoutEngine.submitAsk(questionText = "   ", audioUri = null),
                    ).error,
                )
                // Missing engine returns EngineNotConfigured.
                assertEquals(
                    CoreResult.Failure(CoreError.EngineNotConfigured),
                    coreWithoutEngine.submitAsk(questionText = "Offline with no engine"),
                )

                // Now wire FakeEngine and observe live emissions through WordwayViewModel.uiState.
                val engine = FakeEngine()
                val core = WordwayCore(driver = it, clock = clock, engine = engine)
                val viewModel = WordwayViewModel(core)
                val emissions = mutableListOf<WordwayUiState>()
                val collectJob =
                    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                        viewModel.uiState.collect { snapshot -> emissions.add(snapshot) }
                    }

                try {
                    // Submitting Cloud Ask without consent surfaces CloudConsentRequired in uiState.lastError.
                    viewModel.submitAsk(questionText = "Blocked", processingMode = ProcessingMode.CLOUD)
                    assertEquals(CoreError.CloudConsentRequired, emissions.last().lastError)
                    assertEquals(0, emissions.last().queuedAskCount)

                    // Grant Cloud consent, switch to Cloud, capture 2 offline asks -> uiState emits live counts.
                    viewModel.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    viewModel.selectProcessingMode(ProcessingMode.CLOUD)
                    val q1 =
                        assertIs<AskSubmissionOutcome.Queued>(
                            viewModel.submitAsk(questionText = "VM offline 1", isOffline = true).getOrThrow(),
                        ).queuedAsk
                    assertEquals(1, emissions.last().queuedAskCount)
                    assertNull(emissions.last().lastError)

                    viewModel.submitAsk(questionText = "VM offline 2", isOffline = true).getOrThrow()
                    assertEquals(2, emissions.last().queuedAskCount)

                    // Deleting q1 updates uiState.queuedAskCount to 1.
                    viewModel.deleteQueuedAsk(q1.id)
                    assertEquals(1, emissions.last().queuedAskCount)

                    // Draining completes the remaining queued ask and emits queuedAskCount == 0.
                    val drained = viewModel.drainQueuedAsks().getOrThrow()
                    assertEquals(1, drained.completed.size)
                    assertEquals(0, emissions.last().queuedAskCount)

                    // Withdrawing non-Cloud consent does NOT cancel an in-flight Cloud ask!
                    val started = CompletableDeferred<Unit>()
                    val release = CompletableDeferred<Unit>()
                    engine.onSubmitAsk = { req ->
                        started.complete(Unit)
                        release.await()
                        FakeEngine.defaultAskSuccess(req)
                    }
                    val inFlight = async { viewModel.submitAsk(questionText = "Should stay alive") }
                    started.await()
                    viewModel.recordConsent(ConsentType.ANONYMOUS_ANALYTICS, ConsentDecision.WITHDRAWN)
                    release.complete(Unit)
                    assertIs<AskSubmissionOutcome.Completed>(inFlight.await().getOrThrow())
                    assertEquals(emptyList(), engine.cancelledAskIds)

                    // Withdrawing Cloud consent via ViewModel reverts to OFFLINE.
                    viewModel.withdrawCloudConsent()
                    assertFalse(emissions.last().isCloudConsentActive)
                    assertEquals(ProcessingMode.OFFLINE, emissions.last().processingMode)
                } finally {
                    collectJob.cancel()
                    viewModel.close()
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
                val core = WordwayCore(driver = it, clock = clock, engine = engine)
                val enTrack = core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
                val jaTrack = core.createTrack(TargetLanguage.JA, Level.A1, activate = false).getOrThrow()

                // Blank scenario_code is rejected cleanly.
                assertIs<CoreError.InvalidScenarioSession>(
                    assertIs<CoreResult.Failure>(core.startScenarioSession("   ")).error,
                )

                // Start an active ScenarioSession on EN track.
                val session = core.startScenarioSession("cafe_order").getOrThrow()
                assertEquals(enTrack.id, session.trackId)
                assertEquals("cafe_order", session.scenarioCode)
                assertEquals(0, session.turnCount)
                assertEquals(ScenarioSessionStatus.ACTIVE, session.status)

                // Unknown scenarioId fails cleanly instead of leaking raw FK error.
                assertEquals(
                    CoreResult.Failure(CoreError.ScenarioSessionNotFound("unknown-scenario")),
                    core.submitAsk(questionText = "Hello", scenarioId = "unknown-scenario"),
                )

                // Using EN scenario session on JA track is also rejected cleanly.
                assertEquals(
                    CoreResult.Failure(CoreError.ScenarioSessionNotFound(session.id)),
                    core.submitAsk(questionText = "こんにちは", scenarioId = session.id, trackId = jaTrack.id),
                )

                // Submitting an Ask linked to the ScenarioSession succeeds and increments turnCount.
                clock.advanceMinutes(1)
                val turn1 =
                    assertIs<AskSubmissionOutcome.Completed>(
                        core
                            .submitAsk(
                                questionText = "Can I order a latte?",
                                scenarioId = session.id,
                            ).getOrThrow(),
                    )
                assertEquals(session.id, turn1.ask.scenarioId)
                assertEquals(session.id, engine.submittedAsks.single().scenarioId)
                assertEquals(1, core.scenarioSession(session.id)?.turnCount)

                // Complete session and verify persistence across restart.
                clock.advanceMinutes(2)
                val completed = core.completeScenarioSession(session.id).getOrThrow()
                assertEquals(ScenarioSessionStatus.COMPLETED, completed.status)
                assertEquals(1, completed.turnCount)

                val restarted = WordwayCore(driver = it, clock = clock, engine = engine)
                val persisted = assertNotNull(restarted.scenarioSession(session.id))
                assertEquals(ScenarioSessionStatus.COMPLETED, persisted.status)
                assertEquals(1, persisted.turnCount)
                assertEquals(session.id, restarted.askById(turn1.ask.id)?.scenarioId)

                // Abandoning a second session persists ABANDONED status cleanly.
                val second = restarted.startScenarioSession("hotel_checkin").getOrThrow()
                val abandoned = restarted.abandonScenarioSession(second.id).getOrThrow()
                assertEquals(ScenarioSessionStatus.ABANDONED, abandoned.status)
                assertEquals(2, restarted.scenarioSessions(enTrack.id).size)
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
                val core = WordwayCore(driver = it, clock = clock, engine = engine)
                core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
                core.updateSettings(autoSave = true)

                // 1. AC-03.1: Cloud streamAsk without consent fails immediately with ZERO engine calls.
                val blockedEvents =
                    core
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
                        core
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
                assertNull(core.responseForAsk(seg0.askId))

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
                assertEquals(1, core.savedCardCount())
                assertNotNull(core.responseForAsk(completedEvent.outcome.ask.id))

                // 3. EC-27: Withdrawing Cloud consent mid-stream cancels engine and persists ZERO Response!
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                core.setProcessingMode(ProcessingMode.CLOUD).getOrThrow()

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
                        core.streamAsk(questionText = "In-flight streaming Cloud ask").collect { event ->
                            cloudEvents.add(event)
                            if (event is AskStreamEvent.Segment) {
                                cloudSeg0Observed.complete(event.askId)
                            }
                        }
                    }

                val inFlightStreamAskId = cloudSeg0Observed.await()
                core.withdrawCloudConsent()
                cloudStreamJob.await()

                assertEquals(listOf(inFlightStreamAskId), engine.cancelledAskIds)
                assertEquals(AskStatus.CANCELLED, core.askById(inFlightStreamAskId)?.status)
                assertNull(core.responseForAsk(inFlightStreamAskId))
                assertEquals(AskStreamEvent.Failed(CoreError.CloudConsentRequired), cloudEvents.last())
                assertEquals(1, core.savedCardCount())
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
                val core = WordwayCore(driver = it, clock = clock, engine = engine)
                val enTrack = core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
                val jaTrack = core.createTrack(TargetLanguage.JA, Level.A1, activate = false).getOrThrow()
                val enTrip = core.createTrip("Hanoi Walk", "2026-12-01", "2026-12-10").getOrThrow()

                // 1. With autoSave OFF (default), submitAsk completes with autoSaveOutcome = null and saves 0 cards.
                val manualOutcome =
                    assertIs<AskSubmissionOutcome.Completed>(
                        core
                            .submitAsk(
                                questionText = "What is this?",
                                photoUri = "file:///photos/teapot-0.jpg",
                            ).getOrThrow(),
                    )
                assertNull(manualOutcome.autoSaveOutcome)
                assertEquals(0, core.savedCardCount())

                // 2. Enable autoSave -> single unique candidate auto-saves with Photo & active Trip!
                core.updateSettings(autoSave = true)
                val autoOutcome =
                    assertIs<AskSubmissionOutcome.Completed>(
                        core
                            .submitAsk(
                                questionText = "What is this?",
                                photoUri = "file:///photos/teapot-1.jpg",
                            ).getOrThrow(),
                    )
                val saved = assertIs<AutoSaveOutcome.AutoSaved>(autoOutcome.autoSaveOutcome).card
                assertEquals("teapot", saved.canonicalTerm)
                assertEquals("file:///photos/teapot-1.jpg", saved.coverPhoto?.uri)
                assertEquals(enTrip.id, saved.tripId)
                assertEquals(1, core.savedCardCount())
                assertEquals(1, core.state.value.savedCardCount)
                assertEquals(1, core.streak().currentCount)

                // 3. Repeating same term collides -> ManualConfirmationRequired, no duplicate created.
                val collisionOutcome =
                    assertIs<AskSubmissionOutcome.Completed>(
                        core
                            .submitAsk(
                                questionText = "Another teapot",
                                photoUri = "file:///photos/teapot-2.jpg",
                            ).getOrThrow(),
                    )
                val collision = assertIs<AutoSaveOutcome.ManualConfirmationRequired>(collisionOutcome.autoSaveOutcome)
                assertEquals(AutoSaveSkipReason.CANONICAL_TERM_COLLISION, collision.reason)
                assertEquals(1, core.savedCardCount())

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
                        core.submitAsk(questionText = "Read menu").getOrThrow(),
                    )
                val multiSkip = assertIs<AutoSaveOutcome.ManualConfirmationRequired>(multiOutcome.autoSaveOutcome)
                assertEquals(AutoSaveSkipReason.MULTIPLE_CANDIDATES, multiSkip.reason)
                assertEquals(1, core.savedCardCount())

                // 5. Draining a QueuedAsk captured on JA track while EN is active auto-saves onto JA track!
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                core.setProcessingMode(ProcessingMode.CLOUD).getOrThrow()
                core.switchActiveTrack(jaTrack.id).getOrThrow()
                core
                    .submitAsk(
                        questionText = "これは何ですか",
                        photoUri = "file:///photos/ocha.jpg",
                        isOffline = true,
                    ).getOrThrow()

                // Switch back to EN before draining!
                core.switchActiveTrack(enTrack.id).getOrThrow()
                nextCandidates = { req ->
                    FakeEngine.defaultAskSuccess(req, term = "お茶", sense = "trà").cardCandidates
                }
                val drainResult = core.drainQueuedAsks().getOrThrow()
                assertEquals(1, drainResult.completed.size)
                val drainedAutoSave =
                    assertIs<AutoSaveOutcome.AutoSaved>(drainResult.completed.single().autoSaveOutcome)
                assertEquals(jaTrack.id, drainedAutoSave.card.trackId)
                assertEquals("お茶", drainedAutoSave.card.canonicalTerm)
                assertEquals("file:///photos/ocha.jpg", drainedAutoSave.card.coverPhoto?.uri)
                assertEquals(listOf(drainedAutoSave.card), drainResult.autoSavedCards)
                // EN track still has only 1 card; JA track has the auto-saved card!
                assertEquals(1, core.savedCardCount())
                core.switchActiveTrack(jaTrack.id).getOrThrow()
                assertEquals(1, core.savedCardCount())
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
                val core = WordwayCore(driver = it, clock = clock, engine = engine)
                core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                core.setProcessingMode(ProcessingMode.CLOUD).getOrThrow()

                // Case 1: suspend withdrawCloudConsent() cancels in-flight Cloud assessPronunciation immediately (EC-27).
                val pronDeferred1 =
                    async {
                        core.assessPronunciation(
                            referenceTerm = "three",
                            audioUri = "file:///audio/three-cloud-1.wav",
                        )
                    }
                val inFlightPron1 = pronStarted.await()
                core.withdrawCloudConsent()

                val pronResult1 = pronDeferred1.await()
                assertEquals(CoreResult.Failure(CoreError.CloudConsentRequired), pronResult1)
                assertEquals(listOf(inFlightPron1.attemptId), engine.cancelledPronunciationIds)
                assertEquals(ProcessingMode.OFFLINE, core.state.value.processingMode)

                // Case 2: synchronous recordConsent(CLOUD_PROCESSING, WITHDRAWN) also cancels in-flight Cloud pronunciation!
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                core.setProcessingMode(ProcessingMode.CLOUD).getOrThrow()
                pronStarted = CompletableDeferred()
                pronRelease = CompletableDeferred()

                val pronDeferred2 =
                    async {
                        core.assessPronunciation(
                            referenceTerm = "cup",
                            audioUri = "file:///audio/cup-cloud-2.wav",
                        )
                    }
                val inFlightPron2 = pronStarted.await()
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.WITHDRAWN)

                val pronResult2 = pronDeferred2.await()
                assertEquals(CoreResult.Failure(CoreError.CloudConsentRequired), pronResult2)
                assertEquals(listOf(inFlightPron1.attemptId, inFlightPron2.attemptId), engine.cancelledPronunciationIds)

                // Case 3: Withdrawing Cloud consent does NOT cancel an in-flight OFFLINE pronunciation assessment!
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                pronStarted = CompletableDeferred()
                pronRelease = CompletableDeferred()
                engine.cancelledPronunciationIds.clear()

                val offlinePronDeferred =
                    async {
                        core.assessPronunciation(
                            referenceTerm = "cup",
                            audioUri = "file:///audio/cup-offline.wav",
                            processingMode = ProcessingMode.OFFLINE,
                        )
                    }
                pronStarted.await()
                core.withdrawCloudConsent()
                pronRelease.complete(Unit)

                val offlineResult = offlinePronDeferred.await().getOrThrow()
                assertEquals(Band.GOOD, offlineResult.band)
                assertEquals(emptyList(), engine.cancelledPronunciationIds)
            }
        }
}
