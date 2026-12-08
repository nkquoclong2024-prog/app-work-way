package com.wordway.android.platform

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.wordway.shared.core.LanguageCode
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
import java.nio.LongBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

private const val WAV_HEADER_SIZE_BYTES = 44
private const val DEFAULT_MAX_LISTEN_DURATION_MS = 8_000L
private const val MAX_ORT_INTRA_OP_THREADS = 4
private const val AUDIO_PLAYBACK_DRAIN_POLL_MS = 15L
private const val AUDIO_PLAYBACK_DRAIN_GRACE_MS = 500L

class OnnxSpeechFallbackException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

data class OnnxFloatTensor(
    val data: FloatArray,
    val shape: LongArray,
)

data class OnnxInt64Tensor(
    val data: LongArray,
    val shape: LongArray,
)

interface OnnxSessionHandle : AutoCloseable {
    val modelPath: String
    val inputNames: Set<String>
    val outputNames: Set<String>

    fun runFloatInference(inputs: Map<String, OnnxFloatTensor>): Map<String, OnnxFloatTensor>

    fun runInt64Inference(
        int64Inputs: Map<String, OnnxInt64Tensor>,
        floatInputs: Map<String, OnnxFloatTensor> = emptyMap(),
    ): Map<String, OnnxFloatTensor>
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
    fun startCapture(onRmsChanged: (Float) -> Unit): Boolean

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

/**
 * MIT-licensed Microsoft ONNX Runtime (`com.microsoft.onnxruntime:onnxruntime-android`) session
 * engine for on-device neural TTS/ASR execution with strict tensor/result disposal.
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

        override val inputNames: Set<String>
            get() =
                synchronized(sessionLock) {
                    check(!closed) { "ONNX session already closed: $modelPath" }
                    session.inputNames.toSet()
                }

        override val outputNames: Set<String>
            get() =
                synchronized(sessionLock) {
                    check(!closed) { "ONNX session already closed: $modelPath" }
                    session.outputNames.toSet()
                }

        override fun runFloatInference(inputs: Map<String, OnnxFloatTensor>): Map<String, OnnxFloatTensor> =
            runInt64Inference(int64Inputs = emptyMap(), floatInputs = inputs)

        override fun runInt64Inference(
            int64Inputs: Map<String, OnnxInt64Tensor>,
            floatInputs: Map<String, OnnxFloatTensor>,
        ): Map<String, OnnxFloatTensor> =
            synchronized(sessionLock) {
                check(!closed) { "ONNX session already closed: $modelPath" }
                val createdTensors = linkedMapOf<String, OnnxTensor>()
                try {
                    for ((name, tensor) in int64Inputs) {
                        createdTensors[name] =
                            OnnxTensor.createTensor(
                                environment,
                                LongBuffer.wrap(tensor.data),
                                tensor.shape,
                            )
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
                        val outputs = linkedMapOf<String, OnnxFloatTensor>()
                        for (entry in result) {
                            val onnxValue = entry.value
                            if (onnxValue is OnnxTensor) {
                                val floatBuf = onnxValue.floatBuffer
                                if (floatBuf != null) {
                                    val duplicate = floatBuf.duplicate()
                                    val outArray = FloatArray(duplicate.remaining())
                                    duplicate.get(outArray)
                                    outputs[entry.key] =
                                        OnnxFloatTensor(
                                            data = outArray,
                                            shape = onnxValue.info.shape.copyOf(),
                                        )
                                }
                            }
                        }
                        outputs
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

    override fun runFloatInference(inputs: Map<String, OnnxFloatTensor>): Map<String, OnnxFloatTensor> =
        synchronized(handleLock) {
            check(!closed) { "ONNX session already closed: $modelPath" }
            delegate.runFloatInference(inputs)
        }

    override fun runInt64Inference(
        int64Inputs: Map<String, OnnxInt64Tensor>,
        floatInputs: Map<String, OnnxFloatTensor>,
    ): Map<String, OnnxFloatTensor> =
        synchronized(handleLock) {
            check(!closed) { "ONNX session already closed: $modelPath" }
            delegate.runInt64Inference(int64Inputs = int64Inputs, floatInputs = floatInputs)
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
        } catch (_: Throwable) {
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
 * Bridges [AndroidAudioRecorder] into [AsrAudioCapturePort], decoding 16 kHz mono 16-bit PCM WAV
 * captures into normalized float samples and deleting ephemeral WAV files immediately.
 */
class AndroidAudioRecorderAsrCapture(
    private val recorder: AndroidAudioRecorder,
) : AsrAudioCapturePort {
    override fun startCapture(onRmsChanged: (Float) -> Unit): Boolean =
        recorder.startRecording(onAmplitudeLevel = onRmsChanged)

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
 * Android ONNX neural TTS runner backed by MIT-licensed [OnnxSessionEngine] and [PcmAudioPlayer].
 *
 * Validates `manifest.json` + `.onnx` weights before loading native sessions and fails closed via
 * [OnnxSpeechFallbackException] so KMP `CompositeNeuralTextToSpeechPort` falls back immediately to
 * `AndroidTextToSpeechAdapter` without breaking playback.
 */
class AndroidOnnxTtsRunner(
    sessionEngine: OnnxSessionEngine = OrtOnnxSessionEngine(),
    private val audioPlayer: PcmAudioPlayer = AndroidAudioTrackPlayer(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val shouldEvictAfterTurn: () -> Boolean = { false },
) : NeuralTtsRunner {
    private val sessionCache = OnnxSessionCache(sessionEngine)

    fun supportsPack(pack: ResolvedSpeechPack): Boolean =
        OnnxSpeechManifestLoader.loadAndValidate(
            packDirectory = File(pack.directoryPath),
            expectedPackId = pack.packId,
        ) != null

    suspend fun trySpeak(
        pack: ResolvedSpeechPack,
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ): Boolean {
        val cleanedText = text.trim()
        if (cleanedText.isEmpty()) return true
        val resolved =
            OnnxSpeechManifestLoader.loadAndValidate(
                packDirectory = File(pack.directoryPath),
                expectedPackId = pack.packId,
            ) ?: return false

        return withContext(ioDispatcher) {
            try {
                val session = sessionCache.getOrLoad(resolved.primaryModelFile)
                val tokenIds = encodeUnicodeTokens(cleanedText, language, voiceId)
                val inputNames = session.inputNames
                val tokenInputName =
                    listOf("input_ids", "tokens", "text_ids", "text")
                        .firstOrNull { it in inputNames }
                        ?: inputNames.firstOrNull()
                        ?: return@withContext false

                val int64Inputs =
                    linkedMapOf(
                        tokenInputName to
                            OnnxInt64Tensor(
                                data = tokenIds,
                                shape = longArrayOf(1L, tokenIds.size.toLong()),
                            ),
                    )
                val floatInputs = linkedMapOf<String, OnnxFloatTensor>()
                val rateInputName =
                    listOf("speech_rate", "length_scale", "speed")
                        .firstOrNull { it in inputNames }
                if (rateInputName != null) {
                    val safeRate = speechRate.coerceIn(0.5f, 2.0f)
                    floatInputs[rateInputName] =
                        OnnxFloatTensor(
                            data = floatArrayOf(safeRate),
                            shape = longArrayOf(1L),
                        )
                }

                val outputs =
                    session.runInt64Inference(
                        int64Inputs = int64Inputs,
                        floatInputs = floatInputs,
                    )
                val audioTensor =
                    listOf("audio", "waveform", "wav", "output")
                        .firstNotNullOfOrNull { key -> outputs[key] }
                        ?: outputs.values.firstOrNull()
                        ?: return@withContext false

                if (audioTensor.data.isEmpty()) return@withContext false
                audioPlayer.play(
                    samples = audioTensor.data,
                    sampleRateHz = resolved.manifest.sampleRateHz,
                )
            } catch (cancelled: CancellationException) {
                audioPlayer.stop()
                throw cancelled
            } catch (_: Throwable) {
                sessionCache.evictAll()
                false
            } finally {
                if (shouldEvictAfterTurn()) {
                    sessionCache.evictAll()
                }
            }
        }
    }

    override suspend fun speak(
        pack: ResolvedSpeechPack,
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        if (text.isBlank()) return
        val played =
            trySpeak(
                pack = pack,
                text = text,
                language = language,
                speechRate = speechRate,
                voiceId = voiceId,
            )
        if (!played) {
            throw OnnxSpeechFallbackException(
                "ONNX TTS pack '${pack.packId}' unavailable — falling back to OS TTS",
            )
        }
    }

    override fun stop() {
        audioPlayer.stop()
    }

    override fun evictSessions() {
        audioPlayer.stop()
        sessionCache.evictAll()
    }

    private fun encodeUnicodeTokens(
        text: String,
        language: LanguageCode,
        voiceId: String?,
    ): LongArray {
        val prefix = if (!voiceId.isNullOrBlank()) "[${language.isoCode}:$voiceId] " else "[${language.isoCode}] "
        val full = prefix + text
        val result = LongArray(full.length)
        for (i in full.indices) {
            result[i] = full[i].code.toLong()
        }
        return result
    }
}

/**
 * Android ONNX neural ASR runner backed by MIT-licensed [OnnxSessionEngine] and
 * [AsrAudioCapturePort] (`AndroidAudioRecorder` 16 kHz mono PCM in production).
 *
 * Validates `manifest.json` + `.onnx` weights before starting audio capture, evicts native
 * sessions immediately on `<= 6 GB` RAM devices, and returns [SpeechRecognitionResult.Unavailable]
 * whenever transcription cannot proceed so KMP `CompositeNeuralSpeechRecognizerPort` falls back
 * seamlessly to `AndroidSpeechRecognizerPortAdapter`.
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
    private val listenLock = Any()
    private var activeTurn: ActiveCaptureTurn? = null

    fun supportsPack(pack: ResolvedSpeechPack): Boolean =
        OnnxSpeechManifestLoader.loadAndValidate(
            packDirectory = File(pack.directoryPath),
            expectedPackId = pack.packId,
        ) != null

    override suspend fun listenOnce(
        pack: ResolvedSpeechPack,
        language: LanguageCode,
        languageTag: String,
        onPartial: (String) -> Unit,
        onRmsChanged: (Float) -> Unit,
    ): SpeechRecognitionResult {
        val resolved =
            OnnxSpeechManifestLoader.loadAndValidate(
                packDirectory = File(pack.directoryPath),
                expectedPackId = pack.packId,
            ) ?: return SpeechRecognitionResult.Unavailable(
                "Gói nhận dạng giọng nói ONNX '${pack.packId}' chưa hợp lệ.",
            )

        val started = runCatching { audioCapture.startCapture(onRmsChanged) }.getOrDefault(false)
        if (!started) {
            return SpeechRecognitionResult.Unavailable(
                "Không thể mở micro cho gói nhận dạng giọng nói ONNX.",
            )
        }

        val turn = ActiveCaptureTurn(gate = CompletableDeferred())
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
                    runCatching { audioCapture.stopAndReadPcmFloat() }.getOrNull()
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
                val session = sessionCache.getOrLoad(resolved.primaryModelFile)
                val inputName =
                    listOf("audio", "input_features", "waveform", "x")
                        .firstOrNull { it in session.inputNames }
                        ?: session.inputNames.firstOrNull()
                        ?: return@withContext SpeechRecognitionResult.Unavailable(
                            "Mô hình ONNX ASR thiếu tên tensor đầu vào.",
                        )
                val outputs =
                    session.runFloatInference(
                        inputs =
                            mapOf(
                                inputName to
                                    OnnxFloatTensor(
                                        data = pcmSamples,
                                        shape = longArrayOf(1L, pcmSamples.size.toLong()),
                                    ),
                            ),
                    )
                val primaryOutput =
                    listOf("logits", "output", "tokens")
                        .firstNotNullOfOrNull { key -> outputs[key] }
                        ?: outputs.values.firstOrNull()
                        ?: return@withContext SpeechRecognitionResult.Unavailable(
                            "Mô hình ONNX ASR không trả về đầu ra.",
                        )

                val tokens = resolved.tokensFile?.let(::loadTokenTable).orEmpty()
                val transcript = decodeTranscript(output = primaryOutput, tokenTable = tokens)
                if (transcript.isNullOrBlank()) {
                    SpeechRecognitionResult.Unavailable(
                        "Mô hình ONNX ASR chưa tạo được văn bản — chuyển sang nhận dạng hệ thống.",
                    )
                } else {
                    onPartial(transcript)
                    SpeechRecognitionResult.Transcript(transcript)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                sessionCache.evictAll()
                SpeechRecognitionResult.Unavailable(
                    "Lỗi chạy ONNX ASR — chuyển sang nhận dạng hệ thống.",
                )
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

    private fun loadTokenTable(file: File): Map<Int, String> {
        val table = mutableMapOf<Int, String>()
        runCatching {
            file.readLines(Charsets.UTF_8).forEachIndexed { lineIndex, rawLine ->
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty()) return@forEachIndexed
                val lastSpace = trimmed.lastIndexOf(' ')
                if (lastSpace > 0) {
                    val maybeId = trimmed.substring(lastSpace + 1).toIntOrNull()
                    if (maybeId != null) {
                        table[maybeId] = trimmed.substring(0, lastSpace)
                        return@forEachIndexed
                    }
                }
                table[lineIndex] = trimmed
            }
        }
        return table
    }

    private fun decodeTranscript(
        output: OnnxFloatTensor,
        tokenTable: Map<Int, String>,
    ): String? {
        if (output.data.isEmpty() || tokenTable.isEmpty()) return null
        val tokenIds =
            when {
                output.shape.size >= 3 -> {
                    val timeSteps = output.shape[output.shape.size - 2].toInt().coerceAtLeast(0)
                    val vocabSize =
                        output.shape
                            .last()
                            .toInt()
                            .coerceAtLeast(0)
                    argmaxFrames(output.data, timeSteps, vocabSize)
                }
                output.shape.size == 2 -> {
                    val timeSteps = output.shape[0].toInt().coerceAtLeast(0)
                    val vocabSize = output.shape[1].toInt().coerceAtLeast(0)
                    argmaxFrames(output.data, timeSteps, vocabSize)
                }
                else -> output.data.map { value -> value.roundToInt() }
            }
        if (tokenIds.isEmpty()) return null

        val builder = StringBuilder()
        var previousTokenId = -1
        for (tokenId in tokenIds) {
            if (tokenId == 0 || tokenId == previousTokenId) {
                previousTokenId = tokenId
                continue
            }
            previousTokenId = tokenId
            val piece = tokenTable[tokenId] ?: continue
            if (piece == "<blk>" || piece == "<eps>" || piece == "<pad>" || piece == "<s>" || piece == "</s>") {
                continue
            }
            builder.append(piece.replace('▁', ' '))
        }
        return builder
            .toString()
            .trim()
            .replace(Regex("\\s+"), " ")
            .takeIf { it.isNotEmpty() }
    }

    private fun argmaxFrames(
        logits: FloatArray,
        timeSteps: Int,
        vocabSize: Int,
    ): List<Int> {
        if (timeSteps <= 0 || vocabSize <= 0 || logits.size < timeSteps * vocabSize) {
            return emptyList()
        }
        val ids = ArrayList<Int>(timeSteps)
        for (t in 0 until timeSteps) {
            val base = t * vocabSize
            var bestId = 0
            var bestVal = Float.NEGATIVE_INFINITY
            for (v in 0 until vocabSize) {
                val score = logits[base + v]
                if (score > bestVal) {
                    bestVal = score
                    bestId = v
                }
            }
            ids.add(bestId)
        }
        return ids
    }
}
