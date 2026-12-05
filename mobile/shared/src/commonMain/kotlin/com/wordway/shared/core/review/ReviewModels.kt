package com.wordway.shared.core.review

import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.Mastery
import com.wordway.shared.contracts.PronunciationAssessment
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.cards.Card
import kotlinx.serialization.Serializable

@Serializable
data class RecallRecord(
    val id: String,
    val cardId: String,
    val trackId: String,
    val source: RecallSource,
    val passed: Boolean,
    val recordedAtUtcMs: Long,
    val recordedLocalDay: String,
    val prevIntervalDays: Int,
    val nextIntervalDays: Int,
    val prevMastery: Mastery,
    val nextMastery: Mastery,
)

@Serializable
data class RecallOutcome(
    val recall: RecallRecord,
    val card: Card,
    val intervalAdvanced: Boolean,
)

@Serializable
data class PronunciationAttemptRecord(
    val id: String,
    val cardId: String,
    val trackId: String,
    val band: Band,
    val assessment: PronunciationAssessment?,
    val modelVersion: String?,
    val audioUri: String?,
    val recallId: String?,
    val recordedAtUtcMs: Long,
    val recordedLocalDay: String,
)

@Serializable
data class PronunciationAttemptOutcome(
    val attempt: PronunciationAttemptRecord,
    val recallOutcome: RecallOutcome?,
    val card: Card,
)
