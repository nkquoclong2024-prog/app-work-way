package com.wordway.shared.core

import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.Mastery
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.PhonemeAssessment
import com.wordway.shared.contracts.PhonemeErrorType
import com.wordway.shared.contracts.PronunciationAssessment
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.contracts.WordAssessment
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.engine.EngineFailure
import com.wordway.shared.core.engine.EnginePronunciationResult
import com.wordway.shared.core.engine.FakeEngine
import com.wordway.shared.core.minigame.MinigameKind
import com.wordway.shared.core.minigame.MinigameLockReason
import com.wordway.shared.core.minigame.MinigamePreferences
import com.wordway.shared.core.minigame.MinigameRound
import com.wordway.shared.core.progress.DailyGoal
import com.wordway.shared.core.progress.PersonalMilestoneId
import com.wordway.shared.core.speech.PronunciationCapability
import com.wordway.shared.core.speech.PronunciationFeedback
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WordwayM3ProgressMinigameAndPamTest {
    private fun candidate(
        term: String,
        sense: String,
        topic: String = "Dining",
        targetLanguage: TargetLanguage = TargetLanguage.EN,
    ): CardCandidate =
        CardCandidate(
            term = term,
            canonicalTerm = term.lowercase(),
            partOfSpeech = PartOfSpeech.NOUN,
            sense = sense,
            phonetic = "/$term/",
            example = CardExample(target = "Here is a $term.", native = "Đây là $sense."),
            topic = topic,
            difficulty = Difficulty.A2,
            targetLanguage = targetLanguage,
            nativeLanguage = LanguageCode.VI,
            confidence = 0.95,
        )

    @Test
    fun epic04ProgressSnapshotComputesOfflineHeatmapGoalsTopicsTripsMilestonesAndCefrEstimate() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_700_000_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A2))
            assertIs<TripMutationOutcome.Succeeded>(
                core.cards.createTrip("Hanoi 12/2026", "2026-12-01", activate = true),
            )

            core.cards.updateDailyGoal(
                DailyGoal(targetNewCardsPerDay = 2, targetRecallsPerDay = 3, reminderHourLocal = 21),
            )
            assertEquals(2, core.cards.dailyGoal().targetNewCardsPerDay)

            val c1 =
                assertIs<SaveCardOutcome.Created>(
                    assertIs<CardSaveOutcome.Saved>(
                        core.cards.saveCandidate(candidate("cup", "cái cốc", "Dining")),
                    ).outcome,
                ).card
            assertIs<CardSaveOutcome.Saved>(core.cards.saveCandidate(candidate("plate", "cái đĩa", "Dining")))
            assertIs<CardSaveOutcome.Saved>(core.cards.saveCandidate(candidate("ticket", "vé tàu", "Transit")))
            assertIs<RecallMutationOutcome.Recorded>(
                core.cards.recordRecall(c1.id, RecallSource.REVIEW, passed = true),
            )

            val snap = core.cards.progressSnapshot()
            assertEquals(3, snap.savedCardsTotal)
            assertEquals(3, snap.todaySavedCards)
            assertEquals(1, snap.todayRecallsCount)
            assertEquals(1, snap.weekRecallsCount)
            assertEquals(1, snap.monthRecallsCount)
            assertTrue(snap.dailyGoalMet)
            assertEquals(30, snap.heatmapLast30Days.size)
            assertTrue(snap.heatmapLast30Days.last().isLearningDay)
            assertEquals(2, snap.topicBreakdown.size)
            assertNotNull(snap.weakestTopic)
            assertEquals(1, snap.tripBreakdown.size)
            assertEquals("Hanoi 12/2026", snap.tripBreakdown.single().tripName)
            assertEquals("Pre-A1 – A1", snap.cefrEstimate.rangeLabel)
            assertTrue(snap.cefrEstimate.disclaimerVi.contains("Ước lượng"))
            val firstTen = snap.milestones.first { it.id == PersonalMilestoneId.FIRST_10_CARDS }
            assertFalse(firstTen.unlocked)
            assertEquals(3, firstTen.currentValue)

            core.close()
        }
    }

    @Test
    fun ac05_1Ac05_2AndEc29MinigameLocksUnder4CardsOffersDemoSandboxAndUpdatesUnifiedFsrs5Schedule() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_700_000_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A2))

            // 1. AC-05.2 / EC-29: With only 3 complete cards, 4-card minigames are locked with Demo option.
            val bottle =
                assertIs<SaveCardOutcome.Created>(
                    assertIs<CardSaveOutcome.Saved>(
                        core.cards.saveCandidate(candidate("bottle", "cái chai")),
                    ).outcome,
                ).card
            assertIs<CardSaveOutcome.Saved>(core.cards.saveCandidate(candidate("spoon", "cái thìa")))
            assertIs<CardSaveOutcome.Saved>(core.cards.saveCandidate(candidate("fork", "cái nĩa")))

            val avail3 = core.cards.minigameAvailability()
            val listen3 = avail3.first { it.kind == MinigameKind.LISTEN_AND_PICK }
            assertFalse(listen3.isAvailable)
            assertEquals(MinigameLockReason.NOT_ENOUGH_COMPLETE_CARDS, listen3.lockReason)
            assertTrue(listen3.canTryWithDemoCards)
            assertNull(core.cards.startMinigameRound(MinigameKind.LISTEN_AND_PICK))

            // Demo round works cleanly without mutating real FSRS-5 recall count.
            val demoRound = core.cards.startDemoMinigameRound(MinigameKind.LISTEN_AND_PICK)
            assertTrue(demoRound.isDemoRound)
            val demoOutcome = core.cards.submitMinigameAnswer(demoRound.questions.first(), correct = true)
            assertFalse(demoOutcome.recallRecorded)
            assertEquals(10, demoOutcome.pointsAwarded)

            // 2. Add 4th complete card -> LISTEN_AND_PICK unlocks & AC-05.1 updates unified FSRS-5 schedule!
            assertIs<CardSaveOutcome.Saved>(core.cards.saveCandidate(candidate("knife", "con dao")))
            val avail4 = core.cards.minigameAvailability()
            assertTrue(avail4.first { it.kind == MinigameKind.LISTEN_AND_PICK }.isAvailable)

            val round = assertNotNull(core.cards.startMinigameRound(MinigameKind.LISTEN_AND_PICK))
            val bottleQuestion = round.questions.first { it.targetCardId == bottle.id }
            assertTrue(core.cards.dueReviewCards().any { it.id == bottle.id })

            val answerOutcome = core.cards.submitMinigameAnswer(bottleQuestion, correct = true)
            assertTrue(answerOutcome.recallRecorded)
            // Bottle's interval advanced via MINIGAME (0.7x), so it is no longer due today (AC-05.1)!
            assertFalse(core.cards.dueReviewCards().any { it.id == bottle.id })
            val bottleRecalls = core.cards.recallsForCard(bottle.id)
            assertEquals(1, bottleRecalls.size)
            assertEquals(RecallSource.MINIGAME, bottleRecalls.single().source)

            // 3. Learner disabling a minigame hides it; F-58 Cloud quota 0 locks OBJECT_HUNT; F-54 JA without OS ASR locks SAY_THE_WORD.
            core.cards.updateMinigamePreferences(MinigamePreferences(disabledKinds = setOf(MinigameKind.MEMORY_FLIP)))
            val memoryFlip =
                core.cards.minigameAvailability().first { it.kind == MinigameKind.MEMORY_FLIP }
            assertEquals(MinigameLockReason.DISABLED_BY_LEARNER, memoryFlip.lockReason)

            core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
            assertIs<LearnerMutationOutcome.Succeeded>(core.learner.setProcessingMode(ProcessingMode.CLOUD))
            val cloudHunt =
                core.cards.minigameAvailability(remainingCloudAsks = 0).first { it.kind == MinigameKind.OBJECT_HUNT }
            assertFalse(cloudHunt.isAvailable)
            assertEquals(MinigameLockReason.CLOUD_QUOTA_EXCEEDED, cloudHunt.lockReason)

            assertIs<LearnerMutationOutcome.Succeeded>(core.learner.setProcessingMode(ProcessingMode.OFFLINE))
            assertIs<TrackMutationOutcome.Succeeded>(
                core.learner.createTrack(TargetLanguage.JA, Level.A1, activate = true),
            )
            val jaSay =
                core.cards
                    .minigameAvailability(osOfflineAsrAvailable = false)
                    .first { it.kind == MinigameKind.SAY_THE_WORD }
            assertFalse(jaSay.isAvailable)
            assertEquals(MinigameLockReason.OFFLINE_ASR_UNAVAILABLE, jaSay.lockReason)

            // 4. Daily bonus points cap prevents unbounded gamification.
            repeat(15) {
                core.cards.submitMinigameAnswer(demoRound.questions.first(), correct = true)
            }
            assertEquals(MinigameRound.DAILY_POINTS_CAP, core.cards.minigameDailyPoints())

            core.close()
        }
    }

    @Test
    fun ac06_1ToAc06_3AndF68PronunciationSeparatesWordCheckWrongWordAndNonRegressingPam() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_796_700_000_000L, tzOffsetMinutes = 420)
                var pamAction: (
                    com.wordway.shared.core.engine.EnginePronunciationRequest,
                ) -> EnginePronunciationResult = { req ->
                    EnginePronunciationResult.Success(
                        attemptId = req.attemptId,
                        idempotencyKey = req.idempotencyKey,
                        assessment =
                            PronunciationAssessment(
                                overall = 54.0,
                                band = Band.NEEDS_PRACTICE,
                                confidence = 0.89,
                                modelVersion = "pam-en-v1",
                                words =
                                    listOf(
                                        WordAssessment(
                                            text = req.referenceTerm,
                                            score = 54.0,
                                            phonemes =
                                                listOf(
                                                    PhonemeAssessment(
                                                        expected = "θ",
                                                        heard = "t",
                                                        score = 42.0,
                                                        error = PhonemeErrorType.SUBSTITUTION,
                                                    ),
                                                ),
                                        ),
                                    ),
                            ),
                    )
                }
                val engine = FakeEngine(onAssessPronunciation = { pamAction(it) })
                val core = WordwayCore(driver = it, clock = clock, engine = engine)
                assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A2))

                val threeCard =
                    assertIs<SaveCardOutcome.Created>(
                        assertIs<CardSaveOutcome.Saved>(
                            core.cards.saveCandidate(candidate("three", "số ba")),
                        ).outcome,
                    ).card

                // 1. F-68: Offline without PAM pack -> WORD_CHECK_ONLY_OFFLINE; never calls Cloud!
                assertEquals(PronunciationCapability.WORD_CHECK_ONLY_OFFLINE, core.cards.pronunciationCapability())
                val offlineBlocked =
                    assertIs<PronunciationFeedback.OfflinePamUnavailable>(
                        assertIs<PronunciationEvaluationOutcome.Evaluated>(
                            core.cards.evaluateCardPronunciation(threeCard.id, "file:///tmp/rec.wav"),
                        ).feedback,
                    )
                assertTrue(offlineBlocked.messageVi.contains("kiểm tra từ"))
                assertTrue(offlineBlocked.messageVi.contains("AI đám mây"))

                // WordCheck evaluates boolean lexical match (never emits Band) and strips EN articles.
                val wcPass =
                    assertIs<WordCheckMutationOutcome.Evaluated>(
                        core.cards.evaluateWordCheck(threeCard.id, "the three!"),
                    ).outcome
                assertTrue(wcPass.matched)
                val wcFail =
                    assertIs<WordCheckMutationOutcome.Evaluated>(
                        core.cards.evaluateWordCheck(threeCard.id, "boat"),
                    ).outcome
                assertFalse(wcFail.matched)

                // 2. AC-06.1: In Cloud Mode, NEEDS_PRACTICE saves history with null audio (F-66) and NEVER regresses card!
                core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                assertIs<LearnerMutationOutcome.Succeeded>(core.learner.setProcessingMode(ProcessingMode.CLOUD))
                assertEquals(PronunciationCapability.CALIBRATED_PAM_CLOUD, core.cards.pronunciationCapability())

                // Advance threeCard to MASTERED first via public Review recalls.
                var guard = 0
                while (core.cards.card(threeCard.id)?.mastery != Mastery.MASTERED && guard < 12) {
                    val due = requireNotNull(core.cards.card(threeCard.id)).dueLocalDay
                    val today =
                        com.wordway.shared.core.cards.LocalDateCodec
                            .localDateString(clock)
                    val diff =
                        (
                            com.wordway.shared.core.cards.LocalDateCodec
                                .isoDateToEpochDay(due) -
                                com.wordway.shared.core.cards.LocalDateCodec
                                    .isoDateToEpochDay(today)
                        ).toInt()
                    if (diff > 0) clock.advanceDays(diff.toLong())
                    assertIs<RecallMutationOutcome.Recorded>(
                        core.cards.recordRecall(threeCard.id, RecallSource.REVIEW, passed = true),
                    )
                    guard += 1
                }
                assertEquals(Mastery.MASTERED, core.cards.card(threeCard.id)?.mastery)
                val intervalBefore = requireNotNull(core.cards.card(threeCard.id)).schedule.intervalDays

                val needsPractice =
                    assertIs<PronunciationFeedback.BandEvaluated>(
                        assertIs<PronunciationEvaluationOutcome.Evaluated>(
                            core.cards.evaluateCardPronunciation(
                                threeCard.id,
                                "file:///tmp/ephemeral.wav",
                                saveAudioForReplay = false,
                            ),
                        ).feedback,
                    )
                assertEquals(Band.NEEDS_PRACTICE, needsPractice.band)
                assertEquals("Cần luyện", needsPractice.bandLabelVi)
                assertFalse(needsPractice.recallRecorded)
                assertEquals(1, needsPractice.phonemesToPractice.size)
                val updatedThreeCard = core.cards.card(threeCard.id)
                assertEquals(Mastery.MASTERED, updatedThreeCard?.mastery)
                assertEquals(intervalBefore, updatedThreeCard?.schedule?.intervalDays)
                val pronHistory = core.cards.pronunciationHistoryForCard(threeCard.id)
                assertNull(pronHistory.single().audioUri)

                // 3. AC-06.2: Speaking an unrelated word ("boat" for "three") maps to WrongWordSpoken (no Band!).
                pamAction = { req ->
                    EnginePronunciationResult.Failure(
                        attemptId = req.attemptId,
                        idempotencyKey = req.idempotencyKey,
                        failure =
                            EngineFailure.InvalidRequest(
                                "Spoken word did not match reference",
                                code = "WORD_MISMATCH",
                            ),
                    )
                }
                val wrongWord =
                    assertIs<PronunciationFeedback.WrongWordSpoken>(
                        assertIs<PronunciationEvaluationOutcome.Evaluated>(
                            core.cards.evaluateCardPronunciation(threeCard.id, "file:///tmp/boat.wav"),
                        ).feedback,
                    )
                assertEquals("three", wrongWord.expectedTerm)

                // 4. AC-06.3 / EC-35: Non-English Track (JA) strictly hides PAM grading (LISTEN_AND_REPEAT_ONLY).
                assertIs<TrackMutationOutcome.Succeeded>(
                    core.learner.createTrack(TargetLanguage.JA, Level.A1, activate = true),
                )
                val jaCard =
                    assertIs<SaveCardOutcome.Created>(
                        assertIs<CardSaveOutcome.Saved>(
                            core.cards.saveCandidate(candidate("お茶", "trà", targetLanguage = TargetLanguage.JA)),
                        ).outcome,
                    ).card
                assertEquals(PronunciationCapability.LISTEN_AND_REPEAT_ONLY, core.cards.pronunciationCapability())
                val notCalibrated =
                    assertIs<PronunciationFeedback.LanguageNotCalibrated>(
                        assertIs<PronunciationEvaluationOutcome.Evaluated>(
                            core.cards.evaluateCardPronunciation(jaCard.id, "file:///tmp/ja.wav"),
                        ).feedback,
                    )
                assertEquals(TargetLanguage.JA, notCalibrated.targetLanguage)

                core.close()
            }
        }
}
