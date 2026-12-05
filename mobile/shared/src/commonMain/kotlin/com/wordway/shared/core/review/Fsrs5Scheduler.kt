package com.wordway.shared.core.review

import com.wordway.shared.contracts.Mastery
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.cards.CardSchedule
import com.wordway.shared.core.cards.LocalDateCodec
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow

internal data class ScheduleTransition(
    val nextSchedule: CardSchedule,
    val intervalAdvanced: Boolean,
)

/**
 * Pure FSRS-5 spaced-repetition scheduler lifted verbatim from validated prototype
 * `prototype/fsrs-streak-sim` (`WordwayLearningModel`, Ticket #6).
 */
internal object Fsrs5Scheduler {
    // Standard open FSRS-5 default 19 weights (w0..w18), desired retention = 0.9
    private val FSRS5_W =
        doubleArrayOf(
            0.40255,
            1.18385,
            3.173,
            15.69105,
            7.1949,
            0.5345,
            1.4604,
            0.0046,
            1.54575,
            0.1192,
            1.01925,
            1.9395,
            0.11,
            0.29605,
            2.2698,
            0.2315,
            2.9898,
            0.51655,
            0.6621,
        )

    private const val DECAY = -0.5
    private const val FACTOR = 19.0 / 81.0 // ensures R(S, S) = 0.9
    private const val DESIRED_RETENTION = 0.9
    private const val MASTERED_INTERVAL_DAYS = 21
    private const val PRONUNCIATION_INTERVAL_CAP_DAYS = 20
    private const val SOFT_LAPSE_MAX_DAYS = 7

    private const val RATING_AGAIN = 1
    private const val RATING_GOOD = 3

    fun computeNextSchedule(
        current: CardSchedule,
        source: RecallSource,
        passed: Boolean,
        todayLocalDay: String,
    ): ScheduleTransition {
        val epochDay = LocalDateCodec.isoDateToEpochDay(todayLocalDay)
        val dueEpoch = LocalDateCodec.isoDateToEpochDay(current.dueLocalDay)
        val isDue = current.mastery == Mastery.NEW || epochDay >= dueEpoch
        val alreadyAdvancedToday = current.lastIntervalAdvancedLocalDay == todayLocalDay

        val prevMastery = current.mastery
        val prevInterval = current.intervalDays
        var nextStability = current.stability
        var nextDifficulty = current.difficultyFsrs
        var nextInterval = current.intervalDays
        var nextDueLocalDay = current.dueLocalDay
        var nextLastAdvanced = current.lastIntervalAdvancedLocalDay

        if (!passed) {
            // Failure on REVIEW or MINIGAME
            val elapsedDays =
                current.lastReviewLocalDay?.let { lastDay ->
                    maxOf(0L, epochDay - LocalDateCodec.isoDateToEpochDay(lastDay))
                } ?: 0L
            if (current.totalRecalls == 0) {
                nextStability = initStability(RATING_AGAIN)
                nextDifficulty = initDifficulty(RATING_AGAIN)
            } else {
                val retrievability = retrievability(elapsedDays.toDouble(), current.stability)
                nextDifficulty = nextDifficulty(current.difficultyFsrs, RATING_AGAIN)
                nextStability = nextForgetStability(nextDifficulty, current.stability, retrievability)
            }

            if (prevMastery == Mastery.MASTERED) {
                // Soft lapse from MASTERED: min(7, max(1, floor(0.25 * prevInterval))), syncing stability.
                nextInterval = minOf(SOFT_LAPSE_MAX_DAYS, maxOf(1, floor(0.25 * prevInterval).toInt()))
                nextStability = maxOf(nextStability, nextInterval.toDouble())
            } else {
                nextInterval = 1
            }
            nextDueLocalDay = LocalDateCodec.addDays(todayLocalDay, nextInterval)
            nextLastAdvanced = todayLocalDay
        } else if (isDue && !alreadyAdvancedToday) {
            val sourceWeight = sourceDeltaWeight(source)
            val rawFsrsInterval =
                if (current.totalRecalls == 0) {
                    nextStability = initStability(RATING_GOOD)
                    nextDifficulty = initDifficulty(RATING_GOOD)
                    intervalFromStability(nextStability)
                } else {
                    val elapsedDays =
                        current.lastReviewLocalDay?.let { lastDay ->
                            maxOf(1L, epochDay - LocalDateCodec.isoDateToEpochDay(lastDay))
                        } ?: maxOf(1, prevInterval).toLong()
                    val retrievability = retrievability(elapsedDays.toDouble(), current.stability)
                    nextDifficulty = nextDifficulty(current.difficultyFsrs, RATING_GOOD)
                    nextStability = nextRecallStability(nextDifficulty, current.stability, retrievability, RATING_GOOD)
                    maxOf(prevInterval + 1, intervalFromStability(nextStability))
                }

            // Apply source weight to interval GAIN (delta), never to rawFsrsInterval,
            // so 0.5x / 0.7x never shrinks an existing interval on a passing recall.
            val delta = maxOf(1, rawFsrsInterval - prevInterval)
            val weightedDelta = maxOf(1, roundHalfUpToInt(delta * sourceWeight))
            val candidateInterval = prevInterval + weightedDelta

            if (source == RecallSource.PRONUNCIATION) {
                if (prevMastery == Mastery.MASTERED) {
                    // Already MASTERED (>=21d): do not shrink; gently refresh due date.
                    nextInterval = prevInterval
                } else {
                    val capped = minOf(PRONUNCIATION_INTERVAL_CAP_DAYS, candidateInterval)
                    nextInterval = maxOf(prevInterval, capped)
                    nextStability = minOf(nextStability, nextInterval.toDouble())
                }
            } else {
                nextInterval = candidateInterval
                if (sourceWeight < 1.0) {
                    nextStability = maxOf(0.5, nextInterval.toDouble())
                }
            }
            nextDueLocalDay = LocalDateCodec.addDays(todayLocalDay, nextInterval)
            nextLastAdvanced = todayLocalDay
        }

        val intervalAdvanced = passed && nextInterval > prevInterval

        val nextTotalRecalls = current.totalRecalls + 1
        val nextHasNonPronunciationPass =
            current.hasNonPronunciationPass || (passed && source != RecallSource.PRONUNCIATION)
        val nextMastery =
            computeMastery(
                totalRecalls = nextTotalRecalls,
                intervalDays = nextInterval,
                hasNonPronunciationPass = nextHasNonPronunciationPass,
            )

        val nextSchedule =
            CardSchedule(
                stability = roundToTwoDecimals(nextStability),
                difficultyFsrs = roundToTwoDecimals(nextDifficulty),
                intervalDays = nextInterval,
                dueLocalDay = nextDueLocalDay,
                lastReviewLocalDay = todayLocalDay,
                lastIntervalAdvancedLocalDay = nextLastAdvanced,
                totalRecalls = nextTotalRecalls,
                hasNonPronunciationPass = nextHasNonPronunciationPass,
                mastery = nextMastery,
            )
        return ScheduleTransition(
            nextSchedule = nextSchedule,
            intervalAdvanced = intervalAdvanced,
        )
    }

    private fun sourceDeltaWeight(source: RecallSource): Double =
        when (source) {
            RecallSource.REVIEW -> 1.0
            RecallSource.MINIGAME -> 0.7
            RecallSource.PRONUNCIATION -> 0.5
        }

    fun computeMastery(
        totalRecalls: Int,
        intervalDays: Int,
        hasNonPronunciationPass: Boolean,
    ): Mastery =
        when {
            totalRecalls == 0 -> Mastery.NEW
            intervalDays >= MASTERED_INTERVAL_DAYS && hasNonPronunciationPass -> Mastery.MASTERED
            else -> Mastery.LEARNING
        }

    fun retrievability(
        elapsedDays: Double,
        stability: Double,
    ): Double {
        if (stability <= 0.0) return 0.0
        return (1.0 + FACTOR * (maxOf(0.0, elapsedDays) / stability)).pow(DECAY)
    }

    fun retrievabilityForSchedule(
        schedule: CardSchedule,
        todayLocalDay: String,
    ): Double {
        if (schedule.stability <= 0.0) return 0.0
        val todayEpoch = LocalDateCodec.isoDateToEpochDay(todayLocalDay)
        val elapsedDays =
            schedule.lastReviewLocalDay?.let { lastDay ->
                maxOf(0L, todayEpoch - LocalDateCodec.isoDateToEpochDay(lastDay))
            } ?: run {
                val inferredLastEpoch =
                    LocalDateCodec.isoDateToEpochDay(schedule.dueLocalDay) - schedule.intervalDays.toLong()
                maxOf(0L, todayEpoch - inferredLastEpoch)
            }
        return retrievability(elapsedDays.toDouble(), schedule.stability)
    }

    private fun initStability(rating: Int): Double = maxOf(0.1, FSRS5_W[rating - 1])

    private fun initDifficulty(rating: Int): Double =
        (FSRS5_W[4] - exp(FSRS5_W[5] * (rating - 1)) + 1.0).coerceIn(1.0, 10.0)

    private fun nextDifficulty(
        d: Double,
        rating: Int,
    ): Double {
        val deltaD = -FSRS5_W[6] * (rating - 3)
        val dNext = d + deltaD * ((10.0 - d) / 9.0)
        val d0Good = initDifficulty(RATING_GOOD)
        return (FSRS5_W[7] * d0Good + (1.0 - FSRS5_W[7]) * dNext).coerceIn(1.0, 10.0)
    }

    private fun nextRecallStability(
        d: Double,
        s: Double,
        r: Double,
        rating: Int,
    ): Double {
        val hardPenalty = if (rating == 2) FSRS5_W[15] else 1.0
        val easyBonus = if (rating == 4) FSRS5_W[16] else 1.0
        val sInc =
            exp(FSRS5_W[8]) *
                (11.0 - d) *
                s.pow(-FSRS5_W[9]) *
                (exp((1.0 - r) * FSRS5_W[10]) - 1.0) *
                hardPenalty *
                easyBonus
        return maxOf(0.1, s * (1.0 + sInc))
    }

    private fun nextForgetStability(
        d: Double,
        s: Double,
        r: Double,
    ): Double =
        maxOf(
            0.1,
            FSRS5_W[11] *
                d.pow(-FSRS5_W[12]) *
                ((s + 1.0).pow(FSRS5_W[13]) - 1.0) *
                exp((1.0 - r) * FSRS5_W[14]),
        )

    private fun intervalFromStability(s: Double): Int {
        val raw = (s / FACTOR) * (DESIRED_RETENTION.pow(1.0 / DECAY) - 1.0)
        return maxOf(1, roundHalfUpToInt(raw))
    }

    private fun roundHalfUpToInt(value: Double): Int = floor(value + 0.5).toInt()

    private fun roundToTwoDecimals(value: Double): Double = floor(value * 100.0 + 0.5) / 100.0
}
