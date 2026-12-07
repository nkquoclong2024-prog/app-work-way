package com.wordway.shared.core.engine

import com.wordway.shared.core.ProcessingMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onCompletion

/**
 * Strict ProcessingMode router pairing LocalEngine (100% pure Offline) and CloudEngine
 * (stateless /api/cloud/v1) behind the single shared StreamingEngine seam (PRD §7.4, ADR-0001).
 */
class HybridEngine(
    private val localEngine: StreamingEngine,
    private val cloudEngine: StreamingEngine,
) : StreamingEngine {
    private val activeRequestRoutes = mutableMapOf<String, ProcessingMode>()

    override fun streamAsk(request: EngineAskRequest): Flow<EngineAskEvent> {
        activeRequestRoutes[request.askId] = request.processingMode
        val target = engineFor(request.processingMode)
        return target.streamAsk(request).onCompletion {
            activeRequestRoutes.remove(request.askId)
        }
    }

    override suspend fun submitAsk(request: EngineAskRequest): EngineAskResult {
        activeRequestRoutes[request.askId] = request.processingMode
        return try {
            engineFor(request.processingMode).submitAsk(request)
        } finally {
            activeRequestRoutes.remove(request.askId)
        }
    }

    override suspend fun cancelAsk(askId: String) {
        when (activeRequestRoutes.remove(askId)) {
            ProcessingMode.OFFLINE -> localEngine.cancelAsk(askId)
            ProcessingMode.CLOUD -> cloudEngine.cancelAsk(askId)
            null -> {
                localEngine.cancelAsk(askId)
                cloudEngine.cancelAsk(askId)
            }
        }
    }

    override suspend fun assessPronunciation(request: EnginePronunciationRequest): EnginePronunciationResult {
        activeRequestRoutes[request.attemptId] = request.processingMode
        return try {
            engineFor(request.processingMode).assessPronunciation(request)
        } finally {
            activeRequestRoutes.remove(request.attemptId)
        }
    }

    override suspend fun cancelPronunciation(attemptId: String) {
        when (activeRequestRoutes.remove(attemptId)) {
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
