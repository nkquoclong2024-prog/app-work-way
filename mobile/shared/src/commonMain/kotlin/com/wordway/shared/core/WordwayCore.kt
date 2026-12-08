package com.wordway.shared.core

import app.cash.sqldelight.db.SqlDriver
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.ask.AlwaysOnlineConnectivityPort
import com.wordway.shared.core.ask.AskSession
import com.wordway.shared.core.ask.ConnectivityPort
import com.wordway.shared.core.ask.NoOpObjectCutoutPort
import com.wordway.shared.core.ask.ObjectCutoutPort
import com.wordway.shared.core.cards.CardManager
import com.wordway.shared.core.cards.LocalDateCodec
import com.wordway.shared.core.engine.AskEngineCoordinator
import com.wordway.shared.core.engine.Engine
import com.wordway.shared.core.minigame.MinigameEngine
import com.wordway.shared.core.moments.InMemorySecureTokenStorage
import com.wordway.shared.core.moments.MomentsManager
import com.wordway.shared.core.moments.MomentsTransport
import com.wordway.shared.core.moments.SecureTokenStoragePort
import com.wordway.shared.core.packs.ModelPackBenchmarkPort
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackManager
import com.wordway.shared.core.packs.ModelPackStoragePort
import com.wordway.shared.core.packs.ModelPackTransferPort
import com.wordway.shared.core.packs.NoOpModelPackStoragePort
import com.wordway.shared.core.packs.NoOpModelPackTransferPort
import com.wordway.shared.core.progress.ProgressTracker
import com.wordway.shared.core.review.ReviewScheduler
import com.wordway.shared.core.speech.TextToSpeechPort
import com.wordway.shared.core.speech.TtsOrchestrator
import com.wordway.shared.core.streak.StreakTracker
import com.wordway.shared.db.WordwayDatabase
import kotlinx.coroutines.CoroutineScope

/**
 * Seam 1: Thin KMP composition root for Wordway's shared core learning engine (ADR-0001).
 *
 * Exposes 5 independently observable domain modules (`learner`, `ask`, `cards`, `modelPacks`,
 * `moments`) coordinated by a 5-phase topological [SliceInvalidator] with zero ViewModel proxy
 * layer and zero generic `CoreResult<T>` at the public KMP boundary.
 */
class WordwayCore(
    database: WordwayDatabase,
    private val clock: Clock = systemClock(),
    private val idGenerator: IdGenerator = RandomUuidGenerator,
    engine: Engine? = null,
    momentsTransport: MomentsTransport? = null,
    secureTokenStorage: SecureTokenStoragePort = InMemorySecureTokenStorage(),
    textToSpeechPort: TextToSpeechPort? = null,
    objectCutoutPort: ObjectCutoutPort = NoOpObjectCutoutPort,
    connectivityPort: ConnectivityPort = AlwaysOnlineConnectivityPort,
    modelPackTransferPort: ModelPackTransferPort = NoOpModelPackTransferPort,
    modelPackStoragePort: ModelPackStoragePort = NoOpModelPackStoragePort,
    modelPackBenchmarkPort: ModelPackBenchmarkPort? = null,
    modelPackMirrorBaseUrl: String = "",
    modelPackCatalogDescriptors: List<ModelPackDescriptor> = ModelPackCatalog.entries,
    onOfflineCoreInstalled: (packId: String, installedFilePath: String) -> Unit = { _, _ -> },
    monotonicTimeMs: (() -> Long)? = null,
    modelPackProgressEmitIntervalMs: Long = ModelPacksModule.DEFAULT_PROGRESS_EMIT_INTERVAL_MS,
    modelPackCheckpointIntervalBytes: Long = ModelPacksModule.DEFAULT_CHECKPOINT_INTERVAL_BYTES,
    sessionScope: CoroutineScope? = null,
) : AutoCloseable {
    constructor(
        driver: SqlDriver,
        clock: Clock = systemClock(),
        idGenerator: IdGenerator = RandomUuidGenerator,
        engine: Engine? = null,
        momentsTransport: MomentsTransport? = null,
        secureTokenStorage: SecureTokenStoragePort = InMemorySecureTokenStorage(),
        textToSpeechPort: TextToSpeechPort? = null,
        objectCutoutPort: ObjectCutoutPort = NoOpObjectCutoutPort,
        connectivityPort: ConnectivityPort = AlwaysOnlineConnectivityPort,
        modelPackTransferPort: ModelPackTransferPort = NoOpModelPackTransferPort,
        modelPackStoragePort: ModelPackStoragePort = NoOpModelPackStoragePort,
        modelPackBenchmarkPort: ModelPackBenchmarkPort? = null,
        modelPackMirrorBaseUrl: String = "",
        modelPackCatalogDescriptors: List<ModelPackDescriptor> = ModelPackCatalog.entries,
        onOfflineCoreInstalled: (packId: String, installedFilePath: String) -> Unit = { _, _ -> },
        monotonicTimeMs: (() -> Long)? = null,
        modelPackProgressEmitIntervalMs: Long = ModelPacksModule.DEFAULT_PROGRESS_EMIT_INTERVAL_MS,
        modelPackCheckpointIntervalBytes: Long = ModelPacksModule.DEFAULT_CHECKPOINT_INTERVAL_BYTES,
        sessionScope: CoroutineScope? = null,
    ) : this(
        database = WordwayDatabase(driver),
        clock = clock,
        idGenerator = idGenerator,
        engine = engine,
        momentsTransport = momentsTransport,
        secureTokenStorage = secureTokenStorage,
        textToSpeechPort = textToSpeechPort,
        objectCutoutPort = objectCutoutPort,
        connectivityPort = connectivityPort,
        modelPackTransferPort = modelPackTransferPort,
        modelPackStoragePort = modelPackStoragePort,
        modelPackBenchmarkPort = modelPackBenchmarkPort,
        modelPackMirrorBaseUrl = modelPackMirrorBaseUrl,
        modelPackCatalogDescriptors = modelPackCatalogDescriptors,
        onOfflineCoreInstalled = onOfflineCoreInstalled,
        monotonicTimeMs = monotonicTimeMs,
        modelPackProgressEmitIntervalMs = modelPackProgressEmitIntervalMs,
        modelPackCheckpointIntervalBytes = modelPackCheckpointIntervalBytes,
        sessionScope = sessionScope,
    )

    private val invalidator = SliceInvalidator()
    val ttsOrchestrator: TtsOrchestrator? = textToSpeechPort?.let { TtsOrchestrator(port = it) }

    val learner: LearnerModule
    val modelPacks: ModelPacksModule
    val ask: AskSession
    val cards: CardsModule
    val moments: MomentsModule

    init {
        val initialLearner = ensureLearnerInitialized(database)
        val learnerId = initialLearner.id

        val streakTracker =
            StreakTracker(
                database = database,
                learnerId = learnerId,
                clock = clock,
            )
        val cardManager =
            CardManager(
                database = database,
                clock = clock,
                idGenerator = idGenerator,
                streakTracker = streakTracker,
            )
        val reviewScheduler =
            ReviewScheduler(
                database = database,
                cardManager = cardManager,
                streakTracker = streakTracker,
                clock = clock,
                idGenerator = idGenerator,
            )
        val progressTracker =
            ProgressTracker(
                database = database,
                clock = clock,
            )

        lateinit var learnerModuleRef: LearnerModule
        lateinit var modelPacksModuleRef: ModelPacksModule
        lateinit var askSessionRef: AskSession
        lateinit var cardsModuleRef: CardsModule
        lateinit var momentsModuleRef: MomentsModule

        val askCoordinator =
            AskEngineCoordinator(
                database = database,
                learnerId = learnerId,
                clock = clock,
                idGenerator = idGenerator,
                engine = engine,
                currentLearner = { learnerModuleRef.current() },
                resolveTrack = { trackId ->
                    resolveTrackForEngine(
                        database = database,
                        learnerId = learnerId,
                        trackId = trackId,
                        activeTrackProvider = { learnerModuleRef.activeTrack() },
                    )
                },
                hasActiveConsent = { type -> learnerModuleRef.hasActiveConsent(type) },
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
                        is CoreResult.Success -> {
                            invalidator.invalidate(DomainChange.CARDS, DomainChange.STREAK)
                            res.value
                        }
                        is CoreResult.Failure -> null
                    }
                },
                refreshState = { invalidator.invalidate(DomainChange.QUEUED_ASKS) },
            )

        val modelPackManager =
            ModelPackManager(
                database = database,
                learnerId = learnerId,
                clock = clock,
                currentPacks = { modelPacksModuleRef.loadPersistedModelPacks() },
                refreshState = { invalidator.invalidate(DomainChange.MODEL_PACKS_LIFECYCLE) },
                refreshProgressOnly = { invalidator.invalidate(DomainChange.MODEL_PACKS_PROGRESS) },
                catalogDescriptors = modelPackCatalogDescriptors,
            )

        val minigameEngine =
            MinigameEngine(
                clock = clock,
                recordMinigameRecall = { cardId, passed ->
                    when (
                        val recorded =
                            cardsModuleRef.recordRecall(
                                cardId = cardId,
                                source = RecallSource.MINIGAME,
                                passed = passed,
                            )
                    ) {
                        is RecallMutationOutcome.Recorded -> CoreResult.Success(recorded.outcome)
                        is RecallMutationOutcome.Failed -> CoreResult.Failure(recorded.error)
                    }
                },
            )

        val momentsManager =
            MomentsManager(
                database = database,
                learnerId = learnerId,
                clock = clock,
                idGenerator = idGenerator,
                transport = momentsTransport,
                secureTokenStorage = secureTokenStorage,
                cardManager = cardManager,
                activeTrack = { learnerModuleRef.activeTrack() },
                allTracks = { learnerModuleRef.tracks() },
                createTrackForLanguage = { lang, level ->
                    learnerModuleRef.createTrackInternal(
                        targetLanguage = lang,
                        level = level,
                        activate = false,
                    )
                },
                onSessionCleared = { momentsModuleRef.handleSessionClearedInternal() },
            )

        learnerModuleRef =
            LearnerModule(
                database = database,
                learnerId = learnerId,
                initialLearner = initialLearner,
                clock = clock,
                idGenerator = idGenerator,
                streakTracker = streakTracker,
                askCoordinator = askCoordinator,
                invalidator = invalidator,
                onActiveTrackSwitched = { askSessionRef.onActiveTrackSwitched() },
                onCloudConsentWithdrawn = { askSessionRef.onCloudConsentWithdrawn() },
            )

        modelPacksModuleRef =
            ModelPacksModule(
                database = database,
                learnerId = learnerId,
                clock = clock,
                modelPackManager = modelPackManager,
                currentLearner = { learnerModuleRef.current() },
                invalidator = invalidator,
                transferPort = modelPackTransferPort,
                storagePort = modelPackStoragePort,
                benchmarkPort = modelPackBenchmarkPort,
                mirrorBaseUrl = modelPackMirrorBaseUrl,
                catalogDescriptors = modelPackCatalogDescriptors,
                onDeviceCalibrated = { metrics, capabilities ->
                    learnerModuleRef.recordOfflineBenchmark(metrics)
                    if (capabilities != null) {
                        learnerModuleRef.assessDevice(capabilities.copy(benchmarkLatencyMs = metrics.ttftMs))
                    }
                },
                onOfflineCoreInstalled = onOfflineCoreInstalled,
                monotonicTimeMs = monotonicTimeMs ?: ModelPacksModule.defaultMonotonicTimeProvider(),
                progressEmitIntervalMs = modelPackProgressEmitIntervalMs,
                checkpointIntervalBytes = modelPackCheckpointIntervalBytes,
                parentScope = sessionScope,
            )

        askSessionRef =
            AskSession(
                askCoordinator = askCoordinator,
                cardManager = cardManager,
                objectCutoutPort = objectCutoutPort,
                connectivityPort = connectivityPort,
                ttsOrchestrator = ttsOrchestrator,
                currentLearner = { learnerModuleRef.current() },
                activeTrack = { learnerModuleRef.activeTrack() },
                isOfflineCoreReadyProvider = { modelPacksModuleRef.isOfflineCoreReady() },
                onCardsMutated = { invalidator.invalidate(DomainChange.CARDS, DomainChange.STREAK) },
                onQueueOrSessionMutated = { invalidator.invalidate(DomainChange.QUEUED_ASKS) },
                parentScope = sessionScope,
            )

        cardsModuleRef =
            CardsModule(
                database = database,
                learnerId = learnerId,
                clock = clock,
                cardManager = cardManager,
                reviewScheduler = reviewScheduler,
                progressTracker = progressTracker,
                minigameEngine = minigameEngine,
                askCoordinator = askCoordinator,
                currentLearner = { learnerModuleRef.current() },
                activeTrack = { learnerModuleRef.activeTrack() },
                isPronunciationPamReady = { modelPacksModuleRef.isPronunciationPamReady() },
                currentStreak = { learnerModuleRef.state.value.streak },
                learningDays = { learnerModuleRef.learningDays() },
                invalidator = invalidator,
            )

        momentsModuleRef =
            MomentsModule(
                momentsManager = momentsManager,
                activeTrack = { learnerModuleRef.activeTrack() },
                cardLookup = { cardId -> cardsModuleRef.card(cardId) },
                invalidator = invalidator,
            )

        invalidator.bind(
            onLearner = { changes -> learnerModuleRef.refresh(changes) },
            onModelPacks = { changes -> modelPacksModuleRef.refresh(changes) },
            onAsk = { changes -> askSessionRef.refresh(changes) },
            onCards = { changes -> cardsModuleRef.refresh(changes) },
            onMoments = { changes -> momentsModuleRef.refresh(changes) },
        )

        learner = learnerModuleRef
        modelPacks = modelPacksModuleRef
        ask = askSessionRef
        cards = cardsModuleRef
        moments = momentsModuleRef
    }

    fun currentUtcMs(): Long = clock.utcMs

    fun currentLocalDateIso(): String = LocalDateCodec.localDateString(clock)

    fun localDateIsoForUtcMs(utcMs: Long): String = LocalDateCodec.localDateString(utcMs, clock.tzOffsetMinutes)

    fun localDateIsoOffsetDays(daysOffset: Int): String = LocalDateCodec.addDays(currentLocalDateIso(), daysOffset)

    override fun close() {
        modelPacks.close()
        ask.close()
    }

    private fun ensureLearnerInitialized(database: WordwayDatabase): Learner {
        val existing = database.learnerProfileQueries.selectLearnerProfile().executeAsOneOrNull()
        if (existing != null) {
            return existing.toDomain()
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
        return Learner(
            id = newId,
            nativeLanguage = LanguageCode.VI,
            activeTrackId = null,
            processingMode = ProcessingMode.OFFLINE,
            deviceTier = null,
            offlineBenchmarkPassed = null,
            autoSave = false,
            batterySaver = false,
            handsFree = false,
            persona = Persona.BUDDY,
            activeCorePackId = ModelPackCatalog.CORE_OFFLINE_PACK_ID,
            lastBenchmark = null,
            createdAtUtcMs = now,
            updatedAtUtcMs = now,
        )
    }

    private fun resolveTrackForEngine(
        database: WordwayDatabase,
        learnerId: String,
        trackId: String?,
        activeTrackProvider: () -> Track?,
    ): CoreResult<Track> {
        if (trackId == null) {
            val active = activeTrackProvider() ?: return CoreResult.Failure(CoreError.NoActiveTrack)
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
    }
}
