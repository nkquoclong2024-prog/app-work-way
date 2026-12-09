package com.wordway.android.platform

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.SoundPool
import com.wordway.android.R
import com.wordway.shared.core.speech.SoundCue
import com.wordway.shared.core.speech.SoundEffectsPort

internal data class ParsedWavPcm(
    val sampleRateHz: Int,
    val channelCount: Int,
    val bitsPerSample: Int,
    val pcmBytes: ByteArray,
) {
    val bytesPerFrame: Int
        get() = channelCount * (bitsPerSample / 8)

    val totalFrames: Int
        get() = if (bytesPerFrame > 0) pcmBytes.size / bytesPerFrame else 0

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ParsedWavPcm) return false
        return sampleRateHz == other.sampleRateHz &&
            channelCount == other.channelCount &&
            bitsPerSample == other.bitsPerSample &&
            pcmBytes.contentEquals(other.pcmBytes)
    }

    override fun hashCode(): Int {
        var result = sampleRateHz
        result = 31 * result + channelCount
        result = 31 * result + bitsPerSample
        result = 31 * result + pcmBytes.contentHashCode()
        return result
    }
}

/**
 * Pure Kotlin RIFF/WAVE 16-bit PCM parser used to feed hardware zero-gap static [AudioTrack]
 * buffers (`ADR-0011`). Fails closed returning `null` on malformed or unsupported WAV data.
 */
internal fun parseWavPcm(wavBytes: ByteArray): ParsedWavPcm? {
    if (wavBytes.size < WAV_MIN_HEADER_BYTES) return null
    if (!matchesAscii(wavBytes, 0, "RIFF") || !matchesAscii(wavBytes, 8, "WAVE")) {
        return null
    }

    var audioFormat = -1
    var channelCount = -1
    var sampleRateHz = -1
    var bitsPerSample = -1
    var dataStart = -1
    var dataLength = -1

    var offset = 12
    while (offset + 8 <= wavBytes.size) {
        val chunkSizeLong = readUint32Le(wavBytes, offset + 4)
        if (chunkSizeLong < 0L || chunkSizeLong > (wavBytes.size - offset - 8).toLong()) {
            return null
        }
        val chunkSize = chunkSizeLong.toInt()
        val chunkStart = offset + 8
        val chunkEnd = chunkStart + chunkSize

        when {
            matchesAscii(wavBytes, offset, "fmt ") -> {
                if (chunkSize < 16) return null
                audioFormat = readUint16Le(wavBytes, chunkStart)
                channelCount = readUint16Le(wavBytes, chunkStart + 2)
                sampleRateHz = readUint32Le(wavBytes, chunkStart + 4).toInt()
                bitsPerSample = readUint16Le(wavBytes, chunkStart + 14)
            }
            matchesAscii(wavBytes, offset, "data") -> {
                dataStart = chunkStart
                dataLength = chunkSize
            }
        }

        val paddedEnd = chunkEnd + (chunkSize and 1)
        if (paddedEnd <= offset) return null
        offset = paddedEnd
    }

    if (audioFormat != WAV_FORMAT_PCM) return null
    if (channelCount !in 1..2) return null
    if (sampleRateHz !in WAV_MIN_SAMPLE_RATE_HZ..WAV_MAX_SAMPLE_RATE_HZ) return null
    if (bitsPerSample != 16) return null
    if (dataStart < 0 || dataLength <= 0) return null

    val bytesPerFrame = channelCount * (bitsPerSample / 8)
    val alignedBytes = (dataLength / bytesPerFrame) * bytesPerFrame
    if (alignedBytes <= 0 || dataStart + alignedBytes > wavBytes.size) return null

    return ParsedWavPcm(
        sampleRateHz = sampleRateHz,
        channelCount = channelCount,
        bitsPerSample = bitsPerSample,
        pcmBytes = wavBytes.copyOfRange(dataStart, dataStart + alignedBytes),
    )
}

private const val WAV_MIN_HEADER_BYTES = 44
private const val WAV_FORMAT_PCM = 1
private const val WAV_MIN_SAMPLE_RATE_HZ = 8_000
private const val WAV_MAX_SAMPLE_RATE_HZ = 96_000

private fun matchesAscii(
    bytes: ByteArray,
    offset: Int,
    tag: String,
): Boolean {
    if (offset < 0 || offset + tag.length > bytes.size) return false
    for (i in tag.indices) {
        if ((bytes[offset + i].toInt() and 0xFF) != tag[i].code) return false
    }
    return true
}

private fun readUint16Le(
    bytes: ByteArray,
    offset: Int,
): Int = (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

private fun readUint32Le(
    bytes: ByteArray,
    offset: Int,
): Long =
    (bytes[offset].toLong() and 0xFFL) or
        ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
        ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
        ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

internal object AndroidSoundCueResources {
    val BGM_LOOP_RAW_RES_ID: Int = R.raw.ww_upbeat_bgm_loop

    fun rawResId(cue: SoundCue): Int =
        when (cue) {
            SoundCue.TAP -> R.raw.ww_tap
            SoundCue.CORRECT_STEP_1 -> R.raw.ww_correct_1
            SoundCue.CORRECT_STEP_2 -> R.raw.ww_correct_2
            SoundCue.CORRECT_STEP_3 -> R.raw.ww_correct_3
            SoundCue.WRONG_SOFT -> R.raw.ww_wrong_soft
            SoundCue.CARD_SAVED -> R.raw.ww_card_saved
            SoundCue.ONBOARDING_WELCOME -> R.raw.ww_onboarding_welcome
            SoundCue.LESSON_FANFARE -> R.raw.ww_lesson_fanfare
        }
}

internal interface AndroidAudioBackend {
    fun setOnSoundLoadCompleteListener(listener: (soundId: Int, status: Int) -> Unit)

    fun loadSound(rawResId: Int): Int

    fun playLoadedSound(
        soundId: Int,
        volume: Float,
    )

    fun startLoopingBgm(
        rawResId: Int,
        volume: Float,
    ): Boolean

    fun setBgmVolume(volume: Float)

    fun pauseBgm()

    fun resumeBgm()

    fun stopBgm()

    fun release()
}

private class AndroidPlatformAudioBackend(
    private val context: Context,
) : AndroidAudioBackend {
    private val lock = Any()
    private var soundPool: SoundPool? = null
    private var bgmTrack: AudioTrack? = null
    private var released: Boolean = false

    @Volatile
    private var onSoundLoadComplete: ((soundId: Int, status: Int) -> Unit)? = null

    override fun setOnSoundLoadCompleteListener(listener: (soundId: Int, status: Int) -> Unit) {
        onSoundLoadComplete = listener
    }

    private fun ensureSoundPoolLocked(): SoundPool? {
        if (released) return null
        soundPool?.let { return it }
        val attrs =
            AudioAttributes
                .Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        val created =
            runCatching {
                SoundPool
                    .Builder()
                    .setMaxStreams(MAX_SFX_STREAMS)
                    .setAudioAttributes(attrs)
                    .build()
                    .also { pool ->
                        pool.setOnLoadCompleteListener { _, sampleId, status ->
                            onSoundLoadComplete?.invoke(sampleId, status)
                        }
                    }
            }.getOrNull()
        soundPool = created
        return created
    }

    override fun loadSound(rawResId: Int): Int =
        synchronized(lock) {
            val pool = ensureSoundPoolLocked() ?: return@synchronized INVALID_SOUND_ID
            runCatching { pool.load(context, rawResId, 1) }.getOrDefault(INVALID_SOUND_ID)
        }

    override fun playLoadedSound(
        soundId: Int,
        volume: Float,
    ) {
        if (soundId <= 0) return
        val clamped = volume.coerceIn(0f, 1f)
        synchronized(lock) {
            val pool = soundPool ?: return
            runCatching { pool.play(soundId, clamped, clamped, 1, 0, 1f) }
        }
    }

    override fun startLoopingBgm(
        rawResId: Int,
        volume: Float,
    ): Boolean {
        val clamped = volume.coerceIn(0f, 1f)
        return synchronized(lock) {
            if (released) return@synchronized false
            val existing = bgmTrack
            if (existing != null) {
                runCatching {
                    existing.setVolume(clamped)
                    if (existing.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        existing.play()
                    }
                    existing.playState == AudioTrack.PLAYSTATE_PLAYING
                }.getOrDefault(false)
            } else {
                val created = createStaticLoopingAudioTrack(rawResId = rawResId, volume = clamped)
                bgmTrack = created
                created != null
            }
        }
    }

    private fun createStaticLoopingAudioTrack(
        rawResId: Int,
        volume: Float,
    ): AudioTrack? =
        runCatching {
            val wavBytes =
                context.resources.openRawResource(rawResId).use { input ->
                    input.readBytes()
                }
            val parsed = parseWavPcm(wavBytes) ?: return null
            val channelMask =
                if (parsed.channelCount == 1) {
                    AudioFormat.CHANNEL_OUT_MONO
                } else {
                    AudioFormat.CHANNEL_OUT_STEREO
                }
            val attrs =
                AudioAttributes
                    .Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            val format =
                AudioFormat
                    .Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(parsed.sampleRateHz)
                    .setChannelMask(channelMask)
                    .build()
            val track =
                AudioTrack
                    .Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(parsed.pcmBytes.size)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
            try {
                if (track.state != AudioTrack.STATE_INITIALIZED) {
                    track.release()
                    return null
                }
                var writtenTotal = 0
                while (writtenTotal < parsed.pcmBytes.size) {
                    val written = track.write(parsed.pcmBytes, writtenTotal, parsed.pcmBytes.size - writtenTotal)
                    if (written <= 0) break
                    writtenTotal += written
                }
                if (writtenTotal != parsed.pcmBytes.size) {
                    track.release()
                    return null
                }
                val loopStatus = track.setLoopPoints(0, parsed.totalFrames, -1)
                if (loopStatus != AudioTrack.SUCCESS) {
                    track.release()
                    return null
                }
                track.setVolume(volume)
                track.play()
                track
            } catch (err: Throwable) {
                runCatching { track.release() }
                throw err
            }
        }.getOrNull()

    override fun setBgmVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        synchronized(lock) {
            runCatching { bgmTrack?.setVolume(clamped) }
        }
    }

    override fun pauseBgm() {
        synchronized(lock) {
            runCatching {
                val track = bgmTrack
                if (track != null && track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                }
            }
        }
    }

    override fun resumeBgm() {
        synchronized(lock) {
            if (released) return
            runCatching {
                val track = bgmTrack
                if (track != null && track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    track.play()
                }
            }
        }
    }

    override fun stopBgm() {
        synchronized(lock) {
            val track = bgmTrack
            bgmTrack = null
            if (track != null) {
                runCatching {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause()
                    }
                    track.stop()
                }
                runCatching { track.release() }
            }
        }
    }

    override fun release() {
        synchronized(lock) {
            released = true
            stopBgm()
            val pool = soundPool
            soundPool = null
            if (pool != null) {
                runCatching { pool.release() }
            }
        }
    }

    companion object {
        private const val MAX_SFX_STREAMS = 4
        private const val INVALID_SOUND_ID = 0
    }
}

/**
 * Native Android [SoundEffectsPort] backed by low-latency `SoundPool` for 8 musical SFX cues
 * and hardware gapless static [AudioTrack] (`MODE_STATIC`) for optional background music with
 * continuous soft 20% TTS ducking (ADR-0010, ADR-0011).
 *
 * Guards `soundIdByCue`, `loadedSoundIds`, and `pendingPlayVolumes` under a single [stateLock]
 * shared between [playEffect] and the `SoundPool.OnLoadCompleteListener` callback so fast cold
 * loads never drop the first cue and failed loads are never permanently cached.
 */
class AndroidSoundEffectsAdapter internal constructor(
    private val backend: AndroidAudioBackend,
) : SoundEffectsPort {
    constructor(context: Context) : this(AndroidPlatformAudioBackend(context.applicationContext))

    private val stateLock = Any()
    private val soundIdByCue = HashMap<SoundCue, Int>(SoundCue.entries.size)
    private val loadedSoundIds = HashSet<Int>(SoundCue.entries.size)
    private val pendingPlayVolumes = HashMap<Int, Float>(SoundCue.entries.size)
    private val syncFailedSoundIds = HashSet<Int>()
    private var bgmRequested: Boolean = false
    private var bgmDucked: Boolean = false
    private var bgmStarted: Boolean = false
    private var stopped: Boolean = false

    init {
        backend.setOnSoundLoadCompleteListener(::handleSoundLoadComplete)
    }

    override fun playEffect(cue: SoundCue) {
        val immediateSoundId: Int? =
            synchronized(stateLock) {
                if (stopped) return
                val cachedId = soundIdByCue[cue]
                if (cachedId != null && cachedId > 0) {
                    if (cachedId in loadedSoundIds) {
                        cachedId
                    } else {
                        pendingPlayVolumes[cachedId] = DEFAULT_SFX_VOLUME
                        null
                    }
                } else {
                    val loadedId = backend.loadSound(AndroidSoundCueResources.rawResId(cue))
                    if (loadedId <= 0) {
                        // Do not cache soundId == 0 so subsequent calls can retry loading.
                        return
                    }
                    if (syncFailedSoundIds.remove(loadedId)) {
                        // Load failed synchronously during loadSound(); allow future retries.
                        return
                    }
                    soundIdByCue[cue] = loadedId
                    if (loadedId in loadedSoundIds) {
                        // Handles synchronous onLoadComplete firing during loadSound().
                        pendingPlayVolumes.remove(loadedId)
                        loadedId
                    } else {
                        pendingPlayVolumes[loadedId] = DEFAULT_SFX_VOLUME
                        null
                    }
                }
            }
        if (immediateSoundId != null) {
            backend.playLoadedSound(soundId = immediateSoundId, volume = DEFAULT_SFX_VOLUME)
        }
    }

    private fun handleSoundLoadComplete(
        soundId: Int,
        status: Int,
    ) {
        val queuedVolume: Float? =
            synchronized(stateLock) {
                if (stopped || soundId <= 0) return
                if (status == 0) {
                    syncFailedSoundIds.remove(soundId)
                    loadedSoundIds.add(soundId)
                    pendingPlayVolumes.remove(soundId)
                } else {
                    loadedSoundIds.remove(soundId)
                    pendingPlayVolumes.remove(soundId)
                    val removed = soundIdByCue.entries.removeAll { it.value == soundId }
                    if (!removed) {
                        syncFailedSoundIds.add(soundId)
                    }
                    null
                }
            }
        if (queuedVolume != null) {
            backend.playLoadedSound(soundId = soundId, volume = queuedVolume)
        }
    }

    override fun setBackgroundMusicPlaying(playing: Boolean) {
        synchronized(stateLock) {
            if (stopped) return
            bgmRequested = playing
            val targetVolume = if (bgmDucked) DUCKED_BGM_VOLUME else DEFAULT_BGM_VOLUME
            if (playing) {
                if (!bgmStarted) {
                    bgmStarted =
                        backend.startLoopingBgm(
                            rawResId = AndroidSoundCueResources.BGM_LOOP_RAW_RES_ID,
                            volume = targetVolume,
                        )
                } else {
                    backend.setBgmVolume(targetVolume)
                    backend.resumeBgm()
                }
            } else if (bgmStarted) {
                backend.pauseBgm()
            }
        }
    }

    override fun duckBackgroundMusic(ducked: Boolean) {
        synchronized(stateLock) {
            if (stopped) return
            bgmDucked = ducked
            val targetVolume = if (ducked) DUCKED_BGM_VOLUME else DEFAULT_BGM_VOLUME
            if (bgmStarted) {
                // Soft 20% TTS ducking keeps BGM rolling seamlessly without pausing playback.
                backend.setBgmVolume(targetVolume)
                if (bgmRequested) {
                    backend.resumeBgm()
                }
            } else if (bgmRequested) {
                bgmStarted =
                    backend.startLoopingBgm(
                        rawResId = AndroidSoundCueResources.BGM_LOOP_RAW_RES_ID,
                        volume = targetVolume,
                    )
            }
        }
    }

    override fun stopAll() {
        synchronized(stateLock) {
            if (stopped) return
            stopped = true
            bgmRequested = false
            bgmDucked = false
            bgmStarted = false
            soundIdByCue.clear()
            loadedSoundIds.clear()
            pendingPlayVolumes.clear()
            syncFailedSoundIds.clear()
            backend.release()
        }
    }

    companion object {
        const val DEFAULT_SFX_VOLUME: Float = 0.88f
        const val DEFAULT_BGM_VOLUME: Float = 0.25f
        const val DUCKED_BGM_VOLUME: Float = 0.05f
    }
}
