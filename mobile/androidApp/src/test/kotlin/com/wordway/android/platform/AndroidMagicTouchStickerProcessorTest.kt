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

    @Test
    fun resolveForegroundConfidenceMaskInvertsSegmentBackSingleChannelPolarity() {
        val w = 60
        val h = 60
        // Simulate magic_touch.tflite `--output=segment_back`: background = 0.95f, tapped center object = 0.08f
        val invertedMask = FloatArray(w * h) { 0.95f }
        for (y in 20 until 40) {
            for (x in 20 until 40) {
                invertedMask[y * w + x] = 0.08f
            }
        }

        val resolved =
            MagicTouchStickerCompositor.resolveForegroundConfidenceMask(
                rawMask = invertedMask,
                width = w,
                height = h,
                tapNormalizedX = 0.5f,
                tapNormalizedY = 0.5f,
                channelCount = 1,
            )

        assertTrue(resolved[30 * w + 30] > 0.90f, "Tapped center must be flipped to high foreground confidence")
        assertTrue(resolved[0] < 0.10f, "Border corners must be flipped to low background confidence")

        // Normal foreground-high single-channel mask stays untouched
        val normalMask = FloatArray(w * h) { 0.05f }
        for (y in 20 until 40) {
            for (x in 20 until 40) {
                normalMask[y * w + x] = 0.92f
            }
        }
        val unchanged =
            MagicTouchStickerCompositor.resolveForegroundConfidenceMask(
                rawMask = normalMask,
                width = w,
                height = h,
                tapNormalizedX = 0.5f,
                tapNormalizedY = 0.5f,
                channelCount = 1,
            )
        assertTrue(unchanged[30 * w + 30] > 0.90f)
        assertTrue(unchanged[0] < 0.10f)

        // Multi-channel mask (channel 1 already foreground) is never inverted
        val multiChannel =
            MagicTouchStickerCompositor.resolveForegroundConfidenceMask(
                rawMask = invertedMask,
                width = w,
                height = h,
                tapNormalizedX = 0.5f,
                tapNormalizedY = 0.5f,
                channelCount = 2,
            )
        assertEquals(0.08f, multiChannel[30 * w + 30])
    }

    @Test
    fun selectAndProjectSubjectMaskPicksTappedSubjectOrFallsBackToForegroundMask() {
        val imgW = 100
        val imgH = 100
        val leftSubject =
            SubjectCandidateMask(
                startX = 5,
                startY = 20,
                width = 25,
                height = 40,
                confidenceMask = FloatArray(25 * 40) { 0.95f },
            )
        val rightSubject =
            SubjectCandidateMask(
                startX = 60,
                startY = 25,
                width = 30,
                height = 45,
                confidenceMask = FloatArray(30 * 45) { 0.92f },
            )
        val combinedFg = FloatArray(imgW * imgH) { 0.02f }
        for (y in 40 until 60) {
            for (x in 40 until 60) {
                combinedFg[y * imgW + x] = 0.90f
            }
        }

        // Tap inside rightSubject -> projects ONLY rightSubject into full 100x100 mask
        val pickedRight =
            MagicTouchStickerCompositor.selectAndProjectSubjectMask(
                imageWidth = imgW,
                imageHeight = imgH,
                tapNormalizedX = 0.75f,
                tapNormalizedY = 0.45f,
                subjects = listOf(leftSubject, rightSubject),
                foregroundMask = combinedFg,
            )
        assertNotNull(pickedRight)
        assertTrue(pickedRight.foregroundConfidence[45 * imgW + 75] > 0.90f)
        assertEquals(0f, pickedRight.foregroundConfidence[35 * imgW + 15])

        // Tap outside both subject boxes -> falls back to full foregroundConfidenceMask
        val pickedFallback =
            MagicTouchStickerCompositor.selectAndProjectSubjectMask(
                imageWidth = imgW,
                imageHeight = imgH,
                tapNormalizedX = 0.50f,
                tapNormalizedY = 0.50f,
                subjects = listOf(leftSubject, rightSubject),
                foregroundMask = combinedFg,
            )
        assertNotNull(pickedFallback)
        assertTrue(pickedFallback.foregroundConfidence[50 * imgW + 50] > 0.85f)
    }

    @Test
    fun composeDieCutStickerAcceptsSlenderObjectsAboveWidenedMinCoverage() {
        val w = 100
        val h = 100
        val pixels = IntArray(w * h) { 0xFF222222.toInt() }
        val mask = FloatArray(w * h) { 0.02f }
        // 8x10 slender object = 0.8% coverage (above widened 0.5% floor, previously rejected at 1.2%)
        for (y in 45 until 55) {
            for (x in 46 until 54) {
                pixels[y * w + x] = 0xFFFF6D00.toInt()
                mask[y * w + x] = 0.85f
            }
        }
        val composed =
            MagicTouchStickerCompositor.composeDieCutSticker(
                sourcePixels = pixels,
                sourceWidth = w,
                sourceHeight = h,
                mask = StickerMask(w, h, mask),
                outputSizePx = 128,
            )
        assertNotNull(composed)
        assertTrue(composed.foregroundCoverage in 0.006f..0.011f)
    }
}
