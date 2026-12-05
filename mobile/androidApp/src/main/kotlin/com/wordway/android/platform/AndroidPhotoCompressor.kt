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

        val target = computeTargetDimensions(decoded.width, decoded.height, maxEdge)
        val scaled =
            if (target.width != decoded.width || target.height != decoded.height) {
                Bitmap.createScaledBitmap(decoded, target.width, target.height, true).also {
                    if (it != decoded) decoded.recycle()
                }
            } else {
                decoded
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
