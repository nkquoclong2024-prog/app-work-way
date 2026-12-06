package com.wordway.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wordway.shared.contracts.Mastery
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.WordwayUiState
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.cards.CardCompleteness
import com.wordway.shared.core.cards.CollectionFilter
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.speech.TtsOrchestrator
import kotlinx.coroutines.launch
import java.time.LocalDate

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CollectionScreen(
    uiState: WordwayUiState,
    viewModel: WordwayViewModel,
    ttsOrchestrator: TtsOrchestrator,
    onShareCardToFriends: ((String) -> Unit)? = null,
    onStartReview: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var selectedMastery by remember { mutableStateOf<Mastery?>(null) }
    var onlyIncomplete by remember { mutableStateOf(false) }
    var filterByActiveTrip by remember { mutableStateOf(false) }
    var showManualDialog by remember { mutableStateOf(false) }
    var showTripDialog by remember { mutableStateOf(false) }
    var refreshNonce by remember { mutableIntStateOf(0) }

    val activeTrip = uiState.activeTrip
    val filter =
        CollectionFilter(
            tripId = if (filterByActiveTrip) activeTrip?.id else null,
            mastery = selectedMastery,
            completeness = if (onlyIncomplete) CardCompleteness.INCOMPLETE else null,
        )
    val cards =
        remember(uiState.savedCardCount, uiState.activeTrack?.id, filter, refreshNonce) {
            viewModel.collection(filter)
        }

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.CanvasCream)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 116.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp), showBottomLip = true) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            WordwayText(
                                text = "${uiState.savedCardCount} thẻ trong bộ sưu tập",
                                style = WordwayDesign.typography.titleMedium,
                            )
                            WordwayText(
                                text = "Đã nhớ ${uiState.masteredCardCount} thẻ",
                                style = WordwayDesign.typography.labelChip,
                                color = WordwayColors.ActionGreenPrimary,
                            )
                        }
                        if (uiState.dueReviewCount > 0) {
                            WordwayPillTag(
                                text = "Ôn ${uiState.dueReviewCount} thẻ",
                                icon = WordwayIconGlyph.FORWARD,
                                background = WordwayColors.ActionGreenPrimary,
                                contentColor = WordwayColors.InkOnDark,
                                borderColor = null,
                                onClick = onStartReview,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        WordwayPrimaryButton(
                            text = "Tạo thẻ",
                            icon = WordwayIconGlyph.PLUS,
                            onClick = { showManualDialog = true },
                            tone = WordwayButtonTone.TANGERINE,
                            compact = true,
                            modifier = Modifier.weight(1f),
                        )
                        WordwaySecondaryButton(
                            text = if (activeTrip != null) activeTrip.name else "Chuyến đi",
                            icon = WordwayIconGlyph.PLUS,
                            onClick = { showTripDialog = true },
                            compact = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            if (uiState.savedCardCount > 0) {
                item {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WordwayTonalChip(
                            text = "Tất cả",
                            selected = selectedMastery == null && !onlyIncomplete && !filterByActiveTrip,
                            onClick = {
                                selectedMastery = null
                                onlyIncomplete = false
                                filterByActiveTrip = false
                            },
                        )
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
                        WordwayTonalChip(
                            text = "Chưa đủ nghĩa",
                            selected = onlyIncomplete,
                            onClick = {
                                onlyIncomplete = !onlyIncomplete
                                if (onlyIncomplete) selectedMastery = null
                            },
                        )
                        if (activeTrip != null) {
                            WordwayTonalChip(
                                text = "Chuyến đi: ${activeTrip.name}",
                                selected = filterByActiveTrip,
                                onClick = { filterByActiveTrip = !filterByActiveTrip },
                            )
                        }
                    }
                }
            }

            if (cards.isEmpty()) {
                val hasActiveFilter = selectedMastery != null || onlyIncomplete || filterByActiveTrip
                item {
                    WordwayCard(
                        cornerRadius = 24.dp,
                        containerColor = WordwayColors.HeroPeachBg,
                        borderColor = WordwayColors.BorderTonal,
                        lipColor = WordwayColors.BlobPeach,
                        showBottomLip = true,
                        contentPadding = PaddingValues(22.dp),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            WordwayMascotView(
                                pose = WordwayMascotPose.CARDS,
                                height = 104.dp,
                                animated = true,
                                showShadow = true,
                                showSparkles = false,
                            )
                            WordwayText(
                                text = if (hasActiveFilter) "Không có thẻ khớp bộ lọc" else "Chưa có thẻ từ vựng nào",
                                style = WordwayDesign.typography.titleMedium,
                            )
                            WordwayText(
                                text =
                                    if (hasActiveFilter) {
                                        "Thử chọn bộ lọc khác hoặc quay lại Tất cả để xem toàn bộ thẻ."
                                    } else {
                                        "Chụp đồ vật bằng nút Camera ở giữa hoặc bấm Tạo thẻ để bắt đầu."
                                    },
                                style = WordwayDesign.typography.bodyMedium,
                                color = WordwayColors.InkSecondary,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                    }
                }
            } else {
                items(cards, key = { it.id }) { card ->
                    WordwayCard(
                        cornerRadius = 20.dp,
                        contentPadding = PaddingValues(14.dp),
                        showBottomLip = true,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WordwayPhotoVisual(
                                photoUri = card.coverPhoto?.uri,
                                label = "${card.photos.size} ảnh",
                                modifier = Modifier.size(86.dp),
                                cornerRadius = 12.dp,
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    WordwayText(
                                        text = card.term,
                                        style = WordwayDesign.typography.titleLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    WordwayIconButton(
                                        glyph = WordwayIconGlyph.SPEAKER,
                                        size = 40.dp,
                                        cornerRadius = 12.dp,
                                        faceColor = WordwayColors.SurfaceTonal,
                                        borderColor = WordwayColors.BorderTonal,
                                        lipColor = WordwayColors.BorderCrisp,
                                        tint = WordwayColors.ActionOrangeInk,
                                        onClick = {
                                            val lang =
                                                uiState.activeTrack?.targetLanguage?.isoCode?.let {
                                                    LanguageCode.fromIsoCode(it)
                                                } ?: LanguageCode.EN
                                            scope.launch { ttsOrchestrator.speakText(card.term, lang, slow = false) }
                                        },
                                    )
                                }
                                card.phonetic?.takeIf { it.isNotBlank() }?.let { phonetic ->
                                    WordwayText(
                                        text = phonetic,
                                        style = WordwayDesign.typography.bodySmall,
                                        color = WordwayColors.InkTertiary,
                                    )
                                }
                                WordwayText(
                                    text = card.sense?.takeIf { it.isNotBlank() } ?: "Chưa có nghĩa",
                                    style = WordwayDesign.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = WordwayColors.InkSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        WordwayDivider()

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f),
                            ) {
                                val (masteryLabel, masteryBg, masteryInk) =
                                    when {
                                        card.isIncomplete ->
                                            Triple("Chưa đủ nghĩa", WordwayColors.DangerSoft, WordwayColors.DangerInk)
                                        card.mastery == Mastery.MASTERED ->
                                            Triple("Đã nhớ", WordwayColors.ActionGreenSoft, WordwayColors.PamGoodInk)
                                        card.mastery == Mastery.LEARNING ->
                                            Triple(
                                                "Đang học",
                                                WordwayColors.SurfaceTonal,
                                                WordwayColors.ActionOrangeInk,
                                            )
                                        else ->
                                            Triple("Mới", WordwayColors.SurfaceMuted, WordwayColors.InkSecondary)
                                    }
                                WordwayPillTag(
                                    text = masteryLabel,
                                    background = masteryBg,
                                    contentColor = masteryInk,
                                    borderColor = null,
                                )
                                card.topic?.name?.let { topicName ->
                                    WordwayText(
                                        text = topicName,
                                        style = WordwayDesign.typography.labelNav,
                                        color = WordwayColors.InkTertiary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (card.isEligibleForDirectMoment && onShareCardToFriends != null) {
                                    WordwayGhostButton(
                                        text = "Gửi bạn",
                                        icon = WordwayIconGlyph.SHARE,
                                        onClick = { onShareCardToFriends(card.id) },
                                    )
                                }
                                WordwayGhostButton(
                                    text = "Xóa",
                                    icon = WordwayIconGlyph.TRASH,
                                    isDanger = true,
                                    onClick = {
                                        viewModel.deleteCard(card.id)
                                        refreshNonce += 1
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showManualDialog) {
        var term by remember { mutableStateOf("") }
        var sense by remember { mutableStateOf("") }
        var topic by remember { mutableStateOf("Đời sống") }
        val suggestedTopics = remember { listOf("Đời sống", "Ẩm thực", "Du lịch", "Công việc") }
        WordwayBottomSheet(
            title = "Tự tạo thẻ mới",
            subtitle = "Thêm từ vựng vào bộ sưu tập và lịch ôn tập ngay lập tức",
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
                            viewModel.createManualCard(
                                ManualCardInput(
                                    term = term.trim(),
                                    sense = sense.trim(),
                                    topicName = topic.trim().ifBlank { null },
                                ),
                            )
                            refreshNonce += 1
                            showManualDialog = false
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
        }
    }

    if (showTripDialog) {
        val todayIso = remember { LocalDate.now().toString() }
        var name by remember { mutableStateOf("") }
        var startDate by remember { mutableStateOf(todayIso) }
        WordwayBottomSheet(
            title = "Tạo chuyến đi mới",
            subtitle = "Thẻ từ vựng lưu mới sẽ tự động gắn vào chuyến đi đang bật",
            onDismissRequest = { showTripDialog = false },
            badgePose = WordwayMascotPose.CAMERA,
            headerTint = WordwayColors.HeroPeachBg,
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    WordwaySecondaryButton(
                        text = "Hủy",
                        onClick = { showTripDialog = false },
                        compact = true,
                        modifier = Modifier.weight(0.7f),
                    )
                    WordwayPrimaryButton(
                        text = "Bắt đầu chuyến đi",
                        icon = WordwayIconGlyph.FLAG,
                        tone = WordwayButtonTone.BURNT_ORANGE,
                        enabled = name.isNotBlank(),
                        onClick = {
                            viewModel.createTrip(
                                name = name.trim(),
                                startDate = startDate.trim(),
                                activate = true,
                            )
                            refreshNonce += 1
                            showTripDialog = false
                        },
                        compact = true,
                        modifier = Modifier.weight(1.3f),
                    )
                }
            },
        ) {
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
