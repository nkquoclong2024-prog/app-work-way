package com.wordway.android.ui

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.wordway.android.platform.AndroidAudioRecorder
import com.wordway.android.platform.AndroidCameraController
import com.wordway.android.platform.AndroidModelPackDownloader
import com.wordway.android.platform.AndroidPhotoCompressor
import com.wordway.android.platform.AndroidPrivacyBlurProcessor
import com.wordway.android.platform.AndroidSpeechRecognizerAdapter
import com.wordway.android.widget.WordwayMomentWidgetStore
import com.wordway.shared.core.CoreErrorFormatter
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.packs.OfflineBenchmarkMetrics
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class WordwayNavTab(
    val shortLabel: String,
) {
    HOME("Trang chủ"),
    CARDS("Thẻ"),
    CAMERA("Camera"),
    PLAY("Chơi"),
    MOMENTS("Moments"),
    SETTINGS("Cài đặt"),
}

private enum class CardsSubSection(
    val labelVi: String,
) {
    COLLECTION("Bộ sưu tập"),
    REVIEW("Ôn tập"),
}

@Composable
fun WordwayAppShell(
    viewModel: WordwayViewModel,
    ttsOrchestrator: TtsOrchestrator,
    cameraController: AndroidCameraController,
    audioRecorder: AndroidAudioRecorder,
    speechRecognizer: AndroidSpeechRecognizerAdapter,
    photoCompressor: AndroidPhotoCompressor,
    privacyBlurProcessor: AndroidPrivacyBlurProcessor,
    modelPackDownloader: AndroidModelPackDownloader,
    selectedPhotoUri: String?,
    onSelectPhotoUri: (String?) -> Unit,
    onPickGalleryPhoto: () -> Unit,
    onResetFollowUp: () -> Unit,
    freeStorageBytesProvider: () -> Long,
    onRunModelBenchmark: suspend (packId: String) -> OfflineBenchmarkMetrics? = { null },
    runtimeFallbackNoticeFlow: StateFlow<String?> = MutableStateFlow(null),
    onDismissRuntimeFallbackNotice: () -> Unit = {},
    requestedTab: WordwayNavTab? = null,
    onConsumedRequestedTab: () -> Unit = {},
    enableMoments: Boolean = true,
    isCloudConfigured: Boolean = false,
) {
    val uiState by viewModel.uiState.collectAsState()
    val runtimeFallbackNotice by runtimeFallbackNoticeFlow.collectAsState()
    val context = LocalContext.current

    // Camera is the default launch screen for < 5s visual Ask, preceded by an instant-skip 0.9s brand Splash.
    var showSplash by remember { mutableStateOf(true) }
    var activeTab by remember { mutableStateOf(WordwayNavTab.CAMERA) }
    var cardsSubSection by remember { mutableStateOf(CardsSubSection.COLLECTION) }
    var showSettings by remember { mutableStateOf(false) }
    var isPlayImmersive by remember { mutableStateOf(false) }
    var isCameraDarkStage by remember { mutableStateOf(true) }
    var isCameraSheetOpen by remember { mutableStateOf(false) }
    var pendingShareCardId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(uiState.latestWidgetMoment) {
        WordwayMomentWidgetStore.syncAndNotify(context, uiState.latestWidgetMoment)
    }

    LaunchedEffect(requestedTab, enableMoments) {
        if (requestedTab != null) {
            if (requestedTab == WordwayNavTab.MOMENTS && !enableMoments) {
                onConsumedRequestedTab()
                return@LaunchedEffect
            }
            showSettings = false
            activeTab = requestedTab
            onConsumedRequestedTab()
        }
    }

    val openSettings: () -> Unit = {
        if (enableMoments) {
            showSettings = true
        } else {
            showSettings = false
            activeTab = WordwayNavTab.SETTINGS
        }
    }

    WordwayTheme {
        val isDarkTop = !showSplash && !showSettings && activeTab == WordwayNavTab.CAMERA && isCameraDarkStage
        val view = LocalView.current
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = !isDarkTop
            insetsController.isAppearanceLightNavigationBars = !isDarkTop
        }

        if (showSplash) {
            WordwayLoadingScreen(
                pose = WordwayMascotPose.CAMERA,
                subtitle = "Học từ từ thế giới quanh bạn",
                statusText = "Đang khởi động Wordway...",
                durationMs = 900,
                allowTapSkip = true,
                showViewfinderBrackets = true,
                onFinished = { showSplash = false },
            )
            return@WordwayTheme
        }

        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(if (isDarkTop) WordwayColors.CameraDark else WordwayColors.CanvasCream),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding(),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    val error = uiState.lastError
                    if (error != null) {
                        WordwayNoticeBanner(
                            text = CoreErrorFormatter.formatVi(error),
                            isError = true,
                            actionLabel = "Đóng",
                            onAction = { viewModel.dismissError() },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        if (showSettings) {
                            PacksAndSettingsScreen(
                                uiState = uiState,
                                viewModel = viewModel,
                                ttsOrchestrator = ttsOrchestrator,
                                modelPackDownloader = modelPackDownloader,
                                freeStorageBytesProvider = freeStorageBytesProvider,
                                isCloudConfigured = isCloudConfigured,
                                showBackButton = true,
                                onRunModelBenchmark = onRunModelBenchmark,
                                onNavigateBack = { showSettings = false },
                            )
                        } else {
                            when (activeTab) {
                                WordwayNavTab.HOME ->
                                    HomeScreen(
                                        uiState = uiState,
                                        viewModel = viewModel,
                                        onOpenSettings = openSettings,
                                        onOpenReview = {
                                            cardsSubSection = CardsSubSection.REVIEW
                                            activeTab = WordwayNavTab.CARDS
                                        },
                                        onOpenCollection = {
                                            cardsSubSection = CardsSubSection.COLLECTION
                                            activeTab = WordwayNavTab.CARDS
                                        },
                                        onOpenCamera = { activeTab = WordwayNavTab.CAMERA },
                                    )
                                WordwayNavTab.CARDS ->
                                    Column(modifier = Modifier.fillMaxSize()) {
                                        CardsSegmentedHeader(
                                            selected = cardsSubSection,
                                            dueCount = uiState.dueReviewCount,
                                            onSelect = { cardsSubSection = it },
                                        )
                                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                            when (cardsSubSection) {
                                                CardsSubSection.COLLECTION ->
                                                    CollectionScreen(
                                                        uiState = uiState,
                                                        viewModel = viewModel,
                                                        ttsOrchestrator = ttsOrchestrator,
                                                        onShareCardToFriends =
                                                            if (enableMoments) {
                                                                { cardId ->
                                                                    pendingShareCardId = cardId
                                                                    activeTab = WordwayNavTab.MOMENTS
                                                                }
                                                            } else {
                                                                null
                                                            },
                                                        onStartReview = { cardsSubSection = CardsSubSection.REVIEW },
                                                    )
                                                CardsSubSection.REVIEW ->
                                                    ReviewScreen(
                                                        uiState = uiState,
                                                        viewModel = viewModel,
                                                        ttsOrchestrator = ttsOrchestrator,
                                                        audioRecorder = audioRecorder,
                                                        onOpenCamera = { activeTab = WordwayNavTab.CAMERA },
                                                        onOpenPlay = { activeTab = WordwayNavTab.PLAY },
                                                    )
                                            }
                                        }
                                    }
                                WordwayNavTab.CAMERA ->
                                    AskScreen(
                                        uiState = uiState,
                                        viewModel = viewModel,
                                        ttsOrchestrator = ttsOrchestrator,
                                        cameraController = cameraController,
                                        audioRecorder = audioRecorder,
                                        speechRecognizer = speechRecognizer,
                                        photoCompressor = photoCompressor,
                                        modelPackDownloader = modelPackDownloader,
                                        freeStorageBytesProvider = freeStorageBytesProvider,
                                        isCloudConfigured = isCloudConfigured,
                                        selectedPhotoUri = selectedPhotoUri,
                                        onSelectPhotoUri = onSelectPhotoUri,
                                        onPickGalleryPhoto = onPickGalleryPhoto,
                                        onResetFollowUp = onResetFollowUp,
                                        runtimeFallbackNotice = runtimeFallbackNotice,
                                        onDismissRuntimeFallbackNotice = onDismissRuntimeFallbackNotice,
                                        onOpenSettings = openSettings,
                                        onDarkStageChanged = { isCameraDarkStage = it },
                                        onResultsSheetOpenChanged = { isCameraSheetOpen = it },
                                    )
                                WordwayNavTab.PLAY ->
                                    ProgressAndPlayScreen(
                                        uiState = uiState,
                                        viewModel = viewModel,
                                        ttsOrchestrator = ttsOrchestrator,
                                        audioRecorder = audioRecorder,
                                        speechRecognizer = speechRecognizer,
                                        onImmersiveChanged = { isPlayImmersive = it },
                                    )
                                WordwayNavTab.MOMENTS ->
                                    if (enableMoments) {
                                        MomentsScreen(
                                            uiState = uiState,
                                            viewModel = viewModel,
                                            ttsOrchestrator = ttsOrchestrator,
                                            privacyBlurProcessor = privacyBlurProcessor,
                                            preselectedCardId = pendingShareCardId,
                                            onConsumePreselectedCard = { pendingShareCardId = null },
                                            onOpenCamera = { activeTab = WordwayNavTab.CAMERA },
                                            onOpenPlay = { activeTab = WordwayNavTab.PLAY },
                                        )
                                    } else {
                                        PacksAndSettingsScreen(
                                            uiState = uiState,
                                            viewModel = viewModel,
                                            ttsOrchestrator = ttsOrchestrator,
                                            modelPackDownloader = modelPackDownloader,
                                            freeStorageBytesProvider = freeStorageBytesProvider,
                                            isCloudConfigured = isCloudConfigured,
                                            showBackButton = false,
                                            onRunModelBenchmark = onRunModelBenchmark,
                                            onNavigateBack = { activeTab = WordwayNavTab.HOME },
                                        )
                                    }
                                WordwayNavTab.SETTINGS ->
                                    PacksAndSettingsScreen(
                                        uiState = uiState,
                                        viewModel = viewModel,
                                        ttsOrchestrator = ttsOrchestrator,
                                        modelPackDownloader = modelPackDownloader,
                                        freeStorageBytesProvider = freeStorageBytesProvider,
                                        isCloudConfigured = isCloudConfigured,
                                        showBackButton = false,
                                        onRunModelBenchmark = onRunModelBenchmark,
                                        onNavigateBack = { activeTab = WordwayNavTab.HOME },
                                    )
                            }
                        }
                    }
                }

                if (!showSettings && !(activeTab == WordwayNavTab.PLAY && isPlayImmersive)) {
                    val useDarkNavScrim = isDarkTop && !isCameraSheetOpen
                    val navScrimEnd =
                        if (useDarkNavScrim) {
                            WordwayColors.CameraDark.copy(alpha = 0.85f)
                        } else {
                            WordwayColors.CanvasCream.copy(alpha = 0.96f)
                        }
                    Box(
                        modifier =
                            Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(Color.Transparent, navScrimEnd),
                                    ),
                                ),
                    ) {
                        WordwayPillBottomBar(
                            activeTab = activeTab,
                            dueReviewCount = uiState.dueReviewCount,
                            enableMoments = enableMoments,
                            onSelectTab = { nextTab -> activeTab = nextTab },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CardsSegmentedHeader(
    selected: CardsSubSection,
    dueCount: Int,
    onSelect: (CardsSubSection) -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(WordwayColors.CanvasCream)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        WordwayWordmark(fontSize = 24.sp, showRays = true)
        val options =
            listOf(
                CardsSubSection.COLLECTION.labelVi,
                if (dueCount > 0) "${CardsSubSection.REVIEW.labelVi} ($dueCount)" else CardsSubSection.REVIEW.labelVi,
            )
        WordwaySegmentedBar(
            options = options,
            selectedIndex = if (selected == CardsSubSection.COLLECTION) 0 else 1,
            onSelectIndex = { idx ->
                onSelect(if (idx == 0) CardsSubSection.COLLECTION else CardsSubSection.REVIEW)
            },
        )
    }
}
