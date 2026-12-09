package com.wordway.android.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.wordway.android.platform.AndroidAudioRecorder
import com.wordway.android.platform.WordwayAndroidHaptics
import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.Mastery
import com.wordway.shared.contracts.PhonemeAssessment
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.LearningSessionSummary
import com.wordway.shared.core.NextPhotoOutcome
import com.wordway.shared.core.PronunciationEvaluationOutcome
import com.wordway.shared.core.RecallMutationOutcome
import com.wordway.shared.core.WordCheckMutationOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.cards.CardPhoto
import com.wordway.shared.core.speech.PronunciationCapability
import com.wordway.shared.core.speech.PronunciationFeedback
import com.wordway.shared.core.speech.SoundCue
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ReviewScreen(
    core: WordwayCore,
    ttsOrchestrator: TtsOrchestrator,
    audioRecorder: AndroidAudioRecorder,
    onOpenCamera: () -> Unit = {},
    onOpenCreateCard: () -> Unit = {},
    onOpenPlay: () -> Unit = {},
    onCelebrationChanged: (Boolean) -> Unit = {},
    onActiveReviewSessionChanged: (Boolean) -> Unit = {},
    onExitReviewSession: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val learnerState by core.learner.state.collectAsState()
    val cardsState by core.cards.state.collectAsState()
    val ttsState by ttsOrchestrator.state.collectAsState()
    val activeLangCode =
        learnerState.activeTrack?.targetLanguage?.isoCode?.let {
            LanguageCode.fromIsoCode(it)
        } ?: LanguageCode.EN
    val hapticsEnabled = learnerState.learner.hapticsEnabled
    var sessionStartUtcMs by remember { mutableLongStateOf(0L) }
    var reviewedInSession by remember { mutableIntStateOf(0) }
    var passedInSession by remember { mutableIntStateOf(0) }
    var consecutiveCorrectStreak by remember { mutableIntStateOf(0) }
    var completedSummary by remember { mutableStateOf<LearningSessionSummary?>(null) }
    var revealed by remember { mutableStateOf(false) }
    var showOfflineWordCheck by remember { mutableStateOf(false) }
    var activePhotoCue by remember { mutableStateOf<CardPhoto?>(null) }
    var spokenWordCheck by remember { mutableStateOf("") }
    var pronunciationBandFeedback by remember { mutableStateOf<PronunciationFeedback.BandEvaluated?>(null) }
    var pronunciationNotice by remember { mutableStateOf<String?>(null) }
    var isRecordingPronunciation by remember { mutableStateOf(false) }
    var pendingRecordCardId by remember { mutableStateOf<String?>(null) }
    var micAmplitude by remember { mutableFloatStateOf(0f) }
    var recordingTimerJob by remember { mutableStateOf<Job?>(null) }

    DisposableEffect(audioRecorder) {
        onDispose {
            recordingTimerJob?.cancel()
            recordingTimerJob = null
            core.setMicrophoneDucking(false)
            audioRecorder.cancelAndRelease()
            onCelebrationChanged(false)
            onActiveReviewSessionChanged(false)
        }
    }

    suspend fun evaluateRecordedPronunciation(
        cardId: String,
        audioUri: String,
    ) {
        when (
            val res =
                core.cards.evaluateCardPronunciation(
                    cardId = cardId,
                    audioUri = audioUri,
                )
        ) {
            is PronunciationEvaluationOutcome.Evaluated -> {
                when (val fb = res.feedback) {
                    is PronunciationFeedback.BandEvaluated -> {
                        pronunciationBandFeedback = fb
                        pronunciationNotice = null
                    }
                    is PronunciationFeedback.WrongWordSpoken -> {
                        pronunciationBandFeedback = null
                        pronunciationNotice = fb.messageVi
                    }
                    is PronunciationFeedback.AudioQualityRejected -> {
                        pronunciationBandFeedback = null
                        pronunciationNotice = fb.messageVi
                    }
                    is PronunciationFeedback.OutOfLexicon -> {
                        pronunciationBandFeedback = null
                        pronunciationNotice = fb.messageVi
                    }
                    is PronunciationFeedback.LanguageNotCalibrated -> {
                        pronunciationBandFeedback = null
                        pronunciationNotice = fb.messageVi
                    }
                    is PronunciationFeedback.OfflinePamUnavailable -> {
                        pronunciationBandFeedback = null
                        pronunciationNotice = fb.messageVi
                    }
                }
            }
            is PronunciationEvaluationOutcome.Failed -> {
                pronunciationBandFeedback = null
                pronunciationNotice = res.messageVi
            }
        }
    }

    fun startOrFinishPronunciationCapture(cardId: String) {
        if (isRecordingPronunciation) {
            recordingTimerJob?.cancel()
            recordingTimerJob = null
            isRecordingPronunciation = false
            scope.launch {
                val recorded = withContext(Dispatchers.IO) { audioRecorder.stopRecording() }
                core.setMicrophoneDucking(false)
                micAmplitude = 0f
                val uri = recorded.audioUri
                if (uri.isNullOrBlank()) {
                    pronunciationBandFeedback = null
                    pronunciationNotice = "Chưa thu được âm thanh từ micro. Hãy nói rõ gần micro và thử lại."
                } else {
                    evaluateRecordedPronunciation(
                        cardId = cardId,
                        audioUri = uri,
                    )
                }
            }
            return
        }

        val startedLive =
            audioRecorder.startRecording { level ->
                micAmplitude = level
            }
        if (startedLive) {
            core.setMicrophoneDucking(true)
            isRecordingPronunciation = true
            pronunciationNotice = "Đang ghi âm phát âm... Chạm lại để chấm ngay."
            recordingTimerJob?.cancel()
            recordingTimerJob =
                scope.launch {
                    delay(2400L)
                    if (isRecordingPronunciation) {
                        isRecordingPronunciation = false
                        val recorded = withContext(Dispatchers.IO) { audioRecorder.stopRecording() }
                        core.setMicrophoneDucking(false)
                        micAmplitude = 0f
                        val uri = recorded.audioUri
                        if (uri.isNullOrBlank()) {
                            pronunciationBandFeedback = null
                            pronunciationNotice = "Chưa thu được âm thanh từ micro. Hãy thử ghi âm lại."
                        } else {
                            evaluateRecordedPronunciation(
                                cardId = cardId,
                                audioUri = uri,
                            )
                        }
                    }
                }
        } else {
            pronunciationBandFeedback = null
            pronunciationNotice = "Không mở được micro để ghi âm. Hãy kiểm tra quyền micro rồi thử lại."
        }
    }

    val micPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            val targetCardId = pendingRecordCardId
            pendingRecordCardId = null
            if (targetCardId != null) {
                startOrFinishPronunciationCapture(targetCardId)
            }
        }

    val pronunciationCapability = cardsState.pronunciationCapability

    val queue =
        remember(cardsState.activeTrackId, cardsState.revision) {
            core.cards.reviewQueue()
        }
    val currentCard = queue.firstOrNull()
    val totalInSession = (reviewedInSession + queue.size).coerceAtLeast(1)
    val isCelebrating = currentCard == null && completedSummary != null
    val isActiveReviewLesson = currentCard != null && completedSummary == null

    LaunchedEffect(isCelebrating) {
        onCelebrationChanged(isCelebrating)
    }
    LaunchedEffect(isActiveReviewLesson) {
        onActiveReviewSessionChanged(isActiveReviewLesson)
    }

    LaunchedEffect(currentCard?.id) {
        if (currentCard != null && sessionStartUtcMs == 0L) {
            sessionStartUtcMs = core.currentUtcMs()
        }
        if (currentCard == null && reviewedInSession > 0 && completedSummary == null) {
            val elapsedSec =
                if (sessionStartUtcMs > 0L) {
                    ((core.currentUtcMs() - sessionStartUtcMs) / 1000L).toInt().coerceAtLeast(1)
                } else {
                    0
                }
            completedSummary =
                core.cards.completeReviewSession(
                    reviewedCount = reviewedInSession,
                    passedCount = passedInSession,
                    elapsedSeconds = elapsedSec,
                )
        }
        recordingTimerJob?.cancel()
        recordingTimerJob = null
        if (isRecordingPronunciation) {
            isRecordingPronunciation = false
            micAmplitude = 0f
            core.setMicrophoneDucking(false)
            audioRecorder.cancelAndRelease()
        }
        revealed = false
        showOfflineWordCheck = false
        spokenWordCheck = ""
        pronunciationBandFeedback = null
        pronunciationNotice = null
        activePhotoCue =
            currentCard?.let { card ->
                when (val photoRes = core.cards.nextReviewPhoto(card.id)) {
                    is NextPhotoOutcome.Resolved -> photoRes.photo
                    is NextPhotoOutcome.Failed -> card.coverPhoto
                }
            }
    }

    var celebrationNonce by remember { mutableIntStateOf(0) }

    fun speakCurrentTerm(
        term: String,
        slow: Boolean,
    ) {
        val lang =
            learnerState.activeTrack?.targetLanguage?.isoCode?.let {
                LanguageCode.fromIsoCode(it)
            } ?: LanguageCode.EN
        scope.launch { ttsOrchestrator.speakText(term, lang, slow = slow) }
    }

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.SunlitCream)) {
        val activeSummary = completedSummary
        if (currentCard == null && activeSummary != null) {
            CompletionCelebrationScreen(
                summary = activeSummary,
                hapticsEnabled = hapticsEnabled,
                onPlayFanfare = { core.playSoundEffect(SoundCue.LESSON_FANFARE) },
                onContinue = {
                    completedSummary = null
                    reviewedInSession = 0
                    passedInSession = 0
                    consecutiveCorrectStreak = 0
                    sessionStartUtcMs = 0L
                },
                modifier = Modifier.fillMaxSize(),
            )
        } else if (currentCard == null) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (reviewedInSession > 0) {
                    item {
                        WordwayProgressBar(
                            progress = 1f,
                            fillColor = WordwayColors.ActionGreenPrimary,
                            height = 10.dp,
                        )
                    }
                }
                item {
                    if (cardsState.savedCardCount == 0) {
                        // Honest empty state when learner has no cards yet
                        WordwayCard(
                            cornerRadius = 26.dp,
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
                                    pose = WordwayMascotPose.BOOK,
                                    height = 116.dp,
                                    animated = true,
                                    showShadow = true,
                                    showSparkles = false,
                                )
                                WordwayText(
                                    text = "Chưa có thẻ để ôn tập",
                                    style = WordwayDesign.typography.headlineSmall,
                                    textAlign = TextAlign.Center,
                                )
                                WordwayText(
                                    text =
                                        "Chụp đồ vật bằng Camera hoặc tạo thẻ mới để bắt đầu lịch ôn tập giãn cách.",
                                    style = WordwayDesign.typography.bodyMedium,
                                    color = WordwayColors.InkSecondary,
                                    textAlign = TextAlign.Center,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    WordwayPrimaryButton(
                                        text = "Mở camera",
                                        icon = WordwayIconGlyph.CAMERA,
                                        onClick = onOpenCamera,
                                        tone = WordwayButtonTone.BURNT_ORANGE,
                                        compact = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                    WordwaySecondaryButton(
                                        text = "Tạo thẻ",
                                        icon = WordwayIconGlyph.PLUS,
                                        onClick = onOpenCreateCard,
                                        compact = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    } else {
                        WordwayCard(
                            cornerRadius = 26.dp,
                            containerColor = WordwayColors.HeroMintBg,
                            borderColor = WordwayColors.ActionGreenPrimary.copy(alpha = 0.30f),
                            lipColor = WordwayColors.BlobSage,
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
                                    height = 122.dp,
                                    animated = true,
                                    showShadow = true,
                                    showSparkles = false,
                                )
                                WordwayText(
                                    text = "Bạn đã ôn xong thẻ hôm nay!",
                                    style = WordwayDesign.typography.headlineSmall,
                                    textAlign = TextAlign.Center,
                                )
                                WordwayText(
                                    text =
                                        if (reviewedInSession > 0) {
                                            "Bạn vừa hoàn thành $reviewedInSession thẻ. Hẹn gặp lại ở lượt ôn tiếp theo."
                                        } else {
                                            "Hiện chưa có thẻ nào đến hạn. Chụp thêm từ mới hoặc chơi trò chơi ôn từ nhé."
                                        },
                                    style = WordwayDesign.typography.bodyMedium,
                                    color = WordwayColors.InkSecondary,
                                    textAlign = TextAlign.Center,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    WordwayPrimaryButton(
                                        text = "Mở camera",
                                        icon = WordwayIconGlyph.CAMERA,
                                        onClick = onOpenCamera,
                                        tone = WordwayButtonTone.BURNT_ORANGE,
                                        compact = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                    WordwaySecondaryButton(
                                        text = "Trò chơi",
                                        icon = WordwayIconGlyph.GAMEPAD,
                                        onClick = onOpenPlay,
                                        compact = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            val cardScrollState = rememberScrollState()
            LaunchedEffect(currentCard.id) {
                cardScrollState.scrollTo(0)
            }
            Column(modifier = Modifier.fillMaxSize().imePadding()) {
                // Duolingo-style focused lesson header: left × exit + glossy 3D progress bar + tnum counter
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayIconButton(
                        glyph = WordwayIconGlyph.CLOSE,
                        onClick = onExitReviewSession,
                        size = 44.dp,
                        cornerRadius = 14.dp,
                        contentDescription = "Thoát phiên ôn tập",
                    )
                    WordwayProgressBar(
                        progress = reviewedInSession.toFloat() / totalInSession.toFloat(),
                        fillColor = WordwayColors.ActionGreenPrimary,
                        height = 14.dp,
                        modifier = Modifier.weight(1f),
                    )
                    WordwayText(
                        text = "$reviewedInSession/$totalInSession",
                        style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.Bold,
                        color = WordwayColors.ActionOrangeInk,
                    )
                }

                // Vertically centered, scroll-safe card stage
                val hasCardPhoto = !activePhotoCue?.uri.isNullOrBlank()
                Column(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(cardScrollState)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    WordwayCard(
                        cornerRadius = 26.dp,
                        contentPadding = PaddingValues(20.dp),
                        showBottomLip = true,
                        lipDepth = 4.dp,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .then(
                                    if (!revealed && !hasCardPhoto) {
                                        Modifier.defaultMinSize(minHeight = 256.dp)
                                    } else {
                                        Modifier
                                    },
                                ).clickable(enabled = !revealed) { revealed = true },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WordwayPillTag(
                                text = currentCard.topic?.name ?: "Ôn tập",
                                background = WordwayColors.SurfaceTonal,
                                contentColor = WordwayColors.ActionOrangeInk,
                                borderColor = null,
                            )
                            val masteryVi =
                                when (currentCard.mastery) {
                                    Mastery.MASTERED -> "Đã nhớ"
                                    Mastery.LEARNING -> "Đang học"
                                    Mastery.NEW -> "Mới"
                                }
                            WordwayPillTag(
                                text = masteryVi,
                                background = WordwayColors.ActionGreenSoft,
                                contentColor = WordwayColors.PamGoodInk,
                                borderColor = null,
                            )
                        }

                        if (hasCardPhoto) {
                            WordwayPhotoVisual(
                                photoUri = activePhotoCue?.uri,
                                label = currentCard.term,
                                modifier = Modifier.fillMaxWidth().height(176.dp),
                                cornerRadius = 16.dp,
                            )
                        }

                        if (!revealed && !hasCardPhoto) {
                            Column(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 22.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                WordwayText(
                                    text = currentCard.term,
                                    style = WordwayDesign.typography.displayMetric,
                                    textAlign = TextAlign.Center,
                                )
                                val isNormalSpeaking =
                                    isTtsUtteranceActive(
                                        ttsState = ttsState,
                                        text = currentCard.term,
                                        language = activeLangCode,
                                        slow = false,
                                    )
                                val isSlowSpeaking =
                                    isTtsUtteranceActive(
                                        ttsState = ttsState,
                                        text = currentCard.term,
                                        language = activeLangCode,
                                        slow = true,
                                    )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    WordwayIconButton(
                                        glyph = WordwayIconGlyph.SPEAKER,
                                        size = 46.dp,
                                        cornerRadius = 15.dp,
                                        faceColor =
                                            if (isNormalSpeaking) {
                                                WordwayColors.SurfaceWarmActive
                                            } else {
                                                WordwayColors.SurfaceTonal
                                            },
                                        borderColor =
                                            if (isNormalSpeaking) {
                                                WordwayColors.ActionOrangePrimary
                                            } else {
                                                WordwayColors.BorderTonal
                                            },
                                        lipColor =
                                            if (isNormalSpeaking) {
                                                WordwayColors.ActionOrangeLip
                                            } else {
                                                WordwayColors.BorderCrisp
                                            },
                                        tint = WordwayColors.ActionOrangeInk,
                                        contentDescription = "Nghe mẫu",
                                        isPulsing = isNormalSpeaking,
                                        onClick = { speakCurrentTerm(currentCard.term, slow = false) },
                                    )
                                    WordwayTurtleSlowButton(
                                        compact = true,
                                        isActive = isSlowSpeaking,
                                        onClick = { speakCurrentTerm(currentCard.term, slow = true) },
                                    )
                                }
                            }
                            WordwayText(
                                text = "Chạm vào thẻ để xem đáp án",
                                style = WordwayDesign.typography.bodySmall,
                                color = WordwayColors.InkTertiary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    WordwayText(
                                        text = currentCard.term,
                                        style = WordwayDesign.typography.headlineLarge,
                                    )
                                    if (revealed) {
                                        currentCard.phonetic?.takeIf { it.isNotBlank() }?.let { phonetic ->
                                            WordwayText(
                                                text = phonetic,
                                                style = WordwayDesign.typography.bodyMedium,
                                                color = WordwayColors.InkTertiary,
                                            )
                                        }
                                    }
                                }
                                val isHeaderNormalSpeaking =
                                    isTtsUtteranceActive(
                                        ttsState = ttsState,
                                        text = currentCard.term,
                                        language = activeLangCode,
                                        slow = false,
                                    )
                                val isHeaderSlowSpeaking =
                                    isTtsUtteranceActive(
                                        ttsState = ttsState,
                                        text = currentCard.term,
                                        language = activeLangCode,
                                        slow = true,
                                    )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    WordwayIconButton(
                                        glyph = WordwayIconGlyph.SPEAKER,
                                        size = 44.dp,
                                        cornerRadius = 14.dp,
                                        faceColor =
                                            if (isHeaderNormalSpeaking) {
                                                WordwayColors.SurfaceWarmActive
                                            } else {
                                                WordwayColors.SurfaceTonal
                                            },
                                        borderColor =
                                            if (isHeaderNormalSpeaking) {
                                                WordwayColors.ActionOrangePrimary
                                            } else {
                                                WordwayColors.BorderTonal
                                            },
                                        lipColor =
                                            if (isHeaderNormalSpeaking) {
                                                WordwayColors.ActionOrangeLip
                                            } else {
                                                WordwayColors.BorderCrisp
                                            },
                                        tint = WordwayColors.ActionOrangeInk,
                                        contentDescription = "Nghe mẫu",
                                        isPulsing = isHeaderNormalSpeaking,
                                        onClick = { speakCurrentTerm(currentCard.term, slow = false) },
                                    )
                                    WordwayTurtleSlowButton(
                                        compact = true,
                                        isActive = isHeaderSlowSpeaking,
                                        onClick = { speakCurrentTerm(currentCard.term, slow = true) },
                                    )
                                }
                            }

                            if (!revealed) {
                                WordwayText(
                                    text = "Chạm vào thẻ để xem đáp án",
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.InkTertiary,
                                )
                            }
                        }

                        if (revealed) {
                            WordwayDivider()
                            Column(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(WordwayColors.CanvasCream)
                                        .border(1.dp, WordwayColors.BorderCrisp, RoundedCornerShape(16.dp))
                                        .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                WordwayText(
                                    text = currentCard.sense.orEmpty(),
                                    style = WordwayDesign.typography.titleLarge,
                                )
                                currentCard.example?.let { example ->
                                    WordwayText(
                                        text = example.target,
                                        style = WordwayDesign.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    WordwayText(
                                        text = example.native,
                                        style = WordwayDesign.typography.bodyMedium,
                                        color = WordwayColors.InkSecondary,
                                    )
                                }
                            }

                            if (pronunciationCapability == PronunciationCapability.CALIBRATED_PAM_CLOUD ||
                                pronunciationCapability == PronunciationCapability.CALIBRATED_PAM_OFFLINE
                            ) {
                                val recordLabel =
                                    if (isRecordingPronunciation) {
                                        if (micAmplitude > 0.15f) "Đang thu..." else "Dừng đọc"
                                    } else {
                                        "Đọc thử phát âm"
                                    }
                                WordwaySecondaryButton(
                                    text = recordLabel,
                                    icon = WordwayIconGlyph.MIC,
                                    onClick = {
                                        if (isRecordingPronunciation) {
                                            startOrFinishPronunciationCapture(currentCard.id)
                                        } else if (
                                            audioRecorder.hasMicrophoneHardware() &&
                                            !audioRecorder.hasAudioPermission()
                                        ) {
                                            pendingRecordCardId = currentCard.id
                                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        } else {
                                            startOrFinishPronunciationCapture(currentCard.id)
                                        }
                                    },
                                    compact = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }

                            pronunciationBandFeedback?.let { fb ->
                                PamThreeBandFeedbackCard(
                                    band = fb.band,
                                    bandLabelVi = fb.bandLabelVi,
                                    phonemesToPractice = fb.phonemesToPractice,
                                )
                            }

                            if (pronunciationCapability == PronunciationCapability.WORD_CHECK_ONLY_OFFLINE) {
                                if (!showOfflineWordCheck) {
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 44.dp)
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(WordwayColors.CanvasCream)
                                                .border(1.dp, WordwayColors.BorderCrisp, RoundedCornerShape(14.dp))
                                                .clickable { showOfflineWordCheck = true }
                                                .padding(horizontal = 14.dp, vertical = 12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            WordwayIcon(
                                                glyph = WordwayIconGlyph.KEYBOARD,
                                                tint = WordwayColors.InkSecondary,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            WordwayText(
                                                text = "Kiểm tra gõ từ ngoại tuyến",
                                                style = WordwayDesign.typography.labelChip,
                                                color = WordwayColors.InkSecondary,
                                            )
                                        }
                                        WordwayIcon(
                                            glyph = WordwayIconGlyph.CHEVRON_DOWN,
                                            tint = WordwayColors.InkTertiary,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                } else {
                                    Column(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(WordwayColors.CanvasCream)
                                                .border(1.dp, WordwayColors.BorderCrisp, RoundedCornerShape(14.dp))
                                                .padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Row(
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .heightIn(min = 44.dp)
                                                    .clickable { showOfflineWordCheck = false },
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            WordwayText(
                                                text = "Kiểm tra gõ từ ngoại tuyến",
                                                style = WordwayDesign.typography.labelChip,
                                                color = WordwayColors.InkSecondary,
                                            )
                                            WordwayIcon(
                                                glyph = WordwayIconGlyph.CHEVRON_UP,
                                                tint = WordwayColors.InkTertiary,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                        WordwayTextField(
                                            value = spokenWordCheck,
                                            onValueChange = { spokenWordCheck = it },
                                            label = "",
                                            placeholder = "Gõ từ bạn vừa đọc...",
                                        )
                                        WordwaySecondaryButton(
                                            text = "Kiểm tra từ",
                                            compact = true,
                                            onClick = {
                                                when (
                                                    val wc =
                                                        core.cards.evaluateWordCheck(
                                                            currentCard.id,
                                                            spokenWordCheck,
                                                        )
                                                ) {
                                                    is WordCheckMutationOutcome.Evaluated -> {
                                                        pronunciationNotice =
                                                            if (wc.outcome.matched) {
                                                                "Khớp từ '${currentCard.term}'!"
                                                            } else {
                                                                "Chưa khớp '${currentCard.term}', thử đọc lại nhé."
                                                            }
                                                    }
                                                    is WordCheckMutationOutcome.Failed -> {
                                                        pronunciationNotice = wc.messageVi
                                                    }
                                                }
                                            },
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                            } else if (pronunciationCapability == PronunciationCapability.LISTEN_AND_REPEAT_ONLY) {
                                WordwayText(
                                    text = "Chấm phát âm hiện hỗ trợ Tiếng Anh. Bạn hãy nghe mẫu và đọc theo nhé.",
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.InkSecondary,
                                )
                            }

                            pronunciationNotice?.let { notice -> WordwayNoticeBanner(text = notice) }
                        }
                    }
                }

                // Pinned bottom decision bar (generous breathing room while bottom nav bar is hidden during focused review)
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .background(WordwayColors.SunlitCream)
                            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 30.dp),
                ) {
                    if (!revealed) {
                        WordwayPrimaryButton(
                            text = "Hiện đáp án",
                            onClick = { revealed = true },
                            tone = WordwayButtonTone.TANGERINE,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            WordwaySecondaryButton(
                                text = "Chưa nhớ",
                                icon = WordwayIconGlyph.REFRESH,
                                onClick = {
                                    when (
                                        val res =
                                            core.cards.recordRecall(
                                                cardId = currentCard.id,
                                                source = RecallSource.REVIEW,
                                                passed = false,
                                            )
                                    ) {
                                        is RecallMutationOutcome.Recorded -> {
                                            if (sessionStartUtcMs == 0L) {
                                                sessionStartUtcMs = core.currentUtcMs()
                                            }
                                            consecutiveCorrectStreak = 0
                                            reviewedInSession += 1
                                            core.playSoundEffect(SoundCue.WRONG_SOFT)
                                            WordwayAndroidHaptics.performError(view, hapticsEnabled)
                                        }
                                        is RecallMutationOutcome.Failed -> {
                                            pronunciationNotice = res.messageVi
                                        }
                                    }
                                },
                                lipColor = WordwayColors.DangerPrimary,
                                borderColor = WordwayColors.DangerPrimary.copy(alpha = 0.65f),
                                inkColor = WordwayColors.DangerInk,
                                modifier = Modifier.weight(1f),
                            )
                            WordwayPrimaryButton(
                                text = "Nhớ rồi",
                                icon = WordwayIconGlyph.CHECK,
                                onClick = {
                                    when (
                                        val res =
                                            core.cards.recordRecall(
                                                cardId = currentCard.id,
                                                source = RecallSource.REVIEW,
                                                passed = true,
                                            )
                                    ) {
                                        is RecallMutationOutcome.Recorded -> {
                                            if (sessionStartUtcMs == 0L) {
                                                sessionStartUtcMs = core.currentUtcMs()
                                            }
                                            consecutiveCorrectStreak += 1
                                            passedInSession += 1
                                            celebrationNonce += 1
                                            reviewedInSession += 1
                                            core.playCorrectStreakSound(consecutiveCorrectStreak)
                                            WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                                        }
                                        is RecallMutationOutcome.Failed -> {
                                            pronunciationNotice = res.messageVi
                                        }
                                    }
                                },
                                tone = WordwayButtonTone.SUCCESS,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        WordwayCelebrationBurst(triggerKey = celebrationNonce)
    }
}

@Composable
fun PamThreeBandFeedbackCard(
    band: Band,
    bandLabelVi: String,
    phonemesToPractice: List<PhonemeAssessment>,
) {
    val activeSegments =
        when (band) {
            Band.GOOD -> 3
            Band.CLOSE -> 2
            Band.NEEDS_PRACTICE -> 1
        }
    val (bg, ink, glyph) =
        when (band) {
            Band.GOOD -> Triple(WordwayColors.PamGoodSoft, WordwayColors.PamGoodInk, WordwayIconGlyph.CHECK)
            Band.CLOSE -> Triple(WordwayColors.PamCloseSoft, WordwayColors.PamCloseInk, WordwayIconGlyph.CHECK)
            Band.NEEDS_PRACTICE ->
                Triple(
                    WordwayColors.PamRetrySoft,
                    WordwayColors.PamRetryInk,
                    WordwayIconGlyph.REFRESH,
                )
        }
    val shape = RoundedCornerShape(16.dp)

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(bg)
                .border(1.5.dp, ink.copy(alpha = 0.3f), shape)
                .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                WordwayIcon(glyph = glyph, tint = ink, modifier = Modifier.size(16.dp))
                WordwayText(
                    text = bandLabelVi,
                    style = WordwayDesign.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = ink,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat(3) { idx ->
                    Box(
                        modifier =
                            Modifier
                                .width(22.dp)
                                .height(8.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (idx < activeSegments) ink else ink.copy(alpha = 0.2f)),
                    )
                }
            }
        }
        if (phonemesToPractice.isEmpty()) {
            WordwayText(
                text = "Các âm chính đều rõ ràng!",
                style = WordwayDesign.typography.bodySmall,
                color = ink,
            )
        } else {
            WordwayText(
                text = "Âm cần chú ý:",
                style = WordwayDesign.typography.labelNav,
                color = WordwayColors.InkSecondary,
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                phonemesToPractice.forEach { ph ->
                    val chipText =
                        when {
                            ph.expected != null && ph.heard != null -> "/${ph.expected}/ → /${ph.heard}/"
                            ph.expected != null -> "Thiếu /${ph.expected}/"
                            ph.heard != null -> "Thừa /${ph.heard}/"
                            else -> "Luyện lại"
                        }
                    WordwayPillTag(
                        text = chipText,
                        background = WordwayColors.SurfaceElevated,
                        contentColor = WordwayColors.PamRetryInk,
                        borderColor = WordwayColors.PamRetryInk.copy(alpha = 0.35f),
                    )
                }
            }
        }
    }
}
