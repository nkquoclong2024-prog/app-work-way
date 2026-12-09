package com.wordway.shared.core

import com.wordway.shared.core.ask.AlwaysOnlineConnectivityPort
import com.wordway.shared.core.ask.ConnectivityPort
import com.wordway.shared.core.ask.NoOpObjectCutoutPort
import com.wordway.shared.core.ask.ObjectCutoutPort
import com.wordway.shared.core.ask.ObjectStickerResult
import com.wordway.shared.core.ask.SessionLock
import com.wordway.shared.core.engine.AppAttestationProvider
import com.wordway.shared.core.engine.CloudEngine
import com.wordway.shared.core.engine.CloudHttpRequest
import com.wordway.shared.core.engine.CloudHttpResponse
import com.wordway.shared.core.engine.CloudHttpTransport
import com.wordway.shared.core.engine.CloudSseFrame
import com.wordway.shared.core.engine.DemoOnDeviceInferencePort
import com.wordway.shared.core.engine.Engine
import com.wordway.shared.core.engine.ImageResizerPort
import com.wordway.shared.core.engine.LiteRtOnDeviceInferencePort
import com.wordway.shared.core.engine.LocalEngine
import com.wordway.shared.core.engine.NativeBenchmarkSample
import com.wordway.shared.core.engine.NativeLiteRtRuntimePort
import com.wordway.shared.core.engine.OnDeviceInferencePort
import com.wordway.shared.core.engine.PassthroughImageResizerPort
import com.wordway.shared.core.moments.InMemorySecureTokenStorage
import com.wordway.shared.core.moments.MomentsRawHttpClient
import com.wordway.shared.core.moments.MomentsRawHttpRequest
import com.wordway.shared.core.moments.MomentsRawHttpResponse
import com.wordway.shared.core.moments.MomentsSessionTokens
import com.wordway.shared.core.moments.MomentsTransport
import com.wordway.shared.core.moments.SecureTokenStoragePort
import com.wordway.shared.core.packs.DeviceCapabilities
import com.wordway.shared.core.packs.ModelPackBenchmarkPort
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackDiskScan
import com.wordway.shared.core.packs.ModelPackStoragePort
import com.wordway.shared.core.packs.ModelPackTransferPort
import com.wordway.shared.core.packs.NoOpModelPackStoragePort
import com.wordway.shared.core.packs.NoOpModelPackTransferPort
import com.wordway.shared.core.packs.OfflineBenchmarkMetrics
import com.wordway.shared.core.packs.PartFileWriter
import com.wordway.shared.core.packs.SingleHopHeaders
import com.wordway.shared.core.packs.SingleHopOutcome
import com.wordway.shared.core.packs.SingleHopRequest
import com.wordway.shared.core.packs.TransferCancellationToken
import com.wordway.shared.core.speech.CompositeNeuralSpeechRecognizerPort
import com.wordway.shared.core.speech.CompositeNeuralTextToSpeechPort
import com.wordway.shared.core.speech.NeuralAsrRunner
import com.wordway.shared.core.speech.NeuralTtsRunner
import com.wordway.shared.core.speech.NoOpSoundEffectsPort
import com.wordway.shared.core.speech.NoOpSpeechRecognizerPort
import com.wordway.shared.core.speech.ResolvedSpeechPack
import com.wordway.shared.core.speech.SoundCue
import com.wordway.shared.core.speech.SoundEffectsPort
import com.wordway.shared.core.speech.SpeechMemoryGate
import com.wordway.shared.core.speech.SpeechRecognitionResult
import com.wordway.shared.core.speech.SpeechRecognizerPort
import com.wordway.shared.core.speech.TextToSpeechPort
import com.wordway.shared.db.createNativeSqlDriver
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Callback-based iOS URLSession bridge for [CloudHttpTransport] (avoids Swift constructing Kotlin Flows).
 */
interface IosCloudHttpBridge {
    fun streamAsk(
        request: CloudHttpRequest,
        onFrame: (CloudSseFrame) -> Unit,
        onComplete: () -> Unit,
    )

    fun cancelAsk(
        request: CloudHttpRequest,
        completion: (CloudHttpResponse) -> Unit,
    )

    fun assessPronunciation(
        request: CloudHttpRequest,
        completion: (CloudHttpResponse) -> Unit,
    )
}

/**
 * Callback-based iOS URLSession bridge for [MomentsRawHttpClient].
 */
interface IosMomentsHttpBridge {
    fun execute(
        request: MomentsRawHttpRequest,
        completion: (MomentsRawHttpResponse) -> Unit,
    )

    fun uploadPresignedPhoto(
        uploadUrl: String,
        contentType: String,
        bytes: ByteArray,
        headers: Map<String, String>,
        completion: (MomentsRawHttpResponse) -> Unit,
    )
}

/**
 * Synchronous iOS Keychain bridge for [SecureTokenStoragePort] (ADR-0009).
 */
interface IosSecureTokenStorageBridge {
    fun readAccessToken(): String?

    fun readRefreshToken(): String?

    fun writeTokens(
        accessToken: String,
        refreshToken: String?,
    )

    fun clearTokens()
}

/**
 * Callback-based iOS App Attest / staging attestation bridge for [AppAttestationProvider].
 */
interface IosAttestationBridge {
    fun attestationToken(
        deviceId: String,
        completion: (String?) -> Unit,
    )
}

/**
 * Callback-based 5-method iOS native LiteRT-LM runtime bridge behind KMP [NativeLiteRtRuntimePort].
 * All 8 multimodal inference orchestration steps live in shared KMP [LiteRtOnDeviceInferencePort].
 */
interface IosNativeLiteRtRuntimeBridge {
    fun prewarm(
        modelPath: String,
        completion: () -> Unit,
    )

    fun generateStreaming(
        modelPath: String,
        prompt: String,
        photoBytes: ByteArray?,
        audioBytes: ByteArray?,
        askId: String,
        onChunk: (String) -> Unit,
        onComplete: (fullOutput: String?, errorMessage: String?) -> Unit,
    )

    fun runBenchmark(
        modelPath: String,
        prompt: String,
        askId: String,
        completion: (NativeBenchmarkSample?) -> Unit,
    )

    fun cancel(askId: String)

    fun close()
}

/**
 * Callback-based iOS Vision subject-cutout bridge for [ObjectCutoutPort].
 */
interface IosObjectCutoutBridge {
    fun segmentToSticker(
        sourcePhotoUri: String,
        tapNormalizedX: Float,
        tapNormalizedY: Float,
        batterySaver: Boolean,
        completion: (String?) -> Unit,
    )
}

/**
 * Callback-based iOS AVSpeechSynthesizer bridge for [TextToSpeechPort].
 */
interface IosTextToSpeechBridge {
    fun hasVoiceFor(language: LanguageCode): Boolean

    fun speak(
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
        completion: () -> Unit,
    )

    fun stop()
}

/**
 * Thin iOS connectivity bridge for [ConnectivityPort].
 */
interface IosConnectivityBridge {
    fun isOffline(): Boolean
}

/**
 * Synchronous iOS AVAudioPlayer / AVAudioEngine bridge for [SoundEffectsPort] (ADR-0010).
 */
interface IosSoundEffectsBridge {
    fun playEffect(cue: SoundCue)

    fun setBackgroundMusicPlaying(playing: Boolean): Boolean

    fun duckBackgroundMusic(ducked: Boolean)

    fun stopAll()
}

/**
 * Callback-based iOS SFSpeechRecognizer bridge for [SpeechRecognizerPort] (ADR-0010).
 */
interface IosSpeechRecognizerBridge {
    fun isAvailable(language: LanguageCode): Boolean

    fun listenOnce(
        languageTag: String,
        onPartial: (String) -> Unit,
        onRmsChanged: (Float) -> Unit,
        onComplete: (SpeechRecognitionResult) -> Unit,
    )

    fun stopListening()

    fun cancel()
}

/**
 * Callback-based iOS ONNX neural TTS runner bridge behind KMP [CompositeNeuralTextToSpeechPort]
 * (ADR-0010).
 */
interface IosNeuralTtsBridge {
    fun speak(
        pack: ResolvedSpeechPack,
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
        completion: (errorMessage: String?) -> Unit,
    )

    fun stop()

    fun evictSessions()
}

/**
 * Callback-based iOS ONNX neural ASR runner bridge behind KMP [CompositeNeuralSpeechRecognizerPort]
 * (ADR-0010).
 */
interface IosNeuralAsrBridge {
    fun listenOnce(
        pack: ResolvedSpeechPack,
        language: LanguageCode,
        languageTag: String,
        onPartial: (String) -> Unit,
        onRmsChanged: (Float) -> Unit,
        onComplete: (SpeechRecognitionResult) -> Unit,
    )

    fun stopListening()

    fun cancel()

    fun evictSessions()
}

/**
 * Callback-based iOS URLSession single-hop bridge for [ModelPackTransferPort] (ADR-0008).
 * Auto-redirects MUST be disabled in `URLSessionTaskDelegate` so KMP owns redirect policy.
 */
interface IosModelPackTransferBridge {
    fun isOnWifi(): Boolean

    fun executeSingleHop(
        request: SingleHopRequest,
        cancellation: TransferCancellationToken,
        onHeaders: (SingleHopHeaders) -> Boolean,
        onChunk: (ByteArray, Int) -> Boolean,
        onComplete: (SingleHopOutcome) -> Unit,
    )
}

/**
 * Error-propagating iOS file-writer bridge for [PartFileWriter] (ADR-0008).
 * Non-null return values signal disk I/O failures propagated back to KMP as exceptions.
 */
interface IosPartFileWriterBridge {
    fun write(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): String?

    fun sync(): String?

    fun close(): String?
}

data class IosPartFileOpenResult(
    val writer: IosPartFileWriterBridge? = null,
    val errorMessage: String? = null,
)

data class IosAtomicCommitResult(
    val installedPath: String? = null,
    val errorMessage: String? = null,
)

/**
 * Error-propagating iOS filesystem & CryptoKit SHA-256 bridge for [ModelPackStoragePort] (ADR-0008).
 */
interface IosModelPackStorageBridge {
    fun freeStorageBytes(): Long

    fun scanFiles(descriptors: List<ModelPackDescriptor>): ModelPackDiskScan

    fun partFileSize(descriptor: ModelPackDescriptor): Long

    fun installedFilePath(descriptor: ModelPackDescriptor): String?

    fun installedDirectoryPath(descriptor: ModelPackDescriptor): String? = null

    fun openPartWriter(
        descriptor: ModelPackDescriptor,
        startOffset: Long,
    ): IosPartFileOpenResult

    fun computeSha256Hex(
        descriptor: ModelPackDescriptor,
        fromPartFile: Boolean,
        cancellation: TransferCancellationToken,
    ): String?

    fun atomicCommitPart(descriptor: ModelPackDescriptor): IosAtomicCommitResult

    fun stagedFileSize(
        descriptor: ModelPackDescriptor,
        relativePath: String,
    ): Long = 0L

    fun openStagedFileWriter(
        descriptor: ModelPackDescriptor,
        relativePath: String,
        startOffset: Long,
    ): IosPartFileOpenResult =
        IosPartFileOpenResult(
            writer = null,
            errorMessage = "staged multi-file writer not implemented",
        )

    fun computeStagedFileSha256Hex(
        descriptor: ModelPackDescriptor,
        relativePath: String,
        cancellation: TransferCancellationToken,
    ): String? = null

    fun atomicCommitStagedDirectory(
        descriptor: ModelPackDescriptor,
        manifestJson: String,
        verifiedBundleSha256: String,
    ): IosAtomicCommitResult =
        IosAtomicCommitResult(
            installedPath = null,
            errorMessage = "staged multi-file commit not implemented",
        )

    fun deletePackFiles(
        descriptor: ModelPackDescriptor,
        deleteInstalled: Boolean,
        deletePart: Boolean,
    )
}

class WordwayIosBackendHandle(
    val core: WordwayCore,
    val endpointConfig: WordwayEndpointConfig,
    val inferencePort: LiteRtOnDeviceInferencePort? = null,
)

private class BridgedIosCloudTransport(
    private val bridge: IosCloudHttpBridge,
    private val onCancelAskStream: ((String) -> Unit)? = null,
) : CloudHttpTransport {
    override fun streamAsk(request: CloudHttpRequest): Flow<CloudSseFrame> =
        callbackFlow {
            val completionLock = SessionLock()
            var completed = false
            bridge.streamAsk(
                request = request,
                onFrame = { frame -> trySend(frame) },
                onComplete = {
                    completionLock.withLock { completed = true }
                    close()
                },
            )
            awaitClose {
                val wasCompleted = completionLock.withLock { completed }
                if (!wasCompleted) {
                    request.fields["ask_id"]?.takeIf { it.isNotBlank() }?.let { askId ->
                        onCancelAskStream?.invoke(askId)
                    }
                }
            }
        }

    override suspend fun cancelAsk(request: CloudHttpRequest): CloudHttpResponse =
        suspendCancellableCoroutine { cont ->
            bridge.cancelAsk(request) { response ->
                if (cont.isActive) {
                    cont.resume(response)
                }
            }
        }

    override suspend fun assessPronunciation(request: CloudHttpRequest): CloudHttpResponse =
        suspendCancellableCoroutine { cont ->
            bridge.assessPronunciation(request) { response ->
                if (cont.isActive) {
                    cont.resume(response)
                }
            }
        }
}

private class BridgedIosMomentsHttpClient(
    private val bridge: IosMomentsHttpBridge,
) : MomentsRawHttpClient {
    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse =
        suspendCancellableCoroutine { cont ->
            bridge.execute(request) { response ->
                if (cont.isActive) {
                    cont.resume(response)
                }
            }
        }

    override suspend fun uploadPresignedPhoto(
        uploadUrl: String,
        contentType: String,
        bytes: ByteArray,
        headers: Map<String, String>,
    ): MomentsRawHttpResponse =
        suspendCancellableCoroutine { cont ->
            bridge.uploadPresignedPhoto(uploadUrl, contentType, bytes, headers) { response ->
                if (cont.isActive) {
                    cont.resume(response)
                }
            }
        }
}

private class BridgedIosSecureTokenStoragePort(
    private val bridge: IosSecureTokenStorageBridge,
) : SecureTokenStoragePort {
    override fun read(): MomentsSessionTokens? {
        val accessToken = bridge.readAccessToken()?.takeIf { it.isNotBlank() } ?: return null
        val refreshToken = bridge.readRefreshToken()?.takeIf { it.isNotBlank() }
        return MomentsSessionTokens(
            accessToken = accessToken,
            refreshToken = refreshToken,
        )
    }

    override fun write(tokens: MomentsSessionTokens) {
        bridge.writeTokens(
            accessToken = tokens.accessToken,
            refreshToken = tokens.refreshToken,
        )
    }

    override fun clear() {
        bridge.clearTokens()
    }
}

private class BridgedIosAttestationProvider(
    private val bridge: IosAttestationBridge?,
) : AppAttestationProvider {
    override suspend fun attestationToken(deviceId: String): String? {
        val activeBridge = bridge ?: return null
        return suspendCancellableCoroutine { cont ->
            activeBridge.attestationToken(deviceId) { token ->
                if (cont.isActive) {
                    cont.resume(token)
                }
            }
        }
    }
}

private class BridgedIosNativeLiteRtRuntimePort(
    private val bridge: IosNativeLiteRtRuntimeBridge,
) : NativeLiteRtRuntimePort {
    override suspend fun prewarm(modelPath: String) {
        suspendCancellableCoroutine { cont ->
            bridge.prewarm(modelPath) {
                if (cont.isActive) {
                    cont.resume(Unit)
                }
            }
        }
    }

    override suspend fun generateStreaming(
        modelPath: String,
        prompt: String,
        photoBytes: ByteArray?,
        audioBytes: ByteArray?,
        askId: String,
        onChunk: (String) -> Unit,
    ): String =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                bridge.cancel(askId)
            }
            bridge.generateStreaming(
                modelPath = modelPath,
                prompt = prompt,
                photoBytes = photoBytes,
                audioBytes = audioBytes,
                askId = askId,
                onChunk = onChunk,
                onComplete = { fullOutput, errorMessage ->
                    if (!cont.isActive) return@generateStreaming
                    if (errorMessage != null) {
                        cont.resumeWithException(RuntimeException(errorMessage))
                    } else {
                        cont.resume(fullOutput.orEmpty())
                    }
                },
            )
        }

    override suspend fun runBenchmark(
        modelPath: String,
        prompt: String,
        askId: String,
    ): NativeBenchmarkSample? =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                bridge.cancel(askId)
            }
            bridge.runBenchmark(
                modelPath = modelPath,
                prompt = prompt,
                askId = askId,
            ) { sample ->
                if (cont.isActive) {
                    cont.resume(sample)
                }
            }
        }

    override fun cancel(askId: String) {
        bridge.cancel(askId)
    }

    override fun close() {
        bridge.close()
    }
}

private class BridgedIosObjectCutoutPort(
    private val bridge: IosObjectCutoutBridge,
) : ObjectCutoutPort {
    override suspend fun segmentToSticker(
        sourcePhotoUri: String,
        tapNormalizedX: Float,
        tapNormalizedY: Float,
        batterySaver: Boolean,
    ): ObjectStickerResult =
        suspendCancellableCoroutine { cont ->
            bridge.segmentToSticker(
                sourcePhotoUri = sourcePhotoUri,
                tapNormalizedX = tapNormalizedX,
                tapNormalizedY = tapNormalizedY,
                batterySaver = batterySaver,
            ) { stickerUri ->
                if (cont.isActive) {
                    cont.resume(
                        ObjectStickerResult(
                            stickerUri = stickerUri,
                            usedOnDeviceSegmenter = !stickerUri.isNullOrBlank(),
                        ),
                    )
                }
            }
        }
}

private class BridgedIosTextToSpeechPort(
    private val bridge: IosTextToSpeechBridge,
) : TextToSpeechPort {
    override fun hasVoiceFor(language: LanguageCode): Boolean = bridge.hasVoiceFor(language)

    override suspend fun speak(
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                bridge.stop()
            }
            bridge.speak(
                text = text,
                language = language,
                speechRate = speechRate,
                voiceId = voiceId,
            ) {
                if (cont.isActive) {
                    cont.resume(Unit)
                }
            }
        }
    }

    override fun stop() {
        bridge.stop()
    }
}

private class BridgedIosConnectivityPort(
    private val bridge: IosConnectivityBridge,
) : ConnectivityPort {
    override fun isOffline(): Boolean = bridge.isOffline()
}

private class BridgedIosSoundEffectsPort(
    private val bridge: IosSoundEffectsBridge,
) : SoundEffectsPort {
    override fun playEffect(cue: SoundCue) {
        bridge.playEffect(cue)
    }

    override fun setBackgroundMusicPlaying(playing: Boolean): Boolean = bridge.setBackgroundMusicPlaying(playing)

    override fun duckBackgroundMusic(ducked: Boolean) {
        bridge.duckBackgroundMusic(ducked)
    }

    override fun stopAll() {
        bridge.stopAll()
    }
}

private class BridgedIosSpeechRecognizerPort(
    private val bridge: IosSpeechRecognizerBridge,
) : SpeechRecognizerPort {
    override fun isAvailable(language: LanguageCode): Boolean = bridge.isAvailable(language)

    override suspend fun listenOnce(
        languageTag: String,
        onPartial: (String) -> Unit,
        onRmsChanged: (Float) -> Unit,
    ): SpeechRecognitionResult =
        suspendCancellableCoroutine { cont ->
            val completionLock = SessionLock()
            var finished = false
            cont.invokeOnCancellation {
                val shouldCancel =
                    completionLock.withLock {
                        if (finished) {
                            false
                        } else {
                            finished = true
                            true
                        }
                    }
                if (shouldCancel) {
                    bridge.cancel()
                }
            }
            bridge.listenOnce(
                languageTag = languageTag,
                onPartial = onPartial,
                onRmsChanged = onRmsChanged,
                onComplete = { result ->
                    val shouldResume =
                        completionLock.withLock {
                            if (finished) {
                                false
                            } else {
                                finished = true
                                true
                            }
                        }
                    if (shouldResume && cont.isActive) {
                        cont.resume(result)
                    }
                },
            )
        }

    override fun stopListening() {
        bridge.stopListening()
    }

    override fun cancel() {
        bridge.cancel()
    }
}

private class BridgedIosNeuralTtsRunner(
    private val bridge: IosNeuralTtsBridge,
) : NeuralTtsRunner {
    override suspend fun speak(
        pack: ResolvedSpeechPack,
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                bridge.stop()
            }
            bridge.speak(
                pack = pack,
                text = text,
                language = language,
                speechRate = speechRate,
                voiceId = voiceId,
            ) { errorMessage ->
                if (!cont.isActive) return@speak
                if (errorMessage != null) {
                    cont.resumeWithException(RuntimeException(errorMessage))
                } else {
                    cont.resume(Unit)
                }
            }
        }
    }

    override fun stop() {
        bridge.stop()
    }

    override fun evictSessions() {
        bridge.evictSessions()
    }
}

private class BridgedIosNeuralAsrRunner(
    private val bridge: IosNeuralAsrBridge,
) : NeuralAsrRunner {
    override suspend fun listenOnce(
        pack: ResolvedSpeechPack,
        language: LanguageCode,
        languageTag: String,
        onPartial: (String) -> Unit,
        onRmsChanged: (Float) -> Unit,
    ): SpeechRecognitionResult =
        suspendCancellableCoroutine { cont ->
            val completionLock = SessionLock()
            var finished = false
            cont.invokeOnCancellation {
                val shouldCancel =
                    completionLock.withLock {
                        if (finished) {
                            false
                        } else {
                            finished = true
                            true
                        }
                    }
                if (shouldCancel) {
                    bridge.cancel()
                }
            }
            bridge.listenOnce(
                pack = pack,
                language = language,
                languageTag = languageTag,
                onPartial = onPartial,
                onRmsChanged = onRmsChanged,
                onComplete = { result ->
                    val shouldResume =
                        completionLock.withLock {
                            if (finished) {
                                false
                            } else {
                                finished = true
                                true
                            }
                        }
                    if (shouldResume && cont.isActive) {
                        cont.resume(result)
                    }
                },
            )
        }

    override fun stopListening() {
        bridge.stopListening()
    }

    override fun cancel() {
        bridge.cancel()
    }

    override fun evictSessions() {
        bridge.evictSessions()
    }
}

private class BridgedIosModelPackTransferPort(
    private val bridge: IosModelPackTransferBridge,
) : ModelPackTransferPort {
    override fun isOnWifi(): Boolean = bridge.isOnWifi()

    override suspend fun executeSingleHop(
        request: SingleHopRequest,
        cancellation: TransferCancellationToken,
        onHeaders: (SingleHopHeaders) -> Boolean,
        onChunk: (buffer: ByteArray, length: Int) -> Unit,
    ): SingleHopOutcome =
        suspendCancellableCoroutine { cont ->
            val errorLock = SessionLock()
            var callbackError: Throwable? = null
            cont.invokeOnCancellation {
                cancellation.cancel()
            }
            bridge.executeSingleHop(
                request = request,
                cancellation = cancellation,
                onHeaders = { headers ->
                    try {
                        onHeaders(headers)
                    } catch (error: Throwable) {
                        errorLock.withLock {
                            if (callbackError == null) {
                                callbackError = error
                            }
                        }
                        false
                    }
                },
                onChunk = { buffer, length ->
                    val alreadyFailed = errorLock.withLock { callbackError != null }
                    if (alreadyFailed) {
                        false
                    } else {
                        try {
                            onChunk(buffer, length)
                            true
                        } catch (error: Throwable) {
                            errorLock.withLock {
                                if (callbackError == null) {
                                    callbackError = error
                                }
                            }
                            false
                        }
                    }
                },
                onComplete = { outcome ->
                    val capturedError = errorLock.withLock { callbackError }
                    if (cont.isActive) {
                        if (capturedError != null) {
                            cont.resumeWithException(capturedError)
                        } else {
                            cont.resume(outcome)
                        }
                    }
                },
            )
        }
}

private class BridgedIosPartFileWriter(
    private val bridge: IosPartFileWriterBridge,
) : PartFileWriter {
    override fun write(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ) {
        val error = bridge.write(bytes = bytes, offset = offset, length = length)
        if (!error.isNullOrBlank()) {
            throw IllegalStateException("iOS part write failed: $error")
        }
    }

    override fun sync() {
        val error = bridge.sync()
        if (!error.isNullOrBlank()) {
            throw IllegalStateException("iOS part sync failed: $error")
        }
    }

    override fun close() {
        val error = bridge.close()
        if (!error.isNullOrBlank()) {
            throw IllegalStateException("iOS part close failed: $error")
        }
    }
}

private class BridgedIosModelPackStoragePort(
    private val bridge: IosModelPackStorageBridge,
) : ModelPackStoragePort {
    override fun freeStorageBytes(): Long = bridge.freeStorageBytes()

    override fun scanFiles(descriptors: List<ModelPackDescriptor>): ModelPackDiskScan = bridge.scanFiles(descriptors)

    override fun partFileSize(descriptor: ModelPackDescriptor): Long = bridge.partFileSize(descriptor)

    override fun installedFilePath(descriptor: ModelPackDescriptor): String? = bridge.installedFilePath(descriptor)

    override fun installedDirectoryPath(descriptor: ModelPackDescriptor): String? =
        bridge.installedDirectoryPath(descriptor)

    override fun openPartWriter(
        descriptor: ModelPackDescriptor,
        startOffset: Long,
    ): PartFileWriter {
        val result = bridge.openPartWriter(descriptor = descriptor, startOffset = startOffset)
        val writer = result.writer
        if (writer == null || !result.errorMessage.isNullOrBlank()) {
            throw IllegalStateException(
                "iOS openPartWriter failed: ${result.errorMessage ?: "unable to open file handle"}",
            )
        }
        return BridgedIosPartFileWriter(writer)
    }

    override fun computeSha256Hex(
        descriptor: ModelPackDescriptor,
        fromPartFile: Boolean,
        cancellation: TransferCancellationToken,
    ): String? =
        bridge.computeSha256Hex(
            descriptor = descriptor,
            fromPartFile = fromPartFile,
            cancellation = cancellation,
        )

    override fun atomicCommitPart(descriptor: ModelPackDescriptor): String {
        val result = bridge.atomicCommitPart(descriptor)
        val installedPath = result.installedPath
        if (installedPath.isNullOrBlank() || !result.errorMessage.isNullOrBlank()) {
            throw IllegalStateException(
                "iOS atomicCommitPart failed: ${result.errorMessage ?: "missing committed file path"}",
            )
        }
        return installedPath
    }

    override fun stagedFileSize(
        descriptor: ModelPackDescriptor,
        relativePath: String,
    ): Long = bridge.stagedFileSize(descriptor = descriptor, relativePath = relativePath)

    override fun openStagedFileWriter(
        descriptor: ModelPackDescriptor,
        relativePath: String,
        startOffset: Long,
    ): PartFileWriter {
        val result =
            bridge.openStagedFileWriter(
                descriptor = descriptor,
                relativePath = relativePath,
                startOffset = startOffset,
            )
        val writer = result.writer
        if (writer == null || !result.errorMessage.isNullOrBlank()) {
            throw IllegalStateException(
                "iOS openStagedFileWriter failed: ${result.errorMessage ?: "unable to open file handle"}",
            )
        }
        return BridgedIosPartFileWriter(writer)
    }

    override fun computeStagedFileSha256Hex(
        descriptor: ModelPackDescriptor,
        relativePath: String,
        cancellation: TransferCancellationToken,
    ): String? =
        bridge.computeStagedFileSha256Hex(
            descriptor = descriptor,
            relativePath = relativePath,
            cancellation = cancellation,
        )

    override fun atomicCommitStagedDirectory(
        descriptor: ModelPackDescriptor,
        manifestJson: String,
        verifiedBundleSha256: String,
    ): String {
        val result =
            bridge.atomicCommitStagedDirectory(
                descriptor = descriptor,
                manifestJson = manifestJson,
                verifiedBundleSha256 = verifiedBundleSha256,
            )
        val installedPath = result.installedPath
        if (installedPath.isNullOrBlank() || !result.errorMessage.isNullOrBlank()) {
            throw IllegalStateException(
                "iOS atomicCommitStagedDirectory failed: ${result.errorMessage ?: "missing committed directory path"}",
            )
        }
        return installedPath
    }

    override fun deletePackFiles(
        descriptor: ModelPackDescriptor,
        deleteInstalled: Boolean,
        deletePart: Boolean,
    ) {
        bridge.deletePackFiles(
            descriptor = descriptor,
            deleteInstalled = deleteInstalled,
            deletePart = deletePart,
        )
    }
}

object WordwayIosFactory {
    fun createCore(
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
        secureTokenStorage: SecureTokenStoragePort = InMemorySecureTokenStorage(),
        soundEffectsPort: SoundEffectsPort = NoOpSoundEffectsPort,
        speechRecognizerPort: SpeechRecognizerPort = NoOpSpeechRecognizerPort,
        speechMemoryGate: SpeechMemoryGate? = null,
    ): WordwayCore =
        WordwayCore(
            driver =
                createNativeSqlDriver(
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

    /**
     * Constructs an offline-first `WordwayCore` wired with `HybridEngine` (when Cloud URL
     * and bridge are provided) and `HttpMomentsTransport` (when Moments URL and bridge are provided).
     */
    fun createConfiguredBackend(
        databaseName: String = "wordway.db",
        endpointConfig: WordwayEndpointConfig,
        cloudBridge: IosCloudHttpBridge?,
        momentsBridge: IosMomentsHttpBridge?,
        deviceIdProvider: () -> String,
        attestationBridge: IosAttestationBridge?,
        nativeLiteRtRuntimeBridge: IosNativeLiteRtRuntimeBridge? = null,
        imageResizerPort: ImageResizerPort? = null,
        onDeviceInferencePort: OnDeviceInferencePort? = null,
        objectCutoutBridge: IosObjectCutoutBridge? = null,
        textToSpeechBridge: IosTextToSpeechBridge? = null,
        connectivityBridge: IosConnectivityBridge? = null,
        modelPackTransferBridge: IosModelPackTransferBridge? = null,
        modelPackStorageBridge: IosModelPackStorageBridge? = null,
        deviceCapabilitiesProvider: (() -> DeviceCapabilities?)? = null,
        onOfflineCoreInstalled: (packId: String, installedFilePath: String) -> Unit = { _, _ -> },
        allowDemoFallback: Boolean = false,
        allowDemoMomentsFallback: Boolean = false,
        localPhotoBytesLoader: (String) -> ByteArray? = { null },
        onCancelAskStream: ((String) -> Unit)? = null,
        secureTokenStorageBridge: IosSecureTokenStorageBridge? = null,
        soundEffectsBridge: IosSoundEffectsBridge? = null,
        speechRecognizerBridge: IosSpeechRecognizerBridge? = null,
        speechMemoryGate: SpeechMemoryGate? = null,
        neuralTtsBridge: IosNeuralTtsBridge? = null,
        neuralAsrBridge: IosNeuralAsrBridge? = null,
        preferredTtsPackIdProvider: (() -> String?)? = null,
        onTtsFallbackDiagnostic: ((String) -> Unit)? = null,
        onAsrFallbackDiagnostic: ((String) -> Unit)? = null,
    ): WordwayIosBackendHandle {
        var readyCheck: () -> Boolean = { false }
        var coreRef: WordwayCore? = null
        val effectiveSpeechMemoryGate =
            speechMemoryGate
                ?: SpeechMemoryGate(
                    isLowRamConstrained = {
                        val assessedRamMb =
                            coreRef
                                ?.learner
                                ?.state
                                ?.value
                                ?.deviceAssessment
                                ?.capabilities
                                ?.totalRamMb
                        val probedRamMb =
                            runCatching { deviceCapabilitiesProvider?.invoke()?.totalRamMb }.getOrNull()
                        val effectiveRamMb = assessedRamMb ?: probedRamMb
                        if (effectiveRamMb != null) {
                            SpeechMemoryGate.isLowRamConstrained(effectiveRamMb)
                        } else {
                            coreRef?.learner?.current()?.deviceTier != DeviceTier.A
                        }
                    },
                )
        val managedLiteRtPort =
            nativeLiteRtRuntimeBridge?.let { bridge ->
                LiteRtOnDeviceInferencePort(
                    modelPathProvider = { coreRef?.modelPacks?.activeInstalledCoreFilePath() },
                    nativeRuntime = BridgedIosNativeLiteRtRuntimePort(bridge),
                    imageResizer = imageResizerPort ?: PassthroughImageResizerPort,
                    localMediaLoader = localPhotoBytesLoader,
                    allowDemoFallback = allowDemoFallback,
                    onBeforeNativeInference = { effectiveSpeechMemoryGate.onBeforeCoreInference() },
                    onAfterNativeInference = { effectiveSpeechMemoryGate.onAfterCoreInference() },
                )
            }
        val resolvedInferencePort =
            onDeviceInferencePort
                ?: managedLiteRtPort
                ?: DemoOnDeviceInferencePort()
        val resolvedBenchmarkPort: ModelPackBenchmarkPort? =
            if (managedLiteRtPort != null && deviceCapabilitiesProvider != null) {
                object : ModelPackBenchmarkPort {
                    override fun probeDeviceCapabilities(): DeviceCapabilities? = deviceCapabilitiesProvider()

                    override suspend fun runBenchmark(
                        packId: String,
                        installedFilePath: String,
                        cancellation: TransferCancellationToken,
                    ): OfflineBenchmarkMetrics? {
                        if (cancellation.isCancelled) return null
                        return managedLiteRtPort.runBenchmark(
                            modelPath = installedFilePath,
                            packId = packId,
                        )
                    }
                }
            } else {
                null
            }
        val localEngine =
            LocalEngine(
                inferencePort = resolvedInferencePort,
                isCorePackReady = { readyCheck() },
                allowDemoFallback = allowDemoFallback,
            )

        val effectiveConfig =
            endpointConfig.copy(
                cloudBaseUrl = endpointConfig.cloudBaseUrl?.takeIf { cloudBridge != null },
                momentsBaseUrl = endpointConfig.momentsBaseUrl?.takeIf { momentsBridge != null },
                attestationPlatform =
                    endpointConfig.attestationPlatform ?: CloudEngine.ATTESTATION_PLATFORM_IOS,
            )
        val wiring =
            WordwayBackendWiring.build(
                localEngine = localEngine,
                config = effectiveConfig,
                cloudTransportFactory = {
                    BridgedIosCloudTransport(
                        bridge = requireNotNull(cloudBridge),
                        onCancelAskStream = onCancelAskStream,
                    )
                },
                momentsHttpClientFactory = {
                    BridgedIosMomentsHttpClient(requireNotNull(momentsBridge))
                },
                deviceIdProvider = deviceIdProvider,
                attestationProvider = BridgedIosAttestationProvider(attestationBridge),
                localPhotoBytesLoader = localPhotoBytesLoader,
                allowDemoMomentsFallback = allowDemoMomentsFallback,
            )

        val osTextToSpeechPort = textToSpeechBridge?.let { BridgedIosTextToSpeechPort(it) }
        val resolvedTextToSpeechPort: TextToSpeechPort? =
            when {
                neuralTtsBridge != null && osTextToSpeechPort != null ->
                    CompositeNeuralTextToSpeechPort(
                        neuralRunner = BridgedIosNeuralTtsRunner(neuralTtsBridge),
                        fallbackPort = osTextToSpeechPort,
                        directoryLookup = { packId -> coreRef?.modelPacks?.installedDirectoryPath(packId) },
                        speechMemoryGate = effectiveSpeechMemoryGate,
                        preferredPackIdProvider = {
                            preferredTtsPackIdProvider?.invoke() ?: coreRef?.learner?.current()?.preferredTtsPackId
                        },
                        onFallbackDiagnostic = onTtsFallbackDiagnostic,
                    )
                else -> osTextToSpeechPort
            }
        val osSpeechRecognizerPort =
            speechRecognizerBridge?.let { BridgedIosSpeechRecognizerPort(it) }
                ?: NoOpSpeechRecognizerPort
        val resolvedSpeechRecognizerPort: SpeechRecognizerPort =
            if (neuralAsrBridge != null) {
                CompositeNeuralSpeechRecognizerPort(
                    neuralRunner = BridgedIosNeuralAsrRunner(neuralAsrBridge),
                    fallbackPort = osSpeechRecognizerPort,
                    directoryLookup = { packId -> coreRef?.modelPacks?.installedDirectoryPath(packId) },
                    speechMemoryGate = effectiveSpeechMemoryGate,
                    onFallbackDiagnostic = onAsrFallbackDiagnostic,
                )
            } else {
                osSpeechRecognizerPort
            }

        val core =
            createCore(
                databaseName = databaseName,
                engine = wiring.engine,
                momentsTransport = wiring.momentsTransport,
                textToSpeechPort = resolvedTextToSpeechPort,
                objectCutoutPort =
                    objectCutoutBridge?.let { BridgedIosObjectCutoutPort(it) } ?: NoOpObjectCutoutPort,
                connectivityPort =
                    connectivityBridge?.let { BridgedIosConnectivityPort(it) }
                        ?: AlwaysOnlineConnectivityPort,
                modelPackTransferPort =
                    modelPackTransferBridge?.let { BridgedIosModelPackTransferPort(it) }
                        ?: NoOpModelPackTransferPort,
                modelPackStoragePort =
                    modelPackStorageBridge?.let { BridgedIosModelPackStoragePort(it) }
                        ?: NoOpModelPackStoragePort,
                modelPackBenchmarkPort = resolvedBenchmarkPort,
                modelPackMirrorBaseUrl = effectiveConfig.modelPackBaseUrl,
                onOfflineCoreInstalled = onOfflineCoreInstalled,
                secureTokenStorage =
                    secureTokenStorageBridge?.let { BridgedIosSecureTokenStoragePort(it) }
                        ?: InMemorySecureTokenStorage(),
                soundEffectsPort =
                    soundEffectsBridge?.let { BridgedIosSoundEffectsPort(it) }
                        ?: NoOpSoundEffectsPort,
                speechRecognizerPort = resolvedSpeechRecognizerPort,
                speechMemoryGate = effectiveSpeechMemoryGate,
            )
        coreRef = core
        readyCheck = { core.modelPacks.isOfflineCoreReady() }

        return WordwayIosBackendHandle(
            core = core,
            endpointConfig = effectiveConfig,
            inferencePort = managedLiteRtPort,
        )
    }
}
