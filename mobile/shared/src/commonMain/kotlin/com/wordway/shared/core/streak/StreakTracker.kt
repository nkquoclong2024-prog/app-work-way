package com.wordway.shared.core.streak

import com.wordway.shared.core.Clock
import com.wordway.shared.db.Learning_days
import com.wordway.shared.db.WordwayDatabase

internal class StreakTracker(
    private val database: WordwayDatabase,
    private val learnerId: String,
    private val clock: Clock,
) {
    fun currentStreak(observedUtcMs: Long = clock.utcMs): StreakState {
        val row =
            database.streakStateQueries
                .selectStreakStateByLearner(learnerId)
                .executeAsOneOrNull()
                ?: return StreakState()
        val highWater = row.high_water_utc_ms
        return StreakState(
            currentCount = row.current_count.toInt(),
            longestCount = row.longest_count.toInt(),
            lastLearningDay = row.last_learning_day,
            lastLearningUtcMs = row.last_learning_utc_ms,
            highWaterUtcMs = highWater,
            clockRollbackDetected =
                StreakEngine.isClockRolledBack(
                    highWaterUtcMs = highWater,
                    observedUtcMs = observedUtcMs,
                ),
        )
    }

    fun learningDays(): List<LearningDay> =
        database.streakStateQueries
            .selectLearningDaysByLearner(learnerId)
            .executeAsList()
            .map { it.toDomain() }

    /**
     * Evaluates and persists a cross-Track learning activity inside an active SQLite transaction.
     * On clock rollback beyond tolerance, performs zero writes to `streak_state` and `learning_days`
     * and returns [StreakTransition.ClockRollbackRejected].
     */
    fun recordActivityInTx(
        activityType: LearningActivityType,
        observedUtcMs: Long = clock.utcMs,
        tzOffsetMinutes: Int = clock.tzOffsetMinutes,
    ): StreakTransition {
        val current = currentStreak(observedUtcMs = observedUtcMs)
        val transition =
            StreakEngine.evaluateActivity(
                current = current,
                observedUtcMs = observedUtcMs,
                tzOffsetMinutes = tzOffsetMinutes,
            )
        return when (transition) {
            is StreakTransition.ClockRollbackRejected -> transition
            is StreakTransition.Accepted -> {
                val next = transition.nextState
                database.streakStateQueries.upsertStreakState(
                    learner_id = learnerId,
                    current_count = next.currentCount.toLong(),
                    longest_count = next.longestCount.toLong(),
                    last_learning_day = next.lastLearningDay,
                    last_learning_utc_ms = next.lastLearningUtcMs,
                    high_water_utc_ms = next.highWaterUtcMs,
                    updated_at_utc_ms = observedUtcMs,
                )
                upsertLearningDayInTx(
                    localDay = transition.activityLocalDay,
                    activityType = activityType,
                    activityUtcMs = transition.activityUtcMs,
                )
                transition
            }
        }
    }

    private fun upsertLearningDayInTx(
        localDay: String,
        activityType: LearningActivityType,
        activityUtcMs: Long,
    ) {
        val existing =
            database.streakStateQueries
                .selectLearningDayByLearnerAndDay(
                    learner_id = learnerId,
                    local_day = localDay,
                ).executeAsOneOrNull()
        val savedDelta = if (activityType == LearningActivityType.CARD_SAVED) 1L else 0L
        val recallDelta = if (activityType == LearningActivityType.RECALL_RECORDED) 1L else 0L

        if (existing == null) {
            database.streakStateQueries.insertLearningDay(
                learner_id = learnerId,
                local_day = localDay,
                saved_card_count = savedDelta,
                recall_count = recallDelta,
                first_activity_utc_ms = activityUtcMs,
                last_activity_utc_ms = activityUtcMs,
            )
        } else {
            database.streakStateQueries.updateLearningDay(
                saved_card_count = existing.saved_card_count + savedDelta,
                recall_count = existing.recall_count + recallDelta,
                last_activity_utc_ms = maxOf(existing.last_activity_utc_ms, activityUtcMs),
                learner_id = learnerId,
                local_day = localDay,
            )
        }
    }
}

private fun Learning_days.toDomain(): LearningDay =
    LearningDay(
        localDay = local_day,
        savedCardCount = saved_card_count.toInt(),
        recallCount = recall_count.toInt(),
        firstActivityUtcMs = first_activity_utc_ms,
        lastActivityUtcMs = last_activity_utc_ms,
    )
