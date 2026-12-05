package com.wordway.shared.core.streak

import kotlinx.serialization.Serializable

@Serializable
enum class LearningActivityType {
    CARD_SAVED,
    RECALL_RECORDED,
}

@Serializable
data class StreakState(
    val currentCount: Int = 0,
    val longestCount: Int = 0,
    val lastLearningDay: String? = null,
    val lastLearningUtcMs: Long? = null,
    val highWaterUtcMs: Long? = null,
    val clockRollbackDetected: Boolean = false,
)

@Serializable
data class LearningDay(
    val localDay: String,
    val savedCardCount: Int,
    val recallCount: Int,
    val firstActivityUtcMs: Long,
    val lastActivityUtcMs: Long,
) {
    val totalActivities: Int
        get() = savedCardCount + recallCount
}
