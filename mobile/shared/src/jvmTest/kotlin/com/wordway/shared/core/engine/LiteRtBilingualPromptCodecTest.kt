package com.wordway.shared.core.engine

import com.wordway.shared.contracts.ContractCodec
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.CardSaveOutcome
import com.wordway.shared.core.FakeClock
import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.Level
import com.wordway.shared.core.ModelPackMutationOutcome
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.ask.AskDirectSubmissionOutcome
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiteRtBilingualPromptCodecTest {
    private fun sampleRequest(
        askId: String = "ask-litert-1",
        targetLanguage: TargetLanguage = TargetLanguage.EN,
        level: Level = Level.A2,
        questionText: String? = "Cái cốc này tiếng Anh gọi là gì?",
        photoUri: String? = "file:///photos/cup.jpg",
        scenarioId: String? = null,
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
            questionText = questionText,
            photoUri = photoUri,
            scenarioId = scenarioId,
            batterySaver = batterySaver,
        )

    @Test
    fun buildAskPromptIsDeterministicAndIncludesLanguagesLevelPhotoScenarioAndBoundedFollowUpHistory() {
        val history =
            listOf(
                FollowUpTurn(questionText = "Turn 0 oldest question", responseSummary = "Oldest summary"),
                FollowUpTurn(questionText = "Turn 1 question", responseSummary = "Summary 1"),
                FollowUpTurn(questionText = "Turn 2 question", responseSummary = "Summary 2"),
                FollowUpTurn(questionText = "Turn 3 newest question", responseSummary = "Summary 3"),
            )
        val input =
            OnDeviceInferenceInput(
                request =
                    sampleRequest(
                        targetLanguage = TargetLanguage.JA,
                        level = Level.B1,
                        questionText = "Món trà nóng này tiếng Nhật gọi là gì?",
                        photoUri = "file:///photos/tea.jpg",
                        scenarioId = "order_restaurant",
                        batterySaver = true,
                    ),
                effectivePhotoUri = "file:///photos/tea.jpg",
                followUpHistory = history,
            )

        val prompt1 = LiteRtBilingualPromptCodec.buildAskPrompt(input)
        val prompt2 = LiteRtBilingualPromptCodec.buildAskPrompt(input)
        assertEquals(prompt1, prompt2)

        // Core bilingual & strict JSON contract instructions.
        assertTrue(prompt1.contains("vi"))
        assertTrue(prompt1.contains("ja"))
        assertTrue(prompt1.contains("B1"))
        assertTrue(prompt1.contains("segments"))
        assertTrue(prompt1.contains("card_candidates"))
        assertTrue(prompt1.contains("follow_up_suggestion"))
        assertTrue(prompt1.contains("is_low_confidence"))
        assertTrue(prompt1.contains("canonical_term"))
        assertTrue(prompt1.contains("part_of_speech"))
        assertTrue(prompt1.contains("difficulty"))

        // Incorporates question, photo indicator, scenario context, and BatterySaver brevity.
        assertTrue(prompt1.contains("Món trà nóng này tiếng Nhật gọi là gì?"))
        assertTrue(prompt1.contains("order_restaurant"))
        assertTrue(prompt1.contains("Đặt món ăn tại nhà hàng"))
        assertTrue(prompt1.contains("BatterySaver"))
        assertTrue(prompt1.contains("photo", ignoreCase = true))

        // Follow-up history is bounded to the most recent 3 turns (drops Turn 0).
        assertFalse(prompt1.contains("Turn 0 oldest question"))
        assertTrue(prompt1.contains("Turn 1 question"))
        assertTrue(prompt1.contains("Turn 2 question"))
        assertTrue(prompt1.contains("Turn 3 newest question"))
    }

    @Test
    fun parseAskOutputParsesStrictCanonicalJsonAndRoundTripsThroughContractCodec() {
        val raw =
            """
            {
              "segments": [
                {"seq": 0, "lang": "vi", "text": "Đây là tách cà phê espresso, trong tiếng Anh gọi là"},
                {"seq": 1, "lang": "en", "text": "espresso"},
                {"seq": 2, "lang": "vi", "text": "Ví dụ:"},
                {"seq": 3, "lang": "en", "text": "Could I have a double espresso, please?"}
              ],
              "follow_up_suggestion": "Bạn muốn hỏi thêm cách gọi cà phê ít đường không?",
              "is_low_confidence": false,
              "confidence": 0.93,
              "card_candidates": [
                {
                  "term": "espresso",
                  "canonical_term": "espresso",
                  "part_of_speech": "noun",
                  "sense": "cà phê espresso đậm đặc",
                  "phonetic": "/ɛˈsprɛs.oʊ/",
                  "example": {
                    "target": "Could I have a double espresso, please?",
                    "native": "Cho tôi một ly espresso đôi nhé?"
                  },
                  "topic": "Cafe",
                  "difficulty": "A2",
                  "confidence": 0.95
                }
              ]
            }
            """.trimIndent()

        val req = sampleRequest(askId = "ask-clean-1", targetLanguage = TargetLanguage.EN, level = Level.A2)
        val parsed = LiteRtBilingualPromptCodec.parseAskOutput(raw, req, "gemma-4-e2b-it-1.0")

        assertFalse(parsed.usedPlainTextFallback)
        assertEquals("ask-clean-1", parsed.response.askId)
        assertEquals(ProcessingMode.OFFLINE, parsed.response.processingMode)
        assertEquals("gemma-4-e2b-it-1.0", parsed.response.modelVersion)
        assertEquals(0.93, parsed.response.confidence)
        assertFalse(parsed.response.isLowConfidence)
        assertEquals(4, parsed.response.segments.size)
        assertEquals(listOf(0, 1, 2, 3), parsed.response.segments.map { it.seq })
        assertEquals(
            listOf(LanguageCode.VI, LanguageCode.EN, LanguageCode.VI, LanguageCode.EN),
            parsed.response.segments.map { it.lang },
        )
        assertEquals("Bạn muốn hỏi thêm cách gọi cà phê ít đường không?", parsed.response.followUpSuggestion)

        assertEquals(1, parsed.cardCandidates.size)
        val candidate = parsed.cardCandidates.single()
        assertEquals("espresso", candidate.term)
        assertEquals("espresso", candidate.canonicalTerm)
        assertEquals(PartOfSpeech.NOUN, candidate.partOfSpeech)
        assertEquals(Difficulty.A2, candidate.difficulty)
        assertEquals(TargetLanguage.EN, candidate.targetLanguage)
        assertEquals(LanguageCode.VI, candidate.nativeLanguage)
        assertEquals(0.95, candidate.confidence)

        // Guaranteed ADR-0005 contract fidelity via ContractCodec round-trip.
        assertEquals(parsed.response, ContractCodec.decodeResponse(ContractCodec.encodeResponse(parsed.response)))
        assertEquals(candidate, ContractCodec.decodeCardCandidate(ContractCodec.encodeCardCandidate(candidate)))
    }

    @Test
    fun parseAskOutputExtractsMarkdownFencedJsonWithChatterTrailingCommasAndNestedResponse() {
        val fencedWithChatter =
            """
            Dưới đây là câu trả lời JSON chuẩn cho bạn:
            ```json
            {
              "response": {
                "segments": [
                  {"lang": "vi", "text": "Chiếc bánh sừng bò trong tiếng Pháp gọi là"},
                  {"lang": "fr", "text": "un croissant"},
                ],
                "follow_up_suggestion": "Thử luyện phát âm từ croissant nhé!",
                "is_low_confidence": false,
                "confidence": 0.91,
              },
              "card_candidates": [
                {
                  "term": "un croissant",
                  "part_of_speech": "NOUN",
                  "sense": "bánh sừng bò",
                  "phonetic": "/kʁwa.sɑ̃/",
                  "example": {
                    "target": "Je voudrais un croissant, s'il vous plaît.",
                    "native": "Cho tôi một chiếc bánh sừng bò nhé.",
                  },
                  "topic": "Bakery",
                  "difficulty": "a1",
                },
              ],
            }
            ```
            Chúc bạn học vui nhé!
            """.trimIndent()

        val frReq = sampleRequest(askId = "ask-fr-1", targetLanguage = TargetLanguage.FR, level = Level.A2)
        val parsedFenced = LiteRtBilingualPromptCodec.parseAskOutput(fencedWithChatter, frReq, "gemma-4-e2b-it")
        assertFalse(parsedFenced.usedPlainTextFallback)
        assertEquals(2, parsedFenced.response.segments.size)
        assertEquals(listOf(0, 1), parsedFenced.response.segments.map { it.seq })
        assertEquals(LanguageCode.FR, parsedFenced.response.segments[1].lang)
        val frCand = parsedFenced.cardCandidates.single()
        assertEquals("croissant", frCand.canonicalTerm)
        assertEquals(PartOfSpeech.NOUN, frCand.partOfSpeech)
        assertEquals(Difficulty.A1, frCand.difficulty)
        assertEquals(TargetLanguage.FR, frCand.targetLanguage)

        val proseWrapped =
            """Sure! Here is the answer: {"segments":[{"lang":"vi","text":"Trà xanh là"},{"lang":"ja","text":"お茶"}],"confidence":0.88,"is_low_confidence":false,"card_candidates":[]} Hope that helps!"""
        val jaReq = sampleRequest(askId = "ask-ja-1", targetLanguage = TargetLanguage.JA, level = Level.A1)
        val parsedProse = LiteRtBilingualPromptCodec.parseAskOutput(proseWrapped, jaReq, "gemma-4-e2b-it")
        assertFalse(parsedProse.usedPlainTextFallback)
        assertEquals(listOf(LanguageCode.VI, LanguageCode.JA), parsedProse.response.segments.map { it.lang })
        assertEquals("お茶", parsedProse.response.segments[1].text)
    }

    @Test
    fun parseAskOutputRepairsSmallVlmQuirksLanguageAwareCanonicalTermAndClampsConfidence() {
        val quirkyEnJson =
            """
            {
              "segments": [
                {"lang": "vi-VN", "text": "Cốc gốm gọi là"},
                {"lang": "EN-US", "text": "The Ceramic Mug"},
                {"lang": "vi", "text": "   "}
              ],
              "follow_up_suggestion": "   ",
              "is_low_confidence": false,
              "confidence": 1.45,
              "card_candidates": [
                {
                  "term": "The Ceramic Mug",
                  "part_of_speech": "NOUN",
                  "sense": "cốc gốm có quai",
                  "phonetic": "/səˈræmɪk mʌɡ/",
                  "example": {
                    "target": "This ceramic mug keeps tea warm.",
                    "native": "Chiếc cốc gốm này giữ trà nóng."
                  },
                  "topic": "Dining",
                  "difficulty": "b1",
                  "confidence": -0.25
                },
                {
                  "term": "cozy",
                  "part_of_speech": "adj.",
                  "sense": "ấm cúng",
                  "difficulty": "beginner",
                  "confidence": 1.8
                },
                {
                  "term": "grab a bite",
                  "part_of_speech": "unknown_tag",
                  "sense": "ăn nhẹ nhanh",
                  "phonetic": "",
                  "topic": ""
                }
              ]
            }
            """.trimIndent()

        val enReq = sampleRequest(askId = "ask-quirk-en", targetLanguage = TargetLanguage.EN, level = Level.A2)
        val parsed = LiteRtBilingualPromptCodec.parseAskOutput(quirkyEnJson, enReq, "gemma-4-e2b-it")

        assertFalse(parsed.usedPlainTextFallback)
        assertEquals(1.0, parsed.response.confidence)
        assertNull(parsed.response.followUpSuggestion)
        assertEquals(2, parsed.response.segments.size)
        assertEquals(listOf(0, 1), parsed.response.segments.map { it.seq })
        assertEquals(listOf(LanguageCode.VI, LanguageCode.EN), parsed.response.segments.map { it.lang })

        assertEquals(3, parsed.cardCandidates.size)
        val c0 = parsed.cardCandidates[0]
        assertEquals("ceramic mug", c0.canonicalTerm)
        assertEquals(PartOfSpeech.NOUN, c0.partOfSpeech)
        assertEquals(Difficulty.B1, c0.difficulty)
        assertEquals(0.0, c0.confidence)

        val c1 = parsed.cardCandidates[1]
        assertEquals("cozy", c1.canonicalTerm)
        assertEquals(PartOfSpeech.ADJECTIVE, c1.partOfSpeech)
        assertEquals(Difficulty.A2, c1.difficulty)
        assertEquals(1.0, c1.confidence)
        assertTrue(c1.phonetic.isNotBlank())
        assertTrue(c1.example.target.isNotBlank())
        assertTrue(c1.example.native.isNotBlank())
        assertTrue(c1.topic.isNotBlank())

        val c2 = parsed.cardCandidates[2]
        assertEquals(PartOfSpeech.OTHER, c2.partOfSpeech)
        assertTrue(c2.phonetic.isNotBlank())
        assertTrue(c2.topic.isNotBlank())

        // Language-aware canonicalization: Japanese terms must NOT be English-article-stripped.
        val jaJson =
            """
            {
              "segments": [{"lang": "vi", "text": "Từ này là"}, {"lang": "ja", "text": "お茶"}],
              "confidence": 0.9,
              "card_candidates": [
                {
                  "term": "  お茶 ",
                  "part_of_speech": "noun",
                  "sense": "trà",
                  "phonetic": "ocha",
                  "example": {"target": "お茶をください。", "native": "Cho tôi trà nhé."},
                  "topic": "Dining",
                  "difficulty": "a1"
                }
              ]
            }
            """.trimIndent()
        val jaReq = sampleRequest(askId = "ask-quirk-ja", targetLanguage = TargetLanguage.JA, level = Level.A1)
        val parsedJa = LiteRtBilingualPromptCodec.parseAskOutput(jaJson, jaReq, "gemma-4-e2b-it")
        assertEquals("お茶", parsedJa.cardCandidates.single().canonicalTerm)
        assertEquals(TargetLanguage.JA, parsedJa.cardCandidates.single().targetLanguage)
    }

    @Test
    fun parseAskOutputEnforcesEc02EmptyCandidatesWhenLowConfidence() {
        val lowConfJson =
            """
            {
              "segments": [{"lang": "vi", "text": "Ảnh hơi mờ nên mình chưa chắc chắn vật này là gì."}],
              "is_low_confidence": true,
              "confidence": 0.32,
              "card_candidates": [
                {
                  "term": "mystery",
                  "canonical_term": "mystery",
                  "part_of_speech": "noun",
                  "sense": "vật bí ẩn",
                  "phonetic": "/ˈmɪs.tər.i/",
                  "example": {"target": "A mystery object.", "native": "Một vật bí ẩn."},
                  "topic": "General",
                  "difficulty": "A2"
                }
              ]
            }
            """.trimIndent()

        val req = sampleRequest(askId = "ask-low-conf")
        val parsed = LiteRtBilingualPromptCodec.parseAskOutput(lowConfJson, req, "gemma-4-e2b-it")
        assertTrue(parsed.response.isLowConfidence)
        assertEquals(0.32, parsed.response.confidence)
        assertTrue(parsed.cardCandidates.isEmpty())

        // Omitted is_low_confidence with confidence < 0.6 infers low confidence and suppresses candidates.
        val inferredLowConfJson =
            """
            {
              "segments": [{"lang": "vi", "text": "Ảnh quá tối để nhận diện chính xác."}],
              "confidence": 0.4,
              "card_candidates": [
                {
                  "term": "cup",
                  "part_of_speech": "noun",
                  "sense": "cốc",
                  "phonetic": "/kʌp/",
                  "example": {"target": "A cup.", "native": "Một cái cốc."},
                  "topic": "Dining",
                  "difficulty": "A1"
                }
              ]
            }
            """.trimIndent()
        val inferred = LiteRtBilingualPromptCodec.parseAskOutput(inferredLowConfJson, req, "gemma-4-e2b-it")
        assertTrue(inferred.response.isLowConfidence)
        assertTrue(inferred.cardCandidates.isEmpty())
    }

    @Test
    fun parseAskOutputRecoversGracefullyFromPlainTextAndBlankOutput() {
        val req = sampleRequest(askId = "ask-plain-1", targetLanguage = TargetLanguage.EN, level = Level.A2)
        val plain = "Đây là một chiếc cốc sứ, trong tiếng Anh gọi là ceramic mug."
        val parsedPlain = LiteRtBilingualPromptCodec.parseAskOutput(plain, req, "gemma-4-e2b-it")

        assertTrue(parsedPlain.usedPlainTextFallback)
        assertFalse(parsedPlain.response.isLowConfidence)
        assertEquals(1, parsedPlain.response.segments.size)
        assertEquals(
            LanguageCode.VI,
            parsedPlain.response.segments
                .single()
                .lang,
        )
        assertEquals(
            plain,
            parsedPlain.response.segments
                .single()
                .text,
        )
        assertTrue(parsedPlain.cardCandidates.isEmpty())
        assertEquals(
            parsedPlain.response,
            ContractCodec.decodeResponse(ContractCodec.encodeResponse(parsedPlain.response)),
        )

        val parsedBlank = LiteRtBilingualPromptCodec.parseAskOutput("   \n\t  ", req, "gemma-4-e2b-it")
        assertTrue(parsedBlank.usedPlainTextFallback)
        assertTrue(parsedBlank.response.isLowConfidence)
        assertEquals(1, parsedBlank.response.segments.size)
        assertTrue(parsedBlank.cardCandidates.isEmpty())
        assertEquals(
            parsedBlank.response,
            ContractCodec.decodeResponse(ContractCodec.encodeResponse(parsedBlank.response)),
        )
    }

    @Test
    fun liteRtPromptCodecIntegratesEndToEndWithLocalEngineAndWordwayViewModel() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_796_700_000_000L, tzOffsetMinutes = 420)
                var capturedPrompt = ""
                var coreReady = false
                val fakeLitertPort =
                    object : OnDeviceInferencePort {
                        override fun streamInference(input: OnDeviceInferenceInput): Flow<EngineAskEvent> =
                            flow {
                                capturedPrompt = LiteRtBilingualPromptCodec.buildAskPrompt(input)
                                val simulatedModelOutput =
                                    """
                                    ```json
                                    {
                                      "segments": [
                                        {"lang": "vi", "text": "Ấm đun siêu tốc gọi là"},
                                        {"lang": "en", "text": "electric kettle"}
                                      ],
                                      "follow_up_suggestion": "Bạn muốn đặt câu với từ này không?",
                                      "is_low_confidence": false,
                                      "confidence": 0.94,
                                      "card_candidates": [
                                        {
                                          "term": "an electric kettle",
                                          "part_of_speech": "NOUN",
                                          "sense": "ấm đun nước siêu tốc",
                                          "phonetic": "/ɪˈlek.trɪk ˈket.əl/",
                                          "example": {
                                            "target": "Turn on the electric kettle for coffee.",
                                            "native": "Bật ấm siêu tốc pha cà phê nhé."
                                          },
                                          "topic": "Home",
                                          "difficulty": "a2",
                                          "confidence": 0.94
                                        }
                                      ]
                                    }
                                    ```
                                    """.trimIndent()
                                val parsed =
                                    LiteRtBilingualPromptCodec.parseAskOutput(
                                        rawText = simulatedModelOutput,
                                        request = input.request,
                                        modelVersion = LiteRtBilingualPromptCodec.DEFAULT_MODEL_VERSION,
                                    )
                                parsed.response.segments.forEach { seg ->
                                    emit(EngineAskEvent.Segment(input.request.askId, parsed.response.responseId, seg))
                                }
                                emit(EngineAskEvent.ResponseCompleted(parsed.response))
                                emit(
                                    EngineAskEvent.CardCandidatesReady(
                                        askId = input.request.askId,
                                        responseId = parsed.response.responseId,
                                        candidates = parsed.cardCandidates,
                                    ),
                                )
                            }

                        override suspend fun cancel(askId: String) = Unit
                    }

                val localEngine =
                    LocalEngine(
                        inferencePort = fakeLitertPort,
                        isCorePackReady = { coreReady },
                        allowDemoFallback = false,
                    )
                val core = WordwayCore(driver = it, clock = clock, engine = localEngine)
                core.learner.createTrack(TargetLanguage.EN, Level.A2)

                val coreDesc = requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_PACK_ID))
                assertIs<ModelPackMutationOutcome.Succeeded>(
                    core.modelPacks.startDownload(coreDesc.id, 10L * 1024L * 1024L * 1024L),
                )
                assertIs<ModelPackMutationOutcome.Succeeded>(
                    core.modelPacks.completeDownload(coreDesc.id, coreDesc.checksumSha256),
                )
                coreReady = core.modelPacks.isOfflineCoreReady()

                val directOutcome =
                    assertIs<AskDirectSubmissionOutcome.Succeeded>(
                        core.ask.submitDirectAsk(
                            questionText = "Cái ấm siêu tốc này tiếng Anh là gì?",
                            photoUri = "file:///photos/kettle.jpg",
                        ),
                    )
                val outcome = assertIs<AskSubmissionOutcome.Completed>(directOutcome.outcome)
                assertTrue(capturedPrompt.contains("Cái ấm siêu tốc này tiếng Anh là gì?"))
                assertEquals(ProcessingMode.OFFLINE, outcome.response.processingMode)
                assertEquals(1, outcome.cardCandidates.size)
                val cand = outcome.cardCandidates.single()
                assertEquals("electric kettle", cand.canonicalTerm)

                val saved = assertIs<CardSaveOutcome.Saved>(core.cards.saveCandidate(cand))
                val saveOutcome = assertIs<SaveCardOutcome.Created>(saved.outcome)
                assertEquals("electric kettle", saveOutcome.card.canonicalTerm)
                assertEquals(1, core.cards.savedCardCount())
                core.close()
            }
        }

    @Test
    fun buildAskPromptIncludesVisualInputOnlyForRealNonDemoPhotosWithoutScenario() {
        val realPhotoPrompt =
            LiteRtBilingualPromptCodec.buildAskPrompt(
                OnDeviceInferenceInput(
                    request =
                        sampleRequest(
                            photoUri = "file:///photos/cup.jpg",
                            scenarioId = null,
                        ),
                    effectivePhotoUri = "file:///photos/cup.jpg",
                    followUpHistory = emptyList(),
                ),
            )
        assertTrue(
            realPhotoPrompt.contains("Visual input: photo attached"),
            "Real file:// photo without scenario must advertise attached visual input",
        )

        val demoPhotoPrompt =
            LiteRtBilingualPromptCodec.buildAskPrompt(
                OnDeviceInferenceInput(
                    request =
                        sampleRequest(
                            photoUri = "demo://photos/cup.jpg",
                            scenarioId = null,
                        ),
                    effectivePhotoUri = "demo://photos/cup.jpg",
                    followUpHistory = emptyList(),
                ),
            )
        assertFalse(
            demoPhotoPrompt.contains("Visual input: photo attached"),
            "demo:// placeholder URI must NOT claim a real photo is attached",
        )

        val scenarioPhotoPrompt =
            LiteRtBilingualPromptCodec.buildAskPrompt(
                OnDeviceInferenceInput(
                    request =
                        sampleRequest(
                            photoUri = "file:///photos/tea.jpg",
                            scenarioId = "order_restaurant",
                        ),
                    effectivePhotoUri = "file:///photos/tea.jpg",
                    followUpHistory = emptyList(),
                ),
            )
        assertFalse(
            scenarioPhotoPrompt.contains("Visual input: photo attached"),
            "Scenario turns must NOT claim a photo is attached",
        )

        val noPhotoPrompt =
            LiteRtBilingualPromptCodec.buildAskPrompt(
                OnDeviceInferenceInput(
                    request =
                        sampleRequest(
                            photoUri = null,
                            scenarioId = null,
                        ),
                    effectivePhotoUri = null,
                    followUpHistory = emptyList(),
                ),
            )
        assertFalse(noPhotoPrompt.contains("Visual input: photo attached"))
    }

    @Test
    fun parseAskOutputMapsEveryCefrLevelExhaustivelyToDifficultyAndUsesUnifiedDefaultModelVersion() {
        assertEquals("gemma-4-e2b-litert-lm", LiteRtBilingualPromptCodec.DEFAULT_MODEL_VERSION)

        val rawWithoutDifficulty =
            """
            {
              "segments": [
                {"seq": 0, "lang": "vi", "text": "Từ này là"},
                {"seq": 1, "lang": "en", "text": "notebook"}
              ],
              "is_low_confidence": false,
              "confidence": 0.9,
              "card_candidates": [
                {
                  "term": "notebook",
                  "part_of_speech": "noun",
                  "sense": "quyển sổ tay",
                  "phonetic": "/ˈnoʊt.bʊk/",
                  "example": {"target": "Write it in your notebook.", "native": "Viết vào sổ tay của bạn."},
                  "topic": "Study",
                  "difficulty": "unrecognized"
                }
              ]
            }
            """.trimIndent()

        val expectedMapping =
            mapOf(
                Level.A1 to Difficulty.A1,
                Level.A2 to Difficulty.A2,
                Level.B1 to Difficulty.B1,
                Level.B2 to Difficulty.B2,
                Level.C1 to Difficulty.C1,
            )
        for ((level, expectedDifficulty) in expectedMapping) {
            val req = sampleRequest(askId = "ask-lvl-${level.name}", level = level)
            val parsed = LiteRtBilingualPromptCodec.parseAskOutput(rawWithoutDifficulty, req)
            assertEquals("gemma-4-e2b-litert-lm", parsed.response.modelVersion)
            assertEquals(expectedDifficulty, parsed.cardCandidates.single().difficulty)
        }
    }

    @Test
    fun buildAskPromptIncludesOneShotExampleAndParserPrefersPrimaryEnvelopeOverInnerSegment() {
        val req = sampleRequest(askId = "ask-m9-oneshot")
        val prompt =
            LiteRtBilingualPromptCodec.buildAskPrompt(
                OnDeviceInferenceInput(
                    request = req,
                    effectivePhotoUri = null,
                    followUpHistory = emptyList(),
                ),
            )
        assertTrue(prompt.contains("Example output:"))
        assertTrue(prompt.contains("card_candidates"))

        val withLeadingInnerSegment =
            """
            {"seq":0,"lang":"vi","text":"noise"}
            {"segments":[{"seq":0,"lang":"vi","text":"Cốc cà phê gọi là coffee mug."},{"seq":1,"lang":"en","text":"coffee mug"}],"confidence":0.91,"card_candidates":[{"term":"coffee mug","canonical_term":"coffee mug","part_of_speech":"noun","sense":"cốc cà phê","phonetic":"/ˈkɒfi mʌɡ/","example":{"target":"This is my coffee mug.","native":"Đây là cốc cà phê của tôi."},"topic":"Đồ dùng","difficulty":"A1","confidence":0.91}]}
            """.trimIndent()
        val parsed = LiteRtBilingualPromptCodec.parseAskOutput(withLeadingInnerSegment, req)
        assertFalse(parsed.usedPlainTextFallback)
        assertEquals(2, parsed.response.segments.size)
        assertEquals(1, parsed.cardCandidates.size)
        assertEquals("coffee mug", parsed.cardCandidates.single().canonicalTerm)

        // Exact real Gemma 4 E2B quirk when enableThinking=false: `"lang":"vi":"..."` missing `,"text"`.
        val realGemma4MissingTextKey =
            """{"segments":[{"seq":0,"lang":"vi":"Laptop trong tiếng Anh là 'laptop'."},{"seq":1,"lang":"en":"laptop — I use my laptop to study English."}],"follow_up_suggestion":"Bạn có muốn học thêm từ về công nghệ không?","is_low_confidence":false,"confidence":0.98,"card_candidates":[{"term":"laptop","canonical_term":"laptop","part_of_speech":"noun","sense":"máy tính xách tay","phonetic":"/ˈlæptəp/","example":{"target":"I work on my laptop every day.","native":"Tôi làm việc trên máy tính xách tay mỗi ngày."},"topic":"Thiết bị công nghệ","difficulty":"A1","confidence":0.98}]}"""
        val repaired = LiteRtBilingualPromptCodec.parseAskOutput(realGemma4MissingTextKey, req)
        assertFalse(repaired.usedPlainTextFallback)
        assertEquals(2, repaired.response.segments.size)
        assertEquals(LanguageCode.VI, repaired.response.segments[0].lang)
        assertEquals(LanguageCode.EN, repaired.response.segments[1].lang)
        assertEquals(1, repaired.cardCandidates.size)
        assertEquals("laptop", repaired.cardCandidates.single().canonicalTerm)
        assertEquals("máy tính xách tay", repaired.cardCandidates.single().sense)
    }

    @Test
    fun incrementalStreamParserEmitsObjectDetectedLiveTextDeltasAndMultiCardsBeforeCompletion() {
        val req = sampleRequest(askId = "ask-stream-1", targetLanguage = TargetLanguage.EN, level = Level.A2)
        val prompt =
            LiteRtBilingualPromptCodec.buildStreamingAskPrompt(
                OnDeviceInferenceInput(
                    request = req,
                    effectivePhotoUri = "file:///photos/mug.jpg",
                    followUpHistory = emptyList(),
                ),
            )
        assertTrue(prompt.contains("OBJ:"))
        assertTrue(prompt.contains("CARD:"))
        assertTrue(
            prompt.length <
                LiteRtBilingualPromptCodec
                    .buildAskPrompt(
                        OnDeviceInferenceInput(req, "file:///photos/mug.jpg", emptyList()),
                    ).length,
        )

        val parser = LiteRtBilingualPromptCodec.createStreamParser(req, "gemma-4-e2b-litert-lm")
        val chunks =
            listOf(
                "O",
                "BJ: ceramic mug | cốc sứ có quai | /səˈræm.ɪk mʌɡ/\n",
                "V",
                "I: Đây là ",
                "cốc sứ có quai.\n",
                "EN: ceramic ",
                "mug — I drink hot tea from a mug.\n",
                "CARD: noun | Đồ dùng | A1 | I drink hot tea from a ceramic mug. | Tôi uống trà nóng bằng cốc sứ.\n",
                "CARD2: saucer | đĩa lót tách | /ˈsɔː.sər/ | noun | Đồ dùng | A2 | Place the cup on the saucer. | Đặt tách lên đĩa lót.\n",
                "NEXT: Bạn muốn học thêm từ về đồ bếp không?\n",
            )

        val streamedBeforeFinish = mutableListOf<EngineAskEvent>()
        chunks.forEach { chunk ->
            streamedBeforeFinish.addAll(parser.pushChunk(chunk))
        }

        // Stage 1: ObjectDetected arrived first!
        val detected = assertIs<EngineAskEvent.ObjectDetected>(streamedBeforeFinish.first())
        assertEquals("ceramic mug", detected.term)
        assertEquals("cốc sứ có quai", detected.senseVi)
        assertEquals("/səˈræm.ɪk mʌɡ/", detected.phonetic)

        // Stage 2: Live token TextDeltas arrived before Segment completion and never leaked CARD/NEXT metadata!
        val deltas = streamedBeforeFinish.filterIsInstance<EngineAskEvent.TextDelta>()
        assertTrue(deltas.size >= 4)
        assertEquals("Đây là cốc sứ có quai.", deltas.filter { it.seq == 0 }.joinToString("") { it.delta })
        assertEquals(
            "ceramic mug — I drink hot tea from a mug.",
            deltas.filter { it.seq == 1 }.joinToString("") { it.delta },
        )
        assertFalse(deltas.any { it.delta.contains("CARD:") || it.delta.contains("NEXT:") })

        val segments = streamedBeforeFinish.filterIsInstance<EngineAskEvent.Segment>()
        assertEquals(2, segments.size)
        assertEquals(LanguageCode.VI, segments[0].segment.lang)
        assertEquals(LanguageCode.EN, segments[1].segment.lang)

        // Stage 3: finish() emits contract-validated ResponseCompleted + 2 CardCandidates!
        val tail = parser.finish()
        val completed = assertIs<EngineAskEvent.ResponseCompleted>(tail[0])
        assertEquals("Bạn muốn học thêm từ về đồ bếp không?", completed.response.followUpSuggestion)
        assertEquals(
            completed.response,
            ContractCodec.decodeResponse(ContractCodec.encodeResponse(completed.response)),
        )

        val cardsEvent = assertIs<EngineAskEvent.CardCandidatesReady>(tail[1])
        assertEquals(2, cardsEvent.candidates.size)
        assertEquals("ceramic mug", cardsEvent.candidates[0].canonicalTerm)
        assertEquals("saucer", cardsEvent.candidates[1].canonicalTerm)
        cardsEvent.candidates.forEach { cand ->
            assertEquals(cand, ContractCodec.decodeCardCandidate(ContractCodec.encodeCardCandidate(cand)))
        }
    }

    @Test
    fun incrementalStreamParserRespectsLowConfidenceAndSynthesizesCardIfModelStopsEarly() {
        val req = sampleRequest(askId = "ask-stream-edge")

        // 1. Low confidence suppresses all CardCandidates
        val lowParser = LiteRtBilingualPromptCodec.createStreamParser(req)
        lowParser.pushChunk("LOW_CONFIDENCE: true\nVI: Ảnh quá mờ, bạn chụp rõ hơn nhé.\n")
        val lowTail = lowParser.finish()
        val lowResp = assertIs<EngineAskEvent.ResponseCompleted>(lowTail[0])
        assertTrue(lowResp.response.isLowConfidence)
        val lowCards = assertIs<EngineAskEvent.CardCandidatesReady>(lowTail[1])
        assertTrue(lowCards.candidates.isEmpty())

        // 2. Early stop after OBJ + VI + EN still produces a valid CardCandidate without waiting for CARD:
        val earlyParser = LiteRtBilingualPromptCodec.createStreamParser(req)
        earlyParser.pushChunk(
            "OBJ: keyboard | bàn phím | /ˈkiː.bɔːrd/\nVI: Đây là bàn phím.\nEN: mechanical keyboard\n",
        )
        val earlyTail = earlyParser.finish()
        val earlyCards = assertIs<EngineAskEvent.CardCandidatesReady>(earlyTail[1])
        assertEquals(1, earlyCards.candidates.size)
        assertEquals("keyboard", earlyCards.candidates.single().canonicalTerm)
        assertEquals("bàn phím", earlyCards.candidates.single().sense)
    }
}
