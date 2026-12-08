package com.wordway.shared.core.moments

import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.CardOrigin
import com.wordway.shared.core.cards.LocalDateCodec
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Supported v1.0 Moments sign-in providers; SMS OTP is explicitly forbidden (F-71, ADR-0004). */
@Serializable
enum class MomentAuthProvider {
    EMAIL_OTP,
    GOOGLE,
    APPLE,
}

@Serializable
enum class MomentVisibility {
    DIRECT,
    PUBLIC,
}

@Serializable
enum class DirectMomentTtl(
    val wireValue: String,
    val durationMs: Long,
) {
    HOURS_24("24h", 24L * 60L * 60L * 1000L),
    DAYS_7("7d", 7L * 24L * 60L * 60L * 1000L),
    DAYS_30("30d", 30L * 24L * 60L * 60L * 1000L),
    ;

    companion object {
        fun fromWireValue(value: String): DirectMomentTtl =
            entries.firstOrNull { it.wireValue == value }
                ?: throw IllegalArgumentException("Unsupported DirectMomentTtl: $value")
    }
}

@Serializable
enum class MomentModerationStatus {
    PENDING,
    APPROVED,
    REJECTED,
    HIDDEN,
}

@Serializable
enum class MomentReportReason {
    SPAM_OR_SCAM,
    INAPPROPRIATE_IMAGE,
    HARASSMENT_OR_HATE,
    PERSONAL_DATA_EXPOSURE,
    NON_LEARNING_CONTENT,
    OTHER,
}

@Serializable
enum class PushTokenPlatform {
    ANDROID_FCM,
    IOS_APNS,
}

@Serializable
enum class PendingMomentStatus {
    PENDING,
    FAILED,
}

@Serializable
data class MomentsAccountState(
    val accountId: String? = null,
    val displayName: String? = null,
    val authProvider: MomentAuthProvider? = null,
    val discoverEnabled: Boolean = false,
    val ageGateLockedUnder16: Boolean = false,
    val circleCount: Int = 0,
    val circleLimit: Int = CIRCLE_LIMIT,
) {
    val isSignedIn: Boolean
        get() = accountId != null && !ageGateLockedUnder16

    companion object {
        const val CIRCLE_LIMIT: Int = 20
        const val MINIMUM_AGE_YEARS: Int = 16
    }
}

@Serializable
data class CircleFriend(
    val friendshipId: String,
    val accountId: String,
    val displayName: String,
    val createdAtUtcMs: Long,
)

@Serializable
data class FriendInvite(
    val inviteCode: String,
    val inviteUrl: String,
    val expiresAtUtcMs: Long,
)

@Serializable
data class EmailOtpChallengePayload(
    val challengeId: String,
    val expiresAtUtcMs: Long,
)

@Serializable
internal data class WireEmailOtpTokenPayload(
    val email: String,
    val code: String,
    @SerialName("challenge_id") val challengeId: String? = null,
)

private val emailOtpTokenJson =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

/**
 * Encodes structured JSON `provider_token` for `MomentAuthProvider.EMAIL_OTP` matching
 * `/api/moments/v1/accounts` and `/api/moments/v1/sessions` (ADR-0009).
 */
fun encodeEmailOtpToken(
    email: String,
    code: String,
    challengeId: String? = null,
): String =
    emailOtpTokenJson.encodeToString(
        WireEmailOtpTokenPayload(
            email = email.trim(),
            code = code.trim(),
            challengeId = challengeId?.trim()?.takeIf { it.isNotEmpty() },
        ),
    )

internal fun decodeEmailOtpTokenOrNull(raw: String): WireEmailOtpTokenPayload? {
    val trimmed = raw.trim()
    if (trimmed.startsWith("{")) {
        return runCatching { emailOtpTokenJson.decodeFromString<WireEmailOtpTokenPayload>(trimmed) }.getOrNull()
    }
    val colonIdx = trimmed.lastIndexOf(':')
    if (colonIdx > 0) {
        val left = trimmed.substring(0, colonIdx).trim()
        val right = trimmed.substring(colonIdx + 1).trim()
        if (left.contains("@")) {
            return WireEmailOtpTokenPayload(email = left, code = right, challengeId = null)
        }
    }
    return null
}

/**
 * Validated square-photo metadata sent prior to uploading a Moment photo (PRD §8.3, F-81, F-82).
 * Audio uploads are strictly forbidden on Moments.
 */
@Serializable
data class SquarePhotoPayload(
    val localUri: String,
    val contentType: String = "image/webp",
    val widthPx: Int = 1080,
    val heightPx: Int = 1080,
    val byteSize: Int = 65_536,
    val sha256: String,
    val exifStripped: Boolean = true,
    val facePlateBlurApplied: Boolean = true,
    @Transient
    val photoBytes: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SquarePhotoPayload) return false
        return localUri == other.localUri &&
            contentType == other.contentType &&
            widthPx == other.widthPx &&
            heightPx == other.heightPx &&
            byteSize == other.byteSize &&
            sha256 == other.sha256 &&
            exifStripped == other.exifStripped &&
            facePlateBlurApplied == other.facePlateBlurApplied &&
            (
                (photoBytes == null && other.photoBytes == null) ||
                    (photoBytes != null && other.photoBytes != null && photoBytes.contentEquals(other.photoBytes))
            )
    }

    override fun hashCode(): Int {
        var result = localUri.hashCode()
        result = 31 * result + contentType.hashCode()
        result = 31 * result + widthPx
        result = 31 * result + heightPx
        result = 31 * result + byteSize
        result = 31 * result + sha256.hashCode()
        result = 31 * result + exifStripped.hashCode()
        result = 31 * result + facePlateBlurApplied.hashCode()
        result = 31 * result + (photoBytes?.contentHashCode() ?: 0)
        return result
    }

    fun validateFor(visibility: MomentVisibility): String? {
        if (localUri.trim().isEmpty()) {
            return "Photo URI must not be blank"
        }
        if (contentType != "image/webp" && contentType != "image/jpeg") {
            return "Only image/webp and image/jpeg square photos are allowed (audio is forbidden)"
        }
        if (widthPx !in 256..1080 || heightPx !in 256..1080 || widthPx != heightPx) {
            return "Moment photo must be 1:1 square between 256px and 1080px"
        }
        if (byteSize !in 1_024..1_048_576) {
            return "Moment photo byteSize must be between 1024 and 1048576 bytes"
        }
        if (!SHA256_REGEX.matches(sha256)) {
            return "sha256 must be a 64-character lowercase hex digest"
        }
        if (!exifStripped) {
            return "EXIF/GPS metadata must be stripped on device before sending"
        }
        if (visibility == MomentVisibility.PUBLIC && !facePlateBlurApplied) {
            return "Public Moments require face and license-plate privacy blur"
        }
        return null
    }

    companion object {
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
    }
}

/**
 * Immutable Moment snapshot stored in local `moments_cache` (no Mastery, no sender audio — AC-07.2).
 */
@Serializable
data class CachedMoment(
    val momentId: String,
    val senderAccountId: String?,
    val senderDisplayName: String,
    val visibility: MomentVisibility,
    val term: String,
    val sense: String,
    val partOfSpeech: PartOfSpeech,
    val phonetic: String,
    val topic: String,
    val difficulty: Difficulty,
    val targetLanguage: TargetLanguage,
    val nativeLanguage: LanguageCode,
    val photoUrl: String,
    val moderationStatus: MomentModerationStatus,
    val rejectionReason: String? = null,
    val isOfficialSeed: Boolean = false,
    val createdAtUtcMs: Long,
    val expiresAtUtcMs: Long? = null,
    val savedLocally: Boolean = false,
)

@Serializable
data class FriendSaveInfo(
    val accountId: String,
    val displayName: String,
    val savedAtUtcMs: Long,
)

@Serializable
data class SentMomentItem(
    val moment: CachedMoment,
    val saveCount: Int,
    val savedByFriends: List<FriendSaveInfo> = emptyList(),
)

@Serializable
data class PendingMomentSend(
    val id: String,
    val cardId: String,
    val visibility: MomentVisibility,
    val cardOrigin: CardOrigin,
    val isLearnerEdited: Boolean,
    val term: String,
    val sense: String,
    val partOfSpeech: PartOfSpeech,
    val phonetic: String,
    val topic: String,
    val difficulty: Difficulty,
    val targetLanguage: TargetLanguage,
    val nativeLanguage: LanguageCode,
    val photo: SquarePhotoPayload,
    val recipientAccountIds: List<String>,
    val ttl: DirectMomentTtl,
    val status: PendingMomentStatus,
    val lastError: String? = null,
    val createdAtUtcMs: Long,
    val updatedAtUtcMs: Long,
)

/**
 * Lightweight widget snapshot sourced strictly from local `moments_cache` (Circle friends only — F-74, EC-39).
 */
@Serializable
data class WidgetMomentSnapshot(
    val momentId: String,
    val senderDisplayName: String,
    val term: String,
    val sense: String,
    val phonetic: String,
    val targetLanguage: TargetLanguage,
    val photoUrl: String,
    val expiresAtUtcMs: Long?,
    val deepLinkUri: String = "wordway://moments/$momentId",
)

sealed interface SaveMomentOutcome {
    data class Saved(
        val card: Card,
        val trackCreated: Boolean,
    ) : SaveMomentOutcome

    data class DuplicateFound(
        val existingCardId: String,
        val momentId: String,
    ) : SaveMomentOutcome

    data class TrackRequired(
        val targetLanguage: TargetLanguage,
        val momentId: String,
    ) : SaveMomentOutcome
}

sealed interface SendMomentOutcome {
    data class Sent(
        val moment: CachedMoment,
    ) : SendMomentOutcome

    data class QueuedOffline(
        val pending: PendingMomentSend,
    ) : SendMomentOutcome
}

data class DrainPendingMomentsResult(
    val sentCount: Int,
    val failedCount: Int,
    val remainingCount: Int,
)

data class BlockSenderOutcome(
    val blockedAccountId: String,
    val friendshipSevered: Boolean,
    val cachedMomentsRemoved: Int,
    val savedCardsAnonymized: Int,
)

@Serializable
enum class SeenMomentReason {
    VIEWED,
    SAVED,
    REPORTED,
    GONE,
}

/**
 * Moderated PublicMoment item fetched in 50-item cursor batches for on-device Discover ranking (F-88, F-89).
 * Never enters local `moments_cache` or Home-Screen Widgets (AC-08.1).
 */
@Serializable
data class DiscoverMoment(
    val momentId: String,
    val senderDisplayName: String,
    val term: String,
    val sense: String,
    val partOfSpeech: PartOfSpeech,
    val phonetic: String,
    val topic: String,
    val difficulty: Difficulty,
    val targetLanguage: TargetLanguage,
    val nativeLanguage: LanguageCode,
    val photoUrl: String,
    val isOfficialSeed: Boolean,
    val approvedAtUtcMs: Long,
    val saveCount: Int,
)

data class DiscoverBatchPage(
    val items: List<DiscoverMoment>,
    val nextCursor: String? = null,
    val hasMore: Boolean = false,
)

data class DiscoverFeedState(
    val items: List<DiscoverMoment>,
    val nextCursor: String? = null,
    val hasMore: Boolean = false,
    val exhaustedNoticeVi: String? = null,
)

sealed interface SaveDiscoverMomentOutcome {
    data class Saved(
        val card: Card,
    ) : SaveDiscoverMomentOutcome

    data class DuplicateFound(
        val existingCardId: String,
        val momentId: String,
    ) : SaveDiscoverMomentOutcome

    data class MomentGone(
        val momentId: String,
        val noticeVi: String,
    ) : SaveDiscoverMomentOutcome
}

internal object MomentsAgeCalculator {
    private const val ICT_OFFSET_MINUTES: Int = 7 * 60

    fun completedAgeYearsUtc(
        dateOfBirth: String,
        nowUtcMs: Long,
    ): Int? = completedAgeYearsAtOffset(dateOfBirth = dateOfBirth, nowUtcMs = nowUtcMs, tzOffsetMinutes = 0)

    fun completedAgeYearsIct(
        dateOfBirth: String,
        nowUtcMs: Long,
    ): Int? =
        completedAgeYearsAtOffset(
            dateOfBirth = dateOfBirth,
            nowUtcMs = nowUtcMs,
            tzOffsetMinutes = ICT_OFFSET_MINUTES,
        )

    private fun completedAgeYearsAtOffset(
        dateOfBirth: String,
        nowUtcMs: Long,
        tzOffsetMinutes: Int,
    ): Int? {
        val trimmed = dateOfBirth.trim()
        if (!LocalDateCodec.isValidIsoDate(trimmed)) {
            return null
        }
        val todayIso = LocalDateCodec.localDateString(nowUtcMs, tzOffsetMinutes)
        val birthYear = trimmed.substring(0, 4).toInt()
        val birthMonth = trimmed.substring(5, 7).toInt()
        val birthDay = trimmed.substring(8, 10).toInt()
        val nowYear = todayIso.substring(0, 4).toInt()
        val nowMonth = todayIso.substring(5, 7).toInt()
        val nowDay = todayIso.substring(8, 10).toInt()

        var age = nowYear - birthYear
        if (nowMonth < birthMonth || (nowMonth == birthMonth && nowDay < birthDay)) {
            age -= 1
        }
        return if (age >= 0) age else null
    }
}
