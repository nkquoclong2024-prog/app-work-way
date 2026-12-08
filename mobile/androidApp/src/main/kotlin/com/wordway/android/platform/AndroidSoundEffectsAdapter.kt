package com.wordway.android.platform

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.SoundPool
import com.wordway.android.R
import com.wordway.shared.core.speech.SoundCue
import com.wordway.shared.core.speech.SoundEffectsPort
import java.util.concurrent.ConcurrentHashMap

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
    fun loadSound(rawResId: Int): Int

    fun playSound(
        soundId: Int,
        volume: Float,
    )

    fun startLoopingBgm(
        rawResId: Int,
        volume: Float,
    )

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
    private val loadedSoundIds = ConcurrentHashMap.newKeySet<Int>()
    private val pendingPlayVolumes = ConcurrentHashMap<Int, Float>()
    private var soundPool: SoundPool? = null
    private var bgmPlayer: MediaPlayer? = null
    private var released: Boolean = false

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
                        pool.setOnLoadCompleteListener { sp, sampleId, status ->
                            if (status == 0) {
                                loadedSoundIds.add(sampleId)
                                val queuedVolume = pendingPlayVolumes.remove(sampleId)
                                if (queuedVolume != null) {
                                    runCatching {
                                        sp.play(sampleId, queuedVolume, queuedVolume, 1, 0, 1f)
                                    }
                                }
                            } else {
                                pendingPlayVolumes.remove(sampleId)
                            }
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

    override fun playSound(
        soundId: Int,
        volume: Float,
    ) {
        if (soundId <= 0) return
        val clamped = volume.coerceIn(0f, 1f)
        synchronized(lock) {
            val pool = soundPool ?: return
            if (soundId in loadedSoundIds) {
                runCatching { pool.play(soundId, clamped, clamped, 1, 0, 1f) }
            } else {
                pendingPlayVolumes[soundId] = clamped
            }
        }
    }

    override fun startLoopingBgm(
        rawResId: Int,
        volume: Float,
    ) {
        val clamped = volume.coerceIn(0f, 1f)
        synchronized(lock) {
            if (released) return
            val existing = bgmPlayer
            if (existing != null) {
                runCatching {
                    existing.setVolume(clamped, clamped)
                    if (!existing.isPlaying) {
                        existing.start()
                    }
                }
                return
            }
            val created =
                runCatching {
                    MediaPlayer.create(context, rawResId)?.apply {
                        isLooping = true
                        setVolume(clamped, clamped)
                        start()
                    }
                }.getOrNull()
            bgmPlayer = created
        }
    }

    override fun setBgmVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        synchronized(lock) {
            runCatching { bgmPlayer?.setVolume(clamped, clamped) }
        }
    }

    override fun pauseBgm() {
        synchronized(lock) {
            runCatching {
                val player = bgmPlayer
                if (player != null && player.isPlaying) {
                    player.pause()
                }
            }
        }
    }

    override fun resumeBgm() {
        synchronized(lock) {
            if (released) return
            runCatching {
                val player = bgmPlayer
                if (player != null && !player.isPlaying) {
                    player.start()
                }
            }
        }
    }

    override fun stopBgm() {
        synchronized(lock) {
            val player = bgmPlayer
            bgmPlayer = null
            if (player != null) {
                runCatching {
                    if (player.isPlaying) {
                        player.stop()
                    }
                }
                runCatching { player.release() }
            }
        }
    }

    override fun release() {
        synchronized(lock) {
            released = true
            stopBgm()
            val pool = soundPool
            soundPool = null
            loadedSoundIds.clear()
            pendingPlayVolumes.clear()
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
 * and looping `MediaPlayer` for soft optional background music with automatic ducking (ADR-0010).
 */
class AndroidSoundEffectsAdapter internal constructor(
    private val backend: AndroidAudioBackend,
) : SoundEffectsPort {
    constructor(context: Context) : this(AndroidPlatformAudioBackend(context.applicationContext))

    private val lock = Any()
    private val soundIdByCue = HashMap<SoundCue, Int>(SoundCue.entries.size)
    private var bgmRequested: Boolean = false
    private var bgmDucked: Boolean = false
    private var bgmStarted: Boolean = false
    private var stopped: Boolean = false

    override fun playEffect(cue: SoundCue) {
        val soundId =
            synchronized(lock) {
                if (stopped) return
                soundIdByCue.getOrPut(cue) {
                    backend.loadSound(AndroidSoundCueResources.rawResId(cue))
                }
            }
        if (soundId > 0) {
            backend.playSound(soundId = soundId, volume = DEFAULT_SFX_VOLUME)
        }
    }

    override fun setBackgroundMusicPlaying(playing: Boolean) {
        synchronized(lock) {
            if (stopped) return
            bgmRequested = playing
            if (playing) {
                if (!bgmDucked) {
                    if (!bgmStarted) {
                        backend.startLoopingBgm(
                            rawResId = AndroidSoundCueResources.BGM_LOOP_RAW_RES_ID,
                            volume = DEFAULT_BGM_VOLUME,
                        )
                        bgmStarted = true
                    } else {
                        backend.setBgmVolume(DEFAULT_BGM_VOLUME)
                        backend.resumeBgm()
                    }
                } else {
                    backend.setBgmVolume(DUCKED_BGM_VOLUME)
                    backend.pauseBgm()
                }
            } else if (bgmStarted) {
                backend.pauseBgm()
            }
        }
    }

    override fun duckBackgroundMusic(ducked: Boolean) {
        synchronized(lock) {
            if (stopped) return
            bgmDucked = ducked
            if (ducked) {
                backend.setBgmVolume(DUCKED_BGM_VOLUME)
                if (bgmStarted) {
                    backend.pauseBgm()
                }
            } else {
                backend.setBgmVolume(DEFAULT_BGM_VOLUME)
                if (bgmRequested) {
                    if (!bgmStarted) {
                        backend.startLoopingBgm(
                            rawResId = AndroidSoundCueResources.BGM_LOOP_RAW_RES_ID,
                            volume = DEFAULT_BGM_VOLUME,
                        )
                        bgmStarted = true
                    } else {
                        backend.resumeBgm()
                    }
                }
            }
        }
    }

    override fun stopAll() {
        synchronized(lock) {
            if (stopped) return
            stopped = true
            bgmRequested = false
            bgmDucked = false
            bgmStarted = false
            soundIdByCue.clear()
            backend.release()
        }
    }

    companion object {
        const val DEFAULT_SFX_VOLUME: Float = 0.88f
        const val DEFAULT_BGM_VOLUME: Float = 0.24f
        const val DUCKED_BGM_VOLUME: Float = 0.0f
    }
}
