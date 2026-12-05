package com.wordway.shared.core.moments

import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.core.Level
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.TermNormalizer
import kotlin.math.abs

/**
 * Strictly on-device Discover feed ranker (PRD F-88, F-89, EC-41, AC-08.2, AC-08.4).
 * Ranks server-fetched 50-item batches using local Collection Topics, active Track Level,
 * recency, and community-first weighting while filtering out `seen_moment_ids` and
 * non-matching languages — ensuring zero Collection or Level data ever leaves the device.
 */
object DiscoverRanker {
    private const val COMMUNITY_PRIORITY_BONUS = 50.0
    private const val MAX_TOPIC_BONUS = 45.0
    private const val RECENCY_WINDOW_MS = 14L * 24L * 60L * 60L * 1000L
    private const val MAX_RECENCY_BONUS = 15.0
    private const val KNOWN_TERM_PENALTY = 10.0

    fun rank(
        batch: List<DiscoverMoment>,
        targetLanguage: TargetLanguage,
        trackLevel: Level,
        localCards: List<Card>,
        seenMomentIds: Set<String>,
        nowUtcMs: Long,
    ): List<DiscoverMoment> {
        val eligible =
            batch.filter { item ->
                item.targetLanguage == targetLanguage && item.momentId !in seenMomentIds
            }
        if (eligible.isEmpty()) {
            return emptyList()
        }

        val topicCounts = buildTopicFrequencyMap(localCards)
        val maxTopicCount = topicCounts.values.maxOrNull()?.coerceAtLeast(1) ?: 1
        val existingTerms = localCards.map { it.canonicalTerm }.toSet()
        val hasCommunityMoments = eligible.any { !it.isOfficialSeed }
        val targetRank = levelOrder(trackLevel)

        return eligible
            .map { item ->
                val score =
                    computeScore(
                        item = item,
                        targetLanguage = targetLanguage,
                        targetLevelRank = targetRank,
                        topicCounts = topicCounts,
                        maxTopicCount = maxTopicCount,
                        existingTerms = existingTerms,
                        hasCommunityMoments = hasCommunityMoments,
                        nowUtcMs = nowUtcMs,
                    )
                item to score
            }.sortedWith(
                compareByDescending<Pair<DiscoverMoment, Double>> { it.second }
                    .thenByDescending { it.first.approvedAtUtcMs }
                    .thenBy { it.first.momentId },
            ).map { it.first }
    }

    private fun computeScore(
        item: DiscoverMoment,
        targetLanguage: TargetLanguage,
        targetLevelRank: Int,
        topicCounts: Map<String, Int>,
        maxTopicCount: Int,
        existingTerms: Set<String>,
        hasCommunityMoments: Boolean,
        nowUtcMs: Long,
    ): Double {
        var score = 0.0

        // EC-41: Deprioritize official "Từ Wordway" seeds automatically once community Moments exist.
        if (hasCommunityMoments && !item.isOfficialSeed) {
            score += COMMUNITY_PRIORITY_BONUS
        }

        // F-88: Topic overlap with local Collection.
        val normalizedTopic = item.topic.trim().lowercase()
        val topicFreq = topicCounts[normalizedTopic] ?: 0
        if (topicFreq > 0) {
            score += (topicFreq.toDouble() / maxTopicCount.toDouble()) * MAX_TOPIC_BONUS
        }

        // F-88: CEFR Difficulty proximity to active Track Level.
        val diffDistance = abs(difficultyOrder(item.difficulty) - targetLevelRank)
        score +=
            when (diffDistance) {
                0 -> 35.0
                1 -> 25.0
                2 -> 12.0
                else -> 0.0
            }

        // F-88: Recency boost over 14 days.
        val ageMs = (nowUtcMs - item.approvedAtUtcMs).coerceAtLeast(0L)
        if (ageMs < RECENCY_WINDOW_MS) {
            val freshness = 1.0 - (ageMs.toDouble() / RECENCY_WINDOW_MS.toDouble())
            score += freshness * MAX_RECENCY_BONUS
        }

        // Slightly down-rank words already present in Learner's local Collection.
        val canonical = TermNormalizer.normalizeCanonicalTerm(item.term, targetLanguage)
        if (canonical in existingTerms) {
            score -= KNOWN_TERM_PENALTY
        }

        return score
    }

    private fun buildTopicFrequencyMap(cards: List<Card>): Map<String, Int> {
        val counts = mutableMapOf<String, Int>()
        cards.forEach { card ->
            val key =
                card.topic
                    ?.name
                    ?.trim()
                    ?.lowercase()
            if (!key.isNullOrEmpty()) {
                counts[key] = (counts[key] ?: 0) + 1
            }
        }
        return counts
    }

    private fun levelOrder(level: Level): Int =
        when (level) {
            Level.A1 -> 0
            Level.A2 -> 1
            Level.B1 -> 2
            Level.B2 -> 3
            Level.C1 -> 4
        }

    private fun difficultyOrder(difficulty: Difficulty): Int =
        when (difficulty) {
            Difficulty.A1 -> 0
            Difficulty.A2 -> 1
            Difficulty.B1 -> 2
            Difficulty.B2 -> 3
            Difficulty.C1 -> 4
            Difficulty.C2 -> 5
        }
}
