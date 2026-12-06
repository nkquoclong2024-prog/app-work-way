package com.wordway.shared.core

import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.moments.DirectMomentTtl

/**
 * Shared Vietnamese display labels, BCP-47 speech locales, and calendar weekday formatting
 * used consistently across Android and iOS.
 */
object WordwayDisplayLabels {
    fun targetLanguageNameVi(language: TargetLanguage): String =
        when (language) {
            TargetLanguage.EN -> "Tiếng Anh"
            TargetLanguage.JA -> "Tiếng Nhật"
            TargetLanguage.KO -> "Tiếng Hàn"
            TargetLanguage.ZH -> "Tiếng Trung"
            TargetLanguage.FR -> "Tiếng Pháp"
        }

    fun languageNameVi(language: LanguageCode): String =
        when (language) {
            LanguageCode.VI -> "Tiếng Việt"
            LanguageCode.EN -> "Tiếng Anh"
            LanguageCode.JA -> "Tiếng Nhật"
            LanguageCode.KO -> "Tiếng Hàn"
            LanguageCode.ZH -> "Tiếng Trung"
            LanguageCode.FR -> "Tiếng Pháp"
        }

    fun speechLocaleTag(language: TargetLanguage): String =
        when (language) {
            TargetLanguage.EN -> "en-US"
            TargetLanguage.JA -> "ja-JP"
            TargetLanguage.KO -> "ko-KR"
            TargetLanguage.ZH -> "zh-CN"
            TargetLanguage.FR -> "fr-FR"
        }

    fun partOfSpeechVi(partOfSpeech: PartOfSpeech): String =
        when (partOfSpeech) {
            PartOfSpeech.NOUN -> "danh từ"
            PartOfSpeech.VERB -> "động từ"
            PartOfSpeech.ADJECTIVE -> "tính từ"
            PartOfSpeech.ADVERB -> "trạng từ"
            PartOfSpeech.PHRASE -> "cụm từ"
            PartOfSpeech.INTERJECTION -> "thán từ"
            PartOfSpeech.PREPOSITION -> "giới từ"
            PartOfSpeech.CONJUNCTION -> "liên từ"
            PartOfSpeech.PRONOUN -> "đại từ"
            PartOfSpeech.NUMERAL -> "số từ"
            PartOfSpeech.OTHER -> "từ vựng"
        }

    fun personaShortLabelVi(persona: Persona): String =
        when (persona) {
            Persona.BUDDY -> "Bạn đồng hành"
            Persona.COACH -> "Gia sư"
            Persona.TRAVELER -> "Du lịch"
        }

    fun directMomentTtlVi(ttl: DirectMomentTtl): String =
        when (ttl) {
            DirectMomentTtl.HOURS_24 -> "24 giờ"
            DirectMomentTtl.DAYS_7 -> "7 ngày"
            DirectMomentTtl.DAYS_30 -> "30 ngày"
        }

    /**
     * Converts an ISO local date (`YYYY-MM-DD`) to its Vietnamese short weekday (`T2`..`CN`)
     * using Sakamoto's algorithm (pure Kotlin, identical across JVM/Android/iOS).
     */
    fun weekdayLabelVi(isoLocalDate: String): String {
        val parts = isoLocalDate.trim().split('-')
        if (parts.size != 3) return ""
        val yRaw = parts[0].toIntOrNull() ?: return ""
        val m = parts[1].toIntOrNull() ?: return ""
        val d = parts[2].toIntOrNull() ?: return ""
        if (m !in 1..12 || d !in 1..31) return ""
        val offsets = intArrayOf(0, 3, 2, 5, 0, 3, 5, 1, 4, 6, 2, 4)
        val y = if (m < 3) yRaw - 1 else yRaw
        val dowSundayZero = (y + y / 4 - y / 100 + y / 400 + offsets[m - 1] + d) % 7
        return when (dowSundayZero) {
            0 -> "CN"
            1 -> "T2"
            2 -> "T3"
            3 -> "T4"
            4 -> "T5"
            5 -> "T6"
            6 -> "T7"
            else -> ""
        }
    }
}
