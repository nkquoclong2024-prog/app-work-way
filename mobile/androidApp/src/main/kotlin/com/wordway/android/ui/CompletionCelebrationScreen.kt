package com.wordway.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordway.android.platform.WordwayAndroidHaptics
import com.wordway.shared.core.LearningSessionSummary
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal fun formatCelebrationDurationMmSs(elapsedSeconds: Int): String {
    val safe = elapsedSeconds.coerceAtLeast(0)
    val minutes = safe / 60
    val seconds = safe % 60
    return "$minutes:${seconds.toString().padStart(2, '0')}"
}

/**
 * Duolingo-inspired completion celebration stage (docs/design/references/duolingo/language-lesson/16.png):
 * Bé Cam CELEBRATE + animated fireworks + 3 colored-cap stat cards (XP / Thời gian / Chính xác)
 * + 2-3s fanfare audio + full-width 3D "Tiếp tục" button.
 */
@Composable
fun CompletionCelebrationScreen(
    summary: LearningSessionSummary,
    hapticsEnabled: Boolean,
    onPlayFanfare: () -> Unit,
    onContinue: () -> Unit,
    modifier: Modifier = Modifier,
    primaryButtonText: String = "Tiếp tục",
    secondaryButtonText: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    val view = LocalView.current
    var fireworkNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(summary) {
        fireworkNonce += 1
        onPlayFanfare()
        WordwayAndroidHaptics.performSuccess(view, hapticsEnabled)
    }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(WordwayColors.CanvasCream),
    ) {
        WordwaySceneryBackdrop(
            showCornerBlobs = true,
            showSparkles = true,
            showMeadowHills = false,
        )

        Column(
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Spacer(Modifier.height(10.dp))

                // Celebratory fireworks rays + Bé Cam CELEBRATE
                Box(
                    modifier = Modifier.size(width = 240.dp, height = 188.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CelebrationFireworkRays(modifier = Modifier.fillMaxSize())
                    WordwayMascotView(
                        pose = WordwayMascotPose.CELEBRATE,
                        height = 152.dp,
                        animated = true,
                        showShadow = true,
                        showSparkles = true,
                    )
                }

                WordwayText(
                    text = summary.headlineVi,
                    style = WordwayDesign.typography.headlineLarge.copy(fontSize = 27.sp),
                    color = WordwayColors.ActionOrangePrimary,
                    textAlign = TextAlign.Center,
                )

                WordwayText(
                    text = summary.subtitleVi,
                    style = WordwayDesign.typography.bodyMedium,
                    color = WordwayColors.InkSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )

                if (summary.streakDays > 0) {
                    WordwayPillTag(
                        text = "Chuỗi ${summary.streakDays} ngày học",
                        icon = WordwayIconGlyph.STAR,
                        background = WordwayColors.SunGoldSoft,
                        contentColor = WordwayColors.InkWarmBrown,
                        borderColor = WordwayColors.SunGold,
                    )
                }

                Spacer(Modifier.height(4.dp))

                // 3 colored-cap stat cards (XP / Thời gian / Chính xác) with tabular numerals
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CelebrationStatCard(
                        capLabel = "XP",
                        valueText = "+${summary.xpEarned}",
                        capColor = WordwayColors.BrandTangerine,
                        capInk = WordwayColors.InkPrimary,
                        valueInk = WordwayColors.ActionOrangePrimary,
                        icon = WordwayIconGlyph.STAR,
                        modifier = Modifier.weight(1f),
                    )
                    CelebrationStatCard(
                        capLabel = "Thời gian",
                        valueText = formatCelebrationDurationMmSs(summary.elapsedSeconds),
                        capColor = WordwayColors.AccentBlueInk,
                        capInk = WordwayColors.InkOnDark,
                        valueInk = WordwayColors.AccentBlueInk,
                        icon = WordwayIconGlyph.SPARKLE,
                        modifier = Modifier.weight(1f),
                    )
                    CelebrationStatCard(
                        capLabel = "Chính xác",
                        valueText = "${summary.accuracyPercent}%",
                        capColor = WordwayColors.ActionGreenPrimary,
                        capInk = WordwayColors.InkOnDark,
                        valueInk = WordwayColors.ActionGreenPrimary,
                        icon = WordwayIconGlyph.CHECK,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(WordwayColors.CanvasCream)
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WordwayPrimaryButton(
                    text = primaryButtonText,
                    icon = WordwayIconGlyph.FORWARD,
                    tone = WordwayButtonTone.SUCCESS,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onContinue,
                )
                if (!secondaryButtonText.isNullOrBlank() && onSecondaryAction != null) {
                    WordwaySecondaryButton(
                        text = secondaryButtonText,
                        compact = true,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onSecondaryAction,
                    )
                }
            }
        }

        WordwayCelebrationBurst(triggerKey = fireworkNonce)
    }
}

@Composable
private fun CelebrationStatCard(
    capLabel: String,
    valueText: String,
    capColor: Color,
    capInk: Color,
    valueInk: Color,
    icon: WordwayIconGlyph,
    modifier: Modifier = Modifier,
) {
    val outerShape = RoundedCornerShape(18.dp)
    val innerShape = RoundedCornerShape(14.dp)
    Column(
        modifier =
            modifier
                .clip(outerShape)
                .background(capColor)
                .border(2.dp, capColor, outerShape)
                .padding(3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        WordwayText(
            text = capLabel,
            style = WordwayDesign.typography.labelChip,
            fontWeight = FontWeight.ExtraBold,
            color = capInk,
            maxLines = 1,
            modifier = Modifier.padding(vertical = 4.dp),
        )
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(innerShape)
                    .background(WordwayColors.SurfaceElevated)
                    .padding(vertical = 14.dp, horizontal = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayIcon(
                glyph = icon,
                tint = valueInk,
                filled = true,
                modifier = Modifier.size(16.dp),
            )
            WordwayText(
                text = valueText,
                style =
                    WordwayDesign.typography.titleLarge.copy(
                        fontFeatureSettings = "tnum",
                        fontWeight = FontWeight.ExtraBold,
                    ),
                color = valueInk,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun CelebrationFireworkRays(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.48f
        val innerR = minOf(size.width, size.height) * 0.34f
        val outerR = minOf(size.width, size.height) * 0.46f
        val colors =
            listOf(
                WordwayColors.SunGold,
                WordwayColors.BrandTangerine,
                WordwayColors.ActionGreenPrimary,
                WordwayColors.AccentBlueInk,
            )
        val rayCount = 12
        for (i in 0 until rayCount) {
            val angle = (2.0 * PI * i / rayCount) - PI / 2.0
            val start = Offset(cx + (cos(angle) * innerR).toFloat(), cy + (sin(angle) * innerR).toFloat())
            val end = Offset(cx + (cos(angle) * outerR).toFloat(), cy + (sin(angle) * outerR).toFloat())
            drawLine(
                color = colors[i % colors.size].copy(alpha = 0.72f),
                start = start,
                end = end,
                strokeWidth = 3.2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}
