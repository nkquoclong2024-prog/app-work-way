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
import com.wordway.shared.core.speech.OnnxSpeechPackManifest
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
    MULTI_FILE_MANIFEST,
    ;

    val isDirectoryPack: Boolean
        get() = this == ZIP_ARCHIVE || this == MULTI_FILE_MANIFEST
}

@Serializable
data class ModelPackRemoteFile(
    val relativePath: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val checksumSha256: String,
)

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
    val remoteFiles: List<ModelPackRemoteFile> = emptyList(),
    val speechManifest: OnnxSpeechPackManifest? = null,
) {
    val isDirectoryPack: Boolean
        get() = archiveFormat.isDirectoryPack

    val requiredFreeBytesForInstall: Long
        get() =
            when (archiveFormat) {
                ModelPackArchiveFormat.SINGLE_FILE -> sizeBytes
                ModelPackArchiveFormat.ZIP_ARCHIVE -> sizeBytes + (extractedSizeBytes ?: 0L)
                ModelPackArchiveFormat.MULTI_FILE_MANIFEST -> sizeBytes + MULTI_FILE_HEADROOM_BYTES
            }

    fun requiredFreeBytesForResume(alreadyDownloadedBytes: Long): Long =
        (requiredFreeBytesForInstall - alreadyDownloadedBytes.coerceIn(0L, sizeBytes)).coerceAtLeast(0L)

    /**
     * Resolves the effective download URL for this pack.
     * When a valid HTTP(S) [mirrorBaseUrl] is configured, overrides the default URL with
     * `<mirrorBaseUrl>/<fileName>` (or `<mirrorBaseUrl>/<id>/<firstRemotePath>` for
     * `MULTI_FILE_MANIFEST`); otherwise returns [downloadUrl] (or `null` if blank).
     */
    fun resolveDownloadUrl(mirrorBaseUrl: String?): String? {
        val normalizedMirror = WordwayEndpointConfig.normalizeModelPackBaseUrl(mirrorBaseUrl)
        if (normalizedMirror.isNotEmpty()) {
            if (archiveFormat == ModelPackArchiveFormat.MULTI_FILE_MANIFEST && remoteFiles.isNotEmpty()) {
                val firstPath = remoteFiles.first().relativePath.trimStart('/')
                return "$normalizedMirror/$id/$firstPath"
            }
            return "$normalizedMirror/$fileName"
        }
        return downloadUrl.trim().ifEmpty { null }
    }

    /**
     * Resolves the effective URL for a single [remoteFile] inside a `MULTI_FILE_MANIFEST` pack.
     * Rewrites to `<mirrorBaseUrl>/<id>/<relativePath>` when a valid custom mirror is configured.
     */
    fun resolveRemoteFileUrl(
        remoteFile: ModelPackRemoteFile,
        mirrorBaseUrl: String?,
    ): String? {
        val normalizedMirror = WordwayEndpointConfig.normalizeModelPackBaseUrl(mirrorBaseUrl)
        if (normalizedMirror.isNotEmpty()) {
            val cleanPath = remoteFile.relativePath.trimStart('/')
            return "$normalizedMirror/$id/$cleanPath"
        }
        return remoteFile.downloadUrl.trim().ifEmpty { null }
    }

    companion object {
        const val MULTI_FILE_HEADROOM_BYTES: Long = 64L * 1024L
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

    private const val SUPERTONIC3_HF_BASE =
        "https://huggingface.co/Supertone/supertonic-3/resolve/main"
    private const val VIENEU_HF_BASE =
        "https://huggingface.co/pnnbao-ump/VieNeu-TTS-v3-Turbo/resolve/main"
    private const val ZIPFORMER_VI_HF_BASE =
        "https://huggingface.co/csukuangfj/sherpa-onnx-zipformer-vi-int8-2025-04-20/resolve/main"
    private const val WHISPER_BASE_HF_BASE =
        "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main"

    private val supertonic3RemoteFiles: List<ModelPackRemoteFile> =
        listOf(
            ModelPackRemoteFile(
                relativePath = "onnx/duration_predictor.onnx",
                downloadUrl = "$SUPERTONIC3_HF_BASE/onnx/duration_predictor.onnx",
                sizeBytes = 3_700_147L,
                checksumSha256 = "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db",
            ),
            ModelPackRemoteFile(
                relativePath = "onnx/text_encoder.onnx",
                downloadUrl = "$SUPERTONIC3_HF_BASE/onnx/text_encoder.onnx",
                sizeBytes = 36_416_150L,
                checksumSha256 = "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff",
            ),
            ModelPackRemoteFile(
                relativePath = "onnx/vector_estimator.onnx",
                downloadUrl = "$SUPERTONIC3_HF_BASE/onnx/vector_estimator.onnx",
                sizeBytes = 256_534_781L,
                checksumSha256 = "883ac868ea0275ef0e991524dc64f16b3c0376efd7c320af6b53f5b780d7c61c",
            ),
            ModelPackRemoteFile(
                relativePath = "onnx/vocoder.onnx",
                downloadUrl = "$SUPERTONIC3_HF_BASE/onnx/vocoder.onnx",
                sizeBytes = 101_424_195L,
                checksumSha256 = "085de76dd8e8d5836d6ca66826601f615939218f90e519f70ee8a36ed2a4c4ba",
            ),
            ModelPackRemoteFile(
                relativePath = "onnx/tts.json",
                downloadUrl = "$SUPERTONIC3_HF_BASE/onnx/tts.json",
                sizeBytes = 8_253L,
                checksumSha256 = "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09",
            ),
            ModelPackRemoteFile(
                relativePath = "onnx/unicode_indexer.json",
                downloadUrl = "$SUPERTONIC3_HF_BASE/onnx/unicode_indexer.json",
                sizeBytes = 277_676L,
                checksumSha256 = "9bf7346e43883a81f8645c81224f786d43c5b57f3641f6e7671a7d6c493cb24f",
            ),
            ModelPackRemoteFile(
                relativePath = "voice_styles/F1.json",
                downloadUrl = "$SUPERTONIC3_HF_BASE/voice_styles/F1.json",
                sizeBytes = 292_046L,
                checksumSha256 = "bbdec6ee00231c2c742ad05483df5334cab3b52fda3ba38e6a07059c4563dbc2",
            ),
            ModelPackRemoteFile(
                relativePath = "voice_styles/M1.json",
                downloadUrl = "$SUPERTONIC3_HF_BASE/voice_styles/M1.json",
                sizeBytes = 291_748L,
                checksumSha256 = "e35604687f5d23694b8e91593a93eec0e4eca6c0b02bb8ed69139ab2ea6b0a5b",
            ),
        )

    private val vieneuNanoRemoteFiles: List<ModelPackRemoteFile> =
        listOf(
            ModelPackRemoteFile(
                relativePath = "onnx_int8/config.json",
                downloadUrl = "$VIENEU_HF_BASE/onnx_int8/config.json",
                sizeBytes = 2_152L,
                checksumSha256 = "a9f8d9c4b4736448ab355d1a98cfe48f5e39aecf2916c37b0806c228612e9a2d",
            ),
            ModelPackRemoteFile(
                relativePath = "onnx_int8/tokenizer.json",
                downloadUrl = "$VIENEU_HF_BASE/onnx_int8/tokenizer.json",
                sizeBytes = 22_320L,
                checksumSha256 = "6cc6bcbe380b8c37bd9f2514e37c5dfa3e00e122c6e3125dae5c4afe48e39158",
            ),
            ModelPackRemoteFile(
                relativePath = "onnx_int8/vieneu_acoustic_cached.onnx",
                downloadUrl = "$VIENEU_HF_BASE/onnx_int8/vieneu_acoustic_cached.onnx",
                sizeBytes = 7_207_223L,
                checksumSha256 = "f631e3387c788c3d8b9a5ac5df94952af5bc4c4d1049ff8a751e76a246fff2d4",
            ),
            ModelPackRemoteFile(
                relativePath = "onnx_int8/vieneu_backbone_shared.data",
                downloadUrl = "$VIENEU_HF_BASE/onnx_int8/vieneu_backbone_shared.data",
                sizeBytes = 103_891_968L,
                checksumSha256 = "bb683925f7c8d826fadca4f8a0252ae4d5fc5b7837c14f6857e18f4c6666588d",
            ),
            ModelPackRemoteFile(
                relativePath = "onnx_int8/vieneu_decode_step.onnx",
                downloadUrl = "$VIENEU_HF_BASE/onnx_int8/vieneu_decode_step.onnx",
                sizeBytes = 1_062_040L,
                checksumSha256 = "2c5b30bd8ccb751c58d651f44c074df10c4113efd08719adaa8e3dec6a6ce2ca",
            ),
            ModelPackRemoteFile(
                relativePath = "onnx_int8/vieneu_prefill.onnx",
                downloadUrl = "$VIENEU_HF_BASE/onnx_int8/vieneu_prefill.onnx",
                sizeBytes = 1_090_823L,
                checksumSha256 = "c6a80dabf67c820de798f8deb7d4e0f37d81b5d76e33fbe20ab5a67f2d371f4e",
            ),
            ModelPackRemoteFile(
                relativePath = "onnx_int8/vieneu_v3_heads.npz",
                downloadUrl = "$VIENEU_HF_BASE/onnx_int8/vieneu_v3_heads.npz",
                sizeBytes = 52_219_622L,
                checksumSha256 = "fb22484baa424bbb775133a6e5f0d00d6299b2b256fbe3312a864b85b9aed01e",
            ),
        )

    private val zipformerViRemoteFiles: List<ModelPackRemoteFile> =
        listOf(
            ModelPackRemoteFile(
                relativePath = "encoder-epoch-12-avg-8.int8.onnx",
                downloadUrl = "$ZIPFORMER_VI_HF_BASE/encoder-epoch-12-avg-8.int8.onnx",
                sizeBytes = 70_876_129L,
                checksumSha256 = "b3abdef7a660fea7faf5e076b3c7613b0fc98406707103784d018189bb522124",
            ),
            ModelPackRemoteFile(
                relativePath = "decoder-epoch-12-avg-8.onnx",
                downloadUrl = "$ZIPFORMER_VI_HF_BASE/decoder-epoch-12-avg-8.onnx",
                sizeBytes = 5_165_084L,
                checksumSha256 = "d1d27cca84c824a8acf5ce6edf0f2c0880cfe295d2e69b95134de1707e1d9998",
            ),
            ModelPackRemoteFile(
                relativePath = "joiner-epoch-12-avg-8.int8.onnx",
                downloadUrl = "$ZIPFORMER_VI_HF_BASE/joiner-epoch-12-avg-8.int8.onnx",
                sizeBytes = 1_033_417L,
                checksumSha256 = "38ec49e1c18e4feb0cad4de13e25c83a866cf56f4a66f22e8ff579d591a69a46",
            ),
            ModelPackRemoteFile(
                relativePath = "tokens.txt",
                downloadUrl = "$ZIPFORMER_VI_HF_BASE/tokens.txt",
                sizeBytes = 25_847L,
                checksumSha256 = "f536d03c2e95ebd2930cf0abec88e823bd17d3c1933da7ae6a82db3b80605e15",
            ),
            ModelPackRemoteFile(
                relativePath = "bpe.model",
                downloadUrl = "$ZIPFORMER_VI_HF_BASE/bpe.model",
                sizeBytes = 270_695L,
                checksumSha256 = "289dbb44527c13c419ae3a4d8ce6a349f01a97f8777e69934a77e3692d2f10db",
            ),
        )

    private val whisperBaseRemoteFiles: List<ModelPackRemoteFile> =
        listOf(
            ModelPackRemoteFile(
                relativePath = "base-encoder.int8.onnx",
                downloadUrl = "$WHISPER_BASE_HF_BASE/base-encoder.int8.onnx",
                sizeBytes = 29_120_534L,
                checksumSha256 = "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11",
            ),
            ModelPackRemoteFile(
                relativePath = "base-decoder.int8.onnx",
                downloadUrl = "$WHISPER_BASE_HF_BASE/base-decoder.int8.onnx",
                sizeBytes = 130_672_026L,
                checksumSha256 = "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d",
            ),
            ModelPackRemoteFile(
                relativePath = "base-tokens.txt",
                downloadUrl = "$WHISPER_BASE_HF_BASE/base-tokens.txt",
                sizeBytes = 816_730L,
                checksumSha256 = "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
            ),
        )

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
                sizeBytes = 398_944_996L,
                checksumSha256 = "005fca38c92c25b22678a3ad2ddd8228596c0c0d39490d1df97317f3bb9812f4",
                fileName = SPEECH_TTS_SUPERTONIC3_PACK_ID,
                localFileName = SPEECH_TTS_SUPERTONIC3_PACK_ID,
                downloadUrl = supertonic3RemoteFiles.first().downloadUrl,
                licenseSpdx = "OpenRAIL-M",
                requiresCustomMirror = false,
                customMirrorNoticeVi = null,
                packRole = ModelPackRole.SPEECH_TTS,
                archiveFormat = ModelPackArchiveFormat.MULTI_FILE_MANIFEST,
                extractedSizeBytes = 398_944_996L,
                supportedLanguages =
                    setOf(
                        LanguageCode.VI,
                        LanguageCode.EN,
                        LanguageCode.JA,
                        LanguageCode.KO,
                        LanguageCode.ZH,
                        LanguageCode.FR,
                    ),
                remoteFiles = supertonic3RemoteFiles,
                speechManifest =
                    OnnxSpeechPackManifest(
                        packId = SPEECH_TTS_SUPERTONIC3_PACK_ID,
                        onnxFiles =
                            listOf(
                                "onnx/duration_predictor.onnx",
                                "onnx/text_encoder.onnx",
                                "onnx/vector_estimator.onnx",
                                "onnx/vocoder.onnx",
                            ),
                        sampleRateHz = 44_100,
                        tokensFile = "onnx/unicode_indexer.json",
                        entryModel = "onnx/text_encoder.onnx",
                    ),
            ),
            ModelPackDescriptor(
                id = SPEECH_TTS_VIENEU_NANO_PACK_ID,
                tier = ModelPackTier.TARGET_LANGUAGE,
                targetLanguage = null,
                displayName = "Giọng đọc Việt–Anh tự nhiên (VieNeu-TTS Nano)",
                version = "1.0.0",
                sizeBytes = 165_496_148L,
                checksumSha256 = "c73e7f2b770a3d27fdb29378716d66fcf05917fd9409e298c176f25bde3c3559",
                fileName = SPEECH_TTS_VIENEU_NANO_PACK_ID,
                localFileName = SPEECH_TTS_VIENEU_NANO_PACK_ID,
                downloadUrl = vieneuNanoRemoteFiles.first().downloadUrl,
                licenseSpdx = "Apache-2.0",
                requiresCustomMirror = false,
                customMirrorNoticeVi = null,
                packRole = ModelPackRole.SPEECH_TTS,
                archiveFormat = ModelPackArchiveFormat.MULTI_FILE_MANIFEST,
                extractedSizeBytes = 165_496_148L,
                supportedLanguages = setOf(LanguageCode.VI, LanguageCode.EN),
                remoteFiles = vieneuNanoRemoteFiles,
                speechManifest =
                    OnnxSpeechPackManifest(
                        packId = SPEECH_TTS_VIENEU_NANO_PACK_ID,
                        onnxFiles =
                            listOf(
                                "onnx_int8/vieneu_prefill.onnx",
                                "onnx_int8/vieneu_decode_step.onnx",
                                "onnx_int8/vieneu_acoustic_cached.onnx",
                            ),
                        sampleRateHz = 24_000,
                        tokensFile = "onnx_int8/tokenizer.json",
                        entryModel = "onnx_int8/vieneu_prefill.onnx",
                    ),
            ),
            ModelPackDescriptor(
                id = SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                tier = ModelPackTier.TARGET_LANGUAGE,
                targetLanguage = null,
                displayName = "Nhận dạng giọng Việt siêu nhẹ (Zipformer)",
                version = "1.0.0",
                sizeBytes = 77_371_172L,
                checksumSha256 = "ec1df0ccc9265b95bdbe32026cd15c684cf40ec8eeb201e0ba7867b320615ab0",
                fileName = SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                localFileName = SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                downloadUrl = zipformerViRemoteFiles.first().downloadUrl,
                licenseSpdx = "Apache-2.0",
                requiresCustomMirror = false,
                customMirrorNoticeVi = null,
                packRole = ModelPackRole.SPEECH_ASR,
                archiveFormat = ModelPackArchiveFormat.MULTI_FILE_MANIFEST,
                extractedSizeBytes = 77_371_172L,
                supportedLanguages = setOf(LanguageCode.VI),
                remoteFiles = zipformerViRemoteFiles,
                speechManifest =
                    OnnxSpeechPackManifest(
                        packId = SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                        onnxFiles =
                            listOf(
                                "encoder-epoch-12-avg-8.int8.onnx",
                                "decoder-epoch-12-avg-8.onnx",
                                "joiner-epoch-12-avg-8.int8.onnx",
                            ),
                        sampleRateHz = 16_000,
                        tokensFile = "tokens.txt",
                        entryModel = "encoder-epoch-12-avg-8.int8.onnx",
                    ),
            ),
            ModelPackDescriptor(
                id = SPEECH_ASR_WHISPER_BASE_PACK_ID,
                tier = ModelPackTier.TARGET_LANGUAGE,
                targetLanguage = null,
                displayName = "Nhận dạng giọng nói 6 ngôn ngữ (Whisper Base)",
                version = "1.0.0",
                sizeBytes = 160_609_290L,
                checksumSha256 = "c60da1c9c86b520adaafdf1788c05998c97d10e7c1355fcb41dbba5f2422c1dc",
                fileName = SPEECH_ASR_WHISPER_BASE_PACK_ID,
                localFileName = SPEECH_ASR_WHISPER_BASE_PACK_ID,
                downloadUrl = whisperBaseRemoteFiles.first().downloadUrl,
                licenseSpdx = "MIT",
                requiresCustomMirror = false,
                customMirrorNoticeVi = null,
                packRole = ModelPackRole.SPEECH_ASR,
                archiveFormat = ModelPackArchiveFormat.MULTI_FILE_MANIFEST,
                extractedSizeBytes = 160_609_290L,
                supportedLanguages =
                    setOf(
                        LanguageCode.VI,
                        LanguageCode.EN,
                        LanguageCode.JA,
                        LanguageCode.KO,
                        LanguageCode.ZH,
                        LanguageCode.FR,
                    ),
                remoteFiles = whisperBaseRemoteFiles,
                speechManifest =
                    OnnxSpeechPackManifest(
                        packId = SPEECH_ASR_WHISPER_BASE_PACK_ID,
                        onnxFiles =
                            listOf(
                                "base-encoder.int8.onnx",
                                "base-decoder.int8.onnx",
                            ),
                        sampleRateHz = 16_000,
                        tokensFile = "base-tokens.txt",
                        entryModel = "base-encoder.int8.onnx",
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

    fun speechPackDescriptors(): List<ModelPackDescriptor> = entries.filter { isSpeechPack(it) && it.isDirectoryPack }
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
        diskResumeBytes: Long = 0L,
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

        val persistedResumedBytes =
            if (existing != null &&
                existing.version == descriptor.version &&
                existing.checksumSha256.equals(descriptor.checksumSha256, ignoreCase = true) &&
                existing.downloadedBytes in 0L..descriptor.sizeBytes
            ) {
                existing.downloadedBytes
            } else {
                0L
            }
        val resumedBytes = maxOf(persistedResumedBytes, diskResumeBytes.coerceIn(0L, descriptor.sizeBytes))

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
