package com.wordway.android.platform

import com.wordway.shared.core.moments.MomentVisibility
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidPrivacyBlurProcessorTest {
    @Test
    fun `expandAndClamp pads face bounds and clamps strictly inside image dimensions`() {
        val raw = PixelRect(left = 10, top = 5, right = 110, bottom = 105)
        val expanded = PrivacyBlurEngine.expandAndClamp(raw, imageWidth = 120, imageHeight = 120, paddingRatio = 0.15f)

        assertEquals(0, expanded.left)
        assertEquals(0, expanded.top)
        assertEquals(120, expanded.right)
        assertEquals(120, expanded.bottom)
    }

    @Test
    fun `mergeOverlappingRegions combines intersecting boxes while keeping disjoint regions separate`() {
        val faceA = PixelRect(left = 40, top = 40, right = 120, bottom = 120)
        val faceOverlap = PixelRect(left = 90, top = 70, right = 160, bottom = 150)
        val plateLower = PixelRect(left = 100, top = 320, right = 240, bottom = 370)

        val merged =
            PrivacyBlurEngine.mergeOverlappingRegions(
                regions = listOf(faceA, faceOverlap, plateLower),
                imageWidth = 400,
                imageHeight = 400,
            )

        assertEquals(2, merged.size)
        assertTrue(merged.any { it == PixelRect(40, 40, 160, 150) })
        assertTrue(merged.any { it == plateLower })
    }

    @Test
    fun `pixelateRegions averages pixels inside target rects and leaves outside pixels untouched`() {
        val width = 16
        val height = 16
        val pixels =
            IntArray(width * height) { index ->
                val x = index % width
                val y = index / width
                if ((x + y) % 2 == 0) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
            }
        val originalOutsideTopLeft = pixels[0]
        val originalOutsideBottomRight = pixels[height * width - 1]

        val region = PixelRect(left = 4, top = 4, right = 12, bottom = 12)
        PrivacyBlurEngine.pixelateRegions(
            pixels = pixels,
            width = width,
            height = height,
            regions = listOf(region),
            blockSize = 4,
        )

        // Pixels outside the blur region remain completely untouched.
        assertEquals(originalOutsideTopLeft, pixels[0])
        assertEquals(originalOutsideBottomRight, pixels[height * width - 1])

        // Pixels inside each 4x4 block become identical uniform grey (~0xFF7F7F7F / 0xFF808080).
        val firstBlockColor = pixels[4 * width + 4]
        for (y in 4 until 8) {
            for (x in 4 until 8) {
                assertEquals(firstBlockColor, pixels[y * width + x])
            }
        }
        assertNotEquals(0xFFFFFFFF.toInt(), firstBlockColor)
        assertNotEquals(0xFF000000.toInt(), firstBlockColor)
    }

    @Test
    fun `detectLicensePlateRegions finds bright high-contrast rectangular plate band in lower half`() {
        val width = 200
        val height = 200
        // Dark asphalt / road background
        val pixels = IntArray(width * height) { 0xFF282828.toInt() }

        // Draw a bright white rectangular license plate (80x24 -> aspect ~3.33) in the lower third
        // with alternating dark vertical character strokes ("59A1-12345").
        for (y in 132 until 156) {
            for (x in 60 until 140) {
                val isBorder = y < 135 || y >= 153 || x < 64 || x >= 136
                val isCharStroke = !isBorder && ((x - 64) % 6 in 0..2)
                pixels[y * width + x] = if (isCharStroke) 0xFF101010.toInt() else 0xFFF2F2F2.toInt()
            }
        }

        val detected = PrivacyBlurEngine.detectLicensePlateRegions(pixels, width, height)
        assertTrue(detected.isNotEmpty(), "Expected synthetic license plate band to be detected")
        val hitsPlate =
            detected.any { box ->
                box.left <= 75 && box.right >= 125 && box.top <= 140 && box.bottom >= 150
            }
        assertTrue(hitsPlate, "Detected boxes $detected did not overlap synthetic plate [60..140, 132..156]")
    }

    @Test
    fun `detectLicensePlateRegions returns empty on uniform low-contrast scenes`() {
        val width = 160
        val height = 160
        val uniformPixels = IntArray(width * height) { 0xFFD9C7B2.toInt() }

        val detected = PrivacyBlurEngine.detectLicensePlateRegions(uniformPixels, width, height)
        assertTrue(detected.isEmpty(), "Uniform background should not trigger false plate regions")
    }

    @Test
    fun `buildDemoFallbackPayload produces valid PublicMoment payload when blur is enabled`() {
        val blurred = PrivacyBlurEngine.buildDemoFallbackPayload(cardId = "card-42", applyPrivacyBlur = true)
        assertNull(blurred.validateFor(MomentVisibility.PUBLIC))
        assertNull(blurred.validateFor(MomentVisibility.DIRECT))
        assertEquals(true, blurred.facePlateBlurApplied)
        assertEquals(true, blurred.exifStripped)

        val unblurred = PrivacyBlurEngine.buildDemoFallbackPayload(cardId = "card-42", applyPrivacyBlur = false)
        assertNull(unblurred.validateFor(MomentVisibility.DIRECT))
        assertNotNull(unblurred.validateFor(MomentVisibility.PUBLIC))
    }

    @Test
    fun `applyFailClosedBlur fails closed on ML Kit face detector error without mutating pixels`(): Unit =
        runBlocking {
            val width = 64
            val height = 64
            val original = IntArray(width * height) { idx -> 0xFF000000.toInt() or (idx and 0xFFFFFF) }
            val working = original.copyOf()

            val outcome =
                PrivacyBlurEngine.applyFailClosedBlur(
                    pixels = working,
                    width = width,
                    height = height,
                    detectFaces = { throw IllegalStateException("ML Kit face model unavailable") },
                )

            val failed = assertIs<PixelBlurExecution.Failed>(outcome)
            assertTrue(failed.messageVi.isNotBlank())
            assertTrue(failed.cause is IllegalStateException)
            assertTrue(working.contentEquals(original), "Failed blur must not leave half-mutated pixels")
        }

    @Test
    fun `applyFailClosedBlur rethrows CancellationException instead of swallowing it`(): Unit =
        runBlocking {
            val pixels = IntArray(32 * 32) { 0xFFCCCCCC.toInt() }

            assertFailsWith<CancellationException> {
                PrivacyBlurEngine.applyFailClosedBlur(
                    pixels = pixels,
                    width = 32,
                    height = 32,
                    detectFaces = { throw CancellationException("User dismissed upload sheet") },
                )
            }
        }

    @Test
    fun `applyFailClosedBlur expands face boxes, merges with plate boxes, and pixelates regions`(): Unit =
        runBlocking {
            val width = 64
            val height = 64
            val pixels =
                IntArray(width * height) { idx ->
                    val x = idx % width
                    val y = idx / width
                    if ((x + y) % 2 == 0) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
                }
            val outsideCorner = pixels[0]

            val outcome =
                PrivacyBlurEngine.applyFailClosedBlur(
                    pixels = pixels,
                    width = width,
                    height = height,
                    detectFaces = { listOf(PixelRect(left = 20, top = 20, right = 40, bottom = 40)) },
                )

            val completed = assertIs<PixelBlurExecution.Completed>(outcome)
            assertEquals(1, completed.facesDetected)
            assertTrue(completed.totalRegionsBlurred >= 1)
            assertEquals(outsideCorner, pixels[0])
            assertNotEquals(0xFFFFFFFF.toInt(), pixels[25 * width + 25])
            assertNotEquals(0xFF000000.toInt(), pixels[25 * width + 25])
        }

    @Test
    fun `TempMediaCachePruner enforces TTL and maxFiles while preserving protected paths`() {
        val dir = Files.createTempDirectory("wordway-blur-cache-prune").toFile()
        try {
            val nowMs = 10_000_000L
            val ttlMs = 1_000_000L

            val expiredFile = File(dir, "moment-blur-expired.webp").apply { writeBytes(byteArrayOf(1)) }
            expiredFile.setLastModified(nowMs - ttlMs - 5_000L)

            val oldKeptCandidate = File(dir, "moment-blur-old.webp").apply { writeBytes(byteArrayOf(2)) }
            oldKeptCandidate.setLastModified(nowMs - 500_000L)

            val newerFile = File(dir, "moment-blur-newer.webp").apply { writeBytes(byteArrayOf(3)) }
            newerFile.setLastModified(nowMs - 200_000L)

            val newestProtected = File(dir, "moment-blur-newest.webp").apply { writeBytes(byteArrayOf(4)) }
            newestProtected.setLastModified(nowMs - 10_000L)

            val unrelatedFile = File(dir, "keep-other-prefix.txt").apply { writeBytes(byteArrayOf(5)) }
            unrelatedFile.setLastModified(nowMs - ttlMs - 99_000L)

            val deleted =
                TempMediaCachePruner.pruneDirectory(
                    directory = dir,
                    maxFiles = 2,
                    maxAgeMs = ttlMs,
                    nowMs = nowMs,
                    prefixFilter = "moment-blur-",
                    protectedPaths = setOf(newestProtected.canonicalPath),
                )

            assertEquals(2, deleted)
            assertFalse(expiredFile.exists(), "Expired file past TTL must be pruned")
            assertFalse(oldKeptCandidate.exists(), "Oldest excess file beyond maxFiles must be pruned")
            assertTrue(newerFile.exists(), "Recent file within maxFiles cap must remain")
            assertTrue(newestProtected.exists(), "Protected file must never be pruned")
            assertTrue(unrelatedFile.exists(), "Non-matching prefix file must not be pruned")
        } finally {
            dir.deleteRecursively()
        }
    }
}
