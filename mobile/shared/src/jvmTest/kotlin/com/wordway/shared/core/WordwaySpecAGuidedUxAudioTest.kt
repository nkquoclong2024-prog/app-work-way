package com.wordway.shared.core

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.wordway.shared.core.ask.AskInputStyle
import com.wordway.shared.core.ask.ObjectCutoutPort
import com.wordway.shared.core.ask.ObjectStickerResult
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.engine.FakeEngine
import com.wordway.shared.core.moments.InMemorySecureTokenStorage
import com.wordway.shared.core.moments.MomentsSessionTokens
import com.wordway.shared.core.packs.DeviceCapabilities
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.PlatformOs
import com.wordway.shared.core.speech.SoundCue
import com.wordway.shared.core.speech.SoundEffectsPort
import com.wordway.shared.core.speech.SpeechRecognitionResult
import com.wordway.shared.core.speech.SpeechRecognizerPort
import com.wordway.shared.core.speech.TextToSpeechPort
import com.wordway.shared.db.WordwayDatabase
import com.wordway.shared.db.WordwayDatabaseMigrations
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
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

class WordwaySpecAGuidedUxAudioTest {
    private val baseUtcMs = 1_765_000_000_000L

    private fun createV3DriverWithLegacyProfile(
        includeActiveTrack: Boolean,
        seedLegacyMomentsTokens: Boolean = false,
    ): JdbcSqliteDriver {
        val properties = Properties().apply { put("foreign_keys", "true") }
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, properties)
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
                updated_at_utc_ms INTEGER NOT NULL
            );
            """.trimIndent(),
            0,
        )
        driver.execute(null, "PRAGMA foreign_keys = ON;", 0)

        if (includeActiveTrack) {
            driver.execute(
                null,
                "INSERT INTO learner_profile VALUES ('learner-v3','vi',NULL,'OFFLINE','B',1,0,0,0,'COACH','core-offline-v1',NULL,1000,1000);",
                0,
            )
            driver.execute(
                null,
                "INSERT INTO tracks VALUES ('track-en-v3','learner-v3','vi','en','B1',20,0,1000,1000);",
                0,
            )
            driver.execute(
                null,
                "UPDATE learner_profile SET active_track_id = 'track-en-v3' WHERE id = 'learner-v3';",
                0,
            )
        } else {
            driver.execute(
                null,
                "INSERT INTO learner_profile VALUES ('learner-v3','vi',NULL,'OFFLINE',NULL,NULL,0,0,0,'BUDDY','core-offline-v1',NULL,1000,1000);",
                0,
            )
        }

        if (seedLegacyMomentsTokens) {
            driver.execute(
                null,
                """
                INSERT INTO moments_account (
                    learner_id, account_id, display_name, auth_provider,
                    access_token, refresh_token, expires_at_utc_ms,
                    discover_enabled, age_gate_blocked, age_gate_blocked_at_utc_ms, updated_at_utc_ms
                ) VALUES (
                    'learner-v3', 'acc-v2', 'Lan V2', 'GOOGLE',
                    'legacy_access_v2', 'legacy_refresh_v2', ${baseUtcMs + 86_400_000L},
                    1, 0, NULL, $baseUtcMs
                );
                """.trimIndent(),
                0,
            )
        }

        return driver
    }

    @Test
    fun `SQLite v3 to v6 migration marks upgrading learner with active track as onboarded with defaults`() {
        assertEquals(7L, WordwayDatabase.Schema.version)
        createV3DriverWithLegacyProfile(includeActiveTrack = true).use { driver ->
            WordwayDatabase.Schema.migrate(driver, oldVersion = 3L, newVersion = 6L)

            WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs)).use { core ->
                val learner = core.learner.current()
                assertEquals("learner-v3", learner.id)
                assertTrue(learner.onboardingCompleted)
                assertEquals(10, learner.dailyGoalMinutes)
                assertTrue(learner.soundEffectsEnabled)
                assertTrue(learner.backgroundMusicEnabled)
                assertTrue(learner.hapticsEnabled)
                assertEquals(1.0f, learner.ttsSpeechRate)
                assertTrue(learner.ttsAutoPlay)
                assertEquals(Persona.COACH, learner.persona)
                assertEquals(TargetLanguage.EN, core.learner.activeTrack()?.targetLanguage)
            }
        }
    }

    @Test
    fun `SQLite v3 to v6 migration keeps learner without active track un-onboarded`() {
        createV3DriverWithLegacyProfile(includeActiveTrack = false).use { driver ->
            WordwayDatabase.Schema.migrate(driver, oldVersion = 3L, newVersion = 6L)

            WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs)).use { core ->
                val learner = core.learner.current()
                assertFalse(learner.onboardingCompleted)
                assertEquals(10, learner.dailyGoalMinutes)
                assertTrue(learner.soundEffectsEnabled)
                assertTrue(learner.backgroundMusicEnabled)
                assertTrue(learner.hapticsEnabled)
                assertEquals(1.0f, learner.ttsSpeechRate)
                assertTrue(learner.ttsAutoPlay)
            }
        }
    }

    @Test
    fun `SQLite v2 to v6 migration preserves legacy Moments tokens and backfills onboarding`() {
        createV3DriverWithLegacyProfile(
            includeActiveTrack = true,
            seedLegacyMomentsTokens = true,
        ).use { driver ->
            val tokenStorage = InMemorySecureTokenStorage()
            WordwayDatabaseMigrations.migratePreservingLegacyTokens(
                driver = driver,
                oldVersion = 2L,
                newVersion = 6L,
                secureTokenStorage = tokenStorage,
            )

            assertEquals(
                MomentsSessionTokens("legacy_access_v2", "legacy_refresh_v2"),
                tokenStorage.read(),
            )
            val scrubbedTokens =
                driver
                    .executeQuery(
                        identifier = null,
                        sql =
                            "SELECT access_token, refresh_token FROM moments_account " +
                                "WHERE learner_id = 'learner-v3';",
                        mapper = { cursor ->
                            assertTrue(cursor.next().value)
                            QueryResult.Value(cursor.getString(0) to cursor.getString(1))
                        },
                        parameters = 0,
                    ).value
            assertNull(scrubbedTokens.first)
            assertNull(scrubbedTokens.second)

            WordwayCore(
                driver = driver,
                clock = FakeClock(utcMs = baseUtcMs),
                secureTokenStorage = tokenStorage,
            ).use { core ->
                assertTrue(core.learner.current().onboardingCompleted)
                assertEquals(10, core.learner.current().dailyGoalMinutes)
            }
        }
    }

    @Test
    fun `fresh v4 database initializes learner with onboarding incomplete and audio defaults`() {
        createInMemorySqlDriver().use { driver ->
            WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs)).use { core ->
                val learner = core.learner.current()
                assertFalse(learner.onboardingCompleted)
                assertEquals(10, learner.dailyGoalMinutes)
                assertTrue(learner.soundEffectsEnabled)
                assertTrue(learner.backgroundMusicEnabled)
                assertTrue(learner.hapticsEnabled)
                assertEquals(1.0f, learner.ttsSpeechRate)
                assertTrue(learner.ttsAutoPlay)
                assertNull(core.learner.activeTrack())
            }
        }
    }

    @Test
    fun `completeOnboarding atomically creates or updates track and persists onboarding preferences`() {
        createInMemorySqlDriver().use { driver ->
            val clock = FakeClock(utcMs = baseUtcMs)
            WordwayCore(driver = driver, clock = clock).use { core ->
                val rejected =
                    core.learner.completeOnboarding(
                        targetLanguage = TargetLanguage.JA,
                        level = Level.B1,
                        persona = Persona.COACH,
                        dailyGoalMinutes = 7,
                    )
                val failed = assertIs<OnboardingCompletionOutcome.Failed>(rejected)
                assertIs<CoreError.InvalidDailyGoalMinutes>(failed.error)
                assertTrue(failed.messageVi.contains("5, 10, 15"))
                assertFalse(core.learner.current().onboardingCompleted)
                assertNull(core.learner.activeTrack())

                val outcome =
                    core.learner.completeOnboarding(
                        targetLanguage = TargetLanguage.JA,
                        level = Level.B1,
                        persona = Persona.COACH,
                        dailyGoalMinutes = 15,
                    )
                val completed = assertIs<OnboardingCompletionOutcome.Completed>(outcome)
                assertTrue(completed.learner.onboardingCompleted)
                assertEquals(15, completed.learner.dailyGoalMinutes)
                assertEquals(Persona.COACH, completed.learner.persona)
                assertEquals(TargetLanguage.JA, completed.track.targetLanguage)
                assertEquals(Level.B1, completed.track.level)
                assertEquals(completed.track.id, core.learner.activeTrack()?.id)

                // Re-running onboarding for existing JA track updates its level instead of failing
                val updatedOutcome =
                    core.learner.completeOnboarding(
                        targetLanguage = TargetLanguage.JA,
                        level = Level.C1,
                        persona = Persona.TRAVELER,
                        dailyGoalMinutes = 20,
                    )
                val updated = assertIs<OnboardingCompletionOutcome.Completed>(updatedOutcome)
                assertEquals(completed.track.id, updated.track.id)
                assertEquals(Level.C1, updated.track.level)
                assertEquals(Persona.TRAVELER, updated.learner.persona)
                assertEquals(20, updated.learner.dailyGoalMinutes)
            }

            // Reopen same database to verify full persistence
            WordwayCore(driver = driver, clock = clock).use { reopened ->
                val learner = reopened.learner.current()
                assertTrue(learner.onboardingCompleted)
                assertEquals(20, learner.dailyGoalMinutes)
                assertEquals(Persona.TRAVELER, learner.persona)
                assertEquals(TargetLanguage.JA, reopened.learner.activeTrack()?.targetLanguage)
                assertEquals(Level.C1, reopened.learner.activeTrack()?.level)
            }
        }
    }

    @Test
    fun `daily goal audio and TTS preferences validate clamp persist and hydrate TtsOrchestrator`() {
        val fakeTts =
            object : TextToSpeechPort {
                override fun hasVoiceFor(language: LanguageCode): Boolean = true

                override suspend fun speak(
                    text: String,
                    language: LanguageCode,
                    speechRate: Float,
                    voiceId: String?,
                ) = Unit

                override fun stop() = Unit
            }

        createInMemorySqlDriver().use { driver ->
            val clock = FakeClock(utcMs = baseUtcMs)
            WordwayCore(driver = driver, clock = clock, textToSpeechPort = fakeTts).use { core ->
                for (validGoal in listOf(5, 10, 15, 20)) {
                    val ok = assertIs<LearnerMutationOutcome.Succeeded>(core.learner.setDailyGoalMinutes(validGoal))
                    assertEquals(validGoal, ok.learner.dailyGoalMinutes)
                }
                val invalid = assertIs<LearnerMutationOutcome.Failed>(core.learner.setDailyGoalMinutes(7))
                assertIs<CoreError.InvalidDailyGoalMinutes>(invalid.error)
                assertEquals(20, core.learner.current().dailyGoalMinutes)

                val audioUpdated =
                    core.learner.setAudioPreferences(
                        soundEffectsEnabled = false,
                        backgroundMusicEnabled = false,
                        hapticsEnabled = false,
                    )
                assertFalse(audioUpdated.soundEffectsEnabled)
                assertFalse(audioUpdated.backgroundMusicEnabled)
                assertFalse(audioUpdated.hapticsEnabled)

                val ttsUpdated = core.learner.setTtsPreferences(speechRate = 1.25f, autoPlay = false)
                assertEquals(1.25f, ttsUpdated.ttsSpeechRate)
                assertFalse(ttsUpdated.ttsAutoPlay)
                val orchestrator = assertNotNull(core.ttsOrchestrator)
                assertEquals(1.25f, orchestrator.preferences.value.speechRate)
                assertFalse(orchestrator.preferences.value.autoPlay)
                assertEquals(1.25f, core.ask.state.value.ttsPreferences.speechRate)
                assertFalse(core.ask.state.value.ttsPreferences.autoPlay)

                // Clamping bounds
                val clampedLow = core.learner.setTtsPreferences(speechRate = 0.2f, autoPlay = true)
                assertEquals(0.5f, clampedLow.ttsSpeechRate)
                val clampedHigh = core.learner.setTtsPreferences(speechRate = 2.5f, autoPlay = false)
                assertEquals(1.5f, clampedHigh.ttsSpeechRate)
                val clampedNaN = core.learner.setTtsPreferences(speechRate = Float.NaN, autoPlay = false)
                assertEquals(1.0f, clampedNaN.ttsSpeechRate)
                core.learner.setTtsPreferences(speechRate = 0.75f, autoPlay = false)
            }

            // Reopen and verify TtsOrchestrator hydrates persisted rate + autoPlay immediately on startup
            WordwayCore(driver = driver, clock = clock, textToSpeechPort = fakeTts).use { restarted ->
                val learner = restarted.learner.current()
                assertEquals(20, learner.dailyGoalMinutes)
                assertFalse(learner.soundEffectsEnabled)
                assertFalse(learner.backgroundMusicEnabled)
                assertFalse(learner.hapticsEnabled)
                assertEquals(0.75f, learner.ttsSpeechRate)
                assertFalse(learner.ttsAutoPlay)
                val orchestrator = assertNotNull(restarted.ttsOrchestrator)
                assertEquals(0.75f, orchestrator.preferences.value.speechRate)
                assertFalse(orchestrator.preferences.value.autoPlay)
                assertEquals(0.75f, restarted.ask.state.value.ttsPreferences.speechRate)
                assertFalse(restarted.ask.state.value.ttsPreferences.autoPlay)
            }
        }
    }

    @Test
    fun `recommendedOfflinePackId maps DeviceTier and benchmark status consistently across module and slice`() {
        createInMemorySqlDriver().use { driver ->
            WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs)).use { core ->
                // Default unknown tier -> E2B
                assertEquals(ModelPackCatalog.CORE_OFFLINE_PACK_ID, core.learner.recommendedOfflinePackId())
                assertEquals(ModelPackCatalog.CORE_OFFLINE_PACK_ID, core.learner.state.value.recommendedOfflinePackId)

                // Flagship Tier A (>= 8 GB RAM + NPU) -> E4B
                core.learner.assessDevice(
                    DeviceCapabilities(
                        os = PlatformOs.ANDROID,
                        totalRamMb = 12_288,
                        availableMemoryMb = 6_144,
                        freeStorageMb = 16_384L,
                        hasNpuOrNeuralEngine = true,
                        osMajorVersion = 34,
                    ),
                )
                assertEquals(DeviceTier.A, core.learner.current().deviceTier)
                assertEquals(ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID, core.learner.recommendedOfflinePackId())
                assertEquals(
                    ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID,
                    core.learner.state.value.recommendedOfflinePackId,
                )

                // Tier A with failed offline benchmark falls back to lighter E2B
                core.learner.recordDeviceTier(DeviceTier.A, offlineBenchmarkPassed = false)
                assertEquals(ModelPackCatalog.CORE_OFFLINE_PACK_ID, core.learner.recommendedOfflinePackId())
                assertEquals(ModelPackCatalog.CORE_OFFLINE_PACK_ID, core.learner.state.value.recommendedOfflinePackId)

                // Tier B -> E2B
                core.learner.recordDeviceTier(DeviceTier.B, offlineBenchmarkPassed = true)
                assertEquals(ModelPackCatalog.CORE_OFFLINE_PACK_ID, core.learner.recommendedOfflinePackId())
                assertEquals(ModelPackCatalog.CORE_OFFLINE_PACK_ID, core.learner.state.value.recommendedOfflinePackId)

                // Tier C -> E2B
                core.learner.recordDeviceTier(DeviceTier.C, offlineBenchmarkPassed = null)
                assertEquals(ModelPackCatalog.CORE_OFFLINE_PACK_ID, core.learner.recommendedOfflinePackId())
                assertEquals(ModelPackCatalog.CORE_OFFLINE_PACK_ID, core.learner.state.value.recommendedOfflinePackId)
            }
        }
    }

    @Test
    fun `audio feedback coordinator respects preferences streak cues and TTS or Mic BGM ducking`() =
        runTest {
            val playedCues = mutableListOf<SoundCue>()
            var bgmPlaying = false
            var bgmDucked = false
            var stopAllCalls = 0
            val bgmEvents = mutableListOf<String>()
            val fakeSoundPort =
                object : SoundEffectsPort {
                    override fun playEffect(cue: SoundCue) {
                        playedCues.add(cue)
                    }

                    override fun setBackgroundMusicPlaying(playing: Boolean): Boolean {
                        bgmPlaying = playing
                        bgmEvents.add("play:$playing")
                        return true
                    }

                    override fun duckBackgroundMusic(ducked: Boolean) {
                        bgmDucked = ducked
                        bgmEvents.add("duck:$ducked")
                    }

                    override fun stopAll() {
                        bgmPlaying = false
                        bgmDucked = false
                        stopAllCalls += 1
                    }
                }

            val ttsStarted = CompletableDeferred<Unit>()
            val ttsRelease = CompletableDeferred<Unit>()
            val gateTtsPort =
                object : TextToSpeechPort {
                    override fun hasVoiceFor(language: LanguageCode): Boolean = true

                    override suspend fun speak(
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        ttsStarted.complete(Unit)
                        ttsRelease.await()
                    }

                    override fun stop() = Unit
                }

            val asrStarted = CompletableDeferred<Unit>()
            val asrRelease = CompletableDeferred<Unit>()
            var asrCancelCount = 0
            val fakeSpeechPort =
                object : SpeechRecognizerPort {
                    override fun isAvailable(language: LanguageCode): Boolean = language == LanguageCode.VI

                    override suspend fun listenOnce(
                        languageTag: String,
                        onPartial: (String) -> Unit,
                        onRmsChanged: (Float) -> Unit,
                    ): SpeechRecognitionResult {
                        onPartial("cái này")
                        onRmsChanged(0.75f)
                        asrStarted.complete(Unit)
                        asrRelease.await()
                        return SpeechRecognitionResult.Transcript("Cái này tiếng Nhật là gì?")
                    }

                    override fun stopListening() = Unit

                    override fun cancel() {
                        asrCancelCount += 1
                    }
                }

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    textToSpeechPort = gateTtsPort,
                    soundEffectsPort = fakeSoundPort,
                    speechRecognizerPort = fakeSpeechPort,
                    sessionScope = backgroundScope,
                ).use { core ->
                    // 1. Streak cues map 1 -> STEP_1, 2 -> STEP_2, 3 & 5 -> STEP_3
                    core.playSoundEffect(SoundCue.TAP)
                    core.playCorrectStreakSound(1)
                    core.playCorrectStreakSound(2)
                    core.playCorrectStreakSound(3)
                    core.playCorrectStreakSound(5)
                    assertEquals(
                        listOf(
                            SoundCue.TAP,
                            SoundCue.CORRECT_STEP_1,
                            SoundCue.CORRECT_STEP_2,
                            SoundCue.CORRECT_STEP_3,
                            SoundCue.CORRECT_STEP_3,
                        ),
                        playedCues,
                    )

                    // 2. Muting SFX suppresses cues while keeping BGM independent
                    core.learner.setAudioPreferences(
                        soundEffectsEnabled = false,
                        backgroundMusicEnabled = true,
                        hapticsEnabled = true,
                    )
                    core.playSoundEffect(SoundCue.CARD_SAVED)
                    core.playCorrectStreakSound(2)
                    assertEquals(5, playedCues.size)

                    // 3. BGM starts when wanted & enabled
                    core.setBackgroundMusicActive(true)
                    assertTrue(bgmPlaying)
                    assertFalse(bgmDucked)

                    // 4. Manual microphone capture pauses BGM completely and resumes when cleared
                    bgmEvents.clear()
                    core.setMicrophoneDucking(true)
                    assertFalse(bgmPlaying)
                    assertFalse(bgmDucked)
                    assertEquals(listOf("play:false"), bgmEvents)
                    bgmEvents.clear()
                    core.setMicrophoneDucking(false)
                    assertTrue(bgmPlaying)
                    assertFalse(bgmDucked)
                    assertEquals(listOf("play:true"), bgmEvents)

                    // 5. Active TTS keeps BGM PLAYING while softly ducking volume (ZERO pause/restart!),
                    //    and overlapping Mic pauses BGM until Mic finishes
                    bgmEvents.clear()
                    val ttsJob =
                        launch {
                            core.ttsOrchestrator!!.speakText("xin chào", LanguageCode.VI)
                        }
                    ttsStarted.await()
                    assertTrue(core.ask.state.value.ttsState.isSpeaking)
                    assertTrue(bgmPlaying, "BGM must stay playing during TTS with soft ducking")
                    assertTrue(bgmDucked)
                    assertEquals(listOf("duck:true"), bgmEvents)

                    // Overlapping Mic pauses BGM first, then un-ducks; releasing Mic while TTS still
                    // speaks restores duck BEFORE play so BGM never swells loudly over speech
                    bgmEvents.clear()
                    core.setMicrophoneDucking(true)
                    assertFalse(bgmPlaying)
                    assertFalse(bgmDucked)
                    assertEquals(listOf("play:false", "duck:false"), bgmEvents)

                    bgmEvents.clear()
                    core.setMicrophoneDucking(false)
                    assertTrue(bgmPlaying)
                    assertTrue(bgmDucked)
                    assertEquals(listOf("duck:true", "play:true"), bgmEvents)

                    // Releasing TTS while BGM plays restores full volume with ZERO pause/restart
                    bgmEvents.clear()
                    ttsRelease.complete(Unit)
                    ttsJob.join()
                    assertFalse(core.ask.state.value.ttsState.isSpeaking)
                    assertTrue(bgmPlaying)
                    assertFalse(bgmDucked)
                    assertEquals(listOf("duck:false"), bgmEvents)

                    // 6. SpeechRecognizerPort.listenOnce pauses BGM for clean mic capture and resumes on completion
                    assertTrue(core.speechRecognizer.isAvailable(LanguageCode.VI))
                    assertFalse(core.speechRecognizer.isAvailable(LanguageCode.EN))
                    val partials = mutableListOf<String>()
                    val rmsValues = mutableListOf<Float>()
                    val asrDeferred =
                        async {
                            core.speechRecognizer.listenOnce(
                                languageTag = "vi-VN",
                                onPartial = { partials.add(it) },
                                onRmsChanged = { rmsValues.add(it) },
                            )
                        }
                    asrStarted.await()
                    assertFalse(bgmPlaying)
                    assertFalse(bgmDucked)
                    asrRelease.complete(Unit)
                    val asrResult = assertIs<SpeechRecognitionResult.Transcript>(asrDeferred.await())
                    assertEquals("Cái này tiếng Nhật là gì?", asrResult.text)
                    assertEquals(listOf("cái này"), partials)
                    assertEquals(listOf(0.75f), rmsValues)
                    assertTrue(bgmPlaying)
                    assertFalse(bgmDucked)

                    // 7. Lifecycle background pauses BGM without clearing bgmDesired; foreground restores automatically
                    bgmEvents.clear()
                    core.setAppForeground(false)
                    assertFalse(bgmPlaying)
                    assertFalse(bgmDucked)
                    assertEquals(listOf("play:false"), bgmEvents)

                    bgmEvents.clear()
                    core.setAppForeground(true)
                    assertTrue(bgmPlaying)
                    assertFalse(bgmDucked)
                    assertEquals(listOf("play:true"), bgmEvents)

                    // When screen does NOT desire BGM, foregrounding keeps BGM silent
                    core.setBackgroundMusicActive(false)
                    assertFalse(bgmPlaying)
                    core.setAppForeground(false)
                    core.setAppForeground(true)
                    assertFalse(bgmPlaying)
                    core.setBackgroundMusicActive(true)
                    assertTrue(bgmPlaying)

                    // 8. Toggling backgroundMusicEnabled off stops BGM immediately; toggling back on resumes
                    core.learner.setAudioPreferences(
                        soundEffectsEnabled = true,
                        backgroundMusicEnabled = false,
                        hapticsEnabled = true,
                    )
                    assertFalse(bgmPlaying)
                    assertFalse(bgmDucked)

                    core.learner.setAudioPreferences(
                        soundEffectsEnabled = true,
                        backgroundMusicEnabled = true,
                        hapticsEnabled = true,
                    )
                    assertTrue(bgmPlaying)
                    assertFalse(bgmDucked)
                }

                // 8. WordwayCore.close() calls stopAll() and cancels active speech recognizer
                assertEquals(1, stopAllCalls)
                assertTrue(asrCancelCount >= 1)
            }
        }

    @Test
    fun `AudioFeedbackCoordinator never wedges when setBackgroundMusicPlaying returns false transiently`() {
        var failPlayStartsRemaining = 1
        var bgmPlaying = false
        val playAttempts = mutableListOf<Boolean>()
        val flakySoundPort =
            object : SoundEffectsPort {
                override fun playEffect(cue: SoundCue) = Unit

                override fun setBackgroundMusicPlaying(playing: Boolean): Boolean {
                    playAttempts.add(playing)
                    if (playing && failPlayStartsRemaining > 0) {
                        failPlayStartsRemaining -= 1
                        return false
                    }
                    bgmPlaying = playing
                    return true
                }

                override fun duckBackgroundMusic(ducked: Boolean) = Unit

                override fun stopAll() {
                    bgmPlaying = false
                }
            }

        createInMemorySqlDriver().use { driver ->
            WordwayCore(
                driver = driver,
                clock = FakeClock(utcMs = baseUtcMs),
                soundEffectsPort = flakySoundPort,
            ).use { core ->
                // 1. First activation fails transiently (e.g. hardware AudioTrack init) -> must NOT wedge!
                core.setBackgroundMusicActive(true)
                assertFalse(bgmPlaying)
                assertEquals(listOf(true), playAttempts)

                // 2. Repeating setBackgroundMusicActive(true) retries and succeeds cleanly
                core.setBackgroundMusicActive(true)
                assertTrue(bgmPlaying)
                assertEquals(listOf(true, true), playAttempts)

                // 3. Once playing, another redundant setBackgroundMusicActive(true) is a no-op
                core.setBackgroundMusicActive(true)
                assertEquals(listOf(true, true), playAttempts)

                // 4. Transient failure on foreground resume also retries on the next setAppForeground(true)
                core.setAppForeground(false)
                assertFalse(bgmPlaying)
                failPlayStartsRemaining = 1
                playAttempts.clear()

                core.setAppForeground(true)
                assertFalse(bgmPlaying)
                assertEquals(listOf(true), playAttempts)

                core.setAppForeground(true)
                assertTrue(bgmPlaying)
                assertEquals(listOf(true, true), playAttempts)
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `AskInputStyle transitions clearAttachedPhoto and askPhoto or askText flows attach photos reliably`() =
        runTest {
            val fakeEngine = FakeEngine()
            val capturedRequests = fakeEngine.submittedAsks

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    engine = fakeEngine,
                    sessionScope = this,
                ).use { core ->
                    assertIs<OnboardingCompletionOutcome.Completed>(
                        core.learner.completeOnboarding(
                            targetLanguage = TargetLanguage.EN,
                            level = Level.A2,
                            persona = Persona.BUDDY,
                            dailyGoalMinutes = 10,
                        ),
                    )

                    // Canonical AskInputStyle defaults and labels
                    assertEquals(AskInputStyle.PHOTO, core.ask.state.value.inputStyle)
                    assertEquals("Chụp", AskInputStyle.PHOTO.labelVi)
                    assertEquals("Nói", AskInputStyle.VOICE.labelVi)
                    assertEquals("Nhập", AskInputStyle.TEXT.labelVi)

                    // 1. PHOTO style: photo with default Vietnamese prompt
                    core.ask.askPhoto(rawPhotoUri = "file:///cup.jpg")
                    advanceUntilIdle()
                    assertEquals(1, capturedRequests.size, "phase=${core.ask.state.value.phase}")
                    assertEquals("file:///cup.jpg", capturedRequests[0].photoUri)
                    assertNotNull(capturedRequests[0].questionText)
                    assertNull(capturedRequests[0].audioUri)

                    // 2. VOICE style: anchored photo + transcript, and ADR-0007 audioUri fallback
                    core.ask.setInputStyle(AskInputStyle.VOICE)
                    assertEquals(AskInputStyle.VOICE, core.ask.state.value.inputStyle)
                    core.ask.attachCapturedPhoto(rawPhotoUri = "file:///anchored_voice.jpg")
                    core.ask.askPhoto(questionText = "Cái này tiếng Anh đọc sao?")
                    advanceUntilIdle()
                    assertEquals(2, capturedRequests.size)
                    assertEquals("file:///anchored_voice.jpg", capturedRequests[1].photoUri)
                    assertEquals("Cái này tiếng Anh đọc sao?", capturedRequests[1].questionText)
                    assertNull(capturedRequests[1].audioUri)

                    core.ask.askPhoto(questionText = null, audioUri = "file:///fallback_voice.wav")
                    advanceUntilIdle()
                    assertEquals(3, capturedRequests.size)
                    assertEquals("file:///anchored_voice.jpg", capturedRequests[2].photoUri)
                    assertNull(capturedRequests[2].questionText)
                    assertEquals("file:///fallback_voice.wav", capturedRequests[2].audioUri)

                    // 3. TEXT style: preserves attached photo unless cleared, supports explicit photoUri & text-only
                    core.ask.setInputStyle(AskInputStyle.TEXT)
                    assertEquals(AskInputStyle.TEXT, core.ask.state.value.inputStyle)
                    core.ask.askText(questionText = "Nghĩa của đồ vật này?")
                    advanceUntilIdle()
                    assertEquals(4, capturedRequests.size)
                    assertEquals("file:///anchored_voice.jpg", capturedRequests[3].photoUri)
                    assertEquals("Nghĩa của đồ vật này?", capturedRequests[3].questionText)

                    core.ask.clearAttachedPhoto()
                    assertNull(core.ask.state.value.rawPhotoUri)
                    assertNull(core.ask.state.value.activeDisplayPhotoUri)

                    // Text-only after explicit detach
                    core.ask.askText(questionText = "Cách nói cảm ơn?")
                    advanceUntilIdle()
                    assertEquals(5, capturedRequests.size)
                    assertNull(capturedRequests[4].photoUri)
                    assertEquals("Cách nói cảm ơn?", capturedRequests[4].questionText)

                    // Explicit photoUri passed directly to askText attaches & submits reliably (iOS + Android parity)
                    core.ask.askText(
                        questionText = "Món này gọi là gì?",
                        photoUri = "file:///live_frame.jpg",
                    )
                    advanceUntilIdle()
                    assertEquals(6, capturedRequests.size)
                    assertEquals("file:///live_frame.jpg", capturedRequests[5].photoUri)
                    assertEquals("file:///live_frame.jpg", core.ask.state.value.rawPhotoUri)
                    assertEquals("Món này gọi là gì?", capturedRequests[5].questionText)
                }
            }
        }

    @Test
    fun `LearningSessionSummary computes accuracy XP clamping and celebration copy`() {
        val perfectReview =
            LearningSessionSummary.fromReview(
                reviewedCount = 10,
                passedCount = 10,
                elapsedSeconds = 95,
                streakDays = 4,
            )
        assertEquals(10, perfectReview.completedCount)
        assertEquals(100, perfectReview.accuracyPercent)
        assertEquals(110, perfectReview.xpEarned)
        assertEquals(95, perfectReview.elapsedSeconds)
        assertEquals(4, perfectReview.streakDays)
        assertTrue(perfectReview.headlineVi.contains("Xuất sắc"))
        assertTrue(perfectReview.subtitleVi.contains("10/10"))
        assertTrue(perfectReview.subtitleVi.contains("4 ngày"))

        val partialReview =
            LearningSessionSummary.fromReview(
                reviewedCount = 10,
                passedCount = 8,
                elapsedSeconds = 60,
                streakDays = 0,
            )
        assertEquals(80, partialReview.accuracyPercent)
        assertEquals(90, partialReview.xpEarned)
        assertTrue(partialReview.subtitleVi.contains("8/10"))
        assertFalse(partialReview.subtitleVi.contains("chuỗi 0"))

        val clampedReview =
            LearningSessionSummary.fromReview(
                reviewedCount = 4,
                passedCount = 12,
                elapsedSeconds = -5,
                streakDays = -2,
            )
        assertEquals(4, clampedReview.completedCount)
        assertEquals(100, clampedReview.accuracyPercent)
        assertEquals(0, clampedReview.elapsedSeconds)
        assertEquals(0, clampedReview.streakDays)

        val emptyReview =
            LearningSessionSummary.fromReview(
                reviewedCount = -3,
                passedCount = 2,
                elapsedSeconds = 12,
                streakDays = 1,
            )
        assertEquals(0, emptyReview.completedCount)
        assertEquals(0, emptyReview.accuracyPercent)
        assertEquals(0, emptyReview.xpEarned)

        val perfectGame =
            LearningSessionSummary.fromMinigame(
                gameTitleVi = "Ghép cặp",
                totalQuestions = 8,
                correctCount = 8,
                elapsedSeconds = 42,
                streakDays = 7,
            )
        assertEquals(8, perfectGame.completedCount)
        assertEquals(100, perfectGame.accuracyPercent)
        assertEquals(90, perfectGame.xpEarned)
        assertEquals(42, perfectGame.elapsedSeconds)
        assertEquals(7, perfectGame.streakDays)
        assertTrue(perfectGame.headlineVi.contains("Ghép cặp"))
        assertTrue(perfectGame.subtitleVi.contains("8/8"))
        assertTrue(perfectGame.subtitleVi.contains("7 ngày"))

        val zeroScoreGame =
            LearningSessionSummary.fromMinigame(
                gameTitleVi = "   ",
                totalQuestions = 5,
                correctCount = 0,
                elapsedSeconds = 30,
                streakDays = 0,
            )
        assertEquals(0, zeroScoreGame.accuracyPercent)
        assertEquals(5, zeroScoreGame.xpEarned)
        assertTrue(zeroScoreGame.headlineVi.contains("Trò chơi ôn tập"))

        val emptyGame =
            LearningSessionSummary.fromMinigame(
                gameTitleVi = "Trắc nghiệm ảnh",
                totalQuestions = -1,
                correctCount = 4,
                elapsedSeconds = -8,
                streakDays = -1,
            )
        assertEquals(0, emptyGame.completedCount)
        assertEquals(0, emptyGame.accuracyPercent)
        assertEquals(0, emptyGame.xpEarned)
        assertEquals(0, emptyGame.elapsedSeconds)
        assertEquals(0, emptyGame.streakDays)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `askText with already attached rawPhotoUri preserves croppedPhotoUri and ObjectSticker state`() =
        runTest {
            val fakeEngine = FakeEngine()
            var cutoutCalls = 0
            val fakeCutoutPort =
                object : ObjectCutoutPort {
                    override suspend fun segmentToSticker(
                        sourcePhotoUri: String,
                        tapNormalizedX: Float,
                        tapNormalizedY: Float,
                        batterySaver: Boolean,
                    ): ObjectStickerResult {
                        cutoutCalls += 1
                        return ObjectStickerResult(stickerUri = "file:///sticker_mug_$cutoutCalls.png")
                    }
                }

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    engine = fakeEngine,
                    objectCutoutPort = fakeCutoutPort,
                    sessionScope = this,
                ).use { core ->
                    assertIs<OnboardingCompletionOutcome.Completed>(
                        core.learner.completeOnboarding(
                            targetLanguage = TargetLanguage.EN,
                            level = Level.A2,
                            persona = Persona.BUDDY,
                            dailyGoalMinutes = 10,
                        ),
                    )

                    core.ask.attachCapturedPhoto(
                        rawPhotoUri = "file:///raw_mug.jpg",
                        croppedPhotoUri = "file:///cropped_mug.jpg",
                    )
                    core.ask.triggerPendingStickerCutout()
                    advanceUntilIdle()
                    assertEquals(1, cutoutCalls)
                    assertEquals("file:///raw_mug.jpg", core.ask.state.value.rawPhotoUri)
                    assertEquals("file:///cropped_mug.jpg", core.ask.state.value.croppedPhotoUri)
                    assertEquals("file:///sticker_mug_1.png", core.ask.state.value.stickerPhotoUri)

                    core.ask.askText(
                        questionText = "Cái cốc này tiếng Anh đọc sao?",
                        photoUri = "file:///raw_mug.jpg",
                        includePhoto = true,
                    )
                    advanceUntilIdle()
                    assertEquals(
                        1,
                        cutoutCalls,
                        "askText must not restart ObjectSticker cutout for already-attached photo",
                    )
                    assertEquals("file:///raw_mug.jpg", core.ask.state.value.rawPhotoUri)
                    assertEquals("file:///cropped_mug.jpg", core.ask.state.value.croppedPhotoUri)
                    assertEquals("file:///sticker_mug_1.png", core.ask.state.value.stickerPhotoUri)
                    assertEquals("file:///cropped_mug.jpg", fakeEngine.submittedAsks.last().photoUri)

                    // Manual crop pin is also preserved when askText receives the same rawPhotoUri
                    core.ask.applyManualCrop("file:///manual_crop_mug.jpg")
                    assertTrue(core.ask.state.value.isManualCropPinned)
                    core.ask.askText(
                        questionText = "Đặt một câu ví dụ với từ này",
                        photoUri = "file:///raw_mug.jpg",
                        includePhoto = true,
                    )
                    advanceUntilIdle()
                    assertEquals(1, cutoutCalls)
                    assertTrue(core.ask.state.value.isManualCropPinned)
                    assertEquals("file:///manual_crop_mug.jpg", core.ask.state.value.croppedPhotoUri)
                    assertEquals("file:///manual_crop_mug.jpg", fakeEngine.submittedAsks.last().photoUri)
                }
            }
        }

    @Test
    fun `completeOnboarding seeds starter cards idempotently for empty tracks across all target languages`() {
        for (language in TargetLanguage.entries) {
            createInMemorySqlDriver().use { driver ->
                WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs)).use { core ->
                    assertEquals(0, core.cards.state.value.savedCardCount)

                    val first =
                        assertIs<OnboardingCompletionOutcome.Completed>(
                            core.learner.completeOnboarding(
                                targetLanguage = language,
                                level = Level.A1,
                                persona = Persona.BUDDY,
                                dailyGoalMinutes = 10,
                            ),
                        )
                    assertEquals(language, first.track.targetLanguage)
                    assertEquals(4, core.cards.state.value.savedCardCount)
                    assertEquals(4, core.cards.state.value.dueReviewCount)
                    assertEquals(4, core.cards.collection().size)
                    assertEquals(4, core.cards.reviewQueue().size)
                    assertEquals(0, core.learner.state.value.streakCount, "Starter seeding must not forge a streak")

                    // Re-running completeOnboarding on the same track MUST NOT duplicate starter cards
                    assertIs<OnboardingCompletionOutcome.Completed>(
                        core.learner.completeOnboarding(
                            targetLanguage = language,
                            level = Level.B1,
                            persona = Persona.COACH,
                            dailyGoalMinutes = 15,
                        ),
                    )
                    assertEquals(4, core.cards.state.value.savedCardCount)
                    assertEquals(4, core.cards.collection().size)
                }
            }
        }

        // Track that already has a learner-created card must not receive starter cards on onboarding
        createInMemorySqlDriver().use { driver ->
            WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs)).use { core ->
                assertIs<TrackMutationOutcome.Succeeded>(
                    core.learner.createTrack(targetLanguage = TargetLanguage.EN, level = Level.A2),
                )
                assertIs<CardSaveOutcome.Saved>(
                    core.cards.createManualCard(ManualCardInput(term = "umbrella", sense = "cái ô")),
                )
                assertEquals(1, core.cards.state.value.savedCardCount)

                assertIs<OnboardingCompletionOutcome.Completed>(
                    core.learner.completeOnboarding(
                        targetLanguage = TargetLanguage.EN,
                        level = Level.A2,
                        persona = Persona.BUDDY,
                        dailyGoalMinutes = 10,
                    ),
                )
                assertEquals(1, core.cards.state.value.savedCardCount)
                assertEquals(listOf("umbrella"), core.cards.collection().map { it.term })
            }
        }
    }

    @Test
    fun `WordwayDisplayLabels formats friendly offline pack labels and session duration consistently`() {
        val e2bTitle = WordwayDisplayLabels.offlinePackFriendlyTitleVi(ModelPackCatalog.CORE_OFFLINE_PACK_ID)
        val e4bTitle = WordwayDisplayLabels.offlinePackFriendlyTitleVi(ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID)
        val e2bSub = WordwayDisplayLabels.offlinePackFriendlySubtitleVi(ModelPackCatalog.CORE_OFFLINE_PACK_ID)
        val e4bSub = WordwayDisplayLabels.offlinePackFriendlySubtitleVi(ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID)

        assertFalse(e2bTitle.contains("Gemma", ignoreCase = true))
        assertFalse(e4bTitle.contains("Gemma", ignoreCase = true))
        assertFalse(e2bTitle.contains("E2B", ignoreCase = true))
        assertFalse(e4bTitle.contains("E4B", ignoreCase = true))
        assertTrue(e2bTitle.isNotBlank() && e4bTitle.isNotBlank() && e2bTitle != e4bTitle)
        assertTrue(e2bSub.isNotBlank() && e4bSub.isNotBlank())

        assertEquals("0:00", WordwayDisplayLabels.formatSessionDuration(-5))
        assertEquals("0:00", WordwayDisplayLabels.formatSessionDuration(0))
        assertEquals("0:45", WordwayDisplayLabels.formatSessionDuration(45))
        assertEquals("1:00", WordwayDisplayLabels.formatSessionDuration(60))
        assertEquals("2:05", WordwayDisplayLabels.formatSessionDuration(125))
    }
}
