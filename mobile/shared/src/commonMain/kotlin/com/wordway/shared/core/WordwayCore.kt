package com.wordway.shared.core

import app.cash.sqldelight.db.SqlDriver
import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.PronunciationAssessment
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.ask.AlwaysOnlineConnectivityPort
import com.wordway.shared.core.ask.AskSession
import com.wordway.shared.core.ask.ConnectivityPort
import com.wordway.shared.core.ask.NoOpObjectCutoutPort
import com.wordway.shared.core.ask.ObjectCutoutPort
import com.wordway.shared.core.cards.AutoSaveOutcome
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.CardEdit
import com.wordway.shared.core.cards.CardManager
import com.wordway.shared.core.cards.CardOrigin
import com.wordway.shared.core.cards.CardPhoto
import com.wordway.shared.core.cards.CollectionFilter
import com.wordway.shared.core.cards.DuplicateResolution
import com.wordway.shared.core.cards.EditCardOutcome
import com.wordway.shared.core.cards.EditCollisionResolution
import com.wordway.shared.core.cards.IncompleteCardInput
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.cards.Topic
import com.wordway.shared.core.cards.Trip
import com.wordway.shared.core.engine.AskEngineCoordinator
import com.wordway.shared.core.engine.AskRecord
import com.wordway.shared.core.engine.AskStreamEvent
import com.wordway.shared.core.engine.AskSubmissionOutcome
import com.wordway.shared.core.engine.DrainQueuedAsksResult
import com.wordway.shared.core.engine.Engine
import com.wordway.shared.core.engine.EngineFailure
import com.wordway.shared.core.engine.PronunciationAssessmentContract
import com.wordway.shared.core.engine.QueuedAsk
import com.wordway.shared.core.engine.ScenarioSession
import com.wordway.shared.core.engine.ScenarioSessionStatus
import com.wordway.shared.core.engine.StoredResponse
import com.wordway.shared.core.minigame.MinigameAnswerOutcome
import com.wordway.shared.core.minigame.MinigameAvailability
import com.wordway.shared.core.minigame.MinigameEngine
import com.wordway.shared.core.minigame.MinigameKind
import com.wordway.shared.core.minigame.MinigamePreferences
import com.wordway.shared.core.minigame.MinigameQuestion
import com.wordway.shared.core.minigame.MinigameRound
import com.wordway.shared.core.moments.BlockSenderOutcome
import com.wordway.shared.core.moments.CachedMoment
import com.wordway.shared.core.moments.CircleFriend
import com.wordway.shared.core.moments.DirectMomentTtl
import com.wordway.shared.core.moments.DiscoverFeedState
import com.wordway.shared.core.moments.DiscoverMoment
import com.wordway.shared.core.moments.DrainPendingMomentsResult
import com.wordway.shared.core.moments.FriendInvite
import com.wordway.shared.core.moments.MomentAuthProvider
import com.wordway.shared.core.moments.MomentReportReason
import com.wordway.shared.core.moments.MomentsAccountState
import com.wordway.shared.core.moments.MomentsManager
import com.wordway.shared.core.moments.MomentsTransport
import com.wordway.shared.core.moments.PendingMomentSend
import com.wordway.shared.core.moments.PushTokenPlatform
import com.wordway.shared.core.moments.SaveDiscoverMomentOutcome
import com.wordway.shared.core.moments.SaveMomentOutcome
import com.wordway.shared.core.moments.SeenMomentReason
import com.wordway.shared.core.moments.SendMomentOutcome
import com.wordway.shared.core.moments.SentMomentItem
import com.wordway.shared.core.moments.SquarePhotoPayload
import com.wordway.shared.core.moments.WidgetMomentSnapshot
import com.wordway.shared.core.packs.DeviceAssessment
import com.wordway.shared.core.packs.DeviceCapabilities
import com.wordway.shared.core.packs.DeviceTierClassifier
import com.wordway.shared.core.packs.DeviceTierThresholds
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackEntry
import com.wordway.shared.core.packs.ModelPackManager
import com.wordway.shared.core.packs.NetworkPolicy
import com.wordway.shared.core.packs.OfflineBenchmarkMetrics
import com.wordway.shared.core.progress.DailyGoal
import com.wordway.shared.core.progress.ProgressSnapshot
import com.wordway.shared.core.progress.ProgressTracker
import com.wordway.shared.core.review.PronunciationAttemptOutcome
import com.wordway.shared.core.review.PronunciationAttemptRecord
import com.wordway.shared.core.review.RecallOutcome
import com.wordway.shared.core.review.RecallRecord
import com.wordway.shared.core.review.ReviewScheduler
import com.wordway.shared.core.scenarios.CuratedScenario
import com.wordway.shared.core.scenarios.CuratedScenarioCatalog
import com.wordway.shared.core.scenarios.OfflineAsrStrategy
import com.wordway.shared.core.speech.PronunciationBandLabels
import com.wordway.shared.core.speech.PronunciationCapability
import com.wordway.shared.core.speech.PronunciationCapabilityResolver
import com.wordway.shared.core.speech.PronunciationFeedback
import com.wordway.shared.core.speech.TextToSpeechPort
import com.wordway.shared.core.speech.TtsOrchestrator
import com.wordway.shared.core.speech.WordCheckEvaluator
import com.wordway.shared.core.speech.WordCheckOutcome
import com.wordway.shared.core.streak.LearningDay
import com.wordway.shared.core.streak.StreakState
import com.wordway.shared.core.streak.StreakTracker
import com.wordway.shared.db.Consents
import com.wordway.shared.db.Learner_profile
import com.wordway.shared.db.Model_packs
import com.wordway.shared.db.Tracks
import com.wordway.shared.db.WordwayDatabase
import com.wordway.shared.db.createWordwayDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

/**
 * Seam 1: Application Façade for Wordway's shared KMP core learning engine.
 */
class WordwayCore(
    internal val database: WordwayDatabase,
    private val clock: Clock = systemClock(),
    private val idGenerator: IdGenerator = RandomUuidGenerator,
    private val engine: Engine? = null,
    private val momentsTransport: MomentsTransport? = null,
    textToSpeechPort: TextToSpeechPort? = null,
    objectCutoutPort: ObjectCutoutPort = NoOpObjectCutoutPort,
    connectivityPort: ConnectivityPort = AlwaysOnlineConnectivityPort,
    sessionScope: CoroutineScope? = null,
) : AutoCloseable {
    constructor(
        driver: SqlDriver,
        clock: Clock = systemClock(),
        idGenerator: IdGenerator = RandomUuidGenerator,
        engine: Engine? = null,
        momentsTransport: MomentsTransport? = null,
        textToSpeechPort: TextToSpeechPort? = null,
        objectCutoutPort: ObjectCutoutPort = NoOpObjectCutoutPort,
        connectivityPort: ConnectivityPort = AlwaysOnlineConnectivityPort,
        sessionScope: CoroutineScope? = null,
    ) : this(
        database = createWordwayDatabase(driver),
        clock = clock,
        idGenerator = idGenerator,
        engine = engine,
        momentsTransport = momentsTransport,
        textToSpeechPort = textToSpeechPort,
        objectCutoutPort = objectCutoutPort,
        connectivityPort = connectivityPort,
        sessionScope = sessionScope,
    )

    private val learnerId: String
    private val streakTracker: StreakTracker
    private val cardManager: CardManager
    private val reviewScheduler: ReviewScheduler
    private val askCoordinator: AskEngineCoordinator
    private val modelPackManager: ModelPackManager
    private val progressTracker: ProgressTracker
    private val minigameEngine: MinigameEngine
    private val momentsManager: MomentsManager
    private var latestDeviceAssessment: DeviceAssessment? = null
    private val stateListeners = mutableListOf<(WordwayUiState) -> Unit>()
    private val _state: MutableStateFlow<WordwayUiState>
    val state: StateFlow<WordwayUiState>
        get() = _state.asStateFlow()
    val ttsOrchestrator: TtsOrchestrator? = textToSpeechPort?.let { TtsOrchestrator(port = it) }
    val askSession: AskSession

    init {
        learnerId = ensureLearnerInitialized()
        streakTracker =
            StreakTracker(
                database = database,
                learnerId = learnerId,
                clock = clock,
            )
        cardManager =
            CardManager(
                database = database,
                clock = clock,
                idGenerator = idGenerator,
                streakTracker = streakTracker,
            )
        reviewScheduler =
            ReviewScheduler(
                database = database,
                cardManager = cardManager,
                streakTracker = streakTracker,
                clock = clock,
                idGenerator = idGenerator,
            )
        askCoordinator =
            AskEngineCoordinator(
                database = database,
                learnerId = learnerId,
                clock = clock,
                idGenerator = idGenerator,
                engine = engine,
                currentLearner = { learner() },
                resolveTrack = ::resolveTrackForEngine,
                hasActiveConsent = ::hasActiveConsent,
                evaluateAutoSaveForTrack = { track, candidates, photoUri ->
                    when (
                        val res =
                            cardManager.evaluateAutoSave(
                                activeTrack = track,
                                autoSaveEnabled = true,
                                candidates = candidates,
                                photoUri = photoUri,
                                tripId = null,
                            )
                    ) {
                        is CoreResult.Success -> res.value
                        is CoreResult.Failure -> null
                    }
                },
                refreshState = { refreshState() },
            )
        modelPackManager =
            ModelPackManager(
                database = database,
                learnerId = learnerId,
                clock = clock,
                currentPacks = { loadPersistedModelPacks(learnerId) },
                refreshState = { refreshState() },
            )
        progressTracker =
            ProgressTracker(
                database = database,
                clock = clock,
            )
        minigameEngine =
            MinigameEngine(
                clock = clock,
                recordMinigameRecall = { cardId, passed ->
                    recordRecall(cardId = cardId, source = RecallSource.MINIGAME, passed = passed)
                },
            )
        momentsManager =
            MomentsManager(
                database = database,
                learnerId = learnerId,
                clock = clock,
                idGenerator = idGenerator,
                transport = momentsTransport,
                cardManager = cardManager,
                activeTrack = { activeTrack() },
                allTracks = { tracks() },
                createTrackForLanguage = { lang, level ->
                    createTrack(targetLanguage = lang, level = level, activate = false)
                },
                refreshState = { refreshState() },
            )
        _state = MutableStateFlow(loadUiState())
        askSession =
            AskSession(
                askCoordinator = askCoordinator,
                cardManager = cardManager,
                objectCutoutPort = objectCutoutPort,
                connectivityPort = connectivityPort,
                ttsOrchestrator = ttsOrchestrator,
                currentLearner = { learner() },
                activeTrack = { activeTrack() },
                isOfflineCoreReadyProvider = { isOfflineCoreReady() },
                onCardsMutated = { refreshState() },
                onQueueOrSessionMutated = { refreshState() },
                parentScope = sessionScope,
            )
    }

    override fun close() {
        askSession.close()
    }

    fun learner(): Learner = _state.value.learner

    fun tracks(): List<Track> = _state.value.tracks

    fun activeTrack(): Track? = _state.value.activeTrack

    fun createTrack(
        targetLanguage: TargetLanguage,
        level: Level,
        dailyReviewCap: Int = DEFAULT_DAILY_REVIEW_CAP,
        activate: Boolean = true,
    ): CoreResult<Track> {
        if (dailyReviewCap <= 0) {
            return CoreResult.Failure(CoreError.InvalidDailyReviewCap(dailyReviewCap))
        }

        val nativeLanguage = _state.value.learner.nativeLanguage
        val existing =
            database.tracksQueries
                .selectTrackByLanguages(
                    learner_id = learnerId,
                    native_language = nativeLanguage.isoCode,
                    target_language = targetLanguage.isoCode,
                ).executeAsOneOrNull()
        if (existing != null) {
            return CoreResult.Failure(CoreError.TrackAlreadyExists(targetLanguage))
        }

        val now = clock.utcMs
        val trackId = idGenerator.nextId()
        val shouldActivate = activate || _state.value.learner.activeTrackId == null

        database.transaction {
            database.tracksQueries.insertTrack(
                id = trackId,
                learner_id = learnerId,
                native_language = nativeLanguage.isoCode,
                target_language = targetLanguage.isoCode,
                level = level.name,
                daily_review_cap = dailyReviewCap.toLong(),
                created_at_utc_ms = now,
                updated_at_utc_ms = now,
            )
            if (shouldActivate) {
                database.learnerProfileQueries.updateActiveTrack(
                    active_track_id = trackId,
                    updated_at_utc_ms = now,
                    id = learnerId,
                )
            }
        }

        val updatedState = refreshState()
        if (shouldActivate) {
            askSession.onActiveTrackSwitched()
        }
        val created = requireNotNull(updatedState.tracks.firstOrNull { it.id == trackId })
        return CoreResult.Success(created)
    }

    fun switchActiveTrack(trackId: String): CoreResult<Track> {
        val existing =
            database.tracksQueries
                .selectTrackById(id = trackId, learner_id = learnerId)
                .executeAsOneOrNull()
                ?: return CoreResult.Failure(CoreError.TrackNotFound(trackId))

        database.learnerProfileQueries.updateActiveTrack(
            active_track_id = existing.id,
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )

        val updatedState = refreshState()
        askSession.onActiveTrackSwitched()
        val active = requireNotNull(updatedState.activeTrack)
        return CoreResult.Success(active)
    }

    fun updateTrackLevel(
        trackId: String,
        level: Level,
    ): CoreResult<Track> {
        database.tracksQueries
            .selectTrackById(id = trackId, learner_id = learnerId)
            .executeAsOneOrNull()
            ?: return CoreResult.Failure(CoreError.TrackNotFound(trackId))

        database.tracksQueries.updateTrackLevel(
            level = level.name,
            updated_at_utc_ms = clock.utcMs,
            id = trackId,
            learner_id = learnerId,
        )

        val updatedState = refreshState()
        val updated = requireNotNull(updatedState.tracks.firstOrNull { it.id == trackId })
        return CoreResult.Success(updated)
    }

    fun updateTrackDailyReviewCap(
        trackId: String,
        dailyReviewCap: Int,
    ): CoreResult<Track> {
        if (dailyReviewCap <= 0) {
            return CoreResult.Failure(CoreError.InvalidDailyReviewCap(dailyReviewCap))
        }
        database.tracksQueries
            .selectTrackById(id = trackId, learner_id = learnerId)
            .executeAsOneOrNull()
            ?: return CoreResult.Failure(CoreError.TrackNotFound(trackId))

        database.tracksQueries.updateTrackDailyReviewCap(
            daily_review_cap = dailyReviewCap.toLong(),
            updated_at_utc_ms = clock.utcMs,
            id = trackId,
            learner_id = learnerId,
        )

        val updatedState = refreshState()
        val updated = requireNotNull(updatedState.tracks.firstOrNull { it.id == trackId })
        return CoreResult.Success(updated)
    }

    fun recordDeviceTier(
        tier: DeviceTier,
        offlineBenchmarkPassed: Boolean? = null,
    ): Learner {
        database.learnerProfileQueries.updateDeviceTier(
            device_tier = tier.name,
            offline_benchmark_passed = offlineBenchmarkPassed?.let { if (it) 1L else 0L },
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )
        return refreshState().learner
    }

    fun hasActiveConsent(type: ConsentType): Boolean = type in _state.value.activeConsents

    fun consentHistory(type: ConsentType? = null): List<ConsentRecord> =
        if (type == null) {
            database.consentsQueries
                .selectConsentsByLearner(learnerId)
                .executeAsList()
                .map { it.toDomain() }
        } else {
            database.consentsQueries
                .selectConsentsByLearnerAndType(learner_id = learnerId, consent_type = type.name)
                .executeAsList()
                .map { it.toDomain() }
        }

    fun recordConsent(
        type: ConsentType,
        decision: ConsentDecision,
        policyVersion: String = DEFAULT_CONSENT_POLICY_VERSION,
    ): ConsentRecord =
        recordConsentInternal(
            type = type,
            decision = decision,
            policyVersion = policyVersion,
        ).first

    private fun recordConsentInternal(
        type: ConsentType,
        decision: ConsentDecision,
        policyVersion: String,
    ): Pair<ConsentRecord, List<AskEngineCoordinator.InFlightRequestHandle>> {
        val normalizedPolicyVersion = policyVersion.trim()
        require(normalizedPolicyVersion.isNotEmpty()) { "policyVersion must not be blank" }

        val now = clock.utcMs
        val tzOffset = clock.tzOffsetMinutes
        val recordId = idGenerator.nextId()
        val isCloudWithdrawal =
            type == ConsentType.CLOUD_PROCESSING && decision == ConsentDecision.WITHDRAWN

        database.transaction {
            database.consentsQueries.insertConsent(
                id = recordId,
                learner_id = learnerId,
                consent_type = type.name,
                decision = decision.name,
                policy_version = normalizedPolicyVersion,
                recorded_at_utc_ms = now,
                recorded_tz_offset_minutes = tzOffset.toLong(),
            )
            if (isCloudWithdrawal) {
                if (_state.value.learner.processingMode == ProcessingMode.CLOUD) {
                    database.learnerProfileQueries.updateProcessingMode(
                        processing_mode = ProcessingMode.OFFLINE.name,
                        updated_at_utc_ms = now,
                        id = learnerId,
                    )
                }
                askCoordinator.markInFlightCloudAsksCancelledInDb(now)
            }
        }

        val cancelledHandles =
            if (isCloudWithdrawal) {
                askSession.onCloudConsentWithdrawn()
                askCoordinator.cancelInFlightCloudHandlesSync()
            } else {
                emptyList()
            }

        refreshState()
        val record =
            ConsentRecord(
                id = recordId,
                type = type,
                decision = decision,
                policyVersion = normalizedPolicyVersion,
                recordedAtUtcMs = now,
                recordedTzOffsetMinutes = tzOffset,
            )
        return record to cancelledHandles
    }

    fun setProcessingMode(mode: ProcessingMode): CoreResult<Learner> {
        if (mode == ProcessingMode.CLOUD && !hasActiveConsent(ConsentType.CLOUD_PROCESSING)) {
            return CoreResult.Failure(CoreError.CloudConsentRequired)
        }

        database.learnerProfileQueries.updateProcessingMode(
            processing_mode = mode.name,
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )
        return CoreResult.Success(refreshState().learner)
    }

    fun updateSettings(
        autoSave: Boolean? = null,
        batterySaver: Boolean? = null,
        handsFree: Boolean? = null,
    ): Learner {
        val current = _state.value.learner
        database.learnerProfileQueries.updateSettings(
            auto_save_enabled = if (autoSave ?: current.autoSave) 1L else 0L,
            battery_saver_enabled = if (batterySaver ?: current.batterySaver) 1L else 0L,
            hands_free_enabled = if (handsFree ?: current.handsFree) 1L else 0L,
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )
        return refreshState().learner
    }

    fun setPersona(persona: Persona): Learner {
        database.learnerProfileQueries.updatePersona(
            persona = persona.name,
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )
        return refreshState().learner
    }

    fun selectActiveCorePack(packId: String): CoreResult<Learner> {
        val descriptor =
            ModelPackCatalog.descriptorFor(packId)
                ?: return CoreResult.Failure(CoreError.ModelPackNotFound(packId))
        if (descriptor.tier != ModelPackTier.CORE_OFFLINE) {
            return CoreResult.Failure(
                CoreError.InvalidModelPack("Pack '$packId' is not a CORE_OFFLINE model pack"),
            )
        }
        val persisted = modelPacks().firstOrNull { it.id == packId }
        if (persisted == null || persisted.status != ModelPackStatus.INSTALLED) {
            return CoreResult.Failure(
                CoreError.InvalidModelPack("Model pack '$packId' must be installed before activation"),
            )
        }
        database.learnerProfileQueries.updateActiveCorePackId(
            active_core_pack_id = descriptor.id,
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )
        return CoreResult.Success(refreshState().learner)
    }

    fun activeCoreModelPackDescriptor(): ModelPackDescriptor? {
        val installedCoreIds =
            modelPacks()
                .filter { it.tier == ModelPackTier.CORE_OFFLINE && it.status == ModelPackStatus.INSTALLED }
                .map { it.id }
                .toSet()
        val chosen = learner().activeCorePackId
        if (chosen in installedCoreIds) {
            return ModelPackCatalog.descriptorFor(chosen)
        }
        val fallbackInstalledId = installedCoreIds.firstOrNull()
        if (fallbackInstalledId != null) {
            return ModelPackCatalog.descriptorFor(fallbackInstalledId)
        }
        return ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_PACK_ID)
    }

    fun recordOfflineBenchmark(metrics: OfflineBenchmarkMetrics): Learner {
        val passed = metrics.passedLatencyThreshold()
        val encoded = benchmarkJson.encodeToString(OfflineBenchmarkMetrics.serializer(), metrics)
        database.learnerProfileQueries.updateLastBenchmark(
            offline_benchmark_passed = if (passed) 1L else 0L,
            last_benchmark_json = encoded,
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )
        return refreshState().learner
    }

    fun modelPacks(): List<ModelPack> = _state.value.modelPacks

    fun assessDevice(
        capabilities: DeviceCapabilities,
        thresholds: DeviceTierThresholds = DeviceTierThresholds.DEFAULT,
    ): DeviceAssessment {
        val assessment = DeviceTierClassifier.assess(capabilities = capabilities, thresholds = thresholds)
        latestDeviceAssessment = assessment
        recordDeviceTier(
            tier = assessment.tier,
            offlineBenchmarkPassed = assessment.offlineBenchmarkPassed,
        )
        return assessment
    }

    fun modelPackCatalog(): List<ModelPackEntry> = modelPackManager.catalog()

    fun startModelPackDownload(
        packId: String,
        freeStorageBytes: Long,
        networkPolicy: NetworkPolicy = NetworkPolicy(isOnWifi = true),
    ): CoreResult<ModelPack> =
        modelPackManager.startDownload(
            packId = packId,
            freeStorageBytes = freeStorageBytes,
            networkPolicy = networkPolicy,
        )

    fun updateModelPackProgress(
        packId: String,
        downloadedBytes: Long,
    ): CoreResult<ModelPack> =
        modelPackManager.updateDownloadProgress(
            packId = packId,
            downloadedBytes = downloadedBytes,
        )

    fun pauseModelPackDownload(packId: String): CoreResult<ModelPack> = modelPackManager.pauseDownload(packId)

    fun completeModelPackDownload(
        packId: String,
        actualChecksumSha256: String,
    ): CoreResult<ModelPack> =
        modelPackManager.completeDownload(
            packId = packId,
            actualChecksumSha256 = actualChecksumSha256,
        )

    fun failModelPackDownload(packId: String): CoreResult<ModelPack> = modelPackManager.failModelPackDownload(packId)

    fun failModelPackDownload(
        packId: String,
        reason: String,
    ): CoreResult<ModelPack> = modelPackManager.failModelPackDownload(packId = packId, reason = reason)

    fun reconcileModelPackStorage(
        installedPackIdsOnDisk: Set<String>,
        partialBytesByPackId: Map<String, Long> = emptyMap(),
    ) {
        modelPackManager.reconcileModelPackStorage(
            installedPackIdsOnDisk = installedPackIdsOnDisk,
            partialBytesByPackId = partialBytesByPackId,
        )
    }

    fun removeModelPack(packId: String): CoreResult<Unit> {
        val result = modelPackManager.removePack(packId)
        if (result is CoreResult.Success && learner().activeCorePackId == packId) {
            val nextInstalledCoreId =
                modelPacks()
                    .firstOrNull {
                        it.tier == ModelPackTier.CORE_OFFLINE &&
                            it.status == ModelPackStatus.INSTALLED &&
                            it.id != packId
                    }?.id
                    ?: ModelPackCatalog.CORE_OFFLINE_PACK_ID
            database.learnerProfileQueries.updateActiveCorePackId(
                active_core_pack_id = nextInstalledCoreId,
                updated_at_utc_ms = clock.utcMs,
                id = learnerId,
            )
            refreshState()
        }
        return result
    }

    fun isOfflineCoreReady(): Boolean = modelPackManager.isOfflineCoreReady()

    fun isTargetLanguagePackReady(targetLanguage: TargetLanguage): Boolean =
        modelPackManager.isTargetLanguagePackReady(targetLanguage)

    fun isPronunciationPamReady(): Boolean = modelPackManager.isPronunciationPamReady()

    fun upsertModelPack(
        id: String,
        tier: ModelPackTier,
        targetLanguage: TargetLanguage?,
        version: String,
        sizeBytes: Long,
        downloadedBytes: Long,
        checksumSha256: String,
        status: ModelPackStatus,
    ): CoreResult<ModelPack> {
        val normalizedId = id.trim()
        val normalizedVersion = version.trim()
        if (normalizedId.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidModelPack("ModelPack id must not be blank"))
        }
        if (normalizedVersion.isEmpty()) {
            return CoreResult.Failure(CoreError.InvalidModelPack("ModelPack version must not be blank"))
        }
        if (sizeBytes < 0L || downloadedBytes < 0L || downloadedBytes > sizeBytes) {
            return CoreResult.Failure(
                CoreError.InvalidModelPack("Invalid byte range: downloaded=$downloadedBytes, size=$sizeBytes"),
            )
        }
        if (tier == ModelPackTier.TARGET_LANGUAGE && targetLanguage == null) {
            return CoreResult.Failure(
                CoreError.InvalidModelPack("TARGET_LANGUAGE pack requires a targetLanguage"),
            )
        }

        database.modelPacksQueries.upsertModelPack(
            id = normalizedId,
            learner_id = learnerId,
            tier = tier.name,
            target_language = targetLanguage?.isoCode,
            version = normalizedVersion,
            size_bytes = sizeBytes,
            downloaded_bytes = downloadedBytes,
            checksum_sha256 = checksumSha256,
            status = status.name,
            updated_at_utc_ms = clock.utcMs,
        )

        val updatedState = refreshState()
        val saved = requireNotNull(updatedState.modelPacks.firstOrNull { it.id == normalizedId })
        return CoreResult.Success(saved)
    }

    fun deleteModelPack(id: String) {
        database.modelPacksQueries.deleteModelPackById(
            id = id,
            learner_id = learnerId,
        )
        refreshState()
    }

    fun saveCardCandidate(
        candidate: CardCandidate,
        photoUri: String? = null,
        tripId: String? = null,
        origin: CardOrigin = CardOrigin.AI,
        sourceSender: String? = null,
        resolution: DuplicateResolution = DuplicateResolution.PromptOnSenseMismatch,
    ): CoreResult<SaveCardOutcome> {
        val result =
            cardManager.saveCardCandidate(
                activeTrack = activeTrack(),
                candidate = candidate,
                photoUri = photoUri,
                tripId = tripId,
                origin = origin,
                sourceSender = sourceSender,
                resolution = resolution,
            )
        if (result is CoreResult.Success && result.value !is SaveCardOutcome.DuplicateMatch) {
            refreshState()
        }
        return result
    }

    fun evaluateAutoSave(
        candidates: List<CardCandidate>,
        photoUri: String? = null,
        tripId: String? = null,
    ): CoreResult<AutoSaveOutcome> {
        val result =
            cardManager.evaluateAutoSave(
                activeTrack = activeTrack(),
                autoSaveEnabled = learner().autoSave,
                candidates = candidates,
                photoUri = photoUri,
                tripId = tripId,
            )
        if (result is CoreResult.Success && result.value is AutoSaveOutcome.AutoSaved) {
            refreshState()
        }
        return result
    }

    fun createManualCard(
        input: ManualCardInput,
        resolution: DuplicateResolution = DuplicateResolution.PromptOnSenseMismatch,
    ): CoreResult<SaveCardOutcome> {
        val result =
            cardManager.createManualCard(
                activeTrack = activeTrack(),
                input = input,
                resolution = resolution,
            )
        if (result is CoreResult.Success && result.value !is SaveCardOutcome.DuplicateMatch) {
            refreshState()
        }
        return result
    }

    fun saveIncompleteCard(input: IncompleteCardInput): CoreResult<Card> {
        val result =
            cardManager.saveIncompleteCard(
                activeTrack = activeTrack(),
                input = input,
            )
        if (result is CoreResult.Success) {
            refreshState()
        }
        return result
    }

    fun completeIncompleteCard(
        cardId: String,
        candidate: CardCandidate,
        photoUri: String? = null,
        collisionResolution: EditCollisionResolution = EditCollisionResolution.OfferMerge,
    ): CoreResult<EditCardOutcome> {
        val result =
            cardManager.completeIncompleteCard(
                activeTrack = activeTrack(),
                cardId = cardId,
                candidate = candidate,
                photoUri = photoUri,
                collisionResolution = collisionResolution,
            )
        if ((result is CoreResult.Success && result.value !is EditCardOutcome.MergeOffered) ||
            (result is CoreResult.Failure && result.error is CoreError.ClockRollbackDetected)
        ) {
            refreshState()
        }
        return result
    }

    fun editCard(
        cardId: String,
        edit: CardEdit,
        collisionResolution: EditCollisionResolution = EditCollisionResolution.OfferMerge,
    ): CoreResult<EditCardOutcome> {
        val result =
            cardManager.editCard(
                activeTrack = activeTrack(),
                cardId = cardId,
                edit = edit,
                collisionResolution = collisionResolution,
            )
        if ((result is CoreResult.Success && result.value !is EditCardOutcome.MergeOffered) ||
            (result is CoreResult.Failure && result.error is CoreError.ClockRollbackDetected)
        ) {
            refreshState()
        }
        return result
    }

    fun mergeCards(
        sourceCardId: String,
        targetCardId: String,
    ): CoreResult<Card> {
        val result =
            cardManager.mergeCards(
                activeTrack = activeTrack(),
                sourceCardId = sourceCardId,
                targetCardId = targetCardId,
            )
        if (result is CoreResult.Success) {
            refreshState()
        }
        return result
    }

    fun deleteCard(cardId: String): CoreResult<Unit> {
        val result =
            cardManager.deleteCard(
                activeTrack = activeTrack(),
                cardId = cardId,
            )
        if (result is CoreResult.Success) {
            refreshState()
        }
        return result
    }

    fun addPhotoToCard(
        cardId: String,
        uri: String,
        setAsCover: Boolean = true,
    ): CoreResult<Card> {
        val result =
            cardManager.addPhotoToCard(
                activeTrack = activeTrack(),
                cardId = cardId,
                uri = uri,
                setAsCover = setAsCover,
            )
        if (result is CoreResult.Success) {
            refreshState()
        }
        return result
    }

    fun setCoverPhoto(
        cardId: String,
        photoId: String,
    ): CoreResult<Card> {
        val result =
            cardManager.setCoverPhoto(
                activeTrack = activeTrack(),
                cardId = cardId,
                photoId = photoId,
            )
        if (result is CoreResult.Success) {
            refreshState()
        }
        return result
    }

    fun removePhotoFromCard(
        cardId: String,
        photoId: String,
    ): CoreResult<Card> {
        val result =
            cardManager.removePhotoFromCard(
                activeTrack = activeTrack(),
                cardId = cardId,
                photoId = photoId,
            )
        if (result is CoreResult.Success) {
            refreshState()
        }
        return result
    }

    fun nextReviewPhoto(cardId: String): CoreResult<CardPhoto?> =
        cardManager.nextReviewPhoto(activeTrack = activeTrack(), cardId = cardId)

    fun trips(): List<Trip> = cardManager.trips(activeTrackId = activeTrack()?.id)

    fun activeTrip(): Trip? = cardManager.activeTrip(activeTrackId = activeTrack()?.id)

    fun createTrip(
        name: String,
        startDate: String,
        endDate: String? = null,
        activate: Boolean = true,
    ): CoreResult<Trip> {
        val result =
            cardManager.createTrip(
                activeTrack = activeTrack(),
                name = name,
                startDate = startDate,
                endDate = endDate,
                activate = activate,
            )
        if (result is CoreResult.Success) {
            refreshState()
        }
        return result
    }

    fun setTripActive(
        tripId: String,
        active: Boolean,
    ): CoreResult<Trip> {
        val result =
            cardManager.setTripActive(
                activeTrack = activeTrack(),
                tripId = tripId,
                active = active,
            )
        if (result is CoreResult.Success) {
            refreshState()
        }
        return result
    }

    fun deleteTrip(tripId: String): CoreResult<Unit> {
        val result =
            cardManager.deleteTrip(
                activeTrack = activeTrack(),
                tripId = tripId,
            )
        if (result is CoreResult.Success) {
            refreshState()
        }
        return result
    }

    fun topics(): List<Topic> = cardManager.topics()

    fun createTopic(name: String): CoreResult<Topic> = cardManager.createTopic(name)

    fun dueReviewCards(): List<Card> = cardManager.dueReviewCards(activeTrackId = activeTrack()?.id)

    fun reviewEligibleCards(): List<Card> = cardManager.reviewEligibleCards(activeTrackId = activeTrack()?.id)

    fun minigameEligibleCards(): List<Card> = cardManager.minigameEligibleCards(activeTrackId = activeTrack()?.id)

    fun momentEligibleCards(publicOnly: Boolean = false): List<Card> =
        cardManager.momentEligibleCards(activeTrackId = activeTrack()?.id, publicOnly = publicOnly)

    fun card(cardId: String): Card? = cardManager.card(cardId = cardId, activeTrackId = activeTrack()?.id)

    fun collection(filter: CollectionFilter = CollectionFilter()): List<Card> =
        cardManager.collection(activeTrackId = activeTrack()?.id, filter = filter)

    fun savedCardCount(): Int = cardManager.savedCardCount(activeTrackId = activeTrack()?.id)

    fun reviewQueue(limit: Int? = null): List<Card> =
        reviewScheduler.reviewQueue(activeTrack = activeTrack(), limit = limit)

    fun recordRecall(
        cardId: String,
        source: RecallSource,
        passed: Boolean,
    ): CoreResult<RecallOutcome> {
        val result =
            reviewScheduler.recordRecall(
                activeTrack = activeTrack(),
                cardId = cardId,
                source = source,
                passed = passed,
            )
        if (result is CoreResult.Success ||
            (result is CoreResult.Failure && result.error is CoreError.ClockRollbackDetected)
        ) {
            refreshState()
        }
        return result
    }

    fun recallsForCard(cardId: String): List<RecallRecord> =
        reviewScheduler.recallsForCard(activeTrackId = activeTrack()?.id, cardId = cardId)

    fun recordPronunciationAttempt(
        cardId: String,
        band: Band,
        assessment: PronunciationAssessment? = null,
        audioUri: String? = null,
    ): CoreResult<PronunciationAttemptOutcome> {
        val result =
            reviewScheduler.recordPronunciationAttempt(
                activeTrack = activeTrack(),
                cardId = cardId,
                band = band,
                assessment = assessment,
                audioUri = audioUri,
            )
        if ((result is CoreResult.Success && result.value.recallOutcome != null) ||
            (result is CoreResult.Failure && result.error is CoreError.ClockRollbackDetected)
        ) {
            refreshState()
        }
        return result
    }

    fun pronunciationHistoryForCard(cardId: String): List<PronunciationAttemptRecord> =
        reviewScheduler.pronunciationHistoryForCard(activeTrackId = activeTrack()?.id, cardId = cardId)

    fun streak(): StreakState = streakTracker.currentStreak()

    fun learningDays(): List<LearningDay> = streakTracker.learningDays()

    fun dailyGoal(): DailyGoal = progressTracker.currentDailyGoal()

    fun updateDailyGoal(goal: DailyGoal): DailyGoal = progressTracker.updateDailyGoal(goal)

    fun progressSnapshot(): ProgressSnapshot =
        progressTracker.snapshot(
            activeTrack = activeTrack(),
            trackCards = collection(),
            trackTrips = trips(),
            streak = streak(),
            learningDays = learningDays(),
        )

    fun minigamePreferences(): MinigamePreferences = minigameEngine.currentPreferences()

    fun updateMinigamePreferences(preferences: MinigamePreferences): MinigamePreferences =
        minigameEngine.updatePreferences(preferences)

    fun minigameDailyPoints(): Int = minigameEngine.dailyPointsEarned()

    fun minigameAvailability(
        osOfflineAsrAvailable: Boolean = true,
        remainingCloudAsks: Int? = null,
        includeObjectHunt: Boolean = true,
    ): List<MinigameAvailability> =
        minigameEngine.evaluateAvailability(
            eligibleCards = minigameEligibleCards(),
            targetLanguage = activeTrack()?.targetLanguage,
            processingMode = learner().processingMode,
            osOfflineAsrAvailable = osOfflineAsrAvailable,
            remainingCloudAsks = remainingCloudAsks,
            includeObjectHunt = includeObjectHunt,
        )

    fun startMinigameRound(
        kind: MinigameKind,
        maxQuestions: Int = 5,
    ): MinigameRound? =
        if (kind == MinigameKind.ARCADE_BLITZ) {
            startArcadeBlitzRound(maxQuestions = maxQuestions.coerceAtLeast(12))
        } else {
            minigameEngine.startRound(kind = kind, eligibleCards = minigameEligibleCards(), maxQuestions = maxQuestions)
        }

    fun startArcadeBlitzRound(maxQuestions: Int = 16): MinigameRound =
        minigameEngine.startArcadeBlitzRound(
            eligibleCards = minigameEligibleCards(),
            maxQuestions = maxQuestions,
        )

    fun recordArcadeBlitzScore(score: Int): CoreResult<Int> {
        val track = activeTrack() ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        val clamped = score.coerceAtLeast(0)
        val best = maxOf(track.arcadeBestScore, clamped)
        if (best != track.arcadeBestScore) {
            database.tracksQueries.updateTrackArcadeBestScore(
                arcade_best_score = best.toLong(),
                updated_at_utc_ms = clock.utcMs,
                id = track.id,
                learner_id = learnerId,
            )
            refreshState()
        }
        return CoreResult.Success(best)
    }

    fun startDemoMinigameRound(
        kind: MinigameKind,
        maxQuestions: Int = 4,
    ): MinigameRound = minigameEngine.startDemoRound(kind = kind, maxQuestions = maxQuestions)

    fun submitMinigameAnswer(
        question: MinigameQuestion,
        correct: Boolean,
    ): MinigameAnswerOutcome = minigameEngine.submitAnswer(question = question, correct = correct)

    fun pronunciationCapability(): PronunciationCapability =
        PronunciationCapabilityResolver.resolve(
            targetLanguage = activeTrack()?.targetLanguage,
            processingMode = learner().processingMode,
            isOfflinePamPackInstalled = isPronunciationPamReady(),
        )

    fun evaluateWordCheck(
        cardId: String,
        spokenTranscript: String,
    ): CoreResult<WordCheckOutcome> {
        val track = activeTrack() ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        val card = card(cardId) ?: return CoreResult.Failure(CoreError.CardNotFound(cardId))
        val outcome =
            WordCheckEvaluator.evaluate(
                expectedTerm = card.term,
                spokenTranscript = spokenTranscript,
                targetLanguage = track.targetLanguage,
            )
        if (outcome.matched && card.isEligibleForMinigame) {
            recordRecall(cardId = card.id, source = RecallSource.MINIGAME, passed = true)
        }
        return CoreResult.Success(outcome)
    }

    suspend fun evaluateCardPronunciation(
        cardId: String,
        audioUri: String,
        saveAudioForReplay: Boolean = false,
        processingMode: ProcessingMode = learner().processingMode,
    ): CoreResult<PronunciationFeedback> {
        val track = activeTrack() ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        val card = card(cardId) ?: return CoreResult.Failure(CoreError.CardNotFound(cardId))

        val capability =
            PronunciationCapabilityResolver.resolve(
                targetLanguage = track.targetLanguage,
                processingMode = processingMode,
                isOfflinePamPackInstalled = isPronunciationPamReady(),
            )
        when (capability) {
            PronunciationCapability.LISTEN_AND_REPEAT_ONLY ->
                return CoreResult.Success(PronunciationFeedback.LanguageNotCalibrated(track.targetLanguage))
            PronunciationCapability.WORD_CHECK_ONLY_OFFLINE ->
                return CoreResult.Success(PronunciationFeedback.OfflinePamUnavailable())
            PronunciationCapability.CALIBRATED_PAM_CLOUD,
            PronunciationCapability.CALIBRATED_PAM_OFFLINE,
            -> Unit
        }

        val engineResult =
            assessPronunciation(
                referenceTerm = card.term,
                audioUri = audioUri,
                trackId = track.id,
                processingMode = processingMode,
            )

        return when (engineResult) {
            is CoreResult.Failure -> {
                val err = engineResult.error
                if (err is CoreError.EngineRequestFailed) {
                    val failure = err.failure
                    if (failure is EngineFailure.InvalidRequest) {
                        when (failure.code) {
                            "WORD_MISMATCH" ->
                                return CoreResult.Success(PronunciationFeedback.WrongWordSpoken(card.term))
                            "AUDIO_QUALITY_LOW" ->
                                return CoreResult.Success(PronunciationFeedback.AudioQualityRejected())
                            "OUT_OF_LEXICON" ->
                                return CoreResult.Success(PronunciationFeedback.OutOfLexicon())
                            "LANGUAGE_NOT_CALIBRATED" ->
                                return CoreResult.Success(
                                    PronunciationFeedback.LanguageNotCalibrated(track.targetLanguage),
                                )
                        }
                    }
                }
                CoreResult.Failure(err)
            }
            is CoreResult.Success -> {
                val assessment = engineResult.value
                // F-66: audio is ephemeral unless learner explicitly opts to save for replay.
                val persistedAudio = if (saveAudioForReplay) audioUri else null
                val attemptRes =
                    recordPronunciationAttempt(
                        cardId = card.id,
                        band = assessment.band,
                        assessment = assessment,
                        audioUri = persistedAudio,
                    )
                when (attemptRes) {
                    is CoreResult.Failure -> CoreResult.Failure(attemptRes.error)
                    is CoreResult.Success ->
                        CoreResult.Success(
                            PronunciationFeedback.BandEvaluated(
                                band = assessment.band,
                                bandLabelVi = PronunciationBandLabels.labelVi(assessment.band),
                                phonemesToPractice = PronunciationBandLabels.phonemesNeedingPractice(assessment),
                                assessment = assessment,
                                recallRecorded = attemptRes.value.recallOutcome != null,
                            ),
                        )
                }
            }
        }
    }

    suspend fun submitAsk(
        questionText: String? = null,
        audioUri: String? = null,
        photoUri: String? = null,
        scenarioId: String? = null,
        trackId: String? = null,
        processingMode: ProcessingMode = learner().processingMode,
        isOffline: Boolean = false,
    ): CoreResult<AskSubmissionOutcome> =
        askCoordinator.submitAsk(
            questionText = questionText,
            audioUri = audioUri,
            photoUri = photoUri,
            scenarioId = scenarioId,
            trackId = trackId,
            processingMode = processingMode,
            isOffline = isOffline,
        )

    fun streamAsk(
        questionText: String? = null,
        audioUri: String? = null,
        photoUri: String? = null,
        scenarioId: String? = null,
        trackId: String? = null,
        processingMode: ProcessingMode = learner().processingMode,
        isOffline: Boolean = false,
    ): Flow<AskStreamEvent> =
        askCoordinator.streamAsk(
            questionText = questionText,
            audioUri = audioUri,
            photoUri = photoUri,
            scenarioId = scenarioId,
            trackId = trackId,
            processingMode = processingMode,
            isOffline = isOffline,
        )

    suspend fun assessPronunciation(
        referenceTerm: String,
        audioUri: String,
        trackId: String? = null,
        processingMode: ProcessingMode = learner().processingMode,
    ): CoreResult<PronunciationAssessmentContract> =
        askCoordinator.assessPronunciation(
            referenceTerm = referenceTerm,
            audioUri = audioUri,
            trackId = trackId,
            processingMode = processingMode,
        )

    fun startScenarioSession(
        scenarioCode: String,
        trackId: String? = null,
    ): CoreResult<ScenarioSession> =
        askCoordinator.startScenarioSession(
            scenarioCode = scenarioCode,
            trackId = trackId,
        )

    fun curatedScenarios(): List<CuratedScenario> = CuratedScenarioCatalog.scenarios

    fun curatedScenario(code: String): CuratedScenario? = CuratedScenarioCatalog.byCode(code)

    fun offlineAsrStrategyFor(targetLanguage: TargetLanguage): OfflineAsrStrategy =
        CuratedScenarioCatalog.offlineAsrStrategy(targetLanguage)

    fun scenarioSession(sessionId: String): ScenarioSession? = askCoordinator.scenarioSession(sessionId)

    fun scenarioSessions(trackId: String? = null): List<ScenarioSession> = askCoordinator.scenarioSessions(trackId)

    fun completeScenarioSession(sessionId: String): CoreResult<ScenarioSession> =
        askCoordinator.updateScenarioSessionStatus(sessionId, ScenarioSessionStatus.COMPLETED)

    fun abandonScenarioSession(sessionId: String): CoreResult<ScenarioSession> =
        askCoordinator.updateScenarioSessionStatus(sessionId, ScenarioSessionStatus.ABANDONED)

    fun askById(askId: String): AskRecord? = askCoordinator.askById(askId)

    fun responseForAsk(askId: String): StoredResponse? = askCoordinator.responseForAsk(askId)

    fun queuedAsks(trackId: String? = null): List<QueuedAsk> = askCoordinator.queuedAsks(trackId)

    fun deleteQueuedAsk(askId: String): CoreResult<Unit> = askCoordinator.deleteQueuedAsk(askId)

    suspend fun drainQueuedAsks(): CoreResult<DrainQueuedAsksResult> = askCoordinator.drainQueuedAsks()

    suspend fun cancelAsk(askId: String): CoreResult<AskRecord> = askCoordinator.cancelAsk(askId)

    suspend fun withdrawCloudConsent(policyVersion: String = DEFAULT_CONSENT_POLICY_VERSION): ConsentRecord {
        val (record, cancelledHandles) =
            recordConsentInternal(
                type = ConsentType.CLOUD_PROCESSING,
                decision = ConsentDecision.WITHDRAWN,
                policyVersion = policyVersion,
            )
        askCoordinator.awaitEngineCancellations(cancelledHandles)
        return record
    }

    // --- M4 Direct Moments, Symmetric Circle, Safety & Home-Screen Widgets (EPIC-07, ADR-0004) ---

    fun momentsAccount(): MomentsAccountState = momentsManager.currentAccountState()

    fun circleFriends(): List<CircleFriend> = momentsManager.circleFriends()

    fun cachedInboxMoments(): List<CachedMoment> = momentsManager.cachedInboxMoments()

    fun latestWidgetMoment(): WidgetMomentSnapshot? = momentsManager.latestWidgetMoment()

    fun pendingMomentSends(): List<PendingMomentSend> = momentsManager.pendingMomentSends()

    suspend fun createMomentsAccount(
        provider: MomentAuthProvider,
        providerToken: String,
        displayName: String,
        dateOfBirth: String,
        ageAttested16Plus: Boolean,
    ): CoreResult<MomentsAccountState> =
        momentsManager.createMomentsAccount(
            provider = provider,
            providerToken = providerToken,
            displayName = displayName,
            dateOfBirth = dateOfBirth,
            ageAttested16Plus = ageAttested16Plus,
        )

    suspend fun signInMomentsAccount(
        provider: MomentAuthProvider,
        providerToken: String,
    ): CoreResult<MomentsAccountState> =
        momentsManager.signInMomentsAccount(
            provider = provider,
            providerToken = providerToken,
        )

    suspend fun deleteMomentsAccount(): CoreResult<Int> = momentsManager.deleteMomentsAccount()

    suspend fun createFriendInvite(): CoreResult<FriendInvite> = momentsManager.createFriendInvite()

    suspend fun acceptFriendInvite(inviteCode: String): CoreResult<CircleFriend> =
        momentsManager.acceptFriendInvite(inviteCode)

    suspend fun syncCircleFriends(): CoreResult<List<CircleFriend>> = momentsManager.syncCircleFriends()

    suspend fun removeCircleFriend(friendAccountId: String): CoreResult<Unit> =
        momentsManager.removeCircleFriend(friendAccountId)

    suspend fun sendDirectMoment(
        cardId: String,
        photo: SquarePhotoPayload,
        recipientAccountIds: List<String>,
        ttl: DirectMomentTtl = DirectMomentTtl.DAYS_7,
        isOffline: Boolean = false,
    ): CoreResult<SendMomentOutcome> {
        val track = activeTrack() ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        val targetCard = card(cardId) ?: return CoreResult.Failure(CoreError.CardNotFound(cardId))
        return momentsManager.sendDirectMoment(
            card = targetCard,
            track = track,
            photo = photo,
            recipientAccountIds = recipientAccountIds,
            ttl = ttl,
            isOffline = isOffline,
        )
    }

    suspend fun retryPendingMoments(): CoreResult<DrainPendingMomentsResult> = momentsManager.retryPendingMoments()

    suspend fun refreshMomentsInbox(): CoreResult<List<CachedMoment>> = momentsManager.refreshMomentsInbox()

    suspend fun listSentMoments(): CoreResult<List<SentMomentItem>> = momentsManager.listSentMoments()

    suspend fun updateMomentTtl(
        momentId: String,
        ttl: DirectMomentTtl,
    ): CoreResult<CachedMoment> = momentsManager.updateMomentTtl(momentId = momentId, ttl = ttl)

    suspend fun withdrawMoment(momentId: String): CoreResult<Unit> = momentsManager.withdrawMoment(momentId)

    suspend fun saveReceivedMomentAsCard(
        momentId: String,
        createMissingTrack: Boolean = false,
        defaultLevelForNewTrack: Level = Level.A1,
        resolution: DuplicateResolution = DuplicateResolution.PromptOnSenseMismatch,
    ): CoreResult<SaveMomentOutcome> =
        momentsManager.saveReceivedMomentAsCard(
            momentId = momentId,
            createMissingTrack = createMissingTrack,
            defaultLevelForNewTrack = defaultLevelForNewTrack,
            resolution = resolution,
        )

    suspend fun reportMoment(
        momentId: String,
        reason: MomentReportReason,
        details: String? = null,
    ): CoreResult<String> =
        momentsManager.reportMoment(
            momentId = momentId,
            reason = reason,
            details = details,
        )

    suspend fun blockSender(
        senderAccountId: String,
        senderDisplayName: String? = null,
    ): CoreResult<BlockSenderOutcome> =
        momentsManager.blockSender(
            senderAccountId = senderAccountId,
            senderDisplayName = senderDisplayName,
        )

    suspend fun registerPushToken(
        platform: PushTokenPlatform,
        token: String,
    ): CoreResult<Unit> =
        momentsManager.registerPushToken(
            platform = platform,
            token = token,
        )

    // --- M5 Discover Public Feed & On-Device Ranking (EPIC-08) ---

    fun discoverFeed(): List<DiscoverMoment> = momentsManager.currentDiscoverFeed()

    suspend fun setDiscoverEnabled(enabled: Boolean): CoreResult<Boolean> = momentsManager.setDiscoverEnabled(enabled)

    suspend fun publishPublicMoment(
        cardId: String,
        photo: SquarePhotoPayload,
    ): CoreResult<CachedMoment> {
        val track = activeTrack() ?: return CoreResult.Failure(CoreError.NoActiveTrack)
        val targetCard = card(cardId) ?: return CoreResult.Failure(CoreError.CardNotFound(cardId))
        return momentsManager.publishPublicMoment(
            card = targetCard,
            track = track,
            photo = photo,
        )
    }

    suspend fun refreshDiscoverFeed(
        cursor: String? = null,
        limit: Int = 50,
    ): CoreResult<DiscoverFeedState> = momentsManager.refreshDiscoverFeed(cursor = cursor, limit = limit)

    fun markDiscoverMomentSeen(
        momentId: String,
        reason: SeenMomentReason = SeenMomentReason.VIEWED,
    ) {
        momentsManager.markDiscoverMomentSeen(momentId = momentId, reason = reason)
    }

    suspend fun saveDiscoverMomentAsCard(
        momentId: String,
        resolution: DuplicateResolution = DuplicateResolution.PromptOnSenseMismatch,
    ): CoreResult<SaveDiscoverMomentOutcome> =
        momentsManager.saveDiscoverMomentAsCard(momentId = momentId, resolution = resolution)

    suspend fun reportDiscoverMoment(
        momentId: String,
        reason: MomentReportReason,
        details: String? = null,
    ): CoreResult<String> = momentsManager.reportDiscoverMoment(momentId = momentId, reason = reason, details = details)

    internal fun addStateListener(listener: (WordwayUiState) -> Unit): () -> Unit {
        stateListeners.add(listener)
        return { stateListeners.remove(listener) }
    }

    private fun refreshState(): WordwayUiState {
        val next = loadUiState()
        _state.value = next
        askSession.syncExternalState()
        stateListeners.toList().forEach { listener -> listener(next) }
        return next
    }

    private fun ensureLearnerInitialized(): String {
        val existing = database.learnerProfileQueries.selectLearnerProfile().executeAsOneOrNull()
        if (existing != null) {
            return existing.id
        }
        val now = clock.utcMs
        val newId = idGenerator.nextId()
        database.learnerProfileQueries.insertLearnerProfile(
            id = newId,
            native_language = LanguageCode.VI.isoCode,
            active_track_id = null,
            processing_mode = ProcessingMode.OFFLINE.name,
            device_tier = null,
            offline_benchmark_passed = null,
            auto_save_enabled = 0L,
            battery_saver_enabled = 0L,
            hands_free_enabled = 0L,
            persona = Persona.BUDDY.name,
            active_core_pack_id = ModelPackCatalog.CORE_OFFLINE_PACK_ID,
            last_benchmark_json = null,
            created_at_utc_ms = now,
            updated_at_utc_ms = now,
        )
        return newId
    }

    private fun loadUiState(): WordwayUiState {
        val profileRow =
            requireNotNull(
                database.learnerProfileQueries.selectLearnerProfile().executeAsOneOrNull(),
            ) { "Learner profile missing after initialization" }
        val learner = profileRow.toDomain()
        val tracks =
            database.tracksQueries
                .selectTracksByLearner(learner.id)
                .executeAsList()
                .map { it.toDomain() }
        val activeTrack =
            learner.activeTrackId?.let { activeId ->
                tracks.firstOrNull { it.id == activeId }
            }
        val activeConsents =
            ConsentType.entries
                .filter { type ->
                    database.consentsQueries
                        .selectLatestConsentByType(learner.id, type.name)
                        .executeAsOneOrNull()
                        ?.decision == ConsentDecision.GRANTED.name
                }.toSet()
        val modelPacks = loadPersistedModelPacks(learner.id)
        val modelPackCatalog = modelPackManager.catalog()
        val queuedAsks = askCoordinator.loadActiveQueuedAsks()

        val activeTrackId = activeTrack?.id
        val activeTrip = cardManager.activeTrip(activeTrackId)
        val savedCardCount = cardManager.savedCardCount(activeTrackId)
        val masteredCardCount = reviewScheduler.masteredCardCount(activeTrackId)
        val dueReviewCount = reviewScheduler.reviewQueue(activeTrack = activeTrack, limit = null).size
        val streak = streakTracker.currentStreak()
        val momentsAccount = momentsManager.currentAccountState()
        val circleFriends = momentsManager.circleFriends()
        val inboxMoments = momentsManager.cachedInboxMoments()
        val pendingMomentSends = momentsManager.pendingMomentSends()
        val latestWidgetMoment = momentsManager.latestWidgetMoment()
        val discoverFeed = momentsManager.currentDiscoverFeed()
        val discoverExhaustedNoticeVi = momentsManager.currentDiscoverExhaustedNoticeVi()

        return WordwayUiState(
            learner = learner,
            tracks = tracks,
            activeTrack = activeTrack,
            activeConsents = activeConsents,
            recommendedProcessingMode = learner.recommendedProcessingMode,
            deviceAssessment = latestDeviceAssessment,
            modelPacks = modelPacks,
            modelPackCatalog = modelPackCatalog,
            queuedAsks = queuedAsks,
            activeTrip = activeTrip,
            savedCardCount = savedCardCount,
            masteredCardCount = masteredCardCount,
            dueReviewCount = dueReviewCount,
            streak = streak,
            momentsAccount = momentsAccount,
            circleFriends = circleFriends,
            inboxMoments = inboxMoments,
            pendingMomentSends = pendingMomentSends,
            latestWidgetMoment = latestWidgetMoment,
            discoverFeed = discoverFeed,
            discoverExhaustedNoticeVi = discoverExhaustedNoticeVi,
        )
    }

    private fun loadPersistedModelPacks(targetLearnerId: String): List<ModelPack> =
        database.modelPacksQueries
            .selectModelPacksByLearner(targetLearnerId)
            .executeAsList()
            .map { it.toDomain() }

    private fun resolveTrackForEngine(trackId: String?): CoreResult<Track> {
        if (trackId == null) {
            val active = activeTrack() ?: return CoreResult.Failure(CoreError.NoActiveTrack)
            return CoreResult.Success(active)
        }
        val row =
            database.tracksQueries
                .selectTrackById(id = trackId, learner_id = learnerId)
                .executeAsOneOrNull()
                ?: return CoreResult.Failure(CoreError.TrackNotFound(trackId))
        return CoreResult.Success(row.toDomain())
    }

    companion object {
        const val DEFAULT_DAILY_REVIEW_CAP: Int = 20
        const val DEFAULT_CONSENT_POLICY_VERSION: String = "v1.0"
        const val MAX_QUEUED_ASKS: Int = AskEngineCoordinator.MAX_QUEUED_ASKS
        const val QUEUED_ASK_TTL_MS: Long = AskEngineCoordinator.QUEUED_ASK_TTL_MS

        private val benchmarkJson =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
    }
}

private val learnerBenchmarkJson =
    Json {
        ignoreUnknownKeys = true
    }

private fun Learner_profile.toDomain(): Learner =
    Learner(
        id = id,
        nativeLanguage = LanguageCode.fromIsoCode(native_language),
        activeTrackId = active_track_id,
        processingMode = ProcessingMode.valueOf(processing_mode),
        deviceTier = device_tier?.let { DeviceTier.valueOf(it) },
        offlineBenchmarkPassed = offline_benchmark_passed?.let { it != 0L },
        autoSave = auto_save_enabled != 0L,
        batterySaver = battery_saver_enabled != 0L,
        handsFree = hands_free_enabled != 0L,
        persona = runCatching { Persona.valueOf(persona) }.getOrDefault(Persona.BUDDY),
        activeCorePackId = active_core_pack_id.ifBlank { ModelPackCatalog.CORE_OFFLINE_PACK_ID },
        lastBenchmark =
            last_benchmark_json
                ?.takeIf { it.isNotBlank() }
                ?.let { raw ->
                    runCatching {
                        learnerBenchmarkJson.decodeFromString(OfflineBenchmarkMetrics.serializer(), raw)
                    }.getOrNull()
                },
        createdAtUtcMs = created_at_utc_ms,
        updatedAtUtcMs = updated_at_utc_ms,
    )

private fun Tracks.toDomain(): Track =
    Track(
        id = id,
        learnerId = learner_id,
        nativeLanguage = LanguageCode.fromIsoCode(native_language),
        targetLanguage = TargetLanguage.fromIsoCode(target_language),
        level = Level.valueOf(level),
        dailyReviewCap = daily_review_cap.toInt(),
        arcadeBestScore = arcade_best_score.toInt().coerceAtLeast(0),
        createdAtUtcMs = created_at_utc_ms,
        updatedAtUtcMs = updated_at_utc_ms,
    )

private fun Model_packs.toDomain(): ModelPack =
    ModelPack(
        id = id,
        tier = ModelPackTier.valueOf(tier),
        targetLanguage = target_language?.let { TargetLanguage.fromIsoCode(it) },
        version = version,
        sizeBytes = size_bytes,
        downloadedBytes = downloaded_bytes,
        checksumSha256 = checksum_sha256,
        status = ModelPackStatus.valueOf(status),
        updatedAtUtcMs = updated_at_utc_ms,
    )

private fun Consents.toDomain(): ConsentRecord =
    ConsentRecord(
        id = id,
        type = ConsentType.valueOf(consent_type),
        decision = ConsentDecision.valueOf(decision),
        policyVersion = policy_version,
        recordedAtUtcMs = recorded_at_utc_ms,
        recordedTzOffsetMinutes = recorded_tz_offset_minutes.toInt(),
    )
