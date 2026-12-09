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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayDisplayLabels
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
    core: WordwayCore,
    onOpenReview: () -> Unit,
    onOpenCollection: () -> Unit,
    onOpenCamera: () -> Unit,
    onOpenCard: (String) -> Unit = { onOpenCollection() },
) {
    val learnerState by core.learner.state.collectAsState()
    val cardsState by core.cards.state.collectAsState()
    var window by remember { mutableStateOf(ProgressWindow.DAYS_7) }

    val snapshot =
        remember(
            cardsState.activeTrackId,
            cardsState.revision,
            learnerState.streakCount,
            learnerState.learner.totalXp,
            learnerState.learner.dailyGoalMinutes,
            learnerState.activeTrack?.level,
        ) {
            core.cards.progressSnapshot()
        }
    val recentCards =
        remember(cardsState.activeTrackId, cardsState.revision) {
            core.cards.collection(CollectionFilter()).take(6)
        }

    val windowMetric =
        remember(snapshot, window) {
            snapshot.retentionForWindow(window.days)
                ?: core.cards.progressRetentionForWindow(window.days)
        }
    val retentionPercent = windowMetric.retentionPercent
    val activeDaysInWindow = windowMetric.activeLearningDays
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
            showSparkles = false,
            showMeadowHills = false,
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            WordwayWordmark(
                                fontSize = 27.sp,
                                showOrangeEmblem = true,
                                showRays = false,
                            )
                            val trackLabel =
                                learnerState.activeTrack?.let {
                                    "${WordwayDisplayLabels.targetLanguageNameVi(
                                        it.targetLanguage,
                                    )} · Trình độ ${WordwayDisplayLabels.levelCode(it.targetLanguage, it.level)}"
                                } ?: "Chưa chọn ngôn ngữ học"
                            WordwayText(
                                text = trackLabel,
                                style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                                color = WordwayColors.InkSecondary,
                            )
                        }
                    }

                    // Duolingo-inspired top status strip: Track badge | Streak flame + count | Daily Goal progress
                    val trackShortCode =
                        learnerState.activeTrack?.let {
                            WordwayDisplayLabels.trackBadge(it.targetLanguage, it.level)
                        } ?: "EN · A1"
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WordwayPillTag(
                            text = trackShortCode,
                            icon = WordwayIconGlyph.GLOBE,
                            background = WordwayColors.SurfaceElevated,
                            contentColor = WordwayColors.InkPrimary,
                            borderColor = WordwayColors.BorderCrisp,
                            tabularNums = true,
                        )
                        val hasActiveStreak = snapshot.streak.currentCount > 0
                        val streakShape = RoundedCornerShape(999.dp)
                        Row(
                            modifier =
                                Modifier
                                    .heightIn(min = 28.dp)
                                    .clip(streakShape)
                                    .background(
                                        if (hasActiveStreak) {
                                            WordwayColors.HeroPeachBg
                                        } else {
                                            WordwayColors.SurfaceElevated
                                        },
                                    ).border(
                                        width = 1.5.dp,
                                        color =
                                            if (hasActiveStreak) {
                                                WordwayColors.BorderTonal
                                            } else {
                                                WordwayColors.BorderCrisp
                                            },
                                        shape = streakShape,
                                    ).padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            WordwayFlameIcon(
                                active = hasActiveStreak,
                                modifier = Modifier.size(16.dp),
                            )
                            WordwayText(
                                text = "${snapshot.streak.currentCount} ngày",
                                style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                                color =
                                    if (hasActiveStreak) {
                                        WordwayColors.ActionOrangeInk
                                    } else {
                                        WordwayColors.InkSecondary
                                    },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        WordwayPillTag(
                            text = "${snapshot.todayRecallsCount}/${snapshot.dailyGoal.targetRecallsPerDay} mục tiêu",
                            icon = if (snapshot.dailyGoalMet) WordwayIconGlyph.CHECK else WordwayIconGlyph.STAR,
                            background =
                                if (snapshot.dailyGoalMet) {
                                    WordwayColors.ActionGreenSoft
                                } else {
                                    WordwayColors.SunGoldSoft
                                },
                            contentColor =
                                if (snapshot.dailyGoalMet) {
                                    WordwayColors.PamGoodInk
                                } else {
                                    WordwayColors.InkWarmBrown
                                },
                            borderColor =
                                if (snapshot.dailyGoalMet) {
                                    WordwayColors.ActionGreenPrimary.copy(alpha = 0.3f)
                                } else {
                                    WordwayColors.SunGold.copy(alpha = 0.55f)
                                },
                            tabularNums = true,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
            }

            // Warm-peach hero progress card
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

                    // Clean unified 3-stat strip (avoids nested bordered boxes inside the hero card)
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(WordwayColors.SurfaceElevated)
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProgressStatWell(
                            value = snapshot.savedCardsTotal.toString(),
                            label = "Từ đã lưu",
                            accent = WordwayColors.InkPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier =
                                Modifier
                                    .width(1.dp)
                                    .height(34.dp)
                                    .background(WordwayColors.BorderCrisp),
                        )
                        ProgressStatWell(
                            value = snapshot.masteredCardsCount.toString(),
                            label = "Đã nhớ",
                            accent = WordwayColors.ActionGreenPrimary,
                            badge = {
                                Box(
                                    modifier =
                                        Modifier
                                            .size(18.dp)
                                            .clip(CircleShape)
                                            .background(WordwayColors.BrandGreen),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WordwayIcon(
                                        glyph = WordwayIconGlyph.CHECK,
                                        tint = WordwayColors.InkOnDark,
                                        modifier = Modifier.size(11.dp),
                                        strokeWidth = 2.6.dp,
                                    )
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier =
                                Modifier
                                    .width(1.dp)
                                    .height(34.dp)
                                    .background(WordwayColors.BorderCrisp),
                        )
                        ProgressStatWell(
                            value = (snapshot.learningCardsCount + snapshot.newCardsCount).toString(),
                            label = "Đang học",
                            accent = WordwayColors.ActionOrangePrimary,
                            badge = { WordwaySproutBadge(modifier = Modifier.size(18.dp)) },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    // Split Weekly Chart + Retention %
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(WordwayColors.SurfaceElevated)
                                .padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1.15f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            WordwayText(
                                text = "Hoạt động 7 ngày qua",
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
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            WordwayText(
                                text = "Nhớ sau ${window.labelVi}",
                                style = WordwayDesign.typography.labelNav,
                                color = WordwayColors.InkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                WordwayText(
                                    text = "$animatedRetention%",
                                    style =
                                        WordwayDesign.typography.headlineSmall.copy(
                                            fontSize = 24.sp,
                                            fontFeatureSettings = "tnum",
                                        ),
                                    fontWeight = FontWeight.ExtraBold,
                                    color = WordwayColors.InkPrimary,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f),
                                )
                                Box(
                                    modifier = Modifier.size(46.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WordwayMascotView(
                                        pose = WordwayMascotPose.BOOK,
                                        height = 46.dp,
                                        animated = true,
                                        showShadow = false,
                                    )
                                }
                            }
                            WordwayProgressBar(
                                progress = animatedRetention / 100f,
                                fillColor = WordwayColors.ActionGreenPrimary,
                                height = 10.dp,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            WordwayText(
                                text = "$activeDaysInWindow/${window.days} ngày",
                                style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                                color = WordwayColors.InkSecondary,
                                maxLines = 1,
                            )
                        }
                    }

                    snapshot.weakestTopic?.takeIf { it.dueCards > 0 }?.let { weak ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 44.dp)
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
                            if (cardsState.dueReviewCount > 0) {
                                "Ôn ngay · ${cardsState.dueReviewCount} thẻ"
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
                                showSparkles = false,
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
                                        onClick = { onOpenCard(card.id) },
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
                val xp = snapshot.xpProgress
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
                            text = "Cấp ${xp.level}",
                            icon = WordwayIconGlyph.STAR,
                            background = WordwayColors.SunGoldSoft,
                            contentColor = WordwayColors.InkWarmBrown,
                            borderColor = WordwayColors.SunGold,
                            tabularNums = true,
                        )
                    }

                    // Glossy persisted XP Level card (Cấp L · X/Y XP, independent from Track.level)
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(WordwayColors.HeroPeachBg)
                                .border(1.5.dp, WordwayColors.BorderTonal, RoundedCornerShape(16.dp))
                                .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WordwayText(
                                text = "Tiến độ XP",
                                style = WordwayDesign.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = WordwayColors.InkPrimary,
                            )
                            WordwayText(
                                text = "${xp.xpIntoCurrentLevel}/${xp.xpRequiredForNextLevel} XP",
                                style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.Bold,
                                color = WordwayColors.ActionOrangeInk,
                            )
                        }
                        WordwayProgressBar(
                            progress = xp.progressFraction,
                            fillColor = WordwayColors.BrandTangerine,
                            height = 12.dp,
                        )
                        val xpTargetLang = learnerState.activeTrack?.targetLanguage ?: TargetLanguage.EN
                        val xpTargetLevelLabel = WordwayDisplayLabels.levelCode(xpTargetLang, snapshot.targetLevel)
                        WordwayText(
                            text = "Tổng ${xp.totalXp} XP · Trình độ mục tiêu $xpTargetLevelLabel",
                            style = WordwayDesign.typography.labelNav.copy(fontFeatureSettings = "tnum"),
                            color = WordwayColors.InkSecondary,
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                        snapshot.milestones.forEachIndexed { idx, m ->
                            val statusColor =
                                if (m.unlocked) WordwayColors.PamGoodInk else WordwayColors.ActionOrangeInk
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        if (m.unlocked) {
                                            Box(
                                                modifier =
                                                    Modifier
                                                        .size(20.dp)
                                                        .clip(CircleShape)
                                                        .background(WordwayColors.ActionGreenPrimary),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                WordwayIcon(
                                                    glyph = WordwayIconGlyph.CHECK,
                                                    tint = WordwayColors.InkOnDark,
                                                    modifier = Modifier.size(12.dp),
                                                    strokeWidth = 2.6.dp,
                                                )
                                            }
                                        } else {
                                            Box(
                                                modifier =
                                                    Modifier
                                                        .size(20.dp)
                                                        .clip(CircleShape)
                                                        .background(WordwayColors.SurfaceTonal)
                                                        .border(1.5.dp, WordwayColors.BorderTonal, CircleShape),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                WordwayIcon(
                                                    glyph = WordwayIconGlyph.STAR,
                                                    tint = WordwayColors.ActionOrangePrimary,
                                                    modifier = Modifier.size(11.dp),
                                                )
                                            }
                                        }
                                        WordwayText(
                                            text = m.titleVi,
                                            style = WordwayDesign.typography.bodyMedium,
                                            fontWeight = if (m.unlocked) FontWeight.Bold else FontWeight.SemiBold,
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    WordwayText(
                                        text = "${m.currentValue}/${m.targetValue}",
                                        style = WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum"),
                                        fontWeight = FontWeight.Bold,
                                        color = statusColor,
                                    )
                                }
                                WordwayProgressBar(
                                    progress = m.progressFraction,
                                    fillColor =
                                        if (m.unlocked) {
                                            WordwayColors.ActionGreenPrimary
                                        } else {
                                            WordwayColors.BrandTangerine
                                        },
                                    height = 10.dp,
                                )
                            }
                            if (idx < snapshot.milestones.lastIndex) {
                                WordwayDivider()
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
    Column(
        modifier = modifier.padding(horizontal = 6.dp),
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
    val last7Cells = cells.takeLast(7)
    val fallbackLabels = listOf("T2", "T3", "T4", "T5", "T6", "T7", "CN")
    val entries =
        if (last7Cells.size == 7) {
            last7Cells.mapIndexed { idx, cell ->
                val label =
                    WordwayDisplayLabels
                        .weekdayLabelVi(cell.localDay)
                        .ifEmpty { fallbackLabels[idx] }
                label to (cell.recallsCompleted + cell.cardsSaved)
            }
        } else {
            val padCount = 7 - last7Cells.size
            val padded = List(padCount) { i -> fallbackLabels[i] to 0 }
            val actual =
                last7Cells.mapIndexed { idx, cell ->
                    val label =
                        WordwayDisplayLabels
                            .weekdayLabelVi(cell.localDay)
                            .ifEmpty { fallbackLabels[(padCount + idx).coerceAtMost(6)] }
                    label to (cell.recallsCompleted + cell.cardsSaved)
                }
            padded + actual
        }
    val maxVal = (entries.maxOfOrNull { it.second } ?: 1).coerceAtLeast(1)

    Row(
        modifier = Modifier.fillMaxWidth().height(74.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
    ) {
        entries.forEachIndexed { index, (label, value) ->
            val targetFraction = if (value == 0) 0.16f else (0.32f + 0.68f * (value.toFloat() / maxVal.toFloat()))
            val animFraction by animateFloatAsState(
                targetValue = if (animateIn) targetFraction else 0.12f,
                animationSpec = tween(durationMillis = 480 + index * 55, easing = FastOutSlowInEasing),
                label = "bar$index",
            )
            val isToday = index == entries.lastIndex
            val barColor =
                when {
                    value > 0 && isToday -> WordwayColors.BrandTangerine
                    value > 0 -> WordwayColors.ActionGreenPrimary
                    isToday -> WordwayColors.BlobPeach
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
                    color = if (isToday) WordwayColors.ActionOrangeInk else WordwayColors.InkSecondary,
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
