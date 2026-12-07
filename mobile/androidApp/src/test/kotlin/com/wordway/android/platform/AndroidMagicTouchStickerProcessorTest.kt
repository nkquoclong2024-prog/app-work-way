package com.wordway.android.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidMagicTouchStickerProcessorTest {
    @Test
    fun composeDieCutStickerCreatesTransparentCornersWhiteOutlineAndPreservesObjectColor() {
        val srcW = 100
        val srcH = 100
        val objectColor = 0xFFE65100.toInt() // Warm orange mug
        val bgColor = 0xFF1A237E.toInt() // Deep blue background
        val srcPixels = IntArray(srcW * srcH) { bgColor }
        val maskFloats = FloatArray(srcW * srcH) { 0.05f }

        // Put a 32x32 centered square object in the middle of the frame
        for (y in 34 until 66) {
            for (x in 34 until 66) {
                srcPixels[y * srcW + x] = objectColor
                maskFloats[y * srcW + x] = 0.95f
            }
        }

        val composed =
            MagicTouchStickerCompositor.composeDieCutSticker(
                sourcePixels = srcPixels,
                sourceWidth = srcW,
                sourceHeight = srcH,
                mask = StickerMask(width = srcW, height = srcH, foregroundConfidence = maskFloats),
                outputSizePx = 128,
            )

        assertNotNull(composed)
        assertEquals(128, composed.width)
        assertEquals(128, composed.height)
        assertTrue(composed.foregroundCoverage in 0.08f..0.14f)

        // 1. Corners must be 100% transparent (alpha == 0)
        val topLeftAlpha = (composed.argbPixels[0] ushr 24) and 0xFF
        val topRightAlpha = (composed.argbPixels[127] ushr 24) and 0xFF
        assertEquals(0, topLeftAlpha, "Top-left corner should be fully transparent")
        assertEquals(0, topRightAlpha, "Top-right corner should be fully transparent")

        // 2. Center pixel must preserve the warm orange foreground object (high red, low blue)
        val centerPixel = composed.argbPixels[64 * 128 + 64]
        val centerA = (centerPixel ushr 24) and 0xFF
        val centerR = (centerPixel ushr 16) and 0xFF
        val centerB = centerPixel and 0xFF
        assertEquals(255, centerA)
        assertTrue(centerR > 200, "Expected orange object red channel > 200, got $centerR")
        assertTrue(centerB < 40, "Expected background blue removed, got $centerB")

        // 3. Scanning outward from center must encounter crisp white die-cut sticker outline pixels
        var foundWhiteOutline = false
        for (x in 64 until 128) {
            val px = composed.argbPixels[64 * 128 + x]
            val a = (px ushr 24) and 0xFF
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            if (a > 230 && r > 245 && g > 245 && b > 245) {
                foundWhiteOutline = true
                break
            }
        }
        assertTrue(foundWhiteOutline, "Expected pure-white die-cut sticker border outside object contour")
    }

    @Test
    fun composeDieCutStickerRejectsEmptyOrFullFrameDegenerateMasks() {
        val pixels = IntArray(64 * 64) { 0xFF884422.toInt() }

        val emptyMask = StickerMask(64, 64, FloatArray(64 * 64) { 0.0f })
        assertNull(MagicTouchStickerCompositor.composeDieCutSticker(pixels, 64, 64, emptyMask, outputSizePx = 128))

        val fullMask = StickerMask(64, 64, FloatArray(64 * 64) { 1.0f })
        assertNull(MagicTouchStickerCompositor.composeDieCutSticker(pixels, 64, 64, fullMask, outputSizePx = 128))
    }

    @Test
    fun stickerUriDetectionMatchesTransparentPngStickersOnly() {
        assertTrue(
            MagicTouchStickerCompositor.isStickerPhotoUri("file:///data/user/0/files/photos/sticker-obj-123.png"),
        )
        assertFalse(MagicTouchStickerCompositor.isStickerPhotoUri("file:///data/user/0/files/photos/card-obj-123.jpg"))
        assertFalse(MagicTouchStickerCompositor.isStickerPhotoUri("demo://photos/cup.jpg"))
        assertFalse(MagicTouchStickerCompositor.isStickerPhotoUri(null))
    }
}
