package com.wordway.android.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordway.android.platform.AndroidAudioRecorder
import com.wordway.android.platform.AndroidSpeechRecognizerAdapter
import com.wordway.shared.contracts.Band
import com.wordway.shared.core.CoreErrorFormatter
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayUiState
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.minigame.MinigameKind
import com.wordway.shared.core.minigame.MinigameQuestion
import com.wordway.shared.core.minigame.MinigameRound
import com.wordway.shared.core.speech.PronunciationCapability
import com.wordway.shared.core.speech.PronunciationFeedback
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class PendingGameLaunch(
    val kind: MinigameKind,
    val useDemoCards: Boolean,
)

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

@Composable
fun ProgressAndPlayScreen(
    uiState: WordwayUiState,
    viewModel: WordwayViewModel,
    ttsOrchestrator: TtsOrchestrator,
    audioRecorder: AndroidAudioRecorder,
    speechRecognizer: AndroidSpeechRecognizerAdapter,
    onImmersiveChanged: (Boolean) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var refreshNonce by remember { mutableIntStateOf(0) }
    var pendingLaunch by remember { mutableStateOf<PendingGameLaunch?>(null) }
    var activeRound by remember { mutableStateOf<MinigameRound?>(null) }
    var questionIndex by remember { mutableIntStateOf(0) }
    var comboCount by remember { mutableIntStateOf(0) }
    var celebrationNonce by remember { mutableIntStateOf(0) }
    var roundNotice by remember { mutableStateOf<String?>(null) }
    var showHint by remember { mutableStateOf(false) }
    var showExitConfirm by remember { mutableStateOf(false) }

    val immersive = pendingLaunch != null || activeRound != null || showExitConfirm
    LaunchedEffect(immersive) { onImmersiveChanged(immersive) }
    DisposableEffect(Unit) { onDispose { onImmersiveChanged(false) } }

    val availability =
        remember(uiState.savedCardCount, uiState.activeTrack?.id, uiState.processingMode, refreshNonce) {
            viewModel.minigameAvailability(includeObjectHunt = false)
        }
    val dailyPoints = remember(refreshNonce) { viewModel.minigameDailyPoints() }
    val pronunciationCapability =
        remember(uiState.activeTrack?.targetLanguage, uiState.processingMode, uiState.modelPacks) {
            viewModel.pronunciationCapability()
        }

    val launchSpec = pendingLaunch
    if (launchSpec != null) {
        val pose = gameMascotPose(launchSpec.kind)
        WordwayLoadingScreen(
            pose = pose,
            subtitle = "Play • Learn • Grow",
            statusText = loadingLabelVi(launchSpec.kind),
            durationMs = 860,
            allowTapSkip = true,
            showFloatingLetters = launchSpec.kind == MinigameKind.LISTEN_AND_PICK,
            showViewfinderBrackets = launchSpec.kind == MinigameKind.OBJECT_HUNT,
            onFinished = {
                activeRound =
                    when {
                        launchSpec.kind == MinigameKind.ARCADE_BLITZ ->
                            viewModel.startArcadeBlitzRound(maxQuestions = 16)
                        launchSpec.useDemoCards ->
                            viewModel.startDemoMinigameRound(launchSpec.kind)
                        else ->
                            viewModel.startMinigameRound(launchSpec.kind)
                    }
                questionIndex = 0
                comboCount = 0
                showHint = false
                roundNotice = null
                pendingLaunch = null
            },
        )
        return
    }

    val currentRound = activeRound
    if (showExitConfirm && currentRound != null) {
        WordwayExitGameOverlay(
            onStay = { showExitConfirm = false },
            onExit = {
                showExitConfirm = false
                activeRound = null
                comboCount = 0
                showHint = false
            },
        )
        return
    }

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.SunlitCream)) {
        WordwaySceneryBackdrop(
            showCornerBlobs = true,
            showSparkles = true,
            showMeadowHills = currentRound != null,
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 122.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (currentRound != null) {
                if (currentRound.kind == MinigameKind.ARCADE_BLITZ) {
                    item {
                        ArcadeBlitzPlayStage(
                            initialRound = currentRound,
                            initialBestScore = uiState.activeTrack?.arcadeBestScore ?: 0,
                            onLoadNextBatch = { viewModel.startArcadeBlitzRound(maxQuestions = 16) },
                            onSpeakTerm = { term ->
                                val lang =
                                    uiState.activeTrack?.targetLanguage?.isoCode?.let {
                                        LanguageCode.fromIsoCode(it)
                                    } ?: LanguageCode.EN
                                scope.launch { ttsOrchestrator.speakWordByWord(term, lang) }
                            },
                            onSubmitAnswer = { q, isCorrect ->
                                viewModel.submitMinigameAnswer(q, isCorrect)
                                refreshNonce += 1
                            },
                            onRecordFinalScore = { finalScore ->
                                viewModel.recordArcadeBlitzScore(finalScore)
                                refreshNonce += 1
                            },
                            onCelebration = { celebrationNonce += 1 },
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
                    val targetLanguage = uiState.activeTrack?.targetLanguage ?: TargetLanguage.EN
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
                            comboCount = comboCount,
                            dailyPoints = dailyPoints,
                            showHint = showHint,
                            roundNotice = roundNotice,
                            targetLanguage = targetLanguage,
                            pamAvailable = pamAvailable,
                            audioRecorder = audioRecorder,
                            speechRecognizer = speechRecognizer,
                            onEvaluatePronunciation = { q, audioUri ->
                                when (
                                    val res =
                                        viewModel.evaluateCardPronunciation(
                                            cardId = q.targetCardId,
                                            audioUri = audioUri,
                                        )
                                ) {
                                    is CoreResult.Success ->
                                        when (val fb = res.value) {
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
                                    is CoreResult.Failure ->
                                        SayWordEvalOutcome.Retry(CoreErrorFormatter.formatVi(res.error))
                                }
                            },
                            onToggleHint = { showHint = !showHint },
                            onSpeakTerm = { term ->
                                val lang =
                                    uiState.activeTrack?.targetLanguage?.isoCode?.let {
                                        LanguageCode.fromIsoCode(it)
                                    } ?: LanguageCode.EN
                                scope.launch { ttsOrchestrator.speakWordByWord(term, lang) }
                            },
                            onAnswer = { q, isCorrect ->
                                val outcome = viewModel.submitMinigameAnswer(q, isCorrect)
                                comboCount = if (isCorrect) comboCount + 1 else 0
                                if (isCorrect) celebrationNonce += 1
                                showHint = false
                                roundNotice =
                                    if (isCorrect) {
                                        "Chính xác! +${outcome.pointsAwarded} điểm thưởng ngày."
                                    } else {
                                        "Chưa đúng — đáp án là '${q.targetTerm}' (${q.targetSense})."
                                    }
                                questionIndex += 1
                                refreshNonce += 1
                            },
                            onSkip = {
                                comboCount = 0
                                showHint = false
                                questionIndex += 1
                                roundNotice = "Đã chuyển sang câu tiếp theo."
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
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            WordwayWordmark(
                                fontSize = 26.sp,
                                showOrangeEmblem = true,
                                showRays = true,
                            )
                            WordwayText(
                                text = "Chơi ngắn 2 phút · Ôn từ bằng ảnh thật",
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

                // M9-T5: Pinned Arcade Blitz 60s hero card at the top of Play tab
                item {
                    ArcadeBlitzHeroCard(
                        bestScore = uiState.activeTrack?.arcadeBestScore ?: 0,
                        savedCardCount = uiState.savedCardCount,
                        onStartArcade = {
                            pendingLaunch =
                                PendingGameLaunch(
                                    kind = MinigameKind.ARCADE_BLITZ,
                                    useDemoCards = false,
                                )
                        },
                    )
                }

                val classicGames = availability.filter { it.kind != MinigameKind.ARCADE_BLITZ }
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayText(
                            text = "Trò chơi ôn từ khác (${classicGames.size})",
                            style = WordwayDesign.typography.titleMedium,
                        )
                        WordwayText(
                            text = "Khởi động ngay",
                            style = WordwayDesign.typography.labelChip,
                            color = WordwayColors.InkSecondary,
                        )
                    }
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
                                    pendingLaunch = PendingGameLaunch(entry.kind, useDemoCards = false)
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
                                    icon = WordwayIconGlyph.SPARKLE,
                                    onClick = {
                                        pendingLaunch = PendingGameLaunch(entry.kind, useDemoCards = true)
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

        WordwayCelebrationBurst(triggerKey = celebrationNonce)
    }
}

@Composable
private fun MinigameArenaStage(
    round: MinigameRound,
    question: MinigameQuestion?,
    questionIndex: Int,
    comboCount: Int,
    dailyPoints: Int,
    showHint: Boolean,
    roundNotice: String?,
    targetLanguage: TargetLanguage,
    pamAvailable: Boolean,
    audioRecorder: AndroidAudioRecorder,
    speechRecognizer: AndroidSpeechRecognizerAdapter,
    onEvaluatePronunciation: suspend (MinigameQuestion, String) -> SayWordEvalOutcome,
    onToggleHint: () -> Unit,
    onSpeakTerm: (String) -> Unit,
    onAnswer: (MinigameQuestion, Boolean) -> Unit,
    onSkip: () -> Unit,
    onRequestExit: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Figma HUD header: circular back button, center fraction + candy progress bar, star score pill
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
                        showSparkles = true,
                    )
                    WordwayText(
                        text = "Xuất sắc! Hoàn thành ${cleanMinigameTitle(round.kind)}",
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
                MinigameKind.OBJECT_HUNT ->
                    ObjectHuntFigmaArena(
                        question = question,
                        showHint = showHint,
                        onToggleHint = onToggleHint,
                        onSpeak = { onSpeakTerm(question.targetTerm) },
                        onAnswer = onAnswer,
                        onSkip = onSkip,
                    )
                MinigameKind.SAY_THE_WORD ->
                    SayTheWordFigmaArena(
                        question = question,
                        targetLanguage = targetLanguage,
                        pamAvailable = pamAvailable,
                        audioRecorder = audioRecorder,
                        speechRecognizer = speechRecognizer,
                        onEvaluatePronunciation = onEvaluatePronunciation,
                        onSpeak = { onSpeakTerm(question.targetTerm) },
                        onAnswer = onAnswer,
                        onSkip = onSkip,
                    )
                MinigameKind.LISTEN_AND_PICK ->
                    ListenAndPickFigmaArena(
                        question = question,
                        onSpeak = { onSpeakTerm(question.targetTerm) },
                        onAnswer = onAnswer,
                    )
                MinigameKind.MATCH_PHOTO_TERM, MinigameKind.MEMORY_FLIP ->
                    MatchAndFlipFigmaArena(
                        question = question,
                        comboCount = comboCount,
                        showHint = showHint,
                        onToggleHint = onToggleHint,
                        onSpeak = { onSpeakTerm(question.targetTerm) },
                        onAnswer = onAnswer,
                    )
                MinigameKind.LETTER_SCRAMBLE ->
                    LetterScrambleArena(
                        question = question,
                        onSpeak = { onSpeakTerm(question.targetTerm) },
                        onAnswer = onAnswer,
                        onSkip = onSkip,
                    )
                else ->
                    StandardQuestionArena(
                        question = question,
                        onAnswer = onAnswer,
                    )
            }

            if (comboCount >= 2 &&
                question.kind != MinigameKind.MATCH_PHOTO_TERM &&
                question.kind != MinigameKind.MEMORY_FLIP
            ) {
                ComboStreakBanner(
                    comboCount = comboCount,
                    showHint = showHint,
                    onToggleHint = onToggleHint,
                )
            }
        }
    }
}

/**
 * Figma `330:39` Match / Memory Flip arena:
 * bright tangerine winking orange card backs (`WordwayOrangeCardBack`) + flipped word/photo cards + Combo & Hint bar.
 */
@Composable
private fun MatchAndFlipFigmaArena(
    question: MinigameQuestion,
    comboCount: Int,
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
                size = 42.dp,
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
                            modifier = Modifier.weight(1f).height(132.dp),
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
                                    .height(132.dp)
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
                                        .padding(12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                WordwayText(
                                    text = choice.term,
                                    style = WordwayDesign.typography.titleMedium,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(4.dp))
                                WordwayText(
                                    text = choice.sense,
                                    style = WordwayDesign.typography.labelChip,
                                    color = WordwayColors.InkSecondary,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }

    ComboStreakBanner(
        comboCount = comboCount,
        showHint = showHint,
        onToggleHint = onToggleHint,
    )
}

/**
 * Figma `337:41` Listen & Pick arena:
 * timer badge + huge pulsing orange Speaker orb + cute `0.75x` turtle slow button + 2x2 photo grid.
 */
@Composable
private fun ListenAndPickFigmaArena(
    question: MinigameQuestion,
    onSpeak: () -> Unit,
    onAnswer: (MinigameQuestion, Boolean) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Timer / prompt pill matching Figma top pill
        WordwayPillTag(
            text = "Nghe từ và chọn đúng thẻ",
            icon = WordwayIconGlyph.SPEAKER,
            background = WordwayColors.HeroPeachBg,
            contentColor = WordwayColors.InkWarmBrown,
            borderColor = WordwayColors.BorderTonal,
        )

        // Hero pulsing Speaker orb + cute 0.75x turtle side-by-side
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(56.dp))
            WordwayPulsingOrb(
                glyph = WordwayIconGlyph.SPEAKER,
                onClick = onSpeak,
                orbSize = 86.dp,
                contentDescription = "Nghe từ",
            )
            Spacer(Modifier.width(10.dp))
            WordwayTurtleSlowButton(onClick = onSpeak)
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

/**
 * Figma `346:561` Say the Word arena preserving PRD's 3-Band PAM (`Tốt / Gần đúng / Cần luyện`)
 * with honest grading via real PAM evaluation or on-device speech recognition transcript match.
 */
@Composable
private fun SayTheWordFigmaArena(
    question: MinigameQuestion,
    targetLanguage: TargetLanguage,
    pamAvailable: Boolean,
    audioRecorder: AndroidAudioRecorder,
    speechRecognizer: AndroidSpeechRecognizerAdapter,
    onEvaluatePronunciation: suspend (MinigameQuestion, String) -> SayWordEvalOutcome,
    onSpeak: () -> Unit,
    onAnswer: (MinigameQuestion, Boolean) -> Unit,
    onSkip: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val speechState by speechRecognizer.state.collectAsState()
    var isRecordingAudio by remember(question.targetCardId) { mutableStateOf(false) }
    var micLevel by remember(question.targetCardId) { mutableFloatStateOf(0f) }
    var feedbackNotice by remember(question.targetCardId) { mutableStateOf<String?>(null) }
    var feedbackIsError by remember(question.targetCardId) { mutableStateOf(false) }
    val isListeningAny = isRecordingAudio || speechState.isListening
    val liveLevel = if (speechState.isListening) speechState.normalizedRmsLevel else micLevel

    DisposableEffect(audioRecorder, speechRecognizer, question.targetCardId) {
        onDispose {
            audioRecorder.cancelAndRelease()
            speechRecognizer.cancel()
        }
    }

    fun startAsrCheck() {
        val localeTag = speechLocaleTagFor(targetLanguage)
        val started =
            speechRecognizer.startListening(localeTag = localeTag) { result ->
                val transcript = result.transcript?.trim().orEmpty()
                if (transcript.isEmpty()) {
                    feedbackIsError = true
                    feedbackNotice = "Chưa nghe rõ từ bạn đọc. Hãy chạm micro và đọc rõ '${question.targetTerm}'."
                } else if (transcriptMatchesTargetTerm(transcript, question.targetTerm)) {
                    feedbackIsError = false
                    feedbackNotice = "Chuẩn rồi! Hệ thống nghe được: \"$transcript\""
                    onAnswer(question, true)
                } else {
                    feedbackIsError = true
                    feedbackNotice =
                        "Hệ thống nghe được: \"$transcript\" — chưa khớp '${question.targetTerm}'. Hãy thử đọc lại!"
                }
            }
        if (!started) {
            feedbackIsError = true
            feedbackNotice =
                "Thiết bị chưa có nhận diện giọng nói ngoại tuyến cho ngôn ngữ này. " +
                "Hãy bật AI đám mây trong Cài đặt hoặc bỏ qua câu này."
        } else {
            feedbackIsError = false
            feedbackNotice = "Đang nghe... hãy đọc to '${question.targetTerm}'."
        }
    }

    fun startOrFinishSpeech() {
        if (speechState.isListening) {
            speechRecognizer.stopListening()
            return
        }
        if (isRecordingAudio) {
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
                speechState.partialTranscript.takeIf { it.isNotBlank() }
                    ?: "Đang lắng nghe giọng đọc của bạn..."
            WordwayPillTag(
                text = liveText,
                icon = WordwayIconGlyph.MIC,
                background = WordwayColors.HeroPeachBg,
                contentColor = WordwayColors.ActionOrangePrimary,
                borderColor = WordwayColors.BrandTangerine,
            )
        }

        feedbackNotice?.let { msg ->
            WordwayNoticeBanner(text = msg, isError = feedbackIsError)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayTurtleSlowButton(compact = true, onClick = onSpeak)
            Box(
                modifier = Modifier.scale(if (isListeningAny) 1f + liveLevel * 0.14f else 1f),
                contentAlignment = Alignment.Center,
            ) {
                WordwayPulsingOrb(
                    glyph = WordwayIconGlyph.MIC,
                    isPulsing = true,
                    onClick = {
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
                onClick = {
                    audioRecorder.cancelAndRelease()
                    speechRecognizer.cancel()
                    isRecordingAudio = false
                    onSkip()
                },
            )
        }

        if (feedbackIsError) {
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
    onSpeak: () -> Unit,
    onAnswer: (MinigameQuestion, Boolean) -> Unit,
    onSkip: () -> Unit,
) {
    val letters =
        remember(question.targetCardId, question.scrambledLetters) {
            if (question.scrambledLetters.isNotEmpty()) {
                question.scrambledLetters
            } else {
                question.targetTerm.filter { !it.isWhitespace() }.map { it.toString() }
            }
        }
    val expectedChars =
        remember(question.targetTerm) {
            question.targetTerm.filter { !it.isWhitespace() }.map { it.toString() }
        }
    var selectedIndices by remember(question.targetCardId) { mutableStateOf<List<Int>>(emptyList()) }
    var wrongShakeNotice by remember(question.targetCardId) { mutableStateOf<String?>(null) }

    val assembled = selectedIndices.joinToString(separator = "") { letters[it] }
    val isFull = selectedIndices.size == expectedChars.size && expectedChars.isNotEmpty()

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
                    size = 42.dp,
                    cornerRadius = 21.dp,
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
                expectedChars.indices.forEach { slotIndex ->
                    val pickedTileIdx = selectedIndices.getOrNull(slotIndex)
                    val charText = pickedTileIdx?.let { letters[it].uppercase() } ?: ""
                    val filled = pickedTileIdx != null
                    Box(
                        modifier =
                            Modifier
                                .size(width = 42.dp, height = 46.dp)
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
                                    wrongShakeNotice = null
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

            wrongShakeNotice?.let { msg ->
                WordwayNoticeBanner(text = msg, isError = true)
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
                                .clickable(enabled = !used && selectedIndices.size < expectedChars.size) {
                                    wrongShakeNotice = null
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
                        wrongShakeNotice = null
                        // Keep only the correct prefix, then place the next right letter
                        val correctPrefix = mutableListOf<Int>()
                        for (pos in selectedIndices.indices) {
                            val idx = selectedIndices[pos]
                            if (pos < expectedChars.size &&
                                letters[idx].equals(expectedChars[pos], ignoreCase = true)
                            ) {
                                correctPrefix.add(idx)
                            } else {
                                break
                            }
                        }
                        val nextPos = correctPrefix.size
                        if (nextPos < expectedChars.size) {
                            val needed = expectedChars[nextPos]
                            val matchTile =
                                letters.indices.firstOrNull { i ->
                                    i !in correctPrefix && letters[i].equals(needed, ignoreCase = true)
                                }
                            if (matchTile != null) {
                                correctPrefix.add(matchTile)
                            }
                        }
                        selectedIndices = correctPrefix
                    },
                )
                WordwayTonalChip(
                    text = "Xóa 1",
                    onClick = {
                        if (selectedIndices.isNotEmpty()) {
                            wrongShakeNotice = null
                            selectedIndices = selectedIndices.dropLast(1)
                        }
                    },
                )
                WordwayTonalChip(
                    text = "Xếp lại",
                    onClick = {
                        wrongShakeNotice = null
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
                    enabled = isFull,
                    compact = true,
                    modifier = Modifier.weight(1.4f),
                    onClick = {
                        val expectedJoined = expectedChars.joinToString(separator = "")
                        val isMatch = assembled.equals(expectedJoined, ignoreCase = true)
                        if (isMatch) {
                            onAnswer(question, true)
                        } else {
                            onAnswer(question, false)
                        }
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

private fun speechLocaleTagFor(language: TargetLanguage): String =
    when (language) {
        TargetLanguage.EN -> "en-US"
        TargetLanguage.JA -> "ja-JP"
        TargetLanguage.KO -> "ko-KR"
        TargetLanguage.ZH -> "zh-CN"
        TargetLanguage.FR -> "fr-FR"
    }

private fun transcriptMatchesTargetTerm(
    transcript: String,
    targetTerm: String,
): Boolean {
    val normalize: (String) -> String = { raw ->
        raw
            .lowercase()
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
    val spoken = normalize(transcript)
    val expected = normalize(targetTerm)
    if (spoken.isEmpty() || expected.isEmpty()) return false
    if (spoken == expected) return true
    if (spoken.replace(" ", "") == expected.replace(" ", "")) return true
    val spokenWords = spoken.split(" ")
    return expected in spokenWords || spoken.contains(expected)
}

/**
 * Figma `384:685` Object Hunt arena with unified orange top bar (`🔊 | Tìm: ...`)
 * and bottom sunny yellow circular `Gợi ý` & `Đổi từ` actions.
 */
@Composable
private fun ObjectHuntFigmaArena(
    question: MinigameQuestion,
    showHint: Boolean,
    onToggleHint: () -> Unit,
    onSpeak: () -> Unit,
    onAnswer: (MinigameQuestion, Boolean) -> Unit,
    onSkip: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Unified Figma orange hunt pill
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(999.dp))
                    .background(WordwayColors.BrandTangerine)
                    .border(2.dp, WordwayColors.SurfaceElevated, RoundedCornerShape(999.dp))
                    .clickable(onClick = onSpeak)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayIcon(
                glyph = WordwayIconGlyph.SPEAKER,
                tint = WordwayColors.InkWarmBrown,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Box(
                modifier =
                    Modifier
                        .width(
                            1.5.dp,
                        ).height(18.dp)
                        .background(WordwayColors.InkWarmBrown.copy(alpha = 0.3f)),
            )
            Spacer(Modifier.width(10.dp))
            WordwayText(
                text = "Tìm: ${question.targetTerm.uppercase()}",
                style = WordwayDesign.typography.titleSmall,
                fontWeight = FontWeight.ExtraBold,
                color = WordwayColors.InkWarmBrown,
            )
        }

        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(312.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(WordwayColors.CameraDark)
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val arm = 26.dp.toPx()
                    val stroke = 2.5.dp.toPx()
                    val c = WordwayColors.InkOnDark.copy(alpha = 0.65f)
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
                Column(
                    modifier = Modifier.fillMaxSize().padding(18.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    WordwayMascotView(
                        pose = WordwayMascotPose.CAMERA,
                        height = 104.dp,
                        animated = true,
                        showShadow = false,
                    )
                    Spacer(Modifier.height(10.dp))
                    WordwayText(
                        text =
                            if (showHint) {
                                "Gợi ý: ${question.targetSense}"
                            } else {
                                "Hướng camera vào vật thật khớp với từ trên"
                            },
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.InkOnDark,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                WordwayPillTag(
                    text = "Gợi ý",
                    icon = WordwayIconGlyph.HINT,
                    background = WordwayColors.SunGoldSoft,
                    contentColor = WordwayColors.InkWarmBrown,
                    borderColor = WordwayColors.SunGold,
                    onClick = onToggleHint,
                )
                WordwayPillTag(
                    text = "Đổi từ",
                    icon = WordwayIconGlyph.REFRESH,
                    background = WordwayColors.SunGoldSoft,
                    contentColor = WordwayColors.InkWarmBrown,
                    borderColor = WordwayColors.SunGold,
                    onClick = onSkip,
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            WordwayPrimaryButton(
                text = "Đã tìm thấy",
                icon = WordwayIconGlyph.CHECK,
                onClick = { onAnswer(question, true) },
                tone = WordwayButtonTone.SUCCESS,
                compact = true,
                modifier = Modifier.weight(1f),
            )
            WordwaySecondaryButton(
                text = "Chưa thấy",
                onClick = { onAnswer(question, false) },
                compact = true,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun StandardQuestionArena(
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
        if (question.scrambledLetters.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                question.scrambledLetters.take(10).forEach { letter ->
                    Box(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(WordwayColors.BrandTangerine)
                                .border(1.5.dp, WordwayColors.BrandTangerineBorder, RoundedCornerShape(12.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        WordwayText(
                            text = letter.uppercase(),
                            style = WordwayDesign.typography.labelButton,
                        )
                    }
                }
            }
        }
        if (question.choices.isNotEmpty()) {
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
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                WordwayPrimaryButton(
                    text = "Trả lời đúng",
                    icon = WordwayIconGlyph.CHECK,
                    onClick = { onAnswer(question, true) },
                    tone = WordwayButtonTone.SUCCESS,
                    compact = true,
                    modifier = Modifier.weight(1f),
                )
                WordwaySecondaryButton(
                    text = "Cần ôn thêm",
                    onClick = { onAnswer(question, false) },
                    compact = true,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * Figma `330:39` bottom `Combo x2!` pill bar + circular glowing lightbulb Hint button.
 */
@Composable
private fun ComboStreakBanner(
    comboCount: Int,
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
                    if (comboCount >= 2) {
                        "Combo x$comboCount!"
                    } else {
                        "Chạm thẻ để ghép cặp đúng"
                    },
                style = WordwayDesign.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.ExtraBold,
                color =
                    if (comboCount >= 2) {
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
                glyph = WordwayIconGlyph.SPARKLE,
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

private fun gameMascotPose(kind: MinigameKind): WordwayMascotPose =
    when (kind) {
        MinigameKind.ARCADE_BLITZ -> WordwayMascotPose.ARCADE
        MinigameKind.LISTEN_AND_PICK -> WordwayMascotPose.HEADPHONES
        MinigameKind.SAY_THE_WORD -> WordwayMascotPose.MIC
        MinigameKind.OBJECT_HUNT -> WordwayMascotPose.CAMERA
        MinigameKind.MEMORY_FLIP -> WordwayMascotPose.THINKING
        MinigameKind.LETTER_SCRAMBLE -> WordwayMascotPose.BOOK
        MinigameKind.FILL_IN_THE_BLANK -> WordwayMascotPose.EXPLORE
        MinigameKind.MATCH_PHOTO_TERM -> WordwayMascotPose.CARDS
    }

private fun loadingLabelVi(kind: MinigameKind): String =
    when (kind) {
        MinigameKind.ARCADE_BLITZ -> "Đang bật đồng hồ 60 giây..."
        MinigameKind.LISTEN_AND_PICK -> "Đang chuẩn bị âm thanh..."
        MinigameKind.SAY_THE_WORD -> "Đang bật micro luyện nói..."
        MinigameKind.OBJECT_HUNT -> "Đang mở khung săn đồ vật..."
        else -> "Đang xáo thẻ trò chơi..."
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
