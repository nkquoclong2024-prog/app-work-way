package com.wordway.android.platform

import java.security.MessageDigest
import kotlin.math.min

data class SquareCropSpec(
    val left: Int,
    val top: Int,
    val side: Int,
    val outputSide: Int,
)

/**
 * Pure Kotlin 1:1 square crop geometry and SHA-256 digest helpers shared by Moments
 * privacy blur and photo processing pipelines (PRD §8.3, F-81, F-82).
 */
object AndroidMomentPhotoProcessor {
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
