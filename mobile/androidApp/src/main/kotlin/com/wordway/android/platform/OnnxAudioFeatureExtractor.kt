package com.wordway.android.platform

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Pure-Kotlin DSP feature extraction for on-device ONNX speech recognition (`ADR-0013`):
 * - In-place radix-2 Cooley-Tukey FFT (`radix2Fft`).
 * - Exact 80-mel Kaldi Fbank (`[1, T, 80]`) matching `kaldi-native-fbank` / `sherpa-onnx` defaults
 *   for `Zipformer-vi` (16 kHz, 25 ms frame = 400 samples, 10 ms shift = 160 samples, 512-pt FFT,
 *   Povey window, DC removal, 0.97 preemphasis, 20 Hz..7600 Hz HTK mel scale, natural log).
 * - Exact 80-mel Whisper Log-Mel spectrogram (`[1, 80, 3000]`) matching OpenAI Whisper /
 *   `sherpa-onnx` (16 kHz, pad/trim 30 s = 480,000 samples, periodic Hann 400, hop 160, reflect
 *   padding, 400-pt DFT via radix-2 Bluestein FFT, 80 Slaney mel bins 0..8000 Hz, log10,
 *   `max - 8.0` clamp, `(x + 4.0) / 4.0`).
 */
object OnnxAudioFeatureExtractor {
    const val SAMPLE_RATE_HZ = 16_000
    const val FRAME_LENGTH_SAMPLES = 400
    const val FRAME_SHIFT_SAMPLES = 160
    const val KALDI_FFT_SIZE = 512
    const val KALDI_NUM_MELS = 80
    const val KALDI_LOW_FREQ_HZ = 20.0
    const val KALDI_HIGH_FREQ_HZ = 7_600.0
    const val KALDI_PREEMPHASIS = 0.97f
    const val KALDI_MIN_FRAMES = 32

    const val WHISPER_CHUNK_SAMPLES = 480_000
    const val WHISPER_FFT_SIZE = 400
    const val WHISPER_HOP_LENGTH = 160
    const val WHISPER_NUM_MELS = 80
    const val WHISPER_NUM_FRAMES = 3_000
    private const val WHISPER_BLUESTEIN_FFT_SIZE = 1_024
    private const val ENERGY_FLOOR = 1e-10

    private val poveyWindow: FloatArray by lazy {
        FloatArray(FRAME_LENGTH_SAMPLES) { i ->
            val hann = 0.5 - 0.5 * cos(2.0 * PI * i.toDouble() / (FRAME_LENGTH_SAMPLES - 1).toDouble())
            hann.pow(0.85).toFloat()
        }
    }

    private val whisperHannWindow: FloatArray by lazy {
        FloatArray(WHISPER_FFT_SIZE) { i ->
            (0.5 * (1.0 - cos(2.0 * PI * i.toDouble() / WHISPER_FFT_SIZE.toDouble()))).toFloat()
        }
    }

    private val kaldiMelFilterbank: Array<FloatArray> by lazy {
        buildKaldiMelFilterbank(
            sampleRateHz = SAMPLE_RATE_HZ,
            fftSize = KALDI_FFT_SIZE,
            numMels = KALDI_NUM_MELS,
            lowFreqHz = KALDI_LOW_FREQ_HZ,
            highFreqHz = KALDI_HIGH_FREQ_HZ,
        )
    }

    private val whisperMelFilterbank: Array<FloatArray> by lazy {
        buildSlaneyMelFilterbank(
            sampleRateHz = SAMPLE_RATE_HZ,
            fftSize = WHISPER_FFT_SIZE,
            numMels = WHISPER_NUM_MELS,
            lowFreqHz = 0.0,
            highFreqHz = SAMPLE_RATE_HZ / 2.0,
        )
    }

    // Precomputed Bluestein chirp tables for exact 400-pt DFT using 1024-pt radix-2 FFT.
    private val bluesteinChirpRe: FloatArray by lazy {
        FloatArray(WHISPER_FFT_SIZE) { n ->
            val angle = PI * (n.toLong() * n.toLong()).toDouble() / WHISPER_FFT_SIZE.toDouble()
            cos(angle).toFloat()
        }
    }

    private val bluesteinChirpIm: FloatArray by lazy {
        FloatArray(WHISPER_FFT_SIZE) { n ->
            val angle = PI * (n.toLong() * n.toLong()).toDouble() / WHISPER_FFT_SIZE.toDouble()
            (-sin(angle)).toFloat()
        }
    }

    private val bluesteinKernelFft: Pair<FloatArray, FloatArray> by lazy {
        val m = WHISPER_BLUESTEIN_FFT_SIZE
        val n = WHISPER_FFT_SIZE
        val bRe = FloatArray(m)
        val bIm = FloatArray(m)
        bRe[0] = 1f
        bIm[0] = 0f
        for (k in 1 until n) {
            val angle = PI * (k.toLong() * k.toLong()).toDouble() / n.toDouble()
            val c = cos(angle).toFloat()
            val s = sin(angle).toFloat()
            bRe[k] = c
            bIm[k] = s
            bRe[m - k] = c
            bIm[m - k] = s
        }
        radix2Fft(bRe, bIm, inverse = false)
        bRe to bIm
    }

    /**
     * In-place radix-2 Cooley-Tukey FFT on power-of-two arrays [real] and [imag].
     */
    fun radix2Fft(
        real: FloatArray,
        imag: FloatArray,
        inverse: Boolean = false,
    ) {
        val n = real.size
        require(n > 0 && (n and (n - 1)) == 0) { "FFT size must be a positive power of two (got $n)" }
        require(imag.size == n) { "Imaginary buffer size (${imag.size}) must match real buffer size ($n)" }

        // Bit-reversal permutation
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tmpRe = real[i]
                real[i] = real[j]
                real[j] = tmpRe
                val tmpIm = imag[i]
                imag[i] = imag[j]
                imag[j] = tmpIm
            }
        }

        val sign = if (inverse) 1.0 else -1.0
        var len = 2
        while (len <= n) {
            val halfLen = len ushr 1
            val angleStep = sign * (2.0 * PI / len.toDouble())
            val wLenRe = cos(angleStep)
            val wLenIm = sin(angleStep)
            var blockStart = 0
            while (blockStart < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until halfLen) {
                    val evenIdx = blockStart + k
                    val oddIdx = evenIdx + halfLen
                    val oddRe = real[oddIdx].toDouble()
                    val oddIm = imag[oddIdx].toDouble()
                    val tRe = (wRe * oddRe - wIm * oddIm).toFloat()
                    val tIm = (wRe * oddIm + wIm * oddRe).toFloat()

                    val evenRe = real[evenIdx]
                    val evenIm = imag[evenIdx]
                    real[oddIdx] = evenRe - tRe
                    imag[oddIdx] = evenIm - tIm
                    real[evenIdx] = evenRe + tRe
                    imag[evenIdx] = evenIm + tIm

                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    val nextWIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                    wIm = nextWIm
                }
                blockStart += len
            }
            len = len shl 1
        }

        if (inverse) {
            val invN = 1f / n.toFloat()
            for (i in 0 until n) {
                real[i] *= invN
                imag[i] *= invN
            }
        }
    }

    /**
     * Computes 80-mel Kaldi Fbank features with shape `[1, T, 80]` for `Zipformer-vi`.
     */
    fun extractKaldiFbank(
        pcmSamples: FloatArray,
        minFrames: Int = KALDI_MIN_FRAMES,
    ): OnnxFloatTensor {
        val rawFrames =
            when {
                pcmSamples.isEmpty() -> 0
                pcmSamples.size < FRAME_LENGTH_SAMPLES -> 1
                else -> 1 + (pcmSamples.size - FRAME_LENGTH_SAMPLES) / FRAME_SHIFT_SAMPLES
            }
        val totalFrames = max(rawFrames, minFrames.coerceAtLeast(1))
        val output = FloatArray(totalFrames * KALDI_NUM_MELS)
        val re = FloatArray(KALDI_FFT_SIZE)
        val im = FloatArray(KALDI_FFT_SIZE)
        val powerSpec = FloatArray(KALDI_FFT_SIZE / 2 + 1)
        val melFilters = kaldiMelFilterbank
        val window = poveyWindow
        val silenceFloorLog = ln(ENERGY_FLOOR).toFloat()

        for (frameIdx in 0 until totalFrames) {
            if (frameIdx >= rawFrames) {
                val dstBase = frameIdx * KALDI_NUM_MELS
                if (rawFrames > 0) {
                    val lastBase = (rawFrames - 1) * KALDI_NUM_MELS
                    for (m in 0 until KALDI_NUM_MELS) {
                        output[dstBase + m] = output[lastBase + m]
                    }
                } else {
                    for (m in 0 until KALDI_NUM_MELS) {
                        output[dstBase + m] = silenceFloorLog
                    }
                }
                continue
            }

            val startSample = frameIdx * FRAME_SHIFT_SAMPLES
            var sum = 0.0
            for (i in 0 until FRAME_LENGTH_SAMPLES) {
                val srcIdx = startSample + i
                val s = if (srcIdx < pcmSamples.size) pcmSamples[srcIdx] else 0f
                re[i] = s
                sum += s.toDouble()
            }
            val mean = (sum / FRAME_LENGTH_SAMPLES.toDouble()).toFloat()
            for (i in 0 until FRAME_LENGTH_SAMPLES) {
                re[i] -= mean
            }
            // Kaldi pre-emphasis (in-place reverse loop, sample[0] *= 1 - coeff)
            for (i in FRAME_LENGTH_SAMPLES - 1 downTo 1) {
                re[i] -= KALDI_PREEMPHASIS * re[i - 1]
            }
            re[0] *= (1f - KALDI_PREEMPHASIS)
            for (i in 0 until FRAME_LENGTH_SAMPLES) {
                re[i] *= window[i]
            }
            for (i in FRAME_LENGTH_SAMPLES until KALDI_FFT_SIZE) {
                re[i] = 0f
            }
            im.fill(0f)

            radix2Fft(re, im, inverse = false)
            for (k in 0 until powerSpec.size) {
                val rv = re[k]
                val iv = im[k]
                powerSpec[k] = rv * rv + iv * iv
            }

            val dstBase = frameIdx * KALDI_NUM_MELS
            for (m in 0 until KALDI_NUM_MELS) {
                val weights = melFilters[m]
                var melEnergy = 0.0
                for (k in weights.indices) {
                    val w = weights[k]
                    if (w != 0f) {
                        melEnergy += w.toDouble() * powerSpec[k].toDouble()
                    }
                }
                output[dstBase + m] = ln(max(melEnergy, ENERGY_FLOOR)).toFloat()
            }
        }

        return OnnxFloatTensor(
            data = output,
            shape = longArrayOf(1L, totalFrames.toLong(), KALDI_NUM_MELS.toLong()),
        )
    }

    /**
     * Computes 80-mel Whisper Log-Mel spectrogram with shape `[1, 80, 3000]` for `Whisper-base`.
     */
    fun extractWhisperLogMel(pcmSamples: FloatArray): OnnxFloatTensor {
        val activeLen = min(pcmSamples.size, WHISPER_CHUNK_SAMPLES)
        val output = FloatArray(WHISPER_NUM_MELS * WHISPER_NUM_FRAMES)
        val halfFft = WHISPER_FFT_SIZE / 2
        val bins = halfFft + 1
        val powerSpec = FloatArray(bins)
        val aRe = FloatArray(WHISPER_BLUESTEIN_FFT_SIZE)
        val aIm = FloatArray(WHISPER_BLUESTEIN_FFT_SIZE)
        val window = whisperHannWindow
        val chirpRe = bluesteinChirpRe
        val chirpIm = bluesteinChirpIm
        val (kernelRe, kernelIm) = bluesteinKernelFft
        val melFilters = whisperMelFilterbank
        val silenceLog10 = log10(ENERGY_FLOOR).toFloat()

        // Find last non-zero sample so trailing zero-padded frames skip FFT completely.
        var lastNonZeroIdx = -1
        for (i in activeLen - 1 downTo 0) {
            if (pcmSamples[i] != 0f) {
                lastNonZeroIdx = i
                break
            }
        }

        var globalMax = Float.NEGATIVE_INFINITY
        for (frameIdx in 0 until WHISPER_NUM_FRAMES) {
            val frameCenter = frameIdx * WHISPER_HOP_LENGTH
            val windowStart = frameCenter - halfFft
            if (lastNonZeroIdx < 0 || windowStart > lastNonZeroIdx) {
                for (m in 0 until WHISPER_NUM_MELS) {
                    output[m * WHISPER_NUM_FRAMES + frameIdx] = silenceLog10
                }
                if (silenceLog10 > globalMax) globalMax = silenceLog10
                continue
            }

            // Prepare Bluestein input a[n] = windowed(x[n]) * chirp[n]
            aRe.fill(0f)
            aIm.fill(0f)
            for (n in 0 until WHISPER_FFT_SIZE) {
                val sampleIdx = reflectIndex(windowStart + n, WHISPER_CHUNK_SAMPLES)
                val sample = if (sampleIdx < activeLen) pcmSamples[sampleIdx] else 0f
                val windowed = sample * window[n]
                aRe[n] = windowed * chirpRe[n]
                aIm[n] = windowed * chirpIm[n]
            }

            // Exact 400-pt DFT via Bluestein convolution using 1024-pt radix-2 FFT
            radix2Fft(aRe, aIm, inverse = false)
            for (k in 0 until WHISPER_BLUESTEIN_FFT_SIZE) {
                val ar = aRe[k]
                val ai = aIm[k]
                val kr = kernelRe[k]
                val ki = kernelIm[k]
                aRe[k] = ar * kr - ai * ki
                aIm[k] = ar * ki + ai * kr
            }
            radix2Fft(aRe, aIm, inverse = true)

            for (k in 0 until bins) {
                val cr = chirpRe[k]
                val ci = chirpIm[k]
                val xr = aRe[k] * cr - aIm[k] * ci
                val xi = aRe[k] * ci + aIm[k] * cr
                powerSpec[k] = xr * xr + xi * xi
            }

            for (m in 0 until WHISPER_NUM_MELS) {
                val weights = melFilters[m]
                var melEnergy = 0.0
                for (k in 0 until bins) {
                    val w = weights[k]
                    if (w != 0f) {
                        melEnergy += w.toDouble() * powerSpec[k].toDouble()
                    }
                }
                val logVal = log10(max(melEnergy, ENERGY_FLOOR)).toFloat()
                output[m * WHISPER_NUM_FRAMES + frameIdx] = logVal
                if (logVal > globalMax) globalMax = logVal
            }
        }

        val clampFloor = globalMax - 8.0f
        for (i in output.indices) {
            val clamped = max(output[i], clampFloor)
            output[i] = (clamped + 4.0f) / 4.0f
        }

        return OnnxFloatTensor(
            data = output,
            shape = longArrayOf(1L, WHISPER_NUM_MELS.toLong(), WHISPER_NUM_FRAMES.toLong()),
        )
    }

    private fun reflectIndex(
        idx: Int,
        length: Int,
    ): Int {
        if (length <= 1) return 0
        var i = idx
        while (i < 0 || i >= length) {
            if (i < 0) {
                i = -i
            } else if (i >= length) {
                i = 2 * (length - 1) - i
            }
        }
        return i
    }

    private fun htkHzToMel(hz: Double): Double = 1127.0 * ln(1.0 + hz / 700.0)

    private fun slaneyHzToMel(hz: Double): Double {
        val fSp = 200.0 / 3.0
        val minLogHz = 1000.0
        val minLogMel = minLogHz / fSp
        val logStep = ln(6.4) / 27.0
        return if (hz >= minLogHz) {
            minLogMel + ln(hz / minLogHz) / logStep
        } else {
            hz / fSp
        }
    }

    private fun slaneyMelToHz(mel: Double): Double {
        val fSp = 200.0 / 3.0
        val minLogHz = 1000.0
        val minLogMel = minLogHz / fSp
        val logStep = ln(6.4) / 27.0
        return if (mel >= minLogMel) {
            minLogHz * exp(logStep * (mel - minLogMel))
        } else {
            mel * fSp
        }
    }

    private fun buildKaldiMelFilterbank(
        sampleRateHz: Int,
        fftSize: Int,
        numMels: Int,
        lowFreqHz: Double,
        highFreqHz: Double,
    ): Array<FloatArray> {
        val numBins = fftSize / 2 + 1
        val lowMel = htkHzToMel(lowFreqHz)
        val highMel = htkHzToMel(highFreqHz)
        val melStep = (highMel - lowMel) / (numMels + 1).toDouble()
        val freqBinWidth = sampleRateHz.toDouble() / fftSize.toDouble()

        return Array(numMels) { m ->
            val leftMel = lowMel + m * melStep
            val centerMel = lowMel + (m + 1) * melStep
            val rightMel = lowMel + (m + 2) * melStep
            FloatArray(numBins) { k ->
                val mel = htkHzToMel(k * freqBinWidth)
                val upSlope = (mel - leftMel) / (centerMel - leftMel)
                val downSlope = (rightMel - mel) / (rightMel - centerMel)
                max(0.0, min(upSlope, downSlope)).toFloat()
            }
        }
    }

    private fun buildSlaneyMelFilterbank(
        sampleRateHz: Int,
        fftSize: Int,
        numMels: Int,
        lowFreqHz: Double,
        highFreqHz: Double,
    ): Array<FloatArray> {
        val numBins = fftSize / 2 + 1
        val minMel = slaneyHzToMel(lowFreqHz)
        val maxMel = slaneyHzToMel(highFreqHz)
        val melPoints =
            DoubleArray(numMels + 2) { i ->
                minMel + (maxMel - minMel) * i.toDouble() / (numMels + 1).toDouble()
            }
        val hzPoints = DoubleArray(numMels + 2) { i -> slaneyMelToHz(melPoints[i]) }
        val fftFreqs = DoubleArray(numBins) { k -> k.toDouble() * sampleRateHz.toDouble() / fftSize.toDouble() }

        return Array(numMels) { m ->
            val fLeft = hzPoints[m]
            val fCenter = hzPoints[m + 1]
            val fRight = hzPoints[m + 2]
            val enorm = 2.0 / (fRight - fLeft)
            FloatArray(numBins) { k ->
                val f = fftFreqs[k]
                val lower = (f - fLeft) / (fCenter - fLeft)
                val upper = (fRight - f) / (fRight - fCenter)
                (max(0.0, min(lower, upper)) * enorm).toFloat()
            }
        }
    }
}

/**
 * Real-time RMS Voice Activity Detector (RMS-VAD) for automatic speech endpointing (`ADR-0013`).
 *
 * Detects speech onset when raw RMS crosses [speechStartRmsThreshold] (`0.015f`), accumulates
 * speech duration (requiring at least [minSpeechDurationMs] = `400 ms`), and signals endpointing
 * once energy drops below [silenceRmsThreshold] (`0.008f`) continuously for [trailingSilenceMs]
 * (`1,100 ms`), avoiding an 8-second hang after the learner finishes speaking.
 */
class RmsVadEndpointDetector(
    private val speechStartRmsThreshold: Float = DEFAULT_SPEECH_START_RMS,
    private val silenceRmsThreshold: Float = DEFAULT_SILENCE_RMS,
    private val minSpeechDurationMs: Long = DEFAULT_MIN_SPEECH_DURATION_MS,
    private val trailingSilenceMs: Long = DEFAULT_TRAILING_SILENCE_MS,
) {
    private var speechDetected: Boolean = false
    private var speechDurationMs: Long = 0L
    private var quietDurationMs: Long = 0L
    private var endpointTriggered: Boolean = false

    val hasDetectedSpeech: Boolean
        get() = speechDetected

    val isEndpointTriggered: Boolean
        get() = endpointTriggered

    fun onFrame(
        rawRms: Float,
        frameDurationMs: Long,
    ): Boolean {
        if (endpointTriggered) return true
        if (frameDurationMs <= 0L) return false

        if (!speechDetected) {
            if (rawRms >= speechStartRmsThreshold) {
                speechDetected = true
                speechDurationMs += frameDurationMs
                quietDurationMs = 0L
            }
            return false
        }

        if (rawRms >= silenceRmsThreshold) {
            speechDurationMs += frameDurationMs
            quietDurationMs = 0L
            return false
        }

        quietDurationMs += frameDurationMs
        if (speechDurationMs >= minSpeechDurationMs && quietDurationMs >= trailingSilenceMs) {
            endpointTriggered = true
            return true
        }
        return false
    }

    fun reset() {
        speechDetected = false
        speechDurationMs = 0L
        quietDurationMs = 0L
        endpointTriggered = false
    }

    companion object {
        const val DEFAULT_SPEECH_START_RMS = 0.015f
        const val DEFAULT_SILENCE_RMS = 0.008f
        const val DEFAULT_MIN_SPEECH_DURATION_MS = 400L
        const val DEFAULT_TRAILING_SILENCE_MS = 1_100L
    }
}
