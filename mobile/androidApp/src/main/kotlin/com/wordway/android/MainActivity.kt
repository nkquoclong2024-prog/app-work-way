package com.wordway.android

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.StatFs
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import com.wordway.android.platform.AndroidAudioRecorder
import com.wordway.android.platform.AndroidBackendFactory
import com.wordway.android.platform.AndroidCameraController
import com.wordway.android.platform.AndroidDeviceCapabilityProbe
import com.wordway.android.platform.AndroidDeviceIdStore
import com.wordway.android.platform.AndroidLiteRtInferencePort
import com.wordway.android.platform.AndroidMagicTouchStickerProcessor
import com.wordway.android.platform.AndroidModelPackDownloader
import com.wordway.android.platform.AndroidPhotoCompressor
import com.wordway.android.platform.AndroidPlayIntegrityProvider
import com.wordway.android.platform.AndroidPrivacyBlurProcessor
import com.wordway.android.platform.AndroidSpeechRecognizerAdapter
import com.wordway.android.platform.AndroidTextToSpeechAdapter
import com.wordway.android.platform.GoogleAiEdgeLiteRtAdapter
import com.wordway.android.platform.GooglePlayIntegritySdkBridge
import com.wordway.android.ui.WordwayAppShell
import com.wordway.android.ui.WordwayNavTab
import com.wordway.shared.core.Level
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayEndpointConfig
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.ask.ConnectivityPort
import com.wordway.shared.core.createAndroidWordwayCore
import com.wordway.shared.core.engine.CloudEngine
import com.wordway.shared.core.engine.LocalEngine
import com.wordway.shared.core.packs.ModelPackCatalog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var viewModel: WordwayViewModel? = null
    private var ttsAdapter: AndroidTextToSpeechAdapter? = null
    private var liteRtInferencePort: AndroidLiteRtInferencePort? = null
    private var cameraController: AndroidCameraController? = null
    private var audioRecorder: AndroidAudioRecorder? = null
    private var speechRecognizer: AndroidSpeechRecognizerAdapter? = null
    private var modelPackDownloader: AndroidModelPackDownloader? = null
    private var stickerProcessor: AndroidMagicTouchStickerProcessor? = null
    private var prewarmJob: Job? = null
    private val selectedPhotoUriState = mutableStateOf<String?>(null)
    private val requestedTabState = mutableStateOf<WordwayNavTab?>(null)

    private lateinit var photoCompressor: AndroidPhotoCompressor

    private val pickPhotoLauncher =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) {
                val batterySaver =
                    viewModel
                        ?.uiState
                        ?.value
                        ?.learner
                        ?.batterySaver == true
                val compressedUri = photoCompressor.compressAndStripExif(uri, batterySaver = batterySaver)
                if (compressedUri != null) {
                    selectedPhotoUriState.value = compressedUri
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
        val speechAdapter = AndroidSpeechRecognizerAdapter(applicationContext)
        speechRecognizer = speechAdapter
        val magicTouchProcessor = AndroidMagicTouchStickerProcessor(applicationContext)
        stickerProcessor = magicTouchProcessor
        val privacyBlurProcessor = AndroidPrivacyBlurProcessor(applicationContext)
        val probe = AndroidDeviceCapabilityProbe(applicationContext)
        val adapter = AndroidTextToSpeechAdapter(applicationContext)
        ttsAdapter = adapter

        val endpointConfig =
            WordwayEndpointConfig.fromRaw(
                cloudBaseUrl = BuildConfig.WORDWAY_CLOUD_BASE_URL,
                momentsBaseUrl = BuildConfig.WORDWAY_MOMENTS_BASE_URL,
                appVersion = BuildConfig.WORDWAY_APP_VERSION,
                attestationPlatform = CloudEngine.ATTESTATION_PLATFORM_ANDROID,
                modelPackBaseUrl = BuildConfig.WORDWAY_MODEL_PACK_BASE_URL,
            )
        val downloader =
            AndroidModelPackDownloader(
                context = applicationContext,
                mirrorBaseUrl = endpointConfig.modelPackBaseUrl,
            )
        modelPackDownloader = downloader

        val inferencePort =
            AndroidLiteRtInferencePort(
                modelFileProvider = {
                    val activeDescriptor =
                        viewModel?.activeCoreModelPackDescriptor()
                            ?: ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_PACK_ID)
                    activeDescriptor?.let { descriptor ->
                        downloader.installedModelFile(descriptor)
                    }
                },
                runtimeAdapter =
                    GoogleAiEdgeLiteRtAdapter(
                        cacheDirProvider = { applicationContext.cacheDir.absolutePath },
                    ),
                allowDemoFallback = false,
            )
        liteRtInferencePort = inferencePort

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
            )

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

        val core =
            createAndroidWordwayCore(
                context = applicationContext,
                engine = backendWiring.engine,
                momentsTransport = backendWiring.momentsTransport,
                textToSpeechPort = adapter,
                objectCutoutPort = magicTouchProcessor.asObjectCutoutPort(),
                connectivityPort = connectivityPort,
            )
        readyCheck = { core.isOfflineCoreReady() }
        val ttsOrchestrator = requireNotNull(core.ttsOrchestrator)

        val vm = WordwayViewModel(core)
        viewModel = vm

        val (installedPackIds, partialBytesByPackId) = downloader.scanDiskState(ModelPackCatalog.entries)
        vm.reconcileModelPackStorage(
            installedPackIdsOnDisk = installedPackIds,
            partialBytesByPackId = partialBytesByPackId,
        )

        if (vm.uiState.value.activeTrack == null) {
            vm.createTrack(targetLanguage = TargetLanguage.EN, level = Level.A2)
        }
        val savedBenchmarkTtftMs =
            vm.uiState.value.learner.lastBenchmark
                ?.ttftMs
        vm.assessDevice(probe.probe().copy(benchmarkLatencyMs = savedBenchmarkTtftMs))

        // Background pre-warm eliminates cold-start weight loading on the first photo capture.
        if (vm.uiState.value.processingMode == ProcessingMode.OFFLINE && vm.isOfflineCoreReady()) {
            prewarmJob =
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    inferencePort.prewarmIfReady()
                }
        }

        setContent {
            WordwayAppShell(
                viewModel = vm,
                ttsOrchestrator = ttsOrchestrator,
                cameraController = camera,
                audioRecorder = recorder,
                speechRecognizer = speechAdapter,
                photoCompressor = photoCompressor,
                stickerProcessor = magicTouchProcessor,
                privacyBlurProcessor = privacyBlurProcessor,
                modelPackDownloader = downloader,
                onRunModelBenchmark = { packId ->
                    val descriptor = ModelPackCatalog.descriptorFor(packId) ?: return@WordwayAppShell null
                    val file = downloader.installedModelFile(descriptor) ?: return@WordwayAppShell null
                    runCatching {
                        val metrics = inferencePort.runBenchmark(modelFile = file, packId = packId)
                        vm.recordOfflineBenchmark(metrics)
                        vm.assessDevice(probe.probe().copy(benchmarkLatencyMs = metrics.ttftMs))
                        metrics
                    }.getOrNull()
                },
                requestedTab = requestedTabState.value,
                onConsumedRequestedTab = { requestedTabState.value = null },
                enableMoments = BuildConfig.WORDWAY_ENABLE_MOMENTS,
                isCloudConfigured = endpointConfig.isCloudEnabled,
                selectedPhotoUri = selectedPhotoUriState.value,
                onSelectPhotoUri = { selectedPhotoUriState.value = it },
                onPickGalleryPhoto = {
                    pickPhotoLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                },
                freeStorageBytesProvider = { StatFs(filesDir.absolutePath).availableBytes },
            )
        }
    }

    override fun onDestroy() {
        prewarmJob?.cancel()
        prewarmJob = null
        modelPackDownloader?.cancelAll()
        modelPackDownloader = null
        liteRtInferencePort?.close()
        liteRtInferencePort = null
        stickerProcessor?.close()
        stickerProcessor = null
        cameraController?.shutdown()
        cameraController = null
        audioRecorder?.cancelAndRelease()
        audioRecorder = null
        speechRecognizer?.shutdown()
        speechRecognizer = null
        ttsAdapter?.shutdown()
        ttsAdapter = null
        viewModel?.close()
        viewModel = null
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
            if (BuildConfig.WORDWAY_ENABLE_MOMENTS) {
                requestedTabState.value = WordwayNavTab.MOMENTS
            }
        }
    }
}
