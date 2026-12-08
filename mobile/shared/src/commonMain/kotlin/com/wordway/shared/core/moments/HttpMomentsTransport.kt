package com.wordway.shared.core.moments

import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.cards.LocalDateCodec
import com.wordway.shared.core.packs.ModelPackHttpProtocol
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class MomentsRawHttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val jsonBody: String? = null,
    val binaryBody: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MomentsRawHttpRequest) return false
        return method == other.method &&
            url == other.url &&
            headers == other.headers &&
            jsonBody == other.jsonBody &&
            (
                (binaryBody == null && other.binaryBody == null) ||
                    (binaryBody != null && other.binaryBody != null && binaryBody.contentEquals(other.binaryBody))
            )
    }

    override fun hashCode(): Int {
        var result = method.hashCode()
        result = 31 * result + url.hashCode()
        result = 31 * result + headers.hashCode()
        result = 31 * result + (jsonBody?.hashCode() ?: 0)
        result = 31 * result + (binaryBody?.contentHashCode() ?: 0)
        return result
    }
}

sealed interface MomentsRawHttpResponse {
    data class Http(
        val statusCode: Int,
        val body: String,
        val headers: Map<String, String> = emptyMap(),
    ) : MomentsRawHttpResponse

    data class NetworkError(
        val message: String,
    ) : MomentsRawHttpResponse
}

/**
 * Thin platform/Ktor HTTP seam for `/api/moments/v1` (mirrors `CloudHttpTransport`).
 */
interface MomentsRawHttpClient {
    suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse

    /**
     * Executes an HTTP `PUT` of raw binary square photo bytes to a presigned S3/R2 upload URL
     * with the signed `Content-Type` header and any extra signed headers (such as
     * `x-amz-content-sha256`), without forwarding Bearer `Authorization`.
     */
    suspend fun uploadPresignedPhoto(
        uploadUrl: String,
        contentType: String,
        bytes: ByteArray,
        headers: Map<String, String> = emptyMap(),
    ): MomentsRawHttpResponse {
        val requestHeaders =
            buildMap {
                headers.forEach { (key, value) ->
                    if (!key.equals("Content-Type", ignoreCase = true) &&
                        !key.equals("Authorization", ignoreCase = true)
                    ) {
                        put(key, value)
                    }
                }
                put("Content-Type", contentType)
            }
        return execute(
            MomentsRawHttpRequest(
                method = "PUT",
                url = uploadUrl,
                headers = requestHeaders,
                binaryBody = bytes,
            ),
        )
    }
}

@Serializable
private data class WireErrorDto(
    val code: String = "BAD_REQUEST",
    val message: String = "Request failed",
)

@Serializable
private data class WireAccountSummaryDto(
    @SerialName("account_id") val accountId: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("discover_enabled") val discoverEnabled: Boolean,
    @SerialName("circle_count") val circleCount: Int,
    @SerialName("auth_provider") val authProvider: MomentAuthProvider? = null,
)

@Serializable
private data class WireAuthSessionDto(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("expires_at_utc") val expiresAtUtc: String,
    val account: WireAccountSummaryDto,
)

@Serializable
private data class WireEmailOtpRequestBody(
    val email: String,
)

@Serializable
private data class WireEmailOtpChallengeDto(
    @SerialName("challenge_id") val challengeId: String,
    @SerialName("expires_at_utc") val expiresAtUtc: String,
)

@Serializable
private data class WireRefreshSessionBody(
    @SerialName("refresh_token") val refreshToken: String,
)

@Serializable
private data class WireDeleteAccountDto(
    val deleted: Boolean,
    @SerialName("media_hard_delete_within_hours") val mediaHardDeleteWithinHours: Int,
)

@Serializable
private data class WireFriendInviteDto(
    @SerialName("invite_code") val inviteCode: String,
    @SerialName("invite_url") val inviteUrl: String,
    @SerialName("expires_at_utc") val expiresAtUtc: String,
)

@Serializable
private data class WireFriendshipDto(
    @SerialName("friendship_id") val friendshipId: String,
    @SerialName("friend_account_id") val friendAccountId: String,
    @SerialName("friend_display_name") val friendDisplayName: String,
    @SerialName("created_at_utc") val createdAtUtc: String,
)

@Serializable
private data class WireFriendListDto(
    val items: List<WireFriendshipDto>,
)

@Serializable
private data class WireMediaUploadDto(
    @SerialName("media_key") val mediaKey: String,
    @SerialName("upload_url") val uploadUrl: String,
    @SerialName("expires_at_utc") val expiresAtUtc: String,
)

@Serializable
private data class WireMomentSummaryDto(
    @SerialName("moment_id") val momentId: String,
    @SerialName("sender_account_id") val senderAccountId: String? = null,
    @SerialName("sender_display_name") val senderDisplayName: String,
    val visibility: MomentVisibility,
    val term: String,
    val sense: String,
    @SerialName("part_of_speech") val partOfSpeech: PartOfSpeech,
    val phonetic: String,
    val topic: String,
    val difficulty: Difficulty,
    @SerialName("target_language") val targetLanguage: TargetLanguage,
    @SerialName("native_language") val nativeLanguage: LanguageCode,
    @SerialName("photo_url") val photoUrl: String,
    @SerialName("moderation_status") val moderationStatus: MomentModerationStatus,
    @SerialName("rejection_reason") val rejectionReason: String? = null,
    @SerialName("is_official_seed") val isOfficialSeed: Boolean = false,
    @SerialName("created_at_utc") val createdAtUtc: String? = null,
    @SerialName("expires_at_utc") val expiresAtUtc: String? = null,
)

@Serializable
private data class WireMomentFeedDto(
    val items: List<WireMomentSummaryDto>,
)

@Serializable
private data class WireFriendSaveDto(
    @SerialName("account_id") val accountId: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("saved_at_utc") val savedAtUtc: String? = null,
)

@Serializable
private data class WireSentMomentDto(
    val moment: WireMomentSummaryDto,
    @SerialName("save_count") val saveCount: Int,
    @SerialName("saved_by_friends") val savedByFriends: List<WireFriendSaveDto> = emptyList(),
)

@Serializable
private data class WireSentMomentFeedDto(
    val items: List<WireSentMomentDto>,
)

@Serializable
private data class WireRecordSaveDto(
    @SerialName("saved_at_utc") val savedAtUtc: String? = null,
)

@Serializable
private data class WireDiscoverSettingDto(
    @SerialName("discover_enabled") val discoverEnabled: Boolean,
)

@Serializable
private data class WireDiscoverItemDto(
    @SerialName("moment_id") val momentId: String,
    @SerialName("sender_display_name") val senderDisplayName: String,
    val term: String,
    val sense: String,
    @SerialName("part_of_speech") val partOfSpeech: PartOfSpeech,
    val phonetic: String,
    val topic: String,
    val difficulty: Difficulty,
    @SerialName("target_language") val targetLanguage: TargetLanguage,
    @SerialName("native_language") val nativeLanguage: LanguageCode,
    @SerialName("photo_url") val photoUrl: String,
    @SerialName("is_official_seed") val isOfficialSeed: Boolean,
    @SerialName("approved_at_utc") val approvedAtUtc: String? = null,
    @SerialName("save_count") val saveCount: Int,
)

@Serializable
private data class WireDiscoverBatchDto(
    val items: List<WireDiscoverItemDto>,
    @SerialName("next_cursor") val nextCursor: String? = null,
    @SerialName("has_more") val hasMore: Boolean = false,
)

@Serializable
private data class WireReportCreatedDto(
    @SerialName("report_id") val reportId: String,
)

@Serializable
private data class WireBlockAccountDto(
    @SerialName("friendship_severed") val friendshipSevered: Boolean,
)

@Serializable
private data class WireCreateAccountBody(
    @SerialName("auth_provider") val authProvider: String,
    @SerialName("provider_token") val providerToken: String,
    @SerialName("provider_nonce") val providerNonce: String? = null,
    @SerialName("display_name") val displayName: String,
    @SerialName("date_of_birth") val dateOfBirth: String,
    @SerialName("age_attested_16_plus") val ageAttested16Plus: Boolean,
)

@Serializable
private data class WireCreateSessionBody(
    @SerialName("auth_provider") val authProvider: String,
    @SerialName("provider_token") val providerToken: String,
    @SerialName("provider_nonce") val providerNonce: String? = null,
)

@Serializable
private data class WireMediaUploadBody(
    @SerialName("content_type") val contentType: String,
    @SerialName("width_px") val widthPx: Int,
    @SerialName("height_px") val heightPx: Int,
    @SerialName("is_square") val isSquare: Boolean,
    @SerialName("byte_size") val byteSize: Int,
    val sha256: String,
    @SerialName("exif_stripped") val exifStripped: Boolean,
    @SerialName("face_plate_blur_applied") val facePlateBlurApplied: Boolean,
)

@Serializable
private data class WireCreateMomentBody(
    val visibility: String,
    @SerialName("card_origin") val cardOrigin: String,
    @SerialName("is_learner_edited") val isLearnerEdited: Boolean,
    val term: String,
    val sense: String,
    @SerialName("part_of_speech") val partOfSpeech: String,
    val phonetic: String,
    val topic: String,
    val difficulty: String,
    @SerialName("target_language") val targetLanguage: String,
    @SerialName("native_language") val nativeLanguage: String,
    @SerialName("media_key") val mediaKey: String,
    @SerialName("recipient_account_ids") val recipientAccountIds: List<String>? = null,
    val ttl: String? = null,
)

@Serializable
private data class WireUpdateTtlBody(
    val ttl: String,
)

@Serializable
private data class WireCreateReportBody(
    @SerialName("target_type") val targetType: String,
    @SerialName("target_id") val targetId: String,
    @SerialName("reason_code") val reasonCode: String,
    val details: String? = null,
)

@Serializable
private data class WireBlockBody(
    @SerialName("target_account_id") val targetAccountId: String,
)

@Serializable
private data class WirePushTokenBody(
    val platform: String,
    val token: String,
)

/**
 * Pure-KMP JSON/HTTP implementation of [MomentsTransport] matching `contracts/openapi/moments-v1.yaml`.
 * Enforces AC-08.2 on the wire: `fetchDiscoverBatch` sends ONLY `targetLanguage`, `cursor`, and `limit`.
 */
class HttpMomentsTransport(
    baseUrl: String,
    private val httpClient: MomentsRawHttpClient,
    private val nowProvider: () -> Long = { 0L },
    private val localPhotoBytesLoader: (String) -> ByteArray? = { null },
) : MomentsTransport {
    private val apiBase = baseUrl.trimEnd('/')
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }

    private fun authHeaders(accessToken: String): Map<String, String> =
        mapOf(
            "Authorization" to "Bearer $accessToken",
            "Content-Type" to "application/json",
        )

    private fun mapError(
        statusCode: Int,
        rawBody: String,
        headers: Map<String, String> = emptyMap(),
    ): MomentsTransportFailure {
        val dto =
            runCatching { json.decodeFromString<WireErrorDto>(rawBody) }
                .getOrElse { WireErrorDto("BAD_REQUEST", rawBody.ifBlank { "HTTP $statusCode" }) }
        val retryAfterSeconds =
            headers.entries
                .firstOrNull { (k, _) -> k.equals("Retry-After", ignoreCase = true) }
                ?.value
                ?.trim()
                ?.toIntOrNull()
                ?.takeIf { it >= 0 }
        return when {
            dto.code == "AGE_GATE_UNDER_16" -> MomentsTransportFailure.AgeGateUnder16(dto.message)
            dto.code == "ACCOUNT_SUSPENDED" -> MomentsTransportFailure.AccountSuspended(dto.message)
            dto.code == "ACCOUNT_NOT_FOUND" -> MomentsTransportFailure.AccountNotFound(dto.message)
            dto.code == "ACCOUNT_ALREADY_EXISTS" -> MomentsTransportFailure.AccountAlreadyExists(dto.message)
            dto.code == "RATE_LIMITED" || statusCode == 429 ->
                MomentsTransportFailure.RateLimited(
                    retryAfterSeconds = retryAfterSeconds,
                    message = dto.message,
                )
            dto.code == "UNAUTHORIZED" || statusCode == 401 ->
                MomentsTransportFailure.Unauthorized(dto.message)
            dto.code == "CIRCLE_LIMIT_REACHED" -> MomentsTransportFailure.CircleLimitReached(dto.message)
            dto.code == "MANUAL_CARD_NOT_ELIGIBLE_FOR_DISCOVER" ->
                MomentsTransportFailure.ManualCardNotEligible(dto.message)
            dto.code == "PUBLIC_POSTING_SUSPENDED" -> MomentsTransportFailure.PublicPostingSuspended(dto.message)
            dto.code == "DISCOVER_NOT_ENABLED" -> MomentsTransportFailure.DiscoverNotEnabled(dto.message)
            dto.code == "MOMENT_GONE" -> MomentsTransportFailure.MomentGone(dto.message)
            dto.code == "INVALID_MEDIA_DIMENSIONS" || dto.code == "UNSUPPORTED_MEDIA_TYPE" ->
                MomentsTransportFailure.InvalidMedia(dto.code, dto.message)
            else -> MomentsTransportFailure.ApiError(statusCode, dto.code, dto.message)
        }
    }

    private suspend inline fun <reified T> callJson(
        method: String,
        path: String,
        accessToken: String? = null,
        body: String? = null,
    ): MomentsTransportResult<T> {
        val headers =
            if (accessToken != null) {
                authHeaders(accessToken)
            } else {
                mapOf("Content-Type" to "application/json")
            }
        val response =
            httpClient.execute(
                MomentsRawHttpRequest(
                    method = method,
                    url = "$apiBase$path",
                    headers = headers,
                    jsonBody = body,
                ),
            )
        return when (response) {
            is MomentsRawHttpResponse.NetworkError ->
                MomentsTransportResult.Failure(MomentsTransportFailure.NetworkUnavailable)
            is MomentsRawHttpResponse.Http -> {
                if (response.statusCode !in 200..299) {
                    MomentsTransportResult.Failure(mapError(response.statusCode, response.body, response.headers))
                } else {
                    val decoded =
                        runCatching { json.decodeFromString<T>(response.body) }
                            .getOrElse { err ->
                                return MomentsTransportResult.Failure(
                                    MomentsTransportFailure.ApiError(
                                        statusCode = response.statusCode,
                                        code = "DECODE_ERROR",
                                        message = err.message ?: "Failed to decode JSON response",
                                    ),
                                )
                            }
                    MomentsTransportResult.Success(decoded)
                }
            }
        }
    }

    private suspend fun callNoContent(
        method: String,
        path: String,
        accessToken: String,
    ): MomentsTransportResult<Unit> =
        when (
            val response =
                httpClient.execute(
                    MomentsRawHttpRequest(
                        method = method,
                        url = "$apiBase$path",
                        headers = authHeaders(accessToken),
                    ),
                )
        ) {
            is MomentsRawHttpResponse.NetworkError ->
                MomentsTransportResult.Failure(MomentsTransportFailure.NetworkUnavailable)
            is MomentsRawHttpResponse.Http ->
                if (response.statusCode in 200..299) {
                    MomentsTransportResult.Success(Unit)
                } else {
                    MomentsTransportResult.Failure(mapError(response.statusCode, response.body, response.headers))
                }
        }

    private fun decodeError(message: String): MomentsTransportResult.Failure =
        MomentsTransportResult.Failure(
            MomentsTransportFailure.ApiError(
                statusCode = 200,
                code = "DECODE_ERROR",
                message = message,
            ),
        )

    private fun parseRequiredTimestamp(
        raw: String,
        fieldName: String,
    ): Long =
        LocalDateCodec.parseIso8601UtcToEpochMs(raw)
            ?: throw IllegalArgumentException("Invalid ISO-8601 timestamp for $fieldName")

    private fun parseOptionalTimestamp(
        raw: String?,
        fieldName: String,
    ): Long? {
        if (raw == null) return null
        return LocalDateCodec.parseIso8601UtcToEpochMs(raw)
            ?: throw IllegalArgumentException("Invalid ISO-8601 timestamp for $fieldName")
    }

    private inline fun <T> mapDecoded(block: () -> T): MomentsTransportResult<T> =
        try {
            MomentsTransportResult.Success(block())
        } catch (err: IllegalArgumentException) {
            decodeError(err.message ?: "Invalid Moments payload")
        }

    private fun WireMomentSummaryDto.toCached(): CachedMoment =
        CachedMoment(
            momentId = momentId,
            senderAccountId = senderAccountId,
            senderDisplayName = senderDisplayName,
            visibility = visibility,
            term = term,
            sense = sense,
            partOfSpeech = partOfSpeech,
            phonetic = phonetic,
            topic = topic,
            difficulty = difficulty,
            targetLanguage = targetLanguage,
            nativeLanguage = nativeLanguage,
            photoUrl = photoUrl,
            moderationStatus = moderationStatus,
            rejectionReason = rejectionReason,
            isOfficialSeed = isOfficialSeed,
            createdAtUtcMs = parseOptionalTimestamp(createdAtUtc, "created_at_utc") ?: nowProvider(),
            expiresAtUtcMs = parseOptionalTimestamp(expiresAtUtc, "expires_at_utc"),
        )

    override suspend fun requestEmailOtp(email: String): MomentsTransportResult<EmailOtpChallengePayload> {
        val body = json.encodeToString(WireEmailOtpRequestBody(email = email.trim()))
        return when (val res = callJson<WireEmailOtpChallengeDto>("POST", "/auth/email-otp", body = body)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success ->
                mapDecoded {
                    EmailOtpChallengePayload(
                        challengeId = res.value.challengeId,
                        expiresAtUtcMs = parseRequiredTimestamp(res.value.expiresAtUtc, "expires_at_utc"),
                    )
                }
        }
    }

    override suspend fun createAccount(
        provider: MomentAuthProvider,
        providerToken: String,
        displayName: String,
        dateOfBirth: String,
        ageAttested16Plus: Boolean,
        providerNonce: String?,
    ): MomentsTransportResult<MomentsSessionPayload> {
        val body =
            json.encodeToString(
                WireCreateAccountBody(
                    authProvider = provider.name,
                    providerToken = providerToken,
                    providerNonce = providerNonce?.trim()?.takeIf { it.isNotEmpty() },
                    displayName = displayName,
                    dateOfBirth = dateOfBirth,
                    ageAttested16Plus = ageAttested16Plus,
                ),
            )
        return when (val res = callJson<WireAuthSessionDto>("POST", "/accounts", body = body)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success ->
                mapDecoded {
                    MomentsSessionPayload(
                        accountId = res.value.account.accountId,
                        displayName = res.value.account.displayName,
                        authProvider = res.value.account.authProvider ?: provider,
                        accessToken = res.value.accessToken,
                        expiresAtUtcMs = parseRequiredTimestamp(res.value.expiresAtUtc, "expires_at_utc"),
                        discoverEnabled = res.value.account.discoverEnabled,
                        circleCount = res.value.account.circleCount,
                        refreshToken = res.value.refreshToken,
                    )
                }
        }
    }

    override suspend fun createSession(
        provider: MomentAuthProvider,
        providerToken: String,
        providerNonce: String?,
    ): MomentsTransportResult<MomentsSessionPayload> {
        val body =
            json.encodeToString(
                WireCreateSessionBody(
                    authProvider = provider.name,
                    providerToken = providerToken,
                    providerNonce = providerNonce?.trim()?.takeIf { it.isNotEmpty() },
                ),
            )
        return when (val res = callJson<WireAuthSessionDto>("POST", "/sessions", body = body)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success ->
                mapDecoded {
                    MomentsSessionPayload(
                        accountId = res.value.account.accountId,
                        displayName = res.value.account.displayName,
                        authProvider = res.value.account.authProvider ?: provider,
                        accessToken = res.value.accessToken,
                        expiresAtUtcMs = parseRequiredTimestamp(res.value.expiresAtUtc, "expires_at_utc"),
                        discoverEnabled = res.value.account.discoverEnabled,
                        circleCount = res.value.account.circleCount,
                        refreshToken = res.value.refreshToken,
                    )
                }
        }
    }

    override suspend fun refreshSession(refreshToken: String): MomentsTransportResult<MomentsSessionPayload> {
        val body = json.encodeToString(WireRefreshSessionBody(refreshToken = refreshToken))
        return when (val res = callJson<WireAuthSessionDto>("POST", "/sessions/refresh", body = body)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success ->
                mapDecoded {
                    MomentsSessionPayload(
                        accountId = res.value.account.accountId,
                        displayName = res.value.account.displayName,
                        authProvider = res.value.account.authProvider ?: MomentAuthProvider.EMAIL_OTP,
                        accessToken = res.value.accessToken,
                        expiresAtUtcMs = parseRequiredTimestamp(res.value.expiresAtUtc, "expires_at_utc"),
                        discoverEnabled = res.value.account.discoverEnabled,
                        circleCount = res.value.account.circleCount,
                        refreshToken = res.value.refreshToken,
                    )
                }
        }
    }

    override suspend fun signOutSession(accessToken: String): MomentsTransportResult<Unit> =
        callNoContent("DELETE", "/sessions/me", accessToken)

    override suspend fun deleteAccount(accessToken: String): MomentsTransportResult<Int> =
        when (val res = callJson<WireDeleteAccountDto>("DELETE", "/accounts/me", accessToken = accessToken)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success -> MomentsTransportResult.Success(res.value.mediaHardDeleteWithinHours)
        }

    override suspend fun createFriendInvite(accessToken: String): MomentsTransportResult<FriendInvite> =
        when (val res = callJson<WireFriendInviteDto>("POST", "/friends/invites", accessToken = accessToken)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success ->
                mapDecoded {
                    FriendInvite(
                        inviteCode = res.value.inviteCode,
                        inviteUrl = res.value.inviteUrl,
                        expiresAtUtcMs = parseRequiredTimestamp(res.value.expiresAtUtc, "expires_at_utc"),
                    )
                }
        }

    override suspend fun acceptFriendInvite(
        accessToken: String,
        inviteCode: String,
    ): MomentsTransportResult<CircleFriend> =
        when (
            val res =
                callJson<WireFriendshipDto>(
                    "POST",
                    "/friends/invites/${percentEncodeUriComponent(inviteCode)}/accept",
                    accessToken = accessToken,
                )
        ) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success ->
                mapDecoded {
                    CircleFriend(
                        friendshipId = res.value.friendshipId,
                        accountId = res.value.friendAccountId,
                        displayName = res.value.friendDisplayName,
                        createdAtUtcMs = parseRequiredTimestamp(res.value.createdAtUtc, "created_at_utc"),
                    )
                }
        }

    override suspend fun removeFriend(
        accessToken: String,
        friendAccountId: String,
    ): MomentsTransportResult<Unit> =
        callNoContent("DELETE", "/friends/${percentEncodeUriComponent(friendAccountId)}", accessToken)

    override suspend fun listFriends(accessToken: String): MomentsTransportResult<List<CircleFriend>> =
        when (val res = callJson<WireFriendListDto>("GET", "/friends", accessToken = accessToken)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success ->
                mapDecoded {
                    res.value.items.map {
                        CircleFriend(
                            friendshipId = it.friendshipId,
                            accountId = it.friendAccountId,
                            displayName = it.friendDisplayName,
                            createdAtUtcMs = parseRequiredTimestamp(it.createdAtUtc, "created_at_utc"),
                        )
                    }
                }
        }

    override suspend fun requestMediaUpload(
        accessToken: String,
        photo: SquarePhotoPayload,
    ): MomentsTransportResult<MediaUploadTicket> {
        val body =
            json.encodeToString(
                WireMediaUploadBody(
                    contentType = photo.contentType,
                    widthPx = photo.widthPx,
                    heightPx = photo.heightPx,
                    isSquare = photo.widthPx == photo.heightPx,
                    byteSize = photo.byteSize,
                    sha256 = photo.sha256,
                    exifStripped = photo.exifStripped,
                    facePlateBlurApplied = photo.facePlateBlurApplied,
                ),
            )
        return when (val res = callJson<WireMediaUploadDto>("POST", "/media/uploads", accessToken, body)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success ->
                mapDecoded {
                    MediaUploadTicket(
                        mediaKey = res.value.mediaKey,
                        uploadUrl = res.value.uploadUrl,
                        expiresAtUtcMs = parseRequiredTimestamp(res.value.expiresAtUtc, "expires_at_utc"),
                    )
                }
        }
    }

    override suspend fun uploadSquarePhoto(
        ticket: MediaUploadTicket,
        photo: SquarePhotoPayload,
    ): MomentsTransportResult<Unit> {
        val uploadUrl = ticket.uploadUrl.trim()
        if (isExplicitLocalOrDemoUploadUrl(uploadUrl)) {
            return MomentsTransportResult.Success(Unit)
        }
        if (!ModelPackHttpProtocol.isHttpOrHttpsUrl(uploadUrl)) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.InvalidMedia(
                    code = "INVALID_UPLOAD_URL",
                    message = "URL tải ảnh lên không hợp lệ.",
                ),
            )
        }
        val resolvedBytes =
            photo.photoBytes?.takeIf { it.isNotEmpty() }
                ?: localPhotoBytesLoader(photo.localUri)?.takeIf { it.isNotEmpty() }
                ?: return MomentsTransportResult.Failure(
                    MomentsTransportFailure.InvalidMedia(
                        code = "MISSING_PHOTO_BYTES",
                        message = "Không thể đọc dữ liệu ảnh hợp lệ để tải lên.",
                    ),
                )
        val uploadHeaders =
            photo.sha256
                .trim()
                .lowercase()
                .takeIf { it.isNotEmpty() }
                ?.let { mapOf("x-amz-content-sha256" to it) }
                ?: emptyMap()
        return uploadSquarePhoto(
            uploadUrl = uploadUrl,
            contentType = photo.contentType,
            bytes = resolvedBytes,
            headers = uploadHeaders,
        )
    }

    suspend fun uploadSquarePhoto(
        uploadUrl: String,
        contentType: String,
        bytes: ByteArray,
        headers: Map<String, String> = emptyMap(),
    ): MomentsTransportResult<Unit> {
        val normalizedUrl = uploadUrl.trim()
        if (isExplicitLocalOrDemoUploadUrl(normalizedUrl)) {
            return MomentsTransportResult.Success(Unit)
        }
        if (!ModelPackHttpProtocol.isHttpOrHttpsUrl(normalizedUrl)) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.InvalidMedia(
                    code = "INVALID_UPLOAD_URL",
                    message = "URL tải ảnh lên không hợp lệ.",
                ),
            )
        }
        if (bytes.isEmpty()) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.InvalidMedia(
                    code = "MISSING_PHOTO_BYTES",
                    message = "Không thể đọc dữ liệu ảnh hợp lệ để tải lên.",
                ),
            )
        }
        return when (
            val response =
                httpClient.uploadPresignedPhoto(
                    uploadUrl = normalizedUrl,
                    contentType = contentType,
                    bytes = bytes,
                    headers = headers,
                )
        ) {
            is MomentsRawHttpResponse.NetworkError ->
                MomentsTransportResult.Failure(MomentsTransportFailure.NetworkUnavailable)
            is MomentsRawHttpResponse.Http ->
                if (response.statusCode in 200..299) {
                    MomentsTransportResult.Success(Unit)
                } else {
                    MomentsTransportResult.Failure(mapError(response.statusCode, response.body, response.headers))
                }
        }
    }

    private fun isExplicitLocalOrDemoUploadUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.startsWith("local://") || lower.startsWith("demo://")
    }

    override suspend fun createMoment(
        accessToken: String,
        payload: CreateMomentPayload,
    ): MomentsTransportResult<CachedMoment> {
        val body =
            json.encodeToString(
                WireCreateMomentBody(
                    visibility = payload.visibility.name,
                    cardOrigin = payload.cardOrigin.name,
                    isLearnerEdited = payload.isLearnerEdited,
                    term = payload.term,
                    sense = payload.sense,
                    partOfSpeech = payload.partOfSpeech.name.lowercase(),
                    phonetic = payload.phonetic,
                    topic = payload.topic,
                    difficulty = payload.difficulty.name,
                    targetLanguage = payload.targetLanguage.isoCode,
                    nativeLanguage = payload.nativeLanguage.isoCode,
                    mediaKey = payload.mediaKey,
                    recipientAccountIds =
                        if (payload.visibility == MomentVisibility.DIRECT) payload.recipientAccountIds else null,
                    ttl = if (payload.visibility == MomentVisibility.DIRECT) payload.ttl.wireValue else null,
                ),
            )
        return when (val res = callJson<WireMomentSummaryDto>("POST", "/moments", accessToken, body)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success -> mapDecoded { res.value.toCached() }
        }
    }

    override suspend fun updateMomentTtl(
        accessToken: String,
        momentId: String,
        ttl: DirectMomentTtl,
    ): MomentsTransportResult<CachedMoment> {
        val body = json.encodeToString(WireUpdateTtlBody(ttl.wireValue))
        val encodedId = percentEncodeUriComponent(momentId)
        return when (val res = callJson<WireMomentSummaryDto>("PATCH", "/moments/$encodedId", accessToken, body)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success -> mapDecoded { res.value.toCached() }
        }
    }

    override suspend fun withdrawMoment(
        accessToken: String,
        momentId: String,
    ): MomentsTransportResult<Unit> =
        callNoContent("DELETE", "/moments/${percentEncodeUriComponent(momentId)}", accessToken)

    override suspend fun listInboxMoments(accessToken: String): MomentsTransportResult<List<CachedMoment>> =
        when (val res = callJson<WireMomentFeedDto>("GET", "/moments/inbox", accessToken = accessToken)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success -> mapDecoded { res.value.items.map { it.toCached() } }
        }

    override suspend fun listSentMoments(accessToken: String): MomentsTransportResult<List<SentMomentItem>> =
        when (val res = callJson<WireSentMomentFeedDto>("GET", "/moments/sent", accessToken = accessToken)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success ->
                mapDecoded {
                    res.value.items.map { item ->
                        SentMomentItem(
                            moment = item.moment.toCached(),
                            saveCount = item.saveCount,
                            savedByFriends =
                                item.savedByFriends.map { friend ->
                                    FriendSaveInfo(
                                        accountId = friend.accountId,
                                        displayName = friend.displayName,
                                        savedAtUtcMs =
                                            parseOptionalTimestamp(friend.savedAtUtc, "saved_at_utc")
                                                ?: nowProvider(),
                                    )
                                },
                        )
                    }
                }
        }

    override suspend fun recordMomentSave(
        accessToken: String,
        momentId: String,
    ): MomentsTransportResult<Long> {
        val encodedId = percentEncodeUriComponent(momentId)
        return when (
            val response =
                httpClient.execute(
                    MomentsRawHttpRequest(
                        method = "POST",
                        url = "$apiBase/moments/$encodedId/saves",
                        headers = authHeaders(accessToken),
                    ),
                )
        ) {
            is MomentsRawHttpResponse.NetworkError ->
                MomentsTransportResult.Failure(MomentsTransportFailure.NetworkUnavailable)
            is MomentsRawHttpResponse.Http ->
                if (response.statusCode !in 200..299) {
                    MomentsTransportResult.Failure(mapError(response.statusCode, response.body, response.headers))
                } else if (response.body.isBlank()) {
                    MomentsTransportResult.Success(nowProvider())
                } else {
                    val dto =
                        runCatching { json.decodeFromString<WireRecordSaveDto>(response.body) }
                            .getOrElse { err ->
                                return MomentsTransportResult.Failure(
                                    MomentsTransportFailure.ApiError(
                                        statusCode = response.statusCode,
                                        code = "DECODE_ERROR",
                                        message = err.message ?: "Failed to decode JSON response",
                                    ),
                                )
                            }
                    mapDecoded {
                        parseOptionalTimestamp(dto.savedAtUtc, "saved_at_utc") ?: nowProvider()
                    }
                }
        }
    }

    override suspend fun createReport(
        accessToken: String,
        targetType: String,
        targetId: String,
        reason: MomentReportReason,
        details: String?,
    ): MomentsTransportResult<String> {
        val body = json.encodeToString(WireCreateReportBody(targetType, targetId, reason.name, details))
        return when (val res = callJson<WireReportCreatedDto>("POST", "/reports", accessToken, body)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success -> MomentsTransportResult.Success(res.value.reportId)
        }
    }

    override suspend fun blockAccount(
        accessToken: String,
        targetAccountId: String,
    ): MomentsTransportResult<Boolean> {
        val body = json.encodeToString(WireBlockBody(targetAccountId))
        return when (val res = callJson<WireBlockAccountDto>("POST", "/blocks", accessToken, body)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success -> MomentsTransportResult.Success(res.value.friendshipSevered)
        }
    }

    override suspend fun registerPushToken(
        accessToken: String,
        platform: PushTokenPlatform,
        token: String,
    ): MomentsTransportResult<Unit> {
        val body = json.encodeToString(WirePushTokenBody(platform.name, token))
        return when (
            val response =
                httpClient.execute(
                    MomentsRawHttpRequest(
                        method = "POST",
                        url = "$apiBase/push-tokens",
                        headers = authHeaders(accessToken),
                        jsonBody = body,
                    ),
                )
        ) {
            is MomentsRawHttpResponse.NetworkError ->
                MomentsTransportResult.Failure(MomentsTransportFailure.NetworkUnavailable)
            is MomentsRawHttpResponse.Http ->
                if (response.statusCode in 200..299) {
                    MomentsTransportResult.Success(Unit)
                } else {
                    MomentsTransportResult.Failure(mapError(response.statusCode, response.body, response.headers))
                }
        }
    }

    override suspend fun updateDiscoverSetting(
        accessToken: String,
        enabled: Boolean,
    ): MomentsTransportResult<Boolean> {
        val body = json.encodeToString(WireDiscoverSettingDto(enabled))
        return when (val res = callJson<WireDiscoverSettingDto>("PUT", "/settings/discover", accessToken, body)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success -> MomentsTransportResult.Success(res.value.discoverEnabled)
        }
    }

    override suspend fun fetchDiscoverBatch(
        accessToken: String,
        targetLanguage: TargetLanguage,
        cursor: String?,
        limit: Int,
    ): MomentsTransportResult<DiscoverBatchPage> {
        val clamped = limit.coerceIn(1, 50)
        val cursorParam = cursor?.let { "&cursor=${percentEncodeUriComponent(it)}" } ?: ""
        val encodedLang = percentEncodeUriComponent(targetLanguage.isoCode)
        val path = "/discover?targetLanguage=$encodedLang&limit=$clamped$cursorParam"
        return when (val res = callJson<WireDiscoverBatchDto>("GET", path, accessToken = accessToken)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success ->
                mapDecoded {
                    DiscoverBatchPage(
                        items =
                            res.value.items.map { item ->
                                DiscoverMoment(
                                    momentId = item.momentId,
                                    senderDisplayName = item.senderDisplayName,
                                    term = item.term,
                                    sense = item.sense,
                                    partOfSpeech = item.partOfSpeech,
                                    phonetic = item.phonetic,
                                    topic = item.topic,
                                    difficulty = item.difficulty,
                                    targetLanguage = item.targetLanguage,
                                    nativeLanguage = item.nativeLanguage,
                                    photoUrl = item.photoUrl,
                                    isOfficialSeed = item.isOfficialSeed,
                                    approvedAtUtcMs =
                                        parseOptionalTimestamp(item.approvedAtUtc, "approved_at_utc")
                                            ?: nowProvider(),
                                    saveCount = item.saveCount,
                                )
                            },
                        nextCursor = res.value.nextCursor,
                        hasMore = res.value.hasMore,
                    )
                }
        }
    }

    companion object {
        private val HEX_DIGITS = "0123456789ABCDEF".toCharArray()

        internal fun percentEncodeUriComponent(raw: String): String {
            val bytes = raw.encodeToByteArray()
            val out = StringBuilder(bytes.size)
            for (b in bytes) {
                val unsigned = b.toInt() and 0xFF
                val isUnreserved =
                    (unsigned in 'A'.code..'Z'.code) ||
                        (unsigned in 'a'.code..'z'.code) ||
                        (unsigned in '0'.code..'9'.code) ||
                        unsigned == '-'.code ||
                        unsigned == '.'.code ||
                        unsigned == '_'.code ||
                        unsigned == '~'.code
                if (isUnreserved) {
                    out.append(unsigned.toChar())
                } else {
                    out.append('%')
                    out.append(HEX_DIGITS[unsigned ushr 4])
                    out.append(HEX_DIGITS[unsigned and 0x0F])
                }
            }
            return out.toString()
        }
    }
}
