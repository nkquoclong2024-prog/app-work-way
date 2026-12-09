package com.wordway.shared.core.engine

import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.Level
import com.wordway.shared.core.Persona
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.ask.ThinkingStage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

typealias ResponseContract = com.wordway.shared.contracts.Response
typealias ResponseSegmentContract = com.wordway.shared.contracts.ResponseSegment
typealias CardCandidateContract = com.wordway.shared.contracts.CardCandidate
typealias PronunciationAssessmentContract = com.wordway.shared.contracts.PronunciationAssessment

/**
 * Shared Engine seam consumed by WordwayCore and satisfied by
 * [LocalEngine] (on-device LiteRT-LM Gemma 4) and [CloudEngine] (stateless `/api/cloud/v1`).
 */
interface Engine {
    suspend fun submitAsk(request: EngineAskRequest): EngineAskResult

    suspend fun cancelAsk(askId: String)

    suspend fun assessPronunciation(request: EnginePronunciationRequest): EnginePronunciationResult

    suspend fun cancelPronunciation(attemptId: String) {
        cancelAsk(attemptId)
    }

    fun resetFollowUpSessions() {}
}

/**
 * Optional streaming extension for Engine adapters that emit incremental
 * F-08 language-tagged Response segments and F-10 CardCandidates (e.g., Cloud SSE or local token streaming).
 */
interface StreamingEngine : Engine {
    fun streamAsk(request: EngineAskRequest): Flow<EngineAskEvent>
}

/**
 * Streams an Ask as ordered F-08 segments, completed Response, and background CardCandidates.
 * Uses [StreamingEngine.streamAsk] when supported and falls back to [Engine.submitAsk].
 */
fun Engine.streamAskEvents(request: EngineAskRequest): Flow<EngineAskEvent> =
    if (this is StreamingEngine) {
        streamAsk(request)
    } else {
        flow {
            when (val result = submitAsk(request)) {
                is EngineAskResult.Success -> {
                    result.response.segments.forEach { segment ->
                        emit(
                            EngineAskEvent.Segment(
                                askId = result.askId,
                                responseId = result.response.responseId,
                                segment = segment,
                            ),
                        )
                    }
                    emit(EngineAskEvent.ResponseCompleted(result.response))
                    emit(
                        EngineAskEvent.CardCandidatesReady(
                            askId = result.askId,
                            responseId = result.response.responseId,
                            candidates = result.cardCandidates,
                        ),
                    )
                }
                is EngineAskResult.Failure -> {
                    emit(
                        EngineAskEvent.Failed(
                            askId = result.askId,
                            idempotencyKey = result.idempotencyKey,
                            failure = result.failure,
                        ),
                    )
                }
            }
        }
    }

data class EngineAskRequest(
    val askId: String,
    val idempotencyKey: String,
    val trackId: String,
    val processingMode: ProcessingMode,
    val nativeLanguage: LanguageCode,
    val targetLanguage: TargetLanguage,
    val level: Level,
    val questionText: String? = null,
    val audioUri: String? = null,
    val photoUri: String? = null,
    val scenarioId: String? = null,
    val batterySaver: Boolean = false,
    val persona: Persona = Persona.BUDDY,
)

sealed interface EngineAskEvent {
    data class StageChanged(
        val stage: ThinkingStage,
    ) : EngineAskEvent

    data class ObjectDetected(
        val askId: String,
        val responseId: String,
        val term: String,
        val senseVi: String,
        val phonetic: String? = null,
    ) : EngineAskEvent

    data class TextDelta(
        val askId: String,
        val responseId: String,
        val seq: Int,
        val lang: LanguageCode,
        val delta: String,
    ) : EngineAskEvent

    data class Segment(
        val askId: String,
        val responseId: String,
        val segment: ResponseSegmentContract,
    ) : EngineAskEvent

    data class ResponseCompleted(
        val response: ResponseContract,
    ) : EngineAskEvent

    data class CardCandidatesReady(
        val askId: String,
        val responseId: String,
        val candidates: List<CardCandidateContract>,
    ) : EngineAskEvent

    data class RuntimeFallback(
        val askId: String,
        val reason: String,
        val noticeVi: String,
    ) : EngineAskEvent

    data class Failed(
        val askId: String,
        val idempotencyKey: String,
        val failure: EngineFailure,
    ) : EngineAskEvent
}

sealed interface EngineAskResult {
    val askId: String
    val idempotencyKey: String

    data class Success(
        override val askId: String,
        override val idempotencyKey: String,
        val response: ResponseContract,
        val cardCandidates: List<CardCandidateContract> = emptyList(),
    ) : EngineAskResult

    data class Failure(
        override val askId: String,
        override val idempotencyKey: String,
        val failure: EngineFailure,
    ) : EngineAskResult
}

data class EnginePronunciationRequest(
    val attemptId: String,
    val idempotencyKey: String,
    val trackId: String,
    val processingMode: ProcessingMode,
    val referenceTerm: String,
    val targetLanguage: TargetLanguage,
    val nativeLanguage: LanguageCode,
    val audioUri: String,
)

sealed interface EnginePronunciationResult {
    val attemptId: String
    val idempotencyKey: String

    data class Success(
        override val attemptId: String,
        override val idempotencyKey: String,
        val assessment: PronunciationAssessmentContract,
    ) : EnginePronunciationResult

    data class Failure(
        override val attemptId: String,
        override val idempotencyKey: String,
        val failure: EngineFailure,
    ) : EnginePronunciationResult
}

/**
 * Classifies Engine failures into transient network/server outages (queueable in Cloud Mode,
 * F-39 / EC-21) vs. permanent errors (never enqueued).
 */
sealed interface EngineFailure {
    val isTransient: Boolean
    val message: String

    data class NetworkUnavailable(
        override val message: String = "Network unavailable",
    ) : EngineFailure {
        override val isTransient: Boolean
            get() = true
    }

    data class Timeout(
        override val message: String = "Engine request timed out",
    ) : EngineFailure {
        override val isTransient: Boolean
            get() = true
    }

    data class ServerUnavailable(
        override val message: String = "Cloud server temporarily unavailable",
        val httpStatus: Int? = 503,
        val retryAfterSeconds: Int? = null,
    ) : EngineFailure {
        override val isTransient: Boolean
            get() = true
    }

    data class Cancelled(
        override val message: String = "Engine request cancelled",
    ) : EngineFailure {
        override val isTransient: Boolean
            get() = false
    }

    data class PolicyViolation(
        override val message: String = "Request rejected by safety filter",
    ) : EngineFailure {
        override val isTransient: Boolean
            get() = false
    }

    data class QuotaExceeded(
        override val message: String = "Daily Cloud quota exceeded",
        val retryAfterSeconds: Int? = null,
    ) : EngineFailure {
        override val isTransient: Boolean
            get() = false
    }

    data class ApiVersionUnsupported(
        override val message: String = "App update required for Cloud API",
        val minSupportedAppVersion: String? = null,
    ) : EngineFailure {
        override val isTransient: Boolean
            get() = false
    }

    data class AttestationFailed(
        override val message: String = "Platform App Attestation failed",
    ) : EngineFailure {
        override val isTransient: Boolean
            get() = false
    }

    data class InvalidRequest(
        override val message: String,
        val code: String? = null,
    ) : EngineFailure {
        override val isTransient: Boolean
            get() = false
    }

    data class ModelUnavailable(
        override val message: String = "Required local model pack is not installed",
    ) : EngineFailure {
        override val isTransient: Boolean
            get() = false
    }
}
