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

    @Test
    fun computeCropInSampleSizeDownsamplesLargePhotosWhilePreservingZoomDetail() {
        // 48MP (8000x6000) photo at default zoom (1.45x) for 960px crop -> needs ~1392px short edge -> sample 4 (1500px)
        assertEquals(
            4,
            AndroidPhotoCompressor.computeCropInSampleSize(
                width = 8000,
                height = 6000,
                targetCropSidePx = AndroidPhotoCompressor.OBJECT_CROP_SIDE_PX,
                zoom = NormalizedCropRect.DEFAULT_OBJECT_ZOOM,
            ),
        )
        // 12MP (4000x3000) photo at 1.0x zoom for 960px crop -> sample 2 (1500px short edge)
        assertEquals(
            2,
            AndroidPhotoCompressor.computeCropInSampleSize(
                width = 4000,
                height = 3000,
                targetCropSidePx = AndroidPhotoCompressor.OBJECT_CROP_SIDE_PX,
                zoom = 1.0f,
            ),
        )
        // High zoom (4.0x) on 4000x3000 needs full native detail -> sample 1
        assertEquals(
            1,
            AndroidPhotoCompressor.computeCropInSampleSize(
                width = 4000,
                height = 3000,
                targetCropSidePx = AndroidPhotoCompressor.OBJECT_CROP_SIDE_PX,
                zoom = NormalizedCropRect.MAX_ZOOM,
            ),
        )
        // Battery saver (720px crop) on 4000x3000 at 1.45x -> needs ~1044px -> sample 2 (1500px short edge)
        assertEquals(
            2,
            AndroidPhotoCompressor.computeCropInSampleSize(
                width = 4000,
                height = 3000,
                targetCropSidePx = AndroidPhotoCompressor.BATTERY_SAVER_LONG_EDGE_PX,
                zoom = NormalizedCropRect.DEFAULT_OBJECT_ZOOM,
            ),
        )
    }

    @Test
    fun exifOrientationTransformMapsAllRotationsAndMirrorsAccurately() {
        assertEquals(ExifTransform(0f, false), ExifOrientationPolicy.transformFor(1))
        assertEquals(ExifTransform(90f, false), ExifOrientationPolicy.transformFor(6))
        assertEquals(ExifTransform(180f, false), ExifOrientationPolicy.transformFor(3))
        assertEquals(ExifTransform(270f, false), ExifOrientationPolicy.transformFor(8))
        assertEquals(ExifTransform(0f, true), ExifOrientationPolicy.transformFor(2))
        assertEquals(ExifTransform(90f, true), ExifOrientationPolicy.transformFor(5))
        assertEquals(ExifTransform(180f, true), ExifOrientationPolicy.transformFor(4))
        assertEquals(ExifTransform(270f, true), ExifOrientationPolicy.transformFor(7))
    }
}
