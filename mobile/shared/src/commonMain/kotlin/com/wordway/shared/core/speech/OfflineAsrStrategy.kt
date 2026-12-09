package com.wordway.shared.core.speech

import com.wordway.shared.contracts.TargetLanguageCode
import com.wordway.shared.core.TargetLanguage
import kotlinx.serialization.Serializable

/**
 * Offline ASR handling per target language (PRD F-54):
 * English runs LiteRT on-device ASR; Japanese/Korean/Chinese/French fall back to OS offline ASR
 * or keyboard input while still playing bilingual TTS.
 */
@Serializable
enum class OfflineAsrStrategy {
    LITERT_ON_DEVICE,
    OS_OFFLINE_OR_KEYBOARD_FALLBACK,
}

fun offlineAsrStrategy(targetLanguage: TargetLanguage): OfflineAsrStrategy =
    when (targetLanguage) {
        TargetLanguageCode.EN -> OfflineAsrStrategy.LITERT_ON_DEVICE
        TargetLanguageCode.JA,
        TargetLanguageCode.KO,
        TargetLanguageCode.ZH,
        TargetLanguageCode.FR,
        -> OfflineAsrStrategy.OS_OFFLINE_OR_KEYBOARD_FALLBACK
    }
