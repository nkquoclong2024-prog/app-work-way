package com.wordway.android.ui

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.Level
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.ask.AskInputStyle
import com.wordway.shared.core.ask.AskPhase
import com.wordway.shared.core.ask.AskSessionState
import com.wordway.shared.core.ask.ThinkingStage
import com.wordway.shared.core.engine.Engine
import com.wordway.shared.core.engine.EngineAskRequest
import com.wordway.shared.core.engine.EngineAskResult
import com.wordway.shared.core.engine.EnginePronunciationRequest
import com.wordway.shared.core.engine.EnginePronunciationResult
import com.wordway.shared.core.engine.QueuedAsk
import com.wordway.shared.core.scenarios.CuratedScenarioCatalog
import com.wordway.shared.core.speech.SoundCue
import com.wordway.shared.core.speech.SoundEffectsPort
import com.wordway.shared.core.speech.SpeechRecognitionResult
import com.wordway.shared.core.speech.SpeechRecognizerPort
import com.wordway.shared.db.WordwayDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AskInputFlowCoordinatorTest {
    private open class RecordingEngine : Engine {
        val requests = mutableListOf<EngineAskRequest>()

        override suspend fun submitAsk(request: EngineAskRequest): EngineAskResult {
            requests += request
            return EngineAskResult.Success(
                askId = request.askId,
                idempotencyKey = request.idempotencyKey,
                response =
                    Response(
                        responseId = "resp-${requests.size}",
                        askId = request.askId,
                        nativeLanguage = request.nativeLanguage,
                        targetLanguage = request.targetLanguage,
                        processingMode = request.processingMode,
                        confidence = 0.94,
                        isLowConfidence = false,
                        modelVersion = "test-local-v1",
                        segments =
                            listOf(
                                ResponseSegment(0, LanguageCode.VI, "Đây là"),
                                ResponseSegment(1, LanguageCode.EN, "coffee cup"),
                            ),
                    ),
                cardCandidates = emptyList(),
            )
        }

        override suspend fun cancelAsk(askId: String) = Unit

        override suspend fun assessPronunciation(request: EnginePronunciationRequest): EnginePronunciationResult =
            error("Unused in AskInputFlowCoordinatorTest")
    }

    private class RecordingSoundPort : SoundEffectsPort {
        val bgmTransitions = mutableListOf<Boolean>()
        val duckTransitions = mutableListOf<Boolean>()

        override fun playEffect(cue: SoundCue) = Unit

        override fun setBackgroundMusicPlaying(playing: Boolean) {
            bgmTransitions += playing
        }

        override fun duckBackgroundMusic(ducked: Boolean) {
            duckTransitions += ducked
        }

        override fun stopAll() = Unit
    }

    private suspend fun awaitAnsweredPhase(
        core: WordwayCore,
        expectedRequestCount: Int,
        engine: RecordingEngine,
    ) {
        repeat(60) {
            if (engine.requests.size >= expectedRequestCount && core.ask.state.value.phase is AskPhase.Answered) {
                return
            }
            delay(20L)
        }
        error(
            "Timed out awaiting AskPhase.Answered (requests=${engine.requests.size}, phase=${core.ask.state.value.phase})",
        )
    }

    private fun withCore(
        engine: RecordingEngine = RecordingEngine(),
        speechPort: SpeechRecognizerPort,
        soundPort: SoundEffectsPort = RecordingSoundPort(),
        block: suspend (WordwayCore, RecordingEngine) -> Unit,
    ) = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        WordwayDatabase.Schema.create(driver)
        val core =
            WordwayCore(
                driver = driver,
                engine = engine,
                soundEffectsPort = soundPort,
                speechRecognizerPort = speechPort,
            )
        core.learner.createTrack(targetLanguage = TargetLanguage.EN, level = Level.A2)
        try {
            block(core, engine)
        } finally {
            core.close()
            driver.close()
        }
    }

    @Test
    fun photoStyleGalleryPickImmediatelyTriggersInferenceAndSupportsReturnToLiveCamera() {
        val noopSpeech =
            object : SpeechRecognizerPort {
                override fun isAvailable(language: LanguageCode): Boolean = true

                override suspend fun listenOnce(
                    languageTag: String,
                    onPartial: (String) -> Unit,
                    onRmsChanged: (Float) -> Unit,
                ): SpeechRecognitionResult = SpeechRecognitionResult.Cancelled

                override fun stopListening() = Unit

                override fun cancel() = Unit
            }

        withCore(speechPort = noopSpeech) { core, engine ->
            val coordinator =
                AskInputFlowCoordinator(
                    askSession = core.ask,
                    speechRecognizer = core.speechRecognizer,
                    captureLiveFrame = { CapturedCameraPhoto("file:///live.jpg", "file:///live_crop.jpg") },
                    prepareGalleryPhoto = { uri ->
                        CapturedCameraPhoto(rawPhotoUri = uri, croppedPhotoUri = "$uri#crop")
                    },
                    isLiveViewfinderReady = { true },
                )

            coordinator.selectStyle(AskInputStyle.PHOTO)
            assertEquals(AskInputStyle.PHOTO, core.ask.state.value.inputStyle)

            coordinator.handleGalleryPhotoSelected("file:///gallery/mug.jpg")
            awaitAnsweredPhase(core, expectedRequestCount = 1, engine = engine)

            assertEquals("file:///gallery/mug.jpg#crop", engine.requests.single().photoUri)
            assertTrue(coordinator.hasAnchoredPhoto())
            assertIs<AskPhase.Answered>(core.ask.state.value.phase)

            // Returning to live camera resets session cleanly back to Viewfinder
            coordinator.returnToLiveCamera()
            assertEquals(AskPhase.Viewfinder, core.ask.state.value.phase)
            assertFalse(coordinator.hasAnchoredPhoto())
            assertNull(core.ask.state.value.rawPhotoUri)
        }
    }

    @Test
    fun voiceStyleCapturesLiveFrameStrictlyBeforeStartingAsrAndSupportsReusingGalleryAndEditingQuestion() {
        val timeline = mutableListOf<String>()
        val soundPort = RecordingSoundPort()
        val speechPort =
            object : SpeechRecognizerPort {
                override fun isAvailable(language: LanguageCode): Boolean = true

                override suspend fun listenOnce(
                    languageTag: String,
                    onPartial: (String) -> Unit,
                    onRmsChanged: (Float) -> Unit,
                ): SpeechRecognitionResult {
                    timeline += "asrListenOnce"
                    onPartial("Cái tách này")
                    return SpeechRecognitionResult.Transcript("Cái tách này tiếng Anh là gì?")
                }

                override fun stopListening() = Unit

                override fun cancel() = Unit
            }

        withCore(speechPort = speechPort, soundPort = soundPort) { core, engine ->
            core.setBackgroundMusicActive(true)
            var liveCaptureCount = 0
            val coordinator =
                AskInputFlowCoordinator(
                    askSession = core.ask,
                    speechRecognizer = core.speechRecognizer,
                    captureLiveFrame = {
                        liveCaptureCount += 1
                        timeline += "captureLiveFrame"
                        CapturedCameraPhoto(
                            rawPhotoUri = "file:///live_$liveCaptureCount.jpg",
                            croppedPhotoUri = "file:///live_${liveCaptureCount}_crop.jpg",
                        )
                    },
                    prepareGalleryPhoto = { uri -> CapturedCameraPhoto(uri, "$uri#crop") },
                    isLiveViewfinderReady = { true },
                )

            coordinator.selectStyle(AskInputStyle.VOICE)
            coordinator.triggerVoiceCapture(isFollowUp = false)
            awaitAnsweredPhase(core, expectedRequestCount = 1, engine = engine)

            // Regression: live camera frame MUST be captured strictly BEFORE ASR starts
            assertEquals(listOf("captureLiveFrame", "asrListenOnce"), timeline)
            assertEquals("file:///live_1_crop.jpg", engine.requests[0].photoUri)
            assertEquals("Cái tách này tiếng Anh là gì?", engine.requests[0].questionText)
            // BGM pauses during Mic ASR listenOnce and resumes cleanly after (ADR-0011)
            assertEquals(listOf(true, false, true), soundPort.bgmTransitions)

            // "Sửa câu hỏi" chip resubmits edited text keeping the exact same anchored photo
            assertTrue(coordinator.resubmitEditedVoiceQuestion("Cái cốc sứ này tiếng Anh là gì?"))
            awaitAnsweredPhase(core, expectedRequestCount = 2, engine = engine)
            assertEquals(1, liveCaptureCount, "Editing spoken question must reuse anchored photo without recapturing")
            assertEquals("file:///live_1_crop.jpg", engine.requests[1].photoUri)
            assertEquals("Cái cốc sứ này tiếng Anh là gì?", engine.requests[1].questionText)

            // Picking a gallery photo first in VOICE style anchors it and reuses it without live recapture
            coordinator.returnToLiveCamera()
            timeline.clear()
            coordinator.handleGalleryPhotoSelected("file:///gallery/kettle.jpg")
            assertEquals(AskPhase.Viewfinder, core.ask.state.value.phase)
            assertTrue(coordinator.hasAnchoredPhoto())

            coordinator.triggerVoiceCapture(isFollowUp = false)
            awaitAnsweredPhase(core, expectedRequestCount = 3, engine = engine)
            assertEquals(listOf("asrListenOnce"), timeline)
            assertEquals(1, liveCaptureCount)
            assertEquals("file:///gallery/kettle.jpg#crop", engine.requests[2].photoUri)
        }
    }

    @Test
    fun textStyleAttachesLivePhotoByDefaultAndRespectsDetachToggle() {
        val noopSpeech =
            object : SpeechRecognizerPort {
                override fun isAvailable(language: LanguageCode): Boolean = false

                override suspend fun listenOnce(
                    languageTag: String,
                    onPartial: (String) -> Unit,
                    onRmsChanged: (Float) -> Unit,
                ): SpeechRecognitionResult = SpeechRecognitionResult.Unavailable("off")

                override fun stopListening() = Unit

                override fun cancel() = Unit
            }

        withCore(speechPort = noopSpeech) { core, engine ->
            var liveCaptures = 0
            val coordinator =
                AskInputFlowCoordinator(
                    askSession = core.ask,
                    speechRecognizer = core.speechRecognizer,
                    captureLiveFrame = {
                        liveCaptures += 1
                        CapturedCameraPhoto(
                            rawPhotoUri = "file:///live_text_$liveCaptures.jpg",
                            croppedPhotoUri = "file:///live_text_${liveCaptures}_crop.jpg",
                        )
                    },
                    prepareGalleryPhoto = { uri -> CapturedCameraPhoto(uri, "$uri#crop") },
                    isLiveViewfinderReady = { true },
                )

            coordinator.selectStyle(AskInputStyle.TEXT)
            assertTrue(
                coordinator.submitTextAsk(
                    questionText = "Cái này gọi là gì?",
                    includePhoto = true,
                    isFollowUp = false,
                ),
            )
            awaitAnsweredPhase(core, expectedRequestCount = 1, engine = engine)
            assertEquals(1, liveCaptures)
            assertEquals("file:///live_text_1_crop.jpg", engine.requests[0].photoUri)
            assertEquals("Cái này gọi là gì?", engine.requests[0].questionText)

            // Detaching photo via × clears attached photo and sends text-only Ask without recapturing
            coordinator.returnToLiveCamera()
            coordinator.handleGalleryPhotoSelected("file:///gallery/book.jpg")
            assertTrue(coordinator.hasAnchoredPhoto())
            coordinator.detachTextPhoto()
            assertFalse(coordinator.hasAnchoredPhoto())

            assertTrue(
                coordinator.submitTextAsk(
                    questionText = "Phân biệt affect và effect giúp mình",
                    includePhoto = false,
                    isFollowUp = false,
                ),
            )
            awaitAnsweredPhase(core, expectedRequestCount = 2, engine = engine)
            assertEquals(1, liveCaptures, "Detached text-only Ask must not capture live camera frame")
            assertNull(engine.requests[1].photoUri)
            assertEquals("Phân biệt affect và effect giúp mình", engine.requests[1].questionText)
        }
    }

    @Test
    fun enforcesPermissionZOrderAndBottomNavVisibilityPolicies() {
        // Offline setup card MUST NEVER occlude Camera permission CTA when camera permission is missing
        assertFalse(
            AskInputFlowPolicy.shouldShowOfflineSetupCard(
                hasCameraPermission = false,
                needsOfflineCoreSetup = true,
                showResultOverlay = false,
                inputStyle = AskInputStyle.PHOTO,
            ),
        )
        assertTrue(
            AskInputFlowPolicy.shouldShowOfflineSetupCard(
                hasCameraPermission = true,
                needsOfflineCoreSetup = true,
                showResultOverlay = false,
                inputStyle = AskInputStyle.PHOTO,
            ),
        )
        assertFalse(
            AskInputFlowPolicy.shouldShowOfflineSetupCard(
                hasCameraPermission = true,
                needsOfflineCoreSetup = true,
                showResultOverlay = false,
                inputStyle = AskInputStyle.TEXT,
            ),
        )

        // Bottom nav bar stays visible on idle camera & unfocused Nhập; hides on results, sheets, or IME (ADR-0011)
        assertFalse(
            AskInputFlowPolicy.shouldHideBottomNavBar(
                showResultOverlay = false,
                showCropSheet = false,
                showPersonaSheet = false,
                isImeVisible = false,
            ),
        )
        assertTrue(
            AskInputFlowPolicy.shouldHideBottomNavBar(
                showResultOverlay = false,
                showCropSheet = false,
                showPersonaSheet = false,
                isImeVisible = true,
            ),
        )
        assertTrue(
            AskInputFlowPolicy.shouldHideBottomNavBar(
                showResultOverlay = true,
                showCropSheet = false,
                showPersonaSheet = false,
                isImeVisible = false,
            ),
        )
        assertTrue(
            AskInputFlowPolicy.shouldHideBottomNavBar(
                showResultOverlay = false,
                showCropSheet = true,
                showPersonaSheet = false,
                isImeVisible = false,
            ),
        )
        assertTrue(
            AskInputFlowPolicy.shouldHideBottomNavBar(
                showResultOverlay = false,
                showCropSheet = false,
                showPersonaSheet = true,
                isImeVisible = false,
            ),
        )
    }

    @Test
    fun voiceCancelAndNonFallbackFailureClearTemporaryLiveAnchorWithoutLeakingStaleFrame() {
        var nextResult: SpeechRecognitionResult = SpeechRecognitionResult.Cancelled
        val scriptedSpeech =
            object : SpeechRecognizerPort {
                override fun isAvailable(language: LanguageCode): Boolean = true

                override suspend fun listenOnce(
                    languageTag: String,
                    onPartial: (String) -> Unit,
                    onRmsChanged: (Float) -> Unit,
                ): SpeechRecognitionResult = nextResult

                override fun stopListening() = Unit

                override fun cancel() = Unit
            }

        withCore(speechPort = scriptedSpeech) { core, engine ->
            var liveCaptureCount = 0
            val coordinator =
                AskInputFlowCoordinator(
                    askSession = core.ask,
                    speechRecognizer = core.speechRecognizer,
                    captureLiveFrame = {
                        liveCaptureCount += 1
                        CapturedCameraPhoto(
                            rawPhotoUri = "file:///live_frame_$liveCaptureCount.jpg",
                            croppedPhotoUri = "file:///live_frame_${liveCaptureCount}_crop.jpg",
                        )
                    },
                    prepareGalleryPhoto = { uri -> CapturedCameraPhoto(uri, "$uri#crop") },
                    isLiveViewfinderReady = { true },
                )

            coordinator.selectStyle(AskInputStyle.VOICE)

            // 1. Cancelling live VOICE clears the temporary live anchor immediately
            nextResult = SpeechRecognitionResult.Cancelled
            coordinator.triggerVoiceCapture(isFollowUp = false)
            assertEquals(1, liveCaptureCount)
            assertFalse(coordinator.hasAnchoredPhoto(), "Cancelled live voice capture must clear temporary anchor")
            assertNull(core.ask.state.value.rawPhotoUri)
            assertEquals(0, engine.requests.size)

            // 2. Non-fallback ASR failure clears the temporary live anchor and surfaces notice
            val notices = mutableListOf<String>()
            nextResult =
                SpeechRecognitionResult.Failed(
                    reason = "Không nghe rõ giọng nói.",
                    shouldFallbackToAudio = false,
                )
            coordinator.triggerVoiceCapture(isFollowUp = false, onNotice = { notices += it })
            assertEquals(2, liveCaptureCount)
            assertFalse(coordinator.hasAnchoredPhoto(), "Non-fallback ASR error must clear temporary anchor")
            assertNull(core.ask.state.value.rawPhotoUri)
            assertEquals(listOf("Không nghe rõ giọng nói."), notices)
            assertEquals(0, engine.requests.size)

            // 3. Subsequent live VOICE turn captures a fresh frame (frame 3), NEVER leaking frame 1 or 2
            nextResult = SpeechRecognitionResult.Transcript("Cái đèn này gọi là gì?")
            coordinator.triggerVoiceCapture(isFollowUp = false)
            awaitAnsweredPhase(core, expectedRequestCount = 1, engine = engine)
            assertEquals(3, liveCaptureCount)
            assertEquals("file:///live_frame_3_crop.jpg", engine.requests.single().photoUri)
            assertEquals("Cái đèn này gọi là gì?", engine.requests.single().questionText)

            // 4. Explicitly picked gallery photo IS preserved if VOICE capture is cancelled
            coordinator.returnToLiveCamera()
            coordinator.handleGalleryPhotoSelected("file:///gallery/lamp.jpg")
            assertTrue(coordinator.hasAnchoredPhoto())
            nextResult = SpeechRecognitionResult.Cancelled
            coordinator.triggerVoiceCapture(isFollowUp = false)
            assertEquals(3, liveCaptureCount, "Gallery photo must not trigger live capture")
            assertTrue(coordinator.hasAnchoredPhoto(), "Explicit gallery photo must stay anchored after voice cancel")
            assertEquals("file:///gallery/lamp.jpg", core.ask.state.value.rawPhotoUri)
        }
    }

    @Test
    fun classifiesAskOverlayPresentationsForThinkingNoticeOnlySingleResultAndScenario() {
        // 1. Live viewfinder shows top bar and no overlay
        val idle = AskSessionState(phase = AskPhase.Viewfinder)
        assertEquals(AskOverlayPresentation.NONE, AskInputFlowPolicy.classifyOverlay(idle))
        assertTrue(AskInputFlowPolicy.shouldShowTopBar(AskOverlayPresentation.NONE))

        // 2. Thinking shows full-screen Gemini edge glow wave and hides cluttered top bar
        val thinking =
            AskSessionState(
                phase = AskPhase.Thinking(askId = "a1", askedQuestion = null, stage = ThinkingStage.RUNNING_ON_DEVICE),
            )
        assertEquals(AskOverlayPresentation.THINKING_EDGE_GLOW, AskInputFlowPolicy.classifyOverlay(thinking))
        assertFalse(AskInputFlowPolicy.shouldShowTopBar(AskOverlayPresentation.THINKING_EDGE_GLOW))

        // 3. Normal Ask Queued / Failed renders NOTICE_ONLY (zero empty card shells)
        val failed =
            AskSessionState(
                phase =
                    AskPhase.Failed(
                        askedQuestion = null,
                        error = CoreError.NoActiveTrack,
                        messageVi = "Không có kết nối mạng.",
                    ),
            )
        assertEquals(AskOverlayPresentation.NOTICE_ONLY, AskInputFlowPolicy.classifyOverlay(failed))
        assertFalse(AskInputFlowPolicy.shouldShowTopBar(AskOverlayPresentation.NOTICE_ONLY))

        val queued =
            AskSessionState(
                phase =
                    AskPhase.Queued(
                        queuedAsk =
                            QueuedAsk(
                                id = "q1",
                                trackId = "t1",
                                questionText = "Cái này là gì?",
                                photoUri = null,
                                audioUri = null,
                                scenarioId = null,
                                idempotencyKey = "idem-1",
                                createdAtUtcMs = 1_000L,
                                expiresAtUtcMs = 86_400_000L,
                                updatedAtUtcMs = 1_000L,
                            ),
                        askedQuestion = "Cái này là gì?",
                    ),
            )
        assertEquals(AskOverlayPresentation.NOTICE_ONLY, AskInputFlowPolicy.classifyOverlay(queued))

        // 4. Normal Ask Answered renders clean 1-card 2-action SINGLE_VOCAB_RESULT and hides top bar
        val answered =
            AskSessionState(
                phase =
                    AskPhase.Answered(
                        askId = "a2",
                        askedQuestion = null,
                        segments = listOf(ResponseSegment(0, LanguageCode.EN, "coffee")),
                        response = null,
                        candidates = emptyList(),
                    ),
            )
        assertEquals(AskOverlayPresentation.SINGLE_VOCAB_RESULT, AskInputFlowPolicy.classifyOverlay(answered))
        assertFalse(AskInputFlowPolicy.shouldShowTopBar(AskOverlayPresentation.SINGLE_VOCAB_RESULT))

        // 5. Active Scenario preserves SCENARIO_CONVERSATION multi-turn chrome and top bar
        val scenario = CuratedScenarioCatalog.scenarios.first()
        val scenarioAnswered = answered.copy(activeScenario = scenario)
        assertEquals(AskOverlayPresentation.SCENARIO_CONVERSATION, AskInputFlowPolicy.classifyOverlay(scenarioAnswered))
        assertTrue(AskInputFlowPolicy.shouldShowTopBar(AskOverlayPresentation.SCENARIO_CONVERSATION))
    }

    @Test
    fun thinkingCancelPreservesActiveScenarioHistoryAndResetsStandaloneCamera() {
        val gate = CompletableDeferred<Unit>()
        var blockNextAsk = false
        val gatedEngine =
            object : RecordingEngine() {
                override suspend fun submitAsk(request: EngineAskRequest): EngineAskResult {
                    if (blockNextAsk) {
                        gate.await()
                    }
                    return super.submitAsk(request)
                }
            }
        val speechPort =
            object : SpeechRecognizerPort {
                override fun isAvailable(language: LanguageCode): Boolean = true

                override suspend fun listenOnce(
                    languageTag: String,
                    onPartial: (String) -> Unit,
                    onRmsChanged: (Float) -> Unit,
                ): SpeechRecognitionResult = SpeechRecognitionResult.Cancelled

                override fun stopListening() = Unit

                override fun cancel() = Unit
            }

        withCore(engine = gatedEngine, speechPort = speechPort) { core, _ ->
            val coordinator =
                AskInputFlowCoordinator(
                    askSession = core.ask,
                    speechRecognizer = speechPort,
                    captureLiveFrame = { CapturedCameraPhoto("file:///raw.jpg", "file:///crop.jpg") },
                    prepareGalleryPhoto = { uri -> CapturedCameraPhoto(uri, uri) },
                    isLiveViewfinderReady = { true },
                )

            // 1. Start a Scenario and complete one turn so Scenario history is populated
            val scenario = CuratedScenarioCatalog.scenarios.first()
            core.ask.startScenario(scenario.code)
            coordinator.submitTextAsk(
                questionText = "Cho tôi gọi một ly cà phê.",
                includePhoto = false,
                isFollowUp = true,
            )
            awaitAnsweredPhase(core, expectedRequestCount = 1, engine = gatedEngine)
            assertEquals(
                scenario.code,
                core.ask.state.value.activeScenario
                    ?.code,
            )
            val sessionBeforeCancel = assertNotNull(core.ask.state.value.activeScenarioSession)

            // 2. Start a follow-up turn that pauses in AskPhase.Thinking, then cancel Thinking
            blockNextAsk = true
            coordinator.submitTextAsk(questionText = "Thêm ít đá nhé.", includePhoto = false, isFollowUp = true)
            repeat(60) {
                if (core.ask.state.value.phase is AskPhase.Thinking) return@repeat
                delay(20L)
            }
            assertIs<AskPhase.Thinking>(core.ask.state.value.phase)

            var standaloneResetCalls = 0
            coordinator.cancelThinking(onReturnToLiveCamera = { standaloneResetCalls += 1 })
            assertEquals(0, standaloneResetCalls, "Active scenario cancel must NOT reset to live camera")
            assertEquals(AskPhase.Viewfinder, core.ask.state.value.phase)
            assertEquals(
                scenario.code,
                core.ask.state.value.activeScenario
                    ?.code,
            )
            assertEquals(
                sessionBeforeCancel.id,
                core.ask.state.value.activeScenarioSession
                    ?.id,
                "Scenario session history must stay intact",
            )

            // 3. End Scenario and start a standalone photo ask -> cancelThinking resets to live camera
            core.ask.endScenario()
            coordinator.handleGalleryPhotoSelected("file:///gallery/mug.jpg")
            coordinator.triggerPhotoShutter()
            repeat(60) {
                if (core.ask.state.value.phase is AskPhase.Thinking) return@repeat
                delay(20L)
            }
            assertIs<AskPhase.Thinking>(core.ask.state.value.phase)

            coordinator.cancelThinking(
                onReturnToLiveCamera = {
                    standaloneResetCalls += 1
                    coordinator.returnToLiveCamera()
                },
            )
            assertEquals(1, standaloneResetCalls)
            assertEquals(AskPhase.Viewfinder, core.ask.state.value.phase)
            assertNull(core.ask.state.value.rawPhotoUri)
            gate.complete(Unit)
        }
    }
}
