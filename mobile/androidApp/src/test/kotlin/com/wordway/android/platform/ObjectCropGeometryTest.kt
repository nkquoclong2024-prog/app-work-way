package com.wordway.android.platform

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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

    @Test
    fun computeNormalizedCropCenterMapsPortraitAspectRatiosWithZeroDrift() {
        // 3:4 portrait (900x1200) inside 300x300 ContentScale.Crop box -> renderedW=300, renderedH=400
        val portrait34Viewport =
            CropViewport(
                viewportSidePx = 300f,
                imageWidth = 900,
                imageHeight = 1200,
                zoom = 2.0f,
            )
        val portrait34 =
            ObjectCropGeometry.computeNormalizedCropCenter(
                currentCenterX = 0.5f,
                currentCenterY = 0.5f,
                panDeltaX = 0f,
                panDeltaY = -80f, // drag image up by 80px at zoom=2.0 -> deltaY = +80 / (400 * 2) = +0.10
                viewport = portrait34Viewport,
            )
        assertTrue(abs(portrait34.centerX - 0.5f) < 1e-4f)
        assertTrue(
            abs(portrait34.centerY - 0.60f) < 1e-4f,
            "3:4 portrait vertical pan expected 0.60, got ${portrait34.centerY}",
        )
        val tx34 =
            ObjectCropGeometry.computePreviewTranslationPx(
                centerX = portrait34.centerX,
                centerY = portrait34.centerY,
                viewport = portrait34Viewport,
            )
        assertTrue(abs(tx34.y - (-80f)) < 1e-3f, "Inverse preview translation must match exact -80px pan")

        // 9:16 portrait (900x1600) inside 360x360 box -> renderedW=360, renderedH=640
        val portrait916Viewport =
            CropViewport(
                viewportSidePx = 360f,
                imageWidth = 900,
                imageHeight = 1600,
                zoom = 1.0f,
            )
        val portrait916 =
            ObjectCropGeometry.computeNormalizedCropCenter(
                currentCenterX = 0.5f,
                currentCenterY = 0.5f,
                panDeltaX = 0f,
                panDeltaY = 128f, // drag image down by 128px at zoom=1.0 -> deltaY = -128 / 640 = -0.20 -> 0.30
                viewport = portrait916Viewport,
            )
        assertTrue(abs(portrait916.centerX - 0.5f) < 1e-4f, "At zoom=1.0 portrait X must stay locked to 0.5")
        assertTrue(
            abs(portrait916.centerY - 0.30f) < 1e-4f,
            "9:16 portrait vertical pan expected 0.30, got ${portrait916.centerY}",
        )
        val tx916 =
            ObjectCropGeometry.computePreviewTranslationPx(
                centerX = portrait916.centerX,
                centerY = portrait916.centerY,
                viewport = portrait916Viewport,
            )
        assertTrue(abs(tx916.y - 128f) < 1e-3f)
    }

    @Test
    fun computeZoomedPreCropRectSkipsUnzoomedAndAddsContextMarginWhenZoomed() {
        assertNull(
            ObjectCropGeometry.computeZoomedPreCropRect(
                width = 1080,
                height = 1920,
                rect = NormalizedCropRect(centerX = 0.5f, centerY = 0.5f, zoom = 1.0f),
            ),
        )
        assertNull(
            ObjectCropGeometry.computeZoomedPreCropRect(
                width = 1080,
                height = 1920,
                rect = NormalizedCropRect(centerX = 0.5f, centerY = 0.5f, zoom = 1.15f),
            ),
        )

        val zoom2x = NormalizedCropRect(centerX = 0.5f, centerY = 0.5f, zoom = 2.0f)
        val baseCrop = ObjectCropGeometry.computeSquareCrop(width = 1000, height = 1600, rect = zoom2x)
        val preCrop = ObjectCropGeometry.computeZoomedPreCropRect(width = 1000, height = 1600, rect = zoom2x)
        assertNotNull(preCrop)
        assertEquals(500, baseCrop.size)
        assertEquals(625, preCrop.size) // +25% context margin
        assertTrue(preCrop.left >= 0 && preCrop.left + preCrop.size <= 1000)
        assertTrue(preCrop.top >= 0 && preCrop.top + preCrop.size <= 1600)

        // Near-edge spotlight clamps cleanly inside image bounds and remaps tap off (0.5, 0.5)
        val edgeRect = NormalizedCropRect(centerX = 0.92f, centerY = 0.95f, zoom = 2.5f)
        val edgePreCrop =
            ObjectCropGeometry.computeZoomedPreCropRect(
                width = 1000,
                height = 1600,
                rect = edgeRect,
            )
        assertNotNull(edgePreCrop)
        assertTrue(edgePreCrop.left >= 0 && edgePreCrop.left + edgePreCrop.size <= 1000)
        assertTrue(edgePreCrop.top >= 0 && edgePreCrop.top + edgePreCrop.size <= 1600)

        val remappedCenter =
            ObjectCropGeometry.computeRemappedTapInCrop(
                width = 1000,
                height = 1600,
                crop = preCrop,
                rect = zoom2x,
            )
        assertTrue(abs(remappedCenter.centerX - 0.5f) < 1e-2f)
        assertTrue(abs(remappedCenter.centerY - 0.5f) < 1e-2f)

        val remappedEdge =
            ObjectCropGeometry.computeRemappedTapInCrop(
                width = 1000,
                height = 1600,
                crop = edgePreCrop,
                rect = edgeRect,
            )
        assertTrue(
            abs(remappedEdge.centerX - 0.84f) < 1e-2f,
            "Edge-clamped X tap must remap to ~0.84 inside 500px pre-crop, got ${remappedEdge.centerX}",
        )
        assertTrue(
            abs(remappedEdge.centerY - 0.84f) < 1e-2f,
            "Edge-clamped Y tap must remap to ~0.84 inside 500px pre-crop, got ${remappedEdge.centerY}",
        )
    }
}
