package com.wordway.android.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordway.shared.contracts.Mastery
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.WordwayUiState
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.CollectionFilter
import com.wordway.shared.core.progress.HeatmapCell

private enum class ProgressWindow(
    val days: Int,
    val labelVi: String,
) {
    DAYS_7(7, "7 ngày"),
    DAYS_15(15, "15 ngày"),
    DAYS_30(30, "30 ngày"),
}

@Composable
fun HomeScreen(
    uiState: WordwayUiState,
    viewModel: WordwayViewModel,
    onOpenSettings: () -> Unit,
    onOpenReview: () -> Unit,
    onOpenCollection: () -> Unit,
    onOpenCamera: () -> Unit,
) {
    var window by remember { mutableStateOf(ProgressWindow.DAYS_7) }

    val snapshot =
        remember(uiState.savedCardCount, uiState.dueReviewCount, uiState.streakCount, uiState.activeTrack?.id) {
            viewModel.progressSnapshot()
        }
    val recentCards =
        remember(uiState.savedCardCount, uiState.activeTrack?.id) {
            viewModel.collection(CollectionFilter()).take(6)
        }

    val retentionPercent =
        remember(snapshot.savedCardsTotal, snapshot.masteredCardsCount) {
            if (snapshot.savedCardsTotal <= 0) {
                0
            } else {
                ((snapshot.masteredCardsCount * 100f) / snapshot.savedCardsTotal.toFloat()).toInt().coerceIn(0, 100)
            }
        }

    val windowCells =
        remember(snapshot.heatmapLast30Days, window) {
            snapshot.heatmapLast30Days.takeLast(window.days)
        }
    val activeDaysInWindow = windowCells.count { it.isLearningDay }
    val weeklyBarCells = snapshot.heatmapLast30Days.takeLast(7)
    var chartVisible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { chartVisible = true }
    val animatedRetention by animateIntAsState(
        targetValue = if (chartVisible) retentionPercent else 0,
        animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        label = "retentionRoll",
    )

    Box(modifier = Modifier.fillMaxSize().background(WordwayColors.SunlitCream)) {
        WordwaySceneryBackdrop(
            showCornerBlobs = true,
            showSparkles = true,
            showMeadowHills = false,
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 116.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        WordwayWordmark(
                            fontSize = 27.sp,
                            showOrangeEmblem = true,
                            showRays = true,
                        )
                        val trackLabel =
                            uiState.activeTrack?.let {
                                "${it.targetLanguage.isoCode.uppercase()} · Trình độ ${it.level.name}"
                            } ?: "Chưa chọn ngôn ngữ học"
                        val aiLabel =
                            if (uiState.processingMode == ProcessingMode.OFFLINE) "Ngoại tuyến" else "AI đám mây"
                        WordwayText(
                            text = "Học từ từ thế giới quanh bạn · $trackLabel · $aiLabel",
                            style = WordwayDesign.typography.labelNav,
                            color = WordwayColors.InkSecondary,
                        )
                    }
                    WordwayIconButton(
                        glyph = WordwayIconGlyph.SETTINGS,
                        onClick = onOpenSettings,
                        size = 46.dp,
                        cornerRadius = 15.dp,
                        contentDescription = "Cài đặt",
                    )
                }
            }

            // Storybook Warm-Peach Hero Progress Card faithful to Figma Home `298:165`
            item {
                WordwayCard(
                    cornerRadius = 26.dp,
                    containerColor = WordwayColors.HeroPeachBg,
                    borderColor = WordwayColors.BorderTonal,
                    lipColor = WordwayColors.BlobPeach,
                    contentPadding = PaddingValues(18.dp),
                    showBottomLip = true,
                    lipDepth = 4.dp,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            WordwayCalendarBadge(modifier = Modifier.size(34.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                WordwayText(
                                    text = "Tiến độ học",
                                    style = WordwayDesign.typography.titleLarge,
                                )
                                WordwayText(
                                    text =
                                        "Chuỗi ${snapshot.streak.currentCount} ngày · " +
                                            "Kỷ lục ${snapshot.streak.longestCount} ngày",
                                    style = WordwayDesign.typography.labelNav,
                                    color = WordwayColors.ActionGreenPrimary,
                                )
                            }
                        }
                        WordwayTonalChip(
                            text = window.labelVi,
                            selected = true,
                            onClick = {
                                val all = ProgressWindow.entries
                                window = all[(all.indexOf(window) + 1) % all.size]
                            },
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ProgressStatWell(
                            value = snapshot.savedCardsTotal.toString(),
                            label = "Từ đã lưu",
                            accent = WordwayColors.InkPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        ProgressStatWell(
                            value = snapshot.masteredCardsCount.toString(),
                            label = "Đã nhớ",
                            accent = WordwayColors.ActionGreenPrimary,
                            badge = {
                                Box(
                                    modifier =
                                        Modifier
                                            .size(20.dp)
                                            .clip(CircleShape)
                                            .background(WordwayColors.BrandGreen),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WordwayIcon(
                                        glyph = WordwayIconGlyph.CHECK,
                                        tint = WordwayColors.InkOnDark,
                                        modifier = Modifier.size(12.dp),
                                        strokeWidth = 2.6.dp,
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                        ProgressStatWell(
                            value = (snapshot.learningCardsCount + snapshot.newCardsCount).toString(),
                            label = "Đang học",
                            accent = WordwayColors.ActionOrangePrimary,
                            badge = { WordwaySproutBadge(modifier = Modifier.size(20.dp)) },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    // Split Weekly Chart + Retention % & Cute Book Reader Mascot (Figma `298:165`)
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(WordwayColors.SurfaceElevated)
                                .border(1.5.dp, WordwayColors.BorderCrisp, RoundedCornerShape(18.dp))
                                .padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1.25f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            WordwayText(
                                text = "Thẻ đã ôn mỗi ngày",
                                style = WordwayDesign.typography.labelChip,
                                fontWeight = FontWeight.Bold,
                            )
                            WeeklyBarsChart(cells = weeklyBarCells, animateIn = chartVisible)
                            val goalText =
                                if (snapshot.dailyGoalMet) {
                                    "Đạt mục tiêu ngày!"
                                } else {
                                    "Hôm nay: ${snapshot.todayRecallsCount}/${snapshot.dailyGoal.targetRecallsPerDay} lượt"
                                }
                            WordwayText(
                                text = goalText,
                                style = WordwayDesign.typography.labelNav,
                                color =
                                    if (snapshot.dailyGoalMet) {
                                        WordwayColors.ActionGreenPrimary
                                    } else {
                                        WordwayColors.ActionOrangeInk
                                    },
                            )
                        }

                        Box(
                            modifier =
                                Modifier
                                    .width(1.5.dp)
                                    .height(106.dp)
                                    .background(WordwayColors.BorderCrisp),
                        )

                        Column(
                            modifier = Modifier.weight(0.95f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            WordwayText(
                                text = "Nhớ sau ${window.labelVi}",
                                style = WordwayDesign.typography.labelNav,
                                color = WordwayColors.InkSecondary,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    WordwayText(
                                        text = "$animatedRetention%",
                                        style = WordwayDesign.typography.headlineLarge,
                                        color = WordwayColors.InkPrimary,
                                    )
                                    WordwayProgressBar(
                                        progress = animatedRetention / 100f,
                                        fillColor = WordwayColors.ActionGreenPrimary,
                                        height = 10.dp,
                                    )
                                    WordwayText(
                                        text = "$activeDaysInWindow/${window.days} ngày",
                                        style = WordwayDesign.typography.labelNav,
                                        color = WordwayColors.InkSecondary,
                                    )
                                }
                                WordwayMascotView(
                                    pose = WordwayMascotPose.BOOK,
                                    height = 68.dp,
                                    animated = true,
                                    showShadow = false,
                                )
                            }
                        }
                    }

                    snapshot.weakestTopic?.takeIf { it.dueCards > 0 }?.let { weak ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(WordwayColors.SurfaceWarmActive)
                                    .border(1.5.dp, WordwayColors.BorderTonal, RoundedCornerShape(14.dp))
                                    .clickable(onClick = onOpenReview)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WordwayText(
                                text = "Cần ôn lại: ${weak.topicName} · ${weak.dueCards} thẻ",
                                style = WordwayDesign.typography.labelChip,
                                fontWeight = FontWeight.Bold,
                                color = WordwayColors.ActionOrangeInk,
                                modifier = Modifier.weight(1f),
                            )
                            WordwayIcon(
                                glyph = WordwayIconGlyph.FORWARD,
                                tint = WordwayColors.ActionOrangeInk,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    WordwayPrimaryButton(
                        text =
                            if (uiState.dueReviewCount > 0) {
                                "Ôn ngay · ${uiState.dueReviewCount} thẻ"
                            } else {
                                "Mở phiên ôn tập"
                            },
                        onClick = onOpenReview,
                        tone = WordwayButtonTone.TANGERINE,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WordwaySectionStarBadge()
                        WordwayText(
                            text = "Vừa học gần đây",
                            style = WordwayDesign.typography.titleLarge,
                        )
                    }
                    WordwayGhostButton(
                        text = "Xem tất cả",
                        icon = WordwayIconGlyph.FORWARD,
                        onClick = onOpenCollection,
                    )
                }
            }

            if (recentCards.isEmpty()) {
                item {
                    WordwayCard(
                        cornerRadius = 24.dp,
                        containerColor = WordwayColors.SurfaceElevated,
                        contentPadding = PaddingValues(20.dp),
                        showBottomLip = true,
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            WordwayMascotView(
                                pose = WordwayMascotPose.CAMERA,
                                height = 108.dp,
                                animated = true,
                                showShadow = true,
                                showSparkles = true,
                            )
                            WordwayText(
                                text = "Chụp vật đầu tiên quanh bạn nhé!",
                                style = WordwayDesign.typography.titleMedium,
                            )
                            WordwayText(
                                text =
                                    "Bé Cam sẽ nhận diện đồ vật, giải thích song ngữ " +
                                        "và lưu thành thẻ từ vựng kèm ảnh thật.",
                                style = WordwayDesign.typography.bodySmall,
                                color = WordwayColors.InkSecondary,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                            WordwayPrimaryButton(
                                text = "Mở camera hỏi ngay",
                                icon = WordwayIconGlyph.CAMERA,
                                onClick = onOpenCamera,
                                tone = WordwayButtonTone.BURNT_ORANGE,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            } else {
                item {
                    val rows = recentCards.chunked(3)
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        rows.forEach { rowCards ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                rowCards.forEach { card ->
                                    RecentCardGridTile(
                                        card = card,
                                        onClick = onOpenCollection,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                repeat(3 - rowCards.size) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            item {
                WordwayCard(cornerRadius = 20.dp, contentPadding = PaddingValues(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayText(
                            text = "Cột mốc cá nhân",
                            style = WordwayDesign.typography.titleLarge,
                        )
                        WordwayPillTag(
                            text = snapshot.cefrEstimate.rangeLabel,
                            background = WordwayColors.SurfaceTonal,
                            contentColor = WordwayColors.ActionOrangeInk,
                        )
                    }
                    WordwayText(
                        text = snapshot.cefrEstimate.disclaimerVi,
                        style = WordwayDesign.typography.bodySmall,
                        color = WordwayColors.InkSecondary,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        snapshot.milestones.forEach { m ->
                            val rowBg = if (m.unlocked) WordwayColors.ActionGreenSoft else WordwayColors.CanvasCream
                            val statusColor =
                                if (m.unlocked) WordwayColors.PamGoodInk else WordwayColors.InkSecondary
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(rowBg)
                                        .border(
                                            1.dp,
                                            if (m.unlocked) {
                                                WordwayColors.PamGoodInk.copy(
                                                    alpha = 0.2f,
                                                )
                                            } else {
                                                WordwayColors.BorderCrisp
                                            },
                                            RoundedCornerShape(12.dp),
                                        ).padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (m.unlocked) {
                                        WordwayIcon(
                                            glyph = WordwayIconGlyph.CHECK,
                                            tint = WordwayColors.PamGoodInk,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    } else {
                                        Box(
                                            modifier =
                                                Modifier
                                                    .size(14.dp)
                                                    .clip(CircleShape)
                                                    .border(1.8.dp, WordwayColors.BorderInteractive, CircleShape),
                                        )
                                    }
                                    WordwayText(
                                        text = m.titleVi,
                                        style = WordwayDesign.typography.bodyMedium,
                                        fontWeight = if (m.unlocked) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                WordwayText(
                                    text = "${m.currentValue}/${m.targetValue}",
                                    style = WordwayDesign.typography.labelChip,
                                    fontWeight = FontWeight.Bold,
                                    color = statusColor,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgressStatWell(
    value: String,
    label: String,
    accent: Color,
    modifier: Modifier = Modifier,
    badge: (@Composable () -> Unit)? = null,
) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier =
            modifier
                .clip(shape)
                .background(WordwayColors.SurfaceElevated)
                .border(1.5.dp, WordwayColors.BorderCrisp, shape)
                .padding(vertical = 10.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            WordwayText(
                text = value,
                style = WordwayDesign.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                color = accent,
            )
            badge?.invoke()
        }
        WordwayText(
            text = label,
            style = WordwayDesign.typography.labelNav,
            color = WordwayColors.InkSecondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun WeeklyBarsChart(
    cells: List<HeatmapCell>,
    animateIn: Boolean = true,
) {
    val dayLabels = listOf("T2", "T3", "T4", "T5", "T6", "T7", "CN")
    val counts =
        if (cells.size >= 7) {
            cells.takeLast(7).map { it.recallsCompleted + it.cardsSaved }
        } else {
            List(7 - cells.size) { 0 } + cells.map { it.recallsCompleted + it.cardsSaved }
        }
    val maxVal = (counts.maxOrNull() ?: 1).coerceAtLeast(1)

    Row(
        modifier = Modifier.fillMaxWidth().height(74.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
    ) {
        dayLabels.forEachIndexed { index, label ->
            val value = counts.getOrElse(index) { 0 }
            val targetFraction = if (value == 0) 0.22f else (0.34f + 0.66f * (value.toFloat() / maxVal.toFloat()))
            val animFraction by animateFloatAsState(
                targetValue = if (animateIn) targetFraction else 0.12f,
                animationSpec = tween(durationMillis = 480 + index * 55, easing = FastOutSlowInEasing),
                label = "bar$index",
            )
            val isSunday = index == 6
            val barColor =
                when {
                    value > 0 && isSunday -> WordwayColors.BrandTangerine
                    value > 0 -> WordwayColors.ActionGreenPrimary
                    isSunday -> WordwayColors.BlobPeach
                    else -> WordwayColors.BorderCrisp
                }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom,
            ) {
                Box(
                    modifier =
                        Modifier
                            .width(14.dp)
                            .height((48f * animFraction).dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(barColor),
                )
                Spacer(Modifier.height(5.dp))
                WordwayText(
                    text = label,
                    style = WordwayDesign.typography.labelNav,
                    color = if (isSunday) WordwayColors.ActionOrangeInk else WordwayColors.InkSecondary,
                )
            }
        }
    }
}

@Composable
private fun RecentCardGridTile(
    card: Card,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val masteryColor =
        when (card.mastery) {
            Mastery.MASTERED -> WordwayColors.ActionGreenPrimary
            Mastery.LEARNING -> WordwayColors.ActionOrangePrimary
            Mastery.NEW -> WordwayColors.InkTertiary
        }
    val shape = RoundedCornerShape(16.dp)
    Box(modifier = modifier.clickable(onClick = onClick)) {
        Box(
            modifier =
                Modifier
                    .matchParentSize()
                    .padding(top = 3.dp)
                    .clip(shape)
                    .background(WordwayColors.LipNeutral),
        )
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 3.dp)
                    .clip(shape)
                    .background(WordwayColors.SurfaceElevated)
                    .border(1.5.dp, WordwayColors.BorderCrisp, shape)
                    .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            WordwayPhotoVisual(
                photoUri = card.coverPhoto?.uri,
                label = card.term,
                modifier = Modifier.fillMaxWidth().height(68.dp),
                cornerRadius = 10.dp,
            )
            WordwayText(
                text = card.term,
                style = WordwayDesign.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(masteryColor))
                WordwayText(
                    text = card.sense ?: "Chưa có nghĩa",
                    style = WordwayDesign.typography.labelNav,
                    color = WordwayColors.InkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
