package com.wordway.shared.core

import com.wordway.shared.core.progress.XpProgress
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/**
 * Shared completion celebration summary for Review sessions and Minigame rounds (ADR-0010).
 * Consumed identically by Android Compose and iOS SwiftUI celebration views.
 */
@Serializable
data class LearningSessionSummary(
    val completedCount: Int,
    val xpEarned: Int,
    val elapsedSeconds: Int,
    val accuracyPercent: Int,
    val streakDays: Int,
    val headlineVi: String,
    val subtitleVi: String,
) {
    companion object {
        const val XP_PER_REVIEW_ITEM: Int = 5
        const val XP_BONUS_PER_PASSED_REVIEW: Int = 5
        const val XP_PERFECT_BONUS: Int = 10
        const val MIN_PARTICIPATION_XP: Int = 5

        fun fromReview(
            reviewedCount: Int,
            passedCount: Int,
            elapsedSeconds: Int,
            streakDays: Int,
        ): LearningSessionSummary {
            val safeTotal = reviewedCount.coerceAtLeast(0)
            val safePassed = passedCount.coerceIn(0, safeTotal)
            val safeElapsed = elapsedSeconds.coerceAtLeast(0)
            val safeStreak = streakDays.coerceAtLeast(0)
            val accuracy = computeAccuracyPercent(correct = safePassed, total = safeTotal)
            val xp =
                if (safeTotal == 0) {
                    0
                } else {
                    safeTotal * XP_PER_REVIEW_ITEM +
                        safePassed * XP_BONUS_PER_PASSED_REVIEW +
                        if (accuracy == 100) XP_PERFECT_BONUS else 0
                }
            val headline =
                when {
                    safeTotal == 0 -> "Sẵn sàng cho phiên ôn tập mới!"
                    accuracy == 100 -> "Xuất sắc! Nhớ trọn bộ thẻ!"
                    accuracy >= 80 -> "Tuyệt vời! Hoàn thành phiên ôn tập!"
                    accuracy >= 50 -> "Làm tốt lắm! Bạn đang tiến bộ rõ rệt!"
                    else -> "Cố gắng tuyệt vời! Ôn thêm một chút nữa nhé!"
                }
            val subtitle =
                when {
                    safeTotal == 0 -> "Hãy thêm vài thẻ mới rồi quay lại ôn tập cùng Bé Cam nhé."
                    safeStreak > 0 ->
                        "Bạn nhớ $safePassed/$safeTotal thẻ và giữ vững chuỗi $safeStreak ngày học."
                    else ->
                        "Bạn nhớ $safePassed/$safeTotal thẻ trong phiên này. Tiếp tục phát huy nhé!"
                }
            return LearningSessionSummary(
                completedCount = safeTotal,
                xpEarned = xp,
                elapsedSeconds = safeElapsed,
                accuracyPercent = accuracy,
                streakDays = safeStreak,
                headlineVi = headline,
                subtitleVi = subtitle,
            )
        }

        fun fromMinigame(
            gameTitleVi: String,
            totalQuestions: Int,
            correctCount: Int,
            elapsedSeconds: Int,
            streakDays: Int,
        ): LearningSessionSummary {
            val cleanTitle = gameTitleVi.trim().ifEmpty { "Trò chơi ôn tập" }
            val safeTotal = totalQuestions.coerceAtLeast(0)
            val safeCorrect = correctCount.coerceIn(0, safeTotal)
            val safeElapsed = elapsedSeconds.coerceAtLeast(0)
            val safeStreak = streakDays.coerceAtLeast(0)
            val accuracy = computeAccuracyPercent(correct = safeCorrect, total = safeTotal)
            val xp =
                if (safeTotal == 0) {
                    0
                } else {
                    (
                        safeCorrect * XpProgress.XP_PER_MINIGAME_CORRECT +
                            if (accuracy == 100) XP_PERFECT_BONUS else 0
                    ).coerceAtLeast(MIN_PARTICIPATION_XP)
                }
            val headline =
                when {
                    safeTotal == 0 -> "Hoàn thành $cleanTitle!"
                    accuracy == 100 -> "Hoàn hảo! Phá đảo $cleanTitle!"
                    accuracy >= 80 -> "Tuyệt đỉnh! Hoàn thành $cleanTitle!"
                    accuracy >= 50 -> "Khá lắm! Đã hoàn thành $cleanTitle!"
                    else -> "Tốt lắm! Thử lại $cleanTitle để phá kỷ lục nhé!"
                }
            val subtitle =
                when {
                    safeTotal == 0 -> "Chọn thêm thẻ từ vựng để bắt đầu $cleanTitle cùng Bé Cam."
                    safeStreak > 0 ->
                        "Đúng $safeCorrect/$safeTotal câu · Chuỗi $safeStreak ngày học liên tiếp."
                    else ->
                        "Đúng $safeCorrect/$safeTotal câu. Mỗi lượt chơi giúp bạn nhớ từ lâu hơn!"
                }
            return LearningSessionSummary(
                completedCount = safeTotal,
                xpEarned = xp,
                elapsedSeconds = safeElapsed,
                accuracyPercent = accuracy,
                streakDays = safeStreak,
                headlineVi = headline,
                subtitleVi = subtitle,
            )
        }

        private fun computeAccuracyPercent(
            correct: Int,
            total: Int,
        ): Int {
            if (total <= 0) return 0
            return ((correct.toDouble() / total.toDouble()) * 100.0)
                .roundToInt()
                .coerceIn(0, 100)
        }
    }
}
