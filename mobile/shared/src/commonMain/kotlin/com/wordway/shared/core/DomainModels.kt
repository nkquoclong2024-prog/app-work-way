package com.wordway.shared.core

import com.wordway.shared.core.engine.EngineFailure
import com.wordway.shared.core.moments.MomentsAccountState
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.OfflineBenchmarkMetrics
import com.wordway.shared.core.progress.XpProgress
import com.wordway.shared.core.speech.TtsPreferences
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
    val onboardingCompleted: Boolean = false,
    val dailyGoalMinutes: Int = DEFAULT_DAILY_GOAL_MINUTES,
    val soundEffectsEnabled: Boolean = true,
    val backgroundMusicEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val ttsSpeechRate: Float = TtsPreferences.DEFAULT_SPEECH_RATE,
    val ttsAutoPlay: Boolean = true,
    val preferredTtsPackId: String? = null,
    val totalXp: Int = 0,
) {
    val xpProgress: XpProgress
        get() = XpProgress.fromTotalXp(totalXp)

    val recommendedProcessingMode: ProcessingMode
        get() = recommendProcessingMode(deviceTier, offlineBenchmarkPassed)

    val recommendedOfflinePackId: String
        get() = recommendOfflinePackId(deviceTier, offlineBenchmarkPassed)

    companion object {
        const val DEFAULT_DAILY_GOAL_MINUTES: Int = 10
        val VALID_DAILY_GOAL_MINUTES: Set<Int> = setOf(5, 10, 15, 20)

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

        fun recommendOfflinePackId(
            deviceTier: DeviceTier?,
            offlineBenchmarkPassed: Boolean? = null,
        ): String =
            when {
                deviceTier == DeviceTier.A && offlineBenchmarkPassed != false ->
                    ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID
                else ->
                    ModelPackCatalog.CORE_OFFLINE_PACK_ID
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

    data class InvalidDailyGoalMinutes(
        val minutes: Int,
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

    data object MomentsAccountRequired : CoreError

    data object MomentsSessionExpired : CoreError

    data object MomentsAccountNotFound : CoreError

    data object MomentsAccountAlreadyExists : CoreError

    data class MomentsRateLimited(
        val retryAfterSeconds: Int? = null,
    ) : CoreError

    data class MomentsUnauthorized(
        val reason: String? = null,
    ) : CoreError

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

internal sealed interface CoreResult<out T> {
    data class Success<T>(
        val value: T,
    ) : CoreResult<T>

    data class Failure(
        val error: CoreError,
    ) : CoreResult<Nothing>
}
