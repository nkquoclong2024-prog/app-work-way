package com.wordway.android.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
}
