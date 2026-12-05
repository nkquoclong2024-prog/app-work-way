package com.wordway.android.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import com.wordway.shared.core.moments.SquarePhotoPayload
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.min

data class SquareCropSpec(
    val left: Int,
    val top: Int,
    val side: Int,
    val outputSide: Int,
)

/**
 * Prepares on-device 1:1 square Moment photos with EXIF/GPS stripped and optional
 * privacy blur for faces/license plates prior to upload (PRD §8.3, F-81, F-82).
 */
class AndroidMomentPhotoProcessor(
    private val context: Context,
) {
    fun prepareSquareMomentPhoto(
        sourceUri: Uri,
        applyPrivacyBlur: Boolean = true,
        blurRegionsNormalized: List<FloatArray> = emptyList(),
    ): SquarePhotoPayload? {
        val decoded =
            context.contentResolver.openInputStream(sourceUri)?.use { stream ->
                BitmapFactory.decodeStream(stream)
            } ?: return null

        val spec = computeSquareCropSpec(decoded.width, decoded.height)
        val cropped = Bitmap.createBitmap(decoded, spec.left, spec.top, spec.side, spec.side)
        if (cropped != decoded) {
            decoded.recycle()
        }

        val scaled =
            if (spec.outputSide != spec.side) {
                Bitmap.createScaledBitmap(cropped, spec.outputSide, spec.outputSide, true).also {
                    if (it != cropped) cropped.recycle()
                }
            } else {
                cropped
            }

        val mutable = scaled.copy(Bitmap.Config.ARGB_8888, true)
        if (mutable != scaled) {
            scaled.recycle()
        }

        if (applyPrivacyBlur) {
            val regions =
                if (blurRegionsNormalized.isEmpty()) {
                    emptyList()
                } else {
                    blurRegionsNormalized.mapNotNull { coords ->
                        if (coords.size != 4) {
                            null
                        } else {
                            Rect(
                                (coords[0].coerceIn(0f, 1f) * mutable.width).toInt(),
                                (coords[1].coerceIn(0f, 1f) * mutable.height).toInt(),
                                (coords[2].coerceIn(0f, 1f) * mutable.width).toInt(),
                                (coords[3].coerceIn(0f, 1f) * mutable.height).toInt(),
                            )
                        }
                    }
                }
            regions.forEach { rect -> pixelateRect(mutable, rect) }
        }

        val dir = File(context.filesDir, "moments_photos").apply { mkdirs() }
        val useWebp = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val format = if (useWebp) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.JPEG
        val ext = if (useWebp) "webp" else "jpg"
        val contentType = if (useWebp) "image/webp" else "image/jpeg"
        val outFile = File(dir, "moment-${UUID.randomUUID()}.$ext")

        return try {
            FileOutputStream(outFile).use { out ->
                mutable.compress(format, COMPRESSION_QUALITY, out)
            }
            val bytes = outFile.readBytes()
            val sha256 = sha256Hex(bytes)
            SquarePhotoPayload(
                localUri = outFile.toURI().toString(),
                contentType = contentType,
                widthPx = spec.outputSide,
                heightPx = spec.outputSide,
                byteSize = bytes.size,
                sha256 = sha256,
                exifStripped = true,
                facePlateBlurApplied = applyPrivacyBlur,
                photoBytes = bytes,
            )
        } finally {
            mutable.recycle()
        }
    }

    private fun pixelateRect(
        bitmap: Bitmap,
        rect: Rect,
        blockSize: Int = 16,
    ) {
        val left = rect.left.coerceIn(0, bitmap.width - 1)
        val top = rect.top.coerceIn(0, bitmap.height - 1)
        val right = rect.right.coerceIn(left + 1, bitmap.width)
        val bottom = rect.bottom.coerceIn(top + 1, bitmap.height)
        var y = top
        while (y < bottom) {
            var x = left
            while (x < right) {
                val sampleColor = bitmap.getPixel(x, y)
                val endY = min(y + blockSize, bottom)
                val endX = min(x + blockSize, right)
                for (py in y until endY) {
                    for (px in x until endX) {
                        bitmap.setPixel(px, py, sampleColor)
                    }
                }
                x += blockSize
            }
            y += blockSize
        }
    }

    companion object {
        const val MIN_SQUARE_SIDE_PX = 256
        const val MAX_SQUARE_SIDE_PX = 1080
        const val COMPRESSION_QUALITY = 82

        /** Computes centered 1:1 crop rectangle and clamps output side to [256, 1080] (F-82). */
        fun computeSquareCropSpec(
            width: Int,
            height: Int,
        ): SquareCropSpec {
            require(width > 0 && height > 0) { "Photo width and height must be positive" }
            val side = min(width, height)
            val left = (width - side) / 2
            val top = (height - side) / 2
            val outputSide = side.coerceIn(MIN_SQUARE_SIDE_PX, MAX_SQUARE_SIDE_PX)
            return SquareCropSpec(
                left = left,
                top = top,
                side = side,
                outputSide = outputSide,
            )
        }

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString(separator = "") { b -> "%02x".format(b) }
        }
    }
}
