package com.wordway.shared.core

import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.ask.AskDirectSubmissionOutcome
import com.wordway.shared.core.cards.AutoSaveOutcome
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.CardEdit
import com.wordway.shared.core.cards.DuplicateResolution
import com.wordway.shared.core.cards.EditCardOutcome
import com.wordway.shared.core.cards.IncompleteCardInput
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.engine.AskSubmissionOutcome
import com.wordway.shared.core.engine.FakeEngine
import com.wordway.shared.core.review.PronunciationAttemptOutcome
import com.wordway.shared.core.review.RecallOutcome
import com.wordway.shared.core.streak.LearningDay
import com.wordway.shared.core.streak.StreakState
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WordwayCoreStreakTest {
    private fun TrackMutationOutcome.requireTrack(): Track = assertIs<TrackMutationOutcome.Succeeded>(this).track

    private fun AskDirectSubmissionOutcome.requireOutcome(): AskSubmissionOutcome =
        assertIs<AskDirectSubmissionOutcome.Succeeded>(this).outcome

    private fun CardSaveOutcome.requireOutcome(): SaveCardOutcome = assertIs<CardSaveOutcome.Saved>(this).outcome

    private fun CardMutationOutcome.requireCard(): Card = assertIs<CardMutationOutcome.Succeeded>(this).card

    private fun CardEditOutcome.requireOutcome(): EditCardOutcome = assertIs<CardEditOutcome.Succeeded>(this).outcome

    private fun AutoSaveEvaluationOutcome.requireOutcome(): AutoSaveOutcome =
        assertIs<AutoSaveEvaluationOutcome.Evaluated>(this).outcome

    private fun RecallMutationOutcome.requireOutcome(): RecallOutcome =
        assertIs<RecallMutationOutcome.Recorded>(this).outcome

    private fun PronunciationRecordOutcome.requireOutcome(): PronunciationAttemptOutcome =
        assertIs<PronunciationRecordOutcome.Recorded>(this).outcome

    private fun candidate(
        term: String = "cup",
        canonicalTerm: String = term.lowercase(),
        sense: String = "cái cốc",
        targetLanguage: TargetLanguage = TargetLanguage.EN,
    ): CardCandidate =
        CardCandidate(
            term = term,
            canonicalTerm = canonicalTerm,
            partOfSpeech = PartOfSpeech.NOUN,
            sense = sense,
            phonetic = "/kʌp/",
            example =
                CardExample(
                    target = "I drink tea from a $term.",
                    native = "Tôi uống trà bằng $sense.",
                ),
            topic = "Dining",
            difficulty = Difficulty.A1,
            targetLanguage = targetLanguage,
            nativeLanguage = LanguageCode.VI,
            confidence = 0.95,
        )

    @Test
    fun ac04_1AndF44CountsOnlyCardSavesAndRecallsAcrossAllTracksNeverAskOnlyOrNeedsPractice() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                // 2026-12-01 09:00 +07:00 = 2026-12-01T02:00:00Z
                val clock = FakeClock(utcMs = 1_796_090_400_000L, tzOffsetMinutes = 420)
                val engine = FakeEngine()
                WordwayCore(driver = it, clock = clock, engine = engine).use { core ->
                    // Initial empty streak & heatmap.
                    assertEquals(StreakState(), core.learner.streak())
                    assertEquals(emptyList(), core.learner.learningDays())
                    assertEquals(0, core.learner.state.value.streakCount)
                    assertNull(core.learner.state.value.lastLearningDay)

                    val enTrack = core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()
                    val jaTrack = core.learner.createTrack(TargetLanguage.JA, Level.A1, activate = false).requireTrack()

                    // Asking without saving a Card never marks a LearningDay or increments Streak.
                    repeat(2) {
                        clock.advanceMinutes(1)
                        val askOutcome = core.ask.submitDirectAsk(questionText = "What is this?").requireOutcome()
                        assertIs<AskSubmissionOutcome.Completed>(askOutcome)
                    }
                    assertEquals(0, core.learner.streak().currentCount)
                    assertEquals(emptyList(), core.learner.learningDays())

                    // Day 1 (2026-12-01): Save Card on EN track -> Streak 0 -> 1.
                    val day1Utc = clock.utcMs
                    val enCard =
                        assertIs<SaveCardOutcome.Created>(
                            core.cards
                                .saveCandidate(
                                    candidate(term = "cup", sense = "cái cốc", targetLanguage = TargetLanguage.EN),
                                    photoUri = "file:///photos/cup-1.jpg",
                                ).requireOutcome(),
                        ).card
                    assertEquals(1, core.learner.streak().currentCount)
                    assertEquals(1, core.learner.streak().longestCount)
                    assertEquals("2026-12-01", core.learner.streak().lastLearningDay)
                    assertEquals(day1Utc, core.learner.streak().lastLearningUtcMs)
                    assertEquals(day1Utc, core.learner.streak().highWaterUtcMs)
                    assertFalse(core.learner.streak().clockRollbackDetected)
                    assertEquals(1, core.learner.state.value.streakCount)
                    assertEquals("2026-12-01", core.learner.state.value.lastLearningDay)

                    // Same day: DuplicateMatch prompt does NOT increment savedCardCount in LearningDay.
                    clock.advanceMinutes(5)
                    assertIs<SaveCardOutcome.DuplicateMatch>(
                        core.cards
                            .saveCandidate(
                                candidate(
                                    term = "cup",
                                    sense = "chiếc cúp vô địch",
                                    targetLanguage = TargetLanguage.EN,
                                ),
                            ).requireOutcome(),
                    )
                    assertEquals(
                        listOf(
                            LearningDay(
                                localDay = "2026-12-01",
                                savedCardCount = 1,
                                recallCount = 0,
                                firstActivityUtcMs = day1Utc,
                                lastActivityUtcMs = day1Utc,
                            ),
                        ),
                        core.learner.learningDays(),
                    )

                    // Same day: AutoMerged photo capture DOES count as a Card save without double-incrementing Streak.
                    clock.advanceMinutes(5)
                    val mergeUtc = clock.utcMs
                    assertIs<SaveCardOutcome.AutoMerged>(
                        core.cards
                            .saveCandidate(
                                candidate(term = "a cup", sense = "cái cốc", targetLanguage = TargetLanguage.EN),
                                photoUri = "file:///photos/cup-2.jpg",
                            ).requireOutcome(),
                    )
                    assertEquals(1, core.learner.streak().currentCount)
                    val day1Summary = core.learner.learningDays().single()
                    assertEquals(2, day1Summary.savedCardCount)
                    assertEquals(mergeUtc, day1Summary.lastActivityUtcMs)

                    // Day 2 (2026-12-02): Switch to Track B (JA), save card on JA + record Recall on JA -> unified Streak 1 -> 2 (F-44).
                    clock.advanceDays(1)
                    core.learner.switchActiveTrack(jaTrack.id).requireTrack()
                    val jaCard =
                        assertIs<SaveCardOutcome.Created>(
                            core.cards
                                .saveCandidate(
                                    candidate(
                                        term = "お茶",
                                        canonicalTerm = "お茶",
                                        sense = "trà",
                                        targetLanguage = TargetLanguage.JA,
                                    ),
                                ).requireOutcome(),
                        ).card
                    assertEquals(2, core.learner.streak().currentCount)
                    assertEquals(2, core.learner.streak().longestCount)
                    assertEquals("2026-12-02", core.learner.streak().lastLearningDay)

                    // Day 3 (2026-12-03): Record Recall on Track B (JA) -> single cross-Track Streak 2 -> 3.
                    clock.advanceDays(1)
                    core.cards.recordRecall(jaCard.id, RecallSource.REVIEW, passed = true).requireOutcome()
                    assertEquals(3, core.learner.streak().currentCount)
                    assertEquals("2026-12-03", core.learner.streak().lastLearningDay)
                    val day3Summary = core.learner.learningDays().last()
                    assertEquals(0, day3Summary.savedCardCount)
                    assertEquals(1, day3Summary.recallCount)

                    // Day 4 (2026-12-04): ManualCard on EN -> Streak 3 -> 4.
                    clock.advanceDays(1)
                    core.learner.switchActiveTrack(enTrack.id).requireTrack()
                    assertIs<SaveCardOutcome.Created>(
                        core.cards
                            .createManualCard(ManualCardInput(term = "plate", sense = "cái đĩa"))
                            .requireOutcome(),
                    )
                    assertEquals(4, core.learner.streak().currentCount)

                    // Day 5 (2026-12-05): IncompleteCard save -> Streak 4 -> 5.
                    clock.advanceDays(1)
                    core.cards.saveIncompleteCard(IncompleteCardInput(term = "kettle")).requireCard()
                    assertEquals(5, core.learner.streak().currentCount)

                    // Day 6 (2026-12-06): AutoSave enabled -> AutoSaved -> Streak 5 -> 6.
                    clock.advanceDays(1)
                    core.learner.setAutoSave(true)
                    assertIs<AutoSaveOutcome.AutoSaved>(
                        core.cards
                            .evaluateAutoSave(
                                listOf(
                                    candidate(term = "spoon", sense = "cái thìa", targetLanguage = TargetLanguage.EN),
                                ),
                            ).requireOutcome(),
                    )
                    assertEquals(6, core.learner.streak().currentCount)
                    assertEquals(6, core.learner.streak().longestCount)
                    assertEquals("2026-12-06", core.learner.streak().lastLearningDay)

                    // Day 7 (2026-12-07): AC-04.1 + F-69 / AC-06.1:
                    // Asking 3 times without saving AND recording NEEDS_PRACTICE PronunciationAttempt
                    // must NOT mark Day 7 as a LearningDay or increment Streak from 6 -> 7!
                    clock.advanceDays(1)
                    repeat(3) { idx ->
                        clock.advanceMinutes(2)
                        val ask = core.ask.submitDirectAsk(questionText = "Question #${idx + 1}").requireOutcome()
                        assertIs<AskSubmissionOutcome.Completed>(ask)
                    }
                    clock.advanceMinutes(2)
                    val needsPractice =
                        core.cards.recordPronunciationAttempt(enCard.id, Band.NEEDS_PRACTICE).requireOutcome()
                    assertNull(needsPractice.recallOutcome)

                    // Also verify AutoSave ManualConfirmationRequired does NOT count.
                    core.learner.setAutoSave(false)
                    assertIs<AutoSaveOutcome.ManualConfirmationRequired>(
                        core.cards
                            .evaluateAutoSave(
                                listOf(candidate(term = "fork", sense = "cái nĩa", targetLanguage = TargetLanguage.EN)),
                            ).requireOutcome(),
                    )

                    assertEquals(6, core.learner.streak().currentCount)
                    assertEquals("2026-12-06", core.learner.streak().lastLearningDay)
                    assertEquals(6, core.learner.learningDays().size)
                    assertFalse(core.learner.learningDays().any { d -> d.localDay == "2026-12-07" })

                    // Now a GOOD PronunciationAttempt on Day 7 DOES count -> Streak 6 -> 7!
                    clock.advanceMinutes(2)
                    core.cards.recordPronunciationAttempt(enCard.id, Band.GOOD).requireOutcome()
                    assertEquals(7, core.learner.streak().currentCount)
                    assertEquals(7, core.learner.streak().longestCount)
                    assertEquals("2026-12-07", core.learner.streak().lastLearningDay)
                    assertEquals(7, core.learner.learningDays().size)
                    assertEquals(
                        1,
                        core.learner
                            .learningDays()
                            .last()
                            .recallCount,
                    )
                }

                // Persistence across WordwayCore restart.
                WordwayCore(driver = it, clock = clock, engine = engine).use { restarted ->
                    assertEquals(7, restarted.learner.streak().currentCount)
                    assertEquals(7, restarted.learner.streak().longestCount)
                    assertEquals("2026-12-07", restarted.learner.streak().lastLearningDay)
                    assertEquals(7, restarted.learner.learningDays().size)
                    assertEquals(7, restarted.learner.state.value.streakCount)
                    assertEquals("2026-12-07", restarted.learner.state.value.lastLearningDay)
                    assertTrue(
                        restarted.learner.learningDays().map { d -> d.localDay } ==
                            listOf(
                                "2026-12-01",
                                "2026-12-02",
                                "2026-12-03",
                                "2026-12-04",
                                "2026-12-05",
                                "2026-12-06",
                                "2026-12-07",
                            ),
                    )
                }
            }
        }

    @Test
    fun ac04_3AndEc28PreservesAndIncrementsStreakOnEastboundTwoDayJumpWithin36HoursAndResetsAfterGenuineGap() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // Prototype Scenario 5: Europe (+01:00) -> Japan (+09:00) +20h real UTC.
            // Start 6 consecutive days ending 2026-12-04 22:00 +01:00 (= 2026-12-04T21:00:00Z).
            // Day 1: 2026-11-29 22:00 +01:00 = 2026-11-29T21:00:00Z = 1_795_986_000_000L
            val clock = FakeClock(utcMs = 1_795_986_000_000L, tzOffsetMinutes = 60)
            WordwayCore(driver = it, clock = clock).use { core ->
                core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()

                val card =
                    assertIs<SaveCardOutcome.Created>(
                        core.cards.saveCandidate(candidate(term = "ticket", sense = "vé")).requireOutcome(),
                    ).card
                repeat(5) {
                    clock.advanceDays(1)
                    core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true).requireOutcome()
                }
                // Now at 2026-12-04 22:00 +01:00 (2026-12-04T21:00:00Z), Streak = 6.
                assertEquals(6, core.learner.streak().currentCount)
                assertEquals(6, core.learner.streak().longestCount)
                assertEquals("2026-12-04", core.learner.streak().lastLearningDay)

                // Fly east to Japan (+09:00), +20h real UTC -> local time becomes 2026-12-06 02:00 +09:00 (dayDiff == 2!).
                clock.travel(elapsedHours = 20, newTzOffsetMinutes = 9 * 60)
                core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true).requireOutcome()
                assertEquals(7, core.learner.streak().currentCount)
                assertEquals(7, core.learner.streak().longestCount)
                assertEquals("2026-12-06", core.learner.streak().lastLearningDay)
                assertFalse(core.learner.streak().clockRollbackDetected)

                // AC-04.3: VN (+07:00) at 22:00 -> Japan (+09:00) after +26h real UTC (dayDiff == 2, 26h <= 36h).
                // Move forward to 2026-12-07 22:00 +07:00 = 2026-12-07T15:00:00Z = 1_796_655_600_000L
                clock.utcMs = 1_796_655_600_000L
                clock.tzOffsetMinutes = 7 * 60
                core.cards.recordRecall(card.id, RecallSource.MINIGAME, passed = true).requireOutcome()
                assertEquals(8, core.learner.streak().currentCount)
                assertEquals("2026-12-07", core.learner.streak().lastLearningDay)

                // Fly VN (+07:00) -> Japan (+09:00), +26h real UTC -> 2026-12-09 02:00 +09:00 (dayDiff == 2, 26h <= 36h).
                clock.travel(elapsedHours = 26, newTzOffsetMinutes = 9 * 60)
                core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true).requireOutcome()
                assertEquals(9, core.learner.streak().currentCount)
                assertEquals("2026-12-09", core.learner.streak().lastLearningDay)

                // AC-04.3: VN (+07:00) at 22:00 -> Europe (+01:00) after +26h real UTC (dayDiff == 1).
                // Move to 2026-12-10 22:00 +07:00 = 2026-12-10T15:00:00Z = 1_796_914_800_000L
                clock.utcMs = 1_796_914_800_000L
                clock.tzOffsetMinutes = 7 * 60
                core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true).requireOutcome()
                assertEquals(10, core.learner.streak().currentCount)
                assertEquals("2026-12-10", core.learner.streak().lastLearningDay)

                clock.travel(elapsedHours = 26, newTzOffsetMinutes = 1 * 60) // 2026-12-11 18:00 +01:00
                core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true).requireOutcome()
                assertEquals(11, core.learner.streak().currentCount)
                assertEquals("2026-12-11", core.learner.streak().lastLearningDay)

                // Exact 36h 0m 0s eastbound boundary (dayDiff == 2): still preserved and incremented!
                // From 2026-12-11 18:00 +01:00 (2026-12-11T17:00:00Z) + 36h = 2026-12-13T05:00:00Z
                // -> in +09:00 that is 2026-12-13 14:00 (dayDiff == 2).
                clock.travel(elapsedHours = 36, newTzOffsetMinutes = 9 * 60)
                core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true).requireOutcome()
                assertEquals(12, core.learner.streak().currentCount)
                assertEquals(12, core.learner.streak().longestCount)
                assertEquals("2026-12-13", core.learner.streak().lastLearningDay)

                // Just past 36h boundary (36h + 1 minute) with dayDiff == 2: genuine gap -> resets Streak to 1
                // while preserving longestCount = 12!
                // From 2026-12-13 14:00 +09:00 (2026-12-13T05:00:00Z) + 36h 1m = 2026-12-14T17:01:00Z
                // -> in +09:00 that is 2026-12-15 02:01 (dayDiff == 2, elapsed > 36h).
                clock.advanceHours(36)
                clock.advanceMinutes(1)
                core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true).requireOutcome()
                assertEquals(1, core.learner.streak().currentCount)
                assertEquals(12, core.learner.streak().longestCount)
                assertEquals("2026-12-15", core.learner.streak().lastLearningDay)

                // Multi-day genuine gap (+5 days) resets Streak back to 1 and keeps longestCount = 12.
                clock.advanceDays(1) // 2026-12-16 -> Streak 2
                core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true).requireOutcome()
                assertEquals(2, core.learner.streak().currentCount)

                clock.advanceDays(5) // 2026-12-21 -> gap -> Streak 1
                core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true).requireOutcome()
                assertEquals(1, core.learner.streak().currentCount)
                assertEquals(12, core.learner.streak().longestCount)
                assertEquals("2026-12-21", core.learner.streak().lastLearningDay)
            }
        }
    }

    @Test
    fun westboundDatelineCrossingAcceptsActivityWithoutFalseClockRollbackAndKeepsConsecutiveDaysSound() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // Exact prototype Scenario 5 full loop:
            // Day 1: 2026-12-04 22:00 +01:00 (Europe) = 2026-12-04T21:00:00Z = 1_796_418_000_000L
            val clock = FakeClock(utcMs = 1_796_418_000_000L, tzOffsetMinutes = 60)
            WordwayCore(driver = it, clock = clock).use { core ->
                core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()

                val card =
                    assertIs<SaveCardOutcome.Created>(
                        core.cards.saveCandidate(candidate(term = "passport", sense = "hộ chiếu")).requireOutcome(),
                    ).card
                assertEquals(1, core.learner.streak().currentCount)
                assertEquals(listOf("2026-12-04"), core.learner.learningDays().map { d -> d.localDay })

                // Fly east to Japan (+09:00), +20h real UTC -> 2026-12-06 02:00 +09:00 (eastbound grace: dayDiff == 2, 20h <= 36h).
                // Notice 2026-12-05 is NOT in learning_days yet!
                clock.travel(elapsedHours = 20, newTzOffsetMinutes = 9 * 60)
                val japanUtc = clock.utcMs
                core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true).requireOutcome()

                assertEquals(2, core.learner.streak().currentCount)
                assertEquals(2, core.learner.streak().longestCount)
                assertEquals("2026-12-06", core.learner.streak().lastLearningDay)
                assertEquals(japanUtc, core.learner.streak().highWaterUtcMs)
                assertEquals(listOf("2026-12-04", "2026-12-06"), core.learner.learningDays().map { d -> d.localDay })

                // Cross dateline from Japan (+09:00) to US West Coast (-08:00), +10h real UTC:
                // UTC = 2026-12-06T03:00:00Z -> local time = 2026-12-05 19:00 -08:00 (dayDiff == -1, UTC moved +10h forward!).
                clock.travel(elapsedHours = 10, newTzOffsetMinutes = -8 * 60)
                val usCardUtc = clock.utcMs
                assertTrue(usCardUtc > japanUtc)

                // Both saving a Card AND recording a Recall are accepted without false ClockRollbackDetected!
                val usCard =
                    assertIs<SaveCardOutcome.Created>(
                        core.cards
                            .saveCandidate(candidate(term = "boarding pass", sense = "thẻ lên máy bay"))
                            .requireOutcome(),
                    ).card
                clock.advanceMinutes(10)
                val usRecallUtc = clock.utcMs
                core.cards.recordRecall(usCard.id, RecallSource.REVIEW, passed = true).requireOutcome()

                val afterDateline = core.learner.streak()
                assertFalse(afterDateline.clockRollbackDetected)
                assertEquals(2, afterDateline.currentCount)
                assertEquals(2, afterDateline.longestCount)
                // Max local day preserved so repeating Dec 6 in the US does not double-increment the streak.
                assertEquals("2026-12-06", afterDateline.lastLearningDay)
                assertEquals(usRecallUtc, afterDateline.lastLearningUtcMs)
                assertEquals(usRecallUtc, afterDateline.highWaterUtcMs)

                // 2026-12-05 was recorded cleanly into learning_days in chronological order!
                assertEquals(
                    listOf("2026-12-04", "2026-12-05", "2026-12-06"),
                    core.learner.learningDays().map { d -> d.localDay },
                )
                val dec5 = core.learner.learningDays().first { d -> d.localDay == "2026-12-05" }
                assertEquals(1, dec5.savedCardCount)
                assertEquals(1, dec5.recallCount)
                assertEquals(usCardUtc, dec5.firstActivityUtcMs)
                assertEquals(usRecallUtc, dec5.lastActivityUtcMs)

                // Next morning in US: 2026-12-06 09:00 -08:00 (+14h) -> same max local day 2026-12-06 (no double credit).
                clock.advanceHours(14)
                core.cards.recordRecall(usCard.id, RecallSource.MINIGAME, passed = true).requireOutcome()
                assertEquals(2, core.learner.streak().currentCount)
                assertEquals("2026-12-06", core.learner.streak().lastLearningDay)

                // Following day in US: 2026-12-07 09:00 -08:00 -> consecutive next day (dayDiff == +1) increments 2 -> 3!
                clock.advanceDays(1)
                core.cards.recordRecall(usCard.id, RecallSource.REVIEW, passed = true).requireOutcome()
                assertEquals(3, core.learner.streak().currentCount)
                assertEquals(3, core.learner.streak().longestCount)
                assertEquals("2026-12-07", core.learner.streak().lastLearningDay)
                assertEquals(
                    listOf("2026-12-04", "2026-12-05", "2026-12-06", "2026-12-07"),
                    core.learner.learningDays().map { d -> d.localDay },
                )
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun ec28ClockRollbackGuardBlocksScheduleAndStreakOverwritesPreservesHistoryAndSurfacesLearnerSlice() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                // Day 1: 2026-12-01 09:00 +07:00 = 2026-12-01T02:00:00Z
                val clock = FakeClock(utcMs = 1_796_090_400_000L, tzOffsetMinutes = 420)
                val core = WordwayCore(driver = it, clock = clock)
                val emissions = mutableListOf<LearnerSlice>()
                val collectJob =
                    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                        core.learner.state.collect { snapshot -> emissions.add(snapshot) }
                    }

                try {
                    core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()

                    // Build a 4-day streak (Dec 1..4) and establish FSRS schedule on `card`.
                    val card =
                        assertIs<SaveCardOutcome.Created>(
                            core.cards
                                .saveCandidate(
                                    candidate(term = "cup", sense = "cái cốc"),
                                    photoUri = "file:///photos/cup-1.jpg",
                                ).requireOutcome(),
                        ).card
                    clock.advanceDays(1) // Dec 2
                    core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true).requireOutcome()
                    clock.advanceDays(1) // Dec 3: MergeIntoExisting photo capture counts as Card save.
                    assertIs<SaveCardOutcome.MergedIntoExisting>(
                        core.cards
                            .saveCandidate(
                                candidate(term = "cup", sense = "cái ly uống trà"),
                                photoUri = "file:///photos/cup-2.jpg",
                                resolution = DuplicateResolution.MergeIntoExisting(card.id),
                            ).requireOutcome(),
                    )
                    clock.advanceDays(1) // Dec 4
                    val highWaterUtc = clock.utcMs
                    core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true).requireOutcome()

                    assertEquals(4, core.learner.state.value.streakCount)
                    assertEquals("2026-12-04", core.learner.state.value.lastLearningDay)
                    assertFalse(core.learner.state.value.clockRollbackDetected)
                    assertEquals(highWaterUtc, core.learner.streak().highWaterUtcMs)

                    // Exact 5-minute backward NTP tolerance is allowed and preserves monotonic highWaterUtcMs.
                    clock.rewindMinutes(5)
                    core.cards.recordRecall(card.id, RecallSource.MINIGAME, passed = true).requireOutcome()
                    assertEquals(highWaterUtc, core.learner.streak().highWaterUtcMs)
                    assertFalse(core.learner.streak().clockRollbackDetected)

                    val scheduleBeforeRollback = requireNotNull(core.cards.card(card.id)).schedule
                    val recallsBeforeRollback = core.cards.recallsForCard(card.id)
                    val pronBeforeRollback = core.cards.pronunciationHistoryForCard(card.id)
                    val daysBeforeRollback = core.learner.learningDays()
                    val streakBeforeRollback = core.learner.streak()

                    // Boundary: 5 minutes + 1 ms behind highWaterUtcMs triggers ClockRollbackDetected!
                    clock.rewindMillis(1)
                    val boundaryReject = core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true)
                    val expectedBoundaryErr =
                        CoreError.ClockRollbackDetected(
                            observedUtcMs = clock.utcMs,
                            highWaterUtcMs = highWaterUtc,
                        )
                    val boundaryFailure = assertIs<RecallMutationOutcome.Failed>(boundaryReject)
                    assertEquals(expectedBoundaryErr, boundaryFailure.error)
                    assertTrue(boundaryFailure.messageVi.isNotBlank())
                    assertTrue(emissions.last().clockRollbackDetected)

                    // Roll device clock backward by 2 full days (to 2026-12-02) per EC-28 / Ticket #17 AC.
                    clock.utcMs = highWaterUtc
                    clock.rewindDays(2)
                    val rolledBackUtc = clock.utcMs
                    val expectedRollbackErr =
                        CoreError.ClockRollbackDetected(
                            observedUtcMs = rolledBackUtc,
                            highWaterUtcMs = highWaterUtc,
                        )

                    assertTrue(core.learner.streak().clockRollbackDetected)

                    // 1. recordRecall is rejected: FSRS schedule, recalls, streak, and completed learning_days are untouched!
                    val rollbackRecall = core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true)
                    assertEquals(
                        expectedRollbackErr,
                        assertIs<RecallMutationOutcome.Failed>(rollbackRecall).error,
                    )
                    assertTrue(core.learner.state.value.clockRollbackDetected)
                    assertTrue(emissions.last().clockRollbackDetected)
                    assertEquals(scheduleBeforeRollback, requireNotNull(core.cards.card(card.id)).schedule)
                    assertEquals(recallsBeforeRollback, core.cards.recallsForCard(card.id))
                    assertEquals(daysBeforeRollback, core.learner.learningDays())
                    assertEquals(streakBeforeRollback.currentCount, core.learner.streak().currentCount)
                    assertEquals(streakBeforeRollback.lastLearningDay, core.learner.streak().lastLearningDay)
                    assertEquals(highWaterUtc, core.learner.streak().highWaterUtcMs)

                    // 2. recordPronunciationAttempt for GOOD & CLOSE is rejected without mutating attempts/recalls/schedule/streak.
                    assertEquals(
                        expectedRollbackErr,
                        assertIs<PronunciationRecordOutcome.Failed>(
                            core.cards.recordPronunciationAttempt(card.id, Band.GOOD),
                        ).error,
                    )
                    assertEquals(
                        expectedRollbackErr,
                        assertIs<PronunciationRecordOutcome.Failed>(
                            core.cards.recordPronunciationAttempt(card.id, Band.CLOSE),
                        ).error,
                    )
                    assertEquals(pronBeforeRollback, core.cards.pronunciationHistoryForCard(card.id))
                    assertEquals(recallsBeforeRollback, core.cards.recallsForCard(card.id))
                    assertEquals(scheduleBeforeRollback, requireNotNull(core.cards.card(card.id)).schedule)
                    assertEquals(daysBeforeRollback, core.learner.learningDays())

                    // 3. NEEDS_PRACTICE does not mutate streak, learningDays, or schedule.
                    val np = core.cards.recordPronunciationAttempt(card.id, Band.NEEDS_PRACTICE).requireOutcome()
                    assertNull(np.recallOutcome)
                    assertEquals(scheduleBeforeRollback, requireNotNull(core.cards.card(card.id)).schedule)
                    assertEquals(daysBeforeRollback, core.learner.learningDays())
                    assertEquals(highWaterUtc, core.learner.streak().highWaterUtcMs)

                    // 3b. EC-28: editCard(resetMastery = true) on Term/Sense is rejected under clock rollback
                    //     so past due_local_day schedules are never written!
                    val resetEditRejected =
                        core.cards.editCard(
                            cardId = card.id,
                            edit = CardEdit(term = "teacup", resetMastery = true),
                        )
                    assertEquals(
                        expectedRollbackErr,
                        assertIs<CardEditOutcome.Failed>(resetEditRejected).error,
                    )
                    assertEquals("cup", requireNotNull(core.cards.card(card.id)).term)
                    assertEquals(scheduleBeforeRollback, requireNotNull(core.cards.card(card.id)).schedule)

                    // Metadata-only edit (even with resetMastery = true) and Term/Sense edit with resetMastery = false
                    // do not rewrite due_local_day and remain allowed.
                    core.cards.editCard(card.id, CardEdit(topicName = "Dining", resetMastery = true)).requireOutcome()
                    assertEquals(scheduleBeforeRollback, requireNotNull(core.cards.card(card.id)).schedule)

                    // 4. Card saves during clock rollback keep the Card while NEVER overwriting Streak or prior learning_days,
                    //    even when rolled back to a day before history (2026-11-28)!
                    clock.rewindDays(4) // 2026-11-28
                    assertIs<SaveCardOutcome.Created>(
                        core.cards.saveCandidate(candidate(term = "bowl", sense = "cái bát")).requireOutcome(),
                    )
                    assertIs<SaveCardOutcome.Created>(
                        core.cards
                            .createManualCard(ManualCardInput(term = "tray", sense = "cái khay"))
                            .requireOutcome(),
                    )
                    core.cards.saveIncompleteCard(IncompleteCardInput(term = "napkin")).requireCard()
                    core.learner.setAutoSave(true)
                    assertIs<AutoSaveOutcome.AutoSaved>(
                        core.cards
                            .evaluateAutoSave(listOf(candidate(term = "glass", sense = "cái ly")))
                            .requireOutcome(),
                    )

                    assertEquals(5, core.cards.savedCardCount())
                    assertEquals(4, core.learner.streak().currentCount)
                    assertEquals(4, core.learner.streak().longestCount)
                    assertEquals("2026-12-04", core.learner.streak().lastLearningDay)
                    assertEquals(highWaterUtc, core.learner.streak().highWaterUtcMs)
                    assertTrue(core.learner.streak().clockRollbackDetected)
                    assertTrue(core.learner.state.value.clockRollbackDetected)
                    assertTrue(emissions.last().clockRollbackDetected)
                    // Prior completed learning_days are 100% preserved and neither 2026-12-02 nor 2026-11-28 was modified/added!
                    assertEquals(daysBeforeRollback, core.learner.learningDays())
                    assertFalse(core.learner.learningDays().any { d -> d.localDay == "2026-11-28" })

                    // 5. Restoring the device clock forward clears rollback detection and resumes consecutive Streak cleanly.
                    clock.utcMs = highWaterUtc
                    clock.advanceDays(1) // 2026-12-05 09:00 +07:00
                    // Non-save mutations (editCard, addPhotoToCard) must NOT mark 2026-12-05 as a LearningDay.
                    core.cards.editCard(card.id, CardEdit(topicName = "Kitchen")).requireOutcome()
                    core.cards.addPhotoToCard(card.id, "file:///photos/cup-3.jpg").requireCard()
                    assertEquals(4, core.learner.streak().currentCount)
                    assertEquals("2026-12-04", core.learner.streak().lastLearningDay)
                    assertFalse(core.learner.streak().clockRollbackDetected)

                    // Now recording a valid Recall on 2026-12-05 increments Streak 4 -> 5 and clears clockRollbackDetected!
                    val recovered =
                        core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true).requireOutcome()
                    assertEquals(5, core.learner.state.value.streakCount)
                    assertEquals(5, emissions.last().streakCount)
                    assertEquals(5, core.learner.streak().longestCount)
                    assertEquals("2026-12-05", core.learner.state.value.lastLearningDay)
                    assertFalse(core.learner.state.value.clockRollbackDetected)
                    assertFalse(emissions.last().clockRollbackDetected)
                    assertEquals(5, core.learner.learningDays().size)
                    assertEquals(recallsBeforeRollback.size + 1, core.cards.recallsForCard(card.id).size)
                    assertEquals("2026-12-05", recovered.recall.recordedLocalDay)
                } finally {
                    collectJob.cancel()
                    core.close()
                }
            }
        }
}
