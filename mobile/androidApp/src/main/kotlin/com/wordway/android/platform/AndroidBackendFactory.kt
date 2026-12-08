package com.wordway.android.platform

import com.wordway.android.BuildConfig
import com.wordway.shared.core.WordwayBackendWiring
import com.wordway.shared.core.WordwayBackendWiringResult
import com.wordway.shared.core.WordwayEndpointConfig
import com.wordway.shared.core.engine.AppAttestationProvider
import com.wordway.shared.core.engine.CloudEngine
import com.wordway.shared.core.engine.StreamingEngine

/**
 * Android composition helper wiring [WordwayEndpointConfig] to [AndroidHttpTransport]
 * and [AndroidPlayIntegrityProvider] via shared KMP [WordwayBackendWiring].
 *
 * Defaults cleanly to 100% offline-first `LocalEngine` when Cloud URL is blank, and fails
 * closed (`momentsTransport = null`) in Release builds when Moments URL is blank.
 */
object AndroidBackendFactory {
    fun build(
        localEngine: StreamingEngine,
        config: WordwayEndpointConfig,
        deviceIdProvider: () -> String,
        devAttestationSecret: String? = null,
        playIntegrityBridge: PlayIntegrityTokenBridge? = null,
        isDebugBuild: Boolean = BuildConfig.DEBUG,
        allowDemoMomentsFallback: Boolean = isDebugBuild,
        attestationProvider: AppAttestationProvider =
            AndroidPlayIntegrityProvider(
                playIntegrityBridge = playIntegrityBridge,
                devAttestationSecret = devAttestationSecret,
                isDebugBuild = isDebugBuild,
            ),
        onTransportCreated: (AndroidHttpTransport) -> Unit = {},
    ): WordwayBackendWiringResult {
        val effectivePlatform =
            config.attestationPlatform ?: CloudEngine.ATTESTATION_PLATFORM_ANDROID
        val effectiveConfig = config.copy(attestationPlatform = effectivePlatform)
        return WordwayBackendWiring.build(
            localEngine = localEngine,
            config = effectiveConfig,
            cloudTransportFactory = { cloudOrigin ->
                AndroidHttpTransport(
                    cloudBaseUrl = cloudOrigin,
                    attestationPlatform = effectivePlatform,
                ).also(onTransportCreated)
            },
            momentsHttpClientFactory = {
                AndroidHttpTransport(attestationPlatform = effectivePlatform).also(onTransportCreated)
            },
            deviceIdProvider = deviceIdProvider,
            attestationProvider = attestationProvider,
            localPhotoBytesLoader = AndroidHttpTransport::readLocalUriBytes,
            allowDemoMomentsFallback = allowDemoMomentsFallback,
        )
    }
}
