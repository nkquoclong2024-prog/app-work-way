package com.wordway.shared.core

import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.cards.AutoSaveOutcome
import com.wordway.shared.core.cards.CardEdit
import com.wordway.shared.core.cards.DuplicateResolution
import com.wordway.shared.core.cards.IncompleteCardInput
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.engine.AskSubmissionOutcome
import com.wordway.shared.core.engine.FakeEngine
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
                val core = WordwayCore(driver = it, clock = clock, engine = engine)

                // Initial empty streak & heatmap.
                assertEquals(StreakState(), core.streak())
                assertEquals(emptyList(), core.learningDays())
                assertEquals(0, core.state.value.streakCount)
                assertNull(core.state.value.lastLearningDay)

                val enTrack = core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
                val jaTrack = core.createTrack(TargetLanguage.JA, Level.A1, activate = false).getOrThrow()

                // Asking without saving a Card never marks a LearningDay or increments Streak.
                repeat(2) {
                    clock.advanceMinutes(1)
                    val askOutcome = core.submitAsk(questionText = "What is this?").getOrThrow()
                    assertIs<AskSubmissionOutcome.Completed>(askOutcome)
                }
                assertEquals(0, core.streak().currentCount)
                assertEquals(emptyList(), core.learningDays())

                // Day 1 (2026-12-01): Save Card on EN track -> Streak 0 -> 1.
                val day1Utc = clock.utcMs
                val enCard =
                    assertIs<SaveCardOutcome.Created>(
                        core
                            .saveCardCandidate(
                                candidate(term = "cup", sense = "cái cốc", targetLanguage = TargetLanguage.EN),
                                photoUri = "file:///photos/cup-1.jpg",
                            ).getOrThrow(),
                    ).card
                assertEquals(1, core.streak().currentCount)
                assertEquals(1, core.streak().longestCount)
                assertEquals("2026-12-01", core.streak().lastLearningDay)
                assertEquals(day1Utc, core.streak().lastLearningUtcMs)
                assertEquals(day1Utc, core.streak().highWaterUtcMs)
                assertFalse(core.streak().clockRollbackDetected)
                assertEquals(1, core.state.value.streakCount)
                assertEquals("2026-12-01", core.state.value.lastLearningDay)

                // Same day: DuplicateMatch prompt does NOT increment savedCardCount in LearningDay.
                clock.advanceMinutes(5)
                assertIs<SaveCardOutcome.DuplicateMatch>(
                    core
                        .saveCardCandidate(
                            candidate(term = "cup", sense = "chiếc cúp vô địch", targetLanguage = TargetLanguage.EN),
                        ).getOrThrow(),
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
                    core.learningDays(),
                )

                // Same day: AutoMerged photo capture DOES count as a Card save without double-incrementing Streak.
                clock.advanceMinutes(5)
                val mergeUtc = clock.utcMs
                assertIs<SaveCardOutcome.AutoMerged>(
                    core
                        .saveCardCandidate(
                            candidate(term = "a cup", sense = "cái cốc", targetLanguage = TargetLanguage.EN),
                            photoUri = "file:///photos/cup-2.jpg",
                        ).getOrThrow(),
                )
                assertEquals(1, core.streak().currentCount)
                assertEquals(2, core.learningDays().single().savedCardCount)
                assertEquals(mergeUtc, core.learningDays().single().lastActivityUtcMs)

                // Day 2 (2026-12-02): Switch to Track B (JA), save card on JA + record Recall on JA -> unified Streak 1 -> 2 (F-44).
                clock.advanceDays(1)
                core.switchActiveTrack(jaTrack.id).getOrThrow()
                val jaCard =
                    assertIs<SaveCardOutcome.Created>(
                        core
                            .saveCardCandidate(
                                candidate(
                                    term = "お茶",
                                    canonicalTerm = "お茶",
                                    sense = "trà",
                                    targetLanguage = TargetLanguage.JA,
                                ),
                            ).getOrThrow(),
                    ).card
                assertEquals(2, core.streak().currentCount)
                assertEquals(2, core.streak().longestCount)
                assertEquals("2026-12-02", core.streak().lastLearningDay)

                // Day 3 (2026-12-03): Record Recall on Track B (JA) -> single cross-Track Streak 2 -> 3.
                clock.advanceDays(1)
                core.recordRecall(jaCard.id, RecallSource.REVIEW, passed = true).getOrThrow()
                assertEquals(3, core.streak().currentCount)
                assertEquals("2026-12-03", core.streak().lastLearningDay)
                assertEquals(0, core.learningDays().last().savedCardCount)
                assertEquals(1, core.learningDays().last().recallCount)

                // Day 4 (2026-12-04): ManualCard on EN -> Streak 3 -> 4.
                clock.advanceDays(1)
                core.switchActiveTrack(enTrack.id).getOrThrow()
                assertIs<SaveCardOutcome.Created>(
                    core.createManualCard(ManualCardInput(term = "plate", sense = "cái đĩa")).getOrThrow(),
                )
                assertEquals(4, core.streak().currentCount)

                // Day 5 (2026-12-05): IncompleteCard save -> Streak 4 -> 5.
                clock.advanceDays(1)
                core.saveIncompleteCard(IncompleteCardInput(term = "kettle")).getOrThrow()
                assertEquals(5, core.streak().currentCount)

                // Day 6 (2026-12-06): AutoSave enabled -> AutoSaved -> Streak 5 -> 6.
                clock.advanceDays(1)
                core.updateSettings(autoSave = true)
                assertIs<AutoSaveOutcome.AutoSaved>(
                    core
                        .evaluateAutoSave(
                            listOf(candidate(term = "spoon", sense = "cái thìa", targetLanguage = TargetLanguage.EN)),
                        ).getOrThrow(),
                )
                assertEquals(6, core.streak().currentCount)
                assertEquals(6, core.streak().longestCount)
                assertEquals("2026-12-06", core.streak().lastLearningDay)

                // Day 7 (2026-12-07): AC-04.1 + F-69 / AC-06.1:
                // Asking 3 times without saving AND recording NEEDS_PRACTICE PronunciationAttempt
                // must NOT mark Day 7 as a LearningDay or increment Streak from 6 -> 7!
                clock.advanceDays(1)
                repeat(3) { idx ->
                    clock.advanceMinutes(2)
                    val ask = core.submitAsk(questionText = "Question #${idx + 1}").getOrThrow()
                    assertIs<AskSubmissionOutcome.Completed>(ask)
                }
                clock.advanceMinutes(2)
                val needsPractice = core.recordPronunciationAttempt(enCard.id, Band.NEEDS_PRACTICE).getOrThrow()
                assertNull(needsPractice.recallOutcome)

                // Also verify AutoSave ManualConfirmationRequired does NOT count.
                core.updateSettings(autoSave = false)
                assertIs<AutoSaveOutcome.ManualConfirmationRequired>(
                    core
                        .evaluateAutoSave(
                            listOf(candidate(term = "fork", sense = "cái nĩa", targetLanguage = TargetLanguage.EN)),
                        ).getOrThrow(),
                )

                assertEquals(6, core.streak().currentCount)
                assertEquals("2026-12-06", core.streak().lastLearningDay)
                assertEquals(6, core.learningDays().size)
                assertFalse(core.learningDays().any { d -> d.localDay == "2026-12-07" })

                // Now a GOOD PronunciationAttempt on Day 7 DOES count -> Streak 6 -> 7!
                clock.advanceMinutes(2)
                core.recordPronunciationAttempt(enCard.id, Band.GOOD).getOrThrow()
                assertEquals(7, core.streak().currentCount)
                assertEquals(7, core.streak().longestCount)
                assertEquals("2026-12-07", core.streak().lastLearningDay)
                assertEquals(7, core.learningDays().size)
                assertEquals(1, core.learningDays().last().recallCount)

                // Persistence across WordwayCore restart.
                val restarted = WordwayCore(driver = it, clock = clock, engine = engine)
                assertEquals(7, restarted.streak().currentCount)
                assertEquals(7, restarted.streak().longestCount)
                assertEquals("2026-12-07", restarted.streak().lastLearningDay)
                assertEquals(7, restarted.learningDays().size)
                assertEquals(7, restarted.state.value.streakCount)
                assertEquals("2026-12-07", restarted.state.value.lastLearningDay)
                assertTrue(
                    restarted.learningDays().map { d -> d.localDay } ==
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

    @Test
    fun ac04_3AndEc28PreservesAndIncrementsStreakOnEastboundTwoDayJumpWithin36HoursAndResetsAfterGenuineGap() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // Prototype Scenario 5: Europe (+01:00) -> Japan (+09:00) +20h real UTC.
            // Start 6 consecutive days ending 2026-12-04 22:00 +01:00 (= 2026-12-04T21:00:00Z).
            // Day 1: 2026-11-29 22:00 +01:00 = 2026-11-29T21:00:00Z = 1_795_986_000_000L
            val clock = FakeClock(utcMs = 1_795_986_000_000L, tzOffsetMinutes = 60)
            val core = WordwayCore(driver = it, clock = clock)
            core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

            val card =
                assertIs<SaveCardOutcome.Created>(
                    core.saveCardCandidate(candidate(term = "ticket", sense = "vé")).getOrThrow(),
                ).card
            repeat(5) {
                clock.advanceDays(1)
                core.recordRecall(card.id, RecallSource.REVIEW, passed = true).getOrThrow()
            }
            // Now at 2026-12-04 22:00 +01:00 (2026-12-04T21:00:00Z), Streak = 6.
            assertEquals(6, core.streak().currentCount)
            assertEquals(6, core.streak().longestCount)
            assertEquals("2026-12-04", core.streak().lastLearningDay)

            // Fly east to Japan (+09:00), +20h real UTC -> local time becomes 2026-12-06 02:00 +09:00 (dayDiff == 2!).
            clock.travel(elapsedHours = 20, newTzOffsetMinutes = 9 * 60)
            core.recordRecall(card.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertEquals(7, core.streak().currentCount)
            assertEquals(7, core.streak().longestCount)
            assertEquals("2026-12-06", core.streak().lastLearningDay)
            assertFalse(core.streak().clockRollbackDetected)

            // AC-04.3: VN (+07:00) at 22:00 -> Japan (+09:00) after +26h real UTC (dayDiff == 2, 26h <= 36h).
            // Move forward to 2026-12-07 22:00 +07:00 = 2026-12-07T15:00:00Z = 1_796_655_600_000L
            clock.utcMs = 1_796_655_600_000L
            clock.tzOffsetMinutes = 7 * 60
            core.recordRecall(card.id, RecallSource.MINIGAME, passed = true).getOrThrow()
            assertEquals(8, core.streak().currentCount)
            assertEquals("2026-12-07", core.streak().lastLearningDay)

            // Fly VN (+07:00) -> Japan (+09:00), +26h real UTC -> 2026-12-09 02:00 +09:00 (dayDiff == 2, 26h <= 36h).
            clock.travel(elapsedHours = 26, newTzOffsetMinutes = 9 * 60)
            core.recordRecall(card.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertEquals(9, core.streak().currentCount)
            assertEquals("2026-12-09", core.streak().lastLearningDay)

            // AC-04.3: VN (+07:00) at 22:00 -> Europe (+01:00) after +26h real UTC (dayDiff == 1).
            // Move to 2026-12-10 22:00 +07:00 = 2026-12-10T15:00:00Z = 1_796_914_800_000L
            clock.utcMs = 1_796_914_800_000L
            clock.tzOffsetMinutes = 7 * 60
            core.recordRecall(card.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertEquals(10, core.streak().currentCount)
            assertEquals("2026-12-10", core.streak().lastLearningDay)

            clock.travel(elapsedHours = 26, newTzOffsetMinutes = 1 * 60) // 2026-12-11 18:00 +01:00
            core.recordRecall(card.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertEquals(11, core.streak().currentCount)
            assertEquals("2026-12-11", core.streak().lastLearningDay)

            // Exact 36h 0m 0s eastbound boundary (dayDiff == 2): still preserved and incremented!
            // From 2026-12-11 18:00 +01:00 (2026-12-11T17:00:00Z) + 36h = 2026-12-13T05:00:00Z -> in +09:00 that is 2026-12-13 14:00 (dayDiff == 2).
            clock.travel(elapsedHours = 36, newTzOffsetMinutes = 9 * 60)
            core.recordRecall(card.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertEquals(12, core.streak().currentCount)
            assertEquals(12, core.streak().longestCount)
            assertEquals("2026-12-13", core.streak().lastLearningDay)

            // Just past 36h boundary (36h + 1 minute) with dayDiff == 2: genuine gap -> resets Streak to 1 while preserving longestCount = 12!
            // From 2026-12-13 14:00 +09:00 (2026-12-13T05:00:00Z) + 36h 1m = 2026-12-14T17:01:00Z -> in +09:00 that is 2026-12-15 02:01 (dayDiff == 2, elapsed > 36h).
            clock.advanceHours(36)
            clock.advanceMinutes(1)
            core.recordRecall(card.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertEquals(1, core.streak().currentCount)
            assertEquals(12, core.streak().longestCount)
            assertEquals("2026-12-15", core.streak().lastLearningDay)

            // Multi-day genuine gap (+5 days) resets Streak back to 1 and keeps longestCount = 12.
            clock.advanceDays(1) // 2026-12-16 -> Streak 2
            core.recordRecall(card.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertEquals(2, core.streak().currentCount)

            clock.advanceDays(5) // 2026-12-21 -> gap -> Streak 1
            core.recordRecall(card.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertEquals(1, core.streak().currentCount)
            assertEquals(12, core.streak().longestCount)
            assertEquals("2026-12-21", core.streak().lastLearningDay)
        }
    }

    @Test
    fun westboundDatelineCrossingAcceptsActivityWithoutFalseClockRollbackAndKeepsConsecutiveDaysSound() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // Exact prototype Scenario 5 full loop:
            // Day 1: 2026-12-04 22:00 +01:00 (Europe) = 2026-12-04T21:00:00Z = 1_796_418_000_000L
            val clock = FakeClock(utcMs = 1_796_418_000_000L, tzOffsetMinutes = 60)
            val core = WordwayCore(driver = it, clock = clock)
            core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

            val card =
                assertIs<SaveCardOutcome.Created>(
                    core.saveCardCandidate(candidate(term = "passport", sense = "hộ chiếu")).getOrThrow(),
                ).card
            assertEquals(1, core.streak().currentCount)
            assertEquals(listOf("2026-12-04"), core.learningDays().map { d -> d.localDay })

            // Fly east to Japan (+09:00), +20h real UTC -> 2026-12-06 02:00 +09:00 (eastbound grace: dayDiff == 2, 20h <= 36h).
            // Notice 2026-12-05 is NOT in learning_days yet!
            clock.travel(elapsedHours = 20, newTzOffsetMinutes = 9 * 60)
            val japanUtc = clock.utcMs
            core.recordRecall(card.id, RecallSource.REVIEW, passed = true).getOrThrow()

            assertEquals(2, core.streak().currentCount)
            assertEquals(2, core.streak().longestCount)
            assertEquals("2026-12-06", core.streak().lastLearningDay)
            assertEquals(japanUtc, core.streak().highWaterUtcMs)
            assertEquals(listOf("2026-12-04", "2026-12-06"), core.learningDays().map { d -> d.localDay })

            // Cross dateline from Japan (+09:00) to US West Coast (-08:00), +10h real UTC:
            // UTC = 2026-12-06T03:00:00Z -> local time = 2026-12-05 19:00 -08:00 (dayDiff == -1, UTC moved +10h forward!).
            clock.travel(elapsedHours = 10, newTzOffsetMinutes = -8 * 60)
            val usCardUtc = clock.utcMs
            assertTrue(usCardUtc > japanUtc)

            // Both saving a Card AND recording a Recall are accepted without false ClockRollbackDetected!
            val usCard =
                assertIs<SaveCardOutcome.Created>(
                    core.saveCardCandidate(candidate(term = "boarding pass", sense = "thẻ lên máy bay")).getOrThrow(),
                ).card
            clock.advanceMinutes(10)
            val usRecallUtc = clock.utcMs
            core.recordRecall(usCard.id, RecallSource.REVIEW, passed = true).getOrThrow()

            val afterDateline = core.streak()
            assertFalse(afterDateline.clockRollbackDetected)
            assertEquals(2, afterDateline.currentCount)
            assertEquals(2, afterDateline.longestCount)
            // Max local day preserved so repeating Dec 6 in the US does not double-increment the streak.
            assertEquals("2026-12-06", afterDateline.lastLearningDay)
            assertEquals(usRecallUtc, afterDateline.lastLearningUtcMs)
            assertEquals(usRecallUtc, afterDateline.highWaterUtcMs)

            // 2026-12-05 was recorded cleanly into learning_days in chronological order!
            assertEquals(listOf("2026-12-04", "2026-12-05", "2026-12-06"), core.learningDays().map { d -> d.localDay })
            val dec5 = core.learningDays().first { d -> d.localDay == "2026-12-05" }
            assertEquals(1, dec5.savedCardCount)
            assertEquals(1, dec5.recallCount)
            assertEquals(usCardUtc, dec5.firstActivityUtcMs)
            assertEquals(usRecallUtc, dec5.lastActivityUtcMs)

            // Next morning in US: 2026-12-06 09:00 -08:00 (+14h) -> same max local day 2026-12-06 (no double credit).
            clock.advanceHours(14)
            core.recordRecall(usCard.id, RecallSource.MINIGAME, passed = true).getOrThrow()
            assertEquals(2, core.streak().currentCount)
            assertEquals("2026-12-06", core.streak().lastLearningDay)

            // Following day in US: 2026-12-07 09:00 -08:00 -> consecutive next day (dayDiff == +1) increments 2 -> 3!
            clock.advanceDays(1)
            core.recordRecall(usCard.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertEquals(3, core.streak().currentCount)
            assertEquals(3, core.streak().longestCount)
            assertEquals("2026-12-07", core.streak().lastLearningDay)
            assertEquals(
                listOf("2026-12-04", "2026-12-05", "2026-12-06", "2026-12-07"),
                core.learningDays().map { d -> d.localDay },
            )
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun ec28ClockRollbackGuardBlocksScheduleAndStreakOverwritesPreservesHistoryAndSurfacesViewModelState() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                // Day 1: 2026-12-01 09:00 +07:00 = 2026-12-01T02:00:00Z
                val clock = FakeClock(utcMs = 1_796_090_400_000L, tzOffsetMinutes = 420)
                val core = WordwayCore(driver = it, clock = clock)
                val viewModel = WordwayViewModel(core)
                val emissions = mutableListOf<WordwayUiState>()
                val collectJob =
                    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                        viewModel.uiState.collect { snapshot -> emissions.add(snapshot) }
                    }

                try {
                    core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

                    // Build a 4-day streak (Dec 1..4) and establish FSRS schedule on `card`.
                    val card =
                        assertIs<SaveCardOutcome.Created>(
                            core
                                .saveCardCandidate(
                                    candidate(term = "cup", sense = "cái cốc"),
                                    photoUri = "file:///photos/cup-1.jpg",
                                ).getOrThrow(),
                        ).card
                    clock.advanceDays(1) // Dec 2
                    core.recordRecall(card.id, RecallSource.REVIEW, passed = true).getOrThrow()
                    clock.advanceDays(1) // Dec 3: MergeIntoExisting photo capture counts as Card save.
                    assertIs<SaveCardOutcome.MergedIntoExisting>(
                        core
                            .saveCardCandidate(
                                candidate(term = "cup", sense = "cái ly uống trà"),
                                photoUri = "file:///photos/cup-2.jpg",
                                resolution = DuplicateResolution.MergeIntoExisting(card.id),
                            ).getOrThrow(),
                    )
                    clock.advanceDays(1) // Dec 4
                    val highWaterUtc = clock.utcMs
                    core.recordRecall(card.id, RecallSource.REVIEW, passed = true).getOrThrow()

                    assertEquals(4, viewModel.uiState.value.streakCount)
                    assertEquals("2026-12-04", viewModel.uiState.value.lastLearningDay)
                    assertFalse(viewModel.uiState.value.clockRollbackDetected)
                    assertEquals(highWaterUtc, core.streak().highWaterUtcMs)

                    // Exact 5-minute backward NTP tolerance is allowed and preserves monotonic highWaterUtcMs.
                    clock.rewindMinutes(5)
                    core.recordRecall(card.id, RecallSource.MINIGAME, passed = true).getOrThrow()
                    assertEquals(highWaterUtc, core.streak().highWaterUtcMs)
                    assertFalse(core.streak().clockRollbackDetected)

                    val scheduleBeforeRollback = core.card(card.id)!!.schedule
                    val recallsBeforeRollback = core.recallsForCard(card.id)
                    val pronBeforeRollback = core.pronunciationHistoryForCard(card.id)
                    val daysBeforeRollback = core.learningDays()
                    val streakBeforeRollback = core.streak()

                    // Boundary: 5 minutes + 1 ms behind highWaterUtcMs triggers ClockRollbackDetected!
                    clock.rewindMillis(1)
                    val boundaryReject = viewModel.recordRecall(card.id, RecallSource.REVIEW, passed = true)
                    val expectedBoundaryErr =
                        CoreError.ClockRollbackDetected(
                            observedUtcMs = clock.utcMs,
                            highWaterUtcMs = highWaterUtc,
                        )
                    assertEquals(CoreResult.Failure(expectedBoundaryErr), boundaryReject)
                    assertEquals(expectedBoundaryErr, emissions.last().lastError)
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

                    assertTrue(core.streak().clockRollbackDetected)

                    // 1. recordRecall is rejected: FSRS schedule, recalls, streak, and completed learning_days are untouched!
                    assertEquals(
                        CoreResult.Failure(expectedRollbackErr),
                        viewModel.recordRecall(card.id, RecallSource.REVIEW, passed = true),
                    )
                    assertEquals(expectedRollbackErr, viewModel.uiState.value.lastError)
                    assertTrue(viewModel.uiState.value.clockRollbackDetected)
                    assertEquals(scheduleBeforeRollback, core.card(card.id)!!.schedule)
                    assertEquals(recallsBeforeRollback, core.recallsForCard(card.id))
                    assertEquals(daysBeforeRollback, core.learningDays())
                    assertEquals(streakBeforeRollback.currentCount, core.streak().currentCount)
                    assertEquals(streakBeforeRollback.lastLearningDay, core.streak().lastLearningDay)
                    assertEquals(highWaterUtc, core.streak().highWaterUtcMs)

                    // 2. recordPronunciationAttempt for GOOD & CLOSE is rejected without mutating attempts/recalls/schedule/streak.
                    assertEquals(
                        CoreResult.Failure(expectedRollbackErr),
                        viewModel.recordPronunciationAttempt(card.id, Band.GOOD),
                    )
                    assertEquals(
                        CoreResult.Failure(expectedRollbackErr),
                        viewModel.recordPronunciationAttempt(card.id, Band.CLOSE),
                    )
                    assertEquals(pronBeforeRollback, core.pronunciationHistoryForCard(card.id))
                    assertEquals(recallsBeforeRollback, core.recallsForCard(card.id))
                    assertEquals(scheduleBeforeRollback, core.card(card.id)!!.schedule)
                    assertEquals(daysBeforeRollback, core.learningDays())

                    // 3. NEEDS_PRACTICE does not mutate streak, learningDays, or schedule.
                    val np = viewModel.recordPronunciationAttempt(card.id, Band.NEEDS_PRACTICE).getOrThrow()
                    assertNull(np.recallOutcome)
                    assertEquals(scheduleBeforeRollback, core.card(card.id)!!.schedule)
                    assertEquals(daysBeforeRollback, core.learningDays())
                    assertEquals(highWaterUtc, core.streak().highWaterUtcMs)

                    // 3b. EC-28: editCard(resetMastery = true) on Term/Sense is rejected under clock rollback
                    //     so past due_local_day schedules are never written!
                    val resetEditRejected =
                        core.editCard(
                            cardId = card.id,
                            edit = CardEdit(term = "teacup", resetMastery = true),
                        )
                    assertEquals(CoreResult.Failure(expectedRollbackErr), resetEditRejected)
                    assertEquals("cup", core.card(card.id)!!.term)
                    assertEquals(scheduleBeforeRollback, core.card(card.id)!!.schedule)

                    // Metadata-only edit (even with resetMastery = true) and Term/Sense edit with resetMastery = false
                    // do not rewrite due_local_day and remain allowed.
                    core.editCard(card.id, CardEdit(topicName = "Dining", resetMastery = true)).getOrThrow()
                    assertEquals(scheduleBeforeRollback, core.card(card.id)!!.schedule)

                    // 4. Card saves during clock rollback keep the Card while NEVER overwriting Streak or prior learning_days,
                    //    even when rolled back to a day before history (2026-11-28)!
                    clock.rewindDays(4) // 2026-11-28
                    assertIs<SaveCardOutcome.Created>(
                        core.saveCardCandidate(candidate(term = "bowl", sense = "cái bát")).getOrThrow(),
                    )
                    assertIs<SaveCardOutcome.Created>(
                        core.createManualCard(ManualCardInput(term = "tray", sense = "cái khay")).getOrThrow(),
                    )
                    core.saveIncompleteCard(IncompleteCardInput(term = "napkin")).getOrThrow()
                    core.updateSettings(autoSave = true)
                    assertIs<AutoSaveOutcome.AutoSaved>(
                        core.evaluateAutoSave(listOf(candidate(term = "glass", sense = "cái ly"))).getOrThrow(),
                    )

                    assertEquals(5, core.savedCardCount())
                    assertEquals(4, core.streak().currentCount)
                    assertEquals(4, core.streak().longestCount)
                    assertEquals("2026-12-04", core.streak().lastLearningDay)
                    assertEquals(highWaterUtc, core.streak().highWaterUtcMs)
                    assertTrue(core.streak().clockRollbackDetected)
                    assertTrue(core.state.value.clockRollbackDetected)
                    assertTrue(viewModel.uiState.value.clockRollbackDetected)
                    // Prior completed learning_days are 100% preserved and neither 2026-12-02 nor 2026-11-28 was modified/added!
                    assertEquals(daysBeforeRollback, core.learningDays())
                    assertFalse(core.learningDays().any { d -> d.localDay == "2026-11-28" })

                    // 5. Restoring the device clock forward clears rollback detection and resumes consecutive Streak cleanly.
                    clock.utcMs = highWaterUtc
                    clock.advanceDays(1) // 2026-12-05 09:00 +07:00
                    // Non-save mutations (editCard, addPhotoToCard) must NOT mark 2026-12-05 as a LearningDay.
                    core.editCard(card.id, CardEdit(topicName = "Kitchen")).getOrThrow()
                    core.addPhotoToCard(card.id, "file:///photos/cup-3.jpg").getOrThrow()
                    assertEquals(4, core.streak().currentCount)
                    assertEquals("2026-12-04", core.streak().lastLearningDay)
                    assertFalse(core.streak().clockRollbackDetected)

                    // Now recording a valid Recall on 2026-12-05 increments Streak 4 -> 5 and clears lastError!
                    val recovered = viewModel.recordRecall(card.id, RecallSource.REVIEW, passed = true).getOrThrow()
                    assertEquals(5, viewModel.uiState.value.streakCount)
                    assertEquals(5, viewModel.streak().longestCount)
                    assertEquals("2026-12-05", viewModel.uiState.value.lastLearningDay)
                    assertFalse(viewModel.uiState.value.clockRollbackDetected)
                    assertNull(viewModel.uiState.value.lastError)
                    assertEquals(5, viewModel.learningDays().size)
                    assertEquals(recallsBeforeRollback.size + 1, core.recallsForCard(card.id).size)
                    assertEquals("2026-12-05", recovered.recall.recordedLocalDay)
                } finally {
                    collectJob.cancel()
                    viewModel.close()
                }
            }
        }
}
