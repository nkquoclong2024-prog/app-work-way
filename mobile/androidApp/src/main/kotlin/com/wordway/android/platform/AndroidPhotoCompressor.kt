package com.wordway.android.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class PhotoDimensions(
    val width: Int,
    val height: Int,
)

data class NormalizedCropRect(
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val zoom: Float = DEFAULT_OBJECT_ZOOM,
) {
    companion object {
        const val MIN_ZOOM = 1.0f
        const val MAX_ZOOM = 4.0f
        const val DEFAULT_OBJECT_ZOOM = 1.45f
        val DEFAULT_CENTER_OBJECT = NormalizedCropRect(centerX = 0.5f, centerY = 0.5f, zoom = DEFAULT_OBJECT_ZOOM)
    }
}

data class SquarePixelCropRect(
    val left: Int,
    val top: Int,
    val size: Int,
)

data class CropPanCenter(
    val centerX: Float,
    val centerY: Float,
)

data class CropTranslationPx(
    val x: Float,
    val y: Float,
)

data class CropViewport(
    val viewportSidePx: Float,
    val imageWidth: Int,
    val imageHeight: Int,
    val zoom: Float,
)

data class ZoomedStickerSource(
    val file: File,
    val tapNormalizedX: Float,
    val tapNormalizedY: Float,
)

private data class CropViewportMetrics(
    val safeW: Float,
    val safeH: Float,
    val shortEdge: Float,
    val clampedZoom: Float,
    val renderedW: Float,
    val renderedH: Float,
)

object ObjectCropGeometry {
    const val ZOOM_PRECROP_THRESHOLD = 1.15f
    const val DEFAULT_CONTEXT_MARGIN = 0.25f

    private fun computeViewportMetrics(viewport: CropViewport): CropViewportMetrics {
        val safeSide = viewport.viewportSidePx.coerceAtLeast(1f)
        val safeW = viewport.imageWidth.coerceAtLeast(1).toFloat()
        val safeH = viewport.imageHeight.coerceAtLeast(1).toFloat()
        val shortEdge = min(safeW, safeH)
        val clampedZoom = viewport.zoom.coerceIn(NormalizedCropRect.MIN_ZOOM, NormalizedCropRect.MAX_ZOOM)
        val baseScale = safeSide / shortEdge
        return CropViewportMetrics(
            safeW = safeW,
            safeH = safeH,
            shortEdge = shortEdge,
            clampedZoom = clampedZoom,
            renderedW = safeW * baseScale,
            renderedH = safeH * baseScale,
        )
    }

    fun computeSquareCrop(
        width: Int,
        height: Int,
        rect: NormalizedCropRect = NormalizedCropRect.DEFAULT_CENTER_OBJECT,
    ): SquarePixelCropRect {
        require(width > 0 && height > 0) { "Image dimensions must be positive" }
        val shortEdge = min(width, height)
        val clampedZoom = rect.zoom.coerceIn(NormalizedCropRect.MIN_ZOOM, NormalizedCropRect.MAX_ZOOM)
        val cropSize = (shortEdge / clampedZoom).roundToInt().coerceIn(1, shortEdge)
        val cx = (rect.centerX.coerceIn(0f, 1f) * width).roundToInt()
        val cy = (rect.centerY.coerceIn(0f, 1f) * height).roundToInt()
        val left = (cx - cropSize / 2).coerceIn(0, width - cropSize)
        val top = (cy - cropSize / 2).coerceIn(0, height - cropSize)
        return SquarePixelCropRect(left = left, top = top, size = cropSize)
    }

    /**
     * Maps a screen-space pan delta over a square `ContentScale.Crop` viewport into exact
     * normalized `(centerX, centerY)` coordinates for any portrait or landscape aspect ratio.
     */
    fun computeNormalizedCropCenter(
        currentCenterX: Float,
        currentCenterY: Float,
        panDeltaX: Float,
        panDeltaY: Float,
        viewport: CropViewport,
    ): CropPanCenter {
        val metrics = computeViewportMetrics(viewport)
        val rawX = currentCenterX - (panDeltaX / (metrics.renderedW * metrics.clampedZoom))
        val rawY = currentCenterY - (panDeltaY / (metrics.renderedH * metrics.clampedZoom))

        val halfNormW = (metrics.shortEdge / (2f * metrics.clampedZoom)) / metrics.safeW
        val halfNormH = (metrics.shortEdge / (2f * metrics.clampedZoom)) / metrics.safeH
        val minCx = halfNormW.coerceIn(0.05f, 0.5f)
        val maxCx = (1f - halfNormW).coerceIn(0.5f, 0.95f)
        val minCy = halfNormH.coerceIn(0.05f, 0.5f)
        val maxCy = (1f - halfNormH).coerceIn(0.5f, 0.95f)

        return CropPanCenter(
            centerX = rawX.coerceIn(minCx, maxCx),
            centerY = rawY.coerceIn(minCy, maxCy),
        )
    }

    fun computePreviewTranslationPx(
        centerX: Float,
        centerY: Float,
        viewport: CropViewport,
    ): CropTranslationPx {
        val metrics = computeViewportMetrics(viewport)
        return CropTranslationPx(
            x = (0.5f - centerX) * metrics.renderedW * metrics.clampedZoom,
            y = (0.5f - centerY) * metrics.renderedH * metrics.clampedZoom,
        )
    }

    /**
     * Computes an expanded square pre-crop around the zoomed spotlight (`+25%` context margin)
     * whenever `rect.zoom > 1.15f` so subject segmentation focuses cleanly on the framed object.
     */
    fun computeZoomedPreCropRect(
        width: Int,
        height: Int,
        rect: NormalizedCropRect,
        contextMargin: Float = DEFAULT_CONTEXT_MARGIN,
    ): SquarePixelCropRect? {
        if (width <= 0 || height <= 0 || rect.zoom <= ZOOM_PRECROP_THRESHOLD) return null
        val spotlight = computeSquareCrop(width = width, height = height, rect = rect)
        val shortEdge = min(width, height)
        val expandedSize =
            (spotlight.size * (1f + contextMargin.coerceAtLeast(0f)))
                .roundToInt()
                .coerceIn(spotlight.size, shortEdge)
        val cx = (rect.centerX.coerceIn(0f, 1f) * width).roundToInt()
        val cy = (rect.centerY.coerceIn(0f, 1f) * height).roundToInt()
        val left = (cx - expandedSize / 2).coerceIn(0, width - expandedSize)
        val top = (cy - expandedSize / 2).coerceIn(0, height - expandedSize)
        return SquarePixelCropRect(left = left, top = top, size = expandedSize)
    }

    /**
     * Remaps the user's framed `(centerX, centerY)` into normalized coordinates inside a clamped
     * pre-crop rectangle so edge-clamped spotlights still probe the exact object center.
     */
    fun computeRemappedTapInCrop(
        width: Int,
        height: Int,
        crop: SquarePixelCropRect,
        rect: NormalizedCropRect,
    ): CropPanCenter {
        if (width <= 0 || height <= 0 || crop.size <= 0) {
            return CropPanCenter(centerX = 0.5f, centerY = 0.5f)
        }
        val absX = rect.centerX.coerceIn(0f, 1f) * width.toFloat()
        val absY = rect.centerY.coerceIn(0f, 1f) * height.toFloat()
        val mappedX = ((absX - crop.left.toFloat()) / crop.size.toFloat()).coerceIn(0.05f, 0.95f)
        val mappedY = ((absY - crop.top.toFloat()) / crop.size.toFloat()).coerceIn(0.05f, 0.95f)
        return CropPanCenter(centerX = mappedX, centerY = mappedY)
    }
}

/**
 * Compresses captured/picked photos on-device to <= 1080px long edge (or <= 720px under
 * BatterySaver F-31) and strips all EXIF/GPS metadata by re-encoding fresh pixels (F-22).
 */
class AndroidPhotoCompressor(
    private val context: Context,
) {
    fun compressAndStripExif(
        sourceUri: Uri,
        batterySaver: Boolean = false,
    ): String? {
        val maxEdge = if (batterySaver) BATTERY_SAVER_LONG_EDGE_PX else DEFAULT_MAX_LONG_EDGE_PX

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(sourceUri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null
        }

        val decodeOpts =
            BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxEdge)
            }
        val decoded =
            context.contentResolver.openInputStream(sourceUri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return null

        val upright = AndroidBitmapLoader.applyExifRotationForContentUri(context, sourceUri, decoded)
        val target = computeTargetDimensions(upright.width, upright.height, maxEdge)
        val scaled =
            if (target.width != upright.width || target.height != upright.height) {
                Bitmap.createScaledBitmap(upright, target.width, target.height, true).also {
                    if (it != upright) upright.recycle()
                }
            } else {
                upright
            }

        val photosDir = File(context.filesDir, "photos").apply { mkdirs() }
        val format =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                Bitmap.CompressFormat.JPEG
            }
        val ext = if (format == Bitmap.CompressFormat.JPEG) "jpg" else "webp"
        val outFile = File(photosDir, "photo-${UUID.randomUUID()}.$ext")

        return try {
            FileOutputStream(outFile).use { out ->
                scaled.compress(format, COMPRESSION_QUALITY, out)
            }
            outFile.toURI().toString()
        } finally {
            scaled.recycle()
        }
    }

    /**
     * Crops a clean 1:1 EXIF-stripped object photo centered around [rect] (defaults to ~69% center
     * focus matching the Point & Speak viewfinder guide) encoded as standard JPEG for instant
     * compatibility across Cards, Arcade 60s, Moments, and LiteRT-LM vision inference.
     */
    fun cropSquareObjectPhoto(
        sourceUriString: String,
        rect: NormalizedCropRect = NormalizedCropRect.DEFAULT_CENTER_OBJECT,
        batterySaver: Boolean = false,
    ): String? {
        val trimmed = sourceUriString.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("demo://", ignoreCase = true)) {
            return null
        }
        val maxEdge = if (batterySaver) BATTERY_SAVER_LONG_EDGE_PX else OBJECT_CROP_SIDE_PX
        val upright =
            AndroidBitmapLoader.decodeDownsampledUpright(
                context = context,
                sourceUriString = trimmed,
                maxLongEdgePx = maxEdge,
                sampleSizeCalculator = { width, height ->
                    computeCropInSampleSize(
                        width = width,
                        height = height,
                        targetCropSidePx = maxEdge,
                        zoom = rect.zoom,
                    )
                },
            ) ?: return null

        val crop = ObjectCropGeometry.computeSquareCrop(upright.width, upright.height, rect)
        val cropped = Bitmap.createBitmap(upright, crop.left, crop.top, crop.size, crop.size)
        if (cropped !== upright) {
            upright.recycle()
        }
        val scaled =
            if (cropped.width > maxEdge) {
                Bitmap.createScaledBitmap(cropped, maxEdge, maxEdge, true).also {
                    if (it !== cropped) cropped.recycle()
                }
            } else {
                cropped
            }

        val photosDir = File(context.filesDir, PHOTOS_DIR_NAME).apply { mkdirs() }
        val outFile = File(photosDir, "card-obj-${UUID.randomUUID()}.jpg")
        return try {
            FileOutputStream(outFile).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, OBJECT_CROP_JPEG_QUALITY, out)
            }
            outFile.toURI().toString()
        } finally {
            scaled.recycle()
        }
    }

    /**
     * Pre-crops a zoomed photo into a temporary cache JPEG around the spotlight (`+25%` context)
     * for focused sticker segmentation; caller deletes the returned file once segmentation finishes.
     */
    fun prepareZoomedStickerSource(
        sourceUriString: String,
        rect: NormalizedCropRect,
        batterySaver: Boolean = false,
    ): ZoomedStickerSource? {
        if (rect.zoom <= ObjectCropGeometry.ZOOM_PRECROP_THRESHOLD) return null
        val trimmed = sourceUriString.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("demo://", ignoreCase = true)) return null
        val maxEdge = if (batterySaver) BATTERY_SAVER_LONG_EDGE_PX else DEFAULT_MAX_LONG_EDGE_PX
        val upright =
            AndroidBitmapLoader.decodeDownsampledUpright(
                context = context,
                sourceUriString = trimmed,
                maxLongEdgePx = maxEdge,
            ) ?: return null
        val remappedTap: CropPanCenter
        var cropped: Bitmap? = null
        try {
            val preCrop =
                ObjectCropGeometry.computeZoomedPreCropRect(
                    width = upright.width,
                    height = upright.height,
                    rect = rect,
                ) ?: return null
            remappedTap =
                ObjectCropGeometry.computeRemappedTapInCrop(
                    width = upright.width,
                    height = upright.height,
                    crop = preCrop,
                    rect = rect,
                )
            cropped = Bitmap.createBitmap(upright, preCrop.left, preCrop.top, preCrop.size, preCrop.size)
        } finally {
            if (cropped !== upright) {
                upright.recycle()
            }
        }
        val croppedBitmap = cropped ?: return null
        val cacheDir = File(context.cacheDir, STICKER_PRECROP_CACHE_DIR).apply { mkdirs() }
        val tempFile = File(cacheDir, "precrop-${UUID.randomUUID()}.jpg")
        var succeeded = false
        return try {
            val encoded =
                FileOutputStream(tempFile).use { out ->
                    croppedBitmap.compress(Bitmap.CompressFormat.JPEG, OBJECT_CROP_JPEG_QUALITY, out)
                }
            if (!encoded) {
                null
            } else {
                succeeded = true
                ZoomedStickerSource(
                    file = tempFile,
                    tapNormalizedX = remappedTap.centerX,
                    tapNormalizedY = remappedTap.centerY,
                )
            }
        } finally {
            croppedBitmap.recycle()
            if (!succeeded) {
                runCatching { tempFile.delete() }
            }
        }
    }

    fun pruneOrphanedPhotos(
        retainedUris: Set<String>,
        maxFiles: Int = MAX_ORPHAN_PHOTOS_RETAINED,
        maxAgeMs: Long = TempMediaCachePruner.DEFAULT_MAX_AGE_MS,
    ): Int {
        val photosDir = File(context.filesDir, PHOTOS_DIR_NAME)
        val protected = TempMediaCachePruner.canonicalPathsForUris(retainedUris)
        val prunedRaw =
            TempMediaCachePruner.pruneDirectory(
                directory = photosDir,
                maxFiles = maxFiles,
                maxAgeMs = maxAgeMs,
                prefixFilter = "photo-",
                protectedPaths = protected,
            )
        val prunedCrops =
            TempMediaCachePruner.pruneDirectory(
                directory = photosDir,
                maxFiles = maxFiles,
                maxAgeMs = maxAgeMs,
                prefixFilter = "card-obj-",
                protectedPaths = protected,
            )
        val prunedPreCrops =
            TempMediaCachePruner.pruneDirectory(
                directory = File(context.cacheDir, STICKER_PRECROP_CACHE_DIR),
                maxFiles = 4,
                maxAgeMs = maxAgeMs,
                prefixFilter = "precrop-",
            )
        return prunedRaw + prunedCrops + prunedPreCrops
    }

    fun deleteUnreferencedPhoto(
        uriString: String?,
        retainedUris: Set<String> = emptySet(),
    ) {
        val file = TempMediaCachePruner.resolveLocalFile(uriString) ?: return
        val photosDir = File(context.filesDir, PHOTOS_DIR_NAME)
        val dirCanonical = runCatching { photosDir.canonicalPath }.getOrNull() ?: return
        val fileCanonical = runCatching { file.canonicalPath }.getOrNull() ?: return
        if (!fileCanonical.startsWith("$dirCanonical${File.separator}")) return
        if (fileCanonical in TempMediaCachePruner.canonicalPathsForUris(retainedUris)) return
        runCatching { file.delete() }
    }

    companion object {
        private const val PHOTOS_DIR_NAME = "photos"
        private const val STICKER_PRECROP_CACHE_DIR = "sticker_precrop"
        private const val MAX_ORPHAN_PHOTOS_RETAINED = 40
        const val DEFAULT_MAX_LONG_EDGE_PX = 1080
        const val BATTERY_SAVER_LONG_EDGE_PX = 720
        const val OBJECT_CROP_SIDE_PX = 960
        const val COMPRESSION_QUALITY = 82
        const val OBJECT_CROP_JPEG_QUALITY = 88

        fun computeTargetDimensions(
            width: Int,
            height: Int,
            maxLongEdgePx: Int = DEFAULT_MAX_LONG_EDGE_PX,
        ): PhotoDimensions {
            require(width > 0 && height > 0 && maxLongEdgePx > 0) {
                "Dimensions and maxLongEdgePx must be positive"
            }
            val longEdge = max(width, height)
            if (longEdge <= maxLongEdgePx) {
                return PhotoDimensions(width = width, height = height)
            }
            val scale = maxLongEdgePx.toDouble() / longEdge.toDouble()
            return PhotoDimensions(
                width = (width * scale).roundToInt().coerceAtLeast(1),
                height = (height * scale).roundToInt().coerceAtLeast(1),
            )
        }

        fun computeInSampleSize(
            width: Int,
            height: Int,
            maxLongEdgePx: Int = DEFAULT_MAX_LONG_EDGE_PX,
        ): Int {
            var sample = 1
            var currentLongEdge = max(width, height)
            while (currentLongEdge / 2 >= maxLongEdgePx) {
                sample *= 2
                currentLongEdge /= 2
            }
            return sample
        }

        fun computeCropInSampleSize(
            width: Int,
            height: Int,
            targetCropSidePx: Int = OBJECT_CROP_SIDE_PX,
            zoom: Float = NormalizedCropRect.DEFAULT_OBJECT_ZOOM,
        ): Int {
            val shortEdge = min(width, height)
            if (shortEdge <= 0 || targetCropSidePx <= 0) return 1
            val clampedZoom = zoom.coerceIn(NormalizedCropRect.MIN_ZOOM, NormalizedCropRect.MAX_ZOOM)
            val requiredShortEdge = (targetCropSidePx * clampedZoom).roundToInt().coerceAtLeast(targetCropSidePx)
            var sample = 1
            var currentShortEdge = shortEdge
            while (currentShortEdge / 2 >= requiredShortEdge) {
                sample *= 2
                currentShortEdge /= 2
            }
            return sample
        }
    }
}
