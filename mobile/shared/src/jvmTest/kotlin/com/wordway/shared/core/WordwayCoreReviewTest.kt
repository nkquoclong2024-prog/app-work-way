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
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.IncompleteCardInput
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.review.PronunciationAttemptOutcome
import com.wordway.shared.core.review.RecallOutcome
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

class WordwayCoreReviewTest {
    private fun TrackMutationOutcome.requireTrack(): Track = assertIs<TrackMutationOutcome.Succeeded>(this).track

    private fun CardSaveOutcome.requireOutcome(): SaveCardOutcome = assertIs<CardSaveOutcome.Saved>(this).outcome

    private fun CardMutationOutcome.requireCard(): Card = assertIs<CardMutationOutcome.Succeeded>(this).card

    private fun RecallMutationOutcome.requireOutcome(): RecallOutcome =
        assertIs<RecallMutationOutcome.Recorded>(this).outcome

    private fun PronunciationRecordOutcome.requireOutcome(): PronunciationAttemptOutcome =
        assertIs<PronunciationRecordOutcome.Recorded>(this).outcome

    private fun englishCandidate(
        term: String = "cup",
        canonicalTerm: String = term.lowercase(),
        sense: String = "cái cốc",
        topic: String = "Dining",
    ): CardCandidate =
        CardCandidate(
            term = term,
            canonicalTerm = canonicalTerm,
            partOfSpeech = PartOfSpeech.NOUN,
            sense = sense,
            phonetic = "/kʌp/",
            example =
                CardExample(
                    target = "I drink coffee from a $term.",
                    native = "Tôi uống cà phê bằng $sense.",
                ),
            topic = topic,
            difficulty = Difficulty.A1,
            targetLanguage = TargetLanguage.EN,
            nativeLanguage = LanguageCode.VI,
            confidence = 0.96,
        )

    private fun graduateCardToMastered(
        core: WordwayCore,
        clock: FakeClock,
        cardId: String,
        source: RecallSource = RecallSource.REVIEW,
    ) {
        var current =
            core.cards
                .recordRecall(cardId, source, passed = true)
                .requireOutcome()
                .card
        while (current.mastery != Mastery.MASTERED) {
            clock.advanceDays(current.schedule.intervalDays.toLong())
            current =
                core.cards
                    .recordRecall(cardId, source, passed = true)
                    .requireOutcome()
                    .card
        }
    }

    @Test
    fun ac04_2StandardReviewHappyPathProgressesNewToLearningToMasteredAndPersistsRecalls() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // 2026-12-04T02:00:00Z = 2026-12-04 09:00 +07:00 (matches prototype Scenario 1)
            val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
            val (enTrack, created) =
                WordwayCore(driver = it, clock = clock).use { core ->
                    // Guard: no active track.
                    assertEquals(
                        CoreError.NoActiveTrack,
                        assertIs<RecallMutationOutcome.Failed>(
                            core.cards.recordRecall("missing-card", RecallSource.REVIEW, passed = true),
                        ).error,
                    )

                    val enTrack = core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()
                    val jaTrack = core.learner.createTrack(TargetLanguage.JA, Level.A1, activate = false).requireTrack()

                    // Guard: missing card.
                    assertEquals(
                        CoreError.CardNotFound("missing-card"),
                        assertIs<RecallMutationOutcome.Failed>(
                            core.cards.recordRecall("missing-card", RecallSource.REVIEW, passed = true),
                        ).error,
                    )

                    // Guard: EC-10 IncompleteCard is strictly rejected from recordRecall.
                    val incomplete =
                        core.cards
                            .saveIncompleteCard(
                                IncompleteCardInput(term = "kettle", partOfSpeech = PartOfSpeech.NOUN),
                            ).requireCard()
                    assertEquals(
                        CoreError.IncompleteCardNotEligible(incomplete.id),
                        assertIs<RecallMutationOutcome.Failed>(
                            core.cards.recordRecall(incomplete.id, RecallSource.REVIEW, passed = true),
                        ).error,
                    )
                    assertEquals(emptyList(), core.cards.recallsForCard(incomplete.id))

                    // Save complete card in active EN track.
                    val created =
                        assertIs<SaveCardOutcome.Created>(
                            core.cards
                                .saveCandidate(englishCandidate(term = "cup", sense = "cái cốc"))
                                .requireOutcome(),
                        ).card
                    assertEquals(Mastery.NEW, created.mastery)
                    assertEquals(0, core.cards.state.value.masteredCardCount)

                    // Guard: F-69 illegal failing PRONUNCIATION Recall rejected without side effects.
                    val invalidPronRecall =
                        core.cards.recordRecall(
                            created.id,
                            RecallSource.PRONUNCIATION,
                            passed = false,
                        )
                    assertIs<RecallMutationOutcome.Failed>(invalidPronRecall)
                    assertIs<CoreError.InvalidRecall>(invalidPronRecall.error)
                    assertEquals(emptyList(), core.cards.recallsForCard(created.id))
                    assertEquals(Mastery.NEW, requireNotNull(core.cards.card(created.id)).mastery)

                    // Step 1: First REVIEW pass on 2026-12-04 -> NEW -> LEARNING, interval 3d (due 2026-12-07).
                    val step1 = core.cards.recordRecall(created.id, RecallSource.REVIEW, passed = true).requireOutcome()
                    assertTrue(step1.intervalAdvanced)
                    assertEquals(Mastery.LEARNING, step1.card.mastery)
                    assertEquals(3, step1.card.schedule.intervalDays)
                    assertEquals("2026-12-07", step1.card.dueLocalDay)
                    assertEquals("2026-12-04", step1.card.schedule.lastReviewLocalDay)
                    assertEquals("2026-12-04", step1.card.schedule.lastIntervalAdvancedLocalDay)
                    assertEquals(3.17, step1.card.schedule.stability)
                    assertEquals(5.28, step1.card.schedule.difficultyFsrs)
                    assertEquals(1, step1.card.schedule.totalRecalls)
                    assertTrue(step1.card.schedule.hasNonPronunciationPass)
                    assertEquals(Mastery.NEW, step1.recall.prevMastery)
                    assertEquals(Mastery.LEARNING, step1.recall.nextMastery)
                    assertEquals(0, step1.recall.prevIntervalDays)
                    assertEquals(3, step1.recall.nextIntervalDays)
                    assertEquals(0, core.cards.state.value.masteredCardCount)

                    // Step 2: Advance +3 days to due date 2026-12-07 -> REVIEW pass -> interval 11d (due 2026-12-18).
                    clock.advanceDays(3)
                    val step2 = core.cards.recordRecall(created.id, RecallSource.REVIEW, passed = true).requireOutcome()
                    assertTrue(step2.intervalAdvanced)
                    assertEquals(Mastery.LEARNING, step2.card.mastery)
                    assertEquals(11, step2.card.schedule.intervalDays)
                    assertEquals(10.74, step2.card.schedule.stability)
                    assertEquals("2026-12-18", step2.card.dueLocalDay)
                    assertEquals(2, step2.card.schedule.totalRecalls)
                    assertEquals(3, step2.recall.prevIntervalDays)
                    assertEquals(11, step2.recall.nextIntervalDays)
                    assertEquals(0, core.cards.state.value.masteredCardCount)

                    // Step 3: Advance +11 days to due date 2026-12-18 -> REVIEW pass -> >= 21d -> MASTERED!
                    clock.advanceDays(11)
                    val step3 = core.cards.recordRecall(created.id, RecallSource.REVIEW, passed = true).requireOutcome()
                    assertTrue(step3.intervalAdvanced)
                    assertEquals(Mastery.MASTERED, step3.card.mastery)
                    assertTrue(
                        step3.card.schedule.intervalDays >= 21,
                        "Expected interval >= 21 days to graduate to MASTERED, got ${step3.card.schedule.intervalDays}",
                    )
                    assertEquals(35, step3.card.schedule.intervalDays)
                    assertEquals(34.55, step3.card.schedule.stability)
                    assertEquals("2027-01-22", step3.card.dueLocalDay)
                    assertEquals(3, step3.card.schedule.totalRecalls)
                    assertEquals(Mastery.LEARNING, step3.recall.prevMastery)
                    assertEquals(Mastery.MASTERED, step3.recall.nextMastery)
                    assertEquals(11, step3.recall.prevIntervalDays)
                    assertEquals(35, step3.recall.nextIntervalDays)
                    assertEquals(1, core.cards.state.value.masteredCardCount)

                    // Track isolation (EC-14): switching to JA track hides EN card recalls and blocks mutations.
                    core.learner.switchActiveTrack(jaTrack.id).requireTrack()
                    assertEquals(0, core.cards.state.value.masteredCardCount)
                    assertEquals(emptyList(), core.cards.recallsForCard(created.id))
                    assertEquals(
                        CoreError.CardNotFound(created.id),
                        assertIs<RecallMutationOutcome.Failed>(
                            core.cards.recordRecall(created.id, RecallSource.REVIEW, passed = true),
                        ).error,
                    )
                    enTrack to created
                }

            // Persistence across WordwayCore restart.
            WordwayCore(driver = it, clock = clock).use { restarted ->
                restarted.learner.switchActiveTrack(enTrack.id).requireTrack()
                assertEquals(1, restarted.cards.state.value.masteredCardCount)
                val persistedCard = requireNotNull(restarted.cards.card(created.id))
                assertEquals(Mastery.MASTERED, persistedCard.mastery)
                assertEquals(35, persistedCard.schedule.intervalDays)
                val recalls = restarted.cards.recallsForCard(created.id)
                assertEquals(3, recalls.size)
                assertEquals(listOf(3, 11, 35), recalls.map { r -> r.nextIntervalDays })
                assertEquals(
                    listOf(Mastery.LEARNING, Mastery.LEARNING, Mastery.MASTERED),
                    recalls.map { r -> r.nextMastery },
                )
                assertTrue(recalls.all { r -> r.source == RecallSource.REVIEW && r.passed })
                assertFalse(recalls.any { r -> r.trackId != enTrack.id })
            }
        }
    }

    @Test
    fun passingFiveMinigameRecallsOnDayOneAdvancesIntervalOnceWithZeroPointSevenDeltaAndBlocksEarlySpam() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // 2026-12-04 09:00 +07:00 (matches prototype Scenario 2)
            val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
            WordwayCore(driver = it, clock = clock).use { core ->
                core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()

                val card =
                    assertIs<SaveCardOutcome.Created>(
                        core.cards
                            .saveCandidate(englishCandidate(term = "cup", sense = "cái cốc"))
                            .requireOutcome(),
                    ).card

                // Spam 5 passing MINIGAME recalls on day 1.
                val first = core.cards.recordRecall(card.id, RecallSource.MINIGAME, passed = true).requireOutcome()
                assertTrue(first.intervalAdvanced)
                assertEquals(2, first.card.schedule.intervalDays) // delta=3 * 0.7 -> 2
                assertEquals(2.0, first.card.schedule.stability)
                assertEquals(5.28, first.card.schedule.difficultyFsrs)
                assertEquals("2026-12-06", first.card.dueLocalDay)
                assertEquals("2026-12-04", first.card.schedule.lastIntervalAdvancedLocalDay)
                assertEquals(Mastery.LEARNING, first.card.mastery)

                repeat(4) { attemptIndex ->
                    clock.advanceMinutes(5)
                    val repeated =
                        core.cards
                            .recordRecall(
                                card.id,
                                RecallSource.MINIGAME,
                                passed = true,
                            ).requireOutcome()
                    assertFalse(
                        repeated.intervalAdvanced,
                        "Same-day minigame pass #${attemptIndex + 2} must not advance interval again",
                    )
                    assertEquals(2, repeated.card.schedule.intervalDays)
                    assertEquals("2026-12-06", repeated.card.dueLocalDay)
                    assertEquals(Mastery.LEARNING, repeated.card.mastery)
                    assertEquals(2, repeated.recall.prevIntervalDays)
                    assertEquals(2, repeated.recall.nextIntervalDays)
                }

                val afterFive = requireNotNull(core.cards.card(card.id))
                assertEquals(5, afterFive.schedule.totalRecalls)
                assertEquals(5, core.cards.recallsForCard(card.id).size)
                assertEquals(Mastery.LEARNING, afterFive.mastery)
                assertEquals(0, core.cards.state.value.masteredCardCount)

                // Day +1 (2026-12-05, NOT due yet since due is 2026-12-06): early REVIEW logs recall without multiplying interval.
                clock.advanceDays(1)
                val earlyReview = core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true).requireOutcome()
                assertFalse(earlyReview.intervalAdvanced)
                assertEquals(2, earlyReview.card.schedule.intervalDays)
                assertEquals("2026-12-06", earlyReview.card.dueLocalDay)
                assertEquals("2026-12-05", earlyReview.card.schedule.lastReviewLocalDay)
                assertEquals("2026-12-04", earlyReview.card.schedule.lastIntervalAdvancedLocalDay)
                assertEquals(6, earlyReview.card.schedule.totalRecalls)

                // Day +2 (2026-12-06, now DUE): MINIGAME pass applies 0.7x strictly to delta, advancing 2d -> 4d.
                clock.advanceDays(1)
                val dueMinigame =
                    core.cards
                        .recordRecall(
                            card.id,
                            RecallSource.MINIGAME,
                            passed = true,
                        ).requireOutcome()
                assertTrue(dueMinigame.intervalAdvanced)
                assertEquals(4, dueMinigame.card.schedule.intervalDays)
                assertEquals(4.0, dueMinigame.card.schedule.stability)
                assertEquals("2026-12-10", dueMinigame.card.dueLocalDay)
                assertEquals("2026-12-06", dueMinigame.card.schedule.lastIntervalAdvancedLocalDay)
                assertEquals(7, dueMinigame.card.schedule.totalRecalls)

                // Second recall on the same due day (even REVIEW) does not advance a second time.
                val sameDaySecond =
                    core.cards
                        .recordRecall(
                            card.id,
                            RecallSource.REVIEW,
                            passed = true,
                        ).requireOutcome()
                assertFalse(sameDaySecond.intervalAdvanced)
                assertEquals(4, sameDaySecond.card.schedule.intervalDays)
                assertEquals("2026-12-10", sameDaySecond.card.dueLocalDay)
                assertEquals(8, sameDaySecond.card.schedule.totalRecalls)
                assertEquals(8, core.cards.recallsForCard(card.id).size)
            }
        }
    }

    private fun sampleAssessment(
        term: String,
        band: Band,
        overall: Double =
            when (band) {
                Band.GOOD -> 91.5
                Band.CLOSE -> 76.0
                Band.NEEDS_PRACTICE -> 48.0
            },
        modelVersion: String = "pam-v1.0-en",
    ): PronunciationAssessment =
        PronunciationAssessment(
            overall = overall,
            band = band,
            confidence = 0.92,
            modelVersion = modelVersion,
            words =
                listOf(
                    WordAssessment(
                        text = term,
                        score = overall,
                        phonemes =
                            listOf(
                                PhonemeAssessment(
                                    expected = "θ",
                                    heard = if (band == Band.NEEDS_PRACTICE) "t" else "θ",
                                    score = overall,
                                    error = if (band == Band.NEEDS_PRACTICE) PhonemeErrorType.SUBSTITUTION else null,
                                ),
                            ),
                    ),
                ),
        )

    @Test
    fun pronunciationCapsLearningAtTwentyDaysNeverGraduatesWithoutReviewAndNeverShrinks() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // 2026-12-18 09:00 +07:00 (matches prototype Scenario 3)
            val clock = FakeClock(utcMs = 1_797_559_200_000L, tzOffsetMinutes = 420)
            WordwayCore(driver = it, clock = clock).use { core ->
                core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()

                // EC-10: IncompleteCard rejected from recordPronunciationAttempt.
                val incomplete =
                    core.cards
                        .saveIncompleteCard(
                            IncompleteCardInput(term = "three", partOfSpeech = PartOfSpeech.NUMERAL),
                        ).requireCard()
                assertEquals(
                    CoreError.IncompleteCardNotEligible(incomplete.id),
                    assertIs<PronunciationRecordOutcome.Failed>(
                        core.cards.recordPronunciationAttempt(incomplete.id, Band.GOOD),
                    ).error,
                )
                assertEquals(emptyList(), core.cards.pronunciationHistoryForCard(incomplete.id))

                // Start with a fresh NEW card and progress strictly through public recordPronunciationAttempt calls.
                val card =
                    assertIs<SaveCardOutcome.Created>(
                        core.cards
                            .saveCandidate(englishCandidate(term = "cup", sense = "cái cốc"))
                            .requireOutcome(),
                    ).card

                // Validation guards: mismatched assessment band and blank audioUri are rejected.
                val mismatched =
                    core.cards.recordPronunciationAttempt(
                        cardId = card.id,
                        band = Band.GOOD,
                        assessment = sampleAssessment("cup", Band.CLOSE),
                    )
                assertIs<PronunciationRecordOutcome.Failed>(mismatched)
                assertIs<CoreError.InvalidPronunciationAttempt>(mismatched.error)

                val blankAudio =
                    core.cards.recordPronunciationAttempt(
                        cardId = card.id,
                        band = Band.GOOD,
                        audioUri = "   ",
                    )
                assertIs<PronunciationRecordOutcome.Failed>(blankAudio)
                assertIs<CoreError.InvalidPronunciationAttempt>(blankAudio.error)

                // Repeated GOOD pronunciation attempts advance interval with 0.5x delta (never shrinking) until hitting 20d cap,
                // staying strictly LEARNING with hasNonPronunciationPass == false.
                val goodAssessment = sampleAssessment("cup", Band.GOOD)
                var lastPronOutcome =
                    core.cards
                        .recordPronunciationAttempt(
                            cardId = card.id,
                            band = Band.GOOD,
                            assessment = goodAssessment,
                            audioUri = "file:///audio/cup-1.wav",
                        ).requireOutcome()
                val firstRecall = assertNotNull(lastPronOutcome.recallOutcome)
                assertTrue(firstRecall.intervalAdvanced)
                assertEquals(firstRecall.recall.id, lastPronOutcome.attempt.recallId)
                assertEquals(Band.GOOD, lastPronOutcome.attempt.band)
                assertEquals(goodAssessment, lastPronOutcome.attempt.assessment)
                assertEquals("pam-v1.0-en", lastPronOutcome.attempt.modelVersion)
                assertEquals("file:///audio/cup-1.wav", lastPronOutcome.attempt.audioUri)
                assertEquals(2, lastPronOutcome.card.schedule.intervalDays)
                assertEquals(Mastery.LEARNING, lastPronOutcome.card.mastery)
                assertFalse(lastPronOutcome.card.schedule.hasNonPronunciationPass)

                var previousInterval = lastPronOutcome.card.schedule.intervalDays
                var attemptsCount = 1
                while (lastPronOutcome.card.schedule.intervalDays < 20) {
                    clock.advanceDays(
                        lastPronOutcome.card.schedule.intervalDays
                            .toLong(),
                    )
                    lastPronOutcome =
                        core.cards
                            .recordPronunciationAttempt(
                                cardId = card.id,
                                band = Band.GOOD,
                                assessment = goodAssessment,
                            ).requireOutcome()
                    attemptsCount += 1
                    assertTrue(
                        lastPronOutcome.card.schedule.intervalDays > previousInterval,
                        "Expected interval to grow monotonically without shrinking",
                    )
                    assertTrue(lastPronOutcome.card.schedule.intervalDays <= 20)
                    assertEquals(Mastery.LEARNING, lastPronOutcome.card.mastery)
                    assertFalse(lastPronOutcome.card.schedule.hasNonPronunciationPass)
                    previousInterval = lastPronOutcome.card.schedule.intervalDays
                }
                assertEquals(20, lastPronOutcome.card.schedule.intervalDays)
                assertEquals(20.0, lastPronOutcome.card.schedule.stability)

                // Step 2: Advance +20d -> CLOSE at 20d -> stays capped at 20d, never shrinks, never graduates to MASTERED.
                clock.advanceDays(20)
                val p2 =
                    core.cards
                        .recordPronunciationAttempt(
                            cardId = card.id,
                            band = Band.CLOSE,
                            assessment = sampleAssessment("cup", Band.CLOSE),
                        ).requireOutcome()
                attemptsCount += 1
                val p2Recall = assertNotNull(p2.recallOutcome)
                assertFalse(p2Recall.intervalAdvanced)
                assertEquals(p2Recall.recall.id, p2.attempt.recallId)
                assertEquals(20, p2.card.schedule.intervalDays)
                assertEquals(20.0, p2.card.schedule.stability)
                assertEquals(Mastery.LEARNING, p2.card.mastery)
                assertFalse(p2.card.schedule.hasNonPronunciationPass)
                assertEquals(attemptsCount, p2.card.schedule.totalRecalls)

                // Step 3: NEEDS_PRACTICE -> saves attempt only, ZERO Recall, schedule unchanged.
                val recallsBeforeNeedsPractice = core.cards.recallsForCard(card.id)
                val dueBeforeNeedsPractice = p2.card.dueLocalDay
                val np =
                    core.cards
                        .recordPronunciationAttempt(
                            cardId = card.id,
                            band = Band.NEEDS_PRACTICE,
                            assessment = sampleAssessment("cup", Band.NEEDS_PRACTICE),
                        ).requireOutcome()
                attemptsCount += 1
                assertNull(np.recallOutcome)
                assertNull(np.attempt.recallId)
                assertEquals(Band.NEEDS_PRACTICE, np.attempt.band)
                assertEquals(20, np.card.schedule.intervalDays)
                assertEquals(dueBeforeNeedsPractice, np.card.dueLocalDay)
                assertEquals(Mastery.LEARNING, np.card.mastery)
                assertEquals(recallsBeforeNeedsPractice, core.cards.recallsForCard(card.id))
                assertEquals(attemptsCount, core.cards.pronunciationHistoryForCard(card.id).size)

                // Step 4: Advance +20d -> passing REVIEW graduates card to MASTERED (>= 21d)!
                clock.advanceDays(20)
                val reviewGrad = core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true).requireOutcome()
                assertTrue(reviewGrad.intervalAdvanced)
                assertEquals(Mastery.MASTERED, reviewGrad.card.mastery)
                assertTrue(reviewGrad.card.schedule.intervalDays >= 21)
                assertTrue(reviewGrad.card.schedule.hasNonPronunciationPass)

                // Also verify a smaller LEARNING card (after 1 GOOD pron -> 2d) advances via 0.5x delta without shrinking.
                val smallCard =
                    assertIs<SaveCardOutcome.Created>(
                        core.cards
                            .saveCandidate(englishCandidate(term = "mug", sense = "ca uống nước"))
                            .requireOutcome(),
                    ).card
                val smallFirst = core.cards.recordPronunciationAttempt(smallCard.id, Band.GOOD).requireOutcome()
                assertEquals(2, smallFirst.card.schedule.intervalDays)
                clock.advanceDays(2)
                val smallSecond = core.cards.recordPronunciationAttempt(smallCard.id, Band.GOOD).requireOutcome()
                assertTrue(smallSecond.card.schedule.intervalDays > 2)
                assertTrue(smallSecond.card.schedule.intervalDays <= 20)
                assertEquals(Mastery.LEARNING, smallSecond.card.mastery)
            }
        }
    }

    @Test
    fun ac06_1NeedsPracticeOnMasteredLeavesMasteryScheduleAndRecallsUnchangedAndGoodDoesNotShrinkMastered() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // 2026-12-20 09:00 +07:00
            val clock = FakeClock(utcMs = 1_797_732_000_000L, tzOffsetMinutes = 420)
            val npAssessment = sampleAssessment("three", Band.NEEDS_PRACTICE)
            val goodAssessment = sampleAssessment("three", Band.GOOD)
            val (enTrack, three, goodRecall) =
                WordwayCore(driver = it, clock = clock).use { core ->
                    val enTrack = core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()

                    val three =
                        assertIs<SaveCardOutcome.Created>(
                            core.cards
                                .saveCandidate(englishCandidate(term = "three", sense = "số ba"))
                                .requireOutcome(),
                        ).card
                    graduateCardToMastered(core, clock, three.id)
                    val masteredBeforePron = requireNotNull(core.cards.card(three.id))
                    val masteredSchedule = masteredBeforePron.schedule
                    val recallsBeforePron = core.cards.recallsForCard(three.id)
                    assertEquals(Mastery.MASTERED, masteredSchedule.mastery)
                    assertEquals(35, masteredSchedule.intervalDays)
                    assertEquals(1, core.cards.state.value.masteredCardCount)

                    // Advance to due date (+35d) so GOOD pronunciation runs on a due MASTERED card.
                    clock.advanceDays(masteredSchedule.intervalDays.toLong())

                    // AC-06.1: NEEDS_PRACTICE leaves Mastery, due date, schedule, and recalls table untouched.
                    val npOutcome =
                        core.cards
                            .recordPronunciationAttempt(
                                cardId = three.id,
                                band = Band.NEEDS_PRACTICE,
                                assessment = npAssessment,
                                audioUri = "file:///audio/three-1.wav",
                            ).requireOutcome()

                    assertNull(npOutcome.recallOutcome)
                    assertNull(npOutcome.attempt.recallId)
                    assertEquals(Mastery.MASTERED, npOutcome.card.mastery)
                    assertEquals(masteredSchedule, npOutcome.card.schedule)
                    assertEquals(recallsBeforePron, core.cards.recallsForCard(three.id))
                    assertEquals(1, core.cards.state.value.masteredCardCount)

                    // GOOD pronunciation on already-MASTERED 35d card must NOT shrink interval to 20d.
                    clock.advanceMinutes(10)
                    val goodOutcome =
                        core.cards
                            .recordPronunciationAttempt(
                                cardId = three.id,
                                band = Band.GOOD,
                                assessment = goodAssessment,
                            ).requireOutcome()

                    val goodRecall = assertNotNull(goodOutcome.recallOutcome)
                    assertFalse(goodRecall.intervalAdvanced)
                    assertEquals(goodRecall.recall.id, goodOutcome.attempt.recallId)
                    assertEquals(Mastery.MASTERED, goodOutcome.card.mastery)
                    assertEquals(35, goodOutcome.card.schedule.intervalDays)
                    assertTrue(goodOutcome.card.schedule.stability > masteredSchedule.stability)
                    assertEquals(recallsBeforePron.size + 1, core.cards.recallsForCard(three.id).size)
                    Triple(enTrack, three, goodRecall)
                }

            // Persists across restart with full assessment JSON round-trip.
            WordwayCore(driver = it, clock = clock).use { restarted ->
                restarted.learner.switchActiveTrack(enTrack.id).requireTrack()
                val history = restarted.cards.pronunciationHistoryForCard(three.id)
                assertEquals(2, history.size)
                assertEquals(listOf(Band.NEEDS_PRACTICE, Band.GOOD), history.map { h -> h.band })
                assertNull(history[0].recallId)
                assertEquals(goodRecall.recall.id, history[1].recallId)
                assertEquals(npAssessment, history[0].assessment)
                assertEquals(goodAssessment, history[1].assessment)
            }
        }
    }

    @Test
    fun forgettingMasteredCardAppliesSoftLapseAndForgettingNewOrLearningResetsToOneDay() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // 2026-12-20 09:00 +07:00 (matches prototype Scenario 4)
            val clock = FakeClock(utcMs = 1_797_732_000_000L, tzOffsetMinutes = 420)
            WordwayCore(driver = it, clock = clock).use { core ->
                core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()

                // 1. MASTERED at 35d forgotten via REVIEW -> LEARNING with 7-day soft lapse (not 1 day!).
                val mastered35 =
                    assertIs<SaveCardOutcome.Created>(
                        core.cards
                            .saveCandidate(englishCandidate(term = "cup", sense = "cái cốc"))
                            .requireOutcome(),
                    ).card
                graduateCardToMastered(core, clock, mastered35.id, RecallSource.REVIEW)
                assertEquals(35, requireNotNull(core.cards.card(mastered35.id)).schedule.intervalDays)
                assertEquals(1, core.cards.state.value.masteredCardCount)

                clock.advanceDays(35)
                val softLapse35 =
                    core.cards.recordRecall(mastered35.id, RecallSource.REVIEW, passed = false).requireOutcome()
                assertFalse(softLapse35.intervalAdvanced)
                assertEquals(Mastery.LEARNING, softLapse35.card.mastery)
                assertEquals(7, softLapse35.card.schedule.intervalDays)
                assertEquals(7.0, softLapse35.card.schedule.stability)
                assertTrue(softLapse35.card.schedule.hasNonPronunciationPass)
                assertEquals(Mastery.MASTERED, softLapse35.recall.prevMastery)
                assertEquals(Mastery.LEARNING, softLapse35.recall.nextMastery)
                assertEquals(35, softLapse35.recall.prevIntervalDays)
                assertEquals(7, softLapse35.recall.nextIntervalDays)
                assertFalse(softLapse35.recall.passed)
                assertEquals(0, core.cards.state.value.masteredCardCount)

                // Advance +7 days -> soft-lapsed mastered35 recovers strongly (>= 18d).
                clock.advanceDays(7)
                val recovery =
                    core.cards
                        .recordRecall(
                            mastered35.id,
                            RecallSource.REVIEW,
                            passed = true,
                        ).requireOutcome()
                assertTrue(recovery.intervalAdvanced)
                assertTrue(recovery.card.schedule.intervalDays >= 18)
                assertEquals(Mastery.LEARNING, recovery.card.mastery)

                // 2. MASTERED card with higher difficulty (via an initial lapse then MINIGAME passes) graduates in 21..27d;
                //    forgetting it via MINIGAME applies proportional soft lapse floor(0.25 * prevInterval) (< 7 days)!
                val masteredMinigame =
                    assertIs<SaveCardOutcome.Created>(
                        core.cards
                            .saveCandidate(englishCandidate(term = "plate", sense = "cái đĩa"))
                            .requireOutcome(),
                    ).card
                core.cards.recordRecall(masteredMinigame.id, RecallSource.REVIEW, passed = false).requireOutcome()
                clock.advanceDays(1)
                graduateCardToMastered(core, clock, masteredMinigame.id, RecallSource.MINIGAME)
                val prevMinigameInterval = requireNotNull(core.cards.card(masteredMinigame.id)).schedule.intervalDays
                assertTrue(
                    prevMinigameInterval in 21..27,
                    "Expected graduation interval in 21..27, got $prevMinigameInterval",
                )
                clock.advanceDays(prevMinigameInterval.toLong())
                val softLapseMinigame =
                    core.cards
                        .recordRecall(
                            masteredMinigame.id,
                            RecallSource.MINIGAME,
                            passed = false,
                        ).requireOutcome()
                val expectedSoftLapseDays = minOf(7, maxOf(1, prevMinigameInterval / 4))
                assertTrue(
                    expectedSoftLapseDays in 5..6,
                    "Expected sub-7d proportional soft lapse, got $expectedSoftLapseDays",
                )
                assertFalse(softLapseMinigame.intervalAdvanced)
                assertEquals(Mastery.LEARNING, softLapseMinigame.card.mastery)
                assertEquals(expectedSoftLapseDays, softLapseMinigame.card.schedule.intervalDays)
                assertEquals(expectedSoftLapseDays.toDouble(), softLapseMinigame.card.schedule.stability)

                // 3. NEW card forgotten via REVIEW -> 1-day interval, LEARNING.
                val newCard =
                    assertIs<SaveCardOutcome.Created>(
                        core.cards
                            .saveCandidate(englishCandidate(term = "spoon", sense = "cái thìa"))
                            .requireOutcome(),
                    ).card
                val newFail = core.cards.recordRecall(newCard.id, RecallSource.REVIEW, passed = false).requireOutcome()
                assertFalse(newFail.intervalAdvanced)
                assertEquals(Mastery.LEARNING, newFail.card.mastery)
                assertEquals(1, newFail.card.schedule.intervalDays)
                assertEquals(0.4, newFail.card.schedule.stability)
                assertEquals(7.19, newFail.card.schedule.difficultyFsrs)
                assertFalse(newFail.card.schedule.hasNonPronunciationPass)

                // 4. LEARNING card (11d via 2 REVIEW passes) forgotten via MINIGAME -> resets to 1-day interval.
                val learningCard =
                    assertIs<SaveCardOutcome.Created>(
                        core.cards
                            .saveCandidate(englishCandidate(term = "fork", sense = "cái nĩa"))
                            .requireOutcome(),
                    ).card
                core.cards.recordRecall(learningCard.id, RecallSource.REVIEW, passed = true).requireOutcome()
                clock.advanceDays(3)
                val learning11 =
                    core.cards
                        .recordRecall(learningCard.id, RecallSource.REVIEW, passed = true)
                        .requireOutcome()
                        .card
                assertEquals(11, learning11.schedule.intervalDays)
                assertEquals(Mastery.LEARNING, learning11.mastery)
                clock.advanceDays(11)
                val learningFail =
                    core.cards.recordRecall(learningCard.id, RecallSource.MINIGAME, passed = false).requireOutcome()
                assertFalse(learningFail.intervalAdvanced)
                assertEquals(Mastery.LEARNING, learningFail.card.mastery)
                assertEquals(1, learningFail.card.schedule.intervalDays)
                assertTrue(learningFail.card.schedule.stability < learning11.schedule.stability)
            }
        }
    }

    @Test
    fun ec15OverdueReviewQueueRespectsDailyCapPrioritizesLowestRetrievabilityAndExcludesIncompleteCards() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // Start 49 days before 2026-12-30 (2026-11-11 09:00 +07:00) and drive ALL card schedules strictly
            // through public CardsModule.recordRecall + FakeClock advancement (zero internal backdoors).
            val clock = FakeClock(utcMs = 1_794_362_400_000L, tzOffsetMinutes = 420)
            WordwayCore(driver = it, clock = clock).use { core ->
                // Empty queue when no active track exists.
                assertEquals(emptyList(), core.cards.reviewQueue())

                val enTrack = core.learner.createTrack(TargetLanguage.EN, Level.A2, dailyReviewCap = 3).requireTrack()
                val jaTrack =
                    core.learner
                        .createTrack(TargetLanguage.JA, Level.A1, dailyReviewCap = 10, activate = false)
                        .requireTrack()

                // Day 0 (2026-11-11): cardHighR graduates across Day 0 -> Day 3 -> Day 14 -> MASTERED (S=34.55, due Day 49).
                val cardHighR =
                    assertIs<SaveCardOutcome.Created>(
                        core.cards
                            .saveCandidate(englishCandidate(term = "steady", sense = "ổn định"))
                            .requireOutcome(),
                    ).card
                core.cards.recordRecall(cardHighR.id, RecallSource.REVIEW, passed = true).requireOutcome()
                clock.advanceDays(3) // Day 3
                core.cards.recordRecall(cardHighR.id, RecallSource.REVIEW, passed = true).requireOutcome()
                clock.advanceDays(11) // Day 14
                core.cards.recordRecall(cardHighR.id, RecallSource.REVIEW, passed = true).requireOutcome()

                // Day 14: cardLowestR -> MINIGAME pass (S=2.0, due Day 16; on Day 49 elapsed=35d -> LOWEST R!).
                val cardLowestR =
                    assertIs<SaveCardOutcome.Created>(
                        core.cards
                            .saveCandidate(englishCandidate(term = "critical", sense = "nguy cấp"))
                            .requireOutcome(),
                    ).card
                core.cards.recordRecall(cardLowestR.id, RecallSource.MINIGAME, passed = true).requireOutcome()

                // Day 24 (+10d): cardLowR -> REVIEW pass (S=3.17, due Day 27; on Day 49 elapsed=25d -> 2nd lowest R!).
                clock.advanceDays(10) // Day 24
                val cardLowR =
                    assertIs<SaveCardOutcome.Created>(
                        core.cards
                            .saveCandidate(englishCandidate(term = "urgent", sense = "khẩn cấp"))
                            .requireOutcome(),
                    ).card
                core.cards.recordRecall(cardLowR.id, RecallSource.REVIEW, passed = true).requireOutcome()

                // Day 25 (+1d): cardMidR -> REVIEW pass (3d), then Day 28 (+3d): REVIEW pass (S=10.74, due Day 39; on Day 49 elapsed=21d -> 3rd lowest R!).
                clock.advanceDays(1) // Day 25
                val cardMidR =
                    assertIs<SaveCardOutcome.Created>(
                        core.cards
                            .saveCandidate(englishCandidate(term = "fading", sense = "mờ dần"))
                            .requireOutcome(),
                    ).card
                core.cards.recordRecall(cardMidR.id, RecallSource.REVIEW, passed = true).requireOutcome()
                clock.advanceDays(3) // Day 28
                core.cards.recordRecall(cardMidR.id, RecallSource.REVIEW, passed = true).requireOutcome()

                // Day 48 (+20d): futureCard -> REVIEW pass (3d, due Day 51 -> NOT due on Day 49!).
                clock.advanceDays(20) // Day 48
                val futureCard =
                    assertIs<SaveCardOutcome.Created>(
                        core.cards
                            .saveCandidate(englishCandidate(term = "future", sense = "tương lai"))
                            .requireOutcome(),
                    ).card
                core.cards.recordRecall(futureCard.id, RecallSource.REVIEW, passed = true).requireOutcome()

                // Day 49 (+1d, 2026-12-30): create IncompleteCard (excluded) and fresh NEW card (lowest priority after reviewed due cards).
                clock.advanceDays(1) // Day 49
                val incomplete =
                    core.cards
                        .saveIncompleteCard(
                            IncompleteCardInput(term = "incomplete-term", partOfSpeech = PartOfSpeech.NOUN),
                        ).requireCard()
                val newCard =
                    assertIs<SaveCardOutcome.Created>(
                        core.cards
                            .saveCandidate(englishCandidate(term = "fresh", sense = "mới"))
                            .requireOutcome(),
                    ).card

                // Default reviewQueue() caps at Track.dailyReviewCap = 3 and orders strictly by lowest retrievability first!
                val queue = core.cards.reviewQueue()
                assertEquals(listOf(cardLowestR.id, cardLowR.id, cardMidR.id), queue.map { c -> c.id })
                assertFalse(queue.any { c -> c.id == incomplete.id || c.id == futureCard.id })
                assertEquals(3, core.cards.state.value.dueReviewCount)

                // Explicit limit=5 returns all 5 due complete cards in priority order: 4 reviewed (lowest R first), then NEW.
                assertEquals(
                    listOf(cardLowestR.id, cardLowR.id, cardMidR.id, cardHighR.id, newCard.id),
                    core.cards.reviewQueue(limit = 5).map { c -> c.id },
                )
                assertEquals(emptyList(), core.cards.reviewQueue(limit = 0))

                // Track isolation (EC-14): switching to JA track gives empty review queue.
                core.learner.switchActiveTrack(jaTrack.id).requireTrack()
                assertEquals(emptyList(), core.cards.reviewQueue())
                assertEquals(0, core.cards.state.value.dueReviewCount)
                core.learner.switchActiveTrack(enTrack.id).requireTrack()

                // Reviewing cards against today's dailyReviewCap = 3 decrements remaining budget to 0 cleanly (EC-15).
                core.cards.recordRecall(cardLowestR.id, RecallSource.REVIEW, passed = true).requireOutcome()
                assertEquals(listOf(cardLowR.id, cardMidR.id), core.cards.reviewQueue().map { c -> c.id })
                assertEquals(2, core.cards.state.value.dueReviewCount)

                // Repeating REVIEW on cardLowestR same day does NOT double-count against daily cap.
                core.cards.recordRecall(cardLowestR.id, RecallSource.REVIEW, passed = true).requireOutcome()
                assertEquals(2, core.cards.reviewQueue().size)

                // Failing cardLowR counts as 1 reviewed card today; passing cardMidR exhausts cap of 3.
                core.cards.recordRecall(cardLowR.id, RecallSource.REVIEW, passed = false).requireOutcome()
                assertEquals(listOf(cardMidR.id), core.cards.reviewQueue().map { c -> c.id })
                assertEquals(1, core.cards.state.value.dueReviewCount)

                core.cards.recordRecall(cardMidR.id, RecallSource.REVIEW, passed = true).requireOutcome()
                assertEquals(emptyList(), core.cards.reviewQueue())
                assertEquals(0, core.cards.state.value.dueReviewCount)

                // Raising dailyReviewCap to 4 on the same day unlocks 1 more due card (cardHighR).
                core.learner.updateTrackDailyReviewCap(enTrack.id, 4).requireTrack()
                assertEquals(listOf(cardHighR.id), core.cards.reviewQueue().map { c -> c.id })
                assertEquals(1, core.cards.state.value.dueReviewCount)

                // Next day (2026-12-31): daily budget resets cleanly.
                // cardHighR is now 1 day overdue (elapsed 31d / S=30 -> R≈0.897), lower than cardLowR
                // which was just lapsed yesterday (elapsed 1d / S≈1.89 -> R≈0.943), followed by newCard.
                clock.advanceDays(1)
                val nextDayQueue = core.cards.reviewQueue()
                assertEquals(listOf(cardHighR.id, cardLowR.id, newCard.id), nextDayQueue.map { c -> c.id })
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cardsSliceSurfacesReviewAndPronunciationStateUpdatesAndMergePreservesRecallHistory() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
                val core = WordwayCore(driver = it, clock = clock)
                val emissions = mutableListOf<CardsSlice>()
                val collectJob =
                    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                        core.cards.state.collect { snapshot -> emissions.add(snapshot) }
                    }

                try {
                    core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()
                    val incomplete =
                        core.cards
                            .saveIncompleteCard(
                                IncompleteCardInput(term = "draft", partOfSpeech = PartOfSpeech.NOUN),
                            ).requireCard()
                    val cardA =
                        assertIs<SaveCardOutcome.Created>(
                            core.cards
                                .saveCandidate(englishCandidate(term = "cup", sense = "cái cốc"))
                                .requireOutcome(),
                        ).card
                    val cardB =
                        assertIs<SaveCardOutcome.Created>(
                            core.cards
                                .saveCandidate(englishCandidate(term = "mug", sense = "cái ca"))
                                .requireOutcome(),
                        ).card
                    assertEquals(2, emissions.last().dueReviewCount)
                    val revisionBeforeBadRecall = emissions.last().revision

                    // Rejected recall on IncompleteCard returns IncompleteCardNotEligible without bumping revision.
                    val badRecall = core.cards.recordRecall(incomplete.id, RecallSource.REVIEW, passed = true)
                    val badRecallFailure = assertIs<RecallMutationOutcome.Failed>(badRecall)
                    assertEquals(CoreError.IncompleteCardNotEligible(incomplete.id), badRecallFailure.error)
                    assertTrue(badRecallFailure.messageVi.isNotBlank())
                    assertEquals(revisionBeforeBadRecall, emissions.last().revision)

                    // Successful recall updates dueReviewCount and bumps CardsSlice revision.
                    core.cards.recordRecall(cardA.id, RecallSource.REVIEW, passed = true).requireOutcome()
                    assertEquals(1, emissions.last().dueReviewCount)
                    assertTrue(emissions.last().revision > revisionBeforeBadRecall)
                    assertEquals(listOf(cardB.id), core.cards.reviewQueue().map { c -> c.id })
                    assertEquals(1, core.cards.recallsForCard(cardA.id).size)

                    // Pronunciation attempt through CardsModule persists and links history.
                    core.cards
                        .recordPronunciationAttempt(
                            cardId = cardB.id,
                            band = Band.NEEDS_PRACTICE,
                            assessment = sampleAssessment("mug", Band.NEEDS_PRACTICE),
                        ).requireOutcome()
                    assertEquals(1, core.cards.pronunciationHistoryForCard(cardB.id).size)
                    assertEquals(emptyList(), core.cards.recallsForCard(cardB.id))

                    // Merging cardA into cardB preserves cardA's recall history and cardB's pronunciation history on survivor!
                    val merged =
                        core.cards.mergeCards(sourceCardId = cardA.id, targetCardId = cardB.id).requireCard()
                    assertEquals(cardB.id, merged.id)
                    assertEquals(1, core.cards.recallsForCard(merged.id).size)
                    assertEquals(1, core.cards.pronunciationHistoryForCard(merged.id).size)
                } finally {
                    collectJob.cancel()
                    core.close()
                }
            }
        }
}
