package com.wordway.shared.core.cards

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.Mastery
import com.wordway.shared.contracts.PartOfSpeech
import kotlinx.serialization.Serializable

@Serializable
enum class CardCompleteness {
    COMPLETE,
    INCOMPLETE,
}

typealias CardOrigin = com.wordway.shared.contracts.CardOrigin

@Serializable
data class Topic(
    val id: String,
    val name: String,
)

@Serializable
data class Trip(
    val id: String,
    val trackId: String,
    val name: String,
    val startDate: String,
    val endDate: String?,
    val isActive: Boolean,
)

@Serializable
data class CardPhoto(
    val id: String,
    val cardId: String,
    val uri: String,
    val isCover: Boolean,
    val capturedAtUtcMs: Long,
    val lastShownAtUtcMs: Long?,
    val shownCount: Int,
)

@Serializable
data class CardSchedule(
    val stability: Double,
    val difficultyFsrs: Double,
    val intervalDays: Int,
    val dueLocalDay: String,
    val lastReviewLocalDay: String?,
    val lastIntervalAdvancedLocalDay: String?,
    val totalRecalls: Int,
    val hasNonPronunciationPass: Boolean,
    val mastery: Mastery,
) {
    companion object {
        fun initial(dueLocalDay: String): CardSchedule =
            CardSchedule(
                stability = 0.0,
                difficultyFsrs = 0.0,
                intervalDays = 0,
                dueLocalDay = dueLocalDay,
                lastReviewLocalDay = null,
                lastIntervalAdvancedLocalDay = null,
                totalRecalls = 0,
                hasNonPronunciationPass = false,
                mastery = Mastery.NEW,
            )

        /**
         * Returns the stronger review schedule per EC-13 / AC-02.3:
         * MASTERED > LEARNING > NEW, then longer intervalDays, then higher stability, then more recalls.
         */
        fun strongerOf(
            first: CardSchedule,
            second: CardSchedule,
        ): CardSchedule {
            val masteryDiff = masteryRank(first.mastery) - masteryRank(second.mastery)
            if (masteryDiff != 0) return if (masteryDiff > 0) first else second

            val intervalDiff = first.intervalDays - second.intervalDays
            if (intervalDiff != 0) return if (intervalDiff > 0) first else second

            val stabilityDiff = first.stability.compareTo(second.stability)
            if (stabilityDiff != 0) return if (stabilityDiff > 0) first else second

            val recallsDiff = first.totalRecalls - second.totalRecalls
            if (recallsDiff != 0) return if (recallsDiff > 0) first else second

            return second
        }

        private fun masteryRank(mastery: Mastery): Int =
            when (mastery) {
                Mastery.NEW -> 0
                Mastery.LEARNING -> 1
                Mastery.MASTERED -> 2
            }
    }
}

@Serializable
data class Card(
    val id: String,
    val trackId: String,
    val term: String,
    val canonicalTerm: String,
    val partOfSpeech: PartOfSpeech,
    val sense: String?,
    val phonetic: String?,
    val example: CardExample?,
    val topic: Topic?,
    val tripId: String?,
    val difficulty: Difficulty?,
    val completeness: CardCompleteness,
    val origin: CardOrigin,
    val isLearnerEdited: Boolean,
    val sourceSender: String?,
    val schedule: CardSchedule,
    val photos: List<CardPhoto>,
    val createdAtUtcMs: Long,
    val updatedAtUtcMs: Long,
) {
    val mastery: Mastery
        get() = schedule.mastery

    val dueLocalDay: String
        get() = schedule.dueLocalDay

    val coverPhoto: CardPhoto?
        get() = photos.firstOrNull { it.isCover } ?: photos.maxByOrNull { it.capturedAtUtcMs }

    val isIncomplete: Boolean
        get() = completeness == CardCompleteness.INCOMPLETE

    val isManual: Boolean
        get() = origin == CardOrigin.MANUAL

    val isEligibleForReview: Boolean
        get() = completeness == CardCompleteness.COMPLETE

    val isEligibleForMinigame: Boolean
        get() = completeness == CardCompleteness.COMPLETE

    val isEligibleForDirectMoment: Boolean
        get() = completeness == CardCompleteness.COMPLETE

    val isEligibleForPublicMoment: Boolean
        get() = completeness == CardCompleteness.COMPLETE && origin != CardOrigin.MANUAL
}

data class ManualCardInput(
    val term: String,
    val sense: String,
    val partOfSpeech: PartOfSpeech = PartOfSpeech.OTHER,
    val phonetic: String? = null,
    val example: CardExample? = null,
    val topicName: String? = null,
    val tripId: String? = null,
    val difficulty: Difficulty? = null,
    val photoUri: String? = null,
)

data class IncompleteCardInput(
    val term: String,
    val partOfSpeech: PartOfSpeech = PartOfSpeech.OTHER,
    val sense: String? = null,
    val phonetic: String? = null,
    val example: CardExample? = null,
    val topicName: String? = null,
    val tripId: String? = null,
    val difficulty: Difficulty? = null,
    val photoUri: String? = null,
    val origin: CardOrigin = CardOrigin.AI,
    val sourceSender: String? = null,
)

sealed interface DuplicateResolution {
    data object PromptOnSenseMismatch : DuplicateResolution

    data class MergeIntoExisting(
        val existingCardId: String,
    ) : DuplicateResolution

    data object CreateSeparateSense : DuplicateResolution
}

sealed interface SaveCardOutcome {
    data class Created(
        val card: Card,
    ) : SaveCardOutcome

    data class AutoMerged(
        val card: Card,
        val addedPhoto: CardPhoto?,
    ) : SaveCardOutcome

    data class MergedIntoExisting(
        val card: Card,
        val addedPhoto: CardPhoto?,
    ) : SaveCardOutcome

    data class DuplicateMatch(
        val canonicalTerm: String,
        val partOfSpeech: PartOfSpeech,
        val incomingSense: String,
        val existingCards: List<Card>,
    ) : SaveCardOutcome
}

data class CardEdit(
    val term: String? = null,
    val partOfSpeech: PartOfSpeech? = null,
    val sense: String? = null,
    val phonetic: String? = null,
    val example: CardExample? = null,
    val topicName: String? = null,
    val tripId: String? = null,
    val difficulty: Difficulty? = null,
    val clearTopic: Boolean = false,
    val clearTrip: Boolean = false,
    val resetMastery: Boolean = false,
)

sealed interface EditCollisionResolution {
    data object OfferMerge : EditCollisionResolution

    data class ConfirmMerge(
        val targetCardId: String,
    ) : EditCollisionResolution

    data object KeepSeparateSense : EditCollisionResolution
}

sealed interface EditCardOutcome {
    data class Updated(
        val card: Card,
    ) : EditCardOutcome

    data class MergeOffered(
        val sourceCard: Card,
        val collidingCards: List<Card>,
        val proposedEdit: CardEdit,
    ) : EditCardOutcome

    data class Merged(
        val mergedCard: Card,
        val deletedSourceCardId: String,
    ) : EditCardOutcome
}

@Serializable
data class CollectionFilter(
    val tripId: String? = null,
    val topicId: String? = null,
    val mastery: Mastery? = null,
    val completeness: CardCompleteness? = null,
)

enum class AutoSaveSkipReason {
    AUTO_SAVE_DISABLED,
    NO_CANDIDATES,
    MULTIPLE_CANDIDATES,
    CANONICAL_TERM_COLLISION,
}

sealed interface AutoSaveOutcome {
    data class AutoSaved(
        val card: Card,
    ) : AutoSaveOutcome

    data class ManualConfirmationRequired(
        val candidates: List<CardCandidate>,
        val reason: AutoSaveSkipReason,
        val collidingCards: List<Card> = emptyList(),
    ) : AutoSaveOutcome
}
