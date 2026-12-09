package com.wordway.android.ui

import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.speech.CompositeNeuralTextToSpeechPort
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WordwayNavigationPolicyTest {
    @Test
    fun `bottom bar renders 5 tabs with Moments enabled and 4 tabs with Moments disabled`() {
        val fiveTabs = WordwayNavigationPolicy.visibleBottomTabs(enableMoments = true)
        assertEquals(
            listOf(
                WordwayNavTab.HOME,
                WordwayNavTab.LEARN,
                WordwayNavTab.CAMERA,
                WordwayNavTab.MOMENTS,
                WordwayNavTab.SETTINGS,
            ),
            fiveTabs,
        )
        assertEquals(
            listOf("Trang chủ", "Học tập", "Chụp", "Moments", "Cài đặt"),
            fiveTabs.map { it.shortLabel },
        )

        val fourTabs = WordwayNavigationPolicy.visibleBottomTabs(enableMoments = false)
        assertEquals(
            listOf(
                WordwayNavTab.HOME,
                WordwayNavTab.LEARN,
                WordwayNavTab.CAMERA,
                WordwayNavTab.SETTINGS,
            ),
            fourTabs,
        )
        assertEquals(
            listOf("Trang chủ", "Học tập", "Chụp", "Cài đặt"),
            fourTabs.map { it.shortLabel },
        )
    }

    @Test
    fun `Learn hub hosts 3 canonical subsections and hides chrome only during focused Review or immersive Play`() {
        assertEquals(
            listOf("Bộ thẻ", "Ôn tập", "Trò chơi"),
            LearnSubSection.entries.map { it.labelVi },
        )

        // Collection always shows Learn header & bottom bar
        assertFalse(
            WordwayNavigationPolicy.shouldHideLearnChrome(
                subSection = LearnSubSection.COLLECTION,
                isReviewSessionActive = true,
                isReviewCelebrating = true,
                isPlayImmersive = true,
            ),
        )

        // Idle Review shows chrome; active Review or celebration hides chrome
        assertFalse(
            WordwayNavigationPolicy.shouldHideLearnChrome(
                subSection = LearnSubSection.REVIEW,
                isReviewSessionActive = false,
                isReviewCelebrating = false,
                isPlayImmersive = false,
            ),
        )
        assertTrue(
            WordwayNavigationPolicy.shouldHideLearnChrome(
                subSection = LearnSubSection.REVIEW,
                isReviewSessionActive = true,
                isReviewCelebrating = false,
                isPlayImmersive = false,
            ),
        )
        assertTrue(
            WordwayNavigationPolicy.shouldHideLearnChrome(
                subSection = LearnSubSection.REVIEW,
                isReviewSessionActive = false,
                isReviewCelebrating = true,
                isPlayImmersive = false,
            ),
        )

        // Play hub shows chrome; active minigame round / celebration hides chrome
        assertFalse(
            WordwayNavigationPolicy.shouldHideLearnChrome(
                subSection = LearnSubSection.PLAY,
                isReviewSessionActive = false,
                isReviewCelebrating = false,
                isPlayImmersive = false,
            ),
        )
        assertTrue(
            WordwayNavigationPolicy.shouldHideLearnChrome(
                subSection = LearnSubSection.PLAY,
                isReviewSessionActive = false,
                isReviewCelebrating = false,
                isPlayImmersive = true,
            ),
        )
    }

    @Test
    fun `camera tab is the sole focal hero button with ergonomic protruding geometry invariants`() {
        assertTrue(WordwayNavigationPolicy.isFocalHeroTab(WordwayNavTab.CAMERA))
        WordwayNavTab.entries.filter { it != WordwayNavTab.CAMERA }.forEach { tab ->
            assertFalse(WordwayNavigationPolicy.isFocalHeroTab(tab), "$tab must not be focal hero")
        }
        assertTrue(
            WordwayNavigationPolicy.CAMERA_HERO_BUTTON_SIZE_DP >= 48,
            "Camera hero button must meet 48dp minimum touch target",
        )
        assertTrue(
            WordwayNavigationPolicy.CAMERA_HERO_BUTTON_SIZE_DP > WordwayNavigationPolicy.CAMERA_HERO_ICON_SIZE_DP,
            "Camera hero button must leave padding around its icon",
        )
        assertTrue(
            WordwayNavigationPolicy.CAMERA_HERO_PROTRUSION_DP in 1 until WordwayNavigationPolicy.DOCKED_BAR_HEIGHT_DP,
            "Camera hero protrusion must sit cleanly above the docked bottom bar",
        )
        assertTrue(
            WordwayNavigationPolicy.DOCKED_BAR_HEIGHT_DP >= 56,
            "Docked bottom bar must preserve >= 56dp height for touch targets and labels",
        )
    }

    @Test
    fun `card photo edit policy accepts local URIs and rejects demo, remote, and blank URIs`() {
        assertTrue(CardPhotoEditPolicy.canEditExistingCoverPhoto("file:///data/user/0/photo.jpg"))
        assertTrue(CardPhotoEditPolicy.canEditExistingCoverPhoto("content://com.wordway/photo/1"))
        assertFalse(CardPhotoEditPolicy.canEditExistingCoverPhoto(null))
        assertFalse(CardPhotoEditPolicy.canEditExistingCoverPhoto("   "))
        assertFalse(CardPhotoEditPolicy.canEditExistingCoverPhoto("demo://coffee"))
        assertFalse(CardPhotoEditPolicy.canEditExistingCoverPhoto("https://cdn.wordway.app/card.jpg"))
        assertFalse(CardPhotoEditPolicy.canEditExistingCoverPhoto("http://example.com/card.jpg"))

        // When cover is already a transparent sticker PNG, prefer a non-sticker source photo if retained
        val stickerUri = "file:///data/user/0/files/photos/sticker-obj-1.png"
        val originalUri = "file:///data/user/0/files/photos/photo-1.webp"
        assertEquals(
            originalUri,
            CardPhotoEditPolicy.resolveEditableSourcePhotoUri(
                coverPhotoUri = stickerUri,
                allPhotoUris = listOf(stickerUri, originalUri),
            ),
        )
        assertEquals(
            stickerUri,
            CardPhotoEditPolicy.resolveEditableSourcePhotoUri(
                coverPhotoUri = stickerUri,
                allPhotoUris = listOf(stickerUri),
            ),
        )
    }

    @Test
    fun `settings TTS sample phrases and engine labels use concise Vietnamese without internal jargon`() {
        LanguageCode.entries.forEach { lang ->
            assertTrue(WordwayDisplayLabels.ttsSamplePhrase(lang).isNotBlank(), "Missing TTS sample phrase for $lang")
        }

        val offlineLabel = ttsEngineDisplayLabelVi(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID)
        assertEquals("Giọng ngoại tuyến", offlineLabel)
        assertFalse(offlineLabel.orEmpty().contains("ONNX", ignoreCase = true))
        assertFalse(offlineLabel.orEmpty().contains("Supertonic", ignoreCase = true))
        assertEquals("Giọng hệ thống", ttsEngineDisplayLabelVi(CompositeNeuralTextToSpeechPort.ENGINE_SYSTEM_TTS))
        assertNull(ttsEngineDisplayLabelVi(null))
    }

    @Test
    fun `fibonacci 3D thinking sphere distributes unit points, sorts back-to-front, and scales front over back`() {
        val unitPoints = generateFibonacciUnitSpherePoints(180)
        assertEquals(180, unitPoints.size)
        unitPoints.forEach { pt ->
            val norm = sqrt(pt.x * pt.x + pt.y * pt.y + pt.z * pt.z)
            assertTrue(abs(norm - 1f) < 1e-4f, "Expected unit sphere radius 1.0, got $norm")
        }

        val projected =
            projectFibonacciSphereDots(
                points = unitPoints,
                spec =
                    SphereProjectionSpec(
                        centerX = 200f,
                        centerY = 200f,
                        baseRadiusPx = 100f,
                        yawRad = 0.7f,
                        pitchRad = 0.25f,
                        breathingScale = 1.03f,
                        wavePhaseRad = 1.2f,
                        dotScalePx = 1f,
                    ),
            )
        assertEquals(180, projected.size)

        // Strictly sorted back-to-front by depthZ
        for (i in 1 until projected.size) {
            assertTrue(
                projected[i - 1].depthZ <= projected[i].depthZ,
                "Dots must be sorted back-to-front at index $i",
            )
        }

        val frontDots = projected.filter { it.isFrontHemisphere }
        val backDots = projected.filter { !it.isFrontHemisphere }
        assertTrue(
            frontDots.size in 70..110,
            "Expected balanced front hemisphere dot count (actual: ${frontDots.size})",
        )
        assertTrue(
            backDots.size in 70..110,
            "Expected balanced back hemisphere dot count (actual: ${backDots.size})",
        )

        val minFrontRadius = frontDots.minOf { it.radiusPx }
        val maxFrontRadius = frontDots.maxOf { it.radiusPx }
        val minBackRadius = backDots.minOf { it.radiusPx }
        val maxBackRadius = backDots.maxOf { it.radiusPx }
        assertTrue(
            minFrontRadius >= 1.50f && maxFrontRadius <= 3.21f,
            "Front pinpoint cores must stay in 1.5..3.2dp (got $minFrontRadius..$maxFrontRadius)",
        )
        assertTrue(
            minBackRadius >= 0.89f && maxBackRadius <= 1.80f,
            "Back pinpoint cores must stay in 0.9..1.8dp (got $minBackRadius..$maxBackRadius)",
        )
        assertTrue(minFrontRadius > maxBackRadius, "Front dots must always render larger than back dots")

        val minFrontAlpha = frontDots.minOf { it.alpha }
        val maxFrontAlpha = frontDots.maxOf { it.alpha }
        val minBackAlpha = backDots.minOf { it.alpha }
        val maxBackAlpha = backDots.maxOf { it.alpha }
        assertTrue(minFrontAlpha >= 0.67f && maxFrontAlpha <= 1.001f)
        assertTrue(minBackAlpha >= 0.14f && maxBackAlpha <= 0.43f)
        assertTrue(minFrontAlpha > maxBackAlpha, "Front dots must always render brighter than back dots")

        val maxFrontHalo = frontDots.maxOf { it.haloAlpha }
        val minBackHalo = backDots.minOf { it.haloAlpha }
        val maxBackHalo = backDots.maxOf { it.haloAlpha }
        assertTrue(maxFrontHalo <= 0.221f, "Front halo alpha must stay subtle (<= 0.22, got $maxFrontHalo)")
        assertTrue(minBackHalo <= 0.005f, "Far-back halo alpha must fade near 0 (got $minBackHalo)")
        assertTrue(maxFrontHalo > maxBackHalo, "Front halo alpha must exceed back halo alpha")
    }

    @Test
    fun `zero-allocation sphere scratch buffer sorts in-place across consecutive frames matching pure projection`() {
        val unitPoints = generateFibonacciUnitSpherePoints(DEFAULT_THINKING_SPHERE_DOT_COUNT)
        assertEquals(144, unitPoints.size)
        val buffer = SphereProjectionBuffer(unitPoints.size)

        listOf(0.1f, 0.25f, 1.4f, 3.8f).forEach { yaw ->
            val count =
                projectFibonacciSphereInto(
                    points = unitPoints,
                    centerX = 180f,
                    centerY = 180f,
                    baseRadiusPx = 96f,
                    yawRad = yaw,
                    pitchRad = 0.22f,
                    breathingScale = 1.02f,
                    wavePhaseRad = yaw * 1.5f,
                    dotScalePx = 1f,
                    buffer = buffer,
                )
            assertEquals(unitPoints.size, count)
            val seenIndices = HashSet<Int>(count)
            for (k in 0 until count) {
                val idx = buffer.sortedOrder[k]
                assertTrue(seenIndices.add(idx), "Duplicate index $idx in sortedOrder at yaw=$yaw")
                if (k > 0) {
                    val prevIdx = buffer.sortedOrder[k - 1]
                    assertTrue(
                        buffer.depthZ[prevIdx] <= buffer.depthZ[idx],
                        "Insertion-sorted depth order violated at k=$k (yaw=$yaw)",
                    )
                }
            }
        }
    }
}
