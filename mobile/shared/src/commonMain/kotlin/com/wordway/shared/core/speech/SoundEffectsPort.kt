package com.wordway.shared.core.speech

import com.wordway.shared.core.ask.SessionLock

/**
 * Canonical musical cues for tactile learning feedback and celebrations (ADR-0010).
 */
enum class SoundCue {
    TAP,
    CORRECT_STEP_1,
    CORRECT_STEP_2,
    CORRECT_STEP_3,
    WRONG_SOFT,
    CARD_SAVED,
    LESSON_FANFARE,
    ONBOARDING_WELCOME,
}

/**
 * Narrow OS audio port implemented by Android `SoundPool`/`MediaPlayer` and iOS
 * `AVAudioPlayer`/`AVAudioEngine` (ADR-0008, ADR-0010).
 */
interface SoundEffectsPort {
    fun playEffect(cue: SoundCue)

    fun setBackgroundMusicPlaying(playing: Boolean)

    fun duckBackgroundMusic(ducked: Boolean)

    fun stopAll()
}

object NoOpSoundEffectsPort : SoundEffectsPort {
    override fun playEffect(cue: SoundCue) = Unit

    override fun setBackgroundMusicPlaying(playing: Boolean) = Unit

    override fun duckBackgroundMusic(ducked: Boolean) = Unit

    override fun stopAll() = Unit
}

/**
 * Coordinates learner sound/BGM preferences with automatic background-music ducking and pausing
 * whenever TTS pronunciation or Microphone speech capture is active.
 */
internal class AudioFeedbackCoordinator(
    private val port: SoundEffectsPort,
    private val isSoundEffectsEnabled: () -> Boolean,
    private val isBackgroundMusicEnabled: () -> Boolean,
) {
    private val lock = SessionLock()
    private var bgmWanted: Boolean = false
    private var ttsSpeaking: Boolean = false
    private var manualMicActive: Boolean = false
    private var asrMicActive: Boolean = false
    private var portBgmPlaying: Boolean = false
    private var portBgmDucked: Boolean = false

    fun playEffect(cue: SoundCue) {
        if (!isSoundEffectsEnabled()) return
        port.playEffect(cue)
    }

    fun playCorrectStreak(consecutiveCorrect: Int) {
        val cue =
            when {
                consecutiveCorrect <= 1 -> SoundCue.CORRECT_STEP_1
                consecutiveCorrect == 2 -> SoundCue.CORRECT_STEP_2
                else -> SoundCue.CORRECT_STEP_3
            }
        playEffect(cue)
    }

    fun setBackgroundMusicWanted(wanted: Boolean) {
        val enabled = isBackgroundMusicEnabled()
        val transition =
            lock.withLock {
                bgmWanted = wanted
                computeTransitionLocked(bgmEnabled = enabled)
            }
        applyTransition(transition)
    }

    fun setTtsSpeaking(speaking: Boolean) {
        val enabled = isBackgroundMusicEnabled()
        val transition =
            lock.withLock {
                ttsSpeaking = speaking
                computeTransitionLocked(bgmEnabled = enabled)
            }
        applyTransition(transition)
    }

    fun setMicrophoneActive(active: Boolean) {
        val enabled = isBackgroundMusicEnabled()
        val transition =
            lock.withLock {
                manualMicActive = active
                computeTransitionLocked(bgmEnabled = enabled)
            }
        applyTransition(transition)
    }

    fun setAsrListeningActive(active: Boolean) {
        val enabled = isBackgroundMusicEnabled()
        val transition =
            lock.withLock {
                asrMicActive = active
                computeTransitionLocked(bgmEnabled = enabled)
            }
        applyTransition(transition)
    }

    fun onPreferencesChanged(
        @Suppress("UNUSED_PARAMETER") soundEffectsEnabled: Boolean,
        backgroundMusicEnabled: Boolean,
    ) {
        val transition =
            lock.withLock {
                computeTransitionLocked(bgmEnabled = backgroundMusicEnabled)
            }
        applyTransition(transition)
    }

    fun stopAll() {
        lock.withLock {
            bgmWanted = false
            ttsSpeaking = false
            manualMicActive = false
            asrMicActive = false
            portBgmPlaying = false
            portBgmDucked = false
        }
        port.stopAll()
    }

    private fun computeTransitionLocked(bgmEnabled: Boolean): BgmTransition {
        val isInterrupted = ttsSpeaking || manualMicActive || asrMicActive
        val shouldPlay = bgmWanted && bgmEnabled && !isInterrupted
        val shouldDuck = bgmWanted && bgmEnabled && isInterrupted

        val playingChanged = shouldPlay != portBgmPlaying
        val duckChanged = shouldDuck != portBgmDucked
        portBgmPlaying = shouldPlay
        portBgmDucked = shouldDuck

        return BgmTransition(
            shouldPlay = if (playingChanged) shouldPlay else null,
            shouldDuck = if (duckChanged) shouldDuck else null,
            duckBeforePlayChange = shouldDuck || shouldPlay,
        )
    }

    private fun applyTransition(transition: BgmTransition) {
        if (transition.duckBeforePlayChange) {
            transition.shouldDuck?.let(port::duckBackgroundMusic)
            transition.shouldPlay?.let(port::setBackgroundMusicPlaying)
        } else {
            transition.shouldPlay?.let(port::setBackgroundMusicPlaying)
            transition.shouldDuck?.let(port::duckBackgroundMusic)
        }
    }

    private data class BgmTransition(
        val shouldPlay: Boolean?,
        val shouldDuck: Boolean?,
        val duckBeforePlayChange: Boolean,
    )
}
