package com.wordway.shared.core

import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.PronunciationAssessment
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.ask.AskSession
import com.wordway.shared.core.cards.AutoSaveOutcome
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.CardEdit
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
import com.wordway.shared.core.engine.AskRecord
import com.wordway.shared.core.engine.AskStreamEvent
import com.wordway.shared.core.engine.AskSubmissionOutcome
import com.wordway.shared.core.engine.DrainQueuedAsksResult
import com.wordway.shared.core.engine.PronunciationAssessmentContract
import com.wordway.shared.core.engine.ScenarioSession
import com.wordway.shared.core.minigame.MinigameAnswerOutcome
import com.wordway.shared.core.minigame.MinigameAvailability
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
import com.wordway.shared.core.packs.DeviceTierThresholds
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackEntry
import com.wordway.shared.core.packs.NetworkPolicy
import com.wordway.shared.core.packs.OfflineBenchmarkMetrics
import com.wordway.shared.core.progress.DailyGoal
import com.wordway.shared.core.progress.ProgressSnapshot
import com.wordway.shared.core.review.PronunciationAttemptOutcome
import com.wordway.shared.core.review.PronunciationAttemptRecord
import com.wordway.shared.core.review.RecallOutcome
import com.wordway.shared.core.review.RecallRecord
import com.wordway.shared.core.scenarios.CuratedScenario
import com.wordway.shared.core.scenarios.OfflineAsrStrategy
import com.wordway.shared.core.speech.PronunciationCapability
import com.wordway.shared.core.speech.PronunciationFeedback
import com.wordway.shared.core.speech.WordCheckOutcome
import com.wordway.shared.core.streak.LearningDay
import com.wordway.shared.core.streak.StreakState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onEach

/**
 * Shared KMP ViewModel exposing SKIE-friendly StateFlow<WordwayUiState>
 * for Jetpack Compose (Android) and SwiftUI (iOS).
 */
class WordwayViewModel(
    private val core: WordwayCore,
) : AutoCloseable {
    private val _uiState = MutableStateFlow(core.state.value)
    val uiState: StateFlow<WordwayUiState> = _uiState.asStateFlow()
    val askSession: AskSession
        get() = core.askSession

    private val unsubscribe: () -> Unit =
        core.addStateListener { updatedCoreState ->
            _uiState.value = updatedCoreState.copy(lastError = null)
        }

    fun createTrack(
        targetLanguage: TargetLanguage,
        level: Level,
        dailyReviewCap: Int = WordwayCore.DEFAULT_DAILY_REVIEW_CAP,
        activate: Boolean = true,
    ) {
        applyResult(
            core.createTrack(
                targetLanguage = targetLanguage,
                level = level,
                dailyReviewCap = dailyReviewCap,
                activate = activate,
            ),
        )
    }

    fun switchActiveTrack(trackId: String) {
        applyResult(core.switchActiveTrack(trackId))
    }

    fun updateTrackLevel(
        trackId: String,
        level: Level,
    ) {
        applyResult(core.updateTrackLevel(trackId, level))
    }

    fun updateTrackDailyReviewCap(
        trackId: String,
        dailyReviewCap: Int,
    ) {
        applyResult(core.updateTrackDailyReviewCap(trackId, dailyReviewCap))
    }

    fun recordDeviceTier(
        tier: DeviceTier,
        offlineBenchmarkPassed: Boolean? = null,
    ) {
        core.recordDeviceTier(tier = tier, offlineBenchmarkPassed = offlineBenchmarkPassed)
    }

    fun assessDevice(
        capabilities: DeviceCapabilities,
        thresholds: DeviceTierThresholds = DeviceTierThresholds.DEFAULT,
    ): DeviceAssessment = core.assessDevice(capabilities = capabilities, thresholds = thresholds)

    fun modelPackCatalog(): List<ModelPackEntry> = core.modelPackCatalog()

    fun startModelPackDownload(
        packId: String,
        freeStorageBytes: Long,
        networkPolicy: NetworkPolicy = NetworkPolicy(isOnWifi = true),
    ): CoreResult<ModelPack> =
        core
            .startModelPackDownload(
                packId = packId,
                freeStorageBytes = freeStorageBytes,
                networkPolicy = networkPolicy,
            ).also { result -> applyResult(result) }

    fun updateModelPackProgress(
        packId: String,
        downloadedBytes: Long,
    ): CoreResult<ModelPack> =
        core
            .updateModelPackProgress(packId = packId, downloadedBytes = downloadedBytes)
            .also { result -> applyResult(result) }

    fun pauseModelPackDownload(packId: String): CoreResult<ModelPack> =
        core.pauseModelPackDownload(packId).also { result -> applyResult(result) }

    fun completeModelPackDownload(
        packId: String,
        actualChecksumSha256: String,
    ): CoreResult<ModelPack> =
        core
            .completeModelPackDownload(
                packId = packId,
                actualChecksumSha256 = actualChecksumSha256,
            ).also { result -> applyResult(result) }

    fun failModelPackDownload(packId: String): CoreResult<ModelPack> =
        core.failModelPackDownload(packId).also { result -> applyResult(result) }

    fun failModelPackDownload(
        packId: String,
        reason: String,
    ): CoreResult<ModelPack> =
        core.failModelPackDownload(packId = packId, reason = reason).also { result -> applyResult(result) }

    fun reconcileModelPackStorage(
        installedPackIdsOnDisk: Set<String>,
        partialBytesByPackId: Map<String, Long> = emptyMap(),
    ) {
        core.reconcileModelPackStorage(
            installedPackIdsOnDisk = installedPackIdsOnDisk,
            partialBytesByPackId = partialBytesByPackId,
        )
    }

    fun removeModelPack(packId: String): CoreResult<Unit> =
        core.removeModelPack(packId).also { result -> applyResult(result) }

    fun isOfflineCoreReady(): Boolean = core.isOfflineCoreReady()

    fun isTargetLanguagePackReady(targetLanguage: TargetLanguage): Boolean =
        core.isTargetLanguagePackReady(targetLanguage)

    fun isPronunciationPamReady(): Boolean = core.isPronunciationPamReady()

    fun selectProcessingMode(mode: ProcessingMode) {
        applyResult(core.setProcessingMode(mode))
    }

    fun recordConsent(
        type: ConsentType,
        decision: ConsentDecision,
        policyVersion: String = WordwayCore.DEFAULT_CONSENT_POLICY_VERSION,
    ) {
        core.recordConsent(
            type = type,
            decision = decision,
            policyVersion = policyVersion,
        )
    }

    fun updateSettings(
        autoSave: Boolean? = null,
        batterySaver: Boolean? = null,
        handsFree: Boolean? = null,
    ) {
        core.updateSettings(
            autoSave = autoSave,
            batterySaver = batterySaver,
            handsFree = handsFree,
        )
    }

    fun setPersona(persona: Persona) {
        core.setPersona(persona)
    }

    fun selectActiveCorePack(packId: String): CoreResult<Learner> =
        core.selectActiveCorePack(packId).also { result -> applyResult(result) }

    fun activeCoreModelPackDescriptor(): ModelPackDescriptor? = core.activeCoreModelPackDescriptor()

    fun recordOfflineBenchmark(metrics: OfflineBenchmarkMetrics): Learner = core.recordOfflineBenchmark(metrics)

    fun dismissError() {
        _uiState.value = _uiState.value.copy(lastError = null)
    }

    fun saveCardCandidate(
        candidate: CardCandidate,
        photoUri: String? = null,
        tripId: String? = null,
        origin: CardOrigin = CardOrigin.AI,
        sourceSender: String? = null,
        resolution: DuplicateResolution = DuplicateResolution.PromptOnSenseMismatch,
    ): CoreResult<SaveCardOutcome> =
        core
            .saveCardCandidate(
                candidate = candidate,
                photoUri = photoUri,
                tripId = tripId,
                origin = origin,
                sourceSender = sourceSender,
                resolution = resolution,
            ).also { result -> applyResult(result) }

    fun evaluateAutoSave(
        candidates: List<CardCandidate>,
        photoUri: String? = null,
        tripId: String? = null,
    ): CoreResult<AutoSaveOutcome> =
        core
            .evaluateAutoSave(
                candidates = candidates,
                photoUri = photoUri,
                tripId = tripId,
            ).also { result -> applyResult(result) }

    fun createManualCard(
        input: ManualCardInput,
        resolution: DuplicateResolution = DuplicateResolution.PromptOnSenseMismatch,
    ): CoreResult<SaveCardOutcome> =
        core
            .createManualCard(
                input = input,
                resolution = resolution,
            ).also { result -> applyResult(result) }

    fun saveIncompleteCard(input: IncompleteCardInput): CoreResult<Card> =
        core.saveIncompleteCard(input).also { result -> applyResult(result) }

    fun completeIncompleteCard(
        cardId: String,
        candidate: CardCandidate,
        photoUri: String? = null,
        collisionResolution: EditCollisionResolution = EditCollisionResolution.OfferMerge,
    ): CoreResult<EditCardOutcome> =
        core
            .completeIncompleteCard(
                cardId = cardId,
                candidate = candidate,
                photoUri = photoUri,
                collisionResolution = collisionResolution,
            ).also { result -> applyResult(result) }

    fun editCard(
        cardId: String,
        edit: CardEdit,
        collisionResolution: EditCollisionResolution = EditCollisionResolution.OfferMerge,
    ): CoreResult<EditCardOutcome> =
        core
            .editCard(
                cardId = cardId,
                edit = edit,
                collisionResolution = collisionResolution,
            ).also { result -> applyResult(result) }

    fun mergeCards(
        sourceCardId: String,
        targetCardId: String,
    ): CoreResult<Card> =
        core
            .mergeCards(sourceCardId = sourceCardId, targetCardId = targetCardId)
            .also { result -> applyResult(result) }

    fun deleteCard(cardId: String): CoreResult<Unit> = core.deleteCard(cardId).also { result -> applyResult(result) }

    fun addPhotoToCard(
        cardId: String,
        uri: String,
        setAsCover: Boolean = true,
    ): CoreResult<Card> =
        core
            .addPhotoToCard(
                cardId = cardId,
                uri = uri,
                setAsCover = setAsCover,
            ).also { result -> applyResult(result) }

    fun setCoverPhoto(
        cardId: String,
        photoId: String,
    ): CoreResult<Card> =
        core
            .setCoverPhoto(cardId = cardId, photoId = photoId)
            .also { result -> applyResult(result) }

    fun removePhotoFromCard(
        cardId: String,
        photoId: String,
    ): CoreResult<Card> =
        core
            .removePhotoFromCard(cardId = cardId, photoId = photoId)
            .also { result -> applyResult(result) }

    fun nextReviewPhoto(cardId: String): CoreResult<CardPhoto?> =
        core.nextReviewPhoto(cardId).also { result -> applyResult(result) }

    fun trips(): List<Trip> = core.trips()

    fun activeTrip(): Trip? = core.activeTrip()

    fun createTrip(
        name: String,
        startDate: String,
        endDate: String? = null,
        activate: Boolean = true,
    ): CoreResult<Trip> =
        core
            .createTrip(
                name = name,
                startDate = startDate,
                endDate = endDate,
                activate = activate,
            ).also { result -> applyResult(result) }

    fun setTripActive(
        tripId: String,
        active: Boolean,
    ): CoreResult<Trip> =
        core
            .setTripActive(tripId = tripId, active = active)
            .also { result -> applyResult(result) }

    fun deleteTrip(tripId: String): CoreResult<Unit> = core.deleteTrip(tripId).also { result -> applyResult(result) }

    fun topics(): List<Topic> = core.topics()

    fun createTopic(name: String): CoreResult<Topic> = core.createTopic(name).also { result -> applyResult(result) }

    fun dueReviewCards(): List<Card> = core.dueReviewCards()

    fun reviewEligibleCards(): List<Card> = core.reviewEligibleCards()

    fun minigameEligibleCards(): List<Card> = core.minigameEligibleCards()

    fun momentEligibleCards(publicOnly: Boolean = false): List<Card> = core.momentEligibleCards(publicOnly = publicOnly)

    fun card(cardId: String): Card? = core.card(cardId)

    fun collection(filter: CollectionFilter = CollectionFilter()): List<Card> = core.collection(filter)

    fun savedCardCount(): Int = core.savedCardCount()

    fun reviewQueue(limit: Int? = null): List<Card> = core.reviewQueue(limit)

    fun recordRecall(
        cardId: String,
        source: RecallSource,
        passed: Boolean,
    ): CoreResult<RecallOutcome> =
        core
            .recordRecall(
                cardId = cardId,
                source = source,
                passed = passed,
            ).also { result -> applyResult(result) }

    fun recordPronunciationAttempt(
        cardId: String,
        band: Band,
        assessment: PronunciationAssessment? = null,
        audioUri: String? = null,
    ): CoreResult<PronunciationAttemptOutcome> =
        core
            .recordPronunciationAttempt(
                cardId = cardId,
                band = band,
                assessment = assessment,
                audioUri = audioUri,
            ).also { result -> applyResult(result) }

    fun recallsForCard(cardId: String): List<RecallRecord> = core.recallsForCard(cardId)

    fun pronunciationHistoryForCard(cardId: String): List<PronunciationAttemptRecord> =
        core.pronunciationHistoryForCard(cardId)

    fun streak(): StreakState = core.streak()

    fun learningDays(): List<LearningDay> = core.learningDays()

    fun dailyGoal(): DailyGoal = core.dailyGoal()

    fun updateDailyGoal(goal: DailyGoal): DailyGoal = core.updateDailyGoal(goal)

    fun progressSnapshot(): ProgressSnapshot = core.progressSnapshot()

    fun minigamePreferences(): MinigamePreferences = core.minigamePreferences()

    fun updateMinigamePreferences(preferences: MinigamePreferences): MinigamePreferences =
        core.updateMinigamePreferences(preferences)

    fun minigameDailyPoints(): Int = core.minigameDailyPoints()

    fun minigameAvailability(
        osOfflineAsrAvailable: Boolean = true,
        remainingCloudAsks: Int? = null,
        includeObjectHunt: Boolean = true,
    ): List<MinigameAvailability> =
        core.minigameAvailability(
            osOfflineAsrAvailable = osOfflineAsrAvailable,
            remainingCloudAsks = remainingCloudAsks,
            includeObjectHunt = includeObjectHunt,
        )

    fun startMinigameRound(
        kind: MinigameKind,
        maxQuestions: Int = 5,
    ): MinigameRound? = core.startMinigameRound(kind = kind, maxQuestions = maxQuestions)

    fun startArcadeBlitzRound(maxQuestions: Int = 16): MinigameRound =
        core.startArcadeBlitzRound(maxQuestions = maxQuestions)

    fun recordArcadeBlitzScore(score: Int): CoreResult<Int> =
        core.recordArcadeBlitzScore(score).also { result -> applyResult(result) }

    fun startDemoMinigameRound(
        kind: MinigameKind,
        maxQuestions: Int = 4,
    ): MinigameRound = core.startDemoMinigameRound(kind = kind, maxQuestions = maxQuestions)

    fun submitMinigameAnswer(
        question: MinigameQuestion,
        correct: Boolean,
    ): MinigameAnswerOutcome = core.submitMinigameAnswer(question = question, correct = correct)

    fun pronunciationCapability(): PronunciationCapability = core.pronunciationCapability()

    fun evaluateWordCheck(
        cardId: String,
        spokenTranscript: String,
    ): CoreResult<WordCheckOutcome> =
        core
            .evaluateWordCheck(cardId = cardId, spokenTranscript = spokenTranscript)
            .also { result -> applyResult(result) }

    suspend fun evaluateCardPronunciation(
        cardId: String,
        audioUri: String,
        saveAudioForReplay: Boolean = false,
        processingMode: ProcessingMode = core.learner().processingMode,
    ): CoreResult<PronunciationFeedback> =
        core
            .evaluateCardPronunciation(
                cardId = cardId,
                audioUri = audioUri,
                saveAudioForReplay = saveAudioForReplay,
                processingMode = processingMode,
            ).also { result -> applyResult(result) }

    fun startScenarioSession(
        scenarioCode: String,
        trackId: String? = null,
    ): CoreResult<ScenarioSession> =
        core
            .startScenarioSession(
                scenarioCode = scenarioCode,
                trackId = trackId,
            ).also { result -> applyResult(result) }

    fun curatedScenarios(): List<CuratedScenario> = core.curatedScenarios()

    fun curatedScenario(code: String): CuratedScenario? = core.curatedScenario(code)

    fun offlineAsrStrategyFor(targetLanguage: TargetLanguage): OfflineAsrStrategy =
        core.offlineAsrStrategyFor(targetLanguage)

    fun scenarioSession(sessionId: String): ScenarioSession? = core.scenarioSession(sessionId)

    fun scenarioSessions(trackId: String? = null): List<ScenarioSession> = core.scenarioSessions(trackId)

    fun completeScenarioSession(sessionId: String): CoreResult<ScenarioSession> =
        core.completeScenarioSession(sessionId).also { result -> applyResult(result) }

    fun abandonScenarioSession(sessionId: String): CoreResult<ScenarioSession> =
        core.abandonScenarioSession(sessionId).also { result -> applyResult(result) }

    suspend fun submitAsk(
        questionText: String? = null,
        audioUri: String? = null,
        photoUri: String? = null,
        scenarioId: String? = null,
        trackId: String? = null,
        processingMode: ProcessingMode = core.learner().processingMode,
        isOffline: Boolean = false,
    ): CoreResult<AskSubmissionOutcome> =
        core
            .submitAsk(
                questionText = questionText,
                audioUri = audioUri,
                photoUri = photoUri,
                scenarioId = scenarioId,
                trackId = trackId,
                processingMode = processingMode,
                isOffline = isOffline,
            ).also { result -> applyResult(result) }

    fun streamAsk(
        questionText: String? = null,
        audioUri: String? = null,
        photoUri: String? = null,
        scenarioId: String? = null,
        trackId: String? = null,
        processingMode: ProcessingMode = core.learner().processingMode,
        isOffline: Boolean = false,
    ): Flow<AskStreamEvent> =
        core
            .streamAsk(
                questionText = questionText,
                audioUri = audioUri,
                photoUri = photoUri,
                scenarioId = scenarioId,
                trackId = trackId,
                processingMode = processingMode,
                isOffline = isOffline,
            ).onEach { event ->
                when (event) {
                    is AskStreamEvent.Failed -> {
                        _uiState.value = core.state.value.copy(lastError = event.error)
                    }
                    is AskStreamEvent.Completed, is AskStreamEvent.Queued -> {
                        _uiState.value = core.state.value.copy(lastError = null)
                    }
                    else -> Unit
                }
            }

    suspend fun assessPronunciation(
        referenceTerm: String,
        audioUri: String,
        trackId: String? = null,
        processingMode: ProcessingMode = core.learner().processingMode,
    ): CoreResult<PronunciationAssessmentContract> =
        core
            .assessPronunciation(
                referenceTerm = referenceTerm,
                audioUri = audioUri,
                trackId = trackId,
                processingMode = processingMode,
            ).also { result -> applyResult(result) }

    fun deleteQueuedAsk(askId: String) {
        applyResult(core.deleteQueuedAsk(askId))
    }

    suspend fun drainQueuedAsks(): CoreResult<DrainQueuedAsksResult> =
        core.drainQueuedAsks().also { result -> applyResult(result) }

    suspend fun cancelAsk(askId: String): CoreResult<AskRecord> =
        core.cancelAsk(askId).also { result -> applyResult(result) }

    suspend fun withdrawCloudConsent(
        policyVersion: String = WordwayCore.DEFAULT_CONSENT_POLICY_VERSION,
    ): ConsentRecord = core.withdrawCloudConsent(policyVersion = policyVersion)

    fun momentsAccount(): MomentsAccountState = core.momentsAccount()

    fun circleFriends(): List<CircleFriend> = core.circleFriends()

    fun cachedInboxMoments(): List<CachedMoment> = core.cachedInboxMoments()

    fun latestWidgetMoment(): WidgetMomentSnapshot? = core.latestWidgetMoment()

    fun pendingMomentSends(): List<PendingMomentSend> = core.pendingMomentSends()

    suspend fun createMomentsAccount(
        provider: MomentAuthProvider,
        providerToken: String,
        displayName: String,
        dateOfBirth: String,
        ageAttested16Plus: Boolean,
    ): CoreResult<MomentsAccountState> =
        core
            .createMomentsAccount(
                provider = provider,
                providerToken = providerToken,
                displayName = displayName,
                dateOfBirth = dateOfBirth,
                ageAttested16Plus = ageAttested16Plus,
            ).also { result -> applyResult(result) }

    suspend fun signInMomentsAccount(
        provider: MomentAuthProvider,
        providerToken: String,
    ): CoreResult<MomentsAccountState> =
        core
            .signInMomentsAccount(provider = provider, providerToken = providerToken)
            .also { result -> applyResult(result) }

    suspend fun deleteMomentsAccount(): CoreResult<Int> =
        core.deleteMomentsAccount().also { result -> applyResult(result) }

    suspend fun createFriendInvite(): CoreResult<FriendInvite> =
        core.createFriendInvite().also { result -> applyResult(result) }

    suspend fun acceptFriendInvite(inviteCode: String): CoreResult<CircleFriend> =
        core.acceptFriendInvite(inviteCode).also { result -> applyResult(result) }

    suspend fun syncCircleFriends(): CoreResult<List<CircleFriend>> =
        core.syncCircleFriends().also { result -> applyResult(result) }

    suspend fun removeCircleFriend(friendAccountId: String): CoreResult<Unit> =
        core.removeCircleFriend(friendAccountId).also { result -> applyResult(result) }

    suspend fun sendDirectMoment(
        cardId: String,
        photo: SquarePhotoPayload,
        recipientAccountIds: List<String>,
        ttl: DirectMomentTtl = DirectMomentTtl.DAYS_7,
        isOffline: Boolean = false,
    ): CoreResult<SendMomentOutcome> =
        core
            .sendDirectMoment(
                cardId = cardId,
                photo = photo,
                recipientAccountIds = recipientAccountIds,
                ttl = ttl,
                isOffline = isOffline,
            ).also { result -> applyResult(result) }

    suspend fun retryPendingMoments(): CoreResult<DrainPendingMomentsResult> =
        core.retryPendingMoments().also { result -> applyResult(result) }

    suspend fun refreshMomentsInbox(): CoreResult<List<CachedMoment>> =
        core.refreshMomentsInbox().also { result -> applyResult(result) }

    suspend fun listSentMoments(): CoreResult<List<SentMomentItem>> =
        core.listSentMoments().also { result -> applyResult(result) }

    suspend fun updateMomentTtl(
        momentId: String,
        ttl: DirectMomentTtl,
    ): CoreResult<CachedMoment> =
        core.updateMomentTtl(momentId = momentId, ttl = ttl).also { result -> applyResult(result) }

    suspend fun withdrawMoment(momentId: String): CoreResult<Unit> =
        core.withdrawMoment(momentId).also { result -> applyResult(result) }

    suspend fun saveReceivedMomentAsCard(
        momentId: String,
        createMissingTrack: Boolean = false,
        defaultLevelForNewTrack: Level = Level.A1,
        resolution: DuplicateResolution = DuplicateResolution.PromptOnSenseMismatch,
    ): CoreResult<SaveMomentOutcome> =
        core
            .saveReceivedMomentAsCard(
                momentId = momentId,
                createMissingTrack = createMissingTrack,
                defaultLevelForNewTrack = defaultLevelForNewTrack,
                resolution = resolution,
            ).also { result -> applyResult(result) }

    suspend fun reportMoment(
        momentId: String,
        reason: MomentReportReason,
        details: String? = null,
    ): CoreResult<String> =
        core
            .reportMoment(momentId = momentId, reason = reason, details = details)
            .also { result -> applyResult(result) }

    suspend fun blockSender(
        senderAccountId: String,
        senderDisplayName: String? = null,
    ): CoreResult<BlockSenderOutcome> =
        core
            .blockSender(senderAccountId = senderAccountId, senderDisplayName = senderDisplayName)
            .also { result -> applyResult(result) }

    suspend fun registerPushToken(
        platform: PushTokenPlatform,
        token: String,
    ): CoreResult<Unit> =
        core.registerPushToken(platform = platform, token = token).also { result -> applyResult(result) }

    fun discoverFeed(): List<DiscoverMoment> = core.discoverFeed()

    suspend fun setDiscoverEnabled(enabled: Boolean): CoreResult<Boolean> =
        core.setDiscoverEnabled(enabled).also { result -> applyResult(result) }

    suspend fun publishPublicMoment(
        cardId: String,
        photo: SquarePhotoPayload,
    ): CoreResult<CachedMoment> =
        core.publishPublicMoment(cardId = cardId, photo = photo).also { result -> applyResult(result) }

    suspend fun refreshDiscoverFeed(
        cursor: String? = null,
        limit: Int = 50,
    ): CoreResult<DiscoverFeedState> =
        core.refreshDiscoverFeed(cursor = cursor, limit = limit).also { result -> applyResult(result) }

    fun markDiscoverMomentSeen(
        momentId: String,
        reason: SeenMomentReason = SeenMomentReason.VIEWED,
    ) {
        core.markDiscoverMomentSeen(momentId = momentId, reason = reason)
    }

    suspend fun saveDiscoverMomentAsCard(
        momentId: String,
        resolution: DuplicateResolution = DuplicateResolution.PromptOnSenseMismatch,
    ): CoreResult<SaveDiscoverMomentOutcome> =
        core
            .saveDiscoverMomentAsCard(momentId = momentId, resolution = resolution)
            .also { result -> applyResult(result) }

    suspend fun reportDiscoverMoment(
        momentId: String,
        reason: MomentReportReason,
        details: String? = null,
    ): CoreResult<String> =
        core
            .reportDiscoverMoment(momentId = momentId, reason = reason, details = details)
            .also { result -> applyResult(result) }

    override fun close() {
        unsubscribe()
        core.close()
    }

    private fun <T> applyResult(result: CoreResult<T>) {
        when (result) {
            is CoreResult.Success -> {
                _uiState.value = core.state.value.copy(lastError = null)
            }
            is CoreResult.Failure -> {
                _uiState.value = core.state.value.copy(lastError = result.error)
            }
        }
    }
}
