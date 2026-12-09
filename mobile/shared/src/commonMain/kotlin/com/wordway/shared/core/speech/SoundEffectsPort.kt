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
 * Coordinates learner sound/BGM preferences with soft BGM ducking during TTS playback,
 * full BGM pausing during Microphone ASR capture, and clean background/foreground restoration
 * without losing the active screen's BGM intent (ADR-0010, ADR-0011).
 */
internal class AudioFeedbackCoordinator(
    private val port: SoundEffectsPort,
    private val isSoundEffectsEnabled: () -> Boolean,
    private val isBackgroundMusicEnabled: () -> Boolean,
) {
    private val lock = SessionLock()
    private var bgmDesired: Boolean = false
    private var appInForeground: Boolean = true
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

    fun setBackgroundMusicWanted(wanted: Boolean) = updateBgmState { bgmDesired = wanted }

    fun setAppForeground(inForeground: Boolean) = updateBgmState { appInForeground = inForeground }

    fun setTtsSpeaking(speaking: Boolean) = updateBgmState { ttsSpeaking = speaking }

    fun setMicrophoneActive(active: Boolean) = updateBgmState { manualMicActive = active }

    fun setAsrListeningActive(active: Boolean) = updateBgmState { asrMicActive = active }

    fun onPreferencesChanged(backgroundMusicEnabled: Boolean) = updateBgmState(bgmEnabled = backgroundMusicEnabled)

    fun stopAll() {
        lock.withLock {
            bgmDesired = false
            appInForeground = true
            ttsSpeaking = false
            manualMicActive = false
            asrMicActive = false
            portBgmPlaying = false
            portBgmDucked = false
        }
        port.stopAll()
    }

    private fun updateBgmState(
        bgmEnabled: Boolean = isBackgroundMusicEnabled(),
        mutateLocked: () -> Unit = {},
    ) {
        val transition =
            lock.withLock {
                mutateLocked()
                computeTransitionLocked(bgmEnabled = bgmEnabled)
            }
        applyTransition(transition)
    }

    private fun computeTransitionLocked(bgmEnabled: Boolean): BgmTransition {
        val micActive = manualMicActive || asrMicActive
        val shouldPlay = bgmDesired && appInForeground && bgmEnabled && !micActive
        val shouldDuck = shouldPlay && ttsSpeaking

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
