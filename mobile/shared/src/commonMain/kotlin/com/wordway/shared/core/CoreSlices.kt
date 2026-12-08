package com.wordway.shared.core

import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.CardPhoto
import com.wordway.shared.core.cards.EditCardOutcome
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.cards.Topic
import com.wordway.shared.core.cards.Trip
import com.wordway.shared.core.moments.BlockSenderOutcome
import com.wordway.shared.core.moments.CachedMoment
import com.wordway.shared.core.moments.CircleFriend
import com.wordway.shared.core.moments.DiscoverFeedState
import com.wordway.shared.core.moments.DiscoverMoment
import com.wordway.shared.core.moments.DrainPendingMomentsResult
import com.wordway.shared.core.moments.FriendInvite
import com.wordway.shared.core.moments.MomentsAccountState
import com.wordway.shared.core.moments.PendingMomentSend
import com.wordway.shared.core.moments.SentMomentItem
import com.wordway.shared.core.moments.WidgetMomentSnapshot
import com.wordway.shared.core.packs.DeviceAssessment
import com.wordway.shared.core.review.PronunciationAttemptOutcome
import com.wordway.shared.core.review.RecallOutcome
import com.wordway.shared.core.speech.PronunciationCapability
import com.wordway.shared.core.speech.PronunciationFeedback
import com.wordway.shared.core.speech.WordCheckOutcome
import com.wordway.shared.core.streak.StreakState

// ---------------------------------------------------------------------------
// Scoped Slice States (observed independently by Compose & SwiftUI views)
// ---------------------------------------------------------------------------

data class LearnerSlice(
    val learner: Learner,
    val tracks: List<Track>,
    val activeTrack: Track?,
    val activeConsents: Set<ConsentType>,
    val recommendedProcessingMode: ProcessingMode,
    val deviceAssessment: DeviceAssessment? = null,
    val streak: StreakState = StreakState(),
    val recommendedOfflinePackId: String = learner.recommendedOfflinePackId,
) {
    val isCloudConsentActive: Boolean
        get() = ConsentType.CLOUD_PROCESSING in activeConsents

    val processingMode: ProcessingMode
        get() = learner.processingMode

    val deviceTier: DeviceTier?
        get() = learner.deviceTier

    val streakCount: Int
        get() = streak.currentCount

    val longestStreakCount: Int
        get() = streak.longestCount

    val lastLearningDay: String?
        get() = streak.lastLearningDay

    val clockRollbackDetected: Boolean
        get() = streak.clockRollbackDetected
}

data class CardsSlice(
    val activeTrackId: String?,
    val activeTrip: Trip? = null,
    val savedCardCount: Int = 0,
    val masteredCardCount: Int = 0,
    val dueReviewCount: Int = 0,
    val pronunciationCapability: PronunciationCapability = PronunciationCapability.WORD_CHECK_ONLY_OFFLINE,
    val revision: Long = 0L,
)

data class MissingTrackRequirement(
    val momentId: String,
    val targetLanguage: TargetLanguage,
)

data class MomentsSlice(
    val account: MomentsAccountState = MomentsAccountState(),
    val circleFriends: List<CircleFriend> = emptyList(),
    val inboxMoments: List<CachedMoment> = emptyList(),
    val sentMoments: List<SentMomentItem> = emptyList(),
    val pendingSends: List<PendingMomentSend> = emptyList(),
    val latestWidgetMoment: WidgetMomentSnapshot? = null,
    val latestInvite: FriendInvite? = null,
    val discoverFeed: List<DiscoverMoment> = emptyList(),
    val discoverExhaustedNoticeVi: String? = null,
    val missingTrackRequirement: MissingTrackRequirement? = null,
)

// ---------------------------------------------------------------------------
// Concrete SKIE-Exhaustive Outcomes — Learner
// ---------------------------------------------------------------------------

sealed interface TrackMutationOutcome {
    data class Succeeded(
        val track: Track,
    ) : TrackMutationOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : TrackMutationOutcome
}

sealed interface LearnerMutationOutcome {
    data class Succeeded(
        val learner: Learner,
    ) : LearnerMutationOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : LearnerMutationOutcome
}

sealed interface OnboardingCompletionOutcome {
    data class Completed(
        val learner: Learner,
        val track: Track,
    ) : OnboardingCompletionOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : OnboardingCompletionOutcome
}

// ---------------------------------------------------------------------------
// Concrete SKIE-Exhaustive Outcomes — Cards / Review / Pronunciation / Minigame
// ---------------------------------------------------------------------------

sealed interface CardSaveOutcome {
    data class Saved(
        val outcome: SaveCardOutcome,
    ) : CardSaveOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : CardSaveOutcome
}

sealed interface CardMutationOutcome {
    data class Succeeded(
        val card: Card,
    ) : CardMutationOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : CardMutationOutcome
}

sealed interface CardEditOutcome {
    data class Succeeded(
        val outcome: EditCardOutcome,
    ) : CardEditOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : CardEditOutcome
}

sealed interface CardDeleteOutcome {
    data class Deleted(
        val cardId: String,
    ) : CardDeleteOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : CardDeleteOutcome
}

sealed interface NextPhotoOutcome {
    data class Resolved(
        val photo: CardPhoto?,
    ) : NextPhotoOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : NextPhotoOutcome
}

sealed interface TripMutationOutcome {
    data class Succeeded(
        val trip: Trip,
    ) : TripMutationOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : TripMutationOutcome
}

sealed interface TopicMutationOutcome {
    data class Succeeded(
        val topic: Topic,
    ) : TopicMutationOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : TopicMutationOutcome
}

sealed interface RecallMutationOutcome {
    data class Recorded(
        val outcome: RecallOutcome,
    ) : RecallMutationOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : RecallMutationOutcome
}

sealed interface PronunciationRecordOutcome {
    data class Recorded(
        val outcome: PronunciationAttemptOutcome,
    ) : PronunciationRecordOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : PronunciationRecordOutcome
}

sealed interface WordCheckMutationOutcome {
    data class Evaluated(
        val outcome: WordCheckOutcome,
    ) : WordCheckMutationOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : WordCheckMutationOutcome
}

sealed interface PronunciationEvaluationOutcome {
    data class Evaluated(
        val feedback: PronunciationFeedback,
    ) : PronunciationEvaluationOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : PronunciationEvaluationOutcome
}

sealed interface ArcadeScoreOutcome {
    data class Recorded(
        val bestScore: Int,
    ) : ArcadeScoreOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : ArcadeScoreOutcome
}

sealed interface TripDeleteOutcome {
    data class Deleted(
        val tripId: String,
    ) : TripDeleteOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : TripDeleteOutcome
}

sealed interface AutoSaveEvaluationOutcome {
    data class Evaluated(
        val outcome: com.wordway.shared.core.cards.AutoSaveOutcome,
    ) : AutoSaveEvaluationOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : AutoSaveEvaluationOutcome
}

sealed interface CircleSyncOutcome {
    data class Synced(
        val friends: List<CircleFriend>,
    ) : CircleSyncOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : CircleSyncOutcome
}

sealed interface MomentTtlUpdateOutcome {
    data class Updated(
        val moment: CachedMoment,
    ) : MomentTtlUpdateOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : MomentTtlUpdateOutcome
}

// ---------------------------------------------------------------------------
// Concrete SKIE-Exhaustive Outcomes — ModelPacks
// ---------------------------------------------------------------------------

sealed interface ModelPackMutationOutcome {
    data class Succeeded(
        val pack: ModelPack,
    ) : ModelPackMutationOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : ModelPackMutationOutcome
}

sealed interface CorePackActivationOutcome {
    data class Activated(
        val learner: Learner,
    ) : CorePackActivationOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : CorePackActivationOutcome
}

// ---------------------------------------------------------------------------
// Concrete SKIE-Exhaustive Outcomes — Moments
// ---------------------------------------------------------------------------

sealed interface EmailOtpChallengeOutcome {
    data class Sent(
        val challengeId: String,
        val expiresAtUtcMs: Long,
    ) : EmailOtpChallengeOutcome

    data class RateLimited(
        val retryAfterSeconds: Int? = null,
        val messageVi: String = CoreErrorFormatter.formatVi(CoreError.MomentsRateLimited(retryAfterSeconds)),
    ) : EmailOtpChallengeOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : EmailOtpChallengeOutcome
}

sealed interface MomentsSignUpEligibilityOutcome {
    data object Eligible : MomentsSignUpEligibilityOutcome

    data class LockedUnder16(
        val messageVi: String = CoreErrorFormatter.formatVi(CoreError.MomentsAgeGateLocked),
    ) : MomentsSignUpEligibilityOutcome

    data class InvalidInput(
        val messageVi: String,
    ) : MomentsSignUpEligibilityOutcome
}

sealed interface MomentsAccountOutcome {
    data class Connected(
        val account: MomentsAccountState,
    ) : MomentsAccountOutcome

    data class AccountNotFound(
        val messageVi: String = CoreErrorFormatter.formatVi(CoreError.MomentsAccountNotFound),
    ) : MomentsAccountOutcome

    data class AccountAlreadyExists(
        val messageVi: String = CoreErrorFormatter.formatVi(CoreError.MomentsAccountAlreadyExists),
    ) : MomentsAccountOutcome

    data class AgeGateUnder16(
        val messageVi: String = CoreErrorFormatter.formatVi(CoreError.MomentsAgeGateLocked),
    ) : MomentsAccountOutcome

    data class RateLimited(
        val retryAfterSeconds: Int? = null,
        val messageVi: String = CoreErrorFormatter.formatVi(CoreError.MomentsRateLimited(retryAfterSeconds)),
    ) : MomentsAccountOutcome

    data class Unauthorized(
        val messageVi: String = CoreErrorFormatter.formatVi(CoreError.MomentsUnauthorized()),
    ) : MomentsAccountOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : MomentsAccountOutcome
}

sealed interface SignOutMomentsOutcome {
    data class SignedOut(
        val serverRevoked: Boolean,
    ) : SignOutMomentsOutcome
}

sealed interface FriendInviteOutcome {
    data class Created(
        val invite: FriendInvite,
    ) : FriendInviteOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : FriendInviteOutcome
}

sealed interface CircleFriendOutcome {
    data class Added(
        val friend: CircleFriend,
    ) : CircleFriendOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : CircleFriendOutcome
}

sealed interface MomentsActionOutcome {
    data object Succeeded : MomentsActionOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : MomentsActionOutcome
}

sealed interface DirectMomentSendOutcome {
    data class Sent(
        val moment: CachedMoment,
    ) : DirectMomentSendOutcome

    data class QueuedOffline(
        val pending: PendingMomentSend,
    ) : DirectMomentSendOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : DirectMomentSendOutcome
}

sealed interface RetryPendingMomentsOutcome {
    data class Drained(
        val result: DrainPendingMomentsResult,
    ) : RetryPendingMomentsOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : RetryPendingMomentsOutcome
}

sealed interface MomentsInboxOutcome {
    data class Loaded(
        val moments: List<CachedMoment>,
    ) : MomentsInboxOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : MomentsInboxOutcome
}

sealed interface SentMomentsOutcome {
    data class Loaded(
        val items: List<SentMomentItem>,
    ) : SentMomentsOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : SentMomentsOutcome
}

sealed interface SaveReceivedMomentOutcome {
    data class Saved(
        val card: Card,
        val trackCreated: Boolean,
    ) : SaveReceivedMomentOutcome

    data class DuplicateFound(
        val existingCardId: String,
        val momentId: String,
    ) : SaveReceivedMomentOutcome

    data class TrackRequired(
        val momentId: String,
        val targetLanguage: TargetLanguage,
    ) : SaveReceivedMomentOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : SaveReceivedMomentOutcome
}

sealed interface MomentReportOutcome {
    data class Reported(
        val reportId: String,
    ) : MomentReportOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : MomentReportOutcome
}

sealed interface BlockSenderActionOutcome {
    data class Blocked(
        val outcome: BlockSenderOutcome,
    ) : BlockSenderActionOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : BlockSenderActionOutcome
}

sealed interface DeleteMomentsAccountOutcome {
    data class Deleted(
        val hardDeleteHours: Int,
    ) : DeleteMomentsAccountOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : DeleteMomentsAccountOutcome
}

sealed interface DiscoverToggleOutcome {
    data class Updated(
        val enabled: Boolean,
    ) : DiscoverToggleOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : DiscoverToggleOutcome
}

sealed interface PublishPublicMomentOutcome {
    data class Published(
        val moment: CachedMoment,
    ) : PublishPublicMomentOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : PublishPublicMomentOutcome
}

sealed interface DiscoverFeedOutcome {
    data class Loaded(
        val feedState: DiscoverFeedState,
    ) : DiscoverFeedOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : DiscoverFeedOutcome
}

sealed interface SaveDiscoverActionOutcome {
    data class Saved(
        val card: Card,
    ) : SaveDiscoverActionOutcome

    data class DuplicateFound(
        val existingCardId: String,
        val momentId: String,
    ) : SaveDiscoverActionOutcome

    data class MomentGone(
        val momentId: String,
        val noticeVi: String,
    ) : SaveDiscoverActionOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : SaveDiscoverActionOutcome
}
