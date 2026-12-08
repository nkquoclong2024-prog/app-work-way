package com.wordway.android.platform

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MomentsReleaseGateTest {
    private val validProdUrl = "https://moments.wordway.app"
    private val validClientId = "123456789012-abc123def456.apps.googleusercontent.com"

    @Test
    fun `debug builds follow flagEnabled regardless of moments URL or Google client ID`() {
        assertTrue(
            MomentsReleaseGate.isMomentsFeatureEnabled(
                flagEnabled = true,
                isDebugBuild = true,
                momentsBaseUrl = "",
                googleWebClientId = "",
            ),
        )
        assertFalse(
            MomentsReleaseGate.isMomentsFeatureEnabled(
                flagEnabled = false,
                isDebugBuild = true,
                momentsBaseUrl = validProdUrl,
                googleWebClientId = validClientId,
            ),
        )
    }

    @Test
    fun `release builds stay disabled when flag is false even with valid prod config`() {
        assertFalse(
            MomentsReleaseGate.isMomentsFeatureEnabled(
                flagEnabled = false,
                isDebugBuild = false,
                momentsBaseUrl = validProdUrl,
                googleWebClientId = validClientId,
            ),
        )
    }

    @Test
    fun `release builds enable Moments only with valid non-local HTTPS URL and non-placeholder Google client ID`() {
        assertTrue(
            MomentsReleaseGate.isMomentsFeatureEnabled(
                flagEnabled = true,
                isDebugBuild = false,
                momentsBaseUrl = validProdUrl,
                googleWebClientId = validClientId,
            ),
        )
        assertTrue(
            MomentsReleaseGate.isMomentsFeatureEnabled(
                flagEnabled = true,
                isDebugBuild = false,
                momentsBaseUrl = "  https://api.wordway.app/api/moments/v1  ",
                googleWebClientId = "  $validClientId  ",
            ),
        )
    }

    @Test
    fun `release builds fail closed for blank, cleartext HTTP, or local Moments URLs`() {
        val rejectedUrls =
            listOf(
                "",
                "   ",
                "http://moments.wordway.app",
                "https://localhost:4002",
                "https://127.0.0.1:4002",
                "https://10.0.2.2:4002",
                "https://0.0.0.0:4002",
                "https://[::1]:4002",
                "https://moments.local",
                "https://dev.localhost",
                "not-a-valid-url",
            )
        rejectedUrls.forEach { badUrl ->
            assertFalse(
                MomentsReleaseGate.isMomentsFeatureEnabled(
                    flagEnabled = true,
                    isDebugBuild = false,
                    momentsBaseUrl = badUrl,
                    googleWebClientId = validClientId,
                ),
                "Expected release gate to reject Moments URL: '$badUrl'",
            )
        }
    }

    @Test
    fun `release builds fail closed for blank, placeholder, dev, or malformed Google Web Client IDs`() {
        val rejectedClientIds =
            listOf(
                "",
                "   ",
                "replace-with-google-web-client-id.apps.googleusercontent.com",
                "dev-wordway-web.apps.googleusercontent.com",
                "123456-dev-web.apps.googleusercontent.com",
                "placeholder.apps.googleusercontent.com",
                "example-client.apps.googleusercontent.com",
                ".apps.googleusercontent.com",
                "123456789012-not-google-suffix.example.com",
                "123456789012 abc.apps.googleusercontent.com",
            )
        rejectedClientIds.forEach { badClientId ->
            assertFalse(
                MomentsReleaseGate.isMomentsFeatureEnabled(
                    flagEnabled = true,
                    isDebugBuild = false,
                    momentsBaseUrl = validProdUrl,
                    googleWebClientId = badClientId,
                ),
                "Expected release gate to reject Google client ID: '$badClientId'",
            )
        }
    }
}
