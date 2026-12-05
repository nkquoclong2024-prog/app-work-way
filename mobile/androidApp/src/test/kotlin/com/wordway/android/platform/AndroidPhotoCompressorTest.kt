package com.wordway.android.platform

import kotlin.test.Test
import kotlin.test.assertEquals

class AndroidPhotoCompressorTest {
    @Test
    fun downscalesLandscapeAndPortraitPhotosToMax1080PxLongEdge() {
        assertEquals(
            PhotoDimensions(1080, 810),
            AndroidPhotoCompressor.computeTargetDimensions(4000, 3000),
        )
        assertEquals(
            PhotoDimensions(608, 1080),
            AndroidPhotoCompressor.computeTargetDimensions(2250, 4000),
        )
        assertEquals(
            PhotoDimensions(800, 600),
            AndroidPhotoCompressor.computeTargetDimensions(800, 600),
        )
    }

    @Test
    fun batterySaverCapsLongEdgeAt720PxAndComputesPowerOfTwoInSampleSize() {
        assertEquals(
            PhotoDimensions(720, 540),
            AndroidPhotoCompressor.computeTargetDimensions(
                width = 4000,
                height = 3000,
                maxLongEdgePx = AndroidPhotoCompressor.BATTERY_SAVER_LONG_EDGE_PX,
            ),
        )
        assertEquals(2, AndroidPhotoCompressor.computeInSampleSize(4000, 3000, 1080))
        assertEquals(1, AndroidPhotoCompressor.computeInSampleSize(1080, 810, 1080))
    }
}
