package com.wordway.shared.core

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.ask.AskPhase
import com.wordway.shared.core.ask.AskTurnOutcome
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.engine.EngineAskEvent
import com.wordway.shared.core.engine.EngineAskRequest
import com.wordway.shared.core.engine.LiteRtBilingualPromptCodec
import com.wordway.shared.core.engine.LiteRtOnDeviceInferencePort
import com.wordway.shared.core.engine.LocalEngine
import com.wordway.shared.core.engine.NativeBenchmarkSample
import com.wordway.shared.core.engine.NativeLiteRtRuntimePort
import com.wordway.shared.core.engine.OnDeviceInferenceInput
import com.wordway.shared.core.minigame.MinigameKind
import com.wordway.shared.core.minigame.MinigameLockReason
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.speech.TextToSpeechPort
import com.wordway.shared.core.speech.TtsOrchestrator
import com.wordway.shared.core.speech.TtsPreferences
import com.wordway.shared.db.WordwayDatabase
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WordwaySpec117CoreTest {
    private val baseUtcMs = 1_796_900_000_000L

    private fun sampleAskRequest(
        askId: String = "ask-117-1",
        targetLanguage: TargetLanguage = TargetLanguage.EN,
        level: Level = Level.A2,
        persona: Persona = Persona.BUDDY,
        batterySaver: Boolean = false,
    ): EngineAskRequest =
        EngineAskRequest(
            askId = askId,
            idempotencyKey = "idem-$askId",
            trackId = "track-1",
            processingMode = ProcessingMode.OFFLINE,
            nativeLanguage = LanguageCode.VI,
            targetLanguage = targetLanguage,
            level = level,
            questionText = "Vật này gọi là gì?",
            photoUri = "file:///photos/mug.jpg",
            batterySaver = batterySaver,
            persona = persona,
        )

    @Test
    fun `prompt omits NEXT and stream parser emits CardCandidatesReady immediately without duplicates`() =
        runTest(StandardTestDispatcher()) {
            // 1. Prompt omits unused NEXT: across every TargetLanguage, Persona, and BatterySaver flag
            for (lang in TargetLanguage.entries) {
                for (persona in Persona.entries) {
                    val prompt =
                        LiteRtBilingualPromptCodec.buildStreamingAskPrompt(
                            OnDeviceInferenceInput(
                                request =
                                    sampleAskRequest(
                                        targetLanguage = lang,
                                        level = Level.A2,
                                        persona = persona,
                                        batterySaver = persona == Persona.TRAVELER,
                                    ),
                                effectivePhotoUri = "file:///photos/mug.jpg",
                                followUpHistory = emptyList(),
                            ),
                        )
                    assertFalse(prompt.contains("NEXT:"), "Prompt for $lang/$persona must omit NEXT:")
                    assertTrue(prompt.contains("OBJ:"), "Prompt for $lang must keep OBJ:")
                    assertTrue(prompt.contains("CARD:"), "Prompt for $lang must keep CARD:")
                    assertTrue(prompt.contains(ProficiencyScale.promptLevelPhrase(lang, Level.A2)))
                }
            }

            // 2. Single CARD: emits CardCandidatesReady immediately before finish(), zero duplicate in finish()
            val req = sampleAskRequest(askId = "ask-117-single")
            val parser = LiteRtBilingualPromptCodec.createStreamParser(req, "gemma-4-e2b-litert-lm")
            val objEvents = parser.pushChunk("OBJ: mug | cốc sứ | /mʌɡ/\n")
            assertIs<EngineAskEvent.ObjectDetected>(objEvents.single())
            val segEvents =
                parser.pushChunk(
                    "VI: Đây là cốc sứ có quai.\nEN: ceramic mug — Drink tea from a mug.\n",
                )
            assertTrue(segEvents.none { it is EngineAskEvent.CardCandidatesReady })

            val cardLineEvents =
                parser.pushChunk(
                    "CARD: noun | Đồ dùng | A1 | I drink tea from a ceramic mug. | Tôi uống trà bằng cốc sứ.\n",
                )
            val immediate = assertIs<EngineAskEvent.CardCandidatesReady>(cardLineEvents.single())
            assertEquals(listOf("mug"), immediate.candidates.map { it.canonicalTerm })

            val finishEvents = parser.finish()
            assertEquals(1, finishEvents.size, "finish() must NOT emit duplicate CardCandidatesReady")
            assertIs<EngineAskEvent.ResponseCompleted>(finishEvents.single())

            // 3. Multi-card (CARD + CARD2) emits CARD immediately and updated list on finish()
            val multiParser = LiteRtBilingualPromptCodec.createStreamParser(sampleAskRequest(askId = "ask-117-multi"))
            val multiBeforeFinish =
                multiParser.pushChunk(
                    "OBJ: latte | cà phê sữa | /ˈlɑː.teɪ/\n" +
                        "VI: Đây là ly latte.\n" +
                        "EN: iced latte\n" +
                        "CARD: noun | Đồ uống | A1 | One iced latte, please. | Cho một ly latte đá.\n" +
                        "CARD2: croissant | bánh sừng bò | /krwɑːˈsɑ̃/ | noun | Đồ ăn | A2 | Fresh croissant. | Bánh mới.\n",
                )
            val earlySingle = multiBeforeFinish.filterIsInstance<EngineAskEvent.CardCandidatesReady>().single()
            assertEquals(listOf("latte"), earlySingle.candidates.map { it.canonicalTerm })
            val multiFinish = multiParser.finish()
            assertIs<EngineAskEvent.ResponseCompleted>(multiFinish[0])
            val updatedCards = assertIs<EngineAskEvent.CardCandidatesReady>(multiFinish[1])
            assertEquals(listOf("latte", "croissant"), updatedCards.candidates.map { it.canonicalTerm })

            // 4. End-to-end through AskSession: transitions Thinking -> Answered(isStillStreaming = true) before finish
            val cardEmitted = CompletableDeferred<Unit>()
            val allowFinish = CompletableDeferred<Unit>()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val runtime =
                object : NativeLiteRtRuntimePort {
                    override suspend fun generateStreaming(
                        modelPath: String,
                        prompt: String,
                        photoBytes: ByteArray?,
                        audioBytes: ByteArray?,
                        askId: String,
                        onChunk: (String) -> Unit,
                    ): String {
                        val firstPart =
                            "OBJ: teapot | ấm trà | /ˈtiː.pɒt/\n" +
                                "VI: Đây là ấm pha trà.\n" +
                                "EN: teapot — Pour hot water into the teapot.\n" +
                                "CARD: noun | Đồ dùng | A1 | Pour water into the teapot. | Rót nước vào ấm trà.\n"
                        onChunk(firstPart)
                        cardEmitted.complete(Unit)
                        allowFinish.await()
                        return firstPart
                    }

                    override suspend fun prewarm(modelPath: String) = Unit

                    override suspend fun runBenchmark(
                        modelPath: String,
                        prompt: String,
                        askId: String,
                    ): NativeBenchmarkSample? = null

                    override fun cancel(askId: String) = Unit

                    override fun close() = Unit
                }
            val inferencePort =
                LiteRtOnDeviceInferencePort(
                    modelPathProvider = { "/models/gemma4.litertlm" },
                    nativeRuntime = runtime,
                    ioDispatcher = dispatcher,
                )
            val engine =
                LocalEngine(
                    inferencePort = inferencePort,
                    isCorePackReady = { true },
                    allowDemoFallback = false,
                )
            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    engine = engine,
                    sessionScope = this,
                ).use { core ->
                    assertIs<TrackMutationOutcome.Succeeded>(
                        core.learner.createTrack(TargetLanguage.EN, Level.A2),
                    )
                    val turnJob = async { core.ask.submitAsk(questionText = "Ấm trà tiếng Anh là gì?") }
                    cardEmitted.await()
                    advanceUntilIdle()

                    val midPhase = assertIs<AskPhase.Answered>(core.ask.state.value.phase)
                    assertTrue(midPhase.isStillStreaming, "Answered must open while stream is still finalizing")
                    assertEquals(listOf("teapot"), midPhase.candidates.map { it.canonicalTerm })

                    allowFinish.complete(Unit)
                    val outcome = assertIs<AskTurnOutcome.Completed>(turnJob.await())
                    assertEquals(listOf("teapot"), outcome.candidates.map { it.canonicalTerm })
                    val finalPhase = assertIs<AskPhase.Answered>(core.ask.state.value.phase)
                    assertFalse(finalPhase.isStillStreaming)
                }
            }
        }

    @Test
    fun `migration 7sqm resets tts_speech_rate setTtsAutoPlay persists and TTS always speaks at 1_0x`() =
        runTest(StandardTestDispatcher()) {
            assertEquals(8L, WordwayDatabase.Schema.version)

            val spokenRates = mutableListOf<Float>()
            val spokenTexts = mutableListOf<String>()
            val fakeTts =
                object : TextToSpeechPort {
                    override fun hasVoiceFor(language: LanguageCode): Boolean = true

                    override suspend fun speak(
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        spokenTexts.add(text)
                        spokenRates.add(speechRate)
                    }

                    override fun stop() = Unit
                }

            // 1. Seed a v7 row with legacy tts_speech_rate = 1.25 and run 7.sqm (v7 -> v8)
            val properties = Properties().apply { put("foreign_keys", "true") }
            JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, properties).use { driver ->
                WordwayDatabase.Schema.create(driver)
                driver.execute(
                    null,
                    """
                    INSERT INTO learner_profile (
                        id, native_language, active_track_id, processing_mode, device_tier,
                        offline_benchmark_passed, auto_save_enabled, battery_saver_enabled,
                        hands_free_enabled, persona, active_core_pack_id, last_benchmark_json,
                        created_at_utc_ms, updated_at_utc_ms, onboarding_completed,
                        daily_goal_minutes, sound_effects_enabled, background_music_enabled,
                        haptics_enabled, tts_speech_rate, tts_auto_play, preferred_tts_pack_id,
                        total_xp
                    ) VALUES (
                        'learner-v7', 'vi', NULL, 'OFFLINE', 'B', 1, 0, 0, 0, 'BUDDY',
                        'core-offline-v1', NULL, 1000, 1000, 1, 10, 1, 1, 1, 1.25, 1, NULL, 40
                    );
                    """.trimIndent(),
                    0,
                )

                WordwayDatabase.Schema.migrate(driver, oldVersion = 7L, newVersion = 8L)

                val migratedRate =
                    driver
                        .executeQuery(
                            identifier = null,
                            sql = "SELECT tts_speech_rate FROM learner_profile WHERE id = 'learner-v7';",
                            mapper = { cursor ->
                                assertTrue(cursor.next().value)
                                QueryResult.Value(cursor.getDouble(0))
                            },
                            parameters = 0,
                        ).value
                assertEquals(1.0, migratedRate, "7.sqm must reset saved 1.25 rate to 1.0")

                // 2. LearnerModule.setTtsAutoPlay toggles & persists cleanly while keeping rate at 1.0
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    textToSpeechPort = fakeTts,
                    sessionScope = this,
                ).use { core ->
                    assertEquals(1.0f, core.learner.current().ttsSpeechRate)
                    assertTrue(core.learner.current().ttsAutoPlay)

                    val orchestrator = requireNotNull(core.ttsOrchestrator)
                    val disabled =
                        assertIs<LearnerMutationOutcome.Succeeded>(core.learner.setTtsAutoPlay(false)).learner
                    assertFalse(disabled.ttsAutoPlay)
                    assertEquals(1.0f, disabled.ttsSpeechRate)
                    assertFalse(orchestrator.preferences.value.autoPlay)
                    assertEquals(1.0f, orchestrator.preferences.value.speechRate)

                    val enabled =
                        assertIs<LearnerMutationOutcome.Succeeded>(core.learner.setTtsAutoPlay(true)).learner
                    assertTrue(enabled.ttsAutoPlay)
                    assertEquals(1.0f, enabled.ttsSpeechRate)
                    assertTrue(orchestrator.preferences.value.autoPlay)

                    assertIs<LearnerMutationOutcome.Succeeded>(core.learner.setTtsAutoPlay(false))
                }

                // Reopen verifies persistence
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs + 1000L),
                    textToSpeechPort = fakeTts,
                    sessionScope = this,
                ).use { reopened ->
                    assertFalse(reopened.learner.current().ttsAutoPlay)
                    assertEquals(1.0f, reopened.learner.current().ttsSpeechRate)
                    assertFalse(reopened.ask.state.value.ttsPreferences.autoPlay)
                    assertEquals(1.0f, reopened.ask.state.value.ttsPreferences.speechRate)
                }
            }

            // 3. TtsOrchestrator locks speechRate to 1.0f across speakText, speakSegment, replayResponse, wordByWord
            val tts = TtsOrchestrator(port = fakeTts, initialPreferences = TtsPreferences(speechRate = 1.5f))
            assertEquals(1.0f, tts.preferences.value.speechRate)
            assertEquals("en|coffee", TtsOrchestrator.utteranceKey("  coffee  ", LanguageCode.EN))

            tts.speakText("coffee", LanguageCode.EN)
            tts.speakSegment(ResponseSegment(seq = 0, lang = LanguageCode.VI, text = "cà phê"))
            tts.replayResponse(
                Response(
                    responseId = "resp-117",
                    askId = "ask-117",
                    nativeLanguage = LanguageCode.VI,
                    targetLanguage = TargetLanguage.EN,
                    processingMode = ProcessingMode.OFFLINE,
                    confidence = 0.95,
                    isLowConfidence = false,
                    modelVersion = "test",
                    segments =
                        listOf(
                            ResponseSegment(0, LanguageCode.VI, "Xin chào"),
                            ResponseSegment(1, LanguageCode.EN, "Hello"),
                        ),
                ),
            )
            tts.speakWordByWord("good morning", LanguageCode.EN)

            assertEquals(6, spokenTexts.size)
            assertTrue(
                spokenRates.all { it == TtsPreferences.DEFAULT_SPEECH_RATE },
                "Every TTS call must speak at 1.0f, got: $spokenRates",
            )
        }

    @Test
    fun `concise consumer copy omits technical jargon across ModelPacks summaries and MinigameEngine`() {
        val packIds =
            listOf(
                ModelPackCatalog.CORE_OFFLINE_PACK_ID,
                ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID,
                ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID,
            )
        val expectedTitles =
            mapOf(
                ModelPackCatalog.CORE_OFFLINE_PACK_ID to "AI Tiêu chuẩn",
                ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID to "AI Cao cấp",
                ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID to "Giọng đọc ngoại tuyến",
                ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID to "Nghe giọng Việt",
                ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID to "Nghe đa ngôn ngữ",
            )
        val expectedSubtitles =
            mapOf(
                ModelPackCatalog.CORE_OFFLINE_PACK_ID to "Nhanh, gọn nhẹ trên máy",
                ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID to "Giải thích sâu · máy từ 8 GB RAM",
                ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID to "Phát âm tự nhiên 5 ngôn ngữ không cần mạng",
                ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID to "Hỏi bài bằng tiếng Việt không cần mạng",
                ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID to "Luyện nói và Kiểm tra nhận từ không cần mạng",
            )

        val titles = packIds.map { WordwayDisplayLabels.offlinePackFriendlyTitleVi(it) }
        val subtitles = packIds.map { WordwayDisplayLabels.offlinePackFriendlySubtitleVi(it) }
        assertEquals(packIds.size, titles.toSet().size)
        assertEquals(packIds.size, subtitles.toSet().size)

        val forbiddenJargon =
            listOf(
                "ONNX",
                "TTS",
                "ASR",
                "Supertonic",
                "Zipformer",
                "Whisper",
                "Gemma",
                "tiếng Trung",
                "MB",
                "KB",
                "OpenRAIL",
                "Apache",
                "MIT",
            )
        val speechPackIds =
            setOf(
                ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID,
            )

        for (packId in packIds) {
            val title = WordwayDisplayLabels.offlinePackFriendlyTitleVi(packId)
            val subtitle = WordwayDisplayLabels.offlinePackFriendlySubtitleVi(packId)
            val desc = requireNotNull(ModelPackCatalog.descriptorFor(packId))
            assertEquals(expectedTitles.getValue(packId), title)
            assertEquals(expectedTitles.getValue(packId), desc.displayName)
            assertEquals(expectedSubtitles.getValue(packId), subtitle)
            assertTrue(title.isNotBlank() && subtitle.isNotBlank())

            for (token in forbiddenJargon) {
                val ignoreCase = token != "MIT"
                assertFalse(title.contains(token, ignoreCase = ignoreCase), "Forbidden '$token' in title: $title")
                assertFalse(
                    subtitle.contains(token, ignoreCase = ignoreCase),
                    "Forbidden '$token' in subtitle: $subtitle",
                )
            }
            assertFalse(title.contains("GB", ignoreCase = true), "Forbidden 'GB' in title: $title")
            if (packId in speechPackIds) {
                assertFalse(subtitle.contains("GB", ignoreCase = true), "Forbidden 'GB' in speech subtitle: $subtitle")
            }
        }

        // Concise LearningSessionSummary subtitles without repeated streak count
        val reviewSummary =
            LearningSessionSummary.fromReview(
                reviewedCount = 5,
                passedCount = 4,
                elapsedSeconds = 40,
                streakDays = 9,
            )
        assertEquals("Nhớ 4/5 thẻ trong phiên này!", reviewSummary.subtitleVi)
        assertFalse(reviewSummary.subtitleVi.contains("9"))

        val gameSummary =
            LearningSessionSummary.fromMinigame(
                gameTitleVi = "Phản xạ 60s",
                totalQuestions = 5,
                correctCount = 3,
                elapsedSeconds = 60,
                streakDays = 9,
            )
        assertEquals("Đúng 3/5 câu!", gameSummary.subtitleVi)
        assertFalse(gameSummary.subtitleVi.contains("9"))

        // Concise MinigameEngine OFFLINE_ASR_UNAVAILABLE copy without Whisper technical jargon
        createInMemorySqlDriver().use { driver ->
            WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs)).use { core ->
                assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.JA, Level.A1))
                assertIs<CardSaveOutcome.Saved>(
                    core.cards.createManualCard(ManualCardInput(term = "お茶", sense = "trà")),
                )
                val locked =
                    core.cards
                        .minigameAvailability(osOfflineAsrAvailable = false)
                        .first { it.kind == MinigameKind.SAY_THE_WORD }
                assertEquals(MinigameLockReason.OFFLINE_ASR_UNAVAILABLE, locked.lockReason)
                assertEquals(
                    "Cần tải gói Nghe đa ngôn ngữ trong Cài đặt để luyện nói.",
                    locked.lockMessageVi,
                )
                assertFalse(locked.lockMessageVi.orEmpty().contains("Whisper", ignoreCase = true))

                // Shared concise minigame subtitles cover every MinigameKind cleanly
                for (kind in MinigameKind.entries) {
                    val sub = WordwayDisplayLabels.minigameSubtitleVi(kind)
                    assertTrue(sub.isNotBlank(), "Missing minigame subtitle for $kind")
                    assertTrue(sub.length <= 45, "Minigame subtitle for $kind too verbose: $sub")
                }

                // Manual sticker status notice omits internal MagicTouch jargon
                core.ask.applyManualSticker("file:///photos/sticker-obj-117.png")
                val stickerNotice =
                    core.ask.state.value.statusNoticeVi
                        .orEmpty()
                assertTrue(stickerNotice.contains("nhãn dán"), "Expected Vietnamese sticker notice, got $stickerNotice")
                assertFalse(stickerNotice.contains("MagicTouch", ignoreCase = true))
            }
        }
    }
}
