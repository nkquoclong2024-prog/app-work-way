package com.wordway.shared.core

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.ask.AskPhase
import com.wordway.shared.core.ask.AskTurnOutcome
import com.wordway.shared.core.ask.ObjectCutoutPort
import com.wordway.shared.core.ask.ObjectStickerResult
import com.wordway.shared.core.ask.ThinkingStage
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.demo.OfflineDemoBundle
import com.wordway.shared.core.demo.StarterCardCatalog
import com.wordway.shared.core.engine.EngineAskEvent
import com.wordway.shared.core.engine.EngineAskRequest
import com.wordway.shared.core.engine.EngineAskResult
import com.wordway.shared.core.engine.EngineFailure
import com.wordway.shared.core.engine.EnginePronunciationRequest
import com.wordway.shared.core.engine.EnginePronunciationResult
import com.wordway.shared.core.engine.LiteRtBilingualPromptCodec
import com.wordway.shared.core.engine.LiteRtOnDeviceInferencePort
import com.wordway.shared.core.engine.NativeBenchmarkSample
import com.wordway.shared.core.engine.NativeLiteRtRuntimePort
import com.wordway.shared.core.engine.OnDeviceInferenceInput
import com.wordway.shared.core.engine.StreamingEngine
import com.wordway.shared.core.minigame.MinigameKind
import com.wordway.shared.core.minigame.MinigameLockReason
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.progress.PersonalMilestoneId
import com.wordway.shared.core.speech.CompositeNeuralSpeechRecognizerPort
import com.wordway.shared.core.speech.CompositeNeuralTextToSpeechPort
import com.wordway.shared.core.speech.SpeechMemoryGate
import com.wordway.shared.core.speech.TextToSpeechPort
import com.wordway.shared.core.speech.TtsOrchestrator
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WordwaySpec116CoreTest {
    private val baseUtcMs = 1_796_900_000_000L

    private fun askRequest(
        askId: String,
        targetLanguage: TargetLanguage,
        level: Level = Level.A1,
        questionText: String? = "Cái này là gì?",
    ): EngineAskRequest =
        EngineAskRequest(
            askId = askId,
            idempotencyKey = "idem-$askId",
            trackId = "track-${targetLanguage.isoCode}",
            processingMode = ProcessingMode.OFFLINE,
            nativeLanguage = LanguageCode.VI,
            targetLanguage = targetLanguage,
            level = level,
            questionText = questionText,
            photoUri = "file:///photos/mug.jpg",
        )

    @Test
    fun `supportedV1TargetLanguages hides ZH while ProficiencyScale projects native scales and milestones`() {
        assertEquals(
            listOf(TargetLanguage.EN, TargetLanguage.JA, TargetLanguage.KO, TargetLanguage.FR),
            WordwayDisplayLabels.supportedV1TargetLanguages,
        )
        assertTrue(TargetLanguage.ZH in TargetLanguage.entries)

        // CEFR (EN, FR), JLPT (JA), TOPIK (KO), HSK compatibility (ZH)
        assertEquals("CEFR", ProficiencyScale.levelScaleName(TargetLanguage.EN))
        assertEquals("CEFR", ProficiencyScale.levelScaleName(TargetLanguage.FR))
        assertEquals("JLPT", ProficiencyScale.levelScaleName(TargetLanguage.JA))
        assertEquals("TOPIK", ProficiencyScale.levelScaleName(TargetLanguage.KO))
        assertEquals("HSK", ProficiencyScale.levelScaleName(TargetLanguage.ZH))

        assertEquals(
            listOf("N5", "N4", "N3", "N2", "N1"),
            Level.entries.map { ProficiencyScale.levelCode(TargetLanguage.JA, it) },
        )
        assertEquals(
            listOf("N5", "N4", "N3", "N2", "N1", "N1+"),
            Difficulty.entries.map { ProficiencyScale.difficultyCode(TargetLanguage.JA, it) },
        )
        assertEquals(
            listOf("TOPIK 1", "TOPIK 2", "TOPIK 3", "TOPIK 4", "TOPIK 5–6"),
            Level.entries.map { ProficiencyScale.levelCode(TargetLanguage.KO, it) },
        )
        assertEquals(
            listOf("TOPIK 1", "TOPIK 2", "TOPIK 3", "TOPIK 4", "TOPIK 5", "TOPIK 6"),
            Difficulty.entries.map { ProficiencyScale.difficultyCode(TargetLanguage.KO, it) },
        )
        assertEquals(
            listOf("HSK 1", "HSK 2", "HSK 3", "HSK 4", "HSK 5"),
            Level.entries.map { ProficiencyScale.levelCode(TargetLanguage.ZH, it) },
        )
        assertEquals(
            listOf("HSK 1", "HSK 2", "HSK 3", "HSK 4", "HSK 5", "HSK 6"),
            Difficulty.entries.map { ProficiencyScale.difficultyCode(TargetLanguage.ZH, it) },
        )

        assertEquals("EN · A1", WordwayDisplayLabels.trackBadge(TargetLanguage.EN, Level.A1))
        assertEquals("JA · N5", WordwayDisplayLabels.trackBadge(TargetLanguage.JA, Level.A1))
        assertEquals("KO · TOPIK 1", WordwayDisplayLabels.trackBadge(TargetLanguage.KO, Level.A1))
        assertEquals("KO · TOPIK 5–6", WordwayDisplayLabels.trackBadge(TargetLanguage.KO, Level.C1))
        assertEquals("FR · B2", WordwayDisplayLabels.trackBadge(TargetLanguage.FR, Level.B2))

        for (lang in TargetLanguage.entries) {
            for (level in Level.entries) {
                assertTrue(ProficiencyScale.levelDescriptionVi(level).isNotBlank())
                assertEquals(
                    ProficiencyScale.levelCode(lang, level),
                    WordwayDisplayLabels.levelCode(lang, level),
                )
            }
        }

        // Canonical & native difficulty token normalization
        assertEquals(Difficulty.A1, ProficiencyScale.normalizeDifficultyToken("a1"))
        assertEquals(Difficulty.B2, ProficiencyScale.normalizeDifficultyToken("CEFR-B2"))
        assertEquals(Difficulty.A1, ProficiencyScale.normalizeDifficultyToken("N5"))
        assertEquals(Difficulty.B1, ProficiencyScale.normalizeDifficultyToken("JLPT N3"))
        assertEquals(Difficulty.C2, ProficiencyScale.normalizeDifficultyToken("JLPT-N1+"))
        assertEquals(Difficulty.A2, ProficiencyScale.normalizeDifficultyToken("TOPIK 2"))
        assertEquals(Difficulty.C1, ProficiencyScale.normalizeDifficultyToken("TOPIK 5-6"))
        assertEquals(Difficulty.C1, ProficiencyScale.normalizeDifficultyToken("TOPIK 5–6"))
        assertEquals(Difficulty.C2, ProficiencyScale.normalizeDifficultyToken("TOPIK 6"))
        assertEquals(Difficulty.B2, ProficiencyScale.normalizeDifficultyToken("HSK 4"))
        assertNull(ProficiencyScale.normalizeDifficultyToken(""))
        assertNull(ProficiencyScale.normalizeDifficultyToken("beginner"))
        assertNull(ProficiencyScale.normalizeDifficultyToken("N6"))
        assertNull(ProficiencyScale.normalizeDifficultyToken("TOPIK 7"))

        // ProgressTracker mastered milestone formats native level code per active Track
        val expectedMilestones =
            listOf(
                Triple(TargetLanguage.EN, Level.A1, "Từ đã thuộc (A1)"),
                Triple(TargetLanguage.JA, Level.A1, "Từ đã thuộc (N5)"),
                Triple(TargetLanguage.JA, Level.B1, "Từ đã thuộc (N3)"),
                Triple(TargetLanguage.KO, Level.A1, "Từ đã thuộc (TOPIK 1)"),
                Triple(TargetLanguage.KO, Level.C1, "Từ đã thuộc (TOPIK 5–6)"),
                Triple(TargetLanguage.FR, Level.B2, "Từ đã thuộc (B2)"),
            )
        for ((lang, level, expectedTitle) in expectedMilestones) {
            createInMemorySqlDriver().use { driver ->
                WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs)).use { core ->
                    assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(lang, level, activate = true))
                    val milestone =
                        core.cards
                            .progressSnapshot()
                            .milestones
                            .first { it.id == PersonalMilestoneId.MASTERED_FOR_LEVEL }
                    assertEquals(expectedTitle, milestone.titleVi)
                }
            }
        }
    }

    @Test
    fun `runtime thinking labels and error notices hide internal Gemma 4 brand name`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            for (stage in ThinkingStage.entries) {
                for (hasPhoto in listOf(true, false)) {
                    val label =
                        WordwayDisplayLabels.thinkingStageLabelVi(
                            stage = stage,
                            hasPhoto = hasPhoto,
                            detectedTerm = "mug",
                        )
                    assertTrue(label.isNotBlank())
                    assertFalse(label.contains("Gemma", ignoreCase = true), "Leaked brand in $stage: $label")
                }
            }
            assertEquals(
                "Đang phân tích ảnh trên máy...",
                WordwayDisplayLabels.thinkingStageLabelVi(ThinkingStage.RUNNING_ON_DEVICE, hasPhoto = true),
            )
            assertEquals(
                "Đang suy nghĩ trên máy...",
                WordwayDisplayLabels.thinkingStageLabelVi(ThinkingStage.RUNNING_ON_DEVICE, hasPhoto = false),
            )

            // LiteRtOnDeviceInferencePort missing model + OOM + unavailable notices
            val dummyRuntime =
                object : NativeLiteRtRuntimePort {
                    override suspend fun prewarm(modelPath: String) = Unit

                    override suspend fun generateStreaming(
                        modelPath: String,
                        prompt: String,
                        photoBytes: ByteArray?,
                        audioBytes: ByteArray?,
                        askId: String,
                        onChunk: (String) -> Unit,
                    ): String = ""

                    override suspend fun runBenchmark(
                        modelPath: String,
                        prompt: String,
                        askId: String,
                    ): NativeBenchmarkSample? = null

                    override fun cancel(askId: String) = Unit

                    override fun close() = Unit
                }
            val missingModelPort =
                LiteRtOnDeviceInferencePort(
                    modelPathProvider = { null },
                    nativeRuntime = dummyRuntime,
                    allowDemoFallback = false,
                    ioDispatcher = dispatcher,
                )
            val failed =
                assertIs<EngineAskEvent.Failed>(
                    missingModelPort
                        .streamInference(
                            OnDeviceInferenceInput(
                                request = askRequest("ask-missing-1", TargetLanguage.EN),
                                effectivePhotoUri = null,
                                followUpHistory = emptyList(),
                            ),
                        ).toList()
                        .single(),
                )
            val unavailable = assertIs<EngineFailure.ModelUnavailable>(failed.failure)
            assertFalse(unavailable.message.contains("Gemma", ignoreCase = true))

            val runtimeNotices =
                listOf(
                    LiteRtOnDeviceInferencePort.OOM_FALLBACK_NOTICE_VI,
                    LiteRtOnDeviceInferencePort.RUNTIME_UNAVAILABLE_FALLBACK_NOTICE_VI,
                    CompositeNeuralTextToSpeechPort.LOW_RAM_TTS_FALLBACK_REASON_VI,
                    CompositeNeuralSpeechRecognizerPort.LOW_RAM_ASR_FALLBACK_REASON_VI,
                    WordwayDisplayLabels.offlinePackFriendlyTitleVi(ModelPackCatalog.CORE_OFFLINE_PACK_ID),
                    WordwayDisplayLabels.offlinePackFriendlyTitleVi(ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID),
                    requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_PACK_ID)).displayName,
                    requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID))
                        .displayName,
                )
            runtimeNotices.forEach { notice ->
                assertFalse(notice.contains("Gemma", ignoreCase = true), "Leaked Gemma brand in: $notice")
            }
        }

    @Test
    fun `LiteRtBilingualPromptCodec builds native per-language prompts parses native difficulty and detects EN FR`() {
        // 1. Per-language few-shot examples, phonetics, and native proficiency scales without English leakage
        val jaPrompt =
            LiteRtBilingualPromptCodec.buildStreamingAskPrompt(
                OnDeviceInferenceInput(
                    request = askRequest("ask-ja", TargetLanguage.JA, Level.A1),
                    effectivePhotoUri = "file:///photos/mug.jpg",
                    followUpHistory = emptyList(),
                ),
            )
        assertTrue(jaPrompt.contains("JLPT N5 (CEFR A1 equivalent)"))
        assertTrue(jaPrompt.contains("マグカップ"))
        assertTrue(jaPrompt.contains("まぐかっぷ / magukappu"))
        assertFalse(jaPrompt.contains("coffee mug"))
        assertTrue(jaPrompt.length < 1800)

        val koPrompt =
            LiteRtBilingualPromptCodec.buildStreamingAskPrompt(
                OnDeviceInferenceInput(
                    request = askRequest("ask-ko", TargetLanguage.KO, Level.A2),
                    effectivePhotoUri = "file:///photos/mug.jpg",
                    followUpHistory = emptyList(),
                ),
            )
        assertTrue(koPrompt.contains("TOPIK 2 (CEFR A2 equivalent)"))
        assertTrue(koPrompt.contains("머그컵"))
        assertTrue(koPrompt.contains("meo-geu-keop"))
        assertFalse(koPrompt.contains("coffee mug"))
        assertTrue(koPrompt.length < 1800)

        val frPrompt =
            LiteRtBilingualPromptCodec.buildStreamingAskPrompt(
                OnDeviceInferenceInput(
                    request = askRequest("ask-fr", TargetLanguage.FR, Level.B1),
                    effectivePhotoUri = "file:///photos/mug.jpg",
                    followUpHistory = emptyList(),
                ),
            )
        assertTrue(frPrompt.contains("CEFR B1"))
        assertTrue(frPrompt.contains("une tasse"))
        assertTrue(frPrompt.contains("/tas/"))
        assertFalse(frPrompt.contains("coffee mug"))
        assertTrue(frPrompt.length < 1800)

        // 2. Native difficulty tokens emitted by the 2B model normalize cleanly to canonical Difficulty
        val jaNativeStream =
            """
            OBJ: マグカップ | cốc sứ có quai | まぐかっぷ / magukappu
            VI: Đây là chiếc cốc sứ.
            JA: マグカップ — 温かいお茶を飲みます。
            CARD: noun | Đồ dùng | N5 | 温かいお茶を飲みます。 | Tôi uống trà nóng.
            CARD2: 急須 | ấm pha trà | きゅうす / kyūsu | noun | Đồ dùng | JLPT N2 | 急須でお茶をいれます。 | Pha trà bằng ấm.
            """.trimIndent()
        val parsedJa =
            LiteRtBilingualPromptCodec.parseAskOutput(
                rawText = jaNativeStream,
                request = askRequest("ask-ja-parse", TargetLanguage.JA, Level.B1),
            )
        assertEquals(2, parsedJa.cardCandidates.size)
        assertEquals(Difficulty.A1, parsedJa.cardCandidates[0].difficulty)
        assertEquals(Difficulty.B2, parsedJa.cardCandidates[1].difficulty)

        val koNativeStream =
            """
            OBJ: 머그컵 | cốc sứ | meo-geu-keop
            VI: Đây là cốc sứ.
            KO: 머그컵 — 커피를 마셔요.
            CARD: noun | Đồ dùng | TOPIK 2 | 커피를 마셔요. | Tôi uống cà phê.
            """.trimIndent()
        val parsedKo =
            LiteRtBilingualPromptCodec.parseAskOutput(
                rawText = koNativeStream,
                request = askRequest("ask-ko-parse", TargetLanguage.KO, Level.C1),
            )
        assertEquals(Difficulty.A2, parsedKo.cardCandidates.single().difficulty)

        // 3. Fallback untagged plain-text detection distinguishes EN / FR vs VI accurately
        val enReq = askRequest("ask-fb-en", TargetLanguage.EN, Level.A2)
        val enPlain = LiteRtBilingualPromptCodec.parseAskOutput("A ceramic mug keeps tea warm.", enReq)
        assertEquals(
            LanguageCode.EN,
            enPlain.response.segments
                .single()
                .lang,
        )

        val viOnEn = LiteRtBilingualPromptCodec.parseAskOutput("Đây là cốc sứ có quai.", enReq)
        assertEquals(
            LanguageCode.VI,
            viOnEn.response.segments
                .single()
                .lang,
        )

        val frReq = askRequest("ask-fb-fr", TargetLanguage.FR, Level.A2)
        val frSharedDiacritics =
            LiteRtBilingualPromptCodec.parseAskOutput(
                "Je voudrais une tasse de café chaud, s'il vous plaît.",
                frReq,
            )
        assertEquals(
            LanguageCode.FR,
            frSharedDiacritics.response.segments
                .single()
                .lang,
        )

        val frAscii = LiteRtBilingualPromptCodec.parseAskOutput("Bonjour tout le monde !", frReq)
        assertEquals(
            LanguageCode.FR,
            frAscii.response.segments
                .single()
                .lang,
        )

        val viOnFr =
            LiteRtBilingualPromptCodec.parseAskOutput(
                "Trong tiếng Pháp, tách cà phê gọi là une tasse.",
                frReq,
            )
        assertEquals(
            LanguageCode.VI,
            viOnFr.response.segments
                .single()
                .lang,
        )

        val viShortSharedOnFr = LiteRtBilingualPromptCodec.parseAskOutput("Cà phê.", frReq)
        assertEquals(
            LanguageCode.VI,
            viShortSharedOnFr.response.segments
                .single()
                .lang,
        )
    }

    @Test
    fun `StarterCardCatalog provides 4 rich cards per language and MinigameEngine eliminates English leakage`() {
        val englishDemoTerms = OfflineDemoBundle.demoCards.map { it.term.trim().lowercase() }.toSet()

        for (lang in WordwayDisplayLabels.supportedV1TargetLanguages) {
            val starters = StarterCardCatalog.cardsFor(lang)
            assertEquals(4, starters.size, "Expected 4 starter cards for $lang")
            assertEquals(4, starters.map { it.canonicalTerm }.toSet().size)
            starters.forEach { card ->
                assertEquals(lang, card.targetLanguage)
                assertTrue(card.term.isNotBlank())
                assertTrue(card.sense.isNotBlank())
                assertTrue(card.phonetic.isNotBlank())
                assertTrue(card.example.target.contains(card.term, ignoreCase = true))
            }
        }

        // Non-English tracks (JA, KO, FR) with only 1 saved card NEVER leak English demo cards in Arcade or Demo rounds
        val singleCardByLang =
            mapOf(
                TargetLanguage.JA to ManualCardInput(term = "寿司", sense = "sushi"),
                TargetLanguage.KO to ManualCardInput(term = "김밥", sense = "cơm cuộn"),
                TargetLanguage.FR to ManualCardInput(term = "fromage", sense = "phô mai"),
            )
        for ((lang, manualCard) in singleCardByLang) {
            createInMemorySqlDriver().use { driver ->
                WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs)).use { core ->
                    assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(lang, Level.A1, activate = true))
                    assertIs<CardSaveOutcome.Saved>(core.cards.createManualCard(manualCard))

                    val allowedTerms =
                        (StarterCardCatalog.cardsFor(lang).map { it.term } + manualCard.term)
                            .map { it.trim().lowercase() }
                            .toSet()

                    val arcade = core.cards.startArcadeBlitzRound(maxQuestions = 8)
                    assertEquals(8, arcade.questions.size)
                    arcade.questions.forEach { q ->
                        assertEquals(4, q.choices.size)
                        assertTrue(
                            q.targetTerm.trim().lowercase() in allowedTerms,
                            "Unexpected leaked term '${q.targetTerm}' on $lang Arcade Blitz",
                        )
                        q.choices.forEach { choice ->
                            val lower = choice.term.trim().lowercase()
                            assertTrue(
                                lower in allowedTerms,
                                "Unexpected leaked choice '${choice.term}' on $lang Arcade Blitz",
                            )
                            assertFalse(
                                lower in englishDemoTerms,
                                "English OfflineDemoBundle term '${choice.term}' leaked into $lang track!",
                            )
                        }
                    }

                    val demo = core.cards.startDemoMinigameRound(MinigameKind.MATCH_PHOTO_TERM, maxQuestions = 4)
                    assertEquals(4, demo.questions.size)
                    demo.questions.forEach { q ->
                        assertTrue(q.targetTerm.trim().lowercase() in allowedTerms)
                        q.choices.forEach { choice ->
                            assertFalse(choice.term.trim().lowercase() in englishDemoTerms)
                        }
                    }
                }
            }
        }

        // Fresh onboarding on JA immediately unlocks 4-choice minigames with 4 native cards
        createInMemorySqlDriver().use { driver ->
            WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs)).use { core ->
                assertIs<OnboardingCompletionOutcome.Completed>(
                    core.learner.completeOnboarding(
                        targetLanguage = TargetLanguage.JA,
                        level = Level.A1,
                        persona = Persona.BUDDY,
                        dailyGoalMinutes = 10,
                    ),
                )
                val availability = core.cards.minigameAvailability()
                assertTrue(availability.first { it.kind == MinigameKind.MATCH_PHOTO_TERM }.isAvailable)
                assertTrue(availability.first { it.kind == MinigameKind.LISTEN_AND_PICK }.isAvailable)
                assertTrue(availability.first { it.kind == MinigameKind.MEMORY_FLIP }.isAvailable)
            }
        }
    }

    @Test
    fun `AskSession serializes MagicTouch and offline TTS after inference and eliminates per-token Thinking churn`() =
        runTest(StandardTestDispatcher()) {
            val cutoutRequests = mutableListOf<String>()
            val cutoutGate = CompletableDeferred<ObjectStickerResult>()
            val cutoutPort =
                object : ObjectCutoutPort {
                    override suspend fun segmentToSticker(
                        sourcePhotoUri: String,
                        tapNormalizedX: Float,
                        tapNormalizedY: Float,
                        batterySaver: Boolean,
                    ): ObjectStickerResult {
                        cutoutRequests.add(sourcePhotoUri)
                        return cutoutGate.await()
                    }
                }

            val spokenTexts = mutableListOf<String>()
            val ttsPort =
                object : TextToSpeechPort {
                    override fun hasVoiceFor(language: LanguageCode): Boolean = true

                    override suspend fun speak(
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        spokenTexts.add(text)
                    }

                    override fun stop() = Unit
                }

            val releaseFinish = CompletableDeferred<Unit>()
            val tokensEmitted = CompletableDeferred<Unit>()
            val candidate =
                CardCandidate(
                    term = "mug",
                    canonicalTerm = "mug",
                    partOfSpeech = PartOfSpeech.NOUN,
                    sense = "cốc sứ có quai",
                    phonetic = "/mʌɡ/",
                    example = CardExample(target = "A ceramic mug.", native = "Một chiếc cốc sứ."),
                    topic = "Đồ dùng",
                    difficulty = Difficulty.A1,
                    targetLanguage = TargetLanguage.EN,
                    nativeLanguage = LanguageCode.VI,
                    confidence = 0.95,
                )

            val engine =
                object : StreamingEngine {
                    override fun streamAsk(request: EngineAskRequest): Flow<EngineAskEvent> =
                        flow {
                            emit(EngineAskEvent.StageChanged(ThinkingStage.RUNNING_ON_DEVICE))
                            emit(EngineAskEvent.ObjectDetected(request.askId, "resp-1", "mug", "cốc sứ có quai"))
                            // Emit 15 token deltas + a finalized Segment while still thinking
                            val chunks = List(15) { idx -> "tok$idx " }
                            chunks.forEach { delta ->
                                emit(EngineAskEvent.TextDelta(request.askId, "resp-1", 0, LanguageCode.VI, delta))
                            }
                            val seg0 = ResponseSegment(0, LanguageCode.VI, chunks.joinToString("").trim())
                            val seg1 = ResponseSegment(1, LanguageCode.EN, "ceramic mug")
                            emit(EngineAskEvent.Segment(request.askId, "resp-1", seg0))
                            emit(EngineAskEvent.Segment(request.askId, "resp-1", seg1))
                            tokensEmitted.complete(Unit)
                            releaseFinish.await()
                            val resp =
                                Response(
                                    responseId = "resp-1",
                                    askId = request.askId,
                                    nativeLanguage = LanguageCode.VI,
                                    targetLanguage = TargetLanguage.EN,
                                    processingMode = request.processingMode,
                                    confidence = 0.95,
                                    isLowConfidence = false,
                                    modelVersion = "test-v1",
                                    segments = listOf(seg0, seg1),
                                )
                            emit(EngineAskEvent.ResponseCompleted(resp))
                            emit(EngineAskEvent.CardCandidatesReady(request.askId, "resp-1", listOf(candidate)))
                        }

                    override suspend fun submitAsk(request: EngineAskRequest): EngineAskResult =
                        error("Stream path expected")

                    override suspend fun cancelAsk(askId: String) = Unit

                    override suspend fun assessPronunciation(
                        request: EnginePronunciationRequest,
                    ): EnginePronunciationResult = error("Unused")
                }

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    engine = engine,
                    textToSpeechPort = ttsPort,
                    objectCutoutPort = cutoutPort,
                    sessionScope = this,
                ).use { core ->
                    assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A1))
                    core.learner.setAutoSave(true)

                    var thinkingPhaseMutations = 0
                    val observer =
                        backgroundScope.launch {
                            var lastPhase: AskPhase? = null
                            core.ask.state.collect { state ->
                                if (state.phase is AskPhase.Thinking && state.phase != lastPhase) {
                                    thinkingPhaseMutations += 1
                                }
                                lastPhase = state.phase
                            }
                        }

                    // 1. Attaching photo defers MagicTouch cutout (zero immediate segmentation)
                    core.ask.attachCapturedPhoto("file:///tmp/mug.jpg", "file:///tmp/mug-crop.jpg")
                    advanceUntilIdle()
                    assertTrue(cutoutRequests.isEmpty(), "MagicTouch must NOT launch eagerly on attachCapturedPhoto")
                    assertFalse(core.ask.state.value.isStickerInFlight)

                    // 2. Submit OFFLINE Ask: during Thinking, zero MagicTouch, zero TTS, zero per-token churn!
                    val turnJob = async { core.ask.submitAsk(questionText = "Cái này là gì?") }
                    tokensEmitted.await()
                    advanceUntilIdle()

                    val thinking = assertIs<AskPhase.Thinking>(core.ask.state.value.phase)
                    assertEquals(ThinkingStage.BUILDING_CARDS, thinking.stage)
                    assertTrue(thinking.streamedSegments.isEmpty(), "Thinking phase must not churn streamedSegments")
                    assertTrue(
                        thinkingPhaseMutations <= 5,
                        "15 TextDelta chunks must NOT cause 15 Thinking state emissions (got $thinkingPhaseMutations)",
                    )
                    assertTrue(cutoutRequests.isEmpty(), "MagicTouch must NOT run during AskPhase.Thinking")
                    assertTrue(spokenTexts.isEmpty(), "Offline ONNX TTS must NOT run concurrently with Gemma 4")

                    // 3. Complete Ask: Answered emits accumulated segments, triggers deferred MagicTouch & offline TTS!
                    releaseFinish.complete(Unit)
                    val completed = assertIs<AskTurnOutcome.Completed>(turnJob.await())
                    advanceUntilIdle()

                    val answered = assertIs<AskPhase.Answered>(core.ask.state.value.phase)
                    assertEquals(2, answered.segments.size)
                    assertEquals(listOf("file:///tmp/mug.jpg"), cutoutRequests)
                    assertTrue(core.ask.state.value.isStickerInFlight)
                    assertEquals(2, spokenTexts.size, "Offline auto-play TTS must speak after inference completes")
                    assertEquals("ceramic mug", spokenTexts[1])

                    // 4. Deferred sticker completes and atomically upgrades the auto-saved card cover!
                    val savedCardId = assertNotNull(completed.autoSavedCardId)
                    cutoutGate.complete(ObjectStickerResult(stickerUri = "file:///tmp/mug-sticker.png"))
                    advanceUntilIdle()
                    assertEquals("file:///tmp/mug-sticker.png", core.ask.state.value.stickerPhotoUri)
                    assertEquals(
                        "file:///tmp/mug-sticker.png",
                        core.cards
                            .card(savedCardId)
                            ?.coverPhoto
                            ?.uri,
                    )

                    observer.cancel()
                }
            }
        }

    @Test
    fun `Cloud Ask preserves mid-stream streaming TTS while SpeechMemoryGate retains sessions on high RAM`() =
        runTest(StandardTestDispatcher()) {
            // 1. SpeechMemoryGate: low-RAM evicts on core inference; high-RAM retains until explicit evictAll()
            val lowRamGate = SpeechMemoryGate(isLowRamConstrained = { true })
            var lowEvictions = 0
            lowRamGate.registerEvictionListener { lowEvictions += 1 }
            lowRamGate.onBeforeCoreInference()
            assertEquals(1, lowEvictions)
            assertFalse(lowRamGate.canLoadOnnxSpeech())
            lowRamGate.onAfterCoreInference()
            assertTrue(lowRamGate.canLoadOnnxSpeech())

            val highRamGate = SpeechMemoryGate(isLowRamConstrained = { false })
            var highEvictions = 0
            highRamGate.registerEvictionListener { highEvictions += 1 }
            repeat(3) {
                highRamGate.onBeforeCoreInference()
                assertEquals(0, highEvictions, "High-RAM (> 6 GB) must retain warm ONNX sessions across Asks")
                assertTrue(highRamGate.canLoadOnnxSpeech())
                highRamGate.onAfterCoreInference()
            }
            highRamGate.evictAll()
            assertEquals(1, highEvictions, "Explicit onTrimMemory evictAll() must still evict on high RAM")

            // 2. ModelPacksModule onboarding speech pack recommendations & optional EN Whisper-base
            createInMemorySqlDriver().use { driver ->
                WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs)).use { core ->
                    assertEquals(
                        listOf(
                            ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                            ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                        ),
                        core.modelPacks.onboardingSpeechPackIds(TargetLanguage.EN),
                    )
                    assertEquals(
                        ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID,
                        core.modelPacks.optionalOnboardingAsrPackId(TargetLanguage.EN),
                    )
                    for (lang in listOf(TargetLanguage.JA, TargetLanguage.KO, TargetLanguage.FR)) {
                        assertEquals(
                            listOf(
                                ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                                ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID,
                            ),
                            core.modelPacks.onboardingSpeechPackIds(lang),
                        )
                        assertNull(core.modelPacks.optionalOnboardingAsrPackId(lang))
                    }
                    val zhPacks = core.modelPacks.onboardingSpeechPackIds(TargetLanguage.ZH)
                    assertFalse(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID in zhPacks)
                    assertEquals(listOf(ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID), zhPacks)
                }
            }

            // 3. Cloud ProcessingMode still streams TTS mid-generation (only OFFLINE defers until Completed)
            val cloudSpoken = mutableListOf<String>()
            val cloudTts =
                object : TextToSpeechPort {
                    override fun hasVoiceFor(language: LanguageCode): Boolean = true

                    override suspend fun speak(
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        cloudSpoken.add(text)
                    }

                    override fun stop() = Unit
                }
            val cloudSegmentSent = CompletableDeferred<Unit>()
            val releaseCloud = CompletableDeferred<Unit>()
            val cloudEngine =
                object : StreamingEngine {
                    override fun streamAsk(request: EngineAskRequest): Flow<EngineAskEvent> =
                        flow {
                            val seg0 = ResponseSegment(0, LanguageCode.VI, "Xin chào từ đám mây")
                            emit(EngineAskEvent.Segment(request.askId, "r-cloud", seg0))
                            cloudSegmentSent.complete(Unit)
                            releaseCloud.await()
                            val resp =
                                Response(
                                    responseId = "r-cloud",
                                    askId = request.askId,
                                    nativeLanguage = LanguageCode.VI,
                                    targetLanguage = TargetLanguage.EN,
                                    processingMode = ProcessingMode.CLOUD,
                                    confidence = 0.96,
                                    isLowConfidence = false,
                                    modelVersion = "cloud-v1",
                                    segments = listOf(seg0),
                                )
                            emit(EngineAskEvent.ResponseCompleted(resp))
                            emit(EngineAskEvent.CardCandidatesReady(request.askId, "r-cloud", emptyList()))
                        }

                    override suspend fun submitAsk(request: EngineAskRequest): EngineAskResult = error("Unused")

                    override suspend fun cancelAsk(askId: String) = Unit

                    override suspend fun assessPronunciation(
                        request: EnginePronunciationRequest,
                    ): EnginePronunciationResult = error("Unused")
                }

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    engine = cloudEngine,
                    textToSpeechPort = cloudTts,
                    sessionScope = this,
                ).use { core ->
                    assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A1))
                    core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    assertIs<LearnerMutationOutcome.Succeeded>(core.learner.setProcessingMode(ProcessingMode.CLOUD))

                    val turn = async { core.ask.submitAsk("Hỏi Cloud") }
                    cloudSegmentSent.await()
                    advanceUntilIdle()
                    assertEquals(
                        listOf("Xin chào từ đám mây"),
                        cloudSpoken,
                        "Cloud mode must preserve low-latency mid-stream TTS",
                    )
                    releaseCloud.complete(Unit)
                    assertIs<AskTurnOutcome.Completed>(turn.await())
                }
            }
        }

    @Test
    fun `TtsOrchestrator enforces single-flight latest-wins cancellation and duplicate-tap coalescing`() =
        runTest(StandardTestDispatcher()) {
            val gatesByText = mutableMapOf<String, CompletableDeferred<Unit>>()
            val startedByText = mutableMapOf<String, CompletableDeferred<Unit>>()
            val spokenOrder = mutableListOf<String>()
            var stopCalls = 0

            val port =
                object : TextToSpeechPort {
                    override fun hasVoiceFor(language: LanguageCode): Boolean = true

                    override suspend fun speak(
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        spokenOrder.add(text)
                        startedByText.getOrPut(text) { CompletableDeferred() }.complete(Unit)
                        gatesByText.getOrPut(text) { CompletableDeferred() }.await()
                    }

                    override fun stop() {
                        stopCalls += 1
                    }
                }

            val tts = TtsOrchestrator(port = port)

            // 1. Start utterance A; duplicate tap on exact same (text, lang, slow) coalesces cleanly!
            val jobA1 = launch { tts.speakText("coffee", LanguageCode.EN, slow = false) }
            startedByText.getOrPut("coffee") { CompletableDeferred() }.await()
            assertTrue(tts.state.value.isSpeaking)
            assertTrue(tts.state.value.isSynthesizing)
            assertEquals("en|false|coffee", tts.state.value.activeUtteranceKey)

            val jobADup = launch { tts.speakText("  coffee  ", LanguageCode.EN, slow = false) }
            advanceUntilIdle()
            assertTrue(jobADup.isCompleted, "Duplicate tap must return immediately")
            assertEquals(listOf("coffee"), spokenOrder)
            assertEquals(0, stopCalls, "Duplicate tap must not cancel or call port.stop()")
            assertEquals("en|false|coffee", tts.state.value.activeUtteranceKey)

            // 2. Rapidly tap B -> C while A is still in-flight: supersedes A and B, never lets stale finally wipe C!
            val jobB = launch { tts.speakText("tea", LanguageCode.EN, slow = false) }
            startedByText.getOrPut("tea") { CompletableDeferred() }.await()
            assertEquals("en|false|tea", tts.state.value.activeUtteranceKey)
            assertTrue(stopCalls >= 1)

            val jobC = launch { tts.speakText("matcha", LanguageCode.JA, slow = true) }
            startedByText.getOrPut("matcha") { CompletableDeferred() }.await()
            assertEquals("ja|true|matcha", tts.state.value.activeUtteranceKey)
            assertTrue(tts.state.value.isSpeaking)
            assertTrue(tts.state.value.isSynthesizing)

            // Release old gates (A & B): superseded jobs must NOT overwrite C's active playback state!
            gatesByText.getValue("coffee").complete(Unit)
            gatesByText.getValue("tea").complete(Unit)
            jobA1.join()
            jobB.join()
            assertTrue(tts.state.value.isSpeaking)
            assertTrue(tts.state.value.isSynthesizing)
            assertEquals("ja|true|matcha", tts.state.value.activeUtteranceKey)

            // Finish C -> clears all playback state cleanly
            gatesByText.getValue("matcha").complete(Unit)
            jobC.join()
            assertFalse(tts.state.value.isSpeaking)
            assertFalse(tts.state.value.isSynthesizing)
            assertNull(tts.state.value.activeUtteranceKey)

            // 3. Explicit stop() mid-replayResponse aborts remaining segments & resets state immediately
            val multiResponse =
                Response(
                    responseId = "resp-multi",
                    askId = "ask-multi",
                    nativeLanguage = LanguageCode.VI,
                    targetLanguage = TargetLanguage.EN,
                    processingMode = ProcessingMode.OFFLINE,
                    confidence = 0.95,
                    isLowConfidence = false,
                    modelVersion = "test-v1",
                    segments =
                        listOf(
                            ResponseSegment(0, LanguageCode.VI, "seg-first"),
                            ResponseSegment(1, LanguageCode.EN, "seg-second"),
                        ),
                )
            val replayJob = launch { tts.replayResponse(multiResponse, slow = false) }
            startedByText.getOrPut("seg-first") { CompletableDeferred() }.await()
            assertTrue(tts.state.value.isSpeaking)
            assertTrue(tts.state.value.isSynthesizing)

            tts.stop()
            assertFalse(tts.state.value.isSpeaking)
            assertFalse(tts.state.value.isSynthesizing)
            assertNull(tts.state.value.activeUtteranceKey)
            gatesByText.getValue("seg-first").complete(Unit)
            replayJob.join()
            assertFalse("seg-second" in spokenOrder, "Stopped replayResponse must never speak subsequent segments")

            // 4. AskSession.speakText propagates duplicate-tap coalescing and latest-wins superseding
            spokenOrder.clear()
            gatesByText.clear()
            startedByText.clear()
            stopCalls = 0
            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    textToSpeechPort = port,
                    sessionScope = this,
                ).use { core ->
                    core.ask.speakText("croissant", LanguageCode.FR, slow = false)
                    startedByText.getOrPut("croissant") { CompletableDeferred() }.await()
                    assertEquals("fr|false|croissant", core.ask.state.value.ttsState.activeUtteranceKey)

                    // Duplicate tap via AskSession must coalesce without cancelling active playback
                    core.ask.speakText("croissant", LanguageCode.FR, slow = false)
                    advanceUntilIdle()
                    assertEquals(listOf("croissant"), spokenOrder)
                    assertEquals(0, stopCalls)

                    // Different word supersedes cleanly
                    core.ask.speakText("baguette", LanguageCode.FR, slow = false)
                    startedByText.getOrPut("baguette") { CompletableDeferred() }.await()
                    assertEquals("fr|false|baguette", core.ask.state.value.ttsState.activeUtteranceKey)
                    assertTrue(stopCalls >= 1)

                    gatesByText.getValue("croissant").complete(Unit)
                    gatesByText.getValue("baguette").complete(Unit)
                    advanceUntilIdle()
                    assertFalse(core.ask.state.value.ttsState.isSpeaking)
                    assertFalse(core.ask.state.value.ttsState.isSynthesizing)
                    assertNull(core.ask.state.value.ttsState.activeUtteranceKey)
                }
            }
        }

    @Test
    fun offlineSayTheWordLocksForAllLanguagesIncludingEnglishWhenOfflineAsrUnavailable() =
        runTest(StandardTestDispatcher()) {
            createInMemorySqlDriver().use { driver ->
                WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs), sessionScope = this).use { core ->
                    for (lang in WordwayDisplayLabels.supportedV1TargetLanguages) {
                        core.learner.createTrack(targetLanguage = lang, level = Level.A1, activate = true)
                        core.cards.createManualCard(
                            ManualCardInput(
                                term = "test-${lang.isoCode}",
                                sense = "nghĩa thử",
                            ),
                        )
                        val locked =
                            core.cards
                                .minigameAvailability(osOfflineAsrAvailable = false)
                                .first { it.kind == MinigameKind.SAY_THE_WORD }
                        assertFalse(locked.isAvailable, "SAY_THE_WORD must lock offline for $lang without ASR")
                        assertEquals(MinigameLockReason.OFFLINE_ASR_UNAVAILABLE, locked.lockReason)

                        val unlocked =
                            core.cards
                                .minigameAvailability(osOfflineAsrAvailable = true)
                                .first { it.kind == MinigameKind.SAY_THE_WORD }
                        assertTrue(unlocked.isAvailable, "SAY_THE_WORD must unlock for $lang when ASR is ready")
                    }
                }
            }
        }

    @Test
    fun ttsOrchestratorStopDoesNotWipeNewerGenerationStartedInsidePortStop() =
        runTest(StandardTestDispatcher()) {
            val holdSecond = CompletableDeferred<Unit>()
            val startedSecond = CompletableDeferred<Unit>()
            lateinit var tts: TtsOrchestrator
            var reentered = false
            val port =
                object : TextToSpeechPort {
                    override suspend fun speak(
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        if (text == "newer") {
                            startedSecond.complete(Unit)
                            holdSecond.await()
                        }
                    }

                    override fun hasVoiceFor(language: LanguageCode): Boolean = true

                    override fun stop() {
                        if (!reentered) {
                            reentered = true
                            // Simulate a concurrent speakText claiming a newer generation before stop() finishes
                            launch { tts.speakText("newer", LanguageCode.EN, slow = false) }
                            testScheduler.runCurrent()
                        }
                    }
                }
            tts = TtsOrchestrator(port = port)
            tts.stop()
            startedSecond.await()
            assertTrue(tts.state.value.isSpeaking, "Older stop() must not wipe newer generation's isSpeaking")
            assertEquals("en|false|newer", tts.state.value.activeUtteranceKey)
            holdSecond.complete(Unit)
            advanceUntilIdle()
            assertFalse(tts.state.value.isSpeaking)
            assertNull(tts.state.value.activeUtteranceKey)
        }
}
