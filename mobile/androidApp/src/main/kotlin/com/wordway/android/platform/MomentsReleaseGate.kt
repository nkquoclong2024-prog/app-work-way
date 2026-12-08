package com.wordway.android.platform

import java.net.URI

/**
 * Runtime fail-closed Moments feature gate mirroring `build.gradle.kts` release checks (ADR-0009).
 * Debug builds honor [flagEnabled] directly; release builds stay disabled unless [flagEnabled] is
 * true AND both [momentsBaseUrl] (non-local HTTPS) and [googleWebClientId] (non-placeholder Google
 * Web Client ID) are valid.
 */
object MomentsReleaseGate {
    private const val GOOGLE_CLIENT_ID_SUFFIX = ".apps.googleusercontent.com"

    fun isMomentsFeatureEnabled(
        flagEnabled: Boolean,
        isDebugBuild: Boolean,
        momentsBaseUrl: String,
        googleWebClientId: String,
    ): Boolean {
        if (isDebugBuild) {
            return flagEnabled
        }
        return flagEnabled &&
            isValidProductionMomentsUrl(momentsBaseUrl) &&
            isValidGoogleWebClientId(googleWebClientId)
    }

    fun isValidProductionMomentsUrl(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host =
            uri.host
                ?.trim()
                ?.lowercase()
                .orEmpty()
        if (host.isEmpty()) return false
        return host != "localhost" &&
            host != "127.0.0.1" &&
            host != "10.0.2.2" &&
            host != "0.0.0.0" &&
            host != "::1" &&
            host != "[::1]" &&
            !host.endsWith(".local") &&
            !host.endsWith(".localhost")
    }

    fun isValidGoogleWebClientId(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
        val lower = trimmed.lowercase()
        if (lower.contains("replace-with-") ||
            lower.contains("dev-") ||
            lower.contains("placeholder") ||
            lower.contains("example")
        ) {
            return false
        }
        return lower.endsWith(GOOGLE_CLIENT_ID_SUFFIX) &&
            trimmed.length > GOOGLE_CLIENT_ID_SUFFIX.length
    }
}
