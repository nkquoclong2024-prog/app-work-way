package com.wordway.shared.core

import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.ask.ThinkingStage
import com.wordway.shared.core.minigame.MinigameKind
import com.wordway.shared.core.moments.DirectMomentTtl
import com.wordway.shared.core.packs.DeviceLimitation
import com.wordway.shared.core.packs.ModelPackCatalog
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Shared Vietnamese display labels, BCP-47 speech locales, and calendar weekday formatting
 * used consistently across Android and iOS.
 */
object WordwayDisplayLabels {
    /**
     * Learner-facing v1.0 target languages verified end-to-end across Gemma 4, Supertonic 3 ONNX
     * TTS, and Whisper-base ASR (`ADR-0014`). `TargetLanguage.ZH` remains in canonical enums and
     * wire/DB schemas for compatibility while hidden from v1.0 learner pickers.
     */
    val supportedV1TargetLanguages: List<TargetLanguage> =
        listOf(
            TargetLanguage.EN,
            TargetLanguage.JA,
            TargetLanguage.KO,
            TargetLanguage.FR,
        )

    fun levelScaleName(targetLanguage: TargetLanguage): String = ProficiencyScale.levelScaleName(targetLanguage)

    fun levelCode(
        targetLanguage: TargetLanguage,
        level: Level,
    ): String = ProficiencyScale.levelCode(targetLanguage, level)

    fun difficultyCode(
        targetLanguage: TargetLanguage,
        difficulty: Difficulty,
    ): String = ProficiencyScale.difficultyCode(targetLanguage, difficulty)

    fun levelDescriptionVi(level: Level): String = ProficiencyScale.levelDescriptionVi(level)

    fun trackBadge(
        targetLanguage: TargetLanguage,
        level: Level,
    ): String = ProficiencyScale.trackBadge(targetLanguage, level)

    fun normalizeDifficultyToken(raw: String): Difficulty? = ProficiencyScale.normalizeDifficultyToken(raw)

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

    fun ttsSamplePhrase(language: LanguageCode): String =
        when (language) {
            LanguageCode.VI -> "Xin chào! Cùng Wordway luyện phát âm nhé."
            LanguageCode.EN -> "Hello! Let's practice English together."
            LanguageCode.JA -> "こんにちは、一緒に日本語を練習しましょう。"
            LanguageCode.KO -> "안녕하세요, 함께 한국어를 연습해 봐요."
            LanguageCode.ZH -> "你好，我们一起练习中文吧。"
            LanguageCode.FR -> "Bonjour ! Pratiquons le français ensemble."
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

    fun minigameSubtitleVi(kind: MinigameKind): String =
        when (kind) {
            MinigameKind.ARCADE_BLITZ -> "Chọn nhanh từ đúng trong 60 giây."
            MinigameKind.MATCH_PHOTO_TERM -> "Ghép từ đúng với ảnh đã chụp."
            MinigameKind.LISTEN_AND_PICK -> "Nghe phát âm và chọn đúng ảnh."
            MinigameKind.SAY_THE_WORD -> "Nhìn ảnh và đọc to từ vựng."
            MinigameKind.MEMORY_FLIP -> "Lật cặp ảnh và từ trùng nhau."
            MinigameKind.LETTER_SCRAMBLE -> "Xếp chữ cái thành từ đúng."
            MinigameKind.FILL_IN_THE_BLANK -> "Điền từ còn thiếu vào câu ví dụ."
            MinigameKind.OBJECT_HUNT -> "Hướng camera tìm đúng đồ vật."
        }

    fun thinkingStageLabelVi(
        stage: ThinkingStage,
        hasPhoto: Boolean,
        detectedTerm: String? = null,
    ): String {
        val cleanTerm = detectedTerm?.trim()?.takeIf { it.isNotEmpty() }
        return when (stage) {
            ThinkingStage.PREPARING_MEDIA ->
                if (hasPhoto) "Đang chuẩn bị ảnh chụp..." else "Đang chuẩn bị câu hỏi..."
            ThinkingStage.RUNNING_ON_DEVICE ->
                if (hasPhoto) "Đang phân tích ảnh trên máy..." else "Đang suy nghĩ trên máy..."
            ThinkingStage.CONTACTING_CLOUD ->
                if (hasPhoto) "Đang gửi ảnh lên AI đám mây..." else "Đang hỏi AI đám mây..."
            ThinkingStage.OBJECT_DETECTED ->
                if (cleanTerm != null) {
                    "Đã nhận ra \"$cleanTerm\"..."
                } else {
                    "Đã nhận diện vật thể..."
                }
            ThinkingStage.BUILDING_CARDS ->
                "Đang tạo thẻ từ vựng và ví dụ..."
        }
    }

    fun directMomentTtlVi(ttl: DirectMomentTtl): String =
        when (ttl) {
            DirectMomentTtl.HOURS_24 -> "24 giờ"
            DirectMomentTtl.DAYS_7 -> "7 ngày"
            DirectMomentTtl.DAYS_30 -> "30 ngày"
        }

    fun modelPackTierVi(tier: ModelPackTier): String =
        when (tier) {
            ModelPackTier.CORE_OFFLINE -> "Gói lõi ngoại tuyến"
            ModelPackTier.TARGET_LANGUAGE -> "Gói ngôn ngữ"
            ModelPackTier.PRONUNCIATION_PAM -> "Gói chấm phát âm"
        }

    fun offlinePackFriendlyTitleVi(packId: String): String =
        when (packId) {
            ModelPackCatalog.CORE_OFFLINE_PACK_ID -> "AI Tiêu chuẩn"
            ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID -> "AI Cao cấp"
            ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID -> "Giọng đọc ngoại tuyến"
            ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID -> "Nghe giọng Việt"
            ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID -> "Nghe đa ngôn ngữ"
            else -> "Gói AI ngoại tuyến"
        }

    fun offlinePackFriendlySubtitleVi(packId: String): String =
        when (packId) {
            ModelPackCatalog.CORE_OFFLINE_PACK_ID -> "Nhanh, gọn nhẹ trên máy"
            ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID -> "Giải thích sâu · máy từ 8 GB RAM"
            ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID -> "Phát âm tự nhiên 5 ngôn ngữ không cần mạng"
            ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID -> "Hỏi bài bằng tiếng Việt không cần mạng"
            ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID -> "Luyện nói và Kiểm tra nhận từ không cần mạng"
            else -> "Hỗ trợ học ngoại tuyến riêng tư ngay trên thiết bị"
        }

    fun formatSessionDuration(elapsedSeconds: Int): String {
        val safe = elapsedSeconds.coerceAtLeast(0)
        val minutes = safe / 60
        val seconds = safe % 60
        return "$minutes:${seconds.toString().padStart(2, '0')}"
    }

    fun deviceLimitationVi(limitation: DeviceLimitation): String =
        when (limitation) {
            DeviceLimitation.INSUFFICIENT_RAM -> "RAM thiết bị thấp"
            DeviceLimitation.INSUFFICIENT_JETSAM_HEADROOM -> "Bộ nhớ khả dụng hạn chế"
            DeviceLimitation.INSUFFICIENT_STORAGE -> "Dung lượng trống chưa đủ"
            DeviceLimitation.NO_NPU_ACCELERATOR -> "Chưa có bộ tăng tốc AI phần cứng"
            DeviceLimitation.BENCHMARK_LATENCY_HIGH -> "Độ trễ chạy ngoại tuyến cao"
            DeviceLimitation.OS_VERSION_UNSUPPORTED -> "Phiên bản hệ điều hành chưa được hỗ trợ"
        }

    fun formatBytesVi(bytes: Long): String {
        val clamped = bytes.coerceAtLeast(0L)
        return when {
            clamped >= BYTES_PER_GB -> "${formatFixedDecimals(clamped.toDouble() / BYTES_PER_GB, 2)} GB"
            clamped >= BYTES_PER_MB -> "${formatFixedDecimals(clamped.toDouble() / BYTES_PER_MB, 1)} MB"
            clamped >= BYTES_PER_KB -> "${clamped / BYTES_PER_KB} KB"
            else -> "$clamped B"
        }
    }

    fun formatTransferSpeedVi(bytesPerSecond: Long): String =
        when {
            bytesPerSecond <= 0L -> "Đang kết nối..."
            bytesPerSecond >= BYTES_PER_MB ->
                "${formatFixedDecimals(bytesPerSecond.toDouble() / BYTES_PER_MB, 1)} MB/s"
            bytesPerSecond >= BYTES_PER_KB -> "${bytesPerSecond / BYTES_PER_KB} KB/s"
            else -> "$bytesPerSecond B/s"
        }

    fun formatEtaVi(etaSeconds: Long?): String {
        if (etaSeconds == null || etaSeconds <= 0L) return ""
        val hours = etaSeconds / 3_600L
        val minutes = (etaSeconds % 3_600L) / 60L
        val seconds = etaSeconds % 60L
        return when {
            hours > 0L -> "${hours}g ${minutes}p"
            minutes > 0L -> "${minutes}p ${seconds}s"
            else -> "${seconds}s"
        }
    }

    private const val BYTES_PER_KB = 1_024L
    private const val BYTES_PER_MB = 1_024L * 1_024L
    private const val BYTES_PER_GB = 1_024L * 1_024L * 1_024L

    private fun formatFixedDecimals(
        value: Double,
        decimals: Int,
    ): String {
        var factor = 1L
        repeat(decimals) { factor *= 10L }
        val scaled = (value * factor.toDouble()).roundToLong()
        val whole = scaled / factor
        val frac = abs(scaled % factor).toString().padStart(decimals, '0')
        return "$whole.$frac"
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
