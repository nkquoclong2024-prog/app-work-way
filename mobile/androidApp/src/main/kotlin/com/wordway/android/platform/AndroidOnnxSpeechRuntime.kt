package com.wordway.android.platform

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.speech.NeuralAsrRunner
import com.wordway.shared.core.speech.NeuralTtsRunner
import com.wordway.shared.core.speech.OnnxSpeechPackManifest
import com.wordway.shared.core.speech.ResolvedSpeechPack
import com.wordway.shared.core.speech.SpeechRecognitionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.URI
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

private const val ONNX_SPEECH_LOG_TAG = "WordwayOnnxSpeech"
private const val WAV_HEADER_SIZE_BYTES = 44
private const val DEFAULT_MAX_LISTEN_DURATION_MS = 8_000L
private const val MAX_ORT_INTRA_OP_THREADS = 4
private const val AUDIO_PLAYBACK_DRAIN_POLL_MS = 15L
private const val AUDIO_PLAYBACK_DRAIN_GRACE_MS = 500L

internal fun logOnnxSpeechWarning(
    message: String,
    error: Throwable? = null,
) {
    runCatching {
        if (error != null) {
            Log.w(ONNX_SPEECH_LOG_TAG, message, error)
        } else {
            Log.w(ONNX_SPEECH_LOG_TAG, message)
        }
    }
}

class OnnxSpeechFallbackException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

enum class OnnxTensorType {
    FLOAT32,
    INT64,
    INT32,
    UNKNOWN,
}

data class OnnxTensorSpec(
    val shape: LongArray,
    val type: OnnxTensorType,
)

data class OnnxFloatTensor(
    val data: FloatArray,
    val shape: LongArray,
)

data class OnnxInt64Tensor(
    val data: LongArray,
    val shape: LongArray,
)

data class OnnxInt32Tensor(
    val data: IntArray,
    val shape: LongArray,
)

data class OnnxRunResult(
    val floatOutputs: Map<String, OnnxFloatTensor>,
    val int64Outputs: Map<String, OnnxInt64Tensor> = emptyMap(),
)

interface OnnxSessionHandle : AutoCloseable {
    val modelPath: String
    val inputNames: Set<String>
    val outputNames: Set<String>
    val inputSpecs: Map<String, OnnxTensorSpec>
        get() = emptyMap()
    val customMetadata: Map<String, String>
        get() = emptyMap()

    fun runInference(
        floatInputs: Map<String, OnnxFloatTensor> = emptyMap(),
        int64Inputs: Map<String, OnnxInt64Tensor> = emptyMap(),
        int32Inputs: Map<String, OnnxInt32Tensor> = emptyMap(),
    ): OnnxRunResult
}

interface OnnxSessionEngine : AutoCloseable {
    fun createSession(modelFile: File): OnnxSessionHandle
}

interface PcmAudioPlayer {
    fun play(
        samples: FloatArray,
        sampleRateHz: Int,
    ): Boolean

    fun stop()
}

interface AsrAudioCapturePort {
    fun startCapture(
        onRmsChanged: (Float) -> Unit,
        onEndpointDetected: () -> Unit = {},
    ): Boolean

    fun stopAndReadPcmFloat(): FloatArray?

    fun cancelCapture()
}

data class ResolvedOnnxModelFiles(
    val manifest: OnnxSpeechPackManifest,
    val modelFiles: List<File>,
    val tokensFile: File?,
) {
    val primaryModelFile: File
        get() = modelFiles.first()
}

object OnnxSpeechManifestLoader {
    fun loadAndValidate(
        packDirectory: File,
        expectedPackId: String? = null,
    ): ResolvedOnnxModelFiles? {
        if (!packDirectory.isDirectory) return null
        val manifestFile = File(packDirectory, OnnxSpeechPackManifest.MANIFEST_FILE_NAME)
        if (!manifestFile.isFile || manifestFile.length() <= 0L) return null

        val rawManifest = runCatching { manifestFile.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        val manifest =
            OnnxSpeechPackManifest.parseJson(
                raw = rawManifest,
                expectedPackId = expectedPackId,
            ) ?: return null

        val canonicalRoot = runCatching { packDirectory.canonicalFile }.getOrNull() ?: return null
        val canonicalPrefix = canonicalRoot.path + File.separator

        val resolvedModels = mutableListOf<File>()
        for (relativePath in manifest.orderedOnnxFiles) {
            val resolved = resolveContainedFile(canonicalRoot, canonicalPrefix, relativePath) ?: return null
            if (!resolved.isFile || resolved.length() <= 0L) return null
            resolvedModels.add(resolved)
        }
        if (resolvedModels.isEmpty()) return null

        val resolvedTokens =
            manifest.tokensFile?.let { rawTokens ->
                val candidate = resolveContainedFile(canonicalRoot, canonicalPrefix, rawTokens) ?: return null
                if (!candidate.isFile || candidate.length() <= 0L) return null
                candidate
            }

        return ResolvedOnnxModelFiles(
            manifest = manifest,
            modelFiles = resolvedModels,
            tokensFile = resolvedTokens,
        )
    }

    private fun resolveContainedFile(
        canonicalRoot: File,
        canonicalPrefix: String,
        relativePath: String,
    ): File? {
        val canonicalFile = runCatching { File(canonicalRoot, relativePath).canonicalFile }.getOrNull() ?: return null
        if (!canonicalFile.path.startsWith(canonicalPrefix)) return null
        return canonicalFile
    }
}

internal fun findOnnxModelFile(
    packDirectory: File,
    manifest: OnnxSpeechPackManifest,
    keyword: String,
): File? {
    val canonicalRoot =
        try {
            packDirectory.canonicalFile
        } catch (err: Throwable) {
            logOnnxSpeechWarning("Không đọc được thư mục gói ONNX (${packDirectory.path}): ${err.message}", err)
            return null
        }
    val canonicalPrefix = canonicalRoot.path + File.separator
    val matchedRelativePath =
        manifest.orderedOnnxFiles.firstOrNull { relativePath ->
            File(relativePath).name.contains(keyword, ignoreCase = true)
        } ?: return null
    val candidate =
        try {
            File(canonicalRoot, matchedRelativePath).canonicalFile
        } catch (err: Throwable) {
            logOnnxSpeechWarning("Không giải quyết được tệp ONNX '$matchedRelativePath': ${err.message}", err)
            return null
        }
    if (!candidate.path.startsWith(canonicalPrefix)) return null
    return candidate.takeIf { it.isFile && it.length() > 0L }
}

/**
 * MIT-licensed Microsoft ONNX Runtime (`com.microsoft.onnxruntime:onnxruntime-android`) session
 * engine for on-device multi-model neural TTS/ASR execution with strict tensor/result disposal,
 * input spec/metadata inspection, and automatic INT64<->INT32 tensor casting.
 */
class OrtOnnxSessionEngine(
    private val intraOpThreads: Int =
        Runtime
            .getRuntime()
            .availableProcessors()
            .coerceIn(1, MAX_ORT_INTRA_OP_THREADS),
) : OnnxSessionEngine {
    private val envLock = Any()

    @Volatile
    private var environment: OrtEnvironment? = null

    private fun requireEnvironment(): OrtEnvironment =
        environment ?: synchronized(envLock) {
            environment ?: OrtEnvironment.getEnvironment().also { environment = it }
        }

    override fun createSession(modelFile: File): OnnxSessionHandle {
        val env = requireEnvironment()
        val options = OrtSession.SessionOptions()
        val session =
            try {
                options.setIntraOpNumThreads(intraOpThreads)
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
                env.createSession(modelFile.absolutePath, options)
            } finally {
                runCatching { options.close() }
            }
        return OrtSessionHandle(
            environment = env,
            session = session,
            modelPath = modelFile.absolutePath,
        )
    }

    override fun close() {
        // OrtEnvironment is a process-wide singleton in onnxruntime-android; individual sessions
        // release native memory when closed via OnnxSessionHandle.close().
        synchronized(envLock) {
            environment = null
        }
    }

    private class OrtSessionHandle(
        private val environment: OrtEnvironment,
        private val session: OrtSession,
        override val modelPath: String,
    ) : OnnxSessionHandle {
        private val sessionLock = Any()
        private var closed = false
        private val cachedInputSpecs: Map<String, OnnxTensorSpec> =
            try {
                val map = linkedMapOf<String, OnnxTensorSpec>()
                for ((name, nodeInfo) in session.inputInfo) {
                    val tensorInfo = nodeInfo.info as? TensorInfo ?: continue
                    val mappedType =
                        when (tensorInfo.type) {
                            OnnxJavaType.FLOAT -> OnnxTensorType.FLOAT32
                            OnnxJavaType.INT64 -> OnnxTensorType.INT64
                            OnnxJavaType.INT32 -> OnnxTensorType.INT32
                            else -> OnnxTensorType.UNKNOWN
                        }
                    map[name] = OnnxTensorSpec(shape = tensorInfo.shape.copyOf(), type = mappedType)
                }
                map
            } catch (err: Throwable) {
                logOnnxSpeechWarning("Không đọc được inputInfo ONNX ($modelPath): ${err.message}", err)
                emptyMap()
            }

        private val cachedCustomMetadata: Map<String, String> =
            try {
                session.metadata.customMetadata.toMap()
            } catch (err: Throwable) {
                logOnnxSpeechWarning("Không đọc được customMetadata ONNX ($modelPath): ${err.message}", err)
                emptyMap()
            }

        override val inputNames: Set<String>
            get() =
                synchronized(sessionLock) {
                    check(!closed) { "ONNX session already closed: $modelPath" }
                    LinkedHashSet(session.inputNames)
                }

        override val outputNames: Set<String>
            get() =
                synchronized(sessionLock) {
                    check(!closed) { "ONNX session already closed: $modelPath" }
                    LinkedHashSet(session.outputNames)
                }

        override val inputSpecs: Map<String, OnnxTensorSpec>
            get() = cachedInputSpecs

        override val customMetadata: Map<String, String>
            get() = cachedCustomMetadata

        override fun runInference(
            floatInputs: Map<String, OnnxFloatTensor>,
            int64Inputs: Map<String, OnnxInt64Tensor>,
            int32Inputs: Map<String, OnnxInt32Tensor>,
        ): OnnxRunResult =
            synchronized(sessionLock) {
                check(!closed) { "ONNX session already closed: $modelPath" }
                val createdTensors = linkedMapOf<String, OnnxTensor>()
                try {
                    for ((name, tensor) in int64Inputs) {
                        val expectedType = cachedInputSpecs[name]?.type
                        createdTensors[name] =
                            if (expectedType == OnnxTensorType.INT32) {
                                val narrowed = IntArray(tensor.data.size) { idx -> tensor.data[idx].toInt() }
                                OnnxTensor.createTensor(environment, IntBuffer.wrap(narrowed), tensor.shape)
                            } else {
                                OnnxTensor.createTensor(environment, LongBuffer.wrap(tensor.data), tensor.shape)
                            }
                    }
                    for ((name, tensor) in int32Inputs) {
                        val expectedType = cachedInputSpecs[name]?.type
                        createdTensors[name] =
                            if (expectedType == OnnxTensorType.INT64) {
                                val widened = LongArray(tensor.data.size) { idx -> tensor.data[idx].toLong() }
                                OnnxTensor.createTensor(environment, LongBuffer.wrap(widened), tensor.shape)
                            } else {
                                OnnxTensor.createTensor(environment, IntBuffer.wrap(tensor.data), tensor.shape)
                            }
                    }
                    for ((name, tensor) in floatInputs) {
                        createdTensors[name] =
                            OnnxTensor.createTensor(
                                environment,
                                FloatBuffer.wrap(tensor.data),
                                tensor.shape,
                            )
                    }
                    session.run(createdTensors).use { result ->
                        val floatOutputs = linkedMapOf<String, OnnxFloatTensor>()
                        val int64Outputs = linkedMapOf<String, OnnxInt64Tensor>()
                        for (entry in result) {
                            val onnxValue = entry.value
                            if (onnxValue is OnnxTensor) {
                                val shapeCopy = onnxValue.info.shape.copyOf()
                                when (onnxValue.info.type) {
                                    OnnxJavaType.FLOAT -> {
                                        val buf = onnxValue.floatBuffer?.duplicate()
                                        if (buf != null) {
                                            val outArray = FloatArray(buf.remaining())
                                            buf.get(outArray)
                                            floatOutputs[entry.key] =
                                                OnnxFloatTensor(data = outArray, shape = shapeCopy)
                                        }
                                    }
                                    OnnxJavaType.INT64 -> {
                                        val buf = onnxValue.longBuffer?.duplicate()
                                        if (buf != null) {
                                            val outArray = LongArray(buf.remaining())
                                            buf.get(outArray)
                                            int64Outputs[entry.key] =
                                                OnnxInt64Tensor(data = outArray, shape = shapeCopy)
                                        }
                                    }
                                    OnnxJavaType.INT32 -> {
                                        val buf = onnxValue.intBuffer?.duplicate()
                                        if (buf != null) {
                                            val intArray = IntArray(buf.remaining())
                                            buf.get(intArray)
                                            val widened = LongArray(intArray.size) { i -> intArray[i].toLong() }
                                            int64Outputs[entry.key] = OnnxInt64Tensor(data = widened, shape = shapeCopy)
                                        }
                                    }
                                    else -> {
                                        val floatBuf = onnxValue.floatBuffer?.duplicate()
                                        if (floatBuf != null) {
                                            val outArray = FloatArray(floatBuf.remaining())
                                            floatBuf.get(outArray)
                                            floatOutputs[entry.key] =
                                                OnnxFloatTensor(data = outArray, shape = shapeCopy)
                                        }
                                    }
                                }
                            }
                        }
                        OnnxRunResult(floatOutputs = floatOutputs, int64Outputs = int64Outputs)
                    }
                } finally {
                    createdTensors.values.forEach { tensor -> runCatching { tensor.close() } }
                }
            }

        override fun close() {
            synchronized(sessionLock) {
                if (!closed) {
                    closed = true
                    runCatching { session.close() }
                }
            }
        }
    }
}

private class SynchronizedOnnxSessionHandle(
    private val delegate: OnnxSessionHandle,
) : OnnxSessionHandle {
    private val handleLock = Any()
    private var closed = false

    override val modelPath: String
        get() = delegate.modelPath

    override val inputNames: Set<String>
        get() =
            synchronized(handleLock) {
                check(!closed) { "ONNX session already closed: $modelPath" }
                delegate.inputNames
            }

    override val outputNames: Set<String>
        get() =
            synchronized(handleLock) {
                check(!closed) { "ONNX session already closed: $modelPath" }
                delegate.outputNames
            }

    override val inputSpecs: Map<String, OnnxTensorSpec>
        get() =
            synchronized(handleLock) {
                check(!closed) { "ONNX session already closed: $modelPath" }
                delegate.inputSpecs
            }

    override val customMetadata: Map<String, String>
        get() =
            synchronized(handleLock) {
                check(!closed) { "ONNX session already closed: $modelPath" }
                delegate.customMetadata
            }

    override fun runInference(
        floatInputs: Map<String, OnnxFloatTensor>,
        int64Inputs: Map<String, OnnxInt64Tensor>,
        int32Inputs: Map<String, OnnxInt32Tensor>,
    ): OnnxRunResult =
        synchronized(handleLock) {
            check(!closed) { "ONNX session already closed: $modelPath" }
            delegate.runInference(
                floatInputs = floatInputs,
                int64Inputs = int64Inputs,
                int32Inputs = int32Inputs,
            )
        }

    override fun close() {
        synchronized(handleLock) {
            if (!closed) {
                closed = true
                runCatching { delegate.close() }
            }
        }
    }
}

internal class OnnxSessionCache(
    private val engine: OnnxSessionEngine,
) {
    private val lock = Any()
    private val sessionsByPath = mutableMapOf<String, OnnxSessionHandle>()

    fun getOrLoad(modelFile: File): OnnxSessionHandle {
        val key = modelFile.absolutePath
        synchronized(lock) {
            sessionsByPath[key]?.let { return it }
            val created = SynchronizedOnnxSessionHandle(engine.createSession(modelFile))
            sessionsByPath[key] = created
            return created
        }
    }

    fun evictAll() {
        val handles =
            synchronized(lock) {
                val snapshot = sessionsByPath.values.toList()
                sessionsByPath.clear()
                snapshot
            }
        handles.forEach { handle ->
            runCatching { handle.close() }
        }
    }
}

internal fun awaitAudioTrackPlaybackDrain(
    totalFrames: Int,
    sampleRateHz: Int,
    isStopped: () -> Boolean,
    readPlaybackHeadFrames: () -> Int,
    nowMs: () -> Long = System::currentTimeMillis,
    sleepMs: (Long) -> Unit = Thread::sleep,
    pollIntervalMs: Long = AUDIO_PLAYBACK_DRAIN_POLL_MS,
    extraTimeoutMs: Long = AUDIO_PLAYBACK_DRAIN_GRACE_MS,
): Boolean {
    if (totalFrames <= 0 || sampleRateHz <= 0) return true
    val durationMs = ((totalFrames.toLong() * 1_000L) / sampleRateHz.toLong()).coerceAtLeast(1L)
    val deadlineMs = nowMs() + durationMs + extraTimeoutMs
    while (!isStopped()) {
        val playedFrames = readPlaybackHeadFrames().coerceAtLeast(0)
        if (playedFrames >= totalFrames) {
            return true
        }
        val remainingMs = deadlineMs - nowMs()
        if (remainingMs <= 0L) {
            return false
        }
        val stepMs = minOf(pollIntervalMs, remainingMs)
        try {
            sleepMs(stepMs)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return false
        }
    }
    return false
}

/**
 * Real Android `AudioTrack` PCM player for synthesized ONNX TTS waveforms (`[-1f, 1f]` mono float).
 */
class AndroidAudioTrackPlayer : PcmAudioPlayer {
    private val lock = Any()
    private val stopped = AtomicBoolean(false)
    private var activeTrack: AudioTrack? = null

    override fun play(
        samples: FloatArray,
        sampleRateHz: Int,
    ): Boolean {
        if (samples.isEmpty() ||
            sampleRateHz !in OnnxSpeechPackManifest.MIN_SAMPLE_RATE_HZ..OnnxSpeechPackManifest.MAX_SAMPLE_RATE_HZ
        ) {
            return false
        }
        val pcm16 =
            ShortArray(samples.size) { index ->
                val clamped = samples[index].coerceIn(-1f, 1f)
                (clamped * Short.MAX_VALUE.toFloat()).roundToInt().toShort()
            }
        return playPcm16(pcm16 = pcm16, sampleRateHz = sampleRateHz)
    }

    internal fun playPcm16(
        pcm16: ShortArray,
        sampleRateHz: Int,
    ): Boolean {
        if (pcm16.isEmpty() ||
            sampleRateHz !in OnnxSpeechPackManifest.MIN_SAMPLE_RATE_HZ..OnnxSpeechPackManifest.MAX_SAMPLE_RATE_HZ
        ) {
            return false
        }
        stopped.set(false)
        val minBufBytes =
            AudioTrack.getMinBufferSize(
                sampleRateHz,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
        if (minBufBytes <= 0) return false
        val bufferBytes = maxOf(minBufBytes, pcm16.size * 2).coerceAtMost(256 * 1024)
        val attributes =
            AudioAttributes
                .Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        val format =
            AudioFormat
                .Builder()
                .setSampleRate(sampleRateHz)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

        val track =
            runCatching {
                AudioTrack
                    .Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufferBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }.getOrNull() ?: return false

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            return false
        }

        synchronized(lock) {
            activeTrack = track
        }
        return try {
            track.play()
            var offset = 0
            val chunkShorts = 2048
            while (offset < pcm16.size && !stopped.get()) {
                val count = minOf(chunkShorts, pcm16.size - offset)
                val written = track.write(pcm16, offset, count)
                if (written <= 0) break
                offset += written
            }
            if (!stopped.get() && offset > 0) {
                awaitAudioTrackPlaybackDrain(
                    totalFrames = offset,
                    sampleRateHz = sampleRateHz,
                    isStopped = { stopped.get() },
                    readPlaybackHeadFrames = { runCatching { track.playbackHeadPosition }.getOrDefault(offset) },
                )
            }
            if (!stopped.get()) {
                runCatching { track.stop() }
            }
            offset > 0
        } catch (err: Throwable) {
            logOnnxSpeechWarning("AudioTrack phát PCM ${sampleRateHz}Hz gặp lỗi: ${err.message}", err)
            false
        } finally {
            synchronized(lock) {
                if (activeTrack === track) {
                    activeTrack = null
                }
            }
            runCatching { track.release() }
        }
    }

    override fun stop() {
        stopped.set(true)
        val track = synchronized(lock) { activeTrack }
        if (track != null) {
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
        }
    }
}

/**
 * Bridges [AndroidAudioRecorder] into [AsrAudioCapturePort] with real-time [RmsVadEndpointDetector]
 * silence endpointing, decoding 16 kHz mono 16-bit PCM WAV captures into normalized float samples
 * and deleting ephemeral WAV files immediately.
 */
class AndroidAudioRecorderAsrCapture(
    private val recorder: AndroidAudioRecorder,
) : AsrAudioCapturePort {
    override fun startCapture(
        onRmsChanged: (Float) -> Unit,
        onEndpointDetected: () -> Unit,
    ): Boolean {
        val vad = RmsVadEndpointDetector()
        val endpointFired = AtomicBoolean(false)
        return recorder.startRecording(
            onAmplitudeLevel = onRmsChanged,
            onPcmChunk = { rawRms, chunkDurationMs ->
                if (vad.onFrame(rawRms = rawRms, frameDurationMs = chunkDurationMs) &&
                    endpointFired.compareAndSet(false, true)
                ) {
                    onEndpointDetected()
                }
            },
        )
    }

    override fun stopAndReadPcmFloat(): FloatArray? {
        val recording = recorder.stopRecording()
        val uriString = recording.audioUri ?: return null
        val wavFile = runCatching { File(URI(uriString)) }.getOrNull() ?: return null
        return try {
            if (!wavFile.isFile || wavFile.length() <= WAV_HEADER_SIZE_BYTES) {
                null
            } else {
                val bytes = wavFile.readBytes()
                val pcmByteCount = bytes.size - WAV_HEADER_SIZE_BYTES
                val sampleCount = pcmByteCount / 2
                if (sampleCount <= 0) {
                    null
                } else {
                    FloatArray(sampleCount) { idx ->
                        val offset = WAV_HEADER_SIZE_BYTES + idx * 2
                        val low = bytes[offset].toInt() and 0xFF
                        val high = bytes[offset + 1].toInt()
                        val sample16 = ((high shl 8) or low).toShort()
                        (sample16.toFloat() / Short.MAX_VALUE.toFloat()).coerceIn(-1f, 1f)
                    }
                }
            }
        } finally {
            runCatching { wavFile.delete() }
        }
    }

    override fun cancelCapture() {
        recorder.cancelAndRelease()
    }
}

/**
 * Android ONNX neural TTS runner executing the full 4-model flow-matching `Supertonic 3`
 * pipeline on MIT-licensed [OnnxSessionEngine] and [PcmAudioPlayer] (`ADR-0013`).
 *
 * Caches all 4 `OrtSession`s cleanly per pack, evicts on low RAM / Gemma 4 start, logs every
 * error clearly with `android.util.Log.w`, and propagates exact diagnostic reasons via
 * [OnnxSpeechFallbackException] (never silently swallowing `OrtException`).
 */
class AndroidOnnxTtsRunner(
    sessionEngine: OnnxSessionEngine = OrtOnnxSessionEngine(),
    private val audioPlayer: PcmAudioPlayer = AndroidAudioTrackPlayer(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val shouldEvictAfterTurn: () -> Boolean = { false },
) : NeuralTtsRunner {
    private val sessionCache = OnnxSessionCache(sessionEngine)
    private val supertonicPipeline = Supertonic3OnnxTtsPipeline(sessionCache = sessionCache)
    private val stopRequested = AtomicBoolean(false)

    fun supportsPack(pack: ResolvedSpeechPack): Boolean {
        val dir = File(pack.directoryPath)
        val manifestValid =
            OnnxSpeechManifestLoader.loadAndValidate(
                packDirectory = dir,
                expectedPackId = pack.packId,
            ) != null
        if (!manifestValid) return false
        return Supertonic3OnnxTtsPipeline.hasRequiredAssets(dir)
    }

    override suspend fun speak(
        pack: ResolvedSpeechPack,
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        val cleanedText = text.trim()
        if (cleanedText.isEmpty()) return
        val packDir = File(pack.directoryPath)
        val resolved =
            OnnxSpeechManifestLoader.loadAndValidate(
                packDirectory = packDir,
                expectedPackId = pack.packId,
            ) ?: throw OnnxSpeechFallbackException(
                "Manifest hoặc tệp ONNX của gói '${pack.packId}' không hợp lệ.",
            )

        stopRequested.set(false)
        withContext(ioDispatcher) {
            try {
                if (!Supertonic3OnnxTtsPipeline.hasRequiredAssets(packDir)) {
                    throw OnnxSpeechFallbackException(
                        "Gói '${pack.packId}' thiếu đủ 4 mô hình/cấu hình Supertonic 3 (tts.json, unicode_indexer.json, voice_styles).",
                    )
                }
                val (waveform, sampleRateHz) =
                    supertonicPipeline.synthesize(
                        packDirectory = packDir,
                        text = cleanedText,
                        language = language,
                        speechRate = speechRate,
                        voiceId = voiceId,
                        isCancelled = { stopRequested.get() },
                    )
                if (stopRequested.get()) {
                    return@withContext
                }
                if (waveform.isEmpty()) {
                    throw OnnxSpeechFallbackException(
                        "Supertonic 3 không tạo ra mẫu âm thanh cho gói '${resolved.manifest.packId}'.",
                    )
                }
                val played = audioPlayer.play(samples = waveform, sampleRateHz = sampleRateHz)
                if (!played && !stopRequested.get()) {
                    throw OnnxSpeechFallbackException(
                        "AudioTrack không thể phát âm thanh ${sampleRateHz}Hz từ gói '${pack.packId}'.",
                    )
                }
            } catch (cancelled: CancellationException) {
                stopRequested.set(true)
                audioPlayer.stop()
                throw cancelled
            } catch (fallback: OnnxSpeechFallbackException) {
                logOnnxSpeechWarning("ONNX TTS fallback (${pack.packId}): ${fallback.message}", fallback)
                throw fallback
            } catch (err: Throwable) {
                val detail =
                    "ONNX TTS lỗi (${pack.packId}): ${err.javaClass.simpleName}: ${err.message ?: "không rõ nguyên nhân"}"
                logOnnxSpeechWarning(detail, err)
                sessionCache.evictAll()
                supertonicPipeline.clearAssetCache()
                throw OnnxSpeechFallbackException(detail, err)
            } finally {
                if (shouldEvictAfterTurn()) {
                    sessionCache.evictAll()
                }
            }
        }
    }

    override fun stop() {
        stopRequested.set(true)
        audioPlayer.stop()
    }

    override fun evictSessions() {
        stopRequested.set(true)
        audioPlayer.stop()
        sessionCache.evictAll()
        supertonicPipeline.clearAssetCache()
    }
}

/**
 * Android ONNX neural ASR runner executing real multi-model inference (`Zipformer-vi` 80-mel
 * Kaldi Fbank RNN-T and `Whisper-base` 80-mel Log-Mel KV-cache) on MIT-licensed
 * [OnnxSessionEngine] with real-time RMS-VAD auto-endpointing (`ADR-0013`).
 */
class AndroidOnnxAsrRunner(
    sessionEngine: OnnxSessionEngine = OrtOnnxSessionEngine(),
    private val audioCapture: AsrAudioCapturePort,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val shouldEvictAfterTurn: () -> Boolean = { true },
    private val maxListenDurationMs: Long = DEFAULT_MAX_LISTEN_DURATION_MS,
) : NeuralAsrRunner {
    private data class ActiveCaptureTurn(
        val gate: CompletableDeferred<Boolean>,
        val captureReleased: AtomicBoolean = AtomicBoolean(false),
    )

    private val sessionCache = OnnxSessionCache(sessionEngine)
    private val zipformerPipeline = ZipformerOnnxAsrPipeline(sessionCache = sessionCache)
    private val whisperPipeline = WhisperOnnxAsrPipeline(sessionCache = sessionCache)
    private val listenLock = Any()
    private var activeTurn: ActiveCaptureTurn? = null
    private val cancelRequested = AtomicBoolean(false)

    fun supportsPack(pack: ResolvedSpeechPack): Boolean {
        val dir = File(pack.directoryPath)
        val resolved =
            OnnxSpeechManifestLoader.loadAndValidate(
                packDirectory = dir,
                expectedPackId = pack.packId,
            ) ?: return false
        return when (pack.packId) {
            ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID ->
                ZipformerOnnxAsrPipeline.hasRequiredModels(dir, resolved)
            ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID ->
                WhisperOnnxAsrPipeline.hasRequiredModels(dir, resolved)
            else ->
                ZipformerOnnxAsrPipeline.hasRequiredModels(dir, resolved) ||
                    WhisperOnnxAsrPipeline.hasRequiredModels(dir, resolved)
        }
    }

    override suspend fun listenOnce(
        pack: ResolvedSpeechPack,
        language: LanguageCode,
        languageTag: String,
        onPartial: (String) -> Unit,
        onRmsChanged: (Float) -> Unit,
    ): SpeechRecognitionResult {
        val packDir = File(pack.directoryPath)
        val resolved =
            OnnxSpeechManifestLoader.loadAndValidate(
                packDirectory = packDir,
                expectedPackId = pack.packId,
            ) ?: return SpeechRecognitionResult.Unavailable(
                "Gói nhận dạng giọng nói ONNX '${pack.packId}' chưa hợp lệ.",
            )

        val isZipformer =
            pack.packId == ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID ||
                (
                    pack.packId != ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID &&
                        ZipformerOnnxAsrPipeline.hasRequiredModels(packDir, resolved)
                )
        val isWhisper =
            !isZipformer &&
                (
                    pack.packId == ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID ||
                        WhisperOnnxAsrPipeline.hasRequiredModels(packDir, resolved)
                )
        if (!isZipformer && !isWhisper) {
            return SpeechRecognitionResult.Unavailable(
                "Gói '${pack.packId}' thiếu tệp encoder/decoder ONNX hợp lệ.",
            )
        }

        cancelRequested.set(false)
        val turn = ActiveCaptureTurn(gate = CompletableDeferred())
        val started =
            try {
                audioCapture.startCapture(
                    onRmsChanged = onRmsChanged,
                    onEndpointDetected = { turn.gate.complete(true) },
                )
            } catch (err: Throwable) {
                logOnnxSpeechWarning("Không thể mở thu âm micro ONNX ASR (${pack.packId}): ${err.message}", err)
                false
            }
        if (!started) {
            return SpeechRecognitionResult.Unavailable(
                "Không thể mở micro cho gói nhận dạng giọng nói ONNX.",
            )
        }

        val prior =
            synchronized(listenLock) {
                val old = activeTurn
                activeTurn = turn
                old
            }
        prior?.gate?.complete(false)

        val shouldTranscribe =
            try {
                withTimeoutOrNull(maxListenDurationMs) { turn.gate.await() } ?: true
            } catch (cancelled: CancellationException) {
                clearActiveTurn(turn)
                cancelCaptureOnce(turn)
                throw cancelled
            }
        clearActiveTurn(turn)

        if (!shouldTranscribe) {
            cancelCaptureOnce(turn)
            return SpeechRecognitionResult.Cancelled
        }

        val pcmSamples =
            withContext(ioDispatcher) {
                if (turn.captureReleased.compareAndSet(false, true)) {
                    try {
                        audioCapture.stopAndReadPcmFloat()
                    } catch (err: Throwable) {
                        logOnnxSpeechWarning("Không đọc được PCM thu âm ONNX ASR (${pack.packId}): ${err.message}", err)
                        null
                    }
                } else {
                    null
                }
            }
        if (pcmSamples == null || pcmSamples.isEmpty()) {
            return SpeechRecognitionResult.Unavailable(
                "Không thu được dữ liệu PCM để nhận dạng ONNX.",
            )
        }

        return withContext(ioDispatcher) {
            try {
                val transcript =
                    if (isZipformer) {
                        zipformerPipeline.transcribe(
                            packDirectory = packDir,
                            resolvedFiles = resolved,
                            pcmSamples = pcmSamples,
                            isCancelled = { cancelRequested.get() },
                        )
                    } else {
                        whisperPipeline.transcribe(
                            packDirectory = packDir,
                            resolvedFiles = resolved,
                            pcmSamples = pcmSamples,
                            language = language,
                            isCancelled = { cancelRequested.get() },
                        )
                    }
                if (cancelRequested.get()) {
                    SpeechRecognitionResult.Cancelled
                } else if (transcript.isBlank()) {
                    SpeechRecognitionResult.Failed(
                        reason = "Chưa nghe rõ giọng nói. Hãy thử nói rõ hơn nhé.",
                        shouldFallbackToAudio = false,
                    )
                } else {
                    onPartial(transcript)
                    SpeechRecognitionResult.Transcript(transcript)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Throwable) {
                val detail =
                    "ONNX ASR lỗi (${pack.packId}): ${err.javaClass.simpleName}: ${err.message ?: "không rõ nguyên nhân"}"
                logOnnxSpeechWarning(detail, err)
                sessionCache.evictAll()
                zipformerPipeline.clearCache()
                whisperPipeline.clearCache()
                SpeechRecognitionResult.Unavailable(detail)
            } finally {
                if (shouldEvictAfterTurn()) {
                    sessionCache.evictAll()
                }
            }
        }
    }

    override fun stopListening() {
        val turn = synchronized(listenLock) { activeTurn }
        turn?.gate?.complete(true)
    }

    override fun cancel() {
        cancelRequested.set(true)
        val turn =
            synchronized(listenLock) {
                val cur = activeTurn
                activeTurn = null
                cur
            }
        if (turn != null) {
            turn.gate.complete(false)
            cancelCaptureOnce(turn)
        } else {
            audioCapture.cancelCapture()
        }
    }

    override fun evictSessions() {
        sessionCache.evictAll()
        zipformerPipeline.clearCache()
        whisperPipeline.clearCache()
    }

    private fun clearActiveTurn(turn: ActiveCaptureTurn) {
        synchronized(listenLock) {
            if (activeTurn === turn) {
                activeTurn = null
            }
        }
    }

    private fun cancelCaptureOnce(turn: ActiveCaptureTurn) {
        if (turn.captureReleased.compareAndSet(false, true)) {
            audioCapture.cancelCapture()
        }
    }
}
