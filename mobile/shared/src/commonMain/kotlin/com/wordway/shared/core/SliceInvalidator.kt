package com.wordway.shared.core

import com.wordway.shared.core.ask.SessionLock

internal enum class DomainChange {
    LEARNER_PROFILE,
    TRACKS,
    ACTIVE_TRACK,
    CONSENTS,
    STREAK,
    XP,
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
    private val lock = SessionLock()
    private var batchDepth: Int = 0
    private val pendingChanges = mutableSetOf<DomainChange>()

    private data class Listeners(
        val onLearner: ((Set<DomainChange>) -> Unit)? = null,
        val onModelPacks: ((Set<DomainChange>) -> Unit)? = null,
        val onAsk: ((Set<DomainChange>) -> Unit)? = null,
        val onCards: ((Set<DomainChange>) -> Unit)? = null,
        val onMoments: ((Set<DomainChange>) -> Unit)? = null,
    )

    private var listeners: Listeners = Listeners()

    fun bind(
        onLearner: (Set<DomainChange>) -> Unit,
        onModelPacks: (Set<DomainChange>) -> Unit,
        onAsk: (Set<DomainChange>) -> Unit,
        onCards: (Set<DomainChange>) -> Unit,
        onMoments: (Set<DomainChange>) -> Unit,
    ) {
        lock.withLock {
            listeners =
                Listeners(
                    onLearner = onLearner,
                    onModelPacks = onModelPacks,
                    onAsk = onAsk,
                    onCards = onCards,
                    onMoments = onMoments,
                )
        }
    }

    fun invalidate(vararg changes: DomainChange) {
        if (changes.isEmpty()) return
        val toFlush =
            lock.withLock {
                if (batchDepth > 0) {
                    pendingChanges.addAll(changes)
                    null
                } else {
                    changes.toSet()
                }
            }
        if (toFlush != null) {
            flush(toFlush)
        }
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
        lock.withLock {
            batchDepth += 1
        }
    }

    fun endBatch() {
        val toFlush =
            lock.withLock {
                batchDepth = (batchDepth - 1).coerceAtLeast(0)
                if (batchDepth == 0 && pendingChanges.isNotEmpty()) {
                    val snapshot = pendingChanges.toSet()
                    pendingChanges.clear()
                    snapshot
                } else {
                    null
                }
            }
        if (toFlush != null) {
            flush(toFlush)
        }
    }

    private fun flush(changes: Set<DomainChange>) {
        val snapshot = lock.withLock { listeners }
        // Phase 1: Learner (profile, tracks, consents, streak)
        if (changes.any { it in LEARNER_TRIGGERS }) {
            snapshot.onLearner?.invoke(changes)
        }
        // Phase 2: ModelPacks (lifecycle + progress)
        if (changes.any { it in MODEL_PACK_TRIGGERS }) {
            snapshot.onModelPacks?.invoke(changes)
        }
        // Phase 3: Ask (queued asks + durable offline-core readiness; ignores 350ms progress ticks)
        if (changes.any { it in ASK_TRIGGERS }) {
            snapshot.onAsk?.invoke(changes)
        }
        // Phase 4: Cards (cards, trips, active track, pronunciation capability)
        if (changes.any { it in CARDS_TRIGGERS }) {
            snapshot.onCards?.invoke(changes)
        }
        // Phase 5: Moments (account, circle, inbox/widget, outbox, discover)
        if (changes.any { it in MOMENTS_TRIGGERS }) {
            snapshot.onMoments?.invoke(changes)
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
                DomainChange.XP,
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
                DomainChange.XP,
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
