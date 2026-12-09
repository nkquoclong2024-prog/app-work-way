package com.wordway.android

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import com.wordway.android.platform.AndroidAudioRecorder
import com.wordway.android.platform.AndroidAudioRecorderAsrCapture
import com.wordway.android.platform.AndroidBackendFactory
import com.wordway.android.platform.AndroidCameraController
import com.wordway.android.platform.AndroidDeviceCapabilityProbe
import com.wordway.android.platform.AndroidDeviceIdStore
import com.wordway.android.platform.AndroidGoogleAuthAdapter
import com.wordway.android.platform.AndroidHttpTransport
import com.wordway.android.platform.AndroidImageResizerAdapter
import com.wordway.android.platform.AndroidKeystoreTokenStorage
import com.wordway.android.platform.AndroidMagicTouchStickerProcessor
import com.wordway.android.platform.AndroidModelPackBenchmarkAdapter
import com.wordway.android.platform.AndroidModelPackStorageAdapter
import com.wordway.android.platform.AndroidModelPackTransferAdapter
import com.wordway.android.platform.AndroidOnnxAsrRunner
import com.wordway.android.platform.AndroidOnnxTtsRunner
import com.wordway.android.platform.AndroidPhotoCompressor
import com.wordway.android.platform.AndroidPlayIntegrityProvider
import com.wordway.android.platform.AndroidPrivacyBlurProcessor
import com.wordway.android.platform.AndroidSoundEffectsAdapter
import com.wordway.android.platform.AndroidSpeechRecognizerAdapter
import com.wordway.android.platform.AndroidSpeechRecognizerPortAdapter
import com.wordway.android.platform.AndroidTextToSpeechAdapter
import com.wordway.android.platform.GoogleAiEdgeLiteRtAdapter
import com.wordway.android.platform.GooglePlayIntegritySdkBridge
import com.wordway.android.platform.MomentsReleaseGate
import com.wordway.android.platform.OrtOnnxSessionEngine
import com.wordway.android.ui.WordwayAppShell
import com.wordway.android.ui.WordwayNavTab
import com.wordway.shared.core.Level
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.WordwayEndpointConfig
import com.wordway.shared.core.ask.ConnectivityPort
import com.wordway.shared.core.createAndroidWordwayCore
import com.wordway.shared.core.engine.CloudEngine
import com.wordway.shared.core.engine.LiteRtOnDeviceInferencePort
import com.wordway.shared.core.engine.LocalEngine
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.speech.CompositeNeuralSpeechRecognizerPort
import com.wordway.shared.core.speech.CompositeNeuralTextToSpeechPort
import com.wordway.shared.core.speech.OnnxSpeechPackRouter
import com.wordway.shared.core.speech.SpeechMemoryGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var core: WordwayCore? = null
    private var ttsAdapter: AndroidTextToSpeechAdapter? = null
    private var onnxSessionEngine: OrtOnnxSessionEngine? = null
    private var onnxTtsRunner: AndroidOnnxTtsRunner? = null
    private var onnxAsrRunner: AndroidOnnxAsrRunner? = null
    private var speechMemoryGate: SpeechMemoryGate? = null
    private var liteRtInferencePort: LiteRtOnDeviceInferencePort? = null
    private var cameraController: AndroidCameraController? = null
    private var audioRecorder: AndroidAudioRecorder? = null
    private var speechRecognizer: AndroidSpeechRecognizerAdapter? = null
    private var soundEffectsAdapter: AndroidSoundEffectsAdapter? = null
    private var stickerProcessor: AndroidMagicTouchStickerProcessor? = null
    private var modelPackTransferAdapter: AndroidModelPackTransferAdapter? = null
    private val httpTransports = mutableListOf<AndroidHttpTransport>()
    private val activityIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prewarmLock = Any()
    private var prewarmJob: Job? = null
    private val selectedPhotoUriState = mutableStateOf<String?>(null)
    private val requestedTabState = mutableStateOf<WordwayNavTab?>(null)
    private val ttsNoticeState = mutableStateOf<String?>(null)
    private val momentsFeatureEnabled: Boolean =
        MomentsReleaseGate.isMomentsFeatureEnabled(
            flagEnabled = BuildConfig.WORDWAY_ENABLE_MOMENTS,
            isDebugBuild = BuildConfig.DEBUG,
            momentsBaseUrl = BuildConfig.WORDWAY_MOMENTS_BASE_URL,
            googleWebClientId = BuildConfig.WORDWAY_GOOGLE_WEB_CLIENT_ID,
        )

    private lateinit var photoCompressor: AndroidPhotoCompressor

    private val pickPhotoLauncher =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) {
                val batterySaver =
                    core
                        ?.learner
                        ?.current()
                        ?.batterySaver == true
                activityIoScope.launch {
                    val compressedUri = photoCompressor.compressAndStripExif(uri, batterySaver = batterySaver)
                    if (compressedUri != null) {
                        withContext(Dispatchers.Main) {
                            selectedPhotoUriState.value = compressedUri
                        }
                    }
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)
        enableEdgeToEdge(
            statusBarStyle =
                SystemBarStyle.auto(
                    android.graphics.Color.TRANSPARENT,
                    android.graphics.Color.TRANSPARENT,
                ),
            navigationBarStyle =
                SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )

        photoCompressor = AndroidPhotoCompressor(applicationContext)
        val camera = AndroidCameraController(applicationContext, photoCompressor)
        cameraController = camera
        val recorder = AndroidAudioRecorder(applicationContext)
        audioRecorder = recorder
        val connectivityPort =
            object : ConnectivityPort {
                override fun isOffline(): Boolean {
                    val manager =
                        applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                            ?: return false
                    val network = manager.activeNetwork ?: return true
                    val capabilities = manager.getNetworkCapabilities(network) ?: return true
                    return !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                }
            }
        val speechAdapter = AndroidSpeechRecognizerAdapter(applicationContext)
        speechRecognizer = speechAdapter
        val speechPortAdapter =
            AndroidSpeechRecognizerPortAdapter(
                adapter = speechAdapter,
                isNetworkConnected = { !connectivityPort.isOffline() },
                requireOnDeviceOnly = {
                    val mode =
                        core
                            ?.learner
                            ?.state
                            ?.value
                            ?.processingMode
                    mode != ProcessingMode.CLOUD
                },
            )
        val soundEffects = AndroidSoundEffectsAdapter(applicationContext)
        soundEffectsAdapter = soundEffects
        val magicTouchProcessor = AndroidMagicTouchStickerProcessor(applicationContext)
        stickerProcessor = magicTouchProcessor
        val privacyBlurProcessor = AndroidPrivacyBlurProcessor(applicationContext)
        val probe = AndroidDeviceCapabilityProbe(applicationContext)
        val deviceCapabilities = probe.probe()
        val isLowRamConstrained = {
            SpeechMemoryGate.isLowRamConstrained(deviceCapabilities.totalRamMb)
        }
        val memoryGate = SpeechMemoryGate(isLowRamConstrained = isLowRamConstrained)
        speechMemoryGate = memoryGate
        val adapter =
            AndroidTextToSpeechAdapter(
                context = applicationContext,
                onMissingLocaleMessage = { msg -> runOnUiThread { ttsNoticeState.value = msg } },
            )
        ttsAdapter = adapter

        val endpointConfig =
            WordwayEndpointConfig.fromRaw(
                cloudBaseUrl = BuildConfig.WORDWAY_CLOUD_BASE_URL,
                momentsBaseUrl = BuildConfig.WORDWAY_MOMENTS_BASE_URL,
                appVersion = BuildConfig.WORDWAY_APP_VERSION,
                attestationPlatform = CloudEngine.ATTESTATION_PLATFORM_ANDROID,
                modelPackBaseUrl = BuildConfig.WORDWAY_MODEL_PACK_BASE_URL,
            )
        val transferAdapter = AndroidModelPackTransferAdapter(applicationContext)
        modelPackTransferAdapter = transferAdapter
        val storageAdapter = AndroidModelPackStorageAdapter(applicationContext)

        val sessionEngine = OrtOnnxSessionEngine(cacheDirProvider = { applicationContext.cacheDir })
        onnxSessionEngine = sessionEngine
        val neuralTtsRunner =
            AndroidOnnxTtsRunner(
                sessionEngine = sessionEngine,
                shouldEvictAfterTurn = isLowRamConstrained,
            )
        onnxTtsRunner = neuralTtsRunner
        val neuralAsrRunner =
            AndroidOnnxAsrRunner(
                sessionEngine = sessionEngine,
                audioCapture = AndroidAudioRecorderAsrCapture(recorder),
                shouldEvictAfterTurn = isLowRamConstrained,
            )
        onnxAsrRunner = neuralAsrRunner
        val speechDirectoryLookup: (String) -> String? = { packId ->
            val activeCore = core
            if (activeCore != null) {
                activeCore.modelPacks.installedDirectoryPath(packId)
            } else {
                ModelPackCatalog.descriptorFor(packId)?.let(storageAdapter::installedDirectoryPath)
            }
        }
        val compositeTtsPort =
            CompositeNeuralTextToSpeechPort(
                neuralRunner = neuralTtsRunner,
                fallbackPort = adapter,
                directoryLookup = speechDirectoryLookup,
                speechMemoryGate = memoryGate,
                preferredPackIdProvider = { core?.learner?.current()?.preferredTtsPackId },
                onFallbackDiagnostic = { reason ->
                    runCatching { Log.w("WordwayOnnxSpeech", "ONNX TTS fallback -> OS: $reason") }
                },
            )
        val compositeAsrPort =
            CompositeNeuralSpeechRecognizerPort(
                neuralRunner = neuralAsrRunner,
                fallbackPort = speechPortAdapter,
                directoryLookup = speechDirectoryLookup,
                speechMemoryGate = memoryGate,
                onFallbackDiagnostic = { reason ->
                    runCatching { Log.w("WordwayOnnxSpeech", "ONNX ASR fallback -> OS: $reason") }
                },
            )

        val inferencePort =
            LiteRtOnDeviceInferencePort(
                modelPathProvider = { core?.modelPacks?.activeInstalledCoreFilePath() },
                nativeRuntime =
                    GoogleAiEdgeLiteRtAdapter(
                        cacheDirProvider = { applicationContext.cacheDir.absolutePath },
                    ),
                imageResizer = AndroidImageResizerAdapter,
                localMediaLoader = AndroidHttpTransport::readLocalUriBytes,
                allowDemoFallback = false,
                onRuntimeFallback = { err ->
                    runCatching {
                        Log.w(
                            "WordwayLiteRt",
                            "LiteRT fallback: ${err.javaClass.simpleName}: ${err.message}",
                            err,
                        )
                    }
                },
                onBeforeNativeInference = { memoryGate.onBeforeCoreInference() },
                onAfterNativeInference = { memoryGate.onAfterCoreInference() },
            )
        liteRtInferencePort = inferencePort

        val benchmarkAdapter =
            AndroidModelPackBenchmarkAdapter(
                deviceProbe = probe,
                benchmarkRunner = { modelFile, packId ->
                    inferencePort.runBenchmark(modelPath = modelFile.absolutePath, packId = packId)
                },
            )

        var readyCheck: () -> Boolean = { false }
        val engine =
            LocalEngine(
                inferencePort = inferencePort,
                isCorePackReady = { readyCheck() },
                allowDemoFallback = false,
            )
        val deviceIdStore = AndroidDeviceIdStore(applicationContext)
        val cloudProjectNumber =
            BuildConfig.WORDWAY_PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER
                .trim()
                .toLongOrNull()
                ?.takeIf { it > 0L }
        val attestationProvider =
            AndroidPlayIntegrityProvider(
                playIntegrityBridge =
                    GooglePlayIntegritySdkBridge(
                        context = applicationContext,
                        cloudProjectNumber = cloudProjectNumber,
                    ),
                devAttestationSecret = BuildConfig.WORDWAY_ATTESTATION_SECRET_DEV,
                isDebugBuild = BuildConfig.DEBUG,
            )
        val backendWiring =
            AndroidBackendFactory.build(
                localEngine = engine,
                config = endpointConfig,
                deviceIdProvider = { deviceIdStore.getOrCreateDeviceId() },
                isDebugBuild = BuildConfig.DEBUG,
                attestationProvider = attestationProvider,
                onTransportCreated = { transport -> httpTransports.add(transport) },
            )

        val secureTokenStorage = AndroidKeystoreTokenStorage(applicationContext)
        val googleAuthAdapter =
            AndroidGoogleAuthAdapter(
                activityContext = this,
                webClientId = BuildConfig.WORDWAY_GOOGLE_WEB_CLIENT_ID,
            )

        val wordwayCore =
            createAndroidWordwayCore(
                context = applicationContext,
                engine = backendWiring.engine,
                momentsTransport = backendWiring.momentsTransport,
                secureTokenStorage = secureTokenStorage,
                textToSpeechPort = compositeTtsPort,
                objectCutoutPort = magicTouchProcessor.asObjectCutoutPort(),
                connectivityPort = connectivityPort,
                modelPackTransferPort = transferAdapter,
                modelPackStoragePort = storageAdapter,
                modelPackBenchmarkPort = benchmarkAdapter,
                modelPackMirrorBaseUrl = endpointConfig.modelPackBaseUrl,
                onOfflineCoreInstalled = { _, _ -> launchPrewarm() },
                soundEffectsPort = soundEffects,
                speechRecognizerPort = compositeAsrPort,
                speechMemoryGate = memoryGate,
            )
        core = wordwayCore
        readyCheck = { wordwayCore.modelPacks.isOfflineCoreReady() }
        val ttsOrchestrator = requireNotNull(wordwayCore.ttsOrchestrator)

        val currentLearner = wordwayCore.learner.current()
        if (currentLearner.onboardingCompleted && wordwayCore.learner.activeTrack() == null) {
            wordwayCore.learner.createTrack(targetLanguage = TargetLanguage.EN, level = Level.A2)
        }
        val savedBenchmarkTtftMs =
            wordwayCore.learner
                .current()
                .lastBenchmark
                ?.ttftMs
        wordwayCore.learner.assessDevice(deviceCapabilities.copy(benchmarkLatencyMs = savedBenchmarkTtftMs))

        // Run pack startup reconciliation, stale temp-media pruning, and offline pre-warm off the UI thread.
        activityIoScope.launch {
            runCatching { wordwayCore.modelPacks.reconcileOnStartup() }
            runCatching { camera.pruneStaleCaptures() }
            runCatching { recorder.pruneStaleCaptures() }
            runCatching { privacyBlurProcessor.pruneStaleUploads() }
            runCatching {
                if (wordwayCore.learner.state.value.tracks.size <= 1) {
                    val retainedPhotoUris =
                        wordwayCore.cards
                            .collection()
                            .flatMap { card -> card.photos.map { photo -> photo.uri } }
                            .toSet()
                    photoCompressor.pruneOrphanedPhotos(retainedPhotoUris)
                    magicTouchProcessor.pruneOrphanedStickers(retainedPhotoUris)
                }
            }
            launchPrewarm()
        }

        setContent {
            WordwayAppShell(
                core = wordwayCore,
                ttsOrchestrator = ttsOrchestrator,
                cameraController = camera,
                audioRecorder = recorder,
                speechRecognizer = speechAdapter,
                photoCompressor = photoCompressor,
                stickerProcessor = magicTouchProcessor,
                privacyBlurProcessor = privacyBlurProcessor,
                requestedTab = requestedTabState.value,
                onConsumedRequestedTab = { requestedTabState.value = null },
                enableMoments = momentsFeatureEnabled,
                isCloudConfigured = endpointConfig.isCloudEnabled,
                selectedPhotoUri = selectedPhotoUriState.value,
                onSelectPhotoUri = { selectedPhotoUriState.value = it },
                onPickGalleryPhoto = {
                    pickPhotoLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                },
                onRequestGoogleSignIn = { googleAuthAdapter.signIn() },
                externalNoticeMessage = ttsNoticeState.value,
                onDismissExternalNotice = { ttsNoticeState.value = null },
                onPrewarmTtsTerm = { term, lang ->
                    if (memoryGate.tryAcquireSpeechExecution()) {
                        try {
                            val resolved =
                                OnnxSpeechPackRouter.resolveTtsPack(
                                    language = lang,
                                    preferredPackId = wordwayCore.learner.current().preferredTtsPackId,
                                    directoryLookup = speechDirectoryLookup,
                                )
                            if (resolved != null) {
                                val prefs = ttsOrchestrator.preferences.value
                                neuralTtsRunner.prewarm(
                                    pack = resolved,
                                    text = term,
                                    language = lang,
                                    speechRate = prefs.speechRate,
                                    voiceId = prefs.preferredVoices[lang],
                                )
                            }
                        } finally {
                            memoryGate.releaseSpeechExecution()
                        }
                    }
                },
            )
        }
    }

    private fun launchPrewarm() {
        val currentCore = core ?: return
        val currentInference = liteRtInferencePort ?: return
        if (currentCore.learner.current().processingMode != ProcessingMode.OFFLINE ||
            !currentCore.modelPacks.isOfflineCoreReady()
        ) {
            return
        }
        synchronized(prewarmLock) {
            if (prewarmJob?.isActive == true) return
            prewarmJob =
                activityIoScope.launch {
                    currentInference.prewarmIfReady()
                }
        }
    }

    override fun onStart() {
        super.onStart()
        core?.setAppForeground(true)
    }

    override fun onStop() {
        core?.setAppForeground(false)
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            speechMemoryGate?.evictAll()
        }
    }

    override fun onDestroy() {
        core?.setBackgroundMusicActive(false)
        activityIoScope.cancel()
        synchronized(prewarmLock) {
            prewarmJob?.cancel()
            prewarmJob = null
        }
        modelPackTransferAdapter?.close()
        modelPackTransferAdapter = null
        httpTransports.forEach { transport -> runCatching { transport.close() } }
        httpTransports.clear()
        core?.close()
        core = null
        soundEffectsAdapter?.stopAll()
        soundEffectsAdapter = null
        liteRtInferencePort?.close()
        liteRtInferencePort = null
        stickerProcessor?.close()
        stickerProcessor = null
        cameraController?.shutdown()
        cameraController = null
        audioRecorder?.cancelAndRelease()
        audioRecorder = null
        onnxTtsRunner?.evictSessions()
        onnxTtsRunner = null
        onnxAsrRunner?.evictSessions()
        onnxAsrRunner = null
        speechMemoryGate = null
        onnxSessionEngine?.close()
        onnxSessionEngine = null
        speechRecognizer?.shutdown()
        speechRecognizer = null
        ttsAdapter?.shutdown()
        ttsAdapter = null
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme.equals("wordway", ignoreCase = true) && data.host.equals("moments", ignoreCase = true)) {
            if (momentsFeatureEnabled) {
                requestedTabState.value = WordwayNavTab.MOMENTS
            }
        }
    }
}
