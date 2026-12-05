package com.wordway.shared.core

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.ContractCodec
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.Response
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.core.engine.AppAttestationProvider
import com.wordway.shared.core.engine.AskSubmissionOutcome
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
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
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
        assertEquals(WordwayEndpointConfig.DEFAULT_APP_VERSION, offlineDefaults.appVersion)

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
            )
        assertEquals("https://cloud.wordway.app", normalizedFromPrefixed.cloudBaseUrl)
        assertEquals("https://moments.wordway.app/api/moments/v1", normalizedFromPrefixed.momentsBaseUrl)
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
                val vm = WordwayViewModel(core)
                vm.createTrack(TargetLanguage.EN, Level.A2)

                // Offline-first default works out of the box without any backend server.
                assertEquals(ProcessingMode.OFFLINE, vm.uiState.value.processingMode)
                val askOutcome =
                    assertIs<AskSubmissionOutcome.Completed>(
                        vm
                            .submitAsk(
                                questionText = "Cái cốc này tiếng Anh là gì?",
                                photoUri = "demo://photos/cup.jpg",
                            ).getOrThrow(),
                    )
                assertEquals(ProcessingMode.OFFLINE, askOutcome.response.processingMode)

                // Demo Moments transport works out of the box without any backend server.
                val account =
                    vm
                        .createMomentsAccount(
                            provider = MomentAuthProvider.EMAIL_OTP,
                            providerToken = "demo@wordway.app",
                            displayName = "Minh",
                            dateOfBirth = "2000-01-15",
                            ageAttested16Plus = true,
                        ).getOrThrow()
                assertTrue(account.isSignedIn)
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

                    override suspend fun cancelAsk(request: CloudHttpRequest): CloudHttpResponse =
                        CloudHttpResponse(200, """{"cancelled":true}""")

                    override suspend fun assessPronunciation(request: CloudHttpRequest): CloudHttpResponse =
                        CloudHttpResponse(200, "{}")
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
                val vm = WordwayViewModel(core)
                vm.createTrack(TargetLanguage.EN, Level.A2)

                // Default ProcessingMode stays OFFLINE -> zero Cloud HTTP calls!
                val offlineResult =
                    assertIs<AskSubmissionOutcome.Completed>(
                        vm
                            .submitAsk(
                                questionText = "Cái cốc này là gì?",
                                photoUri = "demo://photos/cup.jpg",
                            ).getOrThrow(),
                    )
                assertEquals(ProcessingMode.OFFLINE, offlineResult.response.processingMode)
                assertTrue(cloudRequests.isEmpty())

                // Opt into Cloud Mode -> HybridEngine routes to CloudEngine hitting /api/cloud/v1/asks.
                vm.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                vm.selectProcessingMode(ProcessingMode.CLOUD)
                val cloudResult =
                    assertIs<AskSubmissionOutcome.Completed>(
                        vm
                            .submitAsk(
                                questionText = "Cốc sứ tiếng Anh là gì?",
                                photoUri = "file:///tmp/mug.jpg",
                            ).getOrThrow(),
                    )
                assertEquals(ProcessingMode.CLOUD, cloudResult.response.processingMode)
                assertEquals(1, cloudRequests.size)
                assertEquals("/api/cloud/v1/asks", cloudRequests.single().path)
                assertEquals("1.0.0", cloudRequests.single().headers["X-App-Version"])
                assertEquals(
                    "22222222-2222-4222-8222-222222222222",
                    cloudRequests.single().headers["X-Device-Id"],
                )

                // Moments uses HttpMomentsTransport hitting https://moments.wordway.app/api/moments/v1/accounts.
                val account =
                    vm
                        .createMomentsAccount(
                            provider = MomentAuthProvider.APPLE,
                            providerToken = "apple-id-token",
                            displayName = "Lan",
                            dateOfBirth = "1998-06-20",
                            ageAttested16Plus = true,
                        ).getOrThrow()
                assertEquals("acc_live_1", account.accountId)
                assertEquals(1, momentsRequests.size)
                assertEquals(
                    "https://moments.wordway.app/api/moments/v1/accounts",
                    momentsRequests.single().url,
                )
            }
        }
}
