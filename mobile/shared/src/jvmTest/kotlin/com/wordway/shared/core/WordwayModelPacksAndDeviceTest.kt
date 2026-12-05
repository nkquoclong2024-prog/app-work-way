package com.wordway.shared.core

import com.wordway.shared.core.packs.DeviceCapabilities
import com.wordway.shared.core.packs.DeviceLimitation
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.NetworkPolicy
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
            val vm = WordwayViewModel(core)

            // Android flagship (8 GB RAM, NPU, 12 GB free) -> Tier A / OFFLINE.
            val androidFlagship =
                vm.assessDevice(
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
            assertEquals(DeviceTier.A, vm.uiState.value.deviceTier)
            assertEquals(androidFlagship, vm.uiState.value.deviceAssessment)

            // Android mid-range (6 GB RAM) failing latency benchmark -> Tier B / CLOUD recommendation.
            val androidSlowMid =
                vm.assessDevice(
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
            assertEquals(ProcessingMode.CLOUD, vm.uiState.value.recommendedProcessingMode)

            // iOS 6 GB phone with tight Jetsam ceiling (< 2400 MB) -> Tier C / CLOUD with Jetsam limitation.
            val iosTightJetsam =
                vm.assessDevice(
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
                vm.assessDevice(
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
                vm.assessDevice(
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

            vm.close()
        }
    }

    @Test
    fun f27ThreeTierModelPackLifecycleSupportsWifiGuardStorageGuardPauseResumeChecksumAndRemoval() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_400_000_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            val vm = WordwayViewModel(core)

            val coreDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_PACK_ID))
            val jaPackId = ModelPackCatalog.targetLanguagePackId(TargetLanguage.JA)
            val jaDesc = requireNotNull(ModelPackCatalog.descriptorFor(jaPackId))
            val pamDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.PRONUNCIATION_PAM_EN_PACK_ID))

            assertEquals(7, vm.modelPackCatalog().size)
            assertFalse(vm.isOfflineCoreReady())
            assertFalse(vm.isTargetLanguagePackReady(TargetLanguage.EN))
            assertFalse(vm.isPronunciationPamReady())

            // 1. Cellular download rejected unless learner explicitly allows cellular (F-27 Wi-Fi priority).
            val wifiBlocked =
                assertIs<CoreResult.Failure>(
                    vm.startModelPackDownload(
                        packId = coreDesc.id,
                        freeStorageBytes = 10L * 1024 * 1024 * 1024,
                        networkPolicy = NetworkPolicy(isOnWifi = false, allowCellularDownload = false),
                    ),
                )
            assertIs<CoreError.WifiRequiredForModelPack>(wifiBlocked.error)
            assertEquals(wifiBlocked.error, vm.uiState.value.lastError)

            // 2. Insufficient storage rejected before writing download state.
            val noSpace =
                assertIs<CoreResult.Failure>(
                    vm.startModelPackDownload(
                        packId = coreDesc.id,
                        freeStorageBytes = 512L * 1024 * 1024,
                        networkPolicy = NetworkPolicy(isOnWifi = true),
                    ),
                )
            assertIs<CoreError.InsufficientStorageForModelPack>(noSpace.error)

            // 3. Start download on Wi-Fi, report progress, pause, and resume preserving downloadedBytes.
            val started =
                vm
                    .startModelPackDownload(
                        packId = coreDesc.id,
                        freeStorageBytes = 10L * 1024 * 1024 * 1024,
                    ).getOrThrow()
            assertEquals(ModelPackStatus.DOWNLOADING, started.status)
            assertEquals(0L, started.downloadedBytes)

            val halfBytes = coreDesc.sizeBytes / 2
            vm.updateModelPackProgress(coreDesc.id, halfBytes).getOrThrow()
            val paused = vm.pauseModelPackDownload(coreDesc.id).getOrThrow()
            assertEquals(ModelPackStatus.PAUSED, paused.status)
            assertEquals(halfBytes, paused.downloadedBytes)

            // Resuming with remaining bytes available succeeds and keeps progress.
            val resumed =
                vm
                    .startModelPackDownload(
                        packId = coreDesc.id,
                        freeStorageBytes = coreDesc.sizeBytes - halfBytes,
                        networkPolicy = NetworkPolicy(isOnWifi = false, allowCellularDownload = true),
                    ).getOrThrow()
            assertEquals(ModelPackStatus.DOWNLOADING, resumed.status)
            assertEquals(halfBytes, resumed.downloadedBytes)

            // 4. Checksum mismatch marks FAILED and rejects installation.
            val badChecksum =
                assertIs<CoreResult.Failure>(
                    vm.completeModelPackDownload(coreDesc.id, "sha256-corrupted"),
                )
            assertIs<CoreError.ModelPackChecksumMismatch>(badChecksum.error)
            assertFalse(vm.isOfflineCoreReady())

            // 5. Valid checksum installs CORE_OFFLINE -> unlocks both Offline Core and bundled EN target pack.
            val installedCore =
                vm.completeModelPackDownload(coreDesc.id, coreDesc.checksumSha256).getOrThrow()
            assertEquals(ModelPackStatus.INSTALLED, installedCore.status)
            assertEquals(coreDesc.sizeBytes, installedCore.downloadedBytes)
            assertTrue(vm.isOfflineCoreReady())
            assertTrue(vm.uiState.value.isOfflineCoreReady)
            assertTrue(vm.isTargetLanguagePackReady(TargetLanguage.EN))
            assertFalse(vm.isTargetLanguagePackReady(TargetLanguage.JA))

            // 6. Install Tier-2 JA pack and Tier-3 PAM pack independently.
            vm.startModelPackDownload(jaDesc.id, 1024L * 1024 * 1024).getOrThrow()
            vm.completeModelPackDownload(jaDesc.id, jaDesc.checksumSha256).getOrThrow()
            assertTrue(vm.isTargetLanguagePackReady(TargetLanguage.JA))

            vm.startModelPackDownload(pamDesc.id, 1024L * 1024 * 1024).getOrThrow()
            vm.completeModelPackDownload(pamDesc.id, pamDesc.checksumSha256).getOrThrow()
            assertTrue(vm.isPronunciationPamReady())

            // 7. Removing CORE_OFFLINE returns catalog entry to NOT_DOWNLOADED.
            vm.removeModelPack(coreDesc.id).getOrThrow()
            assertFalse(vm.isOfflineCoreReady())
            val coreCatalogEntry =
                vm.uiState.value.modelPackCatalog
                    .first { it.descriptor.id == coreDesc.id }
            assertEquals(ModelPackStatus.NOT_DOWNLOADED, coreCatalogEntry.status)

            vm.close()
        }
    }
}
