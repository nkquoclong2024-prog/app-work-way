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
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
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
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.ask.DetectedObjectPreview
import com.wordway.shared.core.ask.ThinkingStage
import com.wordway.shared.core.speech.TtsOrchestrator
import com.wordway.shared.core.speech.TtsPlaybackState
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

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

internal fun isTtsUtteranceActive(
    ttsState: TtsPlaybackState,
    text: String,
    language: LanguageCode,
    slow: Boolean = false,
): Boolean {
    if (!ttsState.isSpeaking && !ttsState.isSynthesizing) return false
    val key = TtsOrchestrator.utteranceKey(text = text, language = language, slow = slow)
    return ttsState.activeUtteranceKey == key
}

internal fun isTtsResponseActive(
    ttsState: TtsPlaybackState,
    responseId: String,
    slow: Boolean = false,
): Boolean {
    if (!ttsState.isSpeaking && !ttsState.isSynthesizing) return false
    return ttsState.activeUtteranceKey == "response|$responseId|$slow"
}

/**
 * Draw-phase-only pulsing speaker glyph that immediately confirms synthesis/playback on tap
 * with zero 60fps Compose recomposition (`ADR-0014`).
 */
@Composable
fun WordwaySpeakerGlyph(
    isActive: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
    iconSize: Dp = 19.dp,
) {
    if (!isActive) {
        WordwayIcon(
            glyph = WordwayIconGlyph.SPEAKER,
            tint = tint,
            modifier = modifier.size(iconSize),
        )
        return
    }
    val infinite = rememberInfiniteTransition(label = "speakerPulse")
    val pulseState =
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(animation = tween(durationMillis = 900, easing = LinearEasing)),
            label = "speakerPulsePhase",
        )
    Box(
        modifier =
            modifier
                .size(iconSize + 10.dp)
                .drawBehind {
                    val t = pulseState.value
                    val ringRadius = (size.minDimension * 0.34f) + (size.minDimension * 0.24f * t)
                    val ringAlpha = (1f - t) * 0.55f
                    drawCircle(
                        color = tint.copy(alpha = ringAlpha),
                        radius = ringRadius,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                },
        contentAlignment = Alignment.Center,
    ) {
        WordwayIcon(
            glyph = WordwayIconGlyph.SPEAKER,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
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
    isActive: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val diameter = if (compact) 54.dp else 64.dp
    val pulseState: State<Float>? =
        if (isActive) {
            val infinite = rememberInfiniteTransition(label = "turtlePulse")
            infinite.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(animation = tween(durationMillis = 900, easing = LinearEasing)),
                label = "turtlePulsePhase",
            )
        } else {
            null
        }
    Box(
        modifier =
            modifier
                .size(width = diameter, height = diameter + 3.dp)
                .then(
                    if (pulseState != null) {
                        Modifier.drawBehind {
                            val t = pulseState.value
                            drawCircle(
                                color = WordwayColors.ActionOrangePrimary.copy(alpha = (1f - t) * 0.45f),
                                radius = (size.minDimension * 0.46f) + (6.dp.toPx() * t),
                                style = Stroke(width = 2.dp.toPx()),
                            )
                        }
                    } else {
                        Modifier
                    },
                ).semantics { contentDescription = "Đọc chậm 0.75x" }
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
                    .background(if (isActive) WordwayColors.ActionOrangeLip else WordwayColors.BorderTonal),
        )
        Column(
            modifier =
                Modifier
                    .size(diameter)
                    .align(Alignment.TopCenter)
                    .clip(CircleShape)
                    .background(if (isActive) WordwayColors.SurfaceWarmActive else WordwayColors.SurfaceTonal)
                    .border(
                        width = if (isActive) 2.dp else 1.5.dp,
                        color = if (isActive) WordwayColors.ActionOrangePrimary else WordwayColors.BorderTonal,
                        shape = CircleShape,
                    ),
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

private val ThinkingSpherePalette =
    listOf(
        Color(0xFFEA580C), // Sunset Orange
        Color(0xFFF59E0B), // Amber Gold
        Color(0xFF10B981), // Emerald Teal
        Color(0xFFF43F5E), // Coral Rose
    )

private fun sampleThinkingSphereColor(fraction: Float): Color {
    val wrapped = ((fraction % 1f) + 1f) % 1f
    val scaled = wrapped * ThinkingSpherePalette.size
    val idx = scaled.toInt() % ThinkingSpherePalette.size
    val nextIdx = (idx + 1) % ThinkingSpherePalette.size
    val localT = scaled - scaled.toInt()
    return lerp(ThinkingSpherePalette[idx], ThinkingSpherePalette[nextIdx], localT)
}

internal const val DEFAULT_THINKING_SPHERE_DOT_COUNT = 144
internal const val DEFAULT_SPHERE_FOCAL_LENGTH = 2.85f

internal data class UnitSpherePoint(
    val x: Float,
    val y: Float,
    val z: Float,
    val latitudeFraction: Float,
    val azimuthRad: Float,
)

internal data class ProjectedSphereDot(
    val screenX: Float,
    val screenY: Float,
    val depthZ: Float,
    val radiusPx: Float,
    val alpha: Float,
    val haloAlpha: Float,
    val colorFraction: Float,
    val isFrontHemisphere: Boolean,
)

/**
 * Pre-allocated primitive scratch buffers eliminating per-frame object/list allocations inside the
 * 60fps draw loop (`ADR-0014`).
 */
internal class SphereProjectionBuffer(
    val capacity: Int,
) {
    val screenX = FloatArray(capacity)
    val screenY = FloatArray(capacity)
    val depthZ = FloatArray(capacity)
    val radiusPx = FloatArray(capacity)
    val alpha = FloatArray(capacity)
    val haloAlpha = FloatArray(capacity)
    val colorFraction = FloatArray(capacity)
    val isFront = BooleanArray(capacity)
    val sortedOrder = IntArray(capacity) { it }
}

/**
 * Precomputes [count] evenly distributed 3D points on the unit sphere using the golden-angle
 * Fibonacci lattice (`ADR-0013`).
 */
internal fun generateFibonacciUnitSpherePoints(count: Int = DEFAULT_THINKING_SPHERE_DOT_COUNT): List<UnitSpherePoint> {
    if (count <= 0) return emptyList()
    val goldenAngle = PI * (3.0 - sqrt(5.0))
    return List(count) { i ->
        val y = 1.0 - (2.0 * (i + 0.5) / count.toDouble())
        val ringRadius = sqrt((1.0 - y * y).coerceAtLeast(0.0))
        val theta = goldenAngle * i.toDouble()
        val x = cos(theta) * ringRadius
        val z = sin(theta) * ringRadius
        val latFrac = ((y + 1.0) * 0.5).toFloat().coerceIn(0f, 1f)
        val azimuth = atan2(z, x).toFloat()
        UnitSpherePoint(
            x = x.toFloat(),
            y = y.toFloat(),
            z = z.toFloat(),
            latitudeFraction = latFrac,
            azimuthRad = azimuth,
        )
    }
}

internal data class SphereProjectionSpec(
    val centerX: Float,
    val centerY: Float,
    val baseRadiusPx: Float,
    val yawRad: Float,
    val pitchRad: Float,
    val breathingScale: Float,
    val wavePhaseRad: Float,
    val dotScalePx: Float,
    val focalLength: Float = DEFAULT_SPHERE_FOCAL_LENGTH,
)

/**
 * Zero-allocation perspective projection into pre-allocated [buffer] with in-place insertion sort
 * on `sortedOrder` (frame-to-frame depth order is nearly sorted -> O(N) comparisons, zero heap
 * allocations per frame).
 */
internal fun projectFibonacciSphereInto(
    points: List<UnitSpherePoint>,
    centerX: Float,
    centerY: Float,
    baseRadiusPx: Float,
    yawRad: Float,
    pitchRad: Float,
    breathingScale: Float,
    wavePhaseRad: Float,
    dotScalePx: Float,
    buffer: SphereProjectionBuffer,
    focalLength: Float = DEFAULT_SPHERE_FOCAL_LENGTH,
): Int {
    val count = minOf(points.size, buffer.capacity)
    if (count <= 0) return 0

    val cosYaw = cos(yawRad.toDouble()).toFloat()
    val sinYaw = sin(yawRad.toDouble()).toFloat()
    val cosPitch = cos(pitchRad.toDouble()).toFloat()
    val sinPitch = sin(pitchRad.toDouble()).toFloat()
    val yawPhase = yawRad / (2f * PI.toFloat())

    for (i in 0 until count) {
        val pt = points[i]
        val surfaceWave = 1f + 0.055f * sin(wavePhaseRad + pt.y * 3.8f + pt.azimuthRad * 1.5f)
        val radial = breathingScale * surfaceWave

        // Rotate around Y (yaw) then X (pitch)
        val x1 = pt.x * cosYaw + pt.z * sinYaw
        val z1 = -pt.x * sinYaw + pt.z * cosYaw
        val y1 = pt.y

        val y2 = y1 * cosPitch - z1 * sinPitch
        val z2 = y1 * sinPitch + z1 * cosPitch
        val x2 = x1

        val rx = x2 * radial
        val ry = y2 * radial
        val rz = z2 * radial

        val perspective = focalLength / (focalLength - rz).coerceAtLeast(0.55f)
        buffer.screenX[i] = centerX + rx * baseRadiusPx * perspective
        buffer.screenY[i] = centerY - ry * baseRadiusPx * perspective
        buffer.depthZ[i] = rz

        val isFront = z2 >= 0f
        buffer.isFront[i] = isFront
        val luminancePulse = 0.94f + 0.06f * sin(wavePhaseRad * 1.3f + pt.azimuthRad * 2f)
        if (isFront) {
            val t = z2.coerceIn(0f, 1f)
            buffer.radiusPx[i] = (1.52f + 1.68f * t) * dotScalePx
            buffer.alpha[i] = ((0.72f + 0.28f * t) * luminancePulse).coerceIn(0.68f, 1f)
            buffer.haloAlpha[i] = ((0.06f + 0.16f * t) * luminancePulse).coerceIn(0f, 0.22f)
        } else {
            val t = (z2 + 1f).coerceIn(0f, 1f)
            buffer.radiusPx[i] = (0.90f + 0.58f * t) * dotScalePx
            buffer.alpha[i] = (0.16f + 0.26f * t).coerceIn(0.14f, 0.42f)
            buffer.haloAlpha[i] = (0.06f * t * t).coerceIn(0f, 0.06f)
        }

        val rawColorFrac =
            pt.latitudeFraction * 0.72f + yawPhase * 0.45f + 0.14f * sin(wavePhaseRad + pt.azimuthRad)
        buffer.colorFraction[i] = ((rawColorFrac % 1f) + 1f) % 1f
    }

    // In-place insertion sort of sortedOrder by depthZ (nearly-sorted between consecutive frames).
    val order = buffer.sortedOrder
    val depth = buffer.depthZ
    for (k in 1 until count) {
        val keyIdx = order[k]
        val keyDepth = depth[keyIdx]
        var j = k - 1
        while (j >= 0 && depth[order[j]] > keyDepth) {
            order[j + 1] = order[j]
            j -= 1
        }
        order[j + 1] = keyIdx
    }
    return count
}

/**
 * Pure perspective-projected 3D Fibonacci sphere renderer math (`ADR-0013`, `ADR-0014`), sorted
 * strictly back-to-front by rotated depth `z` so closer luminous pinpoint dots paint over
 * far-hemisphere dots.
 */
internal fun projectFibonacciSphereDots(
    points: List<UnitSpherePoint>,
    spec: SphereProjectionSpec,
): List<ProjectedSphereDot> {
    if (points.isEmpty()) return emptyList()
    val buffer = SphereProjectionBuffer(points.size)
    val count =
        projectFibonacciSphereInto(
            points = points,
            centerX = spec.centerX,
            centerY = spec.centerY,
            baseRadiusPx = spec.baseRadiusPx,
            yawRad = spec.yawRad,
            pitchRad = spec.pitchRad,
            breathingScale = spec.breathingScale,
            wavePhaseRad = spec.wavePhaseRad,
            dotScalePx = spec.dotScalePx,
            buffer = buffer,
            focalLength = spec.focalLength,
        )
    return List(count) { orderPos ->
        val i = buffer.sortedOrder[orderPos]
        ProjectedSphereDot(
            screenX = buffer.screenX[i],
            screenY = buffer.screenY[i],
            depthZ = buffer.depthZ[i],
            radiusPx = buffer.radiusPx[i],
            alpha = buffer.alpha[i],
            haloAlpha = buffer.haloAlpha[i],
            colorFraction = buffer.colorFraction[i],
            isFrontHemisphere = buffer.isFront[i],
        )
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
 * Draw-phase-only, zero-allocation 60fps 3D Fibonacci dotted-sphere particle canvas (`ADR-0013`,
 * `ADR-0014`). Animation states are read strictly inside `onDrawBehind` (zero Compose
 * recomposition per frame) with cached radial aura [Brush] and pre-allocated scratch buffers.
 */
@Composable
fun WordwayDottedSphereCanvas(
    reduceMotion: Boolean,
    modifier: Modifier = Modifier.size(276.dp),
) {
    val unitPoints = remember { generateFibonacciUnitSpherePoints(DEFAULT_THINKING_SPHERE_DOT_COUNT) }
    val projectionBuffer = remember(unitPoints.size) { SphereProjectionBuffer(unitPoints.size) }

    val yawState: State<Float>
    val wobbleState: State<Float>
    val breathState: State<Float>
    val waveState: State<Float>
    if (reduceMotion) {
        yawState = remember { mutableFloatStateOf(0.48f) }
        wobbleState = remember { mutableFloatStateOf(0f) }
        breathState = remember { mutableFloatStateOf(0f) }
        waveState = remember { mutableFloatStateOf(0f) }
    } else {
        val infinite = rememberInfiniteTransition(label = "wordwayThinkingSphere")
        yawState =
            infinite.animateFloat(
                initialValue = 0f,
                targetValue = (2.0 * PI).toFloat(),
                animationSpec = infiniteRepeatable(animation = tween(durationMillis = 7200, easing = LinearEasing)),
                label = "sphereYaw",
            )
        wobbleState =
            infinite.animateFloat(
                initialValue = 0f,
                targetValue = (2.0 * PI).toFloat(),
                animationSpec = infiniteRepeatable(animation = tween(durationMillis = 5400, easing = LinearEasing)),
                label = "spherePitchWobble",
            )
        breathState =
            infinite.animateFloat(
                initialValue = 0f,
                targetValue = (2.0 * PI).toFloat(),
                animationSpec = infiniteRepeatable(animation = tween(durationMillis = 3200, easing = LinearEasing)),
                label = "sphereBreath",
            )
        waveState =
            infinite.animateFloat(
                initialValue = 0f,
                targetValue = (2.0 * PI).toFloat(),
                animationSpec = infiniteRepeatable(animation = tween(durationMillis = 2800, easing = LinearEasing)),
                label = "sphereWave",
            )
    }

    Box(
        modifier =
            modifier.drawWithCache {
                val cx = size.width * 0.5f
                val cy = size.height * 0.5f
                val baseAuraRadius = (size.minDimension * 0.46f).coerceAtLeast(1f)
                val sphereRadius = (size.minDimension * 0.377f).coerceAtMost(104.dp.toPx())
                val dotScalePx = 1.dp.toPx()
                val auraCenter = Offset(cx, cy)
                val auraBrush =
                    Brush.radialGradient(
                        colors =
                            listOf(
                                Color(0xFFEA580C).copy(alpha = 0.18f),
                                Color(0xFFF59E0B).copy(alpha = 0.09f),
                                Color(0xFF10B981).copy(alpha = 0.04f),
                                Color.Transparent,
                            ),
                        center = auraCenter,
                        radius = baseAuraRadius,
                    )

                onDrawBehind {
                    val yawRad = yawState.value
                    val pitchRad = if (reduceMotion) 0.22f else 0.24f * sin(wobbleState.value) + 0.16f
                    val breathingScale = if (reduceMotion) 1f else 1.0f + 0.05f * sin(breathState.value)
                    val wavePhaseRad = waveState.value

                    drawCircle(
                        brush = auraBrush,
                        radius = baseAuraRadius * breathingScale,
                        center = auraCenter,
                    )

                    val count =
                        projectFibonacciSphereInto(
                            points = unitPoints,
                            centerX = cx,
                            centerY = cy,
                            baseRadiusPx = sphereRadius,
                            yawRad = yawRad,
                            pitchRad = pitchRad,
                            breathingScale = breathingScale,
                            wavePhaseRad = wavePhaseRad,
                            dotScalePx = dotScalePx,
                            buffer = projectionBuffer,
                        )

                    val order = projectionBuffer.sortedOrder
                    for (orderPos in 0 until count) {
                        val i = order[orderPos]
                        val color = sampleThinkingSphereColor(projectionBuffer.colorFraction[i])
                        val center = Offset(projectionBuffer.screenX[i], projectionBuffer.screenY[i])
                        val radius = projectionBuffer.radiusPx[i]
                        val dotAlpha = projectionBuffer.alpha[i]
                        val haloAlpha = projectionBuffer.haloAlpha[i]
                        if (haloAlpha > 0.01f) {
                            drawCircle(
                                color = color.copy(alpha = haloAlpha),
                                radius = radius * 2.0f,
                                center = center,
                            )
                        }
                        drawCircle(
                            color = color.copy(alpha = dotAlpha),
                            radius = radius,
                            center = center,
                        )
                        if (projectionBuffer.isFront[i]) {
                            drawCircle(
                                color = Color.White.copy(alpha = dotAlpha * 0.54f),
                                radius = radius * 0.40f,
                                center = center,
                            )
                        }
                    }
                }
            },
    )
}

/**
 * Centered 3D Fibonacci dotted-sphere particle orb + live [ThinkingStage] Vietnamese status
 * overlay over the frozen captured photo (`ADR-0013`).
 */
@Composable
fun WordwayThinkingSphereOverlay(
    stage: ThinkingStage,
    hasPhoto: Boolean,
    detectedObject: DetectedObjectPreview?,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = rememberSystemReduceMotion(),
) {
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
                .background(Color(0xB3120E0B)),
    ) {
        // 1. Centered 3D Dotted-Sphere Particle Orb + Crossfading Live ThinkingStage Text
        Column(
            modifier =
                Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            WordwayDottedSphereCanvas(
                reduceMotion = reduceMotion,
                modifier = Modifier.size(276.dp),
            )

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

            // Compact secondary badge showing detected meaning + phonetic once object recognition hits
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

        // 2. Clean Bottom Tactile Dark-Glass Cancel Action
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
