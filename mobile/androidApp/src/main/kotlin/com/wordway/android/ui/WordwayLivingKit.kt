package com.wordway.android.ui

import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.wordway.android.R
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.ask.DetectedObjectPreview
import com.wordway.shared.core.ask.ThinkingStage
import kotlin.math.PI
import kotlin.math.abs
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

    val bobY: Float
    val swayDeg: Float
    val sparklePulse: Float
    if (animated) {
        val infinite = rememberInfiniteTransition(label = "mascotLife")
        val animatedBob by infinite.animateFloat(
            initialValue = 0f,
            targetValue = 0f,
            animationSpec =
                infiniteRepeatable(
                    animation =
                        keyframes {
                            durationMillis = 3000
                            0f at 0 using FastOutSlowInEasing
                            -8f at 1500 using FastOutSlowInEasing
                            0f at 3000
                        },
                ),
            label = "mascotBob",
        )
        val animatedSway by infinite.animateFloat(
            initialValue = -1.6f,
            targetValue = -1.6f,
            animationSpec =
                infiniteRepeatable(
                    animation =
                        keyframes {
                            durationMillis = 4400
                            -1.6f at 0 using FastOutSlowInEasing
                            1.6f at 2200 using FastOutSlowInEasing
                            -1.6f at 4400
                        },
                ),
            label = "mascotSway",
        )
        bobY = animatedBob
        swayDeg = animatedSway
        sparklePulse =
            if (showSparkles) {
                val animatedSparkle by infinite.animateFloat(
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
                animatedSparkle
            } else {
                0.9f
            }
    } else {
        bobY = 0f
        swayDeg = 0f
        sparklePulse = 0.9f
    }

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
 * Storybook pastel scenery backdrop with soft pastel blobs and optional rolling meadow hills.
 */
@Composable
fun WordwaySceneryBackdrop(
    modifier: Modifier = Modifier,
    showMeadowHills: Boolean = false,
    showCornerBlobs: Boolean = true,
    showSparkles: Boolean = true,
    animated: Boolean = true,
) {
    val twinkle: Float
    val sproutSway: Float
    if (animated && (showSparkles || showMeadowHills)) {
        val infinite = rememberInfiniteTransition(label = "sceneryAmbient")
        twinkle =
            if (showSparkles) {
                val animatedTwinkle by infinite.animateFloat(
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
                animatedTwinkle
            } else {
                0.85f
            }
        sproutSway =
            if (showMeadowHills) {
                val animatedSprout by infinite.animateFloat(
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
                animatedSprout
            } else {
                0f
            }
    } else {
        twinkle = 0.85f
        sproutSway = 0f
    }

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
 * Concentric pulsing tangerine orb button (Speaker / Mic).
 */
@Composable
fun WordwayPulsingOrb(
    glyph: WordwayIconGlyph,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isPulsing: Boolean = true,
    enabled: Boolean = true,
    orbSize: Dp = 84.dp,
    contentDescription: String? = null,
) {
    val haptic = LocalHapticFeedback.current
    val ringScale: Float =
        if (isPulsing && enabled) {
            val infinite = rememberInfiniteTransition(label = "orbPulse")
            val animatedScale by infinite.animateFloat(
                initialValue = 0.96f,
                targetValue = 0.96f,
                animationSpec =
                    infiniteRepeatable(
                        animation =
                            keyframes {
                                durationMillis = 2300
                                0.96f at 0 using FastOutSlowInEasing
                                1.14f at 1150 using FastOutSlowInEasing
                                0.96f at 2300
                            },
                    ),
                label = "orbRing",
            )
            animatedScale
        } else {
            1f
        }

    Box(
        modifier =
            modifier
                .size(orbSize + 44.dp)
                .alpha(if (enabled) 1f else 0.55f)
                .then(
                    if (contentDescription != null) {
                        Modifier.semantics { this.contentDescription = contentDescription }
                    } else {
                        Modifier
                    },
                ).clickable(
                    enabled = enabled,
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
 * Turtle `0.75x` slow-playback circular button.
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
 * Orange memory/match card back.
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
 * Illustrated orange calendar badge for Home `Tiến độ học` header.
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
 * Green sprouting seedling badge for `Đang học` stat.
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
 * Orange circle star badge for `Vừa học gần đây` section.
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

private val ThinkingEdgeGlowPalette =
    listOf(
        Color(0xFFEA580C), // Sunset Orange
        Color(0xFFF59E0B), // Amber Gold
        Color(0xFF10B981), // Emerald Teal
        Color(0xFFF43F5E), // Coral Rose
    )

private fun sampleThinkingGlowColor(fraction: Float): Color {
    val wrapped = ((fraction % 1f) + 1f) % 1f
    val scaled = wrapped * ThinkingEdgeGlowPalette.size
    val idx = scaled.toInt() % ThinkingEdgeGlowPalette.size
    val nextIdx = (idx + 1) % ThinkingEdgeGlowPalette.size
    val localT = scaled - scaled.toInt()
    return lerp(ThinkingEdgeGlowPalette[idx], ThinkingEdgeGlowPalette[nextIdx], localT)
}

private fun buildRotatedSweepStops(
    phase: Float,
    alpha: Float,
): Array<Pair<Float, Color>> {
    val segments = 16
    return Array(segments + 1) { idx ->
        val stop = idx.toFloat() / segments.toFloat()
        stop to sampleThinkingGlowColor(stop - phase).copy(alpha = alpha)
    }
}

@Composable
private fun rememberSystemReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            val scale =
                Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f,
                )
            scale <= 0f
        }.getOrDefault(false)
    }
}

/**
 * Gemini-style full-screen Wordway warm-palette edge glow wave + centered live [ThinkingStage]
 * overlay over the frozen captured photo (`ADR-0012`).
 *
 * Gracefully falls back to a calm static luminous perimeter when Android animator duration scale is 0.
 */
@Composable
fun WordwayThinkingEdgeGlowOverlay(
    stage: ThinkingStage,
    hasPhoto: Boolean,
    detectedObject: DetectedObjectPreview?,
    stickerBitmap: ImageBitmap?,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = rememberSystemReduceMotion(),
) {
    val rotationPhase: Float
    val waveAngle: Float
    val orbPulse: Float
    val stickerBobDp: Float
    val dotPhase: Float
    if (reduceMotion) {
        rotationPhase = 0.12f
        waveAngle = 0f
        orbPulse = 1f
        stickerBobDp = 0f
        dotPhase = 1f
    } else {
        val infinite = rememberInfiniteTransition(label = "wordwayThinkingEdgeGlow")
        val animatedRotation by infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(animation = tween(durationMillis = 3600, easing = LinearEasing)),
            label = "edgeGlowRotation",
        )
        val animatedWave by infinite.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(animation = tween(durationMillis = 2600, easing = LinearEasing)),
            label = "edgeGlowWave",
        )
        val animatedOrb by infinite.animateFloat(
            initialValue = 0.92f,
            targetValue = 0.92f,
            animationSpec =
                infiniteRepeatable(
                    animation =
                        keyframes {
                            durationMillis = 2200
                            0.92f at 0 using FastOutSlowInEasing
                            1.10f at 1100 using FastOutSlowInEasing
                            0.92f at 2200
                        },
                ),
            label = "thinkingOrbPulse",
        )
        val animatedBob by infinite.animateFloat(
            initialValue = -5f,
            targetValue = -5f,
            animationSpec =
                infiniteRepeatable(
                    animation =
                        keyframes {
                            durationMillis = 2400
                            -5f at 0 using FastOutSlowInEasing
                            5f at 1200 using FastOutSlowInEasing
                            -5f at 2400
                        },
                ),
            label = "thinkingStickerBob",
        )
        val animatedDots by infinite.animateFloat(
            initialValue = 0f,
            targetValue = 3f,
            animationSpec = infiniteRepeatable(animation = tween(durationMillis = 960, easing = LinearEasing)),
            label = "thinkingDotsPhase",
        )
        rotationPhase = animatedRotation
        waveAngle = animatedWave
        orbPulse = animatedOrb
        stickerBobDp = animatedBob
        dotPhase = animatedDots
    }

    val statusLine =
        WordwayDisplayLabels.thinkingStageLabelVi(
            stage = stage,
            hasPhoto = hasPhoto,
            detectedTerm = detectedObject?.term,
        )

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(Color(0xA6120E0B)),
    ) {
        // 1. Multi-layer 60fps screen-edge glow wave (or calm static luminous border for Reduce Motion)
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val center = Offset(w * 0.5f, h * 0.5f)
            val corner = CornerRadius(30.dp.toPx(), 30.dp.toPx())

            if (reduceMotion) {
                val outerBrush =
                    Brush.sweepGradient(
                        colorStops = buildRotatedSweepStops(rotationPhase, 0.28f),
                        center = center,
                    )
                val coreBrush =
                    Brush.sweepGradient(
                        colorStops = buildRotatedSweepStops(rotationPhase, 0.80f),
                        center = center,
                    )
                drawRoundRect(
                    brush = outerBrush,
                    topLeft = Offset(5.dp.toPx(), 5.dp.toPx()),
                    size = Size(w - 10.dp.toPx(), h - 10.dp.toPx()),
                    cornerRadius = corner,
                    style = Stroke(width = 12.dp.toPx()),
                )
                drawRoundRect(
                    brush = coreBrush,
                    topLeft = Offset(2.dp.toPx(), 2.dp.toPx()),
                    size = Size(w - 4.dp.toPx(), h - 4.dp.toPx()),
                    cornerRadius = corner,
                    style = Stroke(width = 3.dp.toPx()),
                )
            } else {
                val waveA = 1f + 0.18f * sin(waveAngle)
                val waveB = 1f + 0.20f * cos(waveAngle)

                // Four organic traveling aura pools gliding along the 4 edges
                val edgeOrbs =
                    listOf(
                        Triple(
                            Offset(w * (0.5f + 0.34f * sin(waveAngle)), 0f),
                            w * 0.48f,
                            ThinkingEdgeGlowPalette[0],
                        ),
                        Triple(
                            Offset(w, h * (0.5f + 0.30f * cos(waveAngle))),
                            w * 0.44f,
                            ThinkingEdgeGlowPalette[1],
                        ),
                        Triple(
                            Offset(w * (0.5f - 0.34f * sin(waveAngle)), h),
                            w * 0.48f,
                            ThinkingEdgeGlowPalette[2],
                        ),
                        Triple(
                            Offset(0f, h * (0.5f - 0.30f * cos(waveAngle))),
                            w * 0.44f,
                            ThinkingEdgeGlowPalette[3],
                        ),
                    )
                edgeOrbs.forEach { (orbCenter, orbRadius, orbColor) ->
                    drawCircle(
                        brush =
                            Brush.radialGradient(
                                colors = listOf(orbColor.copy(alpha = 0.30f), Color.Transparent),
                                center = orbCenter,
                                radius = orbRadius,
                            ),
                        radius = orbRadius,
                        center = orbCenter,
                    )
                }

                // 5 concentric feathered perimeter glow bands
                val glowLayers =
                    listOf(
                        44.dp.toPx() * waveA to 0.14f,
                        28.dp.toPx() * waveB to 0.24f,
                        16.dp.toPx() * waveA to 0.42f,
                        7.dp.toPx() * waveB to 0.78f,
                        2.5.dp.toPx() to 0.95f,
                    )
                glowLayers.forEach { (strokePx, layerAlpha) ->
                    val inset = (strokePx * 0.35f).coerceAtMost(14.dp.toPx())
                    val sweepBrush =
                        Brush.sweepGradient(
                            colorStops = buildRotatedSweepStops(rotationPhase, layerAlpha),
                            center = center,
                        )
                    drawRoundRect(
                        brush = sweepBrush,
                        topLeft = Offset(inset, inset),
                        size = Size((w - inset * 2f).coerceAtLeast(1f), (h - inset * 2f).coerceAtLeast(1f)),
                        cornerRadius = corner,
                        style = Stroke(width = strokePx),
                    )
                }
            }
        }

        // 2. Centered Floating Cutout / Pulse Orb + Crossfading Live ThinkingStage Text
        Column(
            modifier =
                Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Box(
                modifier = Modifier.size(124.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(116.dp)
                            .scale(orbPulse)
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    colors =
                                        listOf(
                                            Color(0xFFEA580C).copy(alpha = 0.42f),
                                            Color(0xFFF59E0B).copy(alpha = 0.24f),
                                            Color(0xFF10B981).copy(alpha = 0.12f),
                                            Color.Transparent,
                                        ),
                                ),
                            ),
                )
                if (stickerBitmap != null) {
                    Image(
                        bitmap = stickerBitmap,
                        contentDescription = "Nhãn dán vật thể đang phân tích",
                        contentScale = ContentScale.Fit,
                        modifier =
                            Modifier
                                .size(96.dp)
                                .offset(y = stickerBobDp.dp),
                    )
                } else {
                    Box(
                        modifier =
                            Modifier
                                .size(68.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.linearGradient(
                                        colors =
                                            listOf(
                                                Color(0xFFEA580C),
                                                Color(0xFFF59E0B),
                                                Color(0xFFF43F5E),
                                            ),
                                    ),
                                ).border(2.dp, Color.White.copy(alpha = 0.42f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.SPARKLE,
                            tint = Color.White,
                            filled = true,
                            modifier = Modifier.size(30.dp),
                        )
                    }
                }
            }

            AnimatedContent(
                targetState = statusLine,
                transitionSpec = {
                    (fadeIn(tween(240)) + slideInVertically(tween(240)) { it / 4 }) togetherWith
                        (fadeOut(tween(180)) + slideOutVertically(tween(180)) { -it / 4 })
                },
                label = "thinkingStageHeadline",
            ) { liveLabel ->
                WordwayText(
                    text = liveLabel,
                    style = WordwayDesign.typography.headlineSmall,
                    color = Color(0xFFFFFAF5),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Subtle animated shimmer dots
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(3) { index ->
                    val active =
                        if (reduceMotion) {
                            0.72f
                        } else {
                            val dist = abs(dotPhase - index)
                            (1f - dist.coerceAtMost(1f)).coerceIn(0.30f, 1f)
                        }
                    val dotColor = ThinkingEdgeGlowPalette[index % ThinkingEdgeGlowPalette.size]
                    Box(
                        modifier =
                            Modifier
                                .size((7f + active * 2.5f).dp)
                                .offset(y = if (reduceMotion) 0.dp else (-active * 3f).dp)
                                .clip(CircleShape)
                                .background(dotColor.copy(alpha = active)),
                    )
                }
            }

            // Compact secondary line showing detected sense once object recognition hits
            detectedObject?.senseVi?.trim()?.takeIf { it.isNotEmpty() }?.let { senseVi ->
                val detailLine =
                    formatSenseAndPhonetic(
                        sense = senseVi,
                        phonetic = detectedObject.phonetic,
                    )
                Box(
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0xCC1E1815))
                            .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    WordwayText(
                        text = detailLine,
                        style = WordwayDesign.typography.bodyMedium,
                        color = Color(0xFFFFF4E8),
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // 3. Clean Bottom Tactile Dark-Glass Cancel Action
        Row(
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 28.dp)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xCC1E1815))
                    .border(1.5.dp, Color.White.copy(alpha = 0.26f), RoundedCornerShape(999.dp))
                    .semantics { contentDescription = "Hủy suy luận" }
                    .clickable(onClick = onCancel)
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WordwayIcon(
                glyph = WordwayIconGlyph.CLOSE,
                tint = WordwayColors.InkOnDark,
                modifier = Modifier.size(16.dp),
            )
            WordwayText(
                text = "Hủy",
                style = WordwayDesign.typography.labelButton,
                color = WordwayColors.InkOnDark,
            )
        }
    }
}
