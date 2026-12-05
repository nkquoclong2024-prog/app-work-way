package com.wordway.shared.core

import com.wordway.shared.core.cards.Trip
import com.wordway.shared.core.engine.EngineFailure
import com.wordway.shared.core.engine.QueuedAsk
import com.wordway.shared.core.moments.CachedMoment
import com.wordway.shared.core.moments.CircleFriend
import com.wordway.shared.core.moments.DiscoverMoment
import com.wordway.shared.core.moments.MomentsAccountState
import com.wordway.shared.core.moments.PendingMomentSend
import com.wordway.shared.core.moments.WidgetMomentSnapshot
import com.wordway.shared.core.packs.DeviceAssessment
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackEntry
import com.wordway.shared.core.packs.OfflineBenchmarkMetrics
import com.wordway.shared.core.streak.StreakState
import kotlinx.serialization.Serializable

typealias LanguageCode = com.wordway.shared.contracts.LanguageCode
typealias TargetLanguage = com.wordway.shared.contracts.TargetLanguageCode
typealias Level = com.wordway.shared.contracts.Level
typealias ProcessingMode = com.wordway.shared.contracts.ProcessingMode
typealias DeviceTier = com.wordway.shared.contracts.DeviceTier
typealias ModelPackTier = com.wordway.shared.contracts.ModelPackTier

@Serializable
enum class ConsentType {
    CLOUD_PROCESSING,
    ANONYMOUS_ANALYTICS,
    PRONUNCIATION_AUDIO_RETENTION,
    ERROR_REPORT_ATTACHMENT,
}

@Serializable
enum class ConsentDecision {
    GRANTED,
    WITHDRAWN,
}

@Serializable
enum class Persona(
    val displayNameVi: String,
    val badgeEn: String,
    val descriptionVi: String,
) {
    BUDDY(
        displayNameVi = "Bạn đồng hành",
        badgeEn = "Buddy",
        descriptionVi = "Thân thiện, gần gũi và khích lệ tự nhiên",
    ),
    COACH(
        displayNameVi = "Gia sư bài bản",
        badgeEn = "Coach",
        descriptionVi = "Giải thích rõ cấu trúc, phát âm và sắc thái từ",
    ),
    TRAVELER(
        displayNameVi = "Hướng dẫn du lịch",
        badgeEn = "Traveler",
        descriptionVi = "Ngắn gọn, ưu tiên câu giao tiếp thực chiến",
    ),
}

@Serializable
enum class ModelPackStatus {
    NOT_DOWNLOADED,
    DOWNLOADING,
    PAUSED,
    INSTALLED,
    FAILED,
}

@Serializable
data class Learner(
    val id: String,
    val nativeLanguage: LanguageCode,
    val activeTrackId: String?,
    val processingMode: ProcessingMode,
    val deviceTier: DeviceTier?,
    val offlineBenchmarkPassed: Boolean?,
    val autoSave: Boolean,
    val batterySaver: Boolean,
    val handsFree: Boolean,
    val persona: Persona = Persona.BUDDY,
    val activeCorePackId: String = ModelPackCatalog.CORE_OFFLINE_PACK_ID,
    val lastBenchmark: OfflineBenchmarkMetrics? = null,
    val createdAtUtcMs: Long,
    val updatedAtUtcMs: Long,
) {
    val recommendedProcessingMode: ProcessingMode
        get() = recommendProcessingMode(deviceTier, offlineBenchmarkPassed)

    companion object {
        fun recommendProcessingMode(
            deviceTier: DeviceTier?,
            offlineBenchmarkPassed: Boolean? = null,
        ): ProcessingMode =
            when (deviceTier) {
                DeviceTier.A -> ProcessingMode.OFFLINE
                DeviceTier.B ->
                    when (offlineBenchmarkPassed) {
                        false -> ProcessingMode.CLOUD
                        true, null -> ProcessingMode.OFFLINE
                    }
                DeviceTier.C -> ProcessingMode.CLOUD
                null -> ProcessingMode.OFFLINE
            }
    }
}

@Serializable
data class Track(
    val id: String,
    val learnerId: String,
    val nativeLanguage: LanguageCode,
    val targetLanguage: TargetLanguage,
    val level: Level,
    val dailyReviewCap: Int,
    val arcadeBestScore: Int = 0,
    val createdAtUtcMs: Long,
    val updatedAtUtcMs: Long,
)

@Serializable
data class ConsentRecord(
    val id: String,
    val type: ConsentType,
    val decision: ConsentDecision,
    val policyVersion: String,
    val recordedAtUtcMs: Long,
    val recordedTzOffsetMinutes: Int,
)

@Serializable
data class ModelPack(
    val id: String,
    val tier: ModelPackTier,
    val targetLanguage: TargetLanguage?,
    val version: String,
    val sizeBytes: Long,
    val downloadedBytes: Long,
    val checksumSha256: String,
    val status: ModelPackStatus,
    val updatedAtUtcMs: Long,
)

sealed interface CoreError {
    data object CloudConsentRequired : CoreError

    data class TrackAlreadyExists(
        val targetLanguage: TargetLanguage,
    ) : CoreError

    data class TrackNotFound(
        val trackId: String,
    ) : CoreError

    data class InvalidDailyReviewCap(
        val dailyReviewCap: Int,
    ) : CoreError

    data class InvalidModelPack(
        val reason: String,
    ) : CoreError

    data class ModelPackNotFound(
        val packId: String,
    ) : CoreError

    data class WifiRequiredForModelPack(
        val packId: String,
    ) : CoreError

    data class InsufficientStorageForModelPack(
        val packId: String,
        val requiredBytes: Long,
        val availableBytes: Long,
    ) : CoreError

    data class ModelPackChecksumMismatch(
        val packId: String,
    ) : CoreError

    data object NoActiveTrack : CoreError

    data object EngineNotConfigured : CoreError

    data class InvalidAsk(
        val reason: String,
    ) : CoreError

    data class InvalidPronunciationAttempt(
        val reason: String,
    ) : CoreError

    data class QueuedAskLimitReached(
        val maxQueuedAsks: Int = 10,
    ) : CoreError

    data class QueuedAskNotFound(
        val askId: String,
    ) : CoreError

    data class AskNotFound(
        val askId: String,
    ) : CoreError

    data class ScenarioSessionNotFound(
        val sessionId: String,
    ) : CoreError

    data class InvalidScenarioSession(
        val reason: String,
    ) : CoreError

    data class EngineRequestFailed(
        val failure: EngineFailure,
    ) : CoreError

    data class TrackLanguageMismatch(
        val activeTrackLanguage: TargetLanguage,
        val candidateLanguage: TargetLanguage,
    ) : CoreError

    data class CardNotFound(
        val cardId: String,
    ) : CoreError

    data class PhotoNotFound(
        val cardId: String,
        val photoId: String,
    ) : CoreError

    data class TripNotFound(
        val tripId: String,
    ) : CoreError

    data class InvalidCardInput(
        val reason: String,
    ) : CoreError

    data class InvalidTrip(
        val reason: String,
    ) : CoreError

    data class InvalidTopic(
        val reason: String,
    ) : CoreError

    data class IncompleteCardNotEligible(
        val cardId: String,
    ) : CoreError

    data class InvalidRecall(
        val reason: String,
    ) : CoreError

    data class ClockRollbackDetected(
        val observedUtcMs: Long,
        val highWaterUtcMs: Long,
    ) : CoreError

    data object MomentsAgeGateLocked : CoreError

    data object MomentsAccountRequired : CoreError

    data object MomentsTransportNotConfigured : CoreError

    data class MomentsAccountSuspended(
        val reason: String,
    ) : CoreError

    data class CircleLimitReached(
        val limit: Int = MomentsAccountState.CIRCLE_LIMIT,
    ) : CoreError

    data class MomentNotFound(
        val momentId: String,
    ) : CoreError

    data class InvalidMomentInput(
        val reason: String,
    ) : CoreError

    data class MomentsRequestFailed(
        val code: String,
        val reason: String,
    ) : CoreError

    data object DiscoverNotEnabled : CoreError

    data class ManualCardNotEligibleForDiscover(
        val reason: String,
    ) : CoreError
}

sealed interface CoreResult<out T> {
    data class Success<T>(
        val value: T,
    ) : CoreResult<T>

    data class Failure(
        val error: CoreError,
    ) : CoreResult<Nothing>
}

fun <T> CoreResult<T>.getOrThrow(): T =
    when (this) {
        is CoreResult.Success -> value
        is CoreResult.Failure -> throw IllegalStateException("CoreResult failed with error: $error")
    }

data class WordwayUiState(
    val learner: Learner,
    val tracks: List<Track>,
    val activeTrack: Track?,
    val activeConsents: Set<ConsentType>,
    val recommendedProcessingMode: ProcessingMode,
    val deviceAssessment: DeviceAssessment? = null,
    val modelPacks: List<ModelPack> = emptyList(),
    val modelPackCatalog: List<ModelPackEntry> = emptyList(),
    val queuedAsks: List<QueuedAsk> = emptyList(),
    val lastError: CoreError? = null,
    val activeTrip: Trip? = null,
    val savedCardCount: Int = 0,
    val masteredCardCount: Int = 0,
    val dueReviewCount: Int = 0,
    val streak: StreakState = StreakState(),
    val momentsAccount: MomentsAccountState = MomentsAccountState(),
    val circleFriends: List<CircleFriend> = emptyList(),
    val inboxMoments: List<CachedMoment> = emptyList(),
    val pendingMomentSends: List<PendingMomentSend> = emptyList(),
    val latestWidgetMoment: WidgetMomentSnapshot? = null,
    val discoverFeed: List<DiscoverMoment> = emptyList(),
    val discoverExhaustedNoticeVi: String? = null,
) {
    val isOfflineCoreReady: Boolean
        get() =
            modelPacks.any {
                it.tier == ModelPackTier.CORE_OFFLINE && it.status == ModelPackStatus.INSTALLED
            }

    val isCloudConsentActive: Boolean
        get() = ConsentType.CLOUD_PROCESSING in activeConsents

    val processingMode: ProcessingMode
        get() = learner.processingMode

    val deviceTier: DeviceTier?
        get() = learner.deviceTier

    val queuedAskCount: Int
        get() = queuedAsks.size

    val streakCount: Int
        get() = streak.currentCount

    val longestStreakCount: Int
        get() = streak.longestCount

    val lastLearningDay: String?
        get() = streak.lastLearningDay

    val clockRollbackDetected: Boolean
        get() = streak.clockRollbackDetected
}
