package com.wordway.shared.core

import com.wordway.shared.core.engine.AppAttestationProvider
import com.wordway.shared.core.engine.CloudEngine
import com.wordway.shared.core.engine.CloudHttpTransport
import com.wordway.shared.core.engine.HybridEngine
import com.wordway.shared.core.engine.StreamingEngine
import com.wordway.shared.core.moments.HttpMomentsTransport
import com.wordway.shared.core.moments.InMemoryDemoMomentsTransport
import com.wordway.shared.core.moments.MomentsRawHttpClient
import com.wordway.shared.core.moments.MomentsTransport

/**
 * Shared endpoint configuration for Wordway Cloud (`/api/cloud/v1`) and Moments (`/api/moments/v1`).
 * Blank or invalid URLs keep the app strictly offline-first using `LocalEngine` and demo Moments transport.
 */
data class WordwayEndpointConfig(
    val cloudBaseUrl: String? = null,
    val momentsBaseUrl: String? = null,
    val appVersion: String = DEFAULT_APP_VERSION,
    val attestationPlatform: String? = null,
    val modelPackBaseUrl: String = "",
) {
    val isCloudEnabled: Boolean
        get() = cloudBaseUrl != null

    val isMomentsEnabled: Boolean
        get() = momentsBaseUrl != null

    val isCustomModelPackMirrorEnabled: Boolean
        get() = modelPackBaseUrl.isNotBlank()

    companion object {
        const val DEFAULT_APP_VERSION = "1.0.0"
        const val CLOUD_API_PREFIX = "/api/cloud/v1"
        const val MOMENTS_API_PREFIX = "/api/moments/v1"

        fun fromRaw(
            cloudBaseUrl: String?,
            momentsBaseUrl: String?,
            appVersion: String? = null,
            attestationPlatform: String? = null,
        ): WordwayEndpointConfig =
            fromRaw(
                cloudBaseUrl = cloudBaseUrl,
                momentsBaseUrl = momentsBaseUrl,
                appVersion = appVersion,
                attestationPlatform = attestationPlatform,
                modelPackBaseUrl = null,
            )

        fun fromRaw(
            cloudBaseUrl: String?,
            momentsBaseUrl: String?,
            appVersion: String? = null,
            attestationPlatform: String? = null,
            modelPackBaseUrl: String?,
        ): WordwayEndpointConfig =
            WordwayEndpointConfig(
                cloudBaseUrl = normalizeCloudBaseUrl(cloudBaseUrl),
                momentsBaseUrl = normalizeMomentsApiBaseUrl(momentsBaseUrl),
                appVersion = appVersion?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_APP_VERSION,
                attestationPlatform = CloudEngine.normalizeAttestationPlatform(attestationPlatform),
                modelPackBaseUrl = normalizeModelPackBaseUrl(modelPackBaseUrl),
            )

        /**
         * Normalizes optional CDN/mirror base URL for 3-tier LiteRT ModelPack downloads.
         * Returns a trimmed `http://` or `https://` base URL without trailing slash, or `""` when unset/invalid.
         */
        fun normalizeModelPackBaseUrl(raw: String?): String = normalizeHttpUrl(raw).orEmpty()

        /**
         * Normalizes Cloud origin URL for [CloudEngine] + platform [CloudHttpTransport].
         * Strips trailing slashes and any redundant `/api/cloud/v1` suffix because
         * [CloudEngine] appends `/api/cloud/v1/...` to `CloudHttpRequest.path`.
         */
        fun normalizeCloudBaseUrl(raw: String?): String? {
            val cleaned = normalizeHttpUrl(raw) ?: return null
            return if (cleaned.endsWith(CLOUD_API_PREFIX)) {
                cleaned.removeSuffix(CLOUD_API_PREFIX).trimEnd('/').takeIf { hasHost(it) }
            } else {
                cleaned
            }
        }

        /**
         * Normalizes Moments API base URL for [HttpMomentsTransport].
         * Ensures the resulting URL ends with `/api/moments/v1` (without duplicating it)
         * because [HttpMomentsTransport] appends sub-paths such as `/accounts` and `/moments`.
         */
        fun normalizeMomentsApiBaseUrl(raw: String?): String? {
            val cleaned = normalizeHttpUrl(raw) ?: return null
            return if (cleaned.endsWith(MOMENTS_API_PREFIX)) {
                cleaned
            } else {
                "$cleaned$MOMENTS_API_PREFIX"
            }
        }

        private fun normalizeHttpUrl(raw: String?): String? {
            val trimmed = raw?.trim()?.trimEnd('/') ?: return null
            if (trimmed.isEmpty()) return null
            val lower = trimmed.lowercase()
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                return null
            }
            if (!hasHost(trimmed)) return null
            return trimmed
        }

        private fun hasHost(url: String): Boolean {
            val schemeEnd = url.indexOf("://")
            if (schemeEnd < 0) return false
            val afterScheme = url.substring(schemeEnd + 3)
            if (afterScheme.isEmpty()) return false
            val hostPart = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            return hostPart.isNotBlank() && !hostPart.startsWith(":")
        }
    }
}

data class WordwayBackendWiringResult(
    val engine: StreamingEngine,
    val cloudEngine: CloudEngine?,
    val momentsTransport: MomentsTransport?,
    val config: WordwayEndpointConfig,
)

/**
 * Shared KMP composition root wiring `HybridEngine` (`LocalEngine` + `CloudEngine`) and
 * `HttpMomentsTransport` whenever backend base URLs are configured, while defaulting cleanly
 * to 100% offline-first `LocalEngine` and `InMemoryDemoMomentsTransport`.
 */
object WordwayBackendWiring {
    fun build(
        localEngine: StreamingEngine,
        config: WordwayEndpointConfig,
        cloudTransportFactory: (cloudBaseUrl: String) -> CloudHttpTransport,
        momentsHttpClientFactory: () -> MomentsRawHttpClient,
        deviceIdProvider: () -> String,
        attestationProvider: AppAttestationProvider,
        clock: Clock = systemClock(),
        localPhotoBytesLoader: (String) -> ByteArray? = { null },
        allowDemoMomentsFallback: Boolean = true,
    ): WordwayBackendWiringResult {
        val cloudOrigin = config.cloudBaseUrl
        val cloudEngine =
            if (cloudOrigin != null) {
                CloudEngine(
                    transport = cloudTransportFactory(cloudOrigin),
                    deviceIdProvider = deviceIdProvider,
                    appVersion = config.appVersion,
                    attestationProvider = attestationProvider,
                    attestationPlatform = config.attestationPlatform,
                )
            } else {
                null
            }

        val effectiveEngine: StreamingEngine =
            if (cloudEngine != null) {
                HybridEngine(localEngine = localEngine, cloudEngine = cloudEngine)
            } else {
                localEngine
            }

        val momentsApiBase = config.momentsBaseUrl
        val effectiveMomentsTransport: MomentsTransport? =
            when {
                momentsApiBase != null ->
                    HttpMomentsTransport(
                        baseUrl = momentsApiBase,
                        httpClient = momentsHttpClientFactory(),
                        nowProvider = { clock.utcMs },
                        localPhotoBytesLoader = localPhotoBytesLoader,
                    )
                allowDemoMomentsFallback -> InMemoryDemoMomentsTransport(clock = clock)
                else -> null
            }

        return WordwayBackendWiringResult(
            engine = effectiveEngine,
            cloudEngine = cloudEngine,
            momentsTransport = effectiveMomentsTransport,
            config = config,
        )
    }
}
