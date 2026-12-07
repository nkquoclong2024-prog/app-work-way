package com.wordway.shared.core

internal enum class DomainChange {
    LEARNER_PROFILE,
    TRACKS,
    ACTIVE_TRACK,
    CONSENTS,
    STREAK,
    MODEL_PACKS_LIFECYCLE,
    MODEL_PACKS_PROGRESS,
    CARDS,
    TRIPS,
    QUEUED_ASKS,
    MOMENTS_ACCOUNT,
    MOMENTS_CIRCLE,
    MOMENTS_INBOX,
    MOMENTS_OUTBOX,
    MOMENTS_DISCOVER,
}

/**
 * Coalesces domain mutations and refreshes only affected slices in strict 5-phase topological order:
 * `Learner -> ModelPacks -> Ask -> Cards -> Moments`.
 *
 * Guarantees downstream slices always observe updated upstream state (e.g. `Cards` reading the new
 * `activeTrack` after a `Track` switch) and eliminates redundant SQLite scans across unrelated slices.
 */
internal class SliceInvalidator {
    private var batchDepth: Int = 0
    private val pendingChanges = mutableSetOf<DomainChange>()

    private var onLearnerRefresh: ((Set<DomainChange>) -> Unit)? = null
    private var onModelPacksRefresh: ((Set<DomainChange>) -> Unit)? = null
    private var onAskRefresh: ((Set<DomainChange>) -> Unit)? = null
    private var onCardsRefresh: ((Set<DomainChange>) -> Unit)? = null
    private var onMomentsRefresh: ((Set<DomainChange>) -> Unit)? = null

    fun bind(
        onLearner: (Set<DomainChange>) -> Unit,
        onModelPacks: (Set<DomainChange>) -> Unit,
        onAsk: (Set<DomainChange>) -> Unit,
        onCards: (Set<DomainChange>) -> Unit,
        onMoments: (Set<DomainChange>) -> Unit,
    ) {
        onLearnerRefresh = onLearner
        onModelPacksRefresh = onModelPacks
        onAskRefresh = onAsk
        onCardsRefresh = onCards
        onMomentsRefresh = onMoments
    }

    fun invalidate(vararg changes: DomainChange) {
        if (changes.isEmpty()) return
        if (batchDepth > 0) {
            pendingChanges.addAll(changes)
            return
        }
        flush(changes.toSet())
    }

    inline fun <T> batch(block: () -> T): T {
        beginBatch()
        return try {
            block()
        } finally {
            endBatch()
        }
    }

    fun beginBatch() {
        batchDepth += 1
    }

    fun endBatch() {
        batchDepth = (batchDepth - 1).coerceAtLeast(0)
        if (batchDepth == 0 && pendingChanges.isNotEmpty()) {
            val snapshot = pendingChanges.toSet()
            pendingChanges.clear()
            flush(snapshot)
        }
    }

    private fun flush(changes: Set<DomainChange>) {
        // Phase 1: Learner (profile, tracks, consents, streak)
        if (changes.any { it in LEARNER_TRIGGERS }) {
            onLearnerRefresh?.invoke(changes)
        }
        // Phase 2: ModelPacks (lifecycle + progress)
        if (changes.any { it in MODEL_PACK_TRIGGERS }) {
            onModelPacksRefresh?.invoke(changes)
        }
        // Phase 3: Ask (queued asks + durable offline-core readiness; ignores 350ms progress ticks)
        if (changes.any { it in ASK_TRIGGERS }) {
            onAskRefresh?.invoke(changes)
        }
        // Phase 4: Cards (cards, trips, active track, pronunciation capability)
        if (changes.any { it in CARDS_TRIGGERS }) {
            onCardsRefresh?.invoke(changes)
        }
        // Phase 5: Moments (account, circle, inbox/widget, outbox, discover)
        if (changes.any { it in MOMENTS_TRIGGERS }) {
            onMomentsRefresh?.invoke(changes)
        }
    }

    companion object {
        private val LEARNER_TRIGGERS =
            setOf(
                DomainChange.LEARNER_PROFILE,
                DomainChange.TRACKS,
                DomainChange.ACTIVE_TRACK,
                DomainChange.CONSENTS,
                DomainChange.STREAK,
            )

        private val MODEL_PACK_TRIGGERS =
            setOf(
                DomainChange.MODEL_PACKS_LIFECYCLE,
                DomainChange.MODEL_PACKS_PROGRESS,
                DomainChange.LEARNER_PROFILE,
            )

        private val ASK_TRIGGERS =
            setOf(
                DomainChange.QUEUED_ASKS,
                DomainChange.MODEL_PACKS_LIFECYCLE,
                DomainChange.ACTIVE_TRACK,
            )

        private val CARDS_TRIGGERS =
            setOf(
                DomainChange.CARDS,
                DomainChange.TRIPS,
                DomainChange.ACTIVE_TRACK,
                DomainChange.TRACKS,
                DomainChange.LEARNER_PROFILE,
                DomainChange.MODEL_PACKS_LIFECYCLE,
            )

        private val MOMENTS_TRIGGERS =
            setOf(
                DomainChange.MOMENTS_ACCOUNT,
                DomainChange.MOMENTS_CIRCLE,
                DomainChange.MOMENTS_INBOX,
                DomainChange.MOMENTS_OUTBOX,
                DomainChange.MOMENTS_DISCOVER,
            )
    }
}
