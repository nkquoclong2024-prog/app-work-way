package com.wordway.android.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RemotePhotoUrlPolicyTest {
    @Test
    fun `allows HTTPS remote URLs with valid host and rejects cleartext HTTP or unsafe schemes`() {
        assertTrue(RemotePhotoUrlPolicy.isAllowedHttpsUrl("https://cdn.wordway.app/moments/photo.webp"))
        assertTrue(RemotePhotoUrlPolicy.isAllowedHttpsUrl("HTTPS://CDN.WORDWAY.APP/a.jpg?sig=1"))

        assertFalse(RemotePhotoUrlPolicy.isAllowedHttpsUrl("http://cdn.wordway.app/moments/photo.webp"))
        assertFalse(RemotePhotoUrlPolicy.isAllowedHttpsUrl("http://127.0.0.1:8080/photo.jpg"))
        assertFalse(RemotePhotoUrlPolicy.isAllowedHttpsUrl("file:///etc/passwd"))
        assertFalse(RemotePhotoUrlPolicy.isAllowedHttpsUrl("javascript:alert(1)"))
        assertFalse(RemotePhotoUrlPolicy.isAllowedHttpsUrl("https:///missing-host.jpg"))
        assertFalse(RemotePhotoUrlPolicy.isAllowedHttpsUrl("   "))
    }

    @Test
    fun `resolveHttpsRedirect permits HTTPS targets and rejects cross-scheme HTTP downgrades`() {
        val origin = "https://cdn.wordway.app/moments/photo.webp"

        assertEquals(
            "https://r2.wordway.app/bucket/photo.webp",
            RemotePhotoUrlPolicy.resolveHttpsRedirect(origin, "https://r2.wordway.app/bucket/photo.webp"),
        )
        assertEquals(
            "https://cdn.wordway.app/v2/photo.webp",
            RemotePhotoUrlPolicy.resolveHttpsRedirect(origin, "/v2/photo.webp"),
        )
        assertNull(
            RemotePhotoUrlPolicy.resolveHttpsRedirect(origin, "http://insecure.wordway.app/photo.webp"),
            "Cross-scheme HTTPS->HTTP downgrade redirect must be blocked",
        )
        assertNull(
            RemotePhotoUrlPolicy.resolveHttpsRedirect(origin, "file:///tmp/photo.webp"),
        )
        assertNull(
            RemotePhotoUrlPolicy.resolveHttpsRedirect(origin, "   "),
        )
    }
}
