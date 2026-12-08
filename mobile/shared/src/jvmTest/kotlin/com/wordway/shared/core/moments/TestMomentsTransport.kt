package com.wordway.shared.core.moments

import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.Clock
import com.wordway.shared.core.IdGenerator
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.RandomUuidGenerator
import com.wordway.shared.core.TargetLanguage

/**
 * JVM-test-only decorator over [InMemoryDemoMomentsTransport] providing deterministic server-side
 * test controls (seeded inbox moments, forced moderation states, withdrawn moments, and call spies)
 * without polluting `commonMain` production transport code.
 */
internal class TestMomentsTransport(
    private val clock: Clock,
    private val idGenerator: IdGenerator = RandomUuidGenerator,
    includeOfficialSeeds: Boolean = true,
    private val delegate: InMemoryDemoMomentsTransport =
        InMemoryDemoMomentsTransport(
            clock = clock,
            idGenerator = idGenerator,
            includeOfficialSeeds = includeOfficialSeeds,
        ),
) : MomentsTransport by delegate {
    data class RecordedDiscoverRequest(
        val targetLanguage: TargetLanguage,
        val cursor: String?,
        val limit: Int,
    )

    var forcePendingPublicModeration: Boolean = false
    var forceRejectPublicReason: String? = null

    private val _recordedDiscoverRequests = mutableListOf<RecordedDiscoverRequest>()
    val recordedDiscoverRequests: List<RecordedDiscoverRequest>
        get() = _recordedDiscoverRequests.toList()

    private val tokenToAccountId = mutableMapOf<String, String>()
    private val seededFriendsByAccount = mutableMapOf<String, MutableList<CircleFriend>>()
    private val seededMoments = mutableListOf<Pair<String, CachedMoment>>()
    private val withdrawnMomentIds = mutableSetOf<String>()
    private val blockedPairs = mutableSetOf<Pair<String, String>>()
    private val customPublicMomentsBySender = mutableMapOf<String, MutableList<CachedMoment>>()
    private var reportsCount: Int = 0
    private val pushTokens = mutableMapOf<Pair<String, PushTokenPlatform>, String>()

    fun seedFriendMoment(
        senderAccountId: String,
        senderDisplayName: String,
        recipientAccountId: String,
        term: String,
        sense: String,
        partOfSpeech: PartOfSpeech = PartOfSpeech.NOUN,
        phonetic: String = "/$term/",
        topic: String = "daily",
        difficulty: Difficulty = Difficulty.A2,
        targetLanguage: TargetLanguage = TargetLanguage.EN,
        photoUrl: String = "https://cdn.wordway.app/demo/$term.webp",
        ttl: DirectMomentTtl = DirectMomentTtl.DAYS_7,
        ensureFriends: Boolean = true,
    ): CachedMoment {
        if (ensureFriends) {
            val friends = seededFriendsByAccount.getOrPut(recipientAccountId) { mutableListOf() }
            if (friends.none { it.accountId == senderAccountId }) {
                friends.add(
                    CircleFriend(
                        friendshipId = idGenerator.nextId(),
                        accountId = senderAccountId,
                        displayName = senderDisplayName,
                        createdAtUtcMs = clock.utcMs,
                    ),
                )
            }
        }
        val now = clock.utcMs
        val cached =
            CachedMoment(
                momentId = idGenerator.nextId(),
                senderAccountId = senderAccountId,
                senderDisplayName = senderDisplayName,
                visibility = MomentVisibility.DIRECT,
                term = term,
                sense = sense,
                partOfSpeech = partOfSpeech,
                phonetic = phonetic,
                topic = topic,
                difficulty = difficulty,
                targetLanguage = targetLanguage,
                nativeLanguage = LanguageCode.VI,
                photoUrl = photoUrl,
                moderationStatus = MomentModerationStatus.APPROVED,
                createdAtUtcMs = now,
                expiresAtUtcMs = now + ttl.durationMs,
            )
        seededMoments.add(recipientAccountId to cached)
        return cached
    }

    fun withdrawMomentAsServer(momentId: String) {
        withdrawnMomentIds.add(momentId)
    }

    fun reportCount(): Int = reportsCount

    fun registeredPushToken(
        accountId: String,
        platform: PushTokenPlatform,
    ): String? = pushTokens[accountId to platform]

    override fun restoreLocalSession(
        accountId: String,
        displayName: String,
        authProvider: MomentAuthProvider,
        accessToken: String,
        discoverEnabled: Boolean,
        friends: List<CircleFriend>,
        refreshToken: String?,
    ) {
        tokenToAccountId[accessToken] = accountId
        delegate.restoreLocalSession(
            accountId = accountId,
            displayName = displayName,
            authProvider = authProvider,
            accessToken = accessToken,
            discoverEnabled = discoverEnabled,
            friends = friends,
            refreshToken = refreshToken,
        )
    }

    override suspend fun createAccount(
        provider: MomentAuthProvider,
        providerToken: String,
        displayName: String,
        dateOfBirth: String,
        ageAttested16Plus: Boolean,
        providerNonce: String?,
    ): MomentsTransportResult<MomentsSessionPayload> =
        delegate
            .createAccount(provider, providerToken, displayName, dateOfBirth, ageAttested16Plus, providerNonce)
            .also { res ->
                if (res is MomentsTransportResult.Success) {
                    tokenToAccountId[res.value.accessToken] = res.value.accountId
                }
            }

    override suspend fun createSession(
        provider: MomentAuthProvider,
        providerToken: String,
        providerNonce: String?,
    ): MomentsTransportResult<MomentsSessionPayload> =
        delegate.createSession(provider, providerToken, providerNonce).also { res ->
            if (res is MomentsTransportResult.Success) {
                tokenToAccountId[res.value.accessToken] = res.value.accountId
            }
        }

    override suspend fun refreshSession(refreshToken: String): MomentsTransportResult<MomentsSessionPayload> =
        delegate.refreshSession(refreshToken).also { res ->
            if (res is MomentsTransportResult.Success) {
                tokenToAccountId[res.value.accessToken] = res.value.accountId
            }
        }

    override suspend fun listFriends(accessToken: String): MomentsTransportResult<List<CircleFriend>> =
        when (val base = delegate.listFriends(accessToken)) {
            is MomentsTransportResult.Failure -> base
            is MomentsTransportResult.Success -> {
                val accountId = tokenToAccountId[accessToken]
                val extra =
                    if (accountId != null) {
                        seededFriendsByAccount[accountId]
                            .orEmpty()
                            .filterNot { isBlocked(accountId, it.accountId) }
                    } else {
                        emptyList()
                    }
                val merged = (base.value + extra).distinctBy { it.accountId }
                MomentsTransportResult.Success(merged)
            }
        }

    override suspend fun removeFriend(
        accessToken: String,
        friendAccountId: String,
    ): MomentsTransportResult<Unit> {
        val accountId = tokenToAccountId[accessToken]
        if (accountId != null) {
            seededFriendsByAccount[accountId]?.removeAll { it.accountId == friendAccountId }
        }
        return delegate.removeFriend(accessToken, friendAccountId)
    }

    override suspend fun blockAccount(
        accessToken: String,
        targetAccountId: String,
    ): MomentsTransportResult<Boolean> {
        val accountId = tokenToAccountId[accessToken]
        var severedSeeded = false
        if (accountId != null) {
            blockedPairs.add(accountId to targetAccountId)
            severedSeeded =
                seededFriendsByAccount[accountId]?.removeAll { it.accountId == targetAccountId } == true
        }
        return when (val res = delegate.blockAccount(accessToken, targetAccountId)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success -> MomentsTransportResult.Success(res.value || severedSeeded)
        }
    }

    override suspend fun createMoment(
        accessToken: String,
        payload: CreateMomentPayload,
    ): MomentsTransportResult<CachedMoment> {
        val accountId = tokenToAccountId[accessToken]
        if (accountId != null &&
            payload.visibility == MomentVisibility.PUBLIC &&
            (forcePendingPublicModeration || forceRejectPublicReason != null)
        ) {
            val status =
                if (forceRejectPublicReason != null) {
                    MomentModerationStatus.REJECTED
                } else {
                    MomentModerationStatus.PENDING
                }
            val now = clock.utcMs
            val cached =
                CachedMoment(
                    momentId = idGenerator.nextId(),
                    senderAccountId = accountId,
                    senderDisplayName = "Learner",
                    visibility = MomentVisibility.PUBLIC,
                    term = payload.term,
                    sense = payload.sense,
                    partOfSpeech = payload.partOfSpeech,
                    phonetic = payload.phonetic,
                    topic = payload.topic,
                    difficulty = payload.difficulty,
                    targetLanguage = payload.targetLanguage,
                    nativeLanguage = payload.nativeLanguage,
                    photoUrl = "https://cdn.wordway.app/${payload.mediaKey}",
                    moderationStatus = status,
                    rejectionReason = forceRejectPublicReason,
                    createdAtUtcMs = now,
                    expiresAtUtcMs = null,
                )
            customPublicMomentsBySender.getOrPut(accountId) { mutableListOf() }.add(cached)
            return MomentsTransportResult.Success(cached)
        }
        return delegate.createMoment(accessToken, payload)
    }

    override suspend fun listInboxMoments(accessToken: String): MomentsTransportResult<List<CachedMoment>> =
        when (val base = delegate.listInboxMoments(accessToken)) {
            is MomentsTransportResult.Failure -> base
            is MomentsTransportResult.Success -> {
                val accountId = tokenToAccountId[accessToken]
                val now = clock.utcMs
                val friendsResult = listFriends(accessToken)
                val friendIds =
                    (friendsResult as? MomentsTransportResult.Success)
                        ?.value
                        ?.map { it.accountId }
                        ?.toSet()
                        .orEmpty()
                val extra =
                    if (accountId != null) {
                        seededMoments
                            .filter { (recipientId, moment) ->
                                recipientId == accountId &&
                                    moment.momentId !in withdrawnMomentIds &&
                                    (moment.expiresAtUtcMs == null || moment.expiresAtUtcMs > now) &&
                                    moment.senderAccountId in friendIds &&
                                    moment.senderAccountId?.let { !isBlocked(accountId, it) } == true
                            }.map { it.second }
                    } else {
                        emptyList()
                    }
                val combined =
                    (base.value.filterNot { it.momentId in withdrawnMomentIds } + extra)
                        .sortedByDescending { it.createdAtUtcMs }
                MomentsTransportResult.Success(combined)
            }
        }

    override suspend fun listSentMoments(accessToken: String): MomentsTransportResult<List<SentMomentItem>> =
        when (val base = delegate.listSentMoments(accessToken)) {
            is MomentsTransportResult.Failure -> base
            is MomentsTransportResult.Success -> {
                val accountId = tokenToAccountId[accessToken]
                val extra =
                    if (accountId != null) {
                        customPublicMomentsBySender[accountId].orEmpty().map { m ->
                            SentMomentItem(
                                moment = m,
                                saveCount = 0,
                            )
                        }
                    } else {
                        emptyList()
                    }
                val combined = (extra + base.value).sortedByDescending { it.moment.createdAtUtcMs }
                MomentsTransportResult.Success(combined)
            }
        }

    override suspend fun recordMomentSave(
        accessToken: String,
        momentId: String,
    ): MomentsTransportResult<Long> {
        if (momentId in withdrawnMomentIds) {
            return MomentsTransportResult.Failure(
                MomentsTransportFailure.MomentGone("Moment is no longer available"),
            )
        }
        if (seededMoments.any { it.second.momentId == momentId }) {
            return MomentsTransportResult.Success(clock.utcMs)
        }
        return delegate.recordMomentSave(accessToken, momentId)
    }

    override suspend fun createReport(
        accessToken: String,
        targetType: String,
        targetId: String,
        reason: MomentReportReason,
        details: String?,
    ): MomentsTransportResult<String> {
        if (seededMoments.any { it.second.momentId == targetId }) {
            reportsCount += 1
            return MomentsTransportResult.Success("report-$reportsCount")
        }
        return delegate.createReport(accessToken, targetType, targetId, reason, details).also { res ->
            if (res is MomentsTransportResult.Success) {
                reportsCount += 1
            }
        }
    }

    override suspend fun registerPushToken(
        accessToken: String,
        platform: PushTokenPlatform,
        token: String,
    ): MomentsTransportResult<Unit> {
        val accountId = tokenToAccountId[accessToken]
        return delegate.registerPushToken(accessToken, platform, token).also { res ->
            if (res is MomentsTransportResult.Success && accountId != null) {
                pushTokens[accountId to platform] = token
            }
        }
    }

    override suspend fun fetchDiscoverBatch(
        accessToken: String,
        targetLanguage: TargetLanguage,
        cursor: String?,
        limit: Int,
    ): MomentsTransportResult<DiscoverBatchPage> {
        val clampedLimit = limit.coerceIn(1, 50)
        return when (val res = delegate.fetchDiscoverBatch(accessToken, targetLanguage, cursor, clampedLimit)) {
            is MomentsTransportResult.Failure -> res
            is MomentsTransportResult.Success -> {
                _recordedDiscoverRequests.add(RecordedDiscoverRequest(targetLanguage, cursor, clampedLimit))
                val filtered = res.value.items.filterNot { it.momentId in withdrawnMomentIds }
                MomentsTransportResult.Success(res.value.copy(items = filtered))
            }
        }
    }

    private fun isBlocked(
        a: String,
        b: String,
    ): Boolean = (a to b) in blockedPairs || (b to a) in blockedPairs
}
