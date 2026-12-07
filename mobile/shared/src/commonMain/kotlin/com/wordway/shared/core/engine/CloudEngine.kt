package com.wordway.shared.core.engine

import com.wordway.shared.contracts.ContractCodec
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.ProcessingMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Provides mandatory platform App Attestation token (Android Play Integrity / iOS App Attest)
 * bound to the anonymous X-Device-Id per ADR-0003.
 */
interface AppAttestationProvider {
    suspend fun attestationToken(deviceId: String): String?
}

data class CloudHttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val fields: Map<String, String> = emptyMap(),
    val photoUri: String? = null,
    val audioUri: String? = null,
    val jsonBody: String? = null,
)

enum class CloudTransportErrorKind {
    NETWORK_UNAVAILABLE,
    TIMEOUT,
    CANCELLED,
}

sealed interface CloudSseFrame {
    data class Event(
        val event: String,
        val data: String,
    ) : CloudSseFrame

    data class HttpError(
        val statusCode: Int,
        val body: String,
    ) : CloudSseFrame

    data class TransportError(
        val kind: CloudTransportErrorKind,
        val message: String,
    ) : CloudSseFrame
}

data class CloudHttpResponse(
    val statusCode: Int,
    val body: String,
)

/**
 * Thin platform/network seam for /api/cloud/v1 (contracts/openapi/cloud-v1.yaml).
 */
interface CloudHttpTransport {
    fun streamAsk(request: CloudHttpRequest): Flow<CloudSseFrame>

    suspend fun cancelAsk(request: CloudHttpRequest): CloudHttpResponse

    suspend fun assessPronunciation(request: CloudHttpRequest): CloudHttpResponse
}

@Serializable
data class CloudErrorBody(
    val code: String,
    val message: String,
    @SerialName("min_supported_app_version")
    val minSupportedAppVersion: String? = null,
    @SerialName("retry_after_seconds")
    val retryAfterSeconds: Int? = null,
)

@Serializable
private data class CloudSegmentSsePayload(
    @SerialName("ask_id")
    val askId: String,
    @SerialName("response_id")
    val responseId: String,
    val seq: Int,
    val lang: LanguageCode,
    val text: String,
)

@Serializable
private data class CloudCandidatesSsePayload(
    @SerialName("ask_id")
    val askId: String,
    @SerialName("response_id")
    val responseId: String,
    val candidates: List<CardCandidateContract>,
)

@Serializable
private data class CloudSessionTurnPayload(
    val question: String,
    val response: String,
)

object CloudSseParser {
    fun parseRawSse(rawStream: String): List<CloudSseFrame.Event> {
        val events = mutableListOf<CloudSseFrame.Event>()
        var currentEvent: String? = null
        val dataLines = mutableListOf<String>()

        fun flush() {
            val ev = currentEvent
            if (!ev.isNullOrBlank() && dataLines.isNotEmpty()) {
                events.add(CloudSseFrame.Event(event = ev, data = dataLines.joinToString("\n")))
            }
            currentEvent = null
            dataLines.clear()
        }

        rawStream.replace("\r\n", "\n").lineSequence().forEach { line ->
            when {
                line.isEmpty() -> flush()
                line.startsWith("event:") -> currentEvent = line.removePrefix("event:").trim()
                line.startsWith("data:") -> dataLines.add(line.removePrefix("data:").trim())
            }
        }
        flush()
        return events
    }
}

/**
 * Runtime configuration for [CloudEngine] speaking `/api/cloud/v1` (ADR-0003).
 */
data class CloudEngineConfig(
    val appVersion: String,
    val attestationPlatform: String? = null,
    val maxVisualFollowUpTurns: Int = LocalEngine.DEFAULT_MAX_FOLLOW_UP_TURNS,
    val maxScenarioTurns: Int = CloudEngine.DEFAULT_MAX_SCENARIO_TURNS,
)

/**
 * Shared KMP CloudEngine speaking contracts/openapi/cloud-v1.yaml (ADR-0001, ADR-0003).
 * Stateless server protocol: sends X-Device-Id, X-App-Version, X-App-Attestation,
 * X-Attestation-Platform, Idempotency-Key, and re-sends compressed photo + bounded
 * session_context on follow-ups (<= 3) or Scenarios (<= 10).
 */
class CloudEngine(
    private val transport: CloudHttpTransport,
    private val deviceIdProvider: () -> String,
    private val appVersion: String,
    private val attestationProvider: AppAttestationProvider,
    attestationPlatform: String? = null,
    private val maxVisualFollowUpTurns: Int = LocalEngine.DEFAULT_MAX_FOLLOW_UP_TURNS,
    private val maxScenarioTurns: Int = DEFAULT_MAX_SCENARIO_TURNS,
) : StreamingEngine {
    constructor(
        transport: CloudHttpTransport,
        deviceIdProvider: () -> String,
        attestationProvider: AppAttestationProvider,
        config: CloudEngineConfig,
    ) : this(
        transport = transport,
        deviceIdProvider = deviceIdProvider,
        appVersion = config.appVersion,
        attestationProvider = attestationProvider,
        attestationPlatform = config.attestationPlatform,
        maxVisualFollowUpTurns = config.maxVisualFollowUpTurns,
        maxScenarioTurns = config.maxScenarioTurns,
    )

    private val normalizedAttestationPlatform: String? = normalizeAttestationPlatform(attestationPlatform)
    private val json =
        Json {
            ignoreUnknownKeys = false
            isLenient = false
        }

    private var activePhotoUri: String? = null
    private val visualHistory = mutableListOf<CloudSessionTurnPayload>()
    private val scenarioHistories = mutableMapOf<String, MutableList<CloudSessionTurnPayload>>()

    fun resetVisualSession() {
        activePhotoUri = null
        visualHistory.clear()
    }

    override fun resetFollowUpSessions() {
        resetVisualSession()
    }

    fun resetScenarioHistory(scenarioId: String) {
        scenarioHistories.remove(scenarioId)
    }

    override fun streamAsk(request: EngineAskRequest): Flow<EngineAskEvent> =
        flow {
            if (request.processingMode != ProcessingMode.CLOUD) {
                emit(
                    EngineAskEvent.Failed(
                        askId = request.askId,
                        idempotencyKey = request.idempotencyKey,
                        failure = EngineFailure.InvalidRequest("CloudEngine only serves ProcessingMode.CLOUD"),
                    ),
                )
                return@flow
            }

            val headers =
                buildAuthHeaders(idempotencyKey = request.idempotencyKey)
                    ?: run {
                        emit(
                            EngineAskEvent.Failed(
                                askId = request.askId,
                                idempotencyKey = request.idempotencyKey,
                                failure = EngineFailure.AttestationFailed("Missing platform App Attestation token"),
                            ),
                        )
                        return@flow
                    }

            val isScenario = !request.scenarioId.isNullOrBlank()
            val effectivePhoto =
                if (isScenario) {
                    // F-14: Scenario turns never upload a photo.
                    null
                } else {
                    resolveVisualPhoto(request.photoUri?.trim()?.takeIf { it.isNotEmpty() })
                }

            val historySnapshot =
                if (isScenario) {
                    scenarioHistories[request.scenarioId]?.toList().orEmpty()
                } else {
                    visualHistory.toList()
                }

            val fields =
                buildMap {
                    put("ask_id", request.askId)
                    put("native_language", request.nativeLanguage.isoCode)
                    put("target_language", request.targetLanguage.isoCode)
                    put("level", request.level.name)
                    request.questionText
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { put("question_text", it) }
                    request.scenarioId
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { put("scenario_id", it) }
                    if (historySnapshot.isNotEmpty()) {
                        put("session_context", json.encodeToString(historySnapshot))
                    }
                    put("battery_saver", request.batterySaver.toString())
                }

            val httpReq =
                CloudHttpRequest(
                    method = "POST",
                    path = "$API_PREFIX/asks",
                    headers = headers + ("Accept" to "text/event-stream"),
                    fields = fields,
                    photoUri = effectivePhoto,
                    audioUri = request.audioUri,
                )

            var completedResponse: ResponseContract? = null
            var failed = false

            try {
                transport.streamAsk(httpReq).collect { frame ->
                    when (frame) {
                        is CloudSseFrame.Event -> {
                            when (frame.event) {
                                "response_segment" -> {
                                    val seg = parseSegmentEvent(frame.data)
                                    if (seg != null) {
                                        emit(
                                            EngineAskEvent.Segment(
                                                askId = seg.askId,
                                                responseId = seg.responseId,
                                                segment =
                                                    ResponseSegmentContract(
                                                        seq = seg.seq,
                                                        lang = seg.lang,
                                                        text = seg.text,
                                                    ),
                                            ),
                                        )
                                    }
                                }
                                "response_complete" -> {
                                    val parsed = parseResponseEvent(frame.data)
                                    if (parsed == null) {
                                        failed = true
                                        emit(
                                            EngineAskEvent.Failed(
                                                askId = request.askId,
                                                idempotencyKey = request.idempotencyKey,
                                                failure =
                                                    EngineFailure.InvalidRequest(
                                                        "Cloud response_complete violated Response schema",
                                                    ),
                                            ),
                                        )
                                    } else {
                                        completedResponse = parsed
                                        emit(EngineAskEvent.ResponseCompleted(parsed))
                                    }
                                }
                                "card_candidates" -> {
                                    val payload = parseCandidatesEvent(frame.data)
                                    if (payload != null) {
                                        emit(
                                            EngineAskEvent.CardCandidatesReady(
                                                askId = payload.askId,
                                                responseId = payload.responseId,
                                                candidates = payload.candidates,
                                            ),
                                        )
                                    }
                                }
                                "error" -> {
                                    failed = true
                                    emit(
                                        EngineAskEvent.Failed(
                                            askId = request.askId,
                                            idempotencyKey = request.idempotencyKey,
                                            failure = mapErrorBody(statusCode = 500, rawBody = frame.data),
                                        ),
                                    )
                                }
                            }
                        }
                        is CloudSseFrame.HttpError -> {
                            failed = true
                            emit(
                                EngineAskEvent.Failed(
                                    askId = request.askId,
                                    idempotencyKey = request.idempotencyKey,
                                    failure = mapErrorBody(frame.statusCode, frame.body),
                                ),
                            )
                        }
                        is CloudSseFrame.TransportError -> {
                            failed = true
                            emit(
                                EngineAskEvent.Failed(
                                    askId = request.askId,
                                    idempotencyKey = request.idempotencyKey,
                                    failure =
                                        when (frame.kind) {
                                            CloudTransportErrorKind.NETWORK_UNAVAILABLE ->
                                                EngineFailure.NetworkUnavailable(frame.message)
                                            CloudTransportErrorKind.TIMEOUT ->
                                                EngineFailure.Timeout(frame.message)
                                            CloudTransportErrorKind.CANCELLED ->
                                                EngineFailure.Cancelled(frame.message)
                                        },
                                ),
                            )
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            }

            val finalResp = completedResponse
            if (!failed && finalResp != null) {
                val turn =
                    CloudSessionTurnPayload(
                        question =
                            request.questionText
                                ?.trim()
                                .orEmpty()
                                .ifEmpty { "(audio)" },
                        response = finalResp.segments.joinToString(" ") { it.text }.take(200),
                    )
                if (isScenario) {
                    val key = request.scenarioId.orEmpty()
                    val list = scenarioHistories.getOrPut(key) { mutableListOf() }
                    list.add(turn)
                    while (list.size > maxScenarioTurns) list.removeAt(0)
                } else if (effectivePhoto != null) {
                    visualHistory.add(turn)
                    while (visualHistory.size > maxVisualFollowUpTurns) visualHistory.removeAt(0)
                }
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
            return EngineAskResult.Failure(request.askId, request.idempotencyKey, err)
        }
        val finalResp =
            response
                ?: return EngineAskResult.Failure(
                    request.askId,
                    request.idempotencyKey,
                    EngineFailure.InvalidRequest("Cloud SSE stream ended without response_complete"),
                )
        return EngineAskResult.Success(request.askId, request.idempotencyKey, finalResp, candidates)
    }

    override suspend fun cancelAsk(askId: String) {
        val headers = buildAuthHeaders(idempotencyKey = "cancel-$askId") ?: return
        transport.cancelAsk(
            CloudHttpRequest(
                method = "DELETE",
                path = "$API_PREFIX/asks/$askId",
                headers = headers,
            ),
        )
    }

    override suspend fun assessPronunciation(request: EnginePronunciationRequest): EnginePronunciationResult {
        if (request.processingMode != ProcessingMode.CLOUD) {
            return EnginePronunciationResult.Failure(
                attemptId = request.attemptId,
                idempotencyKey = request.idempotencyKey,
                failure = EngineFailure.InvalidRequest("CloudEngine only serves ProcessingMode.CLOUD"),
            )
        }
        val headers =
            buildAuthHeaders(idempotencyKey = request.idempotencyKey)
                ?: return EnginePronunciationResult.Failure(
                    attemptId = request.attemptId,
                    idempotencyKey = request.idempotencyKey,
                    failure = EngineFailure.AttestationFailed("Missing platform App Attestation token"),
                )

        val response =
            transport.assessPronunciation(
                CloudHttpRequest(
                    method = "POST",
                    path = "$API_PREFIX/pronunciation-assessments",
                    headers = headers,
                    fields =
                        mapOf(
                            "reference_term" to request.referenceTerm,
                            "target_language" to request.targetLanguage.isoCode,
                            "native_language" to request.nativeLanguage.isoCode,
                        ),
                    audioUri = request.audioUri,
                ),
            )

        if (response.statusCode !in 200..299) {
            return EnginePronunciationResult.Failure(
                attemptId = request.attemptId,
                idempotencyKey = request.idempotencyKey,
                failure = mapErrorBody(response.statusCode, response.body),
            )
        }

        return try {
            val decoded = ContractCodec.decodePronunciationAssessment(response.body)
            EnginePronunciationResult.Success(
                attemptId = request.attemptId,
                idempotencyKey = request.idempotencyKey,
                assessment = decoded,
            )
        } catch (ex: IllegalArgumentException) {
            EnginePronunciationResult.Failure(
                attemptId = request.attemptId,
                idempotencyKey = request.idempotencyKey,
                failure = EngineFailure.InvalidRequest(ex.message ?: "Invalid PAM payload"),
            )
        } catch (ex: SerializationException) {
            EnginePronunciationResult.Failure(
                attemptId = request.attemptId,
                idempotencyKey = request.idempotencyKey,
                failure = EngineFailure.InvalidRequest(ex.message ?: "Invalid PAM JSON"),
            )
        }
    }

    private suspend fun buildAuthHeaders(idempotencyKey: String): Map<String, String>? {
        val deviceId = deviceIdProvider().trim()
        val token = attestationProvider.attestationToken(deviceId)?.trim()
        if (deviceId.isEmpty() || token.isNullOrEmpty()) {
            return null
        }
        return buildMap {
            put(HEADER_DEVICE_ID, deviceId)
            put(HEADER_APP_VERSION, appVersion)
            put(HEADER_APP_ATTESTATION, token)
            normalizedAttestationPlatform?.let { platform ->
                put(HEADER_ATTESTATION_PLATFORM, platform)
            }
            put(HEADER_IDEMPOTENCY_KEY, idempotencyKey)
        }
    }

    private fun resolveVisualPhoto(incomingPhoto: String?): String? {
        if (incomingPhoto != null) {
            if (incomingPhoto != activePhotoUri) {
                activePhotoUri = incomingPhoto
                visualHistory.clear()
            }
            return activePhotoUri
        }
        return activePhotoUri
    }

    private fun parseSegmentEvent(raw: String): CloudSegmentSsePayload? =
        try {
            json.decodeFromString<CloudSegmentSsePayload>(raw)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun parseResponseEvent(raw: String): ResponseContract? =
        try {
            ContractCodec.decodeResponse(raw)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun parseCandidatesEvent(raw: String): CloudCandidatesSsePayload? =
        try {
            val parsed = json.decodeFromString<CloudCandidatesSsePayload>(raw)
            val validated =
                parsed.candidates.mapNotNull { candidate ->
                    try {
                        ContractCodec.decodeCardCandidate(ContractCodec.encodeCardCandidate(candidate))
                    } catch (_: IllegalArgumentException) {
                        null
                    }
                }
            parsed.copy(candidates = validated)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun mapErrorBody(
        statusCode: Int,
        rawBody: String,
    ): EngineFailure {
        val parsed =
            try {
                json.decodeFromString<CloudErrorBody>(rawBody)
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        val code = parsed?.code
        val message = parsed?.message ?: "Cloud error HTTP $statusCode"

        return when {
            statusCode == 401 ||
                statusCode == 403 ||
                code == "ATTESTATION_REQUIRED" ||
                code == "ATTESTATION_INVALID" ->
                EngineFailure.AttestationFailed(message)
            statusCode == 426 || code == "API_VERSION_UNSUPPORTED" ->
                EngineFailure.ApiVersionUnsupported(
                    message = message,
                    minSupportedAppVersion = parsed?.minSupportedAppVersion,
                )
            statusCode == 429 || code == "QUOTA_EXCEEDED" || code == "RATE_LIMITED" ->
                EngineFailure.QuotaExceeded(
                    message = message,
                    retryAfterSeconds = parsed?.retryAfterSeconds,
                )
            code == "POLICY_VIOLATION" ->
                EngineFailure.PolicyViolation(message)
            statusCode == 503 || code == "SERVICE_UNAVAILABLE" ->
                EngineFailure.ServerUnavailable(
                    message = message,
                    httpStatus = statusCode,
                    retryAfterSeconds = parsed?.retryAfterSeconds,
                )
            statusCode >= 500 ->
                EngineFailure.ServerUnavailable(
                    message = message,
                    httpStatus = statusCode,
                    retryAfterSeconds = parsed?.retryAfterSeconds,
                )
            else ->
                EngineFailure.InvalidRequest(message = message, code = code)
        }
    }

    companion object {
        const val API_PREFIX = "/api/cloud/v1"
        const val HEADER_DEVICE_ID = "X-Device-Id"
        const val HEADER_APP_VERSION = "X-App-Version"
        const val HEADER_APP_ATTESTATION = "X-App-Attestation"
        const val HEADER_ATTESTATION_PLATFORM = "X-Attestation-Platform"
        const val HEADER_IDEMPOTENCY_KEY = "Idempotency-Key"
        const val ATTESTATION_PLATFORM_ANDROID = "android"
        const val ATTESTATION_PLATFORM_IOS = "ios"
        const val DEFAULT_MAX_SCENARIO_TURNS = 10

        fun normalizeAttestationPlatform(raw: String?): String? {
            val normalized = raw?.trim()?.lowercase() ?: return null
            return when (normalized) {
                ATTESTATION_PLATFORM_ANDROID,
                ATTESTATION_PLATFORM_IOS,
                -> normalized
                else -> null
            }
        }
    }
}
