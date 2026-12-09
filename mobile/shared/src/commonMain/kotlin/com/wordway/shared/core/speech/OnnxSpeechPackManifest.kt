package com.wordway.shared.core.speech

import com.wordway.shared.core.packs.VERIFIED_ARCHIVE_MARKER_FILE
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Canonical cross-platform `manifest.json` contract for extracted ONNX speech `ModelPack`
 * directories across KMP, Android, and iOS (ADR-0010).
 *
 * Strictly uses canonical `snake_case` field names (`pack_id`, `onnx_files`, `sample_rate_hz`,
 * optional `tokens_file`, optional `entry_model`) and rejects blank, malformed, or path-traversal
 * entries fail-closed.
 */
@Serializable
data class OnnxSpeechPackManifest(
    @SerialName("pack_id")
    val packId: String,
    @SerialName("onnx_files")
    val onnxFiles: List<String>,
    @SerialName("sample_rate_hz")
    val sampleRateHz: Int,
    @SerialName("tokens_file")
    val tokensFile: String? = null,
    @SerialName("entry_model")
    val entryModel: String? = null,
) {
    /**
     * Ordered relative `.onnx` model paths with [entryModel] first (when present) followed by
     * distinct [onnxFiles] entries.
     */
    val orderedOnnxFiles: List<String>
        get() =
            buildList {
                entryModel?.let(::add)
                addAll(onnxFiles)
            }.distinct()

    /**
     * Serializes this manifest into canonical `snake_case` JSON (`pack_id`, `onnx_files`,
     * `sample_rate_hz`, optional `tokens_file` and `entry_model`).
     */
    fun toJson(): String = encodeJson.encodeToString(serializer(), this)

    companion object {
        const val MANIFEST_FILE_NAME: String = "manifest.json"
        const val MIN_SAMPLE_RATE_HZ: Int = 8_000
        const val MAX_SAMPLE_RATE_HZ: Int = 48_000

        private val json =
            Json {
                ignoreUnknownKeys = true
            }

        private val encodeJson =
            Json {
                encodeDefaults = false
            }

        fun parseJson(
            raw: String,
            expectedPackId: String? = null,
        ): OnnxSpeechPackManifest? {
            if (raw.isBlank()) return null
            val decoded =
                runCatching {
                    json.decodeFromString(serializer(), raw)
                }.getOrNull() ?: return null

            val normalizedPackId = decoded.packId.trim()
            if (normalizedPackId.isEmpty()) return null
            val normalizedExpected = expectedPackId?.trim()?.takeIf { it.isNotEmpty() }
            if (normalizedExpected != null && normalizedPackId != normalizedExpected) {
                return null
            }

            if (decoded.sampleRateHz !in MIN_SAMPLE_RATE_HZ..MAX_SAMPLE_RATE_HZ) {
                return null
            }

            if (decoded.onnxFiles.isEmpty()) return null
            val normalizedOnnxFiles = mutableListOf<String>()
            for (rawPath in decoded.onnxFiles) {
                val safePath = normalizeRelativePath(rawPath, requireOnnxExtension = true) ?: return null
                normalizedOnnxFiles.add(safePath)
            }

            val normalizedEntryModel =
                if (decoded.entryModel != null) {
                    normalizeRelativePath(decoded.entryModel, requireOnnxExtension = true) ?: return null
                } else {
                    null
                }

            val normalizedTokensFile =
                if (decoded.tokensFile != null) {
                    normalizeRelativePath(decoded.tokensFile, requireOnnxExtension = false) ?: return null
                } else {
                    null
                }

            return OnnxSpeechPackManifest(
                packId = normalizedPackId,
                onnxFiles = normalizedOnnxFiles.distinct(),
                sampleRateHz = decoded.sampleRateHz,
                tokensFile = normalizedTokensFile,
                entryModel = normalizedEntryModel,
            )
        }

        fun normalizeRelativePath(
            rawPath: String,
            requireOnnxExtension: Boolean,
        ): String? {
            val trimmed = rawPath.trim()
            if (trimmed.isEmpty()) return null
            if (trimmed.contains('\u0000') ||
                trimmed.startsWith("/") ||
                trimmed.startsWith("\\") ||
                trimmed.contains('\\')
            ) {
                return null
            }
            val withoutTrailingSlashes = trimmed.trimEnd('/')
            if (withoutTrailingSlashes.isEmpty()) return null

            val segments = withoutTrailingSlashes.split('/')
            for ((index, segment) in segments.withIndex()) {
                if (segment.isEmpty() || segment == "." || segment == "..") {
                    return null
                }
                if (index == 0 && segment.contains(':')) {
                    return null
                }
                if (segment == VERIFIED_ARCHIVE_MARKER_FILE) {
                    return null
                }
            }
            val normalized = segments.joinToString("/")
            if (requireOnnxExtension && !normalized.lowercase().endsWith(".onnx")) {
                return null
            }
            return normalized
        }
    }
}
