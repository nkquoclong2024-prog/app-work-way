package com.wordway.shared.core.streak

import com.wordway.shared.core.cards.LocalDateCodec

internal enum class StreakTransitionReason {
    STARTED,
    SAME_DAY,
    WESTBOUND_DATELINE,
    CONSECUTIVE_DAY,
    EASTBOUND_TIMEZONE_GRACE,
    RESET_AFTER_GAP,
}

internal sealed interface StreakTransition {
    data class ClockRollbackRejected(
        val observedUtcMs: Long,
        val highWaterUtcMs: Long,
    ) : StreakTransition

    data class Accepted(
        val nextState: StreakState,
        val activityLocalDay: String,
        val activityUtcMs: Long,
        val reason: StreakTransitionReason,
    ) : StreakTransition
}

/**
 * Pure timezone-safe Streak & clock-rollback state machine ported verbatim from the
 * validated prototype `prototype/fsrs-streak-sim` (`recordLearningActivity`, Ticket #6 / EC-28 / AC-04.3).
 */
internal object StreakEngine {
    const val TIMEZONE_GRACE_HOURS: Int = 36
    const val TIMEZONE_GRACE_MS: Long = 36L * 60L * 60L * 1_000L
    const val CLOCK_ROLLBACK_TOLERANCE_MS: Long = 5L * 60L * 1_000L

    fun isClockRolledBack(
        highWaterUtcMs: Long?,
        observedUtcMs: Long,
    ): Boolean = highWaterUtcMs != null && observedUtcMs < highWaterUtcMs - CLOCK_ROLLBACK_TOLERANCE_MS

    fun evaluateActivity(
        current: StreakState,
        observedUtcMs: Long,
        tzOffsetMinutes: Int,
    ): StreakTransition {
        val highWater = current.highWaterUtcMs
        if (highWater != null && observedUtcMs < highWater - CLOCK_ROLLBACK_TOLERANCE_MS) {
            return StreakTransition.ClockRollbackRejected(
                observedUtcMs = observedUtcMs,
                highWaterUtcMs = highWater,
            )
        }

        val localDay = LocalDateCodec.localDateString(observedUtcMs, tzOffsetMinutes)
        val epochDay = LocalDateCodec.localEpochDay(observedUtcMs, tzOffsetMinutes)
        val nextHighWater = if (highWater == null) observedUtcMs else maxOf(highWater, observedUtcMs)

        val lastLearningDay = current.lastLearningDay
        val lastLearningUtcMs = current.lastLearningUtcMs
        if (lastLearningDay == null || lastLearningUtcMs == null) {
            val nextCount = 1
            return StreakTransition.Accepted(
                nextState =
                    StreakState(
                        currentCount = nextCount,
                        longestCount = maxOf(current.longestCount, nextCount),
                        lastLearningDay = localDay,
                        lastLearningUtcMs = observedUtcMs,
                        highWaterUtcMs = nextHighWater,
                        clockRollbackDetected = false,
                    ),
                activityLocalDay = localDay,
                activityUtcMs = observedUtcMs,
                reason = StreakTransitionReason.STARTED,
            )
        }

        val prevEpoch = LocalDateCodec.isoDateToEpochDay(lastLearningDay)
        val dayDiff = epochDay - prevEpoch
        val elapsedUtcMs = observedUtcMs - lastLearningUtcMs
        val nextLastLearningUtcMs = maxOf(lastLearningUtcMs, observedUtcMs)

        // Same local day OR westbound dateline crossing where real UTC moved forward.
        // Preserve lastLearningDay at the max local day to prevent double-incrementing on the repeated calendar day
        // while keeping subsequent consecutive days sound.
        if (dayDiff <= 0L) {
            return StreakTransition.Accepted(
                nextState =
                    StreakState(
                        currentCount = current.currentCount,
                        longestCount = maxOf(current.longestCount, current.currentCount),
                        lastLearningDay = lastLearningDay,
                        lastLearningUtcMs = nextLastLearningUtcMs,
                        highWaterUtcMs = nextHighWater,
                        clockRollbackDetected = false,
                    ),
                activityLocalDay = localDay,
                activityUtcMs = observedUtcMs,
                reason =
                    if (dayDiff < 0L) {
                        StreakTransitionReason.WESTBOUND_DATELINE
                    } else {
                        StreakTransitionReason.SAME_DAY
                    },
            )
        }

        // Next consecutive local day.
        if (dayDiff == 1L) {
            val nextCount = current.currentCount + 1
            return StreakTransition.Accepted(
                nextState =
                    StreakState(
                        currentCount = nextCount,
                        longestCount = maxOf(current.longestCount, nextCount),
                        lastLearningDay = localDay,
                        lastLearningUtcMs = nextLastLearningUtcMs,
                        highWaterUtcMs = nextHighWater,
                        clockRollbackDetected = false,
                    ),
                activityLocalDay = localDay,
                activityUtcMs = observedUtcMs,
                reason = StreakTransitionReason.CONSECUTIVE_DAY,
            )
        }

        // Eastbound timezone travel grace (EC-28 / AC-04.3): local calendar jumped by 2 days within <= 36h real UTC.
        if (dayDiff == 2L && elapsedUtcMs <= TIMEZONE_GRACE_MS) {
            val nextCount = current.currentCount + 1
            return StreakTransition.Accepted(
                nextState =
                    StreakState(
                        currentCount = nextCount,
                        longestCount = maxOf(current.longestCount, nextCount),
                        lastLearningDay = localDay,
                        lastLearningUtcMs = nextLastLearningUtcMs,
                        highWaterUtcMs = nextHighWater,
                        clockRollbackDetected = false,
                    ),
                activityLocalDay = localDay,
                activityUtcMs = observedUtcMs,
                reason = StreakTransitionReason.EASTBOUND_TIMEZONE_GRACE,
            )
        }

        // Genuine gap (> 1 day and outside eastbound 36h grace): reset Streak to 1 for today while preserving longestCount.
        val resetCount = 1
        return StreakTransition.Accepted(
            nextState =
                StreakState(
                    currentCount = resetCount,
                    longestCount = maxOf(current.longestCount, resetCount),
                    lastLearningDay = localDay,
                    lastLearningUtcMs = nextLastLearningUtcMs,
                    highWaterUtcMs = nextHighWater,
                    clockRollbackDetected = false,
                ),
            activityLocalDay = localDay,
            activityUtcMs = observedUtcMs,
            reason = StreakTransitionReason.RESET_AFTER_GAP,
        )
    }
}
