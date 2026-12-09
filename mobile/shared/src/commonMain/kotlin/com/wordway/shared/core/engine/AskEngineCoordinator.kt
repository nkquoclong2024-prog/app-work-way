package com.wordway.shared.core.engine

import com.wordway.shared.contracts.ContractCodec
import com.wordway.shared.core.Clock
import com.wordway.shared.core.ConsentType
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.IdGenerator
import com.wordway.shared.core.Learner
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.Track
import com.wordway.shared.core.ask.SessionLock
import com.wordway.shared.core.cards.AutoSaveOutcome
import com.wordway.shared.db.Asks
import com.wordway.shared.db.Responses
import com.wordway.shared.db.Scenario_sessions
import com.wordway.shared.db.WordwayDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray

internal class AskEngineCoordinator(
    private val database: WordwayDatabase,
    private val learnerId: String,
    private val clock: Clock,
    private val idGenerator: IdGenerator,
    private val engine: Engine?,
    private val currentLearner: () -> Learner,
    private val resolveTrack: (String?) -> CoreResult<Track>,
    private val hasActiveConsent: (ConsentType) -> Boolean,
    private val evaluateAutoSaveForTrack: (Track, List<CardCandidateContract>, String?) -> AutoSaveOutcome?,
    private val refreshState: () -> Unit,
) {
    private val drainMutex = Mutex()
    private val inFlightLock = SessionLock()
    private val inFlightRequests = mutableMapOf<String, InFlightRequestHandle>()

    internal enum class InFlightRequestKind {
        ASK,
        PRONUNCIATION,
    }

    internal class InFlightRequestHandle(
        val requestId: String,
        val kind: InFlightRequestKind,
        val processingMode: ProcessingMode,
        val engineJob: Job,
        val cancelledByConsent: CompletableDeferred<Unit> = CompletableDeferred(),
        val cancelledExplicitly: CompletableDeferred<Unit> = CompletableDeferred(),
        val engineCancelDispatched: CompletableDeferred<Unit> = CompletableDeferred(),
    )

    private sealed interface DispatchOutcome<out T> {
        data class Result<T>(
            val result: T,
        ) : DispatchOutcome<T>

        data object CancelledByConsentWithdrawal : DispatchOutcome<Nothing>

        data object CancelledExplicitly : DispatchOutcome<Nothing>
    }

    private data class PreparedAskInput(
        val track: Track,
        val questionText: String?,
        val audioUri: String?,
        val photoUri: String?,
        val scenarioId: String?,
    )

    private fun prepareAskInput(
        questionText: String?,
        audioUri: String?,
        photoUri: String?,
        scenarioId: String?,
        trackId: String?,
        processingMode: ProcessingMode,
    ): CoreResult<PreparedAskInput> {
        if (processingMode == ProcessingMode.CLOUD && !hasActiveConsent(ConsentType.CLOUD_PROCESSING)) {
            return CoreResult.Failure(CoreError.CloudConsentRequired)
        }

        val normalizedQuestion = questionText?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedAudio = audioUri?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedPhoto = photoUri?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedScenario = scenarioId?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedQuestion == null && normalizedAudio == null) {
            return CoreResult.Failure(
                CoreError.InvalidAsk("Ask requires non-blank questionText or audioUri"),
            )
        }

        val track =
            when (val resolved = resolveTrack(trackId)) {
                is CoreResult.Success -> resolved.value
                is CoreResult.Failure -> return resolved
            }

        if (normalizedScenario != null) {
            val scenarioRow =
                database.scenarioSessionsQueries
                    .selectScenarioSessionByIdAndTrack(id = normalizedScenario, track_id = track.id)
                    .executeAsOneOrNull()
                    ?: return CoreResult.Failure(CoreError.ScenarioSessionNotFound(normalizedScenario))
            if (scenarioRow.status != ScenarioSessionStatus.ACTIVE.name) {
                return CoreResult.Failure(
                    CoreError.InvalidScenarioSession("ScenarioSession $normalizedScenario is ${scenarioRow.status}"),
                )
            }
        }

        return CoreResult.Success(
            PreparedAskInput(
                track = track,
                questionText = normalizedQuestion,
                audioUri = normalizedAudio,
                photoUri = normalizedPhoto,
                scenarioId = normalizedScenario,
            ),
        )
    }

    suspend fun submitAsk(
        questionText: String?,
        audioUri: String?,
        photoUri: String?,
        scenarioId: String?,
        trackId: String?,
        processingMode: ProcessingMode,
        isOffline: Boolean,
    ): CoreResult<AskSubmissionOutcome> {
        val prepared =
            when (
                val prep =
                    prepareAskInput(
                        questionText = questionText,
                        audioUri = audioUri,
                        photoUri = photoUri,
                        scenarioId = scenarioId,
                        trackId = trackId,
                        processingMode = processingMode,
                    )
            ) {
                is CoreResult.Success -> prep.value
                is CoreResult.Failure -> return prep
            }

        if (processingMode == ProcessingMode.CLOUD && isOffline) {
            return enqueueNewCloudAsk(
                track = prepared.track,
                questionText = prepared.questionText,
                audioUri = prepared.audioUri,
                photoUri = prepared.photoUri,
                scenarioId = prepared.scenarioId,
            )
        }

        val activeEngine = engine ?: return CoreResult.Failure(CoreError.EngineNotConfigured)
        val askId = idGenerator.nextId()
        val idempotencyKey = idGenerator.nextId()
        val createdAt = clock.utcMs

        database.asksQueries.insertAsk(
            id = askId,
            track_id = prepared.track.id,
            processing_mode = processingMode.name,
            status = AskStatus.IN_FLIGHT.name,
            question_text = prepared.questionText,
            audio_uri = prepared.audioUri,
            photo_uri = prepared.photoUri,
            scenario_id = prepared.scenarioId,
            idempotency_key = idempotencyKey,
            created_at_utc_ms = createdAt,
            expires_at_utc_ms = null,
            updated_at_utc_ms = createdAt,
        )

        val request =
            EngineAskRequest(
                askId = askId,
                idempotencyKey = idempotencyKey,
                trackId = prepared.track.id,
                processingMode = processingMode,
                nativeLanguage = prepared.track.nativeLanguage,
                targetLanguage = prepared.track.targetLanguage,
                level = prepared.track.level,
                questionText = prepared.questionText,
                audioUri = prepared.audioUri,
                photoUri = prepared.photoUri,
                scenarioId = prepared.scenarioId,
                batterySaver = currentLearner().batterySaver,
                persona = currentLearner().persona,
            )

        return when (val dispatch = dispatchEngineAsk(activeEngine, request)) {
            DispatchOutcome.CancelledByConsentWithdrawal -> {
                database.asksQueries.updateAskStatus(
                    status = AskStatus.CANCELLED.name,
                    updated_at_utc_ms = clock.utcMs,
                    id = askId,
                )
                refreshState()
                CoreResult.Failure(CoreError.CloudConsentRequired)
            }
            DispatchOutcome.CancelledExplicitly -> {
                database.asksQueries.updateAskStatus(
                    status = AskStatus.CANCELLED.name,
                    updated_at_utc_ms = clock.utcMs,
                    id = askId,
                )
                refreshState()
                CoreResult.Failure(CoreError.EngineRequestFailed(EngineFailure.Cancelled()))
            }
            is DispatchOutcome.Result ->
                when (val result = dispatch.result) {
                    is EngineAskResult.Success -> {
                        val outcome =
                            completeAskWithAutoSave(
                                askId = askId,
                                track = prepared.track,
                                scenarioId = prepared.scenarioId,
                                photoUri = prepared.photoUri,
                                response = result.response,
                                cardCandidates = result.cardCandidates,
                            )
                        CoreResult.Success(outcome)
                    }
                    is EngineAskResult.Failure ->
                        handleAskEngineFailure(
                            askId = askId,
                            createdAtUtcMs = createdAt,
                            processingMode = processingMode,
                            failure = result.failure,
                        )
                }
        }
    }

    fun resetEngineFollowUpSessions() {
        engine?.resetFollowUpSessions()
    }

    fun streamAsk(
        questionText: String?,
        audioUri: String?,
        photoUri: String?,
        scenarioId: String?,
        trackId: String?,
        processingMode: ProcessingMode,
        isOffline: Boolean,
        autoSavePhotoUriProvider: (() -> String?)? = null,
    ): Flow<AskStreamEvent> =
        channelFlow {
            val prepared =
                when (
                    val prep =
                        prepareAskInput(
                            questionText = questionText,
                            audioUri = audioUri,
                            photoUri = photoUri,
                            scenarioId = scenarioId,
                            trackId = trackId,
                            processingMode = processingMode,
                        )
                ) {
                    is CoreResult.Success -> prep.value
                    is CoreResult.Failure -> {
                        send(AskStreamEvent.Failed(prep.error))
                        return@channelFlow
                    }
                }

            if (processingMode == ProcessingMode.CLOUD && isOffline) {
                when (
                    val queued =
                        enqueueNewCloudAsk(
                            track = prepared.track,
                            questionText = prepared.questionText,
                            audioUri = prepared.audioUri,
                            photoUri = prepared.photoUri,
                            scenarioId = prepared.scenarioId,
                        )
                ) {
                    is CoreResult.Success ->
                        when (val outcome = queued.value) {
                            is AskSubmissionOutcome.Queued -> send(AskStreamEvent.Queued(outcome))
                            is AskSubmissionOutcome.Completed -> send(AskStreamEvent.Completed(outcome))
                        }
                    is CoreResult.Failure -> send(AskStreamEvent.Failed(queued.error))
                }
                return@channelFlow
            }

            val activeEngine = engine
            if (activeEngine == null) {
                send(AskStreamEvent.Failed(CoreError.EngineNotConfigured))
                return@channelFlow
            }

            val askId = idGenerator.nextId()
            val idempotencyKey = idGenerator.nextId()
            val createdAt = clock.utcMs

            database.asksQueries.insertAsk(
                id = askId,
                track_id = prepared.track.id,
                processing_mode = processingMode.name,
                status = AskStatus.IN_FLIGHT.name,
                question_text = prepared.questionText,
                audio_uri = prepared.audioUri,
                photo_uri = prepared.photoUri,
                scenario_id = prepared.scenarioId,
                idempotency_key = idempotencyKey,
                created_at_utc_ms = createdAt,
                expires_at_utc_ms = null,
                updated_at_utc_ms = createdAt,
            )

            val request =
                EngineAskRequest(
                    askId = askId,
                    idempotencyKey = idempotencyKey,
                    trackId = prepared.track.id,
                    processingMode = processingMode,
                    nativeLanguage = prepared.track.nativeLanguage,
                    targetLanguage = prepared.track.targetLanguage,
                    level = prepared.track.level,
                    questionText = prepared.questionText,
                    audioUri = prepared.audioUri,
                    photoUri = prepared.photoUri,
                    scenarioId = prepared.scenarioId,
                    batterySaver = currentLearner().batterySaver,
                    persona = currentLearner().persona,
                )

            var completedResponse: ResponseContract? = null
            var receivedCandidates: List<CardCandidateContract> = emptyList()
            var streamFailure: EngineFailure? = null

            val streamJob =
                launch(start = CoroutineStart.LAZY) {
                    activeEngine.streamAskEvents(request).collect { event ->
                        if (processingMode == ProcessingMode.CLOUD && !hasActiveConsent(ConsentType.CLOUD_PROCESSING)) {
                            throw CancellationException("Cloud consent withdrawn")
                        }
                        when (event) {
                            is EngineAskEvent.StageChanged ->
                                send(
                                    AskStreamEvent.StageChanged(
                                        askId = askId,
                                        stage = event.stage,
                                    ),
                                )
                            is EngineAskEvent.ObjectDetected ->
                                send(
                                    AskStreamEvent.ObjectDetected(
                                        askId = event.askId,
                                        responseId = event.responseId,
                                        term = event.term,
                                        senseVi = event.senseVi,
                                        phonetic = event.phonetic,
                                    ),
                                )
                            is EngineAskEvent.TextDelta ->
                                send(
                                    AskStreamEvent.TextDelta(
                                        askId = event.askId,
                                        responseId = event.responseId,
                                        seq = event.seq,
                                        lang = event.lang,
                                        delta = event.delta,
                                    ),
                                )
                            is EngineAskEvent.Segment ->
                                send(
                                    AskStreamEvent.Segment(
                                        askId = event.askId,
                                        responseId = event.responseId,
                                        segment = event.segment,
                                    ),
                                )
                            is EngineAskEvent.ResponseCompleted -> {
                                completedResponse = event.response
                                send(AskStreamEvent.ResponseCompleted(askId = askId, response = event.response))
                            }
                            is EngineAskEvent.CardCandidatesReady -> {
                                receivedCandidates = event.candidates
                                send(
                                    AskStreamEvent.CardCandidatesReady(
                                        askId = event.askId,
                                        responseId = event.responseId,
                                        candidates = event.candidates,
                                    ),
                                )
                            }
                            is EngineAskEvent.RuntimeFallback ->
                                send(
                                    AskStreamEvent.RuntimeFallback(
                                        askId = event.askId,
                                        reason = event.reason,
                                        noticeVi = event.noticeVi,
                                    ),
                                )
                            is EngineAskEvent.Failed -> {
                                streamFailure = event.failure
                            }
                        }
                    }
                }

            val handle =
                InFlightRequestHandle(
                    requestId = askId,
                    kind = InFlightRequestKind.ASK,
                    processingMode = processingMode,
                    engineJob = streamJob,
                )
            inFlightLock.withLock {
                inFlightRequests[askId] = handle
            }
            if (processingMode == ProcessingMode.CLOUD && !hasActiveConsent(ConsentType.CLOUD_PROCESSING)) {
                inFlightLock.withLock {
                    inFlightRequests.remove(askId)
                }
                streamJob.cancel()
                database.asksQueries.updateAskStatus(
                    status = AskStatus.CANCELLED.name,
                    updated_at_utc_ms = clock.utcMs,
                    id = askId,
                )
                refreshState()
                send(AskStreamEvent.Failed(CoreError.CloudConsentRequired))
                return@channelFlow
            }

            try {
                streamJob.start()
                streamJob.join()

                when {
                    handle.cancelledByConsent.isCompleted ||
                        (processingMode == ProcessingMode.CLOUD && !hasActiveConsent(ConsentType.CLOUD_PROCESSING)) -> {
                        withContext(NonCancellable) {
                            database.asksQueries.updateAskStatus(
                                status = AskStatus.CANCELLED.name,
                                updated_at_utc_ms = clock.utcMs,
                                id = askId,
                            )
                            ensureEngineCancelled(activeEngine, handle)
                            refreshState()
                        }
                        send(AskStreamEvent.Failed(CoreError.CloudConsentRequired))
                    }
                    handle.cancelledExplicitly.isCompleted -> {
                        withContext(NonCancellable) {
                            database.asksQueries.updateAskStatus(
                                status = AskStatus.CANCELLED.name,
                                updated_at_utc_ms = clock.utcMs,
                                id = askId,
                            )
                            ensureEngineCancelled(activeEngine, handle)
                            refreshState()
                        }
                        send(AskStreamEvent.Failed(CoreError.EngineRequestFailed(EngineFailure.Cancelled())))
                    }
                    !isActive -> {
                        withContext(NonCancellable) {
                            database.asksQueries.updateAskStatus(
                                status = AskStatus.CANCELLED.name,
                                updated_at_utc_ms = clock.utcMs,
                                id = askId,
                            )
                            ensureEngineCancelled(activeEngine, handle)
                            refreshState()
                        }
                    }
                    else -> {
                        val failure = streamFailure
                        val finalResponse = completedResponse
                        when {
                            failure != null -> {
                                when (
                                    val handled =
                                        handleAskEngineFailure(
                                            askId = askId,
                                            createdAtUtcMs = createdAt,
                                            processingMode = processingMode,
                                            failure = failure,
                                        )
                                ) {
                                    is CoreResult.Success ->
                                        when (val outcome = handled.value) {
                                            is AskSubmissionOutcome.Queued -> send(AskStreamEvent.Queued(outcome))
                                            is AskSubmissionOutcome.Completed -> send(AskStreamEvent.Completed(outcome))
                                        }
                                    is CoreResult.Failure -> send(AskStreamEvent.Failed(handled.error))
                                }
                            }
                            finalResponse != null -> {
                                val effectiveAutoSavePhoto = autoSavePhotoUriProvider?.invoke() ?: prepared.photoUri
                                val outcome =
                                    completeAskWithAutoSave(
                                        askId = askId,
                                        track = prepared.track,
                                        scenarioId = prepared.scenarioId,
                                        photoUri = effectiveAutoSavePhoto,
                                        response = finalResponse,
                                        cardCandidates = receivedCandidates,
                                    )
                                send(AskStreamEvent.Completed(outcome))
                            }
                            else -> {
                                database.asksQueries.updateAskStatus(
                                    status = AskStatus.FAILED.name,
                                    updated_at_utc_ms = clock.utcMs,
                                    id = askId,
                                )
                                refreshState()
                                send(
                                    AskStreamEvent.Failed(
                                        CoreError.EngineRequestFailed(
                                            EngineFailure.InvalidRequest(
                                                "Engine stream ended without a completed Response",
                                            ),
                                        ),
                                    ),
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    database.asksQueries.updateAskStatus(
                        status = AskStatus.CANCELLED.name,
                        updated_at_utc_ms = clock.utcMs,
                        id = askId,
                    )
                    ensureEngineCancelled(activeEngine, handle)
                    refreshState()
                }
                throw e
            } finally {
                inFlightLock.withLock {
                    inFlightRequests.remove(askId)
                }
            }
        }

    suspend fun assessPronunciation(
        referenceTerm: String,
        audioUri: String,
        trackId: String?,
        processingMode: ProcessingMode,
    ): CoreResult<PronunciationAssessmentContract> {
        if (processingMode == ProcessingMode.CLOUD && !hasActiveConsent(ConsentType.CLOUD_PROCESSING)) {
            return CoreResult.Failure(CoreError.CloudConsentRequired)
        }

        val normalizedTerm = referenceTerm.trim()
        val normalizedAudio = audioUri.trim()
        if (normalizedTerm.isEmpty() || normalizedAudio.isEmpty()) {
            return CoreResult.Failure(
                CoreError.InvalidPronunciationAttempt("referenceTerm and audioUri must not be blank"),
            )
        }

        val track =
            when (val resolved = resolveTrack(trackId)) {
                is CoreResult.Success -> resolved.value
                is CoreResult.Failure -> return resolved
            }

        val activeEngine = engine ?: return CoreResult.Failure(CoreError.EngineNotConfigured)
        val request =
            EnginePronunciationRequest(
                attemptId = idGenerator.nextId(),
                idempotencyKey = idGenerator.nextId(),
                trackId = track.id,
                processingMode = processingMode,
                referenceTerm = normalizedTerm,
                targetLanguage = track.targetLanguage,
                nativeLanguage = track.nativeLanguage,
                audioUri = normalizedAudio,
            )

        return when (val dispatch = dispatchEnginePronunciation(activeEngine, request)) {
            DispatchOutcome.CancelledByConsentWithdrawal -> CoreResult.Failure(CoreError.CloudConsentRequired)
            DispatchOutcome.CancelledExplicitly ->
                CoreResult.Failure(
                    CoreError.EngineRequestFailed(EngineFailure.Cancelled()),
                )
            is DispatchOutcome.Result ->
                when (val result = dispatch.result) {
                    is EnginePronunciationResult.Success -> CoreResult.Success(result.assessment)
                    is EnginePronunciationResult.Failure ->
                        CoreResult.Failure(
                            CoreError.EngineRequestFailed(result.failure),
                        )
                }
        }
    }

    fun startScenarioSession(
        scenarioCode: String,
        trackId: String?,
    ): CoreResult<ScenarioSession> {
        val normalizedCode = scenarioCode.trim()
        if (normalizedCode.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidScenarioSession("scenarioCode must not be blank"))
        }
        val track =
            when (val resolved = resolveTrack(trackId)) {
                is CoreResult.Success -> resolved.value
                is CoreResult.Failure -> return resolved
            }
        val now = clock.utcMs
        val sessionId = idGenerator.nextId()
        database.scenarioSessionsQueries.insertScenarioSession(
            id = sessionId,
            track_id = track.id,
            scenario_code = normalizedCode,
            turn_count = 0L,
            status = ScenarioSessionStatus.ACTIVE.name,
            started_at_utc_ms = now,
            updated_at_utc_ms = now,
        )
        val created = requireNotNull(scenarioSession(sessionId))
        return CoreResult.Success(created)
    }

    fun scenarioSession(sessionId: String): ScenarioSession? =
        database.scenarioSessionsQueries
            .selectScenarioSessionById(id = sessionId, learner_id = learnerId)
            .executeAsOneOrNull()
            ?.toDomain()

    fun scenarioSessions(trackId: String?): List<ScenarioSession> {
        val track =
            when (val resolved = resolveTrack(trackId)) {
                is CoreResult.Success -> resolved.value
                is CoreResult.Failure -> return emptyList()
            }
        return database.scenarioSessionsQueries
            .selectScenarioSessionsByTrack(track.id)
            .executeAsList()
            .map { it.toDomain() }
    }

    fun updateScenarioSessionStatus(
        sessionId: String,
        status: ScenarioSessionStatus,
    ): CoreResult<ScenarioSession> {
        database.scenarioSessionsQueries
            .selectScenarioSessionById(id = sessionId, learner_id = learnerId)
            .executeAsOneOrNull()
            ?: return CoreResult.Failure(CoreError.ScenarioSessionNotFound(sessionId))
        database.scenarioSessionsQueries.updateScenarioSessionStatus(
            status = status.name,
            updated_at_utc_ms = clock.utcMs,
            id = sessionId,
        )
        return CoreResult.Success(requireNotNull(scenarioSession(sessionId)))
    }

    fun askById(askId: String): AskRecord? =
        database.asksQueries
            .selectAskById(id = askId, learner_id = learnerId)
            .executeAsOneOrNull()
            ?.toDomain()

    fun responseForAsk(askId: String): StoredResponse? =
        database.responsesQueries
            .selectResponseByAskId(ask_id = askId, learner_id = learnerId)
            .executeAsOneOrNull()
            ?.toDomain()

    fun loadActiveQueuedAsks(): List<QueuedAsk> =
        database.asksQueries
            .selectActiveQueuedAsksByLearner(learner_id = learnerId, expires_at_utc_ms = clock.utcMs)
            .executeAsList()
            .map { it.toQueuedAsk() }

    fun queuedAsks(trackId: String? = null): List<QueuedAsk> {
        val now = clock.utcMs
        val expired = expireStaleQueuedAsks(now)
        if (expired.isNotEmpty()) {
            refreshState()
        }
        val rows =
            if (trackId == null) {
                database.asksQueries
                    .selectActiveQueuedAsksByLearner(learner_id = learnerId, expires_at_utc_ms = now)
                    .executeAsList()
            } else {
                database.asksQueries
                    .selectActiveQueuedAsksByTrack(
                        learner_id = learnerId,
                        track_id = trackId,
                        expires_at_utc_ms = now,
                    ).executeAsList()
            }
        return rows.map { it.toQueuedAsk() }
    }

    suspend fun drainQueuedAsks(): CoreResult<DrainQueuedAsksResult> {
        if (!hasActiveConsent(ConsentType.CLOUD_PROCESSING)) {
            return CoreResult.Failure(CoreError.CloudConsentRequired)
        }
        val activeEngine = engine ?: return CoreResult.Failure(CoreError.EngineNotConfigured)

        return drainMutex.withLock {
            if (!hasActiveConsent(ConsentType.CLOUD_PROCESSING)) {
                return@withLock CoreResult.Failure(CoreError.CloudConsentRequired)
            }

            val completed = mutableListOf<AskSubmissionOutcome.Completed>()
            val expiredIds = expireStaleQueuedAsks(clock.utcMs).toMutableList()
            val failedIds = mutableListOf<String>()
            var stoppedByTransientFailure: EngineFailure? = null
            var haltedByConsentWithdrawal = false

            val candidates =
                database.asksQueries
                    .selectActiveQueuedAsksByLearner(learner_id = learnerId, expires_at_utc_ms = clock.utcMs)
                    .executeAsList()

            for (row in candidates) {
                if (!hasActiveConsent(ConsentType.CLOUD_PROCESSING)) {
                    haltedByConsentWithdrawal = true
                    break
                }

                val current =
                    database.asksQueries
                        .selectAskById(id = row.id, learner_id = learnerId)
                        .executeAsOneOrNull()
                if (current == null || current.status != AskStatus.QUEUED.name) {
                    continue
                }

                val itemNow = clock.utcMs
                val expiresAt = current.expires_at_utc_ms
                if (expiresAt != null && itemNow >= expiresAt) {
                    database.asksQueries.updateAskStatus(
                        status = AskStatus.EXPIRED.name,
                        updated_at_utc_ms = itemNow,
                        id = current.id,
                    )
                    expiredIds.add(current.id)
                    continue
                }

                val track =
                    when (val resolved = resolveTrack(current.track_id)) {
                        is CoreResult.Success -> resolved.value
                        is CoreResult.Failure -> {
                            database.asksQueries.updateAskStatus(
                                status = AskStatus.FAILED.name,
                                updated_at_utc_ms = clock.utcMs,
                                id = current.id,
                            )
                            failedIds.add(current.id)
                            continue
                        }
                    }

                database.asksQueries.transitionQueuedAskToInFlight(
                    updated_at_utc_ms = clock.utcMs,
                    id = current.id,
                )

                val request =
                    EngineAskRequest(
                        askId = current.id,
                        idempotencyKey = current.idempotency_key,
                        trackId = track.id,
                        processingMode = ProcessingMode.CLOUD,
                        nativeLanguage = track.nativeLanguage,
                        targetLanguage = track.targetLanguage,
                        level = track.level,
                        questionText = current.question_text,
                        audioUri = current.audio_uri,
                        photoUri = current.photo_uri,
                        scenarioId = current.scenario_id,
                        batterySaver = currentLearner().batterySaver,
                        persona = currentLearner().persona,
                    )

                when (val dispatch = dispatchEngineAsk(activeEngine, request)) {
                    DispatchOutcome.CancelledByConsentWithdrawal -> {
                        database.asksQueries.updateAskStatus(
                            status = AskStatus.CANCELLED.name,
                            updated_at_utc_ms = clock.utcMs,
                            id = current.id,
                        )
                        haltedByConsentWithdrawal = true
                        break
                    }
                    DispatchOutcome.CancelledExplicitly -> {
                        database.asksQueries.updateAskStatus(
                            status = AskStatus.CANCELLED.name,
                            updated_at_utc_ms = clock.utcMs,
                            id = current.id,
                        )
                        failedIds.add(current.id)
                    }
                    is DispatchOutcome.Result ->
                        when (val result = dispatch.result) {
                            is EngineAskResult.Success -> {
                                val outcome =
                                    completeAskWithAutoSave(
                                        askId = current.id,
                                        track = track,
                                        scenarioId = current.scenario_id,
                                        photoUri = current.photo_uri,
                                        response = result.response,
                                        cardCandidates = result.cardCandidates,
                                    )
                                completed.add(outcome)
                            }
                            is EngineAskResult.Failure -> {
                                if (result.failure.isTransient) {
                                    database.asksQueries.updateAskToQueued(
                                        expires_at_utc_ms =
                                            current.expires_at_utc_ms
                                                ?: (current.created_at_utc_ms + QUEUED_ASK_TTL_MS),
                                        updated_at_utc_ms = clock.utcMs,
                                        id = current.id,
                                    )
                                    stoppedByTransientFailure = result.failure
                                    break
                                } else {
                                    val status =
                                        if (result.failure is EngineFailure.Cancelled) {
                                            AskStatus.CANCELLED
                                        } else {
                                            AskStatus.FAILED
                                        }
                                    database.asksQueries.updateAskStatus(
                                        status = status.name,
                                        updated_at_utc_ms = clock.utcMs,
                                        id = current.id,
                                    )
                                    failedIds.add(current.id)
                                }
                            }
                        }
                }
            }

            refreshState()
            val remainingCount = loadActiveQueuedAsks().size
            CoreResult.Success(
                DrainQueuedAsksResult(
                    completed = completed,
                    expiredIds = expiredIds,
                    failedIds = failedIds,
                    remainingQueuedCount = remainingCount,
                    stoppedByTransientFailure = stoppedByTransientFailure,
                    haltedByConsentWithdrawal = haltedByConsentWithdrawal,
                ),
            )
        }
    }

    fun deleteQueuedAsk(askId: String): CoreResult<Unit> {
        val existing =
            database.asksQueries
                .selectAskById(id = askId, learner_id = learnerId)
                .executeAsOneOrNull()
        if (existing == null || existing.status != AskStatus.QUEUED.name) {
            return CoreResult.Failure(CoreError.QueuedAskNotFound(askId))
        }
        database.asksQueries.deleteQueuedAskById(id = askId, learner_id = learnerId)
        refreshState()
        return CoreResult.Success(Unit)
    }

    suspend fun cancelAsk(askId: String): CoreResult<AskRecord> {
        val existing =
            database.asksQueries
                .selectAskById(id = askId, learner_id = learnerId)
                .executeAsOneOrNull()
                ?: return CoreResult.Failure(CoreError.AskNotFound(askId))

        val handle = inFlightLock.withLock { inFlightRequests[askId] }
        if (handle != null && handle.kind == InFlightRequestKind.ASK) {
            handle.cancelledExplicitly.complete(Unit)
            handle.engineJob.cancel()
            database.asksQueries.updateAskStatus(
                status = AskStatus.CANCELLED.name,
                updated_at_utc_ms = clock.utcMs,
                id = askId,
            )
            engine?.let { activeEngine ->
                ensureEngineCancelled(activeEngine, handle)
            }
        } else if (existing.status == AskStatus.IN_FLIGHT.name || existing.status == AskStatus.QUEUED.name) {
            database.asksQueries.updateAskStatus(
                status = AskStatus.CANCELLED.name,
                updated_at_utc_ms = clock.utcMs,
                id = askId,
            )
            if (existing.status == AskStatus.IN_FLIGHT.name) {
                engine?.cancelAsk(askId)
            }
        }

        refreshState()
        val updated = requireNotNull(askById(askId))
        return CoreResult.Success(updated)
    }

    fun markInFlightCloudAsksCancelledInDb(nowUtcMs: Long) {
        database.asksQueries.markInFlightCloudAsksCancelled(
            updated_at_utc_ms = nowUtcMs,
            learner_id = learnerId,
        )
    }

    fun cancelInFlightCloudHandlesSync(): List<InFlightRequestHandle> {
        val cloudHandles =
            inFlightLock.withLock {
                inFlightRequests.values
                    .filter { handle -> handle.processingMode == ProcessingMode.CLOUD }
                    .toList()
            }
        cloudHandles.forEach { handle ->
            handle.cancelledByConsent.complete(Unit)
            handle.engineJob.cancel()
        }
        return cloudHandles
    }

    suspend fun awaitEngineCancellations(handles: List<InFlightRequestHandle>) {
        val activeEngine = engine ?: return
        handles.forEach { handle ->
            ensureEngineCancelled(activeEngine, handle)
        }
    }

    private fun completeAskWithAutoSave(
        askId: String,
        track: Track,
        scenarioId: String?,
        photoUri: String?,
        response: ResponseContract,
        cardCandidates: List<CardCandidateContract>,
    ): AskSubmissionOutcome.Completed {
        val completedAt = clock.utcMs
        persistCompletedAsk(
            askId = askId,
            scenarioId = scenarioId,
            response = response,
            cardCandidates = cardCandidates,
            completedAtUtcMs = completedAt,
        )
        val autoSaveOutcome =
            if (currentLearner().autoSave && cardCandidates.isNotEmpty()) {
                evaluateAutoSaveForTrack(track, cardCandidates, photoUri)
            } else {
                null
            }
        refreshState()
        val ask = requireNotNull(askById(askId)) { "Ask $askId missing after completion" }
        return AskSubmissionOutcome.Completed(
            ask = ask,
            response = response,
            cardCandidates = cardCandidates,
            autoSaveOutcome = autoSaveOutcome,
        )
    }

    private fun handleAskEngineFailure(
        askId: String,
        createdAtUtcMs: Long,
        processingMode: ProcessingMode,
        failure: EngineFailure,
    ): CoreResult<AskSubmissionOutcome> {
        if (processingMode == ProcessingMode.CLOUD && failure.isTransient) {
            val now = clock.utcMs
            val queued =
                database.transactionWithResult {
                    expireStaleQueuedAsks(now)
                    val activeCount =
                        database.asksQueries
                            .countActiveQueuedAsksByLearner(learner_id = learnerId, expires_at_utc_ms = now)
                            .executeAsOne()
                    if (activeCount >= MAX_QUEUED_ASKS) {
                        database.asksQueries.deleteAskById(id = askId)
                        null
                    } else {
                        val expiresAt = createdAtUtcMs + QUEUED_ASK_TTL_MS
                        database.asksQueries.updateAskToQueued(
                            expires_at_utc_ms = expiresAt,
                            updated_at_utc_ms = now,
                            id = askId,
                        )
                        requireNotNull(
                            database.asksQueries
                                .selectAskById(id = askId, learner_id = learnerId)
                                .executeAsOneOrNull()
                                ?.toQueuedAsk(),
                        )
                    }
                }
            refreshState()
            return if (queued == null) {
                CoreResult.Failure(CoreError.QueuedAskLimitReached(MAX_QUEUED_ASKS))
            } else {
                CoreResult.Success(
                    AskSubmissionOutcome.Queued(
                        queuedAsk = queued,
                        reason = failure,
                    ),
                )
            }
        }
        val status =
            if (failure is EngineFailure.Cancelled) {
                AskStatus.CANCELLED
            } else {
                AskStatus.FAILED
            }
        database.asksQueries.updateAskStatus(
            status = status.name,
            updated_at_utc_ms = clock.utcMs,
            id = askId,
        )
        refreshState()
        return CoreResult.Failure(CoreError.EngineRequestFailed(failure))
    }

    private suspend fun dispatchEngineAsk(
        activeEngine: Engine,
        request: EngineAskRequest,
    ): DispatchOutcome<EngineAskResult> =
        dispatchEngineRequest(
            activeEngine = activeEngine,
            requestId = request.askId,
            kind = InFlightRequestKind.ASK,
            processingMode = request.processingMode,
            onExternalCancellation = {
                database.asksQueries.updateAskStatus(
                    status = AskStatus.CANCELLED.name,
                    updated_at_utc_ms = clock.utcMs,
                    id = request.askId,
                )
                refreshState()
            },
            call = { activeEngine.submitAsk(request) },
        )

    private suspend fun dispatchEnginePronunciation(
        activeEngine: Engine,
        request: EnginePronunciationRequest,
    ): DispatchOutcome<EnginePronunciationResult> =
        dispatchEngineRequest(
            activeEngine = activeEngine,
            requestId = request.attemptId,
            kind = InFlightRequestKind.PRONUNCIATION,
            processingMode = request.processingMode,
            onExternalCancellation = {},
            call = { activeEngine.assessPronunciation(request) },
        )

    private suspend fun <T> dispatchEngineRequest(
        activeEngine: Engine,
        requestId: String,
        kind: InFlightRequestKind,
        processingMode: ProcessingMode,
        onExternalCancellation: () -> Unit,
        call: suspend () -> T,
    ): DispatchOutcome<T> =
        coroutineScope {
            val deferred =
                async(start = CoroutineStart.LAZY) {
                    call()
                }
            val handle =
                InFlightRequestHandle(
                    requestId = requestId,
                    kind = kind,
                    processingMode = processingMode,
                    engineJob = deferred,
                )
            inFlightLock.withLock {
                inFlightRequests[requestId] = handle
            }
            if (processingMode == ProcessingMode.CLOUD && !hasActiveConsent(ConsentType.CLOUD_PROCESSING)) {
                inFlightLock.withLock {
                    inFlightRequests.remove(requestId)
                }
                deferred.cancel()
                return@coroutineScope DispatchOutcome.CancelledByConsentWithdrawal
            }

            try {
                deferred.start()
                val result = deferred.await()
                if (handle.cancelledByConsent.isCompleted) {
                    ensureEngineCancelled(activeEngine, handle)
                    return@coroutineScope DispatchOutcome.CancelledByConsentWithdrawal
                }
                if (handle.cancelledExplicitly.isCompleted) {
                    ensureEngineCancelled(activeEngine, handle)
                    return@coroutineScope DispatchOutcome.CancelledExplicitly
                }
                if (processingMode == ProcessingMode.CLOUD && !hasActiveConsent(ConsentType.CLOUD_PROCESSING)) {
                    ensureEngineCancelled(activeEngine, handle)
                    return@coroutineScope DispatchOutcome.CancelledByConsentWithdrawal
                }
                DispatchOutcome.Result(result)
            } catch (e: CancellationException) {
                when {
                    handle.cancelledByConsent.isCompleted -> {
                        withContext(NonCancellable) {
                            ensureEngineCancelled(activeEngine, handle)
                        }
                        DispatchOutcome.CancelledByConsentWithdrawal
                    }
                    handle.cancelledExplicitly.isCompleted -> {
                        withContext(NonCancellable) {
                            ensureEngineCancelled(activeEngine, handle)
                        }
                        DispatchOutcome.CancelledExplicitly
                    }
                    else -> {
                        withContext(NonCancellable) {
                            onExternalCancellation()
                            ensureEngineCancelled(activeEngine, handle)
                        }
                        throw e
                    }
                }
            } finally {
                inFlightLock.withLock {
                    inFlightRequests.remove(requestId)
                }
            }
        }

    private suspend fun ensureEngineCancelled(
        activeEngine: Engine,
        handle: InFlightRequestHandle,
    ) {
        if (handle.engineCancelDispatched.complete(Unit)) {
            when (handle.kind) {
                InFlightRequestKind.ASK -> activeEngine.cancelAsk(handle.requestId)
                InFlightRequestKind.PRONUNCIATION -> activeEngine.cancelPronunciation(handle.requestId)
            }
        }
    }

    private fun enqueueNewCloudAsk(
        track: Track,
        questionText: String?,
        audioUri: String?,
        photoUri: String?,
        scenarioId: String?,
    ): CoreResult<AskSubmissionOutcome> {
        val now = clock.utcMs
        val queued =
            database.transactionWithResult {
                expireStaleQueuedAsks(now)
                val activeCount =
                    database.asksQueries
                        .countActiveQueuedAsksByLearner(learner_id = learnerId, expires_at_utc_ms = now)
                        .executeAsOne()
                if (activeCount >= MAX_QUEUED_ASKS) {
                    null
                } else {
                    val askId = idGenerator.nextId()
                    val idempotencyKey = idGenerator.nextId()
                    val expiresAt = now + QUEUED_ASK_TTL_MS
                    database.asksQueries.insertAsk(
                        id = askId,
                        track_id = track.id,
                        processing_mode = ProcessingMode.CLOUD.name,
                        status = AskStatus.QUEUED.name,
                        question_text = questionText,
                        audio_uri = audioUri,
                        photo_uri = photoUri,
                        scenario_id = scenarioId,
                        idempotency_key = idempotencyKey,
                        created_at_utc_ms = now,
                        expires_at_utc_ms = expiresAt,
                        updated_at_utc_ms = now,
                    )
                    requireNotNull(
                        database.asksQueries
                            .selectAskById(id = askId, learner_id = learnerId)
                            .executeAsOneOrNull()
                            ?.toQueuedAsk(),
                    )
                }
            }
        refreshState()
        return if (queued == null) {
            CoreResult.Failure(CoreError.QueuedAskLimitReached(MAX_QUEUED_ASKS))
        } else {
            CoreResult.Success(AskSubmissionOutcome.Queued(queuedAsk = queued))
        }
    }

    private fun expireStaleQueuedAsks(nowUtcMs: Long): List<String> {
        val expiredIds =
            database.asksQueries
                .selectExpiredQueuedAskIds(learner_id = learnerId, expires_at_utc_ms = nowUtcMs)
                .executeAsList()
        if (expiredIds.isNotEmpty()) {
            database.asksQueries.markExpiredQueuedAsks(
                updated_at_utc_ms = nowUtcMs,
                expires_at_utc_ms = nowUtcMs,
                learner_id = learnerId,
            )
        }
        return expiredIds
    }

    private fun persistCompletedAsk(
        askId: String,
        scenarioId: String?,
        response: ResponseContract,
        cardCandidates: List<CardCandidateContract>,
        completedAtUtcMs: Long,
    ) {
        val encodedResponse = ContractCodec.encodeResponse(response)
        val encodedCandidates = encodeCardCandidates(cardCandidates)
        database.transaction {
            database.asksQueries.updateAskStatus(
                status = AskStatus.COMPLETED.name,
                updated_at_utc_ms = completedAtUtcMs,
                id = askId,
            )
            database.responsesQueries.insertResponse(
                id = response.responseId,
                ask_id = askId,
                payload_json = encodedResponse,
                card_candidates_json = encodedCandidates,
                created_at_utc_ms = completedAtUtcMs,
            )
            if (scenarioId != null) {
                database.scenarioSessionsQueries.incrementScenarioTurnCount(
                    updated_at_utc_ms = completedAtUtcMs,
                    id = scenarioId,
                )
            }
        }
    }

    companion object {
        const val MAX_QUEUED_ASKS: Int = 10
        const val QUEUED_ASK_TTL_MS: Long = 7L * 24 * 60 * 60 * 1000L

        private val json =
            Json {
                ignoreUnknownKeys = false
                isLenient = false
                explicitNulls = true
            }

        private fun encodeCardCandidates(candidates: List<CardCandidateContract>): String {
            val elements =
                candidates.map { candidate ->
                    json.parseToJsonElement(ContractCodec.encodeCardCandidate(candidate))
                }
            return JsonArray(elements).toString()
        }

        internal fun decodeCardCandidates(rawJson: String): List<CardCandidateContract> {
            val array = json.parseToJsonElement(rawJson).jsonArray
            return array.map { element ->
                ContractCodec.decodeCardCandidate(element.toString())
            }
        }
    }
}

private fun Scenario_sessions.toDomain(): ScenarioSession =
    ScenarioSession(
        id = id,
        trackId = track_id,
        scenarioCode = scenario_code,
        turnCount = turn_count.toInt(),
        status = ScenarioSessionStatus.valueOf(status),
        startedAtUtcMs = started_at_utc_ms,
        updatedAtUtcMs = updated_at_utc_ms,
    )

private fun Asks.toDomain(): AskRecord =
    AskRecord(
        id = id,
        trackId = track_id,
        processingMode = ProcessingMode.valueOf(processing_mode),
        status = AskStatus.valueOf(status),
        questionText = question_text,
        audioUri = audio_uri,
        photoUri = photo_uri,
        scenarioId = scenario_id,
        idempotencyKey = idempotency_key,
        createdAtUtcMs = created_at_utc_ms,
        expiresAtUtcMs = expires_at_utc_ms,
        updatedAtUtcMs = updated_at_utc_ms,
    )

private fun Asks.toQueuedAsk(): QueuedAsk =
    QueuedAsk(
        id = id,
        trackId = track_id,
        questionText = question_text,
        audioUri = audio_uri,
        photoUri = photo_uri,
        scenarioId = scenario_id,
        idempotencyKey = idempotency_key,
        createdAtUtcMs = created_at_utc_ms,
        expiresAtUtcMs = requireNotNull(expires_at_utc_ms) { "QueuedAsk $id must have expires_at_utc_ms" },
        updatedAtUtcMs = updated_at_utc_ms,
    )

private fun Responses.toDomain(): StoredResponse =
    StoredResponse(
        id = id,
        askId = ask_id,
        response = ContractCodec.decodeResponse(payload_json),
        cardCandidates = AskEngineCoordinator.decodeCardCandidates(card_candidates_json),
        createdAtUtcMs = created_at_utc_ms,
    )
