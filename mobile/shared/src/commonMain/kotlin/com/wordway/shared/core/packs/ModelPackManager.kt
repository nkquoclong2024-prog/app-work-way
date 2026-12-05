package com.wordway.shared.core.packs

import com.wordway.shared.core.Clock
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.ModelPack
import com.wordway.shared.core.ModelPackStatus
import com.wordway.shared.core.ModelPackTier
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.db.WordwayDatabase
import kotlinx.serialization.Serializable

@Serializable
data class ModelPackDescriptor(
    val id: String,
    val tier: ModelPackTier,
    val targetLanguage: TargetLanguage?,
    val displayName: String,
    val version: String,
    val sizeBytes: Long,
    val checksumSha256: String,
)

@Serializable
data class ModelPackEntry(
    val descriptor: ModelPackDescriptor,
    val installedState: ModelPack?,
) {
    val status: ModelPackStatus
        get() = installedState?.status ?: ModelPackStatus.NOT_DOWNLOADED

    val downloadedBytes: Long
        get() = installedState?.downloadedBytes ?: 0L

    val progressFraction: Float
        get() =
            if (descriptor.sizeBytes <= 0L) {
                0f
            } else {
                (downloadedBytes.toDouble() / descriptor.sizeBytes.toDouble())
                    .toFloat()
                    .coerceIn(0f, 1f)
            }
}

@Serializable
data class NetworkPolicy(
    val isOnWifi: Boolean,
    val allowCellularDownload: Boolean = false,
)

/**
 * Canonical 3-tier offline ModelPack catalog per PRD F-27 and ADR-0002.
 */
object ModelPackCatalog {
    const val CORE_OFFLINE_PACK_ID = "core-offline-v1"
    const val PRONUNCIATION_PAM_EN_PACK_ID = "pam-en-v1"

    private const val MEGABYTE = 1024L * 1024L

    val entries: List<ModelPackDescriptor> =
        listOf(
            ModelPackDescriptor(
                id = CORE_OFFLINE_PACK_ID,
                tier = ModelPackTier.CORE_OFFLINE,
                targetLanguage = null,
                displayName = "Gói lõi Offline (VLM + ASR/TTS Việt–Anh)",
                version = "1.0.0",
                sizeBytes = 3072L * MEGABYTE,
                checksumSha256 = "sha256-core-offline-v1-placeholder-m0",
            ),
            ModelPackDescriptor(
                id = targetLanguagePackId(TargetLanguage.EN),
                tier = ModelPackTier.TARGET_LANGUAGE,
                targetLanguage = TargetLanguage.EN,
                displayName = "Gói giọng & ASR Tiếng Anh nâng cao",
                version = "1.0.0",
                sizeBytes = 120L * MEGABYTE,
                checksumSha256 = "sha256-lang-en-v1-placeholder-m0",
            ),
            ModelPackDescriptor(
                id = targetLanguagePackId(TargetLanguage.JA),
                tier = ModelPackTier.TARGET_LANGUAGE,
                targetLanguage = TargetLanguage.JA,
                displayName = "Gói ngôn ngữ Tiếng Nhật (TTS + ASR)",
                version = "1.0.0",
                sizeBytes = 160L * MEGABYTE,
                checksumSha256 = "sha256-lang-ja-v1-placeholder-m0",
            ),
            ModelPackDescriptor(
                id = targetLanguagePackId(TargetLanguage.KO),
                tier = ModelPackTier.TARGET_LANGUAGE,
                targetLanguage = TargetLanguage.KO,
                displayName = "Gói ngôn ngữ Tiếng Hàn (TTS + ASR)",
                version = "1.0.0",
                sizeBytes = 150L * MEGABYTE,
                checksumSha256 = "sha256-lang-ko-v1-placeholder-m0",
            ),
            ModelPackDescriptor(
                id = targetLanguagePackId(TargetLanguage.ZH),
                tier = ModelPackTier.TARGET_LANGUAGE,
                targetLanguage = TargetLanguage.ZH,
                displayName = "Gói ngôn ngữ Tiếng Trung (TTS + ASR)",
                version = "1.0.0",
                sizeBytes = 170L * MEGABYTE,
                checksumSha256 = "sha256-lang-zh-v1-placeholder-m0",
            ),
            ModelPackDescriptor(
                id = targetLanguagePackId(TargetLanguage.FR),
                tier = ModelPackTier.TARGET_LANGUAGE,
                targetLanguage = TargetLanguage.FR,
                displayName = "Gói ngôn ngữ Tiếng Pháp (TTS + ASR)",
                version = "1.0.0",
                sizeBytes = 140L * MEGABYTE,
                checksumSha256 = "sha256-lang-fr-v1-placeholder-m0",
            ),
            ModelPackDescriptor(
                id = PRONUNCIATION_PAM_EN_PACK_ID,
                tier = ModelPackTier.PRONUNCIATION_PAM,
                targetLanguage = TargetLanguage.EN,
                displayName = "Gói chấm phát âm Tiếng Anh (PAM Offline)",
                version = "1.0.0",
                sizeBytes = 180L * MEGABYTE,
                checksumSha256 = "sha256-pam-en-v1-placeholder-m0",
            ),
        )

    fun targetLanguagePackId(targetLanguage: TargetLanguage): String = "lang-${targetLanguage.isoCode}-v1"

    fun descriptorFor(packId: String): ModelPackDescriptor? = entries.firstOrNull { it.id == packId }
}

/**
 * Manages resumable 3-tier ModelPack downloads, Wi-Fi and storage guards,
 * checksum verification, and offline readiness checks (F-27, F-28, EC-17..EC-20).
 */
class ModelPackManager(
    private val database: WordwayDatabase,
    private val learnerId: String,
    private val clock: Clock,
    private val currentPacks: () -> List<ModelPack>,
    private val refreshState: () -> Unit,
) {
    fun catalog(): List<ModelPackEntry> {
        val persistedById = currentPacks().associateBy { it.id }
        return ModelPackCatalog.entries.map { descriptor ->
            ModelPackEntry(
                descriptor = descriptor,
                installedState = persistedById[descriptor.id],
            )
        }
    }

    fun startDownload(
        packId: String,
        freeStorageBytes: Long,
        networkPolicy: NetworkPolicy = NetworkPolicy(isOnWifi = true),
    ): CoreResult<ModelPack> {
        val descriptor =
            ModelPackCatalog.descriptorFor(packId)
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))

        if (!networkPolicy.isOnWifi && !networkPolicy.allowCellularDownload) {
            return CoreResult.Failure(CoreError.WifiRequiredForModelPack(packId))
        }

        val existing = currentPacks().firstOrNull { it.id == packId }
        if (existing != null && existing.status == ModelPackStatus.INSTALLED) {
            return CoreResult.Success(existing)
        }

        val resumedBytes =
            if (existing != null &&
                existing.version == descriptor.version &&
                existing.downloadedBytes in 0L..descriptor.sizeBytes
            ) {
                existing.downloadedBytes
            } else {
                0L
            }

        val remainingBytes = (descriptor.sizeBytes - resumedBytes).coerceAtLeast(0L)
        if (freeStorageBytes < remainingBytes) {
            return CoreResult.Failure(
                CoreError.InsufficientStorageForModelPack(
                    packId = packId,
                    requiredBytes = remainingBytes,
                    availableBytes = freeStorageBytes,
                ),
            )
        }

        val pack =
            persistPack(
                descriptor = descriptor,
                downloadedBytes = resumedBytes,
                status = ModelPackStatus.DOWNLOADING,
            )
        return CoreResult.Success(pack)
    }

    fun updateDownloadProgress(
        packId: String,
        downloadedBytes: Long,
    ): CoreResult<ModelPack> {
        val descriptor =
            ModelPackCatalog.descriptorFor(packId)
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))

        if (downloadedBytes !in 0L..descriptor.sizeBytes) {
            return CoreResult.Failure(
                CoreError.InvalidModelPack(
                    "Progress $downloadedBytes out of range 0..${descriptor.sizeBytes}",
                ),
            )
        }

        val pack =
            persistPack(
                descriptor = descriptor,
                downloadedBytes = downloadedBytes,
                status = ModelPackStatus.DOWNLOADING,
            )
        return CoreResult.Success(pack)
    }

    fun pauseDownload(packId: String): CoreResult<ModelPack> {
        val descriptor =
            ModelPackCatalog.descriptorFor(packId)
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))
        val existing =
            currentPacks().firstOrNull { it.id == packId }
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))

        if (existing.status == ModelPackStatus.INSTALLED) {
            return CoreResult.Success(existing)
        }

        val pack =
            persistPack(
                descriptor = descriptor,
                downloadedBytes = existing.downloadedBytes.coerceIn(0L, descriptor.sizeBytes),
                status = ModelPackStatus.PAUSED,
            )
        return CoreResult.Success(pack)
    }

    fun completeDownload(
        packId: String,
        actualChecksumSha256: String,
    ): CoreResult<ModelPack> {
        val descriptor =
            ModelPackCatalog.descriptorFor(packId)
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))

        val matches = actualChecksumSha256.trim().equals(descriptor.checksumSha256, ignoreCase = true)
        if (!matches) {
            persistPack(
                descriptor = descriptor,
                downloadedBytes = 0L,
                status = ModelPackStatus.FAILED,
            )
            return CoreResult.Failure(CoreError.ModelPackChecksumMismatch(packId))
        }

        val pack =
            persistPack(
                descriptor = descriptor,
                downloadedBytes = descriptor.sizeBytes,
                status = ModelPackStatus.INSTALLED,
            )
        return CoreResult.Success(pack)
    }

    fun failDownload(packId: String): CoreResult<ModelPack> {
        val descriptor =
            ModelPackCatalog.descriptorFor(packId)
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))
        val existing = currentPacks().firstOrNull { it.id == packId }
        val pack =
            persistPack(
                descriptor = descriptor,
                downloadedBytes = existing?.downloadedBytes?.coerceIn(0L, descriptor.sizeBytes) ?: 0L,
                status = ModelPackStatus.FAILED,
            )
        return CoreResult.Success(pack)
    }

    fun removePack(packId: String): CoreResult<Unit> {
        if (ModelPackCatalog.descriptorFor(packId) == null &&
            currentPacks().none { it.id == packId }
        ) {
            return CoreResult.Failure(CoreError.ModelPackNotFound(packId))
        }
        database.modelPacksQueries.deleteModelPackById(id = packId, learner_id = learnerId)
        refreshState()
        return CoreResult.Success(Unit)
    }

    fun isOfflineCoreReady(): Boolean =
        currentPacks().any { it.tier == ModelPackTier.CORE_OFFLINE && it.status == ModelPackStatus.INSTALLED }

    fun isTargetLanguagePackReady(targetLanguage: TargetLanguage): Boolean {
        if (targetLanguage == TargetLanguage.EN && isOfflineCoreReady()) {
            return true
        }
        return currentPacks().any {
            it.tier == ModelPackTier.TARGET_LANGUAGE &&
                it.targetLanguage == targetLanguage &&
                it.status == ModelPackStatus.INSTALLED
        }
    }

    fun isPronunciationPamReady(): Boolean =
        currentPacks().any { it.tier == ModelPackTier.PRONUNCIATION_PAM && it.status == ModelPackStatus.INSTALLED }

    private fun persistPack(
        descriptor: ModelPackDescriptor,
        downloadedBytes: Long,
        status: ModelPackStatus,
    ): ModelPack {
        database.modelPacksQueries.upsertModelPack(
            id = descriptor.id,
            learner_id = learnerId,
            tier = descriptor.tier.name,
            target_language = descriptor.targetLanguage?.isoCode,
            version = descriptor.version,
            size_bytes = descriptor.sizeBytes,
            downloaded_bytes = downloadedBytes,
            checksum_sha256 = descriptor.checksumSha256,
            status = status.name,
            updated_at_utc_ms = clock.utcMs,
        )
        refreshState()
        return requireNotNull(currentPacks().firstOrNull { it.id == descriptor.id })
    }
}
