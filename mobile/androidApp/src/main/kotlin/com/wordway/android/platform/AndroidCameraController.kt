package com.wordway.android.platform

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.coroutines.resume

enum class CameraAvailabilityState {
    LIVE_READY,
    PERMISSION_REQUIRED,
    PERMISSION_DENIED,
    UNAVAILABLE,
}

data class CameraCaptureResult(
    val photoUri: String?,
    val usedLiveCamera: Boolean,
    val errorMessageVi: String? = null,
)

object CameraFallbackPolicy {
    fun resolveAvailability(
        hasPermission: Boolean,
        hasCameraHardware: Boolean,
        permissionPreviouslyRequested: Boolean,
        bindFailed: Boolean,
    ): CameraAvailabilityState =
        when {
            !hasCameraHardware || bindFailed -> CameraAvailabilityState.UNAVAILABLE
            hasPermission -> CameraAvailabilityState.LIVE_READY
            permissionPreviouslyRequested -> CameraAvailabilityState.PERMISSION_DENIED
            else -> CameraAvailabilityState.PERMISSION_REQUIRED
        }
}

/**
 * Manages CameraX lifecycle binding, runtime permission probing, and EXIF-stripped photo capture
 * with crash-free fallback to the Bé Cam Studio viewfinder on emulators or denied permissions.
 */
class AndroidCameraController(
    private val context: Context,
    private val photoCompressor: AndroidPhotoCompressor,
) {
    private val captureExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var cameraProvider: ProcessCameraProvider? = null

    @Volatile
    private var imageCapture: ImageCapture? = null

    @Volatile
    private var boundPreviewView: PreviewView? = null

    @Volatile
    private var boundLifecycleOwner: LifecycleOwner? = null

    @Volatile
    private var boundCameraSelector: CameraSelector? = null

    @Volatile
    private var boundPreviewUseCase: Preview? = null

    @Volatile
    private var boundStatusCallback: ((CameraAvailabilityState) -> Unit)? = null

    @Volatile
    private var previewPaused: Boolean = false

    private fun runOnMainThread(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            ContextCompat.getMainExecutor(context).execute(block)
        }
    }

    private fun bindUseCases(
        provider: ProcessCameraProvider,
        lifecycleOwner: LifecycleOwner,
        selector: CameraSelector,
        previewView: PreviewView,
    ) {
        val previewUseCase =
            Preview.Builder().build().also { preview ->
                preview.surfaceProvider = previewView.surfaceProvider
            }
        val captureUseCase =
            ImageCapture
                .Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()

        provider.unbindAll()
        provider.bindToLifecycle(lifecycleOwner, selector, previewUseCase, captureUseCase)
        boundPreviewUseCase = previewUseCase
        imageCapture = captureUseCase
    }

    fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun hasCameraHardware(): Boolean =
        runCatching {
            val pm = context.packageManager
            pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) ||
                pm.hasSystemFeature(PackageManager.FEATURE_CAMERA) ||
                pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)
        }.getOrDefault(false)

    fun currentAvailability(
        permissionPreviouslyRequested: Boolean = false,
        bindFailed: Boolean = false,
    ): CameraAvailabilityState =
        CameraFallbackPolicy.resolveAvailability(
            hasPermission = hasCameraPermission(),
            hasCameraHardware = hasCameraHardware(),
            permissionPreviouslyRequested = permissionPreviouslyRequested,
            bindFailed = bindFailed,
        )

    fun bindToPreview(
        previewView: PreviewView,
        lifecycleOwner: LifecycleOwner,
        onStatusChanged: (CameraAvailabilityState) -> Unit,
    ) {
        applyCompatiblePreview(previewView)
        boundPreviewView = previewView
        boundLifecycleOwner = lifecycleOwner
        boundStatusCallback = onStatusChanged
        if (!hasCameraHardware()) {
            onStatusChanged(CameraAvailabilityState.UNAVAILABLE)
            return
        }
        if (!hasCameraPermission()) {
            onStatusChanged(CameraAvailabilityState.PERMISSION_REQUIRED)
            return
        }

        val providerFuture =
            runCatching { ProcessCameraProvider.getInstance(context) }.getOrElse {
                onStatusChanged(CameraAvailabilityState.UNAVAILABLE)
                return
            }

        providerFuture.addListener(
            {
                runCatching {
                    if (boundPreviewView !== previewView || boundLifecycleOwner !== lifecycleOwner) {
                        return@runCatching
                    }
                    val provider = providerFuture.get()
                    cameraProvider = provider

                    val selector =
                        when {
                            provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) ->
                                CameraSelector.DEFAULT_BACK_CAMERA
                            provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) ->
                                CameraSelector.DEFAULT_FRONT_CAMERA
                            else -> null
                        }

                    if (selector == null) {
                        boundCameraSelector = null
                        boundPreviewUseCase = null
                        imageCapture = null
                        onStatusChanged(CameraAvailabilityState.UNAVAILABLE)
                        return@runCatching
                    }

                    boundCameraSelector = selector
                    if (previewPaused) {
                        provider.unbindAll()
                        boundPreviewUseCase = null
                        imageCapture = null
                    } else {
                        bindUseCases(
                            provider = provider,
                            lifecycleOwner = lifecycleOwner,
                            selector = selector,
                            previewView = previewView,
                        )
                    }
                    onStatusChanged(CameraAvailabilityState.LIVE_READY)
                }.onFailure {
                    boundPreviewUseCase = null
                    imageCapture = null
                    onStatusChanged(CameraAvailabilityState.UNAVAILABLE)
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    /**
     * Unbinds CameraX preview/capture streaming during Thinking/Result overlays so 30 fps ISP/GPU
     * uploads never contend with Gemma 4 inference while keeping the TextureView mounted (`ADR-0015`).
     */
    fun pausePreview() {
        previewPaused = true
        runOnMainThread {
            if (!previewPaused) return@runOnMainThread
            runCatching { cameraProvider?.unbindAll() }
            boundPreviewUseCase = null
            imageCapture = null
        }
    }

    /**
     * Rebinds CameraX preview/capture onto the mounted TextureView when returning to Viewfinder.
     */
    fun resumePreview() {
        previewPaused = false
        runOnMainThread {
            if (previewPaused || boundPreviewUseCase != null) return@runOnMainThread
            val provider = cameraProvider ?: return@runOnMainThread
            val owner = boundLifecycleOwner ?: return@runOnMainThread
            val selector = boundCameraSelector ?: return@runOnMainThread
            val previewView = boundPreviewView ?: return@runOnMainThread
            if (!hasCameraPermission()) return@runOnMainThread
            runCatching {
                bindUseCases(
                    provider = provider,
                    lifecycleOwner = owner,
                    selector = selector,
                    previewView = previewView,
                )
            }.onFailure { err ->
                Log.w(TAG, "Failed to rebind CameraX preview on resume: ${err.message}", err)
                boundPreviewUseCase = null
                imageCapture = null
                boundStatusCallback?.invoke(CameraAvailabilityState.UNAVAILABLE)
            }
        }
    }

    suspend fun capturePhoto(batterySaver: Boolean = false): CameraCaptureResult {
        val activeCapture = imageCapture
        if (activeCapture == null || !hasCameraPermission()) {
            return CameraCaptureResult(
                photoUri = null,
                usedLiveCamera = false,
            )
        }

        val tempDir = File(context.cacheDir, CAMERA_CAPTURE_CACHE_DIR).apply { mkdirs() }
        val tempFile = File(tempDir, "$CAMERA_CAPTURE_PREFIX${UUID.randomUUID()}.jpg")

        val captureOutcome =
            suspendCancellableCoroutine<Result<File>> { continuation ->
                val outputOptions = ImageCapture.OutputFileOptions.Builder(tempFile).build()
                runCatching {
                    activeCapture.takePicture(
                        outputOptions,
                        captureExecutor,
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                if (continuation.isActive) {
                                    continuation.resume(Result.success(tempFile))
                                }
                            }

                            override fun onError(exception: ImageCaptureException) {
                                if (continuation.isActive) {
                                    continuation.resume(Result.failure(exception))
                                }
                            }
                        },
                    )
                }.onFailure { err ->
                    if (continuation.isActive) {
                        continuation.resume(Result.failure(err))
                    }
                }
            }

        return withContext(Dispatchers.IO) {
            try {
                if (captureOutcome.isFailure || !tempFile.exists()) {
                    return@withContext CameraCaptureResult(
                        photoUri = null,
                        usedLiveCamera = false,
                        errorMessageVi = "Không thể chụp khung hình trực tiếp — dùng khung ngắm Studio.",
                    )
                }
                val compressedUri =
                    photoCompressor.compressAndStripExif(
                        sourceUri = Uri.fromFile(tempFile),
                        batterySaver = batterySaver,
                    )
                if (compressedUri != null) {
                    CameraCaptureResult(
                        photoUri = compressedUri,
                        usedLiveCamera = true,
                    )
                } else {
                    CameraCaptureResult(
                        photoUri = null,
                        usedLiveCamera = false,
                        errorMessageVi = "Không thể xử lý ảnh vừa chụp.",
                    )
                }
            } finally {
                runCatching { tempFile.delete() }
                pruneStaleCaptures()
            }
        }
    }

    /**
     * Captures the current rendered TextureView frame synchronously in RAM on the main thread
     * so shutter taps show Frame 0 immediately without waiting for async disk decode (`ADR-0014`).
     */
    fun capturePreviewSnapshotBitmap(): ImageBitmap? {
        val preview = boundPreviewView ?: return null
        return runCatching {
            preview.bitmap?.asImageBitmap()
        }.getOrNull()
    }

    fun pruneStaleCaptures() {
        TempMediaCachePruner.pruneDirectory(
            directory = File(context.cacheDir, CAMERA_CAPTURE_CACHE_DIR),
            maxFiles = MAX_CAMERA_CAPTURE_FILES,
            maxAgeMs = CAMERA_CAPTURE_TTL_MS,
            prefixFilter = CAMERA_CAPTURE_PREFIX,
        )
    }

    fun unbind() {
        previewPaused = false
        boundPreviewView = null
        boundLifecycleOwner = null
        boundCameraSelector = null
        boundPreviewUseCase = null
        boundStatusCallback = null
        runCatching { cameraProvider?.unbindAll() }
        imageCapture = null
    }

    fun shutdown() {
        unbind()
        runCatching { captureExecutor.shutdownNow() }
    }

    companion object {
        private const val TAG = "WordwayCamera"
        private const val CAMERA_CAPTURE_CACHE_DIR = "camera_captures"
        private const val CAMERA_CAPTURE_PREFIX = "capture-"
        private const val MAX_CAMERA_CAPTURE_FILES = 8
        private const val CAMERA_CAPTURE_TTL_MS = 60L * 60L * 1000L
    }
}

@Composable
fun WordwayLiveCameraPreview(
    controller: AndroidCameraController,
    onAvailabilityChanged: (CameraAvailabilityState) -> Unit,
    modifier: Modifier = Modifier,
    isPaused: Boolean = false,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView =
        remember(context) {
            PreviewView(context).apply {
                applyCompatiblePreview(this)
                layoutParams =
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
            }
        }

    DisposableEffect(controller, lifecycleOwner, previewView) {
        controller.bindToPreview(
            previewView = previewView,
            lifecycleOwner = lifecycleOwner,
            onStatusChanged = onAvailabilityChanged,
        )
        onDispose {
            controller.unbind()
        }
    }

    LaunchedEffect(controller, isPaused) {
        if (isPaused) {
            controller.pausePreview()
        } else {
            controller.resumePreview()
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier,
    )
}

internal fun applyCompatiblePreview(previewView: PreviewView) {
    previewView.implementationMode.declaringJavaClass.enumConstants
        ?.firstOrNull { it.name == "COMPATIBLE" }
        ?.let { compatible -> previewView.implementationMode = compatible }
}
