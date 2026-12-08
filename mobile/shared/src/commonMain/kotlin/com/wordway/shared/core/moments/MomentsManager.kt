package com.wordway.shared.core.moments

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.Clock
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.CoreErrorFormatter
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.IdGenerator
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.Level
import com.wordway.shared.core.MomentsSignUpEligibilityOutcome
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.Track
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.CardCompleteness
import com.wordway.shared.core.cards.CardManager
import com.wordway.shared.core.cards.CardOrigin
import com.wordway.shared.core.cards.CollectionFilter
import com.wordway.shared.core.cards.DuplicateResolution
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.cards.TermNormalizer
import com.wordway.shared.db.Circle_friends
import com.wordway.shared.db.Moments_account
import com.wordway.shared.db.Moments_cache
import com.wordway.shared.db.Pending_moment_outbox
import com.wordway.shared.db.WordwayDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class MomentsInitialSnapshot(
    val account: MomentsAccountState,
    val circleFriends: List<CircleFriend>,
    val inboxMoments: List<CachedMoment>,
    val pendingSends: List<PendingMomentSend>,
)

/**
 * Coordinates M4 Direct Moments, 16+ Age Gate lockout, symmetric Circle, offline retry outbox,
 * local `moments_cache` widget feed, and safety actions (Report / Block + sender anonymization).
 */
internal class MomentsManager(
    private val database: WordwayDatabase,
    private val learnerId: String,
    private val clock: Clock,
    private val idGenerator: IdGenerator,
    private val transport: MomentsTransport?,
    private val secureTokenStorage: SecureTokenStoragePort = InMemorySecureTokenStorage(),
    private val cardManager: CardManager,
    private val activeTrack: () -> Track?,
    private val allTracks: () -> List<Track>,
    private val createTrackForLanguage: (TargetLanguage, Level) -> CoreResult<Track>,
    private val onSessionCleared: () -> Unit = {},
) {
    private sealed interface RefreshAttemptResult {
        data class Refreshed(
            val accessToken: String,
        ) : RefreshAttemptResult

        data class Failed(
            val error: CoreError,
        ) : RefreshAttemptResult
    }

    private sealed interface InFlightRefreshResult {
        data class Completed(
            val result: RefreshAttemptResult,
        ) : InFlightRefreshResult

        data object LeadCancelled : InFlightRefreshResult
    }

    private sealed interface RefreshDispatchPlan {
        data class AlreadyRefreshed(
            val accessToken: String,
        ) : RefreshDispatchPlan

        data object MissingRefreshToken : RefreshDispatchPlan

        data class JoinInFlight(
            val deferred: CompletableDeferred<InFlightRefreshResult>,
        ) : RefreshDispatchPlan

        data class Lead(
            val deferred: CompletableDeferred<InFlightRefreshResult>,
            val refreshToken: String,
        ) : RefreshDispatchPlan
    }

    private var cachedDiscoverFeed: List<DiscoverMoment> = emptyList()
    private var latestDiscoverExhaustedNoticeVi: String? = null
    private val refreshMutex = Mutex()
    private var inFlightRefresh: CompletableDeferred<InFlightRefreshResult>? = null

    init {
        rehydrateLocalDemoSessionIfPresent()
    }

    fun hasStoredAccessToken(): Boolean = !secureTokenStorage.read()?.accessToken.isNullOrBlank()

    fun loadInitialSnapshot(): MomentsInitialSnapshot {
        val row = reconcileAccountRow()
        val friends = circleFriends()
        val hasToken = hasStoredAccessToken()
        val account = row?.toState(friends.size, hasToken) ?: MomentsAccountState(circleCount = friends.size)
        val inbox = cachedInboxMoments()
        val pending = pendingMomentSends()
        return MomentsInitialSnapshot(
            account = account,
            circleFriends = friends,
            inboxMoments = inbox,
            pendingSends = pending,
        )
    }

    fun reconcileClearedStorageIfNeeded(): Boolean {
        if (hasStoredAccessToken()) return false
        val row = loadAccountRowAndMigrateLegacyTokens() ?: return false
        if (row.account_id != null && !hasStoredAccessToken()) {
            clearLocalMomentsAccountState()
            return true
        }
        return false
    }

    private fun loadAccountRowAndMigrateLegacyTokens(): Moments_account? {
        val row = database.momentsQueries.selectMomentsAccount(learnerId).executeAsOneOrNull() ?: return null
        val legacyAccess = row.access_token?.takeIf { it.isNotBlank() }
        val legacyRefresh = row.refresh_token?.takeIf { it.isNotBlank() }
        if (legacyAccess != null || legacyRefresh != null) {
            if (legacyAccess != null && secureTokenStorage.read() == null) {
                secureTokenStorage.write(
                    MomentsSessionTokens(
                        accessToken = legacyAccess,
                        refreshToken = legacyRefresh,
                    ),
                )
            }
            database.momentsQueries.scrubMomentsAccountTokens(
                updated_at_utc_ms = clock.utcMs,
                learner_id = learnerId,
            )
            return row.copy(access_token = null, refresh_token = null)
        }
        return row
    }

    private fun reconcileAccountRow(): Moments_account? {
        val row = loadAccountRowAndMigrateLegacyTokens() ?: return null
        if (row.account_id != null && row.age_gate_blocked == 0L && !hasStoredAccessToken()) {
            clearLocalMomentsAccountState()
            return row.copy(
                account_id = null,
                display_name = null,
                auth_provider = null,
                access_token = null,
                refresh_token = null,
                expires_at_utc_ms = null,
                discover_enabled = 0L,
            )
        }
        return row
    }

    private fun rehydrateLocalDemoSessionIfPresent() {
        val net = transport ?: return
        val row = loadAccountRowAndMigrateLegacyTokens() ?: return
        if (row.age_gate_blocked != 0L) return
        val accountId = row.account_id?.takeIf { it.isNotBlank() } ?: return
        val tokens = secureTokenStorage.read() ?: return
        val accessToken = tokens.accessToken.takeIf { it.isNotBlank() } ?: return
        val provider =
            row.auth_provider
                ?.let { raw -> runCatching { MomentAuthProvider.valueOf(raw) }.getOrNull() }
                ?: MomentAuthProvider.EMAIL_OTP
        net.restoreLocalSession(
            accountId = accountId,
            displayName = row.display_name?.takeIf { it.isNotBlank() } ?: "Hồ sơ Moments",
            authProvider = provider,
            accessToken = accessToken,
            discoverEnabled = row.discover_enabled != 0L,
            friends = circleFriends(),
            refreshToken = tokens.refreshToken,
        )
    }

    fun currentDiscoverFeed(): List<DiscoverMoment> = cachedDiscoverFeed

    fun currentDiscoverExhaustedNoticeVi(): String? = latestDiscoverExhaustedNoticeVi

    fun currentAccountState(circleCount: Int? = null): MomentsAccountState {
        val row = reconcileAccountRow()
        val hasToken = hasStoredAccessToken()
        val resolvedFriendsCount =
            if (row?.account_id == null || !hasToken) {
                0
            } else {
                circleCount
                    ?: database.momentsQueries
                        .selectAllCircleFriends()
                        .executeAsList()
                        .size
            }
        return row?.toState(resolvedFriendsCount, hasToken) ?: MomentsAccountState(circleCount = resolvedFriendsCount)
    }

    fun circleFriends(): List<CircleFriend> =
        database.momentsQueries
            .selectAllCircleFriends()
            .executeAsList()
            .map { it.toDomain() }

    fun cachedInboxMoments(): List<CachedMoment> =
        database.momentsQueries
            .selectValidDirectInboxMoments(nowUtcMs = clock.utcMs)
            .executeAsList()
            .map { it.toDomain() }

    fun widgetMomentFrom(inboxMoments: List<CachedMoment>): WidgetMomentSnapshot? {
        val latest = inboxMoments.firstOrNull() ?: return null
        return WidgetMomentSnapshot(
            momentId = latest.momentId,
            senderDisplayName = latest.senderDisplayName,
            term = latest.term,
            sense = latest.sense,
            phonetic = latest.phonetic,
            targetLanguage = latest.targetLanguage,
            photoUrl = latest.photoUrl,
            expiresAtUtcMs = latest.expiresAtUtcMs,
        )
    }

    fun pendingMomentSends(): List<PendingMomentSend> =
        database.momentsQueries
            .selectPendingMomentOutbox()
            .executeAsList()
            .map { it.toDomain() }

    private fun blockedAccountIds(): Set<String> =
        database.momentsQueries
            .selectBlockedAccounts()
            .executeAsList()
            .map { it.account_id }
            .toSet()

    private fun requireAccessToken(): CoreResult<String> {
        val row = loadAccountRowAndMigrateLegacyTokens()
        if (row?.age_gate_blocked == 1L) {
            return CoreResult.Failure(CoreError.MomentsAgeGateLocked)
        }
        val token = secureTokenStorage.read()?.accessToken?.takeIf { it.isNotBlank() }
        if (token == null) {
            if (row?.account_id != null) {
                clearLocalMomentsAccountState()
                onSessionCleared()
            }
            return CoreResult.Failure(CoreError.MomentsAccountRequired)
        }
        return CoreResult.Success(token)
    }

    private fun requireTransport(): CoreResult<MomentsTransport> =
        transport?.let { CoreResult.Success(it) }
            ?: CoreResult.Failure(CoreError.MomentsTransportNotConfigured)

    private fun isUnauthorizedFailure(failure: MomentsTransportFailure): Boolean =
        failure is MomentsTransportFailure.Unauthorized ||
            (failure is MomentsTransportFailure.ApiError && failure.statusCode == 401)

    private fun isNetworkUnavailableError(error: CoreError): Boolean =
        error is CoreError.MomentsRequestFailed && error.code == "NETWORK_UNAVAILABLE"

    private fun isMomentGoneError(error: CoreError): Boolean =
        error is CoreError.MomentsRequestFailed && error.code == "MOMENT_GONE"

    private fun isSessionTerminalError(error: CoreError): Boolean =
        error == CoreError.MomentsSessionExpired || error is CoreError.MomentsAccountSuspended

    private suspend fun expireSessionLocally(expectedRefreshToken: String? = null) {
        refreshMutex.withLock {
            if (expectedRefreshToken == null ||
                secureTokenStorage.read()?.refreshToken == expectedRefreshToken
            ) {
                secureTokenStorage.clear()
            }
        }
        clearLocalMomentsAccountState()
        onSessionCleared()
    }

    private suspend fun <T> withAuthenticatedToken(
        block: suspend (transport: MomentsTransport, accessToken: String) -> MomentsTransportResult<T>,
    ): CoreResult<T> {
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }
        val initialToken =
            when (val tok = requireAccessToken()) {
                is CoreResult.Success -> tok.value
                is CoreResult.Failure -> return tok
            }
        return when (val first = block(net, initialToken)) {
            is MomentsTransportResult.Success -> CoreResult.Success(first.value)
            is MomentsTransportResult.Failure -> {
                val failure = first.failure
                if (!isUnauthorizedFailure(failure)) {
                    return CoreResult.Failure(mapTransportFailure(failure))
                }
                when (val refreshed = refreshSingleFlight(net = net, failedAccessToken = initialToken)) {
                    is RefreshAttemptResult.Failed -> CoreResult.Failure(refreshed.error)
                    is RefreshAttemptResult.Refreshed -> {
                        when (val retried = block(net, refreshed.accessToken)) {
                            is MomentsTransportResult.Success -> CoreResult.Success(retried.value)
                            is MomentsTransportResult.Failure -> {
                                val retryFailure = retried.failure
                                if (isUnauthorizedFailure(retryFailure)) {
                                    expireSessionLocally()
                                    CoreResult.Failure(CoreError.MomentsSessionExpired)
                                } else {
                                    CoreResult.Failure(mapTransportFailure(retryFailure))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun refreshSingleFlight(
        net: MomentsTransport,
        failedAccessToken: String,
    ): RefreshAttemptResult {
        while (true) {
            val plan: RefreshDispatchPlan =
                refreshMutex.withLock {
                    val existingInFlight = inFlightRefresh
                    if (existingInFlight != null) {
                        RefreshDispatchPlan.JoinInFlight(existingInFlight)
                    } else {
                        val currentTokens = secureTokenStorage.read()
                        val currentAccess = currentTokens?.accessToken?.takeIf { it.isNotBlank() }
                        if (currentAccess != null && currentAccess != failedAccessToken) {
                            RefreshDispatchPlan.AlreadyRefreshed(currentAccess)
                        } else {
                            val refreshToken = currentTokens?.refreshToken?.takeIf { it.isNotBlank() }
                            if (refreshToken == null) {
                                secureTokenStorage.clear()
                                RefreshDispatchPlan.MissingRefreshToken
                            } else {
                                val created = CompletableDeferred<InFlightRefreshResult>()
                                inFlightRefresh = created
                                RefreshDispatchPlan.Lead(created, refreshToken)
                            }
                        }
                    }
                }

            when (plan) {
                is RefreshDispatchPlan.AlreadyRefreshed -> return RefreshAttemptResult.Refreshed(plan.accessToken)
                RefreshDispatchPlan.MissingRefreshToken -> {
                    clearLocalMomentsAccountState()
                    onSessionCleared()
                    return RefreshAttemptResult.Failed(CoreError.MomentsSessionExpired)
                }
                is RefreshDispatchPlan.JoinInFlight -> {
                    when (val joined = plan.deferred.await()) {
                        is InFlightRefreshResult.Completed -> return joined.result
                        InFlightRefreshResult.LeadCancelled -> continue
                    }
                }
                is RefreshDispatchPlan.Lead -> return executeLeadRefresh(net, plan.deferred, plan.refreshToken)
            }
        }
    }

    private suspend fun executeLeadRefresh(
        net: MomentsTransport,
        deferred: CompletableDeferred<InFlightRefreshResult>,
        refreshToken: String,
    ): RefreshAttemptResult {
        var shouldClearLocalState = false
        var outcome: RefreshAttemptResult? = null
        var unexpectedFailure: Throwable? = null
        try {
            val resolved: RefreshAttemptResult =
                when (val res = net.refreshSession(refreshToken)) {
                    is MomentsTransportResult.Success -> {
                        withContext(NonCancellable) {
                            refreshMutex.withLock {
                                val stillMatches = secureTokenStorage.read()?.refreshToken == refreshToken
                                if (!stillMatches) {
                                    RefreshAttemptResult.Failed(CoreError.MomentsSessionExpired)
                                } else {
                                    persistSession(res.value, preserveExistingProvider = true)
                                    RefreshAttemptResult.Refreshed(res.value.accessToken)
                                }
                            }
                        }
                    }
                    is MomentsTransportResult.Failure -> {
                        when (val err = res.failure) {
                            is MomentsTransportFailure.NetworkUnavailable ->
                                RefreshAttemptResult.Failed(mapTransportFailure(err))
                            is MomentsTransportFailure.RateLimited ->
                                RefreshAttemptResult.Failed(mapTransportFailure(err))
                            is MomentsTransportFailure.AccountSuspended -> {
                                withContext(NonCancellable) {
                                    refreshMutex.withLock {
                                        if (secureTokenStorage.read()?.refreshToken == refreshToken) {
                                            secureTokenStorage.clear()
                                        }
                                    }
                                }
                                shouldClearLocalState = true
                                RefreshAttemptResult.Failed(CoreError.MomentsAccountSuspended(err.message))
                            }
                            else -> {
                                withContext(NonCancellable) {
                                    refreshMutex.withLock {
                                        if (secureTokenStorage.read()?.refreshToken == refreshToken) {
                                            secureTokenStorage.clear()
                                        }
                                    }
                                }
                                shouldClearLocalState = true
                                RefreshAttemptResult.Failed(CoreError.MomentsSessionExpired)
                            }
                        }
                    }
                }
            outcome = resolved
            return resolved
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            unexpectedFailure = t
            throw t
        } finally {
            withContext(NonCancellable) {
                if (shouldClearLocalState) {
                    clearLocalMomentsAccountState()
                    onSessionCleared()
                }
                refreshMutex.withLock {
                    if (inFlightRefresh === deferred) {
                        inFlightRefresh = null
                    }
                }
                val failure = unexpectedFailure
                val completedOutcome = outcome
                when {
                    failure != null -> deferred.completeExceptionally(failure)
                    completedOutcome != null -> deferred.complete(InFlightRefreshResult.Completed(completedOutcome))
                    else -> deferred.complete(InFlightRefreshResult.LeadCancelled)
                }
            }
        }
    }

    fun validateSignUpEligibility(
        displayName: String,
        dateOfBirth: String,
        ageAttested16Plus: Boolean,
    ): MomentsSignUpEligibilityOutcome {
        val existingRow = database.momentsQueries.selectMomentsAccount(learnerId).executeAsOneOrNull()
        if (existingRow?.age_gate_blocked == 1L) {
            return MomentsSignUpEligibilityOutcome.LockedUnder16()
        }
        val trimmedName = displayName.trim()
        if (trimmedName.isEmpty()) {
            return MomentsSignUpEligibilityOutcome.InvalidInput(
                "Vui lòng nhập tên hiển thị (tối đa 50 ký tự).",
            )
        }
        if (trimmedName.length > MAX_DISPLAY_NAME_LENGTH) {
            return MomentsSignUpEligibilityOutcome.InvalidInput(
                "Tên hiển thị tối đa 50 ký tự.",
            )
        }
        val ageYears =
            MomentsAgeCalculator.completedAgeYearsIct(dateOfBirth, clock.utcMs)
                ?: return MomentsSignUpEligibilityOutcome.InvalidInput(
                    "Ngày sinh cần theo định dạng YYYY-MM-DD (ví dụ 2003-05-15).",
                )
        if (ageYears < MomentsAccountState.MINIMUM_AGE_YEARS) {
            lockDeviceUnder16()
            return MomentsSignUpEligibilityOutcome.LockedUnder16()
        }
        if (!ageAttested16Plus) {
            return MomentsSignUpEligibilityOutcome.InvalidInput(
                "Vui lòng đánh dấu xác nhận bạn từ đủ 16 tuổi trở lên.",
            )
        }
        return MomentsSignUpEligibilityOutcome.Eligible
    }

    suspend fun requestEmailOtp(email: String): CoreResult<EmailOtpChallengePayload> {
        val existingRow = database.momentsQueries.selectMomentsAccount(learnerId).executeAsOneOrNull()
        if (existingRow?.age_gate_blocked == 1L) {
            return CoreResult.Failure(CoreError.MomentsAgeGateLocked)
        }
        val trimmedEmail = email.trim()
        if (!EMAIL_REGEX.matches(trimmedEmail)) {
            return CoreResult.Failure(CoreError.InvalidMomentInput("Vui lòng nhập địa chỉ email hợp lệ."))
        }
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }
        return when (val res = net.requestEmailOtp(trimmedEmail)) {
            is MomentsTransportResult.Success -> CoreResult.Success(res.value)
            is MomentsTransportResult.Failure -> CoreResult.Failure(mapTransportFailure(res.failure))
        }
    }

    suspend fun createMomentsAccount(
        provider: MomentAuthProvider,
        providerToken: String,
        displayName: String,
        dateOfBirth: String,
        ageAttested16Plus: Boolean,
        providerNonce: String? = null,
    ): CoreResult<MomentsAccountState> {
        when (
            val eligibility =
                validateSignUpEligibility(
                    displayName = displayName,
                    dateOfBirth = dateOfBirth,
                    ageAttested16Plus = ageAttested16Plus,
                )
        ) {
            MomentsSignUpEligibilityOutcome.Eligible -> Unit
            is MomentsSignUpEligibilityOutcome.LockedUnder16 ->
                return CoreResult.Failure(CoreError.MomentsAgeGateLocked)
            is MomentsSignUpEligibilityOutcome.InvalidInput ->
                return CoreResult.Failure(CoreError.InvalidMomentInput(eligibility.messageVi))
        }
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }
        return when (
            val res =
                net.createAccount(
                    provider = provider,
                    providerToken = providerToken,
                    displayName = displayName.trim(),
                    dateOfBirth = dateOfBirth.trim(),
                    ageAttested16Plus = ageAttested16Plus,
                    providerNonce = providerNonce,
                )
        ) {
            is MomentsTransportResult.Failure -> {
                if (res.failure is MomentsTransportFailure.AgeGateUnder16) {
                    lockDeviceUnder16()
                }
                CoreResult.Failure(mapTransportFailure(res.failure))
            }
            is MomentsTransportResult.Success -> {
                persistSession(res.value)
                CoreResult.Success(currentAccountState())
            }
        }
    }

    suspend fun signInMomentsAccount(
        provider: MomentAuthProvider,
        providerToken: String,
        providerNonce: String? = null,
    ): CoreResult<MomentsAccountState> {
        val existingRow = database.momentsQueries.selectMomentsAccount(learnerId).executeAsOneOrNull()
        if (existingRow?.age_gate_blocked == 1L) {
            return CoreResult.Failure(CoreError.MomentsAgeGateLocked)
        }
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }
        return when (val res = net.createSession(provider, providerToken, providerNonce)) {
            is MomentsTransportResult.Failure -> CoreResult.Failure(mapTransportFailure(res.failure))
            is MomentsTransportResult.Success -> {
                persistSession(res.value)
                CoreResult.Success(currentAccountState())
            }
        }
    }

    suspend fun signOutMomentsAccount(): Boolean {
        loadAccountRowAndMigrateLegacyTokens()
        val accessToken = secureTokenStorage.read()?.accessToken?.takeIf { it.isNotBlank() }
        val serverRevoked =
            if (transport != null && accessToken != null) {
                transport.signOutSession(accessToken) is MomentsTransportResult.Success
            } else {
                false
            }
        refreshMutex.withLock {
            secureTokenStorage.clear()
        }
        clearLocalMomentsAccountState()
        return serverRevoked
    }

    suspend fun deleteMomentsAccount(): CoreResult<Int> =
        when (val res = withAuthenticatedToken { net, token -> net.deleteAccount(token) }) {
            is CoreResult.Failure -> res
            is CoreResult.Success -> {
                refreshMutex.withLock {
                    secureTokenStorage.clear()
                }
                clearLocalMomentsAccountState()
                CoreResult.Success(res.value)
            }
        }

    private fun clearLocalMomentsAccountState() {
        val existing = database.momentsQueries.selectMomentsAccount(learnerId).executeAsOneOrNull()
        val ageGateBlocked = existing?.age_gate_blocked ?: 0L
        val ageGateBlockedAt = existing?.age_gate_blocked_at_utc_ms
        database.transaction {
            database.momentsQueries.upsertMomentsAccount(
                learner_id = learnerId,
                account_id = null,
                display_name = null,
                auth_provider = null,
                access_token = null,
                expires_at_utc_ms = null,
                discover_enabled = 0L,
                age_gate_blocked = ageGateBlocked,
                age_gate_blocked_at_utc_ms = ageGateBlockedAt,
                updated_at_utc_ms = clock.utcMs,
            )
            database.momentsQueries.deleteAllCircleFriends()
            database.momentsQueries.deleteAllCachedMoments()
            database.momentsQueries.deleteAllPendingMoments()
            database.momentsQueries.deleteAllSeenMomentIds()
        }
        cachedDiscoverFeed = emptyList()
        latestDiscoverExhaustedNoticeVi = null
    }

    suspend fun createFriendInvite(): CoreResult<FriendInvite> =
        withAuthenticatedToken { net, token -> net.createFriendInvite(token) }

    suspend fun acceptFriendInvite(inviteCode: String): CoreResult<CircleFriend> =
        when (val res = withAuthenticatedToken { net, token -> net.acceptFriendInvite(token, inviteCode) }) {
            is CoreResult.Failure -> res
            is CoreResult.Success -> {
                val friend = res.value
                database.momentsQueries.upsertCircleFriend(
                    friend_account_id = friend.accountId,
                    friendship_id = friend.friendshipId,
                    display_name = friend.displayName,
                    created_at_utc_ms = friend.createdAtUtcMs,
                )
                CoreResult.Success(friend)
            }
        }

    suspend fun syncCircleFriends(): CoreResult<List<CircleFriend>> =
        when (val res = withAuthenticatedToken { net, token -> net.listFriends(token) }) {
            is CoreResult.Failure -> res
            is CoreResult.Success -> {
                database.transaction {
                    database.momentsQueries.deleteAllCircleFriends()
                    res.value.forEach { friend ->
                        database.momentsQueries.upsertCircleFriend(
                            friend_account_id = friend.accountId,
                            friendship_id = friend.friendshipId,
                            display_name = friend.displayName,
                            created_at_utc_ms = friend.createdAtUtcMs,
                        )
                    }
                }
                CoreResult.Success(circleFriends())
            }
        }

    suspend fun removeCircleFriend(friendAccountId: String): CoreResult<Unit> =
        when (val res = withAuthenticatedToken { net, token -> net.removeFriend(token, friendAccountId) }) {
            is CoreResult.Failure -> res
            is CoreResult.Success -> {
                database.transaction {
                    database.momentsQueries.deleteCircleFriendById(friendAccountId)
                    database.momentsQueries.deleteCachedMomentsBySender(friendAccountId)
                }
                CoreResult.Success(Unit)
            }
        }

    /**
     * Sends an immutable DirectMoment snapshot from an eligible Card (F-72, F-73, AC-07.2, EC-36).
     * Never includes Mastery or sender audio. Queues locally in `pending_moment_outbox` if offline.
     */
    suspend fun sendDirectMoment(
        card: Card,
        track: Track,
        photo: SquarePhotoPayload,
        recipientAccountIds: List<String>,
        ttl: DirectMomentTtl = DirectMomentTtl.DAYS_7,
        isOffline: Boolean = false,
    ): CoreResult<SendMomentOutcome> {
        if (card.completeness != CardCompleteness.COMPLETE || card.sense.isNullOrBlank()) {
            return CoreResult.Failure(CoreError.IncompleteCardNotEligible(card.id))
        }
        val photoError = photo.validateFor(MomentVisibility.DIRECT)
        if (photoError != null) {
            return CoreResult.Failure(CoreError.InvalidMomentInput(photoError))
        }
        val uniqueRecipients = recipientAccountIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (uniqueRecipients.isEmpty() || uniqueRecipients.size > MomentsAccountState.CIRCLE_LIMIT) {
            return CoreResult.Failure(
                CoreError.InvalidMomentInput("DirectMoment requires 1 to 20 Circle friend recipients"),
            )
        }
        val localFriends = circleFriends().map { it.accountId }.toSet()
        if (uniqueRecipients.any { it !in localFriends }) {
            return CoreResult.Failure(
                CoreError.InvalidMomentInput("All DirectMoment recipients must be in your symmetric Circle"),
            )
        }

        when (val tok = requireAccessToken()) {
            is CoreResult.Success -> Unit
            is CoreResult.Failure -> return tok
        }
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }

        val payload =
            CreateMomentPayload(
                visibility = MomentVisibility.DIRECT,
                cardOrigin = card.origin,
                isLearnerEdited = card.isLearnerEdited,
                term = card.term,
                sense = requireNotNull(card.sense),
                partOfSpeech = card.partOfSpeech,
                phonetic = card.phonetic?.takeIf { it.isNotBlank() } ?: "/${card.term}/",
                topic = card.topic?.name ?: "general",
                difficulty = card.difficulty ?: Difficulty.A2,
                targetLanguage = track.targetLanguage,
                nativeLanguage = track.nativeLanguage,
                mediaKey = "",
                recipientAccountIds = uniqueRecipients,
                ttl = ttl,
            )

        if (isOffline) {
            val queued =
                enqueuePendingSend(
                    cardId = card.id,
                    payload = payload,
                    photo = photo,
                    error = OFFLINE_PENDING_NOTICE_VI,
                )
            return CoreResult.Success(SendMomentOutcome.QueuedOffline(queued))
        }

        val ticket =
            when (val uploadRes = withAuthenticatedToken { t, tok -> t.requestMediaUpload(tok, photo) }) {
                is CoreResult.Success -> uploadRes.value
                is CoreResult.Failure -> {
                    if (isNetworkUnavailableError(uploadRes.error)) {
                        val queued =
                            enqueuePendingSend(
                                cardId = card.id,
                                payload = payload,
                                photo = photo,
                                error = OFFLINE_PENDING_NOTICE_VI,
                            )
                        return CoreResult.Success(SendMomentOutcome.QueuedOffline(queued))
                    }
                    return uploadRes
                }
            }

        when (val putRes = net.uploadSquarePhoto(ticket = ticket, photo = photo)) {
            is MomentsTransportResult.Success -> Unit
            is MomentsTransportResult.Failure -> {
                if (putRes.failure is MomentsTransportFailure.NetworkUnavailable) {
                    val queued =
                        enqueuePendingSend(
                            cardId = card.id,
                            payload = payload,
                            photo = photo,
                            error = OFFLINE_PENDING_NOTICE_VI,
                        )
                    return CoreResult.Success(SendMomentOutcome.QueuedOffline(queued))
                }
                return CoreResult.Failure(mapTransportFailure(putRes.failure))
            }
        }

        return when (
            val createRes =
                withAuthenticatedToken { t, tok ->
                    t.createMoment(tok, payload.copy(mediaKey = ticket.mediaKey))
                }
        ) {
            is CoreResult.Success -> {
                CoreResult.Success(SendMomentOutcome.Sent(createRes.value))
            }
            is CoreResult.Failure -> {
                if (isNetworkUnavailableError(createRes.error)) {
                    val queued =
                        enqueuePendingSend(
                            cardId = card.id,
                            payload = payload,
                            photo = photo,
                            error = OFFLINE_PENDING_NOTICE_VI,
                        )
                    return CoreResult.Success(SendMomentOutcome.QueuedOffline(queued))
                }
                createRes
            }
        }
    }

    /** Retries offline-queued Moment sends when network recovers (EC-36). */
    suspend fun retryPendingMoments(): CoreResult<DrainPendingMomentsResult> {
        when (val tok = requireAccessToken()) {
            is CoreResult.Success -> Unit
            is CoreResult.Failure -> return tok
        }
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }
        val pending = pendingMomentSends()
        var sentCount = 0
        var failedCount = 0

        for (item in pending) {
            val ticket =
                when (val uploadRes = withAuthenticatedToken { t, tok -> t.requestMediaUpload(tok, item.photo) }) {
                    is CoreResult.Success -> uploadRes.value
                    is CoreResult.Failure -> {
                        if (isSessionTerminalError(uploadRes.error)) {
                            return uploadRes
                        }
                        failedCount += 1
                        database.momentsQueries.updatePendingMomentStatus(
                            status = PendingMomentStatus.FAILED.name,
                            last_error = CoreErrorFormatter.formatVi(uploadRes.error),
                            updated_at_utc_ms = clock.utcMs,
                            id = item.id,
                        )
                        continue
                    }
                }
            when (val putRes = net.uploadSquarePhoto(ticket = ticket, photo = item.photo)) {
                is MomentsTransportResult.Success -> Unit
                is MomentsTransportResult.Failure -> {
                    failedCount += 1
                    database.momentsQueries.updatePendingMomentStatus(
                        status = PendingMomentStatus.FAILED.name,
                        last_error = CoreErrorFormatter.formatVi(mapTransportFailure(putRes.failure)),
                        updated_at_utc_ms = clock.utcMs,
                        id = item.id,
                    )
                    continue
                }
            }
            val payload =
                CreateMomentPayload(
                    visibility = item.visibility,
                    cardOrigin = item.cardOrigin,
                    isLearnerEdited = item.isLearnerEdited,
                    term = item.term,
                    sense = item.sense,
                    partOfSpeech = item.partOfSpeech,
                    phonetic = item.phonetic,
                    topic = item.topic,
                    difficulty = item.difficulty,
                    targetLanguage = item.targetLanguage,
                    nativeLanguage = item.nativeLanguage,
                    mediaKey = ticket.mediaKey,
                    recipientAccountIds = item.recipientAccountIds,
                    ttl = item.ttl,
                )
            when (val sendRes = withAuthenticatedToken { t, tok -> t.createMoment(tok, payload) }) {
                is CoreResult.Success -> {
                    database.momentsQueries.deletePendingMomentById(item.id)
                    sentCount += 1
                }
                is CoreResult.Failure -> {
                    if (isSessionTerminalError(sendRes.error)) {
                        return sendRes
                    }
                    failedCount += 1
                    database.momentsQueries.updatePendingMomentStatus(
                        status = PendingMomentStatus.FAILED.name,
                        last_error = CoreErrorFormatter.formatVi(sendRes.error),
                        updated_at_utc_ms = clock.utcMs,
                        id = item.id,
                    )
                }
            }
        }
        return CoreResult.Success(
            DrainPendingMomentsResult(
                sentCount = sentCount,
                failedCount = failedCount,
                remainingCount = pendingMomentSends().size,
            ),
        )
    }

    suspend fun refreshMomentsInbox(): CoreResult<List<CachedMoment>> {
        // Sync symmetric Circle first so non-friends never enter moments_cache / home-screen widgets (EC-39)
        when (val friendsRes = withAuthenticatedToken { net, token -> net.listFriends(token) }) {
            is CoreResult.Success -> {
                database.transaction {
                    database.momentsQueries.deleteAllCircleFriends()
                    friendsRes.value.forEach { friend ->
                        database.momentsQueries.upsertCircleFriend(
                            friend_account_id = friend.accountId,
                            friendship_id = friend.friendshipId,
                            display_name = friend.displayName,
                            created_at_utc_ms = friend.createdAtUtcMs,
                        )
                    }
                }
            }
            is CoreResult.Failure -> {
                if (isSessionTerminalError(friendsRes.error) ||
                    friendsRes.error == CoreError.MomentsAccountRequired ||
                    friendsRes.error == CoreError.MomentsAgeGateLocked ||
                    friendsRes.error == CoreError.MomentsTransportNotConfigured
                ) {
                    return friendsRes
                }
            }
        }
        return when (val inboxRes = withAuthenticatedToken { net, token -> net.listInboxMoments(token) }) {
            is CoreResult.Failure -> inboxRes
            is CoreResult.Success -> {
                val friendIds = circleFriends().map { it.accountId }.toSet()
                val blockedIds = blockedAccountIds()
                val existingSavedIds =
                    database.momentsQueries
                        .selectAllCachedMoments()
                        .executeAsList()
                        .filter { it.saved_locally != 0L }
                        .map { it.moment_id }
                        .toSet()
                val filtered =
                    inboxRes.value.filter { m ->
                        m.visibility == MomentVisibility.DIRECT &&
                            m.moderationStatus == MomentModerationStatus.APPROVED &&
                            m.senderAccountId != null &&
                            m.senderAccountId in friendIds &&
                            m.senderAccountId !in blockedIds
                    }
                val now = clock.utcMs
                database.transaction {
                    database.momentsQueries.deleteAllCachedMoments()
                    filtered.forEach { m ->
                        database.momentsQueries.upsertCachedMoment(
                            moment_id = m.momentId,
                            sender_account_id = m.senderAccountId,
                            sender_display_name = m.senderDisplayName,
                            visibility = m.visibility.name,
                            term = m.term,
                            sense = m.sense,
                            part_of_speech = m.partOfSpeech.name,
                            phonetic = m.phonetic,
                            topic = m.topic,
                            difficulty = m.difficulty.name,
                            target_language = m.targetLanguage.isoCode,
                            native_language = m.nativeLanguage.isoCode,
                            photo_url = m.photoUrl,
                            moderation_status = m.moderationStatus.name,
                            rejection_reason = m.rejectionReason,
                            is_official_seed = if (m.isOfficialSeed) 1L else 0L,
                            created_at_utc_ms = m.createdAtUtcMs,
                            expires_at_utc_ms = m.expiresAtUtcMs,
                            saved_locally = if (m.momentId in existingSavedIds) 1L else 0L,
                            cached_at_utc_ms = now,
                        )
                    }
                }
                CoreResult.Success(cachedInboxMoments())
            }
        }
    }

    suspend fun listSentMoments(): CoreResult<List<SentMomentItem>> =
        withAuthenticatedToken { net, token -> net.listSentMoments(token) }

    suspend fun updateMomentTtl(
        momentId: String,
        ttl: DirectMomentTtl,
    ): CoreResult<CachedMoment> = withAuthenticatedToken { net, token -> net.updateMomentTtl(token, momentId, ttl) }

    suspend fun withdrawMoment(momentId: String): CoreResult<Unit> =
        withAuthenticatedToken { net, token -> net.withdrawMoment(token, momentId) }

    /**
     * Saves a received Moment locally as an independent Card (F-75, AC-07.1, AC-07.3).
     * If learner does not yet have a Track for `moment.targetLanguage`:
     * - when `createMissingTrack == false`, returns `TrackRequired` so UI can prompt the learner;
     * - when `createMissingTrack == true`, creates the Track first and saves into it.
     */
    suspend fun saveReceivedMomentAsCard(
        momentId: String,
        createMissingTrack: Boolean = false,
        defaultLevelForNewTrack: Level = Level.A1,
        resolution: DuplicateResolution = DuplicateResolution.PromptOnSenseMismatch,
    ): CoreResult<SaveMomentOutcome> {
        val cached =
            database.momentsQueries
                .selectCachedMomentById(momentId)
                .executeAsOneOrNull()
                ?.toDomain()
                ?: return CoreResult.Failure(CoreError.MomentNotFound(momentId))

        var trackCreated = false
        val targetTrack =
            allTracks().firstOrNull { it.targetLanguage == cached.targetLanguage }
                ?: if (createMissingTrack) {
                    when (val created = createTrackForLanguage(cached.targetLanguage, defaultLevelForNewTrack)) {
                        is CoreResult.Success -> {
                            trackCreated = true
                            created.value
                        }
                        is CoreResult.Failure -> return created
                    }
                } else {
                    return CoreResult.Success(
                        SaveMomentOutcome.TrackRequired(
                            targetLanguage = cached.targetLanguage,
                            momentId = momentId,
                        ),
                    )
                }

        val trimmedTerm = cached.term.trim()
        val normalizedCanonicalTerm =
            TermNormalizer
                .normalizeCanonicalTerm(cached.term, cached.targetLanguage)
                .ifBlank { trimmedTerm.lowercase() }
        val candidate =
            CardCandidate(
                term = trimmedTerm,
                canonicalTerm = normalizedCanonicalTerm,
                partOfSpeech = cached.partOfSpeech,
                sense = cached.sense,
                phonetic = cached.phonetic,
                example = CardExample(target = trimmedTerm, native = cached.sense.trim()),
                topic = cached.topic,
                difficulty = cached.difficulty,
                targetLanguage = cached.targetLanguage,
                nativeLanguage = cached.nativeLanguage,
            )

        val saveRes =
            cardManager.saveCardCandidate(
                activeTrack = targetTrack,
                candidate = candidate,
                photoUri = cached.photoUrl,
                tripId = null,
                origin = CardOrigin.MOMENT,
                sourceSender = cached.senderAccountId ?: cached.senderDisplayName,
                resolution = resolution,
            )

        return when (saveRes) {
            is CoreResult.Failure -> saveRes
            is CoreResult.Success ->
                when (val outcome = saveRes.value) {
                    is SaveCardOutcome.DuplicateMatch ->
                        CoreResult.Success(
                            SaveMomentOutcome.DuplicateFound(
                                existingCardId = outcome.existingCards.first().id,
                                momentId = momentId,
                            ),
                        )
                    is SaveCardOutcome.Created -> {
                        markSavedAndNotifyServer(momentId)
                        CoreResult.Success(SaveMomentOutcome.Saved(outcome.card, trackCreated))
                    }
                    is SaveCardOutcome.AutoMerged -> {
                        markSavedAndNotifyServer(momentId)
                        CoreResult.Success(SaveMomentOutcome.Saved(outcome.card, trackCreated))
                    }
                    is SaveCardOutcome.MergedIntoExisting -> {
                        markSavedAndNotifyServer(momentId)
                        CoreResult.Success(SaveMomentOutcome.Saved(outcome.card, trackCreated))
                    }
                }
        }
    }

    private suspend fun markSavedAndNotifyServer(momentId: String) {
        database.momentsQueries.markCachedMomentSaved(momentId)
        if (transport != null && hasStoredAccessToken()) {
            // Best-effort save notification; independent local Card persists even if offline or MOMENT_GONE
            withAuthenticatedToken { net, token -> net.recordMomentSave(token, momentId) }
        }
    }

    suspend fun reportMoment(
        momentId: String,
        reason: MomentReportReason,
        details: String? = null,
    ): CoreResult<String> =
        withAuthenticatedToken { net, token ->
            net.createReport(token, "MOMENT", momentId, reason, details)
        }

    /**
     * Blocks a sender (F-83, EC-37, AC-07.5):
     * 1) Notifies server to sever symmetric friendship and hide future Moments;
     * 2) Removes sender from local Circle & clears ALL their cached Moments (updating home-screen widget);
     * 3) Anonymizes `source_sender = NULL` on all previously saved Cards while keeping Cards & Mastery intact.
     */
    suspend fun blockSender(
        senderAccountId: String,
        senderDisplayName: String? = null,
    ): CoreResult<BlockSenderOutcome> {
        val normalizedId = senderAccountId.trim()
        if (normalizedId.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidMomentInput("senderAccountId must not be blank"))
        }
        val resolvedName =
            senderDisplayName
                ?: circleFriends().firstOrNull { it.accountId == normalizedId }?.displayName

        var friendshipSevered = circleFriends().any { it.accountId == normalizedId }
        if (transport != null && hasStoredAccessToken()) {
            when (val res = withAuthenticatedToken { net, token -> net.blockAccount(token, normalizedId) }) {
                is CoreResult.Success -> {
                    friendshipSevered = friendshipSevered || res.value
                }
                is CoreResult.Failure -> {
                    if (!isNetworkUnavailableError(res.error)) {
                        return res
                    }
                }
            }
        }

        val now = clock.utcMs
        var cachedRemoved = 0
        var cardsAnonymized = 0
        database.transaction {
            database.momentsQueries.insertBlockedAccount(normalizedId, now)
            database.momentsQueries.deleteCircleFriendById(normalizedId)
            cachedRemoved =
                database.momentsQueries
                    .countCachedMomentsBySender(normalizedId)
                    .executeAsOne()
                    .toInt()
            database.momentsQueries.deleteCachedMomentsBySender(normalizedId)
            cardsAnonymized =
                database.cardsQueries
                    .countCardsBySourceSender(senderId = normalizedId, senderName = resolvedName)
                    .executeAsOne()
                    .toInt()
            database.cardsQueries.anonymizeSourceSenderBySender(
                updatedAtUtcMs = now,
                senderId = normalizedId,
                senderName = resolvedName,
            )
        }

        return CoreResult.Success(
            BlockSenderOutcome(
                blockedAccountId = normalizedId,
                friendshipSevered = friendshipSevered,
                cachedMomentsRemoved = cachedRemoved,
                savedCardsAnonymized = cardsAnonymized,
            ),
        )
    }

    suspend fun registerPushToken(
        platform: PushTokenPlatform,
        token: String,
    ): CoreResult<Unit> {
        if (token.trim().length < 16) {
            return CoreResult.Failure(CoreError.InvalidMomentInput("Push token must be at least 16 characters"))
        }
        return withAuthenticatedToken { net, accessToken ->
            net.registerPushToken(accessToken, platform, token.trim())
        }
    }

    // --- M5 Discover & PublicMoments (EPIC-08: F-86..F-92, EC-41, EC-42, AC-08.1..08.4) ---

    suspend fun setDiscoverEnabled(enabled: Boolean): CoreResult<Boolean> =
        when (val res = withAuthenticatedToken { net, token -> net.updateDiscoverSetting(token, enabled) }) {
            is CoreResult.Failure -> res
            is CoreResult.Success -> {
                val existing = database.momentsQueries.selectMomentsAccount(learnerId).executeAsOneOrNull()
                if (existing != null) {
                    database.momentsQueries.upsertMomentsAccount(
                        learner_id = learnerId,
                        account_id = existing.account_id,
                        display_name = existing.display_name,
                        auth_provider = existing.auth_provider,
                        access_token = null,
                        expires_at_utc_ms = existing.expires_at_utc_ms,
                        discover_enabled = if (res.value) 1L else 0L,
                        age_gate_blocked = existing.age_gate_blocked,
                        age_gate_blocked_at_utc_ms = existing.age_gate_blocked_at_utc_ms,
                        updated_at_utc_ms = clock.utcMs,
                    )
                }
                if (!res.value) {
                    cachedDiscoverFeed = emptyList()
                    latestDiscoverExhaustedNoticeVi = null
                }
                CoreResult.Success(res.value)
            }
        }

    /**
     * Publishes a PublicMoment to Discover (F-86, F-91, AC-08.3).
     * Strictly rejects ManualCards (`origin == MANUAL`) and requires on-device privacy blur.
     */
    suspend fun publishPublicMoment(
        card: Card,
        track: Track,
        photo: SquarePhotoPayload,
    ): CoreResult<CachedMoment> {
        if (card.completeness != CardCompleteness.COMPLETE || card.sense.isNullOrBlank()) {
            return CoreResult.Failure(CoreError.IncompleteCardNotEligible(card.id))
        }
        if (card.origin == CardOrigin.MANUAL) {
            return CoreResult.Failure(CoreError.ManualCardNotEligibleForDiscover(card.id))
        }
        val photoError = photo.validateFor(MomentVisibility.PUBLIC)
        if (photoError != null) {
            return CoreResult.Failure(CoreError.InvalidMomentInput(photoError))
        }
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }
        val ticket =
            when (val uploadRes = withAuthenticatedToken { t, tok -> t.requestMediaUpload(tok, photo) }) {
                is CoreResult.Success -> uploadRes.value
                is CoreResult.Failure -> return uploadRes
            }
        when (val putRes = net.uploadSquarePhoto(ticket = ticket, photo = photo)) {
            is MomentsTransportResult.Success -> Unit
            is MomentsTransportResult.Failure -> return CoreResult.Failure(mapTransportFailure(putRes.failure))
        }
        val payload =
            CreateMomentPayload(
                visibility = MomentVisibility.PUBLIC,
                cardOrigin = card.origin,
                isLearnerEdited = card.isLearnerEdited,
                term = card.term,
                sense = requireNotNull(card.sense),
                partOfSpeech = card.partOfSpeech,
                phonetic = card.phonetic?.takeIf { it.isNotBlank() } ?: "/${card.term}/",
                topic = card.topic?.name ?: "general",
                difficulty = card.difficulty ?: Difficulty.A2,
                targetLanguage = track.targetLanguage,
                nativeLanguage = track.nativeLanguage,
                mediaKey = ticket.mediaKey,
                recipientAccountIds = emptyList(),
            )
        return withAuthenticatedToken { t, tok -> t.createMoment(tok, payload) }
    }

    /**
     * Fetches a 50-item batch of moderated PublicMoments sending ONLY (targetLanguage, cursor, limit)
     * and ranks strictly on-device against local Collection Topics, Track Level, and `seen_moment_ids`
     * (F-87, F-88, F-89, EC-41, AC-08.1, AC-08.2, AC-08.4).
     */
    suspend fun refreshDiscoverFeed(
        cursor: String? = null,
        limit: Int = 50,
    ): CoreResult<DiscoverFeedState> {
        val track = activeTrack() ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        val account = currentAccountState()
        if (!account.isSignedIn) {
            return CoreResult.Failure(
                if (account.ageGateLockedUnder16) CoreError.MomentsAgeGateLocked else CoreError.MomentsAccountRequired,
            )
        }
        if (!account.discoverEnabled) {
            return CoreResult.Failure(CoreError.DiscoverNotEnabled)
        }
        val batchRes =
            withAuthenticatedToken { net, accessToken ->
                net.fetchDiscoverBatch(
                    accessToken = accessToken,
                    targetLanguage = track.targetLanguage,
                    cursor = cursor,
                    limit = limit.coerceIn(1, 50),
                )
            }
        return when (batchRes) {
            is CoreResult.Failure -> batchRes
            is CoreResult.Success -> {
                val seenIds =
                    database.momentsQueries
                        .selectAllSeenMomentIds()
                        .executeAsList()
                        .toSet()
                val localCards = cardManager.collection(activeTrackId = track.id, filter = CollectionFilter())
                val ranked =
                    DiscoverRanker.rank(
                        batch = batchRes.value.items,
                        targetLanguage = track.targetLanguage,
                        trackLevel = track.level,
                        localCards = localCards,
                        seenMomentIds = seenIds,
                        nowUtcMs = clock.utcMs,
                    )
                val emptyNotice =
                    if (ranked.isEmpty() && !batchRes.value.hasMore) {
                        "Bạn đã xem hết Moment ${track.targetLanguage.isoCode.uppercase()} hiện có — " +
                            "hãy chụp học thêm bằng camera hoặc chuyển Lộ trình khác."
                    } else {
                        null
                    }
                cachedDiscoverFeed = ranked
                latestDiscoverExhaustedNoticeVi = emptyNotice
                CoreResult.Success(
                    DiscoverFeedState(
                        items = ranked,
                        nextCursor = batchRes.value.nextCursor,
                        hasMore = batchRes.value.hasMore,
                        exhaustedNoticeVi = emptyNotice,
                    ),
                )
            }
        }
    }

    fun markDiscoverMomentSeen(
        momentId: String,
        reason: SeenMomentReason = SeenMomentReason.VIEWED,
    ) {
        database.momentsQueries.insertSeenMomentId(
            moment_id = momentId,
            reason = reason.name,
            recorded_at_utc_ms = clock.utcMs,
        )
        cachedDiscoverFeed = cachedDiscoverFeed.filterNot { it.momentId == momentId }
        if (cachedDiscoverFeed.isEmpty()) {
            val lang = activeTrack()?.targetLanguage?.isoCode?.uppercase() ?: ""
            latestDiscoverExhaustedNoticeVi =
                "Bạn đã xem hết Moment $lang hiện có — hãy chụp học thêm bằng camera hoặc chuyển Lộ trình khác."
        }
    }

    /**
     * Saves a Discover PublicMoment into Learner's local Collection as an independent Card (F-90, EC-42).
     * If server returns 410 MOMENT_GONE (withdrawn/hidden after batch fetch), removes item from Discover cleanly.
     */
    suspend fun saveDiscoverMomentAsCard(
        momentId: String,
        resolution: DuplicateResolution = DuplicateResolution.PromptOnSenseMismatch,
    ): CoreResult<SaveDiscoverMomentOutcome> {
        val item =
            cachedDiscoverFeed.firstOrNull { it.momentId == momentId }
                ?: return CoreResult.Failure(CoreError.MomentNotFound(momentId))
        val track = activeTrack() ?: return CoreResult.Failure(CoreError.NoActiveTrack)

        when (val saveNotify = withAuthenticatedToken { net, tok -> net.recordMomentSave(tok, momentId) }) {
            is CoreResult.Failure -> {
                if (isMomentGoneError(saveNotify.error)) {
                    markDiscoverMomentSeen(momentId, SeenMomentReason.GONE)
                    return CoreResult.Success(
                        SaveDiscoverMomentOutcome.MomentGone(
                            momentId = momentId,
                            noticeVi = "Moment này không còn khả dụng và đã được gỡ khỏi Discover.",
                        ),
                    )
                }
                return saveNotify
            }
            is CoreResult.Success -> Unit
        }

        val trimmedTerm = item.term.trim()
        val normalizedCanonicalTerm =
            TermNormalizer
                .normalizeCanonicalTerm(item.term, item.targetLanguage)
                .ifBlank { trimmedTerm.lowercase() }
        val candidate =
            CardCandidate(
                term = trimmedTerm,
                canonicalTerm = normalizedCanonicalTerm,
                partOfSpeech = item.partOfSpeech,
                sense = item.sense,
                phonetic = item.phonetic,
                example = CardExample(target = trimmedTerm, native = item.sense.trim()),
                topic = item.topic,
                difficulty = item.difficulty,
                targetLanguage = item.targetLanguage,
                nativeLanguage = item.nativeLanguage,
            )
        val saveRes =
            cardManager.saveCardCandidate(
                activeTrack = track,
                candidate = candidate,
                photoUri = item.photoUrl,
                tripId = null,
                origin = CardOrigin.MOMENT,
                sourceSender = item.senderDisplayName,
                resolution = resolution,
            )
        return when (saveRes) {
            is CoreResult.Failure -> saveRes
            is CoreResult.Success ->
                when (val outcome = saveRes.value) {
                    is SaveCardOutcome.DuplicateMatch ->
                        CoreResult.Success(
                            SaveDiscoverMomentOutcome.DuplicateFound(
                                existingCardId = outcome.existingCards.first().id,
                                momentId = momentId,
                            ),
                        )
                    is SaveCardOutcome.Created -> {
                        markDiscoverMomentSeen(momentId, SeenMomentReason.SAVED)
                        CoreResult.Success(SaveDiscoverMomentOutcome.Saved(outcome.card))
                    }
                    is SaveCardOutcome.AutoMerged -> {
                        markDiscoverMomentSeen(momentId, SeenMomentReason.SAVED)
                        CoreResult.Success(SaveDiscoverMomentOutcome.Saved(outcome.card))
                    }
                    is SaveCardOutcome.MergedIntoExisting -> {
                        markDiscoverMomentSeen(momentId, SeenMomentReason.SAVED)
                        CoreResult.Success(SaveDiscoverMomentOutcome.Saved(outcome.card))
                    }
                }
        }
    }

    suspend fun reportDiscoverMoment(
        momentId: String,
        reason: MomentReportReason,
        details: String? = null,
    ): CoreResult<String> {
        val result = reportMoment(momentId = momentId, reason = reason, details = details)
        if (result is CoreResult.Success) {
            markDiscoverMomentSeen(momentId, SeenMomentReason.REPORTED)
        }
        return result
    }

    private fun lockDeviceUnder16() {
        val now = clock.utcMs
        secureTokenStorage.clear()
        database.momentsQueries.upsertMomentsAccount(
            learner_id = learnerId,
            account_id = null,
            display_name = null,
            auth_provider = null,
            access_token = null,
            expires_at_utc_ms = null,
            discover_enabled = 0L,
            age_gate_blocked = 1L,
            age_gate_blocked_at_utc_ms = now,
            updated_at_utc_ms = now,
        )
    }

    private fun persistSession(
        session: MomentsSessionPayload,
        preserveExistingProvider: Boolean = false,
    ) {
        val existingProvider =
            if (preserveExistingProvider) {
                database.momentsQueries
                    .selectMomentsAccount(learnerId)
                    .executeAsOneOrNull()
                    ?.auth_provider
            } else {
                null
            }
        secureTokenStorage.write(
            MomentsSessionTokens(
                accessToken = session.accessToken,
                refreshToken = session.refreshToken,
            ),
        )
        database.momentsQueries.upsertMomentsAccount(
            learner_id = learnerId,
            account_id = session.accountId,
            display_name = session.displayName,
            auth_provider = existingProvider ?: session.authProvider.name,
            access_token = null,
            expires_at_utc_ms = session.expiresAtUtcMs,
            discover_enabled = if (session.discoverEnabled) 1L else 0L,
            age_gate_blocked = 0L,
            age_gate_blocked_at_utc_ms = null,
            updated_at_utc_ms = clock.utcMs,
        )
    }

    private fun enqueuePendingSend(
        cardId: String,
        payload: CreateMomentPayload,
        photo: SquarePhotoPayload,
        error: String,
    ): PendingMomentSend {
        val now = clock.utcMs
        val id = idGenerator.nextId()
        database.momentsQueries.insertPendingMomentOutbox(
            id = id,
            card_id = cardId,
            visibility = payload.visibility.name,
            card_origin = payload.cardOrigin.name,
            is_learner_edited = if (payload.isLearnerEdited) 1L else 0L,
            term = payload.term,
            sense = payload.sense,
            part_of_speech = payload.partOfSpeech.name,
            phonetic = payload.phonetic,
            topic = payload.topic,
            difficulty = payload.difficulty.name,
            target_language = payload.targetLanguage.isoCode,
            native_language = payload.nativeLanguage.isoCode,
            local_photo_uri = photo.localUri,
            content_type = photo.contentType,
            width_px = photo.widthPx.toLong(),
            height_px = photo.heightPx.toLong(),
            byte_size = photo.byteSize.toLong(),
            sha256 = photo.sha256,
            exif_stripped = if (photo.exifStripped) 1L else 0L,
            face_plate_blur_applied = if (photo.facePlateBlurApplied) 1L else 0L,
            recipient_account_ids_csv = payload.recipientAccountIds.joinToString(","),
            ttl = payload.ttl.wireValue,
            status = PendingMomentStatus.PENDING.name,
            last_error = error,
            created_at_utc_ms = now,
            updated_at_utc_ms = now,
        )
        return PendingMomentSend(
            id = id,
            cardId = cardId,
            visibility = payload.visibility,
            cardOrigin = payload.cardOrigin,
            isLearnerEdited = payload.isLearnerEdited,
            term = payload.term,
            sense = payload.sense,
            partOfSpeech = payload.partOfSpeech,
            phonetic = payload.phonetic,
            topic = payload.topic,
            difficulty = payload.difficulty,
            targetLanguage = payload.targetLanguage,
            nativeLanguage = payload.nativeLanguage,
            photo = photo,
            recipientAccountIds = payload.recipientAccountIds,
            ttl = payload.ttl,
            status = PendingMomentStatus.PENDING,
            lastError = error,
            createdAtUtcMs = now,
            updatedAtUtcMs = now,
        )
    }

    private fun mapTransportFailure(failure: MomentsTransportFailure): CoreError =
        when (failure) {
            MomentsTransportFailure.NetworkUnavailable ->
                CoreError.MomentsRequestFailed("NETWORK_UNAVAILABLE", "Network unavailable")
            is MomentsTransportFailure.AgeGateUnder16 -> CoreError.MomentsAgeGateLocked
            is MomentsTransportFailure.AccountSuspended ->
                CoreError.MomentsAccountSuspended(failure.message)
            is MomentsTransportFailure.AccountNotFound ->
                CoreError.MomentsAccountNotFound
            is MomentsTransportFailure.AccountAlreadyExists ->
                CoreError.MomentsAccountAlreadyExists
            is MomentsTransportFailure.RateLimited ->
                CoreError.MomentsRateLimited(failure.retryAfterSeconds)
            is MomentsTransportFailure.Unauthorized ->
                CoreError.MomentsUnauthorized(failure.message)
            is MomentsTransportFailure.CircleLimitReached ->
                CoreError.CircleLimitReached(MomentsAccountState.CIRCLE_LIMIT)
            is MomentsTransportFailure.ManualCardNotEligible ->
                CoreError.ManualCardNotEligibleForDiscover(failure.message)
            is MomentsTransportFailure.PublicPostingSuspended ->
                CoreError.MomentsRequestFailed("PUBLIC_POSTING_SUSPENDED", failure.message)
            is MomentsTransportFailure.DiscoverNotEnabled -> CoreError.DiscoverNotEnabled
            is MomentsTransportFailure.MomentGone ->
                CoreError.MomentsRequestFailed("MOMENT_GONE", failure.message)
            is MomentsTransportFailure.InvalidMedia ->
                CoreError.InvalidMomentInput(failure.message)
            is MomentsTransportFailure.ApiError ->
                CoreError.MomentsRequestFailed(failure.code, failure.message)
        }

    companion object {
        private const val OFFLINE_PENDING_NOTICE_VI = "Chưa có kết nối mạng."
        private const val MAX_DISPLAY_NAME_LENGTH = 50
        private val EMAIL_REGEX = Regex("""^[^\s@]+@[^\s@]+\.[^\s@]+$""")
    }
}

private fun Moments_account.toState(
    circleCount: Int,
    hasValidToken: Boolean,
): MomentsAccountState {
    val active = hasValidToken && age_gate_blocked == 0L && !account_id.isNullOrBlank()
    return MomentsAccountState(
        accountId = if (active) account_id else null,
        displayName = if (active) display_name else null,
        authProvider = if (active) auth_provider?.let { MomentAuthProvider.valueOf(it) } else null,
        discoverEnabled = if (active) discover_enabled != 0L else false,
        ageGateLockedUnder16 = age_gate_blocked != 0L,
        circleCount = if (active) circleCount else 0,
        circleLimit = MomentsAccountState.CIRCLE_LIMIT,
    )
}

private fun Circle_friends.toDomain(): CircleFriend =
    CircleFriend(
        friendshipId = friendship_id,
        accountId = friend_account_id,
        displayName = display_name,
        createdAtUtcMs = created_at_utc_ms,
    )

private fun Moments_cache.toDomain(): CachedMoment =
    CachedMoment(
        momentId = moment_id,
        senderAccountId = sender_account_id,
        senderDisplayName = sender_display_name,
        visibility = MomentVisibility.valueOf(visibility),
        term = term,
        sense = sense,
        partOfSpeech = PartOfSpeech.valueOf(part_of_speech),
        phonetic = phonetic,
        topic = topic,
        difficulty = Difficulty.valueOf(difficulty),
        targetLanguage = TargetLanguage.fromIsoCode(target_language),
        nativeLanguage = LanguageCode.fromIsoCode(native_language),
        photoUrl = photo_url,
        moderationStatus = MomentModerationStatus.valueOf(moderation_status),
        rejectionReason = rejection_reason,
        isOfficialSeed = is_official_seed != 0L,
        createdAtUtcMs = created_at_utc_ms,
        expiresAtUtcMs = expires_at_utc_ms,
        savedLocally = saved_locally != 0L,
    )

private fun Pending_moment_outbox.toDomain(): PendingMomentSend =
    PendingMomentSend(
        id = id,
        cardId = card_id,
        visibility = MomentVisibility.valueOf(visibility),
        cardOrigin = CardOrigin.valueOf(card_origin),
        isLearnerEdited = is_learner_edited != 0L,
        term = term,
        sense = sense,
        partOfSpeech = PartOfSpeech.valueOf(part_of_speech),
        phonetic = phonetic,
        topic = topic,
        difficulty = Difficulty.valueOf(difficulty),
        targetLanguage = TargetLanguage.fromIsoCode(target_language),
        nativeLanguage = LanguageCode.fromIsoCode(native_language),
        photo =
            SquarePhotoPayload(
                localUri = local_photo_uri,
                contentType = content_type,
                widthPx = width_px.toInt(),
                heightPx = height_px.toInt(),
                byteSize = byte_size.toInt(),
                sha256 = sha256,
                exifStripped = exif_stripped != 0L,
                facePlateBlurApplied = face_plate_blur_applied != 0L,
            ),
        recipientAccountIds =
            recipient_account_ids_csv
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() },
        ttl = DirectMomentTtl.fromWireValue(ttl),
        status = PendingMomentStatus.valueOf(status),
        lastError = last_error,
        createdAtUtcMs = created_at_utc_ms,
        updatedAtUtcMs = updated_at_utc_ms,
    )
