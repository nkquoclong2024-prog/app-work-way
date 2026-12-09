package com.wordway.shared.core

import com.wordway.shared.core.packs.DeviceCapabilities
import com.wordway.shared.core.packs.DeviceLimitation
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.NetworkPolicy
import com.wordway.shared.core.packs.PackPauseOutcome
import com.wordway.shared.core.packs.PackRemoveOutcome
import com.wordway.shared.core.packs.PlatformOs
import com.wordway.shared.db.createInMemorySqlDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class WordwayModelPacksAndDeviceTest {
    @Test
    fun f32AndF33ClassifyAndroidAndIosSeparatelyAndPersistTierToUiState() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_400_000_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)

            // Android flagship (8 GB RAM, NPU, 12 GB free) -> Tier A / OFFLINE.
            val androidFlagship =
                core.learner.assessDevice(
                    DeviceCapabilities(
                        os = PlatformOs.ANDROID,
                        totalRamMb = 8192,
                        availableMemoryMb = 4096,
                        freeStorageMb = 12_288L,
                        hasNpuOrNeuralEngine = true,
                        osMajorVersion = 35,
                    ),
                )
            assertEquals(DeviceTier.A, androidFlagship.tier)
            assertEquals(ProcessingMode.OFFLINE, androidFlagship.recommendedProcessingMode)
            assertTrue(androidFlagship.canRunOffline)
            assertTrue(androidFlagship.limitations.isEmpty())
            assertEquals(DeviceTier.A, core.learner.state.value.deviceTier)
            assertEquals(androidFlagship, core.learner.state.value.deviceAssessment)

            // Android mid-range (6 GB RAM) failing latency benchmark -> Tier B / CLOUD recommendation.
            val androidSlowMid =
                core.learner.assessDevice(
                    DeviceCapabilities(
                        os = PlatformOs.ANDROID,
                        totalRamMb = 6144,
                        availableMemoryMb = 2800,
                        freeStorageMb = 8192L,
                        hasNpuOrNeuralEngine = false,
                        osMajorVersion = 33,
                        benchmarkLatencyMs = 5200L,
                    ),
                )
            assertEquals(DeviceTier.B, androidSlowMid.tier)
            assertEquals(ProcessingMode.CLOUD, androidSlowMid.recommendedProcessingMode)
            assertFalse(androidSlowMid.canRunOffline)
            assertTrue(DeviceLimitation.BENCHMARK_LATENCY_HIGH in androidSlowMid.limitations)
            assertEquals(ProcessingMode.CLOUD, core.learner.state.value.recommendedProcessingMode)

            // iOS 6 GB phone with tight Jetsam ceiling (< 2400 MB) -> Tier C / CLOUD with Jetsam limitation.
            val iosTightJetsam =
                core.learner.assessDevice(
                    DeviceCapabilities(
                        os = PlatformOs.IOS,
                        totalRamMb = 6144,
                        availableMemoryMb = 1900,
                        freeStorageMb = 10_000L,
                        hasNpuOrNeuralEngine = true,
                        osMajorVersion = 18,
                    ),
                )
            assertEquals(DeviceTier.C, iosTightJetsam.tier)
            assertEquals(ProcessingMode.CLOUD, iosTightJetsam.recommendedProcessingMode)
            assertFalse(iosTightJetsam.canRunOffline)
            assertTrue(DeviceLimitation.INSUFFICIENT_JETSAM_HEADROOM in iosTightJetsam.limitations)

            // iOS 8 GB phone with ample Jetsam headroom (>= 3200 MB) -> Tier A / OFFLINE.
            val iosPro =
                core.learner.assessDevice(
                    DeviceCapabilities(
                        os = PlatformOs.IOS,
                        totalRamMb = 8192,
                        availableMemoryMb = 3600,
                        freeStorageMb = 20_000L,
                        hasNpuOrNeuralEngine = true,
                        osMajorVersion = 18,
                    ),
                )
            assertEquals(DeviceTier.A, iosPro.tier)
            assertEquals(ProcessingMode.OFFLINE, iosPro.recommendedProcessingMode)
            assertTrue(iosPro.canRunOffline)

            // Low-storage device cannot run Offline even with 12 GB RAM (F-28).
            val lowStorage =
                core.learner.assessDevice(
                    DeviceCapabilities(
                        os = PlatformOs.ANDROID,
                        totalRamMb = 12_288,
                        availableMemoryMb = 6000,
                        freeStorageMb = 1500L,
                        hasNpuOrNeuralEngine = true,
                        osMajorVersion = 35,
                    ),
                )
            assertEquals(DeviceTier.C, lowStorage.tier)
            assertTrue(DeviceLimitation.INSUFFICIENT_STORAGE in lowStorage.limitations)

            core.close()
        }
    }

    @Test
    fun f27ThreeTierModelPackLifecycleSupportsWifiGuardStorageGuardPauseResumeChecksumAndRemoval() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_400_000_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)

            val coreDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_PACK_ID))
            val jaPackId = ModelPackCatalog.targetLanguagePackId(TargetLanguage.JA)
            val jaDesc = requireNotNull(ModelPackCatalog.descriptorFor(jaPackId))
            val pamDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.PRONUNCIATION_PAM_EN_PACK_ID))

            assertEquals(11, core.modelPacks.catalog().size)
            assertFalse(core.modelPacks.isOfflineCoreReady())
            assertFalse(core.modelPacks.isTargetLanguagePackReady(TargetLanguage.EN))
            assertFalse(core.modelPacks.isPronunciationPamReady())

            // 1. Cellular download rejected unless learner explicitly allows cellular (F-27 Wi-Fi priority).
            val wifiBlocked =
                assertIs<ModelPackMutationOutcome.Failed>(
                    core.modelPacks.startDownload(
                        packId = coreDesc.id,
                        freeStorageBytes = 10L * 1024 * 1024 * 1024,
                        networkPolicy = NetworkPolicy(isOnWifi = false, allowCellularDownload = false),
                    ),
                )
            assertIs<CoreError.WifiRequiredForModelPack>(wifiBlocked.error)
            assertTrue(wifiBlocked.messageVi.isNotBlank())

            // 2. Insufficient storage rejected before writing download state.
            val noSpace =
                assertIs<ModelPackMutationOutcome.Failed>(
                    core.modelPacks.startDownload(
                        packId = coreDesc.id,
                        freeStorageBytes = 512L * 1024 * 1024,
                        networkPolicy = NetworkPolicy(isOnWifi = true),
                    ),
                )
            assertIs<CoreError.InsufficientStorageForModelPack>(noSpace.error)

            // 3. Start download on Wi-Fi, report progress, pause, and resume preserving downloadedBytes.
            val started =
                assertIs<ModelPackMutationOutcome.Succeeded>(
                    core.modelPacks.startDownload(
                        packId = coreDesc.id,
                        freeStorageBytes = 10L * 1024 * 1024 * 1024,
                    ),
                ).pack
            assertEquals(ModelPackStatus.DOWNLOADING, started.status)
            assertEquals(0L, started.downloadedBytes)

            val halfBytes = coreDesc.sizeBytes / 2
            assertIs<ModelPackMutationOutcome.Succeeded>(
                core.modelPacks.updateDownloadProgress(coreDesc.id, halfBytes),
            )
            val paused =
                assertIs<PackPauseOutcome.Paused>(
                    core.modelPacks.pauseDownload(coreDesc.id),
                )
            assertEquals(halfBytes, paused.downloadedBytes)
            assertEquals(
                ModelPackStatus.PAUSED,
                core.modelPacks
                    .packs()
                    .first { it.id == coreDesc.id }
                    .status,
            )

            // Resuming with remaining bytes available succeeds and keeps progress.
            val resumed =
                assertIs<ModelPackMutationOutcome.Succeeded>(
                    core.modelPacks.startDownload(
                        packId = coreDesc.id,
                        freeStorageBytes = coreDesc.sizeBytes - halfBytes,
                        networkPolicy = NetworkPolicy(isOnWifi = false, allowCellularDownload = true),
                    ),
                ).pack
            assertEquals(ModelPackStatus.DOWNLOADING, resumed.status)
            assertEquals(halfBytes, resumed.downloadedBytes)

            // 4. Checksum mismatch marks FAILED and rejects installation.
            val badChecksum =
                assertIs<ModelPackMutationOutcome.Failed>(
                    core.modelPacks.completeDownload(coreDesc.id, "sha256-corrupted"),
                )
            assertIs<CoreError.ModelPackChecksumMismatch>(badChecksum.error)
            assertFalse(core.modelPacks.isOfflineCoreReady())

            // 5. Valid checksum installs CORE_OFFLINE -> unlocks both Offline Core and bundled EN target pack.
            val installedCore =
                assertIs<ModelPackMutationOutcome.Succeeded>(
                    core.modelPacks.completeDownload(coreDesc.id, coreDesc.checksumSha256),
                ).pack
            assertEquals(ModelPackStatus.INSTALLED, installedCore.status)
            assertEquals(coreDesc.sizeBytes, installedCore.downloadedBytes)
            assertTrue(core.modelPacks.isOfflineCoreReady())
            assertTrue(core.modelPacks.state.value.isOfflineCoreReady)
            assertTrue(core.ask.state.value.isOfflineCoreReady)
            assertTrue(core.modelPacks.isTargetLanguagePackReady(TargetLanguage.EN))
            assertFalse(core.modelPacks.isTargetLanguagePackReady(TargetLanguage.JA))

            // 6. Install Tier-2 JA pack and Tier-3 PAM pack independently.
            assertIs<ModelPackMutationOutcome.Succeeded>(
                core.modelPacks.startDownload(jaDesc.id, 1024L * 1024 * 1024),
            )
            assertIs<ModelPackMutationOutcome.Succeeded>(
                core.modelPacks.completeDownload(jaDesc.id, jaDesc.checksumSha256),
            )
            assertTrue(core.modelPacks.isTargetLanguagePackReady(TargetLanguage.JA))

            assertIs<ModelPackMutationOutcome.Succeeded>(
                core.modelPacks.startDownload(pamDesc.id, 1024L * 1024 * 1024),
            )
            assertIs<ModelPackMutationOutcome.Succeeded>(
                core.modelPacks.completeDownload(pamDesc.id, pamDesc.checksumSha256),
            )
            assertTrue(core.modelPacks.isPronunciationPamReady())

            // 7. Removing CORE_OFFLINE returns catalog entry to NOT_DOWNLOADED.
            assertIs<PackRemoveOutcome.Removed>(core.modelPacks.removePack(coreDesc.id))
            assertFalse(core.modelPacks.isOfflineCoreReady())
            val coreCatalogEntry =
                core.modelPacks.state.value.catalog
                    .first { it.descriptor.id == coreDesc.id }
            assertEquals(ModelPackStatus.NOT_DOWNLOADED, coreCatalogEntry.status)

            core.close()
        }
    }
}
