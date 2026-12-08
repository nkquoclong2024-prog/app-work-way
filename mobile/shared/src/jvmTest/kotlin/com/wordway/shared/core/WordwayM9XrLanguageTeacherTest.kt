package com.wordway.shared.core

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.engine.EngineAskRequest
import com.wordway.shared.core.engine.LiteRtBilingualPromptCodec
import com.wordway.shared.core.engine.OnDeviceInferenceInput
import com.wordway.shared.core.minigame.MinigameKind
import com.wordway.shared.core.packs.DeviceCapabilities
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.OfflineBenchmarkMetrics
import com.wordway.shared.core.packs.PackRemoveOutcome
import com.wordway.shared.core.packs.PlatformOs
import com.wordway.shared.db.WordwayDatabase
import com.wordway.shared.db.createInMemorySqlDriver
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WordwayM9XrLanguageTeacherTest {
    private val baseUtcMs = 1_796_500_000_000L

    @Test
    fun `Persona defaults to BUDDY, persists across restarts, and shapes Gemma 4 prompt without changing Level`() {
        val clock = FakeClock(utcMs = baseUtcMs)
        createInMemorySqlDriver().use { driver ->
            WordwayCore(driver = driver, clock = clock).use { core1 ->
                assertEquals(Persona.BUDDY, core1.learner.state.value.learner.persona)

                assertIs<TrackMutationOutcome.Succeeded>(
                    core1.learner.createTrack(targetLanguage = TargetLanguage.EN, level = Level.B1),
                )
                core1.learner.setPersona(Persona.TRAVELER)
                assertEquals(Persona.TRAVELER, core1.learner.state.value.learner.persona)
                assertEquals(
                    Level.B1,
                    core1.learner.state.value.activeTrack
                        ?.level,
                )
            }

            // Simulated restart with same SQLite driver preserves Persona
            WordwayCore(driver = driver, clock = clock).use { core2 ->
                assertEquals(Persona.TRAVELER, core2.learner.current().persona)
            }
        }

        val buddyPrompt =
            LiteRtBilingualPromptCodec.buildStreamingAskPrompt(
                OnDeviceInferenceInput(
                    request =
                        EngineAskRequest(
                            askId = "ask-buddy",
                            idempotencyKey = "idem-buddy",
                            trackId = "t1",
                            processingMode = ProcessingMode.OFFLINE,
                            nativeLanguage = LanguageCode.VI,
                            targetLanguage = TargetLanguage.EN,
                            level = Level.B1,
                            questionText = "Cái này là gì?",
                            persona = Persona.BUDDY,
                        ),
                    effectivePhotoUri = null,
                    followUpHistory = emptyList(),
                ),
            )
        val coachPrompt =
            LiteRtBilingualPromptCodec.buildStreamingAskPrompt(
                OnDeviceInferenceInput(
                    request =
                        EngineAskRequest(
                            askId = "ask-coach",
                            idempotencyKey = "idem-coach",
                            trackId = "t1",
                            processingMode = ProcessingMode.OFFLINE,
                            nativeLanguage = LanguageCode.VI,
                            targetLanguage = TargetLanguage.EN,
                            level = Level.B1,
                            questionText = "Cái này là gì?",
                            persona = Persona.COACH,
                        ),
                    effectivePhotoUri = null,
                    followUpHistory = emptyList(),
                ),
            )
        val travelerPrompt =
            LiteRtBilingualPromptCodec.buildStreamingAskPrompt(
                OnDeviceInferenceInput(
                    request =
                        EngineAskRequest(
                            askId = "ask-traveler",
                            idempotencyKey = "idem-traveler",
                            trackId = "t1",
                            processingMode = ProcessingMode.OFFLINE,
                            nativeLanguage = LanguageCode.VI,
                            targetLanguage = TargetLanguage.EN,
                            level = Level.B1,
                            questionText = null,
                            audioUri = "file:///tmp/question.wav",
                            persona = Persona.TRAVELER,
                        ),
                    effectivePhotoUri = null,
                    followUpHistory = emptyList(),
                ),
            )

        assertTrue(buddyPrompt.contains("Buddy", ignoreCase = true))
        assertTrue(coachPrompt.contains("Coach", ignoreCase = true))
        assertTrue(travelerPrompt.contains("Traveler", ignoreCase = true))
        assertTrue(travelerPrompt.contains("audio", ignoreCase = true))
    }

    @Test
    fun `multi-core catalog supports Gemma 4 E2B and E4B with single active selection and benchmark calibration`() {
        val clock = FakeClock(utcMs = baseUtcMs)
        createInMemorySqlDriver().use { driver ->
            WordwayCore(driver = driver, clock = clock).use { core ->
                val e2b = ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_PACK_ID)
                val e4b = ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID)
                assertNotNull(e2b)
                assertNotNull(e4b)
                assertEquals(ModelPackTier.CORE_OFFLINE, e4b.tier)
                assertTrue(e4b.downloadUrl.contains("gemma-4-E4B-it.litertlm"))
                assertEquals(64, e4b.checksumSha256.length)
                assertTrue(e4b.sizeBytes > e2b.sizeBytes)

                // Default active core pack is E2B
                assertEquals(ModelPackCatalog.CORE_OFFLINE_PACK_ID, core.learner.state.value.learner.activeCorePackId)

                // Cannot activate E4B before it is installed
                val selectUninstalled = core.modelPacks.activateCorePack(ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID)
                assertIs<CorePackActivationOutcome.Failed>(selectUninstalled)

                // Install both E2B and E4B -> switch active core pack to E4B
                val freeBytes = 10L * 1024L * 1024L * 1024L
                assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.startDownload(e2b.id, freeBytes))
                assertIs<ModelPackMutationOutcome.Succeeded>(
                    core.modelPacks.completeDownload(e2b.id, e2b.checksumSha256),
                )
                assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.startDownload(e4b.id, freeBytes))
                assertIs<ModelPackMutationOutcome.Succeeded>(
                    core.modelPacks.completeDownload(e4b.id, e4b.checksumSha256),
                )

                assertIs<CorePackActivationOutcome.Activated>(core.modelPacks.activateCorePack(e4b.id))
                assertEquals(e4b.id, core.learner.state.value.learner.activeCorePackId)
                assertEquals(e4b.id, core.modelPacks.activeCoreDescriptor()?.id)

                // Removing active E4B automatically falls back to installed E2B
                assertIs<PackRemoveOutcome.Removed>(core.modelPacks.removePack(e4b.id))
                assertEquals(e2b.id, core.learner.state.value.learner.activeCorePackId)

                // Recording real LiteRT-LM benchmark persists metrics & calibrates Tier-B recommendation
                core.learner.assessDevice(
                    DeviceCapabilities(
                        os = PlatformOs.ANDROID,
                        totalRamMb = 6144,
                        availableMemoryMb = 3000,
                        freeStorageMb = 8192,
                        hasNpuOrNeuralEngine = false,
                        osMajorVersion = 33,
                    ),
                )
                assertEquals(DeviceTier.B, core.learner.state.value.learner.deviceTier)
                assertEquals(ProcessingMode.OFFLINE, core.learner.state.value.recommendedProcessingMode)

                val slowMetrics =
                    OfflineBenchmarkMetrics(
                        packId = e2b.id,
                        initTimeMs = 4200L,
                        ttftMs = 4800L,
                        prefillTokensPerSec = 12.5,
                        decodeTokensPerSec = 4.2,
                        ramUsedMb = 2900,
                        recordedAtUtcMs = baseUtcMs + 1000L,
                    )
                core.learner.recordOfflineBenchmark(slowMetrics)
                assertEquals(slowMetrics, core.learner.state.value.learner.lastBenchmark)
                assertEquals(false, core.learner.state.value.learner.offlineBenchmarkPassed)
                assertEquals(ProcessingMode.CLOUD, core.learner.state.value.recommendedProcessingMode)
                // Learner's chosen ProcessingMode is NEVER overridden automatically
                assertEquals(ProcessingMode.OFFLINE, core.learner.state.value.processingMode)
            }
        }
    }

    @Test
    fun `ARCADE_BLITZ mixes real and demo cards, grades SRS only for real cards, and persists best score`() {
        val clock = FakeClock(utcMs = baseUtcMs)
        createInMemorySqlDriver().use { driver ->
            WordwayCore(driver = driver, clock = clock).use { core ->
                assertIs<TrackMutationOutcome.Succeeded>(
                    core.learner.createTrack(targetLanguage = TargetLanguage.EN, level = Level.A2),
                )
                val created =
                    assertIs<SaveCardOutcome.Created>(
                        assertIs<CardSaveOutcome.Saved>(
                            core.cards.createManualCard(
                                ManualCardInput(
                                    term = "ceramic mug",
                                    partOfSpeech = PartOfSpeech.NOUN,
                                    sense = "cốc sứ có quai",
                                ),
                            ),
                        ).outcome,
                    ).card

                // Even with only 1 saved card, ARCADE_BLITZ is immediately playable (filling distractors with demo cards)
                val avail = core.cards.minigameAvailability().first { it.kind == MinigameKind.ARCADE_BLITZ }
                assertTrue(avail.isAvailable)

                val round = assertNotNull(core.cards.startArcadeBlitzRound(maxQuestions = 8))
                assertEquals(MinigameKind.ARCADE_BLITZ, round.kind)
                assertTrue(round.questions.isNotEmpty())
                assertTrue(round.questions.all { it.choices.size == 4 })

                val realQuestion = round.questions.first { it.targetCardId == created.id }
                assertFalse(realQuestion.isDemoRound)
                val realOutcome = core.cards.submitMinigameAnswer(realQuestion, correct = true)
                assertTrue(realOutcome.recallRecorded)
                assertEquals(1, core.cards.recallsForCard(created.id).size)

                val demoQuestion = round.questions.firstOrNull { it.isDemoRound }
                assertNotNull(demoQuestion)
                val demoOutcome = core.cards.submitMinigameAnswer(demoQuestion, correct = true)
                assertFalse(demoOutcome.recallRecorded)

                // Track best score updates monotonically and persists across restart
                assertEquals(
                    0,
                    core.learner.state.value.activeTrack
                        ?.arcadeBestScore,
                )
                val best1 =
                    assertIs<ArcadeScoreOutcome.Recorded>(core.cards.recordArcadeBlitzScore(score = 180)).bestScore
                assertEquals(180, best1)
                val best2 =
                    assertIs<ArcadeScoreOutcome.Recorded>(core.cards.recordArcadeBlitzScore(score = 120)).bestScore
                assertEquals(180, best2)
            }

            WordwayCore(driver = driver, clock = clock).use { coreReloaded ->
                assertEquals(180, coreReloaded.learner.activeTrack()?.arcadeBestScore)
            }
        }
    }

    @Test
    fun `SQLite v1 to v2 migration upgrades database in-place without losing existing data`() {
        val properties = Properties().apply { put("foreign_keys", "true") }
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, properties).use { driver ->
            WordwayDatabase.Schema.create(driver)

            // Downgrade learner_profile and tracks to exact pre-M9 v1 schema
            driver.execute(null, "PRAGMA foreign_keys = OFF;", 0)
            driver.execute(null, "DROP TABLE tracks;", 0)
            driver.execute(null, "DROP TABLE learner_profile;", 0)
            driver.execute(
                null,
                """
                CREATE TABLE learner_profile (
                    id TEXT NOT NULL PRIMARY KEY,
                    native_language TEXT NOT NULL DEFAULT 'vi',
                    active_track_id TEXT,
                    processing_mode TEXT NOT NULL DEFAULT 'OFFLINE',
                    device_tier TEXT,
                    offline_benchmark_passed INTEGER,
                    auto_save_enabled INTEGER NOT NULL DEFAULT 0,
                    battery_saver_enabled INTEGER NOT NULL DEFAULT 0,
                    hands_free_enabled INTEGER NOT NULL DEFAULT 0,
                    created_at_utc_ms INTEGER NOT NULL,
                    updated_at_utc_ms INTEGER NOT NULL
                );
                """.trimIndent(),
                0,
            )
            driver.execute(
                null,
                """
                CREATE TABLE tracks (
                    id TEXT NOT NULL PRIMARY KEY,
                    learner_id TEXT NOT NULL REFERENCES learner_profile(id) ON DELETE CASCADE,
                    native_language TEXT NOT NULL,
                    target_language TEXT NOT NULL,
                    level TEXT NOT NULL,
                    daily_review_cap INTEGER NOT NULL DEFAULT 20,
                    created_at_utc_ms INTEGER NOT NULL,
                    updated_at_utc_ms INTEGER NOT NULL,
                    UNIQUE (learner_id, native_language, target_language)
                );
                """.trimIndent(),
                0,
            )
            driver.execute(null, "PRAGMA foreign_keys = ON;", 0)

            // Seed existing v1 learner data (matching installed model state before v2 upgrade)
            driver.execute(
                null,
                "INSERT INTO learner_profile VALUES ('learner-1','vi','track-1','OFFLINE','C',NULL,0,0,0,1000,1000);",
                0,
            )
            driver.execute(
                null,
                "INSERT INTO tracks VALUES ('track-1','learner-1','vi','en','A2',20,1000,1000);",
                0,
            )
            driver.execute(
                null,
                "INSERT INTO model_packs VALUES ('core-offline-v1','learner-1','CORE_OFFLINE',NULL,'1.0.0',2588147712,2588147712,'181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c','INSTALLED',1000);",
                0,
            )

            // Run real SQLDelight v1 -> v5 migration (through 1.sqm, 2.sqm token scrub, 3.sqm onboarding/prefs, 4.sqm preferred TTS)
            assertEquals(5L, WordwayDatabase.Schema.version)
            WordwayDatabase.Schema.migrate(driver, oldVersion = 1L, newVersion = 5L)

            // Boot WordwayCore directly against upgraded DB
            WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs)).use { core ->
                assertEquals("learner-1", core.learner.current().id)
                assertTrue(core.learner.current().onboardingCompleted)
                assertEquals(Persona.BUDDY, core.learner.current().persona)
                assertEquals(ModelPackCatalog.CORE_OFFLINE_PACK_ID, core.learner.current().activeCorePackId)
                assertTrue(core.modelPacks.isOfflineCoreReady())
                assertEquals(0, core.learner.activeTrack()?.arcadeBestScore)
                assertEquals(TargetLanguage.EN, core.learner.activeTrack()?.targetLanguage)

                // Verify mutations work on migrated tables
                core.learner.setPersona(Persona.COACH)
                assertEquals(Persona.COACH, core.learner.current().persona)
                assertIs<ArcadeScoreOutcome.Recorded>(core.cards.recordArcadeBlitzScore(240))
                assertEquals(240, core.learner.activeTrack()?.arcadeBestScore)
            }
        }
    }
}
