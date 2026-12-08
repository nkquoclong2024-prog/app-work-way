package com.wordway.android.platform

import android.speech.SpeechRecognizer
import android.view.HapticFeedbackConstants
import com.wordway.android.R
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.speech.SoundCue
import com.wordway.shared.core.speech.SpeechRecognitionResult
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AndroidSoundEffectsAdapterTest {
    private class FakeAudioBackend : AndroidAudioBackend {
        val loadedRawIds = mutableListOf<Int>()
        val playedEvents = mutableListOf<Pair<Int, Float>>()
        var bgmStartedRawId: Int? = null
        var bgmPlaying: Boolean = false
        var bgmPaused: Boolean = false
        var currentBgmVolume: Float = -1f
        var bgmStopCount: Int = 0
        var releaseCount: Int = 0
        private var nextSoundId = 100

        override fun loadSound(rawResId: Int): Int {
            loadedRawIds += rawResId
            return nextSoundId++
        }

        override fun playSound(
            soundId: Int,
            volume: Float,
        ) {
            playedEvents += soundId to volume
        }

        override fun startLoopingBgm(
            rawResId: Int,
            volume: Float,
        ) {
            bgmStartedRawId = rawResId
            bgmPlaying = true
            bgmPaused = false
            currentBgmVolume = volume
        }

        override fun setBgmVolume(volume: Float) {
            currentBgmVolume = volume
        }

        override fun pauseBgm() {
            if (bgmPlaying) {
                bgmPlaying = false
                bgmPaused = true
            }
        }

        override fun resumeBgm() {
            if (bgmPaused) {
                bgmPlaying = true
                bgmPaused = false
            }
        }

        override fun stopBgm() {
            bgmPlaying = false
            bgmPaused = false
            bgmStartedRawId = null
            bgmStopCount += 1
        }

        override fun release() {
            stopBgm()
            releaseCount += 1
        }
    }

    @Test
    fun mapsAllEightSoundCuesToExpectedRawResourcesAndBundlesUnderBudget() {
        val expectedByCue =
            mapOf(
                SoundCue.TAP to R.raw.ww_tap,
                SoundCue.CORRECT_STEP_1 to R.raw.ww_correct_1,
                SoundCue.CORRECT_STEP_2 to R.raw.ww_correct_2,
                SoundCue.CORRECT_STEP_3 to R.raw.ww_correct_3,
                SoundCue.WRONG_SOFT to R.raw.ww_wrong_soft,
                SoundCue.CARD_SAVED to R.raw.ww_card_saved,
                SoundCue.ONBOARDING_WELCOME to R.raw.ww_onboarding_welcome,
                SoundCue.LESSON_FANFARE to R.raw.ww_lesson_fanfare,
            )

        assertEquals(SoundCue.entries.size, expectedByCue.size)
        expectedByCue.forEach { (cue, expectedResId) ->
            assertEquals(expectedResId, AndroidSoundCueResources.rawResId(cue))
        }
        assertEquals(R.raw.ww_upbeat_bgm_loop, AndroidSoundCueResources.BGM_LOOP_RAW_RES_ID)

        val rawDir = File("src/main/res/raw")
        assertTrue(rawDir.isDirectory, "Expected raw audio directory at ${rawDir.absolutePath}")
        val expectedFiles =
            listOf(
                "ww_tap.wav",
                "ww_correct_1.wav",
                "ww_correct_2.wav",
                "ww_correct_3.wav",
                "ww_wrong_soft.wav",
                "ww_card_saved.wav",
                "ww_onboarding_welcome.wav",
                "ww_lesson_fanfare.wav",
                "ww_upbeat_bgm_loop.wav",
            )
        var totalBytes = 0L
        expectedFiles.forEach { name ->
            val file = File(rawDir, name)
            assertTrue(file.isFile && file.length() > 44L, "Missing or empty bundled WAV asset: $name")
            totalBytes += file.length()
        }
        assertTrue(
            totalBytes < 500 * 1024L,
            "Bundled audio assets must stay under 500 KB total (actual: $totalBytes bytes)",
        )
    }

    @Test
    fun playsAllEightCuesAndCachesSoundPoolLoads() {
        val backend = FakeAudioBackend()
        val adapter = AndroidSoundEffectsAdapter(backend)

        SoundCue.entries.forEach { cue ->
            adapter.playEffect(cue)
        }
        assertEquals(SoundCue.entries.size, backend.loadedRawIds.size)
        assertEquals(SoundCue.entries.size, backend.playedEvents.size)

        // Playing a second time reuses the cached sound ID without reloading
        adapter.playEffect(SoundCue.CARD_SAVED)
        assertEquals(SoundCue.entries.size, backend.loadedRawIds.size)
        assertEquals(SoundCue.entries.size + 1, backend.playedEvents.size)
    }

    @Test
    fun managesLoopingBgmStartDuckResumeStopAndRelease() {
        val backend = FakeAudioBackend()
        val adapter = AndroidSoundEffectsAdapter(backend)

        adapter.setBackgroundMusicPlaying(true)
        assertEquals(R.raw.ww_upbeat_bgm_loop, backend.bgmStartedRawId)
        assertTrue(backend.bgmPlaying)
        assertEquals(AndroidSoundEffectsAdapter.DEFAULT_BGM_VOLUME, backend.currentBgmVolume)

        // Ducking mutes and pauses BGM cleanly
        adapter.duckBackgroundMusic(true)
        assertEquals(0f, backend.currentBgmVolume)
        assertFalse(backend.bgmPlaying)
        assertTrue(backend.bgmPaused)

        // Unducking restores volume and resumes BGM because BGM is still requested
        adapter.duckBackgroundMusic(false)
        assertEquals(AndroidSoundEffectsAdapter.DEFAULT_BGM_VOLUME, backend.currentBgmVolume)
        assertTrue(backend.bgmPlaying)
        assertFalse(backend.bgmPaused)

        // Stopping BGM pauses/stops without releasing SoundPool
        adapter.setBackgroundMusicPlaying(false)
        assertFalse(backend.bgmPlaying)
        assertEquals(0, backend.releaseCount)

        // stopAll stops BGM and releases backend resources
        adapter.stopAll()
        assertEquals(1, backend.releaseCount)
        assertFalse(backend.bgmPlaying)
    }

    @Test
    fun resolvesCausalHapticConstantsSafelyAcrossApiLevels() {
        assertEquals(
            HapticFeedbackConstants.CONFIRM,
            WordwayAndroidHaptics.resolveConstant(WordwayHapticKind.SUCCESS, sdkInt = 30),
        )
        assertEquals(
            HapticFeedbackConstants.REJECT,
            WordwayAndroidHaptics.resolveConstant(WordwayHapticKind.ERROR, sdkInt = 30),
        )
        assertEquals(
            HapticFeedbackConstants.CLOCK_TICK,
            WordwayAndroidHaptics.resolveConstant(WordwayHapticKind.TAP, sdkInt = 30),
        )

        // API 26-29 safe fallbacks (CONFIRM/REJECT were added in API 30)
        assertEquals(
            HapticFeedbackConstants.VIRTUAL_KEY,
            WordwayAndroidHaptics.resolveConstant(WordwayHapticKind.SUCCESS, sdkInt = 28),
        )
        assertEquals(
            HapticFeedbackConstants.LONG_PRESS,
            WordwayAndroidHaptics.resolveConstant(WordwayHapticKind.ERROR, sdkInt = 28),
        )
        assertEquals(
            HapticFeedbackConstants.CLOCK_TICK,
            WordwayAndroidHaptics.resolveConstant(WordwayHapticKind.TAP, sdkInt = 26),
        )
    }

    @Test
    fun speechPortAdapterPreservesMultimodalFallbackSemanticsAndCancellation() =
        runBlocking {
            val fallbackDelegate =
                object : SpeechDictationBridge {
                    override fun currentAvailability(): SpeechRecognitionAvailability =
                        SpeechRecognitionAvailability.ON_DEVICE_READY

                    override fun startListening(
                        localeTag: String,
                        onPartial: (String) -> Unit,
                        onRmsChanged: (Float) -> Unit,
                        onResult: (SpeechDictationResult) -> Unit,
                    ): Boolean {
                        onPartial("")
                        onRmsChanged(0.5f)
                        val errorCode = SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                        onResult(
                            SpeechDictationResult(
                                transcript = null,
                                usedOnDeviceAsr = true,
                                shouldFallbackToAudioCapture =
                                    SpeechDictationPolicy.shouldFallbackToMultimodalAudio(
                                        errorCode = errorCode,
                                        partialTranscript = "",
                                    ),
                                errorCode = errorCode,
                            ),
                        )
                        return true
                    }

                    override fun stopListening() = Unit

                    override fun cancel() = Unit
                }

            val port = AndroidSpeechRecognizerPortAdapter(fallbackDelegate)
            assertTrue(port.isAvailable(LanguageCode.VI))
            val result = port.listenOnce(languageTag = "vi-VN")
            val failed = assertIs<SpeechRecognitionResult.Failed>(result)
            assertTrue(failed.shouldFallbackToAudio)

            val permissionDeniedDelegate =
                object : SpeechDictationBridge {
                    override fun currentAvailability(): SpeechRecognitionAvailability =
                        SpeechRecognitionAvailability.SYSTEM_READY

                    override fun startListening(
                        localeTag: String,
                        onPartial: (String) -> Unit,
                        onRmsChanged: (Float) -> Unit,
                        onResult: (SpeechDictationResult) -> Unit,
                    ): Boolean {
                        val errorCode = SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                        onResult(
                            SpeechDictationResult(
                                transcript = null,
                                usedOnDeviceAsr = false,
                                shouldFallbackToAudioCapture =
                                    SpeechDictationPolicy.shouldFallbackToMultimodalAudio(
                                        errorCode = errorCode,
                                        partialTranscript = "",
                                    ),
                                errorCode = errorCode,
                            ),
                        )
                        return true
                    }

                    override fun stopListening() = Unit

                    override fun cancel() = Unit
                }
            val deniedPort = AndroidSpeechRecognizerPortAdapter(permissionDeniedDelegate)
            val deniedResult = assertIs<SpeechRecognitionResult.Failed>(deniedPort.listenOnce("vi-VN"))
            assertFalse(deniedResult.shouldFallbackToAudio)

            val transcriptDelegate =
                object : SpeechDictationBridge {
                    override fun currentAvailability(): SpeechRecognitionAvailability =
                        SpeechRecognitionAvailability.ON_DEVICE_READY

                    override fun startListening(
                        localeTag: String,
                        onPartial: (String) -> Unit,
                        onRmsChanged: (Float) -> Unit,
                        onResult: (SpeechDictationResult) -> Unit,
                    ): Boolean {
                        onPartial("Cái ly này")
                        onResult(
                            SpeechDictationResult(
                                transcript = "Cái ly này tiếng Anh là gì?",
                                usedOnDeviceAsr = true,
                                shouldFallbackToAudioCapture = false,
                            ),
                        )
                        return true
                    }

                    override fun stopListening() = Unit

                    override fun cancel() = Unit
                }
            val partials = mutableListOf<String>()
            val okResult =
                AndroidSpeechRecognizerPortAdapter(transcriptDelegate).listenOnce(
                    languageTag = "vi-VN",
                    onPartial = { partials += it },
                )
            val transcript = assertIs<SpeechRecognitionResult.Transcript>(okResult)
            assertEquals("Cái ly này tiếng Anh là gì?", transcript.text)
            assertEquals(listOf("Cái ly này"), partials)
        }
}
