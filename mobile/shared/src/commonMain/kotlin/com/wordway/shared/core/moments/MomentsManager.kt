package com.wordway.shared.core.moments

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.Clock
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.IdGenerator
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.Level
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.Track
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.CardCompleteness
import com.wordway.shared.core.cards.CardManager
import com.wordway.shared.core.cards.CardOrigin
import com.wordway.shared.core.cards.DuplicateResolution
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.db.Circle_friends
import com.wordway.shared.db.Moments_account
import com.wordway.shared.db.Moments_cache
import com.wordway.shared.db.Pending_moment_outbox
import com.wordway.shared.db.WordwayDatabase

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
    private val cardManager: CardManager,
    private val allTracks: () -> List<Track>,
    private val createTrackForLanguage: (TargetLanguage, Level) -> CoreResult<Track>,
    private val refreshState: () -> Unit,
) {
    fun currentAccountState(): MomentsAccountState {
        val row = database.momentsQueries.selectMomentsAccount(learnerId).executeAsOneOrNull()
        val friendsCount =
            database.momentsQueries
                .selectAllCircleFriends()
                .executeAsList()
                .size
        return row?.toState(friendsCount) ?: MomentsAccountState(circleCount = friendsCount)
    }

    fun circleFriends(): List<CircleFriend> =
        database.momentsQueries
            .selectAllCircleFriends()
            .executeAsList()
            .map { it.toDomain() }

    fun cachedInboxMoments(): List<CachedMoment> {
        val now = clock.utcMs
        val friendIds = circleFriends().map { it.accountId }.toSet()
        val blockedIds = blockedAccountIds()
        return database.momentsQueries
            .selectAllCachedMoments()
            .executeAsList()
            .map { it.toDomain() }
            .filter { moment ->
                moment.visibility == MomentVisibility.DIRECT &&
                    moment.moderationStatus == MomentModerationStatus.APPROVED &&
                    (moment.expiresAtUtcMs == null || moment.expiresAtUtcMs > now) &&
                    moment.senderAccountId != null &&
                    moment.senderAccountId in friendIds &&
                    moment.senderAccountId !in blockedIds
            }
    }

    /**
     * Returns the latest valid Moment from a Circle friend for Android AppWidget / iOS WidgetKit (F-74, EC-39).
     * Non-friends and blocked senders can NEVER surface here.
     */
    fun latestWidgetMoment(): WidgetMomentSnapshot? {
        val latest = cachedInboxMoments().firstOrNull() ?: return null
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
        val row = database.momentsQueries.selectMomentsAccount(learnerId).executeAsOneOrNull()
        if (row?.age_gate_blocked == 1L) {
            return CoreResult.Failure(CoreError.MomentsAgeGateLocked)
        }
        val token = row?.access_token?.takeIf { it.isNotBlank() }
        return if (token != null) {
            CoreResult.Success(token)
        } else {
            CoreResult.Failure(CoreError.MomentsAccountRequired)
        }
    }

    private fun requireTransport(): CoreResult<MomentsTransport> =
        transport?.let { CoreResult.Success(it) }
            ?: CoreResult.Failure(CoreError.MomentsTransportNotConfigured)

    suspend fun createMomentsAccount(
        provider: MomentAuthProvider,
        providerToken: String,
        displayName: String,
        dateOfBirth: String,
        ageAttested16Plus: Boolean,
    ): CoreResult<MomentsAccountState> {
        val existingRow = database.momentsQueries.selectMomentsAccount(learnerId).executeAsOneOrNull()
        if (existingRow?.age_gate_blocked == 1L) {
            return CoreResult.Failure(CoreError.MomentsAgeGateLocked)
        }
        val ageYears =
            MomentsAgeCalculator.completedAgeYearsUtc(dateOfBirth, clock.utcMs)
                ?: return CoreResult.Failure(
                    CoreError.InvalidMomentInput("dateOfBirth must be a valid past YYYY-MM-DD date"),
                )
        if (ageYears < MomentsAccountState.MINIMUM_AGE_YEARS || !ageAttested16Plus) {
            lockDeviceUnder16()
            refreshState()
            return CoreResult.Failure(CoreError.MomentsAgeGateLocked)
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
                    displayName = displayName,
                    dateOfBirth = dateOfBirth,
                    ageAttested16Plus = ageAttested16Plus,
                )
        ) {
            is MomentsTransportResult.Failure -> {
                if (res.failure is MomentsTransportFailure.AgeGateUnder16) {
                    lockDeviceUnder16()
                    refreshState()
                }
                CoreResult.Failure(mapTransportFailure(res.failure))
            }
            is MomentsTransportResult.Success -> {
                persistSession(res.value)
                refreshState()
                CoreResult.Success(currentAccountState())
            }
        }
    }

    suspend fun signInMomentsAccount(
        provider: MomentAuthProvider,
        providerToken: String,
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
        return when (val res = net.createSession(provider, providerToken)) {
            is MomentsTransportResult.Failure -> CoreResult.Failure(mapTransportFailure(res.failure))
            is MomentsTransportResult.Success -> {
                persistSession(res.value)
                refreshState()
                CoreResult.Success(currentAccountState())
            }
        }
    }

    suspend fun deleteMomentsAccount(): CoreResult<Int> {
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }
        val token =
            when (val tok = requireAccessToken()) {
                is CoreResult.Success -> tok.value
                is CoreResult.Failure -> return tok
            }
        return when (val res = net.deleteAccount(token)) {
            is MomentsTransportResult.Failure -> CoreResult.Failure(mapTransportFailure(res.failure))
            is MomentsTransportResult.Success -> {
                database.transaction {
                    database.momentsQueries.upsertMomentsAccount(
                        learner_id = learnerId,
                        account_id = null,
                        display_name = null,
                        auth_provider = null,
                        access_token = null,
                        refresh_token = null,
                        expires_at_utc_ms = null,
                        discover_enabled = 0L,
                        age_gate_blocked = 0L,
                        age_gate_blocked_at_utc_ms = null,
                        updated_at_utc_ms = clock.utcMs,
                    )
                    database.momentsQueries.deleteAllCircleFriends()
                    database.momentsQueries.deleteAllCachedMoments()
                    database.momentsQueries.deleteAllPendingMoments()
                }
                refreshState()
                CoreResult.Success(res.value)
            }
        }
    }

    suspend fun createFriendInvite(): CoreResult<FriendInvite> {
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }
        val token =
            when (val tok = requireAccessToken()) {
                is CoreResult.Success -> tok.value
                is CoreResult.Failure -> return tok
            }
        return when (val res = net.createFriendInvite(token)) {
            is MomentsTransportResult.Failure -> CoreResult.Failure(mapTransportFailure(res.failure))
            is MomentsTransportResult.Success -> CoreResult.Success(res.value)
        }
    }

    suspend fun acceptFriendInvite(inviteCode: String): CoreResult<CircleFriend> {
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }
        val token =
            when (val tok = requireAccessToken()) {
                is CoreResult.Success -> tok.value
                is CoreResult.Failure -> return tok
            }
        return when (val res = net.acceptFriendInvite(token, inviteCode)) {
            is MomentsTransportResult.Failure -> CoreResult.Failure(mapTransportFailure(res.failure))
            is MomentsTransportResult.Success -> {
                val friend = res.value
                database.momentsQueries.upsertCircleFriend(
                    friend_account_id = friend.accountId,
                    friendship_id = friend.friendshipId,
                    display_name = friend.displayName,
                    created_at_utc_ms = friend.createdAtUtcMs,
                )
                refreshState()
                CoreResult.Success(friend)
            }
        }
    }

    suspend fun syncCircleFriends(): CoreResult<List<CircleFriend>> {
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }
        val token =
            when (val tok = requireAccessToken()) {
                is CoreResult.Success -> tok.value
                is CoreResult.Failure -> return tok
            }
        return when (val res = net.listFriends(token)) {
            is MomentsTransportResult.Failure -> CoreResult.Failure(mapTransportFailure(res.failure))
            is MomentsTransportResult.Success -> {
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
                refreshState()
                CoreResult.Success(circleFriends())
            }
        }
    }

    suspend fun removeCircleFriend(friendAccountId: String): CoreResult<Unit> {
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }
        val token =
            when (val tok = requireAccessToken()) {
                is CoreResult.Success -> tok.value
                is CoreResult.Failure -> return tok
            }
        return when (val res = net.removeFriend(token, friendAccountId)) {
            is MomentsTransportResult.Failure -> CoreResult.Failure(mapTransportFailure(res.failure))
            is MomentsTransportResult.Success -> {
                database.transaction {
                    database.momentsQueries.deleteCircleFriendById(friendAccountId)
                    database.momentsQueries.deleteCachedMomentsBySender(friendAccountId)
                }
                refreshState()
                CoreResult.Success(Unit)
            }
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

        val token =
            when (val tok = requireAccessToken()) {
                is CoreResult.Success -> tok.value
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
            val queued = enqueuePendingSend(cardId = card.id, payload = payload, photo = photo, error = "Offline")
            refreshState()
            return CoreResult.Success(SendMomentOutcome.QueuedOffline(queued))
        }

        val uploadRes = net.requestMediaUpload(token, photo)
        val ticket =
            when (uploadRes) {
                is MomentsTransportResult.Success -> uploadRes.value
                is MomentsTransportResult.Failure -> {
                    if (uploadRes.failure is MomentsTransportFailure.NetworkUnavailable) {
                        val queued =
                            enqueuePendingSend(
                                cardId = card.id,
                                payload = payload,
                                photo = photo,
                                error = "Network unavailable",
                            )
                        refreshState()
                        return CoreResult.Success(SendMomentOutcome.QueuedOffline(queued))
                    }
                    return CoreResult.Failure(mapTransportFailure(uploadRes.failure))
                }
            }

        return when (val createRes = net.createMoment(token, payload.copy(mediaKey = ticket.mediaKey))) {
            is MomentsTransportResult.Success -> {
                refreshState()
                CoreResult.Success(SendMomentOutcome.Sent(createRes.value))
            }
            is MomentsTransportResult.Failure -> {
                if (createRes.failure is MomentsTransportFailure.NetworkUnavailable) {
                    val queued =
                        enqueuePendingSend(
                            cardId = card.id,
                            payload = payload,
                            photo = photo,
                            error = "Network unavailable",
                        )
                    refreshState()
                    return CoreResult.Success(SendMomentOutcome.QueuedOffline(queued))
                }
                CoreResult.Failure(mapTransportFailure(createRes.failure))
            }
        }
    }

    /** Retries offline-queued Moment sends when network recovers (EC-36). */
    suspend fun retryPendingMoments(): CoreResult<DrainPendingMomentsResult> {
        val token =
            when (val tok = requireAccessToken()) {
                is CoreResult.Success -> tok.value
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
            val uploadRes = net.requestMediaUpload(token, item.photo)
            val ticket =
                when (uploadRes) {
                    is MomentsTransportResult.Success -> uploadRes.value
                    is MomentsTransportResult.Failure -> {
                        failedCount += 1
                        database.momentsQueries.updatePendingMomentStatus(
                            status = PendingMomentStatus.FAILED.name,
                            last_error = uploadRes.failure.toString(),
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
            when (val sendRes = net.createMoment(token, payload)) {
                is MomentsTransportResult.Success -> {
                    database.momentsQueries.deletePendingMomentById(item.id)
                    sentCount += 1
                }
                is MomentsTransportResult.Failure -> {
                    failedCount += 1
                    database.momentsQueries.updatePendingMomentStatus(
                        status = PendingMomentStatus.FAILED.name,
                        last_error = sendRes.failure.toString(),
                        updated_at_utc_ms = clock.utcMs,
                        id = item.id,
                    )
                }
            }
        }
        refreshState()
        return CoreResult.Success(
            DrainPendingMomentsResult(
                sentCount = sentCount,
                failedCount = failedCount,
                remainingCount = pendingMomentSends().size,
            ),
        )
    }

    suspend fun refreshMomentsInbox(): CoreResult<List<CachedMoment>> {
        val token =
            when (val tok = requireAccessToken()) {
                is CoreResult.Success -> tok.value
                is CoreResult.Failure -> return tok
            }
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }
        // Sync symmetric Circle first so non-friends never enter moments_cache / home-screen widgets (EC-39)
        val friendsRes = net.listFriends(token)
        if (friendsRes is MomentsTransportResult.Success) {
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
        return when (val inboxRes = net.listInboxMoments(token)) {
            is MomentsTransportResult.Failure -> CoreResult.Failure(mapTransportFailure(inboxRes.failure))
            is MomentsTransportResult.Success -> {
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
                refreshState()
                CoreResult.Success(cachedInboxMoments())
            }
        }
    }

    suspend fun listSentMoments(): CoreResult<List<SentMomentItem>> {
        val token =
            when (val tok = requireAccessToken()) {
                is CoreResult.Success -> tok.value
                is CoreResult.Failure -> return tok
            }
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }
        return when (val res = net.listSentMoments(token)) {
            is MomentsTransportResult.Failure -> CoreResult.Failure(mapTransportFailure(res.failure))
            is MomentsTransportResult.Success -> CoreResult.Success(res.value)
        }
    }

    suspend fun updateMomentTtl(
        momentId: String,
        ttl: DirectMomentTtl,
    ): CoreResult<CachedMoment> {
        val token =
            when (val tok = requireAccessToken()) {
                is CoreResult.Success -> tok.value
                is CoreResult.Failure -> return tok
            }
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }
        return when (val res = net.updateMomentTtl(token, momentId, ttl)) {
            is MomentsTransportResult.Failure -> CoreResult.Failure(mapTransportFailure(res.failure))
            is MomentsTransportResult.Success -> CoreResult.Success(res.value)
        }
    }

    suspend fun withdrawMoment(momentId: String): CoreResult<Unit> {
        val token =
            when (val tok = requireAccessToken()) {
                is CoreResult.Success -> tok.value
                is CoreResult.Failure -> return tok
            }
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }
        return when (val res = net.withdrawMoment(token, momentId)) {
            is MomentsTransportResult.Failure -> CoreResult.Failure(mapTransportFailure(res.failure))
            is MomentsTransportResult.Success -> {
                refreshState()
                CoreResult.Success(Unit)
            }
        }
    }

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

        val candidate =
            CardCandidate(
                term = cached.term,
                canonicalTerm = cached.term,
                partOfSpeech = cached.partOfSpeech,
                sense = cached.sense,
                phonetic = cached.phonetic,
                example = CardExample(target = cached.term, native = cached.sense),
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
                        refreshState()
                        CoreResult.Success(SaveMomentOutcome.Saved(outcome.card, trackCreated))
                    }
                    is SaveCardOutcome.AutoMerged -> {
                        markSavedAndNotifyServer(momentId)
                        refreshState()
                        CoreResult.Success(SaveMomentOutcome.Saved(outcome.card, trackCreated))
                    }
                    is SaveCardOutcome.MergedIntoExisting -> {
                        markSavedAndNotifyServer(momentId)
                        refreshState()
                        CoreResult.Success(SaveMomentOutcome.Saved(outcome.card, trackCreated))
                    }
                }
        }
    }

    private suspend fun markSavedAndNotifyServer(momentId: String) {
        database.momentsQueries.markCachedMomentSaved(momentId)
        val tokenResult = requireAccessToken()
        if (transport != null && tokenResult is CoreResult.Success) {
            // Best-effort save notification; independent local Card persists even if offline or MOMENT_GONE
            transport.recordMomentSave(tokenResult.value, momentId)
        }
    }

    suspend fun reportMoment(
        momentId: String,
        reason: MomentReportReason,
        details: String? = null,
    ): CoreResult<String> {
        val token =
            when (val tok = requireAccessToken()) {
                is CoreResult.Success -> tok.value
                is CoreResult.Failure -> return tok
            }
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }
        return when (val res = net.createReport(token, "MOMENT", momentId, reason, details)) {
            is MomentsTransportResult.Failure -> CoreResult.Failure(mapTransportFailure(res.failure))
            is MomentsTransportResult.Success -> CoreResult.Success(res.value)
        }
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
        val tokenResult = requireAccessToken()
        if (transport != null && tokenResult is CoreResult.Success) {
            when (val res = transport.blockAccount(tokenResult.value, normalizedId)) {
                is MomentsTransportResult.Success -> {
                    friendshipSevered = friendshipSevered || res.value
                }
                is MomentsTransportResult.Failure -> {
                    if (res.failure !is MomentsTransportFailure.NetworkUnavailable) {
                        return CoreResult.Failure(mapTransportFailure(res.failure))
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

        refreshState()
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
        val accessToken =
            when (val tok = requireAccessToken()) {
                is CoreResult.Success -> tok.value
                is CoreResult.Failure -> return tok
            }
        val net =
            when (val t = requireTransport()) {
                is CoreResult.Success -> t.value
                is CoreResult.Failure -> return t
            }
        return when (val res = net.registerPushToken(accessToken, platform, token.trim())) {
            is MomentsTransportResult.Failure -> CoreResult.Failure(mapTransportFailure(res.failure))
            is MomentsTransportResult.Success -> CoreResult.Success(Unit)
        }
    }

    private fun lockDeviceUnder16() {
        val now = clock.utcMs
        database.momentsQueries.upsertMomentsAccount(
            learner_id = learnerId,
            account_id = null,
            display_name = null,
            auth_provider = null,
            access_token = null,
            refresh_token = null,
            expires_at_utc_ms = null,
            discover_enabled = 0L,
            age_gate_blocked = 1L,
            age_gate_blocked_at_utc_ms = now,
            updated_at_utc_ms = now,
        )
    }

    private fun persistSession(session: MomentsSessionPayload) {
        database.momentsQueries.upsertMomentsAccount(
            learner_id = learnerId,
            account_id = session.accountId,
            display_name = session.displayName,
            auth_provider = session.authProvider.name,
            access_token = session.accessToken,
            refresh_token = session.refreshToken,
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
            is MomentsTransportFailure.CircleLimitReached ->
                CoreError.CircleLimitReached(MomentsAccountState.CIRCLE_LIMIT)
            is MomentsTransportFailure.ManualCardNotEligible ->
                CoreError.MomentsRequestFailed("MANUAL_CARD_NOT_ELIGIBLE_FOR_DISCOVER", failure.message)
            is MomentsTransportFailure.PublicPostingSuspended ->
                CoreError.MomentsRequestFailed("PUBLIC_POSTING_SUSPENDED", failure.message)
            is MomentsTransportFailure.MomentGone ->
                CoreError.MomentsRequestFailed("MOMENT_GONE", failure.message)
            is MomentsTransportFailure.InvalidMedia ->
                CoreError.InvalidMomentInput(failure.message)
            is MomentsTransportFailure.ApiError ->
                CoreError.MomentsRequestFailed(failure.code, failure.message)
        }
}

private fun Moments_account.toState(circleCount: Int): MomentsAccountState =
    MomentsAccountState(
        accountId = account_id,
        displayName = display_name,
        authProvider = auth_provider?.let { MomentAuthProvider.valueOf(it) },
        discoverEnabled = discover_enabled != 0L,
        ageGateLockedUnder16 = age_gate_blocked != 0L,
        circleCount = circleCount,
        circleLimit = MomentsAccountState.CIRCLE_LIMIT,
    )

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
