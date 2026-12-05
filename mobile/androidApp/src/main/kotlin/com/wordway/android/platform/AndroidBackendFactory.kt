package com.wordway.android.platform

import com.wordway.shared.core.WordwayBackendWiring
import com.wordway.shared.core.WordwayBackendWiringResult
import com.wordway.shared.core.WordwayEndpointConfig
import com.wordway.shared.core.engine.AppAttestationProvider
import com.wordway.shared.core.engine.StreamingEngine

/**
 * Android composition helper wiring [WordwayEndpointConfig] to [AndroidHttpTransport]
 * and [AndroidAttestationProvider] via shared KMP [WordwayBackendWiring].
 *
 * Defaults cleanly to 100% offline-first `LocalEngine` and `InMemoryDemoMomentsTransport`
 * whenever Cloud / Moments URLs are blank.
 */
object AndroidBackendFactory {
    fun build(
        localEngine: StreamingEngine,
        config: WordwayEndpointConfig,
        deviceIdProvider: () -> String,
        devAttestationSecret: String? = null,
        attestationProvider: AppAttestationProvider =
            AndroidAttestationProvider(devAttestationSecret = devAttestationSecret),
    ): WordwayBackendWiringResult =
        WordwayBackendWiring.build(
            localEngine = localEngine,
            config = config,
            cloudTransportFactory = { cloudOrigin ->
                AndroidHttpTransport(cloudBaseUrl = cloudOrigin)
            },
            momentsHttpClientFactory = {
                AndroidHttpTransport()
            },
            deviceIdProvider = deviceIdProvider,
            attestationProvider = attestationProvider,
        )
}
