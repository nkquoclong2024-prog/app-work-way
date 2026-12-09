package com.wordway.android.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.wordway.android.platform.AndroidBitmapLoader
import com.wordway.android.platform.AndroidMagicTouchStickerProcessor
import com.wordway.android.platform.AndroidPhotoCompressor
import com.wordway.android.platform.WordwayAndroidHaptics
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.Mastery
import com.wordway.shared.core.CardDeleteOutcome
import com.wordway.shared.core.CardMutationOutcome
import com.wordway.shared.core.CardSaveOutcome
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.Track
import com.wordway.shared.core.TripMutationOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.CardCompleteness
import com.wordway.shared.core.cards.CollectionFilter
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.speech.SoundCue
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

internal object CardPhotoEditPolicy {
    fun canEditExistingCoverPhoto(coverPhotoUri: String?): Boolean {
        val normalized = coverPhotoUri?.trim().orEmpty()
        if (normalized.isEmpty()) return false
        if (normalized.startsWith("demo://", ignoreCase = true)) return false
        if (normalized.startsWith("http://", ignoreCase = true)) return false
        if (normalized.startsWith("https://", ignoreCase = true)) return false
        return true
    }
}

private fun launchSpeakTerm(
    scope: CoroutineScope,
    ttsOrchestrator: TtsOrchestrator,
    activeTrack: Track?,
    term: String,
    slow: Boolean,
) {
    val lang =
        activeTrack?.targetLanguage?.isoCode?.let {
            LanguageCode.fromIsoCode(it)
        } ?: LanguageCode.EN
    scope.launch { ttsOrchestrator.speakText(term, lang, slow = slow) }
}

@Composable
fun CollectionScreen(
    core: WordwayCore,
    ttsOrchestrator: TtsOrchestrator,
    photoCompressor: AndroidPhotoCompressor,
    stickerProcessor: AndroidMagicTouchStickerProcessor,
    pendingCreateCard: Boolean = false,
    onConsumePendingCreateCard: () -> Unit = {},
    pendingTripSheet: Boolean = false,
    onConsumePendingTripSheet: () -> Unit = {},
    onShareCardToFriends: ((String) -> Unit)? = null,
    onStartReview: () -> Unit = {},
    onOpenCamera: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val learnerState by core.learner.state.collectAsState()
    val cardsState by core.cards.state.collectAsState()
    val ttsState by ttsOrchestrator.state.collectAsState()
    val activeTargetLang = learnerState.activeTrack?.targetLanguage ?: TargetLanguage.EN
    val hapticsEnabled = learnerState.learner.hapticsEnabled
    var searchQuery by remember { mutableStateOf("") }
    var selectedMastery by remember { mutableStateOf<Mastery?>(null) }
    var onlyIncomplete by remember { mutableStateOf(false) }
    var filterByActiveTrip by remember { mutableStateOf(false) }
    var showManualDialog by remember { mutableStateOf(false) }
    var showTripDialog by remember { mutableStateOf(false) }
    var detailCardId by remember { mutableStateOf<String?>(null) }
    var statusNotice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pendingCreateCard) {
        if (pendingCreateCard) {
            showManualDialog = true
            onConsumePendingCreateCard()
        }
    }
    LaunchedEffect(pendingTripSheet) {
        if (pendingTripSheet) {
            showTripDialog = true
            onConsumePendingTripSheet()
        }
    }
    LaunchedEffect(statusNotice) {
        if (statusNotice != null) {
            delay(3200L)
            statusNotice = null
        }
    }

    val activeTrip = cardsState.activeTrip
    val allTrackCards =
        remember(cardsState.activeTrackId, cardsState.revision) {
            core.cards.collection(CollectionFilter())
        }
    val hasIncompleteCards = remember(allTrackCards) { allTrackCards.any { it.isIncomplete } }

    val filter =
        CollectionFilter(
            tripId = if (filterByActiveTrip) activeTrip?.id else null,
            mastery = selectedMastery,
            completeness = if (onlyIncomplete) CardCompleteness.INCOMPLETE else null,
        )
    val filteredByFacets =
        remember(cardsState.activeTrackId, cardsState.revision, filter) {
            core.cards.collection(filter)
        }
    val cards =
        remember(filteredByFacets, searchQuery) {
            val q = searchQuery.trim()
            if (q.isEmpty()) {
                filteredByFacets
            } else {
                filteredByFacets.filter { card ->
                    card.term.contains(q, ignoreCase = true) ||
                        card.sense.orEmpty().contains(q, ignoreCase = true) ||
                        card.topic
                            ?.name
                            .orEmpty()
                            .contains(q, ignoreCase = true)
                }
            }
        }

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.SunlitCream)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            statusNotice?.let { msg ->
                item {
                    WordwayNoticeBanner(
                        text = msg,
                        actionLabel = "Đóng",
                        onAction = { statusNotice = null },
                    )
                }
            }

            if (cardsState.savedCardCount == 0) {
                item {
                    WordwayCard(
                        cornerRadius = 26.dp,
                        containerColor = WordwayColors.HeroPeachBg,
                        borderColor = WordwayColors.BorderTonal,
                        lipColor = WordwayColors.BlobPeach,
                        showBottomLip = true,
                        contentPadding = PaddingValues(24.dp),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            WordwayMascotView(
                                pose = WordwayMascotPose.CARDS,
                                height = 116.dp,
                                animated = true,
                                showShadow = true,
                                showSparkles = false,
                            )
                            WordwayText(
                                text = "Chưa có thẻ từ vựng nào",
                                style = WordwayDesign.typography.headlineSmall,
                                textAlign = TextAlign.Center,
                            )
                            WordwayText(
                                text = "Chụp đồ vật quanh bạn bằng Camera hoặc tự tạo thẻ đầu tiên.",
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
                                    onClick = { showManualDialog = true },
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            } else {
                if (cardsState.dueReviewCount > 0) {
                    item {
                        DueReviewNudgeBanner(
                            dueCount = cardsState.dueReviewCount,
                            onStartReview = onStartReview,
                        )
                    }
                }

                // Compact search + single-row scrollable filters (includes active trip chip)
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        WordwayTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            label = "",
                            placeholder = "Tìm từ vựng, nghĩa hoặc chủ đề...",
                            leadingIcon = WordwayIconGlyph.SEARCH,
                            onClear = { searchQuery = "" },
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            WordwayTonalChip(
                                text = "Tất cả (${allTrackCards.size})",
                                selected = selectedMastery == null && !onlyIncomplete && !filterByActiveTrip,
                                onClick = {
                                    selectedMastery = null
                                    onlyIncomplete = false
                                    filterByActiveTrip = false
                                },
                            )
                            if (activeTrip != null) {
                                WordwayTonalChip(
                                    text = activeTrip.name,
                                    icon = WordwayIconGlyph.FLAG,
                                    selected = filterByActiveTrip,
                                    onClick = { filterByActiveTrip = !filterByActiveTrip },
                                )
                            }
                            Mastery.entries.forEach { mastery ->
                                val labelVi =
                                    when (mastery) {
                                        Mastery.NEW -> "Mới"
                                        Mastery.LEARNING -> "Đang học"
                                        Mastery.MASTERED -> "Đã nhớ"
                                    }
                                WordwayTonalChip(
                                    text = labelVi,
                                    selected = selectedMastery == mastery,
                                    onClick = {
                                        selectedMastery = if (selectedMastery == mastery) null else mastery
                                        onlyIncomplete = false
                                    },
                                )
                            }
                            if (hasIncompleteCards) {
                                WordwayTonalChip(
                                    text = "Chưa đủ nghĩa",
                                    selected = onlyIncomplete,
                                    onClick = {
                                        onlyIncomplete = !onlyIncomplete
                                        if (onlyIncomplete) selectedMastery = null
                                    },
                                )
                            }
                        }
                    }
                }

                if (cards.isEmpty()) {
                    item {
                        WordwayCard(
                            cornerRadius = 22.dp,
                            containerColor = WordwayColors.SurfaceElevated,
                            contentPadding = PaddingValues(20.dp),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                WordwayText(
                                    text = "Không có thẻ khớp bộ lọc",
                                    style = WordwayDesign.typography.titleMedium,
                                    textAlign = TextAlign.Center,
                                )
                                WordwayText(
                                    text = "Thử từ khóa khác hoặc quay lại xem toàn bộ thẻ.",
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.InkSecondary,
                                    textAlign = TextAlign.Center,
                                )
                                WordwaySecondaryButton(
                                    text = "Xem tất cả thẻ",
                                    compact = true,
                                    onClick = {
                                        searchQuery = ""
                                        selectedMastery = null
                                        onlyIncomplete = false
                                        filterByActiveTrip = false
                                    },
                                )
                            }
                        }
                    }
                } else {
                    items(cards, key = { it.id }) { card ->
                        val isCardSpeaking =
                            isTtsUtteranceActive(
                                ttsState = ttsState,
                                text = card.term,
                                language = activeTargetLang.languageCode,
                                slow = false,
                            )
                        VocabularyCardRow(
                            card = card,
                            isSpeaking = isCardSpeaking,
                            onOpenDetail = { detailCardId = card.id },
                            onSpeak = {
                                launchSpeakTerm(
                                    scope = scope,
                                    ttsOrchestrator = ttsOrchestrator,
                                    activeTrack = learnerState.activeTrack,
                                    term = card.term,
                                    slow = false,
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    CardDetailHost(
        core = core,
        ttsOrchestrator = ttsOrchestrator,
        photoCompressor = photoCompressor,
        stickerProcessor = stickerProcessor,
        cardId = detailCardId,
        onDismiss = { detailCardId = null },
        onShareCardToFriends = onShareCardToFriends,
        onStatusNotice = { notice, _ -> statusNotice = notice },
    )

    if (showManualDialog) {
        var term by remember { mutableStateOf("") }
        var sense by remember { mutableStateOf("") }
        var topic by remember { mutableStateOf("Đời sống") }
        var selectedDifficulty by remember { mutableStateOf<Difficulty?>(null) }
        val suggestedTopics = remember { listOf("Đời sống", "Ẩm thực", "Du lịch", "Công việc") }
        WordwayBottomSheet(
            title = "Tạo thẻ mới",
            subtitle = "Thêm từ vựng vào bộ sưu tập và lịch ôn tập",
            onDismissRequest = { showManualDialog = false },
            badgePose = WordwayMascotPose.CARDS,
            headerTint = WordwayColors.HeroMintBg,
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    WordwaySecondaryButton(
                        text = "Hủy",
                        onClick = { showManualDialog = false },
                        compact = true,
                        modifier = Modifier.weight(0.75f),
                    )
                    WordwayPrimaryButton(
                        text = "Lưu thẻ",
                        icon = WordwayIconGlyph.CHECK,
                        tone = WordwayButtonTone.SUCCESS,
                        enabled = term.isNotBlank() && sense.isNotBlank(),
                        onClick = {
                            val cleanTerm = term.trim()
                            when (
                                val res =
                                    core.cards.createManualCard(
                                        ManualCardInput(
                                            term = cleanTerm,
                                            sense = sense.trim(),
                                            topicName = topic.trim().ifBlank { null },
                                            difficulty = selectedDifficulty,
                                        ),
                                    )
                            ) {
                                is CardSaveOutcome.Saved -> {
                                    when (res.outcome) {
                                        is SaveCardOutcome.DuplicateMatch -> {
                                            statusNotice =
                                                "Từ '$cleanTerm' đã có trong Bộ thẻ với nghĩa khác."
                                        }
                                        is SaveCardOutcome.AutoMerged,
                                        is SaveCardOutcome.MergedIntoExisting,
                                        -> {
                                            statusNotice = "Đã cập nhật thẻ '$cleanTerm'."
                                            core.playSoundEffect(SoundCue.CARD_SAVED)
                                            WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                                        }
                                        is SaveCardOutcome.Created -> {
                                            statusNotice = "Đã thêm thẻ '$cleanTerm'."
                                            core.playSoundEffect(SoundCue.CARD_SAVED)
                                            WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                                        }
                                    }
                                    showManualDialog = false
                                }
                                is CardSaveOutcome.Failed -> {
                                    statusNotice = res.messageVi
                                    showManualDialog = false
                                }
                            }
                        },
                        compact = true,
                        modifier = Modifier.weight(1.25f),
                    )
                }
            },
        ) {
            WordwayTextField(
                value = term,
                onValueChange = { term = it },
                label = "Từ vựng",
                placeholder = "Ví dụ: Coffee",
            )
            WordwayTextField(
                value = sense,
                onValueChange = { sense = it },
                label = "Nghĩa tiếng Việt",
                placeholder = "Ví dụ: Cà phê",
            )
            WordwayTextField(
                value = topic,
                onValueChange = { topic = it },
                label = "Chủ đề",
                placeholder = "Đời sống",
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                suggestedTopics.forEach { preset ->
                    WordwayTonalChip(
                        text = preset,
                        selected = topic.equals(preset, ignoreCase = true),
                        onClick = { topic = preset },
                    )
                }
            }
            WordwayText(
                text = "Độ khó (${WordwayDisplayLabels.levelScaleName(activeTargetLang)}) · tùy chọn",
                style = WordwayDesign.typography.labelChip,
                color = WordwayColors.InkSecondary,
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Difficulty.entries.forEach { diff ->
                    val label = WordwayDisplayLabels.difficultyCode(activeTargetLang, diff)
                    WordwayTonalChip(
                        text = label,
                        selected = selectedDifficulty == diff,
                        onClick = {
                            selectedDifficulty = if (selectedDifficulty == diff) null else diff
                        },
                    )
                }
            }
        }
    }

    if (showTripDialog) {
        val todayIso = remember { core.currentLocalDateIso() }
        val trips = remember(cardsState.activeTrackId, cardsState.revision) { core.cards.trips() }
        var name by remember { mutableStateOf("") }
        var startDate by remember { mutableStateOf(todayIso) }
        WordwayBottomSheet(
            title = "Chuyến đi",
            subtitle = "Gom các từ vựng mới chụp theo từng chuyến đi của bạn",
            onDismissRequest = { showTripDialog = false },
            badgePose = WordwayMascotPose.EXPLORE,
            headerTint = WordwayColors.HeroPeachBg,
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    WordwaySecondaryButton(
                        text = "Đóng",
                        onClick = { showTripDialog = false },
                        compact = true,
                        modifier = Modifier.weight(0.7f),
                    )
                    WordwayPrimaryButton(
                        text = "Tạo & bật",
                        icon = WordwayIconGlyph.FLAG,
                        tone = WordwayButtonTone.BURNT_ORANGE,
                        enabled = name.isNotBlank(),
                        onClick = {
                            when (
                                val res =
                                    core.cards.createTrip(
                                        name = name.trim(),
                                        startDate = startDate.trim(),
                                        activate = true,
                                    )
                            ) {
                                is TripMutationOutcome.Succeeded -> {
                                    statusNotice = "Đã bật chuyến đi '${res.trip.name}'."
                                    showTripDialog = false
                                }
                                is TripMutationOutcome.Failed -> {
                                    statusNotice = res.messageVi
                                }
                            }
                        },
                        compact = true,
                        modifier = Modifier.weight(1.3f),
                    )
                }
            },
        ) {
            if (trips.isNotEmpty()) {
                WordwayText(text = "Chuyến đi hiện có", style = WordwayDesign.typography.titleSmall)
                trips.forEach { trip ->
                    val isCurrent = activeTrip?.id == trip.id
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isCurrent) WordwayColors.HeroPeachBg else WordwayColors.CanvasCream)
                                .border(
                                    width = if (isCurrent) 1.5.dp else 1.dp,
                                    color =
                                        if (isCurrent) {
                                            WordwayColors.ActionOrangePrimary
                                        } else {
                                            WordwayColors.BorderCrisp
                                        },
                                    shape = RoundedCornerShape(14.dp),
                                ).padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            WordwayText(text = trip.name, style = WordwayDesign.typography.titleSmall)
                            WordwayText(
                                text = if (isCurrent) "Đang bật · ${trip.startDate}" else trip.startDate,
                                style = WordwayDesign.typography.labelNav,
                                color = if (isCurrent) WordwayColors.ActionOrangeInk else WordwayColors.InkSecondary,
                            )
                        }
                        WordwayTonalChip(
                            text = if (isCurrent) "Tắt" else "Bật",
                            selected = isCurrent,
                            onClick = {
                                when (val res = core.cards.setTripActive(trip.id, !isCurrent)) {
                                    is TripMutationOutcome.Succeeded -> {
                                        if (isCurrent) filterByActiveTrip = false
                                    }
                                    is TripMutationOutcome.Failed -> {
                                        statusNotice = res.messageVi
                                    }
                                }
                            },
                        )
                    }
                }
                WordwayDivider()
            }

            WordwayText(text = "Tạo chuyến đi mới", style = WordwayDesign.typography.titleSmall)
            WordwayTextField(
                value = name,
                onValueChange = { name = it },
                label = "Tên chuyến đi",
                placeholder = "Ví dụ: Đà Lạt cuối tuần",
            )
            WordwayTextField(
                value = startDate,
                onValueChange = { startDate = it },
                label = "Ngày bắt đầu",
                placeholder = todayIso,
            )
        }
    }
}

@Composable
private fun DueReviewNudgeBanner(
    dueCount: Int,
    onStartReview: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(WordwayColors.HeroMintBg)
                .border(1.5.dp, WordwayColors.ActionGreenPrimary.copy(alpha = 0.35f), shape)
                .clickable(onClick = onStartReview)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
        ) {
            WordwayIcon(
                glyph = WordwayIconGlyph.STAR,
                tint = WordwayColors.ActionGreenPrimary,
                filled = true,
                modifier = Modifier.size(16.dp),
            )
            WordwayText(
                text = "$dueCount thẻ đến hạn ôn hôm nay",
                style = WordwayDesign.typography.titleSmall,
                color = WordwayColors.PamGoodInk,
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayText(
                text = "Ôn ngay",
                style = WordwayDesign.typography.labelChip,
                fontWeight = FontWeight.Bold,
                color = WordwayColors.ActionGreenPrimary,
            )
            WordwayIcon(
                glyph = WordwayIconGlyph.FORWARD,
                tint = WordwayColors.ActionGreenPrimary,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@Composable
private fun VocabularyCardRow(
    card: Card,
    isSpeaking: Boolean,
    onOpenDetail: () -> Unit,
    onSpeak: () -> Unit,
) {
    val (masteryLabel, masteryBg, masteryInk) = cardMasteryBadge(card)
    val metaLine =
        remember(card.phonetic, card.topic?.name) {
            listOfNotNull(
                card.phonetic?.takeIf { it.isNotBlank() },
                card.topic?.name?.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
        }
    val hasPhoto = !card.coverPhoto?.uri.isNullOrBlank()

    WordwayCard(
        cornerRadius = 20.dp,
        contentPadding = PaddingValues(12.dp),
        showBottomLip = true,
        lipDepth = 3.dp,
        modifier = Modifier.clickable(onClick = onOpenDetail),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (hasPhoto) {
                WordwayPhotoVisual(
                    photoUri = card.coverPhoto?.uri,
                    label = card.term,
                    modifier = Modifier.size(62.dp),
                    cornerRadius = 14.dp,
                )
            } else {
                val initial =
                    card.term
                        .trim()
                        .firstOrNull()
                        ?.uppercaseChar()
                        ?.toString() ?: "W"
                val tileBg =
                    if (card.mastery ==
                        Mastery.MASTERED
                    ) {
                        WordwayColors.ActionGreenSoft
                    } else {
                        WordwayColors.HeroPeachBg
                    }
                val tileInk =
                    if (card.mastery ==
                        Mastery.MASTERED
                    ) {
                        WordwayColors.PamGoodInk
                    } else {
                        WordwayColors.ActionOrangeInk
                    }
                Box(
                    modifier =
                        Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(tileBg)
                            .border(1.dp, WordwayColors.BorderTonal, RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    WordwayText(
                        text = initial,
                        style = WordwayDesign.typography.headlineSmall,
                        color = tileInk,
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayText(
                        text = card.term,
                        style = WordwayDesign.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    WordwayPillTag(
                        text = masteryLabel,
                        background = masteryBg,
                        contentColor = masteryInk,
                        borderColor = null,
                    )
                }
                WordwayText(
                    text = card.sense?.takeIf { it.isNotBlank() } ?: "Chưa có nghĩa",
                    style = WordwayDesign.typography.bodyMedium,
                    color = WordwayColors.InkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (metaLine.isNotEmpty()) {
                    WordwayText(
                        text = metaLine,
                        style = WordwayDesign.typography.labelNav,
                        color = WordwayColors.InkTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            WordwayIconButton(
                glyph = WordwayIconGlyph.SPEAKER,
                size = 44.dp,
                cornerRadius = 14.dp,
                faceColor = if (isSpeaking) WordwayColors.SurfaceWarmActive else WordwayColors.SurfaceTonal,
                borderColor = if (isSpeaking) WordwayColors.ActionOrangePrimary else WordwayColors.BorderTonal,
                lipColor = if (isSpeaking) WordwayColors.ActionOrangeLip else WordwayColors.BorderCrisp,
                tint = WordwayColors.ActionOrangeInk,
                contentDescription = "Nghe phát âm",
                isPulsing = isSpeaking,
                onClick = onSpeak,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardDetailSheet(
    card: Card,
    targetLanguage: TargetLanguage,
    tripName: String?,
    canShareToFriends: Boolean,
    isSpeakingNormal: Boolean,
    isSpeakingSlow: Boolean,
    onSpeakNormal: () -> Unit,
    onSpeakSlow: () -> Unit,
    onEditPhoto: () -> Unit,
    onShare: () -> Unit,
    onRequestDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val (masteryLabel, masteryBg, masteryInk) = cardMasteryBadge(card)
    val coverPhotoUri = card.coverPhoto?.uri?.takeIf { it.isNotBlank() }
    val canZoomPhoto = coverPhotoUri != null && !coverPhotoUri.startsWith("demo://", ignoreCase = true)
    var showPhotoZoom by remember(card.id) { mutableStateOf(false) }

    WordwayBottomSheet(
        title = "Chi tiết thẻ",
        subtitle = card.topic?.name?.takeIf { it.isNotBlank() },
        headerTint = WordwayColors.HeroPeachBg,
        onDismissRequest = onDismiss,
        footer = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WordwayGhostButton(
                    text = "Xóa thẻ",
                    icon = WordwayIconGlyph.TRASH,
                    isDanger = true,
                    onClick = onRequestDelete,
                )
                if (canShareToFriends) {
                    WordwayPrimaryButton(
                        text = "Gửi bạn",
                        icon = WordwayIconGlyph.SHARE,
                        tone = WordwayButtonTone.BURNT_ORANGE,
                        compact = true,
                        onClick = onShare,
                    )
                } else {
                    WordwaySecondaryButton(
                        text = "Đóng",
                        compact = true,
                        onClick = onDismiss,
                    )
                }
            }
        },
    ) {
        // 1. Compact Horizontal Hero Row: 96dp square tap-to-zoom thumbnail + "Đổi ảnh" + Term/IPA/audio
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (coverPhotoUri != null) {
                    Box(
                        modifier =
                            Modifier
                                .size(96.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .then(
                                    if (canZoomPhoto) {
                                        Modifier
                                            .semantics { contentDescription = "Phóng to ảnh của thẻ ${card.term}" }
                                            .clickable { showPhotoZoom = true }
                                    } else {
                                        Modifier
                                    },
                                ),
                    ) {
                        WordwayPhotoVisual(
                            photoUri = coverPhotoUri,
                            label = card.term,
                            modifier = Modifier.fillMaxSize(),
                            cornerRadius = 20.dp,
                        )
                        if (canZoomPhoto) {
                            Box(
                                modifier =
                                    Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(6.dp)
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(WordwayColors.CameraGlass)
                                        .border(1.dp, WordwayColors.CameraGlassStroke, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                WordwayIcon(
                                    glyph = WordwayIconGlyph.SEARCH,
                                    tint = WordwayColors.InkOnDark,
                                    modifier = Modifier.size(13.dp),
                                    strokeWidth = 2.dp,
                                )
                            }
                        }
                    }
                } else {
                    val initial =
                        card.term
                            .trim()
                            .firstOrNull()
                            ?.uppercaseChar()
                            ?.toString() ?: "W"
                    val tileBg =
                        if (card.mastery == Mastery.MASTERED) {
                            WordwayColors.ActionGreenSoft
                        } else {
                            WordwayColors.HeroPeachBg
                        }
                    val tileInk =
                        if (card.mastery == Mastery.MASTERED) {
                            WordwayColors.PamGoodInk
                        } else {
                            WordwayColors.ActionOrangeInk
                        }
                    Box(
                        modifier =
                            Modifier
                                .size(96.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(tileBg)
                                .border(1.5.dp, WordwayColors.BorderTonal, RoundedCornerShape(20.dp))
                                .semantics { contentDescription = "Thêm ảnh cho thẻ ${card.term}" }
                                .clickable(onClick = onEditPhoto),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayText(
                            text = initial,
                            style = WordwayDesign.typography.displayMetric,
                            color = tileInk,
                        )
                    }
                }
                Row(
                    modifier =
                        Modifier
                            .width(96.dp)
                            .heightIn(min = 34.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(WordwayColors.HeroPeachBg)
                            .border(1.5.dp, WordwayColors.BorderTonal, RoundedCornerShape(999.dp))
                            .semantics { contentDescription = "Đổi ảnh cho thẻ ${card.term}" }
                            .clickable(onClick = onEditPhoto)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WordwayIcon(
                        glyph = WordwayIconGlyph.CAMERA,
                        tint = WordwayColors.ActionOrangeInk,
                        modifier = Modifier.size(13.dp),
                    )
                    WordwayText(
                        text = "Đổi ảnh",
                        style = WordwayDesign.typography.labelNav,
                        fontWeight = FontWeight.Bold,
                        color = WordwayColors.ActionOrangeInk,
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                WordwayText(
                    text = card.term,
                    style = WordwayDesign.typography.headlineSmall,
                    color = WordwayColors.InkPrimary,
                )
                card.phonetic?.takeIf { it.isNotBlank() }?.let { phonetic ->
                    WordwayText(
                        text = phonetic,
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.InkSecondary,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    WordwayPillTag(
                        text = WordwayDisplayLabels.partOfSpeechVi(card.partOfSpeech),
                        background = WordwayColors.SurfaceTonal,
                        contentColor = WordwayColors.InkSecondary,
                        borderColor = WordwayColors.BorderTonal,
                    )
                    card.difficulty?.let { diff ->
                        WordwayPillTag(
                            text = WordwayDisplayLabels.difficultyCode(targetLanguage, diff),
                            background = WordwayColors.AccentBlueSoft,
                            contentColor = WordwayColors.AccentBlueInk,
                            borderColor = null,
                            tabularNums = true,
                        )
                    }
                    WordwayPillTag(
                        text = masteryLabel,
                        background = masteryBg,
                        contentColor = masteryInk,
                        borderColor = null,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 2.dp),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    if (isSpeakingNormal) {
                                        WordwayColors.SurfaceWarmActive
                                    } else {
                                        WordwayColors.SurfaceTonal
                                    },
                                ).border(
                                    width = if (isSpeakingNormal) 2.dp else 1.5.dp,
                                    color =
                                        if (isSpeakingNormal) {
                                            WordwayColors.ActionOrangePrimary
                                        } else {
                                            WordwayColors.BorderTonal
                                        },
                                    shape = RoundedCornerShape(999.dp),
                                ).semantics { contentDescription = "Nghe phát âm ${card.term}" }
                                .clickable(onClick = onSpeakNormal)
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwaySpeakerGlyph(
                            isActive = isSpeakingNormal,
                            tint = WordwayColors.ActionOrangeInk,
                            iconSize = 17.dp,
                        )
                        WordwayText(
                            text = if (isSpeakingNormal) "Đang phát..." else "Nghe",
                            style = WordwayDesign.typography.labelChip,
                            fontWeight = FontWeight.Bold,
                            color = WordwayColors.ActionOrangeInk,
                        )
                    }
                    WordwayTurtleSlowButton(
                        compact = true,
                        isActive = isSpeakingSlow,
                        onClick = onSpeakSlow,
                    )
                }
            }
        }

        // 2. Meaning Card
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(WordwayColors.CanvasCream)
                    .border(1.5.dp, WordwayColors.BorderCrisp, RoundedCornerShape(16.dp))
                    .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            WordwayText(
                text = "Nghĩa tiếng Việt",
                style = WordwayDesign.typography.labelNav,
                color = WordwayColors.InkTertiary,
            )
            WordwayText(
                text = card.sense?.takeIf { it.isNotBlank() } ?: "Chưa có nghĩa",
                style = WordwayDesign.typography.titleLarge,
                color = WordwayColors.InkPrimary,
            )
        }

        // 3. Bilingual Example Box with Left Accent Bar
        card.example?.let { example ->
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min)
                        .clip(RoundedCornerShape(16.dp))
                        .background(WordwayColors.CanvasCream)
                        .border(1.dp, WordwayColors.BorderTonal, RoundedCornerShape(16.dp))
                        .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .width(4.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(999.dp))
                            .background(WordwayColors.BrandTangerine),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    WordwayText(
                        text = example.target,
                        style = WordwayDesign.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = WordwayColors.InkPrimary,
                    )
                    WordwayText(
                        text = example.native,
                        style = WordwayDesign.typography.bodyMedium,
                        color = WordwayColors.InkSecondary,
                    )
                }
            }
        }

        // 4. Clean FSRS Recall Progress Strip
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WordwayPillTag(
                text = "Đã ôn ${card.schedule.totalRecalls} lượt",
                icon = WordwayIconGlyph.REFRESH,
                background = WordwayColors.SurfaceElevated,
                contentColor = WordwayColors.InkSecondary,
                borderColor = WordwayColors.BorderCrisp,
                tabularNums = true,
            )
            WordwayPillTag(
                text = "Chu kỳ ${card.schedule.intervalDays} ngày",
                icon = WordwayIconGlyph.SPARKLE,
                background = WordwayColors.SurfaceElevated,
                contentColor = WordwayColors.InkSecondary,
                borderColor = WordwayColors.BorderCrisp,
                tabularNums = true,
            )
            tripName?.takeIf { it.isNotBlank() }?.let { trip ->
                WordwayPillTag(
                    text = trip,
                    icon = WordwayIconGlyph.FLAG,
                    background = WordwayColors.HeroMintBg,
                    contentColor = WordwayColors.PamGoodInk,
                    borderColor = null,
                )
            }
        }
    }

    if (showPhotoZoom && coverPhotoUri != null) {
        CardPhotoZoomOverlay(
            photoUri = coverPhotoUri,
            term = card.term,
            sense = card.sense,
            onDismiss = { showPhotoZoom = false },
        )
    }
}

@Composable
private fun CardPhotoZoomOverlay(
    photoUri: String,
    term: String,
    sense: String?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val fullBitmap by produceState<ImageBitmap?>(initialValue = null, key1 = photoUri) {
        value =
            withContext(Dispatchers.IO) {
                AndroidBitmapLoader
                    .decodeDownsampledUpright(
                        context = context,
                        sourceUriString = photoUri,
                        maxLongEdgePx = 1600,
                    )?.asImageBitmap()
            }
    }
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    val transformState =
        rememberTransformableState { scaleChange, panChange, _ ->
            val nextScale = (zoomScale * scaleChange).coerceIn(1f, 4f)
            zoomScale = nextScale
            panOffset =
                if (nextScale <= 1.02f) {
                    Offset.Zero
                } else {
                    Offset(
                        x = (panOffset.x + panChange.x).coerceIn(-480f, 480f),
                        y = (panOffset.y + panChange.y).coerceIn(-480f, 480f),
                    )
                }
        }

    Dialog(
        onDismissRequest = onDismiss,
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color(0xEE120E0B))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
        ) {
            val bmp = fullBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = term,
                    contentScale = ContentScale.Fit,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, vertical = 72.dp)
                            .graphicsLayer(
                                scaleX = zoomScale,
                                scaleY = zoomScale,
                                translationX = panOffset.x,
                                translationY = panOffset.y,
                            ).transformable(state = transformState),
                )
            } else {
                WordwayPhotoVisual(
                    photoUri = photoUri,
                    label = term,
                    cornerRadius = 24.dp,
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp)
                            .height(320.dp),
                )
            }

            Box(
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(16.dp)
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(WordwayColors.CameraGlass)
                        .border(1.5.dp, WordwayColors.CameraGlassStroke, CircleShape)
                        .semantics { contentDescription = "Đóng ảnh phóng to" }
                        .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.CLOSE,
                    tint = WordwayColors.InkOnDark,
                    modifier = Modifier.size(18.dp),
                )
            }

            Column(
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                WordwayText(
                    text = term,
                    style = WordwayDesign.typography.headlineSmall,
                    color = WordwayColors.InkOnDark,
                    textAlign = TextAlign.Center,
                )
                sense?.takeIf { it.isNotBlank() }?.let { senseText ->
                    WordwayText(
                        text = senseText,
                        style = WordwayDesign.typography.bodyMedium,
                        color = WordwayColors.InkOnDark.copy(alpha = 0.82f),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
internal fun CardDetailHost(
    core: WordwayCore,
    ttsOrchestrator: TtsOrchestrator,
    photoCompressor: AndroidPhotoCompressor,
    stickerProcessor: AndroidMagicTouchStickerProcessor,
    cardId: String?,
    onDismiss: () -> Unit,
    onShareCardToFriends: ((String) -> Unit)? = null,
    onStatusNotice: (message: String, isError: Boolean) -> Unit = { _, _ -> },
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val view = LocalView.current
    val learnerState by core.learner.state.collectAsState()
    val cardsState by core.cards.state.collectAsState()
    val ttsState by ttsOrchestrator.state.collectAsState()
    val activeTargetLang = learnerState.activeTrack?.targetLanguage ?: TargetLanguage.EN
    val hapticsEnabled = learnerState.learner.hapticsEnabled
    val batterySaver = learnerState.learner.batterySaver

    var photoSourceSheetCard by remember { mutableStateOf<Card?>(null) }
    var pendingCropTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pendingGalleryCardId by remember { mutableStateOf<String?>(null) }
    var pendingCameraCapture by remember { mutableStateOf<Pair<String, File>?>(null) }
    var pendingCameraPermissionCard by remember { mutableStateOf<Card?>(null) }
    var pendingDeleteCard by remember { mutableStateOf<Card?>(null) }

    val pickVisualMediaLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            val targetCardId = pendingGalleryCardId
            pendingGalleryCardId = null
            if (uri == null || targetCardId == null) return@rememberLauncherForActivityResult
            scope.launch {
                val compressedUri =
                    withContext(Dispatchers.IO) {
                        photoCompressor.compressAndStripExif(
                            sourceUri = uri,
                            batterySaver = batterySaver,
                        )
                    }
                if (compressedUri != null) {
                    pendingCropTarget = targetCardId to compressedUri
                } else {
                    onStatusNotice("Không đọc được ảnh đã chọn. Hãy thử ảnh khác.", true)
                }
            }
        }

    val takePictureLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { captured ->
            val pending = pendingCameraCapture
            pendingCameraCapture = null
            if (pending == null) return@rememberLauncherForActivityResult
            val (targetCardId, tempFile) = pending
            if (!captured || !tempFile.exists() || tempFile.length() == 0L) {
                runCatching { tempFile.delete() }
                return@rememberLauncherForActivityResult
            }
            scope.launch {
                val compressedUri =
                    withContext(Dispatchers.IO) {
                        try {
                            photoCompressor.compressAndStripExif(
                                sourceUri = Uri.fromFile(tempFile),
                                batterySaver = batterySaver,
                            )
                        } finally {
                            runCatching { tempFile.delete() }
                        }
                    }
                if (compressedUri != null) {
                    pendingCropTarget = targetCardId to compressedUri
                } else {
                    onStatusNotice("Không xử lý được ảnh vừa chụp. Hãy thử lại.", true)
                }
            }
        }

    fun launchCameraCaptureForCard(card: Card) {
        val captureResult =
            runCatching {
                val capturesDir = File(context.cacheDir, "card_camera_captures").apply { mkdirs() }
                val tempFile = File(capturesDir, "card-capture-${UUID.randomUUID()}.jpg")
                val contentUri =
                    FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        tempFile,
                    )
                pendingCameraCapture = card.id to tempFile
                takePictureLauncher.launch(contentUri)
            }
        if (captureResult.isFailure) {
            pendingCameraCapture?.second?.let { runCatching { it.delete() } }
            pendingCameraCapture = null
            onStatusNotice("Không mở được camera trên thiết bị này.", true)
        }
    }

    val cameraPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val pendingCard = pendingCameraPermissionCard
            pendingCameraPermissionCard = null
            if (granted && pendingCard != null) {
                launchCameraCaptureForCard(pendingCard)
            } else if (!granted) {
                onStatusNotice("Cần cấp quyền Camera để chụp ảnh mới cho thẻ.", true)
            }
        }

    fun requestCameraCaptureForCard(card: Card) {
        val granted =
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        if (granted) {
            launchCameraCaptureForCard(card)
        } else {
            pendingCameraPermissionCard = card
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val trackTrips =
        remember(cardsState.activeTrackId, cardsState.revision) {
            core.cards.trips()
        }
    val activeDetailCard =
        remember(cardId, cardsState.activeTrackId, cardsState.revision) {
            val id = cardId ?: return@remember null
            core.cards.card(id)
        }

    activeDetailCard?.let { card ->
        val tripName = card.tripId?.let { tid -> trackTrips.firstOrNull { it.id == tid }?.name }
        CardDetailSheet(
            card = card,
            targetLanguage = activeTargetLang,
            tripName = tripName,
            canShareToFriends = card.isEligibleForDirectMoment && onShareCardToFriends != null,
            isSpeakingNormal =
                isTtsUtteranceActive(
                    ttsState = ttsState,
                    text = card.term,
                    language = activeTargetLang.languageCode,
                    slow = false,
                ),
            isSpeakingSlow =
                isTtsUtteranceActive(
                    ttsState = ttsState,
                    text = card.term,
                    language = activeTargetLang.languageCode,
                    slow = true,
                ),
            onSpeakNormal = {
                launchSpeakTerm(
                    scope = scope,
                    ttsOrchestrator = ttsOrchestrator,
                    activeTrack = learnerState.activeTrack,
                    term = card.term,
                    slow = false,
                )
            },
            onSpeakSlow = {
                launchSpeakTerm(
                    scope = scope,
                    ttsOrchestrator = ttsOrchestrator,
                    activeTrack = learnerState.activeTrack,
                    term = card.term,
                    slow = true,
                )
            },
            onEditPhoto = { photoSourceSheetCard = card },
            onShare = {
                onDismiss()
                onShareCardToFriends?.invoke(card.id)
            },
            onRequestDelete = {
                onDismiss()
                pendingDeleteCard = card
            },
            onDismiss = onDismiss,
        )
    }

    photoSourceSheetCard?.let { card ->
        val coverPhotoUri = card.coverPhoto?.uri?.takeIf { it.isNotBlank() }
        val canEditCurrent = CardPhotoEditPolicy.canEditExistingCoverPhoto(coverPhotoUri)
        WordwayBottomSheet(
            title = "Đổi ảnh thẻ",
            subtitle = "Cắt lại, tách nhãn dán vật thể hoặc chọn ảnh mới cho “${card.term}”",
            headerTint = WordwayColors.HeroPeachBg,
            badgePose = WordwayMascotPose.CAMERA,
            onDismissRequest = { photoSourceSheetCard = null },
            footer = {
                WordwaySecondaryButton(
                    text = "Đóng",
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { photoSourceSheetCard = null },
                )
            },
        ) {
            if (canEditCurrent && coverPhotoUri != null) {
                WordwayPrimaryButton(
                    text = "Cắt lại / tách nhãn dán ảnh hiện tại",
                    icon = WordwayIconGlyph.SPARKLE,
                    tone = WordwayButtonTone.BURNT_ORANGE,
                    compact = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        photoSourceSheetCard = null
                        pendingCropTarget = card.id to coverPhotoUri
                    },
                )
            }
            WordwaySecondaryButton(
                text = "Chọn ảnh từ Thư viện",
                icon = WordwayIconGlyph.PHOTO,
                compact = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    photoSourceSheetCard = null
                    pendingGalleryCardId = card.id
                    pickVisualMediaLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                },
            )
            WordwaySecondaryButton(
                text = "Chụp ảnh mới",
                icon = WordwayIconGlyph.CAMERA,
                compact = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    photoSourceSheetCard = null
                    requestCameraCaptureForCard(card)
                },
            )
        }
    }

    pendingCropTarget?.let { (targetCardId, sourcePhotoUri) ->
        WordwayPhotoCropSheet(
            sourcePhotoUri = sourcePhotoUri,
            photoCompressor = photoCompressor,
            batterySaver = batterySaver,
            stickerProcessor = stickerProcessor,
            onDismiss = { pendingCropTarget = null },
            onCropApplied = { croppedUri, _ ->
                when (
                    val outcome =
                        core.cards.addPhotoToCard(cardId = targetCardId, uri = croppedUri, setAsCover = true)
                ) {
                    is CardMutationOutcome.Succeeded -> {
                        core.playSoundEffect(SoundCue.CARD_SAVED)
                        WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                        onStatusNotice("Đã cập nhật ảnh thẻ.", false)
                    }
                    is CardMutationOutcome.Failed -> {
                        onStatusNotice(outcome.messageVi, true)
                    }
                }
                pendingCropTarget = null
            },
            onStickerApplied = { stickerUri, _ ->
                when (
                    val outcome =
                        core.cards.addPhotoToCard(cardId = targetCardId, uri = stickerUri, setAsCover = true)
                ) {
                    is CardMutationOutcome.Succeeded -> {
                        core.playSoundEffect(SoundCue.CARD_SAVED)
                        WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
                        onStatusNotice("Đã tách và lưu nhãn dán vật thể cho thẻ.", false)
                    }
                    is CardMutationOutcome.Failed -> {
                        onStatusNotice(outcome.messageVi, true)
                    }
                }
                pendingCropTarget = null
            },
        )
    }

    pendingDeleteCard?.let { card ->
        WordwayDialog(
            title = "Xóa thẻ '${card.term}'?",
            onDismissRequest = { pendingDeleteCard = null },
            confirmText = "Xóa thẻ",
            confirmTone = WordwayButtonTone.DANGER,
            onConfirm = {
                when (val res = core.cards.deleteCard(card.id)) {
                    is CardDeleteOutcome.Deleted -> {
                        onStatusNotice("Đã xóa thẻ '${card.term}'.", false)
                    }
                    is CardDeleteOutcome.Failed -> {
                        onStatusNotice(res.messageVi, true)
                    }
                }
                pendingDeleteCard = null
            },
            dismissText = "Giữ lại",
            headerTint = WordwayColors.DangerSoft,
        ) {
            WordwayText(
                text = "Thẻ từ vựng và lịch ôn tập của từ này sẽ bị xóa khỏi bộ sưu tập.",
                style = WordwayDesign.typography.bodyMedium,
                color = WordwayColors.InkSecondary,
            )
        }
    }
}

private fun cardMasteryBadge(card: Card): Triple<String, Color, Color> =
    when {
        card.isIncomplete ->
            Triple("Chưa đủ nghĩa", WordwayColors.DangerSoft, WordwayColors.DangerInk)
        card.mastery == Mastery.MASTERED ->
            Triple("Đã nhớ", WordwayColors.ActionGreenSoft, WordwayColors.PamGoodInk)
        card.mastery == Mastery.LEARNING ->
            Triple("Đang học", WordwayColors.SurfaceTonal, WordwayColors.ActionOrangeInk)
        else ->
            Triple("Mới", WordwayColors.SurfaceMuted, WordwayColors.InkSecondary)
    }
