package com.wordway.android.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordway.android.platform.AndroidAudioRecorder
import com.wordway.android.platform.WordwayAndroidHaptics
import com.wordway.shared.contracts.Band
import com.wordway.shared.core.ArcadeScoreOutcome
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.LearningSessionSummary
import com.wordway.shared.core.PronunciationEvaluationOutcome
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.ask.AskInputStyle
import com.wordway.shared.core.minigame.LetterScrambleEvaluation
import com.wordway.shared.core.minigame.MinigameKind
import com.wordway.shared.core.minigame.MinigameQuestion
import com.wordway.shared.core.minigame.MinigameRound
import com.wordway.shared.core.minigame.MinigameRules
import com.wordway.shared.core.speech.PronunciationCapability
import com.wordway.shared.core.speech.PronunciationFeedback
import com.wordway.shared.core.speech.SoundCue
import com.wordway.shared.core.speech.SpeechRecognitionResult
import com.wordway.shared.core.speech.SpeechRecognizerPort
import com.wordway.shared.core.speech.TtsOrchestrator
import com.wordway.shared.core.speech.WordCheckEvaluator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class GameCardTheme(
    val cardBg: Color,
    val borderColor: Color,
    val lipColor: Color,
    val badgeBg: Color,
    val badgeInk: Color,
    val glyph: WordwayIconGlyph,
    val mascotPose: WordwayMascotPose,
)

private sealed interface SayWordEvalOutcome {
    data class Passed(
        val messageVi: String,
    ) : SayWordEvalOutcome

    data class Retry(
        val messageVi: String,
    ) : SayWordEvalOutcome

    data object FallbackToAsr : SayWordEvalOutcome
}

private data class PendingMinigameFeedback(
    val isCorrect: Boolean,
    val pointsAwarded: Int,
    val targetTerm: String,
    val targetSense: String,
)

@Composable
fun ProgressAndPlayScreen(
    core: WordwayCore,
    ttsOrchestrator: TtsOrchestrator,
    audioRecorder: AndroidAudioRecorder,
    showStandaloneHeader: Boolean = false,
    onImmersiveChanged: (Boolean) -> Unit = {},
    onOpenScenarioConversation: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val learnerState by core.learner.state.collectAsState()
    val cardsState by core.cards.state.collectAsState()
    val askState by core.ask.state.collectAsState()
    val curatedScenarios = remember(core) { core.ask.curatedScenarios() }
    val hapticsEnabled = learnerState.learner.hapticsEnabled
    var answerNonce by remember { mutableIntStateOf(0) }
    var activeRound by remember { mutableStateOf<MinigameRound?>(null) }
    var roundStartUtcMs by remember { mutableLongStateOf(0L) }
    var questionIndex by remember { mutableIntStateOf(0) }
    var roundCorrectCount by remember { mutableIntStateOf(0) }
    var streakCount by remember { mutableIntStateOf(0) }
    var celebrationNonce by remember { mutableIntStateOf(0) }
    var roundNotice by remember { mutableStateOf<String?>(null) }
    var pendingFeedback by remember { mutableStateOf<PendingMinigameFeedback?>(null) }
    var showHint by remember { mutableStateOf(false) }
    var showExitConfirm by remember { mutableStateOf(false) }
    var showScenarioSheet by remember { mutableStateOf(false) }
    var completedSummary by remember { mutableStateOf<LearningSessionSummary?>(null) }
    var completedKind by remember { mutableStateOf<MinigameKind?>(null) }
    var completedWasDemo by remember { mutableStateOf(false) }

    val immersive = activeRound != null || showExitConfirm || completedSummary != null || showScenarioSheet
    val isBgmActive = activeRound != null && completedSummary == null
    LaunchedEffect(immersive) { onImmersiveChanged(immersive) }
    LaunchedEffect(isBgmActive) { core.setBackgroundMusicActive(isBgmActive) }
    DisposableEffect(Unit) {
        onDispose {
            core.setBackgroundMusicActive(false)
            core.setMicrophoneDucking(false)
            onImmersiveChanged(false)
        }
    }

    fun launchGame(
        kind: MinigameKind,
        useDemoCards: Boolean,
    ) {
        activeRound =
            when {
                kind == MinigameKind.ARCADE_BLITZ ->
                    core.cards.startArcadeBlitzRound(maxQuestions = 16)
                useDemoCards ->
                    core.cards.startDemoMinigameRound(kind)
                else ->
                    core.cards.startMinigameRound(kind)
            }
        roundStartUtcMs = core.currentUtcMs()
        questionIndex = 0
        roundCorrectCount = 0
        streakCount = 0
        showHint = false
        roundNotice = null
        pendingFeedback = null
        completedSummary = null
        completedKind = kind
        completedWasDemo = useDemoCards
    }

    fun completeMinigameRound(
        kind: MinigameKind,
        totalQuestions: Int,
        correctCount: Int,
        elapsedSeconds: Int? = null,
    ) {
        val resolvedElapsed =
            elapsedSeconds
                ?: if (roundStartUtcMs > 0L) {
                    ((core.currentUtcMs() - roundStartUtcMs) / 1000L).toInt().coerceAtLeast(1)
                } else {
                    1
                }
        completedSummary =
            core.cards.completeMinigameRound(
                gameTitleVi = cleanMinigameTitle(kind),
                totalQuestions = totalQuestions,
                correctCount = correctCount,
                elapsedSeconds = resolvedElapsed,
            )
    }

    val availability =
        remember(cardsState.activeTrackId, cardsState.revision, learnerState.processingMode) {
            core.cards.minigameAvailability(includeObjectHunt = false)
        }
    val dailyPoints = remember(cardsState.revision, answerNonce) { core.cards.minigameDailyPoints() }
    val pronunciationCapability = cardsState.pronunciationCapability

    val currentRound = activeRound
    val activeCelebration = completedSummary

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.SunlitCream)) {
        if (activeCelebration != null) {
            CompletionCelebrationScreen(
                summary = activeCelebration,
                hapticsEnabled = hapticsEnabled,
                onPlayFanfare = { core.playSoundEffect(SoundCue.LESSON_FANFARE) },
                primaryButtonText = "Tiếp tục",
                onContinue = {
                    completedSummary = null
                    activeRound = null
                    streakCount = 0
                    showHint = false
                },
                secondaryButtonText = completedKind?.let { "Chơi lại ${cleanMinigameTitle(it)}" },
                onSecondaryAction =
                    completedKind?.let { kind ->
                        { launchGame(kind = kind, useDemoCards = completedWasDemo) }
                    },
            )
            return@Box
        }

        if (currentRound != null) {
            WordwaySceneryBackdrop(
                showCornerBlobs = false,
                showSparkles = false,
                showMeadowHills = true,
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding =
                PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = if (currentRound != null || showStandaloneHeader) 16.dp else 4.dp,
                    bottom = if (pendingFeedback != null) 210.dp else 28.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (currentRound != null) {
                if (currentRound.kind == MinigameKind.ARCADE_BLITZ) {
                    val learner = learnerState.learner
                    val isAudioMuted = !learner.soundEffectsEnabled && !learner.backgroundMusicEnabled
                    item {
                        ArcadeBlitzPlayStage(
                            initialRound = currentRound,
                            initialBestScore = learnerState.activeTrack?.arcadeBestScore ?: 0,
                            isAudioMuted = isAudioMuted,
                            onToggleAudioMute = {
                                val nextEnabled = isAudioMuted
                                core.learner.setAudioPreferences(
                                    soundEffectsEnabled = nextEnabled,
                                    backgroundMusicEnabled = nextEnabled,
                                    hapticsEnabled = learner.hapticsEnabled,
                                )
                            },
                            onLoadNextBatch = { core.cards.startArcadeBlitzRound(maxQuestions = 16) },
                            onStepArcadeBlitz = core.cards::stepArcadeBlitz,
                            onSpeakTerm = { term ->
                                val lang =
                                    learnerState.activeTrack?.targetLanguage?.isoCode?.let {
                                        LanguageCode.fromIsoCode(it)
                                    } ?: LanguageCode.EN
                                scope.launch { ttsOrchestrator.speakText(term, lang, slow = false) }
                            },
                            onSubmitAnswer = { q, isCorrect ->
                                core.cards.submitMinigameAnswer(q, isCorrect)
                                answerNonce += 1
                            },
                            onRecordFinalScore = { finalScore ->
                                when (core.cards.recordArcadeBlitzScore(finalScore)) {
                                    is ArcadeScoreOutcome.Recorded -> Unit
                                    is ArcadeScoreOutcome.Failed -> Unit
                                }
                                answerNonce += 1
                            },
                            onCelebration = { celebrationNonce += 1 },
                            onAnswerFeedback = { isCorrect, nextStreak ->
                                if (isCorrect) {
                                    core.playCorrectStreakSound(nextStreak)
                                    WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                                } else {
                                    core.playSoundEffect(SoundCue.WRONG_SOFT)
                                    WordwayAndroidHaptics.performError(view, hapticsEnabled)
                                }
                            },
                            onArcadeFinished = { totalAnswered, correctCount, elapsedSeconds ->
                                completeMinigameRound(
                                    kind = MinigameKind.ARCADE_BLITZ,
                                    totalQuestions = totalAnswered,
                                    correctCount = correctCount,
                                    elapsedSeconds = elapsedSeconds,
                                )
                            },
                            onRequestExit = { isFinished ->
                                if (isFinished) {
                                    activeRound = null
                                } else {
                                    showExitConfirm = true
                                }
                            },
                        )
                    }
                } else {
                    val question = currentRound.questions.getOrNull(questionIndex)
                    val targetLanguage = learnerState.activeTrack?.targetLanguage ?: TargetLanguage.EN
                    val pamAvailable =
                        !currentRound.isDemoRound &&
                            (
                                pronunciationCapability == PronunciationCapability.CALIBRATED_PAM_CLOUD ||
                                    pronunciationCapability == PronunciationCapability.CALIBRATED_PAM_OFFLINE
                            )
                    item {
                        MinigameArenaStage(
                            round = currentRound,
                            question = question,
                            questionIndex = questionIndex,
                            streakCount = streakCount,
                            dailyPoints = dailyPoints,
                            showHint = showHint,
                            roundNotice = roundNotice,
                            isQuestionLocked = pendingFeedback != null,
                            targetLanguage = targetLanguage,
                            pamAvailable = pamAvailable,
                            audioRecorder = audioRecorder,
                            speechRecognizer = core.speechRecognizer,
                            onMicrophoneActiveChanged = { active -> core.setMicrophoneDucking(active) },
                            onEvaluatePronunciation = { q, audioUri ->
                                when (
                                    val res =
                                        core.cards.evaluateCardPronunciation(
                                            cardId = q.targetCardId,
                                            audioUri = audioUri,
                                        )
                                ) {
                                    is PronunciationEvaluationOutcome.Evaluated ->
                                        when (val fb = res.feedback) {
                                            is PronunciationFeedback.BandEvaluated ->
                                                if (fb.band == Band.GOOD || fb.band == Band.CLOSE) {
                                                    SayWordEvalOutcome.Passed("Phát âm ${fb.bandLabelVi}!")
                                                } else {
                                                    SayWordEvalOutcome.Retry(
                                                        "Kết quả: ${fb.bandLabelVi}. Hãy nghe mẫu rồi đọc lại nhé!",
                                                    )
                                                }
                                            is PronunciationFeedback.WrongWordSpoken ->
                                                SayWordEvalOutcome.Retry(fb.messageVi)
                                            is PronunciationFeedback.AudioQualityRejected ->
                                                SayWordEvalOutcome.Retry(fb.messageVi)
                                            is PronunciationFeedback.OfflinePamUnavailable,
                                            is PronunciationFeedback.LanguageNotCalibrated,
                                            is PronunciationFeedback.OutOfLexicon,
                                            -> SayWordEvalOutcome.FallbackToAsr
                                        }
                                    is PronunciationEvaluationOutcome.Failed ->
                                        SayWordEvalOutcome.Retry(res.messageVi)
                                }
                            },
                            onToggleHint = { showHint = !showHint },
                            onLetterScrambleHint = core.cards::letterScramblePrefixHint,
                            onEvaluateLetterScramble = core.cards::evaluateLetterScramble,
                            onSpeakTerm = { term, slow ->
                                val lang =
                                    learnerState.activeTrack?.targetLanguage?.isoCode?.let {
                                        LanguageCode.fromIsoCode(it)
                                    } ?: LanguageCode.EN
                                scope.launch { ttsOrchestrator.speakText(term, lang, slow = slow) }
                            },
                            onAnswer = { q, isCorrect ->
                                if (pendingFeedback != null) return@MinigameArenaStage
                                val outcome = core.cards.submitMinigameAnswer(q, isCorrect)
                                val nextStreak = if (isCorrect) streakCount + 1 else 0
                                streakCount = nextStreak
                                if (isCorrect) {
                                    roundCorrectCount += 1
                                    celebrationNonce += 1
                                    core.playCorrectStreakSound(nextStreak)
                                    WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                                } else {
                                    core.playSoundEffect(SoundCue.WRONG_SOFT)
                                    WordwayAndroidHaptics.performError(view, hapticsEnabled)
                                }
                                showHint = false
                                roundNotice = null
                                answerNonce += 1
                                // Duolingo-style sticky bottom feedback tray: hold on round until learner taps "Tiếp tục"
                                pendingFeedback =
                                    PendingMinigameFeedback(
                                        isCorrect = isCorrect,
                                        pointsAwarded = outcome.pointsAwarded,
                                        targetTerm = q.targetTerm,
                                        targetSense = q.targetSense,
                                    )
                            },
                            onSkip = {
                                if (pendingFeedback != null) return@MinigameArenaStage
                                streakCount = 0
                                showHint = false
                                val nextIndex = questionIndex + 1
                                questionIndex = nextIndex
                                roundNotice = "Đã chuyển sang câu tiếp theo."
                                if (nextIndex >= currentRound.questions.size) {
                                    completeMinigameRound(
                                        kind = currentRound.kind,
                                        totalQuestions = currentRound.questions.size,
                                        correctCount = roundCorrectCount,
                                    )
                                }
                            },
                            onRequestExit = {
                                if (question == null) {
                                    activeRound = null
                                } else {
                                    showExitConfirm = true
                                }
                            },
                        )
                    }
                }
            } else {
                if (showStandaloneHeader) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                WordwayText(
                                    text = "Trò chơi",
                                    style = WordwayDesign.typography.headlineLarge.copy(fontSize = 28.sp),
                                    color = WordwayColors.InkPrimary,
                                )
                                WordwayText(
                                    text = "Luyện nhớ từ vựng qua trò chơi ngắn",
                                    style = WordwayDesign.typography.labelChip,
                                    color = WordwayColors.InkSecondary,
                                )
                            }
                            WordwayPillTag(
                                text = "$dailyPoints/${MinigameRound.DAILY_POINTS_CAP}",
                                icon = WordwayIconGlyph.STAR,
                                background = WordwayColors.SunGoldSoft,
                                contentColor = WordwayColors.InkWarmBrown,
                                borderColor = WordwayColors.SunGold,
                            )
                        }
                    }
                }

                item {
                    ArcadeBlitzHeroCard(
                        bestScore = learnerState.activeTrack?.arcadeBestScore ?: 0,
                        savedCardCount = cardsState.savedCardCount,
                        onStartArcade = {
                            launchGame(kind = MinigameKind.ARCADE_BLITZ, useDemoCards = false)
                        },
                    )
                }

                // Curated Scenarios entry card (moved cleanly out of Camera into Chơi per ADR-0011)
                item {
                    val activeScenario = askState.activeScenario
                    WordwayCard(
                        cornerRadius = 22.dp,
                        containerColor = WordwayColors.HeroMintBg,
                        borderColor = WordwayColors.ActionGreenPrimary.copy(alpha = 0.32f),
                        lipColor = WordwayColors.BlobSage,
                        contentPadding = PaddingValues(16.dp),
                        showBottomLip = true,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(54.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(WordwayColors.ActionGreenSoft)
                                        .border(
                                            1.5.dp,
                                            WordwayColors.ActionGreenPrimary.copy(alpha = 0.25f),
                                            RoundedCornerShape(16.dp),
                                        ),
                                contentAlignment = Alignment.Center,
                            ) {
                                WordwayIcon(
                                    glyph = WordwayIconGlyph.SCENARIOS,
                                    tint = WordwayColors.ActionGreenPrimary,
                                    modifier = Modifier.size(26.dp),
                                    strokeWidth = 2.4.dp,
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    WordwayText(
                                        text = "Hội thoại tình huống",
                                        style = WordwayDesign.typography.titleMedium,
                                    )
                                }
                                WordwayText(
                                    text =
                                        if (activeScenario != null) {
                                            "Đang mở: ${activeScenario.titleVi}"
                                        } else {
                                            "${curatedScenarios.size} kịch bản giao tiếp thực tế không cần ảnh"
                                        },
                                    style = WordwayDesign.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                    color = WordwayColors.InkSecondary,
                                )
                            }
                            WordwayMascotView(
                                pose = WordwayMascotPose.MIC,
                                height = 54.dp,
                                animated = false,
                                showShadow = false,
                            )
                        }
                        WordwayPrimaryButton(
                            text = if (activeScenario != null) "Tiếp tục tình huống" else "Chọn tình huống",
                            icon = WordwayIconGlyph.SCENARIOS,
                            tone = WordwayButtonTone.SUCCESS,
                            compact = true,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                if (activeScenario != null) {
                                    onOpenScenarioConversation()
                                } else {
                                    showScenarioSheet = true
                                }
                            },
                        )
                    }
                }

                val classicGames = availability.filter { it.kind != MinigameKind.ARCADE_BLITZ }
                item {
                    WordwayText(
                        text = "Trò chơi ôn từ (${classicGames.size})",
                        style = WordwayDesign.typography.titleMedium,
                    )
                }

                items(classicGames, key = { it.kind.name }) { entry ->
                    val theme = gameCardTheme(entry.kind)
                    WordwayCard(
                        cornerRadius = 22.dp,
                        containerColor = theme.cardBg,
                        borderColor = theme.borderColor,
                        lipColor = theme.lipColor,
                        contentPadding = PaddingValues(16.dp),
                        showBottomLip = true,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(54.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(theme.badgeBg)
                                        .border(1.5.dp, theme.badgeInk.copy(alpha = 0.25f), RoundedCornerShape(16.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                WordwayIcon(
                                    glyph = theme.glyph,
                                    tint = theme.badgeInk,
                                    modifier = Modifier.size(26.dp),
                                    strokeWidth = 2.4.dp,
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                WordwayText(
                                    text = cleanMinigameTitle(entry.kind),
                                    style = WordwayDesign.typography.titleMedium,
                                )
                                WordwayText(
                                    text = minigameSubtitleVi(entry.kind),
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.InkSecondary,
                                )
                            }
                            WordwayMascotView(
                                pose = theme.mascotPose,
                                height = 54.dp,
                                animated = false,
                                showShadow = false,
                            )
                        }

                        if (entry.isAvailable) {
                            WordwayPrimaryButton(
                                text = "Chơi ngay",
                                icon = WordwayIconGlyph.GAMEPAD,
                                onClick = {
                                    launchGame(kind = entry.kind, useDemoCards = false)
                                },
                                tone = WordwayButtonTone.TANGERINE,
                                compact = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            entry.lockMessageVi?.let { reason ->
                                WordwayText(
                                    text = reason,
                                    style = WordwayDesign.typography.labelChip,
                                    color = WordwayColors.ActionOrangeInk,
                                )
                            }
                            if (entry.canTryWithDemoCards) {
                                WordwayPrimaryButton(
                                    text = "Chơi bằng bộ từ khởi động",
                                    icon = WordwayIconGlyph.GAMEPAD,
                                    onClick = {
                                        launchGame(kind = entry.kind, useDemoCards = true)
                                    },
                                    tone = WordwayButtonTone.TANGERINE,
                                    compact = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Duolingo-style sticky bottom feedback tray for standard Minigames (never shown in timed Arcade Blitz)
        AnimatedVisibility(
            visible =
                pendingFeedback != null &&
                    currentRound != null &&
                    currentRound.kind != MinigameKind.ARCADE_BLITZ,
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            val feedback = pendingFeedback
            val activeStandardRound = currentRound
            if (feedback != null && activeStandardRound != null) {
                MinigameStickyFeedbackTray(
                    feedback = feedback,
                    onContinue = {
                        core.playSoundEffect(SoundCue.TAP)
                        WordwayAndroidHaptics.performTap(view, hapticsEnabled)
                        pendingFeedback = null
                        showHint = false
                        val nextIndex = questionIndex + 1
                        questionIndex = nextIndex
                        if (nextIndex >= activeStandardRound.questions.size) {
                            completeMinigameRound(
                                kind = activeStandardRound.kind,
                                totalQuestions = activeStandardRound.questions.size,
                                correctCount = roundCorrectCount,
                            )
                        }
                    },
                )
            }
        }

        WordwayCelebrationBurst(triggerKey = celebrationNonce)
    }

    if (showScenarioSheet) {
        val activeScenario = askState.activeScenario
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
                                core.ask.endScenario()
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
                                core.ask.startScenario(scenario.code)
                                core.ask.setInputStyle(AskInputStyle.VOICE)
                                showScenarioSheet = false
                                onOpenScenarioConversation()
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

    if (showExitConfirm && currentRound != null) {
        WordwayDialog(
            title = "Thoát ván chơi?",
            onDismissRequest = { showExitConfirm = false },
            confirmText = "Thoát ván",
            confirmTone = WordwayButtonTone.BURNT_ORANGE,
            onConfirm = {
                showExitConfirm = false
                activeRound = null
                pendingFeedback = null
                streakCount = 0
                showHint = false
            },
            dismissText = "Chơi tiếp",
            badgePose = WordwayMascotPose.WAVE_BYE,
            headerTint = WordwayColors.HeroPeachBg,
        ) {
            WordwayText(
                text = "Các câu bạn đã trả lời vẫn được lưu vào lịch ôn tập.",
                style = WordwayDesign.typography.bodyMedium,
                color = WordwayColors.InkSecondary,
            )
        }
    }
}

@Composable
private fun MinigameArenaStage(
    round: MinigameRound,
    question: MinigameQuestion?,
    questionIndex: Int,
    streakCount: Int,
    dailyPoints: Int,
    showHint: Boolean,
    roundNotice: String?,
    isQuestionLocked: Boolean,
    targetLanguage: TargetLanguage,
    pamAvailable: Boolean,
    audioRecorder: AndroidAudioRecorder,
    speechRecognizer: SpeechRecognizerPort,
    onMicrophoneActiveChanged: (Boolean) -> Unit,
    onEvaluatePronunciation: suspend (MinigameQuestion, String) -> SayWordEvalOutcome,
    onToggleHint: () -> Unit,
    onLetterScrambleHint: (tiles: List<String>, targetTerm: String, selectedIndices: List<Int>) -> List<Int>,
    onEvaluateLetterScramble: (
        tiles: List<String>,
        targetTerm: String,
        selectedIndices: List<Int>,
    ) -> LetterScrambleEvaluation,
    onSpeakTerm: (String, Boolean) -> Unit,
    onAnswer: (MinigameQuestion, Boolean) -> Unit,
    onSkip: () -> Unit,
    onRequestExit: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayIconButton(
                glyph = WordwayIconGlyph.BACK,
                onClick = onRequestExit,
                size = 44.dp,
                cornerRadius = 22.dp,
                faceColor = WordwayColors.SurfaceTonal,
                borderColor = WordwayColors.BorderTonal,
                lipColor = WordwayColors.BlobPeach,
                contentDescription = "Thoát",
            )
            Column(
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                WordwayText(
                    text =
                        if (question == null) {
                            "Hoàn thành!"
                        } else {
                            "${questionIndex + 1} / ${round.questions.size}"
                        },
                    style = WordwayDesign.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                    color = WordwayColors.InkWarmBrown,
                )
                val total = round.questions.size.coerceAtLeast(1)
                WordwayProgressBar(
                    progress = questionIndex.toFloat() / total.toFloat(),
                    fillColor =
                        if (round.kind == MinigameKind.LISTEN_AND_PICK) {
                            WordwayColors.ActionGreenPrimary
                        } else {
                            WordwayColors.BrandTangerine
                        },
                    height = 12.dp,
                )
            }
            WordwayPillTag(
                text = if (round.isDemoRound) "Khởi động" else "$dailyPoints",
                icon = WordwayIconGlyph.STAR,
                background = WordwayColors.SunGoldSoft,
                contentColor = WordwayColors.InkWarmBrown,
                borderColor = WordwayColors.SunGold,
            )
        }

        roundNotice?.let { notice -> WordwayNoticeBanner(text = notice) }

        if (question == null) {
            WordwayCard(
                cornerRadius = 28.dp,
                containerColor = WordwayColors.HeroPeachBg,
                borderColor = WordwayColors.BorderTonal,
                lipColor = WordwayColors.BlobPeach,
                contentPadding = PaddingValues(24.dp),
                showBottomLip = true,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    WordwayMascotView(
                        pose = WordwayMascotPose.CELEBRATE,
                        height = 148.dp,
                        animated = true,
                        showShadow = true,
                        showSparkles = false,
                    )
                    WordwayText(
                        text = "Hoàn thành ${cleanMinigameTitle(round.kind)}",
                        style = WordwayDesign.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                    )
                    WordwayText(
                        text = "Điểm thưởng hôm nay: $dailyPoints/${MinigameRound.DAILY_POINTS_CAP}",
                        style = WordwayDesign.typography.bodyMedium,
                        color = WordwayColors.InkSecondary,
                    )
                    WordwayPrimaryButton(
                        text = "Quay lại danh sách trò chơi",
                        icon = WordwayIconGlyph.CHECK,
                        onClick = onRequestExit,
                        tone = WordwayButtonTone.SUCCESS,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        } else {
            when (question.kind) {
                MinigameKind.SAY_THE_WORD ->
                    SayTheWordArena(
                        question = question,
                        targetLanguage = targetLanguage,
                        pamAvailable = pamAvailable,
                        isQuestionLocked = isQuestionLocked,
                        audioRecorder = audioRecorder,
                        speechRecognizer = speechRecognizer,
                        onMicrophoneActiveChanged = onMicrophoneActiveChanged,
                        onEvaluatePronunciation = onEvaluatePronunciation,
                        onSpeakSlow = { onSpeakTerm(question.targetTerm, true) },
                        onAnswer = onAnswer,
                        onSkip = onSkip,
                    )
                MinigameKind.LISTEN_AND_PICK ->
                    ListenAndPickArena(
                        question = question,
                        onSpeakNormal = { onSpeakTerm(question.targetTerm, false) },
                        onSpeakSlow = { onSpeakTerm(question.targetTerm, true) },
                        onAnswer = onAnswer,
                    )
                MinigameKind.MATCH_PHOTO_TERM, MinigameKind.MEMORY_FLIP ->
                    MatchAndFlipArena(
                        question = question,
                        streakCount = streakCount,
                        showHint = showHint,
                        onToggleHint = onToggleHint,
                        onSpeak = { onSpeakTerm(question.targetTerm, false) },
                        onAnswer = onAnswer,
                    )
                MinigameKind.LETTER_SCRAMBLE ->
                    LetterScrambleArena(
                        question = question,
                        onPrefixHint = onLetterScrambleHint,
                        onEvaluateScramble = onEvaluateLetterScramble,
                        onSpeak = { onSpeakTerm(question.targetTerm, false) },
                        onAnswer = onAnswer,
                        onSkip = onSkip,
                    )
                else ->
                    FillInTheBlankArena(
                        question = question,
                        onAnswer = onAnswer,
                    )
            }

            if (streakCount >= 2 &&
                question.kind != MinigameKind.MATCH_PHOTO_TERM &&
                question.kind != MinigameKind.MEMORY_FLIP
            ) {
                RoundStreakBanner(
                    streakCount = streakCount,
                    showHint = showHint,
                    onToggleHint = onToggleHint,
                )
            }
        }
    }
}

@Composable
private fun MatchAndFlipArena(
    question: MinigameQuestion,
    streakCount: Int,
    showHint: Boolean,
    onToggleHint: () -> Unit,
    onSpeak: () -> Unit,
    onAnswer: (MinigameQuestion, Boolean) -> Unit,
) {
    var revealedIds by remember(question.targetCardId) { mutableStateOf<Set<String>>(emptySet()) }
    val isFlipGame = question.kind == MinigameKind.MEMORY_FLIP

    WordwayCard(
        cornerRadius = 22.dp,
        containerColor = WordwayColors.SurfaceElevated,
        borderColor = WordwayColors.BorderTonal,
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                WordwayText(
                    text = question.promptText,
                    style = WordwayDesign.typography.titleMedium,
                )
                if (showHint) {
                    WordwayText(
                        text = "Gợi ý: '${question.targetSense}'",
                        style = WordwayDesign.typography.labelChip,
                        color = WordwayColors.ActionGreenPrimary,
                    )
                }
            }
            WordwayIconButton(
                glyph = WordwayIconGlyph.SPEAKER,
                onClick = onSpeak,
                size = 44.dp,
                cornerRadius = 14.dp,
                faceColor = WordwayColors.SurfaceTonal,
                borderColor = WordwayColors.BorderTonal,
                tint = WordwayColors.ActionOrangePrimary,
                contentDescription = "Nghe từ",
            )
        }
    }

    val rows = question.choices.chunked(2)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        rows.forEachIndexed { rowIdx, pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                pair.forEachIndexed { colIdx, choice ->
                    val idx = rowIdx * 2 + colIdx
                    val isFaceUp = !isFlipGame || choice.cardId in revealedIds || showHint
                    if (!isFaceUp) {
                        WordwayOrangeCardBack(
                            winkingVariant = idx,
                            onClick = { revealedIds = revealedIds + choice.cardId },
                            modifier = Modifier.weight(1f).height(148.dp),
                        )
                    } else {
                        val isHintTarget = showHint && choice.cardId == question.targetCardId
                        val cardBorder = if (isHintTarget) WordwayColors.BrandGreen else WordwayColors.BorderTonal
                        val cardLip = if (isHintTarget) WordwayColors.ActionGreenPrimary else WordwayColors.BlobPeach
                        val shape = RoundedCornerShape(18.dp)
                        Box(
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .height(148.dp)
                                    .clickable {
                                        onAnswer(question, choice.cardId == question.targetCardId)
                                    },
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .matchParentSize()
                                        .padding(top = 4.dp)
                                        .clip(shape)
                                        .background(cardLip),
                            )
                            Column(
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .padding(bottom = 4.dp)
                                        .clip(shape)
                                        .background(WordwayColors.SurfaceElevated)
                                        .border(2.dp, cardBorder, shape)
                                        .padding(10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                            ) {
                                WordwayPhotoVisual(
                                    photoUri = choice.photoUri,
                                    label = choice.sense,
                                    modifier = Modifier.fillMaxWidth().height(80.dp),
                                    cornerRadius = 12.dp,
                                )
                                WordwayText(
                                    text = choice.sense,
                                    style = WordwayDesign.typography.titleSmall,
                                    color = WordwayColors.InkPrimary,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                )
                            }
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }

    RoundStreakBanner(
        streakCount = streakCount,
        showHint = showHint,
        onToggleHint = onToggleHint,
    )
}

@Composable
private fun ListenAndPickArena(
    question: MinigameQuestion,
    onSpeakNormal: () -> Unit,
    onSpeakSlow: () -> Unit,
    onAnswer: (MinigameQuestion, Boolean) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        WordwayPillTag(
            text = "Nghe từ và chọn đúng thẻ",
            icon = WordwayIconGlyph.SPEAKER,
            background = WordwayColors.HeroPeachBg,
            contentColor = WordwayColors.InkWarmBrown,
            borderColor = WordwayColors.BorderTonal,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(56.dp))
            WordwayPulsingOrb(
                glyph = WordwayIconGlyph.SPEAKER,
                onClick = onSpeakNormal,
                orbSize = 86.dp,
                contentDescription = "Nghe từ",
            )
            Spacer(Modifier.width(10.dp))
            WordwayTurtleSlowButton(onClick = onSpeakSlow)
        }

        val rows = question.choices.chunked(2)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            rows.forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    pair.forEach { choice ->
                        val shape = RoundedCornerShape(20.dp)
                        Box(
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .clickable {
                                        onAnswer(question, choice.cardId == question.targetCardId)
                                    },
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .matchParentSize()
                                        .padding(top = 4.dp)
                                        .clip(shape)
                                        .background(WordwayColors.BlobPeach),
                            )
                            Column(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 4.dp)
                                        .clip(shape)
                                        .background(WordwayColors.SurfaceElevated)
                                        .border(1.5.dp, WordwayColors.BorderTonal, shape)
                                        .padding(14.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                WordwayPhotoVisual(
                                    photoUri = choice.photoUri,
                                    label = choice.sense,
                                    modifier = Modifier.fillMaxWidth().height(84.dp),
                                    cornerRadius = 12.dp,
                                )
                                WordwayText(
                                    text = choice.sense,
                                    style = WordwayDesign.typography.titleSmall,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun SayTheWordArena(
    question: MinigameQuestion,
    targetLanguage: TargetLanguage,
    pamAvailable: Boolean,
    isQuestionLocked: Boolean,
    audioRecorder: AndroidAudioRecorder,
    speechRecognizer: SpeechRecognizerPort,
    onMicrophoneActiveChanged: (Boolean) -> Unit,
    onEvaluatePronunciation: suspend (MinigameQuestion, String) -> SayWordEvalOutcome,
    onSpeakSlow: () -> Unit,
    onAnswer: (MinigameQuestion, Boolean) -> Unit,
    onSkip: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var isRecordingAudio by remember(question.targetCardId) { mutableStateOf(false) }
    var isAsrListening by remember(question.targetCardId) { mutableStateOf(false) }
    var asrPartialTranscript by remember(question.targetCardId) { mutableStateOf("") }
    var asrRmsLevel by remember(question.targetCardId) { mutableFloatStateOf(0f) }
    var micLevel by remember(question.targetCardId) { mutableFloatStateOf(0f) }
    var feedbackNotice by remember(question.targetCardId) { mutableStateOf<String?>(null) }
    var feedbackIsError by remember(question.targetCardId) { mutableStateOf(false) }
    var recordingTimerJob by remember(question.targetCardId) { mutableStateOf<Job?>(null) }
    var asrListenJob by remember(question.targetCardId) { mutableStateOf<Job?>(null) }
    val isListeningAny = isRecordingAudio || isAsrListening
    val liveLevel = if (isAsrListening) asrRmsLevel else micLevel

    DisposableEffect(audioRecorder, speechRecognizer, question.targetCardId) {
        onDispose {
            recordingTimerJob?.cancel()
            recordingTimerJob = null
            asrListenJob?.cancel()
            asrListenJob = null
            onMicrophoneActiveChanged(false)
            audioRecorder.cancelAndRelease()
            speechRecognizer.cancel()
        }
    }

    LaunchedEffect(isRecordingAudio) {
        onMicrophoneActiveChanged(isRecordingAudio)
    }

    fun startAsrCheck() {
        val localeTag = WordwayDisplayLabels.speechLocaleTag(targetLanguage)
        asrListenJob?.cancel()
        asrPartialTranscript = ""
        asrRmsLevel = 0f
        isAsrListening = true
        feedbackIsError = false
        feedbackNotice = "Đang nghe... hãy đọc to '${question.targetTerm}'."
        asrListenJob =
            scope.launch {
                try {
                    when (
                        val result =
                            speechRecognizer.listenOnce(
                                languageTag = localeTag,
                                onPartial = { partial -> asrPartialTranscript = partial },
                                onRmsChanged = { rms -> asrRmsLevel = rms },
                            )
                    ) {
                        is SpeechRecognitionResult.Transcript -> {
                            val transcript = result.text.trim()
                            if (transcript.isEmpty()) {
                                feedbackIsError = true
                                feedbackNotice =
                                    "Chưa nghe rõ từ bạn đọc. Hãy chạm micro và đọc rõ '${question.targetTerm}'."
                            } else if (
                                WordCheckEvaluator.evaluate(question.targetTerm, transcript, targetLanguage).matched
                            ) {
                                feedbackIsError = false
                                feedbackNotice = "Chuẩn rồi! Bạn vừa đọc: \"$transcript\""
                                onAnswer(question, true)
                            } else {
                                feedbackIsError = true
                                feedbackNotice =
                                    "Bạn vừa đọc: \"$transcript\", chưa khớp '${question.targetTerm}'. Hãy thử đọc lại!"
                            }
                        }
                        is SpeechRecognitionResult.Unavailable -> {
                            feedbackIsError = true
                            feedbackNotice =
                                "Thiết bị chưa có nhận diện giọng nói ngoại tuyến cho ngôn ngữ này. " +
                                "Hãy bật AI đám mây trong Cài đặt hoặc bỏ qua câu này."
                        }
                        is SpeechRecognitionResult.Failed -> {
                            feedbackIsError = true
                            feedbackNotice =
                                result.reason.ifBlank {
                                    "Chưa nghe rõ từ bạn đọc. Hãy chạm micro và đọc rõ '${question.targetTerm}'."
                                }
                        }
                        SpeechRecognitionResult.Cancelled -> Unit
                    }
                } finally {
                    isAsrListening = false
                    asrPartialTranscript = ""
                    asrRmsLevel = 0f
                }
            }
    }

    fun startOrFinishSpeech() {
        if (isAsrListening) {
            speechRecognizer.stopListening()
            return
        }
        if (isRecordingAudio) {
            recordingTimerJob?.cancel()
            recordingTimerJob = null
            isRecordingAudio = false
            scope.launch {
                val rec = withContext(Dispatchers.IO) { audioRecorder.stopRecording() }
                micLevel = 0f
                val uri = rec.audioUri
                if (uri.isNullOrBlank()) {
                    feedbackIsError = true
                    feedbackNotice = "Chưa thu được âm thanh từ micro. Hãy nói rõ gần micro và thử lại."
                    return@launch
                }
                when (val outcome = onEvaluatePronunciation(question, uri)) {
                    is SayWordEvalOutcome.Passed -> {
                        feedbackIsError = false
                        feedbackNotice = outcome.messageVi
                        onAnswer(question, true)
                    }
                    is SayWordEvalOutcome.Retry -> {
                        feedbackIsError = true
                        feedbackNotice = outcome.messageVi
                    }
                    SayWordEvalOutcome.FallbackToAsr -> startAsrCheck()
                }
            }
            return
        }

        if (pamAvailable) {
            val startedLive = audioRecorder.startRecording { level -> micLevel = level }
            if (!startedLive) {
                startAsrCheck()
                return
            }
            isRecordingAudio = true
            feedbackIsError = false
            feedbackNotice = "Đang ghi âm giọng đọc... chạm lại để chấm ngay."
            recordingTimerJob?.cancel()
            recordingTimerJob =
                scope.launch {
                    delay(2400L)
                    if (isRecordingAudio) {
                        isRecordingAudio = false
                        val rec = withContext(Dispatchers.IO) { audioRecorder.stopRecording() }
                        micLevel = 0f
                        val uri = rec.audioUri
                        if (uri.isNullOrBlank()) {
                            feedbackIsError = true
                            feedbackNotice = "Chưa thu được âm thanh từ micro. Hãy thử đọc lại."
                            return@launch
                        }
                        when (val outcome = onEvaluatePronunciation(question, uri)) {
                            is SayWordEvalOutcome.Passed -> {
                                feedbackIsError = false
                                feedbackNotice = outcome.messageVi
                                onAnswer(question, true)
                            }
                            is SayWordEvalOutcome.Retry -> {
                                feedbackIsError = true
                                feedbackNotice = outcome.messageVi
                            }
                            SayWordEvalOutcome.FallbackToAsr -> startAsrCheck()
                        }
                    }
                }
        } else {
            startAsrCheck()
        }
    }

    val micPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startOrFinishSpeech()
            } else {
                feedbackIsError = true
                feedbackNotice = "Cần quyền Micro để kiểm tra phát âm của bạn."
            }
        }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        WordwayCard(
            cornerRadius = 26.dp,
            containerColor = WordwayColors.HeroPeachBg,
            borderColor = WordwayColors.BorderTonal,
            lipColor = WordwayColors.BlobPeach,
            contentPadding = PaddingValues(18.dp),
            showBottomLip = true,
        ) {
            WordwayPhotoVisual(
                photoUri = question.photoUri,
                label = question.targetSense,
                modifier = Modifier.fillMaxWidth().height(132.dp),
                cornerRadius = 18.dp,
            )
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(WordwayColors.SunGoldSoft)
                        .border(1.5.dp, WordwayColors.SunGold.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
                        .padding(vertical = 14.dp, horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                WordwayText(
                    text = question.targetTerm,
                    style = WordwayDesign.typography.headlineLarge,
                    color = WordwayColors.ActionOrangePrimary,
                )
                WordwayText(
                    text = question.targetSense,
                    style = WordwayDesign.typography.titleSmall,
                    color = WordwayColors.InkWarmBrown,
                )
            }
        }

        // PRD 3-Band PAM legend (`Tốt / Gần đúng / Cần luyện`)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WordwayPillTag(
                text = "Tốt",
                background = WordwayColors.PamGoodSoft,
                contentColor = WordwayColors.PamGoodInk,
                borderColor = null,
            )
            WordwayPillTag(
                text = "Gần đúng",
                background = WordwayColors.PamCloseSoft,
                contentColor = WordwayColors.PamCloseInk,
                borderColor = null,
            )
            WordwayPillTag(
                text = "Cần luyện",
                background = WordwayColors.PamRetrySoft,
                contentColor = WordwayColors.PamRetryInk,
                borderColor = null,
            )
        }

        if (isListeningAny) {
            val liveText =
                asrPartialTranscript.takeIf { it.isNotBlank() }
                    ?: "Đang lắng nghe giọng đọc của bạn..."
            WordwayPillTag(
                text = liveText,
                icon = WordwayIconGlyph.MIC,
                background = WordwayColors.HeroPeachBg,
                contentColor = WordwayColors.ActionOrangePrimary,
                borderColor = WordwayColors.BrandTangerine,
            )
        }

        if (!isQuestionLocked) {
            feedbackNotice?.let { msg ->
                WordwayNoticeBanner(text = msg, isError = feedbackIsError)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayTurtleSlowButton(compact = true, onClick = onSpeakSlow)
            Box(
                modifier = Modifier.scale(if (isListeningAny) 1f + liveLevel * 0.14f else 1f),
                contentAlignment = Alignment.Center,
            ) {
                WordwayPulsingOrb(
                    glyph = WordwayIconGlyph.MIC,
                    isPulsing = !isQuestionLocked,
                    enabled = !isQuestionLocked,
                    onClick = {
                        if (isQuestionLocked) return@WordwayPulsingOrb
                        if (isListeningAny) {
                            startOrFinishSpeech()
                        } else if (
                            audioRecorder.hasMicrophoneHardware() &&
                            !audioRecorder.hasAudioPermission()
                        ) {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            startOrFinishSpeech()
                        }
                    },
                    orbSize = 86.dp,
                    contentDescription = "Đọc to từ",
                )
            }
            WordwayTonalChip(
                text = "Bỏ qua",
                selected = false,
                unselectedBg = WordwayColors.SunGoldSoft,
                modifier = Modifier.alpha(if (isQuestionLocked) 0.5f else 1f),
                onClick =
                    if (isQuestionLocked) {
                        null
                    } else {
                        {
                            recordingTimerJob?.cancel()
                            recordingTimerJob = null
                            asrListenJob?.cancel()
                            asrListenJob = null
                            audioRecorder.cancelAndRelease()
                            speechRecognizer.cancel()
                            isRecordingAudio = false
                            isAsrListening = false
                            onSkip()
                        }
                    },
            )
        }

        if (feedbackIsError && !isQuestionLocked) {
            WordwayGhostButton(
                text = "Đánh dấu cần ôn thêm & sang từ tiếp",
                onClick = { onAnswer(question, false) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LetterScrambleArena(
    question: MinigameQuestion,
    onPrefixHint: (tiles: List<String>, targetTerm: String, selectedIndices: List<Int>) -> List<Int>,
    onEvaluateScramble: (
        tiles: List<String>,
        targetTerm: String,
        selectedIndices: List<Int>,
    ) -> LetterScrambleEvaluation,
    onSpeak: () -> Unit,
    onAnswer: (MinigameQuestion, Boolean) -> Unit,
    onSkip: () -> Unit,
) {
    val letters =
        remember(question.targetCardId, question.scrambledLetters, question.targetTerm) {
            MinigameRules.letterScrambleTiles(question)
        }
    var selectedIndices by remember(question.targetCardId) { mutableStateOf<List<Int>>(emptyList()) }

    val evaluation =
        remember(letters, question.targetTerm, selectedIndices) {
            onEvaluateScramble(letters, question.targetTerm, selectedIndices)
        }
    val expectedLength = evaluation.expectedAnswer.length

    WordwayCard(
        cornerRadius = 24.dp,
        containerColor = WordwayColors.SurfaceElevated,
        borderColor = WordwayColors.BorderTonal,
        lipColor = WordwayColors.BlobPeach,
        contentPadding = PaddingValues(18.dp),
        showBottomLip = true,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    WordwayText(
                        text = "Xếp chữ cho nghĩa",
                        style = WordwayDesign.typography.labelChip,
                        color = WordwayColors.InkSecondary,
                    )
                    WordwayText(
                        text = question.targetSense,
                        style = WordwayDesign.typography.headlineSmall,
                        color = WordwayColors.InkPrimary,
                    )
                }
                WordwayIconButton(
                    glyph = WordwayIconGlyph.SPEAKER,
                    size = 44.dp,
                    cornerRadius = 22.dp,
                    faceColor = WordwayColors.HeroPeachBg,
                    borderColor = WordwayColors.BorderTonal,
                    lipColor = WordwayColors.BlobPeach,
                    tint = WordwayColors.ActionOrangePrimary,
                    contentDescription = "Nghe gợi ý phát âm",
                    onClick = onSpeak,
                )
            }

            if (question.photoUri != null) {
                WordwayPhotoVisual(
                    photoUri = question.photoUri,
                    label = question.targetSense,
                    modifier = Modifier.fillMaxWidth().height(110.dp),
                    cornerRadius = 16.dp,
                )
            }

            // Answer slots (tap a filled slot to return its tile to the bank)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                repeat(expectedLength) { slotIndex ->
                    val pickedTileIdx = selectedIndices.getOrNull(slotIndex)
                    val charText = pickedTileIdx?.let { letters.getOrNull(it)?.uppercase() }.orEmpty()
                    val filled = pickedTileIdx != null
                    Box(
                        modifier =
                            Modifier
                                .size(width = 44.dp, height = 46.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (filled) WordwayColors.HeroPeachBg else WordwayColors.CanvasCream,
                                ).border(
                                    width = if (filled) 2.dp else 1.5.dp,
                                    color =
                                        if (filled) {
                                            WordwayColors.ActionOrangePrimary
                                        } else {
                                            WordwayColors.BorderCrisp
                                        },
                                    shape = RoundedCornerShape(14.dp),
                                ).clickable(enabled = filled) {
                                    selectedIndices = selectedIndices.filterIndexed { i, _ -> i != slotIndex }
                                },
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayText(
                            text = charText,
                            style = WordwayDesign.typography.titleMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = WordwayColors.ActionOrangeInk,
                        )
                    }
                }
            }

            // Scrambled letter tile bank (tap tile to place into next open slot)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                letters.forEachIndexed { tileIdx, letter ->
                    val used = tileIdx in selectedIndices
                    val tileShape = RoundedCornerShape(14.dp)
                    Box(
                        modifier =
                            Modifier
                                .size(width = 44.dp, height = 48.dp)
                                .alpha(if (used) 0.25f else 1f)
                                .clickable(enabled = !used && selectedIndices.size < expectedLength) {
                                    selectedIndices = selectedIndices + tileIdx
                                },
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .matchParentSize()
                                    .padding(top = 3.dp)
                                    .clip(tileShape)
                                    .background(WordwayColors.BrandTangerineLip),
                        )
                        Box(
                            modifier =
                                Modifier
                                    .matchParentSize()
                                    .padding(bottom = 3.dp)
                                    .clip(tileShape)
                                    .background(WordwayColors.BrandTangerine)
                                    .border(1.5.dp, WordwayColors.BrandTangerineBorder, tileShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            WordwayText(
                                text = letter.uppercase(),
                                style = WordwayDesign.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = WordwayColors.InkPrimary,
                            )
                        }
                    }
                }
            }

            // Utility actions: Hint 1 letter · Backspace · Reset
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WordwayTonalChip(
                    text = "Gợi ý 1 chữ",
                    icon = WordwayIconGlyph.HINT,
                    unselectedBg = WordwayColors.SunGoldSoft,
                    onClick = {
                        selectedIndices = onPrefixHint(letters, question.targetTerm, selectedIndices)
                    },
                )
                WordwayTonalChip(
                    text = "Xóa 1",
                    onClick = {
                        if (selectedIndices.isNotEmpty()) {
                            selectedIndices = selectedIndices.dropLast(1)
                        }
                    },
                )
                WordwayTonalChip(
                    text = "Xếp lại",
                    onClick = {
                        selectedIndices = emptyList()
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WordwayPrimaryButton(
                    text = "Kiểm tra",
                    icon = WordwayIconGlyph.CHECK,
                    tone = WordwayButtonTone.SUCCESS,
                    enabled = evaluation.isComplete,
                    compact = true,
                    modifier = Modifier.weight(1.4f),
                    onClick = {
                        onAnswer(question, evaluation.isCorrect)
                    },
                )
                WordwaySecondaryButton(
                    text = "Bỏ qua",
                    compact = true,
                    modifier = Modifier.weight(0.75f),
                    onClick = onSkip,
                )
            }
        }
    }
}

@Composable
private fun FillInTheBlankArena(
    question: MinigameQuestion,
    onAnswer: (MinigameQuestion, Boolean) -> Unit,
) {
    WordwayCard(
        cornerRadius = 22.dp,
        containerColor = WordwayColors.SurfaceElevated,
        contentPadding = PaddingValues(16.dp),
        showBottomLip = true,
    ) {
        WordwayText(
            text = question.promptText,
            style = WordwayDesign.typography.titleMedium,
        )
        question.blankSentence?.let { sentence ->
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(WordwayColors.HeroPeachBg)
                        .border(1.5.dp, WordwayColors.BorderTonal, RoundedCornerShape(14.dp))
                        .padding(14.dp),
            ) {
                WordwayText(
                    text = sentence,
                    style = WordwayDesign.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        val rows = question.choices.chunked(2)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            rows.forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    pair.forEach { choice ->
                        WordwaySecondaryButton(
                            text = choice.term,
                            onClick = { onAnswer(question, choice.cardId == question.targetCardId) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun RoundStreakBanner(
    streakCount: Int,
    showHint: Boolean,
    onToggleHint: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier =
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(999.dp))
                    .background(WordwayColors.HeroPeachBg)
                    .border(1.5.dp, WordwayColors.BorderTonal, RoundedCornerShape(999.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayText(
                text =
                    if (streakCount >= 2) {
                        "Chuỗi $streakCount câu đúng"
                    } else {
                        "Chạm thẻ để ghép cặp đúng"
                    },
                style = WordwayDesign.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.ExtraBold,
                color =
                    if (streakCount >= 2) {
                        WordwayColors.ActionOrangePrimary
                    } else {
                        WordwayColors.InkSecondary
                    },
            )
        }
        WordwayIconButton(
            glyph = WordwayIconGlyph.HINT,
            onClick = onToggleHint,
            size = 48.dp,
            cornerRadius = 24.dp,
            faceColor = if (showHint) WordwayColors.SunGold else WordwayColors.SunGoldSoft,
            borderColor = WordwayColors.SunGold,
            lipColor = WordwayColors.BrandTangerine,
            tint = WordwayColors.InkWarmBrown,
            contentDescription = "Gợi ý",
        )
    }
}

private fun gameCardTheme(kind: MinigameKind): GameCardTheme =
    when (kind) {
        MinigameKind.ARCADE_BLITZ ->
            GameCardTheme(
                cardBg = WordwayColors.HeroPeachBg,
                borderColor = WordwayColors.ActionOrangePrimary,
                lipColor = WordwayColors.BrandTangerineLip,
                badgeBg = WordwayColors.SurfaceElevated,
                badgeInk = WordwayColors.ActionOrangePrimary,
                glyph = WordwayIconGlyph.GAMEPAD,
                mascotPose = WordwayMascotPose.ARCADE,
            )
        MinigameKind.MATCH_PHOTO_TERM ->
            GameCardTheme(
                cardBg = WordwayColors.HeroPeachBg,
                borderColor = WordwayColors.BorderTonal,
                lipColor = WordwayColors.BlobPeach,
                badgeBg = WordwayColors.SurfaceElevated,
                badgeInk = WordwayColors.ActionOrangePrimary,
                glyph = WordwayIconGlyph.PHOTO,
                mascotPose = WordwayMascotPose.CARDS,
            )
        MinigameKind.LISTEN_AND_PICK ->
            GameCardTheme(
                cardBg = WordwayColors.ActionGreenSoft,
                borderColor = WordwayColors.MeadowMid.copy(alpha = 0.55f),
                lipColor = WordwayColors.BlobSage,
                badgeBg = WordwayColors.SurfaceElevated,
                badgeInk = WordwayColors.ActionGreenPrimary,
                glyph = WordwayIconGlyph.SPEAKER,
                mascotPose = WordwayMascotPose.HEADPHONES,
            )
        MinigameKind.SAY_THE_WORD ->
            GameCardTheme(
                cardBg = WordwayColors.AccentBlueSoft,
                borderColor = WordwayColors.AccentBlueInk.copy(alpha = 0.28f),
                lipColor = Color(0xFFD5E5FF),
                badgeBg = WordwayColors.SurfaceElevated,
                badgeInk = WordwayColors.AccentBlueInk,
                glyph = WordwayIconGlyph.MIC,
                mascotPose = WordwayMascotPose.MIC,
            )
        MinigameKind.MEMORY_FLIP ->
            GameCardTheme(
                cardBg = WordwayColors.SunGoldSoft,
                borderColor = WordwayColors.SunGold.copy(alpha = 0.55f),
                lipColor = WordwayColors.BlobButter,
                badgeBg = WordwayColors.SurfaceElevated,
                badgeInk = WordwayColors.ActionOrangeInk,
                glyph = WordwayIconGlyph.LIBRARY,
                mascotPose = WordwayMascotPose.THINKING,
            )
        MinigameKind.LETTER_SCRAMBLE ->
            GameCardTheme(
                cardBg = WordwayColors.LavenderSoft,
                borderColor = WordwayColors.LavenderInk.copy(alpha = 0.25f),
                lipColor = Color(0xFFE0D7FF),
                badgeBg = WordwayColors.SurfaceElevated,
                badgeInk = WordwayColors.LavenderInk,
                glyph = WordwayIconGlyph.EDIT,
                mascotPose = WordwayMascotPose.BOOK,
            )
        MinigameKind.FILL_IN_THE_BLANK ->
            GameCardTheme(
                cardBg = Color(0xFFF1F8E9),
                borderColor = WordwayColors.MeadowMid.copy(alpha = 0.5f),
                lipColor = WordwayColors.BlobSage,
                badgeBg = WordwayColors.SurfaceElevated,
                badgeInk = WordwayColors.PamGoodInk,
                glyph = WordwayIconGlyph.SCENARIOS,
                mascotPose = WordwayMascotPose.EXPLORE,
            )
        MinigameKind.OBJECT_HUNT ->
            GameCardTheme(
                cardBg = Color(0xFFFFF0E8),
                borderColor = WordwayColors.BorderTonal,
                lipColor = WordwayColors.BlobPeach,
                badgeBg = WordwayColors.SurfaceElevated,
                badgeInk = WordwayColors.ActionOrangePrimary,
                glyph = WordwayIconGlyph.CAMERA,
                mascotPose = WordwayMascotPose.CAMERA,
            )
    }

private fun cleanMinigameTitle(kind: MinigameKind): String =
    when (kind) {
        MinigameKind.ARCADE_BLITZ -> "Phản xạ 60s"
        MinigameKind.MATCH_PHOTO_TERM -> "Ghép ảnh và từ"
        MinigameKind.LISTEN_AND_PICK -> "Nghe và chọn ảnh"
        MinigameKind.SAY_THE_WORD -> "Nói đúng từ"
        MinigameKind.MEMORY_FLIP -> "Lật thẻ trí nhớ"
        MinigameKind.LETTER_SCRAMBLE -> "Xếp chữ"
        MinigameKind.FILL_IN_THE_BLANK -> "Điền vào chỗ trống"
        MinigameKind.OBJECT_HUNT -> "Săn đồ vật quanh bạn"
    }

private fun minigameSubtitleVi(kind: MinigameKind): String =
    when (kind) {
        MinigameKind.ARCADE_BLITZ -> "60 giây · 3 tim · Chọn nhanh từ đúng với ảnh vật thể."
        MinigameKind.MATCH_PHOTO_TERM -> "Ghép từ đúng với ảnh bạn đã chụp."
        MinigameKind.LISTEN_AND_PICK -> "Nghe phát âm chậm và chọn đúng ảnh."
        MinigameKind.SAY_THE_WORD -> "Nhìn ảnh và đọc to từ để luyện phát âm."
        MinigameKind.MEMORY_FLIP -> "Lật cặp ảnh và từ vựng trùng nhau."
        MinigameKind.LETTER_SCRAMBLE -> "Sắp xếp lại chữ cái thành từ hoàn chỉnh."
        MinigameKind.FILL_IN_THE_BLANK -> "Điền từ còn thiếu trong câu ví dụ."
        MinigameKind.OBJECT_HUNT -> "Hướng camera tìm đúng vật thật ngoài đời."
    }

@Composable
private fun MinigameStickyFeedbackTray(
    feedback: PendingMinigameFeedback,
    onContinue: () -> Unit,
) {
    val trayBg = if (feedback.isCorrect) WordwayColors.ActionGreenSoft else WordwayColors.DangerSoft
    val topBorder =
        if (feedback.isCorrect) {
            WordwayColors.ActionGreenPrimary.copy(alpha = 0.35f)
        } else {
            WordwayColors.DangerPrimary.copy(alpha = 0.35f)
        }
    val headlineInk = if (feedback.isCorrect) WordwayColors.PamGoodInk else WordwayColors.DangerInk
    val badgeBg = if (feedback.isCorrect) WordwayColors.ActionGreenPrimary else WordwayColors.DangerPrimary

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(trayBg),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(topBorder),
        )
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(badgeBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayIcon(
                            glyph = if (feedback.isCorrect) WordwayIconGlyph.CHECK else WordwayIconGlyph.CLOSE,
                            tint = WordwayColors.InkOnDark,
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.6.dp,
                        )
                    }
                    WordwayText(
                        text = if (feedback.isCorrect) "Đúng rồi!" else "Chưa chính xác",
                        style = WordwayDesign.typography.headlineSmall,
                        color = headlineInk,
                    )
                }
                if (feedback.isCorrect && feedback.pointsAwarded > 0) {
                    WordwayPillTag(
                        text = "+${feedback.pointsAwarded} XP",
                        icon = WordwayIconGlyph.STAR,
                        background = WordwayColors.SurfaceElevated,
                        contentColor = WordwayColors.PamGoodInk,
                        borderColor = WordwayColors.ActionGreenPrimary.copy(alpha = 0.30f),
                        tabularNums = true,
                    )
                }
            }

            if (feedback.isCorrect) {
                if (feedback.targetTerm.isNotBlank()) {
                    val confirmedLabel =
                        if (feedback.targetSense.isNotBlank()) {
                            "${feedback.targetTerm} · ${feedback.targetSense}"
                        } else {
                            feedback.targetTerm
                        }
                    WordwayText(
                        text = confirmedLabel,
                        style = WordwayDesign.typography.titleSmall,
                        color = WordwayColors.PamGoodInk,
                    )
                }
            } else {
                WordwayText(
                    text = "Đáp án đúng: ${feedback.targetTerm} (${feedback.targetSense})",
                    style = WordwayDesign.typography.titleSmall,
                    color = WordwayColors.InkPrimary,
                )
            }

            WordwayPrimaryButton(
                text = "Tiếp tục",
                icon = WordwayIconGlyph.FORWARD,
                tone = if (feedback.isCorrect) WordwayButtonTone.SUCCESS else WordwayButtonTone.DANGER,
                modifier = Modifier.fillMaxWidth(),
                onClick = onContinue,
            )
        }
    }
}
