package com.wordway.shared.core.cards

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.Mastery
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.Clock
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.IdGenerator
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.Track
import com.wordway.shared.core.demo.StarterCardCatalog
import com.wordway.shared.core.progress.XpProgress
import com.wordway.shared.core.streak.LearningActivityType
import com.wordway.shared.core.streak.StreakEngine
import com.wordway.shared.core.streak.StreakTracker
import com.wordway.shared.db.Card_photos
import com.wordway.shared.db.Cards
import com.wordway.shared.db.Topics
import com.wordway.shared.db.Trips
import com.wordway.shared.db.WordwayDatabase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal class CardManager(
    private val database: WordwayDatabase,
    private val learnerId: String,
    private val clock: Clock,
    private val idGenerator: IdGenerator,
    private val streakTracker: StreakTracker,
) {
    private val exampleJson =
        Json {
            ignoreUnknownKeys = false
            encodeDefaults = false
        }

    fun seedStarterCardsIfTrackEmpty(
        trackId: String,
        targetLanguage: TargetLanguage,
    ): Int {
        val todayLocalDay = LocalDateCodec.localDateString(clock)
        val existingCount =
            database.cardsQueries
                .selectTrackCardSummary(
                    trackId = trackId,
                    todayLocalDay = todayLocalDay,
                ).executeAsOne()
                .total_count
        if (existingCount > 0L) return 0

        val starterCards = StarterCardCatalog.cardsFor(targetLanguage)
        if (starterCards.isEmpty()) return 0

        val now = clock.utcMs
        val initialSchedule = CardSchedule.initial(todayLocalDay)
        var seededCount = 0
        database.transaction {
            for (candidate in starterCards) {
                val canonicalTerm =
                    TermNormalizer.normalizeCanonicalTerm(candidate.canonicalTerm, targetLanguage)
                if (canonicalTerm.isEmpty()) continue
                val resolvedTopicId =
                    candidate.topic
                        .trim()
                        .takeIf { it.isNotEmpty() }
                        ?.let { ensureTopicId(it) }
                database.cardsQueries.insertCard(
                    id = idGenerator.nextId(),
                    track_id = trackId,
                    term = candidate.term.trim(),
                    canonical_term = canonicalTerm,
                    part_of_speech = candidate.partOfSpeech.name,
                    sense = candidate.sense.trim(),
                    phonetic = candidate.phonetic.trim().takeIf { it.isNotEmpty() },
                    example = encodeExample(candidate.example),
                    topic_id = resolvedTopicId,
                    trip_id = null,
                    difficulty = candidate.difficulty.name,
                    completeness = CardCompleteness.COMPLETE.name,
                    origin = CardOrigin.AI.name,
                    is_learner_edited = 0L,
                    source_sender = null,
                    stability = initialSchedule.stability,
                    difficulty_fsrs = initialSchedule.difficultyFsrs,
                    interval_days = initialSchedule.intervalDays.toLong(),
                    due_local_day = initialSchedule.dueLocalDay,
                    last_review_local_day = initialSchedule.lastReviewLocalDay,
                    last_interval_advanced_local_day = initialSchedule.lastIntervalAdvancedLocalDay,
                    total_recalls = initialSchedule.totalRecalls.toLong(),
                    has_non_pronunciation_pass = 0L,
                    mastery = initialSchedule.mastery.name,
                    created_at_utc_ms = now,
                    updated_at_utc_ms = now,
                )
                seededCount += 1
            }
        }
        return seededCount
    }

    fun saveCardCandidate(
        activeTrack: Track?,
        candidate: CardCandidate,
        photoUri: String?,
        tripId: String?,
        origin: CardOrigin,
        sourceSender: String?,
        resolution: DuplicateResolution,
    ): CoreResult<SaveCardOutcome> {
        val track = activeTrack ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        if (candidate.targetLanguage != track.targetLanguage) {
            return CoreResult.Failure(
                CoreError.TrackLanguageMismatch(
                    activeTrackLanguage = track.targetLanguage,
                    candidateLanguage = candidate.targetLanguage,
                ),
            )
        }
        val normalizedPhotoUri =
            when (val uriRes = validateOptionalPhotoUri(photoUri)) {
                is CoreResult.Success -> uriRes.value
                is CoreResult.Failure -> return uriRes
            }
        val resolvedTripId =
            when (val tripRes = resolveTripIdForSave(track.id, tripId)) {
                is CoreResult.Success -> tripRes.value
                is CoreResult.Failure -> return tripRes
            }

        val canonicalTerm = TermNormalizer.normalizeCanonicalTerm(candidate.canonicalTerm, track.targetLanguage)
        if (canonicalTerm.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidCardInput("canonical_term must not be blank"))
        }

        return saveCompleteCardWithDeduplication(
            trackId = track.id,
            term = candidate.term.trim(),
            canonicalTerm = canonicalTerm,
            partOfSpeech = candidate.partOfSpeech,
            sense = candidate.sense.trim(),
            phonetic = candidate.phonetic.trim(),
            example = candidate.example,
            topicName = candidate.topic,
            tripId = resolvedTripId,
            difficulty = candidate.difficulty,
            origin = origin,
            sourceSender = sourceSender?.trim()?.takeIf { it.isNotEmpty() },
            photoUri = normalizedPhotoUri,
            resolution = resolution,
        )
    }

    fun evaluateAutoSave(
        activeTrack: Track?,
        autoSaveEnabled: Boolean,
        candidates: List<CardCandidate>,
        photoUri: String?,
        tripId: String?,
    ): CoreResult<AutoSaveOutcome> {
        val track = activeTrack ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        if (!autoSaveEnabled) {
            return CoreResult.Success(
                AutoSaveOutcome.ManualConfirmationRequired(
                    candidates = candidates,
                    reason = AutoSaveSkipReason.AUTO_SAVE_DISABLED,
                ),
            )
        }
        if (candidates.isEmpty()) {
            return CoreResult.Success(
                AutoSaveOutcome.ManualConfirmationRequired(
                    candidates = emptyList(),
                    reason = AutoSaveSkipReason.NO_CANDIDATES,
                ),
            )
        }
        if (candidates.size > 1) {
            return CoreResult.Success(
                AutoSaveOutcome.ManualConfirmationRequired(
                    candidates = candidates,
                    reason = AutoSaveSkipReason.MULTIPLE_CANDIDATES,
                ),
            )
        }

        val single = candidates.single()
        if (single.targetLanguage != track.targetLanguage) {
            return CoreResult.Failure(
                CoreError.TrackLanguageMismatch(
                    activeTrackLanguage = track.targetLanguage,
                    candidateLanguage = single.targetLanguage,
                ),
            )
        }
        val normalizedPhotoUri =
            when (val uriRes = validateOptionalPhotoUri(photoUri)) {
                is CoreResult.Success -> uriRes.value
                is CoreResult.Failure -> return uriRes
            }
        val resolvedTripId =
            when (val tripRes = resolveTripIdForSave(track.id, tripId)) {
                is CoreResult.Success -> tripRes.value
                is CoreResult.Failure -> return tripRes
            }
        val canonicalTerm = TermNormalizer.normalizeCanonicalTerm(single.canonicalTerm, track.targetLanguage)
        if (canonicalTerm.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidCardInput("canonical_term must not be blank"))
        }

        val collisions =
            hydrateCards(
                database.cardsQueries
                    .selectCardsByTrackAndCanonicalTerm(
                        track_id = track.id,
                        canonical_term = canonicalTerm,
                    ).executeAsList(),
            )

        if (collisions.isNotEmpty()) {
            return CoreResult.Success(
                AutoSaveOutcome.ManualConfirmationRequired(
                    candidates = candidates,
                    reason = AutoSaveSkipReason.CANONICAL_TERM_COLLISION,
                    collidingCards = collisions,
                ),
            )
        }

        val created =
            insertNewCard(
                trackId = track.id,
                term = single.term.trim(),
                canonicalTerm = canonicalTerm,
                partOfSpeech = single.partOfSpeech,
                sense = single.sense.trim(),
                phonetic = single.phonetic.trim(),
                example = single.example,
                topicName = single.topic,
                tripId = resolvedTripId,
                difficulty = single.difficulty,
                completeness = CardCompleteness.COMPLETE,
                origin = CardOrigin.AI,
                sourceSender = null,
                photoUri = normalizedPhotoUri,
            )
        return CoreResult.Success(AutoSaveOutcome.AutoSaved(created))
    }

    fun createManualCard(
        activeTrack: Track?,
        input: ManualCardInput,
        resolution: DuplicateResolution,
    ): CoreResult<SaveCardOutcome> {
        val track = activeTrack ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        val trimmedTerm = input.term.trim()
        if (trimmedTerm.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidCardInput("ManualCard term must not be blank"))
        }
        val trimmedSense = input.sense.trim()
        if (trimmedSense.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidCardInput("ManualCard sense must not be blank"))
        }
        val normalizedPhotoUri =
            when (val uriRes = validateOptionalPhotoUri(input.photoUri)) {
                is CoreResult.Success -> uriRes.value
                is CoreResult.Failure -> return uriRes
            }
        val resolvedTripId =
            when (val tripRes = resolveTripIdForSave(track.id, input.tripId)) {
                is CoreResult.Success -> tripRes.value
                is CoreResult.Failure -> return tripRes
            }
        val canonicalTerm = TermNormalizer.normalizeCanonicalTerm(trimmedTerm, track.targetLanguage)
        if (canonicalTerm.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidCardInput("ManualCard canonical_term must not be blank"))
        }

        return saveCompleteCardWithDeduplication(
            trackId = track.id,
            term = trimmedTerm,
            canonicalTerm = canonicalTerm,
            partOfSpeech = input.partOfSpeech,
            sense = trimmedSense,
            phonetic = input.phonetic?.trim()?.takeIf { it.isNotEmpty() },
            example = input.example,
            topicName = input.topicName,
            tripId = resolvedTripId,
            difficulty = input.difficulty,
            origin = CardOrigin.MANUAL,
            sourceSender = null,
            photoUri = normalizedPhotoUri,
            resolution = resolution,
        )
    }

    fun saveIncompleteCard(
        activeTrack: Track?,
        input: IncompleteCardInput,
    ): CoreResult<Card> {
        val track = activeTrack ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        val trimmedTerm = input.term.trim()
        if (trimmedTerm.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidCardInput("IncompleteCard term must not be blank"))
        }
        val normalizedPhotoUri =
            when (val uriRes = validateOptionalPhotoUri(input.photoUri)) {
                is CoreResult.Success -> uriRes.value
                is CoreResult.Failure -> return uriRes
            }
        val resolvedTripId =
            when (val tripRes = resolveTripIdForSave(track.id, input.tripId)) {
                is CoreResult.Success -> tripRes.value
                is CoreResult.Failure -> return tripRes
            }
        val canonicalTerm = TermNormalizer.normalizeCanonicalTerm(trimmedTerm, track.targetLanguage)
        if (canonicalTerm.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidCardInput("IncompleteCard canonical_term must not be blank"))
        }

        val created =
            insertNewCard(
                trackId = track.id,
                term = trimmedTerm,
                canonicalTerm = canonicalTerm,
                partOfSpeech = input.partOfSpeech,
                sense = input.sense?.trim()?.takeIf { it.isNotEmpty() },
                phonetic = input.phonetic?.trim()?.takeIf { it.isNotEmpty() },
                example = input.example,
                topicName = input.topicName,
                tripId = resolvedTripId,
                difficulty = input.difficulty,
                completeness = CardCompleteness.INCOMPLETE,
                origin = input.origin,
                sourceSender = input.sourceSender?.trim()?.takeIf { it.isNotEmpty() },
                photoUri = normalizedPhotoUri,
            )
        return CoreResult.Success(created)
    }

    fun completeIncompleteCard(
        activeTrack: Track?,
        cardId: String,
        candidate: CardCandidate,
        photoUri: String?,
        collisionResolution: EditCollisionResolution,
    ): CoreResult<EditCardOutcome> {
        val track = activeTrack ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        if (candidate.targetLanguage != track.targetLanguage) {
            return CoreResult.Failure(
                CoreError.TrackLanguageMismatch(
                    activeTrackLanguage = track.targetLanguage,
                    candidateLanguage = candidate.targetLanguage,
                ),
            )
        }
        val existing = card(cardId, track.id) ?: return CoreResult.Failure(CoreError.CardNotFound(cardId))
        val normalizedPhotoUri =
            when (val uriRes = validateOptionalPhotoUri(photoUri)) {
                is CoreResult.Success -> uriRes.value
                is CoreResult.Failure -> return uriRes
            }
        val canonicalTerm = TermNormalizer.normalizeCanonicalTerm(candidate.canonicalTerm, track.targetLanguage)
        if (canonicalTerm.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidCardInput("canonical_term must not be blank"))
        }

        val collisions =
            findCollidingCompleteCards(
                trackId = track.id,
                excludeCardId = cardId,
                canonicalTerm = canonicalTerm,
                partOfSpeech = candidate.partOfSpeech,
            )
        val proposedEdit =
            CardEdit(
                term = candidate.term.trim(),
                partOfSpeech = candidate.partOfSpeech,
                sense = candidate.sense.trim(),
                phonetic = candidate.phonetic.trim(),
                example = candidate.example,
                topicName = candidate.topic,
                difficulty = candidate.difficulty,
            )

        resolveEditCollision(
            trackId = track.id,
            existing = existing,
            collisions = collisions,
            proposedEdit = proposedEdit,
            proposedSense = candidate.sense,
            collisionResolution = collisionResolution,
            attachPhotoBeforeMerge = normalizedPhotoUri,
        )?.let { return it }

        val now = clock.utcMs
        database.transaction {
            val resolvedTopicId = ensureTopicId(candidate.topic.trim())
            val resolvedTripId =
                existing.tripId
                    ?: database.tripsQueries
                        .selectActiveTripByTrack(track.id)
                        .executeAsOneOrNull()
                        ?.id
            database.cardsQueries.updateCardContent(
                term = candidate.term.trim(),
                canonical_term = canonicalTerm,
                part_of_speech = candidate.partOfSpeech.name,
                sense = candidate.sense.trim(),
                phonetic = candidate.phonetic.trim(),
                example = encodeExample(candidate.example),
                topic_id = resolvedTopicId,
                trip_id = resolvedTripId,
                difficulty = candidate.difficulty.name,
                completeness = CardCompleteness.COMPLETE.name,
                is_learner_edited = if (existing.isLearnerEdited) 1L else 0L,
                updated_at_utc_ms = now,
                id = cardId,
                track_id = track.id,
            )
            if (normalizedPhotoUri != null) {
                database.cardPhotosQueries.clearCoverForCard(cardId)
                database.cardPhotosQueries.insertCardPhoto(
                    id = idGenerator.nextId(),
                    card_id = cardId,
                    uri = normalizedPhotoUri,
                    is_cover = 1L,
                    captured_at_utc_ms = now,
                    last_shown_at_utc_ms = null,
                    shown_count = 0L,
                )
            }
        }

        val updated = requireNotNull(card(cardId, track.id))
        return CoreResult.Success(EditCardOutcome.Updated(updated))
    }

    fun editCard(
        activeTrack: Track?,
        cardId: String,
        edit: CardEdit,
        collisionResolution: EditCollisionResolution,
    ): CoreResult<EditCardOutcome> {
        val track = activeTrack ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        val existing = card(cardId, track.id) ?: return CoreResult.Failure(CoreError.CardNotFound(cardId))

        val nextTerm =
            if (edit.term != null) {
                val trimmed = edit.term.trim()
                if (trimmed.isEmpty()) {
                    return CoreResult.Failure(CoreError.InvalidCardInput("Card term must not be blank"))
                }
                trimmed
            } else {
                existing.term
            }
        val nextCanonicalTerm =
            if (edit.term != null) {
                val normalized = TermNormalizer.normalizeCanonicalTerm(nextTerm, track.targetLanguage)
                if (normalized.isEmpty()) {
                    return CoreResult.Failure(CoreError.InvalidCardInput("Card canonical_term must not be blank"))
                }
                normalized
            } else {
                existing.canonicalTerm
            }

        val nextSense =
            if (edit.sense != null) {
                val trimmed = edit.sense.trim()
                if (trimmed.isEmpty()) {
                    return CoreResult.Failure(CoreError.InvalidCardInput("Card sense must not be blank"))
                }
                trimmed
            } else {
                existing.sense
            }

        if (!edit.clearTopic && edit.topicName != null && edit.topicName.trim().isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidTopic("Topic name must not be blank"))
        }

        val nextTripId =
            when {
                edit.clearTrip -> null
                edit.tripId != null -> {
                    database.tripsQueries.selectTripById(edit.tripId, track.id).executeAsOneOrNull()
                        ?: return CoreResult.Failure(CoreError.TripNotFound(edit.tripId))
                    edit.tripId
                }
                else -> existing.tripId
            }

        val nextPos = edit.partOfSpeech ?: existing.partOfSpeech
        val nextPhonetic = edit.phonetic?.trim()?.takeIf { it.isNotEmpty() } ?: existing.phonetic
        val nextExample = edit.example ?: existing.example
        val nextDifficulty = edit.difficulty ?: existing.difficulty

        val termOrSenseEdited =
            (edit.term != null && nextTerm != existing.term) ||
                (edit.sense != null && nextSense != existing.sense)
        val identityEdited =
            termOrSenseEdited ||
                (edit.partOfSpeech != null && nextPos != existing.partOfSpeech)

        val nextCompleteness =
            when {
                existing.completeness == CardCompleteness.COMPLETE -> CardCompleteness.COMPLETE
                nextTerm.isNotBlank() &&
                    !nextSense.isNullOrBlank() &&
                    (
                        edit.term != null ||
                            edit.sense != null ||
                            edit.phonetic != null ||
                            edit.example != null ||
                            edit.partOfSpeech != null
                    ) -> CardCompleteness.COMPLETE
                else -> CardCompleteness.INCOMPLETE
            }
        val becameComplete =
            existing.completeness == CardCompleteness.INCOMPLETE &&
                nextCompleteness == CardCompleteness.COMPLETE
        val contentEdited =
            identityEdited ||
                edit.phonetic != null ||
                edit.example != null ||
                edit.difficulty != null ||
                becameComplete
        val nextIsLearnerEdited = existing.isLearnerEdited || contentEdited
        val shouldResetMastery = edit.resetMastery && termOrSenseEdited

        if (nextCompleteness == CardCompleteness.COMPLETE && (identityEdited || becameComplete)) {
            val collisions =
                findCollidingCompleteCards(
                    trackId = track.id,
                    excludeCardId = cardId,
                    canonicalTerm = nextCanonicalTerm,
                    partOfSpeech = nextPos,
                )
            resolveEditCollision(
                trackId = track.id,
                existing = existing,
                collisions = collisions,
                proposedEdit = edit,
                proposedSense = nextSense,
                collisionResolution = collisionResolution,
            )?.let { return it }
        }

        val now = clock.utcMs
        if (shouldResetMastery) {
            val currentStreak = streakTracker.currentStreak(observedUtcMs = now)
            val highWater = currentStreak.highWaterUtcMs
            if (StreakEngine.isClockRolledBack(highWaterUtcMs = highWater, observedUtcMs = now)) {
                return CoreResult.Failure(
                    CoreError.ClockRollbackDetected(
                        observedUtcMs = now,
                        highWaterUtcMs = requireNotNull(highWater),
                    ),
                )
            }
        }
        database.transaction {
            val nextTopicId =
                when {
                    edit.clearTopic -> null
                    edit.topicName != null -> ensureTopicId(edit.topicName.trim())
                    else -> existing.topic?.id
                }
            database.cardsQueries.updateCardContent(
                term = nextTerm,
                canonical_term = nextCanonicalTerm,
                part_of_speech = nextPos.name,
                sense = nextSense,
                phonetic = nextPhonetic,
                example = encodeExample(nextExample),
                topic_id = nextTopicId,
                trip_id = nextTripId,
                difficulty = nextDifficulty?.name,
                completeness = nextCompleteness.name,
                is_learner_edited = if (nextIsLearnerEdited) 1L else 0L,
                updated_at_utc_ms = now,
                id = cardId,
                track_id = track.id,
            )
            if (shouldResetMastery) {
                val reset = CardSchedule.initial(LocalDateCodec.localDateString(clock))
                database.cardsQueries.updateCardSchedule(
                    stability = reset.stability,
                    difficulty_fsrs = reset.difficultyFsrs,
                    interval_days = reset.intervalDays.toLong(),
                    due_local_day = reset.dueLocalDay,
                    last_review_local_day = reset.lastReviewLocalDay,
                    last_interval_advanced_local_day = reset.lastIntervalAdvancedLocalDay,
                    total_recalls = reset.totalRecalls.toLong(),
                    has_non_pronunciation_pass = 0L,
                    mastery = reset.mastery.name,
                    updated_at_utc_ms = now,
                    id = cardId,
                    track_id = track.id,
                )
            }
        }

        return CoreResult.Success(EditCardOutcome.Updated(requireNotNull(card(cardId, track.id))))
    }

    fun mergeCards(
        activeTrack: Track?,
        sourceCardId: String,
        targetCardId: String,
    ): CoreResult<Card> {
        val track = activeTrack ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        if (sourceCardId == targetCardId) {
            return CoreResult.Failure(CoreError.InvalidCardInput("Cannot merge a card into itself"))
        }
        database.cardsQueries.selectCardByIdAndTrack(sourceCardId, track.id).executeAsOneOrNull()
            ?: return CoreResult.Failure(CoreError.CardNotFound(sourceCardId))
        database.cardsQueries.selectCardByIdAndTrack(targetCardId, track.id).executeAsOneOrNull()
            ?: return CoreResult.Failure(CoreError.CardNotFound(targetCardId))
        return CoreResult.Success(mergeCardsTx(track.id, sourceCardId, targetCardId))
    }

    fun deleteCard(
        activeTrack: Track?,
        cardId: String,
    ): CoreResult<Unit> {
        val track = activeTrack ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        database.cardsQueries.selectCardByIdAndTrack(cardId, track.id).executeAsOneOrNull()
            ?: return CoreResult.Failure(CoreError.CardNotFound(cardId))
        database.cardsQueries.deleteCardById(id = cardId, track_id = track.id)
        return CoreResult.Success(Unit)
    }

    fun addPhotoToCard(
        activeTrack: Track?,
        cardId: String,
        uri: String,
        setAsCover: Boolean,
    ): CoreResult<Card> {
        val track = activeTrack ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        val trimmedUri = uri.trim()
        if (trimmedUri.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidCardInput("Photo uri must not be blank"))
        }
        database.cardsQueries.selectCardByIdAndTrack(cardId, track.id).executeAsOneOrNull()
            ?: return CoreResult.Failure(CoreError.CardNotFound(cardId))
        attachPhotoToCardTx(
            trackId = track.id,
            cardId = cardId,
            photoUri = trimmedUri,
            setAsCover = setAsCover,
        )
        return CoreResult.Success(requireNotNull(card(cardId, track.id)))
    }

    fun setCoverPhoto(
        activeTrack: Track?,
        cardId: String,
        photoId: String,
    ): CoreResult<Card> {
        val track = activeTrack ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        database.cardsQueries.selectCardByIdAndTrack(cardId, track.id).executeAsOneOrNull()
            ?: return CoreResult.Failure(CoreError.CardNotFound(cardId))
        database.cardPhotosQueries.selectPhotoByIdAndCardId(photoId, cardId).executeAsOneOrNull()
            ?: return CoreResult.Failure(CoreError.PhotoNotFound(cardId = cardId, photoId = photoId))

        database.transaction {
            database.cardPhotosQueries.clearCoverForCard(cardId)
            database.cardPhotosQueries.setCoverPhotoById(id = photoId, card_id = cardId)
            database.cardsQueries.touchCardUpdatedAt(
                updated_at_utc_ms = clock.utcMs,
                id = cardId,
                track_id = track.id,
            )
        }
        return CoreResult.Success(requireNotNull(card(cardId, track.id)))
    }

    fun removePhotoFromCard(
        activeTrack: Track?,
        cardId: String,
        photoId: String,
    ): CoreResult<Card> {
        val track = activeTrack ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        database.cardsQueries.selectCardByIdAndTrack(cardId, track.id).executeAsOneOrNull()
            ?: return CoreResult.Failure(CoreError.CardNotFound(cardId))
        val target =
            database.cardPhotosQueries
                .selectPhotoByIdAndCardId(photoId, cardId)
                .executeAsOneOrNull()
                ?: return CoreResult.Failure(CoreError.PhotoNotFound(cardId = cardId, photoId = photoId))

        database.transaction {
            database.cardPhotosQueries.deletePhotoById(id = photoId, card_id = cardId)
            if (target.is_cover != 0L) {
                val newest =
                    database.cardPhotosQueries
                        .selectNewestPhotoByCardId(cardId)
                        .executeAsOneOrNull()
                if (newest != null) {
                    database.cardPhotosQueries.setCoverPhotoById(id = newest.id, card_id = cardId)
                }
            }
            database.cardsQueries.touchCardUpdatedAt(
                updated_at_utc_ms = clock.utcMs,
                id = cardId,
                track_id = track.id,
            )
        }
        return CoreResult.Success(requireNotNull(card(cardId, track.id)))
    }

    fun nextReviewPhoto(
        activeTrack: Track?,
        cardId: String,
    ): CoreResult<CardPhoto?> {
        val track = activeTrack ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        database.cardsQueries.selectCardByIdAndTrack(cardId, track.id).executeAsOneOrNull()
            ?: return CoreResult.Failure(CoreError.CardNotFound(cardId))

        val selected =
            database.cardPhotosQueries
                .selectNextReviewPhotoByCardId(cardId)
                .executeAsOneOrNull()
                ?: return CoreResult.Success(null)

        val now = clock.utcMs
        database.cardPhotosQueries.markPhotoShown(
            last_shown_at_utc_ms = now,
            id = selected.id,
            card_id = cardId,
        )
        val updatedPhoto =
            requireNotNull(
                database.cardPhotosQueries.selectPhotoByIdAndCardId(selected.id, cardId).executeAsOneOrNull(),
            )
        return CoreResult.Success(updatedPhoto.toDomain())
    }

    fun dueReviewCards(activeTrackId: String?): List<Card> {
        val trackId = activeTrackId ?: return emptyList()
        val today = LocalDateCodec.localDateString(clock)
        return hydrateCards(
            database.cardsQueries
                .selectDueCompleteCardsByTrack(trackId, today)
                .executeAsList(),
        )
    }

    fun reviewEligibleCards(activeTrackId: String?): List<Card> {
        val trackId = activeTrackId ?: return emptyList()
        return hydrateCards(
            database.cardsQueries
                .selectCompleteCardsByTrack(trackId)
                .executeAsList(),
        )
    }

    fun minigameEligibleCards(activeTrackId: String?): List<Card> = reviewEligibleCards(activeTrackId)

    fun momentEligibleCards(
        activeTrackId: String?,
        publicOnly: Boolean,
    ): List<Card> {
        val trackId = activeTrackId ?: return emptyList()
        val rows =
            if (publicOnly) {
                database.cardsQueries.selectPublicMomentEligibleCardsByTrack(trackId).executeAsList()
            } else {
                database.cardsQueries.selectCompleteCardsByTrack(trackId).executeAsList()
            }
        return hydrateCards(rows)
    }

    private fun findCollidingCompleteCards(
        trackId: String,
        excludeCardId: String,
        canonicalTerm: String,
        partOfSpeech: PartOfSpeech,
    ): List<Card> =
        hydrateCards(
            database.cardsQueries
                .selectCompleteCardsByTrackCanonicalAndPos(
                    track_id = trackId,
                    canonical_term = canonicalTerm,
                    part_of_speech = partOfSpeech.name,
                ).executeAsList()
                .filter { it.id != excludeCardId },
        )

    internal fun mergeCardsTx(
        trackId: String,
        sourceCardId: String,
        targetCardId: String,
    ): Card {
        val source = requireNotNull(card(sourceCardId, trackId))
        val target = requireNotNull(card(targetCardId, trackId))
        val winningSchedule = CardSchedule.strongerOf(source.schedule, target.schedule)
        val now = clock.utcMs

        database.transaction {
            database.cardPhotosQueries.reassignPhotosToCard(
                card_id = targetCardId,
                card_id_ = sourceCardId,
            )
            database.recallsQueries.reassignRecallsToCard(
                card_id = targetCardId,
                card_id_ = sourceCardId,
            )
            database.pronunciationAttemptsQueries.reassignPronunciationAttemptsToCard(
                card_id = targetCardId,
                card_id_ = sourceCardId,
            )
            val remainingPhotos = database.cardPhotosQueries.selectPhotosByCardId(targetCardId).executeAsList()
            if (remainingPhotos.isNotEmpty() && remainingPhotos.none { it.is_cover != 0L }) {
                val newest = database.cardPhotosQueries.selectNewestPhotoByCardId(targetCardId).executeAsOneOrNull()
                if (newest != null) {
                    database.cardPhotosQueries.setCoverPhotoById(newest.id, targetCardId)
                }
            }
            database.cardsQueries.updateCardSchedule(
                stability = winningSchedule.stability,
                difficulty_fsrs = winningSchedule.difficultyFsrs,
                interval_days = winningSchedule.intervalDays.toLong(),
                due_local_day = winningSchedule.dueLocalDay,
                last_review_local_day = winningSchedule.lastReviewLocalDay,
                last_interval_advanced_local_day = winningSchedule.lastIntervalAdvancedLocalDay,
                total_recalls = winningSchedule.totalRecalls.toLong(),
                has_non_pronunciation_pass = if (winningSchedule.hasNonPronunciationPass) 1L else 0L,
                mastery = winningSchedule.mastery.name,
                updated_at_utc_ms = now,
                id = targetCardId,
                track_id = trackId,
            )
            database.cardsQueries.deleteCardById(id = sourceCardId, track_id = trackId)
        }

        return requireNotNull(card(targetCardId, trackId))
    }

    private fun saveCompleteCardWithDeduplication(
        trackId: String,
        term: String,
        canonicalTerm: String,
        partOfSpeech: PartOfSpeech,
        sense: String,
        phonetic: String?,
        example: CardExample?,
        topicName: String?,
        tripId: String?,
        difficulty: Difficulty?,
        origin: CardOrigin,
        sourceSender: String?,
        photoUri: String?,
        resolution: DuplicateResolution,
    ): CoreResult<SaveCardOutcome> {
        when (resolution) {
            is DuplicateResolution.MergeIntoExisting -> {
                database.cardsQueries
                    .selectCardByIdAndTrack(resolution.existingCardId, trackId)
                    .executeAsOneOrNull()
                    ?: return CoreResult.Failure(CoreError.CardNotFound(resolution.existingCardId))
                val addedPhoto =
                    attachPhotoToCardTx(
                        trackId = trackId,
                        cardId = resolution.existingCardId,
                        photoUri = photoUri,
                        setAsCover = true,
                        recordCardSaveActivity = true,
                    )
                val updatedCard = requireNotNull(card(resolution.existingCardId, trackId))
                return CoreResult.Success(SaveCardOutcome.MergedIntoExisting(updatedCard, addedPhoto))
            }

            DuplicateResolution.CreateSeparateSense -> {
                val created =
                    insertNewCard(
                        trackId = trackId,
                        term = term,
                        canonicalTerm = canonicalTerm,
                        partOfSpeech = partOfSpeech,
                        sense = sense,
                        phonetic = phonetic,
                        example = example,
                        topicName = topicName,
                        tripId = tripId,
                        difficulty = difficulty,
                        completeness = CardCompleteness.COMPLETE,
                        origin = origin,
                        sourceSender = sourceSender,
                        photoUri = photoUri,
                    )
                return CoreResult.Success(SaveCardOutcome.Created(created))
            }

            DuplicateResolution.PromptOnSenseMismatch -> {
                val existingMatches =
                    hydrateCards(
                        database.cardsQueries
                            .selectCompleteCardsByTrackCanonicalAndPos(
                                track_id = trackId,
                                canonical_term = canonicalTerm,
                                part_of_speech = partOfSpeech.name,
                            ).executeAsList(),
                    )

                if (existingMatches.isEmpty()) {
                    val created =
                        insertNewCard(
                            trackId = trackId,
                            term = term,
                            canonicalTerm = canonicalTerm,
                            partOfSpeech = partOfSpeech,
                            sense = sense,
                            phonetic = phonetic,
                            example = example,
                            topicName = topicName,
                            tripId = tripId,
                            difficulty = difficulty,
                            completeness = CardCompleteness.COMPLETE,
                            origin = origin,
                            sourceSender = sourceSender,
                            photoUri = photoUri,
                        )
                    return CoreResult.Success(SaveCardOutcome.Created(created))
                }

                val normalizedIncomingSense = TermNormalizer.normalizeSense(sense)
                val exactSenseMatch =
                    existingMatches.firstOrNull { existing ->
                        existing.sense != null &&
                            TermNormalizer.normalizeSense(existing.sense) == normalizedIncomingSense
                    }
                if (exactSenseMatch != null) {
                    val addedPhoto =
                        attachPhotoToCardTx(
                            trackId = trackId,
                            cardId = exactSenseMatch.id,
                            photoUri = photoUri,
                            setAsCover = true,
                            recordCardSaveActivity = true,
                        )
                    val updatedCard = requireNotNull(card(exactSenseMatch.id, trackId))
                    return CoreResult.Success(SaveCardOutcome.AutoMerged(updatedCard, addedPhoto))
                }

                return CoreResult.Success(
                    SaveCardOutcome.DuplicateMatch(
                        canonicalTerm = canonicalTerm,
                        partOfSpeech = partOfSpeech,
                        incomingSense = sense,
                        existingCards = existingMatches,
                    ),
                )
            }
        }
    }

    private fun attachPhotoToCardTx(
        trackId: String,
        cardId: String,
        photoUri: String?,
        setAsCover: Boolean,
        recordCardSaveActivity: Boolean = false,
    ): CardPhoto? {
        val now = clock.utcMs
        val tzOffsetMinutes = clock.tzOffsetMinutes
        var addedPhotoId: String? = null
        database.transaction {
            if (photoUri != null) {
                val existingPhotos = database.cardPhotosQueries.selectPhotosByCardId(cardId).executeAsList()
                val shouldBeCover = setAsCover || existingPhotos.none { it.is_cover != 0L }
                if (shouldBeCover) {
                    database.cardPhotosQueries.clearCoverForCard(cardId)
                }
                val photoId = idGenerator.nextId()
                database.cardPhotosQueries.insertCardPhoto(
                    id = photoId,
                    card_id = cardId,
                    uri = photoUri,
                    is_cover = if (shouldBeCover) 1L else 0L,
                    captured_at_utc_ms = now,
                    last_shown_at_utc_ms = null,
                    shown_count = 0L,
                )
                addedPhotoId = photoId
            }
            database.cardsQueries.touchCardUpdatedAt(
                updated_at_utc_ms = now,
                id = cardId,
                track_id = trackId,
            )
            if (recordCardSaveActivity) {
                streakTracker.recordActivityInTx(
                    activityType = LearningActivityType.CARD_SAVED,
                    observedUtcMs = now,
                    tzOffsetMinutes = tzOffsetMinutes,
                )
            }
        }
        return addedPhotoId?.let { id ->
            database.cardPhotosQueries
                .selectPhotoByIdAndCardId(id, cardId)
                .executeAsOneOrNull()
                ?.toDomain()
        }
    }

    fun card(
        cardId: String,
        activeTrackId: String?,
    ): Card? {
        val row =
            if (activeTrackId != null) {
                database.cardsQueries.selectCardByIdAndTrack(cardId, activeTrackId).executeAsOneOrNull()
            } else {
                database.cardsQueries.selectCardById(cardId).executeAsOneOrNull()
            } ?: return null
        return hydrateCard(row)
    }

    fun collection(
        activeTrackId: String?,
        filter: CollectionFilter,
    ): List<Card> {
        val trackId = activeTrackId ?: return emptyList()
        return hydrateCards(
            database.cardsQueries
                .selectFilteredCardsByTrack(
                    trackId = trackId,
                    tripId = filter.tripId,
                    topicId = filter.topicId,
                    mastery = filter.mastery?.name,
                    completeness = filter.completeness?.name,
                ).executeAsList(),
        )
    }

    fun activeTrip(activeTrackId: String?): Trip? {
        val trackId = activeTrackId ?: return null
        return database.tripsQueries
            .selectActiveTripByTrack(trackId)
            .executeAsOneOrNull()
            ?.toDomain()
    }

    fun trips(activeTrackId: String?): List<Trip> {
        val trackId = activeTrackId ?: return emptyList()
        return database.tripsQueries
            .selectTripsByTrack(trackId)
            .executeAsList()
            .map { it.toDomain() }
    }

    fun createTrip(
        activeTrack: Track?,
        name: String,
        startDate: String,
        endDate: String?,
        activate: Boolean,
    ): CoreResult<Trip> {
        val track = activeTrack ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidTrip("Trip name must not be blank"))
        }
        val trimmedStart = startDate.trim()
        if (!LocalDateCodec.isValidIsoDate(trimmedStart)) {
            return CoreResult.Failure(CoreError.InvalidTrip("Invalid startDate: $startDate"))
        }
        val trimmedEnd = endDate?.trim()
        if (trimmedEnd != null) {
            if (!LocalDateCodec.isValidIsoDate(trimmedEnd)) {
                return CoreResult.Failure(CoreError.InvalidTrip("Invalid endDate: $endDate"))
            }
            if (trimmedEnd < trimmedStart) {
                return CoreResult.Failure(
                    CoreError.InvalidTrip("endDate ($trimmedEnd) must be >= startDate ($trimmedStart)"),
                )
            }
        }

        val tripId = idGenerator.nextId()
        database.transaction {
            if (activate) {
                database.tripsQueries.deactivateTripsForTrack(track.id)
            }
            database.tripsQueries.insertTrip(
                id = tripId,
                track_id = track.id,
                name = trimmedName,
                start_date = trimmedStart,
                end_date = trimmedEnd,
                is_active = if (activate) 1L else 0L,
            )
        }
        val created =
            requireNotNull(
                database.tripsQueries.selectTripById(tripId, track.id).executeAsOneOrNull(),
            )
        return CoreResult.Success(created.toDomain())
    }

    fun setTripActive(
        activeTrack: Track?,
        tripId: String,
        active: Boolean,
    ): CoreResult<Trip> {
        val track = activeTrack ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        database.tripsQueries.selectTripById(tripId, track.id).executeAsOneOrNull()
            ?: return CoreResult.Failure(CoreError.TripNotFound(tripId))

        database.transaction {
            if (active) {
                database.tripsQueries.deactivateTripsForTrack(track.id)
            }
            database.tripsQueries.updateTripActive(
                is_active = if (active) 1L else 0L,
                id = tripId,
                track_id = track.id,
            )
        }
        val updated =
            requireNotNull(
                database.tripsQueries.selectTripById(tripId, track.id).executeAsOneOrNull(),
            )
        return CoreResult.Success(updated.toDomain())
    }

    fun deleteTrip(
        activeTrack: Track?,
        tripId: String,
    ): CoreResult<Unit> {
        val track = activeTrack ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        database.tripsQueries.selectTripById(tripId, track.id).executeAsOneOrNull()
            ?: return CoreResult.Failure(CoreError.TripNotFound(tripId))
        database.tripsQueries.deleteTripById(id = tripId, track_id = track.id)
        return CoreResult.Success(Unit)
    }

    fun topics(): List<Topic> =
        database.topicsQueries
            .selectAllTopics()
            .executeAsList()
            .map { it.toDomain() }

    fun createTopic(name: String): CoreResult<Topic> {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidTopic("Topic name must not be blank"))
        }
        val topicId = ensureTopicId(trimmed)
        val topic = requireNotNull(database.topicsQueries.selectTopicById(topicId).executeAsOneOrNull())
        return CoreResult.Success(topic.toDomain())
    }

    private fun insertNewCard(
        trackId: String,
        term: String,
        canonicalTerm: String,
        partOfSpeech: PartOfSpeech,
        sense: String?,
        phonetic: String?,
        example: CardExample?,
        topicName: String?,
        tripId: String?,
        difficulty: Difficulty?,
        completeness: CardCompleteness,
        origin: CardOrigin,
        sourceSender: String?,
        photoUri: String?,
    ): Card {
        val now = clock.utcMs
        val tzOffsetMinutes = clock.tzOffsetMinutes
        val cardId = idGenerator.nextId()
        val initialSchedule = CardSchedule.initial(LocalDateCodec.localDateString(now, tzOffsetMinutes))

        database.transaction {
            val resolvedTopicId = topicName?.trim()?.takeIf { it.isNotEmpty() }?.let { ensureTopicId(it) }
            database.cardsQueries.insertCard(
                id = cardId,
                track_id = trackId,
                term = term,
                canonical_term = canonicalTerm,
                part_of_speech = partOfSpeech.name,
                sense = sense,
                phonetic = phonetic,
                example = encodeExample(example),
                topic_id = resolvedTopicId,
                trip_id = tripId,
                difficulty = difficulty?.name,
                completeness = completeness.name,
                origin = origin.name,
                is_learner_edited = 0L,
                source_sender = sourceSender,
                stability = initialSchedule.stability,
                difficulty_fsrs = initialSchedule.difficultyFsrs,
                interval_days = initialSchedule.intervalDays.toLong(),
                due_local_day = initialSchedule.dueLocalDay,
                last_review_local_day = initialSchedule.lastReviewLocalDay,
                last_interval_advanced_local_day = initialSchedule.lastIntervalAdvancedLocalDay,
                total_recalls = initialSchedule.totalRecalls.toLong(),
                has_non_pronunciation_pass = 0L,
                mastery = initialSchedule.mastery.name,
                created_at_utc_ms = now,
                updated_at_utc_ms = now,
            )
            if (photoUri != null) {
                database.cardPhotosQueries.insertCardPhoto(
                    id = idGenerator.nextId(),
                    card_id = cardId,
                    uri = photoUri,
                    is_cover = 1L,
                    captured_at_utc_ms = now,
                    last_shown_at_utc_ms = null,
                    shown_count = 0L,
                )
            }
            streakTracker.recordActivityInTx(
                activityType = LearningActivityType.CARD_SAVED,
                observedUtcMs = now,
                tzOffsetMinutes = tzOffsetMinutes,
            )
            database.learnerProfileQueries.addLearnerXp(
                total_xp = XpProgress.XP_PER_NEW_CARD.toLong(),
                updated_at_utc_ms = now,
                id = learnerId,
            )
        }

        return requireNotNull(card(cardId, trackId)) { "Inserted card $cardId missing" }
    }

    private fun resolveTripIdForSave(
        trackId: String,
        explicitTripId: String?,
    ): CoreResult<String?> {
        if (explicitTripId != null) {
            val trip =
                database.tripsQueries.selectTripById(explicitTripId, trackId).executeAsOneOrNull()
                    ?: return CoreResult.Failure(CoreError.TripNotFound(explicitTripId))
            return CoreResult.Success(trip.id)
        }
        val activeTrip = database.tripsQueries.selectActiveTripByTrack(trackId).executeAsOneOrNull()
        return CoreResult.Success(activeTrip?.id)
    }

    private fun ensureTopicId(trimmedName: String): String {
        val existing = database.topicsQueries.selectTopicByNormalizedName(trimmedName).executeAsOneOrNull()
        if (existing != null) return existing.id
        val newId = idGenerator.nextId()
        database.topicsQueries.insertTopic(id = newId, name = trimmedName)
        return newId
    }

    private fun resolveEditCollision(
        trackId: String,
        existing: Card,
        collisions: List<Card>,
        proposedEdit: CardEdit,
        proposedSense: String?,
        collisionResolution: EditCollisionResolution,
        attachPhotoBeforeMerge: String? = null,
    ): CoreResult<EditCardOutcome>? {
        if (collisions.isEmpty()) return null
        return when (collisionResolution) {
            EditCollisionResolution.OfferMerge ->
                CoreResult.Success(
                    EditCardOutcome.MergeOffered(
                        sourceCard = existing,
                        collidingCards = collisions,
                        proposedEdit = proposedEdit,
                    ),
                )

            is EditCollisionResolution.ConfirmMerge -> {
                val targetId = collisionResolution.targetCardId
                if (targetId == existing.id) {
                    return CoreResult.Failure(CoreError.InvalidCardInput("Cannot merge a card into itself"))
                }
                database.cardsQueries.selectCardByIdAndTrack(targetId, trackId).executeAsOneOrNull()
                    ?: return CoreResult.Failure(CoreError.CardNotFound(targetId))
                if (attachPhotoBeforeMerge != null) {
                    attachPhotoToCardTx(trackId, existing.id, attachPhotoBeforeMerge, setAsCover = false)
                }
                val merged =
                    mergeCardsTx(
                        trackId = trackId,
                        sourceCardId = existing.id,
                        targetCardId = targetId,
                    )
                CoreResult.Success(
                    EditCardOutcome.Merged(mergedCard = merged, deletedSourceCardId = existing.id),
                )
            }

            EditCollisionResolution.KeepSeparateSense -> {
                val normalizedSense = proposedSense?.let { TermNormalizer.normalizeSense(it) }
                val exactCollision =
                    collisions.firstOrNull { other ->
                        other.sense != null &&
                            normalizedSense != null &&
                            TermNormalizer.normalizeSense(other.sense) == normalizedSense
                    }
                exactCollision?.let {
                    CoreResult.Success(
                        EditCardOutcome.MergeOffered(
                            sourceCard = existing,
                            collidingCards = listOf(it),
                            proposedEdit = proposedEdit,
                        ),
                    )
                }
            }
        }
    }

    private fun validateOptionalPhotoUri(photoUri: String?): CoreResult<String?> {
        if (photoUri == null) return CoreResult.Success(null)
        val trimmed = photoUri.trim()
        if (trimmed.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidCardInput("Photo uri must not be blank"))
        }
        return CoreResult.Success(trimmed)
    }

    private fun encodeExample(example: CardExample?): String? = example?.let { exampleJson.encodeToString(it) }

    private fun decodeExample(raw: String?): CardExample? = raw?.let { exampleJson.decodeFromString<CardExample>(it) }

    private fun hydrateCard(row: Cards): Card = hydrateCards(listOf(row)).single()

    private fun hydrateCards(rows: List<Cards>): List<Card> {
        if (rows.isEmpty()) return emptyList()

        val topicIds = rows.mapNotNull { it.topic_id }.distinct()
        val topicsById =
            if (topicIds.isEmpty()) {
                emptyMap()
            } else {
                buildMap(topicIds.size) {
                    topicIds.chunked(SQL_IN_BATCH_SIZE).forEach { chunk ->
                        database.topicsQueries
                            .selectTopicsByIds(chunk)
                            .executeAsList()
                            .forEach { row -> put(row.id, row.toDomain()) }
                    }
                }
            }

        val cardIds = rows.map { it.id }
        val photosByCardId = mutableMapOf<String, MutableList<CardPhoto>>()
        cardIds.chunked(SQL_IN_BATCH_SIZE).forEach { chunk ->
            database.cardPhotosQueries
                .selectPhotosByCardIds(chunk)
                .executeAsList()
                .forEach { photoRow ->
                    photosByCardId
                        .getOrPut(photoRow.card_id) { mutableListOf() }
                        .add(photoRow.toDomain())
                }
        }

        return rows.map { row ->
            Card(
                id = row.id,
                trackId = row.track_id,
                term = row.term,
                canonicalTerm = row.canonical_term,
                partOfSpeech = PartOfSpeech.valueOf(row.part_of_speech),
                sense = row.sense,
                phonetic = row.phonetic,
                example = decodeExample(row.example),
                topic = row.topic_id?.let { topicsById[it] },
                tripId = row.trip_id,
                difficulty = row.difficulty?.let { Difficulty.valueOf(it) },
                completeness = CardCompleteness.valueOf(row.completeness),
                origin = CardOrigin.valueOf(row.origin),
                isLearnerEdited = row.is_learner_edited != 0L,
                sourceSender = row.source_sender,
                schedule =
                    CardSchedule(
                        stability = row.stability,
                        difficultyFsrs = row.difficulty_fsrs,
                        intervalDays = row.interval_days.toInt(),
                        dueLocalDay = row.due_local_day,
                        lastReviewLocalDay = row.last_review_local_day,
                        lastIntervalAdvancedLocalDay = row.last_interval_advanced_local_day,
                        totalRecalls = row.total_recalls.toInt(),
                        hasNonPronunciationPass = row.has_non_pronunciation_pass != 0L,
                        mastery = Mastery.valueOf(row.mastery),
                    ),
                photos = photosByCardId[row.id].orEmpty(),
                createdAtUtcMs = row.created_at_utc_ms,
                updatedAtUtcMs = row.updated_at_utc_ms,
            )
        }
    }

    companion object {
        private const val SQL_IN_BATCH_SIZE = 500
    }
}

private fun Topics.toDomain(): Topic =
    Topic(
        id = id,
        name = name,
    )

private fun Trips.toDomain(): Trip =
    Trip(
        id = id,
        trackId = track_id,
        name = name,
        startDate = start_date,
        endDate = end_date,
        isActive = is_active != 0L,
    )

private fun Card_photos.toDomain(): CardPhoto =
    CardPhoto(
        id = id,
        cardId = card_id,
        uri = uri,
        isCover = is_cover != 0L,
        capturedAtUtcMs = captured_at_utc_ms,
        lastShownAtUtcMs = last_shown_at_utc_ms,
        shownCount = shown_count.toInt(),
    )
