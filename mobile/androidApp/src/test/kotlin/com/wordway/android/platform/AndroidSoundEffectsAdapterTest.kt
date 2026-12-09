package com.wordway.android.platform

import android.media.AudioTrack
import android.speech.SpeechRecognizer
import android.view.HapticFeedbackConstants
import com.wordway.android.R
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.speech.SoundCue
import com.wordway.shared.core.speech.SpeechRecognitionResult
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AndroidSoundEffectsAdapterTest {
    private class FakeAudioBackend(
        private val autoCompleteSynchronously: Boolean = true,
    ) : AndroidAudioBackend {
        val loadedRawIds = CopyOnWriteArrayList<Int>()
        val playedEvents = CopyOnWriteArrayList<Pair<Int, Float>>()
        var bgmStartedRawId: Int? = null
        var bgmPlaying: Boolean = false
        var bgmPaused: Boolean = false
        var currentBgmVolume: Float = -1f
        var bgmStartAttempts: Int = 0
        var bgmStopCount: Int = 0
        var releaseCount: Int = 0
        var onLoadHandler: ((rawResId: Int, assignedId: Int, listener: ((Int, Int) -> Unit)?) -> Int)? = null
        var onStartBgmHandler: ((rawResId: Int, volume: Float) -> Boolean)? = null
        var onResumeBgmHandler: (() -> Boolean)? = null
        private var loadCompleteListener: ((Int, Int) -> Unit)? = null
        private var nextSoundId = 100

        override fun setOnSoundLoadCompleteListener(listener: (soundId: Int, status: Int) -> Unit) {
            loadCompleteListener = listener
        }

        fun emitLoadComplete(
            soundId: Int,
            status: Int = 0,
        ) {
            loadCompleteListener?.invoke(soundId, status)
        }

        override fun loadSound(rawResId: Int): Int {
            loadedRawIds += rawResId
            val candidateId = nextSoundId++
            val custom = onLoadHandler
            if (custom != null) {
                return custom(rawResId, candidateId, loadCompleteListener)
            }
            if (autoCompleteSynchronously) {
                loadCompleteListener?.invoke(candidateId, 0)
            }
            return candidateId
        }

        override fun playLoadedSound(
            soundId: Int,
            volume: Float,
        ) {
            playedEvents += soundId to volume
        }

        override fun startLoopingBgm(
            rawResId: Int,
            volume: Float,
        ): Boolean {
            bgmStartAttempts += 1
            val custom = onStartBgmHandler
            if (custom != null && !custom(rawResId, volume)) {
                return false
            }
            bgmStartedRawId = rawResId
            bgmPlaying = true
            bgmPaused = false
            currentBgmVolume = volume
            return true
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

        override fun resumeBgm(): Boolean {
            val custom = onResumeBgmHandler
            if (custom != null && !custom()) {
                return false
            }
            if (bgmPaused) {
                bgmPlaying = true
                bgmPaused = false
                return true
            }
            return bgmPlaying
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
    fun retriesFailedLoadsAndNeverDropsColdLoadWelcomeCueOnFastOrSyncCallback() {
        // 1. Failed load returning 0 is never cached, then status != 0 evicts cache so retry succeeds
        val retryBackend = FakeAudioBackend(autoCompleteSynchronously = false)
        var attempt = 0
        retryBackend.onLoadHandler = { _, assignedId, _ ->
            attempt += 1
            if (attempt == 1) 0 else assignedId
        }
        val retryAdapter = AndroidSoundEffectsAdapter(retryBackend)

        // Attempt 1: loadSound returns 0 -> must not cache or play
        retryAdapter.playEffect(SoundCue.ONBOARDING_WELCOME)
        assertEquals(1, retryBackend.loadedRawIds.size)
        assertTrue(retryBackend.playedEvents.isEmpty())

        // Attempt 2: loadSound returns soundId 101, then onLoadComplete fails with status != 0 -> evicted
        retryAdapter.playEffect(SoundCue.ONBOARDING_WELCOME)
        assertEquals(2, retryBackend.loadedRawIds.size)
        retryBackend.emitLoadComplete(soundId = 101, status = -1)
        assertTrue(retryBackend.playedEvents.isEmpty())

        // Attempt 3: retries loadSound -> returns 102, completes with status = 0 -> plays queued cue once!
        retryAdapter.playEffect(SoundCue.ONBOARDING_WELCOME)
        assertEquals(3, retryBackend.loadedRawIds.size)
        retryBackend.emitLoadComplete(soundId = 102, status = 0)
        assertEquals(
            listOf(102 to AndroidSoundEffectsAdapter.DEFAULT_SFX_VOLUME),
            retryBackend.playedEvents.toList(),
        )

        // 2. Synchronous onLoadComplete firing inside loadSound() still plays the cue immediately once
        val syncBackend = FakeAudioBackend(autoCompleteSynchronously = true)
        val syncAdapter = AndroidSoundEffectsAdapter(syncBackend)
        syncAdapter.playEffect(SoundCue.ONBOARDING_WELCOME)
        assertEquals(
            listOf(100 to AndroidSoundEffectsAdapter.DEFAULT_SFX_VOLUME),
            syncBackend.playedEvents.toList(),
        )

        // 3. Concurrent binder thread firing onLoadComplete during cold load never races past pendingPlayVolumes
        val raceBackend = FakeAudioBackend(autoCompleteSynchronously = false)
        val callbackDispatched = CountDownLatch(1)
        var callbackThread: Thread? = null
        raceBackend.onLoadHandler = { _, assignedId, listener ->
            callbackThread =
                Thread {
                    callbackDispatched.countDown()
                    listener?.invoke(assignedId, 0)
                }.apply { start() }
            assertTrue(callbackDispatched.await(2, TimeUnit.SECONDS))
            assignedId
        }
        val raceAdapter = AndroidSoundEffectsAdapter(raceBackend)
        raceAdapter.playEffect(SoundCue.ONBOARDING_WELCOME)
        callbackThread?.join(2_000L)
        assertEquals(
            listOf(100 to AndroidSoundEffectsAdapter.DEFAULT_SFX_VOLUME),
            raceBackend.playedEvents.toList(),
        )
    }

    @Test
    fun managesLoopingBgmStartSoftDuckResumeStopAndRelease() {
        val backend = FakeAudioBackend()
        val adapter = AndroidSoundEffectsAdapter(backend)

        assertTrue(adapter.setBackgroundMusicPlaying(true))
        assertEquals(R.raw.ww_upbeat_bgm_loop, backend.bgmStartedRawId)
        assertTrue(backend.bgmPlaying)
        val normalVolume = backend.currentBgmVolume
        assertEquals(0.45f, normalVolume, "Audible BGM gain must be 0.45f per ADR-0013")

        // Soft ~22% TTS ducking lowers volume without muting or pausing playback
        adapter.duckBackgroundMusic(true)
        val duckedVolume = backend.currentBgmVolume
        assertEquals(0.10f, duckedVolume, "Ducked BGM gain must be 0.10f per ADR-0013")
        val duckRatio = duckedVolume / normalVolume
        assertTrue(duckRatio in 0.18f..0.26f, "Soft ducking ratio must stay near 22% (actual: $duckRatio)")
        assertTrue(backend.bgmPlaying)
        assertFalse(backend.bgmPaused)

        // Unducking restores normal volume seamlessly
        adapter.duckBackgroundMusic(false)
        assertEquals(normalVolume, backend.currentBgmVolume)
        assertTrue(backend.bgmPlaying)
        assertFalse(backend.bgmPaused)

        // Pausing BGM (e.g. Mic ASR or backgrounding) pauses without releasing SoundPool, then resumes cleanly
        assertTrue(adapter.setBackgroundMusicPlaying(false))
        assertFalse(backend.bgmPlaying)
        assertTrue(backend.bgmPaused)
        assertEquals(0, backend.releaseCount)

        assertTrue(adapter.setBackgroundMusicPlaying(true))
        assertTrue(backend.bgmPlaying)
        assertFalse(backend.bgmPaused)
        assertEquals(normalVolume, backend.currentBgmVolume)

        // stopAll stops BGM and releases backend resources
        adapter.stopAll()
        assertEquals(1, backend.releaseCount)
        assertFalse(backend.bgmPlaying)
    }

    @Test
    fun retriesLoopingBgmCreationAfterInitialAudioTrackInitFailureAndStalledResume() {
        val backend = FakeAudioBackend()
        var shouldFail = true
        backend.onStartBgmHandler = { _, _ -> !shouldFail }
        val adapter = AndroidSoundEffectsAdapter(backend)

        // First attempt returns false (AudioTrack init failed): adapter must NOT wedge bgmStarted = true
        assertFalse(adapter.setBackgroundMusicPlaying(true))
        assertEquals(1, backend.bgmStartAttempts)
        assertFalse(backend.bgmPlaying)

        // Subsequent request after recovery retries creation cleanly and starts looping playback
        shouldFail = false
        assertTrue(adapter.setBackgroundMusicPlaying(true))
        assertEquals(2, backend.bgmStartAttempts)
        assertEquals(R.raw.ww_upbeat_bgm_loop, backend.bgmStartedRawId)
        assertTrue(backend.bgmPlaying)

        // If resumeBgm() stalls on OEM audio-focus loss, adapter recreates cleanly on next start
        assertTrue(adapter.setBackgroundMusicPlaying(false))
        backend.onResumeBgmHandler = { false }
        assertTrue(adapter.setBackgroundMusicPlaying(true))
        assertEquals(3, backend.bgmStartAttempts)
        assertTrue(backend.bgmPlaying)

        // Soft ducking applies cleanly once recovered
        val normalVolume = backend.currentBgmVolume
        adapter.duckBackgroundMusic(true)
        assertTrue(backend.currentBgmVolume > 0f && backend.currentBgmVolume < normalVolume)
        assertTrue(backend.bgmPlaying)
    }

    @Test
    fun staticAudioTrackLifecycleAcceptsStateNoStaticDataBeforeWriteAndVerifiesInitializedAfterWrite() {
        class FakeStaticTrack(
            initialState: Int = AudioTrack.STATE_NO_STATIC_DATA,
            override val bufferSizeInFrames: Int = 100_000,
            private val transitionToInitializedOnFullWrite: Boolean = true,
            private val loopStatus: Int = AudioTrack.SUCCESS,
            private val entersPlayingState: Boolean = true,
        ) : StaticAudioTrackHandle {
            override var state: Int = initialState
            override var playState: Int = AudioTrack.PLAYSTATE_STOPPED
            var totalWritten: Int = 0
            var loopRange: Triple<Int, Int, Int>? = null
            var appliedVolume: Float = -1f
            var released: Boolean = false

            override fun write(
                data: ByteArray,
                offset: Int,
                length: Int,
            ): Int {
                totalWritten += length
                if (transitionToInitializedOnFullWrite && totalWritten >= data.size) {
                    state = AudioTrack.STATE_INITIALIZED
                }
                return length
            }

            override fun setLoopPoints(
                startInFrames: Int,
                endInFrames: Int,
                loopCount: Int,
            ): Int {
                loopRange = Triple(startInFrames, endInFrames, loopCount)
                return loopStatus
            }

            override fun setVolume(gain: Float): Int {
                appliedVolume = gain
                return AudioTrack.SUCCESS
            }

            override fun play() {
                if (entersPlayingState) {
                    playState = AudioTrack.PLAYSTATE_PLAYING
                }
            }

            override fun pause() {
                playState = AudioTrack.PLAYSTATE_PAUSED
            }

            override fun stop() {
                playState = AudioTrack.PLAYSTATE_STOPPED
            }

            override fun release() {
                released = true
            }
        }

        val parsed =
            ParsedWavPcm(
                sampleRateHz = 11_025,
                channelCount = 1,
                bitsPerSample = 16,
                pcmBytes = ByteArray(302_400),
            ) // 151,200 frames

        // 1. Happy path: starts in STATE_NO_STATIC_DATA -> writes all bytes -> STATE_INITIALIZED -> clamps loop points
        val goodTrack = FakeStaticTrack(initialState = AudioTrack.STATE_NO_STATIC_DATA, bufferSizeInFrames = 140_000)
        assertTrue(initializeAndStartStaticLoopTrack(goodTrack, parsed, 0.45f))
        assertEquals(302_400, goodTrack.totalWritten)
        assertEquals(AudioTrack.STATE_INITIALIZED, goodTrack.state)
        assertEquals(Triple(0, 140_000, -1), goodTrack.loopRange)
        assertEquals(0.45f, goodTrack.appliedVolume)
        assertEquals(AudioTrack.PLAYSTATE_PLAYING, goodTrack.playState)
        assertFalse(goodTrack.released)

        // 2. Rejects STATE_UNINITIALIZED before write and releases track
        val uninitTrack = FakeStaticTrack(initialState = AudioTrack.STATE_UNINITIALIZED)
        assertFalse(initializeAndStartStaticLoopTrack(uninitTrack, parsed, 0.45f))
        assertEquals(0, uninitTrack.totalWritten)
        assertTrue(uninitTrack.released)

        // 3. Rejects track stuck in STATE_NO_STATIC_DATA after write and releases track
        val stuckTrack =
            FakeStaticTrack(
                initialState = AudioTrack.STATE_NO_STATIC_DATA,
                transitionToInitializedOnFullWrite = false,
            )
        assertFalse(initializeAndStartStaticLoopTrack(stuckTrack, parsed, 0.45f))
        assertTrue(stuckTrack.released)

        // 4. Rejects failed setLoopPoints or failed PLAYSTATE_PLAYING transition
        val badLoopTrack = FakeStaticTrack(loopStatus = AudioTrack.ERROR_BAD_VALUE)
        assertFalse(initializeAndStartStaticLoopTrack(badLoopTrack, parsed, 0.45f))
        assertTrue(badLoopTrack.released)

        val stalledPlayTrack = FakeStaticTrack(entersPlayingState = false)
        assertFalse(initializeAndStartStaticLoopTrack(stalledPlayTrack, parsed, 0.45f))
        assertTrue(stalledPlayTrack.released)
    }

    @Test
    fun parsesBundledUpbeatBgmLoopWavPcmAndRejectsMalformedHeaders() {
        val bgmFile = File("src/main/res/raw/ww_upbeat_bgm_loop.wav")
        assertTrue(bgmFile.isFile, "Expected bundled BGM WAV at ${bgmFile.absolutePath}")
        val parsed = parseWavPcm(bgmFile.readBytes())
        assertTrue(parsed != null, "Bundled ww_upbeat_bgm_loop.wav must parse cleanly")
        assertEquals(11_025, parsed.sampleRateHz)
        assertEquals(1, parsed.channelCount)
        assertEquals(16, parsed.bitsPerSample)
        assertEquals(151_200, parsed.totalFrames)
        assertEquals(302_400, parsed.pcmBytes.size)

        // Reject malformed/truncated/non-RIFF buffers cleanly without throwing
        assertEquals(null, parseWavPcm(ByteArray(0)))
        assertEquals(null, parseWavPcm("NOT_A_WAV_FILE_HEADER_12345678901234567890123456".toByteArray()))
        assertEquals(null, parseWavPcm(bgmFile.readBytes().copyOf(40)))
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
