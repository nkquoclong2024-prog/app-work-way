package com.wordway.android.platform

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.view.ViewGroup
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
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
        useFrontCamera: Boolean = false,
        onStatusChanged: (CameraAvailabilityState) -> Unit,
    ) {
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
                    val provider = providerFuture.get()
                    cameraProvider = provider

                    val preferredSelector =
                        if (useFrontCamera) {
                            CameraSelector.DEFAULT_FRONT_CAMERA
                        } else {
                            CameraSelector.DEFAULT_BACK_CAMERA
                        }
                    val fallbackSelector =
                        if (useFrontCamera) {
                            CameraSelector.DEFAULT_BACK_CAMERA
                        } else {
                            CameraSelector.DEFAULT_FRONT_CAMERA
                        }
                    val selector =
                        when {
                            provider.hasCamera(preferredSelector) -> preferredSelector
                            provider.hasCamera(fallbackSelector) -> fallbackSelector
                            else -> null
                        }

                    if (selector == null) {
                        imageCapture = null
                        onStatusChanged(CameraAvailabilityState.UNAVAILABLE)
                        return@runCatching
                    }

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
                    imageCapture = captureUseCase
                    onStatusChanged(CameraAvailabilityState.LIVE_READY)
                }.onFailure {
                    imageCapture = null
                    onStatusChanged(CameraAvailabilityState.UNAVAILABLE)
                }
            },
            ContextCompat.getMainExecutor(context),
        )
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

    fun pruneStaleCaptures() {
        TempMediaCachePruner.pruneDirectory(
            directory = File(context.cacheDir, CAMERA_CAPTURE_CACHE_DIR),
            maxFiles = MAX_CAMERA_CAPTURE_FILES,
            maxAgeMs = CAMERA_CAPTURE_TTL_MS,
            prefixFilter = CAMERA_CAPTURE_PREFIX,
        )
    }

    fun unbind() {
        runCatching { cameraProvider?.unbindAll() }
        imageCapture = null
    }

    fun shutdown() {
        unbind()
        runCatching { captureExecutor.shutdownNow() }
    }

    companion object {
        private const val CAMERA_CAPTURE_CACHE_DIR = "camera_captures"
        private const val CAMERA_CAPTURE_PREFIX = "capture-"
        private const val MAX_CAMERA_CAPTURE_FILES = 8
        private const val CAMERA_CAPTURE_TTL_MS = 60L * 60L * 1000L
    }
}

@Composable
fun WordwayLiveCameraPreview(
    controller: AndroidCameraController,
    useFrontCamera: Boolean = false,
    onAvailabilityChanged: (CameraAvailabilityState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView =
        remember(context) {
            PreviewView(context).apply {
                layoutParams =
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
            }
        }

    DisposableEffect(controller, lifecycleOwner, previewView, useFrontCamera) {
        controller.bindToPreview(
            previewView = previewView,
            lifecycleOwner = lifecycleOwner,
            useFrontCamera = useFrontCamera,
            onStatusChanged = onAvailabilityChanged,
        )
        onDispose {
            controller.unbind()
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier,
    )
}
