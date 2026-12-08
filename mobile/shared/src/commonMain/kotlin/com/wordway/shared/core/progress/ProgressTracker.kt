package com.wordway.shared.core.progress

import com.wordway.shared.contracts.Mastery
import com.wordway.shared.core.Clock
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
data class DailyGoal(
    val targetNewCardsPerDay: Int = DEFAULT_NEW_CARDS_TARGET,
    val targetRecallsPerDay: Int = DEFAULT_RECALLS_TARGET,
    val reminderHourLocal: Int? = 20,
) {
    companion object {
        const val DEFAULT_NEW_CARDS_TARGET = 5
        const val DEFAULT_RECALLS_TARGET = 10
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
    FIRST_10_CARDS,
    STREAK_7_DAYS,
    MASTERED_100_CARDS,
    FIRST_50_RECALLS,
}

@Serializable
data class PersonalMilestone(
    val id: PersonalMilestoneId,
    val titleVi: String,
    val unlocked: Boolean,
    val currentValue: Int,
    val targetValue: Int,
)

@Serializable
data class CefrEstimate(
    val rangeLabel: String,
    val masteredCount: Int,
    val disclaimerVi: String,
)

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
    val cefrEstimate: CefrEstimate,
    val retentionWindows: List<WindowRetentionMetric> = emptyList(),
) {
    fun retentionForWindow(windowDays: Int): WindowRetentionMetric? =
        retentionWindows.firstOrNull { it.windowDays == windowDays }
}

/**
 * Computes 100% offline Learning Progress analytics per Track (with cross-Track Streak)
 * directly from local SQLDelight persistence (EPIC-04: F-43..F-48, F-50).
 */
internal class ProgressTracker(
    private val database: WordwayDatabase,
    private val clock: Clock,
) {
    private var dailyGoal: DailyGoal = DailyGoal()

    fun currentDailyGoal(): DailyGoal = dailyGoal

    fun updateDailyGoal(goal: DailyGoal): DailyGoal {
        dailyGoal =
            DailyGoal(
                targetNewCardsPerDay = goal.targetNewCardsPerDay.coerceIn(1, 100),
                targetRecallsPerDay = goal.targetRecallsPerDay.coerceIn(1, 300),
                reminderHourLocal = goal.reminderHourLocal?.coerceIn(0, 23),
            )
        return dailyGoal
    }

    fun snapshot(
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

        val milestones =
            listOf(
                PersonalMilestone(
                    id = PersonalMilestoneId.FIRST_10_CARDS,
                    titleVi = "10 từ đầu tiên",
                    unlocked = trackCards.size >= 10,
                    currentValue = trackCards.size,
                    targetValue = 10,
                ),
                PersonalMilestone(
                    id = PersonalMilestoneId.STREAK_7_DAYS,
                    titleVi = "Chuỗi 7 ngày học liên tiếp",
                    unlocked = streak.longestCount >= 7,
                    currentValue = streak.longestCount,
                    targetValue = 7,
                ),
                PersonalMilestone(
                    id = PersonalMilestoneId.MASTERED_100_CARDS,
                    titleVi = "100 từ đã thuộc",
                    unlocked = masteredCount >= 100,
                    currentValue = masteredCount,
                    targetValue = 100,
                ),
                PersonalMilestone(
                    id = PersonalMilestoneId.FIRST_50_RECALLS,
                    titleVi = "50 lượt ôn tập hoàn thành",
                    unlocked = recalls.size >= 50,
                    currentValue = recalls.size,
                    targetValue = 50,
                ),
            )

        val goalMet =
            todaySavedCards >= dailyGoal.targetNewCardsPerDay ||
                todayRecalls >= dailyGoal.targetRecallsPerDay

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
            dailyGoal = dailyGoal,
            dailyGoalMet = goalMet,
            streak = streak,
            heatmapLast30Days = heatmap,
            topicBreakdown = topicBreakdown,
            weakestTopic = weakestTopic,
            tripBreakdown = tripBreakdown,
            milestones = milestones,
            cefrEstimate = estimateCefr(masteredCount),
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

    private fun estimateCefr(masteredCount: Int): CefrEstimate {
        val range =
            when {
                masteredCount < 100 -> "Pre-A1 – A1"
                masteredCount < 350 -> "A1 – A2"
                masteredCount < 800 -> "A2 – B1"
                masteredCount < 1600 -> "B1 – B2"
                else -> "B2 – C1"
            }
        return CefrEstimate(
            rangeLabel = range,
            masteredCount = masteredCount,
            disclaimerVi = "Ước lượng tham khảo dựa trên số thẻ đã thuộc, không phải kết quả thi CEFR.",
        )
    }

    companion object {
        val DEFAULT_RETENTION_WINDOWS = listOf(7, 15, 30)
    }
}
