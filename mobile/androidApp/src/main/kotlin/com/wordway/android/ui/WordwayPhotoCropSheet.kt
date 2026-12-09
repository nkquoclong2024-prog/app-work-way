package com.wordway.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.wordway.android.platform.AndroidBitmapLoader
import com.wordway.android.platform.AndroidMagicTouchStickerProcessor
import com.wordway.android.platform.AndroidPhotoCompressor
import com.wordway.android.platform.CropViewport
import com.wordway.android.platform.MagicTouchStickerCompositor
import com.wordway.android.platform.NormalizedCropRect
import com.wordway.android.platform.ObjectCropGeometry
import com.wordway.android.platform.StickerCutoutResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Storybook Tactile interactive 1:1 circular-spotlight object crop sheet launched from the
 * pencil edit icon on the `Vocab found` card.
 */
@Composable
fun WordwayPhotoCropSheet(
    sourcePhotoUri: String,
    photoCompressor: AndroidPhotoCompressor,
    batterySaver: Boolean,
    initialCrop: NormalizedCropRect = NormalizedCropRect.DEFAULT_CENTER_OBJECT,
    stickerProcessor: AndroidMagicTouchStickerProcessor? = null,
    onDismiss: () -> Unit,
    onCropApplied: (croppedUri: String, appliedRect: NormalizedCropRect) -> Unit,
    onStickerApplied: ((stickerUri: String, appliedRect: NormalizedCropRect) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var zoom by remember(sourcePhotoUri) { mutableFloatStateOf(initialCrop.zoom) }
    var centerX by remember(sourcePhotoUri) { mutableFloatStateOf(initialCrop.centerX) }
    var centerY by remember(sourcePhotoUri) { mutableFloatStateOf(initialCrop.centerY) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var isSaving by remember { mutableStateOf(false) }
    var cropError by remember { mutableStateOf<String?>(null) }

    val decodedBitmap by produceState<ImageBitmap?>(initialValue = null, key1 = sourcePhotoUri) {
        value =
            withContext(Dispatchers.IO) {
                AndroidBitmapLoader
                    .decodeDownsampledUpright(
                        context = context,
                        sourceUriString = sourcePhotoUri,
                        maxLongEdgePx = AndroidPhotoCompressor.DEFAULT_MAX_LONG_EDGE_PX,
                    )?.asImageBitmap()
            }
    }

    val isAlreadySticker = remember(sourcePhotoUri) { MagicTouchStickerCompositor.isStickerPhotoUri(sourcePhotoUri) }

    WordwayBottomSheet(
        title = "Chỉnh nhãn dán vật thể",
        subtitle = "Đưa vật vào vòng tròn để tách nhãn dán hoặc cắt ảnh",
        onDismissRequest = { if (!isSaving) onDismiss() },
        badgePose = WordwayMascotPose.CAMERA,
        headerTint = WordwayColors.HeroPeachBg,
        footer = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (stickerProcessor != null && onStickerApplied != null) {
                    WordwayPrimaryButton(
                        text = if (isSaving) "Đang tách nhãn dán..." else "Tách nhãn dán vật thể",
                        icon = WordwayIconGlyph.SPARKLE,
                        tone = WordwayButtonTone.BURNT_ORANGE,
                        compact = true,
                        enabled = !isSaving && decodedBitmap != null,
                        onClick = {
                            if (isAlreadySticker) {
                                cropError =
                                    "Ảnh này đã là nhãn dán tách nền. Hãy chọn ảnh gốc hoặc chụp ảnh mới."
                                return@WordwayPrimaryButton
                            }
                            val targetRect = NormalizedCropRect(centerX = centerX, centerY = centerY, zoom = zoom)
                            scope.launch {
                                isSaving = true
                                cropError = null
                                val result =
                                    try {
                                        var preCropped =
                                            if (targetRect.zoom > ObjectCropGeometry.ZOOM_PRECROP_THRESHOLD) {
                                                withContext(Dispatchers.IO) {
                                                    photoCompressor.prepareZoomedStickerSource(
                                                        sourceUriString = sourcePhotoUri,
                                                        rect = targetRect,
                                                        batterySaver = batterySaver,
                                                    )
                                                }
                                            } else {
                                                null
                                            }
                                        try {
                                            val source = preCropped
                                            if (source != null) {
                                                stickerProcessor.segmentToSticker(
                                                    sourceUriString = source.file.toURI().toString(),
                                                    tapNormalizedX = source.tapNormalizedX,
                                                    tapNormalizedY = source.tapNormalizedY,
                                                    batterySaver = batterySaver,
                                                )
                                            } else {
                                                stickerProcessor.segmentToSticker(
                                                    sourceUriString = sourcePhotoUri,
                                                    tapNormalizedX = targetRect.centerX,
                                                    tapNormalizedY = targetRect.centerY,
                                                    batterySaver = batterySaver,
                                                )
                                            }
                                        } finally {
                                            preCropped?.file?.let { file ->
                                                preCropped = null
                                                withContext(NonCancellable + Dispatchers.IO) {
                                                    runCatching { file.delete() }
                                                }
                                            }
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Throwable) {
                                        StickerCutoutResult(stickerUri = null, usedMagicTouch = false)
                                    } finally {
                                        isSaving = false
                                    }
                                val stickerUri = result.stickerUri
                                if (stickerUri != null) {
                                    onStickerApplied(stickerUri, targetRect)
                                } else {
                                    cropError =
                                        "Chưa tách được viền vật thể rõ ràng. Bạn có thể bấm Cắt ảnh tròn bên dưới."
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    WordwaySecondaryButton(
                        text = "Đặt lại",
                        compact = true,
                        enabled = !isSaving,
                        onClick = {
                            zoom = NormalizedCropRect.DEFAULT_OBJECT_ZOOM
                            centerX = 0.5f
                            centerY = 0.5f
                        },
                        modifier = Modifier.weight(0.75f),
                    )
                    WordwayPrimaryButton(
                        text = if (isSaving) "Đang cắt ảnh..." else "Cắt ảnh tròn",
                        icon = WordwayIconGlyph.CHECK,
                        tone = WordwayButtonTone.SUCCESS,
                        compact = true,
                        enabled = !isSaving && decodedBitmap != null,
                        onClick = {
                            val targetRect = NormalizedCropRect(centerX = centerX, centerY = centerY, zoom = zoom)
                            scope.launch {
                                isSaving = true
                                cropError = null
                                val croppedUri =
                                    try {
                                        withContext(Dispatchers.IO) {
                                            photoCompressor.cropSquareObjectPhoto(
                                                sourceUriString = sourcePhotoUri,
                                                rect = targetRect,
                                                batterySaver = batterySaver,
                                            )
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Throwable) {
                                        null
                                    } finally {
                                        isSaving = false
                                    }
                                if (croppedUri != null) {
                                    onCropApplied(croppedUri, targetRect)
                                } else {
                                    cropError =
                                        "Không thể cắt ảnh này. Hãy thử chỉnh lại vùng chọn hoặc đóng hộp thoại."
                                }
                            }
                        },
                        modifier = Modifier.weight(1.25f),
                    )
                }
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val cropShape = RoundedCornerShape(24.dp)
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(cropShape)
                        .background(WordwayColors.CameraDark)
                        .border(2.dp, WordwayColors.BorderCrisp, cropShape)
                        .onSizeChanged { viewportSize = it }
                        .pointerInput(decodedBitmap) {
                            detectTransformGestures { _, pan, gestureZoom, _ ->
                                val nextZoom =
                                    (zoom * gestureZoom).coerceIn(
                                        NormalizedCropRect.MIN_ZOOM,
                                        NormalizedCropRect.MAX_ZOOM,
                                    )
                                zoom = nextZoom
                                val side = viewportSize.width.coerceAtLeast(1).toFloat()
                                val imgW = decodedBitmap?.width ?: viewportSize.width.coerceAtLeast(1)
                                val imgH = decodedBitmap?.height ?: viewportSize.height.coerceAtLeast(1)
                                val nextCenter =
                                    ObjectCropGeometry.computeNormalizedCropCenter(
                                        currentCenterX = centerX,
                                        currentCenterY = centerY,
                                        panDeltaX = pan.x,
                                        panDeltaY = pan.y,
                                        viewport =
                                            CropViewport(
                                                viewportSidePx = side,
                                                imageWidth = imgW,
                                                imageHeight = imgH,
                                                zoom = nextZoom,
                                            ),
                                    )
                                centerX = nextCenter.centerX
                                centerY = nextCenter.centerY
                            }
                        },
                contentAlignment = Alignment.Center,
            ) {
                val bmp = decodedBitmap
                if (bmp != null) {
                    val sidePx = viewportSize.width.toFloat()
                    val translation =
                        ObjectCropGeometry.computePreviewTranslationPx(
                            centerX = centerX,
                            centerY = centerY,
                            viewport =
                                CropViewport(
                                    viewportSidePx = sidePx,
                                    imageWidth = bmp.width,
                                    imageHeight = bmp.height,
                                    zoom = zoom,
                                ),
                        )
                    Image(
                        bitmap = bmp,
                        contentDescription = "Ảnh vật thể để cắt",
                        contentScale = ContentScale.Crop,
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = zoom
                                    scaleY = zoom
                                    translationX = translation.x
                                    translationY = translation.y
                                },
                    )
                } else {
                    WordwayText(
                        text = "Không tải được ảnh gốc để cắt.",
                        style = WordwayDesign.typography.bodyMedium,
                        color = WordwayColors.InkOnDark,
                    )
                }

                // Circular spotlight mask preview matching Vocab found & Arcade 60s thumbnails
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val radius = size.minDimension * 0.43f
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val circlePath =
                        Path().apply {
                            addOval(
                                androidx.compose.ui.geometry.Rect(
                                    center = center,
                                    radius = radius,
                                ),
                            )
                        }
                    clipPath(circlePath, clipOp = ClipOp.Difference) {
                        drawRect(color = Color.Black.copy(alpha = 0.56f))
                    }
                    drawCircle(
                        color = Color.White.copy(alpha = 0.92f),
                        radius = radius,
                        center = center,
                        style = Stroke(width = 3.dp.toPx()),
                    )
                }
            }

            cropError?.let { msg ->
                WordwayNoticeBanner(text = msg, isError = true)
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(
                    1.0f to "Toàn ảnh 1x",
                    1.45f to "Cận vật 1.5x",
                    2.3f to "Phóng to 2.3x",
                ).forEach { (preset, label) ->
                    val selected = kotlin.math.abs(zoom - preset) < 0.18f
                    WordwayTonalChip(
                        text = label,
                        selected = selected,
                        onClick = {
                            zoom = preset
                            val bmp = decodedBitmap
                            if (bmp != null) {
                                val clamped =
                                    ObjectCropGeometry.computeNormalizedCropCenter(
                                        currentCenterX = centerX,
                                        currentCenterY = centerY,
                                        panDeltaX = 0f,
                                        panDeltaY = 0f,
                                        viewport =
                                            CropViewport(
                                                viewportSidePx = viewportSize.width.coerceAtLeast(1).toFloat(),
                                                imageWidth = bmp.width,
                                                imageHeight = bmp.height,
                                                zoom = preset,
                                            ),
                                    )
                                centerX = clamped.centerX
                                centerY = clamped.centerY
                            }
                        },
                    )
                }
            }
        }
    }
}
