package com.wordway.shared.core.speech

import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackRole

data class ResolvedSpeechPack(
    val packId: String,
    val directoryPath: String,
)

/**
 * Shared ONNX speech pack routing policy across Android and iOS (ADR-0010, ADR-0013):
 * - TTS: honors an installed preferred pack that supports the requested language (ignoring any
 *   removed/legacy persisted pack IDs cleanly); otherwise resolves `tts-supertonic3-multilang-v1`
 *   across its 5 supported Wordway languages (`vi, en, ja, ko, fr`), returning `null` for `zh`
 *   or uninstalled states so Chinese and fallback requests route cleanly to OS TTS.
 * - ASR: prefers lightweight `asr-zipformer-vi-30m-v1` for VI when installed, falling back to
 *   `asr-whisper-base-multilang-v1` (and using Whisper Base for EN/JA/KO/ZH/FR), returning `null`
 *   for instant OS ASR fallback.
 */
object OnnxSpeechPackRouter {
    private val SUPERTONIC3_LANGUAGES =
        setOf(
            LanguageCode.VI,
            LanguageCode.EN,
            LanguageCode.JA,
            LanguageCode.KO,
            LanguageCode.FR,
        )

    fun parseLanguageTag(languageTag: String): LanguageCode? {
        val primary =
            languageTag
                .trim()
                .lowercase()
                .substringBefore('-')
                .substringBefore('_')
        return when (primary) {
            "vi" -> LanguageCode.VI
            "en" -> LanguageCode.EN
            "ja" -> LanguageCode.JA
            "ko" -> LanguageCode.KO
            "zh" -> LanguageCode.ZH
            "fr" -> LanguageCode.FR
            else -> null
        }
    }

    fun supportsTtsLanguage(
        packId: String,
        language: LanguageCode,
    ): Boolean {
        val descriptor = ModelPackCatalog.descriptorFor(packId)
        if (descriptor != null) {
            return descriptor.packRole == ModelPackRole.SPEECH_TTS &&
                descriptor.isDirectoryPack &&
                language in descriptor.supportedLanguages
        }
        return when (packId) {
            ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID -> language in SUPERTONIC3_LANGUAGES
            else -> false
        }
    }

    fun resolveTtsPack(
        language: LanguageCode,
        preferredPackId: String? = null,
        directoryLookup: (String) -> String?,
    ): ResolvedSpeechPack? {
        fun tryPack(packId: String): ResolvedSpeechPack? {
            if (!supportsTtsLanguage(packId, language)) return null
            val path = directoryLookup(packId)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return ResolvedSpeechPack(packId = packId, directoryPath = path)
        }

        val normalizedPreferred = preferredPackId?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedPreferred != null) {
            tryPack(normalizedPreferred)?.let { return it }
        }

        return tryPack(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID)
    }

    fun resolveAsrPack(
        language: LanguageCode,
        directoryLookup: (String) -> String?,
    ): ResolvedSpeechPack? {
        fun tryPack(packId: String): ResolvedSpeechPack? {
            val path = directoryLookup(packId)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return ResolvedSpeechPack(packId = packId, directoryPath = path)
        }

        return when (language) {
            LanguageCode.VI ->
                tryPack(ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID)
                    ?: tryPack(ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID)

            LanguageCode.EN,
            LanguageCode.JA,
            LanguageCode.KO,
            LanguageCode.ZH,
            LanguageCode.FR,
            -> tryPack(ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID)
        }
    }
}
