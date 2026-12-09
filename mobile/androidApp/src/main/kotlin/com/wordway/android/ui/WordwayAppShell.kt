package com.wordway.android.ui

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.wordway.android.platform.AndroidAudioRecorder
import com.wordway.android.platform.AndroidCameraController
import com.wordway.android.platform.AndroidGoogleSignInResult
import com.wordway.android.platform.AndroidMagicTouchStickerProcessor
import com.wordway.android.platform.AndroidPhotoCompressor
import com.wordway.android.platform.AndroidPrivacyBlurProcessor
import com.wordway.android.platform.AndroidSpeechRecognizerAdapter
import com.wordway.android.widget.WordwayMomentWidgetStore
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.speech.TtsOrchestrator

enum class WordwayNavTab(
    val shortLabel: String,
) {
    HOME("Trang chủ"),
    CARDS("Ôn tập"),
    CAMERA("Chụp"),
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
    core: WordwayCore,
    ttsOrchestrator: TtsOrchestrator,
    cameraController: AndroidCameraController,
    audioRecorder: AndroidAudioRecorder,
    speechRecognizer: AndroidSpeechRecognizerAdapter,
    photoCompressor: AndroidPhotoCompressor,
    stickerProcessor: AndroidMagicTouchStickerProcessor,
    privacyBlurProcessor: AndroidPrivacyBlurProcessor,
    selectedPhotoUri: String?,
    onSelectPhotoUri: (String?) -> Unit,
    onPickGalleryPhoto: () -> Unit,
    onRequestGoogleSignIn: suspend () -> AndroidGoogleSignInResult = {
        AndroidGoogleSignInResult.Unavailable(
            "Đăng nhập Google chưa được cấu hình trên bản dựng này. Hãy dùng Email OTP để tiếp tục.",
        )
    },
    requestedTab: WordwayNavTab? = null,
    onConsumedRequestedTab: () -> Unit = {},
    enableMoments: Boolean = true,
    isCloudConfigured: Boolean = false,
) {
    val learnerState by core.learner.state.collectAsState()
    // Camera is the default launch screen for instant Point & Speak without artificial splash delays.
    var activeTab by remember { mutableStateOf(WordwayNavTab.CAMERA) }
    var cardsSubSection by remember { mutableStateOf(CardsSubSection.COLLECTION) }
    var showSettings by remember { mutableStateOf(false) }
    var isPlayImmersive by remember { mutableStateOf(false) }
    var isReviewCelebrating by remember { mutableStateOf(false) }
    var isReviewSessionActive by remember { mutableStateOf(false) }
    var isCameraDarkStage by remember { mutableStateOf(true) }
    var isCameraSheetOpen by remember { mutableStateOf(false) }
    var isCameraBottomBarHidden by remember { mutableStateOf(false) }
    var pendingShareCardId by remember { mutableStateOf<String?>(null) }
    var requestedMomentsAuthTab by remember { mutableStateOf<MomentsAuthTab?>(null) }
    var pendingCreateCard by remember { mutableStateOf(false) }
    var pendingTripSheet by remember { mutableStateOf(false) }
    var shellErrorNotice by remember { mutableStateOf<String?>(null) }

    MomentsWidgetSyncEffect(core = core)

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
        val needsOnboarding = !learnerState.learner.onboardingCompleted
        val isDarkTop = !needsOnboarding && !showSettings && activeTab == WordwayNavTab.CAMERA && isCameraDarkStage
        val view = LocalView.current
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = !isDarkTop
            insetsController.isAppearanceLightNavigationBars = !isDarkTop
        }

        if (needsOnboarding) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(WordwayColors.CanvasCream)
                        .statusBarsPadding()
                        .navigationBarsPadding(),
            ) {
                OnboardingFlowScreen(
                    core = core,
                    cameraController = cameraController,
                    speechRecognizer = speechRecognizer,
                    isCloudConfigured = isCloudConfigured,
                    enableMoments = enableMoments,
                    onCompleted = { activeTab = WordwayNavTab.CAMERA },
                    onFinishToMomentsAuth = { targetAuthTab ->
                        requestedMomentsAuthTab = targetAuthTab
                        activeTab = WordwayNavTab.MOMENTS
                    },
                )
            }
            return@WordwayTheme
        }

        val isCardsReviewFocused =
            activeTab == WordwayNavTab.CARDS &&
                cardsSubSection == CardsSubSection.REVIEW &&
                (isReviewSessionActive || isReviewCelebrating)
        val hideBottomBar =
            showSettings ||
                (activeTab == WordwayNavTab.PLAY && isPlayImmersive) ||
                isCardsReviewFocused ||
                (activeTab == WordwayNavTab.CAMERA && isCameraBottomBarHidden)
        val isDarkCameraOverlay = !showSettings && activeTab == WordwayNavTab.CAMERA
        val useDarkNavSurface = isDarkTop && !isCameraSheetOpen

        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(if (isDarkTop) WordwayColors.CameraDark else WordwayColors.CanvasCream),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .then(
                            if (!isDarkCameraOverlay && hideBottomBar) {
                                Modifier.navigationBarsPadding()
                            } else {
                                Modifier
                            },
                        ),
            ) {
                shellErrorNotice?.let { errorMessage ->
                    WordwayNoticeBanner(
                        text = errorMessage,
                        isError = true,
                        actionLabel = "Đóng",
                        onAction = { shellErrorNotice = null },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (showSettings) {
                        PacksAndSettingsScreen(
                            core = core,
                            ttsOrchestrator = ttsOrchestrator,
                            isCloudConfigured = isCloudConfigured,
                            enableMoments = enableMoments,
                            showBackButton = true,
                            onOpenMoments = {
                                showSettings = false
                                activeTab = WordwayNavTab.MOMENTS
                            },
                            onShowError = { shellErrorNotice = it },
                            onNavigateBack = { showSettings = false },
                        )
                    } else {
                        when (activeTab) {
                            WordwayNavTab.HOME ->
                                HomeScreen(
                                    core = core,
                                    showSettingsButton = enableMoments,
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
                                    val hideReviewHeader =
                                        cardsSubSection == CardsSubSection.REVIEW &&
                                            (isReviewSessionActive || isReviewCelebrating)
                                    if (!hideReviewHeader) {
                                        CardsSegmentedHeader(
                                            core = core,
                                            selected = cardsSubSection,
                                            onSelect = { nextSection ->
                                                if (nextSection != CardsSubSection.REVIEW) {
                                                    isReviewCelebrating = false
                                                    isReviewSessionActive = false
                                                }
                                                cardsSubSection = nextSection
                                            },
                                            onCreateCard = { pendingCreateCard = true },
                                            onManageTrips = { pendingTripSheet = true },
                                        )
                                    }
                                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                        when (cardsSubSection) {
                                            CardsSubSection.COLLECTION ->
                                                CollectionScreen(
                                                    core = core,
                                                    ttsOrchestrator = ttsOrchestrator,
                                                    pendingCreateCard = pendingCreateCard,
                                                    onConsumePendingCreateCard = { pendingCreateCard = false },
                                                    pendingTripSheet = pendingTripSheet,
                                                    onConsumePendingTripSheet = { pendingTripSheet = false },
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
                                                    onOpenCamera = { activeTab = WordwayNavTab.CAMERA },
                                                )
                                            CardsSubSection.REVIEW ->
                                                ReviewScreen(
                                                    core = core,
                                                    ttsOrchestrator = ttsOrchestrator,
                                                    audioRecorder = audioRecorder,
                                                    onOpenCamera = { activeTab = WordwayNavTab.CAMERA },
                                                    onOpenCreateCard = {
                                                        cardsSubSection = CardsSubSection.COLLECTION
                                                        pendingCreateCard = true
                                                    },
                                                    onOpenPlay = { activeTab = WordwayNavTab.PLAY },
                                                    onCelebrationChanged = { isReviewCelebrating = it },
                                                    onActiveReviewSessionChanged = { isReviewSessionActive = it },
                                                    onExitReviewSession = {
                                                        isReviewSessionActive = false
                                                        cardsSubSection = CardsSubSection.COLLECTION
                                                    },
                                                )
                                        }
                                    }
                                }
                            WordwayNavTab.CAMERA ->
                                AskScreen(
                                    core = core,
                                    cameraController = cameraController,
                                    audioRecorder = audioRecorder,
                                    speechRecognizer = speechRecognizer,
                                    photoCompressor = photoCompressor,
                                    stickerProcessor = stickerProcessor,
                                    isCloudConfigured = isCloudConfigured,
                                    selectedPhotoUri = selectedPhotoUri,
                                    onSelectPhotoUri = onSelectPhotoUri,
                                    onPickGalleryPhoto = onPickGalleryPhoto,
                                    onOpenSettings = openSettings,
                                    onShowError = { shellErrorNotice = it },
                                    onDarkStageChanged = { isCameraDarkStage = it },
                                    onResultsSheetOpenChanged = { isCameraSheetOpen = it },
                                    onHideBottomBarChanged = { isCameraBottomBarHidden = it },
                                )
                            WordwayNavTab.PLAY ->
                                ProgressAndPlayScreen(
                                    core = core,
                                    ttsOrchestrator = ttsOrchestrator,
                                    audioRecorder = audioRecorder,
                                    onImmersiveChanged = { isPlayImmersive = it },
                                    onOpenScenarioConversation = { activeTab = WordwayNavTab.CAMERA },
                                )
                            WordwayNavTab.MOMENTS ->
                                if (enableMoments) {
                                    MomentsScreen(
                                        core = core,
                                        ttsOrchestrator = ttsOrchestrator,
                                        privacyBlurProcessor = privacyBlurProcessor,
                                        onRequestGoogleSignIn = onRequestGoogleSignIn,
                                        preselectedCardId = pendingShareCardId,
                                        onConsumePreselectedCard = { pendingShareCardId = null },
                                        initialAuthTab = requestedMomentsAuthTab,
                                        onConsumeInitialAuthTab = { requestedMomentsAuthTab = null },
                                        onOpenCamera = { activeTab = WordwayNavTab.CAMERA },
                                        onOpenPlay = { activeTab = WordwayNavTab.PLAY },
                                    )
                                } else {
                                    PacksAndSettingsScreen(
                                        core = core,
                                        ttsOrchestrator = ttsOrchestrator,
                                        isCloudConfigured = isCloudConfigured,
                                        enableMoments = false,
                                        showBackButton = false,
                                        onShowError = { shellErrorNotice = it },
                                        onNavigateBack = { activeTab = WordwayNavTab.HOME },
                                    )
                                }
                            WordwayNavTab.SETTINGS ->
                                PacksAndSettingsScreen(
                                    core = core,
                                    ttsOrchestrator = ttsOrchestrator,
                                    isCloudConfigured = isCloudConfigured,
                                    enableMoments = enableMoments,
                                    showBackButton = false,
                                    onOpenMoments = { activeTab = WordwayNavTab.MOMENTS },
                                    onShowError = { shellErrorNotice = it },
                                    onNavigateBack = { activeTab = WordwayNavTab.HOME },
                                )
                        }
                    }
                }

                // Docked edge-to-edge bottom nav bar for light tabs
                if (!hideBottomBar && !isDarkCameraOverlay) {
                    WordwayBottomBarHost(
                        core = core,
                        activeTab = activeTab,
                        enableMoments = enableMoments,
                        isDarkSurface = false,
                        onSelectTab = { nextTab -> activeTab = nextTab },
                    )
                }
            }

            // Translucent dark-glass docked bottom nav bar overlaid on full-bleed Camera viewfinder
            if (!hideBottomBar && isDarkCameraOverlay) {
                WordwayBottomBarHost(
                    core = core,
                    activeTab = activeTab,
                    enableMoments = enableMoments,
                    isDarkSurface = useDarkNavSurface,
                    onSelectTab = { nextTab -> activeTab = nextTab },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
    }
}

@Composable
private fun MomentsWidgetSyncEffect(core: WordwayCore) {
    val context = LocalContext.current
    val momentsState by core.moments.state.collectAsState()
    LaunchedEffect(momentsState.latestWidgetMoment) {
        WordwayMomentWidgetStore.syncAndNotify(context, momentsState.latestWidgetMoment)
    }
}

@Composable
private fun WordwayBottomBarHost(
    core: WordwayCore,
    activeTab: WordwayNavTab,
    enableMoments: Boolean,
    isDarkSurface: Boolean,
    onSelectTab: (WordwayNavTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardsState by core.cards.state.collectAsState()
    WordwayBottomNavBar(
        activeTab = activeTab,
        dueReviewCount = cardsState.dueReviewCount,
        enableMoments = enableMoments,
        isDarkSurface = isDarkSurface,
        onSelectTab = onSelectTab,
        modifier = modifier,
    )
}

@Composable
private fun CardsSegmentedHeader(
    core: WordwayCore,
    selected: CardsSubSection,
    onSelect: (CardsSubSection) -> Unit,
    onCreateCard: () -> Unit,
    onManageTrips: () -> Unit,
) {
    val cardsState by core.cards.state.collectAsState()
    val learnerState by core.learner.state.collectAsState()
    val dueCount = cardsState.dueReviewCount
    val activeTrack = learnerState.activeTrack
    val subtitleText =
        if (cardsState.savedCardCount > 0) {
            "${cardsState.savedCardCount} thẻ · Đã nhớ ${cardsState.masteredCardCount}"
        } else if (activeTrack != null) {
            "${WordwayDisplayLabels.targetLanguageNameVi(
                activeTrack.targetLanguage,
            )} · Trình độ ${activeTrack.level.name}"
        } else {
            "Sổ từ vựng cá nhân"
        }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(WordwayColors.SunlitCream)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                WordwayText(
                    text = "Bộ thẻ",
                    style = WordwayDesign.typography.headlineLarge,
                    color = WordwayColors.InkPrimary,
                )
                WordwayText(
                    text = subtitleText,
                    style = WordwayDesign.typography.labelChip,
                    color = WordwayColors.InkSecondary,
                )
            }

            if (selected == CardsSubSection.COLLECTION) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val hasActiveTrip = cardsState.activeTrip != null
                    Box(contentAlignment = Alignment.TopEnd) {
                        WordwayIconButton(
                            glyph = WordwayIconGlyph.FLAG,
                            onClick = onManageTrips,
                            size = 44.dp,
                            cornerRadius = 14.dp,
                            faceColor = if (hasActiveTrip) WordwayColors.HeroPeachBg else WordwayColors.SurfaceElevated,
                            borderColor =
                                if (hasActiveTrip) WordwayColors.ActionOrangePrimary else WordwayColors.BorderCrisp,
                            lipColor = if (hasActiveTrip) WordwayColors.BlobPeach else WordwayColors.LipNeutral,
                            tint = if (hasActiveTrip) WordwayColors.ActionOrangePrimary else WordwayColors.InkSecondary,
                            contentDescription = "Chuyến đi",
                        )
                        if (hasActiveTrip) {
                            Box(
                                modifier =
                                    Modifier
                                        .offset(x = 2.dp, y = (-2).dp)
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(WordwayColors.ActionGreenPrimary)
                                        .border(1.5.dp, WordwayColors.SunlitCream, CircleShape),
                            )
                        }
                    }

                    val pillShape = RoundedCornerShape(14.dp)
                    Box(
                        modifier =
                            Modifier
                                .height(44.dp)
                                .semantics { contentDescription = "Tạo thẻ mới" }
                                .clickable(onClick = onCreateCard),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .matchParentSize()
                                    .padding(top = 3.dp)
                                    .clip(pillShape)
                                    .background(WordwayColors.BrandTangerineLip),
                        )
                        Row(
                            modifier =
                                Modifier
                                    .height(41.dp)
                                    .clip(pillShape)
                                    .background(WordwayColors.BrandTangerine)
                                    .border(1.5.dp, WordwayColors.BrandTangerineBorder, pillShape)
                                    .padding(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WordwayIcon(
                                glyph = WordwayIconGlyph.PLUS,
                                tint = WordwayColors.InkPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            WordwayText(
                                text = "Tạo thẻ",
                                style = WordwayDesign.typography.labelButton,
                                color = WordwayColors.InkPrimary,
                            )
                        }
                    }
                }
            } else {
                WordwayPillTag(
                    text = "Chuỗi ${learnerState.streakCount} ngày",
                    icon = WordwayIconGlyph.STAR,
                    background = WordwayColors.ActionGreenSoft,
                    contentColor = WordwayColors.PamGoodInk,
                    borderColor = null,
                )
            }
        }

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
