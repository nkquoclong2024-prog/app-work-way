package com.wordway.android.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.wordway.android.platform.AndroidAudioRecorder
import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.PhonemeAssessment
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.CoreErrorFormatter
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.WordwayUiState
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.cards.CardPhoto
import com.wordway.shared.core.speech.PronunciationCapability
import com.wordway.shared.core.speech.PronunciationFeedback
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ReviewScreen(
    uiState: WordwayUiState,
    viewModel: WordwayViewModel,
    ttsOrchestrator: TtsOrchestrator,
    audioRecorder: AndroidAudioRecorder,
    onOpenCamera: () -> Unit = {},
    onOpenPlay: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var refreshNonce by remember { mutableIntStateOf(0) }
    var reviewedInSession by remember { mutableIntStateOf(0) }
    var revealed by remember { mutableStateOf(false) }
    var activePhotoCue by remember { mutableStateOf<CardPhoto?>(null) }
    var spokenWordCheck by remember { mutableStateOf("") }
    var pronunciationBandFeedback by remember { mutableStateOf<PronunciationFeedback.BandEvaluated?>(null) }
    var pronunciationNotice by remember { mutableStateOf<String?>(null) }
    var isRecordingPronunciation by remember { mutableStateOf(false) }
    var pendingRecordCardId by remember { mutableStateOf<String?>(null) }
    var micAmplitude by remember { mutableFloatStateOf(0f) }

    DisposableEffect(audioRecorder) {
        onDispose {
            audioRecorder.cancelAndRelease()
        }
    }

    suspend fun evaluateRecordedPronunciation(
        cardId: String,
        audioUri: String,
    ) {
        when (
            val res =
                viewModel.evaluateCardPronunciation(
                    cardId = cardId,
                    audioUri = audioUri,
                )
        ) {
            is CoreResult.Success -> {
                when (val fb = res.value) {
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
            is CoreResult.Failure -> {
                pronunciationBandFeedback = null
                pronunciationNotice = CoreErrorFormatter.formatVi(res.error)
            }
        }
    }

    fun startOrFinishPronunciationCapture(cardId: String) {
        if (isRecordingPronunciation) {
            isRecordingPronunciation = false
            scope.launch {
                val recorded = withContext(Dispatchers.IO) { audioRecorder.stopRecording() }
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
            isRecordingPronunciation = true
            pronunciationNotice = "Đang ghi âm phát âm... Chạm lại để chấm ngay."
            scope.launch {
                delay(2400L)
                if (isRecordingPronunciation) {
                    isRecordingPronunciation = false
                    val recorded = withContext(Dispatchers.IO) { audioRecorder.stopRecording() }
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

    val pronunciationCapability =
        remember(uiState.activeTrack?.targetLanguage, uiState.processingMode, uiState.modelPacks) {
            viewModel.pronunciationCapability()
        }

    val queue =
        remember(uiState.dueReviewCount, uiState.activeTrack?.id, refreshNonce) {
            viewModel.reviewQueue()
        }
    val currentCard = queue.firstOrNull()
    val totalInSession = (reviewedInSession + queue.size).coerceAtLeast(1)

    LaunchedEffect(currentCard?.id) {
        revealed = false
        spokenWordCheck = ""
        pronunciationBandFeedback = null
        pronunciationNotice = null
        activePhotoCue =
            currentCard?.let { card ->
                when (val photoRes = viewModel.nextReviewPhoto(card.id)) {
                    is CoreResult.Success -> photoRes.value
                    is CoreResult.Failure -> card.coverPhoto
                }
            }
    }

    var celebrationNonce by remember { mutableIntStateOf(0) }

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.SunlitCream)) {
        WordwaySceneryBackdrop(
            showCornerBlobs = true,
            showSparkles = true,
            showMeadowHills = false,
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 116.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    WordwayProgressBar(
                        progress =
                            if (currentCard == null) {
                                1f
                            } else {
                                reviewedInSession.toFloat() / totalInSession.toFloat()
                            },
                        fillColor = WordwayColors.ActionGreenPrimary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayPillTag(
                            text = "Đến hạn: ${queue.size} thẻ",
                            background = WordwayColors.SurfaceTonal,
                            contentColor = WordwayColors.ActionOrangeInk,
                        )
                        WordwayPillTag(
                            text = "Chuỗi ${uiState.streakCount} ngày",
                            icon = WordwayIconGlyph.STAR,
                            background = WordwayColors.ActionGreenSoft,
                            contentColor = WordwayColors.PamGoodInk,
                            borderColor = null,
                        )
                    }
                }
            }

            if (currentCard == null) {
                item {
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
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            WordwayMascotView(
                                pose = WordwayMascotPose.CELEBRATE,
                                height = 122.dp,
                                animated = true,
                                showShadow = true,
                                showSparkles = true,
                            )
                            WordwayText(
                                text = "Bạn đã ôn xong thẻ hôm nay!",
                                style = WordwayDesign.typography.headlineSmall,
                            )
                            WordwayText(
                                text = "Chụp thêm đồ vật bằng camera hoặc chơi minigame để giữ nhịp học nhé.",
                                style = WordwayDesign.typography.bodyMedium,
                                color = WordwayColors.InkSecondary,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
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
                                    text = "Chơi game",
                                    icon = WordwayIconGlyph.GAMEPAD,
                                    onClick = onOpenPlay,
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            } else {
                item {
                    WordwayCard(
                        cornerRadius = 28.dp,
                        contentPadding = PaddingValues(20.dp),
                        showBottomLip = true,
                        lipDepth = 5.dp,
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
                            )
                            val masteryVi =
                                when (currentCard.mastery.name) {
                                    "MASTERED" -> "Đã nhớ"
                                    "LEARNING" -> "Đang học"
                                    else -> "Mới"
                                }
                            WordwayPillTag(
                                text = masteryVi,
                                background = WordwayColors.ActionGreenSoft,
                                contentColor = WordwayColors.PamGoodInk,
                                borderColor = null,
                            )
                        }

                        WordwayPhotoVisual(
                            photoUri = activePhotoCue?.uri,
                            label = "Ảnh gợi nhớ ngữ cảnh",
                            modifier = Modifier.fillMaxWidth().height(184.dp),
                            cornerRadius = 16.dp,
                        )

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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

                        if (!revealed) {
                            WordwayPrimaryButton(
                                text = "Hiện nghĩa và câu ví dụ",
                                onClick = { revealed = true },
                                tone = WordwayButtonTone.TANGERINE,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            Column(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(WordwayColors.CanvasCream)
                                        .border(1.5.dp, WordwayColors.BorderCrisp, RoundedCornerShape(16.dp))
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

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                WordwaySecondaryButton(
                                    text = "Nghe mẫu",
                                    icon = WordwayIconGlyph.SPEAKER,
                                    onClick = {
                                        val lang =
                                            uiState.activeTrack?.targetLanguage?.isoCode?.let {
                                                LanguageCode.fromIsoCode(it)
                                            } ?: LanguageCode.EN
                                        scope.launch { ttsOrchestrator.speakWordByWord(currentCard.term, lang) }
                                    },
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                )

                                WordwayTurtleSlowButton(
                                    compact = true,
                                    onClick = {
                                        val lang =
                                            uiState.activeTrack?.targetLanguage?.isoCode?.let {
                                                LanguageCode.fromIsoCode(it)
                                            } ?: LanguageCode.EN
                                        scope.launch { ttsOrchestrator.speakWordByWord(currentCard.term, lang) }
                                    },
                                )

                                if (pronunciationCapability == PronunciationCapability.CALIBRATED_PAM_CLOUD ||
                                    pronunciationCapability == PronunciationCapability.CALIBRATED_PAM_OFFLINE
                                ) {
                                    val recordLabel =
                                        if (isRecordingPronunciation) {
                                            if (micAmplitude > 0.15f) "Đang thu..." else "Dừng đọc"
                                        } else {
                                            "Đọc thử"
                                        }
                                    WordwayPrimaryButton(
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
                                        tone =
                                            if (isRecordingPronunciation) {
                                                WordwayButtonTone.BURNT_ORANGE
                                            } else {
                                                WordwayButtonTone.TANGERINE
                                            },
                                        compact = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }

                            pronunciationBandFeedback?.let { fb ->
                                PamThreeBandFeedbackCard(
                                    band = fb.band,
                                    bandLabelVi = fb.bandLabelVi,
                                    phonemesToPractice = fb.phonemesToPractice,
                                )
                            }

                            if (pronunciationCapability == PronunciationCapability.WORD_CHECK_ONLY_OFFLINE) {
                                Column(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(WordwayColors.CanvasCream)
                                            .border(1.5.dp, WordwayColors.BorderCrisp, RoundedCornerShape(14.dp))
                                            .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    WordwayTextField(
                                        value = spokenWordCheck,
                                        onValueChange = { spokenWordCheck = it },
                                        label = "Kiểm tra nhận từ ngoại tuyến",
                                        placeholder = "Gõ từ bạn vừa đọc...",
                                    )
                                    WordwaySecondaryButton(
                                        text = "Kiểm tra từ",
                                        compact = true,
                                        onClick = {
                                            when (
                                                val wc =
                                                    viewModel.evaluateWordCheck(
                                                        currentCard.id,
                                                        spokenWordCheck,
                                                    )
                                            ) {
                                                is CoreResult.Success -> {
                                                    pronunciationNotice =
                                                        if (wc.value.matched) {
                                                            "Khớp từ '${currentCard.term}'!"
                                                        } else {
                                                            "Chưa khớp '${currentCard.term}', thử đọc lại nhé."
                                                        }
                                                    refreshNonce += 1
                                                }
                                                is CoreResult.Failure -> {
                                                    pronunciationNotice = "Không kiểm tra được từ: ${wc.error}"
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            } else if (pronunciationCapability == PronunciationCapability.LISTEN_AND_REPEAT_ONLY) {
                                WordwayText(
                                    text = "Chấm phát âm hiện hỗ trợ tiếng Anh — hãy nghe mẫu và nhắc lại nhé.",
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.InkSecondary,
                                )
                            }

                            pronunciationNotice?.let { notice -> WordwayNoticeBanner(text = notice) }
                        }
                    }
                }

                if (revealed) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            WordwaySecondaryButton(
                                text = "Quên — Ôn lại",
                                icon = WordwayIconGlyph.REFRESH,
                                onClick = {
                                    viewModel.recordRecall(
                                        cardId = currentCard.id,
                                        source = RecallSource.REVIEW,
                                        passed = false,
                                    )
                                    reviewedInSession += 1
                                    refreshNonce += 1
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
                                    viewModel.recordRecall(
                                        cardId = currentCard.id,
                                        source = RecallSource.REVIEW,
                                        passed = true,
                                    )
                                    celebrationNonce += 1
                                    reviewedInSession += 1
                                    refreshNonce += 1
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
            Band.CLOSE -> Triple(WordwayColors.PamCloseSoft, WordwayColors.PamCloseInk, WordwayIconGlyph.SPARKLE)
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
