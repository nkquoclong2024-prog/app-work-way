package com.wordway.shared.core

import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackDiskScan
import com.wordway.shared.core.packs.ModelPackStoragePort
import com.wordway.shared.core.packs.PackPauseOutcome
import com.wordway.shared.core.packs.PartFileWriter
import com.wordway.shared.core.packs.TransferCancellationToken
import com.wordway.shared.db.createInMemorySqlDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakeReconcileStoragePort(
    var installedPackIds: Set<String> = emptySet(),
    var partialBytesByPackId: Map<String, Long> = emptyMap(),
    var sha256ByPackId: Map<String, String> = emptyMap(),
) : ModelPackStoragePort {
    override fun freeStorageBytes(): Long = 10L * 1024L * 1024L * 1024L

    override fun scanFiles(descriptors: List<ModelPackDescriptor>): ModelPackDiskScan =
        ModelPackDiskScan(
            installedPackIds = installedPackIds,
            partialBytesByPackId = partialBytesByPackId,
        )

    override fun partFileSize(descriptor: ModelPackDescriptor): Long = partialBytesByPackId[descriptor.id] ?: 0L

    override fun installedFilePath(descriptor: ModelPackDescriptor): String? =
        if (descriptor.id in installedPackIds) "/tmp/${descriptor.localFileName}" else null

    override fun openPartWriter(
        descriptor: ModelPackDescriptor,
        startOffset: Long,
    ): PartFileWriter =
        object : PartFileWriter {
            override fun write(
                bytes: ByteArray,
                offset: Int,
                length: Int,
            ) = Unit

            override fun sync() = Unit

            override fun close() = Unit
        }

    override fun computeSha256Hex(
        descriptor: ModelPackDescriptor,
        fromPartFile: Boolean,
        cancellation: TransferCancellationToken,
    ): String? = sha256ByPackId[descriptor.id]

    override fun atomicCommitPart(descriptor: ModelPackDescriptor): String = "/tmp/${descriptor.localFileName}"

    override fun deletePackFiles(
        descriptor: ModelPackDescriptor,
        deleteInstalled: Boolean,
        deletePart: Boolean,
    ) {
        if (deleteInstalled) {
            installedPackIds = installedPackIds - descriptor.id
        }
        if (deletePart) {
            partialBytesByPackId = partialBytesByPackId - descriptor.id
        }
    }
}

class ModelPackCatalogAndReconcileTest {
    private val sha256HexRegex = Regex("^[0-9a-f]{64}$")

    @Test
    fun catalogEnforcesUniqueLocalFilesValidMetadataAndMirrorResolutionPolicy() {
        val entries = ModelPackCatalog.entries
        assertTrue(entries.isNotEmpty())

        // Every pack has a unique id and unique localFileName so removing one never deletes another's file.
        assertEquals(entries.size, entries.map { it.id }.toSet().size)
        assertEquals(entries.size, entries.map { it.localFileName }.toSet().size)

        // Every non-custom-mirror pack ships a verified HTTPS URL, positive size, and 64-char SHA-256 hex.
        entries.forEach { desc ->
            assertTrue(desc.sizeBytes > 0L, "Pack ${desc.id} must have positive sizeBytes")
            assertTrue(desc.licenseSpdx.isNotBlank(), "Pack ${desc.id} must declare SPDX license")
            if (!desc.requiresCustomMirror) {
                assertTrue(
                    desc.downloadUrl.startsWith("https://"),
                    "Direct pack ${desc.id} must use HTTPS download URL",
                )
                assertTrue(
                    sha256HexRegex.matches(desc.checksumSha256),
                    "Direct pack ${desc.id} must carry 64-char hex SHA-256",
                )
            } else {
                assertNull(desc.resolveDownloadUrl(null))
                assertNull(desc.resolveDownloadUrl(""))
                assertNotNull(desc.customMirrorNoticeVi)
            }
        }

        // All 5 target languages have descriptors; v1 production catalog exposes CORE_OFFLINE packs only.
        TargetLanguage.entries.forEach { lang ->
            val pack = ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(lang))
            assertNotNull(pack, "Missing target-language pack for $lang")
            assertEquals(lang, pack.targetLanguage)
        }
        assertTrue(ModelPackCatalog.v1ProductionDescriptors().all { it.tier == ModelPackTier.CORE_OFFLINE })

        val core = requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_PACK_ID))
        val pam = requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.PRONUNCIATION_PAM_EN_PACK_ID))

        // resolveDownloadUrl defaults to Hugging Face URL when mirror is blank/null/invalid.
        assertEquals(core.downloadUrl, core.resolveDownloadUrl(null))
        assertEquals(core.downloadUrl, core.resolveDownloadUrl("   "))
        assertEquals(core.downloadUrl, core.resolveDownloadUrl("ftp://invalid-mirror.local"))

        // Valid HTTP/HTTPS mirror overrides every pack including PAM.
        assertEquals(
            "https://cdn.wordway.app/models/${core.fileName}",
            core.resolveDownloadUrl("https://cdn.wordway.app/models/"),
        )
        assertEquals(
            "http://192.168.1.10:8080/packs/${pam.fileName}",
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
            "https://mirror.wordway.app/litert/${pam.fileName}",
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
    fun reconcileOnStartupResetsMissingInstalledPacksAndPausesInterruptedDownloadsWithClampedPartOffset() {
        createInMemorySqlDriver().use { driver ->
            val clock = FakeClock(utcMs = 1_796_500_000_000L, tzOffsetMinutes = 420)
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

            WordwayCore(driver = driver, clock = clock).use { core ->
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
            }

            // Cold restart on the same SQLite database and reconcile against disk state via Seam 1 reconcileOnStartup().
            clock.advanceMinutes(3)
            val diskStorage =
                FakeReconcileStoragePort(
                    installedPackIds = setOf(enDesc.id),
                    partialBytesByPackId =
                        mapOf(
                            jaDesc.id to 42_000_000L,
                            frDesc.id to 999_999_999_999L,
                            koDesc.id to -128L,
                            // zhDesc intentionally omitted -> no .part file on disk -> 0L
                        ),
                )
            WordwayCore(driver = driver, clock = clock, modelPackStoragePort = diskStorage).use { restartedCore ->
                restartedCore.modelPacks.reconcileOnStartup()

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
            }

            // Verify reconciliation persisted in SQLite across another restart.
            WordwayCore(driver = driver, clock = clock, modelPackStoragePort = diskStorage).use { verifyCore ->
                val persistedById = verifyCore.modelPacks.packs().associateBy { pack -> pack.id }
                assertEquals(ModelPackStatus.NOT_DOWNLOADED, persistedById[coreDesc.id]?.status)
                assertEquals(0L, persistedById[coreDesc.id]?.downloadedBytes)
                assertEquals(ModelPackStatus.INSTALLED, persistedById[enDesc.id]?.status)
                assertEquals(ModelPackStatus.PAUSED, persistedById[frDesc.id]?.status)
                assertEquals(frDesc.sizeBytes, persistedById[frDesc.id]?.downloadedBytes)
            }
        }
    }

    @Test
    fun failModelPackDownloadPersistsFailedStatusCapturesReasonAndClearsOnResumeOrInstall() {
        createInMemorySqlDriver().use { driver ->
            val clock = FakeClock(utcMs = 1_796_600_000_000L, tzOffsetMinutes = 420)
            WordwayCore(driver = driver, clock = clock).use { core ->
                val zhDesc =
                    requireNotNull(
                        ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.ZH)),
                    )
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
                WordwayCore(driver = driver, clock = clock).use { reloadedCore ->
                    val reloadedPacks = reloadedCore.modelPacks.packs()
                    assertEquals(
                        ModelPackStatus.FAILED,
                        reloadedPacks.first { pack -> pack.id == zhDesc.id }.status,
                    )
                }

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
            }
        }
    }

    @Test
    fun reconcileOnStartupResetsPausedAndFailedPacksToNotDownloadedWhenPartFileIsDeleted() {
        createInMemorySqlDriver().use { driver ->
            val clock = FakeClock(utcMs = 1_796_650_000_000L, tzOffsetMinutes = 420)
            val jaDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.JA)))
            val koDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.KO)))
            val frDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.FR)))
            val zhDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.ZH)))
            val bigFreeSpace = 10L * 1024L * 1024L * 1024L
            val diskStorage =
                FakeReconcileStoragePort(
                    installedPackIds = emptySet(),
                    partialBytesByPackId =
                        mapOf(
                            jaDesc.id to 30_000_000L,
                            koDesc.id to 15_000_000L,
                            frDesc.id to 25_000_000L,
                            zhDesc.id to 18_000_000L,
                        ),
                )

            WordwayCore(driver = driver, clock = clock, modelPackStoragePort = diskStorage).use { core ->
                // PAUSED pack whose .part file will be deleted externally -> must reset to NOT_DOWNLOADED (0 bytes).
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

                // FAILED pack whose .part file will be deleted externally -> must reset to NOT_DOWNLOADED (0 bytes).
                assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.startDownload(frDesc.id, bigFreeSpace))
                assertIs<ModelPackMutationOutcome.Succeeded>(
                    core.modelPacks.updateDownloadProgress(frDesc.id, 25_000_000L),
                )
                assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.failDownload(frDesc.id, "Network timeout"))

                // FAILED pack whose .part file still exists -> stays FAILED with clamped disk bytes and error.
                assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.startDownload(zhDesc.id, bigFreeSpace))
                assertIs<ModelPackMutationOutcome.Succeeded>(
                    core.modelPacks.updateDownloadProgress(zhDesc.id, 18_000_000L),
                )
                assertIs<ModelPackMutationOutcome.Succeeded>(core.modelPacks.failDownload(zhDesc.id, "HTTP 502"))

                // Simulate external OS purge of ja & fr .part files and disk byte updates on ko & zh.
                diskStorage.partialBytesByPackId =
                    mapOf(
                        koDesc.id to 20_000_000L,
                        zhDesc.id to 19_000_000L,
                    )
                core.modelPacks.reconcileOnStartup()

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
            }

            // Verify persistence across cold reload.
            WordwayCore(driver = driver, clock = clock, modelPackStoragePort = diskStorage).use { reloadedCore ->
                val persistedById = reloadedCore.modelPacks.packs().associateBy { pack -> pack.id }
                assertEquals(ModelPackStatus.NOT_DOWNLOADED, persistedById[jaDesc.id]?.status)
                assertEquals(0L, persistedById[jaDesc.id]?.downloadedBytes)
                assertEquals(ModelPackStatus.NOT_DOWNLOADED, persistedById[frDesc.id]?.status)
                assertEquals(0L, persistedById[frDesc.id]?.downloadedBytes)
            }
        }
    }
}
