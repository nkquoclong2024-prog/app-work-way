package com.wordway.android.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordway.android.platform.AndroidAudioRecorder
import com.wordway.android.platform.AndroidBitmapLoader
import com.wordway.android.platform.AndroidCameraController
import com.wordway.android.platform.AndroidMagicTouchStickerProcessor
import com.wordway.android.platform.AndroidPhotoCompressor
import com.wordway.android.platform.AndroidSpeechRecognizerAdapter
import com.wordway.android.platform.CameraAvailabilityState
import com.wordway.android.platform.NormalizedCropRect
import com.wordway.android.platform.SpeechDictationPolicy
import com.wordway.android.platform.WordwayAndroidHaptics
import com.wordway.android.platform.WordwayLiveCameraPreview
import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.LearnerSlice
import com.wordway.shared.core.Persona
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.ask.AskInputStyle
import com.wordway.shared.core.ask.DetectedObjectPreview
import com.wordway.shared.core.ask.DrainQueuedAsksOutcome
import com.wordway.shared.core.packs.OfflineSetupBannerState
import com.wordway.shared.core.packs.PackDownloadOutcome
import com.wordway.shared.core.scenarios.CuratedScenario
import com.wordway.shared.core.speech.SoundCue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 3-Style Camera Ask Screen (ADR-0010):
 * Explicit `Chụp` · `Nói` · `Nhập` ([AskInputStyle]) selector over KMP [com.wordway.shared.core.ask.AskSession].
 */
@Composable
fun AskScreen(
    core: WordwayCore,
    cameraController: AndroidCameraController,
    audioRecorder: AndroidAudioRecorder,
    speechRecognizer: AndroidSpeechRecognizerAdapter,
    photoCompressor: AndroidPhotoCompressor,
    stickerProcessor: AndroidMagicTouchStickerProcessor,
    isCloudConfigured: Boolean = false,
    selectedPhotoUri: String?,
    onSelectPhotoUri: (String?) -> Unit,
    onPickGalleryPhoto: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onShowError: (String) -> Unit = {},
    onDarkStageChanged: (Boolean) -> Unit = {},
    onResultsSheetOpenChanged: (Boolean) -> Unit = {},
    onHideBottomBarChanged: (Boolean) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val askSession = core.ask
    val learnerState by core.learner.state.collectAsState()
    val askState by askSession.state.collectAsState()
    val hapticsEnabled = learnerState.learner.hapticsEnabled

    var cameraAvailability by remember { mutableStateOf(cameraController.currentAvailability()) }
    var useLiveViewfinder by remember { mutableStateOf(true) }
    var useFrontCamera by remember { mutableStateOf(false) }
    var isCapturingPhoto by remember { mutableStateOf(false) }
    var flashActive by remember { mutableStateOf(false) }

    var activeCropRect by remember { mutableStateOf(NormalizedCropRect.DEFAULT_CENTER_OBJECT) }
    var showCropSheet by remember { mutableStateOf(false) }

    // Voice capture & multimodal audio fallback state
    var isAsrListening by remember { mutableStateOf(false) }
    var liveAsrPartial by remember { mutableStateOf("") }
    var liveAsrRms by remember { mutableFloatStateOf(0f) }
    var voiceJob by remember { mutableStateOf<Job?>(null) }
    var isRecordingAudioFallback by remember { mutableStateOf(false) }
    var fallbackMicAmplitude by remember { mutableFloatStateOf(0f) }
    var fallbackRecordingJob by remember { mutableStateOf<Job?>(null) }

    // Compact inline text composer & follow-up composer
    var inlineQuestionText by remember { mutableStateOf("") }
    var textIncludePhoto by remember { mutableStateOf(true) }
    var showFollowUpComposer by remember { mutableStateOf(false) }
    var followUpText by remember { mutableStateOf("") }

    // Sheets
    var showPersonaSheet by remember { mutableStateOf(false) }
    var lastCelebratedSaveNonce by remember { mutableIntStateOf(askState.saveBurstNonce) }

    val showResultOverlay = askState.showResultOverlay
    val isStreaming = askState.isStreaming
    val activeScenario = askState.activeScenario
    val inputStyle = askState.inputStyle
    val hasCameraPermission =
        cameraAvailability != CameraAvailabilityState.PERMISSION_REQUIRED &&
            cameraAvailability != CameraAvailabilityState.PERMISSION_DENIED
    val density = LocalDensity.current
    val isImeVisible = WindowInsets.ime.getBottom(density) > 0

    suspend fun captureLiveCameraFrame(): CapturedCameraPhoto? {
        if (askState.activeScenarioSession != null) return null
        if (cameraAvailability != CameraAvailabilityState.LIVE_READY || !useLiveViewfinder) return null
        isCapturingPhoto = true
        flashActive = true
        val capture =
            try {
                cameraController.capturePhoto(batterySaver = learnerState.learner.batterySaver)
            } finally {
                isCapturingPhoto = false
            }
        val rawUri = capture.photoUri ?: return null
        activeCropRect = NormalizedCropRect.DEFAULT_CENTER_OBJECT
        val cropped =
            withContext(Dispatchers.IO) {
                photoCompressor.cropSquareObjectPhoto(
                    sourceUriString = rawUri,
                    rect = NormalizedCropRect.DEFAULT_CENTER_OBJECT,
                    batterySaver = learnerState.learner.batterySaver,
                )
            }
        return CapturedCameraPhoto(
            rawPhotoUri = rawUri,
            croppedPhotoUri = cropped ?: rawUri,
        )
    }

    suspend fun prepareGalleryPhoto(uri: String): CapturedCameraPhoto {
        val cropped =
            withContext(Dispatchers.IO) {
                photoCompressor.cropSquareObjectPhoto(
                    sourceUriString = uri,
                    rect = NormalizedCropRect.DEFAULT_CENTER_OBJECT,
                    batterySaver = learnerState.learner.batterySaver,
                )
            }
        activeCropRect = NormalizedCropRect.DEFAULT_CENTER_OBJECT
        return CapturedCameraPhoto(
            rawPhotoUri = uri,
            croppedPhotoUri = cropped ?: uri,
        )
    }

    val flowCoordinator =
        remember(askSession, core.speechRecognizer, cameraController, photoCompressor) {
            AskInputFlowCoordinator(
                askSession = askSession,
                speechRecognizer = core.speechRecognizer,
                captureLiveFrame = { captureLiveCameraFrame() },
                prepareGalleryPhoto = { uri -> prepareGalleryPhoto(uri) },
                isLiveViewfinderReady = {
                    cameraAvailability == CameraAvailabilityState.LIVE_READY && useLiveViewfinder
                },
            )
        }

    val cameraPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            cameraAvailability =
                cameraController.currentAvailability(
                    permissionPreviouslyRequested = true,
                    bindFailed = false,
                )
            if (granted) {
                useLiveViewfinder = true
                WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
            }
        }

    val audioPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            speechRecognizer.refreshAvailability()
        }

    DisposableEffect(audioRecorder, core.speechRecognizer) {
        onDispose {
            voiceJob?.cancel()
            voiceJob = null
            fallbackRecordingJob?.cancel()
            fallbackRecordingJob = null
            core.speechRecognizer.cancel()
            core.setMicrophoneDucking(false)
            audioRecorder.cancelAndRelease()
        }
    }

    LaunchedEffect(Unit) {
        onDarkStageChanged(true)
    }

    val hideBottomBar =
        AskInputFlowPolicy.shouldHideBottomNavBar(
            showResultOverlay = showResultOverlay,
            showCropSheet = showCropSheet,
            showPersonaSheet = showPersonaSheet,
            inputStyle = inputStyle,
            isImeVisible = isImeVisible,
        )

    LaunchedEffect(showResultOverlay) {
        onResultsSheetOpenChanged(showResultOverlay)
        if (!showResultOverlay) {
            showFollowUpComposer = false
            followUpText = ""
        }
    }

    LaunchedEffect(hideBottomBar) {
        onHideBottomBarChanged(hideBottomBar)
    }

    DisposableEffect(Unit) {
        onDispose {
            onHideBottomBarChanged(false)
            onResultsSheetOpenChanged(false)
        }
    }

    LaunchedEffect(askState.saveBurstNonce) {
        if (askState.saveBurstNonce > lastCelebratedSaveNonce && askState.saveBurstNonce > 0) {
            lastCelebratedSaveNonce = askState.saveBurstNonce
            core.playSoundEffect(SoundCue.CARD_SAVED)
            WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
        }
    }

    LaunchedEffect(flashActive) {
        if (flashActive) {
            delay(160)
            flashActive = false
        }
    }

    // Gallery pick handling: instant inference in PHOTO style, anchored photo in VOICE/TEXT styles
    LaunchedEffect(selectedPhotoUri) {
        val uri = selectedPhotoUri?.trim()
        if (!uri.isNullOrEmpty() && !uri.startsWith("demo://", ignoreCase = true)) {
            useLiveViewfinder = false
            textIncludePhoto = true
            flowCoordinator.handleGalleryPhotoSelected(uri)
            onSelectPhotoUri(null)
        }
    }

    val activeDisplayPhotoUri = askState.activeDisplayPhotoUri
    val activeCardPhotoUri = askState.activeCardPhotoUri
    val hasAnchoredPhoto = flowCoordinator.hasAnchoredPhoto(askState)
    val isActiveCardSticker = askState.isActiveCardSticker
    val frozenFrameBitmap by rememberDecodedPhotoBitmap(askState.rawPhotoUri ?: activeDisplayPhotoUri)
    val stickerPreviewBitmap by rememberDecodedPhotoBitmap(askState.stickerPhotoUri)
    val circularObjectBitmap by rememberDecodedPhotoBitmap(activeCardPhotoUri)

    val isListening = isAsrListening || isRecordingAudioFallback
    val liveWaveformLevel = if (isAsrListening) liveAsrRms else fallbackMicAmplitude
    val targetLanguage = learnerState.activeTrack?.targetLanguage ?: TargetLanguage.EN
    val targetLanguageName = WordwayDisplayLabels.targetLanguageNameVi(targetLanguage)

    fun startMultimodalAudioFallback(isFollowUp: Boolean) {
        fallbackRecordingJob?.cancel()
        fallbackRecordingJob =
            scope.launch {
                core.setMicrophoneDucking(true)
                try {
                    val started =
                        audioRecorder.startRecording { level ->
                            fallbackMicAmplitude = level
                        }
                    if (!started) {
                        if (isFollowUp) {
                            askSession.askFollowUp()
                        } else {
                            askSession.askPhoto()
                        }
                        return@launch
                    }
                    isRecordingAudioFallback = true
                    delay(3_200L)
                    if (isRecordingAudioFallback) {
                        isRecordingAudioFallback = false
                        fallbackMicAmplitude = 0f
                        val rec = withContext(Dispatchers.IO) { audioRecorder.stopRecording() }
                        if (isFollowUp) {
                            askSession.askFollowUp(questionText = null, audioUri = rec.audioUri)
                        } else {
                            askSession.askPhoto(questionText = null, audioUri = rec.audioUri)
                        }
                    }
                } finally {
                    core.setMicrophoneDucking(false)
                }
            }
    }

    fun cancelActiveVoiceCapture() {
        voiceJob?.cancel()
        voiceJob = null
        fallbackRecordingJob?.cancel()
        fallbackRecordingJob = null
        core.speechRecognizer.cancel()
        core.setMicrophoneDucking(false)
        audioRecorder.cancelAndRelease()
        flowCoordinator.clearEphemeralLiveAnchor()
        isAsrListening = false
        liveAsrPartial = ""
        liveAsrRms = 0f
        isRecordingAudioFallback = false
        fallbackMicAmplitude = 0f
    }

    fun triggerVoiceCapture(isFollowUp: Boolean) {
        if (isStreaming || isCapturingPhoto) return
        WordwayAndroidHaptics.performTap(view, hapticsEnabled)

        if (isRecordingAudioFallback) {
            fallbackRecordingJob?.cancel()
            fallbackRecordingJob = null
            isRecordingAudioFallback = false
            fallbackMicAmplitude = 0f
            scope.launch {
                val rec = withContext(Dispatchers.IO) { audioRecorder.stopRecording() }
                core.setMicrophoneDucking(false)
                if (isFollowUp) {
                    askSession.askFollowUp(questionText = null, audioUri = rec.audioUri)
                } else {
                    askSession.askPhoto(questionText = null, audioUri = rec.audioUri)
                }
            }
            return
        }

        if (isAsrListening) {
            core.speechRecognizer.stopListening()
            return
        }

        if (!speechRecognizer.hasRecordAudioPermission()) {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }

        voiceJob?.cancel()
        voiceJob =
            scope.launch {
                isAsrListening = true
                liveAsrPartial = ""
                liveAsrRms = 0f
                try {
                    flowCoordinator.triggerVoiceCapture(
                        isFollowUp = isFollowUp,
                        languageTag = SpeechDictationPolicy.DEFAULT_LOCALE_TAG,
                        onPartial = { partial -> liveAsrPartial = partial },
                        onRmsChanged = { rms -> liveAsrRms = rms },
                        onFallbackToRawAudio = { followUp ->
                            isAsrListening = false
                            liveAsrPartial = ""
                            liveAsrRms = 0f
                            startMultimodalAudioFallback(isFollowUp = followUp)
                        },
                    )
                } finally {
                    isAsrListening = false
                    liveAsrRms = 0f
                }
            }
    }

    fun triggerPhotoShutter() {
        if (isStreaming || isCapturingPhoto) return
        core.playSoundEffect(SoundCue.TAP)
        WordwayAndroidHaptics.performTap(view, hapticsEnabled)
        scope.launch {
            flowCoordinator.triggerPhotoShutter()
        }
    }

    fun returnToLiveCamera() {
        cancelActiveVoiceCapture()
        val shouldCleanTempMedia = askState.savedCardIdsByTerm.isEmpty()
        val staleRaw = askState.rawPhotoUri
        val staleCropped = askState.croppedPhotoUri
        val staleSticker = askState.stickerPhotoUri
        flowCoordinator.returnToLiveCamera()
        onSelectPhotoUri(null)
        useLiveViewfinder = true
        textIncludePhoto = true
        showFollowUpComposer = false
        followUpText = ""
        if (shouldCleanTempMedia) {
            scope.launch(Dispatchers.IO) {
                photoCompressor.deleteUnreferencedPhoto(staleRaw)
                photoCompressor.deleteUnreferencedPhoto(staleCropped)
                stickerProcessor.deleteUnreferencedSticker(staleSticker)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.CameraDark)) {
        // 1. Live CameraX preview OR Frozen captured/gallery photo background
        val frozenBitmap = frozenFrameBitmap
        val showFrozenStage = showResultOverlay || (!useLiveViewfinder && frozenBitmap != null)
        if (!showFrozenStage && cameraAvailability == CameraAvailabilityState.LIVE_READY) {
            WordwayLiveCameraPreview(
                controller = cameraController,
                useFrontCamera = useFrontCamera,
                onAvailabilityChanged = { next -> cameraAvailability = next },
                modifier = Modifier.fillMaxSize(),
            )
        } else if (frozenBitmap != null) {
            Image(
                bitmap = frozenBitmap,
                contentDescription = "Khung hình đang hỏi",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            StudioCameraFallbackBackdrop(
                cameraAvailability = cameraAvailability,
                onRequestCameraPermission = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
                onPickGalleryPhoto = { onPickGalleryPhoto() },
            )
        }

        // Soft dark gradient scrims for crisp readability over live/frozen camera frames
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(170.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent),
                        ),
                    ),
        )
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(if (showResultOverlay) 480.dp else 320.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.88f)),
                        ),
                    ),
        )

        // Subtle shutter flash
        AnimatedVisibility(
            visible = flashActive,
            enter = fadeIn(tween(40)),
            exit = fadeOut(tween(160)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.75f)))
        }

        // 2. Center Viewfinder Reticle OR Offline Model Setup Card (NEVER occluding Camera permission CTA!)
        val needsOfflineCoreSetup =
            learnerState.processingMode == ProcessingMode.OFFLINE && !askState.isOfflineCoreReady
        val showOfflineSetupCard =
            AskInputFlowPolicy.shouldShowOfflineSetupCard(
                hasCameraPermission = hasCameraPermission,
                needsOfflineCoreSetup = needsOfflineCoreSetup,
                showResultOverlay = showResultOverlay,
                inputStyle = inputStyle,
            )

        if (!showResultOverlay) {
            if (showOfflineSetupCard) {
                FirstRunOfflineModelOnboardingCard(
                    core = core,
                    isCloudConfigured = isCloudConfigured,
                    onOpenSettings = onOpenSettings,
                    onShowError = onShowError,
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 90.dp),
                )
            } else if (hasCameraPermission) {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(bottom = 96.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    val guidanceText =
                        when {
                            activeScenario != null -> "Tình huống: ${activeScenario.titleVi}"
                            hasAnchoredPhoto && inputStyle == AskInputStyle.VOICE ->
                                "Đã ghim ảnh · Bấm micro để hỏi về ảnh này"
                            inputStyle == AskInputStyle.PHOTO ->
                                "Đưa đồ vật vào giữa khung hình rồi bấm Chụp"
                            inputStyle == AskInputStyle.TEXT ->
                                "Đưa đồ vật vào khung hình rồi nhập câu hỏi bên dưới"
                            else ->
                                "Đưa đồ vật vào khung hình — khung hình sẽ được ghim ngay khi bạn nói"
                        }
                    Box(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(WordwayColors.CameraGlass)
                                .border(1.dp, WordwayColors.CameraGlassStroke, RoundedCornerShape(20.dp))
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        WordwayText(
                            text = guidanceText,
                            style = WordwayDesign.typography.labelChip,
                            color = WordwayColors.InkOnDark,
                            textAlign = TextAlign.Center,
                        )
                    }

                    if (!hasAnchoredPhoto) {
                        Box(modifier = Modifier.size(204.dp)) {
                            ViewfinderReticleCanvas(
                                accentColor =
                                    if (isListening) WordwayColors.BrandTangerine else Color.White.copy(alpha = 0.86f),
                            )
                        }
                    }
                }
            }
        }

        // 3. Top Header Bar (ProcessingMode | 1-tap Persona Pill | Track · Level | Return-to-Camera when anchored)
        PointAndSpeakTopBar(
            learnerState = learnerState,
            queuedAskCount = askState.queuedAskCount,
            activeScenario = activeScenario,
            showReturnToCameraChip = (hasAnchoredPhoto || !useLiveViewfinder) && !showResultOverlay,
            canEditAnchoredCrop = askState.rawPhotoUri != null && !showResultOverlay,
            onOpenPersonaPicker = { showPersonaSheet = true },
            onOpenSettings = onOpenSettings,
            onReturnToLiveCamera = { returnToLiveCamera() },
            onEditAnchoredCrop = { showCropSheet = true },
            onDrainQueued = {
                scope.launch {
                    when (val res = askSession.drainQueuedAsks()) {
                        is DrainQueuedAsksOutcome.Drained -> Unit
                        is DrainQueuedAsksOutcome.Failed -> askSession.setStatusNotice(res.messageVi)
                    }
                }
            },
            onExitScenario = { askSession.endScenario() },
            modifier = Modifier.align(Alignment.TopCenter),
        )

        // 4. Bottom Stage: Result Overlay OR 3-Style Camera Input Dock (`Chụp` · `Nói` · `Nhập`)
        if (showResultOverlay) {
            PointAndSpeakResultOverlay(
                targetLang = targetLanguage.languageCode,
                targetLanguageName = targetLanguageName,
                persona = learnerState.learner.persona,
                isStreaming = isStreaming,
                isThinkingBeforeCard = askState.isThinkingBeforeCard,
                isListeningFollowUp = isListening,
                liveTranscript = liveAsrPartial,
                liveWaveformLevel = liveWaveformLevel,
                askedQuestion = askState.askedQuestion,
                detectedObject = askState.detectedObject,
                segments = askState.segments,
                completedResponse = askState.completedResponse,
                candidates = askState.candidates,
                selectedCandidateIndex = askState.selectedCandidateIndex,
                savedCardIdsByTerm = askState.savedCardIdsByTerm,
                circularObjectBitmap = circularObjectBitmap,
                stickerPreviewBitmap = stickerPreviewBitmap,
                isStickerCardVisual = isActiveCardSticker,
                canEditCrop = askState.rawPhotoUri != null,
                statusNotice = askState.statusNoticeVi,
                runtimeFallbackNotice = askState.runtimeFallbackNoticeVi,
                hasTtsWarning = askState.ttsState.warnings.isNotEmpty(),
                showFollowUpComposer = showFollowUpComposer,
                followUpText = followUpText,
                onFollowUpTextChange = { followUpText = it },
                onToggleFollowUpComposer = { showFollowUpComposer = !showFollowUpComposer },
                onSubmitFollowUpText = {
                    val prompt = followUpText.trim()
                    if (prompt.isNotEmpty()) {
                        followUpText = ""
                        showFollowUpComposer = false
                        scope.launch {
                            flowCoordinator.submitTextAsk(
                                questionText = prompt,
                                includePhoto = activeScenario == null,
                                isFollowUp = true,
                            )
                        }
                    }
                },
                onResubmitEditedQuestion = { edited ->
                    core.playSoundEffect(SoundCue.TAP)
                    WordwayAndroidHaptics.performTap(view, hapticsEnabled)
                    flowCoordinator.resubmitEditedVoiceQuestion(edited)
                },
                onSelectCandidateIndex = { askSession.selectCandidate(it) },
                onEditCrop = { showCropSheet = true },
                onDismissRuntimeFallback = { askSession.dismissRuntimeFallbackNotice() },
                onDismissTtsWarning = { askSession.clearTtsWarnings() },
                onReplay = { _, slow -> askSession.replayResponse(slow = slow) },
                onSpeakWord = { text, lang -> askSession.speakText(text, lang, slow = false) },
                onStopTts = { askSession.stopTts() },
                onSaveCandidate = { candidate ->
                    askSession.saveCandidate(candidate = candidate)
                },
                onAskFollowUpVoice = { triggerVoiceCapture(isFollowUp = true) },
                onReturnToLiveCamera = { returnToLiveCamera() },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        } else {
            ThreeStyleCameraDock(
                inputStyle = inputStyle,
                isListening = isListening,
                isCapturing = isCapturingPhoto,
                liveTranscript = liveAsrPartial,
                liveWaveformLevel = liveWaveformLevel,
                handsFreeEnabled = learnerState.learner.handsFree,
                hasActiveScenario = activeScenario != null,
                hasAnchoredPhoto = hasAnchoredPhoto,
                anchoredPhotoUri = activeDisplayPhotoUri,
                textQuestion = inlineQuestionText,
                textIncludePhoto = textIncludePhoto,
                targetLanguageName = targetLanguageName,
                statusNotice = askState.statusNoticeVi,
                bottomClearanceDp = if (hideBottomBar) 12.dp else 76.dp,
                isFrontCamera = useFrontCamera,
                onSelectStyle = { nextStyle ->
                    if (nextStyle != inputStyle) {
                        cancelActiveVoiceCapture()
                        core.playSoundEffect(SoundCue.TAP)
                        WordwayAndroidHaptics.performTap(view, hapticsEnabled)
                        flowCoordinator.selectStyle(nextStyle)
                    }
                },
                onCancelListening = { cancelActiveVoiceCapture() },
                onTapPhotoShutter = { triggerPhotoShutter() },
                onTapVoiceMic = { triggerVoiceCapture(isFollowUp = false) },
                onOpenGallery = { onPickGalleryPhoto() },
                onFlipCamera = {
                    core.playSoundEffect(SoundCue.TAP)
                    WordwayAndroidHaptics.performTap(view, hapticsEnabled)
                    useFrontCamera = !useFrontCamera
                    useLiveViewfinder = true
                },
                onTextQuestionChange = { inlineQuestionText = it },
                onDetachTextPhoto = {
                    core.playSoundEffect(SoundCue.TAP)
                    WordwayAndroidHaptics.performTap(view, hapticsEnabled)
                    flowCoordinator.detachTextPhoto()
                    onSelectPhotoUri(null)
                    useLiveViewfinder = true
                    textIncludePhoto = false
                },
                onReattachLivePhoto = {
                    core.playSoundEffect(SoundCue.TAP)
                    WordwayAndroidHaptics.performTap(view, hapticsEnabled)
                    textIncludePhoto = true
                },
                onSubmitTextAsk = {
                    val prompt = inlineQuestionText.trim()
                    if (prompt.isNotEmpty() && !isStreaming && !isCapturingPhoto) {
                        core.playSoundEffect(SoundCue.TAP)
                        WordwayAndroidHaptics.performTap(view, hapticsEnabled)
                        inlineQuestionText = ""
                        scope.launch {
                            flowCoordinator.submitTextAsk(
                                questionText = prompt,
                                includePhoto = textIncludePhoto,
                                isFollowUp = false,
                            )
                        }
                    }
                },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        WordwayCelebrationBurst(triggerKey = askState.saveBurstNonce)
    }

    // Persona Picker Bottom Sheet
    if (showPersonaSheet) {
        val personaBadgePose =
            when (learnerState.learner.persona) {
                Persona.BUDDY -> WordwayMascotPose.FRIENDS
                Persona.COACH -> WordwayMascotPose.BOOK
                Persona.TRAVELER -> WordwayMascotPose.EXPLORE
            }
        WordwayBottomSheet(
            title = "Phong cách gia sư",
            subtitle = "Chọn giọng điệu giải thích cho mọi lộ trình học",
            onDismissRequest = { showPersonaSheet = false },
            badgePose = personaBadgePose,
            headerTint = WordwayColors.HeroPeachBg,
        ) {
            Persona.entries.forEach { option ->
                val selected = learnerState.learner.persona == option
                val bg = if (selected) WordwayColors.HeroPeachBg else WordwayColors.CanvasCream
                val border = if (selected) WordwayColors.ActionOrangePrimary else WordwayColors.BorderCrisp
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(bg)
                            .border(if (selected) 2.dp else 1.5.dp, border, RoundedCornerShape(18.dp))
                            .clickable {
                                core.learner.setPersona(option)
                                showPersonaSheet = false
                            }.padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(
                                    if (selected) WordwayColors.ActionOrangePrimary else WordwayColors.SurfaceElevated,
                                ),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayIcon(
                            glyph = if (selected) WordwayIconGlyph.CHECK else WordwayIconGlyph.SCENARIOS,
                            tint = if (selected) WordwayColors.InkOnDark else WordwayColors.ActionOrangePrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        WordwayText(
                            text = option.displayNameVi,
                            style = WordwayDesign.typography.titleSmall,
                            color = WordwayColors.InkPrimary,
                        )
                        WordwayText(
                            text = option.descriptionVi,
                            style = WordwayDesign.typography.bodySmall,
                            color = WordwayColors.InkSecondary,
                        )
                    }
                }
            }
        }
    }

    // Interactive MagicTouch Sticker & Object Crop Sheet
    val rawUriForCrop = askState.rawPhotoUri
    if (showCropSheet && rawUriForCrop != null) {
        WordwayPhotoCropSheet(
            sourcePhotoUri = rawUriForCrop,
            photoCompressor = photoCompressor,
            batterySaver = learnerState.learner.batterySaver,
            initialCrop = activeCropRect,
            stickerProcessor = stickerProcessor,
            onDismiss = { showCropSheet = false },
            onCropApplied = { croppedUri, appliedRect ->
                val previousCropped = askState.croppedPhotoUri
                val isUnsaved = askState.savedCardIdsByTerm.isEmpty()
                showCropSheet = false
                activeCropRect = appliedRect
                askSession.applyManualCrop(croppedUri)
                if (isUnsaved && previousCropped != null && previousCropped != croppedUri) {
                    scope.launch(Dispatchers.IO) {
                        photoCompressor.deleteUnreferencedPhoto(previousCropped)
                    }
                }
            },
            onStickerApplied = { stickerUri, appliedRect ->
                val previousSticker = askState.stickerPhotoUri
                val isUnsaved = askState.savedCardIdsByTerm.isEmpty()
                showCropSheet = false
                activeCropRect = appliedRect
                askSession.applyManualSticker(stickerUri)
                if (isUnsaved && previousSticker != null && previousSticker != stickerUri) {
                    scope.launch(Dispatchers.IO) {
                        stickerProcessor.deleteUnreferencedSticker(previousSticker)
                    }
                }
            },
        )
    }

    // Duplicate Sense Confirmation Dialog
    askState.pendingDuplicate?.let { dup ->
        WordwayDialog(
            title = "Từ '${dup.existingTerm}' đã có trong Bộ thẻ",
            onDismissRequest = { askSession.dismissPendingDuplicate() },
            confirmText = "Tạo thẻ nghĩa mới",
            confirmTone = WordwayButtonTone.BURNT_ORANGE,
            onConfirm = { askSession.resolvePendingDuplicate(createSeparateSense = true) },
            dismissText = "Gộp vào thẻ cũ",
            onDismissAction = { askSession.resolvePendingDuplicate(createSeparateSense = false) },
            badgePose = WordwayMascotPose.CARDS,
            headerTint = WordwayColors.HeroPeachBg,
        ) {
            WordwayText(
                text =
                    "Thẻ hiện có mang nghĩa '${dup.existingSense}'. Bạn muốn tạo thẻ riêng cho nghĩa " +
                        "'${dup.candidate.sense}' hay thêm ảnh vào thẻ cũ?",
                style = WordwayDesign.typography.bodyMedium,
                color = WordwayColors.InkSecondary,
            )
        }
    }
}

@Composable
private fun PointAndSpeakTopBar(
    learnerState: LearnerSlice,
    queuedAskCount: Int,
    activeScenario: CuratedScenario?,
    showReturnToCameraChip: Boolean,
    canEditAnchoredCrop: Boolean,
    onOpenPersonaPicker: () -> Unit,
    onOpenSettings: () -> Unit,
    onReturnToLiveCamera: () -> Unit,
    onEditAnchoredCrop: () -> Unit,
    onDrainQueued: () -> Unit,
    onExitScenario: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val isOffline = learnerState.processingMode == ProcessingMode.OFFLINE
            Row(
                modifier =
                    Modifier
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(WordwayColors.CameraGlass)
                        .border(1.dp, WordwayColors.CameraGlassStroke, RoundedCornerShape(18.dp))
                        .clickable(onClick = onOpenSettings)
                        .padding(horizontal = 11.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (isOffline) WordwayColors.MeadowMid else WordwayColors.BrandTangerine),
                )
                WordwayText(
                    text = if (isOffline) "Ngoại tuyến" else "Đám mây",
                    style = WordwayDesign.typography.labelChip,
                    color = WordwayColors.InkOnDark,
                )
            }

            Row(
                modifier =
                    Modifier
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(WordwayColors.ActionOrangePrimary.copy(alpha = 0.88f))
                        .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                        .clickable(onClick = onOpenPersonaPicker)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayText(
                    text = learnerState.learner.persona.displayNameVi,
                    style = WordwayDesign.typography.labelChip,
                    color = WordwayColors.InkOnDark,
                )
                WordwayIcon(
                    glyph = WordwayIconGlyph.CHEVRON_DOWN,
                    tint = WordwayColors.InkOnDark,
                    modifier = Modifier.size(13.dp),
                )
            }

            val trackLabel =
                learnerState.activeTrack?.let { "${it.targetLanguage.isoCode.uppercase()} · ${it.level.name}" }
                    ?: "EN · A2"
            Row(
                modifier =
                    Modifier
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(WordwayColors.CameraGlass)
                        .border(1.dp, WordwayColors.CameraGlassStroke, RoundedCornerShape(18.dp))
                        .clickable(onClick = onOpenSettings)
                        .padding(horizontal = 11.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayText(
                    text = trackLabel,
                    style = WordwayDesign.typography.labelChip,
                    color = WordwayColors.InkOnDark,
                )
            }
        }

        if (showReturnToCameraChip || queuedAskCount > 0 || activeScenario != null || learnerState.learner.handsFree) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showReturnToCameraChip) {
                    WordwayTonalChip(
                        text = "Quay lại camera",
                        icon = WordwayIconGlyph.CAMERA,
                        selected = true,
                        onClick = onReturnToLiveCamera,
                    )
                }
                if (canEditAnchoredCrop) {
                    WordwayTonalChip(
                        text = "Cắt lại vật thể",
                        icon = WordwayIconGlyph.EDIT,
                        selected = false,
                        onClick = onEditAnchoredCrop,
                    )
                }
                if (learnerState.learner.handsFree) {
                    WordwayPillTag(
                        text = "Rảnh tay bật",
                        background = WordwayColors.ActionGreenSoft,
                        contentColor = WordwayColors.PamGoodInk,
                    )
                }
                if (queuedAskCount > 0) {
                    WordwayTonalChip(
                        text = "Gửi $queuedAskCount câu đang chờ",
                        selected = true,
                        onClick = onDrainQueued,
                    )
                }
                if (activeScenario != null) {
                    WordwayTonalChip(
                        text = "Thoát '${activeScenario.titleVi}'",
                        selected = true,
                        icon = WordwayIconGlyph.CLOSE,
                        onClick = onExitScenario,
                    )
                }
            }
        }
    }
}

@Composable
private fun ThreeStyleCameraDock(
    inputStyle: AskInputStyle,
    isListening: Boolean,
    isCapturing: Boolean,
    liveTranscript: String,
    liveWaveformLevel: Float,
    handsFreeEnabled: Boolean,
    hasActiveScenario: Boolean,
    hasAnchoredPhoto: Boolean,
    anchoredPhotoUri: String?,
    textQuestion: String,
    textIncludePhoto: Boolean,
    targetLanguageName: String,
    statusNotice: String?,
    bottomClearanceDp: androidx.compose.ui.unit.Dp,
    isFrontCamera: Boolean,
    onSelectStyle: (AskInputStyle) -> Unit,
    onCancelListening: () -> Unit,
    onTapPhotoShutter: () -> Unit,
    onTapVoiceMic: () -> Unit,
    onOpenGallery: () -> Unit,
    onFlipCamera: () -> Unit,
    onTextQuestionChange: (String) -> Unit,
    onDetachTextPhoto: () -> Unit,
    onReattachLivePhoto: () -> Unit,
    onSubmitTextAsk: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(start = 16.dp, end = 16.dp, bottom = bottomClearanceDp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        statusNotice?.let { msg ->
            Box(
                modifier =
                    Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(WordwayColors.CameraGlass)
                        .border(1.dp, WordwayColors.CameraGlassStroke, RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                WordwayText(
                    text = msg,
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkOnDark,
                    textAlign = TextAlign.Center,
                )
            }
        }

        // Live ASR transcript & voice level bar while listening in VOICE style
        if (isListening) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WordwayText(
                    text = liveTranscript.ifBlank { "Đang nghe câu hỏi của bạn..." },
                    style = WordwayDesign.typography.titleMedium,
                    color = WordwayColors.InkOnDark,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(28.dp))
                            .background(WordwayColors.CameraGlass)
                            .border(1.5.dp, WordwayColors.BrandTangerine, RoundedCornerShape(28.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(WordwayColors.DangerPrimary)
                                .semantics { contentDescription = "Hủy nghe giọng nói" }
                                .clickable(onClick = onCancelListening),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.CLOSE,
                            tint = WordwayColors.InkOnDark,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    LiveVoiceWaveformBar(
                        amplitude = liveWaveformLevel,
                        modifier = Modifier.weight(1f).height(34.dp),
                    )
                    Box(
                        modifier =
                            Modifier
                                .heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(WordwayColors.ActionGreenPrimary)
                                .clickable(onClick = onTapVoiceMic)
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayText(
                            text = "Xong",
                            style = WordwayDesign.typography.labelChip,
                            color = WordwayColors.InkOnDark,
                        )
                    }
                }
            }
        }

        // Compact 3-Style Pill Selector: `Chụp` · `Nói` · `Nhập` (Kiểu hỏi)
        AskInputStylePillBar(
            selectedStyle = inputStyle,
            onSelectStyle = onSelectStyle,
        )

        // Fixed-height action stage keeps the 3-style pill bar anchored at the exact same Y
        // across Chụp, Nói, and Nhập (zero 88dp jump).
        Box(
            modifier = Modifier.fillMaxWidth().heightIn(min = 128.dp),
            contentAlignment = Alignment.Center,
        ) {
            when (inputStyle) {
                AskInputStyle.PHOTO -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CameraDockRoundAction(
                            glyph = WordwayIconGlyph.PHOTO,
                            label = "Thư viện",
                            highlighted = hasAnchoredPhoto,
                            onClick = onOpenGallery,
                            modifier = Modifier.weight(1f),
                        )

                        // Center Hero: Crisp double-ring Photo Shutter button
                        Column(
                            modifier = Modifier.weight(1.4f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(78.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.22f))
                                        .border(3.dp, Color.White, CircleShape)
                                        .padding(6.dp)
                                        .semantics { contentDescription = "Chụp ảnh hỏi từ ngay" }
                                        .clickable(enabled = !isCapturing, onClick = onTapPhotoShutter),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxSize()
                                            .clip(CircleShape)
                                            .background(WordwayColors.BrandTangerine),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WordwayIcon(
                                        glyph = WordwayIconGlyph.CAMERA,
                                        tint = WordwayColors.InkPrimary,
                                        modifier = Modifier.size(30.dp),
                                    )
                                }
                            }
                            WordwayText(
                                text = if (isCapturing) "Đang chụp..." else "Chụp ngay",
                                style = WordwayDesign.typography.labelNav,
                                color = WordwayColors.InkOnDark,
                            )
                        }

                        CameraDockRoundAction(
                            glyph = WordwayIconGlyph.REFRESH,
                            label = "Đổi camera",
                            highlighted = isFrontCamera,
                            onClick = onFlipCamera,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                AskInputStyle.VOICE -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CameraDockRoundAction(
                            glyph = WordwayIconGlyph.PHOTO,
                            label = "Thư viện",
                            highlighted = hasAnchoredPhoto,
                            onClick = onOpenGallery,
                            modifier = Modifier.weight(1f),
                        )

                        // Center Hero: Voice Mic button (captures frame BEFORE ASR starts!)
                        Column(
                            modifier = Modifier.weight(1.4f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(78.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (isListening) {
                                                WordwayColors.ActionGreenPrimary
                                            } else {
                                                WordwayColors.ActionOrangePrimary
                                            },
                                        ).border(3.dp, Color.White, CircleShape)
                                        .semantics {
                                            contentDescription =
                                                if (isListening) "Dừng nghe câu hỏi" else "Chạm để nói câu hỏi"
                                        }.clickable(enabled = !isCapturing, onClick = onTapVoiceMic),
                                contentAlignment = Alignment.Center,
                            ) {
                                WordwayIcon(
                                    glyph = WordwayIconGlyph.MIC,
                                    tint = WordwayColors.InkOnDark,
                                    modifier = Modifier.size(32.dp),
                                )
                            }
                            WordwayText(
                                text =
                                    when {
                                        isListening -> "Đang nghe..."
                                        handsFreeEnabled -> "Nói (Rảnh tay)"
                                        else -> "Chạm để nói"
                                    },
                                style = WordwayDesign.typography.labelNav,
                                color = WordwayColors.InkOnDark,
                            )
                        }

                        CameraDockRoundAction(
                            glyph = WordwayIconGlyph.REFRESH,
                            label = "Đổi camera",
                            highlighted = isFrontCamera,
                            onClick = onFlipCamera,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                AskInputStyle.TEXT -> {
                    CompactInlineTextComposer(
                        text = textQuestion,
                        onTextChange = onTextQuestionChange,
                        includePhoto = textIncludePhoto && !hasActiveScenario,
                        hasActiveScenario = hasActiveScenario,
                        anchoredPhotoUri = anchoredPhotoUri,
                        targetLanguageName = targetLanguageName,
                        isSending = isCapturing,
                        onPickGallery = onOpenGallery,
                        onDetachPhoto = onDetachTextPhoto,
                        onReattachPhoto = onReattachLivePhoto,
                        onSubmit = onSubmitTextAsk,
                    )
                }
            }
        }
    }
}

@Composable
private fun AskInputStylePillBar(
    selectedStyle: AskInputStyle,
    onSelectStyle: (AskInputStyle) -> Unit,
) {
    val outerShape = RoundedCornerShape(999.dp)
    Row(
        modifier =
            Modifier
                .clip(outerShape)
                .background(WordwayColors.CameraGlass)
                .border(1.2.dp, WordwayColors.CameraGlassStroke, outerShape)
                .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AskInputStyle.entries.forEach { style ->
            val selected = style == selectedStyle
            val glyph =
                when (style) {
                    AskInputStyle.PHOTO -> WordwayIconGlyph.CAMERA
                    AskInputStyle.VOICE -> WordwayIconGlyph.MIC
                    AskInputStyle.TEXT -> WordwayIconGlyph.KEYBOARD
                }
            val pillShape = RoundedCornerShape(999.dp)
            Row(
                modifier =
                    Modifier
                        .heightIn(min = 44.dp)
                        .clip(pillShape)
                        .background(if (selected) WordwayColors.BrandTangerine else Color.Transparent)
                        .semantics { contentDescription = "Kiểu hỏi: ${style.labelVi}" }
                        .clickable { onSelectStyle(style) }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayIcon(
                    glyph = glyph,
                    tint = if (selected) WordwayColors.InkPrimary else WordwayColors.InkOnDark,
                    modifier = Modifier.size(16.dp),
                )
                WordwayText(
                    text = style.labelVi,
                    style = WordwayDesign.typography.labelChip,
                    fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                    color = if (selected) WordwayColors.InkPrimary else WordwayColors.InkOnDark,
                )
            }
        }
    }
}

@Composable
private fun CompactInlineTextComposer(
    text: String,
    onTextChange: (String) -> Unit,
    includePhoto: Boolean,
    hasActiveScenario: Boolean,
    anchoredPhotoUri: String?,
    targetLanguageName: String,
    isSending: Boolean,
    onPickGallery: () -> Unit,
    onDetachPhoto: () -> Unit,
    onReattachPhoto: () -> Unit,
    onSubmit: () -> Unit,
) {
    val cardShape = RoundedCornerShape(24.dp)
    val darkGlassSurface = Color(0xD91A1512)
    val darkGlassBorder = Color.White.copy(alpha = 0.16f)
    val darkFieldSurface = Color.White.copy(alpha = 0.08f)
    val warmCreamInk = Color(0xFFFBF8F3)
    val mutedCreamInk = Color(0xB3FBF8F3)

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(darkGlassSurface)
                .border(1.dp, darkGlassBorder, cardShape)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!hasActiveScenario) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (includePhoto) {
                    Box(modifier = Modifier.size(48.dp)) {
                        if (!anchoredPhotoUri.isNullOrBlank()) {
                            WordwayPhotoVisual(
                                photoUri = anchoredPhotoUri,
                                label = "Ảnh đính kèm",
                                cornerRadius = 12.dp,
                                containerColor = Color(0xFF28211C),
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color.White.copy(alpha = 0.10f))
                                        .border(
                                            width = 1.dp,
                                            color = WordwayColors.BrandTangerine.copy(alpha = 0.7f),
                                            shape = RoundedCornerShape(12.dp),
                                        ),
                                contentAlignment = Alignment.Center,
                            ) {
                                WordwayIcon(
                                    glyph = WordwayIconGlyph.CAMERA,
                                    tint = WordwayColors.BrandTangerine,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        Box(
                            modifier =
                                Modifier
                                    .size(20.dp)
                                    .align(Alignment.TopEnd)
                                    .offset(x = 4.dp, y = (-4).dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF2B231E))
                                    .border(1.dp, Color.White.copy(alpha = 0.45f), CircleShape)
                                    .semantics { contentDescription = "Gỡ ảnh đính kèm" }
                                    .clickable(onClick = onDetachPhoto),
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayIcon(
                                glyph = WordwayIconGlyph.CLOSE,
                                tint = warmCreamInk,
                                modifier = Modifier.size(10.dp),
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        WordwayText(
                            text = if (!anchoredPhotoUri.isNullOrBlank()) "Đã đính kèm ảnh" else "Khung hình trực tiếp",
                            style = WordwayDesign.typography.labelChip,
                            fontWeight = FontWeight.Bold,
                            color = warmCreamInk,
                        )
                        WordwayText(
                            text =
                                if (!anchoredPhotoUri.isNullOrBlank()) {
                                    "Bấm × để hỏi thuần chữ"
                                } else {
                                    "Tự chụp khung hình khi bấm Gửi"
                                },
                            style = WordwayDesign.typography.labelNav,
                            color = mutedCreamInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    Row(
                        modifier =
                            Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(darkFieldSurface)
                                .border(1.dp, darkGlassBorder, RoundedCornerShape(999.dp))
                                .clickable(onClick = onReattachPhoto)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.CAMERA,
                            tint = WordwayColors.BrandTangerine,
                            modifier = Modifier.size(16.dp),
                        )
                        WordwayText(
                            text = "Kèm ảnh camera",
                            style = WordwayDesign.typography.labelChip,
                            color = warmCreamInk,
                            maxLines = 1,
                        )
                    }
                }

                Box(
                    modifier =
                        Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(darkFieldSurface)
                            .border(1.dp, darkGlassBorder, CircleShape)
                            .semantics { contentDescription = "Chọn ảnh từ thư viện" }
                            .clickable(onClick = onPickGallery),
                    contentAlignment = Alignment.Center,
                ) {
                    WordwayIcon(
                        glyph = WordwayIconGlyph.PHOTO,
                        tint = warmCreamInk,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(darkFieldSurface)
                        .border(1.dp, darkGlassBorder, RoundedCornerShape(18.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (text.isEmpty()) {
                    WordwayText(
                        text = "Hỏi về vật này bằng $targetLanguageName...",
                        style = WordwayDesign.typography.bodyMedium,
                        color = mutedCreamInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = text,
                    onValueChange = onTextChange,
                    singleLine = true,
                    textStyle = WordwayDesign.typography.bodyMedium.copy(color = warmCreamInk),
                    cursorBrush = SolidColor(WordwayColors.BrandTangerine),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            val canSend = text.isNotBlank() && !isSending
            Box(
                modifier =
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(
                            if (canSend) WordwayColors.ActionOrangePrimary else Color.White.copy(alpha = 0.14f),
                        ).semantics { contentDescription = "Gửi câu hỏi" }
                        .clickable(enabled = canSend, onClick = onSubmit),
                contentAlignment = Alignment.Center,
            ) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.FORWARD,
                    tint = if (canSend) WordwayColors.InkOnDark else mutedCreamInk,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun CameraDockRoundAction(
    glyph: WordwayIconGlyph,
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(
                        if (highlighted) WordwayColors.BrandTangerine else WordwayColors.CameraGlass,
                    ).border(1.5.dp, WordwayColors.CameraGlassStroke, CircleShape)
                    .semantics { contentDescription = label }
                    .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            WordwayIcon(
                glyph = glyph,
                tint = if (highlighted) WordwayColors.InkPrimary else WordwayColors.InkOnDark,
                modifier = Modifier.size(21.dp),
            )
        }
        WordwayText(
            text = label,
            style = WordwayDesign.typography.labelNav,
            color = WordwayColors.InkOnDark.copy(alpha = 0.9f),
        )
    }
}

@Composable
private fun PointAndSpeakResultOverlay(
    targetLang: LanguageCode,
    targetLanguageName: String,
    persona: Persona,
    isStreaming: Boolean,
    isThinkingBeforeCard: Boolean,
    isListeningFollowUp: Boolean,
    liveTranscript: String,
    liveWaveformLevel: Float,
    askedQuestion: String?,
    detectedObject: DetectedObjectPreview?,
    segments: List<ResponseSegment>,
    completedResponse: Response?,
    candidates: List<CardCandidate>,
    selectedCandidateIndex: Int,
    savedCardIdsByTerm: Map<String, String>,
    circularObjectBitmap: ImageBitmap?,
    stickerPreviewBitmap: ImageBitmap?,
    isStickerCardVisual: Boolean,
    canEditCrop: Boolean,
    statusNotice: String?,
    runtimeFallbackNotice: String?,
    hasTtsWarning: Boolean,
    showFollowUpComposer: Boolean,
    followUpText: String,
    onFollowUpTextChange: (String) -> Unit,
    onToggleFollowUpComposer: () -> Unit,
    onSubmitFollowUpText: () -> Unit,
    onResubmitEditedQuestion: (String) -> Unit,
    onSelectCandidateIndex: (Int) -> Unit,
    onEditCrop: () -> Unit,
    onDismissRuntimeFallback: () -> Unit,
    onDismissTtsWarning: () -> Unit,
    onReplay: (Response, Boolean) -> Unit,
    onSpeakWord: (String, LanguageCode) -> Unit,
    onStopTts: () -> Unit,
    onSaveCandidate: (CardCandidate) -> Unit,
    onAskFollowUpVoice: () -> Unit,
    onReturnToLiveCamera: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var editingAskedQuestion by remember(askedQuestion) { mutableStateOf(false) }
    var editedQuestionDraft by remember(askedQuestion) { mutableStateOf(askedQuestion.orEmpty()) }
    val activeCandidate =
        candidates.getOrNull(
            selectedCandidateIndex.coerceIn(0, (candidates.size - 1).coerceAtLeast(0)),
        )

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(start = 14.dp, end = 14.dp, bottom = 16.dp)
                .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1. Light Tactile Crisp bilingual response card + editable spoken question chip
        if (!isThinkingBeforeCard || segments.isNotEmpty()) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(WordwayColors.SurfaceElevated.copy(alpha = 0.97f))
                        .border(2.dp, WordwayColors.BorderCrisp, RoundedCornerShape(22.dp))
                        .padding(14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WordwayPillTag(
                                text = persona.displayNameVi,
                                background = WordwayColors.HeroPeachBg,
                                contentColor = WordwayColors.ActionOrangeInk,
                            )
                            WordwayPillTag(
                                text = "VI → ${targetLang.isoCode.uppercase()}",
                                background = WordwayColors.ActionGreenSoft,
                                contentColor = WordwayColors.PamGoodInk,
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            completedResponse?.let { resp ->
                                Box(
                                    modifier =
                                        Modifier
                                            .size(44.dp)
                                            .clip(CircleShape)
                                            .background(WordwayColors.ActionOrangePrimary)
                                            .semantics { contentDescription = "Nghe lại câu trả lời" }
                                            .clickable { onReplay(resp, false) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WordwayIcon(
                                        glyph = WordwayIconGlyph.SPEAKER,
                                        tint = WordwayColors.InkOnDark,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Box(
                                    modifier =
                                        Modifier
                                            .height(44.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(WordwayColors.SurfaceTonal)
                                            .border(1.dp, WordwayColors.BorderTonal, RoundedCornerShape(14.dp))
                                            .semantics { contentDescription = "Nghe chậm 0.75x" }
                                            .clickable { onReplay(resp, true) }
                                            .padding(horizontal = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WordwayText(
                                        text = "0.75x",
                                        style = WordwayDesign.typography.labelNav,
                                        color = WordwayColors.InkPrimary,
                                    )
                                }
                                Box(
                                    modifier =
                                        Modifier
                                            .size(44.dp)
                                            .clip(CircleShape)
                                            .background(WordwayColors.SurfaceTonal)
                                            .semantics { contentDescription = "Dừng đọc" }
                                            .clickable(onClick = onStopTts),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WordwayIcon(
                                        glyph = WordwayIconGlyph.CLOSE,
                                        tint = WordwayColors.InkSecondary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }

                    askedQuestion?.let { q ->
                        if (editingAskedQuestion) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier =
                                        Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(WordwayColors.CanvasCream)
                                            .border(
                                                1.5.dp,
                                                WordwayColors.ActionOrangePrimary,
                                                RoundedCornerShape(12.dp),
                                            ).padding(horizontal = 10.dp, vertical = 10.dp),
                                ) {
                                    BasicTextField(
                                        value = editedQuestionDraft,
                                        onValueChange = { editedQuestionDraft = it },
                                        singleLine = true,
                                        textStyle =
                                            WordwayDesign.typography.bodySmall.copy(
                                                color = WordwayColors.InkPrimary,
                                            ),
                                        cursorBrush = SolidColor(WordwayColors.ActionOrangePrimary),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                WordwayTonalChip(
                                    text = "Hỏi lại",
                                    selected = true,
                                    onClick = {
                                        val clean = editedQuestionDraft.trim()
                                        if (clean.isNotEmpty()) {
                                            editingAskedQuestion = false
                                            onResubmitEditedQuestion(clean)
                                        }
                                    },
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                WordwayText(
                                    text = "“$q”",
                                    style = WordwayDesign.typography.labelNav,
                                    color = WordwayColors.InkSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                WordwayPillTag(
                                    text = "Sửa câu hỏi",
                                    icon = WordwayIconGlyph.EDIT,
                                    background = WordwayColors.SurfaceTonal,
                                    contentColor = WordwayColors.ActionOrangeInk,
                                    onClick = {
                                        editedQuestionDraft = q
                                        editingAskedQuestion = true
                                    },
                                )
                            }
                        }
                    }

                    val inlineText =
                        buildAnnotatedString {
                            segments.forEachIndexed { idx, seg ->
                                if (idx > 0) append(" ")
                                if (seg.lang == targetLang) {
                                    withStyle(
                                        SpanStyle(
                                            color = WordwayColors.ActionOrangePrimary,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                    ) {
                                        append(seg.text)
                                    }
                                } else {
                                    withStyle(SpanStyle(color = WordwayColors.InkPrimary)) {
                                        append(seg.text)
                                    }
                                }
                            }
                            if (isStreaming) {
                                withStyle(
                                    SpanStyle(
                                        color = WordwayColors.ActionOrangePrimary,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                ) {
                                    append(" ▍")
                                }
                            }
                        }
                    BasicText(
                        text = inlineText,
                        style = WordwayDesign.typography.bodyLarge.copy(lineHeight = 23.sp),
                    )
                }
            }
        }

        if (runtimeFallbackNotice != null) {
            WordwayNoticeBanner(
                text = runtimeFallbackNotice,
                actionLabel = "Đóng",
                onAction = onDismissRuntimeFallback,
            )
        }
        if (hasTtsWarning) {
            WordwayNoticeBanner(
                text = "Đang dùng giọng đọc mặc định của thiết bị.",
                actionLabel = "Đóng",
                onAction = onDismissTtsWarning,
            )
        }
        if (statusNotice != null) {
            WordwayNoticeBanner(text = statusNotice)
        }

        if (isListeningFollowUp) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(WordwayColors.CameraGlass)
                        .border(1.5.dp, WordwayColors.BrandTangerine, RoundedCornerShape(22.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                LiveVoiceWaveformBar(amplitude = liveWaveformLevel, modifier = Modifier.width(84.dp).height(26.dp))
                WordwayText(
                    text = liveTranscript.ifBlank { "Đang nghe câu hỏi tiếp..." },
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkOnDark,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (isThinkingBeforeCard) {
            PointAndSpeakThinkingStage(
                detectedObject = detectedObject,
                stickerBitmap = stickerPreviewBitmap,
                onCancel = onReturnToLiveCamera,
            )
        }

        AnimatedVisibility(
            visible = !isThinkingBeforeCard,
            enter = fadeIn(tween(240)) + slideInVertically(tween(260)) { it / 5 },
            exit = fadeOut(tween(150)),
        ) {
            WordwayCard(
                cornerRadius = 26.dp,
                contentPadding = PaddingValues(16.dp),
                showBottomLip = true,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayText(
                        text =
                            if (candidates.size > 1) {
                                "Từ vựng tìm thấy (${selectedCandidateIndex + 1}/${candidates.size})"
                            } else {
                                "Từ vựng tìm thấy"
                            },
                        style = WordwayDesign.typography.titleMedium,
                        color = WordwayColors.InkPrimary,
                    )
                    Box(
                        modifier =
                            Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(WordwayColors.SurfaceTonal)
                                .semantics { contentDescription = "Quay lại camera" }
                                .clickable(onClick = onReturnToLiveCamera),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.CLOSE,
                            tint = WordwayColors.InkSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                if (candidates.size > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        candidates.forEachIndexed { idx, candidate ->
                            WordwayTonalChip(
                                text = candidate.term,
                                selected = idx == selectedCandidateIndex,
                                onClick = { onSelectCandidateIndex(idx) },
                            )
                        }
                    }
                }

                if (activeCandidate != null) {
                    val isSaved = activeCandidate.term in savedCardIdsByTerm
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(modifier = Modifier.size(78.dp)) {
                            if (circularObjectBitmap != null) {
                                if (isStickerCardVisual) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .fillMaxSize()
                                                .clip(RoundedCornerShape(20.dp))
                                                .background(WordwayColors.HeroPeachBg)
                                                .border(1.5.dp, WordwayColors.BorderTonal, RoundedCornerShape(20.dp))
                                                .padding(4.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Image(
                                            bitmap = circularObjectBitmap,
                                            contentDescription = activeCandidate.term,
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    }
                                } else {
                                    Image(
                                        bitmap = circularObjectBitmap,
                                        contentDescription = activeCandidate.term,
                                        contentScale = ContentScale.Crop,
                                        modifier =
                                            Modifier
                                                .fillMaxSize()
                                                .clip(CircleShape)
                                                .border(2.dp, WordwayColors.BorderCrisp, CircleShape),
                                    )
                                }
                            } else {
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxSize()
                                            .clip(CircleShape)
                                            .background(WordwayColors.HeroPeachBg)
                                            .border(2.dp, WordwayColors.BorderCrisp, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WordwayIcon(
                                        glyph = WordwayIconGlyph.PHOTO,
                                        tint = WordwayColors.ActionOrangePrimary,
                                        modifier = Modifier.size(28.dp),
                                    )
                                }
                            }
                            if (canEditCrop) {
                                Box(
                                    modifier =
                                        Modifier
                                            .size(44.dp)
                                            .align(Alignment.BottomEnd)
                                            .semantics {
                                                contentDescription = "Cắt lại vật thể hoặc tách nhãn dán"
                                            }.clickable(onClick = onEditCrop),
                                    contentAlignment = Alignment.BottomEnd,
                                ) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .size(28.dp)
                                                .clip(CircleShape)
                                                .background(WordwayColors.SurfaceElevated)
                                                .border(1.5.dp, WordwayColors.ActionOrangePrimary, CircleShape),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        WordwayIcon(
                                            glyph = WordwayIconGlyph.EDIT,
                                            tint = WordwayColors.ActionOrangePrimary,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                }
                            }
                        }

                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            WordwayText(
                                text = activeCandidate.term,
                                style = WordwayDesign.typography.headlineSmall,
                                color = WordwayColors.InkPrimary,
                            )
                            WordwayText(
                                text = formatSenseAndPhonetic(activeCandidate.sense, activeCandidate.phonetic),
                                style = WordwayDesign.typography.bodySmall,
                                color = WordwayColors.InkSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Box(
                            modifier =
                                Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(WordwayColors.HeroPeachBg)
                                    .border(1.5.dp, WordwayColors.BorderTonal, CircleShape)
                                    .semantics { contentDescription = "Nghe phát âm từ" }
                                    .clickable { onSpeakWord(activeCandidate.term, targetLang) },
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayIcon(
                                glyph = WordwayIconGlyph.SPEAKER,
                                tint = WordwayColors.ActionOrangePrimary,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }

                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(WordwayColors.CanvasCream)
                                .border(1.dp, WordwayColors.BorderTonal, RoundedCornerShape(14.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            WordwayText(
                                text = activeCandidate.example.target,
                                style = WordwayDesign.typography.titleSmall,
                                color = WordwayColors.InkPrimary,
                            )
                            WordwayText(
                                text = activeCandidate.example.native,
                                style = WordwayDesign.typography.bodySmall,
                                color = WordwayColors.InkSecondary,
                            )
                        }
                        Box(
                            modifier =
                                Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(WordwayColors.SurfaceElevated)
                                    .semantics { contentDescription = "Nghe câu ví dụ" }
                                    .clickable { onSpeakWord(activeCandidate.example.target, targetLang) },
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayIcon(
                                glyph = WordwayIconGlyph.SPEAKER,
                                tint = WordwayColors.ActionGreenPrimary,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }

                    WordwayPrimaryButton(
                        text = if (isSaved) "Đã lưu vào Bộ thẻ" else "Lưu vào Bộ thẻ",
                        icon = WordwayIconGlyph.CHECK,
                        tone = WordwayButtonTone.SUCCESS,
                        enabled = !isSaved,
                        compact = true,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onSaveCandidate(activeCandidate) },
                    )
                } else {
                    WordwayText(
                        text = "Chưa tách được từ vựng mới. Bạn có thể hỏi tiếp hoặc chụp gần vật thể hơn.",
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.InkSecondary,
                    )
                }

                // Inline follow-up keyboard bar when expanded
                if (showFollowUpComposer) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 44.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(WordwayColors.CanvasCream)
                                    .border(1.5.dp, WordwayColors.BorderInputRest, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (followUpText.isEmpty()) {
                                WordwayText(
                                    text = "Hỏi tiếp về $targetLanguageName...",
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.InkTertiary,
                                )
                            }
                            BasicTextField(
                                value = followUpText,
                                onValueChange = onFollowUpTextChange,
                                singleLine = true,
                                textStyle = WordwayDesign.typography.bodySmall.copy(color = WordwayColors.InkPrimary),
                                cursorBrush = SolidColor(WordwayColors.ActionOrangePrimary),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        WordwayTonalChip(
                            text = "Gửi",
                            selected = followUpText.isNotBlank(),
                            onClick = onSubmitFollowUpText,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayPrimaryButton(
                        text = if (isListeningFollowUp) "Đang nghe..." else "Hỏi tiếp",
                        icon = WordwayIconGlyph.MIC,
                        tone = WordwayButtonTone.TANGERINE,
                        compact = true,
                        enabled = !isStreaming,
                        modifier = Modifier.weight(1f),
                        onClick = onAskFollowUpVoice,
                    )
                    Box(
                        modifier =
                            Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (showFollowUpComposer) {
                                        WordwayColors.HeroPeachBg
                                    } else {
                                        WordwayColors.SurfaceTonal
                                    },
                                ).border(1.5.dp, WordwayColors.BorderCrisp, RoundedCornerShape(14.dp))
                                .semantics { contentDescription = "Hỏi tiếp bằng bàn phím" }
                                .clickable(enabled = !isStreaming, onClick = onToggleFollowUpComposer),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.KEYBOARD,
                            tint = WordwayColors.InkPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                // Always offer explicit "Quay lại camera" and "Cắt lại vật thể" actions on results!
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (canEditCrop) {
                        WordwaySecondaryButton(
                            text = "Cắt lại vật thể",
                            icon = WordwayIconGlyph.EDIT,
                            compact = true,
                            modifier = Modifier.weight(1f),
                            onClick = onEditCrop,
                        )
                    }
                    WordwaySecondaryButton(
                        text = "Quay lại camera",
                        icon = WordwayIconGlyph.CAMERA,
                        compact = true,
                        modifier = Modifier.weight(1f),
                        onClick = onReturnToLiveCamera,
                    )
                }
            }
        }
    }
}

@Composable
private fun PointAndSpeakThinkingStage(
    detectedObject: DetectedObjectPreview?,
    stickerBitmap: ImageBitmap?,
    onCancel: () -> Unit,
) {
    val infinite = rememberInfiniteTransition(label = "askThinking")
    val haloScale by infinite.animateFloat(
        initialValue = 0.94f,
        targetValue = 0.94f,
        animationSpec =
            infiniteRepeatable(
                animation =
                    keyframes {
                        durationMillis = 2400
                        0.94f at 0 using FastOutSlowInEasing
                        1.08f at 1200 using FastOutSlowInEasing
                        0.94f at 2400
                    },
            ),
        label = "thinkingHaloScale",
    )
    val stickerBobDp by infinite.animateFloat(
        initialValue = -5f,
        targetValue = -5f,
        animationSpec =
            infiniteRepeatable(
                animation =
                    keyframes {
                        durationMillis = 2700
                        -5f at 0 using FastOutSlowInEasing
                        5f at 1350 using FastOutSlowInEasing
                        -5f at 2700
                    },
            ),
        label = "stickerBob",
    )
    val dotPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec = infiniteRepeatable(animation = tween(900, easing = FastOutSlowInEasing)),
        label = "thinkingDots",
    )

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(26.dp))
                .background(WordwayColors.SurfaceElevated.copy(alpha = 0.96f))
                .border(1.8.dp, WordwayColors.BrandTangerine, RoundedCornerShape(26.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(72.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(64.dp)
                        .scale(haloScale)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                colors =
                                    listOf(
                                        WordwayColors.BrandTangerine.copy(alpha = 0.36f),
                                        WordwayColors.ActionGreenPrimary.copy(alpha = 0.14f),
                                        Color.Transparent,
                                    ),
                            ),
                        ),
            )
            if (stickerBitmap != null) {
                Image(
                    bitmap = stickerBitmap,
                    contentDescription = "Nhãn dán vật thể đang suy luận",
                    contentScale = ContentScale.Fit,
                    modifier =
                        Modifier
                            .size(66.dp)
                            .offset(y = stickerBobDp.dp),
                )
            } else {
                WordwayMascotView(
                    pose = WordwayMascotPose.THINKING,
                    height = 58.dp,
                    animated = true,
                    showShadow = false,
                    showSparkles = true,
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayText(
                    text =
                        if (detectedObject != null) {
                            "Đã nhận diện ${detectedObject.term}"
                        } else {
                            "Đang suy luận"
                        },
                    style = WordwayDesign.typography.titleMedium,
                    color = WordwayColors.InkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    repeat(3) { index ->
                        val distance = kotlin.math.abs(dotPhase - index)
                        val active = (1f - distance.coerceAtMost(1f)).coerceIn(0.25f, 1f)
                        Box(
                            modifier =
                                Modifier
                                    .size((6 + active * 2).dp)
                                    .offset(y = (-active * 3f).dp)
                                    .clip(CircleShape)
                                    .background(WordwayColors.BrandTangerine.copy(alpha = active)),
                        )
                    }
                }
            }
            WordwayText(
                text =
                    when {
                        detectedObject != null -> "Đang tạo thẻ từ vựng cho “${detectedObject.senseVi}”..."
                        stickerBitmap != null -> "Đã tách nhãn dán · Đang phân tích song ngữ..."
                        else -> "Đang tách vật thể thành nhãn dán và phân tích..."
                    },
                style = WordwayDesign.typography.bodySmall,
                color = WordwayColors.InkSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Box(
            modifier =
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(WordwayColors.SurfaceTonal)
                    .border(1.dp, WordwayColors.BorderCrisp, CircleShape)
                    .semantics { contentDescription = "Hủy suy luận" }
                    .clickable(onClick = onCancel),
            contentAlignment = Alignment.Center,
        ) {
            WordwayIcon(
                glyph = WordwayIconGlyph.CLOSE,
                tint = WordwayColors.InkSecondary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun LiveVoiceWaveformBar(
    amplitude: Float,
    modifier: Modifier = Modifier,
) {
    val animatedLevel by animateFloatAsState(
        targetValue = amplitude.coerceIn(0.08f, 1f),
        animationSpec = tween(90),
        label = "asrWave",
    )
    Canvas(modifier = modifier) {
        val barCount = 15
        val spacing = size.width / (barCount + 1)
        val centerY = size.height / 2f
        val profile =
            floatArrayOf(
                0.28f,
                0.45f,
                0.62f,
                0.85f,
                0.72f,
                0.96f,
                0.80f,
                1.0f,
                0.82f,
                0.92f,
                0.70f,
                0.84f,
                0.58f,
                0.42f,
                0.28f,
            )
        for (i in 0 until barCount) {
            val x = spacing * (i + 1)
            val halfH = (size.height * 0.44f * profile[i] * (0.35f + 0.65f * animatedLevel)).coerceAtLeast(3.dp.toPx())
            drawLine(
                color = Color.White.copy(alpha = 0.92f),
                start = Offset(x, centerY - halfH),
                end = Offset(x, centerY + halfH),
                strokeWidth = 3.2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
private fun ViewfinderReticleCanvas(accentColor: Color) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val stroke = 3.2.dp.toPx()
        val corner = 28.dp.toPx()
        val w = size.width
        val h = size.height
        drawLine(accentColor, Offset(0f, corner), Offset(0f, 0f), stroke, StrokeCap.Round)
        drawLine(accentColor, Offset(0f, 0f), Offset(corner, 0f), stroke, StrokeCap.Round)
        drawLine(accentColor, Offset(w - corner, 0f), Offset(w, 0f), stroke, StrokeCap.Round)
        drawLine(accentColor, Offset(w, 0f), Offset(w, corner), stroke, StrokeCap.Round)
        drawLine(accentColor, Offset(0f, h - corner), Offset(0f, h), stroke, StrokeCap.Round)
        drawLine(accentColor, Offset(0f, h), Offset(corner, h), stroke, StrokeCap.Round)
        drawLine(accentColor, Offset(w - corner, h), Offset(w, h), stroke, StrokeCap.Round)
        drawLine(accentColor, Offset(w, h - corner), Offset(w, h), stroke, StrokeCap.Round)
    }
}

@Composable
private fun FirstRunOfflineModelOnboardingCard(
    core: WordwayCore,
    isCloudConfigured: Boolean,
    onOpenSettings: () -> Unit,
    onShowError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val modelPacksState by core.modelPacks.state.collectAsState()
    var showCloudConsentDialog by remember { mutableStateOf(false) }

    ModelPackPromptDialog(
        prompt = modelPacksState.activePrompt,
        onResolve = { choice -> core.modelPacks.resolvePrompt(choice) },
    )

    if (showCloudConsentDialog) {
        WordwayCloudConsentDialog(
            onDismissRequest = { showCloudConsentDialog = false },
            onConfirm = {
                CloudConsentGate.confirmDisclosureAndEnableCloud(core = core, onError = onShowError)
                showCloudConsentDialog = false
            },
        )
    }

    val banner = modelPacksState.offlineSetupBanner
    if (banner is OfflineSetupBannerState.Hidden) {
        return
    }

    val totalBytes =
        when (banner) {
            is OfflineSetupBannerState.NeedsDownload -> banner.totalBytes
            is OfflineSetupBannerState.Downloading -> banner.totalBytes
            is OfflineSetupBannerState.Verifying -> banner.totalBytes
            OfflineSetupBannerState.Hidden -> 0L
        }
    val totalSizeLabel = WordwayDisplayLabels.formatBytesVi(totalBytes)

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(WordwayColors.SurfaceElevated.copy(alpha = 0.96f))
                .border(2.dp, WordwayColors.BorderCrisp, RoundedCornerShape(24.dp))
                .padding(horizontal = 18.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        WordwayMascotView(
            pose = WordwayMascotPose.CAMERA,
            height = 78.dp,
            animated = true,
            showShadow = false,
        )
        WordwayText(
            text = "Tải gói AI để học ngoại tuyến",
            style = WordwayDesign.typography.titleMedium,
            color = WordwayColors.InkPrimary,
            textAlign = TextAlign.Center,
        )
        WordwayText(
            text =
                "Tải một lần qua Wi-Fi (~$totalSizeLabel) " +
                    "để chỉ camera hỏi từ và học mọi lúc không cần mạng.",
            style = WordwayDesign.typography.bodySmall,
            color = WordwayColors.InkSecondary,
            textAlign = TextAlign.Center,
        )

        when (banner) {
            OfflineSetupBannerState.Hidden -> Unit
            is OfflineSetupBannerState.Verifying -> {
                WordwayProgressBar(
                    progress = 1f,
                    fillColor = WordwayColors.ActionGreenPrimary,
                )
                WordwayText(
                    text = "Đang xác minh tệp tải về...",
                    style = WordwayDesign.typography.labelChip,
                    color = WordwayColors.PamGoodInk,
                )
                WordwaySecondaryButton(
                    text = "Tạm dừng tải",
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { core.modelPacks.pauseDownload(banner.packId) },
                )
            }
            is OfflineSetupBannerState.Downloading -> {
                WordwayProgressBar(
                    progress = banner.progressFraction,
                    fillColor = WordwayColors.ActionOrangePrimary,
                )
                val speedText =
                    if (banner.speedBytesPerSec > 0L) {
                        " · ${WordwayDisplayLabels.formatTransferSpeedVi(banner.speedBytesPerSec)}"
                    } else {
                        ""
                    }
                val etaLabel = WordwayDisplayLabels.formatEtaVi(banner.etaSeconds)
                val etaText = if (etaLabel.isNotEmpty()) " · còn $etaLabel" else ""
                WordwayText(
                    text =
                        "${WordwayDisplayLabels.formatBytesVi(banner.downloadedBytes)} / " +
                            "${WordwayDisplayLabels.formatBytesVi(banner.totalBytes)} " +
                            "(${banner.percent}%)$speedText$etaText",
                    style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.InkSecondary,
                )
                WordwaySecondaryButton(
                    text = "Tạm dừng tải",
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { core.modelPacks.pauseDownload(banner.packId) },
                )
            }
            is OfflineSetupBannerState.NeedsDownload -> {
                if (banner.downloadedBytes > 0L && banner.totalBytes > 0L) {
                    val resumeFraction =
                        (banner.downloadedBytes.toDouble() / banner.totalBytes.toDouble())
                            .toFloat()
                            .coerceIn(0f, 1f)
                    WordwayProgressBar(
                        progress = resumeFraction,
                        fillColor = WordwayColors.ActionOrangePrimary,
                    )
                    WordwayText(
                        text =
                            "${WordwayDisplayLabels.formatBytesVi(banner.downloadedBytes)} / " +
                                "${WordwayDisplayLabels.formatBytesVi(banner.totalBytes)} " +
                                "(${(resumeFraction * 100f).toInt()}%)",
                        style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                        color = WordwayColors.InkSecondary,
                    )
                }
                banner.errorMessageVi?.takeIf { it.isNotBlank() }?.let { err ->
                    WordwayText(
                        text = err,
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.DangerInk,
                        textAlign = TextAlign.Center,
                    )
                }
                val ctaText =
                    when {
                        banner.isResume -> "Tiếp tục tải gói AI"
                        !banner.errorMessageVi.isNullOrBlank() -> "Thử tải lại gói AI"
                        else -> "Tải gói AI (~$totalSizeLabel)"
                    }
                WordwayPrimaryButton(
                    text = ctaText,
                    icon = WordwayIconGlyph.FORWARD,
                    tone = WordwayButtonTone.TANGERINE,
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        when (val res = core.modelPacks.downloadPack(banner.packId)) {
                            is PackDownloadOutcome.Failed -> onShowError(res.messageVi)
                            is PackDownloadOutcome.Started,
                            is PackDownloadOutcome.AlreadyInstalled,
                            is PackDownloadOutcome.AlreadyDownloading,
                            is PackDownloadOutcome.PromptRequired,
                            -> Unit
                        }
                    },
                )
            }
        }

        if (isCloudConfigured) {
            WordwaySecondaryButton(
                text = "Dùng ngay bằng AI đám mây",
                compact = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    if (CloudConsentGate.requestCloudProcessing(core = core, onError = onShowError) ==
                        CloudFallbackRequestOutcome.SHOW_DISCLOSURE_DIALOG
                    ) {
                        showCloudConsentDialog = true
                    }
                },
            )
        }

        WordwayGhostButton(
            text = "Quản lý gói AI trong Cài đặt",
            onClick = onOpenSettings,
        )
    }
}

@Composable
private fun StudioCameraFallbackBackdrop(
    cameraAvailability: CameraAvailabilityState,
    onRequestCameraPermission: () -> Unit,
    onPickGalleryPhoto: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color(0xFF1F2721), Color(0xFF141916)),
                    ),
                ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 32.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            WordwayMascotView(
                pose = WordwayMascotPose.CAMERA,
                height = 96.dp,
                animated = true,
                showShadow = false,
            )
            WordwayText(
                text =
                    if (cameraAvailability == CameraAvailabilityState.PERMISSION_REQUIRED ||
                        cameraAvailability == CameraAvailabilityState.PERMISSION_DENIED
                    ) {
                        "Cấp quyền camera để chỉ vật và học từ trực tiếp"
                    } else {
                        "Chọn ảnh từ thư viện hoặc dùng câu hỏi bằng chữ"
                    },
                style = WordwayDesign.typography.titleMedium,
                color = WordwayColors.InkOnDark,
                textAlign = TextAlign.Center,
            )
            if (cameraAvailability == CameraAvailabilityState.PERMISSION_REQUIRED ||
                cameraAvailability == CameraAvailabilityState.PERMISSION_DENIED
            ) {
                WordwayPrimaryButton(
                    text = "Cấp quyền Camera",
                    icon = WordwayIconGlyph.CAMERA,
                    tone = WordwayButtonTone.TANGERINE,
                    compact = true,
                    onClick = onRequestCameraPermission,
                    modifier = Modifier.width(210.dp),
                )
            } else {
                WordwaySecondaryButton(
                    text = "Chọn ảnh từ thư viện",
                    icon = WordwayIconGlyph.PHOTO,
                    compact = true,
                    onClick = onPickGalleryPhoto,
                    modifier = Modifier.width(210.dp),
                )
            }
        }
    }
}

@Composable
private fun rememberDecodedPhotoBitmap(photoUri: String?): androidx.compose.runtime.State<ImageBitmap?> {
    val context = LocalContext.current
    return produceState<ImageBitmap?>(initialValue = null, key1 = photoUri) {
        val trimmed = photoUri?.trim()
        if (trimmed.isNullOrEmpty() || trimmed.startsWith("demo://", ignoreCase = true)) {
            value = null
            return@produceState
        }
        value =
            withContext(Dispatchers.IO) {
                AndroidBitmapLoader
                    .decodeDownsampledUpright(
                        context = context,
                        sourceUriString = trimmed,
                        maxLongEdgePx = AndroidPhotoCompressor.DEFAULT_MAX_LONG_EDGE_PX,
                    )?.asImageBitmap()
            }
    }
}
