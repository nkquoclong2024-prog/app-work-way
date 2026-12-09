package com.wordway.shared.core.review

import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.ContractCodec
import com.wordway.shared.contracts.Mastery
import com.wordway.shared.contracts.PronunciationAssessment
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.Clock
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.IdGenerator
import com.wordway.shared.core.Track
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.CardManager
import com.wordway.shared.core.cards.LocalDateCodec
import com.wordway.shared.core.progress.XpProgress
import com.wordway.shared.core.streak.LearningActivityType
import com.wordway.shared.core.streak.StreakTracker
import com.wordway.shared.core.streak.StreakTransition
import com.wordway.shared.db.Pronunciation_attempts
import com.wordway.shared.db.Recalls
import com.wordway.shared.db.WordwayDatabase

internal class ReviewScheduler(
    private val database: WordwayDatabase,
    private val learnerId: String,
    private val cardManager: CardManager,
    private val streakTracker: StreakTracker,
    private val clock: Clock,
    private val idGenerator: IdGenerator,
) {
    /**
     * Daily-capped due review queue for [activeTrack] (`F-23`, `EC-15`).
     * Excludes `IncompleteCard`s (`EC-10`), prioritizes reviewed due cards with the lowest
     * FSRS-5 retrievability first (followed by `NEW` cards), and counts distinct cards already
     * reviewed via `REVIEW` today against [Track.dailyReviewCap] when [limit] is null.
     */
    fun reviewQueue(
        activeTrack: Track?,
        limit: Int? = null,
    ): List<Card> {
        val track = activeTrack ?: return emptyList()
        val todayLocalDay = LocalDateCodec.localDateString(clock)
        val effectiveLimit =
            if (limit != null) {
                limit.coerceAtLeast(0)
            } else {
                val reviewedToday =
                    database.recallsQueries
                        .countDistinctReviewedCardsByTrackAndDay(
                            track_id = track.id,
                            recorded_local_day = todayLocalDay,
                        ).executeAsOne()
                        .toInt()
                (track.dailyReviewCap - reviewedToday).coerceAtLeast(0)
            }
        if (effectiveLimit == 0) return emptyList()

        val dueCards = cardManager.dueReviewCards(activeTrackId = track.id)
        if (dueCards.isEmpty()) return emptyList()

        return dueCards
            .sortedWith(
                compareBy<Card>(
                    { card -> if (card.mastery == Mastery.NEW) 1 else 0 },
                    { card ->
                        if (card.mastery == Mastery.NEW) {
                            1.0
                        } else {
                            Fsrs5Scheduler.retrievabilityForSchedule(card.schedule, todayLocalDay)
                        }
                    },
                    { card -> card.dueLocalDay },
                    { card -> card.schedule.stability },
                    { card -> card.createdAtUtcMs },
                    { card -> card.id },
                ),
            ).take(effectiveLimit)
    }

    fun recordRecall(
        activeTrack: Track?,
        cardId: String,
        source: RecallSource,
        passed: Boolean,
    ): CoreResult<RecallOutcome> {
        val track = activeTrack ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        if (source == RecallSource.PRONUNCIATION && !passed) {
            return CoreResult.Failure(
                CoreError.InvalidRecall(
                    "Pronunciation failures do not create a Recall; record Band.NEEDS_PRACTICE via recordPronunciationAttempt",
                ),
            )
        }
        val existingCard =
            cardManager.card(cardId = cardId, activeTrackId = track.id)
                ?: return CoreResult.Failure(CoreError.CardNotFound(cardId))
        if (existingCard.isIncomplete) {
            return CoreResult.Failure(CoreError.IncompleteCardNotEligible(cardId))
        }

        val nowUtcMs = clock.utcMs
        val tzOffsetMinutes = clock.tzOffsetMinutes
        val todayLocalDay = LocalDateCodec.localDateString(nowUtcMs, tzOffsetMinutes)
        val transition =
            Fsrs5Scheduler.computeNextSchedule(
                current = existingCard.schedule,
                source = source,
                passed = passed,
                todayLocalDay = todayLocalDay,
            )
        val nextSchedule = transition.nextSchedule
        val recallId = idGenerator.nextId()

        val clockRollback =
            runClockGuardedRecallTx(
                observedUtcMs = nowUtcMs,
                tzOffsetMinutes = tzOffsetMinutes,
            ) {
                persistRecallAndScheduleInTx(
                    trackId = track.id,
                    cardId = cardId,
                    recallId = recallId,
                    source = source,
                    passed = passed,
                    prevIntervalDays = existingCard.schedule.intervalDays,
                    prevMastery = existingCard.schedule.mastery,
                    nextSchedule = nextSchedule,
                    nowUtcMs = nowUtcMs,
                    todayLocalDay = todayLocalDay,
                )
            }
        if (clockRollback != null) {
            return CoreResult.Failure(clockRollback)
        }

        val updatedCard = requireNotNull(cardManager.card(cardId = cardId, activeTrackId = track.id))
        val recallRecord =
            RecallRecord(
                id = recallId,
                cardId = cardId,
                trackId = track.id,
                source = source,
                passed = passed,
                recordedAtUtcMs = nowUtcMs,
                recordedLocalDay = todayLocalDay,
                prevIntervalDays = existingCard.schedule.intervalDays,
                nextIntervalDays = nextSchedule.intervalDays,
                prevMastery = existingCard.schedule.mastery,
                nextMastery = nextSchedule.mastery,
            )
        return CoreResult.Success(
            RecallOutcome(
                recall = recallRecord,
                card = updatedCard,
                intervalAdvanced = transition.intervalAdvanced,
            ),
        )
    }

    fun recordPronunciationAttempt(
        activeTrack: Track?,
        cardId: String,
        band: Band,
        assessment: PronunciationAssessment?,
        audioUri: String?,
    ): CoreResult<PronunciationAttemptOutcome> {
        val track = activeTrack ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        if (assessment != null && assessment.band != band) {
            return CoreResult.Failure(
                CoreError.InvalidPronunciationAttempt(
                    "PronunciationAssessment.band (${assessment.band}) does not match band ($band)",
                ),
            )
        }
        val normalizedAudioUri =
            when {
                audioUri == null -> null
                audioUri.trim().isEmpty() -> return CoreResult.Failure(
                    CoreError.InvalidPronunciationAttempt("audioUri must not be blank"),
                )
                else -> audioUri.trim()
            }
        val existingCard =
            cardManager.card(cardId = cardId, activeTrackId = track.id)
                ?: return CoreResult.Failure(CoreError.CardNotFound(cardId))
        if (existingCard.isIncomplete) {
            return CoreResult.Failure(CoreError.IncompleteCardNotEligible(cardId))
        }

        val nowUtcMs = clock.utcMs
        val tzOffsetMinutes = clock.tzOffsetMinutes
        val todayLocalDay = LocalDateCodec.localDateString(nowUtcMs, tzOffsetMinutes)
        val attemptId = idGenerator.nextId()
        val encodedAssessment = assessment?.let { ContractCodec.encodePronunciationAssessment(it) }
        val modelVersion = assessment?.modelVersion

        // F-69 / AC-06.1: NEEDS_PRACTICE persists attempt history only — ZERO Recall, ZERO schedule/Mastery mutation.
        if (band == Band.NEEDS_PRACTICE) {
            database.pronunciationAttemptsQueries.insertPronunciationAttempt(
                id = attemptId,
                card_id = cardId,
                track_id = track.id,
                band = band.name,
                assessment_json = encodedAssessment,
                model_version = modelVersion,
                audio_uri = normalizedAudioUri,
                recall_id = null,
                recorded_at_utc_ms = nowUtcMs,
                recorded_local_day = todayLocalDay,
            )
            val attempt =
                PronunciationAttemptRecord(
                    id = attemptId,
                    cardId = cardId,
                    trackId = track.id,
                    band = band,
                    assessment = assessment,
                    modelVersion = modelVersion,
                    audioUri = normalizedAudioUri,
                    recallId = null,
                    recordedAtUtcMs = nowUtcMs,
                    recordedLocalDay = todayLocalDay,
                )
            return CoreResult.Success(
                PronunciationAttemptOutcome(
                    attempt = attempt,
                    recallOutcome = null,
                    card = existingCard,
                ),
            )
        }

        // GOOD or CLOSE -> atomically record passing PRONUNCIATION Recall + PronunciationAttempt linked by recall_id.
        val transition =
            Fsrs5Scheduler.computeNextSchedule(
                current = existingCard.schedule,
                source = RecallSource.PRONUNCIATION,
                passed = true,
                todayLocalDay = todayLocalDay,
            )
        val nextSchedule = transition.nextSchedule
        val recallId = idGenerator.nextId()

        val clockRollback =
            runClockGuardedRecallTx(
                observedUtcMs = nowUtcMs,
                tzOffsetMinutes = tzOffsetMinutes,
            ) {
                persistRecallAndScheduleInTx(
                    trackId = track.id,
                    cardId = cardId,
                    recallId = recallId,
                    source = RecallSource.PRONUNCIATION,
                    passed = true,
                    prevIntervalDays = existingCard.schedule.intervalDays,
                    prevMastery = existingCard.schedule.mastery,
                    nextSchedule = nextSchedule,
                    nowUtcMs = nowUtcMs,
                    todayLocalDay = todayLocalDay,
                )
                database.pronunciationAttemptsQueries.insertPronunciationAttempt(
                    id = attemptId,
                    card_id = cardId,
                    track_id = track.id,
                    band = band.name,
                    assessment_json = encodedAssessment,
                    model_version = modelVersion,
                    audio_uri = normalizedAudioUri,
                    recall_id = recallId,
                    recorded_at_utc_ms = nowUtcMs,
                    recorded_local_day = todayLocalDay,
                )
            }
        if (clockRollback != null) {
            return CoreResult.Failure(clockRollback)
        }

        val updatedCard = requireNotNull(cardManager.card(cardId = cardId, activeTrackId = track.id))
        val recallRecord =
            RecallRecord(
                id = recallId,
                cardId = cardId,
                trackId = track.id,
                source = RecallSource.PRONUNCIATION,
                passed = true,
                recordedAtUtcMs = nowUtcMs,
                recordedLocalDay = todayLocalDay,
                prevIntervalDays = existingCard.schedule.intervalDays,
                nextIntervalDays = nextSchedule.intervalDays,
                prevMastery = existingCard.schedule.mastery,
                nextMastery = nextSchedule.mastery,
            )
        val attempt =
            PronunciationAttemptRecord(
                id = attemptId,
                cardId = cardId,
                trackId = track.id,
                band = band,
                assessment = assessment,
                modelVersion = modelVersion,
                audioUri = normalizedAudioUri,
                recallId = recallId,
                recordedAtUtcMs = nowUtcMs,
                recordedLocalDay = todayLocalDay,
            )
        return CoreResult.Success(
            PronunciationAttemptOutcome(
                attempt = attempt,
                recallOutcome =
                    RecallOutcome(
                        recall = recallRecord,
                        card = updatedCard,
                        intervalAdvanced = transition.intervalAdvanced,
                    ),
                card = updatedCard,
            ),
        )
    }

    fun recallsForCard(
        activeTrackId: String?,
        cardId: String,
    ): List<RecallRecord> {
        val trackId = activeTrackId ?: return emptyList()
        return database.recallsQueries
            .selectRecallsByCardAndTrack(card_id = cardId, track_id = trackId)
            .executeAsList()
            .map { it.toDomain() }
    }

    fun pronunciationHistoryForCard(
        activeTrackId: String?,
        cardId: String,
    ): List<PronunciationAttemptRecord> {
        val trackId = activeTrackId ?: return emptyList()
        return database.pronunciationAttemptsQueries
            .selectPronunciationAttemptsByCardAndTrack(card_id = cardId, track_id = trackId)
            .executeAsList()
            .map { it.toDomain() }
    }

    private inline fun runClockGuardedRecallTx(
        observedUtcMs: Long,
        tzOffsetMinutes: Int,
        crossinline persist: () -> Unit,
    ): CoreError.ClockRollbackDetected? {
        var rejected: StreakTransition.ClockRollbackRejected? = null
        database.transaction {
            val streakTransition =
                streakTracker.recordActivityInTx(
                    activityType = LearningActivityType.RECALL_RECORDED,
                    observedUtcMs = observedUtcMs,
                    tzOffsetMinutes = tzOffsetMinutes,
                )
            if (streakTransition is StreakTransition.ClockRollbackRejected) {
                rejected = streakTransition
                return@transaction
            }
            persist()
        }
        return rejected?.let { rollback ->
            CoreError.ClockRollbackDetected(
                observedUtcMs = rollback.observedUtcMs,
                highWaterUtcMs = rollback.highWaterUtcMs,
            )
        }
    }

    private fun persistRecallAndScheduleInTx(
        trackId: String,
        cardId: String,
        recallId: String,
        source: RecallSource,
        passed: Boolean,
        prevIntervalDays: Int,
        prevMastery: Mastery,
        nextSchedule: com.wordway.shared.core.cards.CardSchedule,
        nowUtcMs: Long,
        todayLocalDay: String,
    ) {
        database.cardsQueries.updateCardSchedule(
            stability = nextSchedule.stability,
            difficulty_fsrs = nextSchedule.difficultyFsrs,
            interval_days = nextSchedule.intervalDays.toLong(),
            due_local_day = nextSchedule.dueLocalDay,
            last_review_local_day = nextSchedule.lastReviewLocalDay,
            last_interval_advanced_local_day = nextSchedule.lastIntervalAdvancedLocalDay,
            total_recalls = nextSchedule.totalRecalls.toLong(),
            has_non_pronunciation_pass = if (nextSchedule.hasNonPronunciationPass) 1L else 0L,
            mastery = nextSchedule.mastery.name,
            updated_at_utc_ms = nowUtcMs,
            id = cardId,
            track_id = trackId,
        )
        database.recallsQueries.insertRecall(
            id = recallId,
            card_id = cardId,
            track_id = trackId,
            source = source.name,
            passed = if (passed) 1L else 0L,
            recorded_at_utc_ms = nowUtcMs,
            recorded_local_day = todayLocalDay,
            prev_interval_days = prevIntervalDays.toLong(),
            next_interval_days = nextSchedule.intervalDays.toLong(),
            prev_mastery = prevMastery.name,
            next_mastery = nextSchedule.mastery.name,
        )
        if (passed) {
            database.learnerProfileQueries.addLearnerXp(
                total_xp = XpProgress.XP_PER_PASSING_RECALL.toLong(),
                updated_at_utc_ms = nowUtcMs,
                id = learnerId,
            )
        }
    }
}

private fun Recalls.toDomain(): RecallRecord =
    RecallRecord(
        id = id,
        cardId = card_id,
        trackId = track_id,
        source = RecallSource.valueOf(source),
        passed = passed != 0L,
        recordedAtUtcMs = recorded_at_utc_ms,
        recordedLocalDay = recorded_local_day,
        prevIntervalDays = prev_interval_days.toInt(),
        nextIntervalDays = next_interval_days.toInt(),
        prevMastery = Mastery.valueOf(prev_mastery),
        nextMastery = Mastery.valueOf(next_mastery),
    )

private fun Pronunciation_attempts.toDomain(): PronunciationAttemptRecord =
    PronunciationAttemptRecord(
        id = id,
        cardId = card_id,
        trackId = track_id,
        band = Band.valueOf(band),
        assessment = assessment_json?.let { ContractCodec.decodePronunciationAssessment(it) },
        modelVersion = model_version,
        audioUri = audio_uri,
        recallId = recall_id,
        recordedAtUtcMs = recorded_at_utc_ms,
        recordedLocalDay = recorded_local_day,
    )
