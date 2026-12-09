package com.wordway.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Unified custom geometric vector icon set for Wordway (2.2dp rounded strokes, zero Material/Unicode mixing).
 */
enum class WordwayIconGlyph {
    HOME,
    LIBRARY,
    CAMERA,
    GAMEPAD,
    SPARKLE,
    SETTINGS,
    SPEAKER,
    MIC,
    PHOTO,
    STAR,
    CHECK,
    BACK,
    FORWARD,
    PLUS,
    TRASH,
    SHARE,
    FLAG,
    REFRESH,
    HINT,
    CLOSE,
    SCENARIOS,
    CHEVRON_DOWN,
    CHEVRON_UP,
    EDIT,
    KEYBOARD,
    HEART,
    SEARCH,
}

@Composable
fun WordwayIcon(
    glyph: WordwayIconGlyph,
    tint: Color,
    modifier: Modifier = Modifier.size(20.dp),
    filled: Boolean = false,
    strokeWidth: Dp = 2.2.dp,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = strokeWidth.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)

        when (glyph) {
            WordwayIconGlyph.HOME -> {
                val house =
                    Path().apply {
                        moveTo(w * 0.14f, h * 0.46f)
                        lineTo(w * 0.5f, h * 0.16f)
                        lineTo(w * 0.86f, h * 0.46f)
                        lineTo(w * 0.86f, h * 0.86f)
                        lineTo(w * 0.14f, h * 0.86f)
                        close()
                    }
                if (filled) drawPath(house, color = tint.copy(alpha = 0.18f))
                drawPath(house, color = tint, style = stroke)
                drawLine(tint, Offset(w * 0.41f, h * 0.86f), Offset(w * 0.41f, h * 0.6f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.59f, h * 0.86f), Offset(w * 0.59f, h * 0.6f), sw, StrokeCap.Round)
            }
            WordwayIconGlyph.LIBRARY -> {
                if (filled) {
                    drawRoundRect(
                        color = tint.copy(alpha = 0.18f),
                        topLeft = Offset(w * 0.12f, h * 0.16f),
                        size = Size(w * 0.76f, h * 0.68f),
                        cornerRadius = CornerRadius(w * 0.16f, h * 0.16f),
                    )
                }
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.12f, h * 0.16f),
                    size = Size(w * 0.76f, h * 0.68f),
                    cornerRadius = CornerRadius(w * 0.16f, h * 0.16f),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.34f, h * 0.32f), Offset(w * 0.34f, h * 0.68f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.5f, h * 0.32f), Offset(w * 0.5f, h * 0.68f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.64f, h * 0.34f), Offset(w * 0.71f, h * 0.66f), sw, StrokeCap.Round)
            }
            WordwayIconGlyph.CAMERA -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.1f, h * 0.27f),
                    size = Size(w * 0.8f, h * 0.56f),
                    cornerRadius = CornerRadius(w * 0.18f, h * 0.18f),
                    style = stroke,
                )
                val bump =
                    Path().apply {
                        moveTo(w * 0.33f, h * 0.27f)
                        lineTo(w * 0.4f, h * 0.15f)
                        lineTo(w * 0.6f, h * 0.15f)
                        lineTo(w * 0.67f, h * 0.27f)
                    }
                drawPath(bump, color = tint, style = stroke)
                drawCircle(tint, radius = w * 0.15f, center = Offset(w * 0.5f, h * 0.55f), style = stroke)
                drawCircle(tint, radius = w * 0.045f, center = Offset(w * 0.75f, h * 0.39f))
            }
            WordwayIconGlyph.GAMEPAD -> {
                if (filled) {
                    drawRoundRect(
                        color = tint.copy(alpha = 0.18f),
                        topLeft = Offset(w * 0.1f, h * 0.28f),
                        size = Size(w * 0.8f, h * 0.48f),
                        cornerRadius = CornerRadius(w * 0.24f, h * 0.24f),
                    )
                }
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.1f, h * 0.28f),
                    size = Size(w * 0.8f, h * 0.48f),
                    cornerRadius = CornerRadius(w * 0.24f, h * 0.24f),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.25f, h * 0.52f), Offset(w * 0.41f, h * 0.52f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.33f, h * 0.44f), Offset(w * 0.33f, h * 0.6f), sw, StrokeCap.Round)
                drawCircle(tint, radius = w * 0.048f, center = Offset(w * 0.66f, h * 0.47f))
                drawCircle(tint, radius = w * 0.048f, center = Offset(w * 0.74f, h * 0.57f))
            }
            WordwayIconGlyph.SPARKLE -> {
                val star =
                    Path().apply {
                        moveTo(w * 0.5f, h * 0.12f)
                        lineTo(w * 0.61f, h * 0.39f)
                        lineTo(w * 0.88f, h * 0.5f)
                        lineTo(w * 0.61f, h * 0.61f)
                        lineTo(w * 0.5f, h * 0.88f)
                        lineTo(w * 0.39f, h * 0.61f)
                        lineTo(w * 0.12f, h * 0.5f)
                        lineTo(w * 0.39f, h * 0.39f)
                        close()
                    }
                if (filled) drawPath(star, color = tint.copy(alpha = 0.22f))
                drawPath(star, color = tint, style = stroke)
            }
            WordwayIconGlyph.SETTINGS -> {
                val ys = listOf(h * 0.24f, h * 0.5f, h * 0.76f)
                val knobs = listOf(w * 0.68f, w * 0.34f, w * 0.62f)
                ys.forEachIndexed { idx, y ->
                    drawLine(tint, Offset(w * 0.12f, y), Offset(w * 0.88f, y), sw, StrokeCap.Round)
                    drawCircle(WordwayColors.BrandTangerine, radius = w * 0.1f, center = Offset(knobs[idx], y))
                    drawCircle(tint, radius = w * 0.1f, center = Offset(knobs[idx], y), style = stroke)
                }
            }
            WordwayIconGlyph.SPEAKER -> {
                val cone =
                    Path().apply {
                        moveTo(w * 0.16f, h * 0.38f)
                        lineTo(w * 0.34f, h * 0.38f)
                        lineTo(w * 0.54f, h * 0.2f)
                        lineTo(w * 0.54f, h * 0.8f)
                        lineTo(w * 0.34f, h * 0.62f)
                        lineTo(w * 0.16f, h * 0.62f)
                        close()
                    }
                if (filled) drawPath(cone, color = tint.copy(alpha = 0.2f))
                drawPath(cone, color = tint, style = stroke)
                drawArc(
                    color = tint,
                    startAngle = -45f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(w * 0.54f, h * 0.32f),
                    size = Size(w * 0.22f, h * 0.36f),
                    style = stroke,
                )
                drawArc(
                    color = tint,
                    startAngle = -50f,
                    sweepAngle = 100f,
                    useCenter = false,
                    topLeft = Offset(w * 0.62f, h * 0.2f),
                    size = Size(w * 0.28f, h * 0.6f),
                    style = stroke,
                )
            }
            WordwayIconGlyph.MIC -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.35f, h * 0.14f),
                    size = Size(w * 0.3f, h * 0.44f),
                    cornerRadius = CornerRadius(w * 0.15f, w * 0.15f),
                    style = stroke,
                )
                drawArc(
                    color = tint,
                    startAngle = 0f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(w * 0.24f, h * 0.36f),
                    size = Size(w * 0.52f, h * 0.36f),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.5f, h * 0.72f), Offset(w * 0.5f, h * 0.86f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.34f, h * 0.86f), Offset(w * 0.66f, h * 0.86f), sw, StrokeCap.Round)
            }
            WordwayIconGlyph.PHOTO -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.12f, h * 0.18f),
                    size = Size(w * 0.76f, h * 0.64f),
                    cornerRadius = CornerRadius(w * 0.16f, h * 0.16f),
                    style = stroke,
                )
                drawCircle(tint, radius = w * 0.075f, center = Offset(w * 0.34f, h * 0.38f))
                val hills =
                    Path().apply {
                        moveTo(w * 0.18f, h * 0.74f)
                        lineTo(w * 0.44f, h * 0.48f)
                        lineTo(w * 0.62f, h * 0.64f)
                        lineTo(w * 0.74f, h * 0.54f)
                        lineTo(w * 0.84f, h * 0.74f)
                    }
                drawPath(hills, color = tint, style = stroke)
            }
            WordwayIconGlyph.STAR -> {
                val p =
                    Path().apply {
                        moveTo(w * 0.5f, h * 0.12f)
                        lineTo(w * 0.62f, h * 0.38f)
                        lineTo(w * 0.89f, h * 0.41f)
                        lineTo(w * 0.69f, h * 0.6f)
                        lineTo(w * 0.74f, h * 0.87f)
                        lineTo(w * 0.5f, h * 0.73f)
                        lineTo(w * 0.26f, h * 0.87f)
                        lineTo(w * 0.31f, h * 0.6f)
                        lineTo(w * 0.11f, h * 0.41f)
                        lineTo(w * 0.38f, h * 0.38f)
                        close()
                    }
                if (filled) drawPath(p, color = tint) else drawPath(p, color = tint, style = stroke)
            }
            WordwayIconGlyph.CHECK -> {
                val p =
                    Path().apply {
                        moveTo(w * 0.2f, h * 0.52f)
                        lineTo(w * 0.42f, h * 0.74f)
                        lineTo(w * 0.82f, h * 0.28f)
                    }
                drawPath(p, color = tint, style = stroke)
            }
            WordwayIconGlyph.BACK -> {
                drawLine(tint, Offset(w * 0.78f, h * 0.5f), Offset(w * 0.24f, h * 0.5f), sw, StrokeCap.Round)
                val head =
                    Path().apply {
                        moveTo(w * 0.46f, h * 0.26f)
                        lineTo(w * 0.22f, h * 0.5f)
                        lineTo(w * 0.46f, h * 0.74f)
                    }
                drawPath(head, color = tint, style = stroke)
            }
            WordwayIconGlyph.FORWARD -> {
                drawLine(tint, Offset(w * 0.22f, h * 0.5f), Offset(w * 0.76f, h * 0.5f), sw, StrokeCap.Round)
                val head =
                    Path().apply {
                        moveTo(w * 0.54f, h * 0.26f)
                        lineTo(w * 0.78f, h * 0.5f)
                        lineTo(w * 0.54f, h * 0.74f)
                    }
                drawPath(head, color = tint, style = stroke)
            }
            WordwayIconGlyph.PLUS -> {
                drawLine(tint, Offset(w * 0.5f, h * 0.2f), Offset(w * 0.5f, h * 0.8f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.2f, h * 0.5f), Offset(w * 0.8f, h * 0.5f), sw, StrokeCap.Round)
            }
            WordwayIconGlyph.TRASH -> {
                drawLine(tint, Offset(w * 0.18f, h * 0.28f), Offset(w * 0.82f, h * 0.28f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.38f, h * 0.18f), Offset(w * 0.62f, h * 0.18f), sw, StrokeCap.Round)
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.26f, h * 0.28f),
                    size = Size(w * 0.48f, h * 0.56f),
                    cornerRadius = CornerRadius(w * 0.1f, h * 0.1f),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.42f, h * 0.44f), Offset(w * 0.42f, h * 0.7f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.58f, h * 0.44f), Offset(w * 0.58f, h * 0.7f), sw, StrokeCap.Round)
            }
            WordwayIconGlyph.SHARE -> {
                val p =
                    Path().apply {
                        moveTo(w * 0.18f, h * 0.5f)
                        lineTo(w * 0.84f, h * 0.18f)
                        lineTo(w * 0.66f, h * 0.84f)
                        lineTo(w * 0.48f, h * 0.58f)
                        close()
                    }
                drawPath(p, color = tint, style = stroke)
            }
            WordwayIconGlyph.FLAG -> {
                drawLine(tint, Offset(w * 0.24f, h * 0.16f), Offset(w * 0.24f, h * 0.86f), sw, StrokeCap.Round)
                val flag =
                    Path().apply {
                        moveTo(w * 0.24f, h * 0.2f)
                        lineTo(w * 0.78f, h * 0.2f)
                        lineTo(w * 0.66f, h * 0.38f)
                        lineTo(w * 0.78f, h * 0.56f)
                        lineTo(w * 0.24f, h * 0.56f)
                    }
                drawPath(flag, color = tint, style = stroke)
            }
            WordwayIconGlyph.REFRESH -> {
                drawArc(
                    color = tint,
                    startAngle = 35f,
                    sweepAngle = 290f,
                    useCenter = false,
                    topLeft = Offset(w * 0.18f, h * 0.18f),
                    size = Size(w * 0.64f, h * 0.64f),
                    style = stroke,
                )
                val arrow =
                    Path().apply {
                        moveTo(w * 0.68f, h * 0.16f)
                        lineTo(w * 0.82f, h * 0.3f)
                        lineTo(w * 0.64f, h * 0.36f)
                    }
                drawPath(arrow, color = tint, style = stroke)
            }
            WordwayIconGlyph.HINT -> {
                drawCircle(tint, radius = w * 0.26f, center = Offset(w * 0.5f, h * 0.4f), style = stroke)
                drawLine(tint, Offset(w * 0.38f, h * 0.72f), Offset(w * 0.62f, h * 0.72f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.42f, h * 0.84f), Offset(w * 0.58f, h * 0.84f), sw, StrokeCap.Round)
            }
            WordwayIconGlyph.CLOSE -> {
                drawLine(tint, Offset(w * 0.24f, h * 0.24f), Offset(w * 0.76f, h * 0.76f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.76f, h * 0.24f), Offset(w * 0.24f, h * 0.76f), sw, StrokeCap.Round)
            }
            WordwayIconGlyph.SCENARIOS -> {
                val bubble =
                    Path().apply {
                        moveTo(w * 0.16f, h * 0.24f)
                        lineTo(w * 0.84f, h * 0.24f)
                        lineTo(w * 0.84f, h * 0.68f)
                        lineTo(w * 0.44f, h * 0.68f)
                        lineTo(w * 0.24f, h * 0.84f)
                        lineTo(w * 0.28f, h * 0.68f)
                        lineTo(w * 0.16f, h * 0.68f)
                        close()
                    }
                drawPath(bubble, color = tint, style = stroke)
                drawLine(tint, Offset(w * 0.32f, h * 0.42f), Offset(w * 0.68f, h * 0.42f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.32f, h * 0.54f), Offset(w * 0.56f, h * 0.54f), sw, StrokeCap.Round)
            }
            WordwayIconGlyph.CHEVRON_DOWN -> {
                val p =
                    Path().apply {
                        moveTo(w * 0.22f, h * 0.38f)
                        lineTo(w * 0.5f, h * 0.66f)
                        lineTo(w * 0.78f, h * 0.38f)
                    }
                drawPath(p, color = tint, style = stroke)
            }
            WordwayIconGlyph.CHEVRON_UP -> {
                val p =
                    Path().apply {
                        moveTo(w * 0.22f, h * 0.62f)
                        lineTo(w * 0.5f, h * 0.34f)
                        lineTo(w * 0.78f, h * 0.62f)
                    }
                drawPath(p, color = tint, style = stroke)
            }
            WordwayIconGlyph.EDIT -> {
                val p =
                    Path().apply {
                        moveTo(w * 0.20f, h * 0.80f)
                        lineTo(w * 0.34f, h * 0.76f)
                        lineTo(w * 0.78f, h * 0.32f)
                        lineTo(w * 0.68f, h * 0.22f)
                        lineTo(w * 0.24f, h * 0.66f)
                        close()
                    }
                drawPath(p, color = tint, style = stroke)
                drawLine(
                    color = tint,
                    start = Offset(w * 0.58f, h * 0.32f),
                    end = Offset(w * 0.68f, h * 0.42f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
            WordwayIconGlyph.KEYBOARD -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.12f, h * 0.24f),
                    size = Size(w * 0.76f, h * 0.52f),
                    cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
                    style = stroke,
                )
                for (col in listOf(0.26f, 0.42f, 0.58f, 0.74f)) {
                    drawCircle(color = tint, radius = sw * 0.55f, center = Offset(w * col, h * 0.42f))
                }
                drawLine(
                    color = tint,
                    start = Offset(w * 0.30f, h * 0.60f),
                    end = Offset(w * 0.70f, h * 0.60f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
            WordwayIconGlyph.HEART -> {
                val heart =
                    Path().apply {
                        moveTo(w * 0.50f, h * 0.82f)
                        cubicTo(w * 0.14f, h * 0.56f, w * 0.12f, h * 0.24f, w * 0.34f, h * 0.22f)
                        cubicTo(w * 0.44f, h * 0.21f, w * 0.50f, h * 0.30f, w * 0.50f, h * 0.34f)
                        cubicTo(w * 0.50f, h * 0.30f, w * 0.56f, h * 0.21f, w * 0.66f, h * 0.22f)
                        cubicTo(w * 0.88f, h * 0.24f, w * 0.86f, h * 0.56f, w * 0.50f, h * 0.82f)
                        close()
                    }
                if (filled) {
                    drawPath(heart, color = tint)
                } else {
                    drawPath(heart, color = tint, style = stroke)
                }
            }
            WordwayIconGlyph.SEARCH -> {
                drawCircle(
                    color = tint,
                    radius = w * 0.27f,
                    center = Offset(w * 0.44f, h * 0.44f),
                    style = stroke,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.64f, h * 0.64f),
                    end = Offset(w * 0.85f, h * 0.85f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

private fun tabIconOutlineColor(
    selected: Boolean,
    onDarkSurface: Boolean,
): Color =
    when {
        onDarkSurface && selected -> Color(0xFFFFF8F0)
        onDarkSurface -> Color(0xFFB8AEA6)
        selected -> WordwayColors.InkPrimary
        else -> Color(0xFF7D726A)
    }

/**
 * Multi-tone chunky Duolingo-inspired Home tab icon (terracotta roof + cream house + warm door).
 */
@Composable
fun WordwayTabHomeIcon(
    selected: Boolean,
    isDarkSurface: Boolean = false,
    modifier: Modifier = Modifier.size(26.dp),
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = (w * 0.068f).coerceAtLeast(1.6.dp.toPx())
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val outline = tabIconOutlineColor(selected = selected, onDarkSurface = isDarkSurface)
        val roofFill =
            when {
                selected -> Color(0xFFE85D2A)
                isDarkSurface -> Color(0xFF8C7A6E)
                else -> Color(0xFFD1B7A3)
            }
        val wallFill =
            when {
                selected -> Color(0xFFFFF6EB)
                isDarkSurface -> Color(0xFF3A322C)
                else -> Color(0xFFF3EBE1)
            }
        val doorFill =
            when {
                selected -> WordwayColors.BrandTangerine
                isDarkSurface -> Color(0xFF695D54)
                else -> Color(0xFFC5B5A6)
            }

        // Cozy house body
        drawRoundRect(
            color = wallFill,
            topLeft = Offset(w * 0.20f, h * 0.44f),
            size = Size(w * 0.60f, h * 0.42f),
            cornerRadius = CornerRadius(w * 0.10f, h * 0.10f),
        )
        drawRoundRect(
            color = outline,
            topLeft = Offset(w * 0.20f, h * 0.44f),
            size = Size(w * 0.60f, h * 0.42f),
            cornerRadius = CornerRadius(w * 0.10f, h * 0.10f),
            style = stroke,
        )

        // Warm door
        drawRoundRect(
            color = doorFill,
            topLeft = Offset(w * 0.41f, h * 0.58f),
            size = Size(w * 0.18f, h * 0.28f),
            cornerRadius = CornerRadius(w * 0.07f, h * 0.07f),
        )
        drawRoundRect(
            color = outline,
            topLeft = Offset(w * 0.41f, h * 0.58f),
            size = Size(w * 0.18f, h * 0.28f),
            cornerRadius = CornerRadius(w * 0.07f, h * 0.07f),
            style = stroke,
        )

        // Pitched terracotta roof
        val roof =
            Path().apply {
                moveTo(w * 0.11f, h * 0.50f)
                lineTo(w * 0.50f, h * 0.16f)
                lineTo(w * 0.89f, h * 0.50f)
                close()
            }
        drawPath(roof, color = roofFill)
        drawPath(roof, color = outline, style = stroke)
    }
}

/**
 * Multi-tone chunky Review / Cards tab icon (stacked golden/cream card deck with sparkle badge).
 */
@Composable
fun WordwayTabReviewIcon(
    selected: Boolean,
    isDarkSurface: Boolean = false,
    modifier: Modifier = Modifier.size(26.dp),
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = (w * 0.068f).coerceAtLeast(1.6.dp.toPx())
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val outline = tabIconOutlineColor(selected = selected, onDarkSurface = isDarkSurface)
        val backCard =
            when {
                selected -> WordwayColors.SunGold
                isDarkSurface -> Color(0xFF6B5D51)
                else -> Color(0xFFD9C7B5)
            }
        val frontCard =
            when {
                selected -> Color(0xFFFFFBF2)
                isDarkSurface -> Color(0xFF3A322C)
                else -> Color(0xFFF3EBE1)
            }
        val accentBar =
            when {
                selected -> WordwayColors.ActionOrangePrimary
                isDarkSurface -> Color(0xFF8C7A6E)
                else -> Color(0xFFB5A495)
            }

        // Back card peeking top-right
        drawRoundRect(
            color = backCard,
            topLeft = Offset(w * 0.24f, h * 0.14f),
            size = Size(w * 0.60f, h * 0.62f),
            cornerRadius = CornerRadius(w * 0.14f, h * 0.14f),
        )
        drawRoundRect(
            color = outline,
            topLeft = Offset(w * 0.24f, h * 0.14f),
            size = Size(w * 0.60f, h * 0.62f),
            cornerRadius = CornerRadius(w * 0.14f, h * 0.14f),
            style = stroke,
        )

        // Front cream vocabulary card
        drawRoundRect(
            color = frontCard,
            topLeft = Offset(w * 0.14f, h * 0.26f),
            size = Size(w * 0.60f, h * 0.60f),
            cornerRadius = CornerRadius(w * 0.14f, h * 0.14f),
        )
        drawRoundRect(
            color = outline,
            topLeft = Offset(w * 0.14f, h * 0.26f),
            size = Size(w * 0.60f, h * 0.60f),
            cornerRadius = CornerRadius(w * 0.14f, h * 0.14f),
            style = stroke,
        )

        // Two crisp vocabulary lines inside front card
        drawLine(accentBar, Offset(w * 0.27f, h * 0.48f), Offset(w * 0.60f, h * 0.48f), sw * 1.15f, StrokeCap.Round)
        drawLine(outline, Offset(w * 0.27f, h * 0.64f), Offset(w * 0.50f, h * 0.64f), sw * 0.95f, StrokeCap.Round)

        // Small golden sparkle accent on top-right
        if (selected) {
            val sparkle =
                Path().apply {
                    moveTo(w * 0.82f, h * 0.10f)
                    lineTo(w * 0.86f, h * 0.20f)
                    lineTo(w * 0.95f, h * 0.24f)
                    lineTo(w * 0.86f, h * 0.28f)
                    lineTo(w * 0.82f, h * 0.38f)
                    lineTo(w * 0.78f, h * 0.28f)
                    lineTo(w * 0.69f, h * 0.24f)
                    lineTo(w * 0.78f, h * 0.20f)
                    close()
                }
            drawPath(sparkle, color = WordwayColors.ActionGreenPrimary)
        }
    }
}

/**
 * Multi-tone chunky Camera tab icon (warm orange body + bright teal/amber lens highlight).
 */
@Composable
fun WordwayTabCameraIcon(
    selected: Boolean,
    isDarkSurface: Boolean = false,
    modifier: Modifier = Modifier.size(26.dp),
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = (w * 0.068f).coerceAtLeast(1.6.dp.toPx())
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val outline = tabIconOutlineColor(selected = selected, onDarkSurface = isDarkSurface)
        val bodyFill =
            when {
                selected -> WordwayColors.BrandTangerine
                isDarkSurface -> Color(0xFF6B5849)
                else -> Color(0xFFD9C0AB)
            }
        val lensFill =
            when {
                selected -> Color(0xFF28A9B8)
                isDarkSurface -> Color(0xFF42545A)
                else -> Color(0xFF9DB5B8)
            }
        val topPrismFill =
            when {
                selected -> WordwayColors.ActionOrangePrimary
                isDarkSurface -> Color(0xFF55473D)
                else -> Color(0xFFC2A893)
            }

        // Viewfinder top bump
        val bump =
            Path().apply {
                moveTo(w * 0.30f, h * 0.30f)
                lineTo(w * 0.38f, h * 0.16f)
                lineTo(w * 0.62f, h * 0.16f)
                lineTo(w * 0.70f, h * 0.30f)
                close()
            }
        drawPath(bump, color = topPrismFill)
        drawPath(bump, color = outline, style = stroke)

        // Tactile camera body
        drawRoundRect(
            color = bodyFill,
            topLeft = Offset(w * 0.10f, h * 0.28f),
            size = Size(w * 0.80f, h * 0.56f),
            cornerRadius = CornerRadius(w * 0.18f, h * 0.18f),
        )
        drawRoundRect(
            color = outline,
            topLeft = Offset(w * 0.10f, h * 0.28f),
            size = Size(w * 0.80f, h * 0.56f),
            cornerRadius = CornerRadius(w * 0.18f, h * 0.18f),
            style = stroke,
        )

        // Bright teal lens ring + golden glint
        drawCircle(color = Color(0xFFFFFBF2), radius = w * 0.19f, center = Offset(w * 0.50f, h * 0.56f))
        drawCircle(color = lensFill, radius = w * 0.135f, center = Offset(w * 0.50f, h * 0.56f))
        drawCircle(color = outline, radius = w * 0.19f, center = Offset(w * 0.50f, h * 0.56f), style = stroke)
        drawCircle(color = WordwayColors.SunGoldSoft, radius = w * 0.045f, center = Offset(w * 0.45f, h * 0.51f))
        drawCircle(color = WordwayColors.SunGold, radius = w * 0.045f, center = Offset(w * 0.76f, h * 0.40f))
    }
}

/**
 * Multi-tone chunky Play tab icon (warm gold/coral gamepad with crisp action dots).
 */
@Composable
fun WordwayTabPlayIcon(
    selected: Boolean,
    isDarkSurface: Boolean = false,
    modifier: Modifier = Modifier.size(26.dp),
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = (w * 0.068f).coerceAtLeast(1.6.dp.toPx())
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val outline = tabIconOutlineColor(selected = selected, onDarkSurface = isDarkSurface)
        val bodyFill =
            when {
                selected -> WordwayColors.SunGold
                isDarkSurface -> Color(0xFF5D5045)
                else -> Color(0xFFE0D2C2)
            }
        val buttonA =
            when {
                selected -> Color(0xFFE8544E)
                isDarkSurface -> Color(0xFF9C8478)
                else -> Color(0xFFB9A696)
            }
        val buttonB =
            when {
                selected -> WordwayColors.ActionGreenPrimary
                isDarkSurface -> Color(0xFF839686)
                else -> Color(0xFFA8B5A8)
            }

        drawRoundRect(
            color = bodyFill,
            topLeft = Offset(w * 0.09f, h * 0.26f),
            size = Size(w * 0.82f, h * 0.50f),
            cornerRadius = CornerRadius(w * 0.25f, h * 0.25f),
        )
        drawRoundRect(
            color = outline,
            topLeft = Offset(w * 0.09f, h * 0.26f),
            size = Size(w * 0.82f, h * 0.50f),
            cornerRadius = CornerRadius(w * 0.25f, h * 0.25f),
            style = stroke,
        )
        // Tactile D-pad
        drawLine(outline, Offset(w * 0.23f, h * 0.51f), Offset(w * 0.41f, h * 0.51f), sw * 1.15f, StrokeCap.Round)
        drawLine(outline, Offset(w * 0.32f, h * 0.42f), Offset(w * 0.32f, h * 0.60f), sw * 1.15f, StrokeCap.Round)
        // Two colorful action buttons
        drawCircle(buttonA, radius = w * 0.068f, center = Offset(w * 0.65f, h * 0.45f))
        drawCircle(buttonB, radius = w * 0.068f, center = Offset(w * 0.75f, h * 0.57f))
    }
}

/**
 * Multi-tone chunky Moments tab icon (warm polaroid community badge with coral heart).
 */
@Composable
fun WordwayTabMomentsIcon(
    selected: Boolean,
    isDarkSurface: Boolean = false,
    modifier: Modifier = Modifier.size(26.dp),
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = (w * 0.068f).coerceAtLeast(1.6.dp.toPx())
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val outline = tabIconOutlineColor(selected = selected, onDarkSurface = isDarkSurface)
        val frameFill =
            when {
                selected -> Color(0xFFFFFBF2)
                isDarkSurface -> Color(0xFF3A322C)
                else -> Color(0xFFF3EBE1)
            }
        val heartFill =
            when {
                selected -> Color(0xFFE8544E)
                isDarkSurface -> Color(0xFF9C7B75)
                else -> Color(0xFFCBB2A8)
            }

        // Polaroid rounded frame
        drawRoundRect(
            color = frameFill,
            topLeft = Offset(w * 0.14f, h * 0.14f),
            size = Size(w * 0.72f, h * 0.72f),
            cornerRadius = CornerRadius(w * 0.18f, h * 0.18f),
        )
        drawRoundRect(
            color = outline,
            topLeft = Offset(w * 0.14f, h * 0.14f),
            size = Size(w * 0.72f, h * 0.72f),
            cornerRadius = CornerRadius(w * 0.18f, h * 0.18f),
            style = stroke,
        )

        // Centered warm heart
        val heart =
            Path().apply {
                moveTo(w * 0.50f, h * 0.70f)
                cubicTo(w * 0.25f, h * 0.52f, w * 0.25f, h * 0.30f, w * 0.40f, h * 0.30f)
                cubicTo(w * 0.46f, h * 0.30f, w * 0.50f, h * 0.36f, w * 0.50f, h * 0.39f)
                cubicTo(w * 0.50f, h * 0.36f, w * 0.54f, h * 0.30f, w * 0.60f, h * 0.30f)
                cubicTo(w * 0.75f, h * 0.30f, w * 0.75f, h * 0.52f, w * 0.50f, h * 0.70f)
                close()
            }
        drawPath(heart, color = heartFill)
        drawPath(
            path = heart,
            color = outline,
            style = Stroke(width = sw * 0.75f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/**
 * Multi-tone chunky Settings tab icon (fallback 5th tab when Moments is disabled).
 */
@Composable
fun WordwayTabSettingsIcon(
    selected: Boolean,
    isDarkSurface: Boolean = false,
    modifier: Modifier = Modifier.size(26.dp),
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = (w * 0.072f).coerceAtLeast(1.7.dp.toPx())
        val outline = tabIconOutlineColor(selected = selected, onDarkSurface = isDarkSurface)
        val knobColors =
            if (selected) {
                listOf(WordwayColors.BrandTangerine, WordwayColors.ActionGreenPrimary, WordwayColors.SunGold)
            } else {
                listOf(Color(0xFFCBB9A8), Color(0xFFB5C4B6), Color(0xFFD6C7AE))
            }
        val ys = listOf(h * 0.24f, h * 0.50f, h * 0.76f)
        val knobs = listOf(w * 0.68f, w * 0.34f, w * 0.62f)
        ys.forEachIndexed { idx, y ->
            drawLine(outline, Offset(w * 0.12f, y), Offset(w * 0.88f, y), sw, StrokeCap.Round)
            drawCircle(knobColors[idx], radius = w * 0.115f, center = Offset(knobs[idx], y))
            drawCircle(outline, radius = w * 0.115f, center = Offset(knobs[idx], y), style = Stroke(width = sw * 0.85f))
        }
    }
}

/**
 * Authentic 4-color Google "G" vector emblem (`#4285F4`, `#34A853`, `#FBBC05`, `#EA4335`).
 */
@Composable
fun WordwayGoogleLogoIcon(modifier: Modifier = Modifier.size(20.dp)) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokeW = w * 0.19f
        val inset = strokeW * 0.65f
        val arcTopLeft = Offset(inset, inset)
        val arcSize = Size(w - inset * 2f, h - inset * 2f)
        val arcStroke = Stroke(width = strokeW, cap = StrokeCap.Butt)

        // Red top-left to top-right arc
        drawArc(
            color = Color(0xFFEA4335),
            startAngle = -145f,
            sweepAngle = 102f,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = arcStroke,
        )
        // Yellow left arc
        drawArc(
            color = Color(0xFFFBBC05),
            startAngle = 142f,
            sweepAngle = 74f,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = arcStroke,
        )
        // Green bottom arc
        drawArc(
            color = Color(0xFF34A853),
            startAngle = 42f,
            sweepAngle = 102f,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = arcStroke,
        )
        // Blue right-bottom arc
        drawArc(
            color = Color(0xFF4285F4),
            startAngle = -8f,
            sweepAngle = 54f,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = arcStroke,
        )
        // Blue horizontal crossbar of the "G"
        drawLine(
            color = Color(0xFF4285F4),
            start = Offset(w * 0.50f, h * 0.50f),
            end = Offset(w * 0.90f, h * 0.50f),
            strokeWidth = strokeW,
            cap = StrokeCap.Butt,
        )
    }
}

/**
 * Chunky warm streak flame badge for the Home top status strip (matching iOS `WordwayFlameIcon`).
 */
@Composable
fun WordwayFlameIcon(
    active: Boolean = true,
    modifier: Modifier = Modifier.size(16.dp),
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val outer =
            Path().apply {
                moveTo(w * 0.50f, h * 0.08f)
                cubicTo(w * 0.72f, h * 0.24f, w * 0.88f, h * 0.42f, w * 0.84f, h * 0.60f)
                cubicTo(w * 0.82f, h * 0.80f, w * 0.68f, h * 0.92f, w * 0.50f, h * 0.92f)
                cubicTo(w * 0.32f, h * 0.92f, w * 0.18f, h * 0.80f, w * 0.16f, h * 0.60f)
                cubicTo(w * 0.14f, h * 0.40f, w * 0.34f, h * 0.24f, w * 0.50f, h * 0.08f)
                close()
            }
        drawPath(
            path = outer,
            color = if (active) Color(0xFFF46036) else WordwayColors.BorderInteractive,
        )

        val inner =
            Path().apply {
                moveTo(w * 0.50f, h * 0.42f)
                cubicTo(w * 0.64f, h * 0.52f, w * 0.70f, h * 0.62f, w * 0.68f, h * 0.72f)
                cubicTo(w * 0.66f, h * 0.82f, w * 0.58f, h * 0.86f, w * 0.50f, h * 0.86f)
                cubicTo(w * 0.42f, h * 0.86f, w * 0.34f, h * 0.82f, w * 0.32f, h * 0.72f)
                cubicTo(w * 0.30f, h * 0.62f, w * 0.36f, h * 0.52f, w * 0.50f, h * 0.42f)
                close()
            }
        drawPath(
            path = inner,
            color = if (active) WordwayColors.SunGold else WordwayColors.SurfaceMuted,
        )
    }
}
