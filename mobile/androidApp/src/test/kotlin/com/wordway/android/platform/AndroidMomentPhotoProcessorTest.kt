package com.wordway.android.platform

import com.wordway.shared.core.moments.MomentVisibility
import com.wordway.shared.core.moments.SquarePhotoPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AndroidMomentPhotoProcessorTest {
    @Test
    fun `computeSquareCropSpec center-crops landscape and portrait photos and clamps to 256-1080px`() {
        val landscape = AndroidMomentPhotoProcessor.computeSquareCropSpec(width = 4000, height = 3000)
        assertEquals(500, landscape.left)
        assertEquals(0, landscape.top)
        assertEquals(3000, landscape.side)
        assertEquals(1080, landscape.outputSide)

        val portrait = AndroidMomentPhotoProcessor.computeSquareCropSpec(width = 600, height = 800)
        assertEquals(0, portrait.left)
        assertEquals(100, portrait.top)
        assertEquals(600, portrait.side)
        assertEquals(600, portrait.outputSide)

        val tiny = AndroidMomentPhotoProcessor.computeSquareCropSpec(width = 180, height = 240)
        assertEquals(256, tiny.outputSide)
    }

    @Test
    fun `sha256Hex returns 64-char lowercase digest passing SquarePhotoPayload validation`() {
        val digest = AndroidMomentPhotoProcessor.sha256Hex("wordway-moment-photo".encodeToByteArray())
        assertEquals(64, digest.length)

        val payload =
            SquarePhotoPayload(
                localUri = "file:///photos/moment.webp",
                contentType = "image/webp",
                widthPx = 1080,
                heightPx = 1080,
                byteSize = 32_768,
                sha256 = digest,
                exifStripped = true,
                facePlateBlurApplied = true,
            )
        assertNull(payload.validateFor(MomentVisibility.DIRECT))
        assertNull(payload.validateFor(MomentVisibility.PUBLIC))

        val noBlurPublic = payload.copy(facePlateBlurApplied = false)
        assertNotNull(noBlurPublic.validateFor(MomentVisibility.PUBLIC))
    }
}
