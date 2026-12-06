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
            val vm = WordwayViewModel(core)
            vm.createTrack(TargetLanguage.EN, Level.A2)
            vm.createTrip("Hanoi 12/2026", "2026-12-01", activate = true).getOrThrow()

            vm.updateDailyGoal(DailyGoal(targetNewCardsPerDay = 2, targetRecallsPerDay = 3, reminderHourLocal = 21))
            assertEquals(2, vm.dailyGoal().targetNewCardsPerDay)

            val c1 =
                assertIs<SaveCardOutcome.Created>(
                    vm.saveCardCandidate(candidate("cup", "cái cốc", "Dining")).getOrThrow(),
                ).card
            vm.saveCardCandidate(candidate("plate", "cái đĩa", "Dining")).getOrThrow()
            vm.saveCardCandidate(candidate("ticket", "vé tàu", "Transit")).getOrThrow()
            vm.recordRecall(c1.id, RecallSource.REVIEW, passed = true).getOrThrow()

            val snap = vm.progressSnapshot()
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

            vm.close()
        }
    }

    @Test
    fun ac05_1Ac05_2AndEc29MinigameLocksUnder4CardsOffersDemoSandboxAndUpdatesUnifiedFsrs5Schedule() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_700_000_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            val vm = WordwayViewModel(core)
            vm.createTrack(TargetLanguage.EN, Level.A2)

            // 1. AC-05.2 / EC-29: With only 3 complete cards, 4-card minigames are locked with Demo option.
            val bottle =
                assertIs<SaveCardOutcome.Created>(
                    vm.saveCardCandidate(candidate("bottle", "cái chai")).getOrThrow(),
                ).card
            vm.saveCardCandidate(candidate("spoon", "cái thìa")).getOrThrow()
            vm.saveCardCandidate(candidate("fork", "cái nĩa")).getOrThrow()

            val avail3 = vm.minigameAvailability()
            val listen3 = avail3.first { it.kind == MinigameKind.LISTEN_AND_PICK }
            assertFalse(listen3.isAvailable)
            assertEquals(MinigameLockReason.NOT_ENOUGH_COMPLETE_CARDS, listen3.lockReason)
            assertTrue(listen3.canTryWithDemoCards)
            assertNull(vm.startMinigameRound(MinigameKind.LISTEN_AND_PICK))

            // Demo round works cleanly without mutating real FSRS-5 recall count.
            val demoRound = vm.startDemoMinigameRound(MinigameKind.LISTEN_AND_PICK)
            assertTrue(demoRound.isDemoRound)
            val demoOutcome = vm.submitMinigameAnswer(demoRound.questions.first(), correct = true)
            assertFalse(demoOutcome.recallRecorded)
            assertEquals(10, demoOutcome.pointsAwarded)

            // 2. Add 4th complete card -> LISTEN_AND_PICK unlocks & AC-05.1 updates unified FSRS-5 schedule!
            vm.saveCardCandidate(candidate("knife", "con dao")).getOrThrow()
            val avail4 = vm.minigameAvailability()
            assertTrue(avail4.first { it.kind == MinigameKind.LISTEN_AND_PICK }.isAvailable)

            val round = assertNotNull(vm.startMinigameRound(MinigameKind.LISTEN_AND_PICK))
            val bottleQuestion = round.questions.first { it.targetCardId == bottle.id }
            assertTrue(vm.dueReviewCards().any { it.id == bottle.id })

            val answerOutcome = vm.submitMinigameAnswer(bottleQuestion, correct = true)
            assertTrue(answerOutcome.recallRecorded)
            // Bottle's interval advanced via MINIGAME (0.7x), so it is no longer due today (AC-05.1)!
            assertFalse(vm.dueReviewCards().any { it.id == bottle.id })
            assertEquals(1, vm.recallsForCard(bottle.id).size)
            assertEquals(RecallSource.MINIGAME, vm.recallsForCard(bottle.id).single().source)

            // 3. Learner disabling a minigame hides it; F-58 Cloud quota 0 locks OBJECT_HUNT; F-54 JA without OS ASR locks SAY_THE_WORD.
            vm.updateMinigamePreferences(MinigamePreferences(disabledKinds = setOf(MinigameKind.MEMORY_FLIP)))
            assertEquals(
                MinigameLockReason.DISABLED_BY_LEARNER,
                vm.minigameAvailability().first { it.kind == MinigameKind.MEMORY_FLIP }.lockReason,
            )

            vm.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
            vm.selectProcessingMode(ProcessingMode.CLOUD)
            val cloudHunt =
                vm.minigameAvailability(remainingCloudAsks = 0).first { it.kind == MinigameKind.OBJECT_HUNT }
            assertFalse(cloudHunt.isAvailable)
            assertEquals(MinigameLockReason.CLOUD_QUOTA_EXCEEDED, cloudHunt.lockReason)

            vm.selectProcessingMode(ProcessingMode.OFFLINE)
            vm.createTrack(TargetLanguage.JA, Level.A1, activate = true)
            val jaSay =
                vm.minigameAvailability(osOfflineAsrAvailable = false).first { it.kind == MinigameKind.SAY_THE_WORD }
            assertFalse(jaSay.isAvailable)
            assertEquals(MinigameLockReason.OFFLINE_ASR_UNAVAILABLE, jaSay.lockReason)

            // 4. Daily bonus points cap prevents unbounded gamification.
            repeat(15) {
                vm.submitMinigameAnswer(demoRound.questions.first(), correct = true)
            }
            assertEquals(MinigameRound.DAILY_POINTS_CAP, vm.minigameDailyPoints())

            vm.close()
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
                val vm = WordwayViewModel(core)
                vm.createTrack(TargetLanguage.EN, Level.A2)

                val threeCard =
                    assertIs<SaveCardOutcome.Created>(
                        vm.saveCardCandidate(candidate("three", "số ba")).getOrThrow(),
                    ).card

                // 1. F-68: Offline without PAM pack -> WORD_CHECK_ONLY_OFFLINE; never calls Cloud!
                assertEquals(PronunciationCapability.WORD_CHECK_ONLY_OFFLINE, vm.pronunciationCapability())
                val offlineBlocked =
                    assertIs<PronunciationFeedback.OfflinePamUnavailable>(
                        vm.evaluateCardPronunciation(threeCard.id, "file:///tmp/rec.wav").getOrThrow(),
                    )
                assertTrue(offlineBlocked.messageVi.contains("kiểm tra từ"))
                assertTrue(offlineBlocked.messageVi.contains("AI đám mây"))

                // WordCheck evaluates boolean lexical match (never emits Band) and strips EN articles.
                val wcPass = vm.evaluateWordCheck(threeCard.id, "the three!").getOrThrow()
                assertTrue(wcPass.matched)
                val wcFail = vm.evaluateWordCheck(threeCard.id, "boat").getOrThrow()
                assertFalse(wcFail.matched)

                // 2. AC-06.1: In Cloud Mode, NEEDS_PRACTICE saves history with null audio (F-66) and NEVER regresses card!
                vm.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                vm.selectProcessingMode(ProcessingMode.CLOUD)
                assertEquals(PronunciationCapability.CALIBRATED_PAM_CLOUD, vm.pronunciationCapability())

                // Advance threeCard to MASTERED first via public Review recalls.
                var guard = 0
                while (vm.card(threeCard.id)?.mastery != Mastery.MASTERED && guard < 12) {
                    val due = requireNotNull(vm.card(threeCard.id)).dueLocalDay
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
                    vm.recordRecall(threeCard.id, RecallSource.REVIEW, passed = true).getOrThrow()
                    guard += 1
                }
                assertEquals(Mastery.MASTERED, vm.card(threeCard.id)?.mastery)
                val intervalBefore = requireNotNull(vm.card(threeCard.id)).schedule.intervalDays

                val needsPractice =
                    assertIs<PronunciationFeedback.BandEvaluated>(
                        vm
                            .evaluateCardPronunciation(
                                threeCard.id,
                                "file:///tmp/ephemeral.wav",
                                saveAudioForReplay = false,
                            ).getOrThrow(),
                    )
                assertEquals(Band.NEEDS_PRACTICE, needsPractice.band)
                assertEquals("Cần luyện", needsPractice.bandLabelVi)
                assertFalse(needsPractice.recallRecorded)
                assertEquals(1, needsPractice.phonemesToPractice.size)
                assertEquals(Mastery.MASTERED, vm.card(threeCard.id)?.mastery)
                assertEquals(intervalBefore, vm.card(threeCard.id)?.schedule?.intervalDays)
                assertNull(vm.pronunciationHistoryForCard(threeCard.id).single().audioUri)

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
                        vm.evaluateCardPronunciation(threeCard.id, "file:///tmp/boat.wav").getOrThrow(),
                    )
                assertEquals("three", wrongWord.expectedTerm)

                // 4. AC-06.3 / EC-35: Non-English Track (JA) strictly hides PAM grading (LISTEN_AND_REPEAT_ONLY).
                vm.createTrack(TargetLanguage.JA, Level.A1, activate = true)
                val jaCard =
                    assertIs<SaveCardOutcome.Created>(
                        vm.saveCardCandidate(candidate("お茶", "trà", targetLanguage = TargetLanguage.JA)).getOrThrow(),
                    ).card
                assertEquals(PronunciationCapability.LISTEN_AND_REPEAT_ONLY, vm.pronunciationCapability())
                val notCalibrated =
                    assertIs<PronunciationFeedback.LanguageNotCalibrated>(
                        vm.evaluateCardPronunciation(jaCard.id, "file:///tmp/ja.wav").getOrThrow(),
                    )
                assertEquals(TargetLanguage.JA, notCalibrated.targetLanguage)

                vm.close()
            }
        }
}
