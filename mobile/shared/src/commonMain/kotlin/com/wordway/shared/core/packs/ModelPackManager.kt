package com.wordway.shared.core.packs

import com.wordway.shared.core.Clock
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.ModelPack
import com.wordway.shared.core.ModelPackStatus
import com.wordway.shared.core.ModelPackTier
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayEndpointConfig
import com.wordway.shared.db.WordwayDatabase
import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile

@Serializable
enum class ModelPackRole {
    CORE_LLM,
    SPEECH_TTS,
    SPEECH_ASR,
    PRONUNCIATION_PAM,
}

@Serializable
enum class ModelPackArchiveFormat {
    SINGLE_FILE,
    ZIP_ARCHIVE,
}

@Serializable
data class ModelPackDescriptor(
    val id: String,
    val tier: ModelPackTier,
    val targetLanguage: TargetLanguage?,
    val displayName: String,
    val version: String,
    val sizeBytes: Long,
    val checksumSha256: String,
    val fileName: String = "$id.litertlm",
    val localFileName: String = "$id.litertlm",
    val downloadUrl: String = "",
    val licenseSpdx: String = "Apache-2.0",
    val requiresCustomMirror: Boolean = false,
    val customMirrorNoticeVi: String? = null,
    val recommendedMinRamMb: Int? = null,
    val packRole: ModelPackRole =
        when (tier) {
            ModelPackTier.CORE_OFFLINE -> ModelPackRole.CORE_LLM
            ModelPackTier.PRONUNCIATION_PAM -> ModelPackRole.PRONUNCIATION_PAM
            ModelPackTier.TARGET_LANGUAGE -> ModelPackRole.SPEECH_TTS
        },
    val archiveFormat: ModelPackArchiveFormat = ModelPackArchiveFormat.SINGLE_FILE,
    val extractedSizeBytes: Long? = null,
    val supportedLanguages: Set<LanguageCode> = emptySet(),
) {
    val requiredFreeBytesForInstall: Long
        get() =
            sizeBytes +
                if (archiveFormat == ModelPackArchiveFormat.ZIP_ARCHIVE) {
                    extractedSizeBytes ?: 0L
                } else {
                    0L
                }

    fun requiredFreeBytesForResume(alreadyDownloadedBytes: Long): Long =
        (requiredFreeBytesForInstall - alreadyDownloadedBytes.coerceIn(0L, sizeBytes)).coerceAtLeast(0L)

    /**
     * Resolves the effective download URL for this pack.
     * When a valid HTTP(S) [mirrorBaseUrl] is configured, overrides the default URL with
     * `<mirrorBaseUrl>/<fileName>`; otherwise returns [downloadUrl] (or `null` if blank).
     */
    fun resolveDownloadUrl(mirrorBaseUrl: String?): String? {
        val normalizedMirror = WordwayEndpointConfig.normalizeModelPackBaseUrl(mirrorBaseUrl)
        if (normalizedMirror.isNotEmpty()) {
            return "$normalizedMirror/$fileName"
        }
        return downloadUrl.trim().ifEmpty { null }
    }
}

@Serializable
data class ModelPackEntry(
    val descriptor: ModelPackDescriptor,
    val installedState: ModelPack?,
    val lastErrorReason: String? = null,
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

@Serializable
data class OfflineBenchmarkMetrics(
    val packId: String,
    val initTimeMs: Long,
    val ttftMs: Long,
    val prefillTokensPerSec: Double,
    val decodeTokensPerSec: Double,
    val ramUsedMb: Int,
    val recordedAtUtcMs: Long,
) {
    fun passedLatencyThreshold(
        maxAcceptableTtftMs: Long = DeviceTierThresholds.DEFAULT.maxAcceptableBenchmarkLatencyMs,
    ): Boolean = ttftMs in 1L..maxAcceptableTtftMs
}

/**
 * Canonical 3-tier offline ModelPack catalog per PRD F-27 and ADR-0002.
 */
object ModelPackCatalog {
    const val CORE_OFFLINE_PACK_ID = "core-offline-v1"
    const val CORE_OFFLINE_E4B_PACK_ID = "core-offline-e4b-v1"
    const val PRONUNCIATION_PAM_EN_PACK_ID = "pam-en-v1"
    const val SPEECH_TTS_SUPERTONIC3_PACK_ID = "tts-supertonic3-multilang-v1"
    const val SPEECH_TTS_VIENEU_NANO_PACK_ID = "tts-vieneu-v3-nano-vi-v1"
    const val SPEECH_ASR_ZIPFORMER_VI_PACK_ID = "asr-zipformer-vi-30m-v1"
    const val SPEECH_ASR_WHISPER_BASE_PACK_ID = "asr-whisper-base-multilang-v1"
    const val PAM_CUSTOM_MIRROR_NOTICE_VI =
        "Gói chấm phát âm ngoại tuyến chưa khả dụng; bạn có thể bật AI đám mây."
    const val SPEECH_CUSTOM_MIRROR_NOTICE_VI =
        "Gói giọng nói ONNX cần máy chủ mirror nội bộ để tải về; ứng dụng tự dùng giọng hệ thống khi chưa tải."

    private const val MEGABYTE = 1024L * 1024L

    private const val KOKORO_FILE_NAME = "kokoro_int8_fp16.litertlm"
    private const val KOKORO_DOWNLOAD_URL =
        "https://huggingface.co/litert-community/Kokoro-82M/resolve/main/kokoro_int8_fp16.litertlm"
    private const val KOKORO_SIZE_BYTES = 294_783_298L
    private const val KOKORO_SHA256 =
        "e7b931ee5d4b7104012a838c9eee240d19ea69cb3ca269041a3274f83dbb7fa1"

    val entries: List<ModelPackDescriptor> =
        listOf(
            ModelPackDescriptor(
                id = CORE_OFFLINE_PACK_ID,
                tier = ModelPackTier.CORE_OFFLINE,
                targetLanguage = null,
                displayName = "Gói AI Tiêu chuẩn (Gemma 4 E2B)",
                version = "1.0.0",
                sizeBytes = 2_588_147_712L,
                checksumSha256 = "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c",
                fileName = "gemma-4-E2B-it.litertlm",
                localFileName = "$CORE_OFFLINE_PACK_ID.litertlm",
                downloadUrl =
                    "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
                licenseSpdx = "Apache-2.0",
                requiresCustomMirror = false,
                recommendedMinRamMb = 6144,
            ),
            ModelPackDescriptor(
                id = CORE_OFFLINE_E4B_PACK_ID,
                tier = ModelPackTier.CORE_OFFLINE,
                targetLanguage = null,
                displayName = "Gói AI Cao cấp (Gemma 4 E4B)",
                version = "1.0.0",
                sizeBytes = 3_659_530_240L,
                checksumSha256 = "0b2a8980ce155fd97673d8e820b4d29d9c7d99b8fa6806f425d969b145bd52e0",
                fileName = "gemma-4-E4B-it.litertlm",
                localFileName = "$CORE_OFFLINE_E4B_PACK_ID.litertlm",
                downloadUrl =
                    "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
                licenseSpdx = "Apache-2.0",
                requiresCustomMirror = false,
                recommendedMinRamMb = 8192,
            ),
            ModelPackDescriptor(
                id = targetLanguagePackId(TargetLanguage.EN),
                tier = ModelPackTier.TARGET_LANGUAGE,
                targetLanguage = TargetLanguage.EN,
                displayName = "Gói giọng & ASR Tiếng Anh nâng cao",
                version = "1.0.0",
                sizeBytes = 162_766_856L,
                checksumSha256 = "465e0083cd61188772aed76160b07af0dcf59057497d7659f43f3f2b13a174a1",
                fileName = "pocket_tts_en_int8.litertlm",
                localFileName = "${targetLanguagePackId(TargetLanguage.EN)}.litertlm",
                downloadUrl =
                    "https://huggingface.co/litert-community/pocket-tts/resolve/main/pocket_tts_en_int8.litertlm",
                licenseSpdx = "CC-BY-4.0",
                requiresCustomMirror = false,
            ),
            ModelPackDescriptor(
                id = targetLanguagePackId(TargetLanguage.JA),
                tier = ModelPackTier.TARGET_LANGUAGE,
                targetLanguage = TargetLanguage.JA,
                displayName = "Gói ngôn ngữ Tiếng Nhật (TTS + ASR)",
                version = "1.0.0",
                sizeBytes = KOKORO_SIZE_BYTES,
                checksumSha256 = KOKORO_SHA256,
                fileName = KOKORO_FILE_NAME,
                localFileName = "${targetLanguagePackId(TargetLanguage.JA)}.litertlm",
                downloadUrl = KOKORO_DOWNLOAD_URL,
                licenseSpdx = "Apache-2.0",
                requiresCustomMirror = false,
            ),
            ModelPackDescriptor(
                id = targetLanguagePackId(TargetLanguage.KO),
                tier = ModelPackTier.TARGET_LANGUAGE,
                targetLanguage = TargetLanguage.KO,
                displayName = "Gói ngôn ngữ Tiếng Hàn (TTS + ASR)",
                version = "1.0.0",
                sizeBytes = KOKORO_SIZE_BYTES,
                checksumSha256 = KOKORO_SHA256,
                fileName = KOKORO_FILE_NAME,
                localFileName = "${targetLanguagePackId(TargetLanguage.KO)}.litertlm",
                downloadUrl = KOKORO_DOWNLOAD_URL,
                licenseSpdx = "Apache-2.0",
                requiresCustomMirror = false,
            ),
            ModelPackDescriptor(
                id = targetLanguagePackId(TargetLanguage.ZH),
                tier = ModelPackTier.TARGET_LANGUAGE,
                targetLanguage = TargetLanguage.ZH,
                displayName = "Gói ngôn ngữ Tiếng Trung (TTS + ASR)",
                version = "1.0.0",
                sizeBytes = KOKORO_SIZE_BYTES,
                checksumSha256 = KOKORO_SHA256,
                fileName = KOKORO_FILE_NAME,
                localFileName = "${targetLanguagePackId(TargetLanguage.ZH)}.litertlm",
                downloadUrl = KOKORO_DOWNLOAD_URL,
                licenseSpdx = "Apache-2.0",
                requiresCustomMirror = false,
            ),
            ModelPackDescriptor(
                id = targetLanguagePackId(TargetLanguage.FR),
                tier = ModelPackTier.TARGET_LANGUAGE,
                targetLanguage = TargetLanguage.FR,
                displayName = "Gói ngôn ngữ Tiếng Pháp (TTS + ASR)",
                version = "1.0.0",
                sizeBytes = 127_090_696L,
                checksumSha256 = "6885614825d59fa5b48eb32d5f79ee11b4ea2b0a603d2508354ba88005b200eb",
                fileName = "pocket_tts_fr_int8.litertlm",
                localFileName = "${targetLanguagePackId(TargetLanguage.FR)}.litertlm",
                downloadUrl =
                    "https://huggingface.co/litert-community/pocket-tts/resolve/main/pocket_tts_fr_int8.litertlm",
                licenseSpdx = "CC-BY-4.0",
                requiresCustomMirror = false,
            ),
            ModelPackDescriptor(
                id = PRONUNCIATION_PAM_EN_PACK_ID,
                tier = ModelPackTier.PRONUNCIATION_PAM,
                targetLanguage = TargetLanguage.EN,
                displayName = "Gói chấm phát âm Tiếng Anh (PAM Offline)",
                version = "1.0.0",
                sizeBytes = 180L * MEGABYTE,
                checksumSha256 = "pending-pam-mirror-v1",
                fileName = "pam-en-v1.litertlm",
                localFileName = "$PRONUNCIATION_PAM_EN_PACK_ID.litertlm",
                downloadUrl = "",
                licenseSpdx = "Apache-2.0",
                requiresCustomMirror = true,
                customMirrorNoticeVi = PAM_CUSTOM_MIRROR_NOTICE_VI,
            ),
            ModelPackDescriptor(
                id = SPEECH_TTS_SUPERTONIC3_PACK_ID,
                tier = ModelPackTier.TARGET_LANGUAGE,
                targetLanguage = null,
                displayName = "Giọng đọc đa ngôn ngữ · 6 ngôn ngữ (Supertonic 3)",
                version = "1.0.0",
                sizeBytes = 240_000_000L,
                checksumSha256 = "pending-supertonic3-mirror-v1",
                fileName = "tts-supertonic3-multilang-v1.zip",
                localFileName = "tts-supertonic3-multilang-v1",
                downloadUrl = "",
                licenseSpdx = "OpenRAIL-M",
                requiresCustomMirror = true,
                customMirrorNoticeVi = SPEECH_CUSTOM_MIRROR_NOTICE_VI,
                packRole = ModelPackRole.SPEECH_TTS,
                archiveFormat = ModelPackArchiveFormat.ZIP_ARCHIVE,
                extractedSizeBytes = 280_000_000L,
                supportedLanguages =
                    setOf(
                        LanguageCode.VI,
                        LanguageCode.EN,
                        LanguageCode.JA,
                        LanguageCode.KO,
                        LanguageCode.ZH,
                        LanguageCode.FR,
                    ),
            ),
            ModelPackDescriptor(
                id = SPEECH_TTS_VIENEU_NANO_PACK_ID,
                tier = ModelPackTier.TARGET_LANGUAGE,
                targetLanguage = null,
                displayName = "Giọng đọc Việt–Anh tự nhiên (VieNeu-TTS Nano)",
                version = "1.0.0",
                sizeBytes = 280_000_000L,
                checksumSha256 = "pending-vieneu-nano-mirror-v1",
                fileName = "tts-vieneu-v3-nano-vi-v1.zip",
                localFileName = "tts-vieneu-v3-nano-vi-v1",
                downloadUrl = "",
                licenseSpdx = "Apache-2.0",
                requiresCustomMirror = true,
                customMirrorNoticeVi = SPEECH_CUSTOM_MIRROR_NOTICE_VI,
                packRole = ModelPackRole.SPEECH_TTS,
                archiveFormat = ModelPackArchiveFormat.ZIP_ARCHIVE,
                extractedSizeBytes = 320_000_000L,
                supportedLanguages = setOf(LanguageCode.VI, LanguageCode.EN),
            ),
            ModelPackDescriptor(
                id = SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                tier = ModelPackTier.TARGET_LANGUAGE,
                targetLanguage = null,
                displayName = "Nhận dạng giọng Việt siêu nhẹ (Zipformer)",
                version = "1.0.0",
                sizeBytes = 72_000_000L,
                checksumSha256 = "pending-zipformer-vi-mirror-v1",
                fileName = "asr-zipformer-vi-30m-v1.zip",
                localFileName = "asr-zipformer-vi-30m-v1",
                downloadUrl = "",
                licenseSpdx = "Apache-2.0",
                requiresCustomMirror = true,
                customMirrorNoticeVi = SPEECH_CUSTOM_MIRROR_NOTICE_VI,
                packRole = ModelPackRole.SPEECH_ASR,
                archiveFormat = ModelPackArchiveFormat.ZIP_ARCHIVE,
                extractedSizeBytes = 85_000_000L,
                supportedLanguages = setOf(LanguageCode.VI),
            ),
            ModelPackDescriptor(
                id = SPEECH_ASR_WHISPER_BASE_PACK_ID,
                tier = ModelPackTier.TARGET_LANGUAGE,
                targetLanguage = null,
                displayName = "Nhận dạng giọng nói 6 ngôn ngữ (Whisper Base)",
                version = "1.0.0",
                sizeBytes = 105_000_000L,
                checksumSha256 = "pending-whisper-base-mirror-v1",
                fileName = "asr-whisper-base-multilang-v1.zip",
                localFileName = "asr-whisper-base-multilang-v1",
                downloadUrl = "",
                licenseSpdx = "MIT",
                requiresCustomMirror = true,
                customMirrorNoticeVi = SPEECH_CUSTOM_MIRROR_NOTICE_VI,
                packRole = ModelPackRole.SPEECH_ASR,
                archiveFormat = ModelPackArchiveFormat.ZIP_ARCHIVE,
                extractedSizeBytes = 125_000_000L,
                supportedLanguages =
                    setOf(
                        LanguageCode.VI,
                        LanguageCode.EN,
                        LanguageCode.JA,
                        LanguageCode.KO,
                        LanguageCode.ZH,
                        LanguageCode.FR,
                    ),
            ),
        )

    fun targetLanguagePackId(targetLanguage: TargetLanguage): String = "lang-${targetLanguage.isoCode}-v1"

    fun descriptorFor(packId: String): ModelPackDescriptor? = entries.firstOrNull { it.id == packId }

    /**
     * Production v1.0 catalog filter (M10-T1 / Q5): expose only model packs backed by an active
     * native runtime (Gemma 4 E2B & E4B) so learners never download unused language/PAM packs.
     */
    fun isVisibleInV1Release(descriptor: ModelPackDescriptor): Boolean = descriptor.tier == ModelPackTier.CORE_OFFLINE

    fun v1ProductionDescriptors(): List<ModelPackDescriptor> = entries.filter(::isVisibleInV1Release)

    fun isSpeechPack(descriptor: ModelPackDescriptor): Boolean =
        descriptor.packRole == ModelPackRole.SPEECH_TTS || descriptor.packRole == ModelPackRole.SPEECH_ASR

    fun speechPackDescriptors(): List<ModelPackDescriptor> =
        entries.filter { isSpeechPack(it) && it.archiveFormat == ModelPackArchiveFormat.ZIP_ARCHIVE }
}

/**
 * Manages resumable 3-tier ModelPack downloads, Wi-Fi and storage guards,
 * checksum verification, and offline readiness checks (F-27, F-28, EC-17..EC-20).
 */
internal class ModelPackManager(
    private val database: WordwayDatabase,
    private val learnerId: String,
    private val clock: Clock,
    private val currentPacks: () -> List<ModelPack>,
    private val refreshState: () -> Unit,
    private val refreshProgressOnly: () -> Unit = refreshState,
    private val catalogDescriptors: List<ModelPackDescriptor> = ModelPackCatalog.entries,
) {
    @Volatile
    private var failureReasonsByPackId: Map<String, String> = emptyMap()

    private fun descriptorFor(packId: String): ModelPackDescriptor? = catalogDescriptors.firstOrNull { it.id == packId }

    fun catalog(persistedPacks: List<ModelPack>): List<ModelPackEntry> {
        val persistedById = persistedPacks.associateBy { it.id }
        val reasonsSnapshot = failureReasonsByPackId
        return catalogDescriptors.map { descriptor ->
            val state = persistedById[descriptor.id]
            val errorReason =
                if (state?.status == ModelPackStatus.FAILED) {
                    reasonsSnapshot[descriptor.id]
                } else {
                    null
                }
            ModelPackEntry(
                descriptor = descriptor,
                installedState = state,
                lastErrorReason = errorReason,
            )
        }
    }

    fun startDownload(
        packId: String,
        freeStorageBytes: Long,
        networkPolicy: NetworkPolicy = NetworkPolicy(isOnWifi = true),
    ): CoreResult<ModelPack> {
        val descriptor =
            descriptorFor(packId)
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
                existing.checksumSha256.equals(descriptor.checksumSha256, ignoreCase = true) &&
                existing.downloadedBytes in 0L..descriptor.sizeBytes
            ) {
                existing.downloadedBytes
            } else {
                0L
            }

        val requiredFreeBytes = descriptor.requiredFreeBytesForResume(resumedBytes)
        if (freeStorageBytes < requiredFreeBytes) {
            return CoreResult.Failure(
                CoreError.InsufficientStorageForModelPack(
                    packId = packId,
                    requiredBytes = requiredFreeBytes,
                    availableBytes = freeStorageBytes,
                ),
            )
        }

        clearFailureReason(packId)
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
            descriptorFor(packId)
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))

        if (downloadedBytes !in 0L..descriptor.sizeBytes) {
            return CoreResult.Failure(
                CoreError.InvalidModelPack(
                    "Progress $downloadedBytes out of range 0..${descriptor.sizeBytes}",
                ),
            )
        }

        clearFailureReason(packId)
        val pack =
            persistPack(
                descriptor = descriptor,
                downloadedBytes = downloadedBytes,
                status = ModelPackStatus.DOWNLOADING,
                progressOnly = true,
            )
        return CoreResult.Success(pack)
    }

    fun pauseDownload(packId: String): CoreResult<ModelPack> {
        val descriptor =
            descriptorFor(packId)
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))
        val existing =
            currentPacks().firstOrNull { it.id == packId }
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))

        if (existing.status == ModelPackStatus.INSTALLED) {
            return CoreResult.Success(existing)
        }

        clearFailureReason(packId)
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
            descriptorFor(packId)
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))

        val matches = actualChecksumSha256.trim().equals(descriptor.checksumSha256, ignoreCase = true)
        if (!matches) {
            setFailureReason(packId, "Checksum SHA-256 không khớp")
            persistPack(
                descriptor = descriptor,
                downloadedBytes = 0L,
                status = ModelPackStatus.FAILED,
            )
            return CoreResult.Failure(CoreError.ModelPackChecksumMismatch(packId))
        }

        clearFailureReason(packId)
        val pack =
            persistPack(
                descriptor = descriptor,
                downloadedBytes = descriptor.sizeBytes,
                status = ModelPackStatus.INSTALLED,
            )
        return CoreResult.Success(pack)
    }

    fun failModelPackDownload(
        packId: String,
        reason: String = "",
    ): CoreResult<ModelPack> {
        val descriptor =
            descriptorFor(packId)
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))
        val existing = currentPacks().firstOrNull { it.id == packId }
        val normalizedReason = reason.trim()
        if (normalizedReason.isNotEmpty()) {
            setFailureReason(packId, normalizedReason)
        } else {
            clearFailureReason(packId)
        }
        val pack =
            persistPack(
                descriptor = descriptor,
                downloadedBytes = existing?.downloadedBytes?.coerceIn(0L, descriptor.sizeBytes) ?: 0L,
                status = ModelPackStatus.FAILED,
            )
        return CoreResult.Success(pack)
    }

    fun reconcileModelPackStorage(
        installedPackIdsOnDisk: Set<String>,
        partialBytesByPackId: Map<String, Long> = emptyMap(),
    ) {
        val persisted = currentPacks()
        if (persisted.isEmpty()) return
        var changed = false
        database.transaction {
            for (pack in persisted) {
                val descriptor = descriptorFor(pack.id)
                val sizeBytes = descriptor?.sizeBytes ?: pack.sizeBytes
                val checksum = descriptor?.checksumSha256 ?: pack.checksumSha256
                val version = descriptor?.version ?: pack.version
                val tier = descriptor?.tier ?: pack.tier
                val targetLang = descriptor?.targetLanguage ?: pack.targetLanguage

                when (pack.status) {
                    ModelPackStatus.INSTALLED -> {
                        if (pack.id !in installedPackIdsOnDisk) {
                            clearFailureReason(pack.id)
                            upsertPackRow(
                                id = pack.id,
                                tier = tier,
                                targetLanguage = targetLang,
                                version = version,
                                sizeBytes = sizeBytes,
                                downloadedBytes = 0L,
                                checksumSha256 = checksum,
                                status = ModelPackStatus.NOT_DOWNLOADED,
                            )
                            changed = true
                        }
                    }
                    ModelPackStatus.DOWNLOADING -> {
                        val partialBytes = (partialBytesByPackId[pack.id] ?: 0L).coerceIn(0L, sizeBytes)
                        clearFailureReason(pack.id)
                        upsertPackRow(
                            id = pack.id,
                            tier = tier,
                            targetLanguage = targetLang,
                            version = version,
                            sizeBytes = sizeBytes,
                            downloadedBytes = partialBytes,
                            checksumSha256 = checksum,
                            status = ModelPackStatus.PAUSED,
                        )
                        changed = true
                    }
                    ModelPackStatus.PAUSED, ModelPackStatus.FAILED -> {
                        val diskBytes = partialBytesByPackId[pack.id]
                        if (diskBytes == null) {
                            clearFailureReason(pack.id)
                            upsertPackRow(
                                id = pack.id,
                                tier = tier,
                                targetLanguage = targetLang,
                                version = version,
                                sizeBytes = sizeBytes,
                                downloadedBytes = 0L,
                                checksumSha256 = checksum,
                                status = ModelPackStatus.NOT_DOWNLOADED,
                            )
                            changed = true
                        } else {
                            val clamped = diskBytes.coerceIn(0L, sizeBytes)
                            if (clamped != pack.downloadedBytes || sizeBytes != pack.sizeBytes) {
                                upsertPackRow(
                                    id = pack.id,
                                    tier = tier,
                                    targetLanguage = targetLang,
                                    version = version,
                                    sizeBytes = sizeBytes,
                                    downloadedBytes = clamped,
                                    checksumSha256 = checksum,
                                    status = pack.status,
                                )
                                changed = true
                            }
                        }
                    }
                    ModelPackStatus.NOT_DOWNLOADED -> Unit
                }
            }
        }
        if (changed) {
            refreshState()
        }
    }

    fun removePack(packId: String): CoreResult<Unit> {
        if (descriptorFor(packId) == null &&
            currentPacks().none { it.id == packId }
        ) {
            return CoreResult.Failure(CoreError.ModelPackNotFound(packId))
        }
        clearFailureReason(packId)
        database.modelPacksQueries.deleteModelPackById(id = packId, learner_id = learnerId)
        refreshState()
        return CoreResult.Success(Unit)
    }

    private fun setFailureReason(
        packId: String,
        reason: String,
    ) {
        failureReasonsByPackId = failureReasonsByPackId + (packId to reason)
    }

    private fun clearFailureReason(packId: String) {
        if (packId in failureReasonsByPackId) {
            failureReasonsByPackId = failureReasonsByPackId - packId
        }
    }

    private fun upsertPackRow(
        id: String,
        tier: ModelPackTier,
        targetLanguage: TargetLanguage?,
        version: String,
        sizeBytes: Long,
        downloadedBytes: Long,
        checksumSha256: String,
        status: ModelPackStatus,
    ) {
        database.modelPacksQueries.upsertModelPack(
            id = id,
            learner_id = learnerId,
            tier = tier.name,
            target_language = targetLanguage?.isoCode,
            version = version,
            size_bytes = sizeBytes,
            downloaded_bytes = downloadedBytes,
            checksum_sha256 = checksumSha256,
            status = status.name,
            updated_at_utc_ms = clock.utcMs,
        )
    }

    private fun persistPack(
        descriptor: ModelPackDescriptor,
        downloadedBytes: Long,
        status: ModelPackStatus,
        progressOnly: Boolean = false,
    ): ModelPack {
        upsertPackRow(
            id = descriptor.id,
            tier = descriptor.tier,
            targetLanguage = descriptor.targetLanguage,
            version = descriptor.version,
            sizeBytes = descriptor.sizeBytes,
            downloadedBytes = downloadedBytes,
            checksumSha256 = descriptor.checksumSha256,
            status = status,
        )
        if (progressOnly) {
            refreshProgressOnly()
        } else {
            refreshState()
        }
        return requireNotNull(currentPacks().firstOrNull { it.id == descriptor.id })
    }
}
