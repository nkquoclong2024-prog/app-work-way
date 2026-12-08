package com.wordway.shared.core

import android.content.Context
import com.wordway.shared.core.ask.AlwaysOnlineConnectivityPort
import com.wordway.shared.core.ask.ConnectivityPort
import com.wordway.shared.core.ask.NoOpObjectCutoutPort
import com.wordway.shared.core.ask.ObjectCutoutPort
import com.wordway.shared.core.engine.Engine
import com.wordway.shared.core.moments.InMemorySecureTokenStorage
import com.wordway.shared.core.moments.MomentsTransport
import com.wordway.shared.core.moments.SecureTokenStoragePort
import com.wordway.shared.core.packs.ModelPackBenchmarkPort
import com.wordway.shared.core.packs.ModelPackStoragePort
import com.wordway.shared.core.packs.ModelPackTransferPort
import com.wordway.shared.core.packs.NoOpModelPackStoragePort
import com.wordway.shared.core.packs.NoOpModelPackTransferPort
import com.wordway.shared.core.speech.NoOpSoundEffectsPort
import com.wordway.shared.core.speech.NoOpSpeechRecognizerPort
import com.wordway.shared.core.speech.SoundEffectsPort
import com.wordway.shared.core.speech.SpeechMemoryGate
import com.wordway.shared.core.speech.SpeechRecognizerPort
import com.wordway.shared.core.speech.TextToSpeechPort
import com.wordway.shared.db.createAndroidSqlDriver

fun createAndroidWordwayCore(
    context: Context,
    databaseName: String = "wordway.db",
    engine: Engine? = null,
    momentsTransport: MomentsTransport? = null,
    secureTokenStorage: SecureTokenStoragePort = InMemorySecureTokenStorage(),
    textToSpeechPort: TextToSpeechPort? = null,
    objectCutoutPort: ObjectCutoutPort = NoOpObjectCutoutPort,
    connectivityPort: ConnectivityPort = AlwaysOnlineConnectivityPort,
    modelPackTransferPort: ModelPackTransferPort = NoOpModelPackTransferPort,
    modelPackStoragePort: ModelPackStoragePort = NoOpModelPackStoragePort,
    modelPackBenchmarkPort: ModelPackBenchmarkPort? = null,
    modelPackMirrorBaseUrl: String = "",
    onOfflineCoreInstalled: (packId: String, installedFilePath: String) -> Unit = { _, _ -> },
    soundEffectsPort: SoundEffectsPort = NoOpSoundEffectsPort,
    speechRecognizerPort: SpeechRecognizerPort = NoOpSpeechRecognizerPort,
    speechMemoryGate: SpeechMemoryGate? = null,
): WordwayCore =
    WordwayCore(
        driver =
            createAndroidSqlDriver(
                context = context,
                databaseName = databaseName,
                secureTokenStorage = secureTokenStorage,
            ),
        engine = engine,
        momentsTransport = momentsTransport,
        secureTokenStorage = secureTokenStorage,
        textToSpeechPort = textToSpeechPort,
        objectCutoutPort = objectCutoutPort,
        connectivityPort = connectivityPort,
        modelPackTransferPort = modelPackTransferPort,
        modelPackStoragePort = modelPackStoragePort,
        modelPackBenchmarkPort = modelPackBenchmarkPort,
        modelPackMirrorBaseUrl = modelPackMirrorBaseUrl,
        onOfflineCoreInstalled = onOfflineCoreInstalled,
        soundEffectsPort = soundEffectsPort,
        speechRecognizerPort = speechRecognizerPort,
        speechMemoryGate = speechMemoryGate,
    )
