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
    private fun TrackMutationOutcome.requireTrack(): Track = assertIs<TrackMutationOutcome.Succeeded>(this).track

    private fun LearnerMutationOutcome.requireLearner(): Learner =
        assertIs<LearnerMutationOutcome.Succeeded>(this).learner

    private fun ModelPackMutationOutcome.requirePack(): ModelPack =
        assertIs<ModelPackMutationOutcome.Succeeded>(this).pack

    @Test
    fun initializesSingleVietnameseLearnerWithOfflineDefaultsAndPreservesAcrossRestart() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val initialTime = 1_765_000_000_000L
            val clock = FakeClock(utcMs = initialTime, tzOffsetMinutes = 420)

            val initialState =
                WordwayCore(driver = it, clock = clock).use { firstSession ->
                    firstSession.learner.state.value
                }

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
            WordwayCore(driver = it, clock = clock).use { restartedSession ->
                val restartedState = restartedSession.learner.state.value

                assertEquals(initialState.learner.id, restartedState.learner.id)
                assertEquals(initialTime, restartedState.learner.createdAtUtcMs)
                assertEquals(initialTime, restartedState.learner.updatedAtUtcMs)
                assertEquals(LanguageCode.VI, restartedState.learner.nativeLanguage)
                assertEquals(ProcessingMode.OFFLINE, restartedState.learner.processingMode)
            }
        }
    }

    @Test
    fun createsTracksAcrossAllFiveV1TargetLanguagesAndPreventsDuplicates() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock()
            WordwayCore(driver = it, clock = clock).use { core ->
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
                    val created = core.learner.createTrack(targetLanguage = target, level = level).requireTrack()
                    assertEquals(LanguageCode.VI, created.nativeLanguage)
                    assertEquals(target, created.targetLanguage)
                    assertEquals(level, created.level)
                    assertEquals(WordwayCore.DEFAULT_DAILY_REVIEW_CAP, created.dailyReviewCap)
                }

                val allTracks = core.learner.tracks()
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
                assertEquals(TargetLanguage.FR, core.learner.activeTrack()?.targetLanguage)

                // Duplicate target language for same native language must fail cleanly without mutation.
                val duplicate = core.learner.createTrack(targetLanguage = TargetLanguage.EN, level = Level.C1)
                assertEquals(
                    CoreError.TrackAlreadyExists(TargetLanguage.EN),
                    assertIs<TrackMutationOutcome.Failed>(duplicate).error,
                )
                assertEquals(
                    Level.A1,
                    core.learner
                        .tracks()
                        .first { track -> track.targetLanguage == TargetLanguage.EN }
                        .level,
                )

                // Invalid dailyReviewCap must fail cleanly both on create and update.
                val invalidCapOnUpdate = core.learner.updateTrackDailyReviewCap(allTracks.first().id, 0)
                assertEquals(
                    CoreError.InvalidDailyReviewCap(0),
                    assertIs<TrackMutationOutcome.Failed>(invalidCapOnUpdate).error,
                )

                val missingTrackLevelUpdate = core.learner.updateTrackLevel("missing-track-id", Level.C1)
                assertEquals(
                    CoreError.TrackNotFound("missing-track-id"),
                    assertIs<TrackMutationOutcome.Failed>(missingTrackLevelUpdate).error,
                )
            }
        }
    }

    @Test
    fun rejectsNonPositiveDailyReviewCapWhenCreatingTrack() {
        val driver = createInMemorySqlDriver()
        driver.use {
            WordwayCore(driver = it, clock = FakeClock()).use { core ->
                val invalid =
                    core.learner.createTrack(
                        targetLanguage = TargetLanguage.EN,
                        level = Level.A1,
                        dailyReviewCap = -5,
                    )
                assertEquals(
                    CoreError.InvalidDailyReviewCap(-5),
                    assertIs<TrackMutationOutcome.Failed>(invalid).error,
                )
                assertEquals(emptyList(), core.learner.tracks())
                assertNull(core.learner.activeTrack())
            }
        }
    }

    @Test
    fun isolatesTrackLevelAndConfigWhenSwitchingActiveTracks() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock()
            val (enTrack, jaTrack) =
                WordwayCore(driver = it, clock = clock).use { core ->
                    val en =
                        core.learner
                            .createTrack(
                                targetLanguage = TargetLanguage.EN,
                                level = Level.A2,
                                dailyReviewCap = 25,
                            ).requireTrack()

                    clock.advanceMinutes(10)
                    val ja =
                        core.learner
                            .createTrack(
                                targetLanguage = TargetLanguage.JA,
                                level = Level.A1,
                                dailyReviewCap = 15,
                                activate = false,
                            ).requireTrack()

                    // Creating JA with activate = false leaves EN active.
                    assertEquals(en.id, core.learner.activeTrack()?.id)
                    assertEquals(
                        en.id,
                        core.learner.state.value.activeTrack
                            ?.id,
                    )

                    // Updating EN must not leak into JA.
                    clock.advanceMinutes(5)
                    val updatedEn = core.learner.updateTrackLevel(en.id, Level.B2).requireTrack()
                    assertEquals(Level.B2, updatedEn.level)
                    assertEquals(Level.B2, core.learner.activeTrack()?.level)
                    assertEquals(
                        Level.A1,
                        core.learner
                            .tracks()
                            .first { track -> track.id == ja.id }
                            .level,
                    )

                    // Switching to JA isolates activeTrack state to JA.
                    clock.advanceMinutes(5)
                    val switchedToJa = core.learner.switchActiveTrack(ja.id).requireTrack()
                    assertEquals(ja.id, switchedToJa.id)
                    assertEquals(TargetLanguage.JA, core.learner.activeTrack()?.targetLanguage)
                    assertEquals(Level.A1, core.learner.activeTrack()?.level)
                    assertEquals(15, core.learner.activeTrack()?.dailyReviewCap)

                    // Switching to unknown track fails without altering current activeTrack.
                    val missing = core.learner.switchActiveTrack("missing-track-id")
                    assertIs<TrackMutationOutcome.Failed>(missing)
                    assertEquals(CoreError.TrackNotFound("missing-track-id"), missing.error)
                    assertEquals(ja.id, core.learner.activeTrack()?.id)

                    // Updating non-active EN track's dailyReviewCap does not mutate active JA track.
                    core.learner.updateTrackDailyReviewCap(en.id, 40).requireTrack()
                    assertEquals(15, core.learner.activeTrack()?.dailyReviewCap)
                    en to ja
                }

            // Restarting WordwayCore against the same DB preserves active track and per-track isolation.
            WordwayCore(driver = it, clock = clock).use { restarted ->
                assertEquals(jaTrack.id, restarted.learner.activeTrack()?.id)
                assertEquals(Level.A1, restarted.learner.activeTrack()?.level)

                val switchedBackToEn = restarted.learner.switchActiveTrack(enTrack.id).requireTrack()
                assertNotNull(restarted.learner.activeTrack())
                assertEquals(Level.B2, switchedBackToEn.level)
                assertEquals(40, switchedBackToEn.dailyReviewCap)
            }
        }
    }

    @Test
    fun persistsDeviceTierAndRecommendsProcessingModeWithoutOverridingLearnerChoice() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock()
            WordwayCore(driver = it, clock = clock).use { core ->
                // Tier A recommends OFFLINE.
                val tierA = core.learner.recordDeviceTier(DeviceTier.A)
                assertEquals(DeviceTier.A, tierA.deviceTier)
                assertEquals(ProcessingMode.OFFLINE, tierA.recommendedProcessingMode)
                assertEquals(ProcessingMode.OFFLINE, core.learner.state.value.recommendedProcessingMode)
                assertEquals(ProcessingMode.OFFLINE, core.learner.state.value.processingMode)

                // Tier B depends on offline latency/RAM benchmark (F-33).
                val tierBUnbenchmarked = core.learner.recordDeviceTier(DeviceTier.B, offlineBenchmarkPassed = null)
                assertEquals(ProcessingMode.OFFLINE, tierBUnbenchmarked.recommendedProcessingMode)

                val tierBPassed = core.learner.recordDeviceTier(DeviceTier.B, offlineBenchmarkPassed = true)
                assertEquals(ProcessingMode.OFFLINE, tierBPassed.recommendedProcessingMode)

                val tierBFailed = core.learner.recordDeviceTier(DeviceTier.B, offlineBenchmarkPassed = false)
                assertEquals(ProcessingMode.CLOUD, tierBFailed.recommendedProcessingMode)
                // Recommendation never auto-enables Cloud.
                assertEquals(ProcessingMode.OFFLINE, tierBFailed.processingMode)

                // Tier C recommends CLOUD while keeping ProcessingMode strictly OFFLINE until learner opts in.
                clock.advanceMinutes(1)
                val tierC = core.learner.recordDeviceTier(DeviceTier.C)
                assertEquals(DeviceTier.C, tierC.deviceTier)
                assertEquals(ProcessingMode.CLOUD, tierC.recommendedProcessingMode)
                assertEquals(ProcessingMode.CLOUD, core.learner.state.value.recommendedProcessingMode)
                assertEquals(ProcessingMode.OFFLINE, tierC.processingMode)
            }

            // DeviceTier and recommendation persist across restart.
            WordwayCore(driver = it, clock = clock).use { restarted ->
                assertEquals(DeviceTier.C, restarted.learner.current().deviceTier)
                assertEquals(ProcessingMode.CLOUD, restarted.learner.state.value.recommendedProcessingMode)
                assertEquals(ProcessingMode.OFFLINE, restarted.learner.current().processingMode)
            }
        }
    }

    @Test
    fun blocksCloudModeWithoutActiveCloudConsentAndRevertsToOfflineOnWithdrawal() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_765_100_000_000L, tzOffsetMinutes = 420)
            WordwayCore(driver = it, clock = clock).use { core ->
                // Even on DeviceTier C (which recommends CLOUD), switching without consent is blocked (AC-03.1).
                core.learner.recordDeviceTier(DeviceTier.C)
                val blocked = core.learner.setProcessingMode(ProcessingMode.CLOUD)
                assertEquals(
                    CoreError.CloudConsentRequired,
                    assertIs<LearnerMutationOutcome.Failed>(blocked).error,
                )
                assertEquals(ProcessingMode.OFFLINE, core.learner.state.value.processingMode)
                assertFalse(core.learner.hasActiveConsent(ConsentType.CLOUD_PROCESSING))

                // Non-Cloud consents must not unlock Cloud ProcessingMode.
                core.learner.recordConsent(
                    ConsentType.ANONYMOUS_ANALYTICS,
                    ConsentDecision.GRANTED,
                    policyVersion = "v1.0",
                )
                core.learner.recordConsent(
                    ConsentType.PRONUNCIATION_AUDIO_RETENTION,
                    ConsentDecision.GRANTED,
                    policyVersion = "v1.0",
                )
                core.learner.recordConsent(
                    ConsentType.ERROR_REPORT_ATTACHMENT,
                    ConsentDecision.GRANTED,
                    policyVersion = "v1.0",
                )
                assertEquals(
                    CoreError.CloudConsentRequired,
                    assertIs<LearnerMutationOutcome.Failed>(
                        core.learner.setProcessingMode(ProcessingMode.CLOUD),
                    ).error,
                )

                // Granting CLOUD_PROCESSING records an auditable entry and allows switching to CLOUD.
                clock.advanceMinutes(2)
                val grantTime = clock.utcMs
                val grantedRecord =
                    core.learner.recordConsent(
                        type = ConsentType.CLOUD_PROCESSING,
                        decision = ConsentDecision.GRANTED,
                        policyVersion = "v1.0-cloud",
                    )
                assertEquals(ConsentType.CLOUD_PROCESSING, grantedRecord.type)
                assertEquals(ConsentDecision.GRANTED, grantedRecord.decision)
                assertEquals("v1.0-cloud", grantedRecord.policyVersion)
                assertEquals(grantTime, grantedRecord.recordedAtUtcMs)
                assertEquals(420, grantedRecord.recordedTzOffsetMinutes)
                assertTrue(core.learner.hasActiveConsent(ConsentType.CLOUD_PROCESSING))
                assertTrue(core.learner.state.value.isCloudConsentActive)

                val enabledCloud = core.learner.setProcessingMode(ProcessingMode.CLOUD).requireLearner()
                assertEquals(ProcessingMode.CLOUD, enabledCloud.processingMode)
                assertEquals(ProcessingMode.CLOUD, core.learner.state.value.processingMode)

                // Learner can freely switch CLOUD -> OFFLINE -> CLOUD while CLOUD_PROCESSING consent stays active (F-38).
                assertEquals(
                    ProcessingMode.OFFLINE,
                    core.learner
                        .setProcessingMode(ProcessingMode.OFFLINE)
                        .requireLearner()
                        .processingMode,
                )
                assertTrue(core.learner.hasActiveConsent(ConsentType.CLOUD_PROCESSING))
                assertEquals(
                    ProcessingMode.CLOUD,
                    core.learner
                        .setProcessingMode(ProcessingMode.CLOUD)
                        .requireLearner()
                        .processingMode,
                )

                // Switching active Track preserves learner-wide ProcessingMode and activeConsents (F-38, EC-14).
                val enTrack = core.learner.createTrack(TargetLanguage.EN, Level.A2).requireTrack()
                val jaTrack = core.learner.createTrack(TargetLanguage.JA, Level.A1).requireTrack()
                core.learner.switchActiveTrack(enTrack.id).requireTrack()
                assertEquals(enTrack.id, core.learner.activeTrack()?.id)
                assertEquals(ProcessingMode.CLOUD, core.learner.state.value.processingMode)
                core.learner.switchActiveTrack(jaTrack.id).requireTrack()
                assertEquals(ProcessingMode.CLOUD, core.learner.state.value.processingMode)

                // Re-classifying to DeviceTier A updates recommendation but never overrides Learner's CLOUD choice.
                val tierAWhileCloud = core.learner.recordDeviceTier(DeviceTier.A)
                assertEquals(ProcessingMode.OFFLINE, tierAWhileCloud.recommendedProcessingMode)
                assertEquals(ProcessingMode.CLOUD, tierAWhileCloud.processingMode)

                // Withdrawing non-Cloud consent does not affect CLOUD ProcessingMode.
                core.learner.recordConsent(ConsentType.ANONYMOUS_ANALYTICS, ConsentDecision.WITHDRAWN)
                assertFalse(core.learner.hasActiveConsent(ConsentType.ANONYMOUS_ANALYTICS))
                assertEquals(ProcessingMode.CLOUD, core.learner.state.value.processingMode)

                // Withdrawing CLOUD_PROCESSING (even within the exact same millisecond) immediately reverts to OFFLINE
                // and preserves the append-only ledger history.
                val withdrawnRecord =
                    core.learner.recordConsent(
                        type = ConsentType.CLOUD_PROCESSING,
                        decision = ConsentDecision.WITHDRAWN,
                        policyVersion = "v1.0-cloud",
                    )
                assertEquals(ConsentDecision.WITHDRAWN, withdrawnRecord.decision)
                assertFalse(core.learner.hasActiveConsent(ConsentType.CLOUD_PROCESSING))
                assertFalse(core.learner.state.value.isCloudConsentActive)
                assertEquals(ProcessingMode.OFFLINE, core.learner.state.value.processingMode)

                // Attempting CLOUD again after withdrawal is blocked until re-granted.
                assertEquals(
                    CoreError.CloudConsentRequired,
                    assertIs<LearnerMutationOutcome.Failed>(
                        core.learner.setProcessingMode(ProcessingMode.CLOUD),
                    ).error,
                )
            }

            // Full append-only ledger survives restart.
            WordwayCore(driver = it, clock = clock).use { restarted ->
                val cloudHistory = restarted.learner.consentHistory(ConsentType.CLOUD_PROCESSING)
                assertEquals(
                    listOf(ConsentDecision.GRANTED, ConsentDecision.WITHDRAWN),
                    cloudHistory.map { record -> record.decision },
                )
                assertEquals(6, restarted.learner.consentHistory().size)
                assertEquals(ProcessingMode.OFFLINE, restarted.learner.state.value.processingMode)
                assertEquals(
                    setOf(
                        ConsentType.PRONUNCIATION_AUDIO_RETENTION,
                        ConsentType.ERROR_REPORT_ATTACHMENT,
                    ),
                    restarted.learner.state.value.activeConsents,
                )

                // Re-granting CLOUD_PROCESSING allows switching back to CLOUD.
                clock.advanceMinutes(1)
                restarted.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                val reEnabled = restarted.learner.setProcessingMode(ProcessingMode.CLOUD).requireLearner()
                assertEquals(ProcessingMode.CLOUD, reEnabled.processingMode)
            }
        }
    }

    @Test
    fun updatesLearnerSettingsIndependentlyAndPersistsAcrossRestart() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock()
            WordwayCore(driver = it, clock = clock).use { core ->
                val afterBatterySaver = core.learner.setBatterySaver(true)
                assertFalse(afterBatterySaver.autoSave)
                assertTrue(afterBatterySaver.batterySaver)
                assertFalse(afterBatterySaver.handsFree)

                clock.advanceMinutes(1)
                core.learner.setAutoSave(true)
                val afterAutoSaveAndHandsFree = core.learner.setHandsFree(true)
                assertTrue(afterAutoSaveAndHandsFree.autoSave)
                assertTrue(afterAutoSaveAndHandsFree.batterySaver)
                assertTrue(afterAutoSaveAndHandsFree.handsFree)
            }

            WordwayCore(driver = it, clock = clock).use { restarted ->
                assertTrue(restarted.learner.current().autoSave)
                assertTrue(restarted.learner.current().batterySaver)
                assertTrue(restarted.learner.current().handsFree)
            }
        }
    }

    @Test
    fun persistsThreeTierModelPackMetadataAndValidatesBounds() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock()
            val bigFreeBytes = 10L * 1024L * 1024L * 1024L
            val coreDesc =
                requireNotNull(
                    com.wordway.shared.core.packs.ModelPackCatalog
                        .descriptorFor(com.wordway.shared.core.packs.ModelPackCatalog.CORE_OFFLINE_PACK_ID),
                )
            val jaDesc =
                requireNotNull(
                    com.wordway.shared.core.packs.ModelPackCatalog.descriptorFor(
                        com.wordway.shared.core.packs.ModelPackCatalog
                            .targetLanguagePackId(TargetLanguage.JA),
                    ),
                )

            WordwayCore(driver = it, clock = clock).use { core ->
                core.modelPacks.startDownload(coreDesc.id, bigFreeBytes).requirePack()
                core.modelPacks.updateDownloadProgress(coreDesc.id, 1_200_000_000L).requirePack()
                val paused =
                    assertIs<com.wordway.shared.core.packs.PackPauseOutcome.Paused>(
                        core.modelPacks.pauseDownload(coreDesc.id),
                    )
                assertEquals(1_200_000_000L, paused.downloadedBytes)

                core.modelPacks.startDownload(jaDesc.id, bigFreeBytes).requirePack()
                val jaPack = core.modelPacks.completeDownload(jaDesc.id, jaDesc.checksumSha256).requirePack()
                assertEquals(TargetLanguage.JA, jaPack.targetLanguage)
                assertEquals(ModelPackStatus.INSTALLED, jaPack.status)

                // Reject invalid download progress exceeding pack total size.
                val overflow = core.modelPacks.updateDownloadProgress(coreDesc.id, coreDesc.sizeBytes + 1L)
                assertIs<ModelPackMutationOutcome.Failed>(overflow)
                assertIs<CoreError.InvalidModelPack>(overflow.error)

                // Reject unknown pack downloads.
                val unknown = core.modelPacks.startDownload("unknown-pack-id", bigFreeBytes)
                assertIs<ModelPackMutationOutcome.Failed>(unknown)
                assertIs<CoreError.ModelPackNotFound>(unknown.error)

                // Resume & complete download of corePack, then verify across restart.
                clock.advanceMinutes(10)
                core.modelPacks.startDownload(coreDesc.id, bigFreeBytes).requirePack()
                core.modelPacks.completeDownload(coreDesc.id, coreDesc.checksumSha256).requirePack()
            }

            WordwayCore(driver = it, clock = clock).use { restarted ->
                assertEquals(2, restarted.modelPacks.packs().size)
                val persistedCore = restarted.modelPacks.packs().first { pack -> pack.id == coreDesc.id }
                assertEquals(ModelPackStatus.INSTALLED, persistedCore.status)
                assertEquals(coreDesc.sizeBytes, persistedCore.downloadedBytes)

                assertIs<com.wordway.shared.core.packs.PackRemoveOutcome.Removed>(
                    restarted.modelPacks.removePack(jaDesc.id),
                )
                assertEquals(listOf(coreDesc.id), restarted.modelPacks.packs().map { pack -> pack.id })
            }
        }
    }
}
