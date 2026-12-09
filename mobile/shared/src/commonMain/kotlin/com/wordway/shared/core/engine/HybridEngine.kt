package com.wordway.shared.core.engine

import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.ask.SessionLock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart

/**
 * Strict ProcessingMode router pairing LocalEngine (100% pure Offline) and CloudEngine
 * (stateless /api/cloud/v1) behind the single shared StreamingEngine seam (PRD §7.4, ADR-0001).
 */
class HybridEngine(
    private val localEngine: StreamingEngine,
    private val cloudEngine: StreamingEngine,
) : StreamingEngine {
    private val routeLock = SessionLock()
    private val activeRequestRoutes = mutableMapOf<String, ProcessingMode>()

    // Bounded memory of routes for requests that already finished, so a late cancel (e.g. after the stream
    // job was cancelled) still reaches only the engine that served the request and never leaks an
    // Offline request's id to Cloud (Offline purity, EC-27).
    private val recentRoutes = LinkedHashMap<String, ProcessingMode>()

    override fun streamAsk(request: EngineAskRequest): Flow<EngineAskEvent> {
        val target = engineFor(request.processingMode)
        return target
            .streamAsk(request)
            .onStart {
                routeLock.withLock {
                    activeRequestRoutes[request.askId] = request.processingMode
                }
            }.onCompletion {
                routeLock.withLock {
                    finishRouteLocked(request.askId)
                }
            }
    }

    override suspend fun submitAsk(request: EngineAskRequest): EngineAskResult {
        routeLock.withLock {
            activeRequestRoutes[request.askId] = request.processingMode
        }
        return try {
            engineFor(request.processingMode).submitAsk(request)
        } finally {
            routeLock.withLock {
                finishRouteLocked(request.askId)
            }
        }
    }

    override suspend fun cancelAsk(askId: String) {
        val routed = routeLock.withLock { activeRequestRoutes[askId] ?: recentRoutes[askId] }
        when (routed) {
            ProcessingMode.OFFLINE -> localEngine.cancelAsk(askId)
            ProcessingMode.CLOUD -> cloudEngine.cancelAsk(askId)
            null -> {
                localEngine.cancelAsk(askId)
                cloudEngine.cancelAsk(askId)
            }
        }
    }

    override suspend fun assessPronunciation(request: EnginePronunciationRequest): EnginePronunciationResult {
        routeLock.withLock {
            activeRequestRoutes[request.attemptId] = request.processingMode
        }
        return try {
            engineFor(request.processingMode).assessPronunciation(request)
        } finally {
            routeLock.withLock {
                finishRouteLocked(request.attemptId)
            }
        }
    }

    override suspend fun cancelPronunciation(attemptId: String) {
        val routed = routeLock.withLock { activeRequestRoutes[attemptId] ?: recentRoutes[attemptId] }
        when (routed) {
            ProcessingMode.OFFLINE -> localEngine.cancelPronunciation(attemptId)
            ProcessingMode.CLOUD -> cloudEngine.cancelPronunciation(attemptId)
            null -> {
                localEngine.cancelPronunciation(attemptId)
                cloudEngine.cancelPronunciation(attemptId)
            }
        }
    }

    override fun resetFollowUpSessions() {
        localEngine.resetFollowUpSessions()
        cloudEngine.resetFollowUpSessions()
    }

    private fun finishRouteLocked(requestId: String) {
        val mode = activeRequestRoutes.remove(requestId) ?: return
        recentRoutes.remove(requestId)
        recentRoutes[requestId] = mode
        while (recentRoutes.size > MAX_RECENT_ROUTES) {
            val oldest = recentRoutes.keys.firstOrNull() ?: break
            recentRoutes.remove(oldest)
        }
    }

    private fun engineFor(processingMode: ProcessingMode): StreamingEngine =
        when (processingMode) {
            ProcessingMode.OFFLINE -> localEngine
            ProcessingMode.CLOUD -> cloudEngine
        }

    private companion object {
        const val MAX_RECENT_ROUTES = 256
    }
}
