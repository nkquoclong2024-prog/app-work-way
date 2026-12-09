package com.wordway.shared.core.ask

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.CoreErrorFormatter
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.DomainChange
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.Learner
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.Track
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.cards.AutoSaveOutcome
import com.wordway.shared.core.cards.CardManager
import com.wordway.shared.core.cards.CardOrigin
import com.wordway.shared.core.cards.DuplicateResolution
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.engine.AskEngineCoordinator
import com.wordway.shared.core.engine.AskRecord
import com.wordway.shared.core.engine.AskStreamEvent
import com.wordway.shared.core.engine.QueuedAsk
import com.wordway.shared.core.engine.StoredResponse
import com.wordway.shared.core.speech.TtsOrchestrator
import com.wordway.shared.core.speech.TtsPlaybackState
import com.wordway.shared.core.speech.TtsPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Deep KMP session module owning the full Ask lifecycle across Android and iOS:
 * - Streaming segment reducer (`ObjectDetected`, `TextDelta`, `Segment`, `ResponseCompleted`,
 *   `CardCandidatesReady`, `RuntimeFallback`, `Queued`, `Failed`)
 * - Monotonic `photoEpoch` + `turnEpoch` stale-result protection under non-suspending [SessionLock]
 * - Linearizable [ObjectSticker] cutout <-> `AutoSave` cover-photo upgrade (respecting pinned manual crops)
 * - Non-blocking bilingual [TtsOrchestrator] playback + replay/slow/word-by-word controls
 * - `AutoSave`, manual save, `DuplicateMatch` resolution, and offline queue
 */
class AskSession internal constructor(
    private val askCoordinator: AskEngineCoordinator,
    private val cardManager: CardManager,
    private val objectCutoutPort: ObjectCutoutPort,
    private val connectivityPort: ConnectivityPort,
    val ttsOrchestrator: TtsOrchestrator?,
    private val currentLearner: () -> Learner,
    private val activeTrack: () -> Track?,
    private val isOfflineCoreReadyProvider: () -> Boolean,
    private val onCardsMutated: () -> Unit,
    private val onQueueOrSessionMutated: () -> Unit,
    parentScope: CoroutineScope? = null,
) {
    private val ownsScope: Boolean = parentScope == null
    private val scope: CoroutineScope =
        parentScope ?: CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val lock = SessionLock()
    private var photoEpoch: Long = 0L
    private var turnEpoch: Long = 0L
    private var activeAskJob: Job? = null
    private var activeAskId: String? = null
    private var activeAskProcessingMode: ProcessingMode? = null
    private var activeStickerJob: Job? = null
    private var activeTtsControlJob: Job? = null

    private data class PendingCutoutRequest(
        val photoEpoch: Long,
        val rawPhotoUri: String,
        val tapNormalizedX: Float,
        val tapNormalizedY: Float,
    )

    private val savedCardIdsByTermInPhotoEpoch = linkedMapOf<String, String>()
    private var pinnedManualCropInPhotoEpoch: Boolean = false
    private var resolvedStickerUriInPhotoEpoch: String? = null
    private var pendingCutoutInPhotoEpoch: PendingCutoutRequest? = null

    private val _state =
        MutableStateFlow(
            AskSessionState(
                ttsState = ttsOrchestrator?.state?.value ?: TtsPlaybackState(),
                ttsPreferences = ttsOrchestrator?.preferences?.value ?: TtsPreferences(),
                queuedAsks = askCoordinator.loadActiveQueuedAsks(),
                isOfflineCoreReady = isOfflineCoreReadyProvider(),
            ),
        )
    val state: StateFlow<AskSessionState> = _state.asStateFlow()

    private var removeTtsStateListener: (() -> Unit)? = null
    private var removeTtsPreferencesListener: (() -> Unit)? = null

    init {
        removeTtsStateListener =
            ttsOrchestrator?.addStateListener { nextTts ->
                lock.withLock {
                    _state.value = _state.value.copy(ttsState = nextTts)
                }
            }
        removeTtsPreferencesListener =
            ttsOrchestrator?.addPreferencesListener { nextPrefs ->
                lock.withLock {
                    _state.value = _state.value.copy(ttsPreferences = nextPrefs)
                }
            }
    }

    /**
     * Attaches a freshly captured or gallery-picked photo bound to a new `photoEpoch`.
     * Per `ADR-0014`, on-device [ObjectSticker] segmentation is deferred out of `AskPhase.Thinking`
     * and runs automatically once the Ask transitions to `AskPhase.Answered` (or on demand via
     * [triggerPendingStickerCutout] when no Ask is actively thinking).
     */
    fun attachCapturedPhoto(
        rawPhotoUri: String,
        croppedPhotoUri: String? = null,
        tapNormalizedX: Float = 0.5f,
        tapNormalizedY: Float = 0.5f,
        triggerCutout: Boolean = true,
    ) {
        val normalizedRaw = rawPhotoUri.trim()
        if (normalizedRaw.isEmpty()) return
        val normalizedCropped = croppedPhotoUri?.trim()?.takeIf { it.isNotEmpty() } ?: normalizedRaw
        val shouldRunCutout =
            triggerCutout &&
                !normalizedRaw.startsWith("demo://", ignoreCase = true) &&
                objectCutoutPort !is NoOpObjectCutoutPort

        val prevStickerJob =
            lock.withLock {
                photoEpoch += 1L
                val nextEpoch = photoEpoch
                val oldJob = activeStickerJob
                activeStickerJob = null
                savedCardIdsByTermInPhotoEpoch.clear()
                pinnedManualCropInPhotoEpoch = false
                resolvedStickerUriInPhotoEpoch = null
                pendingCutoutInPhotoEpoch =
                    if (shouldRunCutout) {
                        PendingCutoutRequest(
                            photoEpoch = nextEpoch,
                            rawPhotoUri = normalizedRaw,
                            tapNormalizedX = tapNormalizedX,
                            tapNormalizedY = tapNormalizedY,
                        )
                    } else {
                        null
                    }
                _state.value =
                    _state.value.copy(
                        rawPhotoUri = normalizedRaw,
                        croppedPhotoUri = normalizedCropped,
                        stickerPhotoUri = null,
                        isStickerInFlight = false,
                        isManualCropPinned = false,
                        savedCardIdsByTerm = emptyMap(),
                    )
                oldJob
            }

        prevStickerJob?.cancel()
    }

    /**
     * Launches any deferred [ObjectSticker] cutout for the active photo epoch when no Ask is in
     * `AskPhase.Thinking` (used automatically after `AskPhase.Answered` and available on demand
     * for Photo Crop / Card Detail flows).
     */
    fun triggerPendingStickerCutout() {
        val pending =
            lock.withLock {
                val request = pendingCutoutInPhotoEpoch ?: return@withLock null
                if (_state.value.phase is AskPhase.Thinking ||
                    request.photoEpoch != photoEpoch ||
                    pinnedManualCropInPhotoEpoch ||
                    resolvedStickerUriInPhotoEpoch != null ||
                    activeStickerJob?.isActive == true
                ) {
                    return@withLock null
                }
                _state.value = _state.value.copy(isStickerInFlight = true)
                request
            } ?: return

        val capturedPhotoEpoch = pending.photoEpoch
        val stickerJob =
            scope.launch(start = CoroutineStart.LAZY) {
                val batterySaver = currentLearner().batterySaver
                val cutoutResult =
                    try {
                        objectCutoutPort.segmentToSticker(
                            sourcePhotoUri = pending.rawPhotoUri,
                            tapNormalizedX = pending.tapNormalizedX,
                            tapNormalizedY = pending.tapNormalizedY,
                            batterySaver = batterySaver,
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        ObjectStickerResult(stickerUri = null)
                    }

                val upgradeWork =
                    lock.withLock {
                        if (photoEpoch != capturedPhotoEpoch) {
                            return@withLock null
                        }
                        pendingCutoutInPhotoEpoch = null
                        if (pinnedManualCropInPhotoEpoch) {
                            _state.value = _state.value.copy(isStickerInFlight = false)
                            return@withLock null
                        }
                        val stickerUri = cutoutResult.stickerUri?.trim()?.takeIf { it.isNotEmpty() }
                        resolvedStickerUriInPhotoEpoch = stickerUri
                        _state.value =
                            _state.value.copy(
                                stickerPhotoUri = stickerUri,
                                isStickerInFlight = false,
                            )
                        if (stickerUri != null) {
                            stickerUri to savedCardIdsByTermInPhotoEpoch.values.toList()
                        } else {
                            null
                        }
                    }

                if (upgradeWork != null) {
                    val (stickerUri, cardIdsToUpgrade) = upgradeWork
                    var upgradedAny = false
                    for (cardId in cardIdsToUpgrade) {
                        val stillValid =
                            lock.withLock {
                                photoEpoch == capturedPhotoEpoch && !pinnedManualCropInPhotoEpoch
                            }
                        if (!stillValid) break
                        val res =
                            cardManager.addPhotoToCard(
                                activeTrack = activeTrack(),
                                cardId = cardId,
                                uri = stickerUri,
                                setAsCover = true,
                            )
                        if (res is CoreResult.Success) {
                            upgradedAny = true
                        }
                    }
                    if (upgradedAny) {
                        onCardsMutated()
                    }
                }
            }

        val accepted =
            lock.withLock {
                if (photoEpoch == capturedPhotoEpoch &&
                    _state.value.phase !is AskPhase.Thinking &&
                    !pinnedManualCropInPhotoEpoch &&
                    activeStickerJob == null
                ) {
                    activeStickerJob = stickerJob
                    true
                } else {
                    if (photoEpoch == capturedPhotoEpoch) {
                        _state.value = _state.value.copy(isStickerInFlight = false)
                    }
                    false
                }
            }
        if (accepted) {
            stickerJob.invokeOnCompletion {
                lock.withLock {
                    if (activeStickerJob === stickerJob) {
                        activeStickerJob = null
                    }
                }
            }
            stickerJob.start()
        } else {
            stickerJob.cancel()
        }
    }

    /**
     * Pins a learner-selected manual crop photo as the authoritative visual for the current photo
     * epoch, cancelling any in-flight [ObjectSticker] job so late cutouts never overwrite it.
     */
    fun applyManualCrop(croppedPhotoUri: String) {
        val normalized = croppedPhotoUri.trim()
        if (normalized.isEmpty()) return

        val (prevStickerJob, upgradeTarget) =
            lock.withLock {
                val oldJob = activeStickerJob
                activeStickerJob = null
                pinnedManualCropInPhotoEpoch = true
                resolvedStickerUriInPhotoEpoch = null
                pendingCutoutInPhotoEpoch = null

                val current = _state.value
                val selectedCandidate = current.candidates.getOrNull(current.selectedCandidateIndex)
                val targetCardId = selectedCandidate?.let { savedCardIdsByTermInPhotoEpoch[it.term] }
                val notice =
                    if (targetCardId != null) {
                        "Đã cập nhật ảnh cắt mới cho thẻ '${selectedCandidate.term}'."
                    } else {
                        "Đã cập nhật vùng cắt ảnh vật thể."
                    }
                _state.value =
                    current.copy(
                        croppedPhotoUri = normalized,
                        stickerPhotoUri = null,
                        isStickerInFlight = false,
                        isManualCropPinned = true,
                        statusNoticeVi = notice,
                    )
                oldJob to targetCardId
            }

        prevStickerJob?.cancel()
        if (upgradeTarget != null) {
            val added =
                cardManager.addPhotoToCard(
                    activeTrack = activeTrack(),
                    cardId = upgradeTarget,
                    uri = normalized,
                    setAsCover = true,
                )
            if (added is CoreResult.Success) {
                onCardsMutated()
            }
        }
    }

    /**
     * Applies an interactive manual [ObjectSticker] PNG from the crop sheet and upgrades the
     * active saved card's cover if already saved.
     */
    fun applyManualSticker(stickerPhotoUri: String) {
        val normalized = stickerPhotoUri.trim()
        if (normalized.isEmpty()) return

        val (prevStickerJob, upgradeTarget) =
            lock.withLock {
                val oldJob = activeStickerJob
                activeStickerJob = null
                pinnedManualCropInPhotoEpoch = false
                resolvedStickerUriInPhotoEpoch = normalized
                pendingCutoutInPhotoEpoch = null

                val current = _state.value
                val selectedCandidate = current.candidates.getOrNull(current.selectedCandidateIndex)
                val targetCardId = selectedCandidate?.let { savedCardIdsByTermInPhotoEpoch[it.term] }
                val notice =
                    if (targetCardId != null) {
                        "Đã tách sticker MagicTouch mới cho thẻ '${selectedCandidate.term}'."
                    } else {
                        "Đã tách vật thể thành sticker MagicTouch."
                    }
                _state.value =
                    current.copy(
                        stickerPhotoUri = normalized,
                        isStickerInFlight = false,
                        isManualCropPinned = false,
                        statusNoticeVi = notice,
                    )
                oldJob to targetCardId
            }

        prevStickerJob?.cancel()
        if (upgradeTarget != null) {
            val added =
                cardManager.addPhotoToCard(
                    activeTrack = activeTrack(),
                    cardId = upgradeTarget,
                    uri = normalized,
                    setAsCover = true,
                )
            if (added is CoreResult.Success) {
                onCardsMutated()
            }
        }
    }

    fun setInputStyle(style: AskInputStyle) {
        lock.withLock {
            if (_state.value.inputStyle != style) {
                _state.value = _state.value.copy(inputStyle = style)
            }
        }
    }

    fun clearAttachedPhoto() {
        val prevStickerJob =
            lock.withLock {
                photoEpoch += 1L
                val oldJob = activeStickerJob
                activeStickerJob = null
                savedCardIdsByTermInPhotoEpoch.clear()
                pinnedManualCropInPhotoEpoch = false
                resolvedStickerUriInPhotoEpoch = null
                pendingCutoutInPhotoEpoch = null
                _state.value =
                    _state.value.copy(
                        rawPhotoUri = null,
                        croppedPhotoUri = null,
                        stickerPhotoUri = null,
                        isStickerInFlight = false,
                        isManualCropPinned = false,
                        savedCardIdsByTerm = emptyMap(),
                    )
                oldJob
            }
        prevStickerJob?.cancel()
    }

    /**
     * Fire-and-forget UI entry point for a typed question ([AskInputStyle.TEXT]) with optional
     * attached photo. Preserves any already-attached photo unless cleared via [clearAttachedPhoto]
     * or disabled via [includePhoto] = `false`. Passing [photoUri] explicitly anchors and submits
     * that frame reliably across Android and iOS.
     */
    fun askText(
        questionText: String,
        photoUri: String? = null,
        includePhoto: Boolean = true,
    ) {
        val current = lock.withLock { _state.value }
        val normalizedPhoto = photoUri?.trim()?.takeIf { it.isNotEmpty() }
        val matchesAttachedPhoto =
            normalizedPhoto != null &&
                (
                    normalizedPhoto == current.rawPhotoUri ||
                        normalizedPhoto == current.croppedPhotoUri ||
                        normalizedPhoto == current.stickerPhotoUri
                )
        if (includePhoto && normalizedPhoto != null && !matchesAttachedPhoto) {
            attachCapturedPhoto(rawPhotoUri = normalizedPhoto)
        }
        val enginePhotoOverride = if (includePhoto && !matchesAttachedPhoto) normalizedPhoto else null
        scope.launch {
            submitAsk(
                questionText = questionText,
                audioUri = null,
                photoUri = enginePhotoOverride,
                keepPreviousPhotoForFollowUp = false,
                includePhoto = includePhoto,
            )
        }
    }

    /**
     * Fire-and-forget UI entry point for starting a new photo (or text) Ask turn.
     */
    fun askPhoto(
        questionText: String? = null,
        audioUri: String? = null,
        rawPhotoUri: String? = null,
        croppedPhotoUri: String? = null,
        includePhoto: Boolean = true,
    ) {
        val current = lock.withLock { _state.value }
        val normalizedRaw = rawPhotoUri?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedCropped = croppedPhotoUri?.trim()?.takeIf { it.isNotEmpty() }
        val matchesAttachedPhoto =
            normalizedRaw != null &&
                normalizedRaw == current.rawPhotoUri &&
                (normalizedCropped == null || normalizedCropped == current.croppedPhotoUri)
        if (includePhoto && normalizedRaw != null && !matchesAttachedPhoto) {
            attachCapturedPhoto(
                rawPhotoUri = normalizedRaw,
                croppedPhotoUri = normalizedCropped,
            )
        }
        scope.launch {
            submitAsk(
                questionText = questionText,
                audioUri = audioUri,
                photoUri = null,
                keepPreviousPhotoForFollowUp = false,
                includePhoto = includePhoto,
            )
        }
    }

    /**
     * Fire-and-forget UI entry point for a follow-up question on the current photo.
     */
    fun askFollowUp(
        questionText: String? = null,
        audioUri: String? = null,
        includePhoto: Boolean = true,
    ) {
        scope.launch {
            submitAsk(
                questionText = questionText,
                audioUri = audioUri,
                photoUri = null,
                keepPreviousPhotoForFollowUp = true,
                includePhoto = includePhoto,
            )
        }
    }

    /**
     * Awaitable streaming Ask execution. Coordinates cancellation of superseded turns,
     * streaming segment reduction, non-blocking bilingual TTS, `AutoSave` <-> [ObjectSticker]
     * linearizability, and offline Cloud queueing.
     */
    suspend fun submitAsk(
        questionText: String? = null,
        audioUri: String? = null,
        photoUri: String? = null,
        keepPreviousPhotoForFollowUp: Boolean = false,
        includePhoto: Boolean = true,
        processingModeOverride: ProcessingMode? = null,
        isOfflineOverride: Boolean? = null,
    ): AskTurnOutcome {
        val learner = currentLearner()
        val processingMode = processingModeOverride ?: learner.processingMode
        val isOffline = isOfflineOverride ?: connectivityPort.isOffline()

        val turnPrep =
            lock.withLock {
                turnEpoch += 1L
                val nextTurnEpoch = turnEpoch
                val oldAskJob = activeAskJob
                val oldAskId = activeAskId
                val inFlightStickerJob = activeStickerJob
                activeAskJob = null
                activeAskId = null
                activeStickerJob = null
                activeAskProcessingMode = processingMode

                if (!keepPreviousPhotoForFollowUp) {
                    savedCardIdsByTermInPhotoEpoch.clear()
                }
                val current = _state.value
                val capturedPhotoEpoch = photoEpoch
                val cleanedText = questionText?.trim()?.takeIf { it.isNotEmpty() }
                val cleanedAudio = audioUri?.trim()?.takeIf { it.isNotEmpty() }
                val finalQuestion =
                    cleanedText
                        ?: if (cleanedAudio == null) {
                            defaultQuestionForObject()
                        } else {
                            null
                        }
                val displayQuestion =
                    cleanedText
                        ?: if (cleanedAudio != null) "Câu hỏi giọng nói" else finalQuestion
                val effectivePhotoForEngine =
                    if (!includePhoto) {
                        null
                    } else {
                        photoUri?.trim()?.takeIf { it.isNotEmpty() } ?: current.activeDisplayPhotoUri
                    }

                _state.value =
                    current.copy(
                        phase =
                            AskPhase.Thinking(
                                askId = null,
                                askedQuestion = displayQuestion,
                                stage = ThinkingStage.PREPARING_MEDIA,
                                detectedObject = null,
                                streamedSegments = emptyList(),
                            ),
                        isStickerInFlight = false,
                        selectedCandidateIndex = 0,
                        savedCardIdsByTerm =
                            if (keepPreviousPhotoForFollowUp) current.savedCardIdsByTerm else emptyMap(),
                        pendingDuplicate = null,
                        statusNoticeVi = null,
                        runtimeFallbackNoticeVi = null,
                    )

                TurnPreparation(
                    turnEpoch = nextTurnEpoch,
                    photoEpoch = capturedPhotoEpoch,
                    previousAskJob = oldAskJob,
                    previousAskId = oldAskId,
                    pausedStickerJob = inFlightStickerJob,
                    finalQuestion = finalQuestion,
                    audioUri = cleanedAudio,
                    displayQuestion = displayQuestion,
                    effectivePhotoForEngine = effectivePhotoForEngine,
                    processingMode = processingMode,
                    isOffline = isOffline,
                )
            }

        turnPrep.previousAskJob?.cancel()
        turnPrep.pausedStickerJob?.cancel()
        cancelTtsControlJob()
        ttsOrchestrator?.stop()
        ttsOrchestrator?.clearWarnings()
        turnPrep.previousAskId?.let { prevId ->
            cancelAskAsync(prevId)
        }

        var outcome: AskTurnOutcome = AskTurnOutcome.Cancelled
        var usedAutoSavePhotoUri: String? = null

        return coroutineScope {
            val turnJob =
                launch(start = CoroutineStart.LAZY) {
                    val liveSegmentsBySeq = linkedMapOf<Int, ResponseSegment>()
                    var currentThinkingStage = ThinkingStage.PREPARING_MEDIA
                    var detectedPreview: DetectedObjectPreview? = null
                    var latestResponse: Response? = null
                    var latestCandidates: List<CardCandidate> = emptyList()

                    val rawEvents =
                        askCoordinator.streamAsk(
                            questionText = turnPrep.finalQuestion,
                            audioUri = turnPrep.audioUri,
                            photoUri = turnPrep.effectivePhotoForEngine,
                            trackId = null,
                            processingMode = turnPrep.processingMode,
                            isOffline = turnPrep.isOffline,
                            autoSavePhotoUriProvider = {
                                val chosen =
                                    lock.withLock {
                                        if (
                                            photoEpoch == turnPrep.photoEpoch &&
                                            !pinnedManualCropInPhotoEpoch
                                        ) {
                                            resolvedStickerUriInPhotoEpoch ?: turnPrep.effectivePhotoForEngine
                                        } else {
                                            turnPrep.effectivePhotoForEngine
                                        }
                                    }
                                usedAutoSavePhotoUri = chosen
                                chosen
                            },
                        )

                    val streamEvents =
                        if (ttsOrchestrator != null && turnPrep.processingMode == ProcessingMode.CLOUD) {
                            ttsOrchestrator.streamAndSpeakAsync(
                                events = rawEvents,
                                playbackScope = scope,
                            )
                        } else {
                            rawEvents
                        }

                    try {
                        streamEvents.collect { event ->
                            when (event) {
                                is AskStreamEvent.StageChanged -> {
                                    currentThinkingStage = event.stage
                                    lock.withLock {
                                        if (turnEpoch != turnPrep.turnEpoch) return@withLock
                                        activeAskId = event.askId
                                        val currentPhase = _state.value.phase
                                        if (currentPhase is AskPhase.Thinking) {
                                            _state.value =
                                                _state.value.copy(
                                                    phase =
                                                        currentPhase.copy(
                                                            askId = event.askId,
                                                            stage = event.stage,
                                                        ),
                                                )
                                        }
                                    }
                                }

                                is AskStreamEvent.RuntimeFallback -> {
                                    lock.withLock {
                                        if (turnEpoch != turnPrep.turnEpoch) return@withLock
                                        activeAskId = event.askId
                                        _state.value =
                                            _state.value.copy(runtimeFallbackNoticeVi = event.noticeVi)
                                    }
                                }

                                is AskStreamEvent.ObjectDetected -> {
                                    currentThinkingStage = ThinkingStage.OBJECT_DETECTED
                                    val preview =
                                        DetectedObjectPreview(
                                            term = event.term,
                                            senseVi = event.senseVi,
                                            phonetic = event.phonetic,
                                        )
                                    detectedPreview = preview
                                    lock.withLock {
                                        if (turnEpoch != turnPrep.turnEpoch) return@withLock
                                        activeAskId = event.askId
                                        _state.value =
                                            _state.value.copy(
                                                phase =
                                                    updateStreamingPhase(
                                                        currentPhase = _state.value.phase,
                                                        askId = event.askId,
                                                        askedQuestion = turnPrep.displayQuestion,
                                                        stage = currentThinkingStage,
                                                        detectedObject = preview,
                                                        segments = liveSegmentsBySeq.values.sortedBy { it.seq },
                                                        response = latestResponse,
                                                        candidates = latestCandidates,
                                                        isStillStreaming = true,
                                                    ),
                                            )
                                    }
                                }

                                is AskStreamEvent.TextDelta -> {
                                    currentThinkingStage = ThinkingStage.BUILDING_CARDS
                                    val existing = liveSegmentsBySeq[event.seq]
                                    liveSegmentsBySeq[event.seq] =
                                        ResponseSegment(
                                            seq = event.seq,
                                            lang = event.lang,
                                            text = (existing?.text ?: "") + event.delta,
                                        )
                                    lock.withLock {
                                        if (turnEpoch != turnPrep.turnEpoch) return@withLock
                                        activeAskId = event.askId
                                        when (val currentPhase = _state.value.phase) {
                                            is AskPhase.Thinking -> {
                                                if (currentPhase.stage != ThinkingStage.BUILDING_CARDS ||
                                                    currentPhase.askId != event.askId
                                                ) {
                                                    _state.value =
                                                        _state.value.copy(
                                                            phase =
                                                                currentPhase.copy(
                                                                    askId = event.askId,
                                                                    stage = ThinkingStage.BUILDING_CARDS,
                                                                ),
                                                        )
                                                }
                                            }
                                            is AskPhase.Answered -> {
                                                _state.value =
                                                    _state.value.copy(
                                                        phase =
                                                            currentPhase.copy(
                                                                askId = event.askId,
                                                                detectedObject = detectedPreview,
                                                                segments = liveSegmentsBySeq.values.sortedBy { it.seq },
                                                                response = latestResponse,
                                                                candidates = latestCandidates,
                                                                isStillStreaming = true,
                                                            ),
                                                    )
                                            }
                                            else -> Unit
                                        }
                                    }
                                }

                                is AskStreamEvent.Segment -> {
                                    currentThinkingStage = ThinkingStage.BUILDING_CARDS
                                    liveSegmentsBySeq[event.segment.seq] = event.segment
                                    lock.withLock {
                                        if (turnEpoch != turnPrep.turnEpoch) return@withLock
                                        activeAskId = event.askId
                                        when (val currentPhase = _state.value.phase) {
                                            is AskPhase.Thinking -> {
                                                if (currentPhase.stage != ThinkingStage.BUILDING_CARDS ||
                                                    currentPhase.askId != event.askId
                                                ) {
                                                    _state.value =
                                                        _state.value.copy(
                                                            phase =
                                                                currentPhase.copy(
                                                                    askId = event.askId,
                                                                    stage = ThinkingStage.BUILDING_CARDS,
                                                                ),
                                                        )
                                                }
                                            }
                                            is AskPhase.Answered -> {
                                                _state.value =
                                                    _state.value.copy(
                                                        phase =
                                                            currentPhase.copy(
                                                                askId = event.askId,
                                                                detectedObject = detectedPreview,
                                                                segments = liveSegmentsBySeq.values.sortedBy { it.seq },
                                                                response = latestResponse,
                                                                candidates = latestCandidates,
                                                                isStillStreaming = true,
                                                            ),
                                                    )
                                            }
                                            else -> Unit
                                        }
                                    }
                                }

                                is AskStreamEvent.ResponseCompleted -> {
                                    currentThinkingStage = ThinkingStage.BUILDING_CARDS
                                    latestResponse = event.response
                                    if (liveSegmentsBySeq.isEmpty()) {
                                        event.response.segments.forEach { seg -> liveSegmentsBySeq[seg.seq] = seg }
                                    }
                                    lock.withLock {
                                        if (turnEpoch != turnPrep.turnEpoch) return@withLock
                                        activeAskId = event.askId
                                        when (val currentPhase = _state.value.phase) {
                                            is AskPhase.Thinking -> {
                                                if (currentPhase.stage != ThinkingStage.BUILDING_CARDS ||
                                                    currentPhase.askId != event.askId
                                                ) {
                                                    _state.value =
                                                        _state.value.copy(
                                                            phase =
                                                                currentPhase.copy(
                                                                    askId = event.askId,
                                                                    stage = ThinkingStage.BUILDING_CARDS,
                                                                ),
                                                        )
                                                }
                                            }
                                            is AskPhase.Answered -> {
                                                _state.value =
                                                    _state.value.copy(
                                                        phase =
                                                            currentPhase.copy(
                                                                askId = event.askId,
                                                                detectedObject = detectedPreview,
                                                                segments = liveSegmentsBySeq.values.sortedBy { it.seq },
                                                                response = latestResponse,
                                                                candidates = latestCandidates,
                                                                isStillStreaming = true,
                                                            ),
                                                    )
                                            }
                                            else -> Unit
                                        }
                                    }
                                }

                                is AskStreamEvent.CardCandidatesReady -> {
                                    latestCandidates = event.candidates
                                    val sorted = liveSegmentsBySeq.values.sortedBy { it.seq }
                                    lock.withLock {
                                        if (turnEpoch != turnPrep.turnEpoch) return@withLock
                                        activeAskId = event.askId
                                        _state.value =
                                            _state.value.copy(
                                                phase =
                                                    if (event.candidates.isNotEmpty()) {
                                                        AskPhase.Answered(
                                                            askId = event.askId,
                                                            askedQuestion = turnPrep.displayQuestion,
                                                            detectedObject = detectedPreview,
                                                            segments = sorted,
                                                            response = latestResponse,
                                                            candidates = event.candidates,
                                                            isStillStreaming = true,
                                                        )
                                                    } else {
                                                        updateStreamingPhase(
                                                            currentPhase = _state.value.phase,
                                                            askId = event.askId,
                                                            askedQuestion = turnPrep.displayQuestion,
                                                            stage = currentThinkingStage,
                                                            detectedObject = detectedPreview,
                                                            segments = sorted,
                                                            response = latestResponse,
                                                            candidates = emptyList(),
                                                            isStillStreaming = true,
                                                        )
                                                    },
                                            )
                                    }
                                }

                                is AskStreamEvent.Completed -> {
                                    val finalResp = event.outcome.response
                                    val finalCandidates = event.outcome.cardCandidates
                                    latestResponse = finalResp
                                    latestCandidates = finalCandidates
                                    if (liveSegmentsBySeq.isEmpty()) {
                                        finalResp.segments.forEach { seg -> liveSegmentsBySeq[seg.seq] = seg }
                                    }
                                    val sorted = liveSegmentsBySeq.values.sortedBy { it.seq }
                                    val autoSavedCard =
                                        (event.outcome.autoSaveOutcome as? AutoSaveOutcome.AutoSaved)?.card
                                    val activeQueued = askCoordinator.loadActiveQueuedAsks()

                                    val lateStickerUpgrade: Pair<String, String>? =
                                        lock.withLock {
                                            if (turnEpoch != turnPrep.turnEpoch) {
                                                outcome = AskTurnOutcome.Superseded
                                                return@withLock null
                                            }
                                            var pendingUpgrade: Pair<String, String>? = null
                                            var nextSavedMap = _state.value.savedCardIdsByTerm
                                            var nextBurstNonce = _state.value.saveBurstNonce
                                            var nextNotice = _state.value.statusNoticeVi

                                            if (autoSavedCard != null) {
                                                if (photoEpoch == turnPrep.photoEpoch) {
                                                    savedCardIdsByTermInPhotoEpoch[autoSavedCard.term] =
                                                        autoSavedCard.id
                                                    val resolvedSticker = resolvedStickerUriInPhotoEpoch
                                                    if (!pinnedManualCropInPhotoEpoch &&
                                                        resolvedSticker != null &&
                                                        resolvedSticker != usedAutoSavePhotoUri
                                                    ) {
                                                        pendingUpgrade = autoSavedCard.id to resolvedSticker
                                                    }
                                                }
                                                nextSavedMap = nextSavedMap + (autoSavedCard.term to autoSavedCard.id)
                                                nextBurstNonce += 1
                                                nextNotice = "Đã tự động lưu thẻ '${autoSavedCard.term}'."
                                            }

                                            _state.value =
                                                _state.value.copy(
                                                    phase =
                                                        AskPhase.Answered(
                                                            askId = event.outcome.ask.id,
                                                            askedQuestion = turnPrep.displayQuestion,
                                                            detectedObject = detectedPreview,
                                                            segments = sorted,
                                                            response = finalResp,
                                                            candidates = finalCandidates,
                                                            isStillStreaming = false,
                                                        ),
                                                    savedCardIdsByTerm = nextSavedMap,
                                                    saveBurstNonce = nextBurstNonce,
                                                    statusNoticeVi = nextNotice,
                                                    queuedAsks = activeQueued,
                                                )
                                            outcome =
                                                AskTurnOutcome.Completed(
                                                    ask = event.outcome.ask,
                                                    response = finalResp,
                                                    candidates = finalCandidates,
                                                    autoSavedCardId = autoSavedCard?.id,
                                                )
                                            pendingUpgrade
                                        }

                                    if (lateStickerUpgrade != null) {
                                        val (cardId, stickerUri) = lateStickerUpgrade
                                        val stillValid =
                                            lock.withLock {
                                                photoEpoch == turnPrep.photoEpoch && !pinnedManualCropInPhotoEpoch
                                            }
                                        if (stillValid) {
                                            val added =
                                                cardManager.addPhotoToCard(
                                                    activeTrack = activeTrack(),
                                                    cardId = cardId,
                                                    uri = stickerUri,
                                                    setAsCover = true,
                                                )
                                            if (added is CoreResult.Success) {
                                                onCardsMutated()
                                            }
                                        }
                                    }
                                    if (autoSavedCard != null) {
                                        onCardsMutated()
                                    }
                                    if (lock.withLock { turnEpoch == turnPrep.turnEpoch }) {
                                        // Serialized ML (ADR-0014): run MagicTouch cutout & offline
                                        // auto-play TTS only AFTER core inference has finished.
                                        triggerPendingStickerCutout()
                                        if (turnPrep.processingMode == ProcessingMode.OFFLINE &&
                                            ttsOrchestrator != null &&
                                            ttsOrchestrator.preferences.value.autoPlay
                                        ) {
                                            launchTtsControlJob {
                                                ttsOrchestrator.replayResponse(response = finalResp, slow = false)
                                            }
                                        }
                                    }
                                }

                                is AskStreamEvent.Queued -> {
                                    val activeQueued = askCoordinator.loadActiveQueuedAsks()
                                    lock.withLock {
                                        if (turnEpoch != turnPrep.turnEpoch) {
                                            outcome = AskTurnOutcome.Superseded
                                            return@withLock
                                        }
                                        val notice = AskPhase.DEFAULT_QUEUED_NOTICE_VI
                                        _state.value =
                                            _state.value.copy(
                                                phase =
                                                    AskPhase.Queued(
                                                        queuedAsk = event.outcome.queuedAsk,
                                                        askedQuestion = turnPrep.displayQuestion,
                                                        noticeVi = notice,
                                                    ),
                                                statusNoticeVi = notice,
                                                queuedAsks = activeQueued,
                                            )
                                        outcome =
                                            AskTurnOutcome.Queued(
                                                queuedAsk = event.outcome.queuedAsk,
                                                reason = event.outcome.reason,
                                            )
                                    }
                                }

                                is AskStreamEvent.Failed -> {
                                    val formatted = CoreErrorFormatter.formatVi(event.error)
                                    val activeQueued = askCoordinator.loadActiveQueuedAsks()
                                    lock.withLock {
                                        if (turnEpoch != turnPrep.turnEpoch) {
                                            outcome = AskTurnOutcome.Superseded
                                            return@withLock
                                        }
                                        _state.value =
                                            _state.value.copy(
                                                phase =
                                                    AskPhase.Failed(
                                                        askedQuestion = turnPrep.displayQuestion,
                                                        error = event.error,
                                                        messageVi = formatted,
                                                    ),
                                                statusNoticeVi = formatted,
                                                queuedAsks = activeQueued,
                                            )
                                        outcome =
                                            AskTurnOutcome.Failed(
                                                error = event.error,
                                                messageVi = formatted,
                                            )
                                    }
                                }
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        val wasSuperseded = lock.withLock { turnEpoch != turnPrep.turnEpoch }
                        outcome =
                            if (wasSuperseded) AskTurnOutcome.Superseded else AskTurnOutcome.Cancelled
                        if (!wasSuperseded) {
                            throw cancelled
                        }
                    }
                }

            val accepted =
                lock.withLock {
                    if (turnEpoch == turnPrep.turnEpoch) {
                        activeAskJob = turnJob
                        true
                    } else {
                        false
                    }
                }
            if (!accepted) {
                turnJob.cancel()
                return@coroutineScope AskTurnOutcome.Superseded
            }

            turnJob.start()
            turnJob.join()

            lock.withLock {
                if (activeAskJob === turnJob) {
                    activeAskJob = null
                    activeAskId = null
                    activeAskProcessingMode = null
                }
            }
            outcome
        }
    }

    fun cancelCurrentAsk() {
        val (jobToCancel, askIdToCancel) =
            lock.withLock {
                turnEpoch += 1L
                val oldJob = activeAskJob
                val oldAskId = activeAskId
                activeAskJob = null
                activeAskId = null
                activeAskProcessingMode = null
                _state.value =
                    _state.value.copy(
                        phase = AskPhase.Viewfinder,
                        statusNoticeVi = null,
                    )
                oldJob to oldAskId
            }
        jobToCancel?.cancel()
        cancelTtsControlJob()
        ttsOrchestrator?.stop()
        if (askIdToCancel != null) {
            cancelAskAsync(askIdToCancel)
        }
    }

    fun resetToViewfinder() {
        val (askJobToCancel, askIdToCancel, stickerJobToCancel) =
            lock.withLock {
                photoEpoch += 1L
                turnEpoch += 1L
                val oldAskJob = activeAskJob
                val oldAskId = activeAskId
                val oldStickerJob = activeStickerJob
                activeAskJob = null
                activeAskId = null
                activeAskProcessingMode = null
                activeStickerJob = null
                savedCardIdsByTermInPhotoEpoch.clear()
                pinnedManualCropInPhotoEpoch = false
                resolvedStickerUriInPhotoEpoch = null
                pendingCutoutInPhotoEpoch = null
                _state.value =
                    _state.value.copy(
                        phase = AskPhase.Viewfinder,
                        rawPhotoUri = null,
                        croppedPhotoUri = null,
                        stickerPhotoUri = null,
                        isStickerInFlight = false,
                        isManualCropPinned = false,
                        selectedCandidateIndex = 0,
                        savedCardIdsByTerm = emptyMap(),
                        pendingDuplicate = null,
                        statusNoticeVi = null,
                        runtimeFallbackNoticeVi = null,
                    )
                Triple(oldAskJob, oldAskId, oldStickerJob)
            }
        askJobToCancel?.cancel()
        stickerJobToCancel?.cancel()
        cancelTtsControlJob()
        ttsOrchestrator?.stop()
        askCoordinator.resetEngineFollowUpSessions()
        if (askIdToCancel != null) {
            cancelAskAsync(askIdToCancel)
        }
    }

    fun selectCandidate(index: Int) {
        lock.withLock {
            val size = _state.value.candidates.size
            if (size == 0) return@withLock
            _state.value = _state.value.copy(selectedCandidateIndex = index.coerceIn(0, size - 1))
        }
    }

    /**
     * Saves a [CardCandidate] into the active [Track]. Never interrupts ongoing bilingual TTS
     * playback so learners can resolve duplicates while listening.
     */
    fun saveCandidate(
        candidate: CardCandidate,
        resolution: DuplicateResolution = DuplicateResolution.PromptOnSenseMismatch,
        photoUriOverride: String? = null,
    ): CandidateSaveOutcome {
        val track =
            activeTrack()
                ?: return CandidateSaveOutcome.Failed(
                    error = CoreError.NoActiveTrack,
                    messageVi = CoreErrorFormatter.formatVi(CoreError.NoActiveTrack),
                )

        val (capturedPhotoEpoch, effectivePhotoUri) =
            lock.withLock {
                val chosenPhoto =
                    photoUriOverride
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: _state.value.activeCardPhotoUri
                photoEpoch to chosenPhoto
            }

        val result =
            cardManager.saveCardCandidate(
                activeTrack = track,
                candidate = candidate,
                photoUri = effectivePhotoUri,
                tripId = null,
                origin = CardOrigin.AI,
                sourceSender = null,
                resolution = resolution,
            )

        return when (result) {
            is CoreResult.Failure -> {
                val msg = CoreErrorFormatter.formatVi(result.error)
                lock.withLock {
                    _state.value = _state.value.copy(statusNoticeVi = msg)
                }
                CandidateSaveOutcome.Failed(error = result.error, messageVi = msg)
            }

            is CoreResult.Success -> {
                val outcome =
                    when (val saved = result.value) {
                        is SaveCardOutcome.Created -> {
                            recordSavedCardAndUpgradeIfNeeded(
                                capturedPhotoEpoch = capturedPhotoEpoch,
                                term = candidate.term,
                                cardId = saved.card.id,
                                usedPhotoUri = effectivePhotoUri,
                                noticeVi = "Đã lưu thẻ '${saved.card.term}' vào Bộ thẻ.",
                            )
                            CandidateSaveOutcome.Created(cardId = saved.card.id, term = saved.card.term)
                        }

                        is SaveCardOutcome.AutoMerged -> {
                            recordSavedCardAndUpgradeIfNeeded(
                                capturedPhotoEpoch = capturedPhotoEpoch,
                                term = candidate.term,
                                cardId = saved.card.id,
                                usedPhotoUri = effectivePhotoUri,
                                noticeVi = "Đã cập nhật ảnh vào thẻ '${saved.card.term}'.",
                            )
                            CandidateSaveOutcome.Merged(cardId = saved.card.id, term = saved.card.term)
                        }

                        is SaveCardOutcome.MergedIntoExisting -> {
                            recordSavedCardAndUpgradeIfNeeded(
                                capturedPhotoEpoch = capturedPhotoEpoch,
                                term = candidate.term,
                                cardId = saved.card.id,
                                usedPhotoUri = effectivePhotoUri,
                                noticeVi = "Đã gộp ảnh vào thẻ '${saved.card.term}'.",
                            )
                            CandidateSaveOutcome.Merged(cardId = saved.card.id, term = saved.card.term)
                        }

                        is SaveCardOutcome.DuplicateMatch -> {
                            val existing = saved.existingCards.firstOrNull()
                            if (existing != null) {
                                val prompt =
                                    PendingDuplicatePrompt(
                                        candidate = candidate,
                                        photoUri = effectivePhotoUri,
                                        existingCardId = existing.id,
                                        existingTerm = existing.term,
                                        existingSense = existing.sense.orEmpty(),
                                    )
                                lock.withLock {
                                    _state.value = _state.value.copy(pendingDuplicate = prompt)
                                }
                                CandidateSaveOutcome.DuplicateNeedsResolution(prompt = prompt)
                            } else {
                                CandidateSaveOutcome.Failed(
                                    error = CoreError.InvalidCardInput("Không tìm thấy thẻ trùng để gộp"),
                                    messageVi = "Không tìm thấy thẻ trùng để gộp.",
                                )
                            }
                        }
                    }
                if (outcome !is CandidateSaveOutcome.DuplicateNeedsResolution) {
                    onCardsMutated()
                }
                outcome
            }
        }
    }

    fun resolvePendingDuplicate(createSeparateSense: Boolean): DuplicateResolutionOutcome {
        val pending =
            lock.withLock {
                val current = _state.value.pendingDuplicate
                if (current != null) {
                    _state.value = _state.value.copy(pendingDuplicate = null)
                }
                current
            } ?: return DuplicateResolutionOutcome.NothingPending

        val resolution =
            if (createSeparateSense) {
                DuplicateResolution.CreateSeparateSense
            } else {
                DuplicateResolution.MergeIntoExisting(pending.existingCardId)
            }

        return when (
            val saved =
                saveCandidate(
                    candidate = pending.candidate,
                    resolution = resolution,
                    photoUriOverride = pending.photoUri,
                )
        ) {
            is CandidateSaveOutcome.Created ->
                DuplicateResolutionOutcome.Resolved(cardId = saved.cardId, term = saved.term)
            is CandidateSaveOutcome.Merged ->
                DuplicateResolutionOutcome.Resolved(cardId = saved.cardId, term = saved.term)
            is CandidateSaveOutcome.DuplicateNeedsResolution ->
                DuplicateResolutionOutcome.Failed(
                    error = CoreError.InvalidCardInput("Vẫn còn xung đột nghĩa trùng"),
                    messageVi = "Vẫn còn xung đột nghĩa trùng.",
                )
            is CandidateSaveOutcome.Failed ->
                DuplicateResolutionOutcome.Failed(error = saved.error, messageVi = saved.messageVi)
        }
    }

    fun dismissPendingDuplicate() {
        lock.withLock {
            _state.value = _state.value.copy(pendingDuplicate = null)
        }
    }

    fun askById(askId: String): AskRecord? = askCoordinator.askById(askId)

    fun responseForAsk(askId: String): StoredResponse? = askCoordinator.responseForAsk(askId)

    fun queuedAsks(trackId: String? = null): List<QueuedAsk> = askCoordinator.queuedAsks(trackId)

    suspend fun submitDirectAsk(
        questionText: String? = null,
        audioUri: String? = null,
        photoUri: String? = null,
        trackId: String? = null,
        processingMode: ProcessingMode = currentLearner().processingMode,
        isOffline: Boolean = false,
    ): AskDirectSubmissionOutcome =
        when (
            val result =
                askCoordinator.submitAsk(
                    questionText = questionText,
                    audioUri = audioUri,
                    photoUri = photoUri,
                    trackId = trackId,
                    processingMode = processingMode,
                    isOffline = isOffline,
                )
        ) {
            is CoreResult.Success -> AskDirectSubmissionOutcome.Succeeded(result.value)
            is CoreResult.Failure ->
                AskDirectSubmissionOutcome.Failed(result.error, CoreErrorFormatter.formatVi(result.error))
        }

    fun streamAsk(
        questionText: String? = null,
        audioUri: String? = null,
        photoUri: String? = null,
        trackId: String? = null,
        processingMode: ProcessingMode = currentLearner().processingMode,
        isOffline: Boolean = false,
    ): Flow<AskStreamEvent> =
        askCoordinator.streamAsk(
            questionText = questionText,
            audioUri = audioUri,
            photoUri = photoUri,
            trackId = trackId,
            processingMode = processingMode,
            isOffline = isOffline,
        )

    suspend fun cancelAsk(askId: String): AskCancelOutcome =
        when (val result = askCoordinator.cancelAsk(askId)) {
            is CoreResult.Success -> AskCancelOutcome.Cancelled(result.value)
            is CoreResult.Failure ->
                AskCancelOutcome.Failed(result.error, CoreErrorFormatter.formatVi(result.error))
        }

    suspend fun assessPronunciation(
        referenceTerm: String,
        audioUri: String,
        trackId: String? = null,
        processingMode: ProcessingMode = currentLearner().processingMode,
    ): PronunciationAssessOutcome =
        when (
            val result =
                askCoordinator.assessPronunciation(
                    referenceTerm = referenceTerm,
                    audioUri = audioUri,
                    trackId = trackId,
                    processingMode = processingMode,
                )
        ) {
            is CoreResult.Success -> PronunciationAssessOutcome.Assessed(result.value)
            is CoreResult.Failure ->
                PronunciationAssessOutcome.Failed(result.error, CoreErrorFormatter.formatVi(result.error))
        }

    suspend fun drainQueuedAsks(): DrainQueuedAsksOutcome =
        when (val result = askCoordinator.drainQueuedAsks()) {
            is CoreResult.Success -> {
                val drained = result.value
                syncExternalState()
                onQueueOrSessionMutated()
                DrainQueuedAsksOutcome.Drained(
                    completedCount = drained.completed.size,
                    expiredIds = drained.expiredIds,
                    failedIds = drained.failedIds,
                    remainingQueuedCount = drained.remainingQueuedCount,
                    autoSavedCardIds = drained.autoSavedCards.map { it.id },
                    stoppedByTransientFailure = drained.stoppedByTransientFailure,
                    haltedByConsentWithdrawal = drained.haltedByConsentWithdrawal,
                )
            }

            is CoreResult.Failure ->
                DrainQueuedAsksOutcome.Failed(
                    error = result.error,
                    messageVi = CoreErrorFormatter.formatVi(result.error),
                )
        }

    fun deleteQueuedAsk(askId: String): DeleteQueuedAskOutcome =
        when (val result = askCoordinator.deleteQueuedAsk(askId)) {
            is CoreResult.Success -> {
                syncExternalState()
                onQueueOrSessionMutated()
                DeleteQueuedAskOutcome.Deleted(askId = askId)
            }

            is CoreResult.Failure ->
                DeleteQueuedAskOutcome.Failed(
                    error = result.error,
                    messageVi = CoreErrorFormatter.formatVi(result.error),
                )
        }

    fun setStatusNotice(messageVi: String?) {
        lock.withLock {
            _state.value = _state.value.copy(statusNoticeVi = messageVi)
        }
    }

    fun dismissStatusNotice() {
        setStatusNotice(null)
    }

    fun dismissRuntimeFallbackNotice() {
        lock.withLock {
            _state.value = _state.value.copy(runtimeFallbackNoticeVi = null)
        }
    }

    fun replayResponse(slow: Boolean = false) {
        val response = lock.withLock { _state.value.completedResponse } ?: return
        val orchestrator = ttsOrchestrator ?: return
        launchTtsControlJob {
            orchestrator.replayResponse(response = response, slow = slow)
        }
    }

    fun speakText(
        text: String,
        language: LanguageCode,
        slow: Boolean = false,
    ) {
        val orchestrator = ttsOrchestrator ?: return
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        val key = TtsOrchestrator.utteranceKey(text = cleaned, language = language, slow = slow)
        val currentTts = orchestrator.state.value
        if ((currentTts.isSpeaking || currentTts.isSynthesizing) && currentTts.activeUtteranceKey == key) {
            return
        }
        launchTtsControlJob {
            orchestrator.speakText(text = cleaned, language = language, slow = slow)
        }
    }

    fun speakWordByWord(
        text: String,
        language: LanguageCode,
    ) {
        val orchestrator = ttsOrchestrator ?: return
        launchTtsControlJob {
            orchestrator.speakWordByWord(text = text, language = language)
        }
    }

    fun stopTts() {
        cancelTtsControlJob()
        ttsOrchestrator?.stop()
    }

    fun clearTtsWarnings() {
        ttsOrchestrator?.clearWarnings()
    }

    fun updateTtsPreferences(
        speechRate: Float? = null,
        autoPlay: Boolean? = null,
        voiceForLanguage: Pair<LanguageCode, String?>? = null,
    ): TtsPreferences {
        val orchestrator = ttsOrchestrator ?: return _state.value.ttsPreferences
        return orchestrator.updatePreferences(
            speechRate = speechRate,
            autoPlay = autoPlay,
            voiceForLanguage = voiceForLanguage,
        )
    }

    internal fun onActiveTrackSwitched() {
        val (askJobToCancel, askIdToCancel, stickerJobToCancel) =
            lock.withLock {
                photoEpoch += 1L
                turnEpoch += 1L
                val oldAskJob = activeAskJob
                val oldAskId = activeAskId
                val oldStickerJob = activeStickerJob
                activeAskJob = null
                activeAskId = null
                activeAskProcessingMode = null
                activeStickerJob = null
                savedCardIdsByTermInPhotoEpoch.clear()
                pinnedManualCropInPhotoEpoch = false
                resolvedStickerUriInPhotoEpoch = null
                pendingCutoutInPhotoEpoch = null
                _state.value =
                    _state.value.copy(
                        phase = AskPhase.Viewfinder,
                        rawPhotoUri = null,
                        croppedPhotoUri = null,
                        stickerPhotoUri = null,
                        isStickerInFlight = false,
                        isManualCropPinned = false,
                        selectedCandidateIndex = 0,
                        savedCardIdsByTerm = emptyMap(),
                        pendingDuplicate = null,
                        statusNoticeVi = null,
                        runtimeFallbackNoticeVi = null,
                    )
                Triple(oldAskJob, oldAskId, oldStickerJob)
            }

        askJobToCancel?.cancel()
        stickerJobToCancel?.cancel()
        cancelTtsControlJob()
        ttsOrchestrator?.stop()
        askCoordinator.resetEngineFollowUpSessions()
        if (askIdToCancel != null) {
            cancelAskAsync(askIdToCancel)
        }
    }

    internal fun onCloudConsentWithdrawn() {
        val jobToCancel =
            lock.withLock {
                val isCloudTurn = activeAskProcessingMode == ProcessingMode.CLOUD
                if (!isCloudTurn) {
                    return@withLock null
                }
                turnEpoch += 1L
                val oldJob = activeAskJob
                activeAskJob = null
                activeAskId = null
                activeAskProcessingMode = null
                val msg = CoreErrorFormatter.formatVi(CoreError.CloudConsentRequired)
                _state.value =
                    _state.value.copy(
                        phase =
                            AskPhase.Failed(
                                askedQuestion = _state.value.askedQuestion,
                                error = CoreError.CloudConsentRequired,
                                messageVi = msg,
                            ),
                        statusNoticeVi = msg,
                    )
                oldJob
            }
        if (jobToCancel != null) {
            jobToCancel.cancel()
            cancelTtsControlJob()
            ttsOrchestrator?.stop()
        }
    }

    internal fun refresh(changes: Set<DomainChange>) {
        val nextQueued =
            if (DomainChange.QUEUED_ASKS in changes) {
                askCoordinator.loadActiveQueuedAsks()
            } else {
                _state.value.queuedAsks
            }
        val offlineReady = isOfflineCoreReadyProvider()
        lock.withLock {
            val current = _state.value
            if (current.queuedAsks != nextQueued || current.isOfflineCoreReady != offlineReady) {
                _state.value =
                    current.copy(
                        queuedAsks = nextQueued,
                        isOfflineCoreReady = offlineReady,
                    )
            }
        }
    }

    internal fun syncExternalState() {
        refresh(setOf(DomainChange.QUEUED_ASKS, DomainChange.MODEL_PACKS_LIFECYCLE))
    }

    fun close() {
        val (askJob, stickerJob, ttsJob) =
            lock.withLock {
                photoEpoch += 1L
                turnEpoch += 1L
                val jobs = Triple(activeAskJob, activeStickerJob, activeTtsControlJob)
                activeAskJob = null
                activeAskId = null
                activeAskProcessingMode = null
                activeStickerJob = null
                activeTtsControlJob = null
                pendingCutoutInPhotoEpoch = null
                jobs
            }
        askJob?.cancel()
        stickerJob?.cancel()
        ttsJob?.cancel()
        ttsOrchestrator?.stop()
        removeTtsStateListener?.invoke()
        removeTtsStateListener = null
        removeTtsPreferencesListener?.invoke()
        removeTtsPreferencesListener = null
        if (ownsScope) {
            scope.cancel()
        }
    }

    private fun recordSavedCardAndUpgradeIfNeeded(
        capturedPhotoEpoch: Long,
        term: String,
        cardId: String,
        usedPhotoUri: String?,
        noticeVi: String,
    ) {
        val lateStickerUri: String? =
            lock.withLock {
                var pendingUpgrade: String? = null
                if (photoEpoch == capturedPhotoEpoch) {
                    savedCardIdsByTermInPhotoEpoch[term] = cardId
                    val resolvedSticker = resolvedStickerUriInPhotoEpoch
                    if (!pinnedManualCropInPhotoEpoch &&
                        resolvedSticker != null &&
                        resolvedSticker != usedPhotoUri
                    ) {
                        pendingUpgrade = resolvedSticker
                    }
                }
                _state.value =
                    _state.value.copy(
                        savedCardIdsByTerm = _state.value.savedCardIdsByTerm + (term to cardId),
                        saveBurstNonce = _state.value.saveBurstNonce + 1,
                        statusNoticeVi = noticeVi,
                    )
                pendingUpgrade
            }
        if (lateStickerUri != null) {
            val stillValid =
                lock.withLock {
                    photoEpoch == capturedPhotoEpoch && !pinnedManualCropInPhotoEpoch
                }
            if (stillValid) {
                cardManager.addPhotoToCard(
                    activeTrack = activeTrack(),
                    cardId = cardId,
                    uri = lateStickerUri,
                    setAsCover = true,
                )
            }
        }
    }

    private fun cancelAskAsync(askId: String) {
        scope.launch {
            try {
                askCoordinator.cancelAsk(askId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Best-effort remote/local ask cancellation.
            }
        }
    }

    private fun launchTtsControlJob(block: suspend () -> Unit) {
        val (prev, next) =
            lock.withLock {
                val old = activeTtsControlJob
                val created = scope.launch(start = CoroutineStart.LAZY) { block() }
                activeTtsControlJob = created
                old to created
            }
        prev?.cancel()
        next.start()
    }

    private fun cancelTtsControlJob() {
        val prev =
            lock.withLock {
                val old = activeTtsControlJob
                activeTtsControlJob = null
                old
            }
        prev?.cancel()
    }

    private fun defaultQuestionForObject(): String {
        val targetLanguage = activeTrack()?.targetLanguage ?: TargetLanguage.EN
        val targetLanguageName = WordwayDisplayLabels.targetLanguageNameVi(targetLanguage)
        return "Vật trong ảnh này $targetLanguageName gọi là gì?"
    }

    private fun updateStreamingPhase(
        currentPhase: AskPhase,
        askId: String?,
        askedQuestion: String?,
        stage: ThinkingStage,
        detectedObject: DetectedObjectPreview?,
        segments: List<ResponseSegment>,
        response: Response?,
        candidates: List<CardCandidate>,
        isStillStreaming: Boolean,
    ): AskPhase =
        if (currentPhase is AskPhase.Answered || candidates.isNotEmpty()) {
            AskPhase.Answered(
                askId = askId,
                askedQuestion = askedQuestion,
                detectedObject = detectedObject,
                segments = segments,
                response = response,
                candidates = candidates,
                isStillStreaming = isStillStreaming,
            )
        } else {
            AskPhase.Thinking(
                askId = askId,
                askedQuestion = askedQuestion,
                stage = stage,
                detectedObject = detectedObject,
                streamedSegments = emptyList(),
            )
        }

    private data class TurnPreparation(
        val turnEpoch: Long,
        val photoEpoch: Long,
        val previousAskJob: Job?,
        val previousAskId: String?,
        val pausedStickerJob: Job?,
        val finalQuestion: String?,
        val audioUri: String?,
        val displayQuestion: String?,
        val effectivePhotoForEngine: String?,
        val processingMode: ProcessingMode,
        val isOffline: Boolean,
    )
}
