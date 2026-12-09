package com.wordway.shared.core.engine

import com.wordway.shared.core.CoreError
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.ask.ThinkingStage
import com.wordway.shared.core.cards.AutoSaveOutcome
import com.wordway.shared.core.cards.Card
import kotlinx.serialization.Serializable

@Serializable
enum class ScenarioSessionStatus {
    ACTIVE,
    COMPLETED,
    ABANDONED,
}

@Serializable
data class ScenarioSession(
    val id: String,
    val trackId: String,
    val scenarioCode: String,
    val turnCount: Int,
    val status: ScenarioSessionStatus,
    val startedAtUtcMs: Long,
    val updatedAtUtcMs: Long,
)

@Serializable
enum class AskStatus {
    QUEUED,
    IN_FLIGHT,
    COMPLETED,
    FAILED,
    EXPIRED,
    CANCELLED,
}

@Serializable
data class AskRecord(
    val id: String,
    val trackId: String,
    val processingMode: ProcessingMode,
    val status: AskStatus,
    val questionText: String?,
    val audioUri: String?,
    val photoUri: String?,
    val scenarioId: String?,
    val idempotencyKey: String,
    val createdAtUtcMs: Long,
    val expiresAtUtcMs: Long?,
    val updatedAtUtcMs: Long,
)

@Serializable
data class QueuedAsk(
    val id: String,
    val trackId: String,
    val questionText: String?,
    val audioUri: String?,
    val photoUri: String?,
    val scenarioId: String?,
    val idempotencyKey: String,
    val createdAtUtcMs: Long,
    val expiresAtUtcMs: Long,
    val updatedAtUtcMs: Long,
)

data class StoredResponse(
    val id: String,
    val askId: String,
    val response: ResponseContract,
    val cardCandidates: List<CardCandidateContract>,
    val createdAtUtcMs: Long,
)

sealed interface AskSubmissionOutcome {
    data class Completed(
        val ask: AskRecord,
        val response: ResponseContract,
        val cardCandidates: List<CardCandidateContract>,
        val autoSaveOutcome: AutoSaveOutcome? = null,
    ) : AskSubmissionOutcome

    data class Queued(
        val queuedAsk: QueuedAsk,
        val reason: EngineFailure? = null,
    ) : AskSubmissionOutcome
}

sealed interface AskStreamEvent {
    data class StageChanged(
        val askId: String,
        val stage: ThinkingStage,
    ) : AskStreamEvent

    data class ObjectDetected(
        val askId: String,
        val responseId: String,
        val term: String,
        val senseVi: String,
        val phonetic: String? = null,
    ) : AskStreamEvent

    data class TextDelta(
        val askId: String,
        val responseId: String,
        val seq: Int,
        val lang: LanguageCode,
        val delta: String,
    ) : AskStreamEvent

    data class Segment(
        val askId: String,
        val responseId: String,
        val segment: ResponseSegmentContract,
    ) : AskStreamEvent

    data class ResponseCompleted(
        val askId: String,
        val response: ResponseContract,
    ) : AskStreamEvent

    data class CardCandidatesReady(
        val askId: String,
        val responseId: String,
        val candidates: List<CardCandidateContract>,
    ) : AskStreamEvent

    data class Completed(
        val outcome: AskSubmissionOutcome.Completed,
    ) : AskStreamEvent

    data class Queued(
        val outcome: AskSubmissionOutcome.Queued,
    ) : AskStreamEvent

    data class RuntimeFallback(
        val askId: String,
        val reason: String,
        val noticeVi: String,
    ) : AskStreamEvent

    data class Failed(
        val error: CoreError,
    ) : AskStreamEvent
}

data class DrainQueuedAsksResult(
    val completed: List<AskSubmissionOutcome.Completed>,
    val expiredIds: List<String>,
    val failedIds: List<String>,
    val remainingQueuedCount: Int,
    val stoppedByTransientFailure: EngineFailure? = null,
    val haltedByConsentWithdrawal: Boolean = false,
) {
    val autoSavedCards: List<Card>
        get() =
            completed.mapNotNull { item ->
                (item.autoSaveOutcome as? AutoSaveOutcome.AutoSaved)?.card
            }
}
