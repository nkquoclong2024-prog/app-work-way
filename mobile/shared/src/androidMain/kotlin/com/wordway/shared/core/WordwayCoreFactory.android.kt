package com.wordway.shared.core

import android.content.Context
import com.wordway.shared.core.ask.AlwaysOnlineConnectivityPort
import com.wordway.shared.core.ask.ConnectivityPort
import com.wordway.shared.core.ask.NoOpObjectCutoutPort
import com.wordway.shared.core.ask.ObjectCutoutPort
import com.wordway.shared.core.engine.AppAttestationProvider
import com.wordway.shared.core.engine.CloudEngine
import com.wordway.shared.core.engine.CloudHttpTransport
import com.wordway.shared.core.engine.Engine
import com.wordway.shared.core.engine.LocalEngine
import com.wordway.shared.core.engine.StreamingEngine
import com.wordway.shared.core.moments.InMemoryDemoMomentsTransport
import com.wordway.shared.core.moments.MomentsRawHttpClient
import com.wordway.shared.core.moments.MomentsTransport
import com.wordway.shared.core.packs.ModelPackBenchmarkPort
import com.wordway.shared.core.packs.ModelPackStoragePort
import com.wordway.shared.core.packs.ModelPackTransferPort
import com.wordway.shared.core.packs.NoOpModelPackStoragePort
import com.wordway.shared.core.packs.NoOpModelPackTransferPort
import com.wordway.shared.core.speech.TextToSpeechPort
import com.wordway.shared.db.createAndroidSqlDriver

fun createAndroidWordwayCore(
    context: Context,
    databaseName: String = "wordway.db",
    engine: Engine? = null,
    momentsTransport: MomentsTransport? = null,
    textToSpeechPort: TextToSpeechPort? = null,
    objectCutoutPort: ObjectCutoutPort = NoOpObjectCutoutPort,
    connectivityPort: ConnectivityPort = AlwaysOnlineConnectivityPort,
    modelPackTransferPort: ModelPackTransferPort = NoOpModelPackTransferPort,
    modelPackStoragePort: ModelPackStoragePort = NoOpModelPackStoragePort,
    modelPackBenchmarkPort: ModelPackBenchmarkPort? = null,
    modelPackMirrorBaseUrl: String = "",
    onOfflineCoreInstalled: (packId: String, installedFilePath: String) -> Unit = { _, _ -> },
): WordwayCore =
    WordwayCore(
        driver = createAndroidSqlDriver(context = context, databaseName = databaseName),
        engine = engine,
        momentsTransport = momentsTransport,
        textToSpeechPort = textToSpeechPort,
        objectCutoutPort = objectCutoutPort,
        connectivityPort = connectivityPort,
        modelPackTransferPort = modelPackTransferPort,
        modelPackStoragePort = modelPackStoragePort,
        modelPackBenchmarkPort = modelPackBenchmarkPort,
        modelPackMirrorBaseUrl = modelPackMirrorBaseUrl,
        onOfflineCoreInstalled = onOfflineCoreInstalled,
    )

fun createConfiguredAndroidWordwayCore(
    context: Context,
    localEngine: StreamingEngine,
    endpointConfig: WordwayEndpointConfig,
    cloudTransportFactory: (cloudBaseUrl: String) -> CloudHttpTransport,
    momentsHttpClientFactory: () -> MomentsRawHttpClient,
    deviceIdProvider: () -> String,
    attestationProvider: AppAttestationProvider,
    databaseName: String = "wordway.db",
    textToSpeechPort: TextToSpeechPort? = null,
    objectCutoutPort: ObjectCutoutPort = NoOpObjectCutoutPort,
    connectivityPort: ConnectivityPort = AlwaysOnlineConnectivityPort,
): WordwayCore {
    val effectiveConfig =
        endpointConfig.copy(
            attestationPlatform =
                endpointConfig.attestationPlatform ?: CloudEngine.ATTESTATION_PLATFORM_ANDROID,
        )
    val wiring =
        WordwayBackendWiring.build(
            localEngine = localEngine,
            config = effectiveConfig,
            cloudTransportFactory = cloudTransportFactory,
            momentsHttpClientFactory = momentsHttpClientFactory,
            deviceIdProvider = deviceIdProvider,
            attestationProvider = attestationProvider,
        )
    return createAndroidWordwayCore(
        context = context,
        databaseName = databaseName,
        engine = wiring.engine,
        momentsTransport = wiring.momentsTransport,
        textToSpeechPort = textToSpeechPort,
        objectCutoutPort = objectCutoutPort,
        connectivityPort = connectivityPort,
    )
}

fun createOfflineDemoAndroidWordwayCore(
    context: Context,
    databaseName: String = "wordway.db",
): WordwayCore =
    createAndroidWordwayCore(
        context = context,
        databaseName = databaseName,
        engine = LocalEngine.demo(),
        momentsTransport = InMemoryDemoMomentsTransport(),
    )
