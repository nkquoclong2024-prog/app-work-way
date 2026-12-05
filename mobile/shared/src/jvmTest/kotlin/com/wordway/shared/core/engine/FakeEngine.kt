package com.wordway.shared.core.engine

import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.PhonemeAssessment
import com.wordway.shared.contracts.ProcessingMode
import com.wordway.shared.contracts.WordAssessment
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Lightweight in-memory Fake Engine at the system boundary for Seam 1 tests.
 */
internal open class FakeEngine(
    var onSubmitAsk: suspend (EngineAskRequest) -> EngineAskResult = { request ->
        defaultAskSuccess(request)
    },
    var onAssessPronunciation: suspend (EnginePronunciationRequest) -> EnginePronunciationResult = { request ->
        defaultPronunciationSuccess(request)
    },
    var onCancelAsk: suspend (String) -> Unit = {},
    var onCancelPronunciation: suspend (String) -> Unit = {},
) : Engine {
    val submittedAsks = mutableListOf<EngineAskRequest>()
    val cancelledAskIds = mutableListOf<String>()
    val pronunciationRequests = mutableListOf<EnginePronunciationRequest>()
    val cancelledPronunciationIds = mutableListOf<String>()

    override suspend fun submitAsk(request: EngineAskRequest): EngineAskResult {
        submittedAsks.add(request)
        return onSubmitAsk(request)
    }

    override suspend fun cancelAsk(askId: String) {
        cancelledAskIds.add(askId)
        onCancelAsk(askId)
    }

    override suspend fun assessPronunciation(request: EnginePronunciationRequest): EnginePronunciationResult {
        pronunciationRequests.add(request)
        return onAssessPronunciation(request)
    }

    override suspend fun cancelPronunciation(attemptId: String) {
        cancelledPronunciationIds.add(attemptId)
        onCancelPronunciation(attemptId)
    }

    companion object {
        fun defaultAskSuccess(
            request: EngineAskRequest,
            term: String = "cup",
            sense: String = "cái cốc",
        ): EngineAskResult.Success {
            val targetLang = request.targetLanguage
            val nativeLang = request.nativeLanguage
            val mode = request.processingMode
            val response =
                ResponseContract(
                    responseId = "resp-${request.askId}",
                    askId = request.askId,
                    nativeLanguage = nativeLang,
                    targetLanguage = targetLang,
                    processingMode = mode,
                    confidence = 0.94,
                    isLowConfidence = false,
                    modelVersion = if (mode == ProcessingMode.CLOUD) "gemma4-cloud-v1" else "gemma4-local-v1",
                    segments =
                        listOf(
                            ResponseSegmentContract(seq = 0, lang = nativeLang, text = "Đây là"),
                            ResponseSegmentContract(
                                seq = 1,
                                lang = targetLang.languageCode,
                                text = term,
                            ),
                            ResponseSegmentContract(seq = 2, lang = nativeLang, text = "nghĩa là $sense."),
                        ),
                )
            val candidate =
                CardCandidateContract(
                    term = term,
                    canonicalTerm = term.trim().lowercase(),
                    partOfSpeech = PartOfSpeech.NOUN,
                    sense = sense,
                    phonetic = "/kʌp/",
                    example =
                        CardExample(
                            target = "Please pass me the $term.",
                            native = "Làm ơn đưa tôi $sense.",
                        ),
                    topic = "daily_objects",
                    difficulty = Difficulty.A1,
                    targetLanguage = targetLang,
                    nativeLanguage = nativeLang,
                    confidence = 0.92,
                )
            return EngineAskResult.Success(
                askId = request.askId,
                idempotencyKey = request.idempotencyKey,
                response = response,
                cardCandidates = listOf(candidate),
            )
        }

        fun defaultPronunciationSuccess(
            request: EnginePronunciationRequest,
            band: Band = Band.GOOD,
        ): EnginePronunciationResult.Success =
            EnginePronunciationResult.Success(
                attemptId = request.attemptId,
                idempotencyKey = request.idempotencyKey,
                assessment =
                    PronunciationAssessmentContract(
                        overall = 91.0,
                        band = band,
                        confidence = 0.88,
                        modelVersion = "pam-0.1",
                        words =
                            listOf(
                                WordAssessment(
                                    text = request.referenceTerm,
                                    score = 91.0,
                                    phonemes =
                                        listOf(
                                            PhonemeAssessment(expected = "k", heard = "k", score = 95.0),
                                            PhonemeAssessment(expected = "ʌ", heard = "ʌ", score = 88.0),
                                            PhonemeAssessment(expected = "p", heard = "p", score = 90.0),
                                        ),
                                ),
                            ),
                    ),
            )
    }
}

internal class FakeStreamingEngine(
    var onStreamAsk: (EngineAskRequest) -> Flow<EngineAskEvent> = { request ->
        flow {
            val success = defaultAskSuccess(request)
            success.response.segments.forEach { segment ->
                emit(EngineAskEvent.Segment(request.askId, success.response.responseId, segment))
            }
            emit(EngineAskEvent.ResponseCompleted(success.response))
            emit(EngineAskEvent.CardCandidatesReady(request.askId, success.response.responseId, success.cardCandidates))
        }
    },
) : FakeEngine(),
    StreamingEngine {
    val streamedAsks = mutableListOf<EngineAskRequest>()

    override fun streamAsk(request: EngineAskRequest): Flow<EngineAskEvent> {
        streamedAsks.add(request)
        return onStreamAsk(request)
    }
}
