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
