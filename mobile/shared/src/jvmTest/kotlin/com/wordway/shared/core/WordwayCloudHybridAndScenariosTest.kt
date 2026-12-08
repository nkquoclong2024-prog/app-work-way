package com.wordway.shared.core

import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.ContractCodec
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.PhonemeAssessment
import com.wordway.shared.contracts.PronunciationAssessment
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.contracts.WordAssessment
import com.wordway.shared.core.ask.AskDirectSubmissionOutcome
import com.wordway.shared.core.ask.DeleteQueuedAskOutcome
import com.wordway.shared.core.ask.DrainQueuedAsksOutcome
import com.wordway.shared.core.ask.PronunciationAssessOutcome
import com.wordway.shared.core.ask.ScenarioSessionOutcome
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.engine.AppAttestationProvider
import com.wordway.shared.core.engine.AskStreamEvent
import com.wordway.shared.core.engine.AskSubmissionOutcome
import com.wordway.shared.core.engine.CloudEngine
import com.wordway.shared.core.engine.CloudHttpRequest
import com.wordway.shared.core.engine.CloudHttpResponse
import com.wordway.shared.core.engine.CloudHttpTransport
import com.wordway.shared.core.engine.CloudSseFrame
import com.wordway.shared.core.engine.CloudSseParser
import com.wordway.shared.core.engine.EngineFailure
import com.wordway.shared.core.engine.HybridEngine
import com.wordway.shared.core.engine.LocalEngine
import com.wordway.shared.core.scenarios.CuratedScenarioCatalog
import com.wordway.shared.core.scenarios.OfflineAsrStrategy
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class RecordingCloudTransport(
    var onStreamAsk: suspend (CloudHttpRequest, suspend (CloudSseFrame) -> Unit) -> Unit,
    var onCancelAsk: (CloudHttpRequest) -> CloudHttpResponse = {
        CloudHttpResponse(200, """{"cancelled":true,"media_purged":true}""")
    },
    var onAssessPam: (CloudHttpRequest) -> CloudHttpResponse = {
        CloudHttpResponse(
            200,
            ContractCodec.encodePronunciationAssessment(
                PronunciationAssessment(
                    overall = 88.0,
                    band = Band.GOOD,
                    confidence = 0.93,
                    modelVersion = "pam-cloud-v1",
                    words =
                        listOf(
                            WordAssessment(
                                text = "cup",
                                score = 88.0,
                                phonemes =
                                    listOf(
                                        PhonemeAssessment(expected = "k", heard = "k", score = 92.0),
                                        PhonemeAssessment(expected = "ʌ", heard = "ʌ", score = 85.0),
                                        PhonemeAssessment(expected = "p", heard = "p", score = 87.0),
                                    ),
                            ),
                        ),
                ),
            ),
        )
    },
) : CloudHttpTransport {
    val askRequests = mutableListOf<CloudHttpRequest>()
    val cancelRequests = mutableListOf<CloudHttpRequest>()
    val pamRequests = mutableListOf<CloudHttpRequest>()

    override fun streamAsk(request: CloudHttpRequest): Flow<CloudSseFrame> =
        flow {
            askRequests.add(request)
            onStreamAsk(request) { frame -> emit(frame) }
        }

    override suspend fun cancelAsk(request: CloudHttpRequest): CloudHttpResponse {
        cancelRequests.add(request)
        return onCancelAsk(request)
    }

    override suspend fun assessPronunciation(request: CloudHttpRequest): CloudHttpResponse {
        pamRequests.add(request)
        return onAssessPam(request)
    }
}

class WordwayCloudHybridAndScenariosTest {
    @Test
    fun f14AndF29CuratedScenarioCatalogCovers12ScenariosAcrossAll5TargetLanguages() {
        assertEquals(12, CuratedScenarioCatalog.scenarios.size)
        CuratedScenarioCatalog.scenarios.forEach { scenario ->
            assertEquals(5, scenario.sampleTerms.size)
            TargetLanguage.entries.forEach { lang ->
                val sample = assertNotNull(scenario.sampleTerms[lang])
                val candidate = sample.toCardCandidate(lang, scenario.topic)
                assertEquals(candidate, ContractCodec.decodeCardCandidate(ContractCodec.encodeCardCandidate(candidate)))
            }
        }
        assertEquals(OfflineAsrStrategy.LITERT_ON_DEVICE, CuratedScenarioCatalog.offlineAsrStrategy(TargetLanguage.EN))
        listOf(TargetLanguage.JA, TargetLanguage.KO, TargetLanguage.ZH, TargetLanguage.FR).forEach { lang ->
            assertEquals(
                OfflineAsrStrategy.OS_OFFLINE_OR_KEYBOARD_FALLBACK,
                CuratedScenarioCatalog.offlineAsrStrategy(lang),
            )
        }
    }

    @Test
    fun ac01_4Ac03_1Ac03_2AndEc21ToEc27HybridEngineRoutesOfflineVsCloudAndEnforcesAttestationSseAndContext() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_796_600_000_000L, tzOffsetMinutes = 420)
                var attestationToken: String? = "play-integrity-valid-token-123456"

                val healthySseHandler: suspend (CloudHttpRequest, suspend (CloudSseFrame) -> Unit) -> Unit = {
                    req,
                    emitFrame,
                    ->
                    val askId = requireNotNull(req.fields["ask_id"])
                    val targetLang = TargetLanguage.fromIsoCode(requireNotNull(req.fields["target_language"]))
                    val response =
                        Response(
                            responseId = "cloud-resp-$askId",
                            askId = askId,
                            nativeLanguage = LanguageCode.VI,
                            targetLanguage = targetLang,
                            processingMode = ProcessingMode.CLOUD,
                            confidence = 0.95,
                            isLowConfidence = false,
                            modelVersion = "gemma4-cloud-v1",
                            segments =
                                listOf(
                                    ResponseSegment(0, LanguageCode.VI, "Trong tiếng Nhật gọi là"),
                                    ResponseSegment(1, LanguageCode.fromIsoCode(targetLang.isoCode), "お茶"),
                                ),
                        )
                    val candidate =
                        CardCandidate(
                            term = "お茶",
                            canonicalTerm = "お茶",
                            partOfSpeech = PartOfSpeech.NOUN,
                            sense = "trà",
                            phonetic = "ocha",
                            example = CardExample(target = "お茶をください。", native = "Cho tôi xin trà."),
                            topic = "Dining",
                            difficulty = Difficulty.A1,
                            targetLanguage = targetLang,
                            nativeLanguage = LanguageCode.VI,
                            confidence = 0.95,
                        )
                    val rawSse =
                        buildString {
                            append("event: response_segment\n")
                            append(
                                """data: {"ask_id":"$askId","response_id":"cloud-resp-$askId","seq":0,"lang":"vi","text":"Trong tiếng Nhật gọi là"}""",
                            )
                            append("\n\n")
                            append("event: response_segment\n")
                            append(
                                """data: {"ask_id":"$askId","response_id":"cloud-resp-$askId","seq":1,"lang":"${targetLang.isoCode}","text":"お茶"}""",
                            )
                            append("\n\n")
                            append("event: response_complete\n")
                            append("data: ${ContractCodec.encodeResponse(response)}\n\n")
                            append("event: card_candidates\n")
                            append(
                                """data: {"ask_id":"$askId","response_id":"cloud-resp-$askId","candidates":[${ContractCodec.encodeCardCandidate(
                                    candidate,
                                )}]}""",
                            )
                            append("\n\n")
                        }
                    CloudSseParser.parseRawSse(rawSse).forEach { emitFrame(it) }
                }
                val transport = RecordingCloudTransport(onStreamAsk = healthySseHandler)

                val cloudEngine =
                    CloudEngine(
                        transport = transport,
                        deviceIdProvider = { "11111111-1111-4111-8111-111111111111" },
                        appVersion = "1.0.0",
                        attestationProvider =
                            object : AppAttestationProvider {
                                override suspend fun attestationToken(deviceId: String): String? = attestationToken
                            },
                    )
                val hybrid = HybridEngine(localEngine = LocalEngine.demo(), cloudEngine = cloudEngine)
                val core = WordwayCore(driver = it, clock = clock, engine = hybrid)
                assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.JA, Level.A1))

                // 1. Offline Scenario turn (AC-01.4) succeeds with ZERO Cloud calls and no photo required.
                val scenarioSession =
                    assertIs<ScenarioSessionOutcome.Updated>(
                        core.ask.startScenarioSession("order_restaurant"),
                    ).session
                val offlineScenarioOutcome =
                    assertIs<AskSubmissionOutcome.Completed>(
                        assertIs<AskDirectSubmissionOutcome.Succeeded>(
                            core.ask.submitDirectAsk(
                                questionText = "Đặt món ăn tại nhà hàng",
                                photoUri = null,
                                scenarioId = scenarioSession.id,
                                processingMode = ProcessingMode.OFFLINE,
                            ),
                        ).outcome,
                    )
                assertTrue(transport.askRequests.isEmpty())
                assertEquals(1, offlineScenarioOutcome.cardCandidates.size)
                assertEquals("おすすめは何ですか", offlineScenarioOutcome.cardCandidates.single().canonicalTerm)
                assertIs<SaveCardOutcome.Created>(
                    assertIs<CardSaveOutcome.Saved>(
                        core.cards.saveCandidate(offlineScenarioOutcome.cardCandidates.single()),
                    ).outcome,
                )

                // 2. AC-03.1: Cloud without consent fails before CloudEngine runs.
                val noConsent =
                    assertIs<AskDirectSubmissionOutcome.Failed>(
                        core.ask.submitDirectAsk(
                            questionText = "Trà tiếng Nhật là gì?",
                            processingMode = ProcessingMode.CLOUD,
                        ),
                    )
                assertEquals(CoreError.CloudConsentRequired, noConsent.error)
                assertTrue(transport.askRequests.isEmpty())

                // 3. Grant Cloud consent -> Cloud SSE ask streams headers + re-uploads photo on follow-up (ADR-0003).
                core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                assertIs<LearnerMutationOutcome.Succeeded>(core.learner.setProcessingMode(ProcessingMode.CLOUD))

                val events =
                    core.ask
                        .streamAsk(
                            questionText = "Cốc trà này là gì?",
                            photoUri = "file:///photos/tea.webp",
                        ).toList()
                val completed = assertIs<AskStreamEvent.Completed>(events.last())
                assertEquals(
                    "お茶",
                    completed.outcome.cardCandidates
                        .single()
                        .canonicalTerm,
                )
                assertEquals(1, transport.askRequests.size)
                val firstCloudReq = transport.askRequests.single()
                assertEquals(
                    "11111111-1111-4111-8111-111111111111",
                    firstCloudReq.headers[CloudEngine.HEADER_DEVICE_ID],
                )
                assertEquals("1.0.0", firstCloudReq.headers[CloudEngine.HEADER_APP_VERSION])
                assertEquals(
                    "play-integrity-valid-token-123456",
                    firstCloudReq.headers[CloudEngine.HEADER_APP_ATTESTATION],
                )
                assertEquals("file:///photos/tea.webp", firstCloudReq.photoUri)

                // Follow-up turn without new photo re-sends original photo + bounded session_context (ADR-0003).
                assertIs<AskDirectSubmissionOutcome.Succeeded>(
                    core.ask.submitDirectAsk(questionText = "Còn ấm trà bên cạnh?", photoUri = null),
                )
                val followUpReq = transport.askRequests.last()
                assertEquals("file:///photos/tea.webp", followUpReq.photoUri)
                assertNotNull(followUpReq.fields["session_context"])

                // Scenario turn in Cloud Mode NEVER sends photo (F-14).
                assertIs<AskDirectSubmissionOutcome.Succeeded>(
                    core.ask.submitDirectAsk(
                        questionText = "Cho tôi gọi thêm trà",
                        photoUri = "file:///photos/ignored.webp",
                        scenarioId = scenarioSession.id,
                    ),
                )
                assertNull(transport.askRequests.last().photoUri)

                // 4. EC-23 (426 Upgrade Required), EC-25 (429 Quota) & Attestation failure (403) map cleanly.
                transport.onStreamAsk = { _, emitFrame ->
                    emitFrame(
                        CloudSseFrame.HttpError(
                            426,
                            """{"code":"API_VERSION_UNSUPPORTED","message":"Update required","min_supported_app_version":"1.2.0"}""",
                        ),
                    )
                }
                val upgradeErr =
                    assertIs<CoreError.EngineRequestFailed>(
                        assertIs<AskDirectSubmissionOutcome.Failed>(
                            core.ask.submitDirectAsk(questionText = "Old app"),
                        ).error,
                    )
                val unsupported = assertIs<EngineFailure.ApiVersionUnsupported>(upgradeErr.failure)
                assertEquals("1.2.0", unsupported.minSupportedAppVersion)

                transport.onStreamAsk = { _, emitFrame ->
                    emitFrame(
                        CloudSseFrame.HttpError(
                            429,
                            """{"code":"QUOTA_EXCEEDED","message":"Daily limit reached","retry_after_seconds":3600}""",
                        ),
                    )
                }
                val quotaErr =
                    assertIs<CoreError.EngineRequestFailed>(
                        assertIs<AskDirectSubmissionOutcome.Failed>(
                            core.ask.submitDirectAsk(questionText = "Over quota"),
                        ).error,
                    )
                val quotaFailure = assertIs<EngineFailure.QuotaExceeded>(quotaErr.failure)
                assertEquals(3600, quotaFailure.retryAfterSeconds)

                transport.onStreamAsk = { _, emitFrame ->
                    emitFrame(
                        CloudSseFrame.HttpError(
                            403,
                            """{"code":"ATTESTATION_INVALID","message":"Device integrity failed"}""",
                        ),
                    )
                }
                val forbiddenErr =
                    assertIs<CoreError.EngineRequestFailed>(
                        assertIs<AskDirectSubmissionOutcome.Failed>(
                            core.ask.submitDirectAsk(questionText = "Invalid attest"),
                        ).error,
                    )
                assertIs<EngineFailure.AttestationFailed>(forbiddenErr.failure)

                // 5. Missing attestation token fails before hitting transport (ADR-0003).
                val countBeforeMissingAttest = transport.askRequests.size
                attestationToken = null
                val attestErr =
                    assertIs<CoreError.EngineRequestFailed>(
                        assertIs<AskDirectSubmissionOutcome.Failed>(
                            core.ask.submitDirectAsk(questionText = "No attest"),
                        ).error,
                    )
                assertIs<EngineFailure.AttestationFailed>(attestErr.failure)
                assertEquals(countBeforeMissingAttest, transport.askRequests.size)

                // 6. AC-03.2: Cloud 503 enqueues QueuedAsk and drains cleanly once service recovers!
                attestationToken = "play-integrity-valid-token-123456"
                transport.onStreamAsk = { _, emitFrame ->
                    emitFrame(
                        CloudSseFrame.HttpError(
                            503,
                            """{"code":"SERVICE_UNAVAILABLE","message":"GPU busy","retry_after_seconds":15}""",
                        ),
                    )
                }
                val queuedForDrain =
                    assertIs<AskSubmissionOutcome.Queued>(
                        assertIs<AskDirectSubmissionOutcome.Succeeded>(
                            core.ask.submitDirectAsk(questionText = "Queued during outage"),
                        ).outcome,
                    )
                val queuedForDelete =
                    assertIs<AskSubmissionOutcome.Queued>(
                        assertIs<AskDirectSubmissionOutcome.Succeeded>(
                            core.ask.submitDirectAsk(questionText = "Queued to delete"),
                        ).outcome,
                    )
                assertEquals(2, core.ask.state.value.queuedAskCount)
                assertIs<DeleteQueuedAskOutcome.Deleted>(core.ask.deleteQueuedAsk(queuedForDelete.queuedAsk.id))
                assertEquals(1, core.ask.state.value.queuedAskCount)

                // Restore healthy Cloud backend and drain remaining queued ask to completion!
                transport.onStreamAsk = healthySseHandler
                val drained = assertIs<DrainQueuedAsksOutcome.Drained>(core.ask.drainQueuedAsks())
                assertEquals(1, drained.completedCount)
                assertEquals(0, drained.remainingQueuedCount)
                assertEquals(0, core.ask.state.value.queuedAskCount)
                assertNotNull(core.ask.responseForAsk(queuedForDrain.queuedAsk.id))

                // Cloud PAM endpoint succeeds with valid attestation.
                val pam =
                    assertIs<PronunciationAssessOutcome.Assessed>(
                        core.ask.assessPronunciation(
                            referenceTerm = "cup",
                            audioUri = "file:///audio/cup.wav",
                            processingMode = ProcessingMode.CLOUD,
                        ),
                    ).assessment
                assertEquals(Band.GOOD, pam.band)
                assertEquals(1, transport.pamRequests.size)

                // 7. EC-27: Withdrawing Cloud consent mid-stream dispatches DELETE /api/cloud/v1/asks/{askId}.
                val seg0Received = CompletableDeferred<String>()
                val blockStream = CompletableDeferred<Unit>()
                transport.onStreamAsk = { req, emitFrame ->
                    val askId = requireNotNull(req.fields["ask_id"])
                    emitFrame(
                        CloudSseFrame.Event(
                            event = "response_segment",
                            data =
                                """{"ask_id":"$askId","response_id":"resp-$askId","seq":0,"lang":"vi","text":"Đang xử lý..."}""",
                        ),
                    )
                    blockStream.await()
                }
                val inFlightJob =
                    async {
                        core.ask.streamAsk(questionText = "In-flight Cloud ask").collect { ev ->
                            if (ev is AskStreamEvent.Segment) {
                                seg0Received.complete(ev.askId)
                            }
                        }
                    }
                val inFlightAskId = seg0Received.await()
                core.learner.withdrawCloudConsent()
                inFlightJob.await()

                assertEquals(1, transport.cancelRequests.size)
                assertTrue(
                    transport.cancelRequests
                        .single()
                        .path
                        .endsWith("/asks/$inFlightAskId"),
                )
                assertNull(core.ask.responseForAsk(inFlightAskId))

                core.close()
            }
        }
}
