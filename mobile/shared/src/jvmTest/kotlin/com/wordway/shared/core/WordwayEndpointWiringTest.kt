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
import com.wordway.shared.core.ask.PronunciationAssessOutcome
import com.wordway.shared.core.engine.AppAttestationProvider
import com.wordway.shared.core.engine.AskSubmissionOutcome
import com.wordway.shared.core.engine.CloudEngine
import com.wordway.shared.core.engine.CloudHttpRequest
import com.wordway.shared.core.engine.CloudHttpResponse
import com.wordway.shared.core.engine.CloudHttpTransport
import com.wordway.shared.core.engine.CloudSseFrame
import com.wordway.shared.core.engine.CloudSseParser
import com.wordway.shared.core.engine.HybridEngine
import com.wordway.shared.core.engine.LocalEngine
import com.wordway.shared.core.moments.HttpMomentsTransport
import com.wordway.shared.core.moments.InMemoryDemoMomentsTransport
import com.wordway.shared.core.moments.MomentAuthProvider
import com.wordway.shared.core.moments.MomentsRawHttpClient
import com.wordway.shared.core.moments.MomentsRawHttpRequest
import com.wordway.shared.core.moments.MomentsRawHttpResponse
import com.wordway.shared.core.moments.SquarePhotoPayload
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WordwayEndpointWiringTest {
    @Test
    fun `fromRaw normalizes cloud origin and moments api prefix while rejecting blank or non-http values`() {
        val offlineDefaults =
            WordwayEndpointConfig.fromRaw(
                cloudBaseUrl = "   ",
                momentsBaseUrl = "",
                appVersion = null,
            )
        assertNull(offlineDefaults.cloudBaseUrl)
        assertNull(offlineDefaults.momentsBaseUrl)
        assertFalse(offlineDefaults.isCloudEnabled)
        assertFalse(offlineDefaults.isMomentsEnabled)
        assertEquals("1.0.0", WordwayEndpointConfig.DEFAULT_APP_VERSION)
        assertEquals("1.0.0", offlineDefaults.appVersion)

        val invalidScheme =
            WordwayEndpointConfig.fromRaw(
                cloudBaseUrl = "ftp://cloud.wordway.app",
                momentsBaseUrl = "wordway://moments",
                appVersion = "1.2.0",
            )
        assertNull(invalidScheme.cloudBaseUrl)
        assertNull(invalidScheme.momentsBaseUrl)
        assertEquals("1.2.0", invalidScheme.appVersion)

        val normalizedFromOrigin =
            WordwayEndpointConfig.fromRaw(
                cloudBaseUrl = " https://cloud.wordway.app/ ",
                momentsBaseUrl = "https://moments.wordway.app/",
                appVersion = "1.0.0",
            )
        assertEquals("https://cloud.wordway.app", normalizedFromOrigin.cloudBaseUrl)
        assertEquals("https://moments.wordway.app/api/moments/v1", normalizedFromOrigin.momentsBaseUrl)
        assertTrue(normalizedFromOrigin.isCloudEnabled)
        assertTrue(normalizedFromOrigin.isMomentsEnabled)

        val normalizedFromPrefixed =
            WordwayEndpointConfig.fromRaw(
                cloudBaseUrl = "https://cloud.wordway.app/api/cloud/v1/",
                momentsBaseUrl = "https://moments.wordway.app/api/moments/v1/",
                appVersion = "1.0.1",
                attestationPlatform = "  IOS  ",
            )
        assertEquals("https://cloud.wordway.app", normalizedFromPrefixed.cloudBaseUrl)
        assertEquals("https://moments.wordway.app/api/moments/v1", normalizedFromPrefixed.momentsBaseUrl)
        assertEquals("ios", normalizedFromPrefixed.attestationPlatform)

        val invalidPlatform =
            WordwayEndpointConfig.fromRaw(
                cloudBaseUrl = "https://cloud.wordway.app",
                momentsBaseUrl = null,
                attestationPlatform = "desktop",
            )
        assertNull(invalidPlatform.attestationPlatform)
    }

    @Test
    fun `buildBackendWiring defaults to offline LocalEngine and InMemoryDemoMomentsTransport when URLs are blank`() =
        runTest {
            val local = LocalEngine.demo()
            var cloudTransportCreated = false
            var momentsHttpCreated = false

            val wiring =
                WordwayBackendWiring.build(
                    localEngine = local,
                    config = WordwayEndpointConfig.fromRaw(cloudBaseUrl = "", momentsBaseUrl = ""),
                    cloudTransportFactory = {
                        cloudTransportCreated = true
                        error("Should not create CloudHttpTransport when cloudBaseUrl is blank")
                    },
                    momentsHttpClientFactory = {
                        momentsHttpCreated = true
                        error("Should not create MomentsRawHttpClient when momentsBaseUrl is blank")
                    },
                    deviceIdProvider = { "11111111-1111-4111-8111-111111111111" },
                    attestationProvider =
                        object : AppAttestationProvider {
                            override suspend fun attestationToken(deviceId: String): String = "ww-attest.deadbeef"
                        },
                )

            assertSame(local, wiring.engine)
            assertIs<InMemoryDemoMomentsTransport>(wiring.momentsTransport)
            assertFalse(cloudTransportCreated)
            assertFalse(momentsHttpCreated)

            val driver = createInMemorySqlDriver()
            driver.use {
                val core =
                    WordwayCore(
                        driver = it,
                        clock = FakeClock(utcMs = 1_796_600_000_000L, tzOffsetMinutes = 420),
                        engine = wiring.engine,
                        momentsTransport = wiring.momentsTransport,
                    )
                assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A2))

                // Offline-first default works out of the box without any backend server.
                assertEquals(ProcessingMode.OFFLINE, core.learner.state.value.processingMode)
                val askSubmission =
                    assertIs<AskDirectSubmissionOutcome.Succeeded>(
                        core.ask.submitDirectAsk(
                            questionText = "Cái cốc này tiếng Anh là gì?",
                            photoUri = "demo://photos/cup.jpg",
                        ),
                    ).outcome
                val askOutcome = assertIs<AskSubmissionOutcome.Completed>(askSubmission)
                assertEquals(ProcessingMode.OFFLINE, askOutcome.response.processingMode)

                // Demo Moments transport works out of the box without any backend server.
                val account =
                    assertIs<MomentsAccountOutcome.Connected>(
                        core.moments.createAccount(
                            provider = MomentAuthProvider.EMAIL_OTP,
                            providerToken = "demo@wordway.app",
                            displayName = "Minh",
                            dateOfBirth = "2000-01-15",
                            ageAttested16Plus = true,
                        ),
                    ).account
                assertTrue(account.isSignedIn)
                core.close()
            }
        }

    @Test
    fun `buildBackendWiring wires HybridEngine and HttpMomentsTransport while keeping OFFLINE default`() =
        runTest {
            val local = LocalEngine.demo()
            var capturedCloudOrigin: String? = null
            val cloudRequests = mutableListOf<CloudHttpRequest>()
            val momentsRequests = mutableListOf<MomentsRawHttpRequest>()

            val fakeCloudTransport =
                object : CloudHttpTransport {
                    override fun streamAsk(request: CloudHttpRequest): Flow<CloudSseFrame> =
                        flow {
                            cloudRequests.add(request)
                            val askId = requireNotNull(request.fields["ask_id"])
                            val resp =
                                Response(
                                    responseId = "resp-cloud-$askId",
                                    askId = askId,
                                    nativeLanguage = LanguageCode.VI,
                                    targetLanguage = TargetLanguage.EN,
                                    processingMode = ProcessingMode.CLOUD,
                                    confidence = 0.96,
                                    isLowConfidence = false,
                                    modelVersion = "gemma4-cloud-v1",
                                    segments =
                                        listOf(
                                            ResponseSegment(0, LanguageCode.VI, "Đây là"),
                                            ResponseSegment(1, LanguageCode.EN, "ceramic mug"),
                                        ),
                                )
                            val cand =
                                CardCandidate(
                                    term = "ceramic mug",
                                    canonicalTerm = "ceramic mug",
                                    partOfSpeech = PartOfSpeech.NOUN,
                                    sense = "cốc sứ",
                                    phonetic = "/səˈræmɪk mʌɡ/",
                                    example =
                                        CardExample(
                                            target = "I love this ceramic mug.",
                                            native = "Tôi thích chiếc cốc sứ này.",
                                        ),
                                    topic = "daily",
                                    difficulty = Difficulty.A2,
                                    targetLanguage = TargetLanguage.EN,
                                    nativeLanguage = LanguageCode.VI,
                                    confidence = 0.96,
                                )
                            val sse =
                                buildString {
                                    append("event: response_complete\n")
                                    append("data: ${ContractCodec.encodeResponse(resp)}\n\n")
                                    append("event: card_candidates\n")
                                    append(
                                        """data: {"ask_id":"$askId","response_id":"resp-cloud-$askId","candidates":[${ContractCodec.encodeCardCandidate(
                                            cand,
                                        )}]}""",
                                    )
                                    append("\n\n")
                                }
                            CloudSseParser.parseRawSse(sse).forEach { emit(it) }
                        }

                    override suspend fun cancelAsk(request: CloudHttpRequest): CloudHttpResponse {
                        cloudRequests.add(request)
                        return CloudHttpResponse(200, """{"cancelled":true}""")
                    }

                    override suspend fun assessPronunciation(request: CloudHttpRequest): CloudHttpResponse {
                        cloudRequests.add(request)
                        return CloudHttpResponse(
                            200,
                            ContractCodec.encodePronunciationAssessment(
                                PronunciationAssessment(
                                    overall = 90.0,
                                    band = Band.GOOD,
                                    confidence = 0.94,
                                    modelVersion = "pam-cloud-v1",
                                    words =
                                        listOf(
                                            WordAssessment(
                                                text = "mug",
                                                score = 90.0,
                                                phonemes =
                                                    listOf(
                                                        PhonemeAssessment(expected = "m", heard = "m", score = 92.0),
                                                    ),
                                            ),
                                        ),
                                ),
                            ),
                        )
                    }
                }

            val fakeMomentsHttp =
                object : MomentsRawHttpClient {
                    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse {
                        momentsRequests.add(request)
                        return MomentsRawHttpResponse.Http(
                            statusCode = 201,
                            body =
                                """
                                {
                                  "access_token": "tok_live_123",
                                  "refresh_token": "ref_live_123",
                                  "expires_at_utc": "2026-12-06T00:00:00Z",
                                  "account": {
                                    "account_id": "acc_live_1",
                                    "display_name": "Lan",
                                    "discover_enabled": false,
                                    "circle_count": 0
                                  }
                                }
                                """.trimIndent(),
                        )
                    }
                }

            val config =
                WordwayEndpointConfig.fromRaw(
                    cloudBaseUrl = "https://cloud.wordway.app/api/cloud/v1",
                    momentsBaseUrl = "https://moments.wordway.app",
                    appVersion = "1.0.0",
                    attestationPlatform = "android",
                )
            val wiring =
                WordwayBackendWiring.build(
                    localEngine = local,
                    config = config,
                    cloudTransportFactory = { origin ->
                        capturedCloudOrigin = origin
                        fakeCloudTransport
                    },
                    momentsHttpClientFactory = { fakeMomentsHttp },
                    deviceIdProvider = { "22222222-2222-4222-8222-222222222222" },
                    attestationProvider =
                        object : AppAttestationProvider {
                            override suspend fun attestationToken(deviceId: String): String =
                                "ww-attest.0123456789abcdef0123456789abcdef"
                        },
                    clock = FakeClock(utcMs = 1_796_600_000_000L, tzOffsetMinutes = 420),
                )

            assertEquals("https://cloud.wordway.app", capturedCloudOrigin)
            assertIs<HybridEngine>(wiring.engine)
            assertIs<HttpMomentsTransport>(wiring.momentsTransport)

            val driver = createInMemorySqlDriver()
            driver.use {
                val core =
                    WordwayCore(
                        driver = it,
                        clock = FakeClock(utcMs = 1_796_600_000_000L, tzOffsetMinutes = 420),
                        engine = wiring.engine,
                        momentsTransport = wiring.momentsTransport,
                    )
                assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A2))

                // Default ProcessingMode stays OFFLINE -> zero Cloud HTTP calls!
                val offlineResult =
                    assertIs<AskSubmissionOutcome.Completed>(
                        assertIs<AskDirectSubmissionOutcome.Succeeded>(
                            core.ask.submitDirectAsk(
                                questionText = "Cái cốc này là gì?",
                                photoUri = "demo://photos/cup.jpg",
                            ),
                        ).outcome,
                    )
                assertEquals(ProcessingMode.OFFLINE, offlineResult.response.processingMode)
                assertTrue(cloudRequests.isEmpty())

                // Opt into Cloud Mode -> HybridEngine routes to CloudEngine hitting /api/cloud/v1/asks.
                core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                assertIs<LearnerMutationOutcome.Succeeded>(core.learner.setProcessingMode(ProcessingMode.CLOUD))
                val cloudResult =
                    assertIs<AskSubmissionOutcome.Completed>(
                        assertIs<AskDirectSubmissionOutcome.Succeeded>(
                            core.ask.submitDirectAsk(
                                questionText = "Cốc sứ tiếng Anh là gì?",
                                photoUri = "file:///tmp/mug.jpg",
                            ),
                        ).outcome,
                    )
                assertEquals(ProcessingMode.CLOUD, cloudResult.response.processingMode)
                assertEquals(1, cloudRequests.size)
                assertEquals("/api/cloud/v1/asks", cloudRequests.single().path)
                assertEquals("1.0.0", cloudRequests.single().headers["X-App-Version"])
                assertEquals(
                    "22222222-2222-4222-8222-222222222222",
                    cloudRequests.single().headers["X-Device-Id"],
                )
                assertEquals(
                    "android",
                    cloudRequests.single().headers[CloudEngine.HEADER_ATTESTATION_PLATFORM],
                )

                // Cloud PAM and Cancel requests also attach X-Attestation-Platform!
                assertIs<PronunciationAssessOutcome.Assessed>(
                    core.ask.assessPronunciation(
                        referenceTerm = "mug",
                        audioUri = "file:///tmp/mug.wav",
                        processingMode = ProcessingMode.CLOUD,
                    ),
                )
                wiring.cloudEngine?.cancelAsk("ask-cancel-check")
                assertEquals(3, cloudRequests.size)
                assertTrue(
                    cloudRequests.all { it.headers[CloudEngine.HEADER_ATTESTATION_PLATFORM] == "android" },
                    "Every Cloud HTTP request (ask, pronunciation, cancel) must send X-Attestation-Platform",
                )

                // Moments uses HttpMomentsTransport hitting https://moments.wordway.app/api/moments/v1/accounts.
                val account =
                    assertIs<MomentsAccountOutcome.Connected>(
                        core.moments.createAccount(
                            provider = MomentAuthProvider.APPLE,
                            providerToken = "apple-id-token",
                            displayName = "Lan",
                            dateOfBirth = "1998-06-20",
                            ageAttested16Plus = true,
                        ),
                    ).account
                assertEquals("acc_live_1", account.accountId)
                assertEquals(1, momentsRequests.size)
                assertEquals(
                    "https://moments.wordway.app/api/moments/v1/accounts",
                    momentsRequests.single().url,
                )
                core.close()
            }
        }

    @Test
    fun `publishPublicMoment PUTs blurred photo bytes to presigned URL before POST moments`() =
        runTest {
            val sequence = mutableListOf<String>()
            var capturedPutUrl: String? = null
            var capturedPutContentType: String? = null
            var capturedPutBytes: ByteArray? = null
            var capturedPutHeaders: Map<String, String> = emptyMap()
            var nextUploadUrl = "https://r2.wordway.app/wordway-media/moments/acc_1/p1.jpg?X-Amz-Signature=abc"
            var nextPutStatusCode = 200

            val fakeMomentsHttp =
                object : MomentsRawHttpClient {
                    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse {
                        sequence.add("${request.method} ${request.url}")
                        return when {
                            request.url.endsWith("/accounts") ->
                                MomentsRawHttpResponse.Http(
                                    201,
                                    """
                                    {
                                      "access_token": "tok_pub",
                                      "refresh_token": "ref_pub",
                                      "expires_at_utc": "2026-12-06T00:00:00Z",
                                      "account": {
                                        "account_id": "acc_1",
                                        "display_name": "Lan",
                                        "discover_enabled": true,
                                        "circle_count": 0
                                      }
                                    }
                                    """.trimIndent(),
                                )
                            request.url.endsWith("/media/uploads") ->
                                MomentsRawHttpResponse.Http(
                                    201,
                                    """
                                    {
                                      "media_key": "moments/acc_1/p1.jpg",
                                      "upload_url": "$nextUploadUrl",
                                      "expires_at_utc": "2026-12-05T13:00:00Z"
                                    }
                                    """.trimIndent(),
                                )
                            request.url.endsWith("/moments") ->
                                MomentsRawHttpResponse.Http(
                                    201,
                                    """
                                    {
                                      "moment_id": "mom_1",
                                      "sender_account_id": "acc_1",
                                      "sender_display_name": "Lan",
                                      "visibility": "PUBLIC",
                                      "term": "espresso",
                                      "sense": "cà phê espresso",
                                      "part_of_speech": "noun",
                                      "phonetic": "/ɛˈsprɛs.oʊ/",
                                      "topic": "cafe",
                                      "difficulty": "A2",
                                      "target_language": "en",
                                      "native_language": "vi",
                                      "photo_url": "https://cdn.wordway.app/moments/acc_1/p1.jpg",
                                      "moderation_status": "APPROVED",
                                      "is_official_seed": false
                                    }
                                    """.trimIndent(),
                                )
                            else -> MomentsRawHttpResponse.Http(404, """{"code":"NOT_FOUND","message":"Not found"}""")
                        }
                    }

                    override suspend fun uploadPresignedPhoto(
                        uploadUrl: String,
                        contentType: String,
                        bytes: ByteArray,
                        headers: Map<String, String>,
                    ): MomentsRawHttpResponse {
                        sequence.add("PUT $uploadUrl")
                        capturedPutUrl = uploadUrl
                        capturedPutContentType = contentType
                        capturedPutBytes = bytes.copyOf()
                        capturedPutHeaders = headers
                        return if (nextPutStatusCode in 200..299) {
                            MomentsRawHttpResponse.Http(nextPutStatusCode, "")
                        } else {
                            MomentsRawHttpResponse.Http(
                                nextPutStatusCode,
                                """{"code":"FORBIDDEN","message":"Presigned upload rejected"}""",
                            )
                        }
                    }
                }

            val transport =
                HttpMomentsTransport(
                    baseUrl = "https://moments.wordway.app/api/moments/v1",
                    httpClient = fakeMomentsHttp,
                    nowProvider = { 1_796_600_000_000L },
                )

            val driver = createInMemorySqlDriver()
            driver.use {
                val core =
                    WordwayCore(
                        driver = it,
                        clock = FakeClock(utcMs = 1_796_600_000_000L, tzOffsetMinutes = 420),
                        engine = LocalEngine.demo(),
                        momentsTransport = transport,
                    )
                assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A2))
                assertIs<MomentsAccountOutcome.Connected>(
                    core.moments.createAccount(
                        provider = MomentAuthProvider.EMAIL_OTP,
                        providerToken = "lan@wordway.app",
                        displayName = "Lan",
                        dateOfBirth = "1998-06-20",
                        ageAttested16Plus = true,
                    ),
                )

                val savedOutcome =
                    assertIs<CardSaveOutcome.Saved>(
                        core.cards.saveCandidate(
                            candidate =
                                CardCandidate(
                                    term = "espresso",
                                    canonicalTerm = "espresso",
                                    partOfSpeech = PartOfSpeech.NOUN,
                                    sense = "cà phê espresso",
                                    phonetic = "/ɛˈsprɛs.oʊ/",
                                    example = CardExample("One espresso, please.", "Cho một ly espresso."),
                                    topic = "cafe",
                                    difficulty = Difficulty.A2,
                                    targetLanguage = TargetLanguage.EN,
                                    nativeLanguage = LanguageCode.VI,
                                    confidence = 0.95,
                                ),
                            photoUri = "file:///tmp/blurred.jpg",
                        ),
                    ).outcome
                val cardId =
                    when (savedOutcome) {
                        is com.wordway.shared.core.cards.SaveCardOutcome.Created -> savedOutcome.card.id
                        else -> error("Expected newly created card")
                    }

                val realPhotoBytes = ByteArray(2_048) { idx -> (idx * 31 + 7).toByte() }
                val photoPayload =
                    SquarePhotoPayload(
                        localUri = "file:///tmp/blurred.jpg",
                        contentType = "image/jpeg",
                        widthPx = 1080,
                        heightPx = 1080,
                        byteSize = realPhotoBytes.size,
                        sha256 = "a".repeat(64),
                        exifStripped = true,
                        facePlateBlurApplied = true,
                        photoBytes = realPhotoBytes,
                    )

                sequence.clear()
                assertIs<PublishPublicMomentOutcome.Published>(
                    core.moments.publishPublicMoment(cardId = cardId, photo = photoPayload),
                )

                assertEquals(
                    listOf(
                        "POST https://moments.wordway.app/api/moments/v1/media/uploads",
                        "PUT https://r2.wordway.app/wordway-media/moments/acc_1/p1.jpg?X-Amz-Signature=abc",
                        "POST https://moments.wordway.app/api/moments/v1/moments",
                    ),
                    sequence,
                )
                assertEquals(
                    "https://r2.wordway.app/wordway-media/moments/acc_1/p1.jpg?X-Amz-Signature=abc",
                    capturedPutUrl,
                )
                assertEquals("image/jpeg", capturedPutContentType)
                assertEquals("a".repeat(64), capturedPutHeaders["x-amz-content-sha256"])
                assertContentEquals(realPhotoBytes, capturedPutBytes)

                // Synthetic local:// or demo:// upload URLs skip binary PUT gracefully
                sequence.clear()
                capturedPutUrl = null
                nextUploadUrl = "local://moments/acc_1/p1.jpg"
                assertIs<PublishPublicMomentOutcome.Published>(
                    core.moments.publishPublicMoment(cardId = cardId, photo = photoPayload),
                )
                assertEquals(
                    listOf(
                        "POST https://moments.wordway.app/api/moments/v1/media/uploads",
                        "POST https://moments.wordway.app/api/moments/v1/moments",
                    ),
                    sequence,
                )
                assertNull(capturedPutUrl)

                sequence.clear()
                capturedPutUrl = null
                nextUploadUrl = "demo://moments/acc_1/p1.jpg"
                assertIs<PublishPublicMomentOutcome.Published>(
                    core.moments.publishPublicMoment(cardId = cardId, photo = photoPayload),
                )
                assertEquals(
                    listOf(
                        "POST https://moments.wordway.app/api/moments/v1/media/uploads",
                        "POST https://moments.wordway.app/api/moments/v1/moments",
                    ),
                    sequence,
                )
                assertNull(capturedPutUrl)

                // If presigned HTTP PUT fails (e.g. HTTP 403), client aborts and NEVER calls POST /moments!
                sequence.clear()
                nextUploadUrl = "https://r2.wordway.app/wordway-media/moments/acc_1/p1.jpg?X-Amz-Signature=expired"
                nextPutStatusCode = 403
                val failedUpload = core.moments.publishPublicMoment(cardId = cardId, photo = photoPayload)
                assertIs<PublishPublicMomentOutcome.Failed>(failedUpload)
                assertEquals(
                    listOf(
                        "POST https://moments.wordway.app/api/moments/v1/media/uploads",
                        "PUT https://r2.wordway.app/wordway-media/moments/acc_1/p1.jpg?X-Amz-Signature=expired",
                    ),
                    sequence,
                )
                core.close()
            }
        }
}
