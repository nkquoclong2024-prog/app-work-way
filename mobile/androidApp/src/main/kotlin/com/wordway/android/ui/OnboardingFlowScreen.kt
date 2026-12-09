package com.wordway.android.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordway.android.platform.AndroidCameraController
import com.wordway.android.platform.AndroidSpeechRecognizerAdapter
import com.wordway.android.platform.WordwayAndroidHaptics
import com.wordway.shared.core.Learner
import com.wordway.shared.core.LearnerSlice
import com.wordway.shared.core.Level
import com.wordway.shared.core.OnboardingCompletionOutcome
import com.wordway.shared.core.Persona
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.WordwayUiTextFormatters
import com.wordway.shared.core.packs.ModelPackItemUi
import com.wordway.shared.core.packs.ModelPackRole
import com.wordway.shared.core.packs.ModelPacksUiState
import com.wordway.shared.core.packs.PackDownloadOutcome
import com.wordway.shared.core.packs.PackStage
import com.wordway.shared.core.speech.SoundCue

enum class OnboardingStep {
    WELCOME,
    LANGUAGE,
    LEVEL,
    PERSONA,
    DAILY_GOAL,
    PERMISSIONS,
    AI_SETUP,
    ACCOUNT_CHOICE,
}

data class OnboardingDraftState(
    val currentStep: OnboardingStep = OnboardingStep.WELCOME,
    val selectedLanguage: TargetLanguage = TargetLanguage.EN,
    val selectedLevel: Level = Level.A1,
    val selectedPersona: Persona = Persona.BUDDY,
    val dailyGoalMinutes: Int = Learner.DEFAULT_DAILY_GOAL_MINUTES,
    val cameraPermissionGranted: Boolean = false,
    val micPermissionGranted: Boolean = false,
    val permissionsSkipped: Boolean = false,
    val enableMoments: Boolean = true,
    val showPreOnboardingAuth: Boolean = false,
    val errorMessageVi: String? = null,
) {
    val activeSteps: List<OnboardingStep>
        get() =
            if (enableMoments) {
                OnboardingStep.entries
            } else {
                OnboardingStep.entries.filter { it != OnboardingStep.ACCOUNT_CHOICE }
            }

    val stepNumber: Int
        get() = activeSteps.indexOf(currentStep).coerceAtLeast(0) + 1

    val totalSteps: Int
        get() = activeSteps.size

    val progressFraction: Float
        get() = stepNumber.toFloat() / totalSteps.toFloat()

    val canGoBack: Boolean
        get() = currentStep != OnboardingStep.WELCOME

    val isFinalStep: Boolean
        get() = currentStep == activeSteps.last()
}

object OnboardingFlowReducer {
    fun nextStep(state: OnboardingDraftState): OnboardingDraftState {
        val entries = state.activeSteps
        val nextIndex = (entries.indexOf(state.currentStep) + 1).coerceAtMost(entries.lastIndex)
        return state.copy(currentStep = entries[nextIndex], errorMessageVi = null)
    }

    fun previousStep(state: OnboardingDraftState): OnboardingDraftState {
        val entries = state.activeSteps
        val prevIndex = (entries.indexOf(state.currentStep) - 1).coerceAtLeast(0)
        return state.copy(currentStep = entries[prevIndex], errorMessageVi = null)
    }

    fun selectLanguage(
        state: OnboardingDraftState,
        language: TargetLanguage,
    ): OnboardingDraftState = state.copy(selectedLanguage = language, errorMessageVi = null)

    fun selectLevel(
        state: OnboardingDraftState,
        level: Level,
    ): OnboardingDraftState = state.copy(selectedLevel = level, errorMessageVi = null)

    fun selectPersona(
        state: OnboardingDraftState,
        persona: Persona,
    ): OnboardingDraftState = state.copy(selectedPersona = persona, errorMessageVi = null)

    fun selectDailyGoal(
        state: OnboardingDraftState,
        minutes: Int,
    ): OnboardingDraftState {
        if (minutes !in Learner.VALID_DAILY_GOAL_MINUTES) {
            return state
        }
        return state.copy(dailyGoalMinutes = minutes, errorMessageVi = null)
    }

    fun updatePermissions(
        state: OnboardingDraftState,
        cameraGranted: Boolean,
        micGranted: Boolean,
    ): OnboardingDraftState =
        state.copy(
            cameraPermissionGranted = cameraGranted,
            micPermissionGranted = micGranted,
            errorMessageVi = null,
        )

    fun skipPermissions(state: OnboardingDraftState): OnboardingDraftState =
        state.copy(
            permissionsSkipped = true,
            currentStep = OnboardingStep.AI_SETUP,
            errorMessageVi = null,
        )

    /**
     * Opens full-screen pre-onboarding Moments Auth overlay WITHOUT completing Onboarding
     * so tapping Back returns to the exact active step with all selections preserved (ADR-0012).
     */
    fun openPreOnboardingAuth(state: OnboardingDraftState): OnboardingDraftState {
        if (!state.enableMoments) return state
        return state.copy(showPreOnboardingAuth = true, errorMessageVi = null)
    }

    /**
     * Dismisses pre-onboarding Moments Auth overlay and restores the exact Onboarding step & draft.
     */
    fun dismissPreOnboardingAuth(state: OnboardingDraftState): OnboardingDraftState =
        state.copy(showPreOnboardingAuth = false, errorMessageVi = null)

    fun complete(
        core: WordwayCore,
        draft: OnboardingDraftState,
    ): OnboardingCompletionOutcome {
        val outcome =
            core.learner.completeOnboarding(
                targetLanguage = draft.selectedLanguage,
                level = draft.selectedLevel,
                persona = draft.selectedPersona,
                dailyGoalMinutes = draft.dailyGoalMinutes,
            )
        if (outcome is OnboardingCompletionOutcome.Completed) {
            core.setBackgroundMusicActive(false)
            core.playSoundEffect(SoundCue.LESSON_FANFARE)
        }
        return outcome
    }

    /**
     * Commits Onboarding ONLY after pre-onboarding Moments authentication has actually succeeded.
     */
    fun completeAfterPreOnboardingAuth(
        core: WordwayCore,
        draft: OnboardingDraftState,
    ): OnboardingCompletionOutcome = complete(core = core, draft = draft.copy(showPreOnboardingAuth = false))
}

@Composable
fun OnboardingFlowScreen(
    core: WordwayCore,
    cameraController: AndroidCameraController,
    speechRecognizer: AndroidSpeechRecognizerAdapter,
    isCloudConfigured: Boolean,
    enableMoments: Boolean = true,
    draft: OnboardingDraftState,
    onDraftChange: (OnboardingDraftState) -> Unit,
    shouldPlayWelcomeAudio: Boolean = true,
    onWelcomeAudioPlayed: () -> Unit = {},
    onCompleted: () -> Unit = {},
    onOpenPreOnboardingAuth: () -> Unit = {},
) {
    val view = LocalView.current
    val learnerState by core.learner.state.collectAsState()
    val modelPacksState by core.modelPacks.state.collectAsState()
    val hapticsEnabled = learnerState.learner.hapticsEnabled

    var showCloudConsentDialog by remember { mutableStateOf(false) }

    val cameraPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            onDraftChange(
                OnboardingFlowReducer.updatePermissions(
                    state = draft,
                    cameraGranted = granted || cameraController.hasCameraPermission(),
                    micGranted = draft.micPermissionGranted || speechRecognizer.hasRecordAudioPermission(),
                ),
            )
            if (granted) {
                core.playSoundEffect(SoundCue.CORRECT_STEP_1)
                WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
            }
        }

    val micPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            speechRecognizer.refreshAvailability()
            onDraftChange(
                OnboardingFlowReducer.updatePermissions(
                    state = draft,
                    cameraGranted = draft.cameraPermissionGranted || cameraController.hasCameraPermission(),
                    micGranted = granted || speechRecognizer.hasRecordAudioPermission(),
                ),
            )
            if (granted) {
                core.playSoundEffect(SoundCue.CORRECT_STEP_1)
                WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
            }
        }

    LaunchedEffect(shouldPlayWelcomeAudio) {
        if (shouldPlayWelcomeAudio) {
            core.playSoundEffect(SoundCue.ONBOARDING_WELCOME)
            onWelcomeAudioPlayed()
        }
        core.setBackgroundMusicActive(true)
    }

    DisposableEffect(Unit) {
        onDispose {
            core.setBackgroundMusicActive(false)
        }
    }

    fun playSelectionFeedback() {
        core.playSoundEffect(SoundCue.TAP)
        WordwayAndroidHaptics.performTap(view, hapticsEnabled)
    }

    fun finishOnboardingOffline() {
        when (val outcome = OnboardingFlowReducer.complete(core = core, draft = draft)) {
            is OnboardingCompletionOutcome.Completed -> {
                WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                onCompleted()
            }
            is OnboardingCompletionOutcome.Failed -> {
                WordwayAndroidHaptics.performError(view, hapticsEnabled)
                onDraftChange(draft.copy(errorMessageVi = outcome.messageVi))
            }
        }
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(WordwayColors.CanvasCream),
    ) {
        WordwaySceneryBackdrop(
            showCornerBlobs = true,
            showSparkles = draft.currentStep == OnboardingStep.WELCOME,
            showMeadowHills = draft.currentStep == OnboardingStep.WELCOME,
        )

        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar: Back + glossy 3D Duolingo-style progress bar
            if (draft.currentStep != OnboardingStep.WELCOME) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayIconButton(
                        glyph = WordwayIconGlyph.BACK,
                        onClick = {
                            playSelectionFeedback()
                            onDraftChange(OnboardingFlowReducer.previousStep(draft))
                        },
                        size = 44.dp,
                        cornerRadius = 14.dp,
                        contentDescription = "Quay lại bước trước",
                    )
                    WordwayProgressBar(
                        progress = draft.progressFraction,
                        fillColor = WordwayColors.ActionGreenPrimary,
                        height = 14.dp,
                        modifier = Modifier.weight(1f),
                    )
                    WordwayText(
                        text = "${draft.stepNumber}/${draft.totalSteps}",
                        style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                        color = WordwayColors.InkSecondary,
                    )
                }
            } else {
                Spacer(Modifier.height(20.dp))
            }

            draft.errorMessageVi?.let { err ->
                WordwayNoticeBanner(
                    text = err,
                    isError = true,
                    actionLabel = "Đóng",
                    onAction = { onDraftChange(draft.copy(errorMessageVi = null)) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            // Main step content
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                when (draft.currentStep) {
                    OnboardingStep.WELCOME -> OnboardingWelcomeStep()
                    OnboardingStep.LANGUAGE ->
                        OnboardingLanguageStep(
                            selectedLanguage = draft.selectedLanguage,
                            onSelect = { lang ->
                                playSelectionFeedback()
                                onDraftChange(OnboardingFlowReducer.selectLanguage(draft, lang))
                            },
                        )
                    OnboardingStep.LEVEL ->
                        OnboardingLevelStep(
                            selectedLanguage = draft.selectedLanguage,
                            selectedLevel = draft.selectedLevel,
                            onSelectLevel = { level ->
                                playSelectionFeedback()
                                onDraftChange(OnboardingFlowReducer.selectLevel(draft, level))
                            },
                        )
                    OnboardingStep.PERSONA ->
                        OnboardingPersonaStep(
                            selectedPersona = draft.selectedPersona,
                            onSelectPersona = { persona ->
                                playSelectionFeedback()
                                onDraftChange(OnboardingFlowReducer.selectPersona(draft, persona))
                            },
                        )
                    OnboardingStep.DAILY_GOAL ->
                        OnboardingDailyGoalStep(
                            selectedMinutes = draft.dailyGoalMinutes,
                            onSelectMinutes = { minutes ->
                                playSelectionFeedback()
                                onDraftChange(OnboardingFlowReducer.selectDailyGoal(draft, minutes))
                            },
                        )
                    OnboardingStep.PERMISSIONS ->
                        OnboardingPermissionsStep(
                            cameraGranted = draft.cameraPermissionGranted,
                            micGranted = draft.micPermissionGranted,
                            onRequestCamera = {
                                playSelectionFeedback()
                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            },
                            onRequestMic = {
                                playSelectionFeedback()
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            },
                            onSkip = {
                                playSelectionFeedback()
                                onDraftChange(OnboardingFlowReducer.skipPermissions(draft))
                            },
                        )
                    OnboardingStep.AI_SETUP ->
                        OnboardingAiSetupStep(
                            core = core,
                            selectedLanguage = draft.selectedLanguage,
                            learnerState = learnerState,
                            modelPacksState = modelPacksState,
                            isCloudConfigured = isCloudConfigured,
                            onRequestCloud = {
                                playSelectionFeedback()
                                if (CloudConsentGate.requestCloudProcessing(
                                        core = core,
                                        onError = { msg -> onDraftChange(draft.copy(errorMessageVi = msg)) },
                                    ) == CloudFallbackRequestOutcome.SHOW_DISCLOSURE_DIALOG
                                ) {
                                    showCloudConsentDialog = true
                                }
                            },
                            onShowError = { msg -> onDraftChange(draft.copy(errorMessageVi = msg)) },
                        )
                    OnboardingStep.ACCOUNT_CHOICE ->
                        OnboardingAccountChoiceStep(
                            onChooseOffline = { finishOnboardingOffline() },
                            onChooseMomentsAuth = {
                                playSelectionFeedback()
                                onOpenPreOnboardingAuth()
                            },
                        )
                }
                Spacer(Modifier.height(12.dp))
            }

            // Pinned bottom 3D tactile CTA footer
            if (draft.currentStep != OnboardingStep.ACCOUNT_CHOICE) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .background(WordwayColors.CanvasCream)
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val primaryText =
                        when (draft.currentStep) {
                            OnboardingStep.WELCOME -> "Bắt đầu"
                            OnboardingStep.DAILY_GOAL -> "Mình cam kết!"
                            OnboardingStep.AI_SETUP -> if (draft.isFinalStep) "Bắt đầu học ngay" else "Tiếp tục"
                            else -> "Tiếp tục"
                        }
                    val primaryTone =
                        when {
                            draft.isFinalStep -> WordwayButtonTone.SUCCESS
                            draft.currentStep == OnboardingStep.WELCOME -> WordwayButtonTone.TANGERINE
                            else -> WordwayButtonTone.BURNT_ORANGE
                        }
                    WordwayPrimaryButton(
                        text = primaryText,
                        icon = if (draft.isFinalStep) WordwayIconGlyph.CHECK else WordwayIconGlyph.FORWARD,
                        tone = primaryTone,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            if (draft.isFinalStep) {
                                finishOnboardingOffline()
                            } else {
                                playSelectionFeedback()
                                onDraftChange(OnboardingFlowReducer.nextStep(draft))
                            }
                        },
                    )
                    if (draft.currentStep == OnboardingStep.WELCOME && enableMoments) {
                        WordwayGhostButton(
                            text = "Đã có tài khoản? Đăng nhập",
                            onClick = {
                                playSelectionFeedback()
                                onOpenPreOnboardingAuth()
                            },
                        )
                    }
                }
            }
        }
    }

    ModelPackPromptDialog(
        prompt = modelPacksState.activePrompt,
        onResolve = { choice -> core.modelPacks.resolvePrompt(choice) },
    )

    if (showCloudConsentDialog) {
        WordwayCloudConsentDialog(
            onDismissRequest = { showCloudConsentDialog = false },
            onConfirm = {
                CloudConsentGate.confirmDisclosureAndEnableCloud(
                    core = core,
                    onError = { msg -> onDraftChange(draft.copy(errorMessageVi = msg)) },
                )
                showCloudConsentDialog = false
            },
        )
    }
}

@Composable
private fun OnboardingWelcomeStep() {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(top = 24.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        WordwayWordmark(
            fontSize = 30.sp,
            showOrangeEmblem = true,
            showRays = true,
        )
        Spacer(Modifier.height(6.dp))
        PointedSpeechBubble(
            text = "Xin chào! Mình là Bé Cam. Hãy cùng học ngoại ngữ thật tự nhiên từ những đồ vật quanh bạn nhé!",
            tailPosition = SpeechBubbleTailPosition.BOTTOM,
            modifier = Modifier.fillMaxWidth(),
        )
        WordwayMascotView(
            pose = WordwayMascotPose.WAVE_BYE,
            height = 176.dp,
            animated = true,
            showShadow = true,
            showSparkles = true,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayPillTag(
                text = "Chụp & hỏi ngay",
                icon = WordwayIconGlyph.CAMERA,
                background = WordwayColors.HeroPeachBg,
                contentColor = WordwayColors.ActionOrangeInk,
            )
            WordwayPillTag(
                text = "Học ngoại tuyến",
                icon = WordwayIconGlyph.SPARKLE,
                background = WordwayColors.ActionGreenSoft,
                contentColor = WordwayColors.PamGoodInk,
                borderColor = null,
            )
        }
    }
}

@Composable
private fun OnboardingLanguageStep(
    selectedLanguage: TargetLanguage,
    onSelect: (TargetLanguage) -> Unit,
) {
    OnboardingMascotSpeechRow(
        pose = WordwayMascotPose.EXPLORE,
        messageVi = "Bạn muốn học ngôn ngữ nào cùng Bé Cam?",
    )
    WordwayPillTag(
        text = "Ngôn ngữ gốc: Tiếng Việt",
        background = WordwayColors.SurfaceTonal,
        contentColor = WordwayColors.InkSecondary,
    )
    WordwayDisplayLabels.supportedV1TargetLanguages.forEach { lang ->
        val selected = lang == selectedLanguage
        val subtitle =
            when (lang) {
                TargetLanguage.EN -> "Giao tiếp quốc tế · Du lịch & công việc"
                TargetLanguage.JA -> "Chữ Kana/Kanji · Đời sống & văn hóa Nhật"
                TargetLanguage.KO -> "Hangul · Phim ảnh, ẩm thực & giao tiếp"
                TargetLanguage.ZH -> "Tiếng Hoa phổ thông · Pinyin dễ nhớ"
                TargetLanguage.FR -> "Ngữ điệu thanh lịch · Du lịch & học thuật"
            }
        OnboardingSelectableTile(
            selected = selected,
            onClick = { onSelect(lang) },
        ) {
            Box(
                modifier =
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (selected) WordwayColors.ActionOrangePrimary else WordwayColors.SurfaceTonal)
                        .border(
                            1.5.dp,
                            if (selected) WordwayColors.ActionOrangePrimary else WordwayColors.BorderTonal,
                            RoundedCornerShape(14.dp),
                        ),
                contentAlignment = Alignment.Center,
            ) {
                WordwayText(
                    text = lang.isoCode.uppercase(),
                    style = WordwayDesign.typography.labelButton,
                    color = if (selected) WordwayColors.InkOnDark else WordwayColors.ActionOrangeInk,
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                WordwayText(
                    text = WordwayDisplayLabels.targetLanguageNameVi(lang),
                    style = WordwayDesign.typography.titleMedium,
                    color = WordwayColors.InkPrimary,
                )
                WordwayText(
                    text = subtitle,
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
            }
            if (selected) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.CHECK,
                    tint = WordwayColors.ActionOrangePrimary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun OnboardingLevelStep(
    selectedLanguage: TargetLanguage,
    selectedLevel: Level,
    onSelectLevel: (Level) -> Unit,
) {
    val langName = WordwayDisplayLabels.targetLanguageNameVi(selectedLanguage)
    val scaleName = WordwayDisplayLabels.levelScaleName(selectedLanguage)
    OnboardingMascotSpeechRow(
        pose = WordwayMascotPose.BOOK,
        messageVi = "Trình độ $langName hiện tại của bạn đang ở mức nào?",
    )
    WordwayPillTag(
        text = "Thang $scaleName",
        background = WordwayColors.SurfaceTonal,
        contentColor = WordwayColors.ActionOrangeInk,
    )

    Level.entries.forEachIndexed { idx, level ->
        val selected = level == selectedLevel
        val levelCode = WordwayDisplayLabels.levelCode(selectedLanguage, level)
        val tierLabel = WordwayDisplayLabels.levelDescriptionVi(selectedLanguage, level)
        val description =
            when (level) {
                Level.A1 -> "Mới bắt đầu làm quen"
                Level.A2 -> "Biết vài từ và mẫu câu đơn giản"
                Level.B1 -> "Giao tiếp được trong tình huống hằng ngày"
                Level.B2 -> "Khá tự tin đọc hiểu và trao đổi"
                Level.C1 -> "Thành thạo, muốn mở rộng sắc thái từ"
            }
        OnboardingSelectableTile(
            selected = selected,
            onClick = { onSelectLevel(level) },
        ) {
            LevelSignalBarsIcon(
                filledBars = idx + 1,
                totalBars = Level.entries.size,
                active = selected,
                modifier = Modifier.size(width = 34.dp, height = 26.dp),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                WordwayText(
                    text = "$levelCode · $tierLabel",
                    style = WordwayDesign.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    color = if (selected) WordwayColors.ActionOrangePrimary else WordwayColors.InkPrimary,
                )
                WordwayText(
                    text = description,
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
            }
            if (selected) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.CHECK,
                    tint = WordwayColors.ActionOrangePrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun OnboardingPersonaStep(
    selectedPersona: Persona,
    onSelectPersona: (Persona) -> Unit,
) {
    OnboardingMascotSpeechRow(
        pose = WordwayMascotPose.FRIENDS,
        messageVi = "Bạn thích gia sư Bé Cam trò chuyện theo phong cách nào?",
    )

    Persona.entries.forEach { persona ->
        val selected = persona == selectedPersona
        val glyph =
            when (persona) {
                Persona.BUDDY -> WordwayIconGlyph.HEART
                Persona.COACH -> WordwayIconGlyph.LIBRARY
                Persona.TRAVELER -> WordwayIconGlyph.FLAG
            }
        OnboardingSelectableTile(
            selected = selected,
            onClick = { onSelectPersona(persona) },
        ) {
            Box(
                modifier =
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(if (selected) WordwayColors.ActionOrangePrimary else WordwayColors.SurfaceTonal),
                contentAlignment = Alignment.Center,
            ) {
                WordwayIcon(
                    glyph = glyph,
                    tint = if (selected) WordwayColors.InkOnDark else WordwayColors.ActionOrangeInk,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                WordwayText(
                    text = persona.displayNameVi,
                    style = WordwayDesign.typography.titleMedium,
                    color = if (selected) WordwayColors.ActionOrangePrimary else WordwayColors.InkPrimary,
                )
                WordwayText(
                    text = persona.descriptionVi,
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
            }
            if (selected) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.CHECK,
                    tint = WordwayColors.ActionOrangePrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun OnboardingAccountChoiceStep(
    onChooseOffline: () -> Unit,
    onChooseMomentsAuth: () -> Unit,
) {
    OnboardingMascotSpeechRow(
        pose = WordwayMascotPose.CELEBRATE,
        messageVi = "Mọi thứ đã sẵn sàng! Bạn muốn học ngoại tuyến ngay hay kết nối Moments với bạn bè?",
    )

    // Choice 1: Recommended Offline-first entry (zero account required)
    OnboardingChoiceActionCard(
        badgeText = "Khuyên dùng · Riêng tư",
        title = "Chạy ngoại tuyến ngay",
        subtitle = "Học hoàn toàn trên thiết bị, không cần tài khoản. Dữ liệu chỉ lưu cục bộ.",
        icon = WordwayIconGlyph.CAMERA,
        palette =
            OnboardingChoicePalette(
                badgeBg = WordwayColors.ActionGreenSoft,
                badgeInk = WordwayColors.PamGoodInk,
                accentBg = WordwayColors.HeroMintBg,
                borderColor = WordwayColors.ActionGreenPrimary,
                lipColor = WordwayColors.ActionGreenLip,
                iconBg = WordwayColors.ActionGreenPrimary,
            ),
        onClick = onChooseOffline,
    )

    // Choice 2: Optional unified Moments sign-in / sign-up (ADR-0012 — non-destructive Back!)
    OnboardingChoiceActionCard(
        badgeText = "Tùy chọn · Vòng bạn bè",
        title = "Đăng nhập hoặc tạo Moments",
        subtitle = "Chia sẻ thẻ từ vựng với vòng tròn bạn bè.",
        icon = WordwayIconGlyph.HEART,
        palette =
            OnboardingChoicePalette(
                badgeBg = WordwayColors.HeroPeachBg,
                badgeInk = WordwayColors.ActionOrangeInk,
                accentBg = WordwayColors.SurfaceElevated,
                borderColor = WordwayColors.BorderCrisp,
                lipColor = WordwayColors.LipNeutral,
                iconBg = WordwayColors.ActionOrangePrimary,
            ),
        onClick = onChooseMomentsAuth,
    )

    WordwayText(
        text = "Bạn luôn có thể đăng nhập hoặc tạo Moments sau trong tab Moments bất cứ lúc nào.",
        style = WordwayDesign.typography.bodySmall,
        color = WordwayColors.InkSecondary,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
}

private data class OnboardingChoicePalette(
    val badgeBg: Color,
    val badgeInk: Color,
    val accentBg: Color,
    val borderColor: Color,
    val lipColor: Color,
    val iconBg: Color,
)

@Composable
private fun OnboardingChoiceActionCard(
    badgeText: String,
    title: String,
    subtitle: String,
    icon: WordwayIconGlyph,
    palette: OnboardingChoicePalette,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val shape = RoundedCornerShape(22.dp)

    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick,
                ),
    ) {
        Box(
            modifier =
                Modifier
                    .matchParentSize()
                    .padding(top = 4.dp)
                    .clip(shape)
                    .background(palette.lipColor),
        )
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp)
                    .offset(y = if (pressed) 2.5.dp else 0.dp)
                    .clip(shape)
                    .background(palette.accentBg)
                    .border(2.dp, palette.borderColor, shape)
                    .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WordwayPillTag(
                text = badgeText,
                background = palette.badgeBg,
                contentColor = palette.badgeInk,
                borderColor = null,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(palette.iconBg),
                    contentAlignment = Alignment.Center,
                ) {
                    WordwayIcon(
                        glyph = icon,
                        tint = WordwayColors.InkOnDark,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    WordwayText(
                        text = title,
                        style = WordwayDesign.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = WordwayColors.InkPrimary,
                    )
                    WordwayText(
                        text = subtitle,
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.InkSecondary,
                    )
                }
                WordwayIcon(
                    glyph = WordwayIconGlyph.FORWARD,
                    tint = WordwayColors.InkSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun OnboardingDailyGoalStep(
    selectedMinutes: Int,
    onSelectMinutes: (Int) -> Unit,
) {
    OnboardingMascotSpeechRow(
        pose = WordwayMascotPose.ARCADE,
        messageVi = "Mục tiêu học mỗi ngày của bạn là bao nhiêu phút?",
    )
    val goalOptions =
        listOf(
            5 to "Thư giãn",
            10 to "Đều đặn",
            15 to "Nghiêm túc",
            20 to "Tăng tốc",
        )
    goalOptions.forEach { (minutes, paceLabel) ->
        val selected = minutes == selectedMinutes
        OnboardingSelectableTile(
            selected = selected,
            onClick = { onSelectMinutes(minutes) },
        ) {
            WordwayText(
                text = "$minutes phút / ngày",
                style =
                    WordwayDesign.typography.titleMedium.copy(
                        fontFeatureSettings = "tnum",
                        fontWeight = FontWeight.Bold,
                    ),
                color = if (selected) WordwayColors.ActionOrangePrimary else WordwayColors.InkPrimary,
                modifier = Modifier.weight(1f),
            )
            if (minutes == Learner.DEFAULT_DAILY_GOAL_MINUTES) {
                WordwayPillTag(
                    text = "Phổ biến",
                    background = WordwayColors.ActionGreenSoft,
                    contentColor = WordwayColors.PamGoodInk,
                    borderColor = null,
                )
            }
            WordwayText(
                text = paceLabel,
                style = WordwayDesign.typography.titleSmall,
                color = if (selected) WordwayColors.ActionOrangeInk else WordwayColors.InkSecondary,
            )
        }
    }
}

@Composable
private fun OnboardingPermissionsStep(
    cameraGranted: Boolean,
    micGranted: Boolean,
    onRequestCamera: () -> Unit,
    onRequestMic: () -> Unit,
    onSkip: () -> Unit,
) {
    OnboardingMascotSpeechRow(
        pose = WordwayMascotPose.CAMERA,
        messageVi = "Cho phép Camera và Micro để Bé Cam nhìn và nghe cùng bạn nhé!",
    )

    WordwayCard(
        cornerRadius = 22.dp,
        containerColor = WordwayColors.SurfaceElevated,
        contentPadding = PaddingValues(16.dp),
        showBottomLip = true,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(WordwayColors.HeroPeachBg),
                contentAlignment = Alignment.Center,
            ) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.CAMERA,
                    tint = WordwayColors.ActionOrangePrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                WordwayText(
                    text = "Camera để học từ vật thật",
                    style = WordwayDesign.typography.titleSmall,
                )
                WordwayText(
                    text = "Chụp đồ vật, bảng hiệu quanh bạn để tách nhãn dán và tạo thẻ từ vựng ngay trên máy.",
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
            }
        }
        if (cameraGranted) {
            WordwayPillTag(
                text = "Đã cấp quyền Camera",
                icon = WordwayIconGlyph.CHECK,
                background = WordwayColors.ActionGreenSoft,
                contentColor = WordwayColors.PamGoodInk,
                borderColor = WordwayColors.ActionGreenPrimary,
            )
        } else {
            WordwayPrimaryButton(
                text = "Cấp quyền Camera",
                icon = WordwayIconGlyph.CAMERA,
                tone = WordwayButtonTone.TANGERINE,
                compact = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = onRequestCamera,
            )
        }

        WordwayDivider()

        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(WordwayColors.HeroMintBg),
                contentAlignment = Alignment.Center,
            ) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.MIC,
                    tint = WordwayColors.ActionGreenPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                WordwayText(
                    text = "Micro để hỏi & luyện phát âm",
                    style = WordwayDesign.typography.titleSmall,
                )
                WordwayText(
                    text =
                        "Nói câu hỏi tiếng Việt tự nhiên và đọc thử từ vựng " +
                            "mà không gửi âm thanh ra ngoài khi học ngoại tuyến.",
                    style = WordwayDesign.typography.bodySmall,
                    color = WordwayColors.InkSecondary,
                )
            }
        }
        if (micGranted) {
            WordwayPillTag(
                text = "Đã cấp quyền Micro",
                icon = WordwayIconGlyph.CHECK,
                background = WordwayColors.ActionGreenSoft,
                contentColor = WordwayColors.PamGoodInk,
                borderColor = WordwayColors.ActionGreenPrimary,
            )
        } else {
            WordwaySecondaryButton(
                text = "Cấp quyền Micro",
                icon = WordwayIconGlyph.MIC,
                compact = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = onRequestMic,
            )
        }
    }

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        WordwayGhostButton(
            text = "Để sau",
            onClick = onSkip,
        )
    }
}

@Composable
private fun OnboardingAiSetupStep(
    core: WordwayCore,
    selectedLanguage: TargetLanguage,
    learnerState: LearnerSlice,
    modelPacksState: ModelPacksUiState,
    isCloudConfigured: Boolean,
    onRequestCloud: () -> Unit,
    onShowError: (String) -> Unit,
) {
    OnboardingMascotSpeechRow(
        pose = WordwayMascotPose.CELEBRATE,
        messageVi = "Sẵn sàng rồi! Chọn gói AI ngoại tuyến chạy nền hoặc bắt đầu khám phá ngay.",
    )

    val recommendedPackId = learnerState.recommendedOfflinePackId
    val recommendedItem =
        modelPacksState.visibleV1Items.firstOrNull { it.descriptor.id == recommendedPackId }
            ?: modelPacksState.visibleV1Items.firstOrNull()
    val onboardingSpeechIds =
        remember(selectedLanguage) {
            core.modelPacks.onboardingSpeechPackIds(selectedLanguage)
        }
    val onboardingSpeechItems =
        remember(onboardingSpeechIds, modelPacksState.speechPackItems) {
            val byId = modelPacksState.speechPackItems.associateBy { it.descriptor.id }
            onboardingSpeechIds.mapNotNull { byId[it] }
        }
    val optionalAsrPackId =
        remember(selectedLanguage) {
            core.modelPacks.optionalOnboardingAsrPackId(selectedLanguage)
        }
    val optionalAsrItem =
        remember(optionalAsrPackId, onboardingSpeechIds, modelPacksState.speechPackItems) {
            if (optionalAsrPackId == null || optionalAsrPackId in onboardingSpeechIds) {
                null
            } else {
                modelPacksState.speechPackItems.firstOrNull { it.descriptor.id == optionalAsrPackId }
            }
        }

    WordwayCard(
        cornerRadius = 22.dp,
        containerColor = WordwayColors.HeroPeachBg,
        borderColor = WordwayColors.BorderTonal,
        lipColor = WordwayColors.BlobPeach,
        contentPadding = PaddingValues(16.dp),
        showBottomLip = true,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayText(
                text = "Trợ lý AI trên thiết bị",
                style = WordwayDesign.typography.titleMedium,
            )
            WordwayPillTag(
                text = "Khuyên dùng cho máy này",
                icon = WordwayIconGlyph.SPARKLE,
                background = WordwayColors.ActionGreenSoft,
                contentColor = WordwayColors.PamGoodInk,
                borderColor = null,
            )
        }

        val assessment = learnerState.deviceAssessment
        val deviceSummary =
            if (assessment != null) {
                val accelText =
                    if (assessment.capabilities.hasNpuOrNeuralEngine) {
                        "hỗ trợ tăng tốc phần cứng"
                    } else {
                        "xử lý ổn định trên CPU"
                    }
                "Thiết bị của bạn phù hợp gói ngoại tuyến ($accelText). Mọi ảnh và câu hỏi luôn ở lại trên máy."
            } else {
                "Tải gói AI chạy nền qua Wi-Fi để chỉ camera hỏi từ mọi lúc không cần mạng."
            }
        WordwayText(
            text = deviceSummary,
            style = WordwayDesign.typography.bodySmall,
            color = WordwayColors.InkSecondary,
        )

        if (recommendedItem != null) {
            val desc = recommendedItem.descriptor
            val sizeLabel = WordwayDisplayLabels.formatBytesVi(desc.sizeBytes)
            val title = WordwayDisplayLabels.offlinePackFriendlyTitleVi(desc.id)
            val subtitle = "$sizeLabel · ${WordwayDisplayLabels.offlinePackFriendlySubtitleVi(desc.id)}"

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(WordwayColors.SurfaceElevated)
                        .border(1.5.dp, WordwayColors.BorderCrisp, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WordwayText(
                    text = title,
                    style = WordwayDesign.typography.titleSmall,
                )
                WordwayText(
                    text = subtitle,
                    style = WordwayDesign.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.InkSecondary,
                )
                when (val stage = recommendedItem.stage) {
                    is PackStage.Installed -> {
                        WordwayPillTag(
                            text = "Đã sẵn sàng ngoại tuyến",
                            icon = WordwayIconGlyph.CHECK,
                            background = WordwayColors.ActionGreenSoft,
                            contentColor = WordwayColors.PamGoodInk,
                            borderColor = null,
                        )
                    }
                    is PackStage.Downloading -> {
                        WordwayProgressBar(
                            progress = recommendedItem.progressFraction,
                            fillColor = WordwayColors.BrandTangerine,
                        )
                        val statusTail =
                            WordwayUiTextFormatters.formatPackDownloadStatusVi(
                                statusDetailVi = stage.statusDetailVi ?: recommendedItem.statusDetailVi,
                                speedBytesPerSec = stage.speedBytesPerSec,
                                etaSeconds = stage.etaSeconds,
                            )
                        WordwayText(
                            text = "${recommendedItem.percent}% · $statusTail",
                            style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                            color = WordwayColors.ActionOrangeInk,
                        )
                    }
                    is PackStage.Verifying -> {
                        WordwayProgressBar(
                            progress = 1f,
                            fillColor = WordwayColors.ActionGreenPrimary,
                        )
                        WordwayText(
                            text =
                                WordwayUiTextFormatters.formatPackVerifyStatusVi(
                                    statusDetailVi = stage.statusDetailVi ?: recommendedItem.statusDetailVi,
                                ),
                            style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                            color = WordwayColors.PamGoodInk,
                        )
                    }
                    is PackStage.Paused,
                    is PackStage.Failed,
                    is PackStage.MirrorUnavailable,
                    PackStage.NotDownloaded,
                    -> {
                        WordwaySecondaryButton(
                            text =
                                if (stage is PackStage.Paused) {
                                    "Tiếp tục tải chạy nền"
                                } else {
                                    "Tải chạy nền (~$sizeLabel)"
                                },
                            icon = WordwayIconGlyph.FORWARD,
                            compact = true,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                when (val res = core.modelPacks.downloadPack(desc.id)) {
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
            }
        }

        if (isCloudConfigured) {
            WordwaySecondaryButton(
                text =
                    if (learnerState.processingMode == ProcessingMode.CLOUD) {
                        "Đang bật AI đám mây"
                    } else {
                        "Hoặc bật AI đám mây (tùy chọn)"
                    },
                compact = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = onRequestCloud,
            )
        }
    }

    if (onboardingSpeechItems.isNotEmpty()) {
        WordwayCard(
            cornerRadius = 22.dp,
            containerColor = WordwayColors.SurfaceElevated,
            borderColor = WordwayColors.BorderCrisp,
            lipColor = WordwayColors.LipNeutral,
            contentPadding = PaddingValues(16.dp),
            showBottomLip = true,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayText(
                    text = "Giọng nói ngoại tuyến (TTS & ASR)",
                    style = WordwayDesign.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                WordwayPillTag(
                    text = "Tùy chọn",
                    background = WordwayColors.HeroMintBg,
                    contentColor = WordwayColors.PamGoodInk,
                    borderColor = null,
                )
            }
            WordwayText(
                text =
                    "Tải thêm giọng đọc Supertonic 3 và nhận dạng giọng nói ngay trên máy " +
                        "để luyện nói tự nhiên không cần mạng.",
                style = WordwayDesign.typography.bodySmall,
                color = WordwayColors.InkSecondary,
            )
            onboardingSpeechItems.forEach { speechItem ->
                OnboardingSpeechPackRow(
                    item = speechItem,
                    onDownload = {
                        when (val res = core.modelPacks.downloadPack(speechItem.descriptor.id)) {
                            is PackDownloadOutcome.Failed -> onShowError(res.messageVi)
                            is PackDownloadOutcome.Started,
                            is PackDownloadOutcome.AlreadyInstalled,
                            is PackDownloadOutcome.AlreadyDownloading,
                            is PackDownloadOutcome.PromptRequired,
                            -> Unit
                        }
                    },
                    onPause = { core.modelPacks.pauseDownload(speechItem.descriptor.id) },
                )
            }
            if (optionalAsrItem != null) {
                WordwayDivider()
                WordwayText(
                    text = "Tùy chọn: Nhận dạng giọng nói đa ngôn ngữ (Whisper) cho trò chơi nói từ",
                    style = WordwayDesign.typography.labelChip,
                    color = WordwayColors.InkSecondary,
                )
                OnboardingSpeechPackRow(
                    item = optionalAsrItem,
                    onDownload = {
                        when (val res = core.modelPacks.downloadPack(optionalAsrItem.descriptor.id)) {
                            is PackDownloadOutcome.Failed -> onShowError(res.messageVi)
                            is PackDownloadOutcome.Started,
                            is PackDownloadOutcome.AlreadyInstalled,
                            is PackDownloadOutcome.AlreadyDownloading,
                            is PackDownloadOutcome.PromptRequired,
                            -> Unit
                        }
                    },
                    onPause = { core.modelPacks.pauseDownload(optionalAsrItem.descriptor.id) },
                )
            }
        }
    }

    WordwayText(
        text = "Bạn luôn có thể bấm “Bắt đầu học ngay” để khám phá bộ thẻ và trò chơi trong khi gói AI tải ở nền.",
        style = WordwayDesign.typography.bodySmall,
        color = WordwayColors.InkSecondary,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun OnboardingSpeechPackRow(
    item: ModelPackItemUi,
    onDownload: () -> Unit,
    onPause: () -> Unit,
) {
    val desc = item.descriptor
    val sizeLabel = WordwayDisplayLabels.formatBytesVi(desc.sizeBytes)
    val title = WordwayDisplayLabels.offlinePackFriendlyTitleVi(desc.id)
    val roleLabel = if (desc.packRole == ModelPackRole.SPEECH_ASR) "ASR" else "TTS"
    val roleIcon = if (desc.packRole == ModelPackRole.SPEECH_ASR) WordwayIconGlyph.MIC else WordwayIconGlyph.SPEAKER
    val stage = item.stage

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(WordwayColors.CanvasCream)
                .border(1.2.dp, WordwayColors.BorderCrisp, RoundedCornerShape(16.dp))
                .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayPillTag(
                        text = roleLabel,
                        icon = roleIcon,
                        background = WordwayColors.HeroPeachBg,
                        contentColor = WordwayColors.ActionOrangeInk,
                        borderColor = null,
                    )
                    WordwayText(
                        text = title,
                        style = WordwayDesign.typography.titleSmall,
                        color = WordwayColors.InkPrimary,
                    )
                }
                WordwayText(
                    text = "$sizeLabel · ${WordwayDisplayLabels.offlinePackFriendlySubtitleVi(desc.id)}",
                    style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.InkSecondary,
                )
            }
            when (stage) {
                is PackStage.Installed -> {
                    WordwayPillTag(
                        text = "Đã cài",
                        icon = WordwayIconGlyph.CHECK,
                        background = WordwayColors.ActionGreenSoft,
                        contentColor = WordwayColors.PamGoodInk,
                        borderColor = null,
                    )
                }
                is PackStage.Downloading,
                is PackStage.Verifying,
                -> {
                    WordwayTonalChip(
                        text = "Tạm dừng",
                        selected = false,
                        onClick = onPause,
                    )
                }
                is PackStage.Paused -> {
                    WordwayTonalChip(
                        text = "Tiếp tục",
                        selected = true,
                        onClick = onDownload,
                    )
                }
                is PackStage.Failed,
                PackStage.NotDownloaded,
                -> {
                    WordwayTonalChip(
                        text = "Tải về",
                        selected = true,
                        onClick = onDownload,
                    )
                }
                is PackStage.MirrorUnavailable -> {
                    WordwayPillTag(
                        text = "Chưa có",
                        background = WordwayColors.SurfaceMuted,
                        contentColor = WordwayColors.InkSecondary,
                        borderColor = null,
                    )
                }
            }
        }
        when (stage) {
            is PackStage.Downloading -> {
                WordwayProgressBar(
                    progress = item.progressFraction,
                    fillColor = WordwayColors.BrandTangerine,
                )
                val statusTail =
                    WordwayUiTextFormatters.formatPackDownloadStatusVi(
                        statusDetailVi = stage.statusDetailVi ?: item.statusDetailVi,
                        speedBytesPerSec = stage.speedBytesPerSec,
                        etaSeconds = stage.etaSeconds,
                    )
                WordwayText(
                    text = "${item.percent}% · $statusTail",
                    style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.ActionOrangeInk,
                )
            }
            is PackStage.Verifying -> {
                WordwayProgressBar(
                    progress = 1f,
                    fillColor = WordwayColors.ActionGreenPrimary,
                )
                WordwayText(
                    text =
                        WordwayUiTextFormatters.formatPackVerifyStatusVi(
                            statusDetailVi = stage.statusDetailVi ?: item.statusDetailVi,
                        ),
                    style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.PamGoodInk,
                )
            }
            is PackStage.Failed -> {
                WordwayText(
                    text = item.errorMessageVi ?: stage.messageVi,
                    style = WordwayDesign.typography.labelNav,
                    color = WordwayColors.DangerInk,
                )
            }
            else -> Unit
        }
    }
}

@Composable
private fun OnboardingMascotSpeechRow(
    pose: WordwayMascotPose,
    messageVi: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WordwayMascotView(
            pose = pose,
            height = 92.dp,
            animated = true,
            showShadow = false,
        )
        PointedSpeechBubble(
            text = messageVi,
            tailPosition = SpeechBubbleTailPosition.LEFT,
            modifier = Modifier.weight(1f),
        )
    }
}

private enum class SpeechBubbleTailPosition {
    LEFT,
    BOTTOM,
}

@Composable
private fun PointedSpeechBubble(
    text: String,
    tailPosition: SpeechBubbleTailPosition,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(20.dp)
    if (tailPosition == SpeechBubbleTailPosition.BOTTOM) {
        Column(
            modifier = modifier,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(WordwayColors.SurfaceElevated)
                        .border(1.8.dp, WordwayColors.BorderCrisp, shape)
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                WordwayText(
                    text = text,
                    style = WordwayDesign.typography.titleMedium,
                    color = WordwayColors.InkPrimary,
                    textAlign = TextAlign.Center,
                )
            }
            Canvas(modifier = Modifier.size(width = 22.dp, height = 10.dp).offset(y = (-2).dp)) {
                val triangle =
                    Path().apply {
                        moveTo(0f, 0f)
                        lineTo(size.width / 2f, size.height)
                        lineTo(size.width, 0f)
                        close()
                    }
                drawPath(triangle, color = WordwayColors.SurfaceElevated)
                drawLine(
                    color = WordwayColors.BorderCrisp,
                    start = Offset(0f, 0f),
                    end = Offset(size.width / 2f, size.height),
                    strokeWidth = 1.8.dp.toPx(),
                )
                drawLine(
                    color = WordwayColors.BorderCrisp,
                    start = Offset(size.width, 0f),
                    end = Offset(size.width / 2f, size.height),
                    strokeWidth = 1.8.dp.toPx(),
                )
            }
        }
    } else {
        Row(
            modifier = modifier,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Canvas(modifier = Modifier.size(width = 10.dp, height = 18.dp).offset(x = 2.dp)) {
                val triangle =
                    Path().apply {
                        moveTo(size.width, 0f)
                        lineTo(0f, size.height / 2f)
                        lineTo(size.width, size.height)
                        close()
                    }
                drawPath(triangle, color = WordwayColors.SurfaceElevated)
                drawLine(
                    color = WordwayColors.BorderCrisp,
                    start = Offset(size.width, 0f),
                    end = Offset(0f, size.height / 2f),
                    strokeWidth = 1.8.dp.toPx(),
                )
                drawLine(
                    color = WordwayColors.BorderCrisp,
                    start = Offset(size.width, size.height),
                    end = Offset(0f, size.height / 2f),
                    strokeWidth = 1.8.dp.toPx(),
                )
            }
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .clip(shape)
                        .background(WordwayColors.SurfaceElevated)
                        .border(1.8.dp, WordwayColors.BorderCrisp, shape)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                WordwayText(
                    text = text,
                    style = WordwayDesign.typography.titleSmall,
                    color = WordwayColors.InkPrimary,
                )
            }
        }
    }
}

@Composable
private fun OnboardingSelectableTile(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val shape = RoundedCornerShape(18.dp)
    val faceColor = if (selected) WordwayColors.HeroPeachBg else WordwayColors.SurfaceElevated
    val borderColor = if (selected) WordwayColors.ActionOrangePrimary else WordwayColors.BorderCrisp
    val lipColor = if (selected) WordwayColors.BrandTangerineLip else WordwayColors.LipNeutral

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick,
                ),
    ) {
        Box(
            modifier =
                Modifier
                    .matchParentSize()
                    .padding(top = 3.5.dp)
                    .clip(shape)
                    .background(lipColor),
        )
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 3.5.dp)
                    .offset(y = if (pressed) 2.dp else 0.dp)
                    .clip(shape)
                    .background(faceColor)
                    .border(if (selected) 2.dp else 1.5.dp, borderColor, shape)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

@Composable
private fun LevelSignalBarsIcon(
    filledBars: Int,
    totalBars: Int,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val activeColor = if (active) WordwayColors.ActionOrangePrimary else WordwayColors.AccentBlueInk
    val inactiveColor = WordwayColors.BorderCrisp
    Canvas(modifier = modifier) {
        val gap = 3.dp.toPx()
        val barWidth = (size.width - gap * (totalBars - 1)) / totalBars
        for (i in 0 until totalBars) {
            val fraction = 0.30f + (0.70f * (i + 1) / totalBars.toFloat())
            val barH = size.height * fraction
            val left = i * (barWidth + gap)
            val top = size.height - barH
            drawRoundRect(
                color = if (i < filledBars) activeColor else inactiveColor,
                topLeft = Offset(left, top),
                size = Size(barWidth, barH),
                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
            )
        }
    }
}
