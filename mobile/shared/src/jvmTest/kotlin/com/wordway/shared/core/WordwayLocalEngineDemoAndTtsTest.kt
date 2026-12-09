package com.wordway.shared.core

import com.wordway.shared.contracts.ContractCodec
import com.wordway.shared.core.ask.AskDirectSubmissionOutcome
import com.wordway.shared.core.ask.PronunciationAssessOutcome
import com.wordway.shared.core.cards.AutoSaveOutcome
import com.wordway.shared.core.demo.OfflineDemoBundle
import com.wordway.shared.core.engine.AskStreamEvent
import com.wordway.shared.core.engine.AskSubmissionOutcome
import com.wordway.shared.core.engine.DemoOnDeviceInferencePort
import com.wordway.shared.core.engine.EngineFailure
import com.wordway.shared.core.engine.LocalEngine
import com.wordway.shared.core.engine.OnDeviceInferenceInput
import com.wordway.shared.core.engine.OnDeviceInferencePort
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.speech.TextToSpeechPort
import com.wordway.shared.core.speech.TtsOrchestrator
import com.wordway.shared.core.speech.TtsPreferences
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private class RecordingTtsPort(
    private val availableLanguages: Set<LanguageCode> = setOf(LanguageCode.VI, LanguageCode.EN),
) : TextToSpeechPort {
    data class Utterance(
        val text: String,
        val language: LanguageCode,
        val speechRate: Float,
        val voiceId: String?,
    )

    val spoken = mutableListOf<Utterance>()
    var stopCount = 0

    override fun hasVoiceFor(language: LanguageCode): Boolean = language in availableLanguages

    override suspend fun speak(
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        spoken.add(Utterance(text = text, language = language, speechRate = speechRate, voiceId = voiceId))
    }

    override fun stop() {
        stopCount += 1
    }
}

private class SpyInferencePort(
    private val delegate: OnDeviceInferencePort = DemoOnDeviceInferencePort(),
) : OnDeviceInferencePort {
    val recordedInputs = mutableListOf<OnDeviceInferenceInput>()

    override fun streamInference(input: OnDeviceInferenceInput): Flow<com.wordway.shared.core.engine.EngineAskEvent> {
        recordedInputs.add(input)
        return delegate.streamInference(input)
    }

    override suspend fun cancel(askId: String) {
        delegate.cancel(askId)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class WordwayLocalEngineDemoAndTtsTest {
    @Test
    fun f30OfflineDemoBundleFixturesValidateAgainstCanonicalContracts() {
        assertEquals(8, OfflineDemoBundle.demoPrompts.size)
        assertTrue(OfflineDemoBundle.demoCards.size >= 8)
        OfflineDemoBundle.demoPrompts.forEach { fixture ->
            val encodedResponse = ContractCodec.encodeResponse(fixture.response)
            assertEquals(fixture.response, ContractCodec.decodeResponse(encodedResponse))
            fixture.cardCandidates.forEach { candidate ->
                val encodedCandidate = ContractCodec.encodeCardCandidate(candidate)
                assertEquals(candidate, ContractCodec.decodeCardCandidate(encodedCandidate))
            }
        }
    }

    @Test
    fun ac01_1ToAc01_3AndEc02LocalEngineStreamsBilingualTtsAndRespectsPackReadinessAndFollowUps() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_796_500_000_000L, tzOffsetMinutes = 420)
                var coreReady = false
                val spyPort = SpyInferencePort()
                val engine =
                    LocalEngine(
                        inferencePort = spyPort,
                        isCorePackReady = { coreReady },
                        allowDemoFallback = false,
                    )
                WordwayCore(driver = it, clock = clock, engine = engine).use { core ->
                    assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A2))

                    // 1. Before CORE_OFFLINE pack is installed, strict LocalEngine returns ModelUnavailable.
                    val missingPackFailure =
                        assertIs<AskDirectSubmissionOutcome.Failed>(
                            core.ask.submitDirectAsk(
                                questionText = "Cái cốc này là gì?",
                                photoUri = "demo://photos/cup.jpg",
                            ),
                        )
                    val engineFailure = assertIs<CoreError.EngineRequestFailed>(missingPackFailure.error).failure
                    assertIs<EngineFailure.ModelUnavailable>(engineFailure)
                    assertTrue(spyPort.recordedInputs.isEmpty())

                    // 2. Install CORE_OFFLINE pack -> LocalEngine activates.
                    val coreDesc =
                        requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_PACK_ID))
                    assertIs<ModelPackMutationOutcome.Succeeded>(
                        core.modelPacks.startDownload(coreDesc.id, 10L * 1024 * 1024 * 1024),
                    )
                    assertIs<ModelPackMutationOutcome.Succeeded>(
                        core.modelPacks.completeDownload(coreDesc.id, coreDesc.checksumSha256),
                    )
                    coreReady = core.modelPacks.isOfflineCoreReady()
                    assertTrue(coreReady)

                    // 3. AC-01.3: Blank question with no audio never reaches inferencePort.
                    val blankResult =
                        assertIs<AskDirectSubmissionOutcome.Failed>(
                            core.ask.submitDirectAsk(questionText = "   "),
                        )
                    assertIs<CoreError.InvalidAsk>(blankResult.error)
                    assertTrue(spyPort.recordedInputs.isEmpty())

                    // 4. AC-01.1: Streaming Ask feeds bilingual VI/EN segments asynchronously to TTS.
                    val ttsPort = RecordingTtsPort()
                    val tts = TtsOrchestrator(port = ttsPort)
                    val events =
                        tts
                            .streamAndSpeakAsync(
                                events =
                                    core.ask.streamAsk(
                                        questionText = "Cái cốc này tiếng Anh gọi là gì?",
                                        photoUri = "demo://photos/cup.jpg",
                                    ),
                                playbackScope = backgroundScope,
                            ).toList()
                    advanceUntilIdle()

                    assertEquals(
                        listOf(LanguageCode.VI, LanguageCode.EN, LanguageCode.VI, LanguageCode.EN),
                        ttsPort.spoken.map { it.language },
                    )
                    val completed = assertIs<AskStreamEvent.Completed>(events.last())
                    assertEquals(
                        "cup",
                        completed.outcome.cardCandidates
                            .single()
                            .canonicalTerm,
                    )

                    // 5. F-13: Follow-up turns without a new photo reuse the active photo up to 3 turns.
                    repeat(4) { turnIdx ->
                        assertIs<AskDirectSubmissionOutcome.Succeeded>(
                            core.ask.submitDirectAsk(
                                questionText = "Câu hỏi nối tiếp số ${turnIdx + 1}",
                                photoUri = null,
                            ),
                        )
                    }
                    // The 5th call (4th follow-up) saw bounded history of size 3 and reused cup.jpg!
                    val lastFollowUpInput = spyPort.recordedInputs.last()
                    assertEquals("demo://photos/cup.jpg", lastFollowUpInput.effectivePhotoUri)
                    assertEquals(LocalEngine.DEFAULT_MAX_FOLLOW_UP_TURNS, lastFollowUpInput.followUpHistory.size)

                    // 6. AC-01.2: Multi-item menu with autoSave ON returns 3 candidates & auto-saves 0 cards;
                    // switching to a new photo resets F-13 follow-up history!
                    core.learner.setAutoSave(true)
                    val menuOutcome =
                        assertIs<AskSubmissionOutcome.Completed>(
                            assertIs<AskDirectSubmissionOutcome.Succeeded>(
                                core.ask.submitDirectAsk(
                                    questionText = "Thực đơn này có những món gì?",
                                    photoUri = "demo://photos/menu.jpg",
                                ),
                            ).outcome,
                        )
                    assertEquals(3, menuOutcome.cardCandidates.size)
                    assertIs<AutoSaveOutcome.ManualConfirmationRequired>(menuOutcome.autoSaveOutcome)
                    assertEquals(0, core.cards.savedCardCount())
                    assertTrue(
                        spyPort.recordedInputs
                            .last()
                            .followUpHistory
                            .isEmpty(),
                    )
                    assertIs<AskDirectSubmissionOutcome.Succeeded>(
                        core.ask.submitDirectAsk(
                            questionText = "Món đầu tiên gọi là gì?",
                            photoUri = null,
                        ),
                    )
                    val menuFollowUpInput = spyPort.recordedInputs.last()
                    assertEquals("demo://photos/menu.jpg", menuFollowUpInput.effectivePhotoUri)
                    assertEquals(1, menuFollowUpInput.followUpHistory.size)

                    // 7. EC-02: Blurry/low-confidence fixture returns isLowConfidence=true and 0 CardCandidates.
                    val blurryOutcome =
                        assertIs<AskSubmissionOutcome.Completed>(
                            assertIs<AskDirectSubmissionOutcome.Succeeded>(
                                core.ask.submitDirectAsk(
                                    questionText = "Cái vật bị mờ này là gì?",
                                    photoUri = "demo://photos/blurry.jpg",
                                ),
                            ).outcome,
                        )
                    assertTrue(blurryOutcome.response.isLowConfidence)
                    assertTrue(blurryOutcome.cardCandidates.isEmpty())

                    // 8. F-68: Offline purity — assessPronunciation fails with ModelUnavailable when PAM missing.
                    val pamFailure =
                        assertIs<PronunciationAssessOutcome.Failed>(
                            core.ask.assessPronunciation(
                                referenceTerm = "cup",
                                audioUri = "file:///audio/cup.wav",
                                processingMode = ProcessingMode.OFFLINE,
                            ),
                        )
                    assertIs<EngineFailure.ModelUnavailable>(
                        assertIs<CoreError.EngineRequestFailed>(pamFailure.error).failure,
                    )
                }
            }
        }

    @Test
    fun f18ToF20AndEc09TtsOrchestratorSupportsReplaySlowWordByWordAutoPlayToggleAndMissingVoiceWarning() =
        runTest {
            val port = RecordingTtsPort(availableLanguages = setOf(LanguageCode.VI, LanguageCode.EN))
            val tts = TtsOrchestrator(port = port)
            val cupResponse = OfflineDemoBundle.demoPrompts.first().response

            // Preferred voice & locked 1.0x speech rate (ADR-0015).
            val updated =
                tts.updatePreferences(
                    autoPlay = false,
                    voiceForLanguage = LanguageCode.EN to "en-US-neural",
                )
            assertEquals(TtsPreferences.DEFAULT_SPEECH_RATE, updated.speechRate)
            assertFalse(updated.autoPlay)
            assertEquals("en-US-neural", updated.preferredVoices[LanguageCode.EN])

            // Replay at standard 1.0x speech rate.
            tts.replayResponse(cupResponse)
            assertEquals(4, port.spoken.size)
            assertTrue(port.spoken.all { it.speechRate == TtsPreferences.DEFAULT_SPEECH_RATE })
            assertEquals("en-US-neural", port.spoken[1].voiceId)

            // Word-by-word at standard 1.0x speech rate.
            port.spoken.clear()
            tts.speakWordByWord("boarding pass please", LanguageCode.EN)
            assertEquals(listOf("boarding", "pass", "please"), port.spoken.map { it.text })
            assertTrue(port.spoken.all { it.speechRate == TtsPreferences.DEFAULT_SPEECH_RATE })

            // EC-09: Missing voice pack emits one deduplicated warning and chunks JA cleanly.
            port.spoken.clear()
            tts.speakWordByWord("お茶", LanguageCode.JA)
            assertEquals(listOf("お", "茶"), port.spoken.map { it.text })
            assertEquals(
                LanguageCode.JA,
                tts.state.value.warnings
                    .single()
                    .language,
            )

            // Stop resets playback state.
            tts.stop()
            assertEquals(1, port.stopCount)
            assertFalse(tts.state.value.isSpeaking)

            // Demo engine works out of the box without CORE_OFFLINE installed (F-30).
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_796_500_000_000L, tzOffsetMinutes = 420)
                WordwayCore(driver = it, clock = clock, engine = LocalEngine.demo()).use { core ->
                    assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A1))
                    val demoEvents =
                        tts
                            .streamAndSpeakAsync(
                                events =
                                    core.ask.streamAsk(
                                        questionText = "Đôi đũa này gọi là gì?",
                                        photoUri = "demo://photos/chopsticks.jpg",
                                    ),
                                playbackScope = backgroundScope,
                            ).toList()
                    advanceUntilIdle()
                    // autoPlay is false, so streamAndSpeakAsync emits all events without auto-speaking!
                    assertEquals(2, port.spoken.size)
                    assertIs<AskStreamEvent.Completed>(demoEvents.last())
                }
            }
        }

    @Test
    fun streamAndSpeakAsyncDeliversAllEventsImmediatelyWithoutBlockingOnSlowTts() =
        runTest {
            val releaseTts = kotlinx.coroutines.CompletableDeferred<Unit>()
            val spokenTexts = mutableListOf<String>()
            val slowPort =
                object : TextToSpeechPort {
                    override fun hasVoiceFor(language: LanguageCode): Boolean = true

                    override suspend fun speak(
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        releaseTts.await()
                        spokenTexts.add(text)
                    }

                    override fun stop() = Unit
                }
            val tts = TtsOrchestrator(port = slowPort)
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_796_500_000_000L, tzOffsetMinutes = 420)
                WordwayCore(driver = it, clock = clock, engine = LocalEngine.demo()).use { core ->
                    assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A1))

                    // Collect entire Ask stream WHILE TTS is still suspended on `releaseTts`!
                    val received =
                        tts
                            .streamAndSpeakAsync(
                                events =
                                    core.ask.streamAsk(
                                        questionText = "Cốc cà phê này tiếng Anh là gì?",
                                        photoUri = "demo://photos/cup.jpg",
                                    ),
                                playbackScope = backgroundScope,
                            ).toList()

                    assertTrue(received.any { ev -> ev is AskStreamEvent.Segment })
                    assertTrue(received.any { ev -> ev is AskStreamEvent.CardCandidatesReady })
                    assertIs<AskStreamEvent.Completed>(received.last())
                    assertEquals(0, spokenTexts.size)

                    releaseTts.complete(Unit)
                    tts.stop()
                }
            }
        }
}
