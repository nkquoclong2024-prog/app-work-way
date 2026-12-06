package com.wordway.android.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wordway.android.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class WordwayMascotPose {
    CARDS,
    HEADPHONES,
    MIC,
    CAMERA,
    BOOK,
    ARCADE,
    CELEBRATE,
    FRIENDS,
    EXPLORE,
    THINKING,
    WAVE_BYE,
}

@Composable
fun WordwayMascotView(
    pose: WordwayMascotPose,
    modifier: Modifier = Modifier,
    height: Dp = 156.dp,
    animated: Boolean = true,
    showShadow: Boolean = true,
    showSparkles: Boolean = false,
) {
    val resId =
        when (pose) {
            WordwayMascotPose.CARDS -> R.drawable.mascot_cards
            WordwayMascotPose.HEADPHONES -> R.drawable.mascot_headphones
            WordwayMascotPose.MIC -> R.drawable.mascot_mic
            WordwayMascotPose.CAMERA -> R.drawable.mascot_camera
            WordwayMascotPose.BOOK -> R.drawable.mascot_book
            WordwayMascotPose.ARCADE -> R.drawable.mascot_arcade
            WordwayMascotPose.CELEBRATE -> R.drawable.mascot_celebrate
            WordwayMascotPose.FRIENDS -> R.drawable.mascot_friends
            WordwayMascotPose.EXPLORE -> R.drawable.mascot_explore
            WordwayMascotPose.THINKING -> R.drawable.mascot_thinking
            WordwayMascotPose.WAVE_BYE -> R.drawable.mascot_wave_bye
        }

    val infinite = rememberInfiniteTransition(label = "mascotLife")
    val bobY by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 0f,
        animationSpec =
            infiniteRepeatable(
                animation =
                    keyframes {
                        durationMillis = 3000
                        0f at 0 using FastOutSlowInEasing
                        (if (animated) -8f else 0f) at 1500 using FastOutSlowInEasing
                        0f at 3000
                    },
            ),
        label = "mascotBob",
    )
    val swayDeg by infinite.animateFloat(
        initialValue = if (animated) -1.6f else 0f,
        targetValue = if (animated) -1.6f else 0f,
        animationSpec =
            infiniteRepeatable(
                animation =
                    keyframes {
                        durationMillis = 4400
                        (if (animated) -1.6f else 0f) at 0 using FastOutSlowInEasing
                        (if (animated) 1.6f else 0f) at 2200 using FastOutSlowInEasing
                        (if (animated) -1.6f else 0f) at 4400
                    },
            ),
        label = "mascotSway",
    )
    val sparklePulse by infinite.animateFloat(
        initialValue = 0.72f,
        targetValue = 0.72f,
        animationSpec =
            infiniteRepeatable(
                animation =
                    keyframes {
                        durationMillis = 2400
                        0.72f at 0 using FastOutSlowInEasing
                        1.08f at 1200 using FastOutSlowInEasing
                        0.72f at 2400
                    },
            ),
        label = "mascotSparkle",
    )

    val shadowScale = 1f + (bobY / 42f) // shrinks slightly as Bé Cam rises

    Box(modifier = modifier, contentAlignment = Alignment.BottomCenter) {
        if (showShadow) {
            Box(
                modifier =
                    Modifier
                        .padding(bottom = 2.dp)
                        .size(width = height * 0.92f, height = 16.dp)
                        .scale(shadowScale)
                        .clip(CircleShape)
                        .background(WordwayColors.SunGold.copy(alpha = 0.24f)),
            )
        }
        if (showSparkles) {
            Canvas(
                modifier =
                    Modifier
                        .size(width = height * 1.45f, height = height * 1.05f)
                        .align(Alignment.Center),
            ) {
                drawFourPointStar(
                    center = Offset(size.width * 0.10f, size.height * 0.24f),
                    radius = 8.dp.toPx() * sparklePulse,
                    color = WordwayColors.SunGold,
                )
                drawFourPointStar(
                    center = Offset(size.width * 0.90f, size.height * 0.20f),
                    radius = 6.5.dp.toPx() * (1.8f - sparklePulse),
                    color = WordwayColors.BrandTangerine,
                )
                drawFourPointStar(
                    center = Offset(size.width * 0.86f, size.height * 0.78f),
                    radius = 5.5.dp.toPx() * sparklePulse,
                    color = WordwayColors.BrandGreen,
                )
            }
        }
        Image(
            painter = painterResource(id = resId),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier =
                Modifier
                    .padding(bottom = if (showShadow) 10.dp else 0.dp)
                    .height(height)
                    .offset(y = bobY.dp)
                    .rotate(swayDeg),
        )
    }
}

/**
 * Storybook pastel scenery backdrop inspired by Figma `Trang trí nền` & `Phong cảnh đồi xanh`:
 * organic pastel sage/butter blobs, twinkling 4-point flowers, and optional rolling meadow hills + sprouts.
 */
@Composable
fun WordwaySceneryBackdrop(
    modifier: Modifier = Modifier,
    showMeadowHills: Boolean = false,
    showCornerBlobs: Boolean = true,
    showSparkles: Boolean = true,
) {
    val infinite = rememberInfiniteTransition(label = "sceneryAmbient")
    val twinkle by infinite.animateFloat(
        initialValue = 0.65f,
        targetValue = 0.65f,
        animationSpec =
            infiniteRepeatable(
                animation =
                    keyframes {
                        durationMillis = 3800
                        0.65f at 0 using FastOutSlowInEasing
                        1.0f at 1900 using FastOutSlowInEasing
                        0.65f at 3800
                    },
            ),
        label = "starTwinkle",
    )
    val sproutSway by infinite.animateFloat(
        initialValue = -3f,
        targetValue = -3f,
        animationSpec =
            infiniteRepeatable(
                animation =
                    keyframes {
                        durationMillis = 4800
                        -3f at 0 using FastOutSlowInEasing
                        3f at 2400 using FastOutSlowInEasing
                        -3f at 4800
                    },
            ),
        label = "sproutSway",
    )

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height

        if (showCornerBlobs) {
            // Top-left sunlit butter cloud blob
            val tlBlob =
                Path().apply {
                    moveTo(0f, 0f)
                    lineTo(w * 0.34f, 0f)
                    cubicTo(w * 0.32f, h * 0.08f, w * 0.16f, h * 0.11f, 0f, h * 0.13f)
                    close()
                }
            drawPath(tlBlob, color = WordwayColors.BlobButter.copy(alpha = 0.85f))

            // Top-right soft sage-leaf blob
            val trBlob =
                Path().apply {
                    moveTo(w * 0.72f, 0f)
                    lineTo(w, 0f)
                    lineTo(w, h * 0.11f)
                    cubicTo(w * 0.84f, h * 0.09f, w * 0.78f, h * 0.04f, w * 0.72f, 0f)
                    close()
                }
            drawPath(trBlob, color = WordwayColors.BlobSage.copy(alpha = 0.65f))

            // Mid-right gentle butter-peach peek
            drawOval(
                color = WordwayColors.BlobPeach.copy(alpha = 0.45f),
                topLeft = Offset(w * 0.86f, h * 0.34f),
                size = Size(w * 0.24f, h * 0.10f),
            )

            // Mid-left soft sage pebble
            drawOval(
                color = WordwayColors.BlobSage.copy(alpha = 0.45f),
                topLeft = Offset(-w * 0.10f, h * 0.50f),
                size = Size(w * 0.20f, h * 0.09f),
            )
        }

        if (showSparkles) {
            drawFourPointStar(
                center = Offset(w * 0.10f, h * 0.15f),
                radius = 9.dp.toPx() * twinkle,
                color = WordwayColors.SunGold.copy(alpha = 0.75f),
            )
            drawFourPointStar(
                center = Offset(w * 0.89f, h * 0.58f),
                radius = 8.dp.toPx() * (1.65f - twinkle),
                color = WordwayColors.SunGold.copy(alpha = 0.72f),
            )
            drawFourPointStar(
                center = Offset(w * 0.08f, h * 0.62f),
                radius = 7.dp.toPx() * twinkle,
                color = WordwayColors.SunGold.copy(alpha = 0.65f),
            )
        }

        if (showMeadowHills) {
            val hillTop = h * 0.83f
            // Back golden-cream sunny dune (right)
            val backDune =
                Path().apply {
                    moveTo(w * 0.42f, h)
                    quadraticTo(w * 0.72f, hillTop - 22.dp.toPx(), w, hillTop - 6.dp.toPx())
                    lineTo(w, h)
                    close()
                }
            drawPath(backDune, color = WordwayColors.BlobButter)

            // Mid soft lime meadow hill spanning width
            val midHill =
                Path().apply {
                    moveTo(0f, hillTop + 18.dp.toPx())
                    cubicTo(
                        w * 0.28f,
                        hillTop - 16.dp.toPx(),
                        w * 0.68f,
                        hillTop + 4.dp.toPx(),
                        w,
                        hillTop + 10.dp.toPx(),
                    )
                    lineTo(w, h)
                    lineTo(0f, h)
                    close()
                }
            drawPath(midHill, color = WordwayColors.MeadowLight)

            // Foreground rich meadow swell (left + right)
            val leftSwell =
                Path().apply {
                    moveTo(0f, hillTop + 34.dp.toPx())
                    quadraticTo(w * 0.24f, hillTop + 14.dp.toPx(), w * 0.48f, h)
                    lineTo(0f, h)
                    close()
                }
            drawPath(leftSwell, color = WordwayColors.MeadowMid.copy(alpha = 0.85f))

            val rightSwell =
                Path().apply {
                    moveTo(w * 0.52f, h)
                    quadraticTo(w * 0.78f, hillTop + 12.dp.toPx(), w, hillTop + 26.dp.toPx())
                    lineTo(w, h)
                    close()
                }
            drawPath(rightSwell, color = WordwayColors.MeadowDeep.copy(alpha = 0.72f))

            // Left cluster of sprouting leaves
            drawSproutCluster(
                base = Offset(w * 0.13f, hillTop + 26.dp.toPx()),
                scale = 1.15f,
                swayPx = sproutSway,
            )
            // Right little two-leaf seedling
            drawSproutCluster(
                base = Offset(w * 0.84f, hillTop + 20.dp.toPx()),
                scale = 0.9f,
                swayPx = -sproutSway,
            )
        }
    }
}

private fun DrawScope.drawFourPointStar(
    center: Offset,
    radius: Float,
    color: Color,
) {
    val inner = radius * 0.36f
    val path =
        Path().apply {
            moveTo(center.x, center.y - radius)
            quadraticTo(center.x + inner, center.y - inner, center.x + radius, center.y)
            quadraticTo(center.x + inner, center.y + inner, center.x, center.y + radius)
            quadraticTo(center.x - inner, center.y + inner, center.x - radius, center.y)
            quadraticTo(center.x - inner, center.y - inner, center.x, center.y - radius)
            close()
        }
    drawPath(path, color = color)
}

private fun DrawScope.drawSproutCluster(
    base: Offset,
    scale: Float,
    swayPx: Float,
) {
    val stemH = 22.dp.toPx() * scale
    val leafW = 14.dp.toPx() * scale
    val leafH = 9.dp.toPx() * scale
    val tip = Offset(base.x + swayPx, base.y - stemH)

    drawLine(
        color = WordwayColors.MeadowDeep,
        start = base,
        end = tip,
        strokeWidth = 2.6.dp.toPx() * scale,
        cap = StrokeCap.Round,
    )
    // Left leaf
    val leftLeaf =
        Path().apply {
            moveTo(tip.x, tip.y)
            quadraticTo(tip.x - leafW * 0.7f, tip.y - leafH, tip.x - leafW, tip.y - leafH * 0.25f)
            quadraticTo(tip.x - leafW * 0.45f, tip.y + leafH * 0.45f, tip.x, tip.y)
            close()
        }
    drawPath(leftLeaf, color = WordwayColors.BrandGreen)

    // Right leaf
    val rightLeaf =
        Path().apply {
            moveTo(tip.x, tip.y)
            quadraticTo(tip.x + leafW * 0.7f, tip.y - leafH * 1.1f, tip.x + leafW, tip.y - leafH * 0.35f)
            quadraticTo(tip.x + leafW * 0.45f, tip.y + leafH * 0.4f, tip.x, tip.y)
            close()
        }
    drawPath(rightLeaf, color = WordwayColors.MeadowMid)
}

/**
 * Full-screen Figma-inspired `Play • Learn • Grow` loading & splash experience with Bé Cam mascot,
 * rolling meadow hills, sunny hand-drawn underline, and glossy tangerine candy progress bar.
 */
@Composable
fun WordwayLoadingScreen(
    pose: WordwayMascotPose,
    subtitle: String = "Play • Learn • Grow",
    statusText: String = "Đang chuẩn bị...",
    durationMs: Int = 920,
    allowTapSkip: Boolean = true,
    showFloatingLetters: Boolean = false,
    showViewfinderBrackets: Boolean = false,
    onFinished: () -> Unit,
) {
    val progressAnim = remember { Animatable(0.08f) }
    LaunchedEffect(pose, durationMs) {
        progressAnim.snapTo(0.08f)
        progressAnim.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
        )
        onFinished()
    }

    val infinite = rememberInfiniteTransition(label = "loadingFloat")
    val tileBob by infinite.animateFloat(
        initialValue = -6f,
        targetValue = -6f,
        animationSpec =
            infiniteRepeatable(
                animation =
                    keyframes {
                        durationMillis = 2800
                        -6f at 0 using FastOutSlowInEasing
                        6f at 1400 using FastOutSlowInEasing
                        -6f at 2800
                    },
            ),
        label = "letterBob",
    )

    val pct = (progressAnim.value * 100f).toInt().coerceIn(0, 100)

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(WordwayColors.SunlitCream)
                .then(
                    if (allowTapSkip) {
                        Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onFinished,
                        )
                    } else {
                        Modifier
                    },
                ),
    ) {
        WordwaySceneryBackdrop(
            showMeadowHills = true,
            showCornerBlobs = true,
            showSparkles = true,
        )

        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 28.dp, vertical = 52.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Spacer(Modifier.weight(0.6f))

            WordwayWordmark(
                fontSize = 40.sp,
                showRays = true,
            )
            Spacer(Modifier.height(8.dp))
            WordwayText(
                text = subtitle,
                style = WordwayDesign.typography.titleMedium,
                color = WordwayColors.InkWarmBrown,
                textAlign = TextAlign.Center,
            )
            // Hand-drawn sunny curved underline from Figma Loading screens
            Canvas(modifier = Modifier.width(176.dp).height(14.dp)) {
                val p =
                    Path().apply {
                        moveTo(4.dp.toPx(), size.height * 0.78f)
                        quadraticTo(
                            size.width * 0.5f,
                            size.height * 0.05f,
                            size.width - 4.dp.toPx(),
                            size.height * 0.72f,
                        )
                    }
                drawPath(
                    path = p,
                    color = WordwayColors.SunGold.copy(alpha = 0.75f),
                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
                )
            }

            Spacer(Modifier.height(28.dp))

            // Center animated Bé Cam stage with optional floating A/B tiles or viewfinder brackets
            Box(
                modifier = Modifier.fillMaxWidth().height(220.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (showViewfinderBrackets) {
                    Canvas(modifier = Modifier.size(width = 256.dp, height = 200.dp)) {
                        val arm = 28.dp.toPx()
                        val st = 4.5.dp.toPx()
                        val c = WordwayColors.SunGold.copy(alpha = 0.55f)
                        drawLine(c, Offset(0f, 0f), Offset(arm, 0f), st, StrokeCap.Round)
                        drawLine(c, Offset(0f, 0f), Offset(0f, arm), st, StrokeCap.Round)
                        drawLine(c, Offset(size.width - arm, 0f), Offset(size.width, 0f), st, StrokeCap.Round)
                        drawLine(c, Offset(size.width, 0f), Offset(size.width, arm), st, StrokeCap.Round)
                        drawLine(c, Offset(0f, size.height), Offset(arm, size.height), st, StrokeCap.Round)
                        drawLine(c, Offset(0f, size.height - arm), Offset(0f, size.height), st, StrokeCap.Round)
                        drawLine(
                            c,
                            Offset(size.width - arm, size.height),
                            Offset(size.width, size.height),
                            st,
                            StrokeCap.Round,
                        )
                        drawLine(
                            c,
                            Offset(size.width, size.height - arm),
                            Offset(size.width, size.height),
                            st,
                            StrokeCap.Round,
                        )
                    }
                }

                if (showFloatingLetters) {
                    FloatingLetterTile(
                        letter = "A",
                        inkColor = WordwayColors.ActionOrangePrimary,
                        modifier =
                            Modifier
                                .align(Alignment.TopStart)
                                .padding(start = 18.dp, top = 14.dp)
                                .offset(y = tileBob.dp)
                                .rotate(-12f),
                    )
                    FloatingLetterTile(
                        letter = "B",
                        inkColor = WordwayColors.ActionGreenPrimary,
                        modifier =
                            Modifier
                                .align(Alignment.CenterEnd)
                                .padding(end = 14.dp, top = 26.dp)
                                .offset(y = (-tileBob).dp)
                                .rotate(11f),
                    )
                }

                WordwayMascotView(
                    pose = pose,
                    height = if (pose == WordwayMascotPose.CARDS) 168.dp else 188.dp,
                    animated = true,
                    showShadow = true,
                    showSparkles = false,
                )
            }

            Spacer(Modifier.height(26.dp))

            WordwayText(
                text = statusText,
                style = WordwayDesign.typography.titleMedium,
                color = WordwayColors.InkWarmBrown,
            )
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                WordwayProgressBar(
                    progress = progressAnim.value,
                    fillColor = WordwayColors.BrandTangerine,
                    height = 20.dp,
                    animated = false,
                    modifier = Modifier.weight(1f),
                )
                WordwayText(
                    text = "$pct%",
                    style = WordwayDesign.typography.titleSmall,
                    color = WordwayColors.InkWarmBrown,
                    modifier = Modifier.width(46.dp),
                    textAlign = TextAlign.End,
                )
            }

            if (allowTapSkip) {
                Spacer(Modifier.height(12.dp))
                WordwayText(
                    text = "Chạm bất kỳ đâu để vào ngay",
                    style = WordwayDesign.typography.labelNav,
                    color = WordwayColors.InkTertiary,
                )
            }

            Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun FloatingLetterTile(
    letter: String,
    inkColor: Color,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier =
            modifier
                .size(52.dp)
                .clip(shape)
                .background(WordwayColors.SurfaceTonal)
                .border(2.dp, WordwayColors.SunGold.copy(alpha = 0.65f), shape),
        contentAlignment = Alignment.Center,
    ) {
        WordwayText(
            text = letter,
            style = WordwayDesign.typography.headlineSmall,
            color = inkColor,
        )
    }
}

/**
 * Full-screen playful `Thoát game?` overlay faithful to Figma `344:224`.
 */
@Composable
fun WordwayExitGameOverlay(
    onStay: () -> Unit,
    onExit: () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(WordwayColors.SunlitCream)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
    ) {
        WordwaySceneryBackdrop(
            showMeadowHills = true,
            showCornerBlobs = true,
            showSparkles = true,
        )
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 28.dp, vertical = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            WordwayWordmark(fontSize = 36.sp, showRays = true)
            Spacer(Modifier.height(22.dp))
            WordwayMascotView(
                pose = WordwayMascotPose.WAVE_BYE,
                height = 122.dp,
                animated = true,
                showShadow = true,
            )
            Spacer(Modifier.height(18.dp))
            WordwayText(
                text = "Thoát ván chơi?",
                style = WordwayDesign.typography.headlineLarge,
                color = WordwayColors.InkWarmBrown,
            )
            Spacer(Modifier.height(8.dp))
            WordwayText(
                text = "Các câu bạn đã trả lời vẫn được lưu vào lịch ôn tập.",
                style = WordwayDesign.typography.bodyMedium,
                color = WordwayColors.InkSecondary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(28.dp))
            WordwayPrimaryButton(
                text = "Không, chơi tiếp",
                tone = WordwayButtonTone.SUCCESS,
                onClick = onStay,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            WordwayPrimaryButton(
                text = "Có, thoát ván",
                tone = WordwayButtonTone.TANGERINE,
                onClick = onExit,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(44.dp))
        }
    }
}

/**
 * Concentric pulsing tangerine orb button (Speaker / Mic) straight from Figma `337:41` & `346:561`.
 */
@Composable
fun WordwayPulsingOrb(
    glyph: WordwayIconGlyph,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isPulsing: Boolean = true,
    orbSize: Dp = 84.dp,
    contentDescription: String? = null,
) {
    val haptic = LocalHapticFeedback.current
    val infinite = rememberInfiniteTransition(label = "orbPulse")
    val ringScale by infinite.animateFloat(
        initialValue = 0.96f,
        targetValue = 0.96f,
        animationSpec =
            infiniteRepeatable(
                animation =
                    keyframes {
                        durationMillis = 2300
                        0.96f at 0 using FastOutSlowInEasing
                        (if (isPulsing) 1.14f else 1.0f) at 1150 using FastOutSlowInEasing
                        0.96f at 2300
                    },
            ),
        label = "orbRing",
    )

    Box(
        modifier =
            modifier
                .size(orbSize + 44.dp)
                .then(
                    if (contentDescription != null) {
                        Modifier.semantics { this.contentDescription = contentDescription }
                    } else {
                        Modifier
                    },
                ).clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onClick()
                    },
                ),
        contentAlignment = Alignment.Center,
    ) {
        // Outer soft peach halo
        Box(
            modifier =
                Modifier
                    .size(orbSize + 34.dp)
                    .scale(ringScale)
                    .clip(CircleShape)
                    .background(WordwayColors.SurfaceWarmActive.copy(alpha = 0.65f)),
        )
        // Mid golden-peach halo
        Box(
            modifier =
                Modifier
                    .size(orbSize + 16.dp)
                    .scale(1f + (ringScale - 1f) * 0.55f)
                    .clip(CircleShape)
                    .background(WordwayColors.BrandTangerine.copy(alpha = 0.24f)),
        )
        // 3D tactile circular face + bottom lip
        Box(modifier = Modifier.size(width = orbSize, height = orbSize + 4.dp)) {
            Box(
                modifier =
                    Modifier
                        .size(orbSize)
                        .align(Alignment.BottomCenter)
                        .clip(CircleShape)
                        .background(WordwayColors.ActionOrangePrimary),
            )
            Box(
                modifier =
                    Modifier
                        .size(orbSize)
                        .align(Alignment.TopCenter)
                        .clip(CircleShape)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color(0xFFFFA940), WordwayColors.BrandTangerine),
                            ),
                        ).border(2.dp, Color.White.copy(alpha = 0.45f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                WordwayIcon(
                    glyph = glyph,
                    tint = WordwayColors.InkWarmBrown,
                    modifier = Modifier.size(orbSize * 0.44f),
                    strokeWidth = 2.8.dp,
                )
            }
        }
    }
}

/**
 * Adorable vector turtle `0.75x` slow-playback circular button inspired by Figma `337:41`.
 */
@Composable
fun WordwayTurtleSlowButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val diameter = if (compact) 54.dp else 64.dp
    Box(
        modifier =
            modifier
                .size(width = diameter, height = diameter + 3.dp)
                .semantics { contentDescription = "Đọc chậm 0.75x" }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    },
                ),
    ) {
        Box(
            modifier =
                Modifier
                    .size(diameter)
                    .align(Alignment.BottomCenter)
                    .clip(CircleShape)
                    .background(WordwayColors.BorderTonal),
        )
        Column(
            modifier =
                Modifier
                    .size(diameter)
                    .align(Alignment.TopCenter)
                    .clip(CircleShape)
                    .background(WordwayColors.SurfaceTonal)
                    .border(1.5.dp, WordwayColors.BorderTonal, CircleShape),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Canvas(modifier = Modifier.size(width = 28.dp, height = 18.dp)) {
                val w = size.width
                val h = size.height
                val brown = WordwayColors.InkWarmBrown
                val shellGreen = WordwayColors.MeadowMid
                // Motion dash lines behind turtle
                drawLine(
                    brown,
                    Offset(w * 0.04f, h * 0.46f),
                    Offset(w * 0.16f, h * 0.46f),
                    1.6.dp.toPx(),
                    StrokeCap.Round,
                )
                drawLine(
                    brown,
                    Offset(w * 0.08f, h * 0.68f),
                    Offset(w * 0.18f, h * 0.68f),
                    1.6.dp.toPx(),
                    StrokeCap.Round,
                )
                // Dome shell
                val shell =
                    Path().apply {
                        moveTo(w * 0.22f, h * 0.70f)
                        cubicTo(w * 0.24f, h * 0.12f, w * 0.74f, h * 0.12f, w * 0.76f, h * 0.70f)
                        close()
                    }
                drawPath(shell, color = shellGreen)
                drawPath(
                    shell,
                    color = brown,
                    style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
                // Cute head on right
                drawCircle(
                    color = WordwayColors.MeadowLight,
                    radius = h * 0.18f,
                    center = Offset(w * 0.85f, h * 0.54f),
                )
                drawCircle(
                    color = brown,
                    radius = h * 0.18f,
                    center = Offset(w * 0.85f, h * 0.54f),
                    style = Stroke(1.6.dp.toPx()),
                )
                // Little feet
                drawLine(
                    brown,
                    Offset(w * 0.34f, h * 0.72f),
                    Offset(w * 0.32f, h * 0.90f),
                    2.dp.toPx(),
                    StrokeCap.Round,
                )
                drawLine(
                    brown,
                    Offset(w * 0.64f, h * 0.72f),
                    Offset(w * 0.66f, h * 0.90f),
                    2.dp.toPx(),
                    StrokeCap.Round,
                )
            }
            WordwayText(
                text = "0.75x",
                style = WordwayDesign.typography.labelNav,
                fontWeight = FontWeight.ExtraBold,
                color = WordwayColors.InkWarmBrown,
            )
        }
    }
}

/**
 * Playful winking orange memory/match card back straight from Figma `330:39`.
 */
@Composable
fun WordwayOrangeCardBack(
    winkingVariant: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier =
            modifier
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    },
                ),
    ) {
        Box(
            modifier =
                Modifier
                    .matchParentSize()
                    .padding(top = 4.dp)
                    .clip(shape)
                    .background(WordwayColors.ActionOrangePrimary),
        )
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(bottom = 4.dp)
                    .clip(shape)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color(0xFFFFA83E), WordwayColors.BrandTangerine),
                        ),
                    ).border(1.8.dp, Color(0xFFFFC170), shape),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize().padding(10.dp)) {
                val w = size.width
                val h = size.height
                val starColor = Color(0xFFFFC56E).copy(alpha = 0.55f)
                drawFourPointStar(Offset(w * 0.14f, h * 0.16f), 6.dp.toPx(), starColor)
                drawFourPointStar(Offset(w * 0.86f, h * 0.18f), 5.dp.toPx(), starColor)
                drawFourPointStar(Offset(w * 0.16f, h * 0.84f), 5.dp.toPx(), starColor)
                drawFourPointStar(Offset(w * 0.84f, h * 0.82f), 6.dp.toPx(), starColor)

                val cx = w * 0.5f
                val cy = h * 0.55f
                val r = minOf(w, h) * 0.28f

                // Twin green sprout leaves on orange
                val lLeaf =
                    Path().apply {
                        moveTo(cx, cy - r)
                        quadraticTo(cx - r * 0.55f, cy - r * 1.55f, cx - r * 0.65f, cy - r * 1.05f)
                        close()
                    }
                val rLeaf =
                    Path().apply {
                        moveTo(cx, cy - r)
                        quadraticTo(cx + r * 0.60f, cy - r * 1.65f, cx + r * 0.72f, cy - r * 1.10f)
                        close()
                    }
                drawPath(lLeaf, color = WordwayColors.MeadowMid)
                drawPath(rLeaf, color = WordwayColors.MeadowDeep)

                // Soft peach-orange fruit body
                drawCircle(color = Color(0xFFFFB55A), radius = r, center = Offset(cx, cy))
                drawCircle(
                    color = Color(0xFFE07C18),
                    radius = r,
                    center = Offset(cx, cy),
                    style = Stroke(1.8.dp.toPx()),
                )

                val faceInk = Color(0xFF9E4909)
                // Eyes: alternate wink `• ‿ <` and happy `> ‿ <`
                if (winkingVariant % 2 == 0) {
                    drawCircle(faceInk, radius = r * 0.11f, center = Offset(cx - r * 0.34f, cy - r * 0.04f))
                    // Right wink `<`
                    val wink =
                        Path().apply {
                            moveTo(cx + r * 0.44f, cy - r * 0.16f)
                            lineTo(cx + r * 0.22f, cy - r * 0.03f)
                            lineTo(cx + r * 0.44f, cy + r * 0.10f)
                        }
                    drawPath(
                        wink,
                        color = faceInk,
                        style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                } else {
                    val leftWink =
                        Path().apply {
                            moveTo(cx - r * 0.44f, cy - r * 0.16f)
                            lineTo(cx - r * 0.22f, cy - r * 0.03f)
                            lineTo(cx - r * 0.44f, cy + r * 0.10f)
                        }
                    val rightWink =
                        Path().apply {
                            moveTo(cx + r * 0.44f, cy - r * 0.16f)
                            lineTo(cx + r * 0.22f, cy - r * 0.03f)
                            lineTo(cx + r * 0.44f, cy + r * 0.10f)
                        }
                    drawPath(
                        leftWink,
                        color = faceInk,
                        style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                    drawPath(
                        rightWink,
                        color = faceInk,
                        style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
                // Tiny smile
                drawArc(
                    color = faceInk,
                    startAngle = 20f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(cx - r * 0.18f, cy + r * 0.02f),
                    size = Size(r * 0.36f, r * 0.22f),
                    style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
    }
}

/**
 * Zero-allocation celebratory burst of orange, gold, green & sky sparkles whenever [triggerKey] increments.
 */
@Composable
fun WordwayCelebrationBurst(
    triggerKey: Int,
    modifier: Modifier = Modifier,
) {
    if (triggerKey <= 0) return
    val progress = remember { Animatable(0f) }
    LaunchedEffect(triggerKey) {
        progress.snapTo(0f)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 780, easing = LinearEasing),
        )
    }
    val t = progress.value
    if (t >= 1f) return

    val palette =
        listOf(
            WordwayColors.BrandTangerine,
            WordwayColors.ActionGreenPrimary,
            WordwayColors.SunGold,
            WordwayColors.AccentBlueInk,
            WordwayColors.ActionOrangePrimary,
        )

    Canvas(modifier = modifier.fillMaxSize()) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.36f
        val maxDist = minOf(size.width, size.height) * 0.42f
        val fade = (1f - t).coerceIn(0f, 1f)
        val count = 16
        for (i in 0 until count) {
            val angle = (2.0 * PI * i / count) + (if (i % 2 == 0) 0.14 else -0.1)
            val speed = 0.65f + (i % 3) * 0.18f
            val dist = maxDist * speed * (1f - (1f - t) * (1f - t))
            val gravity = 46.dp.toPx() * t * t
            val px = cx + (cos(angle) * dist).toFloat()
            val py = cy + (sin(angle) * dist).toFloat() + gravity
            val color = palette[i % palette.size].copy(alpha = fade)
            if (i % 2 == 0) {
                drawFourPointStar(Offset(px, py), (7.dp.toPx() * fade).coerceAtLeast(2f), color)
            } else {
                drawCircle(color, radius = (4.5.dp.toPx() * fade).coerceAtLeast(1.5f), center = Offset(px, py))
            }
        }
    }
}

/**
 * Playful illustrated orange calendar badge for Home `Tiến độ học` header (Figma `298:165`).
 */
@Composable
fun WordwayCalendarBadge(modifier: Modifier = Modifier.size(30.dp)) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = WordwayColors.BrandTangerine,
            topLeft = Offset(w * 0.08f, h * 0.18f),
            size = Size(w * 0.84f, h * 0.76f),
            cornerRadius = CornerRadius(w * 0.22f, w * 0.22f),
        )
        drawRoundRect(
            color = WordwayColors.SurfaceElevated,
            topLeft = Offset(w * 0.18f, h * 0.42f),
            size = Size(w * 0.64f, h * 0.42f),
            cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
        )
        // Two binder rings
        drawLine(
            WordwayColors.ActionOrangePrimary,
            Offset(w * 0.32f, h * 0.08f),
            Offset(w * 0.32f, h * 0.28f),
            2.8.dp.toPx(),
            StrokeCap.Round,
        )
        drawLine(
            WordwayColors.ActionOrangePrimary,
            Offset(w * 0.68f, h * 0.08f),
            Offset(w * 0.68f, h * 0.28f),
            2.8.dp.toPx(),
            StrokeCap.Round,
        )
        // Mini dots inside calendar
        for (col in 0..2) {
            drawCircle(
                color = WordwayColors.BrandTangerine,
                radius = w * 0.055f,
                center = Offset(w * (0.32f + col * 0.18f), h * 0.56f),
            )
            drawCircle(
                color = WordwayColors.ActionGreenPrimary,
                radius = w * 0.055f,
                center = Offset(w * (0.32f + col * 0.18f), h * 0.72f),
            )
        }
    }
}

/**
 * Green sprouting seedling badge for `Đang học` stat pill (Figma `298:165`).
 */
@Composable
fun WordwaySproutBadge(modifier: Modifier = Modifier.size(22.dp)) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val base = Offset(w * 0.5f, h * 0.88f)
        val mid = Offset(w * 0.5f, h * 0.46f)
        drawLine(WordwayColors.ActionGreenPrimary, base, mid, 2.2.dp.toPx(), StrokeCap.Round)
        val left =
            Path().apply {
                moveTo(mid.x, mid.y)
                quadraticTo(w * 0.10f, h * 0.12f, w * 0.12f, h * 0.40f)
                quadraticTo(w * 0.28f, h * 0.58f, mid.x, mid.y)
                close()
            }
        val right =
            Path().apply {
                moveTo(mid.x, mid.y)
                quadraticTo(w * 0.90f, h * 0.10f, w * 0.88f, h * 0.38f)
                quadraticTo(w * 0.72f, h * 0.58f, mid.x, mid.y)
                close()
            }
        drawPath(left, color = WordwayColors.BrandGreen)
        drawPath(right, color = WordwayColors.ActionGreenPrimary)
    }
}

/**
 * Orange circle star badge + playful splash rays for `Vừa học gần đây` section (Figma `298:165`).
 */
@Composable
fun WordwaySectionStarBadge(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Canvas(modifier = Modifier.size(width = 12.dp, height = 22.dp)) {
            drawLine(
                WordwayColors.BrandTangerine,
                Offset(size.width, size.height * 0.28f),
                Offset(
                    2.dp.toPx(),
                    size.height * 0.10f,
                ),
                2.4.dp.toPx(),
                StrokeCap.Round,
            )
            drawLine(
                WordwayColors.BrandTangerine,
                Offset(size.width, size.height * 0.72f),
                Offset(
                    2.dp.toPx(),
                    size.height * 0.82f,
                ),
                2.4.dp.toPx(),
                StrokeCap.Round,
            )
        }
        Box(
            modifier =
                Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(WordwayColors.BrandTangerine),
            contentAlignment = Alignment.Center,
        ) {
            WordwayIcon(
                glyph = WordwayIconGlyph.STAR,
                tint = WordwayColors.InkOnDark,
                filled = true,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/**
 * Compact animated Bé Cam thinking banner shown while AI streams an answer or downloads packs.
 */
@Composable
fun WordwayMascotThinkingBanner(
    text: String,
    pose: WordwayMascotPose = WordwayMascotPose.THINKING,
    progress: Float = 0.65f,
    modifier: Modifier = Modifier,
) {
    WordwayCard(
        modifier = modifier,
        cornerRadius = 20.dp,
        containerColor = WordwayColors.HeroPeachBg,
        borderColor = WordwayColors.BorderTonal,
        contentPadding =
            androidx.compose.foundation.layout
                .PaddingValues(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            WordwayMascotView(
                pose = pose,
                height = 64.dp,
                animated = true,
                showShadow = false,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WordwayText(
                    text = text,
                    style = WordwayDesign.typography.titleSmall,
                    color = WordwayColors.InkWarmBrown,
                )
                WordwayProgressBar(
                    progress = progress,
                    fillColor = WordwayColors.BrandTangerine,
                    height = 12.dp,
                )
            }
        }
    }
}
