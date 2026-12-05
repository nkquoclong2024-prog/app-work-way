package com.wordway.shared.contracts

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Canonical F-08 language-tagged bilingual Response segment.
 */
@Serializable
data class ResponseSegment(
    val seq: Int,
    val lang: LanguageCode,
    val text: String,
) {
    init {
        require(seq >= 0) { "ResponseSegment.seq must be >= 0, got $seq" }
        require(text.isNotBlank()) { "ResponseSegment.text must not be blank" }
    }
}

/**
 * Canonical F-08 bilingual Response contract shared between LocalEngine, CloudEngine,
 * TypeScript backend, and Python GPU inference workers.
 */
@Serializable
data class Response(
    @SerialName("response_id")
    val responseId: String,
    @SerialName("ask_id")
    val askId: String,
    @SerialName("native_language")
    val nativeLanguage: LanguageCode,
    @SerialName("target_language")
    val targetLanguage: TargetLanguageCode,
    @SerialName("processing_mode")
    val processingMode: ProcessingMode,
    val confidence: Double,
    @SerialName("is_low_confidence")
    val isLowConfidence: Boolean,
    @SerialName("model_version")
    val modelVersion: String,
    val segments: List<ResponseSegment>,
    @SerialName("follow_up_suggestion")
    val followUpSuggestion: String? = null,
) {
    init {
        require(responseId.isNotBlank()) { "Response.response_id must not be blank" }
        require(askId.isNotBlank()) { "Response.ask_id must not be blank" }
        require(confidence.isFinite() && confidence in 0.0..1.0) {
            "Response.confidence must be in [0.0, 1.0], got $confidence"
        }
        require(modelVersion.isNotBlank()) { "Response.model_version must not be blank" }
        require(segments.isNotEmpty()) { "Response.segments must contain at least one segment" }
        if (followUpSuggestion != null) {
            require(followUpSuggestion.isNotBlank()) {
                "Response.follow_up_suggestion must not be blank when present"
            }
        }
    }
}

/**
 * Contextual bilingual example sentence attached to a CardCandidate (F-10).
 */
@Serializable
data class CardExample(
    val target: String,
    val native: String,
) {
    init {
        require(target.isNotBlank()) { "CardExample.target must not be blank" }
        require(native.isNotBlank()) { "CardExample.native must not be blank" }
    }
}

/**
 * Canonical F-10 CardCandidate structured extraction payload.
 */
@Serializable
data class CardCandidate(
    val term: String,
    @SerialName("canonical_term")
    val canonicalTerm: String,
    @SerialName("part_of_speech")
    val partOfSpeech: PartOfSpeech,
    val sense: String,
    val phonetic: String,
    val example: CardExample,
    val topic: String,
    val difficulty: Difficulty,
    @SerialName("target_language")
    val targetLanguage: TargetLanguageCode,
    @SerialName("native_language")
    val nativeLanguage: LanguageCode,
    val confidence: Double? = null,
) {
    init {
        require(term.isNotBlank()) { "CardCandidate.term must not be blank" }
        require(canonicalTerm.isNotBlank()) { "CardCandidate.canonical_term must not be blank" }
        require(canonicalTerm == canonicalTerm.trim()) {
            "CardCandidate.canonical_term must not have leading or trailing whitespace"
        }
        require(canonicalTerm == canonicalTerm.lowercase()) {
            "CardCandidate.canonical_term must be lowercased"
        }
        require(sense.isNotBlank()) { "CardCandidate.sense must not be blank" }
        require(phonetic.isNotBlank()) { "CardCandidate.phonetic must not be blank" }
        require(topic.isNotBlank()) { "CardCandidate.topic must not be blank" }
        if (confidence != null) {
            require(confidence.isFinite() && confidence in 0.0..1.0) {
                "CardCandidate.confidence must be in [0.0, 1.0], got $confidence"
            }
        }
    }
}

/**
 * Phoneme-level alignment comparison inside a WordAssessment (F-62, PRD Section 7.5).
 */
@Serializable
data class PhonemeAssessment(
    val expected: String?,
    val heard: String?,
    val score: Double,
    val error: PhonemeErrorType? = null,
) {
    init {
        require(score.isFinite() && score in 0.0..100.0) {
            "PhonemeAssessment.score must be in [0.0, 100.0], got $score"
        }
        if (expected != null) {
            require(expected.isNotBlank()) { "PhonemeAssessment.expected must not be blank" }
        }
        if (heard != null) {
            require(heard.isNotBlank()) { "PhonemeAssessment.heard must not be blank" }
        }
        when (error) {
            PhonemeErrorType.OMISSION ->
                require(expected != null && heard == null) {
                    "Omission phoneme error requires non-null expected and null heard"
                }
            PhonemeErrorType.INSERTION ->
                require(expected == null && heard != null) {
                    "Insertion phoneme error requires null expected and non-null heard"
                }
            PhonemeErrorType.SUBSTITUTION, null ->
                require(expected != null && heard != null) {
                    "Clean or substitution phoneme requires both expected and heard to be non-null"
                }
        }
    }
}

/**
 * Word-level pronunciation breakdown inside a PronunciationAssessment (F-62).
 */
@Serializable
data class WordAssessment(
    val text: String,
    val score: Double,
    val phonemes: List<PhonemeAssessment>,
) {
    init {
        require(text.isNotBlank()) { "WordAssessment.text must not be blank" }
        require(score.isFinite() && score in 0.0..100.0) {
            "WordAssessment.score must be in [0.0, 100.0], got $score"
        }
        require(phonemes.isNotEmpty()) { "WordAssessment.phonemes must not be empty" }
    }
}

/**
 * Canonical F-62 PronunciationAssessment payload shared between Offline PAM and Cloud PAM.
 */
@Serializable
data class PronunciationAssessment(
    val overall: Double,
    val band: Band,
    val confidence: Double,
    @SerialName("model_version")
    val modelVersion: String,
    val words: List<WordAssessment>,
) {
    init {
        require(overall.isFinite() && overall in 0.0..100.0) {
            "PronunciationAssessment.overall must be in [0.0, 100.0], got $overall"
        }
        require(confidence.isFinite() && confidence in 0.0..1.0) {
            "PronunciationAssessment.confidence must be in [0.0, 1.0], got $confidence"
        }
        require(modelVersion.isNotBlank()) { "PronunciationAssessment.model_version must not be blank" }
        require(words.isNotEmpty()) { "PronunciationAssessment.words must not be empty" }
    }
}
