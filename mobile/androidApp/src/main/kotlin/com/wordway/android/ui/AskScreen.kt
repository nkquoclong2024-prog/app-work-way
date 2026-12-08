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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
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
import com.wordway.shared.core.ask.DetectedObjectPreview
import com.wordway.shared.core.ask.DrainQueuedAsksOutcome
import com.wordway.shared.core.packs.OfflineSetupBannerState
import com.wordway.shared.core.packs.PackDownloadOutcome
import com.wordway.shared.core.scenarios.CuratedScenario
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Unified Point & Speak Camera screen (M9):
 * Thin Compose view over KMP [com.wordway.shared.core.ask.AskSession] (Candidate 1).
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
) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val askSession = core.ask
    val learnerState by core.learner.state.collectAsState()
    val askState by askSession.state.collectAsState()
    val speechState by speechRecognizer.state.collectAsState()

    var cameraAvailability by remember { mutableStateOf(cameraController.currentAvailability()) }
    var useLiveViewfinder by remember { mutableStateOf(true) }
    var isCapturingPhoto by remember { mutableStateOf(false) }
    var flashActive by remember { mutableStateOf(false) }

    var activeCropRect by remember { mutableStateOf(NormalizedCropRect.DEFAULT_CENTER_OBJECT) }
    var showCropSheet by remember { mutableStateOf(false) }

    // Voice capture & multimodal audio fallback state
    var isRecordingAudioFallback by remember { mutableStateOf(false) }
    var fallbackMicAmplitude by remember { mutableFloatStateOf(0f) }
    var pendingFollowUpVoice by remember { mutableStateOf(false) }
    var fallbackRecordingJob by remember { mutableStateOf<Job?>(null) }

    // Sheets & dialogs
    var showPersonaSheet by remember { mutableStateOf(false) }
    var showKeyboardSheet by remember { mutableStateOf(false) }
    var showScenarioSheet by remember { mutableStateOf(false) }
    var keyboardQuestion by remember { mutableStateOf("") }
    var keyboardIncludePhoto by remember { mutableStateOf(true) }

    val curatedScenarios = remember(askSession) { askSession.curatedScenarios() }
    val showResultOverlay = askState.showResultOverlay
    val isStreaming = askState.isStreaming
    val activeScenario = askState.activeScenario

    val cameraPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            cameraAvailability =
                cameraController.currentAvailability(
                    permissionPreviouslyRequested = true,
                    bindFailed = false,
                )
            if (granted) {
                useLiveViewfinder = true
            }
        }

    val audioPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            speechRecognizer.refreshAvailability()
        }

    DisposableEffect(audioRecorder, speechRecognizer) {
        onDispose {
            fallbackRecordingJob?.cancel()
            fallbackRecordingJob = null
            speechRecognizer.cancel()
            audioRecorder.cancelAndRelease()
        }
    }

    LaunchedEffect(Unit) {
        onDarkStageChanged(true)
    }

    LaunchedEffect(showResultOverlay) {
        onResultsSheetOpenChanged(showResultOverlay)
    }

    LaunchedEffect(flashActive) {
        if (flashActive) {
            delay(160)
            flashActive = false
        }
    }

    // Keep gallery-picked photos synchronized with AskSession's crop + ObjectSticker epoch
    LaunchedEffect(selectedPhotoUri) {
        val uri = selectedPhotoUri?.trim()
        if (!uri.isNullOrEmpty() &&
            !uri.startsWith("demo://", ignoreCase = true) &&
            uri != askState.rawPhotoUri &&
            uri != askState.croppedPhotoUri &&
            uri != askState.stickerPhotoUri
        ) {
            val cropped =
                withContext(Dispatchers.IO) {
                    photoCompressor.cropSquareObjectPhoto(
                        sourceUriString = uri,
                        rect = NormalizedCropRect.DEFAULT_CENTER_OBJECT,
                        batterySaver = learnerState.learner.batterySaver,
                    )
                }
            activeCropRect = NormalizedCropRect.DEFAULT_CENTER_OBJECT
            askSession.attachCapturedPhoto(
                rawPhotoUri = uri,
                croppedPhotoUri = cropped ?: uri,
            )
        }
    }

    val activeDisplayPhotoUri = askState.activeDisplayPhotoUri ?: selectedPhotoUri
    val activeCardPhotoUri = askState.activeCardPhotoUri ?: selectedPhotoUri
    val isActiveCardSticker = askState.isActiveCardSticker
    val frozenFrameBitmap by rememberDecodedPhotoBitmap(askState.rawPhotoUri ?: activeDisplayPhotoUri)
    val stickerPreviewBitmap by rememberDecodedPhotoBitmap(askState.stickerPhotoUri)
    val circularObjectBitmap by rememberDecodedPhotoBitmap(activeCardPhotoUri)

    val isListening = speechState.isListening || isRecordingAudioFallback
    val liveWaveformLevel = if (speechState.isListening) speechState.normalizedRmsLevel else fallbackMicAmplitude
    val targetLanguage = learnerState.activeTrack?.targetLanguage ?: TargetLanguage.EN
    val targetLanguageName = WordwayDisplayLabels.targetLanguageNameVi(targetLanguage)

    suspend fun captureAndAttachCurrentFrameIfLive(): Boolean {
        if (askState.activeScenarioSession != null) return false
        if (cameraAvailability == CameraAvailabilityState.LIVE_READY && useLiveViewfinder) {
            isCapturingPhoto = true
            flashActive = true
            val capture =
                try {
                    cameraController.capturePhoto(batterySaver = learnerState.learner.batterySaver)
                } finally {
                    isCapturingPhoto = false
                }
            val rawUri = capture.photoUri
            if (rawUri != null) {
                activeCropRect = NormalizedCropRect.DEFAULT_CENTER_OBJECT
                val cropped =
                    withContext(Dispatchers.IO) {
                        photoCompressor.cropSquareObjectPhoto(
                            sourceUriString = rawUri,
                            rect = NormalizedCropRect.DEFAULT_CENTER_OBJECT,
                            batterySaver = learnerState.learner.batterySaver,
                        )
                    }
                val resolvedCropped = cropped ?: rawUri
                onSelectPhotoUri(resolvedCropped)
                askSession.attachCapturedPhoto(
                    rawPhotoUri = rawUri,
                    croppedPhotoUri = resolvedCropped,
                )
                return true
            }
        }
        return false
    }

    fun startMultimodalAudioFallback(isFollowUp: Boolean) {
        fallbackRecordingJob?.cancel()
        fallbackRecordingJob =
            scope.launch {
                if (!isFollowUp) {
                    captureAndAttachCurrentFrameIfLive()
                }
                val started =
                    audioRecorder.startRecording { level ->
                        fallbackMicAmplitude = level
                    }
                if (!started) {
                    // Neither OS ASR nor live mic hardware available (e.g. muted emulator): still ask cleanly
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
            }
    }

    fun triggerPointAndSpeakVoice(isFollowUp: Boolean) {
        if (isStreaming || isCapturingPhoto) return
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)

        if (isRecordingAudioFallback) {
            fallbackRecordingJob?.cancel()
            fallbackRecordingJob = null
            isRecordingAudioFallback = false
            fallbackMicAmplitude = 0f
            scope.launch {
                val rec = withContext(Dispatchers.IO) { audioRecorder.stopRecording() }
                if (!isFollowUp) {
                    captureAndAttachCurrentFrameIfLive()
                }
                if (isFollowUp) {
                    askSession.askFollowUp(questionText = null, audioUri = rec.audioUri)
                } else {
                    askSession.askPhoto(questionText = null, audioUri = rec.audioUri)
                }
            }
            return
        }

        if (speechState.isListening) {
            speechRecognizer.stopListening()
            return
        }

        if (!speechRecognizer.hasRecordAudioPermission()) {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }

        pendingFollowUpVoice = isFollowUp
        val startedAsr =
            speechRecognizer.startListening(
                localeTag = SpeechDictationPolicy.DEFAULT_LOCALE_TAG,
            ) { result ->
                scope.launch {
                    val spoken = result.transcript?.trim()?.takeIf { it.isNotEmpty() }
                    if (spoken != null) {
                        if (!pendingFollowUpVoice) {
                            captureAndAttachCurrentFrameIfLive()
                        }
                        if (pendingFollowUpVoice) {
                            askSession.askFollowUp(questionText = spoken)
                        } else {
                            askSession.askPhoto(questionText = spoken)
                        }
                    } else if (result.shouldFallbackToAudioCapture) {
                        // ADR-0007 automatic fallback to WAV + Gemma 4 Content.AudioBytes
                        startMultimodalAudioFallback(isFollowUp = pendingFollowUpVoice)
                    } else {
                        askSession.setStatusNotice("Chưa nghe rõ câu hỏi. Hãy thử nói lại hoặc bấm nút chụp.")
                    }
                }
            }

        if (!startedAsr) {
            startMultimodalAudioFallback(isFollowUp = isFollowUp)
        }
    }

    fun triggerSilentQuickCapture() {
        if (isStreaming || isCapturingPhoto) return
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        scope.launch {
            captureAndAttachCurrentFrameIfLive()
            askSession.askPhoto()
        }
    }

    fun resetToLiveViewfinder() {
        fallbackRecordingJob?.cancel()
        fallbackRecordingJob = null
        speechRecognizer.cancel()
        audioRecorder.cancelAndRelease()
        isRecordingAudioFallback = false
        fallbackMicAmplitude = 0f
        val shouldCleanTempMedia = askState.savedCardIdsByTerm.isEmpty()
        val staleRaw = askState.rawPhotoUri
        val staleCropped = askState.croppedPhotoUri
        val staleSticker = askState.stickerPhotoUri
        askSession.resetToViewfinder()
        useLiveViewfinder = true
        if (shouldCleanTempMedia) {
            scope.launch(Dispatchers.IO) {
                photoCompressor.deleteUnreferencedPhoto(staleRaw)
                photoCompressor.deleteUnreferencedPhoto(staleCropped)
                stickerProcessor.deleteUnreferencedSticker(staleSticker)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.CameraDark)) {
        // 1. Live CameraX preview OR Frozen captured/selected photo background
        val frozenBitmap = frozenFrameBitmap
        if (!showResultOverlay && cameraAvailability == CameraAvailabilityState.LIVE_READY && useLiveViewfinder) {
            WordwayLiveCameraPreview(
                controller = cameraController,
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
                onPickGalleryPhoto = {
                    useLiveViewfinder = false
                    onPickGalleryPhoto()
                },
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
                    .height(if (showResultOverlay) 480.dp else 310.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.86f)),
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

        // 2. Center Viewfinder Reticle OR First-Run Offline Model Onboarding Card
        val needsOfflineCoreSetup =
            learnerState.processingMode == ProcessingMode.OFFLINE && !askState.isOfflineCoreReady
        if (!showResultOverlay) {
            if (needsOfflineCoreSetup) {
                FirstRunOfflineModelOnboardingCard(
                    core = core,
                    isCloudConfigured = isCloudConfigured,
                    onOpenSettings = onOpenSettings,
                    onShowError = onShowError,
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 80.dp),
                )
            } else {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(bottom = 84.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(WordwayColors.CameraGlass)
                                .border(1.dp, WordwayColors.CameraGlassStroke, RoundedCornerShape(20.dp))
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        WordwayText(
                            text =
                                if (activeScenario != null) {
                                    "Tình huống: ${activeScenario.titleVi}"
                                } else {
                                    "Đưa đồ vật vào giữa khung hình rồi nói câu hỏi"
                                },
                            style = WordwayDesign.typography.labelChip,
                            color = WordwayColors.InkOnDark,
                            textAlign = TextAlign.Center,
                        )
                    }

                    // Crisp viewfinder brackets framing the default 1:1 center object crop region
                    Box(modifier = Modifier.size(216.dp)) {
                        ViewfinderReticleCanvas(
                            accentColor =
                                if (isListening) WordwayColors.BrandTangerine else Color.White.copy(alpha = 0.86f),
                        )
                    }
                }
            }
        }

        // 3. Top Header Bar (Mode | 1-tap Persona Pill | Track · Level | Settings)
        PointAndSpeakTopBar(
            learnerState = learnerState,
            queuedAskCount = askState.queuedAskCount,
            activeScenario = activeScenario,
            onOpenPersonaPicker = { showPersonaSheet = true },
            onOpenSettings = onOpenSettings,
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

        // 4. Bottom Stage: EITHER Frozen Result Overlay (Inline Bubble + Vocab found) OR Point & Speak Dock
        if (showResultOverlay) {
            PointAndSpeakResultOverlay(
                targetLang = targetLanguage.languageCode,
                persona = learnerState.learner.persona,
                isStreaming = isStreaming,
                isThinkingBeforeCard = askState.isThinkingBeforeCard,
                isListeningFollowUp = isListening,
                liveTranscript = speechState.partialTranscript,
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
                onAskFollowUpVoice = { triggerPointAndSpeakVoice(isFollowUp = true) },
                onOpenFollowUpKeyboard = {
                    keyboardIncludePhoto = true
                    showKeyboardSheet = true
                },
                onAskSomethingElse = { resetToLiveViewfinder() },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        } else {
            PointAndSpeakBottomDock(
                isListening = isListening,
                isCapturing = isCapturingPhoto,
                liveTranscript = speechState.partialTranscript,
                liveWaveformLevel = liveWaveformLevel,
                handsFreeEnabled = learnerState.learner.handsFree,
                hasActiveScenario = activeScenario != null,
                statusNotice = askState.statusNoticeVi,
                onCancelListening = {
                    fallbackRecordingJob?.cancel()
                    fallbackRecordingJob = null
                    speechRecognizer.cancel()
                    audioRecorder.cancelAndRelease()
                    isRecordingAudioFallback = false
                    fallbackMicAmplitude = 0f
                },
                onTapMic = { triggerPointAndSpeakVoice(isFollowUp = false) },
                onTapQuickShutter = { triggerSilentQuickCapture() },
                onOpenGalleryOrDemo = {
                    useLiveViewfinder = false
                    onPickGalleryPhoto()
                },
                onOpenScenarios = { showScenarioSheet = true },
                onOpenKeyboard = {
                    keyboardIncludePhoto = activeScenario == null
                    showKeyboardSheet = true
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

    // Keyboard Composer Bottom Sheet
    if (showKeyboardSheet) {
        WordwayBottomSheet(
            title = if (showResultOverlay) "Hỏi tiếp bằng bàn phím" else "Gõ câu hỏi song ngữ",
            subtitle = "Nhập câu hỏi tiếng Việt hoặc từ vựng cần tra cứu",
            onDismissRequest = { showKeyboardSheet = false },
            badgePose = WordwayMascotPose.BOOK,
            headerTint = WordwayColors.HeroMintBg,
            footer = {
                WordwayPrimaryButton(
                    text = "Gửi câu hỏi",
                    icon = WordwayIconGlyph.FORWARD,
                    tone = WordwayButtonTone.BURNT_ORANGE,
                    enabled = keyboardQuestion.isNotBlank() && !isStreaming,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val prompt = keyboardQuestion.trim()
                        keyboardQuestion = ""
                        showKeyboardSheet = false
                        scope.launch {
                            val include = keyboardIncludePhoto && activeScenario == null
                            if (include && !showResultOverlay) {
                                captureAndAttachCurrentFrameIfLive()
                            }
                            if (showResultOverlay) {
                                askSession.askFollowUp(questionText = prompt, includePhoto = include)
                            } else {
                                askSession.askPhoto(questionText = prompt, includePhoto = include)
                            }
                        }
                    },
                )
            },
        ) {
            WordwayTextField(
                value = keyboardQuestion,
                onValueChange = { keyboardQuestion = it },
                label = "Câu hỏi của bạn",
                placeholder = "Ví dụ: Vật này $targetLanguageName gọi là gì?",
            )
            if (activeScenario == null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayText(
                        text = "Kèm ảnh khung hình hiện tại",
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.InkSecondary,
                    )
                    WordwayToggle(
                        checked = keyboardIncludePhoto,
                        onCheckedChange = { keyboardIncludePhoto = it },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    "Vật trong ảnh $targetLanguageName gọi là gì?",
                    "Đặt 1 câu giao tiếp tự nhiên với từ này",
                    "Từ này đọc và dùng khác gì với từ gần nghĩa?",
                ).forEach { suggestion ->
                    WordwayTonalChip(
                        text = suggestion,
                        selected = false,
                        onClick = { keyboardQuestion = suggestion },
                    )
                }
            }
        }
    }

    // Interactive MagicTouch Sticker & Object Crop Sheet (launched from Pencil badge on Vocab found)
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
                onSelectPhotoUri(croppedUri)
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

    // 12 Curated Scenarios Sheet
    if (showScenarioSheet) {
        WordwayBottomSheet(
            title = "Hội thoại tình huống",
            subtitle = "${curatedScenarios.size} kịch bản giao tiếp thực tế không cần ảnh",
            onDismissRequest = { showScenarioSheet = false },
            badgePose = WordwayMascotPose.MIC,
            headerTint = WordwayColors.HeroPeachBg,
            footer =
                if (activeScenario != null) {
                    {
                        WordwaySecondaryButton(
                            text = "Kết thúc tình huống hiện tại",
                            onClick = {
                                askSession.endScenario()
                                showScenarioSheet = false
                            },
                            compact = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                } else {
                    null
                },
        ) {
            curatedScenarios.forEach { scenario ->
                val isCurrent = activeScenario?.code == scenario.code
                val cardBg = if (isCurrent) WordwayColors.HeroPeachBg else WordwayColors.CanvasCream
                val cardBorder = if (isCurrent) WordwayColors.ActionOrangePrimary else WordwayColors.BorderCrisp
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(cardBg)
                            .border(if (isCurrent) 2.dp else 1.5.dp, cardBorder, RoundedCornerShape(18.dp))
                            .clickable {
                                askSession.startScenario(scenario.code)
                                showScenarioSheet = false
                            }.padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        WordwayText(
                            text = scenario.titleVi,
                            style = WordwayDesign.typography.titleSmall,
                            color = WordwayColors.InkPrimary,
                        )
                        WordwayText(
                            text = scenario.objectiveVi,
                            style = WordwayDesign.typography.bodySmall,
                            color = WordwayColors.InkSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    WordwayPillTag(
                        text = "${scenario.maxTurns} lượt",
                        background = WordwayColors.SurfaceElevated,
                        contentColor = WordwayColors.InkSecondary,
                    )
                }
            }
        }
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
    onOpenPersonaPicker: () -> Unit,
    onOpenSettings: () -> Unit,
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
            // Left: ProcessingMode status pill -> Settings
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

            // Center: 1-tap Persona selector pill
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
                    text = WordwayDisplayLabels.personaShortLabelVi(learnerState.learner.persona),
                    style = WordwayDesign.typography.labelChip,
                    color = WordwayColors.InkOnDark,
                )
                WordwayIcon(
                    glyph = WordwayIconGlyph.CHEVRON_DOWN,
                    tint = WordwayColors.InkOnDark,
                    modifier = Modifier.size(13.dp),
                )
            }

            // Right: Track · Level pill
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

        if (queuedAskCount > 0 || activeScenario != null || learnerState.learner.handsFree) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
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
private fun PointAndSpeakBottomDock(
    isListening: Boolean,
    isCapturing: Boolean,
    liveTranscript: String,
    liveWaveformLevel: Float,
    handsFreeEnabled: Boolean,
    hasActiveScenario: Boolean,
    statusNotice: String?,
    onCancelListening: () -> Unit,
    onTapMic: () -> Unit,
    onTapQuickShutter: () -> Unit,
    onOpenGalleryOrDemo: () -> Unit,
    onOpenScenarios: () -> Unit,
    onOpenKeyboard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 104.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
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

        // Live ASR transcript & voice level bar while listening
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
                                .clickable(onClick = onTapMic)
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

        // Main Point & Speak Action Row: Gallery | Scenario | [MIC HERO] | Silent Shutter | Keyboard
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CameraDockRoundAction(
                glyph = WordwayIconGlyph.PHOTO,
                label = "Ảnh",
                highlighted = false,
                onClick = onOpenGalleryOrDemo,
                modifier = Modifier.weight(1f),
            )
            CameraDockRoundAction(
                glyph = WordwayIconGlyph.SCENARIOS,
                label = "Tình huống",
                highlighted = hasActiveScenario,
                onClick = onOpenScenarios,
                modifier = Modifier.weight(1f),
            )

            // Center Hero: Tap-to-Speak Point & Speak Mic button
            Column(
                modifier = Modifier.weight(1.35f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(74.dp)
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
                            }.clickable(enabled = !isCapturing, onClick = onTapMic),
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

            // Silent Quick Shutter (ask without speaking)
            CameraDockRoundAction(
                glyph = WordwayIconGlyph.CAMERA,
                label = if (isCapturing) "..." else "Chụp",
                highlighted = false,
                onClick = onTapQuickShutter,
                modifier = Modifier.weight(1f),
            )

            // Keyboard Quick Ask
            CameraDockRoundAction(
                glyph = WordwayIconGlyph.KEYBOARD,
                label = "Gõ",
                highlighted = false,
                onClick = onOpenKeyboard,
                modifier = Modifier.weight(1f),
            )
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
    onSelectCandidateIndex: (Int) -> Unit,
    onEditCrop: () -> Unit,
    onDismissRuntimeFallback: () -> Unit,
    onDismissTtsWarning: () -> Unit,
    onReplay: (Response, Boolean) -> Unit,
    onSpeakWord: (String, LanguageCode) -> Unit,
    onStopTts: () -> Unit,
    onSaveCandidate: (CardCandidate) -> Unit,
    onAskFollowUpVoice: () -> Unit,
    onOpenFollowUpKeyboard: () -> Unit,
    onAskSomethingElse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeCandidate =
        candidates.getOrNull(
            selectedCandidateIndex.coerceIn(0, (candidates.size - 1).coerceAtLeast(0)),
        )

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, bottom = 96.dp)
                .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1. Floating inline-highlighted bilingual response bubble (visible as soon as live text streams or completed)
        if (!isThinkingBeforeCard || segments.isNotEmpty()) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(WordwayColors.SurfaceElevated.copy(alpha = 0.96f))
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
                                text = WordwayDisplayLabels.personaShortLabelVi(persona),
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
                        WordwayText(
                            text = "“$q”",
                            style = WordwayDesign.typography.labelNav,
                            color = WordwayColors.InkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    // Single cohesive inline-highlighted bilingual paragraph streamed live token-by-token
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
                    androidx.compose.foundation.text.BasicText(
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

        // Live follow-up voice indicator when learner tapped "Hỏi tiếp"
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

        // 2. While inferring: hide vocabulary card and display animated Thinking stage (+ floating MagicTouch sticker!)
        if (isThinkingBeforeCard) {
            PointAndSpeakThinkingStage(
                detectedObject = detectedObject,
                stickerBitmap = stickerPreviewBitmap,
                onCancel = onAskSomethingElse,
            )
        }

        // 3. Vocabulary card springs in only AFTER inference finishes generating the card
        AnimatedVisibility(
            visible = !isThinkingBeforeCard,
            enter = fadeIn(tween(240)) + slideInVertically(tween(260)) { it / 5 },
            exit = fadeOut(tween(150)),
        ) {
            WordwayCard(
                cornerRadius = 26.dp,
                contentPadding =
                    androidx.compose.foundation.layout
                        .PaddingValues(16.dp),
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
                                .semantics { contentDescription = "Đóng kết quả và hỏi vật khác" }
                                .clickable(onClick = onAskSomethingElse),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.CLOSE,
                            tint = WordwayColors.InkSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                // Multi-candidate chip switcher when multiple CardCandidates are returned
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
                        // MagicTouch die-cut sticker (or circular cropped thumbnail) + Pencil edit badge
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
                                                contentDescription = "Chỉnh ảnh hoặc tách nhãn dán vật thể"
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

                    // Single bilingual example row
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

                // Follow-up row (Mic + Keyboard) & next object CTA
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
                                .background(WordwayColors.SurfaceTonal)
                                .border(1.5.dp, WordwayColors.BorderCrisp, RoundedCornerShape(14.dp))
                                .semantics { contentDescription = "Hỏi tiếp bằng bàn phím" }
                                .clickable(enabled = !isStreaming, onClick = onOpenFollowUpKeyboard),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.KEYBOARD,
                            tint = WordwayColors.InkPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                WordwaySecondaryButton(
                    text = "Hỏi vật khác",
                    icon = WordwayIconGlyph.CAMERA,
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onAskSomethingElse,
                )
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
                .background(WordwayColors.CameraGlass)
                .border(1.5.dp, WordwayColors.BrandTangerine.copy(alpha = 0.55f), RoundedCornerShape(26.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Floating MagicTouch die-cut sticker (once segmented!) or animated Bé Cam THINKING inside a pulsing halo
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
                    color = WordwayColors.InkOnDark,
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
                color = WordwayColors.InkOnDark.copy(alpha = 0.80f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Box(
            modifier =
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.14f))
                    .border(1.dp, WordwayColors.CameraGlassStroke, CircleShape)
                    .semantics { contentDescription = "Hủy suy luận" }
                    .clickable(onClick = onCancel),
            contentAlignment = Alignment.Center,
        ) {
            WordwayIcon(
                glyph = WordwayIconGlyph.CLOSE,
                tint = WordwayColors.InkOnDark,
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
        // Top-left
        drawLine(accentColor, Offset(0f, corner), Offset(0f, 0f), stroke, StrokeCap.Round)
        drawLine(accentColor, Offset(0f, 0f), Offset(corner, 0f), stroke, StrokeCap.Round)
        // Top-right
        drawLine(accentColor, Offset(w - corner, 0f), Offset(w, 0f), stroke, StrokeCap.Round)
        drawLine(accentColor, Offset(w, 0f), Offset(w, corner), stroke, StrokeCap.Round)
        // Bottom-left
        drawLine(accentColor, Offset(0f, h - corner), Offset(0f, h), stroke, StrokeCap.Round)
        drawLine(accentColor, Offset(0f, h), Offset(corner, h), stroke, StrokeCap.Round)
        // Bottom-right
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
    // Scoped slice subscription: 350ms download progress ticks only recompose this card,
    // never the outer AskScreen camera stage.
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
