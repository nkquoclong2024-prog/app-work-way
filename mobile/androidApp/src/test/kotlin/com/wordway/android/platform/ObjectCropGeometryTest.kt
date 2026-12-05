package com.wordway.android.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ObjectCropGeometryTest {
    @Test
    fun defaultCenterFocusZoomCropsSquareAroundViewfinderCenter() {
        val crop =
            ObjectCropGeometry.computeSquareCrop(
                width = 1080,
                height = 1920,
                rect = NormalizedCropRect.DEFAULT_CENTER_OBJECT,
            )

        assertTrue(crop.size in 720..760, "Expected ~69% of 1080px short edge, got ${crop.size}")
        assertTrue(kotlin.math.abs(crop.left - (1080 - crop.size) / 2) <= 1)
        assertTrue(kotlin.math.abs(crop.top - (1920 - crop.size) / 2) <= 1)
        assertTrue(crop.left >= 0 && crop.left + crop.size <= 1080)
        assertTrue(crop.top >= 0 && crop.top + crop.size <= 1920)
    }

    @Test
    fun fullFrameZoom1xInscribesLargestSquareInLandscapeAndPortrait() {
        val landscape =
            ObjectCropGeometry.computeSquareCrop(
                width = 1600,
                height = 900,
                rect = NormalizedCropRect(centerX = 0.5f, centerY = 0.5f, zoom = 1.0f),
            )
        assertEquals(900, landscape.size)
        assertEquals(350, landscape.left)
        assertEquals(0, landscape.top)

        val portrait =
            ObjectCropGeometry.computeSquareCrop(
                width = 900,
                height = 1600,
                rect = NormalizedCropRect(centerX = 0.5f, centerY = 0.5f, zoom = 1.0f),
            )
        assertEquals(900, portrait.size)
        assertEquals(0, portrait.left)
        assertEquals(350, portrait.top)
    }

    @Test
    fun extremePanAndZoomAlwaysClampSafelyInsideImageBounds() {
        val topLeftClamp =
            ObjectCropGeometry.computeSquareCrop(
                width = 1000,
                height = 800,
                rect = NormalizedCropRect(centerX = -0.5f, centerY = -0.5f, zoom = 9.0f),
            )
        assertEquals(0, topLeftClamp.left)
        assertEquals(0, topLeftClamp.top)
        assertEquals(200, topLeftClamp.size) // 800 / MAX_ZOOM(4.0)

        val bottomRightClamp =
            ObjectCropGeometry.computeSquareCrop(
                width = 1000,
                height = 800,
                rect = NormalizedCropRect(centerX = 2.0f, centerY = 2.0f, zoom = 0.2f),
            )
        assertEquals(800, bottomRightClamp.size) // clamped to MIN_ZOOM(1.0)
        assertEquals(200, bottomRightClamp.left)
        assertEquals(0, bottomRightClamp.top)
        assertTrue(bottomRightClamp.left + bottomRightClamp.size <= 1000)
        assertTrue(bottomRightClamp.top + bottomRightClamp.size <= 800)
    }
}
