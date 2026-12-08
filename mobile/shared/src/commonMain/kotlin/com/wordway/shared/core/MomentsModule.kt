package com.wordway.shared.core

import com.wordway.shared.core.ask.SessionLock
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.DuplicateResolution
import com.wordway.shared.core.moments.CachedMoment
import com.wordway.shared.core.moments.CircleFriend
import com.wordway.shared.core.moments.DirectMomentTtl
import com.wordway.shared.core.moments.DiscoverMoment
import com.wordway.shared.core.moments.FriendInvite
import com.wordway.shared.core.moments.MomentAuthProvider
import com.wordway.shared.core.moments.MomentReportReason
import com.wordway.shared.core.moments.MomentsAccountState
import com.wordway.shared.core.moments.MomentsManager
import com.wordway.shared.core.moments.PendingMomentSend
import com.wordway.shared.core.moments.PushTokenPlatform
import com.wordway.shared.core.moments.SaveDiscoverMomentOutcome
import com.wordway.shared.core.moments.SaveMomentOutcome
import com.wordway.shared.core.moments.SeenMomentReason
import com.wordway.shared.core.moments.SendMomentOutcome
import com.wordway.shared.core.moments.SentMomentItem
import com.wordway.shared.core.moments.SquarePhotoPayload
import com.wordway.shared.core.moments.WidgetMomentSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Deep KMP domain module owning Moments accounts, symmetric Circle, Direct inbox/outbox,
 * Widget snapshot projection, and Discover feed behind an isolated [StateFlow] slice with
 * SKIE-exhaustive outcomes (eliminating every generic `CoreResult<T>` cast on Swift).
 */
class MomentsModule internal constructor(
    private val momentsManager: MomentsManager,
    private val activeTrack: () -> Track?,
    private val cardLookup: (String) -> Card?,
    private val invalidator: SliceInvalidator,
) {
    private val stateLock = SessionLock()
    private var latestInvite: FriendInvite? = null
    private var cachedSentMoments: List<SentMomentItem> = emptyList()
    private var missingTrackRequirement: MissingTrackRequirement? = null

    private val _state: MutableStateFlow<MomentsSlice>
    val state: StateFlow<MomentsSlice>
        get() = _state.asStateFlow()

    init {
        val initial = momentsManager.loadInitialSnapshot()
        _state =
            MutableStateFlow(
                MomentsSlice(
                    account = initial.account,
                    circleFriends = initial.circleFriends,
                    inboxMoments = initial.inboxMoments,
                    sentMoments = cachedSentMoments,
                    pendingSends = initial.pendingSends,
                    latestWidgetMoment = momentsManager.widgetMomentFrom(initial.inboxMoments),
                    latestInvite = latestInvite,
                    discoverFeed = momentsManager.currentDiscoverFeed(),
                    discoverExhaustedNoticeVi = momentsManager.currentDiscoverExhaustedNoticeVi(),
                    missingTrackRequirement = missingTrackRequirement,
                ),
            )
    }

    fun account(): MomentsAccountState {
        if (_state.value.account.isSignedIn && !momentsManager.hasStoredAccessToken()) {
            momentsManager.reconcileClearedStorageIfNeeded()
            handleSessionClearedInternal()
        }
        return _state.value.account
    }

    fun circleFriends(): List<CircleFriend> = _state.value.circleFriends

    fun inboxMoments(): List<CachedMoment> = _state.value.inboxMoments

    fun latestWidgetMoment(): WidgetMomentSnapshot? = _state.value.latestWidgetMoment

    fun pendingSends(): List<PendingMomentSend> = _state.value.pendingSends

    fun discoverFeed(): List<DiscoverMoment> = _state.value.discoverFeed

    fun dismissMissingTrackRequirement() {
        stateLock.withLock {
            if (missingTrackRequirement != null) {
                missingTrackRequirement = null
                _state.value = _state.value.copy(missingTrackRequirement = null)
            }
        }
    }

    suspend fun validateSignUpEligibility(
        displayName: String,
        dateOfBirth: String,
        ageAttested16Plus: Boolean,
    ): MomentsSignUpEligibilityOutcome {
        val outcome =
            momentsManager.validateSignUpEligibility(
                displayName = displayName,
                dateOfBirth = dateOfBirth,
                ageAttested16Plus = ageAttested16Plus,
            )
        if (outcome is MomentsSignUpEligibilityOutcome.LockedUnder16) {
            invalidator.invalidate(DomainChange.MOMENTS_ACCOUNT)
        }
        return outcome
    }

    suspend fun requestEmailOtp(email: String): EmailOtpChallengeOutcome =
        when (val result = momentsManager.requestEmailOtp(email)) {
            is CoreResult.Success ->
                EmailOtpChallengeOutcome.Sent(
                    challengeId = result.value.challengeId,
                    expiresAtUtcMs = result.value.expiresAtUtcMs,
                )
            is CoreResult.Failure ->
                when (val err = result.error) {
                    is CoreError.MomentsRateLimited ->
                        EmailOtpChallengeOutcome.RateLimited(retryAfterSeconds = err.retryAfterSeconds)
                    else -> EmailOtpChallengeOutcome.Failed(err)
                }
        }

    fun encodeEmailOtpToken(
        email: String,
        code: String,
        challengeId: String? = null,
    ): String =
        com.wordway.shared.core.moments.encodeEmailOtpToken(
            email = email,
            code = code,
            challengeId = challengeId,
        )

    suspend fun createAccount(
        provider: MomentAuthProvider,
        providerToken: String,
        displayName: String,
        dateOfBirth: String,
        ageAttested16Plus: Boolean,
        providerNonce: String? = null,
    ): MomentsAccountOutcome =
        when (
            val result =
                momentsManager.createMomentsAccount(
                    provider = provider,
                    providerToken = providerToken,
                    displayName = displayName,
                    dateOfBirth = dateOfBirth,
                    ageAttested16Plus = ageAttested16Plus,
                    providerNonce = providerNonce,
                )
        ) {
            is CoreResult.Success -> {
                invalidator.invalidate(DomainChange.MOMENTS_ACCOUNT)
                MomentsAccountOutcome.Connected(result.value)
            }
            is CoreResult.Failure -> {
                invalidator.invalidate(DomainChange.MOMENTS_ACCOUNT)
                mapAccountOutcomeFailure(result.error)
            }
        }

    suspend fun signInAccount(
        provider: MomentAuthProvider,
        providerToken: String,
        providerNonce: String? = null,
    ): MomentsAccountOutcome =
        when (
            val result =
                momentsManager.signInMomentsAccount(
                    provider = provider,
                    providerToken = providerToken,
                    providerNonce = providerNonce,
                )
        ) {
            is CoreResult.Success -> {
                invalidator.invalidate(DomainChange.MOMENTS_ACCOUNT)
                MomentsAccountOutcome.Connected(result.value)
            }
            is CoreResult.Failure -> mapAccountOutcomeFailure(result.error)
        }

    private fun mapAccountOutcomeFailure(error: CoreError): MomentsAccountOutcome =
        when (error) {
            CoreError.MomentsAccountNotFound -> MomentsAccountOutcome.AccountNotFound()
            CoreError.MomentsAccountAlreadyExists -> MomentsAccountOutcome.AccountAlreadyExists()
            CoreError.MomentsAgeGateLocked -> MomentsAccountOutcome.AgeGateUnder16()
            is CoreError.MomentsRateLimited ->
                MomentsAccountOutcome.RateLimited(retryAfterSeconds = error.retryAfterSeconds)
            is CoreError.MomentsUnauthorized -> MomentsAccountOutcome.Unauthorized()
            else -> MomentsAccountOutcome.Failed(error)
        }

    suspend fun signOut(): SignOutMomentsOutcome {
        val serverRevoked = momentsManager.signOutMomentsAccount()
        handleSessionClearedInternal()
        return SignOutMomentsOutcome.SignedOut(serverRevoked = serverRevoked)
    }

    suspend fun deleteAccount(): DeleteMomentsAccountOutcome =
        when (val result = momentsManager.deleteMomentsAccount()) {
            is CoreResult.Success -> {
                stateLock.withLock {
                    latestInvite = null
                    cachedSentMoments = emptyList()
                    missingTrackRequirement = null
                }
                invalidator.invalidate(
                    DomainChange.MOMENTS_ACCOUNT,
                    DomainChange.MOMENTS_CIRCLE,
                    DomainChange.MOMENTS_INBOX,
                    DomainChange.MOMENTS_OUTBOX,
                    DomainChange.MOMENTS_DISCOVER,
                    DomainChange.CARDS,
                )
                DeleteMomentsAccountOutcome.Deleted(result.value)
            }
            is CoreResult.Failure -> DeleteMomentsAccountOutcome.Failed(result.error)
        }

    suspend fun createFriendInvite(): FriendInviteOutcome =
        when (val result = momentsManager.createFriendInvite()) {
            is CoreResult.Success -> {
                stateLock.withLock {
                    latestInvite = result.value
                    _state.value = _state.value.copy(latestInvite = result.value)
                }
                FriendInviteOutcome.Created(result.value)
            }
            is CoreResult.Failure -> FriendInviteOutcome.Failed(result.error)
        }

    suspend fun acceptFriendInvite(inviteCode: String): CircleFriendOutcome =
        when (val result = momentsManager.acceptFriendInvite(inviteCode)) {
            is CoreResult.Success -> {
                invalidator.invalidate(DomainChange.MOMENTS_CIRCLE, DomainChange.MOMENTS_INBOX)
                CircleFriendOutcome.Added(result.value)
            }
            is CoreResult.Failure -> CircleFriendOutcome.Failed(result.error)
        }

    suspend fun syncCircleFriends(): CircleSyncOutcome =
        when (val result = momentsManager.syncCircleFriends()) {
            is CoreResult.Success -> {
                invalidator.invalidate(DomainChange.MOMENTS_CIRCLE, DomainChange.MOMENTS_INBOX)
                CircleSyncOutcome.Synced(result.value)
            }
            is CoreResult.Failure -> CircleSyncOutcome.Failed(result.error)
        }

    suspend fun removeCircleFriend(friendAccountId: String): MomentsActionOutcome =
        when (val result = momentsManager.removeCircleFriend(friendAccountId)) {
            is CoreResult.Success -> {
                invalidator.invalidate(DomainChange.MOMENTS_CIRCLE, DomainChange.MOMENTS_INBOX)
                MomentsActionOutcome.Succeeded
            }
            is CoreResult.Failure -> MomentsActionOutcome.Failed(result.error)
        }

    suspend fun sendDirectMoment(
        cardId: String,
        photo: SquarePhotoPayload,
        recipientAccountIds: List<String>,
        ttl: DirectMomentTtl = DirectMomentTtl.DAYS_7,
        isOffline: Boolean = false,
    ): DirectMomentSendOutcome {
        val track = activeTrack() ?: return DirectMomentSendOutcome.Failed(CoreError.NoActiveTrack)
        val targetCard = cardLookup(cardId) ?: return DirectMomentSendOutcome.Failed(CoreError.CardNotFound(cardId))
        return when (
            val result =
                momentsManager.sendDirectMoment(
                    card = targetCard,
                    track = track,
                    photo = photo,
                    recipientAccountIds = recipientAccountIds,
                    ttl = ttl,
                    isOffline = isOffline,
                )
        ) {
            is CoreResult.Success ->
                when (val outcome = result.value) {
                    is SendMomentOutcome.Sent -> {
                        invalidator.invalidate(DomainChange.MOMENTS_OUTBOX)
                        DirectMomentSendOutcome.Sent(outcome.moment)
                    }
                    is SendMomentOutcome.QueuedOffline -> {
                        invalidator.invalidate(DomainChange.MOMENTS_OUTBOX)
                        DirectMomentSendOutcome.QueuedOffline(outcome.pending)
                    }
                }
            is CoreResult.Failure -> DirectMomentSendOutcome.Failed(result.error)
        }
    }

    suspend fun retryPendingMoments(): RetryPendingMomentsOutcome =
        when (val result = momentsManager.retryPendingMoments()) {
            is CoreResult.Success -> {
                invalidator.invalidate(DomainChange.MOMENTS_OUTBOX)
                RetryPendingMomentsOutcome.Drained(result.value)
            }
            is CoreResult.Failure -> RetryPendingMomentsOutcome.Failed(result.error)
        }

    suspend fun refreshInbox(): MomentsInboxOutcome =
        when (val result = momentsManager.refreshMomentsInbox()) {
            is CoreResult.Success -> {
                invalidator.invalidate(DomainChange.MOMENTS_INBOX)
                MomentsInboxOutcome.Loaded(result.value)
            }
            is CoreResult.Failure -> MomentsInboxOutcome.Failed(result.error)
        }

    suspend fun listSentMoments(): SentMomentsOutcome =
        when (val result = momentsManager.listSentMoments()) {
            is CoreResult.Success -> {
                stateLock.withLock {
                    cachedSentMoments = result.value
                    _state.value = _state.value.copy(sentMoments = result.value)
                }
                SentMomentsOutcome.Loaded(result.value)
            }
            is CoreResult.Failure -> SentMomentsOutcome.Failed(result.error)
        }

    suspend fun updateMomentTtl(
        momentId: String,
        ttl: DirectMomentTtl,
    ): MomentTtlUpdateOutcome =
        when (val result = momentsManager.updateMomentTtl(momentId = momentId, ttl = ttl)) {
            is CoreResult.Success -> {
                invalidator.invalidate(DomainChange.MOMENTS_INBOX)
                MomentTtlUpdateOutcome.Updated(result.value)
            }
            is CoreResult.Failure -> MomentTtlUpdateOutcome.Failed(result.error)
        }

    suspend fun withdrawMoment(momentId: String): MomentsActionOutcome =
        when (val result = momentsManager.withdrawMoment(momentId)) {
            is CoreResult.Success -> {
                invalidator.invalidate(DomainChange.MOMENTS_INBOX)
                MomentsActionOutcome.Succeeded
            }
            is CoreResult.Failure -> MomentsActionOutcome.Failed(result.error)
        }

    suspend fun saveReceivedMomentAsCard(
        momentId: String,
        createMissingTrack: Boolean = false,
        defaultLevelForNewTrack: Level = Level.A1,
        resolution: DuplicateResolution = DuplicateResolution.PromptOnSenseMismatch,
    ): SaveReceivedMomentOutcome =
        when (
            val result =
                momentsManager.saveReceivedMomentAsCard(
                    momentId = momentId,
                    createMissingTrack = createMissingTrack,
                    defaultLevelForNewTrack = defaultLevelForNewTrack,
                    resolution = resolution,
                )
        ) {
            is CoreResult.Success ->
                when (val out = result.value) {
                    is SaveMomentOutcome.Saved -> {
                        stateLock.withLock {
                            missingTrackRequirement = null
                        }
                        invalidator.invalidate(
                            DomainChange.MOMENTS_INBOX,
                            DomainChange.CARDS,
                            DomainChange.STREAK,
                        )
                        SaveReceivedMomentOutcome.Saved(out.card, out.trackCreated)
                    }
                    is SaveMomentOutcome.DuplicateFound -> {
                        stateLock.withLock {
                            missingTrackRequirement = null
                            _state.value = _state.value.copy(missingTrackRequirement = null)
                        }
                        SaveReceivedMomentOutcome.DuplicateFound(out.existingCardId, out.momentId)
                    }
                    is SaveMomentOutcome.TrackRequired -> {
                        val req = MissingTrackRequirement(out.momentId, out.targetLanguage)
                        stateLock.withLock {
                            missingTrackRequirement = req
                            _state.value = _state.value.copy(missingTrackRequirement = req)
                        }
                        SaveReceivedMomentOutcome.TrackRequired(out.momentId, out.targetLanguage)
                    }
                }
            is CoreResult.Failure -> SaveReceivedMomentOutcome.Failed(result.error)
        }

    suspend fun reportMoment(
        momentId: String,
        reason: MomentReportReason,
        details: String? = null,
    ): MomentReportOutcome =
        when (val result = momentsManager.reportMoment(momentId = momentId, reason = reason, details = details)) {
            is CoreResult.Success -> {
                invalidator.invalidate(DomainChange.MOMENTS_INBOX)
                MomentReportOutcome.Reported(result.value)
            }
            is CoreResult.Failure -> MomentReportOutcome.Failed(result.error)
        }

    suspend fun blockSender(
        senderAccountId: String,
        senderDisplayName: String? = null,
    ): BlockSenderActionOutcome =
        when (
            val result =
                momentsManager.blockSender(
                    senderAccountId = senderAccountId,
                    senderDisplayName = senderDisplayName,
                )
        ) {
            is CoreResult.Success -> {
                invalidator.invalidate(
                    DomainChange.MOMENTS_CIRCLE,
                    DomainChange.MOMENTS_INBOX,
                    DomainChange.CARDS,
                )
                BlockSenderActionOutcome.Blocked(result.value)
            }
            is CoreResult.Failure -> BlockSenderActionOutcome.Failed(result.error)
        }

    suspend fun registerPushToken(
        platform: PushTokenPlatform,
        token: String,
    ): MomentsActionOutcome =
        when (val result = momentsManager.registerPushToken(platform = platform, token = token)) {
            is CoreResult.Success -> MomentsActionOutcome.Succeeded
            is CoreResult.Failure -> MomentsActionOutcome.Failed(result.error)
        }

    suspend fun setDiscoverEnabled(enabled: Boolean): DiscoverToggleOutcome =
        when (val result = momentsManager.setDiscoverEnabled(enabled)) {
            is CoreResult.Success -> {
                invalidator.invalidate(DomainChange.MOMENTS_ACCOUNT, DomainChange.MOMENTS_DISCOVER)
                DiscoverToggleOutcome.Updated(result.value)
            }
            is CoreResult.Failure -> DiscoverToggleOutcome.Failed(result.error)
        }

    suspend fun publishPublicMoment(
        cardId: String,
        photo: SquarePhotoPayload,
    ): PublishPublicMomentOutcome {
        val track = activeTrack() ?: return PublishPublicMomentOutcome.Failed(CoreError.NoActiveTrack)
        val targetCard = cardLookup(cardId) ?: return PublishPublicMomentOutcome.Failed(CoreError.CardNotFound(cardId))
        return when (
            val result =
                momentsManager.publishPublicMoment(
                    card = targetCard,
                    track = track,
                    photo = photo,
                )
        ) {
            is CoreResult.Success -> {
                invalidator.invalidate(DomainChange.MOMENTS_DISCOVER)
                PublishPublicMomentOutcome.Published(result.value)
            }
            is CoreResult.Failure -> PublishPublicMomentOutcome.Failed(result.error)
        }
    }

    suspend fun refreshDiscoverFeed(
        cursor: String? = null,
        limit: Int = 50,
    ): DiscoverFeedOutcome =
        when (val result = momentsManager.refreshDiscoverFeed(cursor = cursor, limit = limit)) {
            is CoreResult.Success -> {
                invalidator.invalidate(DomainChange.MOMENTS_DISCOVER)
                DiscoverFeedOutcome.Loaded(result.value)
            }
            is CoreResult.Failure -> DiscoverFeedOutcome.Failed(result.error)
        }

    fun markDiscoverMomentSeen(
        momentId: String,
        reason: SeenMomentReason = SeenMomentReason.VIEWED,
    ) {
        momentsManager.markDiscoverMomentSeen(momentId = momentId, reason = reason)
        invalidator.invalidate(DomainChange.MOMENTS_DISCOVER)
    }

    suspend fun saveDiscoverMomentAsCard(
        momentId: String,
        resolution: DuplicateResolution = DuplicateResolution.PromptOnSenseMismatch,
    ): SaveDiscoverActionOutcome =
        when (
            val result =
                momentsManager.saveDiscoverMomentAsCard(
                    momentId = momentId,
                    resolution = resolution,
                )
        ) {
            is CoreResult.Success ->
                when (val out = result.value) {
                    is SaveDiscoverMomentOutcome.Saved -> {
                        invalidator.invalidate(
                            DomainChange.MOMENTS_DISCOVER,
                            DomainChange.CARDS,
                            DomainChange.STREAK,
                        )
                        SaveDiscoverActionOutcome.Saved(out.card)
                    }
                    is SaveDiscoverMomentOutcome.DuplicateFound -> {
                        invalidator.invalidate(DomainChange.MOMENTS_DISCOVER)
                        SaveDiscoverActionOutcome.DuplicateFound(out.existingCardId, out.momentId)
                    }
                    is SaveDiscoverMomentOutcome.MomentGone -> {
                        invalidator.invalidate(DomainChange.MOMENTS_DISCOVER)
                        SaveDiscoverActionOutcome.MomentGone(out.momentId, out.noticeVi)
                    }
                }
            is CoreResult.Failure -> SaveDiscoverActionOutcome.Failed(result.error)
        }

    suspend fun reportDiscoverMoment(
        momentId: String,
        reason: MomentReportReason,
        details: String? = null,
    ): MomentReportOutcome =
        when (
            val result =
                momentsManager.reportDiscoverMoment(
                    momentId = momentId,
                    reason = reason,
                    details = details,
                )
        ) {
            is CoreResult.Success -> {
                invalidator.invalidate(DomainChange.MOMENTS_DISCOVER)
                MomentReportOutcome.Reported(result.value)
            }
            is CoreResult.Failure -> MomentReportOutcome.Failed(result.error)
        }

    internal fun handleSessionClearedInternal() {
        stateLock.withLock {
            latestInvite = null
            cachedSentMoments = emptyList()
            missingTrackRequirement = null
        }
        invalidator.invalidate(
            DomainChange.MOMENTS_ACCOUNT,
            DomainChange.MOMENTS_CIRCLE,
            DomainChange.MOMENTS_INBOX,
            DomainChange.MOMENTS_OUTBOX,
            DomainChange.MOMENTS_DISCOVER,
        )
    }

    internal fun refresh(changes: Set<DomainChange>) {
        val current = _state.value
        val nextFriends =
            if (DomainChange.MOMENTS_CIRCLE in changes) {
                momentsManager.circleFriends()
            } else {
                current.circleFriends
            }
        val nextAccount =
            if (DomainChange.MOMENTS_ACCOUNT in changes) {
                momentsManager.currentAccountState(circleCount = nextFriends.size)
            } else if (nextFriends.size != current.account.circleCount) {
                current.account.copy(circleCount = nextFriends.size)
            } else {
                current.account
            }
        val nextInbox =
            if (DomainChange.MOMENTS_INBOX in changes || DomainChange.MOMENTS_CIRCLE in changes) {
                momentsManager.cachedInboxMoments()
            } else {
                current.inboxMoments
            }
        val nextWidget =
            if (DomainChange.MOMENTS_INBOX in changes || DomainChange.MOMENTS_CIRCLE in changes) {
                momentsManager.widgetMomentFrom(nextInbox)
            } else {
                current.latestWidgetMoment
            }
        val nextOutbox =
            if (DomainChange.MOMENTS_OUTBOX in changes) {
                momentsManager.pendingMomentSends()
            } else {
                current.pendingSends
            }
        val nextDiscover =
            if (DomainChange.MOMENTS_DISCOVER in changes) {
                momentsManager.currentDiscoverFeed()
            } else {
                current.discoverFeed
            }
        val nextExhausted =
            if (DomainChange.MOMENTS_DISCOVER in changes) {
                momentsManager.currentDiscoverExhaustedNoticeVi()
            } else {
                current.discoverExhaustedNoticeVi
            }

        stateLock.withLock {
            val latest = _state.value
            val updated =
                MomentsSlice(
                    account = nextAccount,
                    circleFriends = nextFriends,
                    inboxMoments = nextInbox,
                    sentMoments = cachedSentMoments,
                    pendingSends = nextOutbox,
                    latestWidgetMoment = nextWidget,
                    latestInvite = latestInvite,
                    discoverFeed = nextDiscover,
                    discoverExhaustedNoticeVi = nextExhausted,
                    missingTrackRequirement = missingTrackRequirement,
                )
            if (updated != latest) {
                _state.value = updated
            }
        }
    }
}
