package com.wordway.shared.core.engine

import com.wordway.shared.contracts.ContractCodec
import com.wordway.shared.contracts.LanguageCode
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.demo.OfflineDemoBundle
import com.wordway.shared.core.scenarios.CuratedScenarioCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.SerializationException

data class FollowUpTurn(
    val questionText: String,
    val responseSummary: String,
)

data class OnDeviceInferenceInput(
    val request: EngineAskRequest,
    val effectivePhotoUri: String?,
    val followUpHistory: List<FollowUpTurn>,
)

/**
 * Platform adapter seam satisfied by LiteRT / MediaPipe (and optional Android AICore)
 * on Android & iOS per ADR-0001 and ADR-0002.
 */
interface OnDeviceInferencePort {
    fun streamInference(input: OnDeviceInferenceInput): Flow<EngineAskEvent>

    suspend fun cancel(askId: String)
}

/**
 * Optional on-device quantized PAM port (only active when PRONUNCIATION_PAM pack is installed).
 */
interface OnDevicePamPort {
    suspend fun assess(request: EnginePronunciationRequest): EnginePronunciationResult

    suspend fun cancel(attemptId: String)
}

/**
 * Deterministic zero-network inference port backed by OfflineDemoBundle (F-30).
 * Emits language-tagged segments progressively before extracting CardCandidates (AC-01.1).
 */
class DemoOnDeviceInferencePort : OnDeviceInferencePort {
    private val cancelledIds = mutableSetOf<String>()

    override fun streamInference(input: OnDeviceInferenceInput): Flow<EngineAskEvent> =
        flow {
            val req = input.request
            if (req.askId in cancelledIds) {
                emit(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                return@flow
            }

            // F-14 / AC-01.4: Curated multilingual Scenario turns do not require a photo.
            if (!req.scenarioId.isNullOrBlank()) {
                val matchedScenario =
                    CuratedScenarioCatalog.scenarios.firstOrNull {
                        req.questionText?.contains(it.titleVi, ignoreCase = true) == true ||
                            req.scenarioId.contains(it.code, ignoreCase = true)
                    } ?: CuratedScenarioCatalog.scenarios.first()
                val sample =
                    matchedScenario.sampleTerms[req.targetLanguage]
                        ?: matchedScenario.sampleTerms.values.first()
                val targetLangCode = LanguageCode.fromIsoCode(req.targetLanguage.isoCode)
                val responseId = "resp-${req.askId}"
                val segments =
                    listOf(
                        ResponseSegment(
                            0,
                            LanguageCode.VI,
                            "Trong tình huống '${matchedScenario.titleVi}', bạn có thể nói:",
                        ),
                        ResponseSegment(1, targetLangCode, sample.exampleTarget),
                        ResponseSegment(2, LanguageCode.VI, "Cụm từ chính: ${sample.term} (${sample.senseVi})."),
                    )
                val response =
                    Response(
                        responseId = responseId,
                        askId = req.askId,
                        nativeLanguage = req.nativeLanguage,
                        targetLanguage = req.targetLanguage,
                        processingMode = ProcessingMode.OFFLINE,
                        confidence = 0.94,
                        isLowConfidence = false,
                        modelVersion = "wordway-demo-scenario-1.0",
                        segments = segments,
                        followUpSuggestion = "Thử tiếp lượt tiếp theo hoặc lưu cụm từ này nhé!",
                    )
                for (segment in response.segments) {
                    if (req.askId in cancelledIds) {
                        emit(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                        return@flow
                    }
                    emit(EngineAskEvent.Segment(req.askId, responseId, segment))
                }
                emit(EngineAskEvent.ResponseCompleted(response))
                emit(
                    EngineAskEvent.CardCandidatesReady(
                        askId = req.askId,
                        responseId = responseId,
                        candidates = listOf(sample.toCardCandidate(req.targetLanguage, matchedScenario.topic)),
                    ),
                )
                return@flow
            }

            val fixture =
                OfflineDemoBundle.matchPrompt(
                    questionText = req.questionText,
                    photoUri = input.effectivePhotoUri,
                )
            val responseId = "resp-${req.askId}"
            val followUpPrefix =
                if (input.followUpHistory.isNotEmpty()) {
                    "Tiếp nối câu hỏi trước (${input.followUpHistory.size}/${LocalEngine.DEFAULT_MAX_FOLLOW_UP_TURNS}): "
                } else {
                    ""
                }

            val segments =
                fixture.response.segments.mapIndexed { idx, seg ->
                    val text = if (idx == 0 && followUpPrefix.isNotEmpty()) "$followUpPrefix${seg.text}" else seg.text
                    seg.copy(seq = idx, text = text)
                }

            val response =
                fixture.response.copy(
                    responseId = responseId,
                    askId = req.askId,
                    nativeLanguage = req.nativeLanguage,
                    targetLanguage = req.targetLanguage,
                    processingMode = ProcessingMode.OFFLINE,
                    segments = segments,
                )

            // Pass 1 (F-08 / AC-01.1): emit language-tagged segments progressively before CardCandidates.
            for (segment in response.segments) {
                if (req.askId in cancelledIds) {
                    emit(EngineAskEvent.Failed(req.askId, req.idempotencyKey, EngineFailure.Cancelled()))
                    return@flow
                }
                emit(EngineAskEvent.Segment(req.askId, responseId, segment))
            }
            emit(EngineAskEvent.ResponseCompleted(response))

            // Pass 2 (F-10): extract CardCandidates in background without delaying TTS playback.
            val candidates =
                if (response.isLowConfidence) {
                    emptyList()
                } else {
                    fixture.cardCandidates.map { candidate ->
                        candidate.copy(
                            targetLanguage = req.targetLanguage,
                            nativeLanguage = req.nativeLanguage,
                        )
                    }
                }
            emit(EngineAskEvent.CardCandidatesReady(req.askId, responseId, candidates))
        }

    override suspend fun cancel(askId: String) {
        cancelledIds.add(askId)
    }
}

/**
 * Shared offline StreamingEngine orchestrator (PRD F-07..F-13, EC-02, EC-03, EC-05, ADR-0002).
 * Keeps short-term follow-up context (max 3 turns on the same photo), enforces pack readiness,
 * validates wire contracts, and guarantees Offline purity (zero silent Cloud calls).
 */
class LocalEngine(
    private val inferencePort: OnDeviceInferencePort,
    private val isCorePackReady: () -> Boolean,
    private val allowDemoFallback: Boolean = false,
    private val pamPort: OnDevicePamPort? = null,
    private val isPamPackReady: () -> Boolean = { false },
    private val maxFollowUpTurns: Int = DEFAULT_MAX_FOLLOW_UP_TURNS,
) : StreamingEngine {
    private var activePhotoUri: String? = null
    private val followUpHistory = mutableListOf<FollowUpTurn>()

    fun currentFollowUpCount(): Int = followUpHistory.size

    fun activeFollowUpPhotoUri(): String? = activePhotoUri

    fun resetFollowUpSession() {
        activePhotoUri = null
        followUpHistory.clear()
    }

    override fun resetFollowUpSessions() {
        resetFollowUpSession()
    }

    override fun streamAsk(request: EngineAskRequest): Flow<EngineAskEvent> =
        flow {
            if (request.processingMode != ProcessingMode.OFFLINE) {
                emit(
                    EngineAskEvent.Failed(
                        askId = request.askId,
                        idempotencyKey = request.idempotencyKey,
                        failure =
                            EngineFailure.InvalidRequest(
                                "LocalEngine only serves ProcessingMode.OFFLINE requests",
                            ),
                    ),
                )
                return@flow
            }

            if (request.questionText.isNullOrBlank() && request.audioUri.isNullOrBlank()) {
                emit(
                    EngineAskEvent.Failed(
                        askId = request.askId,
                        idempotencyKey = request.idempotencyKey,
                        failure = EngineFailure.InvalidRequest("Question text or audio is required"),
                    ),
                )
                return@flow
            }

            if (!isCorePackReady() && !allowDemoFallback) {
                emit(
                    EngineAskEvent.Failed(
                        askId = request.askId,
                        idempotencyKey = request.idempotencyKey,
                        failure = EngineFailure.ModelUnavailable(),
                    ),
                )
                return@flow
            }

            val incomingPhoto = request.photoUri?.trim()?.takeIf { it.isNotEmpty() }
            val effectivePhotoUri = resolveFollowUpPhoto(incomingPhoto)
            val input =
                OnDeviceInferenceInput(
                    request = request,
                    effectivePhotoUri = effectivePhotoUri,
                    followUpHistory = followUpHistory.toList(),
                )

            var completedResponse: ResponseContract? = null
            try {
                inferencePort.streamInference(input).collect { event ->
                    when (event) {
                        is EngineAskEvent.ObjectDetected -> emit(event)
                        is EngineAskEvent.TextDelta -> emit(event)
                        is EngineAskEvent.Segment -> emit(event)
                        is EngineAskEvent.ResponseCompleted -> {
                            val validated = validateResponse(event.response)
                            if (validated == null) {
                                emit(
                                    EngineAskEvent.Failed(
                                        askId = request.askId,
                                        idempotencyKey = request.idempotencyKey,
                                        failure =
                                            EngineFailure.InvalidRequest(
                                                "On-device Response violated canonical contract",
                                            ),
                                    ),
                                )
                                return@collect
                            }
                            completedResponse = validated
                            emit(EngineAskEvent.ResponseCompleted(validated))
                        }
                        is EngineAskEvent.CardCandidatesReady -> {
                            val resp = completedResponse
                            val safeCandidates =
                                if (resp?.isLowConfidence == true) {
                                    // EC-02 / F-11: low confidence never emits CardCandidates.
                                    emptyList()
                                } else {
                                    event.candidates.mapNotNull(::validateCandidate)
                                }
                            emit(
                                EngineAskEvent.CardCandidatesReady(
                                    askId = event.askId,
                                    responseId = event.responseId,
                                    candidates = safeCandidates,
                                ),
                            )
                        }
                        is EngineAskEvent.RuntimeFallback -> emit(event)
                        is EngineAskEvent.Failed -> emit(event)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            }

            val finalResponse = completedResponse
            if (finalResponse != null && effectivePhotoUri != null) {
                recordFollowUpTurn(
                    question = request.questionText?.trim().orEmpty(),
                    response = finalResponse,
                )
            }
        }

    override suspend fun submitAsk(request: EngineAskRequest): EngineAskResult {
        var response: ResponseContract? = null
        var candidates: List<CardCandidateContract> = emptyList()
        var failure: EngineFailure? = null

        streamAsk(request).collect { event ->
            when (event) {
                is EngineAskEvent.ObjectDetected -> Unit
                is EngineAskEvent.TextDelta -> Unit
                is EngineAskEvent.Segment -> Unit
                is EngineAskEvent.ResponseCompleted -> response = event.response
                is EngineAskEvent.CardCandidatesReady -> candidates = event.candidates
                is EngineAskEvent.RuntimeFallback -> Unit
                is EngineAskEvent.Failed -> failure = event.failure
            }
        }

        val err = failure
        if (err != null) {
            return EngineAskResult.Failure(
                askId = request.askId,
                idempotencyKey = request.idempotencyKey,
                failure = err,
            )
        }
        val finalResponse =
            response
                ?: return EngineAskResult.Failure(
                    askId = request.askId,
                    idempotencyKey = request.idempotencyKey,
                    failure = EngineFailure.InvalidRequest("On-device engine ended without a Response"),
                )
        return EngineAskResult.Success(
            askId = request.askId,
            idempotencyKey = request.idempotencyKey,
            response = finalResponse,
            cardCandidates = candidates,
        )
    }

    override suspend fun cancelAsk(askId: String) {
        inferencePort.cancel(askId)
    }

    override suspend fun assessPronunciation(request: EnginePronunciationRequest): EnginePronunciationResult {
        if (request.processingMode != ProcessingMode.OFFLINE) {
            return EnginePronunciationResult.Failure(
                attemptId = request.attemptId,
                idempotencyKey = request.idempotencyKey,
                failure = EngineFailure.InvalidRequest("LocalEngine only serves ProcessingMode.OFFLINE"),
            )
        }
        // F-68: Offline purity — never call Cloud silently when on-device PAM is unavailable.
        val activePam = pamPort
        if (activePam == null || !isPamPackReady()) {
            return EnginePronunciationResult.Failure(
                attemptId = request.attemptId,
                idempotencyKey = request.idempotencyKey,
                failure =
                    EngineFailure.ModelUnavailable(
                        "On-device PAM pack not installed; use WordCheck or switch ProcessingMode to CLOUD",
                    ),
            )
        }
        return activePam.assess(request)
    }

    override suspend fun cancelPronunciation(attemptId: String) {
        pamPort?.cancel(attemptId)
    }

    private fun resolveFollowUpPhoto(incomingPhoto: String?): String? {
        if (incomingPhoto != null) {
            if (incomingPhoto != activePhotoUri) {
                activePhotoUri = incomingPhoto
                followUpHistory.clear()
            }
            return activePhotoUri
        }
        return activePhotoUri
    }

    private fun recordFollowUpTurn(
        question: String,
        response: ResponseContract,
    ) {
        if (maxFollowUpTurns <= 0) return
        val summary =
            response.segments
                .joinToString(" ") { it.text }
                .take(200)
        followUpHistory.add(
            FollowUpTurn(
                questionText = question.ifEmpty { "(audio)" },
                responseSummary = summary,
            ),
        )
        while (followUpHistory.size > maxFollowUpTurns) {
            followUpHistory.removeAt(0)
        }
    }

    private fun validateResponse(response: ResponseContract): ResponseContract? =
        try {
            val encoded = ContractCodec.encodeResponse(response)
            ContractCodec.decodeResponse(encoded)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: SerializationException) {
            null
        }

    private fun validateCandidate(candidate: CardCandidateContract): CardCandidateContract? =
        try {
            val encoded = ContractCodec.encodeCardCandidate(candidate)
            ContractCodec.decodeCardCandidate(encoded)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: SerializationException) {
            null
        }

    companion object {
        const val DEFAULT_MAX_FOLLOW_UP_TURNS = 3

        fun demo(isCorePackReady: () -> Boolean = { false }): LocalEngine =
            LocalEngine(
                inferencePort = DemoOnDeviceInferencePort(),
                isCorePackReady = isCorePackReady,
                allowDemoFallback = true,
            )
    }
}
