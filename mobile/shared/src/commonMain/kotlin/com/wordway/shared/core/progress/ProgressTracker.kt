package com.wordway.shared.core.progress

import com.wordway.shared.contracts.Mastery
import com.wordway.shared.core.Clock
import com.wordway.shared.core.Learner
import com.wordway.shared.core.Level
import com.wordway.shared.core.ProficiencyScale
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.Track
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.LocalDateCodec
import com.wordway.shared.core.cards.Trip
import com.wordway.shared.core.streak.LearningDay
import com.wordway.shared.core.streak.StreakState
import com.wordway.shared.db.Recalls
import com.wordway.shared.db.WordwayDatabase
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

@Serializable
data class XpProgress(
    val totalXp: Int,
    val level: Int,
    val xpIntoCurrentLevel: Int,
    val xpRequiredForNextLevel: Int,
) {
    val progressFraction: Float
        get() =
            if (xpRequiredForNextLevel <= 0) {
                0f
            } else {
                (xpIntoCurrentLevel.toFloat() / xpRequiredForNextLevel.toFloat()).coerceIn(0f, 1f)
            }

    companion object {
        const val XP_PER_LEVEL_STEP: Int = 100
        const val XP_PER_NEW_CARD: Int = 15
        const val XP_PER_PASSING_RECALL: Int = 10
        const val XP_PER_MINIGAME_CORRECT: Int = 10
        const val XP_PERFECT_ROUND_BONUS: Int = 10

        fun fromTotalXp(totalXp: Int): XpProgress {
            val safeTotal = totalXp.coerceAtLeast(0)
            var currentLevel = 1
            var remaining = safeTotal
            while (remaining >= XP_PER_LEVEL_STEP * currentLevel) {
                remaining -= XP_PER_LEVEL_STEP * currentLevel
                currentLevel += 1
            }
            return XpProgress(
                totalXp = safeTotal,
                level = currentLevel,
                xpIntoCurrentLevel = remaining,
                xpRequiredForNextLevel = XP_PER_LEVEL_STEP * currentLevel,
            )
        }
    }
}

@Serializable
data class DailyGoal(
    val targetNewCardsPerDay: Int = DEFAULT_NEW_CARDS_TARGET,
    val targetRecallsPerDay: Int = DEFAULT_RECALLS_TARGET,
    val reminderHourLocal: Int? = 20,
) {
    companion object {
        const val DEFAULT_NEW_CARDS_TARGET = 5
        const val DEFAULT_RECALLS_TARGET = 10

        fun dailyGoalForMinutes(
            minutes: Int,
            reminderHourLocal: Int? = 20,
        ): DailyGoal =
            when (minutes) {
                5 ->
                    DailyGoal(
                        targetNewCardsPerDay = 3,
                        targetRecallsPerDay = 5,
                        reminderHourLocal = reminderHourLocal,
                    )
                10 ->
                    DailyGoal(
                        targetNewCardsPerDay = 5,
                        targetRecallsPerDay = 10,
                        reminderHourLocal = reminderHourLocal,
                    )
                15 ->
                    DailyGoal(
                        targetNewCardsPerDay = 8,
                        targetRecallsPerDay = 15,
                        reminderHourLocal = reminderHourLocal,
                    )
                20 ->
                    DailyGoal(
                        targetNewCardsPerDay = 10,
                        targetRecallsPerDay = 20,
                        reminderHourLocal = reminderHourLocal,
                    )
                else ->
                    DailyGoal(
                        targetNewCardsPerDay = DEFAULT_NEW_CARDS_TARGET,
                        targetRecallsPerDay = DEFAULT_RECALLS_TARGET,
                        reminderHourLocal = reminderHourLocal,
                    )
            }
    }
}

@Serializable
data class HeatmapCell(
    val localDay: String,
    val cardsSaved: Int,
    val recallsCompleted: Int,
    val isLearningDay: Boolean,
)

@Serializable
data class TopicProgress(
    val topicName: String,
    val totalCards: Int,
    val masteredCards: Int,
    val dueCards: Int,
    val needsAttention: Boolean,
)

@Serializable
data class TripProgress(
    val tripId: String,
    val tripName: String,
    val totalCards: Int,
    val masteredCards: Int,
)

@Serializable
enum class PersonalMilestoneId {
    SAVED_CARDS,
    STREAK_DAYS,
    MASTERED_FOR_LEVEL,
    COMPLETED_RECALLS,
}

@Serializable
data class PersonalMilestone(
    val id: PersonalMilestoneId,
    val titleVi: String,
    val unlocked: Boolean,
    val currentValue: Int,
    val targetValue: Int,
    val tierIndex: Int = 1,
    val isMaxTier: Boolean = false,
) {
    val progressFraction: Float
        get() =
            if (targetValue <= 0) {
                0f
            } else {
                (currentValue.toFloat() / targetValue.toFloat()).coerceIn(0f, 1f)
            }
}

@Serializable
data class WindowRetentionMetric(
    val windowDays: Int,
    val startLocalDay: String,
    val endLocalDay: String,
    val totalRecalls: Int,
    val passedRecalls: Int,
    val reviewedCardCount: Int,
    val cardsSavedCount: Int,
    val activeLearningDays: Int,
    val retentionPercent: Int,
)

@Serializable
data class ProgressSnapshot(
    val savedCardsTotal: Int,
    val newCardsCount: Int,
    val learningCardsCount: Int,
    val masteredCardsCount: Int,
    val todaySavedCards: Int,
    val todayRecallsCount: Int,
    val weekRecallsCount: Int,
    val monthRecallsCount: Int,
    val totalRecallsCount: Int,
    val completedAsksCount: Int,
    val dailyGoal: DailyGoal,
    val dailyGoalMet: Boolean,
    val streak: StreakState,
    val heatmapLast30Days: List<HeatmapCell>,
    val topicBreakdown: List<TopicProgress>,
    val weakestTopic: TopicProgress?,
    val tripBreakdown: List<TripProgress>,
    val milestones: List<PersonalMilestone>,
    val xpProgress: XpProgress,
    val targetLevel: Level,
    val retentionWindows: List<WindowRetentionMetric> = emptyList(),
) {
    fun retentionForWindow(windowDays: Int): WindowRetentionMetric? =
        retentionWindows.firstOrNull { it.windowDays == windowDays }
}

/**
 * Computes 100% offline Learning Progress analytics per Track (with cross-Track Streak and persisted
 * Learner XP levels) directly from local SQLDelight persistence (EPIC-04, ADR-0012).
 */
internal class ProgressTracker(
    private val database: WordwayDatabase,
    private val clock: Clock,
) {
    private var explicitDailyGoalOverride: DailyGoal? = null
    private var overrideBoundMinutes: Int? = null

    fun currentDailyGoal(dailyGoalMinutes: Int = Learner.DEFAULT_DAILY_GOAL_MINUTES): DailyGoal {
        val override = explicitDailyGoalOverride
        return if (override != null && overrideBoundMinutes == dailyGoalMinutes) {
            override
        } else {
            DailyGoal.dailyGoalForMinutes(dailyGoalMinutes)
        }
    }

    fun updateDailyGoal(
        goal: DailyGoal,
        currentDailyGoalMinutes: Int = Learner.DEFAULT_DAILY_GOAL_MINUTES,
    ): DailyGoal {
        val sanitized =
            DailyGoal(
                targetNewCardsPerDay = goal.targetNewCardsPerDay.coerceIn(1, 100),
                targetRecallsPerDay = goal.targetRecallsPerDay.coerceIn(1, 300),
                reminderHourLocal = goal.reminderHourLocal?.coerceIn(0, 23),
            )
        explicitDailyGoalOverride = sanitized
        overrideBoundMinutes = currentDailyGoalMinutes
        return sanitized
    }

    fun clearExplicitDailyGoalOverride() {
        explicitDailyGoalOverride = null
        overrideBoundMinutes = null
    }

    fun snapshot(
        learner: Learner,
        activeTrack: Track?,
        trackCards: List<Card>,
        trackTrips: List<Trip>,
        streak: StreakState,
        learningDays: List<LearningDay>,
    ): ProgressSnapshot {
        val today = LocalDateCodec.localDateString(clock)
        val todayEpochDay = LocalDateCodec.isoDateToEpochDay(today)
        val weekStartDay = LocalDateCodec.epochDayToIsoDate(todayEpochDay - 6L)
        val monthStartDay = LocalDateCodec.epochDayToIsoDate(todayEpochDay - 29L)

        val recalls =
            activeTrack
                ?.let { track ->
                    database.recallsQueries.selectRecallsByTrack(track.id).executeAsList()
                }.orEmpty()

        val completedAsks =
            activeTrack?.let { track ->
                database.asksQueries
                    .countCompletedAsksByTrack(track.id)
                    .executeAsOne()
                    .toInt()
            } ?: 0

        val todaySavedCards =
            trackCards.count { card ->
                LocalDateCodec.localDateString(card.createdAtUtcMs, clock.tzOffsetMinutes) == today
            }
        val todayRecalls = recalls.count { it.recorded_local_day == today }
        val weekRecalls = recalls.count { it.recorded_local_day >= weekStartDay && it.recorded_local_day <= today }
        val monthRecalls = recalls.count { it.recorded_local_day >= monthStartDay && it.recorded_local_day <= today }

        val newCount = trackCards.count { it.mastery == Mastery.NEW }
        val learningCount = trackCards.count { it.mastery == Mastery.LEARNING }
        val masteredCount = trackCards.count { it.mastery == Mastery.MASTERED }

        val learningDayByDate = learningDays.associateBy { it.localDay }
        val heatmap =
            (29 downTo 0).map { offset ->
                val day = LocalDateCodec.epochDayToIsoDate(todayEpochDay - offset.toLong())
                val ld = learningDayByDate[day]
                HeatmapCell(
                    localDay = day,
                    cardsSaved = ld?.savedCardCount ?: 0,
                    recallsCompleted = ld?.recallCount ?: 0,
                    isLearningDay = ld != null && ld.totalActivities > 0,
                )
            }

        val topicBreakdown =
            trackCards
                .groupBy { it.topic?.name ?: "Chưa phân loại" }
                .map { (name, cards) ->
                    val mastered = cards.count { it.mastery == Mastery.MASTERED }
                    val due = cards.count { it.isEligibleForReview && it.dueLocalDay <= today }
                    val ratio = if (cards.isEmpty()) 1.0 else mastered.toDouble() / cards.size.toDouble()
                    TopicProgress(
                        topicName = name,
                        totalCards = cards.size,
                        masteredCards = mastered,
                        dueCards = due,
                        needsAttention = due > 0 || ratio < 0.5,
                    )
                }.sortedWith(
                    compareByDescending<TopicProgress> { it.dueCards }
                        .thenBy { it.masteredCards.toDouble() / it.totalCards.coerceAtLeast(1) }
                        .thenBy { it.topicName },
                )

        val weakestTopic = topicBreakdown.firstOrNull { it.needsAttention }

        val tripById = trackTrips.associateBy { it.id }
        val tripBreakdown =
            trackCards
                .filter { it.tripId != null }
                .groupBy { requireNotNull(it.tripId) }
                .mapNotNull { (tripId, cards) ->
                    val trip = tripById[tripId] ?: return@mapNotNull null
                    TripProgress(
                        tripId = trip.id,
                        tripName = trip.name,
                        totalCards = cards.size,
                        masteredCards = cards.count { it.mastery == Mastery.MASTERED },
                    )
                }.sortedByDescending { it.totalCards }

        val targetLevel = activeTrack?.level ?: Level.A1
        val targetLanguage = activeTrack?.targetLanguage ?: TargetLanguage.EN
        val effectiveDailyGoal = currentDailyGoal(learner.dailyGoalMinutes)
        val milestones =
            listOf(
                buildTieredMilestone(
                    id = PersonalMilestoneId.SAVED_CARDS,
                    titleVi = "Từ vựng đã lưu",
                    rawValue = trackCards.size,
                    tiers = SAVED_CARDS_TIERS,
                ),
                buildTieredMilestone(
                    id = PersonalMilestoneId.STREAK_DAYS,
                    titleVi = "Chuỗi ngày học",
                    rawValue = streak.longestCount,
                    tiers = STREAK_DAYS_TIERS,
                ),
                buildTieredMilestone(
                    id = PersonalMilestoneId.MASTERED_FOR_LEVEL,
                    titleVi = "Từ đã thuộc (${ProficiencyScale.levelCode(targetLanguage, targetLevel)})",
                    rawValue = masteredCount,
                    tiers = masteredTiersForLevel(targetLevel),
                ),
                buildTieredMilestone(
                    id = PersonalMilestoneId.COMPLETED_RECALLS,
                    titleVi = "Lượt ôn tập hoàn thành",
                    rawValue = recalls.size,
                    tiers = COMPLETED_RECALLS_TIERS,
                ),
            )

        val goalMet =
            todaySavedCards >= effectiveDailyGoal.targetNewCardsPerDay ||
                todayRecalls >= effectiveDailyGoal.targetRecallsPerDay

        val retentionWindows =
            DEFAULT_RETENTION_WINDOWS.map { days ->
                buildWindowRetention(
                    windowDays = days,
                    today = today,
                    todayEpochDay = todayEpochDay,
                    recalls = recalls,
                    trackCards = trackCards,
                    learningDays = learningDays,
                )
            }

        return ProgressSnapshot(
            savedCardsTotal = trackCards.size,
            newCardsCount = newCount,
            learningCardsCount = learningCount,
            masteredCardsCount = masteredCount,
            todaySavedCards = todaySavedCards,
            todayRecallsCount = todayRecalls,
            weekRecallsCount = weekRecalls,
            monthRecallsCount = monthRecalls,
            totalRecallsCount = recalls.size,
            completedAsksCount = completedAsks,
            dailyGoal = effectiveDailyGoal,
            dailyGoalMet = goalMet,
            streak = streak,
            heatmapLast30Days = heatmap,
            topicBreakdown = topicBreakdown,
            weakestTopic = weakestTopic,
            tripBreakdown = tripBreakdown,
            milestones = milestones,
            xpProgress = XpProgress.fromTotalXp(learner.totalXp),
            targetLevel = targetLevel,
            retentionWindows = retentionWindows,
        )
    }

    fun computeWindowRetention(
        activeTrack: Track?,
        trackCards: List<Card>,
        learningDays: List<LearningDay>,
        windowDays: Int,
    ): WindowRetentionMetric {
        val clamped = windowDays.coerceIn(1, 365)
        val today = LocalDateCodec.localDateString(clock)
        val todayEpochDay = LocalDateCodec.isoDateToEpochDay(today)
        val recalls =
            activeTrack
                ?.let { track ->
                    database.recallsQueries.selectRecallsByTrack(track.id).executeAsList()
                }.orEmpty()
        return buildWindowRetention(
            windowDays = clamped,
            today = today,
            todayEpochDay = todayEpochDay,
            recalls = recalls,
            trackCards = trackCards,
            learningDays = learningDays,
        )
    }

    private fun buildWindowRetention(
        windowDays: Int,
        today: String,
        todayEpochDay: Long,
        recalls: List<Recalls>,
        trackCards: List<Card>,
        learningDays: List<LearningDay>,
    ): WindowRetentionMetric {
        val startDay = LocalDateCodec.epochDayToIsoDate(todayEpochDay - (windowDays - 1).toLong())
        val windowRecalls = recalls.filter { it.recorded_local_day in startDay..today }
        val totalRecalls = windowRecalls.size
        val passedRecalls = windowRecalls.count { it.passed != 0L }
        val reviewedCardCount = windowRecalls.map { it.card_id }.distinct().size
        val cardsSavedCount =
            trackCards.count { card ->
                val savedDay = LocalDateCodec.localDateString(card.createdAtUtcMs, clock.tzOffsetMinutes)
                savedDay in startDay..today
            }
        val activeLearningDays =
            learningDays.count { ld ->
                ld.localDay in startDay..today && ld.totalActivities > 0
            }
        val retentionPercent =
            if (totalRecalls > 0) {
                ((passedRecalls * 100.0) / totalRecalls.toDouble()).roundToInt().coerceIn(0, 100)
            } else {
                0
            }
        return WindowRetentionMetric(
            windowDays = windowDays,
            startLocalDay = startDay,
            endLocalDay = today,
            totalRecalls = totalRecalls,
            passedRecalls = passedRecalls,
            reviewedCardCount = reviewedCardCount,
            cardsSavedCount = cardsSavedCount,
            activeLearningDays = activeLearningDays,
            retentionPercent = retentionPercent,
        )
    }

    companion object {
        val DEFAULT_RETENTION_WINDOWS = listOf(7, 15, 30)
        val SAVED_CARDS_TIERS = listOf(10, 30, 100, 300, 1000)
        val STREAK_DAYS_TIERS = listOf(3, 7, 14, 30, 100)
        val COMPLETED_RECALLS_TIERS = listOf(20, 50, 150, 500, 1500)

        fun masteredTiersForLevel(level: Level): List<Int> =
            when (level) {
                Level.A1 -> listOf(25, 100)
                Level.A2 -> listOf(100, 350)
                Level.B1 -> listOf(350, 800)
                Level.B2 -> listOf(800, 1600)
                Level.C1 -> listOf(1600, 3000)
            }

        fun buildTieredMilestone(
            id: PersonalMilestoneId,
            titleVi: String,
            rawValue: Int,
            tiers: List<Int>,
        ): PersonalMilestone {
            require(tiers.isNotEmpty()) { "Milestone tiers must not be empty" }
            val safeValue = rawValue.coerceAtLeast(0)
            val nextIndex = tiers.indexOfFirst { tier -> tier > safeValue }
            return if (nextIndex >= 0) {
                PersonalMilestone(
                    id = id,
                    titleVi = titleVi,
                    unlocked = false,
                    currentValue = safeValue,
                    targetValue = tiers[nextIndex],
                    tierIndex = nextIndex + 1,
                    isMaxTier = false,
                )
            } else {
                val maxTarget = tiers.last()
                PersonalMilestone(
                    id = id,
                    titleVi = titleVi,
                    unlocked = true,
                    currentValue = minOf(safeValue, maxTarget),
                    targetValue = maxTarget,
                    tierIndex = tiers.size,
                    isMaxTier = true,
                )
            }
        }
    }
}
