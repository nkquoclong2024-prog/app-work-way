package com.wordway.android.ui

import android.Manifest
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wordway.android.platform.AndroidAudioRecorder
import com.wordway.android.platform.AndroidCameraController
import com.wordway.android.platform.AudioCaptureAvailability
import com.wordway.android.platform.CameraAvailabilityState
import com.wordway.android.platform.WordwayLiveCameraPreview
import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.WordwayUiState
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.cards.AutoSaveOutcome
import com.wordway.shared.core.cards.DuplicateResolution
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.demo.DemoPromptFixture
import com.wordway.shared.core.demo.OfflineDemoBundle
import com.wordway.shared.core.engine.AskStreamEvent
import com.wordway.shared.core.engine.ScenarioSession
import com.wordway.shared.core.scenarios.CuratedScenario
import com.wordway.shared.core.scenarios.OfflineAsrStrategy
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class AskInputKind(
    val labelVi: String,
) {
    VOICE("Nói"),
    PHOTO("Ảnh"),
    TEXT("Gõ"),
}

private enum class AskSheetDetent {
    HIDDEN,
    HALF,
    EXPANDED,
}

private data class AskChatTurn(
    val id: Int,
    val question: String,
    val photoLabel: String?,
    val segments: List<ResponseSegment>,
    val response: Response?,
    val candidates: List<CardCandidate>,
)

private data class PendingDuplicateDialog(
    val candidate: CardCandidate,
    val photoUri: String?,
    val existingCardId: String,
    val existingTerm: String,
    val existingSense: String,
)

@Composable
fun AskScreen(
    uiState: WordwayUiState,
    viewModel: WordwayViewModel,
    ttsOrchestrator: TtsOrchestrator,
    cameraController: AndroidCameraController,
    audioRecorder: AndroidAudioRecorder,
    selectedPhotoUri: String?,
    onSelectPhotoUri: (String?) -> Unit,
    onPickGalleryPhoto: () -> Unit,
    onResetFollowUp: () -> Unit,
    runtimeFallbackNotice: String? = null,
    onDismissRuntimeFallbackNotice: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onDarkStageChanged: (Boolean) -> Unit = {},
    onResultsSheetOpenChanged: (Boolean) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val ttsState by ttsOrchestrator.state.collectAsState()

    var inputKind by remember { mutableStateOf(AskInputKind.PHOTO) }
    var sheetDetent by remember { mutableStateOf(AskSheetDetent.HIDDEN) }
    var showScenarioSheet by remember { mutableStateOf(false) }
    var showDemoPickerSheet by remember { mutableStateOf(false) }

    var cameraAvailability by remember {
        mutableStateOf(cameraController.currentAvailability())
    }
    var useLiveViewfinder by remember { mutableStateOf(true) }
    var isCapturingPhoto by remember { mutableStateOf(false) }

    var audioAvailability by remember {
        mutableStateOf(audioRecorder.currentAvailability())
    }
    var micAmplitude by remember { mutableFloatStateOf(0f) }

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
            audioAvailability = audioRecorder.currentAvailability()
        }

    DisposableEffect(audioRecorder) {
        onDispose {
            audioRecorder.cancelAndRelease()
        }
    }

    var chatInput by remember { mutableStateOf("") }
    var attachedChatPhotoUri by remember { mutableStateOf<String?>(null) }
    var pendingGalleryForChat by remember { mutableStateOf(false) }
    var chatTurns by remember { mutableStateOf<List<AskChatTurn>>(emptyList()) }
    var nextTurnId by remember { mutableIntStateOf(1) }

    var isListeningVoice by remember { mutableStateOf(false) }
    var flashActive by remember { mutableStateOf(false) }
    var isStreaming by remember { mutableStateOf(false) }
    var streamedSegments by remember { mutableStateOf<List<ResponseSegment>>(emptyList()) }
    var completedResponse by remember { mutableStateOf<Response?>(null) }
    var candidates by remember { mutableStateOf<List<CardCandidate>>(emptyList()) }
    var lastAskedQuestion by remember { mutableStateOf<String?>(null) }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var pendingDuplicate by remember { mutableStateOf<PendingDuplicateDialog?>(null) }

    var activeScenario by remember { mutableStateOf<CuratedScenario?>(null) }
    var activeScenarioSession by remember { mutableStateOf<ScenarioSession?>(null) }
    var saveBurstNonce by remember { mutableIntStateOf(0) }
    val curatedScenarios = remember { viewModel.curatedScenarios() }

    val matchedDemoFixture =
        remember(selectedPhotoUri) {
            OfflineDemoBundle.demoPrompts.firstOrNull {
                it.photoUri.equals(selectedPhotoUri?.trim(), ignoreCase = true)
            }
        }
    val realPhotoBitmap by rememberDecodedPhotoBitmap(selectedPhotoUri)

    LaunchedEffect(inputKind) {
        onDarkStageChanged(inputKind == AskInputKind.PHOTO)
    }

    LaunchedEffect(inputKind, sheetDetent) {
        onResultsSheetOpenChanged(inputKind != AskInputKind.TEXT && sheetDetent != AskSheetDetent.HIDDEN)
    }

    LaunchedEffect(selectedPhotoUri) {
        if (pendingGalleryForChat && !selectedPhotoUri.isNullOrBlank()) {
            attachedChatPhotoUri = selectedPhotoUri
            pendingGalleryForChat = false
        }
    }

    LaunchedEffect(flashActive) {
        if (flashActive) {
            delay(180)
            flashActive = false
        }
    }

    fun friendlyPhotoTitle(uri: String?): String? {
        if (uri.isNullOrBlank()) return null
        val demo =
            OfflineDemoBundle.demoPrompts.firstOrNull {
                it.photoUri.equals(uri.trim(), ignoreCase = true)
            }
        if (demo != null) {
            return demo.title.substringBefore(" (").trim()
        }
        return "Ảnh từ thư viện"
    }

    fun defaultQuestionForPhoto(): String =
        activeScenario?.starterQuestionVi
            ?: matchedDemoFixture?.questionText
            ?: "Vật trong ảnh này tiếng Anh gọi là gì?"

    fun submitStreamingAsk(
        question: String,
        photoUri: String?,
        origin: AskInputKind,
        audioUri: String? = null,
    ) {
        val cleaned = question.trim().ifBlank { defaultQuestionForPhoto() }
        scope.launch {
            isListeningVoice = false
            micAmplitude = 0f
            isStreaming = true
            streamedSegments = emptyList()
            completedResponse = null
            candidates = emptyList()
            lastAskedQuestion = cleaned
            statusNotice = null
            ttsOrchestrator.clearWarnings()

            if (origin != AskInputKind.TEXT) {
                sheetDetent = AskSheetDetent.HALF
            }

            val activeSessionId = activeScenarioSession?.id
            val effectivePhotoUri =
                if (activeSessionId != null || origin == AskInputKind.VOICE) {
                    null
                } else {
                    photoUri
                }

            var finalSegments: List<ResponseSegment> = emptyList()
            var finalResponse: Response? = null
            var finalCandidates: List<CardCandidate> = emptyList()

            ttsOrchestrator
                .streamAndSpeak(
                    viewModel.streamAsk(
                        questionText = cleaned,
                        audioUri = audioUri,
                        photoUri = effectivePhotoUri,
                        scenarioId = activeSessionId,
                    ),
                ).collect { event ->
                    when (event) {
                        is AskStreamEvent.Segment -> {
                            finalSegments = finalSegments + event.segment
                            streamedSegments = finalSegments
                        }
                        is AskStreamEvent.ResponseCompleted -> {
                            finalResponse = event.response
                            completedResponse = event.response
                        }
                        is AskStreamEvent.CardCandidatesReady -> {
                            finalCandidates = event.candidates
                            candidates = event.candidates
                        }
                        is AskStreamEvent.Completed -> {
                            finalResponse = event.outcome.response
                            finalCandidates = event.outcome.cardCandidates
                            if (finalSegments.isEmpty()) {
                                finalSegments = event.outcome.response.segments
                                streamedSegments = finalSegments
                            }
                            completedResponse = finalResponse
                            candidates = finalCandidates
                            statusNotice =
                                when (val auto = event.outcome.autoSaveOutcome) {
                                    is AutoSaveOutcome.AutoSaved ->
                                        "Đã tự động lưu thẻ '${auto.card.term}'."
                                    is AutoSaveOutcome.ManualConfirmationRequired ->
                                        "Chọn thẻ bạn muốn lưu bên dưới (${auto.candidates.size} gợi ý)."
                                    null -> null
                                }
                        }
                        is AskStreamEvent.Queued -> {
                            statusNotice = "Đang ngoại tuyến — câu hỏi sẽ tự gửi khi có mạng."
                        }
                        is AskStreamEvent.Failed -> {
                            statusNotice = "Không thể xử lý câu hỏi: ${event.error}"
                        }
                    }
                }

            if (origin == AskInputKind.TEXT) {
                val turn =
                    AskChatTurn(
                        id = nextTurnId++,
                        question = cleaned,
                        photoLabel = if (effectivePhotoUri != null) friendlyPhotoTitle(effectivePhotoUri) else null,
                        segments = finalSegments,
                        response = finalResponse,
                        candidates = finalCandidates,
                    )
                chatTurns = chatTurns + turn
            }

            isStreaming = false
        }
    }

    fun triggerVoiceCapture() {
        if (isStreaming) return
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        if (isListeningVoice) {
            isListeningVoice = false
            scope.launch {
                val rec = withContext(Dispatchers.IO) { audioRecorder.stopRecording() }
                micAmplitude = 0f
                submitStreamingAsk(
                    question = activeScenario?.starterQuestionVi ?: defaultQuestionForPhoto(),
                    photoUri = null,
                    origin = AskInputKind.VOICE,
                    audioUri = rec.audioUri,
                )
            }
            return
        }
        val startedLiveMic =
            audioRecorder.startRecording { level ->
                micAmplitude = level
            }
        audioAvailability = audioRecorder.currentAvailability()
        isListeningVoice = true
        scope.launch {
            delay(if (startedLiveMic) 3200L else 850L)
            if (isListeningVoice && !isStreaming) {
                isListeningVoice = false
                val rec =
                    if (startedLiveMic) {
                        withContext(Dispatchers.IO) { audioRecorder.stopRecording() }
                    } else {
                        null
                    }
                micAmplitude = 0f
                submitStreamingAsk(
                    question = activeScenario?.starterQuestionVi ?: defaultQuestionForPhoto(),
                    photoUri = null,
                    origin = AskInputKind.VOICE,
                    audioUri = rec?.audioUri,
                )
            }
        }
    }

    fun saveCandidate(
        candidate: CardCandidate,
        photoUri: String?,
        resolution: DuplicateResolution = DuplicateResolution.PromptOnSenseMismatch,
    ) {
        when (
            val result =
                viewModel.saveCardCandidate(
                    candidate = candidate,
                    photoUri = photoUri,
                    resolution = resolution,
                )
        ) {
            is CoreResult.Success -> {
                when (val outcome = result.value) {
                    is SaveCardOutcome.Created -> {
                        saveBurstNonce += 1
                        statusNotice = "Đã lưu thẻ mới '${outcome.card.term}'."
                    }
                    is SaveCardOutcome.AutoMerged, is SaveCardOutcome.MergedIntoExisting -> {
                        val mergedCard =
                            when (outcome) {
                                is SaveCardOutcome.AutoMerged -> outcome.card
                                is SaveCardOutcome.MergedIntoExisting -> outcome.card
                                else -> null
                            }
                        statusNotice = "Đã thêm ảnh vào thẻ '${mergedCard?.term.orEmpty()}'."
                    }
                    is SaveCardOutcome.DuplicateMatch -> {
                        val firstExisting = outcome.existingCards.firstOrNull()
                        if (firstExisting != null) {
                            pendingDuplicate =
                                PendingDuplicateDialog(
                                    candidate = candidate,
                                    photoUri = photoUri,
                                    existingCardId = firstExisting.id,
                                    existingTerm = firstExisting.term,
                                    existingSense = firstExisting.sense.orEmpty(),
                                )
                        }
                    }
                }
            }
            is CoreResult.Failure -> {
                statusNotice = "Không thể lưu thẻ: ${result.error}"
            }
        }
    }

    val isDarkStage = inputKind == AskInputKind.PHOTO
    val hasSheetResult = streamedSegments.isNotEmpty() || candidates.isNotEmpty() || isStreaming
    val latestSummaryTag =
        candidates.firstOrNull()?.term
            ?: lastAskedQuestion?.take(22)
            ?: "Câu trả lời"

    BoxWithConstraints(
        modifier =
            Modifier
                .fillMaxSize()
                .background(if (isDarkStage) WordwayColors.CameraDark else WordwayColors.CanvasCream),
    ) {
        val containerHeight = maxHeight

        // Stage content per AskInputKind (completely distinct: Photo viewfinder / Voice stage / Chat)
        when (inputKind) {
            AskInputKind.PHOTO -> {
                PhotoViewfinderStage(
                    cameraController = cameraController,
                    cameraAvailability = cameraAvailability,
                    useLiveViewfinder = useLiveViewfinder,
                    isCapturingPhoto = isCapturingPhoto,
                    photoBitmap = realPhotoBitmap,
                    selectedPhotoUri = selectedPhotoUri,
                    matchedFixture = matchedDemoFixture,
                    isStreaming = isStreaming,
                    flashActive = flashActive,
                    hasCollapsedResult = hasSheetResult && sheetDetent == AskSheetDetent.HIDDEN,
                    latestSummaryTag = latestSummaryTag,
                    scenarioHighlighted = showScenarioSheet || activeScenario != null,
                    onCameraAvailabilityChanged = { nextState -> cameraAvailability = nextState },
                    onRequestCameraPermission = {
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    },
                    onReturnToLiveCamera = {
                        useLiveViewfinder = true
                    },
                    onPickGallery = {
                        activeScenarioSession?.let { viewModel.completeScenarioSession(it.id) }
                        activeScenario = null
                        activeScenarioSession = null
                        useLiveViewfinder = false
                        onPickGalleryPhoto()
                    },
                    onCaptureAsk = {
                        if (isCapturingPhoto || isStreaming) return@PhotoViewfinderStage
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        flashActive = true
                        if (cameraAvailability == CameraAvailabilityState.LIVE_READY && useLiveViewfinder) {
                            scope.launch {
                                isCapturingPhoto = true
                                val capture =
                                    cameraController.capturePhoto(
                                        batterySaver = uiState.learner.batterySaver,
                                    )
                                isCapturingPhoto = false
                                val capturedUri = capture.photoUri
                                if (capturedUri != null) {
                                    onSelectPhotoUri(capturedUri)
                                    submitStreamingAsk(
                                        question = "Vật trong ảnh này tiếng Anh gọi là gì?",
                                        photoUri = capturedUri,
                                        origin = AskInputKind.PHOTO,
                                    )
                                } else {
                                    submitStreamingAsk(
                                        question = defaultQuestionForPhoto(),
                                        photoUri = selectedPhotoUri,
                                        origin = AskInputKind.PHOTO,
                                    )
                                }
                            }
                        } else {
                            submitStreamingAsk(
                                question = defaultQuestionForPhoto(),
                                photoUri = selectedPhotoUri,
                                origin = AskInputKind.PHOTO,
                            )
                        }
                    },
                    onOpenScenarios = { showScenarioSheet = true },
                    onSelectDemo = { fixture ->
                        activeScenarioSession?.let { viewModel.completeScenarioSession(it.id) }
                        activeScenario = null
                        activeScenarioSession = null
                        useLiveViewfinder = false
                        onResetFollowUp()
                        onSelectPhotoUri(fixture.photoUri)
                    },
                    onOpenAllDemos = { showDemoPickerSheet = true },
                    onReopenSheet = { sheetDetent = AskSheetDetent.HALF },
                )
            }

            AskInputKind.VOICE -> {
                VoiceAskStage(
                    uiState = uiState,
                    viewModel = viewModel,
                    activeScenario = activeScenario,
                    audioAvailability = audioAvailability,
                    micAmplitude = micAmplitude,
                    isListening = isListeningVoice,
                    isStreaming = isStreaming,
                    hasCollapsedResult = hasSheetResult && sheetDetent == AskSheetDetent.HIDDEN,
                    latestSummaryTag = latestSummaryTag,
                    onRequestMicPermission = {
                        audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onToggleVoice = { triggerVoiceCapture() },
                    onSpeakPrompt = { promptText ->
                        submitStreamingAsk(
                            question = promptText,
                            photoUri = null,
                            origin = AskInputKind.VOICE,
                        )
                    },
                    onOpenScenarios = { showScenarioSheet = true },
                    onReopenSheet = { sheetDetent = AskSheetDetent.HALF },
                )
            }

            AskInputKind.TEXT -> {
                TextChatAskStage(
                    chatTurns = chatTurns,
                    isStreaming = isStreaming,
                    streamingSegments = streamedSegments,
                    streamingQuestion = lastAskedQuestion,
                    statusNotice = statusNotice,
                    runtimeFallbackNotice = runtimeFallbackNotice,
                    onDismissRuntimeFallbackNotice = onDismissRuntimeFallbackNotice,
                    hasTtsWarning = ttsState.warnings.isNotEmpty(),
                    activeScenario = activeScenario,
                    chatInput = chatInput,
                    onChatInputChange = { chatInput = it },
                    attachedPhotoLabel =
                        if (activeScenario == null) friendlyPhotoTitle(attachedChatPhotoUri) else null,
                    onAttachPhoto = { showDemoPickerSheet = true },
                    onClearAttachedPhoto = { attachedChatPhotoUri = null },
                    onClearChat = {
                        chatTurns = emptyList()
                        streamedSegments = emptyList()
                        completedResponse = null
                        candidates = emptyList()
                        statusNotice = null
                        onResetFollowUp()
                    },
                    onDismissTtsWarning = { ttsOrchestrator.clearWarnings() },
                    onOpenScenarios = { showScenarioSheet = true },
                    onSend = { textToSend ->
                        val effectiveText = textToSend.trim()
                        if (effectiveText.isNotEmpty() && !isStreaming) {
                            chatInput = ""
                            submitStreamingAsk(
                                question = effectiveText,
                                photoUri = if (activeScenario == null) attachedChatPhotoUri else null,
                                origin = AskInputKind.TEXT,
                            )
                        }
                    },
                    onReplay = { resp, slow ->
                        scope.launch { ttsOrchestrator.replayResponse(resp, slow = slow) }
                    },
                    onSpeakWordByWord = { text, lang ->
                        scope.launch { ttsOrchestrator.speakWordByWord(text, lang) }
                    },
                    onStopTts = { ttsOrchestrator.stop() },
                    onSaveCandidate = { candidate ->
                        saveCandidate(
                            candidate = candidate,
                            photoUri = if (activeScenario == null) attachedChatPhotoUri else null,
                        )
                    },
                )
            }
        }

        // Fixed Top Header anchored identically across all 3 Ask input tabs (Nói | Ảnh | Gõ)
        AskFixedTopHeader(
            uiState = uiState,
            inputKind = inputKind,
            isDarkStage = isDarkStage,
            activeScenario = activeScenario,
            onSelectInputKind = { nextKind ->
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                inputKind = nextKind
                if (nextKind == AskInputKind.TEXT) {
                    sheetDetent = AskSheetDetent.HIDDEN
                }
            },
            onOpenSettings = onOpenSettings,
            onExitScenario = {
                activeScenarioSession?.let { viewModel.completeScenarioSession(it.id) }
                activeScenario = null
                activeScenarioSession = null
            },
            onDrainQueued = { scope.launch { viewModel.drainQueuedAsks() } },
            modifier = Modifier.align(Alignment.TopCenter),
        )

        // Real 3-snap draggable Results Sheet (used by Ảnh & Nói; drags smoothly to collapse to HIDDEN)
        if (inputKind != AskInputKind.TEXT) {
            DraggableAskResultsSheet(
                detent = sheetDetent,
                containerHeight = containerHeight,
                isStreaming = isStreaming,
                isVoiceOrigin = inputKind == AskInputKind.VOICE,
                askedQuestion = lastAskedQuestion,
                segments = streamedSegments,
                completedResponse = completedResponse,
                candidates = candidates,
                statusNotice = statusNotice,
                runtimeFallbackNotice = runtimeFallbackNotice,
                onDismissRuntimeFallbackNotice = onDismissRuntimeFallbackNotice,
                hasTtsWarning = ttsState.warnings.isNotEmpty(),
                onChangeDetent = { sheetDetent = it },
                onDismissTtsWarning = { ttsOrchestrator.clearWarnings() },
                onFollowUp = { suggestion ->
                    submitStreamingAsk(
                        question = suggestion,
                        photoUri = if (inputKind == AskInputKind.PHOTO) selectedPhotoUri else null,
                        origin = inputKind,
                    )
                },
                onReplay = { resp, slow ->
                    scope.launch { ttsOrchestrator.replayResponse(resp, slow = slow) }
                },
                onSpeakWordByWord = { text, lang ->
                    scope.launch { ttsOrchestrator.speakWordByWord(text, lang) }
                },
                onStopTts = { ttsOrchestrator.stop() },
                onSaveCandidate = { candidate ->
                    saveCandidate(
                        candidate = candidate,
                        photoUri = if (inputKind == AskInputKind.PHOTO) selectedPhotoUri else null,
                    )
                },
            )
        }

        WordwayCelebrationBurst(triggerKey = saveBurstNonce)
    }

    // Pattern A: Storybook Bottom Sheet for 12 Curated Scenarios
    if (showScenarioSheet) {
        WordwayBottomSheet(
            title = "Hội thoại tình huống",
            subtitle = "${curatedScenarios.size} kịch bản thực tế không cần ảnh — tập qua Nói hoặc Gõ",
            onDismissRequest = { showScenarioSheet = false },
            badgePose = WordwayMascotPose.MIC,
            headerTint = WordwayColors.HeroPeachBg,
            footer =
                if (activeScenario != null) {
                    {
                        WordwaySecondaryButton(
                            text = "Kết thúc tình huống hiện tại",
                            onClick = {
                                activeScenarioSession?.let { viewModel.completeScenarioSession(it.id) }
                                activeScenario = null
                                activeScenarioSession = null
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
                                when (val started = viewModel.startScenarioSession(scenario.code)) {
                                    is CoreResult.Success -> {
                                        activeScenario = scenario
                                        activeScenarioSession = started.value
                                        if (inputKind == AskInputKind.PHOTO) {
                                            inputKind = AskInputKind.VOICE
                                        }
                                        statusNotice = "Đã mở tình huống '${scenario.titleVi}'."
                                        showScenarioSheet = false
                                    }
                                    is CoreResult.Failure -> {
                                        statusNotice = "Không mở được tình huống: ${started.error}"
                                        showScenarioSheet = false
                                    }
                                }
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
                                    if (isCurrent) WordwayColors.ActionOrangePrimary else WordwayColors.SurfaceElevated,
                                ).border(1.dp, WordwayColors.BorderTonal, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayIcon(
                            glyph = if (isCurrent) WordwayIconGlyph.CHECK else WordwayIconGlyph.SCENARIOS,
                            tint = if (isCurrent) WordwayColors.InkOnDark else WordwayColors.ActionOrangePrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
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

    // Pattern A: Storybook Bottom Sheet for Offline Demo Photos / Attaching a Photo
    if (showDemoPickerSheet) {
        WordwayBottomSheet(
            title = if (inputKind == AskInputKind.TEXT) "Đính kèm ảnh hỏi đáp" else "Chọn ảnh thử nhanh",
            subtitle = "Trải nghiệm nhận diện từ vựng ngoại tuyến tức thì hoặc chọn ảnh từ máy",
            onDismissRequest = { showDemoPickerSheet = false },
            badgePose = WordwayMascotPose.CAMERA,
            headerTint = WordwayColors.HeroMintBg,
            footer = {
                WordwayPrimaryButton(
                    text = "Chọn ảnh từ thư viện máy",
                    icon = WordwayIconGlyph.PHOTO,
                    onClick = {
                        showDemoPickerSheet = false
                        if (inputKind == AskInputKind.TEXT) {
                            pendingGalleryForChat = true
                        }
                        onPickGalleryPhoto()
                    },
                    tone = WordwayButtonTone.BURNT_ORANGE,
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
        ) {
            OfflineDemoBundle.demoPrompts.forEach { fixture ->
                val currentUri = if (inputKind == AskInputKind.TEXT) attachedChatPhotoUri else selectedPhotoUri
                val isSelected = currentUri == fixture.photoUri
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (isSelected) WordwayColors.HeroMintBg else WordwayColors.CanvasCream)
                            .border(
                                if (isSelected) 2.dp else 1.5.dp,
                                if (isSelected) WordwayColors.ActionGreenPrimary else WordwayColors.BorderCrisp,
                                RoundedCornerShape(18.dp),
                            ).clickable {
                                if (inputKind == AskInputKind.TEXT) {
                                    attachedChatPhotoUri = fixture.photoUri
                                    if (chatInput.isBlank()) chatInput = fixture.questionText
                                } else {
                                    activeScenarioSession?.let { viewModel.completeScenarioSession(it.id) }
                                    activeScenario = null
                                    activeScenarioSession = null
                                    useLiveViewfinder = false
                                    onResetFollowUp()
                                    onSelectPhotoUri(fixture.photoUri)
                                }
                                showDemoPickerSheet = false
                            }.padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (isSelected) WordwayColors.ActionGreenPrimary else WordwayColors.SurfaceElevated,
                                ).border(1.dp, WordwayColors.BorderCrisp, RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayIcon(
                            glyph = if (isSelected) WordwayIconGlyph.CHECK else WordwayIconGlyph.CAMERA,
                            tint = if (isSelected) WordwayColors.InkOnDark else WordwayColors.ActionGreenPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        WordwayText(
                            text = fixture.title.substringBefore(" (").trim(),
                            style = WordwayDesign.typography.titleSmall,
                            color = WordwayColors.InkPrimary,
                        )
                        WordwayText(
                            text = fixture.questionText,
                            style = WordwayDesign.typography.bodySmall,
                            color = WordwayColors.InkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    WordwayPillTag(
                        text = "${fixture.cardCandidates.size} thẻ",
                        background = WordwayColors.SurfaceTonal,
                        contentColor = WordwayColors.ActionOrangePrimary,
                    )
                }
            }
        }
    }

    // Pattern B: Storybook Floating Dialog for Duplicate Term Resolution
    val dup = pendingDuplicate
    if (dup != null) {
        WordwayDialog(
            title = "Từ '${dup.existingTerm}' đã có trong bộ thẻ",
            onDismissRequest = { pendingDuplicate = null },
            confirmText = "Thêm ảnh vào thẻ cũ",
            onConfirm = {
                saveCandidate(
                    candidate = dup.candidate,
                    photoUri = dup.photoUri,
                    resolution = DuplicateResolution.MergeIntoExisting(dup.existingCardId),
                )
                pendingDuplicate = null
            },
            confirmTone = WordwayButtonTone.SUCCESS,
            dismissText = "Tạo thẻ nghĩa mới",
            onDismissAction = {
                saveCandidate(
                    candidate = dup.candidate,
                    photoUri = dup.photoUri,
                    resolution = DuplicateResolution.CreateSeparateSense,
                )
                pendingDuplicate = null
            },
            badgePose = WordwayMascotPose.CARDS,
            headerTint = WordwayColors.HeroPeachBg,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(WordwayColors.CanvasCream)
                            .border(1.dp, WordwayColors.BorderCrisp, RoundedCornerShape(14.dp))
                            .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    WordwayText(
                        text = "Thẻ sẵn có",
                        style = WordwayDesign.typography.labelChip,
                        color = WordwayColors.InkTertiary,
                    )
                    WordwayText(
                        text = dup.existingSense.ifBlank { "(Chưa có nghĩa)" },
                        style = WordwayDesign.typography.titleSmall,
                        color = WordwayColors.InkPrimary,
                    )
                }
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(WordwayColors.HeroPeachBg)
                            .border(1.dp, WordwayColors.BorderTonal, RoundedCornerShape(14.dp))
                            .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    WordwayText(
                        text = "Nghĩa mới gợi ý",
                        style = WordwayDesign.typography.labelChip,
                        color = WordwayColors.ActionOrangePrimary,
                    )
                    WordwayText(
                        text = dup.candidate.sense,
                        style = WordwayDesign.typography.titleSmall,
                        color = WordwayColors.InkPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun AskFixedTopHeader(
    uiState: WordwayUiState,
    inputKind: AskInputKind,
    isDarkStage: Boolean,
    activeScenario: CuratedScenario?,
    onSelectInputKind: (AskInputKind) -> Unit,
    onOpenSettings: () -> Unit,
    onExitScenario: () -> Unit,
    onDrainQueued: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val isOffline = uiState.processingMode == ProcessingMode.OFFLINE
            val statusLabel =
                when {
                    isOffline && !uiState.isOfflineCoreReady -> "Bản thử ngoại tuyến"
                    isOffline -> "Ngoại tuyến"
                    else -> "AI đám mây"
                }
            HeaderStatusPill(
                dotColor = if (isOffline) WordwayColors.BrandGreen else WordwayColors.BrandTangerine,
                text = statusLabel,
                dark = isDarkStage,
                onClick = onOpenSettings,
            )
            val trackChip =
                uiState.activeTrack?.let {
                    "${it.targetLanguage.isoCode.uppercase()} · ${it.level.name}"
                } ?: "EN · A2"
            HeaderStatusPill(
                dotColor = null,
                text = trackChip,
                dark = isDarkStage,
                onClick = onOpenSettings,
            )
        }

        // Fixed-position 3-way input selector (Nói | Ảnh | Gõ) — identical Y coordinate on all 3 tabs
        Row(
            modifier =
                Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (isDarkStage) WordwayColors.CameraGlass else WordwayColors.SurfaceTrack)
                    .border(
                        1.5.dp,
                        if (isDarkStage) WordwayColors.CameraGlassStroke else WordwayColors.BorderCrisp,
                        RoundedCornerShape(999.dp),
                    ).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AskInputKind.entries.forEach { kind ->
                val selected = kind == inputKind
                val activeBg =
                    when {
                        selected && isDarkStage -> WordwayColors.BrandTangerine
                        selected -> WordwayColors.ActionOrangePrimary
                        else -> Color.Transparent
                    }
                val textColor =
                    when {
                        selected && isDarkStage -> WordwayColors.InkPrimary
                        selected -> WordwayColors.InkOnDark
                        isDarkStage -> WordwayColors.InkOnDark.copy(alpha = 0.86f)
                        else -> WordwayColors.InkSecondary
                    }
                Box(
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(activeBg)
                            .clickable { onSelectInputKind(kind) }
                            .padding(horizontal = 20.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    WordwayText(
                        text = kind.labelVi,
                        style = WordwayDesign.typography.labelChip,
                        fontWeight = FontWeight.Bold,
                        color = textColor,
                    )
                }
            }
        }

        if (activeScenario != null) {
            Row(
                modifier =
                    Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (isDarkStage) WordwayColors.CameraGlass else WordwayColors.HeroPeachBg)
                        .border(
                            1.dp,
                            if (isDarkStage) WordwayColors.BrandTangerine else WordwayColors.BorderTonal,
                            RoundedCornerShape(999.dp),
                        ).clickable(onClick = onExitScenario)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier.size(8.dp).clip(CircleShape).background(WordwayColors.BrandTangerine),
                )
                WordwayText(
                    text = "Tình huống: ${activeScenario.titleVi} · Thoát",
                    style = WordwayDesign.typography.labelChip,
                    color = if (isDarkStage) WordwayColors.InkOnDark else WordwayColors.InkWarmBrown,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (uiState.queuedAskCount > 0) {
            HeaderStatusPill(
                dotColor = WordwayColors.BrandTangerine,
                text = "${uiState.queuedAskCount} câu hỏi chờ gửi · Gửi lại",
                dark = isDarkStage,
                onClick = onDrainQueued,
            )
        }
    }
}

@Composable
private fun PhotoViewfinderStage(
    cameraController: AndroidCameraController,
    cameraAvailability: CameraAvailabilityState,
    useLiveViewfinder: Boolean,
    isCapturingPhoto: Boolean,
    photoBitmap: ImageBitmap?,
    selectedPhotoUri: String?,
    matchedFixture: DemoPromptFixture?,
    isStreaming: Boolean,
    flashActive: Boolean,
    hasCollapsedResult: Boolean,
    latestSummaryTag: String,
    scenarioHighlighted: Boolean,
    onCameraAvailabilityChanged: (CameraAvailabilityState) -> Unit,
    onRequestCameraPermission: () -> Unit,
    onReturnToLiveCamera: () -> Unit,
    onPickGallery: () -> Unit,
    onCaptureAsk: () -> Unit,
    onOpenScenarios: () -> Unit,
    onSelectDemo: (DemoPromptFixture) -> Unit,
    onOpenAllDemos: () -> Unit,
    onReopenSheet: () -> Unit,
) {
    val flashAlpha by animateFloatAsState(
        targetValue = if (flashActive) 0.36f else 0f,
        animationSpec = tween(160),
        label = "cameraFlash",
    )
    val showLiveCamera = cameraAvailability == CameraAvailabilityState.LIVE_READY && useLiveViewfinder
    val needsCameraPermission =
        cameraAvailability == CameraAvailabilityState.PERMISSION_REQUIRED ||
            cameraAvailability == CameraAvailabilityState.PERMISSION_DENIED

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(WordwayColors.CameraDark),
    ) {
        // Full-bleed CameraX live viewfinder OR picked real photo OR warm radial Studio preview
        if (showLiveCamera) {
            WordwayLiveCameraPreview(
                controller = cameraController,
                onAvailabilityChanged = onCameraAvailabilityChanged,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(WordwayColors.CameraDark.copy(alpha = 0.72f), Color.Transparent),
                            ),
                        ),
            )
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(320.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, WordwayColors.CameraDark.copy(alpha = 0.88f)),
                            ),
                        ),
            )
        } else if (photoBitmap != null) {
            Image(
                bitmap = photoBitmap,
                contentDescription = "Ảnh trong khung ngắm",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            // Soft top & bottom dark scrims so floating pills & shutter always pop cleanly
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(WordwayColors.CameraDark.copy(alpha = 0.72f), Color.Transparent),
                            ),
                        ),
            )
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(320.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, WordwayColors.CameraDark.copy(alpha = 0.88f)),
                            ),
                        ),
            )
        } else {
            // Illustrated Studio Viewfinder Backdrop
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRect(
                    brush =
                        Brush.radialGradient(
                            colors =
                                listOf(
                                    Color(0xFF2B2019),
                                    Color(0xFF1A1410),
                                    WordwayColors.CameraDark,
                                ),
                            center = Offset(size.width * 0.5f, size.height * 0.42f),
                            radius = size.maxDimension * 0.62f,
                        ),
                )
            }
        }

        // Crisp focus viewfinder brackets framing the center
        Canvas(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(start = 26.dp, end = 26.dp, top = 128.dp, bottom = 278.dp),
        ) {
            val arm = 28.dp.toPx()
            val stroke = 2.4.dp.toPx()
            val c = WordwayColors.InkOnDark.copy(alpha = 0.56f)
            drawLine(c, Offset(0f, 0f), Offset(arm, 0f), stroke, StrokeCap.Round)
            drawLine(c, Offset(0f, 0f), Offset(0f, arm), stroke, StrokeCap.Round)
            drawLine(c, Offset(size.width - arm, 0f), Offset(size.width, 0f), stroke, StrokeCap.Round)
            drawLine(c, Offset(size.width, 0f), Offset(size.width, arm), stroke, StrokeCap.Round)
            drawLine(c, Offset(0f, size.height), Offset(arm, size.height), stroke, StrokeCap.Round)
            drawLine(c, Offset(0f, size.height - arm), Offset(0f, size.height), stroke, StrokeCap.Round)
            drawLine(
                c,
                Offset(size.width - arm, size.height),
                Offset(size.width, size.height),
                stroke,
                StrokeCap.Round,
            )
            drawLine(
                c,
                Offset(size.width, size.height - arm),
                Offset(size.width, size.height),
                stroke,
                StrokeCap.Round,
            )
        }

        // Centerpiece Studio subject card when using demo fixture or idle studio (never covers live camera!)
        if (!showLiveCamera && photoBitmap == null) {
            val subjectTitle =
                matchedFixture?.title?.substringBefore(" (")?.trim()
                    ?: if (!selectedPhotoUri.isNullOrBlank()) "Ảnh đã sẵn sàng" else "Khung ngắm Wordway"
            val subjectSubtitle =
                when {
                    isStreaming -> "Bé Cam đang nhận diện & soạn giải thích..."
                    matchedFixture != null -> "Ảnh mẫu ngoại tuyến · Nhấn Chụp để hỏi ngay"
                    else -> "Chọn ảnh từ thư viện hoặc chọn ảnh mẫu bên dưới"
                }
            Column(
                modifier =
                    Modifier
                        .align(Alignment.Center)
                        .offset(y = (-44).dp)
                        .padding(horizontal = 42.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(134.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF2C221B).copy(alpha = 0.85f))
                            .border(1.5.dp, WordwayColors.BrandTangerine.copy(alpha = 0.48f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    WordwayMascotView(
                        pose = WordwayMascotPose.CAMERA,
                        height = 96.dp,
                        animated = true,
                        showShadow = false,
                    )
                }
                Box(
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(WordwayColors.CameraGlass)
                            .border(1.dp, WordwayColors.BrandTangerine.copy(alpha = 0.55f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 16.dp, vertical = 7.dp),
                ) {
                    WordwayText(
                        text = subjectTitle,
                        style = WordwayDesign.typography.titleMedium,
                        color = WordwayColors.InkOnDark,
                    )
                }
                WordwayText(
                    text = subjectSubtitle,
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkOnDark.copy(alpha = 0.78f),
                    textAlign = TextAlign.Center,
                )
                if (needsCameraPermission) {
                    Row(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(WordwayColors.CameraGlass)
                                .border(1.5.dp, WordwayColors.BrandTangerine, RoundedCornerShape(999.dp))
                                .clickable(onClick = onRequestCameraPermission)
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.CAMERA,
                            tint = WordwayColors.BrandTangerine,
                            modifier = Modifier.size(16.dp),
                        )
                        WordwayText(
                            text = "Bật camera thật",
                            style = WordwayDesign.typography.labelChip,
                            fontWeight = FontWeight.Bold,
                            color = WordwayColors.InkOnDark,
                        )
                    }
                } else if (cameraAvailability == CameraAvailabilityState.UNAVAILABLE) {
                    Box(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(WordwayColors.CameraGlass)
                                .border(1.dp, WordwayColors.CameraGlassStroke, RoundedCornerShape(999.dp))
                                .padding(horizontal = 13.dp, vertical = 6.dp),
                    ) {
                        WordwayText(
                            text = "Bé Cam Studio · Khung ngắm ngoại tuyến",
                            style = WordwayDesign.typography.labelNav,
                            color = WordwayColors.InkOnDark.copy(alpha = 0.80f),
                        )
                    }
                }
            }
        }

        // Bottom Floating Camera Controls (zero chat input!)
        Column(
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 104.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (hasCollapsedResult) {
                Row(
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(WordwayColors.HeroPeachBg)
                            .border(1.5.dp, WordwayColors.BrandTangerine, RoundedCornerShape(999.dp))
                            .clickable(onClick = onReopenSheet)
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    WordwayIcon(
                        glyph = WordwayIconGlyph.SPARKLE,
                        tint = WordwayColors.ActionOrangePrimary,
                        modifier = Modifier.size(15.dp),
                    )
                    WordwayText(
                        text = "Xem lại câu trả lời · $latestSummaryTag",
                        style = WordwayDesign.typography.labelChip,
                        color = WordwayColors.InkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    WordwayIcon(
                        glyph = WordwayIconGlyph.CHEVRON_UP,
                        tint = WordwayColors.ActionOrangePrimary,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }

            // Compact 1-row frosted offline demo strip (+ quick toggle back to live camera when ready)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (cameraAvailability == CameraAvailabilityState.LIVE_READY && !useLiveViewfinder) {
                    Row(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(WordwayColors.BrandTangerine)
                                .border(1.dp, WordwayColors.BrandTangerineBorder, RoundedCornerShape(999.dp))
                                .clickable(onClick = onReturnToLiveCamera)
                                .padding(horizontal = 13.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.CAMERA,
                            tint = WordwayColors.InkPrimary,
                            modifier = Modifier.size(14.dp),
                        )
                        WordwayText(
                            text = "Camera trực tiếp",
                            style = WordwayDesign.typography.labelChip,
                            color = WordwayColors.InkPrimary,
                            maxLines = 1,
                        )
                    }
                } else if (needsCameraPermission && photoBitmap != null) {
                    Row(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(WordwayColors.CameraGlass)
                                .border(1.dp, WordwayColors.BrandTangerine, RoundedCornerShape(999.dp))
                                .clickable(onClick = onRequestCameraPermission)
                                .padding(horizontal = 13.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.CAMERA,
                            tint = WordwayColors.BrandTangerine,
                            modifier = Modifier.size(14.dp),
                        )
                        WordwayText(
                            text = "Bật camera thật",
                            style = WordwayDesign.typography.labelChip,
                            color = WordwayColors.InkOnDark,
                            maxLines = 1,
                        )
                    }
                }
                OfflineDemoBundle.demoPrompts.take(4).forEach { fixture ->
                    val picked = !showLiveCamera && selectedPhotoUri == fixture.photoUri
                    Row(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    if (picked) WordwayColors.BrandTangerine else WordwayColors.CameraGlass,
                                ).border(
                                    1.dp,
                                    if (picked) WordwayColors.BrandTangerineBorder else WordwayColors.CameraGlassStroke,
                                    RoundedCornerShape(999.dp),
                                ).clickable { onSelectDemo(fixture) }
                                .padding(horizontal = 13.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        WordwayText(
                            text = fixture.title.substringBefore(" (").trim(),
                            style = WordwayDesign.typography.labelChip,
                            color = if (picked) WordwayColors.InkPrimary else WordwayColors.InkOnDark,
                            maxLines = 1,
                        )
                    }
                }
                Row(
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(WordwayColors.CameraGlass)
                            .border(1.dp, WordwayColors.CameraGlassStroke, RoundedCornerShape(999.dp))
                            .clickable(onClick = onOpenAllDemos)
                            .padding(horizontal = 13.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    WordwayText(
                        text = "Ảnh mẫu",
                        style = WordwayDesign.typography.labelChip,
                        color = WordwayColors.BrandTangerine,
                    )
                }
            }

            // Ergonomic 3-control camera row: Gallery | Double-Ring Shutter | Scenarios
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Gallery button
                Box(
                    modifier =
                        Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(WordwayColors.CameraGlass)
                            .border(
                                1.5.dp,
                                WordwayColors.InkOnDark.copy(alpha = 0.55f),
                                RoundedCornerShape(16.dp),
                            ).clickable(onClick = onPickGallery),
                    contentAlignment = Alignment.Center,
                ) {
                    WordwayIcon(
                        glyph = WordwayIconGlyph.PHOTO,
                        tint = WordwayColors.InkOnDark,
                        modifier = Modifier.size(22.dp),
                    )
                }

                // 80dp Double-Ring Tactile Shutter
                val shutterInteraction = remember { MutableInteractionSource() }
                val shutterPressed by shutterInteraction.collectIsPressedAsState()
                val shutterBusy = isStreaming || isCapturingPhoto
                val innerScale by animateFloatAsState(
                    targetValue = if (shutterPressed) 0.87f else 1f,
                    animationSpec = spring(dampingRatio = 0.55f, stiffness = 500f),
                    label = "shutterScale",
                )
                Box(
                    modifier =
                        Modifier
                            .size(80.dp)
                            .clip(CircleShape)
                            .border(
                                width = 3.5.dp,
                                color = if (shutterBusy) WordwayColors.BrandTangerine else WordwayColors.InkOnDark,
                                shape = CircleShape,
                            ).padding(6.dp)
                            .clickable(
                                interactionSource = shutterInteraction,
                                indication = null,
                                enabled = !shutterBusy,
                                onClick = onCaptureAsk,
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .scale(innerScale)
                                .clip(CircleShape)
                                .background(
                                    if (shutterBusy) WordwayColors.BrandTangerine else WordwayColors.InkOnDark,
                                ),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayText(
                            text = if (shutterBusy) "..." else "Chụp",
                            style = WordwayDesign.typography.labelButton,
                            color = WordwayColors.CameraDark,
                        )
                    }
                }

                // Scenarios button
                Box(
                    modifier =
                        Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(
                                if (scenarioHighlighted) WordwayColors.BrandTangerine else WordwayColors.CameraGlass,
                            ).border(1.5.dp, WordwayColors.CameraGlassStroke, CircleShape)
                            .clickable(onClick = onOpenScenarios),
                    contentAlignment = Alignment.Center,
                ) {
                    WordwayIcon(
                        glyph = WordwayIconGlyph.SCENARIOS,
                        tint = if (scenarioHighlighted) WordwayColors.InkPrimary else WordwayColors.InkOnDark,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }

        if (flashAlpha > 0.01f) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(Color.White.copy(alpha = flashAlpha)),
            )
        }
    }
}

@Composable
private fun VoiceAskStage(
    uiState: WordwayUiState,
    viewModel: WordwayViewModel,
    activeScenario: CuratedScenario?,
    audioAvailability: AudioCaptureAvailability,
    micAmplitude: Float,
    isListening: Boolean,
    isStreaming: Boolean,
    hasCollapsedResult: Boolean,
    latestSummaryTag: String,
    onRequestMicPermission: () -> Unit,
    onToggleVoice: () -> Unit,
    onSpeakPrompt: (String) -> Unit,
    onOpenScenarios: () -> Unit,
    onReopenSheet: () -> Unit,
) {
    val quickVoicePrompts =
        remember {
            listOf(
                "Cái cốc này tiếng Anh gọi là gì?",
                "Đôi đũa này gọi là gì?",
                "Thực đơn này có những món gì?",
            )
        }

    Box(modifier = Modifier.fillMaxSize()) {
        WordwaySceneryBackdrop(showMeadowHills = true)

        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(top = 122.dp, bottom = 104.dp, start = 20.dp, end = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            if (activeScenario != null) {
                val targetLang = uiState.activeTrack?.targetLanguage
                val asrNote =
                    if (targetLang != null &&
                        viewModel.offlineAsrStrategyFor(targetLang) ==
                        OfflineAsrStrategy.OS_OFFLINE_OR_KEYBOARD_FALLBACK
                    ) {
                        " · Dùng nhận dạng giọng nói hệ thống hoặc chuyển sang Gõ."
                    } else {
                        ""
                    }
                WordwayCard(
                    cornerRadius = 20.dp,
                    containerColor = WordwayColors.HeroPeachBg,
                    borderColor = WordwayColors.BorderTonal,
                    contentPadding = PaddingValues(14.dp),
                ) {
                    WordwayText(
                        text = activeScenario.titleVi,
                        style = WordwayDesign.typography.titleMedium,
                        color = WordwayColors.InkPrimary,
                    )
                    WordwayText(
                        text = "${activeScenario.objectiveVi} (${activeScenario.maxTurns} lượt)$asrNote",
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.InkSecondary,
                    )
                }
            } else {
                Spacer(Modifier.height(4.dp))
            }

            // Center Voice Studio: Bé Cam MIC + Pulsing Mic Orb (zero text field!)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                WordwayMascotView(
                    pose = WordwayMascotPose.MIC,
                    height = 106.dp,
                    animated = true,
                    showShadow = true,
                )
                WordwayText(
                    text =
                        when {
                            isListening -> "Đang lắng nghe bạn nói..."
                            isStreaming -> "Bé Cam đang soạn giải thích..."
                            else -> "Chạm micro để hỏi bằng giọng nói"
                        },
                    style = WordwayDesign.typography.headlineSmall,
                    color = WordwayColors.InkPrimary,
                    textAlign = TextAlign.Center,
                )
                WordwayText(
                    text =
                        when {
                            isListening -> "Chạm lại lần nữa để gửi ngay câu hỏi"
                            activeScenario != null -> "Gợi ý: \"${activeScenario.starterQuestionVi}\""
                            else -> "Hỏi tự nhiên bằng tiếng Việt, Wordway trả lời song ngữ tức thì"
                        },
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
                Spacer(Modifier.height(4.dp))
                val animatedLevelScale by animateFloatAsState(
                    targetValue = if (isListening) (1f + micAmplitude * 0.28f) else 1f,
                    animationSpec = tween(90),
                    label = "voiceMicLevel",
                )
                Box(contentAlignment = Alignment.Center) {
                    if (isListening) {
                        Box(
                            modifier =
                                Modifier
                                    .size(138.dp)
                                    .scale(animatedLevelScale)
                                    .clip(CircleShape)
                                    .background(WordwayColors.BrandTangerine.copy(alpha = 0.22f)),
                        )
                    }
                    WordwayPulsingOrb(
                        glyph = WordwayIconGlyph.MIC,
                        onClick = onToggleVoice,
                        isPulsing = isListening || isStreaming,
                        orbSize = 96.dp,
                    )
                }
                if (audioAvailability == AudioCaptureAvailability.PERMISSION_REQUIRED && !isListening) {
                    WordwayTonalChip(
                        text = "Bật micro thật",
                        icon = WordwayIconGlyph.MIC,
                        selected = false,
                        onClick = onRequestMicPermission,
                    )
                }
            }

            // Quick spoken starter chips + Scenarios drawer trigger
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (hasCollapsedResult) {
                    Row(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(WordwayColors.HeroPeachBg)
                                .border(1.5.dp, WordwayColors.ActionOrangePrimary, RoundedCornerShape(999.dp))
                                .clickable(onClick = onReopenSheet)
                                .padding(horizontal = 16.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.SPARKLE,
                            tint = WordwayColors.ActionOrangePrimary,
                            modifier = Modifier.size(15.dp),
                        )
                        WordwayText(
                            text = "Xem lại câu trả lời · $latestSummaryTag",
                            style = WordwayDesign.typography.labelChip,
                            color = WordwayColors.InkPrimary,
                            maxLines = 1,
                        )
                        WordwayIcon(
                            glyph = WordwayIconGlyph.CHEVRON_UP,
                            tint = WordwayColors.ActionOrangePrimary,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
                WordwayText(
                    text = "Chạm nhanh câu hỏi mẫu",
                    style = WordwayDesign.typography.labelChip,
                    color = WordwayColors.InkTertiary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    quickVoicePrompts.forEach { prompt ->
                        WordwayTonalChip(
                            text = prompt,
                            selected = false,
                            onClick = { onSpeakPrompt(prompt) },
                        )
                    }
                }
                WordwaySecondaryButton(
                    text = "Chọn hội thoại tình huống (12)",
                    icon = WordwayIconGlyph.SCENARIOS,
                    onClick = onOpenScenarios,
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun TextChatAskStage(
    chatTurns: List<AskChatTurn>,
    isStreaming: Boolean,
    streamingSegments: List<ResponseSegment>,
    streamingQuestion: String?,
    statusNotice: String?,
    runtimeFallbackNotice: String?,
    onDismissRuntimeFallbackNotice: () -> Unit,
    hasTtsWarning: Boolean,
    activeScenario: CuratedScenario?,
    chatInput: String,
    onChatInputChange: (String) -> Unit,
    attachedPhotoLabel: String?,
    onAttachPhoto: () -> Unit,
    onClearAttachedPhoto: () -> Unit,
    onClearChat: () -> Unit,
    onDismissTtsWarning: () -> Unit,
    onOpenScenarios: () -> Unit,
    onSend: (String) -> Unit,
    onReplay: (Response, Boolean) -> Unit,
    onSpeakWordByWord: (String, LanguageCode) -> Unit,
    onStopTts: () -> Unit,
    onSaveCandidate: (CardCandidate) -> Unit,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(chatTurns.size, isStreaming, streamingSegments.size) {
        val lastIdx = listState.layoutInfo.totalItemsCount - 1
        if (lastIdx >= 0) {
            listState.animateScrollToItem(lastIdx)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        WordwaySceneryBackdrop(showMeadowHills = false)

        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(top = if (activeScenario != null) 144.dp else 108.dp)
                    .imePadding(),
        ) {
            // Optional session bar when turns exist
            if (chatTurns.isNotEmpty()) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayPillTag(
                        text = "Phiên hỏi đáp · ${chatTurns.size} lượt",
                        background = WordwayColors.SurfaceElevated,
                        contentColor = WordwayColors.InkSecondary,
                    )
                    WordwayTonalChip(
                        text = "Làm mới",
                        icon = WordwayIconGlyph.REFRESH,
                        selected = false,
                        onClick = onClearChat,
                    )
                }
            }

            // Scrollable multi-turn chat log
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (chatTurns.isEmpty() && !isStreaming) {
                    item {
                        WordwayCard(
                            cornerRadius = 26.dp,
                            containerColor = WordwayColors.HeroPeachBg,
                            borderColor = WordwayColors.BorderTonal,
                            contentPadding = PaddingValues(20.dp),
                            showBottomLip = true,
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                WordwayMascotView(
                                    pose = WordwayMascotPose.BOOK,
                                    height = 88.dp,
                                    animated = true,
                                    showShadow = true,
                                )
                                WordwayText(
                                    text = "Khung chat học từ song ngữ",
                                    style = WordwayDesign.typography.headlineSmall,
                                    textAlign = TextAlign.Center,
                                )
                                WordwayText(
                                    text =
                                        "Gõ câu hỏi tiếng Việt hoặc từ vựng cần tra. " +
                                            "Wordway giải thích ngắn gọn và gợi ý thẻ lưu ngay.",
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.InkSecondary,
                                    textAlign = TextAlign.Center,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OfflineDemoBundle.demoPrompts.take(3).forEach { fixture ->
                                        WordwayTonalChip(
                                            text = fixture.questionText,
                                            selected = false,
                                            onClick = { onSend(fixture.questionText) },
                                        )
                                    }
                                }
                                WordwaySecondaryButton(
                                    text = "Mở hội thoại tình huống (12)",
                                    icon = WordwayIconGlyph.SCENARIOS,
                                    onClick = onOpenScenarios,
                                    compact = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }

                items(chatTurns, key = { it.id }) { turn ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // Right-aligned Learner bubble
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            val learnerShape =
                                RoundedCornerShape(
                                    topStart = 20.dp,
                                    topEnd = 20.dp,
                                    bottomStart = 20.dp,
                                    bottomEnd = 6.dp,
                                )
                            Column(
                                modifier =
                                    Modifier
                                        .widthIn(max = 286.dp)
                                        .clip(learnerShape)
                                        .background(WordwayColors.HeroPeachBg)
                                        .border(1.5.dp, WordwayColors.BorderTonal, learnerShape)
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (!turn.photoLabel.isNullOrBlank()) {
                                    WordwayText(
                                        text = "Ảnh: ${turn.photoLabel}",
                                        style = WordwayDesign.typography.labelChip,
                                        color = WordwayColors.ActionOrangePrimary,
                                    )
                                }
                                WordwayText(
                                    text = turn.question,
                                    style = WordwayDesign.typography.bodyLarge,
                                    color = WordwayColors.InkPrimary,
                                )
                            }
                        }

                        // Left-aligned Wordway bilingual response + candidate cards
                        if (turn.segments.isNotEmpty()) {
                            BilingualResponseCard(
                                segments = turn.segments,
                                completedResponse = turn.response,
                                onFollowUp = { suggestion -> onSend(suggestion) },
                                onReplay = onReplay,
                                onSpeakWordByWord = onSpeakWordByWord,
                                onStopTts = onStopTts,
                            )
                        }
                        turn.candidates.forEach { candidate ->
                            CandidateSuggestionCard(
                                candidate = candidate,
                                onSave = { onSaveCandidate(candidate) },
                                onSpeak = {
                                    onSpeakWordByWord(
                                        candidate.term,
                                        LanguageCode.fromIsoCode(candidate.targetLanguage.isoCode),
                                    )
                                },
                            )
                        }
                    }
                }

                if (isStreaming) {
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (!streamingQuestion.isNullOrBlank()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .widthIn(max = 280.dp)
                                                .clip(RoundedCornerShape(20.dp))
                                                .background(WordwayColors.HeroPeachBg)
                                                .border(1.5.dp, WordwayColors.BorderTonal, RoundedCornerShape(20.dp))
                                                .padding(horizontal = 14.dp, vertical = 10.dp),
                                    ) {
                                        WordwayText(
                                            text = streamingQuestion,
                                            style = WordwayDesign.typography.bodyLarge,
                                        )
                                    }
                                }
                            }
                            WordwayMascotThinkingBanner(
                                text = "Bé Cam đang soạn giải thích song ngữ...",
                                pose = WordwayMascotPose.BOOK,
                                progress = 0.72f,
                            )
                            if (streamingSegments.isNotEmpty()) {
                                BilingualResponseCard(
                                    segments = streamingSegments,
                                    completedResponse = null,
                                    onFollowUp = {},
                                    onReplay = onReplay,
                                    onSpeakWordByWord = onSpeakWordByWord,
                                    onStopTts = onStopTts,
                                )
                            }
                        }
                    }
                }

                if (runtimeFallbackNotice != null) {
                    item {
                        WordwayNoticeBanner(
                            text = runtimeFallbackNotice,
                            isError = false,
                            actionLabel = "Đóng",
                            onAction = onDismissRuntimeFallbackNotice,
                        )
                    }
                }

                if (statusNotice != null) {
                    item { WordwayNoticeBanner(text = statusNotice) }
                }

                if (hasTtsWarning) {
                    item {
                        WordwayNoticeBanner(
                            text = "Chưa tải đủ gói giọng đọc thiết bị — đang dùng giọng mặc định.",
                            isError = false,
                            actionLabel = "Đóng",
                            onAction = onDismissTtsWarning,
                        )
                    }
                }
            }

            // Pinned Chat Composer Bar (ONLY shown in Gõ tab!)
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 100.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!attachedPhotoLabel.isNullOrBlank()) {
                    Row(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(WordwayColors.HeroMintBg)
                                .border(
                                    1.dp,
                                    WordwayColors.ActionGreenPrimary.copy(alpha = 0.45f),
                                    RoundedCornerShape(999.dp),
                                ).padding(start = 12.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.PHOTO,
                            tint = WordwayColors.ActionGreenPrimary,
                            modifier = Modifier.size(14.dp),
                        )
                        WordwayText(
                            text = "Ảnh đính kèm: $attachedPhotoLabel",
                            style = WordwayDesign.typography.labelChip,
                            color = WordwayColors.InkPrimary,
                        )
                        Box(
                            modifier =
                                Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(WordwayColors.SurfaceElevated)
                                    .clickable(onClick = onClearAttachedPhoto),
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayIcon(
                                glyph = WordwayIconGlyph.CLOSE,
                                tint = WordwayColors.InkSecondary,
                                modifier = Modifier.size(11.dp),
                            )
                        }
                    }
                }

                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(24.dp))
                            .background(WordwayColors.SurfaceElevated)
                            .border(1.5.dp, WordwayColors.BorderCrisp, RoundedCornerShape(24.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (activeScenario == null) {
                        Box(
                            modifier =
                                Modifier
                                    .size(42.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (attachedPhotoLabel != null) {
                                            WordwayColors.HeroMintBg
                                        } else {
                                            WordwayColors.CanvasCream
                                        },
                                    ).border(1.dp, WordwayColors.BorderCrisp, CircleShape)
                                    .clickable(onClick = onAttachPhoto),
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayIcon(
                                glyph = WordwayIconGlyph.PHOTO,
                                tint =
                                    if (attachedPhotoLabel != null) {
                                        WordwayColors.ActionGreenPrimary
                                    } else {
                                        WordwayColors.InkSecondary
                                    },
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    WordwayTextField(
                        value = chatInput,
                        onValueChange = onChatInputChange,
                        label = "",
                        placeholder = "Nhập câu hỏi hoặc từ muốn tra...",
                        singleLine = false,
                        modifier = Modifier.weight(1f),
                    )

                    val canSend = chatInput.isNotBlank() && !isStreaming
                    Box(
                        modifier =
                            Modifier
                                .size(width = 46.dp, height = 49.dp)
                                .clickable(
                                    enabled = canSend,
                                    onClick = { onSend(chatInput) },
                                ),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(46.dp)
                                    .align(Alignment.BottomCenter)
                                    .clip(CircleShape)
                                    .background(
                                        if (canSend) WordwayColors.ActionOrangeLip else WordwayColors.LipNeutral,
                                    ),
                        )
                        Box(
                            modifier =
                                Modifier
                                    .size(46.dp)
                                    .align(Alignment.TopCenter)
                                    .clip(CircleShape)
                                    .background(
                                        if (canSend) WordwayColors.ActionOrangePrimary else WordwayColors.SurfaceMuted,
                                    ),
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayIcon(
                                glyph = WordwayIconGlyph.SHARE,
                                tint = if (canSend) WordwayColors.InkOnDark else WordwayColors.InkTertiary,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DraggableAskResultsSheet(
    detent: AskSheetDetent,
    containerHeight: androidx.compose.ui.unit.Dp,
    isStreaming: Boolean,
    isVoiceOrigin: Boolean,
    askedQuestion: String?,
    segments: List<ResponseSegment>,
    completedResponse: Response?,
    candidates: List<CardCandidate>,
    statusNotice: String?,
    runtimeFallbackNotice: String?,
    onDismissRuntimeFallbackNotice: () -> Unit,
    hasTtsWarning: Boolean,
    onChangeDetent: (AskSheetDetent) -> Unit,
    onDismissTtsWarning: () -> Unit,
    onFollowUp: (String) -> Unit,
    onReplay: (Response, Boolean) -> Unit,
    onSpeakWordByWord: (String, LanguageCode) -> Unit,
    onStopTts: () -> Unit,
    onSaveCandidate: (CardCandidate) -> Unit,
) {
    val visible = detent != AskSheetDetent.HIDDEN
    val density = LocalDensity.current
    var dragDeltaPx by remember(detent) { mutableFloatStateOf(0f) }

    val targetHeight =
        when (detent) {
            AskSheetDetent.HIDDEN -> 0.dp
            AskSheetDetent.HALF -> containerHeight * 0.58f
            AskSheetDetent.EXPANDED -> containerHeight * 0.88f
        }
    val animatedHeight by animateDpAsState(
        targetValue = targetHeight,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 410f),
        label = "resultsSheetHeight",
    )
    val sheetShape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)

    Box(modifier = Modifier.fillMaxSize()) {
        // Tap dimmed camera backdrop above sheet to collapse smoothly back to full camera
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(150)),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(
                            WordwayColors.CameraDark.copy(
                                alpha = if (detent == AskSheetDetent.EXPANDED) 0.42f else 0.20f,
                            ),
                        ).clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onChangeDetent(AskSheetDetent.HIDDEN) },
                        ),
            )
        }

        if (visible || animatedHeight > 4.dp) {
            val dragDp = with(density) { dragDeltaPx.toDp() }
            val effectiveHeight = (animatedHeight - dragDp).coerceIn(140.dp, containerHeight * 0.92f)

            Column(
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(effectiveHeight)
                        .clip(sheetShape)
                        .background(WordwayColors.CanvasCream)
                        .border(1.5.dp, WordwayColors.BorderCrisp, sheetShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
            ) {
                // Real draggable handle + header controls (drag up = EXPANDED, drag down = HALF / HIDDEN)
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .background(WordwayColors.HeroPeachBg.copy(alpha = 0.72f))
                            .draggable(
                                orientation = Orientation.Vertical,
                                state =
                                    rememberDraggableState { delta ->
                                        dragDeltaPx += delta
                                    },
                                onDragStopped = { velocity ->
                                    val next =
                                        when (detent) {
                                            AskSheetDetent.HALF ->
                                                when {
                                                    dragDeltaPx > 95f || velocity > 650f -> AskSheetDetent.HIDDEN
                                                    dragDeltaPx < -85f || velocity < -600f -> AskSheetDetent.EXPANDED
                                                    else -> AskSheetDetent.HALF
                                                }
                                            AskSheetDetent.EXPANDED ->
                                                when {
                                                    dragDeltaPx > 260f || velocity > 1100f -> AskSheetDetent.HIDDEN
                                                    dragDeltaPx > 85f || velocity > 480f -> AskSheetDetent.HALF
                                                    else -> AskSheetDetent.EXPANDED
                                                }
                                            AskSheetDetent.HIDDEN -> AskSheetDetent.HIDDEN
                                        }
                                    dragDeltaPx = 0f
                                    onChangeDetent(next)
                                },
                            ).padding(start = 18.dp, end = 14.dp, top = 10.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .align(Alignment.CenterHorizontally)
                                .width(44.dp)
                                .height(4.5.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(WordwayColors.BorderTonal),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            WordwayText(
                                text = if (isStreaming) "Bé Cam đang trả lời..." else "Kết quả hỏi đáp",
                                style = WordwayDesign.typography.titleLarge,
                                color = WordwayColors.InkPrimary,
                            )
                            if (!askedQuestion.isNullOrBlank()) {
                                WordwayText(
                                    text = askedQuestion,
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.InkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        // Expand / half toggle pill
                        Box(
                            modifier =
                                Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(WordwayColors.SurfaceElevated)
                                    .border(1.dp, WordwayColors.BorderCrisp, RoundedCornerShape(999.dp))
                                    .clickable {
                                        onChangeDetent(
                                            if (detent == AskSheetDetent.EXPANDED) {
                                                AskSheetDetent.HALF
                                            } else {
                                                AskSheetDetent.EXPANDED
                                            },
                                        )
                                    }.padding(horizontal = 11.dp, vertical = 6.dp),
                        ) {
                            WordwayText(
                                text = if (detent == AskSheetDetent.EXPANDED) "Vừa" else "Mở rộng",
                                style = WordwayDesign.typography.labelChip,
                                color = WordwayColors.InkSecondary,
                            )
                        }

                        // 1-tap collapse button (chevron down)
                        Box(
                            modifier =
                                Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(WordwayColors.SurfaceElevated)
                                    .border(1.5.dp, WordwayColors.BorderCrisp, CircleShape)
                                    .clickable { onChangeDetent(AskSheetDetent.HIDDEN) },
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayIcon(
                                glyph = WordwayIconGlyph.CHEVRON_DOWN,
                                tint = WordwayColors.InkSecondary,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }
                }

                Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(WordwayColors.BorderCrisp))

                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 122.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (isStreaming) {
                        item {
                            WordwayMascotThinkingBanner(
                                text = "Bé Cam đang nhận diện & soạn giải thích...",
                                pose = if (isVoiceOrigin) WordwayMascotPose.MIC else WordwayMascotPose.CAMERA,
                                progress = 0.72f,
                            )
                        }
                    }

                    if (runtimeFallbackNotice != null) {
                        item {
                            WordwayNoticeBanner(
                                text = runtimeFallbackNotice,
                                isError = false,
                                actionLabel = "Đóng",
                                onAction = onDismissRuntimeFallbackNotice,
                            )
                        }
                    }

                    if (statusNotice != null) {
                        item { WordwayNoticeBanner(text = statusNotice) }
                    }

                    if (hasTtsWarning) {
                        item {
                            WordwayNoticeBanner(
                                text = "Chưa tải đủ gói giọng đọc thiết bị — đang dùng giọng mặc định.",
                                isError = false,
                                actionLabel = "Đóng",
                                onAction = onDismissTtsWarning,
                            )
                        }
                    }

                    if (segments.isNotEmpty()) {
                        item {
                            BilingualResponseCard(
                                segments = segments,
                                completedResponse = completedResponse,
                                onFollowUp = onFollowUp,
                                onReplay = onReplay,
                                onSpeakWordByWord = onSpeakWordByWord,
                                onStopTts = onStopTts,
                            )
                        }
                    }

                    if (candidates.isNotEmpty()) {
                        item {
                            WordwayText(
                                text = "Thẻ từ vựng gợi ý (${candidates.size})",
                                style = WordwayDesign.typography.titleLarge,
                            )
                        }
                        items(candidates) { candidate ->
                            CandidateSuggestionCard(
                                candidate = candidate,
                                onSave = { onSaveCandidate(candidate) },
                                onSpeak = {
                                    onSpeakWordByWord(
                                        candidate.term,
                                        LanguageCode.fromIsoCode(candidate.targetLanguage.isoCode),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BilingualResponseCard(
    segments: List<ResponseSegment>,
    completedResponse: Response?,
    onFollowUp: (String) -> Unit,
    onReplay: (Response, Boolean) -> Unit,
    onSpeakWordByWord: (String, LanguageCode) -> Unit,
    onStopTts: () -> Unit,
) {
    WordwayCard(cornerRadius = 22.dp, contentPadding = PaddingValues(16.dp)) {
        WordwayText(
            text = "Câu trả lời song ngữ",
            style = WordwayDesign.typography.titleMedium,
            color = WordwayColors.InkSecondary,
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            segments.forEach { segment ->
                val isTarget = segment.lang != LanguageCode.VI
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (isTarget) WordwayColors.SurfaceTonal else WordwayColors.CanvasCream,
                            ).padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    WordwayPillTag(
                        text = segment.lang.isoCode.uppercase(),
                        background =
                            if (isTarget) WordwayColors.ActionOrangePrimary else WordwayColors.ActionGreenSoft,
                        contentColor =
                            if (isTarget) WordwayColors.InkOnDark else WordwayColors.PamGoodInk,
                        borderColor = null,
                    )
                    WordwayText(
                        text = segment.text,
                        style = WordwayDesign.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        completedResponse?.followUpSuggestion?.let { suggestion ->
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(WordwayColors.HeroPeachBg)
                        .border(1.5.dp, WordwayColors.BorderTonal, RoundedCornerShape(14.dp))
                        .clickable { onFollowUp(suggestion) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.SPARKLE,
                    tint = WordwayColors.ActionOrangePrimary,
                    modifier = Modifier.size(16.dp),
                )
                WordwayText(
                    text = "Hỏi tiếp: $suggestion",
                    style = WordwayDesign.typography.labelChip,
                    color = WordwayColors.InkWarmBrown,
                    maxLines = 3,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        completedResponse?.let { resp ->
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayTonalChip(
                    text = "Nghe lại",
                    icon = WordwayIconGlyph.SPEAKER,
                    selected = true,
                    onClick = { onReplay(resp, false) },
                )
                WordwayTurtleSlowButton(
                    compact = true,
                    onClick = { onReplay(resp, true) },
                )
                WordwayTonalChip(
                    text = "Từng từ",
                    onClick = {
                        val targetSeg = resp.segments.firstOrNull { it.lang != LanguageCode.VI }
                        if (targetSeg != null) {
                            onSpeakWordByWord(targetSeg.text, targetSeg.lang)
                        }
                    },
                )
                WordwayGhostButton(text = "Dừng", onClick = onStopTts)
            }
        }
    }
}

@Composable
private fun CandidateSuggestionCard(
    candidate: CardCandidate,
    onSave: () -> Unit,
    onSpeak: () -> Unit,
) {
    WordwayCard(
        cornerRadius = 20.dp,
        contentPadding = PaddingValues(16.dp),
        showBottomLip = true,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                WordwayText(
                    text = candidate.term,
                    style = WordwayDesign.typography.headlineSmall,
                )
                WordwayText(
                    text = candidate.phonetic,
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkTertiary,
                )
            }
            WordwayPillTag(
                text = "${candidate.partOfSpeech.name.lowercase()} · ${candidate.difficulty.name}",
            )
        }

        WordwayText(
            text = candidate.sense,
            style = WordwayDesign.typography.titleMedium,
        )

        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(WordwayColors.CanvasCream)
                    .border(1.dp, WordwayColors.BorderCrisp, RoundedCornerShape(12.dp))
                    .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            WordwayText(
                text = candidate.example.target,
                style = WordwayDesign.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            WordwayText(
                text = candidate.example.native,
                style = WordwayDesign.typography.bodySmall,
                color = WordwayColors.InkSecondary,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WordwayPrimaryButton(
                text = "Lưu thẻ",
                icon = WordwayIconGlyph.CHECK,
                onClick = onSave,
                tone = WordwayButtonTone.SUCCESS,
                compact = true,
                modifier = Modifier.weight(1f),
            )
            WordwaySecondaryButton(
                text = "Nghe từ",
                icon = WordwayIconGlyph.SPEAKER,
                onClick = onSpeak,
                compact = true,
                modifier = Modifier.weight(0.85f),
            )
        }
    }
}

@Composable
private fun HeaderStatusPill(
    dotColor: Color?,
    text: String,
    dark: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(if (dark) WordwayColors.CameraGlass else WordwayColors.SurfaceElevated)
                .border(
                    1.dp,
                    if (dark) WordwayColors.CameraGlassStroke else WordwayColors.BorderCrisp,
                    RoundedCornerShape(999.dp),
                ).clickable(onClick = onClick)
                .padding(horizontal = 13.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        if (dotColor != null) {
            Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(dotColor))
        }
        WordwayText(
            text = text,
            style = WordwayDesign.typography.labelChip,
            color = if (dark) WordwayColors.InkOnDark else WordwayColors.InkPrimary,
            maxLines = 1,
        )
    }
}

@Composable
private fun rememberDecodedPhotoBitmap(photoUri: String?) =
    run {
        val context = LocalContext.current
        produceState<ImageBitmap?>(initialValue = null, key1 = photoUri) {
            value =
                if (photoUri.isNullOrBlank() || photoUri.startsWith("demo://")) {
                    null
                } else {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val parsed = Uri.parse(photoUri)
                            val bytes =
                                when (parsed.scheme) {
                                    "content" -> context.contentResolver.openInputStream(parsed)?.use { it.readBytes() }
                                    "file" -> parsed.path?.let { File(it).readBytes() }
                                    null -> File(photoUri).takeIf { it.exists() }?.readBytes()
                                    else -> null
                                } ?: return@runCatching null
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                            val maxSide = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
                            var sample = 1
                            while (maxSide / sample > 1400) {
                                sample *= 2
                            }
                            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
                        }.getOrNull()
                    }
                }
        }
    }
