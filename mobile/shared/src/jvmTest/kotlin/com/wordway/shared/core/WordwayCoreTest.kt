package com.wordway.shared.core

import com.wordway.shared.db.createInMemorySqlDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WordwayCoreTest {
    @Test
    fun initializesSingleVietnameseLearnerWithOfflineDefaultsAndPreservesAcrossRestart() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val initialTime = 1_765_000_000_000L
            val clock = FakeClock(utcMs = initialTime, tzOffsetMinutes = 420)

            val firstSession = WordwayCore(driver = it, clock = clock)
            val initialState = firstSession.state.value

            assertEquals(LanguageCode.VI, initialState.learner.nativeLanguage)
            assertEquals(ProcessingMode.OFFLINE, initialState.learner.processingMode)
            assertEquals(ProcessingMode.OFFLINE, initialState.recommendedProcessingMode)
            assertNull(initialState.learner.deviceTier)
            assertNull(initialState.learner.activeTrackId)
            assertNull(initialState.activeTrack)
            assertEquals(emptyList(), initialState.tracks)
            assertEquals(emptySet(), initialState.activeConsents)
            assertFalse(initialState.isCloudConsentActive)
            assertFalse(initialState.learner.autoSave)
            assertFalse(initialState.learner.batterySaver)
            assertFalse(initialState.learner.handsFree)
            assertEquals(initialTime, initialState.learner.createdAtUtcMs)
            assertEquals(initialTime, initialState.learner.updatedAtUtcMs)

            // Re-initializing WordwayCore against the same database must load the existing Learner,
            // never duplicate or overwrite createdAtUtcMs.
            clock.advanceHours(5)
            val restartedSession = WordwayCore(driver = it, clock = clock)
            val restartedState = restartedSession.state.value

            assertEquals(initialState.learner.id, restartedState.learner.id)
            assertEquals(initialTime, restartedState.learner.createdAtUtcMs)
            assertEquals(initialTime, restartedState.learner.updatedAtUtcMs)
            assertEquals(LanguageCode.VI, restartedState.learner.nativeLanguage)
            assertEquals(ProcessingMode.OFFLINE, restartedState.learner.processingMode)
        }
    }

    @Test
    fun createsTracksAcrossAllFiveV1TargetLanguagesAndPreventsDuplicates() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock()
            val core = WordwayCore(driver = it, clock = clock)

            val expectedLevels =
                listOf(
                    TargetLanguage.EN to Level.A1,
                    TargetLanguage.JA to Level.A2,
                    TargetLanguage.KO to Level.B1,
                    TargetLanguage.ZH to Level.B2,
                    TargetLanguage.FR to Level.C1,
                )

            expectedLevels.forEach { (target, level) ->
                clock.advanceMinutes(1)
                val created = core.createTrack(targetLanguage = target, level = level).getOrThrow()
                assertEquals(LanguageCode.VI, created.nativeLanguage)
                assertEquals(target, created.targetLanguage)
                assertEquals(level, created.level)
                assertEquals(WordwayCore.DEFAULT_DAILY_REVIEW_CAP, created.dailyReviewCap)
            }

            val allTracks = core.tracks()
            assertEquals(5, allTracks.size)
            assertEquals(
                listOf(
                    TargetLanguage.EN,
                    TargetLanguage.JA,
                    TargetLanguage.KO,
                    TargetLanguage.ZH,
                    TargetLanguage.FR,
                ),
                allTracks.map { track -> track.targetLanguage },
            )
            assertEquals(TargetLanguage.FR, core.activeTrack()?.targetLanguage)

            // Duplicate target language for same native language must fail cleanly without mutation.
            val duplicate = core.createTrack(targetLanguage = TargetLanguage.EN, level = Level.C1)
            assertEquals(CoreResult.Failure(CoreError.TrackAlreadyExists(TargetLanguage.EN)), duplicate)
            assertEquals(Level.A1, core.tracks().first { track -> track.targetLanguage == TargetLanguage.EN }.level)

            // Invalid dailyReviewCap must fail cleanly both on create and update.
            val invalidCapOnUpdate = core.updateTrackDailyReviewCap(allTracks.first().id, 0)
            assertEquals(CoreResult.Failure(CoreError.InvalidDailyReviewCap(0)), invalidCapOnUpdate)

            val missingTrackLevelUpdate = core.updateTrackLevel("missing-track-id", Level.C1)
            assertEquals(CoreResult.Failure(CoreError.TrackNotFound("missing-track-id")), missingTrackLevelUpdate)
        }
    }

    @Test
    fun rejectsNonPositiveDailyReviewCapWhenCreatingTrack() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val core = WordwayCore(driver = it, clock = FakeClock())
            val invalid =
                core.createTrack(
                    targetLanguage = TargetLanguage.EN,
                    level = Level.A1,
                    dailyReviewCap = -5,
                )
            assertEquals(CoreResult.Failure(CoreError.InvalidDailyReviewCap(-5)), invalid)
            assertEquals(emptyList(), core.tracks())
            assertNull(core.activeTrack())
        }
    }

    @Test
    fun isolatesTrackLevelAndConfigWhenSwitchingActiveTracks() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock()
            val core = WordwayCore(driver = it, clock = clock)

            val enTrack =
                core
                    .createTrack(
                        targetLanguage = TargetLanguage.EN,
                        level = Level.A2,
                        dailyReviewCap = 25,
                    ).getOrThrow()

            clock.advanceMinutes(10)
            val jaTrack =
                core
                    .createTrack(
                        targetLanguage = TargetLanguage.JA,
                        level = Level.A1,
                        dailyReviewCap = 15,
                        activate = false,
                    ).getOrThrow()

            // Creating JA with activate = false leaves EN active.
            assertEquals(enTrack.id, core.activeTrack()?.id)
            assertEquals(
                enTrack.id,
                core.state.value.activeTrack
                    ?.id,
            )

            // Updating EN must not leak into JA.
            clock.advanceMinutes(5)
            val updatedEn = core.updateTrackLevel(enTrack.id, Level.B2).getOrThrow()
            assertEquals(Level.B2, updatedEn.level)
            assertEquals(Level.B2, core.activeTrack()?.level)
            assertEquals(Level.A1, core.tracks().first { track -> track.id == jaTrack.id }.level)

            // Switching to JA isolates activeTrack state to JA.
            clock.advanceMinutes(5)
            val switchedToJa = core.switchActiveTrack(jaTrack.id).getOrThrow()
            assertEquals(jaTrack.id, switchedToJa.id)
            assertEquals(TargetLanguage.JA, core.activeTrack()?.targetLanguage)
            assertEquals(Level.A1, core.activeTrack()?.level)
            assertEquals(15, core.activeTrack()?.dailyReviewCap)

            // Switching to unknown track fails without altering current activeTrack.
            val missing = core.switchActiveTrack("missing-track-id")
            assertIs<CoreResult.Failure>(missing)
            assertEquals(CoreError.TrackNotFound("missing-track-id"), missing.error)
            assertEquals(jaTrack.id, core.activeTrack()?.id)

            // Updating non-active EN track's dailyReviewCap does not mutate active JA track.
            core.updateTrackDailyReviewCap(enTrack.id, 40).getOrThrow()
            assertEquals(15, core.activeTrack()?.dailyReviewCap)

            // Restarting WordwayCore against the same DB preserves active track and per-track isolation.
            val restarted = WordwayCore(driver = it, clock = clock)
            assertEquals(jaTrack.id, restarted.activeTrack()?.id)
            assertEquals(Level.A1, restarted.activeTrack()?.level)

            val switchedBackToEn = restarted.switchActiveTrack(enTrack.id).getOrThrow()
            assertNotNull(restarted.activeTrack())
            assertEquals(Level.B2, switchedBackToEn.level)
            assertEquals(40, switchedBackToEn.dailyReviewCap)
        }
    }

    @Test
    fun persistsDeviceTierAndRecommendsProcessingModeWithoutOverridingLearnerChoice() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock()
            val core = WordwayCore(driver = it, clock = clock)

            // Tier A recommends OFFLINE.
            val tierA = core.recordDeviceTier(DeviceTier.A)
            assertEquals(DeviceTier.A, tierA.deviceTier)
            assertEquals(ProcessingMode.OFFLINE, tierA.recommendedProcessingMode)
            assertEquals(ProcessingMode.OFFLINE, core.state.value.recommendedProcessingMode)
            assertEquals(ProcessingMode.OFFLINE, core.state.value.processingMode)

            // Tier B depends on offline latency/RAM benchmark (F-33).
            val tierBUnbenchmarked = core.recordDeviceTier(DeviceTier.B, offlineBenchmarkPassed = null)
            assertEquals(ProcessingMode.OFFLINE, tierBUnbenchmarked.recommendedProcessingMode)

            val tierBPassed = core.recordDeviceTier(DeviceTier.B, offlineBenchmarkPassed = true)
            assertEquals(ProcessingMode.OFFLINE, tierBPassed.recommendedProcessingMode)

            val tierBFailed = core.recordDeviceTier(DeviceTier.B, offlineBenchmarkPassed = false)
            assertEquals(ProcessingMode.CLOUD, tierBFailed.recommendedProcessingMode)
            // Recommendation never auto-enables Cloud.
            assertEquals(ProcessingMode.OFFLINE, tierBFailed.processingMode)

            // Tier C recommends CLOUD while keeping ProcessingMode strictly OFFLINE until learner opts in.
            clock.advanceMinutes(1)
            val tierC = core.recordDeviceTier(DeviceTier.C)
            assertEquals(DeviceTier.C, tierC.deviceTier)
            assertEquals(ProcessingMode.CLOUD, tierC.recommendedProcessingMode)
            assertEquals(ProcessingMode.CLOUD, core.state.value.recommendedProcessingMode)
            assertEquals(ProcessingMode.OFFLINE, tierC.processingMode)

            // DeviceTier and recommendation persist across restart.
            val restarted = WordwayCore(driver = it, clock = clock)
            assertEquals(DeviceTier.C, restarted.learner().deviceTier)
            assertEquals(ProcessingMode.CLOUD, restarted.state.value.recommendedProcessingMode)
            assertEquals(ProcessingMode.OFFLINE, restarted.learner().processingMode)
        }
    }

    @Test
    fun blocksCloudModeWithoutActiveCloudConsentAndRevertsToOfflineOnWithdrawal() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_765_100_000_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)

            // Even on DeviceTier C (which recommends CLOUD), switching without consent is blocked (AC-03.1).
            core.recordDeviceTier(DeviceTier.C)
            val blocked = core.setProcessingMode(ProcessingMode.CLOUD)
            assertEquals(CoreResult.Failure(CoreError.CloudConsentRequired), blocked)
            assertEquals(ProcessingMode.OFFLINE, core.state.value.processingMode)
            assertFalse(core.hasActiveConsent(ConsentType.CLOUD_PROCESSING))

            // Non-Cloud consents must not unlock Cloud ProcessingMode.
            core.recordConsent(ConsentType.ANONYMOUS_ANALYTICS, ConsentDecision.GRANTED, policyVersion = "v1.0")
            core.recordConsent(
                ConsentType.PRONUNCIATION_AUDIO_RETENTION,
                ConsentDecision.GRANTED,
                policyVersion = "v1.0",
            )
            core.recordConsent(ConsentType.ERROR_REPORT_ATTACHMENT, ConsentDecision.GRANTED, policyVersion = "v1.0")
            assertEquals(
                CoreResult.Failure(CoreError.CloudConsentRequired),
                core.setProcessingMode(ProcessingMode.CLOUD),
            )

            // Granting CLOUD_PROCESSING records an auditable entry and allows switching to CLOUD.
            clock.advanceMinutes(2)
            val grantTime = clock.utcMs
            val grantedRecord =
                core.recordConsent(
                    type = ConsentType.CLOUD_PROCESSING,
                    decision = ConsentDecision.GRANTED,
                    policyVersion = "v1.0-cloud",
                )
            assertEquals(ConsentType.CLOUD_PROCESSING, grantedRecord.type)
            assertEquals(ConsentDecision.GRANTED, grantedRecord.decision)
            assertEquals("v1.0-cloud", grantedRecord.policyVersion)
            assertEquals(grantTime, grantedRecord.recordedAtUtcMs)
            assertEquals(420, grantedRecord.recordedTzOffsetMinutes)
            assertTrue(core.hasActiveConsent(ConsentType.CLOUD_PROCESSING))
            assertTrue(core.state.value.isCloudConsentActive)

            val enabledCloud = core.setProcessingMode(ProcessingMode.CLOUD).getOrThrow()
            assertEquals(ProcessingMode.CLOUD, enabledCloud.processingMode)
            assertEquals(ProcessingMode.CLOUD, core.state.value.processingMode)

            // Learner can freely switch CLOUD -> OFFLINE -> CLOUD while CLOUD_PROCESSING consent stays active (F-38).
            assertEquals(
                ProcessingMode.OFFLINE,
                core.setProcessingMode(ProcessingMode.OFFLINE).getOrThrow().processingMode,
            )
            assertTrue(core.hasActiveConsent(ConsentType.CLOUD_PROCESSING))
            assertEquals(ProcessingMode.CLOUD, core.setProcessingMode(ProcessingMode.CLOUD).getOrThrow().processingMode)

            // Switching active Track preserves learner-wide ProcessingMode and activeConsents (F-38, EC-14).
            val enTrack = core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
            val jaTrack = core.createTrack(TargetLanguage.JA, Level.A1).getOrThrow()
            core.switchActiveTrack(enTrack.id).getOrThrow()
            assertEquals(enTrack.id, core.activeTrack()?.id)
            assertEquals(ProcessingMode.CLOUD, core.state.value.processingMode)
            core.switchActiveTrack(jaTrack.id).getOrThrow()
            assertEquals(ProcessingMode.CLOUD, core.state.value.processingMode)

            // Re-classifying to DeviceTier A updates recommendation but never overrides Learner's CLOUD choice.
            val tierAWhileCloud = core.recordDeviceTier(DeviceTier.A)
            assertEquals(ProcessingMode.OFFLINE, tierAWhileCloud.recommendedProcessingMode)
            assertEquals(ProcessingMode.CLOUD, tierAWhileCloud.processingMode)

            // Withdrawing non-Cloud consent does not affect CLOUD ProcessingMode.
            core.recordConsent(ConsentType.ANONYMOUS_ANALYTICS, ConsentDecision.WITHDRAWN)
            assertFalse(core.hasActiveConsent(ConsentType.ANONYMOUS_ANALYTICS))
            assertEquals(ProcessingMode.CLOUD, core.state.value.processingMode)

            // Withdrawing CLOUD_PROCESSING (even within the exact same millisecond) immediately reverts to OFFLINE
            // and preserves the append-only ledger history.
            val withdrawnRecord =
                core.recordConsent(
                    type = ConsentType.CLOUD_PROCESSING,
                    decision = ConsentDecision.WITHDRAWN,
                    policyVersion = "v1.0-cloud",
                )
            assertEquals(ConsentDecision.WITHDRAWN, withdrawnRecord.decision)
            assertFalse(core.hasActiveConsent(ConsentType.CLOUD_PROCESSING))
            assertFalse(core.state.value.isCloudConsentActive)
            assertEquals(ProcessingMode.OFFLINE, core.state.value.processingMode)

            // Attempting CLOUD again after withdrawal is blocked until re-granted.
            assertEquals(
                CoreResult.Failure(CoreError.CloudConsentRequired),
                core.setProcessingMode(ProcessingMode.CLOUD),
            )

            // Full append-only ledger survives restart.
            val restarted = WordwayCore(driver = it, clock = clock)
            val cloudHistory = restarted.consentHistory(ConsentType.CLOUD_PROCESSING)
            assertEquals(
                listOf(ConsentDecision.GRANTED, ConsentDecision.WITHDRAWN),
                cloudHistory.map { record -> record.decision },
            )
            assertEquals(6, restarted.consentHistory().size)
            assertEquals(ProcessingMode.OFFLINE, restarted.state.value.processingMode)
            assertEquals(
                setOf(
                    ConsentType.PRONUNCIATION_AUDIO_RETENTION,
                    ConsentType.ERROR_REPORT_ATTACHMENT,
                ),
                restarted.state.value.activeConsents,
            )

            // Re-granting CLOUD_PROCESSING allows switching back to CLOUD.
            clock.advanceMinutes(1)
            restarted.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
            val reEnabled = restarted.setProcessingMode(ProcessingMode.CLOUD).getOrThrow()
            assertEquals(ProcessingMode.CLOUD, reEnabled.processingMode)
        }
    }

    @Test
    fun updatesLearnerSettingsIndependentlyAndPersistsAcrossRestart() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock()
            val core = WordwayCore(driver = it, clock = clock)

            val afterBatterySaver = core.updateSettings(batterySaver = true)
            assertFalse(afterBatterySaver.autoSave)
            assertTrue(afterBatterySaver.batterySaver)
            assertFalse(afterBatterySaver.handsFree)

            clock.advanceMinutes(1)
            val afterAutoSaveAndHandsFree = core.updateSettings(autoSave = true, handsFree = true)
            assertTrue(afterAutoSaveAndHandsFree.autoSave)
            assertTrue(afterAutoSaveAndHandsFree.batterySaver)
            assertTrue(afterAutoSaveAndHandsFree.handsFree)

            val restarted = WordwayCore(driver = it, clock = clock)
            assertTrue(restarted.learner().autoSave)
            assertTrue(restarted.learner().batterySaver)
            assertTrue(restarted.learner().handsFree)
        }
    }

    @Test
    fun persistsThreeTierModelPackMetadataAndValidatesBounds() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock()
            val core = WordwayCore(driver = it, clock = clock)

            val corePack =
                core
                    .upsertModelPack(
                        id = "core-offline-v1",
                        tier = ModelPackTier.CORE_OFFLINE,
                        targetLanguage = null,
                        version = "1.0.0",
                        sizeBytes = 3_000_000_000L,
                        downloadedBytes = 1_200_000_000L,
                        checksumSha256 = "sha256-core",
                        status = ModelPackStatus.PAUSED,
                    ).getOrThrow()
            assertEquals(ModelPackStatus.PAUSED, corePack.status)
            assertEquals(1_200_000_000L, corePack.downloadedBytes)

            val jaPack =
                core
                    .upsertModelPack(
                        id = "lang-ja-v1",
                        tier = ModelPackTier.TARGET_LANGUAGE,
                        targetLanguage = TargetLanguage.JA,
                        version = "1.0.0",
                        sizeBytes = 150_000_000L,
                        downloadedBytes = 150_000_000L,
                        checksumSha256 = "sha256-ja",
                        status = ModelPackStatus.INSTALLED,
                    ).getOrThrow()
            assertEquals(TargetLanguage.JA, jaPack.targetLanguage)

            // Reject invalid download progress exceeding total size.
            val overflow =
                core.upsertModelPack(
                    id = "bad-pack",
                    tier = ModelPackTier.PRONUNCIATION_PAM,
                    targetLanguage = TargetLanguage.EN,
                    version = "0.1.0",
                    sizeBytes = 100L,
                    downloadedBytes = 101L,
                    checksumSha256 = "sha256-bad",
                    status = ModelPackStatus.DOWNLOADING,
                )
            assertIs<CoreResult.Failure>(overflow)
            assertIs<CoreError.InvalidModelPack>(overflow.error)

            // Reject TARGET_LANGUAGE pack missing targetLanguage.
            val missingTarget =
                core.upsertModelPack(
                    id = "bad-target-pack",
                    tier = ModelPackTier.TARGET_LANGUAGE,
                    targetLanguage = null,
                    version = "1.0.0",
                    sizeBytes = 100L,
                    downloadedBytes = 0L,
                    checksumSha256 = "sha256-bad",
                    status = ModelPackStatus.NOT_DOWNLOADED,
                )
            assertIs<CoreResult.Failure>(missingTarget)
            assertIs<CoreError.InvalidModelPack>(missingTarget.error)

            // Resume & complete download of corePack, then verify across restart.
            clock.advanceMinutes(10)
            core
                .upsertModelPack(
                    id = "core-offline-v1",
                    tier = ModelPackTier.CORE_OFFLINE,
                    targetLanguage = null,
                    version = "1.0.0",
                    sizeBytes = 3_000_000_000L,
                    downloadedBytes = 3_000_000_000L,
                    checksumSha256 = "sha256-core",
                    status = ModelPackStatus.INSTALLED,
                ).getOrThrow()

            val restarted = WordwayCore(driver = it, clock = clock)
            assertEquals(2, restarted.modelPacks().size)
            val persistedCore = restarted.modelPacks().first { pack -> pack.id == "core-offline-v1" }
            assertEquals(ModelPackStatus.INSTALLED, persistedCore.status)
            assertEquals(3_000_000_000L, persistedCore.downloadedBytes)

            restarted.deleteModelPack("lang-ja-v1")
            assertEquals(listOf("core-offline-v1"), restarted.modelPacks().map { pack -> pack.id })
        }
    }
}
