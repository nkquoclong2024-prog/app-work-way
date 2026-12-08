package com.wordway.shared.core.moments

import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.Clock
import com.wordway.shared.core.IdGenerator
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.RandomUuidGenerator
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.cards.CardOrigin
import com.wordway.shared.core.systemClock

data class MomentsSessionPayload(
    val accountId: String,
    val displayName: String,
    val authProvider: MomentAuthProvider,
    val accessToken: String,
    val expiresAtUtcMs: Long,
    val discoverEnabled: Boolean,
    val circleCount: Int,
    val refreshToken: String? = null,
)

data class MediaUploadTicket(
    val mediaKey: String,
    val uploadUrl: String,
    val expiresAtUtcMs: Long,
)

data class CreateMomentPayload(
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
    val mediaKey: String,
    val recipientAccountIds: List<String> = emptyList(),
    val ttl: DirectMomentTtl = DirectMomentTtl.DAYS_7,
)

sealed interface MomentsTransportFailure {
    data object NetworkUnavailable : MomentsTransportFailure

    data class AgeGateUnder16(
        val message: String,
    ) : MomentsTransportFailure

    data class AccountSuspended(
        val message: String,
    ) : MomentsTransportFailure

    data class AccountNotFound(
        val message: String = "Account not found",
    ) : MomentsTransportFailure

    data class AccountAlreadyExists(
        val message: String = "Account already exists",
    ) : MomentsTransportFailure

    data class RateLimited(
        val retryAfterSeconds: Int? = null,
        val message: String = "Rate limited",
    ) : MomentsTransportFailure

    data class Unauthorized(
        val message: String? = null,
    ) : MomentsTransportFailure

    data class CircleLimitReached(
        val message: String,
    ) : MomentsTransportFailure

    data class ManualCardNotEligible(
        val message: String,
    ) : MomentsTransportFailure

    data class PublicPostingSuspended(
        val message: String,
    ) : MomentsTransportFailure

    data class DiscoverNotEnabled(
        val message: String,
    ) : MomentsTransportFailure

    data class MomentGone(
        val message: String,
    ) : MomentsTransportFailure

    data class InvalidMedia(
        val code: String,
        val message: String,
    ) : MomentsTransportFailure

    data class ApiError(
        val statusCode: Int,
        val code: String,
        val message: String,
    ) : MomentsTransportFailure
}

sealed interface MomentsTransportResult<out T> {
    data class Success<T>(
        val value: T,
    ) : MomentsTransportResult<T>

    data class Failure(
        val failure: MomentsTransportFailure,
    ) : MomentsTransportResult<Nothing>
}

/**
 * Network transport seam between KMP `MomentsManager` and `/api/moments/v1` (ADR-0004).
 */
interface MomentsTransport {
    suspend fun requestEmailOtp(email: String): MomentsTransportResult<EmailOtpChallengePayload>

    suspend fun createAccount(
        provider: MomentAuthProvider,
        providerToken: String,
        displayName: String,
        dateOfBirth: String,
        ageAttested16Plus: Boolean,
        providerNonce: String? = null,
    ): MomentsTransportResult<MomentsSessionPayload>

    suspend fun createSession(
        provider: MomentAuthProvider,
        providerToken: String,
        providerNonce: String? = null,
    ): MomentsTransportResult<MomentsSessionPayload>

    suspend fun refreshSession(refreshToken: String): MomentsTransportResult<MomentsSessionPayload>

    suspend fun signOutSession(accessToken: String): MomentsTransportResult<Unit>

    suspend fun deleteAccount(accessToken: String): MomentsTransportResult<Int>

    suspend fun createFriendInvite(accessToken: String): MomentsTransportResult<FriendInvite>

    suspend fun acceptFriendInvite(
        accessToken: String,
        inviteCode: String,
    ): MomentsTransportResult<CircleFriend>

    suspend fun removeFriend(
        accessToken: String,
        friendAccountId: String,
    ): MomentsTransportResult<Unit>

    suspend fun listFriends(accessToken: String): MomentsTransportResult<List<CircleFriend>>

    suspend fun requestMediaUpload(
        accessToken: String,
        photo: SquarePhotoPayload,
    ): MomentsTransportResult<MediaUploadTicket>

    /**
     * Uploads compressed, blurred square photo bytes via HTTP PUT to the presigned S3/R2
     * [MediaUploadTicket.uploadUrl] before creating the Moment (PRD §8.3).
     * Skips binary PUT gracefully for synthetic/demo `local://` or `demo://` URLs.
     */
    suspend fun uploadSquarePhoto(
        ticket: MediaUploadTicket,
        photo: SquarePhotoPayload,
    ): MomentsTransportResult<Unit> = MomentsTransportResult.Success(Unit)

    suspend fun createMoment(
        accessToken: String,
        payload: CreateMomentPayload,
    ): MomentsTransportResult<CachedMoment>

    suspend fun updateMomentTtl(
        accessToken: String,
        momentId: String,
        ttl: DirectMomentTtl,
    ): MomentsTransportResult<CachedMoment>

    suspend fun withdrawMoment(
        accessToken: String,
        momentId: String,
    ): MomentsTransportResult<Unit>

    suspend fun listInboxMoments(accessToken: String): MomentsTransportResult<List<CachedMoment>>

    suspend fun listSentMoments(accessToken: String): MomentsTransportResult<List<SentMomentItem>>

    suspend fun recordMomentSave(
        accessToken: String,
        momentId: String,
    ): MomentsTransportResult<Long>

    suspend fun createReport(
        accessToken: String,
        targetType: String,
        targetId: String,
        reason: MomentReportReason,
        details: String?,
    ): MomentsTransportResult<String>

    suspend fun blockAccount(
        accessToken: String,
        targetAccountId: String,
    ): MomentsTransportResult<Boolean>

    suspend fun registerPushToken(
        accessToken: String,
        platform: PushTokenPlatform,
        token: String,
    ): MomentsTransportResult<Unit>

    suspend fun updateDiscoverSetting(
        accessToken: String,
        enabled: Boolean,
    ): MomentsTransportResult<Boolean>

    /**
     * Privacy boundary (F-89, AC-08.2, ADR-0004): transmits ONLY targetLanguage, cursor, and limit (<= 50).
     * Never transmits Collection, Topics, Track Level, or seen_moment_ids.
     */
    suspend fun fetchDiscoverBatch(
        accessToken: String,
        targetLanguage: TargetLanguage,
        cursor: String? = null,
        limit: Int = 50,
    ): MomentsTransportResult<DiscoverBatchPage>

    /**
     * Rehydrates a persisted local demo session across app restarts.
     * Remote HTTP transports keep the default no-op implementation.
     */
    fun restoreLocalSession(
        accountId: String,
        displayName: String,
        authProvider: MomentAuthProvider,
        accessToken: String,
        discoverEnabled: Boolean,
        friends: List<CircleFriend>,
        refreshToken: String? = null,
    ) = Unit
}

/**
 * Deterministic in-memory `/api/moments/v1` transport used for KMP unit tests and local demos.
 * Mirrors all server invariants: 16+ age gate, 20-friend symmetric Circle, square-photo-only upload,
 * withdrawal -> MOMENT_GONE, and atomic block friendship severing.
 */
class InMemoryDemoMomentsTransport(
    private val clock: Clock = systemClock(),
    private val idGenerator: IdGenerator = RandomUuidGenerator,
    private val includeOfficialSeeds: Boolean = true,
) : MomentsTransport {
    private data class AccountRec(
        val accountId: String,
        val providerKey: String,
        val provider: MomentAuthProvider,
        val displayName: String,
        var suspended: Boolean = false,
        var deleted: Boolean = false,
        var discoverEnabled: Boolean = false,
    )

    private data class InviteRec(
        val code: String,
        val inviterAccountId: String,
        val expiresAtUtcMs: Long,
        var used: Boolean = false,
    )

    private data class MomentRec(
        var moment: CachedMoment,
        val recipientAccountIds: List<String>,
        var withdrawn: Boolean = false,
        val saves: MutableMap<String, Long> = mutableMapOf(),
    )

    private data class SessionRec(
        val accessToken: String,
        val refreshToken: String,
        val accountId: String,
        val accessExpiresAtUtcMs: Long,
        val refreshExpiresAtUtcMs: Long,
        var rotatedAtUtcMs: Long? = null,
        var revokedAtUtcMs: Long? = null,
    )

    private data class EmailOtpChallengeRec(
        val challengeId: String,
        val email: String,
        val code: String,
        val expiresAtUtcMs: Long,
        var consumed: Boolean = false,
    )

    private val accounts = mutableMapOf<String, AccountRec>()
    private val accountsByProvider = mutableMapOf<String, String>()
    private val sessionsByAccessToken = mutableMapOf<String, SessionRec>()
    private val sessionsByRefreshToken = mutableMapOf<String, SessionRec>()
    private val emailOtpChallenges = mutableMapOf<String, EmailOtpChallengeRec>()
    private val invites = mutableMapOf<String, InviteRec>()
    private val friends = mutableMapOf<String, MutableSet<String>>()
    private val friendshipMeta = mutableMapOf<String, Pair<String, Long>>()
    private val blocks = mutableMapOf<String, MutableSet<String>>()
    private val mediaOwners = mutableMapOf<String, Pair<String, Boolean>>()
    private val moments = mutableMapOf<String, MomentRec>()
    private val reports = mutableListOf<String>()
    private val pushTokens = mutableMapOf<String, MutableMap<PushTokenPlatform, String>>()

    init {
        if (includeOfficialSeeds) {
            seedDefaultOfficialDiscoverCatalog()
        }
    }

    private fun seedDefaultOfficialDiscoverCatalog() {
        val seeds =
            listOf(
                Triple(TargetLanguage.EN, "iced coffee" to "cà phê đá", "cafe" to Difficulty.A1),
                Triple(TargetLanguage.EN, "croissant" to "bánh sừng bò", "food" to Difficulty.A2),
                Triple(TargetLanguage.EN, "boarding pass" to "thẻ lên máy bay", "travel" to Difficulty.A2),
                Triple(TargetLanguage.EN, "receipt" to "hóa đơn mua hàng", "shopping" to Difficulty.B1),
                Triple(TargetLanguage.JA, "ラーメン" to "mì ramen", "food" to Difficulty.A1),
                Triple(TargetLanguage.JA, "抹茶ラテ" to "trà xanh sữa", "cafe" to Difficulty.A1),
                Triple(TargetLanguage.JA, "切符" to "vé tàu", "transport" to Difficulty.A2),
                Triple(TargetLanguage.KO, "김밥" to "cơm cuộn rong biển", "food" to Difficulty.A1),
                Triple(TargetLanguage.KO, "영수증" to "hóa đơn", "shopping" to Difficulty.A2),
                Triple(TargetLanguage.ZH, "珍珠奶茶" to "trà sữa trân châu", "cafe" to Difficulty.A1),
                Triple(TargetLanguage.ZH, "登机牌" to "thẻ lên máy bay", "travel" to Difficulty.A2),
                Triple(TargetLanguage.FR, "baguette" to "bánh mì dài kiểu Pháp", "food" to Difficulty.A1),
                Triple(TargetLanguage.FR, "café crème" to "cà phê kem sữa", "cafe" to Difficulty.A1),
                Triple(TargetLanguage.FR, "billet de métro" to "vé tàu điện ngầm", "transport" to Difficulty.A2),
            )
        val baseUtc = 1_767_225_600_000L
        seeds.forEachIndexed { idx, (lang, termSense, topicDiff) ->
            val momentId = "seed-${lang.isoCode}-${idx + 1}"
            val cached =
                CachedMoment(
                    momentId = momentId,
                    senderAccountId = null,
                    senderDisplayName = "Từ Wordway",
                    visibility = MomentVisibility.PUBLIC,
                    term = termSense.first,
                    sense = termSense.second,
                    partOfSpeech = PartOfSpeech.NOUN,
                    phonetic = "/${termSense.first}/",
                    topic = topicDiff.first,
                    difficulty = topicDiff.second,
                    targetLanguage = lang,
                    nativeLanguage = LanguageCode.VI,
                    photoUrl = "https://cdn.wordway.app/official-seeds/$momentId.webp",
                    moderationStatus = MomentModerationStatus.APPROVED,
                    isOfficialSeed = true,
                    createdAtUtcMs = baseUtc + idx * 1_000L,
                    expiresAtUtcMs = null,
                )
            moments[momentId] = MomentRec(moment = cached, recipientAccountIds = emptyList())
        }
    }

    private fun seedDemoFriendMoment(
        senderAccountId: String,
        senderDisplayName: String,
        recipientAccountId: String,
        term: String,
        sense: String,
        phonetic: String,
        topic: String,
        difficulty: Difficulty,
        targetLanguage: TargetLanguage,
    ) {
        val now = clock.utcMs
        val momentId = idGenerator.nextId()
        val cached =
            CachedMoment(
                momentId = momentId,
                senderAccountId = senderAccountId,
                senderDisplayName = senderDisplayName,
                visibility = MomentVisibility.DIRECT,
                term = term,
                sense = sense,
                partOfSpeech = PartOfSpeech.NOUN,
                phonetic = phonetic,
                topic = topic,
                difficulty = difficulty,
                targetLanguage = targetLanguage,
                nativeLanguage = LanguageCode.VI,
                photoUrl = "https://cdn.wordway.app/demo/$term.webp",
                moderationStatus = MomentModerationStatus.APPROVED,
                createdAtUtcMs = now,
                expiresAtUtcMs = now + DirectMomentTtl.DAYS_7.durationMs,
            )
        moments[momentId] = MomentRec(moment = cached, recipientAccountIds = listOf(recipientAccountId))
    }

    private fun pairKey(
        a: String,
        b: String,
    ): String = if (a < b) "$a:$b" else "$b:$a"

    private fun friendSet(accountId: String): MutableSet<String> = friends.getOrPut(accountId) { mutableSetOf() }

    private fun blockSet(accountId: String): MutableSet<String> = blocks.getOrPut(accountId) { mutableSetOf() }

    private fun isBlockedEitherWay(
        a: String,
        b: String,
    ): Boolean = blockSet(a).contains(b) || blockSet(b).contains(a)

    private fun connectAccounts(
        a: String,
        b: String,
    ): Pair<String, Long> {
        friendSet(a).add(b)
        friendSet(b).add(a)
        val key = pairKey(a, b)
        return friendshipMeta.getOrPut(key) { idGenerator.nextId() to clock.utcMs }
    }

    private fun requireAccount(accessToken: String): MomentsTransportResult<AccountRec> {
        val session =
            sessionsByAccessToken[accessToken]
                ?: return MomentsTransportResult.Failure(
                    MomentsTransportFailure.Unauthorized("Invalid session"),
                )
        if (session.revokedAtUtcMs != null || session.accessExpiresAtUtcMs <= clock.utcMs) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.Unauthorized("Session revoked or expired"),
            )
        }
        val account =
            accounts[session.accountId]
                ?: return MomentsTransportResult.Failure(
                    MomentsTransportFailure.Unauthorized("Account missing"),
                )
        if (account.deleted) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.Unauthorized("Account deleted"),
            )
        }
        if (account.suspended) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.AccountSuspended("Account is suspended"),
            )
        }
        return MomentsTransportResult.Success(account)
    }

    override suspend fun requestEmailOtp(email: String): MomentsTransportResult<EmailOtpChallengePayload> {
        val normalized = email.trim().lowercase()
        if (!EMAIL_REGEX.matches(normalized)) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.ApiError(400, "BAD_REQUEST", "Invalid email"),
            )
        }
        val challengeId = idGenerator.nextId()
        val expiresAtUtcMs = clock.utcMs + EMAIL_OTP_TTL_MS
        emailOtpChallenges[challengeId] =
            EmailOtpChallengeRec(
                challengeId = challengeId,
                email = normalized,
                code = DEMO_EMAIL_OTP_CODE,
                expiresAtUtcMs = expiresAtUtcMs,
            )
        return MomentsTransportResult.Success(
            EmailOtpChallengePayload(
                challengeId = challengeId,
                expiresAtUtcMs = expiresAtUtcMs,
            ),
        )
    }

    private fun peekProviderIdentity(
        provider: MomentAuthProvider,
        providerToken: String,
    ): MomentsTransportResult<Pair<String, EmailOtpChallengeRec?>> {
        val trimmedToken = providerToken.trim()
        if (trimmedToken.isEmpty()) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.Unauthorized("Missing provider token"),
            )
        }
        if (provider != MomentAuthProvider.EMAIL_OTP) {
            return MomentsTransportResult.Success("${provider.name}:$trimmedToken" to null)
        }
        val decoded = decodeEmailOtpTokenOrNull(trimmedToken)
        if (decoded == null) {
            if (trimmedToken.startsWith("{")) {
                return MomentsTransportResult.Failure(
                    MomentsTransportFailure.Unauthorized("Malformed email OTP payload"),
                )
            }
            return MomentsTransportResult.Success("${provider.name}:$trimmedToken" to null)
        }
        val normalizedEmail = decoded.email.trim().lowercase()
        val normalizedCode = decoded.code.trim()
        if (!EMAIL_REGEX.matches(normalizedEmail) || !OTP_CODE_REGEX.matches(normalizedCode)) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.Unauthorized("Invalid email or OTP code"),
            )
        }
        val requestedChallengeId = decoded.challengeId?.trim()?.takeIf { it.isNotEmpty() }
        val challenge =
            if (requestedChallengeId != null) {
                val found = emailOtpChallenges[requestedChallengeId]
                if (found == null ||
                    found.email != normalizedEmail ||
                    found.consumed ||
                    found.expiresAtUtcMs <= clock.utcMs ||
                    found.code != normalizedCode
                ) {
                    return MomentsTransportResult.Failure(
                        MomentsTransportFailure.Unauthorized("Invalid or expired OTP challenge"),
                    )
                }
                found
            } else {
                val activeForEmail =
                    emailOtpChallenges.values
                        .filter { it.email == normalizedEmail && !it.consumed && it.expiresAtUtcMs > clock.utcMs }
                        .maxByOrNull { it.expiresAtUtcMs }
                if (activeForEmail != null) {
                    if (activeForEmail.code != normalizedCode) {
                        return MomentsTransportResult.Failure(
                            MomentsTransportFailure.Unauthorized("Invalid OTP code"),
                        )
                    }
                    activeForEmail
                } else if (normalizedCode != DEMO_EMAIL_OTP_CODE) {
                    return MomentsTransportResult.Failure(
                        MomentsTransportFailure.Unauthorized("Invalid OTP code"),
                    )
                } else {
                    null
                }
            }
        return MomentsTransportResult.Success("EMAIL_OTP:$normalizedEmail" to challenge)
    }

    override suspend fun createAccount(
        provider: MomentAuthProvider,
        providerToken: String,
        displayName: String,
        dateOfBirth: String,
        ageAttested16Plus: Boolean,
        providerNonce: String?,
    ): MomentsTransportResult<MomentsSessionPayload> {
        val age =
            MomentsAgeCalculator.completedAgeYearsIct(dateOfBirth, clock.utcMs)
                ?: return MomentsTransportResult.Failure(
                    MomentsTransportFailure.ApiError(400, "BAD_REQUEST", "Invalid date of birth"),
                )
        if (age < MomentsAccountState.MINIMUM_AGE_YEARS || !ageAttested16Plus) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.AgeGateUnder16("Wordway Moments requires age 16+"),
            )
        }
        val (providerKey, matchedChallenge) =
            when (val idRes = peekProviderIdentity(provider, providerToken)) {
                is MomentsTransportResult.Success -> idRes.value
                is MomentsTransportResult.Failure -> return idRes
            }
        val existingId = accountsByProvider[providerKey]
        if (existingId != null && accounts[existingId]?.deleted == false) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.AccountAlreadyExists("Account already exists"),
            )
        }
        matchedChallenge?.consumed = true
        val accountId = idGenerator.nextId()
        val rec =
            AccountRec(
                accountId = accountId,
                providerKey = providerKey,
                provider = provider,
                displayName = displayName.trim(),
            )
        accounts[accountId] = rec
        accountsByProvider[providerKey] = accountId
        return issueSession(rec)
    }

    override suspend fun createSession(
        provider: MomentAuthProvider,
        providerToken: String,
        providerNonce: String?,
    ): MomentsTransportResult<MomentsSessionPayload> {
        val (providerKey, matchedChallenge) =
            when (val idRes = peekProviderIdentity(provider, providerToken)) {
                is MomentsTransportResult.Success -> idRes.value
                is MomentsTransportResult.Failure -> return idRes
            }
        val accountId =
            accountsByProvider[providerKey]
                ?: return MomentsTransportResult.Failure(
                    MomentsTransportFailure.AccountNotFound("Account not found"),
                )
        val rec =
            accounts[accountId]
                ?: return MomentsTransportResult.Failure(
                    MomentsTransportFailure.AccountNotFound("Account not found"),
                )
        if (rec.deleted) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.AccountNotFound("Account deleted"),
            )
        }
        if (rec.suspended) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.AccountSuspended("Account is suspended"),
            )
        }
        matchedChallenge?.consumed = true
        return issueSession(rec)
    }

    override suspend fun refreshSession(refreshToken: String): MomentsTransportResult<MomentsSessionPayload> {
        val trimmed = refreshToken.trim()
        if (trimmed.isEmpty()) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.ApiError(400, "BAD_REQUEST", "refresh_token is required"),
            )
        }
        val session =
            sessionsByRefreshToken[trimmed]
                ?: return MomentsTransportResult.Failure(
                    MomentsTransportFailure.Unauthorized("Invalid refresh token"),
                )
        if (session.rotatedAtUtcMs != null || session.revokedAtUtcMs != null) {
            val now = clock.utcMs
            sessionsByAccessToken.values
                .filter { it.accountId == session.accountId && it.revokedAtUtcMs == null }
                .forEach { it.revokedAtUtcMs = now }
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.Unauthorized("Refresh token replay detected"),
            )
        }
        val acc =
            accounts[session.accountId]
                ?: return MomentsTransportResult.Failure(
                    MomentsTransportFailure.Unauthorized("Account missing"),
                )
        if (acc.deleted) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.Unauthorized("Account deleted"),
            )
        }
        if (acc.suspended) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.AccountSuspended("Account is suspended"),
            )
        }
        if (session.refreshExpiresAtUtcMs <= clock.utcMs) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.Unauthorized("Refresh token expired"),
            )
        }
        val now = clock.utcMs
        session.rotatedAtUtcMs = now
        session.revokedAtUtcMs = now
        return issueSession(acc)
    }

    override suspend fun signOutSession(accessToken: String): MomentsTransportResult<Unit> {
        val session =
            sessionsByAccessToken[accessToken]
                ?: return MomentsTransportResult.Failure(
                    MomentsTransportFailure.Unauthorized("Invalid session"),
                )
        if (session.revokedAtUtcMs != null) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.Unauthorized("Session already revoked"),
            )
        }
        val acc =
            accounts[session.accountId]
                ?: return MomentsTransportResult.Failure(
                    MomentsTransportFailure.Unauthorized("Account missing"),
                )
        if (acc.deleted) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.Unauthorized("Account deleted"),
            )
        }
        if (acc.suspended) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.AccountSuspended("Account is suspended"),
            )
        }
        session.revokedAtUtcMs = clock.utcMs
        return MomentsTransportResult.Success(Unit)
    }

    private fun issueSession(rec: AccountRec): MomentsTransportResult<MomentsSessionPayload> {
        val now = clock.utcMs
        val accessToken = "tok_${idGenerator.nextId()}"
        val refreshToken = "ref_${idGenerator.nextId()}"
        val accessExpiresAt = now + ACCESS_TOKEN_TTL_MS
        val refreshExpiresAt = now + REFRESH_TOKEN_TTL_MS
        val session =
            SessionRec(
                accessToken = accessToken,
                refreshToken = refreshToken,
                accountId = rec.accountId,
                accessExpiresAtUtcMs = accessExpiresAt,
                refreshExpiresAtUtcMs = refreshExpiresAt,
            )
        sessionsByAccessToken[accessToken] = session
        sessionsByRefreshToken[refreshToken] = session
        return MomentsTransportResult.Success(
            MomentsSessionPayload(
                accountId = rec.accountId,
                displayName = rec.displayName,
                authProvider = rec.provider,
                accessToken = accessToken,
                expiresAtUtcMs = accessExpiresAt,
                discoverEnabled = rec.discoverEnabled,
                circleCount = friendSet(rec.accountId).size,
                refreshToken = refreshToken,
            ),
        )
    }

    override suspend fun deleteAccount(accessToken: String): MomentsTransportResult<Int> {
        val acc =
            when (val res = requireAccount(accessToken)) {
                is MomentsTransportResult.Success -> res.value
                is MomentsTransportResult.Failure -> return res
            }
        acc.deleted = true
        accountsByProvider.remove(acc.providerKey)
        val now = clock.utcMs
        sessionsByAccessToken.values
            .filter { it.accountId == acc.accountId }
            .forEach { it.revokedAtUtcMs = now }
        friendSet(acc.accountId).toList().forEach { fid ->
            friendSet(acc.accountId).remove(fid)
            friendSet(fid).remove(acc.accountId)
            friendshipMeta.remove(pairKey(acc.accountId, fid))
        }
        moments.values.filter { it.moment.senderAccountId == acc.accountId }.forEach { it.withdrawn = true }
        return MomentsTransportResult.Success(24)
    }

    override suspend fun createFriendInvite(accessToken: String): MomentsTransportResult<FriendInvite> {
        val acc =
            when (val res = requireAccount(accessToken)) {
                is MomentsTransportResult.Success -> res.value
                is MomentsTransportResult.Failure -> return res
            }
        if (friendSet(acc.accountId).size >= MomentsAccountState.CIRCLE_LIMIT) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.CircleLimitReached("Circle limit of 20 reached"),
            )
        }
        val code = "ww-${idGenerator.nextId().take(8)}"
        val expiresAt = clock.utcMs + 7L * 86_400_000L
        invites[code] = InviteRec(code = code, inviterAccountId = acc.accountId, expiresAtUtcMs = expiresAt)
        return MomentsTransportResult.Success(
            FriendInvite(
                inviteCode = code,
                inviteUrl = "https://wordway.app/invite/$code",
                expiresAtUtcMs = expiresAt,
            ),
        )
    }

    override fun restoreLocalSession(
        accountId: String,
        displayName: String,
        authProvider: MomentAuthProvider,
        accessToken: String,
        discoverEnabled: Boolean,
        friends: List<CircleFriend>,
        refreshToken: String?,
    ) {
        val normalizedId = accountId.trim()
        val normalizedToken = accessToken.trim()
        if (normalizedId.isEmpty() || normalizedToken.isEmpty()) return

        val existing = accounts[normalizedId]
        if (existing == null) {
            val providerKey = "${authProvider.name}:restored-$normalizedId"
            accounts[normalizedId] =
                AccountRec(
                    accountId = normalizedId,
                    providerKey = providerKey,
                    provider = authProvider,
                    displayName = displayName.trim().ifEmpty { "Hồ sơ Moments" },
                    discoverEnabled = discoverEnabled,
                )
            accountsByProvider[providerKey] = normalizedId
        } else {
            existing.discoverEnabled = discoverEnabled
        }
        val restoredRefresh = refreshToken?.trim()?.takeIf { it.isNotEmpty() } ?: "ref_restored_$normalizedId"
        val now = clock.utcMs
        val session =
            SessionRec(
                accessToken = normalizedToken,
                refreshToken = restoredRefresh,
                accountId = normalizedId,
                accessExpiresAtUtcMs = now + ACCESS_TOKEN_TTL_MS,
                refreshExpiresAtUtcMs = now + REFRESH_TOKEN_TTL_MS,
            )
        sessionsByAccessToken[normalizedToken] = session
        sessionsByRefreshToken[restoredRefresh] = session

        for (friend in friends) {
            if (!accounts.containsKey(friend.accountId)) {
                accounts[friend.accountId] =
                    AccountRec(
                        accountId = friend.accountId,
                        providerKey = "restored-friend:${friend.accountId}",
                        provider = MomentAuthProvider.EMAIL_OTP,
                        displayName = friend.displayName,
                    )
            }
            friendSet(normalizedId).add(friend.accountId)
            friendSet(friend.accountId).add(normalizedId)
            friendshipMeta.getOrPut(pairKey(normalizedId, friend.accountId)) {
                friend.friendshipId to friend.createdAtUtcMs
            }
        }
    }

    override suspend fun acceptFriendInvite(
        accessToken: String,
        inviteCode: String,
    ): MomentsTransportResult<CircleFriend> {
        val acc =
            when (val res = requireAccount(accessToken)) {
                is MomentsTransportResult.Success -> res.value
                is MomentsTransportResult.Failure -> return res
            }
        val trimmedCode = inviteCode.trim()
        if (includeOfficialSeeds && trimmedCode.equals(DEMO_FRIEND_INVITE_CODE, ignoreCase = true)) {
            if (isBlockedEitherWay(DEMO_FRIEND_ACCOUNT_ID, acc.accountId)) {
                return MomentsTransportResult.Failure(
                    MomentsTransportFailure.ApiError(403, "FORBIDDEN", "Blocked relationship"),
                )
            }
            if (!friendSet(acc.accountId).contains(DEMO_FRIEND_ACCOUNT_ID) &&
                friendSet(acc.accountId).size >= MomentsAccountState.CIRCLE_LIMIT
            ) {
                return MomentsTransportResult.Failure(
                    MomentsTransportFailure.CircleLimitReached("Circle limit of 20 reached"),
                )
            }
            if (!accounts.containsKey(DEMO_FRIEND_ACCOUNT_ID)) {
                accounts[DEMO_FRIEND_ACCOUNT_ID] =
                    AccountRec(
                        accountId = DEMO_FRIEND_ACCOUNT_ID,
                        providerKey = "demo:$DEMO_FRIEND_ACCOUNT_ID",
                        provider = MomentAuthProvider.EMAIL_OTP,
                        displayName = DEMO_FRIEND_DISPLAY_NAME,
                    )
            }
            val (friendshipId, createdAt) = connectAccounts(DEMO_FRIEND_ACCOUNT_ID, acc.accountId)
            val alreadySeededForUser =
                moments.values.any { rec ->
                    rec.moment.senderAccountId == DEMO_FRIEND_ACCOUNT_ID &&
                        acc.accountId in rec.recipientAccountIds
                }
            if (!alreadySeededForUser) {
                seedDemoFriendMoment(
                    senderAccountId = DEMO_FRIEND_ACCOUNT_ID,
                    senderDisplayName = DEMO_FRIEND_DISPLAY_NAME,
                    recipientAccountId = acc.accountId,
                    term = "matcha latte",
                    sense = "trà xanh sữa đá",
                    phonetic = "/ˈmætʃ.ə ˈlɑː.teɪ/",
                    topic = "cafe",
                    difficulty = Difficulty.A1,
                    targetLanguage = TargetLanguage.EN,
                )
            }
            return MomentsTransportResult.Success(
                CircleFriend(
                    friendshipId = friendshipId,
                    accountId = DEMO_FRIEND_ACCOUNT_ID,
                    displayName = DEMO_FRIEND_DISPLAY_NAME,
                    createdAtUtcMs = createdAt,
                ),
            )
        }
        val invite =
            invites[trimmedCode]
                ?: return MomentsTransportResult.Failure(
                    MomentsTransportFailure.ApiError(404, "NOT_FOUND", "Invite not found"),
                )
        if (invite.used || invite.expiresAtUtcMs <= clock.utcMs) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.ApiError(404, "NOT_FOUND", "Invite expired"),
            )
        }
        val inviter =
            accounts[invite.inviterAccountId]
                ?: return MomentsTransportResult.Failure(
                    MomentsTransportFailure.ApiError(404, "NOT_FOUND", "Inviter missing"),
                )
        if (inviter.accountId == acc.accountId) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.ApiError(400, "BAD_REQUEST", "Cannot accept own invite"),
            )
        }
        if (isBlockedEitherWay(inviter.accountId, acc.accountId)) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.ApiError(403, "FORBIDDEN", "Blocked relationship"),
            )
        }
        if (friendSet(inviter.accountId).size >= MomentsAccountState.CIRCLE_LIMIT ||
            friendSet(acc.accountId).size >= MomentsAccountState.CIRCLE_LIMIT
        ) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.CircleLimitReached("Circle limit of 20 reached"),
            )
        }
        val (friendshipId, createdAt) = connectAccounts(inviter.accountId, acc.accountId)
        invite.used = true
        return MomentsTransportResult.Success(
            CircleFriend(
                friendshipId = friendshipId,
                accountId = inviter.accountId,
                displayName = inviter.displayName,
                createdAtUtcMs = createdAt,
            ),
        )
    }

    override suspend fun removeFriend(
        accessToken: String,
        friendAccountId: String,
    ): MomentsTransportResult<Unit> {
        val acc =
            when (val res = requireAccount(accessToken)) {
                is MomentsTransportResult.Success -> res.value
                is MomentsTransportResult.Failure -> return res
            }
        friendSet(acc.accountId).remove(friendAccountId)
        friendSet(friendAccountId).remove(acc.accountId)
        friendshipMeta.remove(pairKey(acc.accountId, friendAccountId))
        return MomentsTransportResult.Success(Unit)
    }

    override suspend fun listFriends(accessToken: String): MomentsTransportResult<List<CircleFriend>> {
        val acc =
            when (val res = requireAccount(accessToken)) {
                is MomentsTransportResult.Success -> res.value
                is MomentsTransportResult.Failure -> return res
            }
        val list =
            friendSet(acc.accountId).mapNotNull { fid ->
                val friendAcc = accounts[fid] ?: return@mapNotNull null
                val (fsId, createdAt) = friendshipMeta[pairKey(acc.accountId, fid)] ?: ("fs-$fid" to clock.utcMs)
                CircleFriend(
                    friendshipId = fsId,
                    accountId = friendAcc.accountId,
                    displayName = friendAcc.displayName,
                    createdAtUtcMs = createdAt,
                )
            }
        return MomentsTransportResult.Success(list.sortedBy { it.displayName })
    }

    override suspend fun requestMediaUpload(
        accessToken: String,
        photo: SquarePhotoPayload,
    ): MomentsTransportResult<MediaUploadTicket> {
        val acc =
            when (val res = requireAccount(accessToken)) {
                is MomentsTransportResult.Success -> res.value
                is MomentsTransportResult.Failure -> return res
            }
        val error = photo.validateFor(MomentVisibility.DIRECT)
        if (error != null) {
            val code =
                if (photo.contentType != "image/webp" && photo.contentType != "image/jpeg") {
                    "UNSUPPORTED_MEDIA_TYPE"
                } else {
                    "INVALID_MEDIA_DIMENSIONS"
                }
            return MomentsTransportResult.Failure(MomentsTransportFailure.InvalidMedia(code, error))
        }
        val mediaKey = "moments/${acc.accountId}/${idGenerator.nextId()}.webp"
        mediaOwners[mediaKey] = acc.accountId to photo.facePlateBlurApplied
        return MomentsTransportResult.Success(
            MediaUploadTicket(
                mediaKey = mediaKey,
                uploadUrl = "https://cdn.wordway.app/upload/$mediaKey",
                expiresAtUtcMs = clock.utcMs + 900_000L,
            ),
        )
    }

    override suspend fun createMoment(
        accessToken: String,
        payload: CreateMomentPayload,
    ): MomentsTransportResult<CachedMoment> {
        val acc =
            when (val res = requireAccount(accessToken)) {
                is MomentsTransportResult.Success -> res.value
                is MomentsTransportResult.Failure -> return res
            }
        if (payload.visibility == MomentVisibility.PUBLIC && payload.cardOrigin == CardOrigin.MANUAL) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.ManualCardNotEligible("Manual cards cannot be published publicly"),
            )
        }
        val media = mediaOwners[payload.mediaKey]
        if (media == null || media.first != acc.accountId) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.ApiError(400, "BAD_REQUEST", "Invalid mediaKey"),
            )
        }
        if (payload.visibility == MomentVisibility.PUBLIC && !media.second) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.InvalidMedia(
                    "INVALID_MEDIA_DIMENSIONS",
                    "Public Moments require face and license-plate privacy blur",
                ),
            )
        }
        if (payload.visibility == MomentVisibility.DIRECT) {
            val myFriends = friendSet(acc.accountId)
            if (payload.recipientAccountIds.isEmpty() ||
                payload.recipientAccountIds.any { !myFriends.contains(it) || isBlockedEitherWay(acc.accountId, it) }
            ) {
                return MomentsTransportResult.Failure(
                    MomentsTransportFailure.ApiError(422, "FORBIDDEN", "Recipients must be Circle friends"),
                )
            }
        }
        val now = clock.utcMs
        val momentId = idGenerator.nextId()
        val expiresAt =
            if (payload.visibility == MomentVisibility.DIRECT) {
                now + payload.ttl.durationMs
            } else {
                null
            }
        val (modStatus, rejectReason) =
            if (payload.visibility == MomentVisibility.PUBLIC) {
                if (payload.isLearnerEdited && payload.term.contains("http", ignoreCase = true)) {
                    MomentModerationStatus.REJECTED to "External links are not allowed in public Moments."
                } else {
                    MomentModerationStatus.APPROVED to null
                }
            } else {
                MomentModerationStatus.APPROVED to null
            }
        val cached =
            CachedMoment(
                momentId = momentId,
                senderAccountId = acc.accountId,
                senderDisplayName = acc.displayName,
                visibility = payload.visibility,
                term = payload.term,
                sense = payload.sense,
                partOfSpeech = payload.partOfSpeech,
                phonetic = payload.phonetic,
                topic = payload.topic,
                difficulty = payload.difficulty,
                targetLanguage = payload.targetLanguage,
                nativeLanguage = payload.nativeLanguage,
                photoUrl = "https://cdn.wordway.app/${payload.mediaKey}",
                moderationStatus = modStatus,
                rejectionReason = rejectReason,
                createdAtUtcMs = now,
                expiresAtUtcMs = expiresAt,
            )
        moments[momentId] = MomentRec(moment = cached, recipientAccountIds = payload.recipientAccountIds)
        return MomentsTransportResult.Success(cached)
    }

    override suspend fun updateMomentTtl(
        accessToken: String,
        momentId: String,
        ttl: DirectMomentTtl,
    ): MomentsTransportResult<CachedMoment> {
        val acc =
            when (val res = requireAccount(accessToken)) {
                is MomentsTransportResult.Success -> res.value
                is MomentsTransportResult.Failure -> return res
            }
        val rec =
            moments[momentId]?.takeIf { !it.withdrawn }
                ?: return MomentsTransportResult.Failure(
                    MomentsTransportFailure.ApiError(404, "NOT_FOUND", "Moment not found"),
                )
        if (rec.moment.senderAccountId != acc.accountId) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.ApiError(403, "FORBIDDEN", "Not owner"),
            )
        }
        rec.moment = rec.moment.copy(expiresAtUtcMs = rec.moment.createdAtUtcMs + ttl.durationMs)
        return MomentsTransportResult.Success(rec.moment)
    }

    override suspend fun withdrawMoment(
        accessToken: String,
        momentId: String,
    ): MomentsTransportResult<Unit> {
        val acc =
            when (val res = requireAccount(accessToken)) {
                is MomentsTransportResult.Success -> res.value
                is MomentsTransportResult.Failure -> return res
            }
        val rec =
            moments[momentId]?.takeIf { !it.withdrawn }
                ?: return MomentsTransportResult.Failure(
                    MomentsTransportFailure.ApiError(404, "NOT_FOUND", "Moment not found"),
                )
        if (rec.moment.senderAccountId != acc.accountId) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.ApiError(403, "FORBIDDEN", "Not owner"),
            )
        }
        rec.withdrawn = true
        return MomentsTransportResult.Success(Unit)
    }

    override suspend fun listInboxMoments(accessToken: String): MomentsTransportResult<List<CachedMoment>> {
        val acc =
            when (val res = requireAccount(accessToken)) {
                is MomentsTransportResult.Success -> res.value
                is MomentsTransportResult.Failure -> return res
            }
        val now = clock.utcMs
        val myFriends = friendSet(acc.accountId)
        val active =
            moments.values
                .filter { rec ->
                    val m = rec.moment
                    !rec.withdrawn &&
                        m.visibility == MomentVisibility.DIRECT &&
                        m.moderationStatus == MomentModerationStatus.APPROVED &&
                        (m.expiresAtUtcMs == null || m.expiresAtUtcMs > now) &&
                        rec.recipientAccountIds.contains(acc.accountId) &&
                        m.senderAccountId != null &&
                        myFriends.contains(m.senderAccountId) &&
                        !isBlockedEitherWay(acc.accountId, m.senderAccountId) &&
                        accounts[m.senderAccountId]?.let { !it.deleted && !it.suspended } == true
                }.map { it.moment }
                .sortedByDescending { it.createdAtUtcMs }
        return MomentsTransportResult.Success(active)
    }

    override suspend fun listSentMoments(accessToken: String): MomentsTransportResult<List<SentMomentItem>> {
        val acc =
            when (val res = requireAccount(accessToken)) {
                is MomentsTransportResult.Success -> res.value
                is MomentsTransportResult.Failure -> return res
            }
        val sent =
            moments.values
                .filter { !it.withdrawn && it.moment.senderAccountId == acc.accountId }
                .sortedByDescending { it.moment.createdAtUtcMs }
                .map { rec ->
                    val savedBy =
                        if (rec.moment.visibility == MomentVisibility.DIRECT) {
                            rec.saves.mapNotNull { (saverId, savedAt) ->
                                val saver = accounts[saverId] ?: return@mapNotNull null
                                FriendSaveInfo(
                                    accountId = saver.accountId,
                                    displayName = saver.displayName,
                                    savedAtUtcMs = savedAt,
                                )
                            }
                        } else {
                            emptyList()
                        }
                    SentMomentItem(
                        moment = rec.moment,
                        saveCount = rec.saves.size,
                        savedByFriends = savedBy,
                    )
                }
        return MomentsTransportResult.Success(sent)
    }

    override suspend fun recordMomentSave(
        accessToken: String,
        momentId: String,
    ): MomentsTransportResult<Long> {
        val acc =
            when (val res = requireAccount(accessToken)) {
                is MomentsTransportResult.Success -> res.value
                is MomentsTransportResult.Failure -> return res
            }
        val rec = moments[momentId]
        val now = clock.utcMs
        val expiresAt = rec?.moment?.expiresAtUtcMs
        if (rec == null ||
            rec.withdrawn ||
            rec.moment.moderationStatus != MomentModerationStatus.APPROVED ||
            (expiresAt != null && expiresAt <= now)
        ) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.MomentGone("Moment is no longer available"),
            )
        }
        val savedAt = rec.saves.getOrPut(acc.accountId) { now }
        return MomentsTransportResult.Success(savedAt)
    }

    override suspend fun createReport(
        accessToken: String,
        targetType: String,
        targetId: String,
        reason: MomentReportReason,
        details: String?,
    ): MomentsTransportResult<String> {
        when (val res = requireAccount(accessToken)) {
            is MomentsTransportResult.Success -> Unit
            is MomentsTransportResult.Failure -> return res
        }
        val reportId = idGenerator.nextId()
        reports.add("$reportId:$targetType:$targetId:${reason.name}")
        return MomentsTransportResult.Success(reportId)
    }

    override suspend fun blockAccount(
        accessToken: String,
        targetAccountId: String,
    ): MomentsTransportResult<Boolean> {
        val acc =
            when (val res = requireAccount(accessToken)) {
                is MomentsTransportResult.Success -> res.value
                is MomentsTransportResult.Failure -> return res
            }
        blockSet(acc.accountId).add(targetAccountId)
        val severed = friendSet(acc.accountId).remove(targetAccountId)
        friendSet(targetAccountId).remove(acc.accountId)
        friendshipMeta.remove(pairKey(acc.accountId, targetAccountId))
        return MomentsTransportResult.Success(severed)
    }

    override suspend fun registerPushToken(
        accessToken: String,
        platform: PushTokenPlatform,
        token: String,
    ): MomentsTransportResult<Unit> {
        val acc =
            when (val res = requireAccount(accessToken)) {
                is MomentsTransportResult.Success -> res.value
                is MomentsTransportResult.Failure -> return res
            }
        pushTokens.getOrPut(acc.accountId) { mutableMapOf() }[platform] = token
        return MomentsTransportResult.Success(Unit)
    }

    override suspend fun updateDiscoverSetting(
        accessToken: String,
        enabled: Boolean,
    ): MomentsTransportResult<Boolean> {
        val acc =
            when (val res = requireAccount(accessToken)) {
                is MomentsTransportResult.Success -> res.value
                is MomentsTransportResult.Failure -> return res
            }
        acc.discoverEnabled = enabled
        return MomentsTransportResult.Success(acc.discoverEnabled)
    }

    override suspend fun fetchDiscoverBatch(
        accessToken: String,
        targetLanguage: TargetLanguage,
        cursor: String?,
        limit: Int,
    ): MomentsTransportResult<DiscoverBatchPage> {
        val acc =
            when (val res = requireAccount(accessToken)) {
                is MomentsTransportResult.Success -> res.value
                is MomentsTransportResult.Failure -> return res
            }
        if (!acc.discoverEnabled) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.DiscoverNotEnabled("Opt in to Discover before browsing PublicMoments"),
            )
        }
        val clampedLimit = limit.coerceIn(1, 50)
        val offset = cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val matching =
            moments.values
                .filter { rec ->
                    val m = rec.moment
                    !rec.withdrawn &&
                        m.visibility == MomentVisibility.PUBLIC &&
                        m.moderationStatus == MomentModerationStatus.APPROVED &&
                        m.targetLanguage == targetLanguage &&
                        (m.senderAccountId == null || !isBlockedEitherWay(acc.accountId, m.senderAccountId)) &&
                        (
                            m.senderAccountId == null ||
                                accounts[m.senderAccountId]?.let { !it.deleted && !it.suspended } == true
                        )
                }.sortedWith(
                    compareBy<MomentRec> { it.moment.isOfficialSeed }
                        .thenByDescending { it.moment.createdAtUtcMs }
                        .thenBy { it.moment.momentId },
                )

        val slice = matching.drop(offset).take(clampedLimit)
        val hasMore = offset + clampedLimit < matching.size
        val items =
            slice.map { rec ->
                val m = rec.moment
                DiscoverMoment(
                    momentId = m.momentId,
                    senderDisplayName = m.senderDisplayName,
                    term = m.term,
                    sense = m.sense,
                    partOfSpeech = m.partOfSpeech,
                    phonetic = m.phonetic,
                    topic = m.topic,
                    difficulty = m.difficulty,
                    targetLanguage = m.targetLanguage,
                    nativeLanguage = m.nativeLanguage,
                    photoUrl = m.photoUrl,
                    isOfficialSeed = m.isOfficialSeed,
                    approvedAtUtcMs = m.createdAtUtcMs,
                    saveCount = rec.saves.size,
                )
            }
        return MomentsTransportResult.Success(
            DiscoverBatchPage(
                items = items,
                nextCursor = if (hasMore) (offset + clampedLimit).toString() else null,
                hasMore = hasMore,
            ),
        )
    }

    companion object {
        const val DEMO_FRIEND_INVITE_CODE = "WW-DEMO-LAN"
        const val DEMO_EMAIL_OTP_CODE = "123456"
        private const val DEMO_FRIEND_ACCOUNT_ID = "demo-friend-lan"
        private const val DEMO_FRIEND_DISPLAY_NAME = "Lan (Wordway)"
        private const val ACCESS_TOKEN_TTL_MS = 86_400_000L
        private const val REFRESH_TOKEN_TTL_MS = 30L * 86_400_000L
        private const val EMAIL_OTP_TTL_MS = 10L * 60_000L
        private val EMAIL_REGEX = Regex("""^[^\s@]+@[^\s@]+\.[^\s@]+$""")
        private val OTP_CODE_REGEX = Regex("""^\d{6}$""")
    }
}
