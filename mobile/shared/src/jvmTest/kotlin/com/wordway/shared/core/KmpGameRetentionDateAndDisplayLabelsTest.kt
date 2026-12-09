package com.wordway.shared.core

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.minigame.ArcadeBlitzState
import com.wordway.shared.core.minigame.MinigameRules
import com.wordway.shared.core.packs.DeviceLimitation
import com.wordway.shared.db.createInMemorySqlDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class KmpGameRetentionDateAndDisplayLabelsTest {
    private val baseUtcMs = 1_796_500_000_000L

    @Test
    fun arcadeBlitzRulesComputeMultiplierStreakScoreHeartsAndCountdown() {
        var state = ArcadeBlitzState()
        assertEquals(1, state.currentMultiplier)
        assertFalse(state.isGameOver)

        // Streak 0, 1, 2 -> multiplier 1x (10 pts each)
        repeat(3) { idx ->
            val step = MinigameRules.stepArcadeBlitz(state, cardId = "c-$idx", correct = true)
            assertEquals(1, step.multiplierApplied)
            assertEquals(10, step.pointsAwarded)
            state = step.state
        }
        assertEquals(30, state.score)
        assertEquals(3, state.streak)
        assertEquals(2, state.currentMultiplier)

        // Streak 3, 4, 5 -> multiplier 2x (20 pts each)
        repeat(3) { idx ->
            val step = MinigameRules.stepArcadeBlitz(state, cardId = "c-${idx + 3}", correct = true)
            assertEquals(2, step.multiplierApplied)
            assertEquals(20, step.pointsAwarded)
            state = step.state
        }
        assertEquals(90, state.score)
        assertEquals(6, state.streak)
        assertEquals(3, state.currentMultiplier)

        // Streak 6..8 -> 3x, 9+ -> capped at 4x
        repeat(3) { idx ->
            val step = MinigameRules.stepArcadeBlitz(state, cardId = "c-${idx + 6}", correct = true)
            assertEquals(3, step.multiplierApplied)
            state = step.state
        }
        val cappedStep = MinigameRules.stepArcadeBlitz(state, cardId = "c-0", correct = true)
        assertEquals(4, cappedStep.multiplierApplied)
        assertEquals(40, cappedStep.pointsAwarded)
        state = cappedStep.state
        assertEquals(10, state.maxStreak)
        assertEquals(9, state.uniqueCorrectCardIds.size)

        // Wrong answer resets streak, decrements hearts, floors at 0
        val miss1 = MinigameRules.stepArcadeBlitz(state, cardId = "c-miss", correct = false)
        assertEquals(0, miss1.pointsAwarded)
        assertEquals(0, miss1.state.streak)
        assertEquals(10, miss1.state.maxStreak)
        assertEquals(2, miss1.state.heartsRemaining)
        assertFalse(miss1.state.isGameOver)

        val miss2 = MinigameRules.stepArcadeBlitz(miss1.state, cardId = "c-miss", correct = false)
        val miss3 = MinigameRules.stepArcadeBlitz(miss2.state, cardId = "c-miss", correct = false)
        assertEquals(0, miss3.state.heartsRemaining)
        assertTrue(miss3.state.isGameOver)
        val miss4 = MinigameRules.stepArcadeBlitz(miss3.state, cardId = "c-miss", correct = false)
        assertEquals(0, miss4.state.heartsRemaining)

        assertEquals("1:00", MinigameRules.formatCountdown(60))
        assertEquals("0:09", MinigameRules.formatCountdown(9))
        assertEquals("0:00", MinigameRules.formatCountdown(-5))
    }

    @Test
    fun letterScrambleRulesHandlePrefixHintDuplicateLettersAndEvaluation() {
        val tiles = listOf("e", "f", "c", "o", "e", "f")
        val target = "Coffee"

        // Empty selection -> hints 'c' (index 2)
        val hint1 = MinigameRules.letterScramblePrefixHint(tiles, target, emptyList())
        assertEquals(listOf(2), hint1)

        // Wrong suffix after valid prefix ['c', 'o', 'e'(wrong)] -> keeps ['c','o'] and hints first 'f' (index 1)
        val hint2 = MinigameRules.letterScramblePrefixHint(tiles, target, listOf(2, 3, 0))
        assertEquals(listOf(2, 3, 1), hint2)

        // Duplicate 'f' -> selects second unused 'f' (index 5)
        val hint3 = MinigameRules.letterScramblePrefixHint(tiles, target, listOf(2, 3, 1))
        assertEquals(listOf(2, 3, 1, 5), hint3)

        // Incomplete evaluation
        val partial = MinigameRules.evaluateLetterScramble(tiles, target, listOf(2, 3, 1, 5))
        assertFalse(partial.isComplete)
        assertFalse(partial.isCorrect)
        assertEquals("coff", partial.assembledAnswer)

        // Complete wrong evaluation
        val wrong = MinigameRules.evaluateLetterScramble(tiles, target, listOf(2, 3, 1, 0, 5, 4))
        assertTrue(wrong.isComplete)
        assertFalse(wrong.isCorrect)

        // Complete correct evaluation (case-insensitive)
        val correct = MinigameRules.evaluateLetterScramble(tiles, target, listOf(2, 3, 1, 5, 0, 4))
        assertTrue(correct.isComplete)
        assertTrue(correct.isCorrect)
    }

    @Test
    fun progressSnapshotComputesTrueWindowScopedRetentionFor7And15And30Days() {
        createInMemorySqlDriver().use { driver ->
            val clock = FakeClock(utcMs = baseUtcMs, tzOffsetMinutes = 420)
            WordwayCore(driver = driver, clock = clock).use { core ->
                assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A2))
                val cardIds =
                    (1..3).map { idx ->
                        val saved =
                            assertIs<CardSaveOutcome.Saved>(
                                core.cards.saveCandidate(
                                    candidate =
                                        CardCandidate(
                                            term = "word-$idx",
                                            canonicalTerm = "word-$idx",
                                            partOfSpeech = PartOfSpeech.NOUN,
                                            sense = "nghĩa $idx",
                                            phonetic = "/wɜːrd/",
                                            example = CardExample(target = "Say word-$idx", native = "Nói $idx"),
                                            topic = "Daily",
                                            difficulty = Difficulty.A2,
                                            targetLanguage = TargetLanguage.EN,
                                            nativeLanguage = LanguageCode.VI,
                                        ),
                                ),
                            )
                        assertIs<SaveCardOutcome.Created>(saved.outcome).card.id
                    }

                // Day 0 (25 days before final day): 2 failed recalls -> inside 30d window ONLY
                assertIs<RecallMutationOutcome.Recorded>(
                    core.cards.recordRecall(cardIds[0], RecallSource.REVIEW, passed = false),
                )
                assertIs<RecallMutationOutcome.Recorded>(
                    core.cards.recordRecall(cardIds[1], RecallSource.REVIEW, passed = false),
                )

                // Day 15 (10 days before final day): 1 passed + 1 failed -> inside 15d & 30d windows
                clock.advanceDays(15)
                assertIs<RecallMutationOutcome.Recorded>(
                    core.cards.recordRecall(cardIds[0], RecallSource.REVIEW, passed = true),
                )
                assertIs<RecallMutationOutcome.Recorded>(
                    core.cards.recordRecall(cardIds[2], RecallSource.REVIEW, passed = false),
                )

                // Day 25 (today): 2 passed recalls -> inside 7d, 15d, and 30d windows
                clock.advanceDays(10)
                assertIs<RecallMutationOutcome.Recorded>(
                    core.cards.recordRecall(cardIds[0], RecallSource.REVIEW, passed = true),
                )
                assertIs<RecallMutationOutcome.Recorded>(
                    core.cards.recordRecall(cardIds[1], RecallSource.REVIEW, passed = true),
                )

                val snapshot = core.cards.progressSnapshot()
                val win7 = assertNotNull(snapshot.retentionForWindow(7))
                val win15 = assertNotNull(snapshot.retentionForWindow(15))
                val win30 = assertNotNull(snapshot.retentionForWindow(30))

                // 7d window: 2 passed / 2 total = 100%
                assertEquals(2, win7.totalRecalls)
                assertEquals(2, win7.passedRecalls)
                assertEquals(100, win7.retentionPercent)

                // 15d window: 3 passed / 4 total = 75%
                assertEquals(4, win15.totalRecalls)
                assertEquals(3, win15.passedRecalls)
                assertEquals(75, win15.retentionPercent)

                // 30d window: 3 passed / 6 total = 50%
                assertEquals(6, win30.totalRecalls)
                assertEquals(3, win30.passedRecalls)
                assertEquals(50, win30.retentionPercent)

                // Direct CardsModule accessor matches snapshot
                assertEquals(win15, core.cards.progressRetentionForWindow(15))
            }
        }
    }

    @Test
    fun clockBasedCalendarDayHelpersAndPackDisplayLabelsWorkWithoutPlatformDateApis() {
        createInMemorySqlDriver().use { driver ->
            // 2026-12-06T20:00:00Z = 2026-12-07T03:00:00+07:00
            val utcMs = 1_796_587_200_000L
            val clock = FakeClock(utcMs = utcMs, tzOffsetMinutes = 420)
            WordwayCore(driver = driver, clock = clock).use { core ->
                assertEquals("2026-12-07", core.currentLocalDateIso())
                assertEquals("2026-12-06", core.localDateIsoOffsetDays(-1))
                assertEquals("2026-12-08", core.localDateIsoOffsetDays(1))
                assertEquals("2026-12-07", core.localDateIsoForUtcMs(utcMs))
                assertEquals(utcMs, core.currentUtcMs())
            }
        }

        // Pack size, speed, ETA, tier & device limitation formatting
        assertEquals("512 B", WordwayDisplayLabels.formatBytesVi(512L))
        assertEquals("12 KB", WordwayDisplayLabels.formatBytesVi(12L * 1024L))
        assertEquals("128.5 MB", WordwayDisplayLabels.formatBytesVi((128.5 * 1024 * 1024).toLong()))
        assertEquals("1.50 GB", WordwayDisplayLabels.formatBytesVi((1.5 * 1024 * 1024 * 1024).toLong()))

        assertEquals("Đang kết nối...", WordwayDisplayLabels.formatTransferSpeedVi(0L))
        assertEquals("512 KB/s", WordwayDisplayLabels.formatTransferSpeedVi(512L * 1024L))
        assertEquals("4.5 MB/s", WordwayDisplayLabels.formatTransferSpeedVi((4.5 * 1024 * 1024).toLong()))

        assertEquals("", WordwayDisplayLabels.formatEtaVi(null))
        assertEquals("", WordwayDisplayLabels.formatEtaVi(0L))
        assertEquals("45s", WordwayDisplayLabels.formatEtaVi(45L))
        assertEquals("2p 5s", WordwayDisplayLabels.formatEtaVi(125L))
        assertEquals("1g 5p", WordwayDisplayLabels.formatEtaVi(3900L))

        ModelPackTier.entries.forEach { tier ->
            assertTrue(WordwayDisplayLabels.modelPackTierVi(tier).isNotBlank())
        }
        DeviceLimitation.entries.forEach { lim ->
            assertTrue(WordwayDisplayLabels.deviceLimitationVi(lim).isNotBlank())
        }

        val samplePhrases = LanguageCode.entries.map { lang -> WordwayDisplayLabels.ttsSamplePhrase(lang) }
        samplePhrases.forEach { phrase -> assertTrue(phrase.isNotBlank()) }
        assertEquals(LanguageCode.entries.size, samplePhrases.toSet().size)
    }
}
