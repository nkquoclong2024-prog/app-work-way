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
                    activeRequestRoutes.remove(request.askId)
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
                activeRequestRoutes.remove(request.askId)
            }
        }
    }

    override suspend fun cancelAsk(askId: String) {
        val routed = routeLock.withLock { activeRequestRoutes.remove(askId) }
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
                activeRequestRoutes.remove(request.attemptId)
            }
        }
    }

    override suspend fun cancelPronunciation(attemptId: String) {
        val routed = routeLock.withLock { activeRequestRoutes.remove(attemptId) }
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

    private fun engineFor(processingMode: ProcessingMode): StreamingEngine =
        when (processingMode) {
            ProcessingMode.OFFLINE -> localEngine
            ProcessingMode.CLOUD -> cloudEngine
        }
}
