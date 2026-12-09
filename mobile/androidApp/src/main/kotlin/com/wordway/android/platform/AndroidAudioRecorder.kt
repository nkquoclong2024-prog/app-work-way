package com.wordway.android.platform

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.sqrt

enum class AudioCaptureAvailability {
    READY,
    PERMISSION_REQUIRED,
    UNAVAILABLE,
}

data class AudioRecordingResult(
    val audioUri: String?,
    val durationMs: Long,
    val usedLiveMic: Boolean,
    val peakAmplitude: Float,
    val errorMessageVi: String? = null,
)

/**
 * Pure Kotlin PCM-to-WAV framing, RMS amplitude metering, and microphone fallback resolution.
 */
object WavPcmEncoder {
    const val SAMPLE_RATE_HZ = 16_000
    const val CHANNEL_COUNT = 1
    const val BITS_PER_SAMPLE = 16
    const val MAX_RECORDING_SECONDS = 15

    fun resolveAudioAvailability(
        hasPermission: Boolean,
        hasMicrophoneHardware: Boolean,
        initFailed: Boolean,
    ): AudioCaptureAvailability =
        when {
            !hasMicrophoneHardware || initFailed -> AudioCaptureAvailability.UNAVAILABLE
            !hasPermission -> AudioCaptureAvailability.PERMISSION_REQUIRED
            else -> AudioCaptureAvailability.READY
        }

    fun computeRawRms(
        samples: ShortArray,
        count: Int,
    ): Float {
        if (count <= 0 || samples.isEmpty()) return 0f
        val safeCount = count.coerceAtMost(samples.size)
        var sumSquares = 0.0
        for (i in 0 until safeCount) {
            val normalized = samples[i].toDouble() / Short.MAX_VALUE.toDouble()
            sumSquares += normalized * normalized
        }
        return sqrt(sumSquares / safeCount.toDouble()).toFloat()
    }

    fun computeNormalizedAmplitude(
        samples: ShortArray,
        count: Int,
    ): Float {
        val rms = computeRawRms(samples, count)
        // Boost conversational speech levels smoothly while capping strictly at 1.0f.
        return (rms * 2.2f).coerceIn(0f, 1f)
    }

    fun buildWavHeader(
        pcmDataSizeBytes: Int,
        sampleRateHz: Int = SAMPLE_RATE_HZ,
        channelCount: Int = CHANNEL_COUNT,
        bitsPerSample: Int = BITS_PER_SAMPLE,
    ): ByteArray {
        val safePcmSize = pcmDataSizeBytes.coerceAtLeast(0)
        val byteRate = sampleRateHz * channelCount * (bitsPerSample / 8)
        val blockAlign = channelCount * (bitsPerSample / 8)
        val riffChunkSize = 36 + safePcmSize

        val header = ByteArray(44)
        writeAscii(header, 0, "RIFF")
        writeLeInt(header, 4, riffChunkSize)
        writeAscii(header, 8, "WAVE")
        writeAscii(header, 12, "fmt ")
        writeLeInt(header, 16, 16) // PCM subchunk size
        writeLeShort(header, 20, 1) // AudioFormat = 1 (PCM)
        writeLeShort(header, 22, channelCount)
        writeLeInt(header, 24, sampleRateHz)
        writeLeInt(header, 28, byteRate)
        writeLeShort(header, 32, blockAlign)
        writeLeShort(header, 34, bitsPerSample)
        writeAscii(header, 36, "data")
        writeLeInt(header, 40, safePcmSize)
        return header
    }

    private fun writeAscii(
        target: ByteArray,
        offset: Int,
        text: String,
    ) {
        for (i in text.indices) {
            target[offset + i] = text[i].code.toByte()
        }
    }

    private fun writeLeInt(
        target: ByteArray,
        offset: Int,
        value: Int,
    ) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        target[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        target[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeLeShort(
        target: ByteArray,
        offset: Int,
        value: Int,
    ) {
        target[offset] = (value and 0xFF).toByte()
        target[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }
}

/**
 * Real Android `AudioRecord` PCM/WAV voice capture adapter into app cache dir with live
 * amplitude callbacks and crash-free fallback on emulators or denied microphone permissions.
 */
class AndroidAudioRecorder(
    private val context: Context,
) {
    private val recordingFlag = AtomicBoolean(false)
    private val lock = Any()

    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null
    private var pcmBuffer: ByteArrayOutputStream? = null
    private var startedAtMs: Long = 0L

    @Volatile
    private var peakAmplitude: Float = 0f

    @Volatile
    private var lastInitFailed: Boolean = false

    fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun hasMicrophoneHardware(): Boolean =
        runCatching {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
        }.getOrDefault(false)

    fun currentAvailability(): AudioCaptureAvailability =
        WavPcmEncoder.resolveAudioAvailability(
            hasPermission = hasAudioPermission(),
            hasMicrophoneHardware = hasMicrophoneHardware(),
            initFailed = lastInitFailed,
        )

    fun isRecording(): Boolean = recordingFlag.get()

    // Guarded by hasAudioPermission() check at line 179; Android Lint cannot trace permission helpers.
    @SuppressLint("MissingPermission")
    fun startRecording(
        onPcmChunk: ((rawRms: Float, chunkDurationMs: Long) -> Unit)? = null,
        onAmplitudeLevel: (Float) -> Unit = {},
    ): Boolean {
        if (!hasAudioPermission() || !hasMicrophoneHardware()) {
            return false
        }
        synchronized(lock) {
            if (recordingFlag.get()) {
                return true
            }
            val minBuffer =
                runCatching {
                    AudioRecord.getMinBufferSize(
                        WavPcmEncoder.SAMPLE_RATE_HZ,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                    )
                }.getOrDefault(AudioRecord.ERROR_BAD_VALUE)

            if (minBuffer <= 0) {
                lastInitFailed = true
                return false
            }

            val bufferBytes = (minBuffer * 2).coerceAtLeast(4096)
            val recorder =
                createAudioRecordSafe(MediaRecorder.AudioSource.VOICE_RECOGNITION, bufferBytes)
                    ?: createAudioRecordSafe(MediaRecorder.AudioSource.MIC, bufferBytes)

            if (recorder == null) {
                lastInitFailed = true
                return false
            }

            val started =
                runCatching {
                    recorder.startRecording()
                    recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING
                }.getOrDefault(false)

            if (!started) {
                runCatching { recorder.release() }
                lastInitFailed = true
                return false
            }

            lastInitFailed = false
            peakAmplitude = 0f
            startedAtMs = System.currentTimeMillis()
            val outStream = ByteArrayOutputStream(WavPcmEncoder.SAMPLE_RATE_HZ * 4)
            audioRecord = recorder
            pcmBuffer = outStream
            recordingFlag.set(true)

            val maxPcmBytes =
                WavPcmEncoder.SAMPLE_RATE_HZ *
                    WavPcmEncoder.CHANNEL_COUNT *
                    (WavPcmEncoder.BITS_PER_SAMPLE / 8) *
                    WavPcmEncoder.MAX_RECORDING_SECONDS

            captureThread =
                thread(start = true, isDaemon = true, name = "wordway-audio-capture") {
                    val readShorts = ShortArray(1024)
                    val byteChunk = ByteArray(readShorts.size * 2)
                    while (recordingFlag.get()) {
                        val readCount =
                            runCatching { recorder.read(readShorts, 0, readShorts.size) }.getOrDefault(-1)
                        if (readCount <= 0) {
                            if (readCount < 0) break
                            continue
                        }
                        val rawRms = WavPcmEncoder.computeRawRms(readShorts, readCount)
                        val level = (rawRms * 2.2f).coerceIn(0f, 1f)
                        if (level > peakAmplitude) {
                            peakAmplitude = level
                        }
                        runCatching { onAmplitudeLevel(level) }
                        if (onPcmChunk != null) {
                            val chunkDurationMs =
                                (readCount.toLong() * 1_000L / WavPcmEncoder.SAMPLE_RATE_HZ.toLong()).coerceAtLeast(1L)
                            runCatching { onPcmChunk(rawRms, chunkDurationMs) }
                        }

                        val chunkBytes = readCount * 2
                        for (i in 0 until readCount) {
                            val sample = readShorts[i].toInt()
                            byteChunk[i * 2] = (sample and 0xFF).toByte()
                            byteChunk[i * 2 + 1] = ((sample ushr 8) and 0xFF).toByte()
                        }
                        synchronized(outStream) {
                            if (outStream.size() + chunkBytes <= maxPcmBytes) {
                                outStream.write(byteChunk, 0, chunkBytes)
                            } else {
                                recordingFlag.set(false)
                            }
                        }
                    }
                    runCatching { onAmplitudeLevel(0f) }
                }

            return true
        }
    }

    fun stopRecording(): AudioRecordingResult {
        val wasRecording = recordingFlag.getAndSet(false)
        val recorder: AudioRecord?
        val worker: Thread?
        val buffer: ByteArrayOutputStream?
        val elapsedMs: Long
        val peak: Float

        synchronized(lock) {
            recorder = audioRecord
            worker = captureThread
            buffer = pcmBuffer
            audioRecord = null
            captureThread = null
            pcmBuffer = null
            elapsedMs = if (startedAtMs > 0L) (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L) else 0L
            peak = peakAmplitude
            startedAtMs = 0L
        }

        runCatching { recorder?.stop() }
        runCatching { worker?.join(350) }
        runCatching { recorder?.release() }

        if (!wasRecording || buffer == null) {
            return AudioRecordingResult(
                audioUri = null,
                durationMs = elapsedMs,
                usedLiveMic = false,
                peakAmplitude = 0f,
            )
        }

        val pcmBytes = synchronized(buffer) { buffer.toByteArray() }
        if (pcmBytes.isEmpty()) {
            return AudioRecordingResult(
                audioUri = null,
                durationMs = elapsedMs,
                usedLiveMic = false,
                peakAmplitude = peak,
                errorMessageVi = "Không thu được âm thanh từ micro.",
            )
        }

        return runCatching {
            val dir = File(context.cacheDir, AUDIO_CACHE_DIR_NAME).apply { mkdirs() }
            val wavFile = File(dir, "$AUDIO_FILE_PREFIX${UUID.randomUUID()}.wav")
            val header = WavPcmEncoder.buildWavHeader(pcmDataSizeBytes = pcmBytes.size)
            FileOutputStream(wavFile).use { out ->
                out.write(header)
                out.write(pcmBytes)
            }
            val wavCanonical = runCatching { wavFile.canonicalPath }.getOrDefault(wavFile.absolutePath)
            TempMediaCachePruner.pruneDirectory(
                directory = dir,
                maxFiles = MAX_AUDIO_CACHE_FILES,
                maxAgeMs = AUDIO_CACHE_TTL_MS,
                prefixFilter = AUDIO_FILE_PREFIX,
                protectedPaths = setOf(wavCanonical),
            )
            AudioRecordingResult(
                audioUri = wavFile.toURI().toString(),
                durationMs = elapsedMs,
                usedLiveMic = true,
                peakAmplitude = peak,
            )
        }.getOrElse {
            AudioRecordingResult(
                audioUri = null,
                durationMs = elapsedMs,
                usedLiveMic = false,
                peakAmplitude = peak,
                errorMessageVi = "Không thể lưu tệp ghi âm tạm.",
            )
        }
    }

    fun cancelAndRelease() {
        if (recordingFlag.get()) {
            stopRecording()
        } else {
            synchronized(lock) {
                runCatching { audioRecord?.release() }
                audioRecord = null
                captureThread = null
                pcmBuffer = null
            }
        }
    }

    fun pruneStaleCaptures() {
        TempMediaCachePruner.pruneDirectory(
            directory = File(context.cacheDir, AUDIO_CACHE_DIR_NAME),
            maxFiles = MAX_AUDIO_CACHE_FILES,
            maxAgeMs = AUDIO_CACHE_TTL_MS,
            prefixFilter = AUDIO_FILE_PREFIX,
        )
    }

    // Only invoked by startRecording() immediately after hasAudioPermission() verifies RECORD_AUDIO.
    @SuppressLint("MissingPermission")
    private fun createAudioRecordSafe(
        audioSource: Int,
        bufferBytes: Int,
    ): AudioRecord? =
        runCatching {
            val candidate =
                AudioRecord(
                    audioSource,
                    WavPcmEncoder.SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes,
                )
            if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                candidate
            } else {
                candidate.release()
                null
            }
        }.getOrNull()

    companion object {
        private const val AUDIO_CACHE_DIR_NAME = "audio_captures"
        private const val AUDIO_FILE_PREFIX = "voice-"
        private const val MAX_AUDIO_CACHE_FILES = 16
        private const val AUDIO_CACHE_TTL_MS = 6L * 60L * 60L * 1000L
    }
}
