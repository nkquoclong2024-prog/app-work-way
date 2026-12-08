package com.wordway.shared.core.speech

import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.PhonemeAssessment
import com.wordway.shared.contracts.PronunciationAssessment
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.cards.TermNormalizer
import kotlinx.serialization.Serializable

/**
 * Pure ASR lexical check (F-54, F-68).
 * Per GLOSSARY.md, WordCheck strictly evaluates whether the expected word was spoken
 * and NEVER produces a PronunciationAssessment Band (GOOD / CLOSE / NEEDS_PRACTICE).
 */
@Serializable
data class WordCheckOutcome(
    val matched: Boolean,
    val normalizedExpected: String,
    val normalizedSpoken: String,
)

object WordCheckEvaluator {
    private val PUNCTUATION_REGEX = Regex("""[^\p{L}\p{N}\s]""")
    private val FRENCH_PRESERVE_APOSTROPHE_REGEX = Regex("""[^\p{L}\p{N}\s'’]""")
    private val WHITESPACE_REGEX = Regex("""\s+""")

    fun evaluate(
        expectedTerm: String,
        spokenTranscript: String,
        targetLanguage: TargetLanguage,
    ): WordCheckOutcome {
        val expectedClean = clean(expectedTerm, targetLanguage)
        val spokenClean = clean(spokenTranscript, targetLanguage)
        val matched =
            if (targetLanguage == TargetLanguage.JA || targetLanguage == TargetLanguage.ZH) {
                val expectedCompact = expectedClean.replace(" ", "")
                val spokenCompact = spokenClean.replace(" ", "")
                expectedCompact.isNotEmpty() &&
                    (spokenCompact == expectedCompact || spokenCompact.contains(expectedCompact))
            } else {
                expectedClean.isNotEmpty() &&
                    (
                        spokenClean == expectedClean ||
                            spokenClean.split(' ').contains(expectedClean) ||
                            (expectedClean.contains(' ') && spokenClean.contains(expectedClean))
                    )
            }
        return WordCheckOutcome(
            matched = matched,
            normalizedExpected = expectedClean,
            normalizedSpoken = spokenClean,
        )
    }

    private fun clean(
        raw: String,
        targetLanguage: TargetLanguage,
    ): String {
        if (targetLanguage == TargetLanguage.FR) {
            val withApostrophes = raw.replace(FRENCH_PRESERVE_APOSTROPHE_REGEX, " ")
            val normalized = TermNormalizer.normalizeCanonicalTerm(withApostrophes, targetLanguage)
            return normalized
                .replace(PUNCTUATION_REGEX, " ")
                .trim()
                .replace(WHITESPACE_REGEX, " ")
        }
        val withoutPunctuation = raw.replace(PUNCTUATION_REGEX, " ")
        return TermNormalizer.normalizeCanonicalTerm(withoutPunctuation, targetLanguage)
    }
}

@Serializable
enum class PronunciationCapability {
    CALIBRATED_PAM_CLOUD,
    CALIBRATED_PAM_OFFLINE,
    WORD_CHECK_ONLY_OFFLINE,
    LISTEN_AND_REPEAT_ONLY,
}

/**
 * Resolves available pronunciation feedback per PRD F-65, F-68, EC-35, AC-06.3:
 * - Only English is calibrated in v1.0; ja/ko/zh/fr strictly hide PAM grading.
 * - Offline Mode stays 100% pure (never calls Cloud silently when PAM pack is absent).
 */
object PronunciationCapabilityResolver {
    fun resolve(
        targetLanguage: TargetLanguage?,
        processingMode: ProcessingMode,
        isOfflinePamPackInstalled: Boolean,
    ): PronunciationCapability {
        if (targetLanguage == null || targetLanguage != TargetLanguage.EN) {
            return PronunciationCapability.LISTEN_AND_REPEAT_ONLY
        }
        return when (processingMode) {
            ProcessingMode.CLOUD -> PronunciationCapability.CALIBRATED_PAM_CLOUD
            ProcessingMode.OFFLINE ->
                if (isOfflinePamPackInstalled) {
                    PronunciationCapability.CALIBRATED_PAM_OFFLINE
                } else {
                    PronunciationCapability.WORD_CHECK_ONLY_OFFLINE
                }
        }
    }
}

/**
 * UI-safe Pronunciation feedback per PRD F-63, EC-30..EC-32, EC-35, AC-06.1..AC-06.3.
 * BandEvaluated intentionally exposes Band labels (Tốt / Gần đúng / Cần luyện) and phonemes to
 * practice rather than raw numeric overall scores in v1.0 UI.
 */
sealed interface PronunciationFeedback {
    data class BandEvaluated(
        val band: Band,
        val bandLabelVi: String,
        val phonemesToPractice: List<PhonemeAssessment>,
        val assessment: PronunciationAssessment,
        val recallRecorded: Boolean,
    ) : PronunciationFeedback

    data class WrongWordSpoken(
        val expectedTerm: String,
        val messageVi: String = "Chưa nhận ra đúng từ cần luyện. Hãy nghe mẫu rồi đọc lại nhé.",
    ) : PronunciationFeedback

    data class AudioQualityRejected(
        val messageVi: String = "Âm thanh quá nhỏ, quá ngắn hoặc quá ồn. Vui lòng thử thu âm lại.",
    ) : PronunciationFeedback

    data class OutOfLexicon(
        val messageVi: String = "Từ này chưa có phiên âm chuẩn. Bạn có thể nghe mẫu và đọc theo.",
    ) : PronunciationFeedback

    data class LanguageNotCalibrated(
        val targetLanguage: TargetLanguage,
        val messageVi: String = "Chấm phát âm hiện hỗ trợ Tiếng Anh. Bạn vẫn có thể nghe mẫu và đọc theo.",
    ) : PronunciationFeedback

    data class OfflinePamUnavailable(
        val messageVi: String =
            "Chế độ ngoại tuyến đang hỗ trợ kiểm tra từ theo giọng đọc. Bật AI đám mây trong Cài đặt để chấm chi tiết từng âm.",
    ) : PronunciationFeedback
}

object PronunciationBandLabels {
    fun labelVi(band: Band): String =
        when (band) {
            Band.GOOD -> "Tốt"
            Band.CLOSE -> "Gần đúng"
            Band.NEEDS_PRACTICE -> "Cần luyện"
        }

    fun phonemesNeedingPractice(assessment: PronunciationAssessment): List<PhonemeAssessment> =
        assessment.words
            .flatMap { it.phonemes }
            .filter { it.error != null || it.score < 70.0 }
}
