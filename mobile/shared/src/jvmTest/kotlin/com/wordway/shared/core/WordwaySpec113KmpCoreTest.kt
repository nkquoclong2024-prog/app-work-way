package com.wordway.shared.core

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.ContractCodec
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.ask.AskPhase
import com.wordway.shared.core.ask.AskTurnOutcome
import com.wordway.shared.core.ask.ThinkingStage
import com.wordway.shared.core.cards.DuplicateResolution
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.engine.AppAttestationProvider
import com.wordway.shared.core.engine.CloudEngine
import com.wordway.shared.core.engine.CloudHttpRequest
import com.wordway.shared.core.engine.CloudHttpResponse
import com.wordway.shared.core.engine.CloudHttpTransport
import com.wordway.shared.core.engine.CloudSseFrame
import com.wordway.shared.core.engine.CloudSseParser
import com.wordway.shared.core.engine.EngineAskEvent
import com.wordway.shared.core.engine.EngineAskRequest
import com.wordway.shared.core.engine.ImageResizerPort
import com.wordway.shared.core.engine.LiteRtOnDeviceInferencePort
import com.wordway.shared.core.engine.LocalEngine
import com.wordway.shared.core.engine.NativeBenchmarkSample
import com.wordway.shared.core.engine.NativeLiteRtRuntimePort
import com.wordway.shared.core.engine.OnDeviceInferenceInput
import com.wordway.shared.core.minigame.MinigameKind
import com.wordway.shared.core.moments.InMemoryDemoMomentsTransport
import com.wordway.shared.core.moments.InMemorySecureTokenStorage
import com.wordway.shared.core.moments.MomentAuthProvider
import com.wordway.shared.core.progress.DailyGoal
import com.wordway.shared.core.progress.PersonalMilestoneId
import com.wordway.shared.core.progress.XpProgress
import com.wordway.shared.db.WordwayDatabase
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WordwaySpec113KmpCoreTest {
    private val baseUtcMs = 1_796_700_000_000L // 2026-12-08

    private fun sampleCandidate(
        term: String,
        sense: String = "nghĩa của $term",
        topic: String = "Daily",
        targetLanguage: TargetLanguage = TargetLanguage.EN,
    ): CardCandidate =
        CardCandidate(
            term = term,
            canonicalTerm = term.lowercase(),
            partOfSpeech = PartOfSpeech.NOUN,
            sense = sense,
            phonetic = "/$term/",
            example = CardExample(target = "Here is $term.", native = "Đây là $sense."),
            topic = topic,
            difficulty = Difficulty.A2,
            targetLanguage = targetLanguage,
            nativeLanguage = LanguageCode.VI,
            confidence = 0.95,
        )

    @Test
    fun `XpProgress deterministic level formula maps cumulative thresholds and clamps negatives`() {
        val neg = XpProgress.fromTotalXp(-25)
        assertEquals(XpProgress(totalXp = 0, level = 1, xpIntoCurrentLevel = 0, xpRequiredForNextLevel = 100), neg)
        assertEquals(0f, neg.progressFraction)

        val l1Mid = XpProgress.fromTotalXp(99)
        assertEquals(1, l1Mid.level)
        assertEquals(99, l1Mid.xpIntoCurrentLevel)
        assertEquals(100, l1Mid.xpRequiredForNextLevel)

        val l2Start = XpProgress.fromTotalXp(100)
        assertEquals(2, l2Start.level)
        assertEquals(0, l2Start.xpIntoCurrentLevel)
        assertEquals(200, l2Start.xpRequiredForNextLevel)
        assertEquals(0f, l2Start.progressFraction)

        val l2Mid = XpProgress.fromTotalXp(250)
        assertEquals(2, l2Mid.level)
        assertEquals(150, l2Mid.xpIntoCurrentLevel)
        assertEquals(200, l2Mid.xpRequiredForNextLevel)
        assertEquals(0.75f, l2Mid.progressFraction)

        val l3Start = XpProgress.fromTotalXp(300)
        assertEquals(3, l3Start.level)
        assertEquals(0, l3Start.xpIntoCurrentLevel)
        assertEquals(300, l3Start.xpRequiredForNextLevel)

        val l4Start = XpProgress.fromTotalXp(600)
        assertEquals(4, l4Start.level)
        assertEquals(0, l4Start.xpIntoCurrentLevel)
        assertEquals(400, l4Start.xpRequiredForNextLevel)

        val l5Start = XpProgress.fromTotalXp(1000)
        assertEquals(5, l5Start.level)
        assertEquals(0, l5Start.xpIntoCurrentLevel)
        assertEquals(500, l5Start.xpRequiredForNextLevel)
    }

    @Test
    fun `SQLite v5 to v6 migration backfills total_xp deterministically from existing cards and passing recalls`() {
        assertEquals(7L, WordwayDatabase.Schema.version)
        val properties = Properties().apply { put("foreign_keys", "true") }
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, properties).use { driver ->
            WordwayDatabase.Schema.create(driver)
            driver.execute(null, "PRAGMA foreign_keys = OFF;", 0)
            driver.execute(null, "DROP TABLE learner_profile;", 0)
            driver.execute(
                null,
                """
                CREATE TABLE learner_profile (
                    id TEXT NOT NULL PRIMARY KEY,
                    native_language TEXT NOT NULL DEFAULT 'vi' CHECK (native_language = 'vi'),
                    active_track_id TEXT REFERENCES tracks(id) ON DELETE SET NULL,
                    processing_mode TEXT NOT NULL DEFAULT 'OFFLINE' CHECK (processing_mode IN ('OFFLINE', 'CLOUD')),
                    device_tier TEXT CHECK (device_tier IS NULL OR device_tier IN ('A', 'B', 'C')),
                    offline_benchmark_passed INTEGER CHECK (offline_benchmark_passed IS NULL OR offline_benchmark_passed IN (0, 1)),
                    auto_save_enabled INTEGER NOT NULL DEFAULT 0 CHECK (auto_save_enabled IN (0, 1)),
                    battery_saver_enabled INTEGER NOT NULL DEFAULT 0 CHECK (battery_saver_enabled IN (0, 1)),
                    hands_free_enabled INTEGER NOT NULL DEFAULT 0 CHECK (hands_free_enabled IN (0, 1)),
                    persona TEXT NOT NULL DEFAULT 'BUDDY' CHECK (persona IN ('BUDDY', 'COACH', 'TRAVELER')),
                    active_core_pack_id TEXT NOT NULL DEFAULT 'core-offline-v1',
                    last_benchmark_json TEXT,
                    created_at_utc_ms INTEGER NOT NULL,
                    updated_at_utc_ms INTEGER NOT NULL,
                    onboarding_completed INTEGER NOT NULL DEFAULT 0 CHECK (onboarding_completed IN (0, 1)),
                    daily_goal_minutes INTEGER NOT NULL DEFAULT 10 CHECK (daily_goal_minutes IN (5, 10, 15, 20)),
                    sound_effects_enabled INTEGER NOT NULL DEFAULT 1 CHECK (sound_effects_enabled IN (0, 1)),
                    background_music_enabled INTEGER NOT NULL DEFAULT 1 CHECK (background_music_enabled IN (0, 1)),
                    haptics_enabled INTEGER NOT NULL DEFAULT 1 CHECK (haptics_enabled IN (0, 1)),
                    tts_speech_rate REAL NOT NULL DEFAULT 1.0 CHECK (tts_speech_rate >= 0.5 AND tts_speech_rate <= 1.5),
                    tts_auto_play INTEGER NOT NULL DEFAULT 1 CHECK (tts_auto_play IN (0, 1)),
                    preferred_tts_pack_id TEXT
                );
                """.trimIndent(),
                0,
            )
            driver.execute(
                null,
                "INSERT INTO learner_profile VALUES ('learner-v5','vi','track-v5','OFFLINE','B',1,0,0,0,'BUDDY','core-offline-v1',NULL,1000,1000,1,15,1,1,1,1.0,1,NULL);",
                0,
            )
            driver.execute(
                null,
                "INSERT INTO tracks VALUES ('track-v5','learner-v5','vi','en','B2',20,0,1000,1000);",
                0,
            )
            // Seed 4 cards (4 * 15 = 60 XP) + 3 passing recalls (3 * 10 = 30 XP) + 1 failed recall (0 XP) = 90 XP
            for (i in 1..4) {
                driver.execute(
                    null,
                    "INSERT INTO cards VALUES ('card-$i','track-v5','term$i','term$i','NOUN','nghĩa $i','/t/',NULL,NULL,NULL,'B2','COMPLETE','AI',0,NULL,1.0,5.0,0,'2026-12-08',NULL,NULL,0,0,'NEW',1000,1000);",
                    0,
                )
            }
            for (i in 1..3) {
                driver.execute(
                    null,
                    "INSERT INTO recalls VALUES ('rec-pass-$i','card-$i','track-v5','REVIEW',1,2000,'2026-12-08',0,1,'NEW','LEARNING');",
                    0,
                )
            }
            driver.execute(
                null,
                "INSERT INTO recalls VALUES ('rec-fail-1','card-4','track-v5','REVIEW',0,2000,'2026-12-08',0,0,'NEW','LEARNING');",
                0,
            )
            driver.execute(null, "PRAGMA foreign_keys = ON;", 0)

            WordwayDatabase.Schema.migrate(driver, oldVersion = 5L, newVersion = 6L)

            WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs, tzOffsetMinutes = 420)).use { core ->
                assertEquals(90, core.learner.current().totalXp)
                assertEquals(XpProgress.fromTotalXp(90), core.learner.state.value.xpProgress)
                val snap = core.cards.progressSnapshot()
                assertEquals(90, snap.xpProgress.totalXp)
                assertEquals(1, snap.xpProgress.level)
                assertEquals(Level.B2, snap.targetLevel)
                // dailyGoalMinutes = 15 synced cleanly from migrated learner profile
                assertEquals(DailyGoal.dailyGoalForMinutes(15), snap.dailyGoal)
            }
        }
    }

    @Test
    fun `persisted XP survives app restart across cards, review, pronunciation, minigames, and perfect bonuses`() {
        val clock = FakeClock(utcMs = baseUtcMs, tzOffsetMinutes = 420)
        createInMemorySqlDriver().use { sharedDriver ->
            WordwayCore(driver = sharedDriver, clock = clock).use { core ->
                // Onboarding seeds starter cards without awarding unearned XP
                val onboarded =
                    assertIs<OnboardingCompletionOutcome.Completed>(
                        core.learner.completeOnboarding(
                            targetLanguage = TargetLanguage.EN,
                            level = Level.B2,
                            persona = Persona.BUDDY,
                            dailyGoalMinutes = 15,
                        ),
                    )
                assertEquals(0, onboarded.learner.totalXp)
                assertEquals(DailyGoal.dailyGoalForMinutes(15), core.cards.dailyGoal())

                // 1. Save new Card -> +15 XP
                val cup =
                    assertIs<SaveCardOutcome.Created>(
                        assertIs<CardSaveOutcome.Saved>(
                            core.cards.saveCandidate(sampleCandidate("cup", "cái cốc"), photoUri = "file:///cup1.jpg"),
                        ).outcome,
                    ).card
                assertEquals(15, core.learner.current().totalXp)

                // Duplicate auto-merge of same term + sense -> +0 XP (never double-awards)
                assertIs<SaveCardOutcome.AutoMerged>(
                    assertIs<CardSaveOutcome.Saved>(
                        core.cards.saveCandidate(
                            candidate = sampleCandidate("cup", "cái cốc"),
                            photoUri = "file:///cup2.jpg",
                            resolution = DuplicateResolution.PromptOnSenseMismatch,
                        ),
                    ).outcome,
                )
                assertEquals(15, core.learner.current().totalXp)

                // 2. Passing Review recall -> +10 XP (total 25); failed recall -> +0 XP
                assertIs<RecallMutationOutcome.Recorded>(
                    core.cards.recordRecall(cup.id, RecallSource.REVIEW, passed = true),
                )
                assertEquals(25, core.learner.current().totalXp)
                assertIs<RecallMutationOutcome.Recorded>(
                    core.cards.recordRecall(cup.id, RecallSource.REVIEW, passed = false),
                )
                assertEquals(25, core.learner.current().totalXp)

                // 3. Pronunciation GOOD -> +10 XP (total 35); NEEDS_PRACTICE -> +0 XP
                assertIs<PronunciationRecordOutcome.Recorded>(
                    core.cards.recordPronunciationAttempt(cup.id, Band.GOOD),
                )
                assertEquals(35, core.learner.current().totalXp)
                assertIs<PronunciationRecordOutcome.Recorded>(
                    core.cards.recordPronunciationAttempt(cup.id, Band.NEEDS_PRACTICE),
                )
                assertEquals(35, core.learner.current().totalXp)

                // 4. Minigame real answer -> +10 XP (total 45, no double-award!); wrong -> +0 XP
                val round = assertNotNull(core.cards.startMinigameRound(MinigameKind.LETTER_SCRAMBLE, maxQuestions = 2))
                val q1 = round.questions.first()
                assertTrue(core.cards.submitMinigameAnswer(q1, correct = true).recallRecorded)
                assertEquals(45, core.learner.current().totalXp)
                assertTrue(core.cards.submitMinigameAnswer(q1, correct = false).recallRecorded)
                assertEquals(45, core.learner.current().totalXp)

                // 5. Demo minigame correct answer -> +10 XP (total 55)
                val demoRound = core.cards.startDemoMinigameRound(MinigameKind.MATCH_PHOTO_TERM, maxQuestions = 2)
                val demoRes = core.cards.submitMinigameAnswer(demoRound.questions.first(), correct = true)
                assertFalse(demoRes.recallRecorded)
                assertEquals(10, demoRes.pointsAwarded)
                assertEquals(55, core.learner.current().totalXp)

                // 6. Perfect Minigame round completion -> +10 XP bonus (total 65); non-perfect -> +0 bonus
                val perfectMini = core.cards.completeMinigameRound("Xếp chữ", 5, 5, 42)
                assertEquals(60, perfectMini.xpEarned)
                assertEquals(65, core.learner.current().totalXp)
                core.cards.completeMinigameRound("Xếp chữ", 5, 4, 42)
                assertEquals(65, core.learner.current().totalXp)

                // 7. Perfect Review session completion -> +10 XP bonus (total 75)
                core.cards.completeReviewSession(reviewedCount = 3, passedCount = 3, elapsedSeconds = 30)
                assertEquals(75, core.learner.current().totalXp)

                // Save 2 more cards (+30 XP -> total 105 -> Level 2 with 5/200 XP!)
                core.cards.saveCandidate(sampleCandidate("spoon", "cái thìa"))
                core.cards.saveCandidate(sampleCandidate("plate", "cái đĩa"))
                assertEquals(105, core.learner.current().totalXp)
                assertEquals(2, core.learner.state.value.xpProgress.level)
                assertEquals(5, core.learner.state.value.xpProgress.xpIntoCurrentLevel)
                assertEquals(200, core.learner.state.value.xpProgress.xpRequiredForNextLevel)
            }

            // Simulate full app restart on same SQLite DB: XP & Level MUST survive intact!
            WordwayCore(driver = sharedDriver, clock = clock).use { restarted ->
                assertEquals(105, restarted.learner.current().totalXp)
                val snap = restarted.cards.progressSnapshot()
                assertEquals(105, snap.xpProgress.totalXp)
                assertEquals(2, snap.xpProgress.level)
                assertEquals(5, snap.xpProgress.xpIntoCurrentLevel)
                assertEquals(200, snap.xpProgress.xpRequiredForNextLevel)
            }
        }
    }

    @Test
    fun `dynamic tiered milestones advance without overflow and align mastered tier to Track Level`() {
        val clock = FakeClock(utcMs = baseUtcMs, tzOffsetMinutes = 420)
        createInMemorySqlDriver().use { driver ->
            WordwayCore(driver = driver, clock = clock).use { core ->
                val track =
                    assertIs<TrackMutationOutcome.Succeeded>(
                        core.learner.createTrack(TargetLanguage.EN, Level.B2),
                    ).track

                // Pure Seam 1 tier-boundary progression via createManualCard + progressSnapshot:
                // 1..9 stays in tier 1 (target 10), hitting 10 advances to tier 2 (target 30), hitting 30 advances to tier 3 (target 100).
                for (i in 1..9) {
                    assertIs<CardSaveOutcome.Saved>(
                        core.cards.createManualCard(ManualCardInput(term = "word$i", sense = "nghĩa $i")),
                    )
                }
                val snapTier1 = core.cards.progressSnapshot()
                val milestoneTier1 = snapTier1.milestones.first { it.id == PersonalMilestoneId.SAVED_CARDS }
                assertEquals("Từ vựng đã lưu", milestoneTier1.titleVi)
                assertEquals(9, milestoneTier1.currentValue)
                assertEquals(10, milestoneTier1.targetValue)
                assertEquals(1, milestoneTier1.tierIndex)
                assertFalse(milestoneTier1.unlocked)
                assertFalse(milestoneTier1.isMaxTier)
                assertTrue(milestoneTier1.currentValue < milestoneTier1.targetValue)

                assertIs<CardSaveOutcome.Saved>(
                    core.cards.createManualCard(ManualCardInput(term = "word10", sense = "nghĩa 10")),
                )
                val snapTier2Start = core.cards.progressSnapshot()
                val milestoneTier2Start = snapTier2Start.milestones.first { it.id == PersonalMilestoneId.SAVED_CARDS }
                assertEquals(10, milestoneTier2Start.currentValue)
                assertEquals(30, milestoneTier2Start.targetValue)
                assertEquals(2, milestoneTier2Start.tierIndex)
                assertFalse(milestoneTier2Start.unlocked)
                assertFalse(milestoneTier2Start.isMaxTier)
                assertTrue(milestoneTier2Start.currentValue < milestoneTier2Start.targetValue)

                for (i in 11..25) {
                    assertIs<CardSaveOutcome.Saved>(
                        core.cards.createManualCard(ManualCardInput(term = "word$i", sense = "nghĩa $i")),
                    )
                }

                val snapB2 = core.cards.progressSnapshot()
                assertEquals(Level.B2, snapB2.targetLevel)
                val savedMilestone = snapB2.milestones.first { it.id == PersonalMilestoneId.SAVED_CARDS }
                assertEquals("Từ vựng đã lưu", savedMilestone.titleVi)
                assertEquals(25, savedMilestone.currentValue)
                assertEquals(30, savedMilestone.targetValue)
                assertEquals(2, savedMilestone.tierIndex)
                assertFalse(savedMilestone.unlocked)
                assertFalse(savedMilestone.isMaxTier)
                assertTrue(savedMilestone.currentValue < savedMilestone.targetValue)

                for (i in 26..30) {
                    assertIs<CardSaveOutcome.Saved>(
                        core.cards.createManualCard(ManualCardInput(term = "word$i", sense = "nghĩa $i")),
                    )
                }
                val snapTier3Start = core.cards.progressSnapshot()
                val milestoneTier3Start = snapTier3Start.milestones.first { it.id == PersonalMilestoneId.SAVED_CARDS }
                assertEquals(30, milestoneTier3Start.currentValue)
                assertEquals(100, milestoneTier3Start.targetValue)
                assertEquals(3, milestoneTier3Start.tierIndex)
                assertFalse(milestoneTier3Start.unlocked)
                assertFalse(milestoneTier3Start.isMaxTier)
                assertTrue(milestoneTier3Start.currentValue < milestoneTier3Start.targetValue)

                // Verify MASTERED_FOR_LEVEL aligns strictly to every Level A1..C1
                val expectedFirstTierByLevel =
                    mapOf(
                        Level.A1 to 25,
                        Level.A2 to 100,
                        Level.B1 to 350,
                        Level.B2 to 800,
                        Level.C1 to 1600,
                    )
                for ((level, expectedTarget) in expectedFirstTierByLevel) {
                    assertIs<TrackMutationOutcome.Succeeded>(core.learner.updateTrackLevel(track.id, level))
                    val snap = core.cards.progressSnapshot()
                    assertEquals(level, snap.targetLevel)
                    val mastered = snap.milestones.first { it.id == PersonalMilestoneId.MASTERED_FOR_LEVEL }
                    assertEquals("Từ đã thuộc (${level.name})", mastered.titleVi)
                    assertEquals(expectedTarget, mastered.targetValue)
                    assertEquals(1, mastered.tierIndex)
                    assertFalse(mastered.unlocked)
                }
            }
        }
    }

    @Test
    fun `dailyGoal syncs automatically with persisted learner dailyGoalMinutes`() {
        val clock = FakeClock(utcMs = baseUtcMs, tzOffsetMinutes = 420)
        createInMemorySqlDriver().use { sharedDriver ->
            WordwayCore(driver = sharedDriver, clock = clock).use { core ->
                val expectedTargets =
                    mapOf(
                        5 to (3 to 5),
                        10 to (5 to 10),
                        15 to (8 to 15),
                        20 to (10 to 20),
                    )
                for ((minutes, targets) in expectedTargets) {
                    assertIs<LearnerMutationOutcome.Succeeded>(core.learner.setDailyGoalMinutes(minutes))
                    val goal = core.cards.dailyGoal()
                    assertEquals(targets.first, goal.targetNewCardsPerDay)
                    assertEquals(targets.second, goal.targetRecallsPerDay)
                    assertEquals(goal, core.cards.progressSnapshot().dailyGoal)
                }

                // Explicit manual override works, then changing dailyGoalMinutes re-syncs cleanly
                core.cards.updateDailyGoal(DailyGoal(targetNewCardsPerDay = 2, targetRecallsPerDay = 4))
                assertEquals(2, core.cards.dailyGoal().targetNewCardsPerDay)
                assertIs<LearnerMutationOutcome.Succeeded>(core.learner.setDailyGoalMinutes(5))
                assertEquals(3, core.cards.dailyGoal().targetNewCardsPerDay)
                assertEquals(5, core.cards.dailyGoal().targetRecallsPerDay)
            }

            // Survives restart cleanly
            WordwayCore(driver = sharedDriver, clock = clock).use { restarted ->
                assertEquals(5, restarted.learner.current().dailyGoalMinutes)
                val restartedGoal = restarted.cards.progressSnapshot().dailyGoal
                assertEquals(3, restartedGoal.targetNewCardsPerDay)
                assertEquals(5, restartedGoal.targetRecallsPerDay)
            }
        }
    }

    @Test
    fun `legacy SQLite row with age_gate_blocked=1 is ignored after ADR-0012 upgrade`() =
        runTest {
            val clock = FakeClock(utcMs = baseUtcMs, tzOffsetMinutes = 420)
            val transport = InMemoryDemoMomentsTransport(clock = clock)
            val tokenStorage = InMemorySecureTokenStorage()

            createInMemorySqlDriver().use { driver ->
                val learnerId =
                    WordwayCore(driver = driver, clock = clock, secureTokenStorage = tokenStorage).use { boot ->
                        boot.learner.current().id
                    }

                // Simulate a pre-ADR-0012 device row where age_gate_blocked = 1 was persisted
                driver.execute(
                    identifier = null,
                    sql =
                        """
                        INSERT OR REPLACE INTO moments_account (
                            learner_id, account_id, display_name, auth_provider,
                            access_token, refresh_token, expires_at_utc_ms,
                            discover_enabled, age_gate_blocked, age_gate_blocked_at_utc_ms, updated_at_utc_ms
                        ) VALUES (
                            '$learnerId', NULL, NULL, NULL,
                            NULL, NULL, NULL,
                            0, 1, $baseUtcMs, $baseUtcMs
                        );
                        """.trimIndent(),
                    parameters = 0,
                )

                WordwayCore(
                    driver = driver,
                    clock = clock,
                    momentsTransport = transport,
                    secureTokenStorage = tokenStorage,
                ).use { upgraded ->
                    assertFalse(upgraded.moments.account().isSignedIn)
                    // Learner can now sign in cleanly without any lockout!
                    val connected =
                        assertIs<MomentsAccountOutcome.Connected>(
                            upgraded.moments.signInWithProvider(
                                provider = MomentAuthProvider.GOOGLE,
                                providerToken = "google-after-upgrade",
                                displayName = "Lan",
                            ),
                        ).account
                    assertTrue(connected.isSignedIn)
                    assertEquals("Lan", connected.displayName)
                }
            }
        }

    @Test
    fun `LiteRtOnDeviceInferencePort and AskSession emit real ThinkingStage sequence and Vietnamese labels`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val validJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x01, 0x02)
            val enterGenerate = CompletableDeferred<Unit>()
            val releaseObject = CompletableDeferred<Unit>()
            val releaseText = CompletableDeferred<Unit>()
            val releaseCard = CompletableDeferred<Unit>()

            val fakeRuntime =
                object : NativeLiteRtRuntimePort {
                    override suspend fun prewarm(modelPath: String) = Unit

                    override suspend fun generateStreaming(
                        modelPath: String,
                        prompt: String,
                        photoBytes: ByteArray?,
                        audioBytes: ByteArray?,
                        askId: String,
                        onChunk: (String) -> Unit,
                    ): String {
                        enterGenerate.complete(Unit)
                        releaseObject.await()
                        val part1 = "OBJ: mug | cốc sứ | /mʌɡ/\n"
                        onChunk(part1)
                        releaseText.await()
                        val part2 = "VI: Đây là cốc sứ.\nEN: mug — A ceramic mug.\n"
                        onChunk(part2)
                        releaseCard.await()
                        val part3 = "CARD: noun | Đồ dùng | A1 | A ceramic mug. | Một chiếc cốc sứ.\n"
                        onChunk(part3)
                        return part1 + part2 + part3
                    }

                    override suspend fun runBenchmark(
                        modelPath: String,
                        prompt: String,
                        askId: String,
                    ): NativeBenchmarkSample? = null

                    override fun cancel(askId: String) = Unit

                    override fun close() = Unit
                }

            val port =
                LiteRtOnDeviceInferencePort(
                    modelPathProvider = { "/models/gemma4.litertlm" },
                    nativeRuntime = fakeRuntime,
                    imageResizer = ImageResizerPort { bytes, _, _ -> bytes },
                    localMediaLoader = { validJpeg },
                    ioDispatcher = dispatcher,
                )

            // 1. Direct LiteRt port event sequence starts with PREPARING_MEDIA -> RUNNING_ON_DEVICE
            val directPort =
                LiteRtOnDeviceInferencePort(
                    modelPathProvider = { "/models/gemma4.litertlm" },
                    nativeRuntime =
                        object : NativeLiteRtRuntimePort {
                            override suspend fun prewarm(modelPath: String) = Unit

                            override suspend fun generateStreaming(
                                modelPath: String,
                                prompt: String,
                                photoBytes: ByteArray?,
                                audioBytes: ByteArray?,
                                askId: String,
                                onChunk: (String) -> Unit,
                            ): String {
                                val out =
                                    "OBJ: mug | cốc sứ | /mʌɡ/\n" +
                                        "VI: Đây là cốc sứ.\n" +
                                        "EN: mug — A ceramic mug.\n" +
                                        "CARD: noun | Đồ dùng | A1 | A ceramic mug. | Một chiếc cốc sứ.\n"
                                onChunk(out)
                                return out
                            }

                            override suspend fun runBenchmark(
                                modelPath: String,
                                prompt: String,
                                askId: String,
                            ): NativeBenchmarkSample? = null

                            override fun cancel(askId: String) = Unit

                            override fun close() = Unit
                        },
                    imageResizer = ImageResizerPort { bytes, _, _ -> bytes },
                    localMediaLoader = { validJpeg },
                    ioDispatcher = dispatcher,
                )
            val directEvents =
                directPort
                    .streamInference(
                        OnDeviceInferenceInput(
                            request =
                                EngineAskRequest(
                                    askId = "ask-stage-1",
                                    idempotencyKey = "idem-stage-1",
                                    trackId = "track-1",
                                    processingMode = ProcessingMode.OFFLINE,
                                    nativeLanguage = LanguageCode.VI,
                                    targetLanguage = TargetLanguage.EN,
                                    level = Level.A2,
                                    questionText = "Cái này là gì?",
                                    photoUri = "file:///mug.jpg",
                                ),
                            effectivePhotoUri = "file:///mug.jpg",
                            followUpHistory = emptyList(),
                        ),
                    ).toList()
            val directStages = directEvents.filterIsInstance<EngineAskEvent.StageChanged>().map { it.stage }
            assertEquals(listOf(ThinkingStage.PREPARING_MEDIA, ThinkingStage.RUNNING_ON_DEVICE), directStages)

            // 2. End-to-end AskSession live ThinkingStage transitions via LocalEngine
            val localEngine =
                LocalEngine(
                    inferencePort = port,
                    isCorePackReady = { true },
                )
            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    engine = localEngine,
                    sessionScope = backgroundScope,
                ).use { core ->
                    assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A2))

                    val observedStages = mutableListOf<ThinkingStage?>()
                    val collector =
                        backgroundScope.launch {
                            core.ask.state.collect { state ->
                                if (observedStages.lastOrNull() != state.thinkingStage) {
                                    observedStages.add(state.thinkingStage)
                                }
                            }
                        }

                    val turnJob =
                        async {
                            core.ask.submitAsk(
                                questionText = "Cái này là gì?",
                                photoUri = "file:///mug.jpg",
                            )
                        }

                    enterGenerate.await()
                    advanceUntilIdle()
                    assertEquals(ThinkingStage.RUNNING_ON_DEVICE, core.ask.state.value.thinkingStage)

                    releaseObject.complete(Unit)
                    advanceUntilIdle()
                    assertEquals(ThinkingStage.OBJECT_DETECTED, core.ask.state.value.thinkingStage)
                    assertEquals(
                        "mug",
                        core.ask.state.value.detectedObject
                            ?.term,
                    )

                    releaseText.complete(Unit)
                    advanceUntilIdle()
                    assertEquals(ThinkingStage.BUILDING_CARDS, core.ask.state.value.thinkingStage)

                    releaseCard.complete(Unit)
                    val outcome = turnJob.await()
                    advanceUntilIdle()
                    assertIs<AskTurnOutcome.Completed>(outcome)
                    assertIs<AskPhase.Answered>(core.ask.state.value.phase)
                    assertNull(core.ask.state.value.thinkingStage)

                    assertTrue(ThinkingStage.PREPARING_MEDIA in observedStages)
                    assertTrue(ThinkingStage.RUNNING_ON_DEVICE in observedStages)
                    assertTrue(ThinkingStage.OBJECT_DETECTED in observedStages)
                    assertTrue(ThinkingStage.BUILDING_CARDS in observedStages)
                    collector.cancel()
                }
            }

            // 3. Canonical Vietnamese labels cover all 5 ThinkingStages accurately
            val prepPhoto = WordwayDisplayLabels.thinkingStageLabelVi(ThinkingStage.PREPARING_MEDIA, hasPhoto = true)
            val prepText = WordwayDisplayLabels.thinkingStageLabelVi(ThinkingStage.PREPARING_MEDIA, hasPhoto = false)
            val runLocal = WordwayDisplayLabels.thinkingStageLabelVi(ThinkingStage.RUNNING_ON_DEVICE, hasPhoto = true)
            val cloudCall = WordwayDisplayLabels.thinkingStageLabelVi(ThinkingStage.CONTACTING_CLOUD, hasPhoto = true)
            val detected =
                WordwayDisplayLabels.thinkingStageLabelVi(
                    stage = ThinkingStage.OBJECT_DETECTED,
                    hasPhoto = true,
                    detectedTerm = "mug",
                )
            val building = WordwayDisplayLabels.thinkingStageLabelVi(ThinkingStage.BUILDING_CARDS, hasPhoto = true)
            assertTrue(prepPhoto.contains("ảnh"))
            assertTrue(prepText.contains("câu hỏi"))
            assertFalse(runLocal.contains("Gemma 4", ignoreCase = true))
            assertTrue(runLocal.contains("phân tích ảnh"))
            assertTrue(cloudCall.contains("đám mây"))
            assertTrue(detected.contains("mug"))
            assertTrue(building.contains("thẻ từ vựng"))
        }

    @Test
    fun `CloudEngine emits PREPARING_MEDIA then CONTACTING_CLOUD and advances AskSession to BUILDING_CARDS`() =
        runTest(StandardTestDispatcher()) {
            val streamEntered = CompletableDeferred<Unit>()
            val releaseSegment = CompletableDeferred<Unit>()
            val releaseComplete = CompletableDeferred<Unit>()

            val cloudTransport =
                object : CloudHttpTransport {
                    override fun streamAsk(request: CloudHttpRequest): Flow<CloudSseFrame> =
                        flow {
                            val askId = requireNotNull(request.fields["ask_id"])
                            streamEntered.complete(Unit)
                            releaseSegment.await()
                            val segPayload =
                                """{"ask_id":"$askId","response_id":"resp-$askId",""" +
                                    """"seq":0,"lang":"vi","text":"Đây là ly cà phê."}"""
                            emit(
                                CloudSseFrame.Event(
                                    event = "response_segment",
                                    data = segPayload,
                                ),
                            )
                            releaseComplete.await()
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
                                    segments = listOf(ResponseSegment(0, LanguageCode.VI, "Đây là ly cà phê.")),
                                )
                            val rawComplete =
                                "event: response_complete\n" +
                                    "data: ${ContractCodec.encodeResponse(resp)}\n\n" +
                                    "event: card_candidates\n" +
                                    """data: {"ask_id":"$askId","response_id":"resp-$askId","candidates":[${
                                        ContractCodec.encodeCardCandidate(sampleCandidate("coffee", "cà phê"))
                                    }]}""" +
                                    "\n\n"
                            CloudSseParser.parseRawSse(rawComplete).forEach { emit(it) }
                        }

                    override suspend fun cancelAsk(request: CloudHttpRequest): CloudHttpResponse =
                        CloudHttpResponse(200, """{"cancelled":true}""")

                    override suspend fun assessPronunciation(request: CloudHttpRequest): CloudHttpResponse =
                        CloudHttpResponse(500, "{}")
                }

            val cloudEngine =
                CloudEngine(
                    transport = cloudTransport,
                    deviceIdProvider = { "11111111-1111-4111-8111-111111111111" },
                    appVersion = "1.0.0",
                    attestationProvider =
                        object : AppAttestationProvider {
                            override suspend fun attestationToken(deviceId: String): String = "valid-attestation"
                        },
                )

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    engine = cloudEngine,
                    sessionScope = backgroundScope,
                ).use { core ->
                    assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A2))
                    core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    assertIs<LearnerMutationOutcome.Succeeded>(core.learner.setProcessingMode(ProcessingMode.CLOUD))

                    val turnJob =
                        async {
                            core.ask.submitAsk(
                                questionText = "Cốc cà phê tiếng Anh là gì?",
                                photoUri = "file:///coffee.jpg",
                            )
                        }

                    streamEntered.await()
                    advanceUntilIdle()
                    assertEquals(ThinkingStage.CONTACTING_CLOUD, core.ask.state.value.thinkingStage)

                    releaseSegment.complete(Unit)
                    advanceUntilIdle()
                    assertEquals(ThinkingStage.BUILDING_CARDS, core.ask.state.value.thinkingStage)

                    releaseComplete.complete(Unit)
                    val completed = assertIs<AskTurnOutcome.Completed>(turnJob.await())
                    assertEquals(1, completed.candidates.size)
                    assertNull(core.ask.state.value.thinkingStage)
                }
            }
        }
}
