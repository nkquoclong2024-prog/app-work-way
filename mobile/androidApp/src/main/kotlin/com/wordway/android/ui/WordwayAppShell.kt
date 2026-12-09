package com.wordway.android.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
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
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.OnboardingCompletionOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.minigame.MinigameRound
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.delay

enum class WordwayNavTab(
    val shortLabel: String,
) {
    HOME("Trang chủ"),
    LEARN("Học tập"),
    CAMERA("Chụp"),
    MOMENTS("Moments"),
    SETTINGS("Cài đặt"),
}

enum class LearnSubSection(
    val labelVi: String,
) {
    COLLECTION("Bộ thẻ"),
    REVIEW("Ôn tập"),
    PLAY("Trò chơi"),
}

object WordwayNavigationPolicy {
    const val DOCKED_BAR_HEIGHT_DP = 64
    const val CAMERA_HERO_BUTTON_SIZE_DP = 54
    const val CAMERA_HERO_PROTRUSION_DP = 17
    const val CAMERA_HERO_ICON_SIZE_DP = 28

    fun isFocalHeroTab(tab: WordwayNavTab): Boolean = tab == WordwayNavTab.CAMERA

    fun visibleBottomTabs(enableMoments: Boolean): List<WordwayNavTab> =
        if (enableMoments) {
            listOf(
                WordwayNavTab.HOME,
                WordwayNavTab.LEARN,
                WordwayNavTab.CAMERA,
                WordwayNavTab.MOMENTS,
                WordwayNavTab.SETTINGS,
            )
        } else {
            listOf(
                WordwayNavTab.HOME,
                WordwayNavTab.LEARN,
                WordwayNavTab.CAMERA,
                WordwayNavTab.SETTINGS,
            )
        }

    fun shouldHideLearnChrome(
        subSection: LearnSubSection,
        isReviewSessionActive: Boolean,
        isReviewCelebrating: Boolean,
        isPlayImmersive: Boolean,
    ): Boolean =
        (subSection == LearnSubSection.REVIEW && (isReviewSessionActive || isReviewCelebrating)) ||
            (subSection == LearnSubSection.PLAY && isPlayImmersive)
}

private data class ShellNotice(
    val message: String,
    val isError: Boolean,
)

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
    externalNoticeMessage: String? = null,
    onDismissExternalNotice: () -> Unit = {},
    onPrewarmTtsTerm: suspend (text: String, language: LanguageCode) -> Unit = { _, _ -> },
) {
    val learnerState by core.learner.state.collectAsState()
    val askState by core.ask.state.collectAsState()
    // Camera is the default launch screen for instant Point & Speak without artificial splash delays.
    var activeTab by remember { mutableStateOf(WordwayNavTab.CAMERA) }
    var learnSubSection by remember { mutableStateOf(LearnSubSection.COLLECTION) }
    var isPlayImmersive by remember { mutableStateOf(false) }
    var isReviewCelebrating by remember { mutableStateOf(false) }
    var isReviewSessionActive by remember { mutableStateOf(false) }
    var isCameraBottomBarHidden by remember { mutableStateOf(false) }
    var pendingShareCardId by remember { mutableStateOf<String?>(null) }
    var pendingCreateCard by remember { mutableStateOf(false) }
    var pendingTripSheet by remember { mutableStateOf(false) }
    var homeDetailCardId by remember { mutableStateOf<String?>(null) }
    var shellNotice by remember { mutableStateOf<ShellNotice?>(null) }

    LaunchedEffect(externalNoticeMessage) {
        val msg = externalNoticeMessage?.trim()
        if (!msg.isNullOrEmpty()) {
            shellNotice = ShellNotice(message = msg, isError = false)
            onDismissExternalNotice()
        }
    }

    LaunchedEffect(shellNotice) {
        val current = shellNotice
        if (current != null && !current.isError) {
            delay(3200L)
            shellNotice = null
        }
    }

    // Hoisted Onboarding draft survives non-destructive pre-onboarding Moments Auth overlay + Back navigation.
    var onboardingDraft by remember(enableMoments) {
        mutableStateOf(
            OnboardingDraftState(
                cameraPermissionGranted = cameraController.hasCameraPermission(),
                micPermissionGranted = speechRecognizer.hasRecordAudioPermission(),
                enableMoments = enableMoments,
            ),
        )
    }
    var playedOnboardingWelcome by remember { mutableStateOf(false) }

    MomentsWidgetSyncEffect(core = core)

    LaunchedEffect(requestedTab, enableMoments) {
        if (requestedTab != null) {
            if (requestedTab == WordwayNavTab.MOMENTS && !enableMoments) {
                onConsumedRequestedTab()
                return@LaunchedEffect
            }
            activeTab = requestedTab
            onConsumedRequestedTab()
        }
    }

    val openSettings: () -> Unit = {
        activeTab = WordwayNavTab.SETTINGS
    }

    val openLearnSection: (LearnSubSection) -> Unit = { targetSection ->
        if (targetSection != LearnSubSection.REVIEW) {
            isReviewCelebrating = false
            isReviewSessionActive = false
        }
        if (targetSection != LearnSubSection.PLAY) {
            isPlayImmersive = false
        }
        learnSubSection = targetSection
        activeTab = WordwayNavTab.LEARN
    }

    WordwayTheme {
        val needsOnboarding = !learnerState.learner.onboardingCompleted
        val isDarkTop = !needsOnboarding && activeTab == WordwayNavTab.CAMERA
        val view = LocalView.current
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = !isDarkTop
            insetsController.isAppearanceLightNavigationBars = !isDarkTop
        }

        if (needsOnboarding) {
            BackHandler(enabled = onboardingDraft.showPreOnboardingAuth) {
                onboardingDraft = OnboardingFlowReducer.dismissPreOnboardingAuth(onboardingDraft)
            }
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(WordwayColors.CanvasCream)
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .imePadding(),
            ) {
                if (onboardingDraft.showPreOnboardingAuth && enableMoments) {
                    MomentsScreen(
                        core = core,
                        ttsOrchestrator = ttsOrchestrator,
                        privacyBlurProcessor = privacyBlurProcessor,
                        onRequestGoogleSignIn = onRequestGoogleSignIn,
                        onBack = {
                            onboardingDraft = OnboardingFlowReducer.dismissPreOnboardingAuth(onboardingDraft)
                        },
                        onAuthSucceeded = {
                            when (
                                val outcome =
                                    OnboardingFlowReducer.completeAfterPreOnboardingAuth(
                                        core = core,
                                        draft = onboardingDraft,
                                    )
                            ) {
                                is OnboardingCompletionOutcome.Completed -> {
                                    onboardingDraft = OnboardingFlowReducer.dismissPreOnboardingAuth(onboardingDraft)
                                    activeTab = WordwayNavTab.MOMENTS
                                }
                                is OnboardingCompletionOutcome.Failed -> {
                                    onboardingDraft =
                                        onboardingDraft.copy(
                                            showPreOnboardingAuth = false,
                                            errorMessageVi = outcome.messageVi,
                                        )
                                }
                            }
                        },
                        onOpenCamera = { activeTab = WordwayNavTab.CAMERA },
                    )
                } else {
                    OnboardingFlowScreen(
                        core = core,
                        cameraController = cameraController,
                        speechRecognizer = speechRecognizer,
                        isCloudConfigured = isCloudConfigured,
                        enableMoments = enableMoments,
                        draft = onboardingDraft,
                        onDraftChange = { onboardingDraft = it },
                        shouldPlayWelcomeAudio = !playedOnboardingWelcome,
                        onWelcomeAudioPlayed = { playedOnboardingWelcome = true },
                        onCompleted = { activeTab = WordwayNavTab.CAMERA },
                        onOpenPreOnboardingAuth = {
                            onboardingDraft = OnboardingFlowReducer.openPreOnboardingAuth(onboardingDraft)
                        },
                    )
                }
            }
            return@WordwayTheme
        }

        val isLearnFocused =
            activeTab == WordwayNavTab.LEARN &&
                WordwayNavigationPolicy.shouldHideLearnChrome(
                    subSection = learnSubSection,
                    isReviewSessionActive = isReviewSessionActive,
                    isReviewCelebrating = isReviewCelebrating,
                    isPlayImmersive = isPlayImmersive,
                )
        val hideBottomBar =
            isLearnFocused ||
                (activeTab == WordwayNavTab.CAMERA && (askState.showResultOverlay || isCameraBottomBarHidden))
        val isDarkCameraOverlay = activeTab == WordwayNavTab.CAMERA
        val useDarkNavSurface = isDarkCameraOverlay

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
                shellNotice?.let { notice ->
                    WordwayNoticeBanner(
                        text = notice.message,
                        isError = notice.isError,
                        actionLabel = "Đóng",
                        onAction = { shellNotice = null },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when (activeTab) {
                        WordwayNavTab.HOME ->
                            HomeScreen(
                                core = core,
                                onOpenReview = { openLearnSection(LearnSubSection.REVIEW) },
                                onOpenCollection = { openLearnSection(LearnSubSection.COLLECTION) },
                                onOpenCamera = { activeTab = WordwayNavTab.CAMERA },
                                onOpenCard = { cardId -> homeDetailCardId = cardId },
                            )
                        WordwayNavTab.LEARN ->
                            Column(modifier = Modifier.fillMaxSize()) {
                                if (!isLearnFocused) {
                                    LearnSegmentedHeader(
                                        core = core,
                                        selected = learnSubSection,
                                        onSelect = { nextSection ->
                                            if (nextSection != LearnSubSection.REVIEW) {
                                                isReviewCelebrating = false
                                                isReviewSessionActive = false
                                            }
                                            if (nextSection != LearnSubSection.PLAY) {
                                                isPlayImmersive = false
                                            }
                                            learnSubSection = nextSection
                                        },
                                        onCreateCard = { pendingCreateCard = true },
                                        onManageTrips = { pendingTripSheet = true },
                                    )
                                }
                                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                    when (learnSubSection) {
                                        LearnSubSection.COLLECTION ->
                                            CollectionScreen(
                                                core = core,
                                                ttsOrchestrator = ttsOrchestrator,
                                                photoCompressor = photoCompressor,
                                                stickerProcessor = stickerProcessor,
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
                                                onStartReview = { learnSubSection = LearnSubSection.REVIEW },
                                                onOpenCamera = { activeTab = WordwayNavTab.CAMERA },
                                            )
                                        LearnSubSection.REVIEW ->
                                            ReviewScreen(
                                                core = core,
                                                ttsOrchestrator = ttsOrchestrator,
                                                audioRecorder = audioRecorder,
                                                onOpenCamera = { activeTab = WordwayNavTab.CAMERA },
                                                onOpenCreateCard = {
                                                    learnSubSection = LearnSubSection.COLLECTION
                                                    pendingCreateCard = true
                                                },
                                                onOpenPlay = { openLearnSection(LearnSubSection.PLAY) },
                                                onCelebrationChanged = { isReviewCelebrating = it },
                                                onActiveReviewSessionChanged = { isReviewSessionActive = it },
                                                onExitReviewSession = {
                                                    isReviewSessionActive = false
                                                    learnSubSection = LearnSubSection.COLLECTION
                                                },
                                            )
                                        LearnSubSection.PLAY ->
                                            ProgressAndPlayScreen(
                                                core = core,
                                                ttsOrchestrator = ttsOrchestrator,
                                                audioRecorder = audioRecorder,
                                                onImmersiveChanged = { isPlayImmersive = it },
                                                onOpenSettings = openSettings,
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
                                onShowError = { shellNotice = ShellNotice(message = it, isError = true) },
                                onHideBottomBarChanged = { isCameraBottomBarHidden = it },
                                onPrewarmTtsTerm = onPrewarmTtsTerm,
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
                                    onOpenCamera = { activeTab = WordwayNavTab.CAMERA },
                                )
                            } else {
                                PacksAndSettingsScreen(
                                    core = core,
                                    ttsOrchestrator = ttsOrchestrator,
                                    isCloudConfigured = isCloudConfigured,
                                    enableMoments = false,
                                    onShowError = { shellNotice = ShellNotice(message = it, isError = true) },
                                )
                            }
                        WordwayNavTab.SETTINGS ->
                            PacksAndSettingsScreen(
                                core = core,
                                ttsOrchestrator = ttsOrchestrator,
                                isCloudConfigured = isCloudConfigured,
                                enableMoments = enableMoments,
                                onOpenMoments = { activeTab = WordwayNavTab.MOMENTS },
                                onShowError = { shellNotice = ShellNotice(message = it, isError = true) },
                            )
                    }
                }

                // Reserve exact docked bar height on light tabs so the 10.dp protruding Chụp button
                // floats seamlessly above the 2.dp divider with full touch target coverage.
                if (!hideBottomBar && !isDarkCameraOverlay) {
                    Spacer(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .height((WordwayNavigationPolicy.DOCKED_BAR_HEIGHT_DP + 2).dp),
                    )
                }
            }

            // Docked bottom bar (light surface on standard tabs; translucent dark glass on Camera)
            if (!hideBottomBar) {
                WordwayBottomBarHost(
                    core = core,
                    activeTab = activeTab,
                    enableMoments = enableMoments,
                    isDarkSurface = useDarkNavSurface,
                    onSelectTab = { nextTab -> activeTab = nextTab },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }

            // Direct in-place CardDetailSheet host for Home "Vừa học gần đây" cards
            CardDetailHost(
                core = core,
                ttsOrchestrator = ttsOrchestrator,
                photoCompressor = photoCompressor,
                stickerProcessor = stickerProcessor,
                cardId = homeDetailCardId,
                onDismiss = { homeDetailCardId = null },
                onShareCardToFriends =
                    if (enableMoments) {
                        { cardId ->
                            pendingShareCardId = cardId
                            activeTab = WordwayNavTab.MOMENTS
                        }
                    } else {
                        null
                    },
                onStatusNotice = { msg, isError -> shellNotice = ShellNotice(message = msg, isError = isError) },
            )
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
private fun LearnSegmentedHeader(
    core: WordwayCore,
    selected: LearnSubSection,
    onSelect: (LearnSubSection) -> Unit,
    onCreateCard: () -> Unit,
    onManageTrips: () -> Unit,
) {
    val cardsState by core.cards.state.collectAsState()
    val learnerState by core.learner.state.collectAsState()
    val dueCount = cardsState.dueReviewCount
    val activeTrack = learnerState.activeTrack
    val dailyPoints =
        remember(cardsState.activeTrackId, cardsState.revision) {
            core.cards.minigameDailyPoints()
        }
    val subtitleText =
        when {
            selected == LearnSubSection.PLAY -> "Luyện nhớ từ vựng qua trò chơi"
            cardsState.savedCardCount > 0 ->
                "${cardsState.savedCardCount} thẻ · Đã nhớ ${cardsState.masteredCardCount}"
            activeTrack != null ->
                "${WordwayDisplayLabels.targetLanguageNameVi(
                    activeTrack.targetLanguage,
                )} · Trình độ ${WordwayDisplayLabels.levelCode(activeTrack.targetLanguage, activeTrack.level)}"
            else -> "Sổ từ vựng cá nhân"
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
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                WordwayText(
                    text = "Học tập",
                    style = WordwayDesign.typography.headlineLarge,
                    color = WordwayColors.InkPrimary,
                )
                WordwayText(
                    text = subtitleText,
                    style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.InkSecondary,
                )
            }

            when (selected) {
                LearnSubSection.COLLECTION ->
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
                                faceColor =
                                    if (hasActiveTrip) {
                                        WordwayColors.HeroPeachBg
                                    } else {
                                        WordwayColors.SurfaceElevated
                                    },
                                borderColor =
                                    if (hasActiveTrip) {
                                        WordwayColors.ActionOrangePrimary
                                    } else {
                                        WordwayColors.BorderCrisp
                                    },
                                lipColor = if (hasActiveTrip) WordwayColors.BlobPeach else WordwayColors.LipNeutral,
                                tint =
                                    if (hasActiveTrip) {
                                        WordwayColors.ActionOrangePrimary
                                    } else {
                                        WordwayColors.InkSecondary
                                    },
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

                LearnSubSection.REVIEW ->
                    WordwayPillTag(
                        text = "Chuỗi ${learnerState.streakCount} ngày",
                        icon = WordwayIconGlyph.STAR,
                        background = WordwayColors.ActionGreenSoft,
                        contentColor = WordwayColors.PamGoodInk,
                        borderColor = null,
                        tabularNums = true,
                    )

                LearnSubSection.PLAY ->
                    WordwayPillTag(
                        text = "$dailyPoints/${MinigameRound.DAILY_POINTS_CAP} điểm",
                        icon = WordwayIconGlyph.STAR,
                        background = WordwayColors.SunGoldSoft,
                        contentColor = WordwayColors.InkWarmBrown,
                        borderColor = WordwayColors.SunGold,
                        tabularNums = true,
                    )
            }
        }

        val sections = LearnSubSection.entries
        val options =
            sections.map { section ->
                if (section == LearnSubSection.REVIEW && dueCount > 0) {
                    "${section.labelVi} ($dueCount)"
                } else {
                    section.labelVi
                }
            }
        WordwaySegmentedBar(
            options = options,
            selectedIndex = sections.indexOf(selected).coerceAtLeast(0),
            onSelectIndex = { idx -> onSelect(sections[idx]) },
        )
    }
}
