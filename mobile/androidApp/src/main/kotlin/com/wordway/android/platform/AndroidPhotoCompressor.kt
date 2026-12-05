package com.wordway.android.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

data class PhotoDimensions(
    val width: Int,
    val height: Int,
)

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

        val upright = applyExifRotationIfNeeded(sourceUri, decoded)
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

    private fun applyExifRotationIfNeeded(
        sourceUri: Uri,
        bitmap: Bitmap,
    ): Bitmap {
        val rotationDegrees =
            runCatching {
                context.contentResolver.openInputStream(sourceUri)?.use { stream ->
                    when (
                        ExifInterface(stream).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION,
                            ExifInterface.ORIENTATION_NORMAL,
                        )
                    ) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                } ?: 0f
            }.getOrDefault(0f)

        if (rotationDegrees == 0f) return bitmap
        val matrix = Matrix().apply { postRotate(rotationDegrees) }
        return runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also { rotated ->
                if (rotated != bitmap) bitmap.recycle()
            }
        }.getOrDefault(bitmap)
    }

    companion object {
        const val DEFAULT_MAX_LONG_EDGE_PX = 1080
        const val BATTERY_SAVER_LONG_EDGE_PX = 720
        const val COMPRESSION_QUALITY = 82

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
    }
}
