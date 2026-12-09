package com.wordway.shared.core.ask

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.engine.AskRecord
import com.wordway.shared.core.engine.EngineFailure
import com.wordway.shared.core.engine.QueuedAsk
import com.wordway.shared.core.engine.ScenarioSession
import com.wordway.shared.core.scenarios.CuratedScenario
import com.wordway.shared.core.speech.TtsPlaybackState
import com.wordway.shared.core.speech.TtsPreferences
import kotlinx.serialization.Serializable

/**
 * Canonical camera Ask interaction style per GLOSSARY.md (`Kiểu hỏi`, never a "mode").
 */
@Serializable
enum class AskInputStyle(
    val labelVi: String,
) {
    PHOTO(labelVi = "Chụp"),
    VOICE(labelVi = "Nói"),
    TEXT(labelVi = "Nhập"),
}

@Serializable
enum class ThinkingStage {
    PREPARING_MEDIA,
    RUNNING_ON_DEVICE,
    CONTACTING_CLOUD,
    OBJECT_DETECTED,
    BUILDING_CARDS,
}

data class DetectedObjectPreview(
    val term: String,
    val senseVi: String,
    val phonetic: String?,
)

data class PendingDuplicatePrompt(
    val candidate: CardCandidate,
    val photoUri: String?,
    val existingCardId: String,
    val existingTerm: String,
    val existingSense: String,
)

sealed interface AskPhase {
    data object Viewfinder : AskPhase

    data class Thinking(
        val askId: String?,
        val askedQuestion: String?,
        val stage: ThinkingStage = ThinkingStage.PREPARING_MEDIA,
        val detectedObject: DetectedObjectPreview? = null,
        val streamedSegments: List<ResponseSegment> = emptyList(),
    ) : AskPhase

    data class Answered(
        val askId: String?,
        val askedQuestion: String?,
        val detectedObject: DetectedObjectPreview? = null,
        val segments: List<ResponseSegment>,
        val response: Response?,
        val candidates: List<CardCandidate>,
        val isStillStreaming: Boolean = false,
    ) : AskPhase

    data class Queued(
        val queuedAsk: QueuedAsk,
        val askedQuestion: String?,
        val noticeVi: String = DEFAULT_QUEUED_NOTICE_VI,
    ) : AskPhase

    data class Failed(
        val askedQuestion: String?,
        val error: CoreError,
        val messageVi: String,
    ) : AskPhase

    companion object {
        const val DEFAULT_QUEUED_NOTICE_VI = "Đang ngoại tuyến. Câu hỏi sẽ tự gửi khi có mạng."
    }
}

data class AskSessionState(
    val phase: AskPhase = AskPhase.Viewfinder,
    val inputStyle: AskInputStyle = AskInputStyle.PHOTO,
    val rawPhotoUri: String? = null,
    val croppedPhotoUri: String? = null,
    val stickerPhotoUri: String? = null,
    val isStickerInFlight: Boolean = false,
    val isManualCropPinned: Boolean = false,
    val selectedCandidateIndex: Int = 0,
    val savedCardIdsByTerm: Map<String, String> = emptyMap(),
    val pendingDuplicate: PendingDuplicatePrompt? = null,
    val activeScenario: CuratedScenario? = null,
    val activeScenarioSession: ScenarioSession? = null,
    val statusNoticeVi: String? = null,
    val runtimeFallbackNoticeVi: String? = null,
    val ttsState: TtsPlaybackState = TtsPlaybackState(),
    val ttsPreferences: TtsPreferences = TtsPreferences(),
    val queuedAsks: List<QueuedAsk> = emptyList(),
    val isOfflineCoreReady: Boolean = false,
    val saveBurstNonce: Int = 0,
) {
    val showResultOverlay: Boolean
        get() = phase !is AskPhase.Viewfinder

    val isStreaming: Boolean
        get() =
            when (val current = phase) {
                is AskPhase.Thinking -> true
                is AskPhase.Answered -> current.isStillStreaming
                else -> false
            }

    val isThinkingBeforeCard: Boolean
        get() = phase is AskPhase.Thinking

    val thinkingStage: ThinkingStage?
        get() = (phase as? AskPhase.Thinking)?.stage

    val askedQuestion: String?
        get() =
            when (val current = phase) {
                is AskPhase.Viewfinder -> null
                is AskPhase.Thinking -> current.askedQuestion
                is AskPhase.Answered -> current.askedQuestion
                is AskPhase.Queued -> current.askedQuestion
                is AskPhase.Failed -> current.askedQuestion
            }

    val detectedObject: DetectedObjectPreview?
        get() =
            when (val current = phase) {
                is AskPhase.Thinking -> current.detectedObject
                is AskPhase.Answered -> current.detectedObject
                else -> null
            }

    val segments: List<ResponseSegment>
        get() =
            when (val current = phase) {
                is AskPhase.Thinking -> current.streamedSegments
                is AskPhase.Answered -> current.segments
                else -> emptyList()
            }

    val completedResponse: Response?
        get() = (phase as? AskPhase.Answered)?.response

    val candidates: List<CardCandidate>
        get() = (phase as? AskPhase.Answered)?.candidates.orEmpty()

    val activeDisplayPhotoUri: String?
        get() = croppedPhotoUri ?: rawPhotoUri

    val activeCardPhotoUri: String?
        get() =
            if (isManualCropPinned) {
                activeDisplayPhotoUri
            } else {
                stickerPhotoUri ?: activeDisplayPhotoUri
            }

    val isActiveCardSticker: Boolean
        get() = !isManualCropPinned && !stickerPhotoUri.isNullOrBlank()

    val queuedAskCount: Int
        get() = queuedAsks.size
}

sealed interface AskTurnOutcome {
    data class Completed(
        val ask: AskRecord,
        val response: Response,
        val candidates: List<CardCandidate>,
        val autoSavedCardId: String? = null,
    ) : AskTurnOutcome

    data class Queued(
        val queuedAsk: QueuedAsk,
        val reason: EngineFailure? = null,
    ) : AskTurnOutcome

    data object Cancelled : AskTurnOutcome

    data object Superseded : AskTurnOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String,
    ) : AskTurnOutcome
}

sealed interface CandidateSaveOutcome {
    data class Created(
        val cardId: String,
        val term: String,
    ) : CandidateSaveOutcome

    data class Merged(
        val cardId: String,
        val term: String,
    ) : CandidateSaveOutcome

    data class DuplicateNeedsResolution(
        val prompt: PendingDuplicatePrompt,
    ) : CandidateSaveOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String,
    ) : CandidateSaveOutcome
}

sealed interface DuplicateResolutionOutcome {
    data class Resolved(
        val cardId: String,
        val term: String,
    ) : DuplicateResolutionOutcome

    data object NothingPending : DuplicateResolutionOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String,
    ) : DuplicateResolutionOutcome
}

sealed interface ScenarioStartOutcome {
    data class Started(
        val scenario: CuratedScenario,
        val session: ScenarioSession,
    ) : ScenarioStartOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String,
    ) : ScenarioStartOutcome
}

sealed interface ScenarioEndOutcome {
    data class Ended(
        val session: ScenarioSession,
    ) : ScenarioEndOutcome

    data object NothingActive : ScenarioEndOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String,
    ) : ScenarioEndOutcome
}

sealed interface DrainQueuedAsksOutcome {
    data class Drained(
        val completedCount: Int,
        val expiredIds: List<String>,
        val failedIds: List<String>,
        val remainingQueuedCount: Int,
        val autoSavedCardIds: List<String>,
        val stoppedByTransientFailure: EngineFailure? = null,
        val haltedByConsentWithdrawal: Boolean = false,
    ) : DrainQueuedAsksOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String,
    ) : DrainQueuedAsksOutcome
}

sealed interface DeleteQueuedAskOutcome {
    data class Deleted(
        val askId: String,
    ) : DeleteQueuedAskOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String,
    ) : DeleteQueuedAskOutcome
}

sealed interface AskCancelOutcome {
    data class Cancelled(
        val ask: AskRecord,
    ) : AskCancelOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String,
    ) : AskCancelOutcome
}

sealed interface ScenarioSessionOutcome {
    data class Updated(
        val session: ScenarioSession,
    ) : ScenarioSessionOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String,
    ) : ScenarioSessionOutcome
}

sealed interface AskDirectSubmissionOutcome {
    data class Succeeded(
        val outcome: com.wordway.shared.core.engine.AskSubmissionOutcome,
    ) : AskDirectSubmissionOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String,
    ) : AskDirectSubmissionOutcome
}

sealed interface PronunciationAssessOutcome {
    data class Assessed(
        val assessment: com.wordway.shared.core.engine.PronunciationAssessmentContract,
    ) : PronunciationAssessOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String,
    ) : PronunciationAssessOutcome
}
