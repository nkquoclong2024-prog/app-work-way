package com.wordway.android.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.wordway.android.R
import com.wordway.android.platform.AndroidBitmapLoader
import com.wordway.shared.core.WordwayUiTextFormatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlin.math.roundToInt

/**
 * 100% custom Tactile Crisp design system (zero Material 3 controls, zero blurry shadows).
 * Governed by docs/design/wordway-ui-kit.md and WCAG 2.2 AA/AAA contrast pairs.
 */
object WordwayColors {
    val CanvasCream = Color(0xFFFBF8F3)
    val SurfaceElevated = Color(0xFFFFFDF9)
    val SurfaceTonal = Color(0xFFFFF4E8)
    val SurfaceWarmActive = Color(0xFFFFE6CF)
    val SurfaceTrack = Color(0xFFF2E9DF)
    val SurfaceMuted = Color(0xFFF4ECE2)

    val StackPeekMid = Color(0xFFF5EDE3)
    val StackPeekBack = Color(0xFFEDE3D6)

    val BorderCrisp = Color(0xFFE5DDD2)
    val BorderTonal = Color(0xFFF2DFC8)
    val BorderInteractive = Color(0xFF8D8074)
    val BorderInputRest = Color(0xFFD9CFC4)
    val LipNeutral = Color(0xFFDDD2C5)

    val InkPrimary = Color(0xFF211B18)
    val InkSecondary = Color(0xFF524A44)
    val InkTertiary = Color(0xFF6E655E)
    val InkPlaceholder = Color(0xFF766D65)
    val InkOnDark = Color(0xFFFFFFFF)

    val BrandTangerine = Color(0xFFFF9D4D)
    val BrandTangerineBorder = Color(0xFFE58335)
    val BrandTangerineLip = Color(0xFFD6711C)

    val ActionOrangePrimary = Color(0xFFC24E00)
    val ActionOrangeLip = Color(0xFF9A3B00)
    val ActionOrangeInk = Color(0xFFB34700)

    val ActionGreenPrimary = Color(0xFF24783C)
    val ActionGreenLip = Color(0xFF1B5E2F)
    val ActionGreenSoft = Color(0xFFE7F5EC)
    val BrandGreen = Color(0xFFA1CB35)

    val DangerPrimary = Color(0xFFC43327)
    val DangerLip = Color(0xFF9B241A)
    val DangerInk = Color(0xFFB42318)
    val DangerSoft = Color(0xFFFDECEC)

    val PamGoodInk = Color(0xFF1E6B35)
    val PamGoodSoft = Color(0xFFE7F5EC)
    val PamCloseInk = Color(0xFF8C4A00)
    val PamCloseSoft = Color(0xFFFFF3DB)
    val PamRetryInk = Color(0xFFB42318)
    val PamRetrySoft = Color(0xFFFDECEC)

    val AccentBlueSoft = Color(0xFFEEF4FF)
    val AccentBlueInk = Color(0xFF1D5FA8)
    val LavenderSoft = Color(0xFFF3EEFF)
    val LavenderInk = Color(0xFF5D3FD3)

    // Storybook scenery & Figma-inspired sunlit warmth tokens
    val SunlitCream = Color(0xFFFFFBF2)
    val HeroPeachBg = Color(0xFFFFF4E3)
    val HeroMintBg = Color(0xFFEAF7EE)
    val InkWarmBrown = Color(0xFF5A3716)
    val SunGold = Color(0xFFFFCA3A)
    val SunGoldSoft = Color(0xFFFFF4CC)
    val BlobSage = Color(0xFFDCECC4)
    val BlobButter = Color(0xFFFFF0C7)
    val BlobPeach = Color(0xFFFFDFC2)
    val MeadowLight = Color(0xFFD5E69C)
    val MeadowMid = Color(0xFFA9CC64)
    val MeadowDeep = Color(0xFF7DAE44)

    val CameraDark = Color(0xFF14110F)
    val CameraGlass = Color(0x9914110F)
    val CameraGlassStroke = Color(0x2EFFFFFF)
}

object WordwayFonts {
    val Display: FontFamily =
        FontFamily(
            Font(R.font.nunito_bold, FontWeight.Bold),
            Font(R.font.nunito_extrabold, FontWeight.ExtraBold),
        )

    val Body: FontFamily =
        FontFamily(
            Font(R.font.be_vietnam_pro_regular, FontWeight.Normal),
            Font(R.font.be_vietnam_pro_medium, FontWeight.Medium),
            Font(R.font.be_vietnam_pro_semibold, FontWeight.SemiBold),
            Font(R.font.be_vietnam_pro_bold, FontWeight.Bold),
        )
}

data class WordwayTextStyles(
    val displayMetric: TextStyle =
        TextStyle(
            fontFamily = WordwayFonts.Display,
            fontWeight = FontWeight.ExtraBold,
            fontSize = 34.sp,
            lineHeight = 42.sp,
            letterSpacing = (-0.4).sp,
            fontFeatureSettings = "tnum",
        ),
    val headlineLarge: TextStyle =
        TextStyle(
            fontFamily = WordwayFonts.Display,
            fontWeight = FontWeight.ExtraBold,
            fontSize = 26.sp,
            lineHeight = 34.sp,
            letterSpacing = (-0.2).sp,
        ),
    val headlineSmall: TextStyle =
        TextStyle(
            fontFamily = WordwayFonts.Display,
            fontWeight = FontWeight.Bold,
            fontSize = 22.sp,
            lineHeight = 30.sp,
            letterSpacing = (-0.1).sp,
        ),
    val titleLarge: TextStyle =
        TextStyle(
            fontFamily = WordwayFonts.Display,
            fontWeight = FontWeight.Bold,
            fontSize = 19.sp,
            lineHeight = 26.sp,
        ),
    val titleMedium: TextStyle =
        TextStyle(
            fontFamily = WordwayFonts.Body,
            fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp,
            lineHeight = 24.sp,
        ),
    val titleSmall: TextStyle =
        TextStyle(
            fontFamily = WordwayFonts.Body,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        ),
    val bodyLarge: TextStyle =
        TextStyle(
            fontFamily = WordwayFonts.Body,
            fontWeight = FontWeight.Normal,
            fontSize = 16.sp,
            lineHeight = 25.sp,
        ),
    val bodyMedium: TextStyle =
        TextStyle(
            fontFamily = WordwayFonts.Body,
            fontWeight = FontWeight.Normal,
            fontSize = 14.sp,
            lineHeight = 22.sp,
            letterSpacing = 0.1.sp,
        ),
    val bodySmall: TextStyle =
        TextStyle(
            fontFamily = WordwayFonts.Body,
            fontWeight = FontWeight.Normal,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        ),
    val labelButton: TextStyle =
        TextStyle(
            fontFamily = WordwayFonts.Display,
            fontWeight = FontWeight.ExtraBold,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            letterSpacing = 0.2.sp,
        ),
    val labelChip: TextStyle =
        TextStyle(
            fontFamily = WordwayFonts.Body,
            fontWeight = FontWeight.SemiBold,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            letterSpacing = 0.2.sp,
            fontFeatureSettings = "tnum",
        ),
    val labelNav: TextStyle =
        TextStyle(
            fontFamily = WordwayFonts.Body,
            fontWeight = FontWeight.SemiBold,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            letterSpacing = 0.2.sp,
            fontFeatureSettings = "tnum",
        ),
)

private val LocalWordwayTypography = staticCompositionLocalOf { WordwayTextStyles() }

object WordwayDesign {
    val typography: WordwayTextStyles
        @Composable get() = LocalWordwayTypography.current
}

@Composable
fun WordwayTheme(content: @Composable () -> Unit) {
    val selectionColors =
        remember {
            TextSelectionColors(
                handleColor = WordwayColors.ActionOrangePrimary,
                backgroundColor = WordwayColors.ActionOrangePrimary.copy(alpha = 0.22f),
            )
        }
    CompositionLocalProvider(
        LocalWordwayTypography provides WordwayTextStyles(),
        LocalTextSelectionColors provides selectionColors,
    ) {
        content()
    }
}

@Composable
fun WordwayText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = WordwayDesign.typography.bodyMedium,
    color: Color = WordwayColors.InkPrimary,
    fontWeight: FontWeight? = null,
    textAlign: TextAlign = TextAlign.Start,
    maxLines: Int = Int.MAX_VALUE,
    softWrap: Boolean = true,
    overflow: TextOverflow = TextOverflow.Clip,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
) {
    BasicText(
        text = text,
        modifier = modifier,
        style =
            style.copy(
                color = color,
                fontWeight = fontWeight ?: style.fontWeight,
                textAlign = textAlign,
            ),
        maxLines = maxLines,
        softWrap = softWrap,
        overflow = overflow,
        onTextLayout = onTextLayout,
    )
}

@Composable
fun WordwayDivider(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth().height(1.dp).background(WordwayColors.BorderCrisp))
}

enum class WordwayButtonTone {
    TANGERINE,
    BURNT_ORANGE,
    SUCCESS,
    DANGER,
}

private data class ButtonPalette(
    val face: Color,
    val lip: Color,
    val ink: Color,
    val border: Color?,
)

/**
 * Tactile Crisp 3D primary CTA button (zero Material ripple/shadow; crisp border + hard 4dp lip).
 */
@Composable
fun WordwayPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: WordwayButtonTone = WordwayButtonTone.TANGERINE,
    icon: WordwayIconGlyph? = null,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val lipDepth = if (compact) 3.dp else 4.dp
    val faceHeight = if (compact) 42.dp else 50.dp
    val pressOffset by animateDpAsState(
        targetValue = if (isPressed && enabled) lipDepth - 1.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 520f),
        label = "primaryPress",
    )
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.975f else 1f,
        animationSpec = spring(dampingRatio = 0.52f, stiffness = 500f),
        label = "primaryScale",
    )

    val palette =
        when (tone) {
            WordwayButtonTone.TANGERINE ->
                ButtonPalette(
                    face = WordwayColors.BrandTangerine,
                    lip = WordwayColors.BrandTangerineLip,
                    ink = WordwayColors.InkPrimary,
                    border = WordwayColors.BrandTangerineBorder,
                )
            WordwayButtonTone.BURNT_ORANGE ->
                ButtonPalette(
                    face = WordwayColors.ActionOrangePrimary,
                    lip = WordwayColors.ActionOrangeLip,
                    ink = WordwayColors.InkOnDark,
                    border = null,
                )
            WordwayButtonTone.SUCCESS ->
                ButtonPalette(
                    face = WordwayColors.ActionGreenPrimary,
                    lip = WordwayColors.ActionGreenLip,
                    ink = WordwayColors.InkOnDark,
                    border = null,
                )
            WordwayButtonTone.DANGER ->
                ButtonPalette(
                    face = WordwayColors.DangerPrimary,
                    lip = WordwayColors.DangerLip,
                    ink = WordwayColors.InkOnDark,
                    border = null,
                )
        }

    val face = if (enabled) palette.face else WordwayColors.SurfaceMuted
    val lip = if (enabled) palette.lip else WordwayColors.LipNeutral
    val ink = if (enabled) palette.ink else WordwayColors.InkTertiary
    val shape = RoundedCornerShape(16.dp)

    Box(
        modifier =
            modifier
                .scale(pressScale)
                .height(faceHeight + lipDepth)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    },
                ),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(faceHeight)
                    .align(Alignment.BottomCenter)
                    .clip(shape)
                    .background(lip),
        )
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(faceHeight)
                    .offset(y = pressOffset)
                    .clip(shape)
                    .background(face)
                    .then(
                        if (enabled && palette.border != null) {
                            Modifier.border(1.5.dp, palette.border, shape)
                        } else {
                            Modifier
                        },
                    ).padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (icon != null) {
                    WordwayIcon(glyph = icon, tint = ink, modifier = Modifier.size(18.dp))
                }
                WordwayText(
                    text = text,
                    style = WordwayDesign.typography.labelButton,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Tactile Crisp secondary button with 1.5dp outline + hard 3dp bottom lip.
 */
@Composable
fun WordwaySecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: WordwayIconGlyph? = null,
    enabled: Boolean = true,
    compact: Boolean = false,
    lipColor: Color = WordwayColors.LipNeutral,
    borderColor: Color = WordwayColors.BorderCrisp,
    inkColor: Color = WordwayColors.InkPrimary,
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val lipDepth = 3.dp
    val faceHeight = if (compact) 42.dp else 46.dp
    val pressOffset by animateDpAsState(
        targetValue = if (isPressed && enabled) 2.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 520f),
        label = "secondaryPress",
    )
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.98f else 1f,
        animationSpec = spring(dampingRatio = 0.52f, stiffness = 500f),
        label = "secondaryScale",
    )
    val shape = RoundedCornerShape(16.dp)
    val faceBg =
        when {
            !enabled -> WordwayColors.SurfaceMuted
            isPressed -> WordwayColors.SurfaceTonal
            else -> WordwayColors.SurfaceElevated
        }

    Box(
        modifier =
            modifier
                .scale(pressScale)
                .height(faceHeight + lipDepth)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    },
                ),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(faceHeight)
                    .align(Alignment.BottomCenter)
                    .clip(shape)
                    .background(if (enabled) lipColor else WordwayColors.BorderCrisp),
        )
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(faceHeight)
                    .offset(y = pressOffset)
                    .clip(shape)
                    .background(faceBg)
                    .border(1.5.dp, if (enabled) borderColor else WordwayColors.BorderCrisp, shape)
                    .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                if (icon != null) {
                    WordwayIcon(
                        glyph = icon,
                        tint = if (enabled) inkColor else WordwayColors.InkTertiary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                WordwayText(
                    text = text,
                    style = WordwayDesign.typography.labelButton,
                    color = if (enabled) inkColor else WordwayColors.InkTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Tactile pill chip with crisp outline and subtle 2dp active lip.
 */
@Composable
fun WordwayTonalChip(
    text: String,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    icon: WordwayIconGlyph? = null,
    selectedBg: Color = WordwayColors.SurfaceWarmActive,
    selectedInk: Color = WordwayColors.ActionOrangeInk,
    unselectedBg: Color = WordwayColors.SurfaceElevated,
    unselectedInk: Color = WordwayColors.InkSecondary,
) {
    val haptic = LocalHapticFeedback.current
    val bg = if (selected) selectedBg else unselectedBg
    val fg = if (selected) selectedInk else unselectedInk
    val border = if (selected) selectedInk.copy(alpha = 0.45f) else WordwayColors.BorderCrisp
    val lip = if (selected) selectedInk.copy(alpha = 0.35f) else WordwayColors.LipNeutral
    val shape = RoundedCornerShape(999.dp)

    Box(
        modifier =
            modifier
                .then(
                    if (onClick != null) {
                        Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onClick()
                            },
                        )
                    } else {
                        Modifier
                    },
                ),
    ) {
        Box(
            modifier =
                Modifier
                    .matchParentSize()
                    .padding(top = 2.dp)
                    .clip(shape)
                    .background(lip),
        )
        Row(
            modifier =
                Modifier
                    .padding(bottom = 2.dp)
                    .heightIn(min = if (onClick != null) 44.dp else 36.dp)
                    .clip(shape)
                    .background(bg)
                    .border(1.5.dp, border, shape)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (icon != null) {
                WordwayIcon(glyph = icon, tint = fg, modifier = Modifier.size(15.dp))
            }
            WordwayText(
                text = text,
                style = WordwayDesign.typography.labelChip,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun WordwayGhostButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: WordwayIconGlyph? = null,
    isDanger: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val bg =
        when {
            isPressed && isDanger -> WordwayColors.DangerSoft
            isPressed -> WordwayColors.SurfaceMuted
            else -> Color.Transparent
        }
    val fg = if (isDanger) WordwayColors.DangerInk else WordwayColors.ActionOrangePrimary

    Row(
        modifier =
            modifier
                .heightIn(min = 44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(bg)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick,
                ).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) {
            WordwayIcon(glyph = icon, tint = fg, modifier = Modifier.size(16.dp))
        }
        WordwayText(
            text = text,
            style = WordwayDesign.typography.labelButton,
            color = fg,
            maxLines = 1,
        )
    }
}

/**
 * Tactile square/circular icon button with crisp border + 2.5dp bottom lip (replaces text glyphs).
 */
@Composable
fun WordwayIconButton(
    glyph: WordwayIconGlyph,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    cornerRadius: Dp = 14.dp,
    faceColor: Color = WordwayColors.SurfaceElevated,
    borderColor: Color = WordwayColors.BorderCrisp,
    lipColor: Color = WordwayColors.LipNeutral,
    tint: Color = WordwayColors.InkPrimary,
    contentDescription: String? = null,
    isPulsing: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val pressOffset by animateDpAsState(
        targetValue = if (isPressed) 2.dp else 0.dp,
        animationSpec = tween(75),
        label = "iconBtnPress",
    )
    val shape = RoundedCornerShape(cornerRadius)

    Box(
        modifier =
            modifier
                .size(width = size, height = size + 3.dp)
                .then(
                    if (contentDescription != null) {
                        Modifier.semantics { this.contentDescription = contentDescription }
                    } else {
                        Modifier
                    },
                ).clickable(
                    interactionSource = interactionSource,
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
                    .size(size)
                    .align(Alignment.BottomCenter)
                    .clip(shape)
                    .background(lipColor),
        )
        Box(
            modifier =
                Modifier
                    .size(size)
                    .offset(y = pressOffset)
                    .clip(shape)
                    .background(faceColor)
                    .border(1.5.dp, borderColor, shape),
            contentAlignment = Alignment.Center,
        ) {
            if (isPulsing && glyph == WordwayIconGlyph.SPEAKER) {
                WordwaySpeakerGlyph(isActive = true, tint = tint, iconSize = 20.dp)
            } else {
                WordwayIcon(glyph = glyph, tint = tint, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/**
 * Custom Wordway text input built directly on BasicTextField — zero Material notched borders.
 */
@Composable
fun WordwayTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    singleLine: Boolean = true,
    leadingIcon: WordwayIconGlyph? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    tabularNums: Boolean = false,
    onClear: (() -> Unit)? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val borderColor by animateColorAsState(
        targetValue = if (isFocused) WordwayColors.ActionOrangePrimary else WordwayColors.BorderInputRest,
        animationSpec = tween(140),
        label = "inputBorder",
    )
    val bgColor by animateColorAsState(
        targetValue = if (isFocused) WordwayColors.SurfaceTonal.copy(alpha = 0.45f) else WordwayColors.SurfaceElevated,
        animationSpec = tween(140),
        label = "inputBg",
    )
    val shape = RoundedCornerShape(16.dp)
    val baseInputStyle =
        if (tabularNums) {
            WordwayDesign.typography.bodyLarge.copy(
                color = WordwayColors.InkPrimary,
                fontFeatureSettings = "tnum",
            )
        } else {
            WordwayDesign.typography.bodyLarge.copy(color = WordwayColors.InkPrimary)
        }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (label.isNotBlank()) {
            WordwayText(
                text = label,
                style = WordwayDesign.typography.labelChip,
                color = if (isFocused) WordwayColors.ActionOrangePrimary else WordwayColors.InkSecondary,
            )
        }
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clip(shape)
                    .background(bgColor)
                    .border(if (isFocused) 2.dp else 1.5.dp, borderColor, shape)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (leadingIcon != null) {
                WordwayIcon(
                    glyph = leadingIcon,
                    tint = if (isFocused) WordwayColors.ActionOrangePrimary else WordwayColors.InkTertiary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty() && placeholder.isNotEmpty()) {
                    WordwayText(
                        text = placeholder,
                        style = baseInputStyle,
                        color = WordwayColors.InkPlaceholder,
                        fontWeight = FontWeight.Normal,
                        maxLines = if (singleLine) 1 else 3,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = singleLine,
                    keyboardOptions = keyboardOptions,
                    interactionSource = interactionSource,
                    textStyle = baseInputStyle,
                    cursorBrush = SolidColor(WordwayColors.ActionOrangePrimary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (onClear != null && value.isNotEmpty()) {
                Box(
                    modifier =
                        Modifier
                            .size(44.dp)
                            .semantics { contentDescription = "Xóa nội dung" }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onClear,
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(WordwayColors.SurfaceMuted),
                        contentAlignment = Alignment.Center,
                    ) {
                        WordwayIcon(
                            glyph = WordwayIconGlyph.CLOSE,
                            tint = WordwayColors.InkSecondary,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Custom Tactile Crisp pill toggle replacing Material Switch / stock iOS Toggle.
 */
@Composable
fun WordwayToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val haptic = LocalHapticFeedback.current
    val trackColor by animateColorAsState(
        targetValue =
            when {
                !enabled && checked -> WordwayColors.ActionGreenPrimary.copy(alpha = 0.55f)
                !enabled -> WordwayColors.SurfaceMuted
                checked -> WordwayColors.ActionGreenPrimary
                else -> WordwayColors.SurfaceTrack
            },
        animationSpec = tween(160),
        label = "toggleTrack",
    )
    val borderColor = if (checked) WordwayColors.ActionGreenLip else WordwayColors.BorderCrisp
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 24.dp else 3.dp,
        animationSpec = tween(160),
        label = "toggleThumb",
    )

    Box(
        modifier =
            modifier
                .heightIn(min = 44.dp)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onValueChange = { next ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onCheckedChange(next)
                    },
                ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .size(width = 54.dp, height = 32.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(trackColor)
                    .border(1.5.dp, borderColor, RoundedCornerShape(999.dp)),
            contentAlignment = Alignment.CenterStart,
        ) {
            // Tactile circular thumb with crisp 2dp lip
            Box(
                modifier =
                    Modifier
                        .offset(x = thumbOffset)
                        .size(width = 24.dp, height = 26.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(24.dp)
                            .align(Alignment.BottomCenter)
                            .clip(CircleShape)
                            .background(if (checked) WordwayColors.ActionGreenLip else WordwayColors.LipNeutral),
                )
                Box(
                    modifier =
                        Modifier
                            .size(24.dp)
                            .align(Alignment.TopCenter)
                            .clip(CircleShape)
                            .background(WordwayColors.SurfaceElevated),
                )
            }
        }
    }
}

internal fun normalizeProgressFill(progress: Float): Float {
    if (progress.isNaN() || progress <= 0f) return 0f
    return progress.coerceIn(0f, 1f)
}

/**
 * Chunky Duolingo-style glossy candy progress bar (12dp tall + upper highlight stripe).
 * Renders an empty track with zero colored stub when [progress] <= 0f.
 */
@Composable
fun WordwayProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    fillColor: Color = WordwayColors.BrandTangerine,
    height: Dp = 12.dp,
    animated: Boolean = true,
) {
    val target = normalizeProgressFill(progress)
    val animatedVal by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(220),
        label = "candyProgress",
    )
    val clamped = normalizeProgressFill(if (animated) animatedVal else target)
    val shape = RoundedCornerShape(999.dp)

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(height)
                .clip(shape)
                .background(WordwayColors.SurfaceTrack)
                .border(1.dp, WordwayColors.BorderCrisp, shape),
    ) {
        if (clamped > 0f) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth(clamped)
                        .fillMaxHeight()
                        .clip(shape)
                        .background(fillColor),
            ) {
                if (clamped >= 0.06f) {
                    // Glossy top highlight stripe characteristic of Duolingo progress bars
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 2.5.dp)
                                .height(3.dp)
                                .clip(shape)
                                .background(Color.White.copy(alpha = 0.38f)),
                    )
                }
            }
        }
    }
}

/**
 * Pattern A: Storybook Tactile Bottom Sheet for forms & pickers (full-overlay above bottom pill nav,
 * pastel emblem header with circular close button, vertical drag-to-dismiss, IME-aware).
 */
@Composable
fun WordwayBottomSheet(
    title: String,
    onDismissRequest: () -> Unit,
    subtitle: String? = null,
    badgeIcon: WordwayIconGlyph? = null,
    badgePose: WordwayMascotPose? = null,
    headerTint: Color = WordwayColors.HeroPeachBg,
    badgeTint: Color = WordwayColors.ActionOrangePrimary,
    footer: (@Composable () -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    var appeared by remember { mutableStateOf(false) }
    var dragOffsetPx by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) { appeared = true }

    val scrimAlpha by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = tween(200),
        label = "sheetScrim",
    )
    val enterOffsetDp by animateDpAsState(
        targetValue = if (appeared) 0.dp else 180.dp,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
        label = "sheetEnter",
    )
    val animatedDragPx by animateFloatAsState(
        targetValue = dragOffsetPx,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 480f),
        label = "sheetDrag",
    )
    val sheetShape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)

    Dialog(
        onDismissRequest = onDismissRequest,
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
                    .background(Color(0xFF1F1610).copy(alpha = 0.48f * scrimAlpha))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismissRequest,
                    ),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 56.dp)
                        .imePadding()
                        .offset(y = enterOffsetDp)
                        .offset { IntOffset(0, animatedDragPx.roundToInt().coerceAtLeast(0)) }
                        .clip(sheetShape)
                        .background(WordwayColors.SurfaceElevated)
                        .border(1.5.dp, WordwayColors.BorderCrisp, sheetShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
            ) {
                // Draggable Storybook pastel header strip with handle, emblem & circular close button
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .background(headerTint)
                            .draggable(
                                orientation = Orientation.Vertical,
                                state =
                                    rememberDraggableState { delta ->
                                        dragOffsetPx = (dragOffsetPx + delta).coerceAtLeast(0f)
                                    },
                                onDragStopped = { velocity ->
                                    if (dragOffsetPx > 140f || velocity > 900f) {
                                        onDismissRequest()
                                    } else {
                                        dragOffsetPx = 0f
                                    }
                                },
                            ).padding(start = 20.dp, end = 16.dp, top = 10.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .align(Alignment.CenterHorizontally)
                                .width(42.dp)
                                .height(4.5.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(WordwayColors.BorderTonal.copy(alpha = 0.95f)),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (badgePose != null || badgeIcon != null) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(46.dp)
                                        .clip(CircleShape)
                                        .background(WordwayColors.SurfaceElevated)
                                        .border(1.5.dp, WordwayColors.BorderTonal, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (badgePose != null) {
                                    WordwayMascotView(
                                        pose = badgePose,
                                        height = 34.dp,
                                        animated = false,
                                        showShadow = false,
                                    )
                                } else if (badgeIcon != null) {
                                    WordwayIcon(
                                        glyph = badgeIcon,
                                        tint = badgeTint,
                                        modifier = Modifier.size(22.dp),
                                        filled = true,
                                    )
                                }
                            }
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            WordwayText(
                                text = title,
                                style = WordwayDesign.typography.headlineSmall,
                                color = WordwayColors.InkPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!subtitle.isNullOrBlank()) {
                                WordwayText(
                                    text = subtitle,
                                    style = WordwayDesign.typography.bodySmall,
                                    color = WordwayColors.InkSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        WordwaySheetCloseButton(onClick = onDismissRequest)
                    }
                }

                Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(WordwayColors.BorderCrisp))

                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    content = body,
                )

                if (footer != null) {
                    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(WordwayColors.BorderCrisp))
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .background(WordwayColors.SurfaceElevated)
                                .navigationBarsPadding()
                                .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 26.dp),
                    ) {
                        footer()
                    }
                } else {
                    Spacer(Modifier.navigationBarsPadding().height(20.dp))
                }
            }
        }
    }
}

@Composable
fun WordwaySheetCloseButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressOffset by animateDpAsState(
        targetValue = if (pressed) 1.5.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 540f),
        label = "closeBtnOffset",
    )
    Box(
        modifier =
            modifier
                .size(44.dp)
                .semantics { contentDescription = "Đóng" }
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    },
                ),
        contentAlignment = Alignment.Center,
    ) {
        Box(modifier = Modifier.size(width = 36.dp, height = 38.dp)) {
            Box(
                modifier =
                    Modifier
                        .size(36.dp)
                        .align(Alignment.BottomCenter)
                        .clip(CircleShape)
                        .background(WordwayColors.LipNeutral),
            )
            Box(
                modifier =
                    Modifier
                        .size(36.dp)
                        .offset(y = pressOffset)
                        .clip(CircleShape)
                        .background(WordwayColors.SurfaceElevated)
                        .border(1.5.dp, WordwayColors.BorderCrisp, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                WordwayIcon(
                    glyph = WordwayIconGlyph.CLOSE,
                    tint = WordwayColors.InkSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/**
 * Pattern B: Storybook Floating Dialog for short confirmations & decisions (emblem header band,
 * circular close button, spring pop-in animation, balanced horizontal tactile actions).
 */
@Composable
fun WordwayDialog(
    title: String,
    onDismissRequest: () -> Unit,
    confirmText: String,
    onConfirm: () -> Unit,
    confirmTone: WordwayButtonTone = WordwayButtonTone.BURNT_ORANGE,
    dismissText: String? = "Hủy",
    onDismissAction: (() -> Unit)? = onDismissRequest,
    badgeIcon: WordwayIconGlyph? = null,
    badgePose: WordwayMascotPose? = null,
    headerTint: Color = WordwayColors.HeroPeachBg,
    badgeTint: Color = WordwayColors.ActionOrangePrimary,
    body: @Composable ColumnScope.() -> Unit,
) {
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }

    val scale by animateFloatAsState(
        targetValue = if (appeared) 1f else 0.90f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 460f),
        label = "dialogScale",
    )
    val alpha by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = tween(170),
        label = "dialogAlpha",
    )
    val cardShape = RoundedCornerShape(28.dp)

    Dialog(
        onDismissRequest = onDismissRequest,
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
                    .background(WordwayColors.CameraDark.copy(alpha = 0.52f * alpha))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismissRequest,
                    ).padding(horizontal = 22.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .scale(scale)
                        .alpha(alpha)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
            ) {
                // Hard 5dp bottom lip under card
                Box(
                    modifier =
                        Modifier
                            .matchParentSize()
                            .padding(top = 5.dp)
                            .clip(cardShape)
                            .background(WordwayColors.LipNeutral),
                )
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(bottom = 5.dp)
                            .clip(cardShape)
                            .background(WordwayColors.SurfaceElevated)
                            .border(2.dp, WordwayColors.BorderCrisp, cardShape),
                ) {
                    // Pastel Storybook header band with floating emblem & close button
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .background(headerTint)
                                .padding(horizontal = 20.dp, vertical = 18.dp),
                    ) {
                        WordwaySheetCloseButton(
                            onClick = onDismissRequest,
                            modifier = Modifier.align(Alignment.TopEnd),
                        )
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, start = 20.dp, end = 20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (badgePose != null || badgeIcon != null) {
                                Box(
                                    modifier =
                                        Modifier
                                            .size(58.dp)
                                            .clip(CircleShape)
                                            .background(WordwayColors.SurfaceElevated)
                                            .border(2.dp, WordwayColors.BorderTonal, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (badgePose != null) {
                                        WordwayMascotView(
                                            pose = badgePose,
                                            height = 44.dp,
                                            animated = true,
                                            showShadow = false,
                                        )
                                    } else if (badgeIcon != null) {
                                        WordwayIcon(
                                            glyph = badgeIcon,
                                            tint = badgeTint,
                                            modifier = Modifier.size(26.dp),
                                            filled = true,
                                        )
                                    }
                                }
                            }
                            WordwayText(
                                text = title,
                                style = WordwayDesign.typography.headlineSmall,
                                color = WordwayColors.InkPrimary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(WordwayColors.BorderCrisp))

                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        body()
                        Spacer(Modifier.height(2.dp))
                        val dismissLabel = dismissText
                        val dismissAction = onDismissAction
                        if (dismissLabel != null &&
                            dismissAction != null &&
                            confirmText.length <= 18 &&
                            dismissLabel.length <= 18
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                WordwaySecondaryButton(
                                    text = dismissLabel,
                                    onClick = dismissAction,
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                )
                                WordwayPrimaryButton(
                                    text = confirmText,
                                    onClick = onConfirm,
                                    tone = confirmTone,
                                    compact = true,
                                    modifier = Modifier.weight(1.1f),
                                )
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                WordwayPrimaryButton(
                                    text = confirmText,
                                    onClick = onConfirm,
                                    tone = confirmTone,
                                    compact = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                if (dismissLabel != null && dismissAction != null) {
                                    WordwaySecondaryButton(
                                        text = dismissLabel,
                                        onClick = dismissAction,
                                        compact = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Custom Tactile Crisp segmented bar with concentric inner pill + 2dp hard lip.
 */
@Composable
fun WordwaySegmentedBar(
    options: List<String>,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val outerShape = RoundedCornerShape(18.dp)
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(outerShape)
                .background(WordwayColors.SurfaceTrack)
                .border(1.5.dp, WordwayColors.BorderCrisp, outerShape)
                .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            val innerShape = RoundedCornerShape(14.dp)
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectIndex(idx)
                            },
                        ),
            ) {
                if (selected) {
                    Box(
                        modifier =
                            Modifier
                                .matchParentSize()
                                .padding(top = 2.dp)
                                .clip(innerShape)
                                .background(WordwayColors.LipNeutral),
                    )
                }
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(bottom = if (selected) 2.dp else 0.dp)
                            .clip(innerShape)
                            .background(if (selected) WordwayColors.SurfaceElevated else Color.Transparent)
                            .then(
                                if (selected) {
                                    Modifier.border(1.5.dp, WordwayColors.BorderCrisp, innerShape)
                                } else {
                                    Modifier
                                },
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    val labelStyle =
                        if (options.size >= 3) {
                            WordwayDesign.typography.labelButton.copy(
                                fontSize = 13.5.sp,
                                fontFeatureSettings = "tnum",
                            )
                        } else {
                            WordwayDesign.typography.labelButton.copy(fontFeatureSettings = "tnum")
                        }
                    WordwayText(
                        text = label,
                        style = labelStyle,
                        color = if (selected) WordwayColors.ActionOrangePrimary else WordwayColors.InkSecondary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }
    }
}

/**
 * Tactile Crisp 60-30-10 card (crisp 1.5dp outline + optional hard bottom lip; zero blur shadow).
 */
@Composable
fun WordwayCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 22.dp,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    containerColor: Color = WordwayColors.SurfaceElevated,
    borderColor: Color = WordwayColors.BorderCrisp,
    showBottomLip: Boolean = false,
    lipColor: Color = WordwayColors.LipNeutral,
    lipDepth: Dp = 4.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    if (showBottomLip) {
        Box(modifier = modifier.fillMaxWidth()) {
            Box(
                modifier =
                    Modifier
                        .matchParentSize()
                        .padding(top = lipDepth)
                        .clip(shape)
                        .background(lipColor),
            )
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = lipDepth)
                        .clip(shape)
                        .background(containerColor)
                        .border(1.5.dp, borderColor, shape)
                        .padding(contentPadding),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
    } else {
        Column(
            modifier =
                modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(containerColor)
                    .border(1.5.dp, borderColor, shape)
                    .padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
fun WordwayWordmark(
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 24.sp,
    showRays: Boolean = false,
    showOrangeEmblem: Boolean = false,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showOrangeEmblem) {
            Canvas(modifier = Modifier.size(26.dp)) {
                val w = size.width
                val h = size.height
                // Little orange emblem with twin green leaves from Figma Home
                val leafL =
                    Path().apply {
                        moveTo(w * 0.44f, h * 0.34f)
                        quadraticTo(w * 0.06f, h * 0.04f, w * 0.16f, h * 0.40f)
                        quadraticTo(w * 0.28f, h * 0.48f, w * 0.44f, h * 0.34f)
                        close()
                    }
                val leafR =
                    Path().apply {
                        moveTo(w * 0.52f, h * 0.32f)
                        quadraticTo(w * 0.84f, h * 0.02f, w * 0.82f, h * 0.32f)
                        quadraticTo(w * 0.68f, h * 0.42f, w * 0.52f, h * 0.32f)
                        close()
                    }
                drawPath(leafL, color = WordwayColors.BrandGreen)
                drawPath(leafR, color = WordwayColors.ActionGreenPrimary)
                drawCircle(
                    brush =
                        Brush.radialGradient(
                            colors = listOf(Color(0xFFFFB84D), WordwayColors.BrandTangerine, Color(0xFFE9791C)),
                            center = Offset(w * 0.46f, h * 0.56f),
                            radius = w * 0.42f,
                        ),
                    radius = w * 0.34f,
                    center = Offset(w * 0.52f, h * 0.64f),
                )
            }
        }
        BasicText(
            text =
                buildAnnotatedString {
                    withStyle(
                        SpanStyle(
                            color = WordwayColors.ActionOrangePrimary,
                            fontFamily = WordwayFonts.Display,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = fontSize,
                            letterSpacing = (-0.4).sp,
                        ),
                    ) {
                        append("Word")
                    }
                    withStyle(
                        SpanStyle(
                            color = WordwayColors.ActionGreenPrimary,
                            fontFamily = WordwayFonts.Display,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = fontSize,
                            letterSpacing = (-0.4).sp,
                        ),
                    ) {
                        append("way")
                    }
                },
        )
        if (showRays) {
            Canvas(
                modifier =
                    Modifier
                        .size(width = 22.dp, height = 24.dp)
                        .offset(y = (-6).dp),
            ) {
                val w = size.width
                val h = size.height
                val ray = WordwayColors.BrandTangerine
                drawLine(ray, Offset(w * 0.12f, h * 0.46f), Offset(w * 0.34f, h * 0.08f), 3.dp.toPx(), StrokeCap.Round)
                drawLine(ray, Offset(w * 0.34f, h * 0.64f), Offset(w * 0.84f, h * 0.30f), 3.dp.toPx(), StrokeCap.Round)
                drawLine(ray, Offset(w * 0.42f, h * 0.84f), Offset(w * 0.94f, h * 0.78f), 3.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}

@Composable
fun WordwayPillTag(
    text: String,
    background: Color = WordwayColors.SurfaceTonal,
    contentColor: Color = WordwayColors.ActionOrangeInk,
    borderColor: Color? = WordwayColors.BorderTonal,
    icon: WordwayIconGlyph? = null,
    tabularNums: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier =
            modifier
                .heightIn(min = if (onClick != null) 44.dp else 28.dp)
                .clip(shape)
                .background(background)
                .then(if (borderColor != null) Modifier.border(1.5.dp, borderColor, shape) else Modifier)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) {
            WordwayIcon(
                glyph = icon,
                tint = contentColor,
                modifier = Modifier.size(14.dp),
                filled = icon == WordwayIconGlyph.STAR || icon == WordwayIconGlyph.HEART,
                strokeWidth = 1.65.dp,
            )
        }
        WordwayText(
            text = text,
            style =
                if (tabularNums) {
                    WordwayDesign.typography.labelChip.copy(fontFeatureSettings = "tnum")
                } else {
                    WordwayDesign.typography.labelChip
                },
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun WordwayNoticeBanner(
    text: String,
    isError: Boolean = false,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val bg = if (isError) WordwayColors.DangerSoft else WordwayColors.ActionGreenSoft
    val ink = if (isError) WordwayColors.DangerInk else WordwayColors.PamGoodInk
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(shape)
                .background(bg)
                .border(1.5.dp, ink.copy(alpha = 0.28f), shape)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        WordwayText(
            text = text,
            style = WordwayDesign.typography.bodySmall,
            color = WordwayColors.InkPrimary,
            modifier = Modifier.weight(1f),
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.width(8.dp))
            Box(
                modifier =
                    Modifier
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(WordwayColors.SurfaceElevated)
                        .border(1.5.dp, ink.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                        .clickable(onClick = onAction)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                WordwayText(
                    text = actionLabel,
                    style = WordwayDesign.typography.labelChip,
                    fontWeight = FontWeight.Bold,
                    color = ink,
                )
            }
        }
    }
}

internal object RemotePhotoUrlPolicy {
    fun isAllowedHttpsUrl(rawUrl: String?): Boolean {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
    }

    fun resolveHttpsRedirect(
        currentUrl: String,
        locationHeader: String?,
    ): String? {
        val location = locationHeader?.trim().orEmpty()
        if (location.isEmpty()) return null
        val base = runCatching { URI(currentUrl) }.getOrNull() ?: return null
        val resolved = runCatching { base.resolve(location).toString() }.getOrNull() ?: return null
        return resolved.takeIf { isAllowedHttpsUrl(it) }
    }
}

internal fun formatSenseAndPhonetic(
    sense: String,
    phonetic: String?,
    separator: String = " · ",
): String {
    val cleanSense = sense.trim()
    val cleanPhonetic = phonetic?.trim().orEmpty()
    return when {
        cleanSense.isEmpty() -> cleanPhonetic
        cleanPhonetic.isEmpty() -> cleanSense
        else -> "$cleanSense$separator$cleanPhonetic"
    }
}

private object WordwayRemotePhotoCache {
    private val cache = LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(24)

    fun get(url: String): androidx.compose.ui.graphics.ImageBitmap? = cache.get(url)

    fun put(
        url: String,
        bitmap: androidx.compose.ui.graphics.ImageBitmap,
    ) {
        cache.put(url, bitmap)
    }
}

@Composable
fun WordwayPhotoVisual(
    photoUri: String?,
    label: String,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 14.dp,
    containerColor: Color = WordwayColors.SurfaceTonal,
    withBottomScrim: Boolean = false,
) {
    val context = LocalContext.current
    val isStarterVirtualUri = photoUri?.trim()?.startsWith("demo://", ignoreCase = true) == true
    val isStickerUri =
        com.wordway.android.platform.MagicTouchStickerCompositor
            .isStickerPhotoUri(photoUri)
    var decodedBitmap by remember(photoUri) {
        mutableStateOf(
            photoUri
                ?.trim()
                ?.takeIf { RemotePhotoUrlPolicy.isAllowedHttpsUrl(it) }
                ?.let { WordwayRemotePhotoCache.get(it) },
        )
    }

    LaunchedEffect(photoUri) {
        if (decodedBitmap != null) return@LaunchedEffect
        decodedBitmap =
            withContext(Dispatchers.IO) {
                decodePhotoThumbnail(context = context, photoUri = photoUri)
            }
    }

    val shape = RoundedCornerShape(cornerRadius)
    val bmp = decodedBitmap
    val isPlaceholder = bmp == null
    Box(
        modifier =
            modifier
                .clip(shape)
                .background(
                    if (isPlaceholder || isStarterVirtualUri || isStickerUri) {
                        WordwayColors.HeroPeachBg
                    } else {
                        containerColor
                    },
                ).border(
                    width = 1.5.dp,
                    color = if (isPlaceholder) WordwayColors.BorderTonal else WordwayColors.BorderCrisp,
                    shape = shape,
                ).then(
                    if (isPlaceholder && label.isNotBlank()) {
                        Modifier.semantics { contentDescription = label }
                    } else {
                        Modifier
                    },
                ),
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = label,
                contentScale = if (isStickerUri) ContentScale.Fit else ContentScale.Crop,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .then(if (isStickerUri) Modifier.padding(6.dp) else Modifier),
            )
        } else {
            WordwayText(
                text = WordwayUiTextFormatters.monogramInitialFor(label),
                style = WordwayDesign.typography.headlineSmall,
                fontWeight = FontWeight.ExtraBold,
                color = WordwayColors.ActionOrangeInk,
                maxLines = 1,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        if (withBottomScrim) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colorStops =
                                    arrayOf(
                                        0.0f to Color.Transparent,
                                        0.45f to Color.Transparent,
                                        1.0f to WordwayColors.CameraDark.copy(alpha = 0.78f),
                                    ),
                            ),
                        ),
            )
        }
    }
}

private fun decodePhotoThumbnail(
    context: Context,
    photoUri: String?,
    maxDimPx: Int = 512,
): androidx.compose.ui.graphics.ImageBitmap? {
    val raw = photoUri?.trim().orEmpty()
    if (raw.isEmpty() || raw.startsWith("demo://", ignoreCase = true)) return null
    if (raw.startsWith("http://", ignoreCase = true)) {
        // Cleartext HTTP remote photos are strictly rejected (HTTPS-only policy).
        return null
    }
    if (raw.startsWith("https://", ignoreCase = true)) {
        if (!RemotePhotoUrlPolicy.isAllowedHttpsUrl(raw)) return null
        WordwayRemotePhotoCache.get(raw)?.let { return it }
        val loaded = decodeRemotePhotoThumbnail(raw, maxDimPx)
        if (loaded != null) {
            WordwayRemotePhotoCache.put(raw, loaded)
        }
        return loaded
    }
    return AndroidBitmapLoader
        .decodeDownsampledUpright(
            context = context,
            sourceUriString = raw,
            maxLongEdgePx = maxDimPx,
        )?.asImageBitmap()
}

private const val MAX_REMOTE_PHOTO_REDIRECTS = 3

private fun decodeRemotePhotoThumbnail(
    urlString: String,
    maxDimPx: Int,
): androidx.compose.ui.graphics.ImageBitmap? =
    runCatching {
        var currentUrl = urlString
        var redirects = 0
        while (redirects <= MAX_REMOTE_PHOTO_REDIRECTS) {
            if (!RemotePhotoUrlPolicy.isAllowedHttpsUrl(currentUrl)) return null
            val conn = (URL(currentUrl).openConnection() as? HttpURLConnection) ?: return null
            try {
                conn.connectTimeout = 6_000
                conn.readTimeout = 6_000
                conn.instanceFollowRedirects = false
                val statusCode = conn.responseCode
                if (statusCode in listOf(301, 302, 303, 307, 308)) {
                    val nextUrl =
                        RemotePhotoUrlPolicy.resolveHttpsRedirect(
                            currentUrl = currentUrl,
                            locationHeader = conn.getHeaderField("Location"),
                        ) ?: return null
                    currentUrl = nextUrl
                    redirects += 1
                    continue
                }
                if (statusCode !in 200..299) return null
                val bytes =
                    conn.inputStream.use { stream ->
                        val maxBytes = 5 * 1024 * 1024
                        val buffer = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(8_192)
                        var total = 0
                        while (true) {
                            val read = stream.read(chunk)
                            if (read <= 0) break
                            total += read
                            if (total > maxBytes) return null
                            buffer.write(chunk, 0, read)
                        }
                        buffer.toByteArray()
                    }
                if (bytes.isEmpty()) return null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                var sampleSize = 1
                val longEdge = maxOf(bounds.outWidth, bounds.outHeight)
                while (longEdge / (sampleSize * 2) >= maxDimPx) {
                    sampleSize *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
            } finally {
                conn.disconnect()
            }
        }
        null
    }.getOrNull()

/**
 * Tactile Crisp docked bottom bar with an unmistakable protruding center `Chụp` hero button
 * (`ADR-0011`, `ADR-0012`, `ADR-0013`):
 * - Sleek `62.dp` docked surface with `2.dp` top divider above `navigationBarsPadding()`.
 * - `WordwayNavTab.CAMERA` (`"Chụp"`) protrudes `10.dp` above the bar top edge as a tactile
 *   `54.dp × 54.dp` elevated 3D burnt-orange rounded button with a `28.dp` crisp white camera
 *   glyph, surface-matched `2.5.dp` ring border, soft warm glow, and spring press feedback.
 * - Balanced sleek peer tabs across both 5-tab (`enableMoments == true`) and 4-tab layouts.
 */
@Composable
fun WordwayBottomNavBar(
    activeTab: WordwayNavTab,
    dueReviewCount: Int,
    onSelectTab: (WordwayNavTab) -> Unit,
    modifier: Modifier = Modifier,
    enableMoments: Boolean = true,
    isDarkSurface: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val visibleTabs =
        remember(enableMoments) {
            WordwayNavigationPolicy.visibleBottomTabs(enableMoments)
        }

    val barSurface = if (isDarkSurface) Color(0xE614100D) else WordwayColors.SurfaceElevated
    val topDivider = if (isDarkSurface) Color.White.copy(alpha = 0.14f) else WordwayColors.BorderCrisp
    val ringBorderColor = if (isDarkSurface) Color(0xFF14100D) else WordwayColors.SurfaceElevated
    val barHeight = WordwayNavigationPolicy.DOCKED_BAR_HEIGHT_DP.dp
    val protrusionHeight = WordwayNavigationPolicy.CAMERA_HERO_PROTRUSION_DP.dp
    val heroButtonSize = WordwayNavigationPolicy.CAMERA_HERO_BUTTON_SIZE_DP.dp
    val heroIconSize = WordwayNavigationPolicy.CAMERA_HERO_ICON_SIZE_DP.dp

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        // 1. Sleek 62.dp docked bottom bar surface + 2.dp crisp top border
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(top = protrusionHeight)
                    .background(barSurface),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(topDivider),
            )
            Spacer(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .height(barHeight),
            )
        }

        // 2. Unclipped foreground tab row allowing the focal Chụp hero button to protrude 10.dp cleanly
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            visibleTabs.forEach { tab ->
                val selected = tab == activeTab
                if (WordwayNavigationPolicy.isFocalHeroTab(tab)) {
                    val interactionSource = remember { MutableInteractionSource() }
                    val isPressed by interactionSource.collectIsPressedAsState()
                    val heroScale by animateFloatAsState(
                        targetValue =
                            when {
                                isPressed -> 0.92f
                                selected -> 1.04f
                                else -> 1.0f
                            },
                        animationSpec = spring(dampingRatio = 0.52f, stiffness = 480f),
                        label = "cameraHeroScale",
                    )
                    val pressOffset by animateDpAsState(
                        targetValue = if (isPressed) 2.dp else 0.dp,
                        animationSpec = spring(dampingRatio = 0.55f, stiffness = 520f),
                        label = "cameraHeroOffset",
                    )
                    val heroShape = RoundedCornerShape(20.dp)
                    val heroLabelColor =
                        when {
                            isDarkSurface -> WordwayColors.BrandTangerine
                            else -> WordwayColors.ActionOrangeInk
                        }

                    val labelBaselineBottomPadding = 9.dp
                    Column(
                        modifier =
                            Modifier
                                .weight(1.12f)
                                .height(barHeight + protrusionHeight + 2.dp)
                                .semantics { contentDescription = tab.shortLabel }
                                .clickable(
                                    interactionSource = interactionSource,
                                    indication = null,
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onSelectTab(tab)
                                    },
                                ).padding(bottom = labelBaselineBottomPadding),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Bottom,
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(width = heroButtonSize + 6.dp, height = heroButtonSize + 3.dp)
                                    .scale(heroScale),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            // Soft warm focal halo behind hero button
                            Box(
                                modifier =
                                    Modifier
                                        .size(heroButtonSize + 6.dp)
                                        .clip(CircleShape)
                                        .background(
                                            Brush.radialGradient(
                                                colors =
                                                    listOf(
                                                        Color(0xFFEA580C).copy(alpha = if (selected) 0.36f else 0.22f),
                                                        Color.Transparent,
                                                    ),
                                            ),
                                        ),
                            )
                            // Tactile 3D bottom lip
                            Box(
                                modifier =
                                    Modifier
                                        .size(heroButtonSize)
                                        .align(Alignment.BottomCenter)
                                        .clip(heroShape)
                                        .background(WordwayColors.ActionOrangeLip),
                            )
                            // Elevated burnt-orange gradient face + crisp 2.5.dp surface-matched ring border
                            Box(
                                modifier =
                                    Modifier
                                        .size(heroButtonSize)
                                        .align(Alignment.TopCenter)
                                        .offset(y = pressOffset)
                                        .clip(heroShape)
                                        .background(
                                            Brush.verticalGradient(
                                                colors =
                                                    listOf(
                                                        WordwayColors.BrandTangerine,
                                                        WordwayColors.ActionOrangePrimary,
                                                    ),
                                            ),
                                        ).border(2.5.dp, ringBorderColor, heroShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                WordwayIcon(
                                    glyph = WordwayIconGlyph.CAMERA,
                                    tint = Color.White,
                                    strokeWidth = 2.4.dp,
                                    modifier = Modifier.size(heroIconSize),
                                )
                            }
                        }
                        Spacer(Modifier.height(3.dp))
                        WordwayText(
                            text = tab.shortLabel,
                            style = WordwayDesign.typography.labelNav.copy(fontSize = 11.sp),
                            fontWeight = FontWeight.ExtraBold,
                            color = heroLabelColor,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip,
                        )
                    }
                } else {
                    val iconScale by animateFloatAsState(
                        targetValue = if (selected) 1.07f else 1.0f,
                        animationSpec = spring(dampingRatio = 0.55f, stiffness = 480f),
                        label = "navIconPop_${tab.name}",
                    )
                    val tileShape = RoundedCornerShape(14.dp)
                    val activeFill =
                        when {
                            !selected -> Color.Transparent
                            isDarkSurface -> WordwayColors.BrandTangerine.copy(alpha = 0.18f)
                            else -> WordwayColors.SurfaceWarmActive.copy(alpha = 0.85f)
                        }
                    val activeBorder =
                        when {
                            !selected -> Color.Transparent
                            isDarkSurface -> WordwayColors.BrandTangerine.copy(alpha = 0.65f)
                            else -> WordwayColors.ActionOrangePrimary.copy(alpha = 0.55f)
                        }
                    val labelColor =
                        when {
                            isDarkSurface && selected -> WordwayColors.BrandTangerine
                            isDarkSurface -> Color(0xCCFAF5EE)
                            selected -> WordwayColors.ActionOrangeInk
                            else -> WordwayColors.InkTertiary
                        }

                    // Aligns sibling tab label bottoms to the exact same 9.dp baseline as the focal Chụp label
                    // (4.dp outer tile vertical padding + 5.dp inner bottom padding = 9.dp).
                    Box(
                        modifier =
                            Modifier
                                .weight(1f)
                                .height(barHeight)
                                .padding(vertical = 4.dp)
                                .clip(tileShape)
                                .background(activeFill)
                                .then(
                                    if (selected) {
                                        Modifier.border(1.5.dp, activeBorder, tileShape)
                                    } else {
                                        Modifier
                                    },
                                ).semantics { contentDescription = tab.shortLabel }
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onSelectTab(tab)
                                    },
                                ),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        Column(
                            modifier = Modifier.padding(bottom = 5.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Bottom,
                        ) {
                            Box(
                                modifier = Modifier.scale(iconScale),
                                contentAlignment = Alignment.TopEnd,
                            ) {
                                when (tab) {
                                    WordwayNavTab.HOME ->
                                        WordwayTabHomeIcon(
                                            selected = selected,
                                            isDarkSurface = isDarkSurface,
                                            modifier = Modifier.size(25.dp),
                                        )
                                    WordwayNavTab.LEARN ->
                                        WordwayTabReviewIcon(
                                            selected = selected,
                                            isDarkSurface = isDarkSurface,
                                            modifier = Modifier.size(25.dp),
                                        )
                                    WordwayNavTab.CAMERA ->
                                        WordwayTabCameraIcon(
                                            selected = selected,
                                            isDarkSurface = isDarkSurface,
                                            modifier = Modifier.size(25.dp),
                                        )
                                    WordwayNavTab.MOMENTS ->
                                        WordwayTabMomentsIcon(
                                            selected = selected,
                                            isDarkSurface = isDarkSurface,
                                            modifier = Modifier.size(25.dp),
                                        )
                                    WordwayNavTab.SETTINGS ->
                                        WordwayTabSettingsIcon(
                                            selected = selected,
                                            isDarkSurface = isDarkSurface,
                                            modifier = Modifier.size(25.dp),
                                        )
                                }
                                if (tab == WordwayNavTab.LEARN && dueReviewCount > 0) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .offset(x = 3.dp, y = (-2).dp)
                                                .size(9.dp)
                                                .clip(CircleShape)
                                                .background(WordwayColors.ActionGreenPrimary)
                                                .border(1.5.dp, ringBorderColor, CircleShape),
                                    )
                                }
                            }
                            Spacer(Modifier.height(2.dp))
                            WordwayText(
                                text = tab.shortLabel,
                                style = WordwayDesign.typography.labelNav.copy(fontSize = 11.sp),
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                                color = labelColor,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Clip,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Tactile crisp white 3D Google Sign-In button featuring the authentic 4-color Google "G" emblem.
 */
@Composable
fun WordwayGoogleSignInButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val lipDepth = 3.5.dp
    val faceHeight = 48.dp
    val pressOffset by animateDpAsState(
        targetValue = if (isPressed && enabled) 2.5.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 520f),
        label = "googleBtnPress",
    )
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.98f else 1f,
        animationSpec = spring(dampingRatio = 0.52f, stiffness = 500f),
        label = "googleBtnScale",
    )
    val shape = RoundedCornerShape(16.dp)
    val faceColor =
        when {
            !enabled -> WordwayColors.SurfaceMuted
            isPressed -> Color(0xFFF6F8FA)
            else -> Color.White
        }

    Box(
        modifier =
            modifier
                .scale(pressScale)
                .height(faceHeight + lipDepth)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    },
                ),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(faceHeight)
                    .align(Alignment.BottomCenter)
                    .clip(shape)
                    .background(Color(0xFFD0D5DD)),
        )
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(faceHeight)
                    .offset(y = pressOffset)
                    .clip(shape)
                    .background(faceColor)
                    .border(1.5.dp, Color(0xFFDADCE0), shape)
                    .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WordwayGoogleLogoIcon(modifier = Modifier.size(20.dp))
                WordwayText(
                    text = text,
                    style = WordwayDesign.typography.labelButton,
                    color = if (enabled) Color(0xFF1F1F1F) else WordwayColors.InkTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
