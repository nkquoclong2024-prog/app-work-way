package com.wordway.shared.core

import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDownloadSnapshot
import com.wordway.shared.core.packs.PackPauseOutcome
import com.wordway.shared.db.createInMemorySqlDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModelPackCatalogAndReconcileTest {
    @Test
    fun catalogContainsLiveVerifiedLitertMetadataUniqueLocalFilesAndMirrorOverride() {
        val entries = ModelPackCatalog.entries
        assertEquals(8, entries.size)

        // Every pack has a unique localFileName so removing one language pack never deletes another's file.
        val localFiles = entries.map { it.localFileName }
        assertEquals(entries.size, localFiles.toSet().size)

        val core = requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_PACK_ID))
        assertEquals("gemma-4-E2B-it.litertlm", core.fileName)
        assertEquals("core-offline-v1.litertlm", core.localFileName)
        assertEquals(
            "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
            core.downloadUrl,
        )
        assertEquals(2_588_147_712L, core.sizeBytes)
        assertEquals("181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c", core.checksumSha256)
        assertEquals("Apache-2.0", core.licenseSpdx)
        assertFalse(core.requiresCustomMirror)

        val langEn =
            requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.EN)))
        assertEquals("pocket_tts_en_int8.litertlm", langEn.fileName)
        assertEquals("lang-en-v1.litertlm", langEn.localFileName)
        assertEquals(
            "https://huggingface.co/litert-community/pocket-tts/resolve/main/pocket_tts_en_int8.litertlm",
            langEn.downloadUrl,
        )
        assertEquals(162_766_856L, langEn.sizeBytes)
        assertEquals("465e0083cd61188772aed76160b07af0dcf59057497d7659f43f3f2b13a174a1", langEn.checksumSha256)
        assertEquals("CC-BY-4.0", langEn.licenseSpdx)
        assertFalse(langEn.requiresCustomMirror)

        val langFr =
            requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.FR)))
        assertEquals("pocket_tts_fr_int8.litertlm", langFr.fileName)
        assertEquals("lang-fr-v1.litertlm", langFr.localFileName)
        assertEquals(
            "https://huggingface.co/litert-community/pocket-tts/resolve/main/pocket_tts_fr_int8.litertlm",
            langFr.downloadUrl,
        )
        assertEquals(127_090_696L, langFr.sizeBytes)
        assertEquals("6885614825d59fa5b48eb32d5f79ee11b4ea2b0a603d2508354ba88005b200eb", langFr.checksumSha256)
        assertEquals("CC-BY-4.0", langFr.licenseSpdx)
        assertFalse(langFr.requiresCustomMirror)

        for (lang in listOf(TargetLanguage.JA, TargetLanguage.KO, TargetLanguage.ZH)) {
            val packId = ModelPackCatalog.targetLanguagePackId(lang)
            val pack = requireNotNull(ModelPackCatalog.descriptorFor(packId))
            assertEquals("kokoro_int8_fp16.litertlm", pack.fileName)
            assertEquals("$packId.litertlm", pack.localFileName)
            assertEquals(
                "https://huggingface.co/litert-community/Kokoro-82M/resolve/main/kokoro_int8_fp16.litertlm",
                pack.downloadUrl,
            )
            assertEquals(294_783_298L, pack.sizeBytes)
            assertEquals("e7b931ee5d4b7104012a838c9eee240d19ea69cb3ca269041a3274f83dbb7fa1", pack.checksumSha256)
            assertEquals("Apache-2.0", pack.licenseSpdx)
            assertFalse(pack.requiresCustomMirror)
        }

        val pam = requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.PRONUNCIATION_PAM_EN_PACK_ID))
        assertEquals("pam-en-v1.litertlm", pam.fileName)
        assertEquals("pam-en-v1.litertlm", pam.localFileName)
        assertEquals("", pam.downloadUrl)
        assertEquals(180L * 1024L * 1024L, pam.sizeBytes)
        assertEquals("pending-pam-mirror-v1", pam.checksumSha256)
        assertEquals("Apache-2.0", pam.licenseSpdx)
        assertTrue(pam.requiresCustomMirror)
        assertEquals(
            ModelPackCatalog.PAM_CUSTOM_MIRROR_NOTICE_VI,
            pam.customMirrorNoticeVi,
        )

        // resolveDownloadUrl defaults to Hugging Face URL when mirror is blank/null/invalid.
        assertEquals(core.downloadUrl, core.resolveDownloadUrl(null))
        assertEquals(core.downloadUrl, core.resolveDownloadUrl("   "))
        assertEquals(core.downloadUrl, core.resolveDownloadUrl("ftp://invalid-mirror.local"))
        assertNull(pam.resolveDownloadUrl(null))
        assertNull(pam.resolveDownloadUrl(""))

        // Valid HTTP/HTTPS mirror overrides every pack including PAM.
        assertEquals(
            "https://cdn.wordway.app/models/gemma-4-E2B-it.litertlm",
            core.resolveDownloadUrl("https://cdn.wordway.app/models/"),
        )
        assertEquals(
            "http://192.168.1.10:8080/packs/pam-en-v1.litertlm",
            pam.resolveDownloadUrl(" http://192.168.1.10:8080/packs/ "),
        )

        // WordwayEndpointConfig preserves default "" and normalizes valid mirror base URLs.
        val defaultConfig = WordwayEndpointConfig()
        assertEquals("", defaultConfig.modelPackBaseUrl)
        assertFalse(defaultConfig.isCustomModelPackMirrorEnabled)

        val configured =
            WordwayEndpointConfig.fromRaw(
                cloudBaseUrl = "",
                momentsBaseUrl = "",
                modelPackBaseUrl = " https://mirror.wordway.app/litert/ ",
            )
        assertEquals("https://mirror.wordway.app/litert", configured.modelPackBaseUrl)
        assertTrue(configured.isCustomModelPackMirrorEnabled)
        assertEquals(
            "https://mirror.wordway.app/litert/pam-en-v1.litertlm",
            pam.resolveDownloadUrl(configured.modelPackBaseUrl),
        )

        val rejectedMirror =
            WordwayEndpointConfig.fromRaw(
                cloudBaseUrl = null,
                momentsBaseUrl = null,
                modelPackBaseUrl = "file:///tmp/models",
            )
        assertEquals("", rejectedMirror.modelPackBaseUrl)
        assertFalse(rejectedMirror.isCustomModelPackMirrorEnabled)
    }

    @Test
    fun reconcileModelPackStorageResetsMissingInstalledPacksAndPausesInterruptedDownloadsWithClampedPartOffset() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_500_000_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)

            val coreDesc = requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_PACK_ID))
            val enDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.EN)))
            val jaDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.JA)))
            val frDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.FR)))
            val koDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.KO)))
            val zhDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.ZH)))

            val bigFreeSpace = 10L * 1024L * 1024L * 1024L

            // Install core-offline-v1 and lang-en-v1.
            assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.startDownload(coreDesc.id, bigFreeSpace))
            assertIs<ModelPackMutationOutcome.Succeeded>(
                core.modelPacks.completeDownload(coreDesc.id, coreDesc.checksumSha256),
            )
            assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.startDownload(enDesc.id, bigFreeSpace))
            assertIs<ModelPackMutationOutcome.Succeeded>(
                core.modelPacks.completeDownload(enDesc.id, enDesc.checksumSha256),
            )

            // Leave 4 downloads actively DOWNLOADING as if app process was killed mid-transfer.
            assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.startDownload(jaDesc.id, bigFreeSpace))
            assertIs<ModelPackMutationOutcome.Succeeded>(
                core.modelPacks.updateDownloadProgress(jaDesc.id, 10_000_000L),
            )
            assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.startDownload(frDesc.id, bigFreeSpace))
            assertIs<ModelPackMutationOutcome.Succeeded>(
                core.modelPacks.updateDownloadProgress(frDesc.id, 5_000_000L),
            )
            assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.startDownload(koDesc.id, bigFreeSpace))
            assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.startDownload(zhDesc.id, bigFreeSpace))
            assertIs<ModelPackMutationOutcome.Succeeded>(
                core.modelPacks.updateDownloadProgress(zhDesc.id, 12_000_000L),
            )
            core.close()

            // Cold restart on the same SQLite database and reconcile against disk state.
            clock.advanceMinutes(3)
            val restartedCore = WordwayCore(driver = it, clock = clock)

            restartedCore.modelPacks.reconcileStorage(
                installedPackIdsOnDisk = setOf(enDesc.id),
                partialBytesByPackId =
                    mapOf(
                        jaDesc.id to 42_000_000L,
                        frDesc.id to 999_999_999_999L,
                        koDesc.id to -128L,
                        // zhDesc intentionally omitted -> no .part file on disk -> 0L
                    ),
            )

            val catalogById =
                restartedCore.modelPacks.state.value.catalog
                    .associateBy { entry -> entry.descriptor.id }

            // core-offline-v1 missing on disk -> reset to NOT_DOWNLOADED (0 bytes).
            val reconciledCore = requireNotNull(catalogById[coreDesc.id])
            assertEquals(ModelPackStatus.NOT_DOWNLOADED, reconciledCore.status)
            assertEquals(0L, reconciledCore.downloadedBytes)
            assertFalse(restartedCore.modelPacks.isOfflineCoreReady())
            assertFalse(restartedCore.modelPacks.state.value.isOfflineCoreReady)

            // lang-en-v1 still on disk -> stays INSTALLED.
            val reconciledEn = requireNotNull(catalogById[enDesc.id])
            assertEquals(ModelPackStatus.INSTALLED, reconciledEn.status)
            assertEquals(enDesc.sizeBytes, reconciledEn.downloadedBytes)
            assertTrue(restartedCore.modelPacks.isTargetLanguagePackReady(TargetLanguage.EN))

            // lang-ja-v1 interrupted -> PAUSED at exact .part byte offset, and resume preserves offset.
            val reconciledJa = requireNotNull(catalogById[jaDesc.id])
            assertEquals(ModelPackStatus.PAUSED, reconciledJa.status)
            assertEquals(42_000_000L, reconciledJa.downloadedBytes)

            // Oversized & negative .part offsets clamped safely into 0..sizeBytes.
            val reconciledFr = requireNotNull(catalogById[frDesc.id])
            assertEquals(ModelPackStatus.PAUSED, reconciledFr.status)
            assertEquals(frDesc.sizeBytes, reconciledFr.downloadedBytes)

            val reconciledKo = requireNotNull(catalogById[koDesc.id])
            assertEquals(ModelPackStatus.PAUSED, reconciledKo.status)
            assertEquals(0L, reconciledKo.downloadedBytes)

            val reconciledZh = requireNotNull(catalogById[zhDesc.id])
            assertEquals(ModelPackStatus.PAUSED, reconciledZh.status)
            assertEquals(0L, reconciledZh.downloadedBytes)

            // Resuming lang-ja-v1 picks up cleanly from 42_000_000L.
            val resumedJa =
                assertIs<ModelPackMutationOutcome.Succeeded>(
                    restartedCore.modelPacks.startDownload(jaDesc.id, bigFreeSpace),
                ).pack
            assertEquals(ModelPackStatus.DOWNLOADING, resumedJa.status)
            assertEquals(42_000_000L, resumedJa.downloadedBytes)
            restartedCore.close()

            // Verify reconciliation persisted in SQLite across another restart.
            val verifyCore = WordwayCore(driver = it, clock = clock)
            val persistedById = verifyCore.modelPacks.packs().associateBy { pack -> pack.id }
            assertEquals(ModelPackStatus.NOT_DOWNLOADED, persistedById[coreDesc.id]?.status)
            assertEquals(0L, persistedById[coreDesc.id]?.downloadedBytes)
            assertEquals(ModelPackStatus.INSTALLED, persistedById[enDesc.id]?.status)
            assertEquals(ModelPackStatus.PAUSED, persistedById[frDesc.id]?.status)
            assertEquals(frDesc.sizeBytes, persistedById[frDesc.id]?.downloadedBytes)
            verifyCore.close()
        }
    }

    @Test
    fun failModelPackDownloadPersistsFailedStatusCapturesReasonAndClearsOnResumeOrInstall() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_600_000_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)

            val zhDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.ZH)))
            assertIs<ModelPackMutationOutcome.Succeeded>(
                core.modelPacks.startDownload(zhDesc.id, 1024L * 1024L * 1024L),
            )
            assertIs<ModelPackMutationOutcome.Succeeded>(
                core.modelPacks.updateDownloadProgress(zhDesc.id, 20_000_000L),
            )

            val failed =
                assertIs<ModelPackMutationOutcome.Succeeded>(
                    core.modelPacks.failDownload(
                        packId = zhDesc.id,
                        reason = "HTTP 503 Service Unavailable",
                    ),
                ).pack
            assertEquals(ModelPackStatus.FAILED, failed.status)
            assertEquals(20_000_000L, failed.downloadedBytes)

            val failedEntry =
                core.modelPacks.state.value.catalog
                    .first { entry -> entry.descriptor.id == zhDesc.id }
            assertEquals(ModelPackStatus.FAILED, failedEntry.status)
            assertEquals("HTTP 503 Service Unavailable", failedEntry.lastErrorReason)

            // Persists FAILED across restart.
            val reloadedCore = WordwayCore(driver = it, clock = clock)
            val reloadedPacks = reloadedCore.modelPacks.packs()
            assertEquals(
                ModelPackStatus.FAILED,
                reloadedPacks.first { pack -> pack.id == zhDesc.id }.status,
            )
            reloadedCore.close()

            // Unknown pack returns ModelPackNotFound.
            val missingFail =
                assertIs<ModelPackMutationOutcome.Failed>(
                    core.modelPacks.failDownload("non-existent-pack", "timeout"),
                )
            assertIs<CoreError.ModelPackNotFound>(missingFail.error)

            // Retrying resumes from preserved byte offset and clears lastErrorReason.
            val resumed =
                assertIs<ModelPackMutationOutcome.Succeeded>(
                    core.modelPacks.startDownload(zhDesc.id, 1024L * 1024L * 1024L),
                ).pack
            assertEquals(ModelPackStatus.DOWNLOADING, resumed.status)
            assertEquals(20_000_000L, resumed.downloadedBytes)
            assertNull(
                core.modelPacks.state.value.catalog
                    .first { entry ->
                        entry.descriptor.id == zhDesc.id
                    }.lastErrorReason,
            )

            // Checksum mismatch persists FAILED with 0 bytes and a non-blank reason, cleared once installed.
            val badChecksum =
                assertIs<ModelPackMutationOutcome.Failed>(
                    core.modelPacks.completeDownload(zhDesc.id, "deadbeef"),
                )
            assertIs<CoreError.ModelPackChecksumMismatch>(badChecksum.error)
            val mismatchedEntry =
                core.modelPacks.state.value.catalog
                    .first { entry -> entry.descriptor.id == zhDesc.id }
            assertEquals(ModelPackStatus.FAILED, mismatchedEntry.status)
            assertEquals(0L, mismatchedEntry.downloadedBytes)
            assertNotNull(mismatchedEntry.lastErrorReason)

            assertIs<ModelPackMutationOutcome.Succeeded>(
                core.modelPacks.completeDownload(zhDesc.id, zhDesc.checksumSha256),
            )
            val installedEntry =
                core.modelPacks.state.value.catalog
                    .first { entry -> entry.descriptor.id == zhDesc.id }
            assertEquals(ModelPackStatus.INSTALLED, installedEntry.status)
            assertNull(installedEntry.lastErrorReason)

            core.close()
        }
    }

    @Test
    fun reconcileResetsPausedAndFailedPacksToNotDownloadedWhenPartFileIsDeleted() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_650_000_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)

            val jaDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.JA)))
            val koDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.KO)))
            val frDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.FR)))
            val zhDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.ZH)))
            val bigFreeSpace = 10L * 1024L * 1024L * 1024L

            // PAUSED pack whose .part file was deleted externally -> must reset to NOT_DOWNLOADED (0 bytes).
            assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.startDownload(jaDesc.id, bigFreeSpace))
            assertIs<ModelPackMutationOutcome.Succeeded>(
                core.modelPacks.updateDownloadProgress(jaDesc.id, 30_000_000L),
            )
            assertIs<PackPauseOutcome.Paused>(core.modelPacks.pauseDownload(jaDesc.id))

            // PAUSED pack whose .part file still exists with updated disk size -> stays PAUSED at disk size.
            assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.startDownload(koDesc.id, bigFreeSpace))
            assertIs<ModelPackMutationOutcome.Succeeded>(
                core.modelPacks.updateDownloadProgress(koDesc.id, 15_000_000L),
            )
            assertIs<PackPauseOutcome.Paused>(core.modelPacks.pauseDownload(koDesc.id))

            // FAILED pack whose .part file was deleted externally -> must reset to NOT_DOWNLOADED (0 bytes) and clear error.
            assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.startDownload(frDesc.id, bigFreeSpace))
            assertIs<ModelPackMutationOutcome.Succeeded>(
                core.modelPacks.updateDownloadProgress(frDesc.id, 25_000_000L),
            )
            assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.failDownload(frDesc.id, "Network timeout"))

            // FAILED pack whose .part file still exists -> stays FAILED with clamped disk bytes and error preserved.
            assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.startDownload(zhDesc.id, bigFreeSpace))
            assertIs<ModelPackMutationOutcome.Succeeded>(
                core.modelPacks.updateDownloadProgress(zhDesc.id, 18_000_000L),
            )
            assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.failDownload(zhDesc.id, "HTTP 502"))

            core.modelPacks.reconcileStorage(
                installedPackIdsOnDisk = emptySet(),
                partialBytesByPackId =
                    mapOf(
                        koDesc.id to 20_000_000L,
                        zhDesc.id to 19_000_000L,
                    ),
            )

            val byId =
                core.modelPacks.state.value.catalog
                    .associateBy { entry -> entry.descriptor.id }

            val jaEntry = requireNotNull(byId[jaDesc.id])
            assertEquals(ModelPackStatus.NOT_DOWNLOADED, jaEntry.status)
            assertEquals(0L, jaEntry.downloadedBytes)
            assertNull(jaEntry.lastErrorReason)

            val koEntry = requireNotNull(byId[koDesc.id])
            assertEquals(ModelPackStatus.PAUSED, koEntry.status)
            assertEquals(20_000_000L, koEntry.downloadedBytes)

            val frEntry = requireNotNull(byId[frDesc.id])
            assertEquals(ModelPackStatus.NOT_DOWNLOADED, frEntry.status)
            assertEquals(0L, frEntry.downloadedBytes)
            assertNull(frEntry.lastErrorReason)

            val zhEntry = requireNotNull(byId[zhDesc.id])
            assertEquals(ModelPackStatus.FAILED, zhEntry.status)
            assertEquals(19_000_000L, zhEntry.downloadedBytes)
            assertEquals("HTTP 502", zhEntry.lastErrorReason)

            // Verify persistence across cold reload.
            core.close()
            val reloadedCore = WordwayCore(driver = it, clock = clock)
            val persistedById = reloadedCore.modelPacks.packs().associateBy { pack -> pack.id }
            assertEquals(ModelPackStatus.NOT_DOWNLOADED, persistedById[jaDesc.id]?.status)
            assertEquals(0L, persistedById[jaDesc.id]?.downloadedBytes)
            assertEquals(ModelPackStatus.NOT_DOWNLOADED, persistedById[frDesc.id]?.status)
            assertEquals(0L, persistedById[frDesc.id]?.downloadedBytes)
            reloadedCore.close()
        }
    }

    @Test
    fun modelPackDownloadSnapshotComputesClampedProgressFractionAndPercent() {
        val zeroTotal =
            ModelPackDownloadSnapshot(
                packId = "core-offline-v1",
                downloadedBytes = 100L,
                totalBytes = 0L,
            )
        assertEquals(0f, zeroTotal.progressFraction)
        assertEquals(0, zeroTotal.percent)

        val negativeDownloaded =
            ModelPackDownloadSnapshot(
                packId = "core-offline-v1",
                downloadedBytes = -50L,
                totalBytes = 1_000L,
            )
        assertEquals(0f, negativeDownloaded.progressFraction)
        assertEquals(0, negativeDownloaded.percent)

        val halfWay =
            ModelPackDownloadSnapshot(
                packId = "core-offline-v1",
                downloadedBytes = 500L,
                totalBytes = 1_000L,
                bytesPerSecond = 250_000L,
                isVerifying = false,
                errorMessage = null,
            )
        assertEquals(0.5f, halfWay.progressFraction)
        assertEquals(50, halfWay.percent)

        val twoThirds =
            ModelPackDownloadSnapshot(
                packId = "lang-ja-v1",
                downloadedBytes = 2L,
                totalBytes = 3L,
            )
        assertEquals(67, twoThirds.percent)

        val overflowed =
            ModelPackDownloadSnapshot(
                packId = "lang-en-v1",
                downloadedBytes = 2_000L,
                totalBytes = 1_000L,
                isVerifying = true,
            )
        assertEquals(1f, overflowed.progressFraction)
        assertEquals(100, overflowed.percent)
        assertTrue(overflowed.isVerifying)
    }
}
