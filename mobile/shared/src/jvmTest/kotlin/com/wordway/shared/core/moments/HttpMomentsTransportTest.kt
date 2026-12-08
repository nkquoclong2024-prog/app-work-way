package com.wordway.shared.core.moments

import com.wordway.shared.core.FakeClock
import com.wordway.shared.core.Level
import com.wordway.shared.core.MomentsAccountOutcome
import com.wordway.shared.core.MomentsInboxOutcome
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.TrackMutationOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HttpMomentsTransportTest {
    private val sampleSha = "a".repeat(64)

    private fun samplePhoto(bytes: ByteArray = ByteArray(1_024) { 1 }): SquarePhotoPayload =
        SquarePhotoPayload(
            localUri = "file:///tmp/photo.webp",
            contentType = "image/webp",
            widthPx = 1080,
            heightPx = 1080,
            byteSize = bytes.size,
            sha256 = sampleSha,
            exifStripped = true,
            facePlateBlurApplied = true,
            photoBytes = bytes,
        )

    @Test
    fun parsesIso8601UtcTimestampsAcrossEndpointsAndExpiresHttpDirectMomentsOnSchedule() =
        runTest {
            val nowMs = 1_796_515_200_000L // 2026-12-06T00:00:00Z
            val expectedCreatedMs = 1_796_428_800_000L // 2026-12-05T00:00:00Z
            val expectedActiveExpiresMs = 1_796_601_600_500L // 2026-12-07T00:00:00.500Z
            val expectedSessionExpiresMs = 1_796_601_600_000L // 2026-12-07T00:00:00Z
            val expectedInviteExpiresMs = 1_797_120_000_000L // 2026-12-13T00:00:00Z
            val expectedUploadExpiresMs = 1_796_516_100_000L // 2026-12-06T00:15:00Z
            val expectedApprovedMs = 1_796_472_000_000L // 2026-12-05T12:00:00Z
            val expectedSavedMs = 1_796_515_260_000L // 2026-12-06T00:01:00Z

            val client =
                object : MomentsRawHttpClient {
                    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse =
                        when {
                            request.url.endsWith("/accounts") ->
                                MomentsRawHttpResponse.Http(
                                    201,
                                    """
                                    {
                                      "access_token": "tok_1",
                                      "refresh_token": "ref_1",
                                      "expires_at_utc": "2026-12-07T00:00:00Z",
                                      "account": {
                                        "account_id": "acc_me",
                                        "display_name": "An",
                                        "discover_enabled": true,
                                        "circle_count": 1
                                      }
                                    }
                                    """.trimIndent(),
                                )
                            request.url.endsWith("/friends/invites") ->
                                MomentsRawHttpResponse.Http(
                                    201,
                                    """
                                    {
                                      "invite_code": "ww-123456",
                                      "invite_url": "https://wordway.app/invite/ww-123456",
                                      "expires_at_utc": "2026-12-13T00:00:00Z"
                                    }
                                    """.trimIndent(),
                                )
                            request.url.endsWith("/friends") ->
                                MomentsRawHttpResponse.Http(
                                    200,
                                    """
                                    {
                                      "items": [
                                        {
                                          "friendship_id": "fs-1",
                                          "friend_account_id": "acc_friend",
                                          "friend_display_name": "Lan",
                                          "created_at_utc": "2026-12-05T00:00:00Z"
                                        }
                                      ]
                                    }
                                    """.trimIndent(),
                                )
                            request.url.endsWith("/media/uploads") ->
                                MomentsRawHttpResponse.Http(
                                    201,
                                    """
                                    {
                                      "media_key": "moments/k1.webp",
                                      "upload_url": "local://moments/k1.webp",
                                      "expires_at_utc": "2026-12-06T00:15:00Z"
                                    }
                                    """.trimIndent(),
                                )
                            request.url.endsWith("/moments/inbox") ->
                                MomentsRawHttpResponse.Http(
                                    200,
                                    """
                                    {
                                      "items": [
                                        {
                                          "moment_id": "mom-active",
                                          "sender_account_id": "acc_friend",
                                          "sender_display_name": "Lan",
                                          "visibility": "DIRECT",
                                          "term": "espresso",
                                          "sense": "cà phê espresso",
                                          "part_of_speech": "noun",
                                          "phonetic": "/ɛˈsprɛs.oʊ/",
                                          "topic": "cafe",
                                          "difficulty": "A2",
                                          "target_language": "en",
                                          "native_language": "vi",
                                          "photo_url": "https://cdn.wordway.app/a.webp",
                                          "moderation_status": "APPROVED",
                                          "is_official_seed": false,
                                          "created_at_utc": "2026-12-05T00:00:00Z",
                                          "expires_at_utc": "2026-12-07T00:00:00.500Z"
                                        },
                                        {
                                          "moment_id": "mom-expired",
                                          "sender_account_id": "acc_friend",
                                          "sender_display_name": "Lan",
                                          "visibility": "DIRECT",
                                          "term": "latte",
                                          "sense": "cà phê sữa",
                                          "part_of_speech": "noun",
                                          "phonetic": "/ˈlɑː.teɪ/",
                                          "topic": "cafe",
                                          "difficulty": "A1",
                                          "target_language": "en",
                                          "native_language": "vi",
                                          "photo_url": "https://cdn.wordway.app/b.webp",
                                          "moderation_status": "APPROVED",
                                          "is_official_seed": false,
                                          "created_at_utc": "2026-12-04T00:00:00Z",
                                          "expires_at_utc": "2026-12-05T23:59:59Z"
                                        }
                                      ]
                                    }
                                    """.trimIndent(),
                                )
                            request.url.endsWith("/moments/sent") ->
                                MomentsRawHttpResponse.Http(
                                    200,
                                    """
                                    {
                                      "items": [
                                        {
                                          "moment": {
                                            "moment_id": "mom-sent-1",
                                            "sender_account_id": "acc_me",
                                            "sender_display_name": "An",
                                            "visibility": "PUBLIC",
                                            "term": "croissant",
                                            "sense": "bánh sừng bò",
                                            "part_of_speech": "noun",
                                            "phonetic": "/krwɑːˈsɒ̃/",
                                            "topic": "food",
                                            "difficulty": "A2",
                                            "target_language": "fr",
                                            "native_language": "vi",
                                            "photo_url": "https://cdn.wordway.app/c.webp",
                                            "moderation_status": "APPROVED",
                                            "is_official_seed": false,
                                            "created_at_utc": "2026-12-05T00:00:00Z",
                                            "expires_at_utc": null
                                          },
                                          "save_count": 1,
                                          "saved_by_friends": [
                                            {
                                              "account_id": "acc_friend",
                                              "display_name": "Lan",
                                              "saved_at_utc": "2026-12-06T00:01:00Z"
                                            }
                                          ]
                                        }
                                      ]
                                    }
                                    """.trimIndent(),
                                )
                            request.url.endsWith("/saves") ->
                                MomentsRawHttpResponse.Http(
                                    200,
                                    """{"moment_id":"mom-active","saved":true,"saved_at_utc":"2026-12-06T00:01:00Z"}""",
                                )
                            request.url.contains("/discover?") ->
                                MomentsRawHttpResponse.Http(
                                    200,
                                    """
                                    {
                                      "items": [
                                        {
                                          "moment_id": "disc-1",
                                          "sender_display_name": "Từ Wordway",
                                          "term": "baguette",
                                          "sense": "bánh mì Pháp",
                                          "part_of_speech": "noun",
                                          "phonetic": "/ba.ɡɛt/",
                                          "topic": "food",
                                          "difficulty": "A1",
                                          "target_language": "fr",
                                          "native_language": "vi",
                                          "photo_url": "https://cdn.wordway.app/d.webp",
                                          "is_official_seed": true,
                                          "approved_at_utc": "2026-12-05T19:00:00+07:00",
                                          "save_count": 4
                                        }
                                      ],
                                      "has_more": false
                                    }
                                    """.trimIndent(),
                                )
                            else -> MomentsRawHttpResponse.Http(404, """{"code":"NOT_FOUND","message":"Missing"}""")
                        }
                }

            val clock = FakeClock(utcMs = nowMs)
            val transport =
                HttpMomentsTransport(
                    baseUrl = "https://moments.wordway.app/api/moments/v1",
                    httpClient = client,
                    nowProvider = { clock.utcMs },
                )

            val session =
                assertIs<MomentsTransportResult.Success<MomentsSessionPayload>>(
                    transport.createAccount(
                        provider = MomentAuthProvider.EMAIL_OTP,
                        providerToken = "tok",
                        displayName = "An",
                        dateOfBirth = "1999-01-01",
                        ageAttested16Plus = true,
                    ),
                ).value
            assertEquals(expectedSessionExpiresMs, session.expiresAtUtcMs)
            assertEquals("ref_1", session.refreshToken)

            val invite =
                assertIs<MomentsTransportResult.Success<FriendInvite>>(
                    transport.createFriendInvite("tok_1"),
                ).value
            assertEquals(expectedInviteExpiresMs, invite.expiresAtUtcMs)

            val friends =
                assertIs<MomentsTransportResult.Success<List<CircleFriend>>>(
                    transport.listFriends("tok_1"),
                ).value
            assertEquals(expectedCreatedMs, friends.single().createdAtUtcMs)

            val upload =
                assertIs<MomentsTransportResult.Success<MediaUploadTicket>>(
                    transport.requestMediaUpload("tok_1", samplePhoto()),
                ).value
            assertEquals(expectedUploadExpiresMs, upload.expiresAtUtcMs)

            val sent =
                assertIs<MomentsTransportResult.Success<List<SentMomentItem>>>(
                    transport.listSentMoments("tok_1"),
                ).value
            assertEquals(expectedCreatedMs, sent.single().moment.createdAtUtcMs)
            assertNull(sent.single().moment.expiresAtUtcMs)
            assertEquals(
                expectedSavedMs,
                sent
                    .single()
                    .savedByFriends
                    .single()
                    .savedAtUtcMs,
            )

            val savedAt =
                assertIs<MomentsTransportResult.Success<Long>>(
                    transport.recordMomentSave("tok_1", "mom-active"),
                ).value
            assertEquals(expectedSavedMs, savedAt)

            val discover =
                assertIs<MomentsTransportResult.Success<DiscoverBatchPage>>(
                    transport.fetchDiscoverBatch("tok_1", TargetLanguage.FR),
                ).value
            assertEquals(expectedApprovedMs, discover.items.single().approvedAtUtcMs)

            // Seam 1: expired HTTP DirectMoment is filtered out by local inbox expiry on schedule!
            createInMemorySqlDriver().use { driver ->
                WordwayCore(driver = driver, clock = clock, momentsTransport = transport).use { core ->
                    assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A2))
                    assertIs<MomentsAccountOutcome.Connected>(
                        core.moments.createAccount(
                            provider = MomentAuthProvider.EMAIL_OTP,
                            providerToken = "tok",
                            displayName = "An",
                            dateOfBirth = "1999-01-01",
                            ageAttested16Plus = true,
                        ),
                    )
                    val loaded = assertIs<MomentsInboxOutcome.Loaded>(core.moments.refreshInbox()).moments
                    assertEquals(listOf("mom-active"), loaded.map { it.momentId })
                    assertEquals(expectedCreatedMs, loaded.single().createdAtUtcMs)
                    assertEquals(expectedActiveExpiresMs, loaded.single().expiresAtUtcMs)

                    // Advance past mom-active's expires_at_utc -> expires locally without needing a server call
                    clock.advanceDays(2)
                    assertTrue(core.moments.refreshInbox() is MomentsInboxOutcome.Loaded)
                    assertTrue(core.moments.inboxMoments().isEmpty())
                }
            }
        }

    @Test
    fun uploadSquarePhotoAcceptsExplicitLocalOrDemoAndFailsClosedOnBlankOrMalformedUrls() =
        runTest {
            var putCalls = 0
            val client =
                object : MomentsRawHttpClient {
                    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse =
                        MomentsRawHttpResponse.Http(200, "{}")

                    override suspend fun uploadPresignedPhoto(
                        uploadUrl: String,
                        contentType: String,
                        bytes: ByteArray,
                        headers: Map<String, String>,
                    ): MomentsRawHttpResponse {
                        putCalls += 1
                        return MomentsRawHttpResponse.Http(200, "")
                    }
                }
            val transport = HttpMomentsTransport("https://moments.wordway.app/api/moments/v1", client)
            val photo = samplePhoto()

            // Explicit local:// and demo:// skip HTTP PUT
            for (demoUrl in listOf("local://moments/1.webp", "demo://moments/1.webp", "LOCAL://moments/2.webp")) {
                val res =
                    transport.uploadSquarePhoto(
                        ticket = MediaUploadTicket("k", demoUrl, 1_000L),
                        photo = photo,
                    )
                assertIs<MomentsTransportResult.Success<Unit>>(res, "Expected success for $demoUrl")
            }
            assertEquals(0, putCalls)

            // Blank or malformed / non-HTTP(S) schemes must fail closed with InvalidMedia
            val invalidUrls =
                listOf(
                    "",
                    "   ",
                    "ftp://files.wordway.app/upload.webp",
                    "file:///etc/passwd",
                    "javascript:alert(1)",
                    "https://",
                    "not-a-url",
                )
            for (badUrl in invalidUrls) {
                val res =
                    transport.uploadSquarePhoto(
                        ticket = MediaUploadTicket("k", badUrl, 1_000L),
                        photo = photo,
                    )
                val fail = assertIs<MomentsTransportResult.Failure>(res, "Expected failure for '$badUrl'")
                val invalidMedia = assertIs<MomentsTransportFailure.InvalidMedia>(fail.failure)
                assertEquals("INVALID_UPLOAD_URL", invalidMedia.code)
            }
            assertEquals(0, putCalls)
        }

    @Test
    fun uploadSquarePhotoSendsLowercaseAmzContentSha256HeaderAndStripsAuthorization() =
        runTest {
            val capturedRequests = mutableListOf<MomentsRawHttpRequest>()
            val client =
                object : MomentsRawHttpClient {
                    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse {
                        capturedRequests.add(request)
                        return MomentsRawHttpResponse.Http(200, "")
                    }
                }
            val transport = HttpMomentsTransport("https://moments.wordway.app/api/moments/v1", client)
            val upperDigest = "  " + "A1B2C3D4".repeat(8) + "  "
            val photoWithDigest = samplePhoto().copy(sha256 = upperDigest)

            val okWithDigest =
                transport.uploadSquarePhoto(
                    ticket =
                        MediaUploadTicket(
                            mediaKey = "moments/acc-1/pic.webp",
                            uploadUrl = "https://r2.wordway.app/bucket/moments/acc-1/pic.webp?X-Amz-Signature=deadbeef",
                            expiresAtUtcMs = 1_000L,
                        ),
                    photo = photoWithDigest,
                )
            assertIs<MomentsTransportResult.Success<Unit>>(okWithDigest)
            assertEquals(1, capturedRequests.size)
            val signedPut = capturedRequests.single()
            assertEquals("PUT", signedPut.method)
            assertEquals("image/webp", signedPut.headers["Content-Type"])
            assertEquals("a1b2c3d4".repeat(8), signedPut.headers["x-amz-content-sha256"])
            assertNull(signedPut.headers["Authorization"])

            // Blank sha256 omits x-amz-content-sha256 while preserving Content-Type;
            // explicit extra Authorization / duplicate Content-Type headers are stripped cleanly.
            capturedRequests.clear()
            val okBlankDigest =
                transport.uploadSquarePhoto(
                    ticket =
                        MediaUploadTicket(
                            mediaKey = "moments/acc-1/pic2.webp",
                            uploadUrl = "https://r2.wordway.app/bucket/moments/acc-1/pic2.webp?sig=deadbeef",
                            expiresAtUtcMs = 1_000L,
                        ),
                    photo = samplePhoto().copy(sha256 = "   "),
                )
            assertIs<MomentsTransportResult.Success<Unit>>(okBlankDigest)
            val blankPut = capturedRequests.single()
            assertEquals("image/webp", blankPut.headers["Content-Type"])
            assertNull(blankPut.headers["x-amz-content-sha256"])

            capturedRequests.clear()
            val sanitized =
                transport.uploadSquarePhoto(
                    uploadUrl = "https://r2.wordway.app/bucket/moments/acc-1/pic3.webp",
                    contentType = "image/jpeg",
                    bytes = byteArrayOf(1, 2, 3),
                    headers =
                        mapOf(
                            "Authorization" to "Bearer must-not-leak",
                            "content-type" to "text/plain",
                            "x-amz-content-sha256" to "c".repeat(64),
                        ),
                )
            assertIs<MomentsTransportResult.Success<Unit>>(sanitized)
            val sanitizedPut = capturedRequests.single()
            assertEquals("image/jpeg", sanitizedPut.headers["Content-Type"])
            assertEquals("c".repeat(64), sanitizedPut.headers["x-amz-content-sha256"])
            assertNull(sanitizedPut.headers["Authorization"])
            assertNull(sanitizedPut.headers["content-type"])
        }

    @Test
    fun unknownWireEnumsReturnDecodeErrorInsteadOfThrowingUncaughtIllegalArgumentException() =
        runTest {
            val payloads =
                listOf(
                    "unknown visibility" to
                        """{"items":[{"moment_id":"m1","sender_display_name":"Lan","visibility":"FUTURE_MODE","term":"tea","sense":"trà","part_of_speech":"noun","phonetic":"/tiː/","topic":"cafe","difficulty":"A1","target_language":"en","native_language":"vi","photo_url":"https://cdn.wordway.app/1.webp","moderation_status":"APPROVED"}]}""",
                    "unknown part_of_speech" to
                        """{"items":[{"moment_id":"m1","sender_display_name":"Lan","visibility":"DIRECT","term":"tea","sense":"trà","part_of_speech":"gerund","phonetic":"/tiː/","topic":"cafe","difficulty":"A1","target_language":"en","native_language":"vi","photo_url":"https://cdn.wordway.app/1.webp","moderation_status":"APPROVED"}]}""",
                    "unknown difficulty" to
                        """{"items":[{"moment_id":"m1","sender_display_name":"Lan","visibility":"DIRECT","term":"tea","sense":"trà","part_of_speech":"noun","phonetic":"/tiː/","topic":"cafe","difficulty":"Z9","target_language":"en","native_language":"vi","photo_url":"https://cdn.wordway.app/1.webp","moderation_status":"APPROVED"}]}""",
                    "unknown target_language" to
                        """{"items":[{"moment_id":"m1","sender_display_name":"Lan","visibility":"DIRECT","term":"tea","sense":"trà","part_of_speech":"noun","phonetic":"/tiː/","topic":"cafe","difficulty":"A1","target_language":"es","native_language":"vi","photo_url":"https://cdn.wordway.app/1.webp","moderation_status":"APPROVED"}]}""",
                    "unknown moderation_status" to
                        """{"items":[{"moment_id":"m1","sender_display_name":"Lan","visibility":"DIRECT","term":"tea","sense":"trà","part_of_speech":"noun","phonetic":"/tiː/","topic":"cafe","difficulty":"A1","target_language":"en","native_language":"vi","photo_url":"https://cdn.wordway.app/1.webp","moderation_status":"ESCALATED"}]}""",
                    "malformed created_at_utc" to
                        """{"items":[{"moment_id":"m1","sender_display_name":"Lan","visibility":"DIRECT","term":"tea","sense":"trà","part_of_speech":"noun","phonetic":"/tiː/","topic":"cafe","difficulty":"A1","target_language":"en","native_language":"vi","photo_url":"https://cdn.wordway.app/1.webp","moderation_status":"APPROVED","created_at_utc":"not-a-timestamp"}]}""",
                )

            for ((label, body) in payloads) {
                val client =
                    object : MomentsRawHttpClient {
                        override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse =
                            MomentsRawHttpResponse.Http(200, body)
                    }
                val transport = HttpMomentsTransport("https://moments.wordway.app/api/moments/v1", client)
                val res = transport.listInboxMoments("tok")
                val failure = assertIs<MomentsTransportResult.Failure>(res, "Case '$label' must return Failure")
                val apiError = assertIs<MomentsTransportFailure.ApiError>(failure.failure)
                assertEquals("DECODE_ERROR", apiError.code, "Case '$label' must map to DECODE_ERROR")
            }

            // Also verify Discover unknown enum returns DECODE_ERROR
            val discoverClient =
                object : MomentsRawHttpClient {
                    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse =
                        MomentsRawHttpResponse.Http(
                            200,
                            """{"items":[{"moment_id":"d1","sender_display_name":"Lan","term":"tea","sense":"trà","part_of_speech":"invalid_pos","phonetic":"/tiː/","topic":"cafe","difficulty":"A1","target_language":"en","native_language":"vi","photo_url":"https://cdn.wordway.app/1.webp","is_official_seed":false,"save_count":1}]}""",
                        )
                }
            val discoverRes =
                HttpMomentsTransport("https://moments.wordway.app/api/moments/v1", discoverClient)
                    .fetchDiscoverBatch("tok", TargetLanguage.EN)
            val discoverErr =
                assertIs<MomentsTransportFailure.ApiError>(
                    assertIs<MomentsTransportResult.Failure>(discoverRes).failure,
                )
            assertEquals("DECODE_ERROR", discoverErr.code)
        }

    @Test
    fun percentEncodesPathSegmentsAndQueryParameters() =
        runTest {
            val capturedUrls = mutableListOf<String>()
            val client =
                object : MomentsRawHttpClient {
                    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse {
                        capturedUrls.add(request.url)
                        return when {
                            request.url.contains("/accept") ->
                                MomentsRawHttpResponse.Http(
                                    200,
                                    """{"friendship_id":"f1","friend_account_id":"a1","friend_display_name":"Lan","created_at_utc":"2026-12-05T00:00:00Z"}""",
                                )
                            request.method == "PATCH" ->
                                MomentsRawHttpResponse.Http(
                                    200,
                                    """{"moment_id":"m1","sender_display_name":"Lan","visibility":"DIRECT","term":"tea","sense":"trà","part_of_speech":"noun","phonetic":"/tiː/","topic":"cafe","difficulty":"A1","target_language":"en","native_language":"vi","photo_url":"https://cdn.wordway.app/1.webp","moderation_status":"APPROVED","created_at_utc":"2026-12-05T00:00:00Z","expires_at_utc":"2026-12-12T00:00:00Z"}""",
                                )
                            request.url.contains("/discover?") ->
                                MomentsRawHttpResponse.Http(200, """{"items":[],"has_more":false}""")
                            else -> MomentsRawHttpResponse.Http(204, "")
                        }
                    }
                }
            val transport = HttpMomentsTransport("https://moments.wordway.app/api/moments/v1", client)

            transport.acceptFriendInvite("tok", "code/a?b=1&c#d")
            transport.removeFriend("tok", "acc/1?admin=true")
            transport.updateMomentTtl("tok", "mom/1 2", DirectMomentTtl.DAYS_7)
            transport.withdrawMoment("tok", "mom#9/x")
            transport.recordMomentSave("tok", "mom?x=1")
            transport.fetchDiscoverBatch("tok", TargetLanguage.EN, cursor = "2026-12-05T12:00:00Z|a+b&limit=999")

            assertEquals(
                listOf(
                    "https://moments.wordway.app/api/moments/v1/friends/invites/code%2Fa%3Fb%3D1%26c%23d/accept",
                    "https://moments.wordway.app/api/moments/v1/friends/acc%2F1%3Fadmin%3Dtrue",
                    "https://moments.wordway.app/api/moments/v1/moments/mom%2F1%202",
                    "https://moments.wordway.app/api/moments/v1/moments/mom%239%2Fx",
                    "https://moments.wordway.app/api/moments/v1/moments/mom%3Fx%3D1/saves",
                    "https://moments.wordway.app/api/moments/v1/discover?targetLanguage=en&limit=50&cursor=2026-12-05T12%3A00%3A00Z%7Ca%2Bb%26limit%3D999",
                ),
                capturedUrls,
            )
        }
}
