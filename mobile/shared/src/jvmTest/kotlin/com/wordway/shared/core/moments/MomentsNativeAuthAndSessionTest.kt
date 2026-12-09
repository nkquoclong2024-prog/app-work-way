package com.wordway.shared.core.moments

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.CardSaveOutcome
import com.wordway.shared.core.CircleFriendOutcome
import com.wordway.shared.core.CircleSyncOutcome
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.DiscoverFeedOutcome
import com.wordway.shared.core.DiscoverToggleOutcome
import com.wordway.shared.core.EmailOtpChallengeOutcome
import com.wordway.shared.core.FakeClock
import com.wordway.shared.core.FriendInviteOutcome
import com.wordway.shared.core.Level
import com.wordway.shared.core.MomentsAccountOutcome
import com.wordway.shared.core.MomentsInboxOutcome
import com.wordway.shared.core.RecallMutationOutcome
import com.wordway.shared.core.SentMomentsOutcome
import com.wordway.shared.core.SignOutMomentsOutcome
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.TrackMutationOutcome
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.db.WordwayDatabase
import com.wordway.shared.db.WordwayDatabaseMigrations
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import java.util.Properties
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MomentsNativeAuthAndSessionTest {
    private val dec5th2026UtcMs = 1_796_461_200_000L // 2026-12-05T09:00:00Z (16:00 ICT)

    private fun readSqliteTokens(driver: app.cash.sqldelight.db.SqlDriver): Pair<String?, String?> =
        driver
            .executeQuery(
                identifier = null,
                sql = "SELECT access_token, refresh_token FROM moments_account LIMIT 1;",
                mapper = { cursor ->
                    if (cursor.next().value) {
                        QueryResult.Value(cursor.getString(0) to cursor.getString(1))
                    } else {
                        QueryResult.Value(null to null)
                    }
                },
                parameters = 0,
            ).value

    @Test
    fun `zero plaintext tokens written to SQLite moments_account across sign-up and discover toggle`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = InMemoryDemoMomentsTransport(clock = clock)
            val tokenStorage = InMemorySecureTokenStorage()

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = clock,
                    momentsTransport = transport,
                    secureTokenStorage = tokenStorage,
                ).use { core ->
                    val connected =
                        assertIs<MomentsAccountOutcome.Connected>(
                            core.moments.signInWithProvider(
                                provider = MomentAuthProvider.GOOGLE,
                                providerToken = "google-id-token-1",
                                displayName = "An",
                            ),
                        ).account
                    assertTrue(connected.isSignedIn)

                    val stored = assertNotNull(tokenStorage.read())
                    assertTrue(stored.accessToken.isNotBlank())
                    val (dbAccessAfterSignUp, dbRefreshAfterSignUp) = readSqliteTokens(driver)
                    assertNull(dbAccessAfterSignUp, "access_token must never be stored in SQLite")
                    assertNull(dbRefreshAfterSignUp, "refresh_token must never be stored in SQLite")

                    assertIs<DiscoverToggleOutcome.Updated>(core.moments.setDiscoverEnabled(true))
                    val (dbAccessAfterDiscover, dbRefreshAfterDiscover) = readSqliteTokens(driver)
                    assertNull(dbAccessAfterDiscover, "setDiscoverEnabled must not write access_token to SQLite")
                    assertNull(dbRefreshAfterDiscover, "setDiscoverEnabled must not write refresh_token to SQLite")
                }
            }
        }

    @Test
    fun `one-time legacy SQLite token migrates into SecureTokenStoragePort and scrubs SQLite to NULL`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val tokenStorage = InMemorySecureTokenStorage()

            createInMemorySqlDriver().use { driver ->
                // Bootstrap learner_profile first via a signed-out WordwayCore instance
                val learnerId =
                    WordwayCore(driver = driver, clock = clock, secureTokenStorage = tokenStorage).use { boot ->
                        boot.learner.current().id
                    }

                // Simulate legacy pre-Spec-92 SQLite row holding plaintext bearer tokens
                driver.execute(
                    identifier = null,
                    sql =
                        """
                        INSERT OR REPLACE INTO moments_account (
                            learner_id, account_id, display_name, auth_provider,
                            access_token, refresh_token, expires_at_utc_ms,
                            discover_enabled, age_gate_blocked, age_gate_blocked_at_utc_ms, updated_at_utc_ms
                        ) VALUES (
                            '$learnerId', 'acc_legacy_1', 'Lan Legacy', 'GOOGLE',
                            'legacy_access_token_xyz', 'legacy_refresh_token_abc', ${dec5th2026UtcMs + 86_400_000L},
                            1, 0, NULL, $dec5th2026UtcMs
                        );
                        """.trimIndent(),
                    parameters = 0,
                )

                val transport = InMemoryDemoMomentsTransport(clock = clock)
                WordwayCore(
                    driver = driver,
                    clock = clock,
                    momentsTransport = transport,
                    secureTokenStorage = tokenStorage,
                ).use { upgraded ->
                    assertTrue(upgraded.moments.state.value.account.isSignedIn)
                    assertEquals("acc_legacy_1", upgraded.moments.account().accountId)
                    assertEquals("Lan Legacy", upgraded.moments.account().displayName)
                    assertEquals(MomentAuthProvider.GOOGLE, upgraded.moments.account().authProvider)

                    val migrated = assertNotNull(tokenStorage.read())
                    assertEquals("legacy_access_token_xyz", migrated.accessToken)
                    assertEquals("legacy_refresh_token_abc", migrated.refreshToken)

                    val (dbAccess, dbRefresh) = readSqliteTokens(driver)
                    assertNull(dbAccess, "Legacy plaintext access_token must be scrubbed to NULL")
                    assertNull(dbRefresh, "Legacy plaintext refresh_token must be scrubbed to NULL")

                    // Demo transport was rehydrated using migrated tokens
                    assertIs<FriendInviteOutcome.Created>(upgraded.moments.createFriendInvite())
                }
            }
        }

    @Test
    fun `SQLite v2 to v3 migration scrubs plaintext tokens while preserving account metadata and cards`() =
        runTest {
            assertEquals(8L, WordwayDatabase.Schema.version)
            val properties = Properties().apply { put("foreign_keys", "true") }
            JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, properties).use { driver ->
                WordwayDatabase.Schema.create(driver)

                val learnerId =
                    WordwayCore(driver = driver, clock = FakeClock(utcMs = dec5th2026UtcMs)).use { core ->
                        assertIs<TrackMutationOutcome.Succeeded>(
                            core.learner.createTrack(TargetLanguage.EN, Level.A2),
                        )
                        assertIs<CardSaveOutcome.Saved>(
                            core.cards.createManualCard(
                                ManualCardInput(
                                    term = "kettle",
                                    partOfSpeech = PartOfSpeech.NOUN,
                                    sense = "ấm đun nước",
                                ),
                            ),
                        )
                        core.learner.current().id
                    }

                // Seed v2 plaintext tokens + account metadata
                driver.execute(
                    identifier = null,
                    sql =
                        """
                        INSERT OR REPLACE INTO moments_account (
                            learner_id, account_id, display_name, auth_provider,
                            access_token, refresh_token, expires_at_utc_ms,
                            discover_enabled, age_gate_blocked, age_gate_blocked_at_utc_ms, updated_at_utc_ms
                        ) VALUES (
                            '$learnerId', 'acc_v2_row', 'Minh V2', 'APPLE',
                            'plaintext_v2_access', 'plaintext_v2_refresh', ${dec5th2026UtcMs + 86_400_000L},
                            1, 0, NULL, $dec5th2026UtcMs
                        );
                        """.trimIndent(),
                    parameters = 0,
                )

                WordwayDatabase.Schema.migrate(driver, oldVersion = 2L, newVersion = 3L)

                val (dbAccess, dbRefresh) = readSqliteTokens(driver)
                assertNull(dbAccess, "2.sqm must scrub access_token to NULL")
                assertNull(dbRefresh, "2.sqm must scrub refresh_token to NULL")

                val preservedMeta =
                    driver
                        .executeQuery(
                            identifier = null,
                            sql =
                                "SELECT account_id, display_name, auth_provider, discover_enabled, age_gate_blocked " +
                                    "FROM moments_account WHERE learner_id = '$learnerId';",
                            mapper = { cursor ->
                                assertTrue(cursor.next().value)
                                QueryResult.Value(
                                    listOf(
                                        cursor.getString(0),
                                        cursor.getString(1),
                                        cursor.getString(2),
                                        cursor.getLong(3)?.toString(),
                                        cursor.getLong(4)?.toString(),
                                    ),
                                )
                            },
                            parameters = 0,
                        ).value
                assertEquals(listOf("acc_v2_row", "Minh V2", "APPLE", "1", "0"), preservedMeta)

                // Local Card collection survives migration untouched
                WordwayCore(driver = driver, clock = FakeClock(utcMs = dec5th2026UtcMs)).use { afterMigration ->
                    assertEquals(1, afterMigration.cards.savedCardCount())
                }
            }
        }

    @Test
    fun `truthful isSignedIn reports signed out when SecureTokenStoragePort is cleared externally`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = InMemoryDemoMomentsTransport(clock = clock)
            val tokenStorage = InMemorySecureTokenStorage()

            createInMemorySqlDriver().use { sharedDriver ->
                WordwayCore(
                    driver = sharedDriver,
                    clock = clock,
                    momentsTransport = transport,
                    secureTokenStorage = tokenStorage,
                ).use { core1 ->
                    assertIs<TrackMutationOutcome.Succeeded>(core1.learner.createTrack(TargetLanguage.EN, Level.A2))
                    assertIs<CardSaveOutcome.Saved>(
                        core1.cards.createManualCard(
                            ManualCardInput(
                                term = "lantern",
                                partOfSpeech = PartOfSpeech.NOUN,
                                sense = "đèn lồng",
                            ),
                        ),
                    )
                    assertIs<MomentsAccountOutcome.Connected>(
                        core1.moments.signInWithProvider(
                            provider = MomentAuthProvider.APPLE,
                            providerToken = "apple-tok-1",
                            displayName = "Hoa",
                        ),
                    )
                    assertIs<CircleFriendOutcome.Added>(
                        core1.moments.acceptFriendInvite(InMemoryDemoMomentsTransport.DEMO_FRIEND_INVITE_CODE),
                    )
                    assertTrue(core1.moments.state.value.account.isSignedIn)

                    // External Keychain/Keystore wipe (without calling signOut)
                    tokenStorage.clear()
                    assertFalse(core1.moments.account().isSignedIn)
                    assertFalse(core1.moments.state.value.account.isSignedIn)
                    assertTrue(core1.moments.circleFriends().isEmpty())
                    assertEquals(1, core1.cards.savedCardCount())
                }

                // Restart against same DB with empty token storage still reports signed-out cleanly
                WordwayCore(
                    driver = sharedDriver,
                    clock = clock,
                    momentsTransport = transport,
                    secureTokenStorage = InMemorySecureTokenStorage(),
                ).use { core2 ->
                    assertFalse(core2.moments.state.value.account.isSignedIn)
                    assertNull(core2.moments.account().accountId)
                    assertTrue(core2.moments.circleFriends().isEmpty())
                    assertEquals(1, core2.cards.savedCardCount())
                }
            }
        }

    @Test
    fun `unified signInWithProvider performs atomic find-or-create with displayName fallback`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = InMemoryDemoMomentsTransport(clock = clock)
            val tokenStorage = InMemorySecureTokenStorage()

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = clock,
                    momentsTransport = transport,
                    secureTokenStorage = tokenStorage,
                ).use { core ->
                    // Invalid displayName (> 50 chars) fails locally before touching transport
                    val tooLongName =
                        core.moments.signInWithProvider(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "google-new-1",
                            displayName = "A".repeat(51),
                        )
                    assertIs<CoreError.InvalidMomentInput>(
                        assertIs<MomentsAccountOutcome.Failed>(tooLongName).error,
                    )

                    // 1. Google with null displayName -> atomic auto-create using default fallback
                    val googleFirst =
                        assertIs<MomentsAccountOutcome.Connected>(
                            core.moments.signInWithProvider(
                                provider = MomentAuthProvider.GOOGLE,
                                providerToken = "google-new-1",
                            ),
                        ).account
                    assertTrue(googleFirst.isSignedIn)
                    assertEquals(InMemoryDemoMomentsTransport.DEFAULT_DISPLAY_NAME_VI, googleFirst.displayName)
                    assertEquals(MomentAuthProvider.GOOGLE, googleFirst.authProvider)

                    // 2. Second Google tap with same subject reuses existing Account cleanly
                    val googleSecond =
                        assertIs<MomentsAccountOutcome.Connected>(
                            core.moments.signInWithProvider(
                                provider = MomentAuthProvider.GOOGLE,
                                providerToken = "google-new-1",
                                displayName = "Ignored Returning Name",
                            ),
                        ).account
                    assertEquals(googleFirst.accountId, googleSecond.accountId)
                    assertEquals(InMemoryDemoMomentsTransport.DEFAULT_DISPLAY_NAME_VI, googleSecond.displayName)

                    // 3. Apple with explicit displayName uses trimmed name
                    val appleFirst =
                        assertIs<MomentsAccountOutcome.Connected>(
                            core.moments.signInWithProvider(
                                provider = MomentAuthProvider.APPLE,
                                providerToken = "apple-new-1",
                                providerNonce = "nonce-apple-1",
                                displayName = "  Minh Apple  ",
                            ),
                        ).account
                    assertEquals("Minh Apple", appleFirst.displayName)
                    assertEquals(MomentAuthProvider.APPLE, appleFirst.authProvider)
                }
            }
        }

    @Test
    fun `requestEmailOtp, encodeEmailOtpToken, and unified one-step Email OTP find-or-create work end to end`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = InMemoryDemoMomentsTransport(clock = clock)
            val tokenStorage = InMemorySecureTokenStorage()

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = clock,
                    momentsTransport = transport,
                    secureTokenStorage = tokenStorage,
                ).use { core ->
                    // Invalid email fails locally without calling transport
                    val badEmail = core.moments.requestEmailOtp("not-an-email")
                    assertIs<CoreError.InvalidMomentInput>(
                        assertIs<EmailOtpChallengeOutcome.Failed>(badEmail).error,
                    )

                    // Real email starting with dev- is accepted cleanly
                    val sent1 =
                        assertIs<EmailOtpChallengeOutcome.Sent>(
                            core.moments.requestEmailOtp("dev-minh@wordway.app"),
                        )
                    assertTrue(sent1.challengeId.isNotBlank())
                    assertTrue(sent1.expiresAtUtcMs > dec5th2026UtcMs)

                    // Helper encodes JSON with challenge_id (and omits challenge_id when null)
                    val encodedWithId =
                        core.moments.encodeEmailOtpToken(
                            email = " dev-minh@wordway.app ",
                            code = " 123456 ",
                            challengeId = sent1.challengeId,
                        )
                    assertTrue(encodedWithId.contains(""""email":"dev-minh@wordway.app""""))
                    assertTrue(encodedWithId.contains(""""code":"123456""""))
                    assertTrue(encodedWithId.contains(""""challenge_id":"${sent1.challengeId}""""))
                    val encodedWithoutId =
                        core.moments.encodeEmailOtpToken(
                            email = "dev-minh@wordway.app",
                            code = "123456",
                        )
                    assertFalse(encodedWithoutId.contains("challenge_id"))

                    // Wrong OTP code fails with Unauthorized without burning challenge
                    val wrongCodeToken =
                        core.moments.encodeEmailOtpToken(
                            email = "dev-minh@wordway.app",
                            code = "999999",
                            challengeId = sent1.challengeId,
                        )
                    assertIs<MomentsAccountOutcome.Unauthorized>(
                        core.moments.signInWithProvider(
                            provider = MomentAuthProvider.EMAIL_OTP,
                            providerToken = wrongCodeToken,
                        ),
                    )

                    // Valid OTP auto-creates Account atomically in one step (email prefix fallback!)
                    val created =
                        assertIs<MomentsAccountOutcome.Connected>(
                            core.moments.signInWithProvider(
                                provider = MomentAuthProvider.EMAIL_OTP,
                                providerToken = encodedWithId,
                            ),
                        ).account
                    assertTrue(created.isSignedIn)
                    assertEquals("dev-minh", created.displayName)
                    assertNotNull(tokenStorage.read()?.refreshToken)

                    // Replaying consumed OTP challenge is rejected
                    assertIs<MomentsAccountOutcome.Unauthorized>(
                        core.moments.signInWithProvider(
                            provider = MomentAuthProvider.EMAIL_OTP,
                            providerToken = encodedWithId,
                        ),
                    )

                    // Request second OTP -> signs into the SAME existing Account atomically
                    val sent2 =
                        assertIs<EmailOtpChallengeOutcome.Sent>(
                            core.moments.requestEmailOtp("dev-minh@wordway.app"),
                        )
                    val encoded2 =
                        core.moments.encodeEmailOtpToken(
                            email = "dev-minh@wordway.app",
                            code = InMemoryDemoMomentsTransport.DEMO_EMAIL_OTP_CODE,
                            challengeId = sent2.challengeId,
                        )
                    val signedIn =
                        assertIs<MomentsAccountOutcome.Connected>(
                            core.moments.signInWithProvider(
                                provider = MomentAuthProvider.EMAIL_OTP,
                                providerToken = encoded2,
                            ),
                        ).account
                    assertEquals(created.accountId, signedIn.accountId)
                }
            }
        }

    @Test
    fun `HttpMomentsTransport encodes provider_nonce and display_name on POST sessions and maps auth error outcomes`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val captured = mutableListOf<MomentsRawHttpRequest>()
            var otpChallengeResponse: MomentsRawHttpResponse =
                MomentsRawHttpResponse.Http(
                    statusCode = 201,
                    body = """{"challenge_id":"ch-http-1","expires_at_utc":"2026-12-05T09:10:00Z"}""",
                )
            var sessionsResponse: MomentsRawHttpResponse =
                MomentsRawHttpResponse.Http(
                    statusCode = 200,
                    body =
                        """
                        {
                          "access_token": "ww_acc_http_1",
                          "refresh_token": "ww_ref_http_1",
                          "expires_at_utc": "2026-12-06T09:00:00Z",
                          "account": {
                            "account_id": "acc_http_1",
                            "display_name": "Lan HTTP",
                            "discover_enabled": false,
                            "circle_count": 0
                          }
                        }
                        """.trimIndent(),
                )

            val rawClient =
                object : MomentsRawHttpClient {
                    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse {
                        captured.add(request)
                        return when {
                            request.url.endsWith("/auth/email-otp") -> otpChallengeResponse
                            request.url.endsWith("/sessions") -> sessionsResponse
                            else -> MomentsRawHttpResponse.Http(404, """{"code":"NOT_FOUND","message":"Missing"}""")
                        }
                    }
                }
            val transport =
                HttpMomentsTransport(
                    baseUrl = "https://moments.wordway.app/api/moments/v1",
                    httpClient = rawClient,
                    nowProvider = { clock.utcMs },
                )
            val tokenStorage = InMemorySecureTokenStorage()

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = clock,
                    momentsTransport = transport,
                    secureTokenStorage = tokenStorage,
                ).use { core ->
                    // 1. POST /auth/email-otp success + 429 Retry-After mapping
                    val sent =
                        assertIs<EmailOtpChallengeOutcome.Sent>(
                            core.moments.requestEmailOtp("lan@wordway.app"),
                        )
                    assertEquals("ch-http-1", sent.challengeId)

                    otpChallengeResponse =
                        MomentsRawHttpResponse.Http(
                            statusCode = 429,
                            body = """{"code":"RATE_LIMITED","message":"Slow down"}""",
                            headers = mapOf("Retry-After" to "45"),
                        )
                    val rateLimitedOtp =
                        assertIs<EmailOtpChallengeOutcome.RateLimited>(
                            core.moments.requestEmailOtp("lan@wordway.app"),
                        )
                    assertEquals(45, rateLimitedOtp.retryAfterSeconds)
                    assertTrue(rateLimitedOtp.messageVi.contains("45 giây"))

                    // 2. POST /sessions sends provider_nonce + display_name and persists both access_token + refresh_token
                    val connected =
                        assertIs<MomentsAccountOutcome.Connected>(
                            core.moments.signInWithProvider(
                                provider = MomentAuthProvider.GOOGLE,
                                providerToken = "google.jwt.token",
                                providerNonce = "nonce-unified-123",
                                displayName = "Lan HTTP",
                            ),
                        ).account
                    assertEquals("acc_http_1", connected.accountId)
                    assertEquals(
                        MomentsSessionTokens("ww_acc_http_1", "ww_ref_http_1"),
                        tokenStorage.read(),
                    )
                    val sessionReq = captured.last { it.url.endsWith("/sessions") }
                    assertTrue(sessionReq.jsonBody.orEmpty().contains(""""provider_nonce":"nonce-unified-123""""))
                    assertTrue(sessionReq.jsonBody.orEmpty().contains(""""display_name":"Lan HTTP""""))
                    assertFalse(sessionReq.jsonBody.orEmpty().contains("date_of_birth"))
                    assertFalse(sessionReq.jsonBody.orEmpty().contains("age_attested_16_plus"))

                    // 3. POST /sessions omits null optional fields and maps 401 UNAUTHORIZED
                    sessionsResponse =
                        MomentsRawHttpResponse.Http(
                            statusCode = 401,
                            body = """{"code":"UNAUTHORIZED","message":"Nonce replay"}""",
                        )
                    assertIs<MomentsAccountOutcome.Unauthorized>(
                        core.moments.signInWithProvider(
                            provider = MomentAuthProvider.APPLE,
                            providerToken = "apple.jwt.token",
                        ),
                    )
                    val minimalReq = captured.last { it.url.endsWith("/sessions") }
                    assertFalse(minimalReq.jsonBody.orEmpty().contains("provider_nonce"))
                    assertFalse(minimalReq.jsonBody.orEmpty().contains("display_name"))

                    // 4. POST /sessions maps 429 RATE_LIMITED with Retry-After and 403 ACCOUNT_SUSPENDED
                    sessionsResponse =
                        MomentsRawHttpResponse.Http(
                            statusCode = 429,
                            body = """{"code":"RATE_LIMITED","message":"Too many attempts"}""",
                            headers = mapOf("retry-after" to "30"),
                        )
                    val rateLimitedSession =
                        assertIs<MomentsAccountOutcome.RateLimited>(
                            core.moments.signInWithProvider(
                                provider = MomentAuthProvider.GOOGLE,
                                providerToken = "google.jwt.token",
                            ),
                        )
                    assertEquals(30, rateLimitedSession.retryAfterSeconds)

                    sessionsResponse =
                        MomentsRawHttpResponse.Http(
                            statusCode = 403,
                            body = """{"code":"ACCOUNT_SUSPENDED","message":"Suspended"}""",
                        )
                    val suspended =
                        assertIs<MomentsAccountOutcome.Failed>(
                            core.moments.signInWithProvider(
                                provider = MomentAuthProvider.GOOGLE,
                                providerToken = "google.jwt.token",
                            ),
                        )
                    assertIs<CoreError.MomentsAccountSuspended>(suspended.error)
                }
            }
        }

    @Test
    fun `concurrent 401 responses coalesce onto single-flight refresh and retry every call with rotated tokens`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val refreshCalls = AtomicInteger(0)
            val initial401Count = AtomicInteger(0)
            val allInitial401Delivered = CompletableDeferred<Unit>()
            val releaseRefreshResponse = CompletableDeferred<Unit>()
            val refreshStarted = CompletableDeferred<Unit>()

            val rawClient =
                object : MomentsRawHttpClient {
                    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse {
                        if (request.url.endsWith("/sessions")) {
                            return MomentsRawHttpResponse.Http(
                                200,
                                """
                                {
                                  "access_token": "ww_acc_old",
                                  "refresh_token": "ww_ref_old",
                                  "expires_at_utc": "2026-12-06T09:00:00Z",
                                  "account": {
                                    "account_id": "acc_sf_1",
                                    "display_name": "An SF",
                                    "discover_enabled": true,
                                    "circle_count": 0
                                  }
                                }
                                """.trimIndent(),
                            )
                        }
                        if (request.url.endsWith("/sessions/refresh")) {
                            refreshCalls.incrementAndGet()
                            assertTrue(request.jsonBody.orEmpty().contains(""""refresh_token":"ww_ref_old""""))
                            refreshStarted.complete(Unit)
                            // Hold refresh open until all 3 concurrent callers have seen 401 and queued on the single flight
                            allInitial401Delivered.await()
                            releaseRefreshResponse.await()
                            return MomentsRawHttpResponse.Http(
                                200,
                                """
                                {
                                  "access_token": "ww_acc_new",
                                  "refresh_token": "ww_ref_new",
                                  "expires_at_utc": "2026-12-07T09:00:00Z",
                                  "account": {
                                    "account_id": "acc_sf_1",
                                    "display_name": "An SF",
                                    "discover_enabled": true,
                                    "circle_count": 0
                                  }
                                }
                                """.trimIndent(),
                            )
                        }
                        val auth = request.headers["Authorization"]
                        if (auth == "Bearer ww_acc_old") {
                            if (initial401Count.incrementAndGet() >= 3) {
                                allInitial401Delivered.complete(Unit)
                            }
                            return MomentsRawHttpResponse.Http(
                                401,
                                """{"code":"UNAUTHORIZED","message":"Token expired"}""",
                            )
                        }
                        assertEquals("Bearer ww_acc_new", auth, "Retried request must use newly rotated token")
                        return when {
                            request.url.endsWith("/friends") ->
                                MomentsRawHttpResponse.Http(200, """{"items":[]}""")
                            request.url.endsWith("/moments/inbox") ->
                                MomentsRawHttpResponse.Http(200, """{"items":[]}""")
                            request.url.contains("/discover?") ->
                                MomentsRawHttpResponse.Http(200, """{"items":[],"has_more":false}""")
                            request.url.endsWith("/moments/sent") ->
                                MomentsRawHttpResponse.Http(200, """{"items":[]}""")
                            else -> MomentsRawHttpResponse.Http(404, """{"code":"NOT_FOUND","message":"Missing"}""")
                        }
                    }
                }

            val transport =
                HttpMomentsTransport(
                    baseUrl = "https://moments.wordway.app/api/moments/v1",
                    httpClient = rawClient,
                    nowProvider = { clock.utcMs },
                )
            val tokenStorage = InMemorySecureTokenStorage()

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = clock,
                    momentsTransport = transport,
                    secureTokenStorage = tokenStorage,
                ).use { core ->
                    assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A2))
                    assertIs<MomentsAccountOutcome.Connected>(
                        core.moments.signInWithProvider(
                            provider = MomentAuthProvider.APPLE,
                            providerToken = "apple-sf-token",
                            displayName = "An SF",
                        ),
                    )
                    assertEquals(MomentsSessionTokens("ww_acc_old", "ww_ref_old"), tokenStorage.read())

                    // Launch 3 concurrent authenticated operations that all fail their first attempt with 401
                    val inboxDeferred = async { core.moments.refreshInbox() }
                    val discoverDeferred = async { core.moments.refreshDiscoverFeed() }
                    val sentDeferred = async { core.moments.listSentMoments() }

                    refreshStarted.await()
                    allInitial401Delivered.await()
                    releaseRefreshResponse.complete(Unit)

                    val results = awaitAll(inboxDeferred, discoverDeferred, sentDeferred)
                    assertIs<MomentsInboxOutcome.Loaded>(results[0])
                    assertIs<DiscoverFeedOutcome.Loaded>(results[1])
                    assertIs<SentMomentsOutcome.Loaded>(results[2])

                    // Refresh endpoint was called EXACTLY ONCE across all 3 concurrent callers!
                    assertEquals(1, refreshCalls.get())
                    assertEquals(MomentsSessionTokens("ww_acc_new", "ww_ref_new"), tokenStorage.read())
                    assertEquals(MomentAuthProvider.APPLE, core.moments.account().authProvider)

                    val (dbAccess, dbRefresh) = readSqliteTokens(driver)
                    assertNull(dbAccess)
                    assertNull(dbRefresh)
                }
            }
        }

    @Test
    fun `refresh failure on 401, 403, or missing refresh token signs out cleanly while preserving Cards and Streak`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val refreshCalls = AtomicInteger(0)
            var nextRefreshResponse: MomentsRawHttpResponse =
                MomentsRawHttpResponse.Http(401, """{"code":"UNAUTHORIZED","message":"Refresh revoked"}""")
            var nextAccountResponseTokens = "ww_acc_1" to "ww_ref_1"

            val rawClient =
                object : MomentsRawHttpClient {
                    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse =
                        when {
                            request.url.endsWith("/sessions") ->
                                MomentsRawHttpResponse.Http(
                                    200,
                                    """
                                    {
                                      "access_token": "${nextAccountResponseTokens.first}",
                                      "refresh_token": "${nextAccountResponseTokens.second}",
                                      "expires_at_utc": "2026-12-06T09:00:00Z",
                                      "account": {
                                        "account_id": "acc_exp_1",
                                        "display_name": "An Exp",
                                        "discover_enabled": true,
                                        "circle_count": 0
                                      }
                                    }
                                    """.trimIndent(),
                                )
                            request.url.endsWith("/sessions/refresh") -> {
                                refreshCalls.incrementAndGet()
                                nextRefreshResponse
                            }
                            else ->
                                MomentsRawHttpResponse.Http(
                                    401,
                                    """{"code":"UNAUTHORIZED","message":"Access expired"}""",
                                )
                        }
                }

            val transport =
                HttpMomentsTransport(
                    baseUrl = "https://moments.wordway.app/api/moments/v1",
                    httpClient = rawClient,
                    nowProvider = { clock.utcMs },
                )
            val tokenStorage = InMemorySecureTokenStorage()

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = clock,
                    momentsTransport = transport,
                    secureTokenStorage = tokenStorage,
                ).use { core ->
                    // Build local learning progress (Track + Card + Streak == 1)
                    assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A2))
                    val savedCard =
                        assertIs<SaveCardOutcome.Created>(
                            assertIs<CardSaveOutcome.Saved>(
                                core.cards.createManualCard(
                                    ManualCardInput(
                                        term = "compass",
                                        partOfSpeech = PartOfSpeech.NOUN,
                                        sense = "la bàn",
                                    ),
                                ),
                            ).outcome,
                        ).card
                    assertIs<RecallMutationOutcome.Recorded>(
                        core.cards.recordRecall(savedCard.id, RecallSource.REVIEW, passed = true),
                    )
                    assertEquals(1, core.learner.streak().currentCount)

                    // Case A: 401 on refresh -> clears tokens & signs out, surfaces MomentsSessionExpired
                    assertIs<MomentsAccountOutcome.Connected>(
                        core.moments.signInWithProvider(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "tok-a",
                            displayName = "An Exp",
                        ),
                    )
                    val expiredInbox = assertIs<MomentsInboxOutcome.Failed>(core.moments.refreshInbox())
                    assertEquals(CoreError.MomentsSessionExpired, expiredInbox.error)
                    assertTrue(expiredInbox.messageVi.contains("hết hạn"))
                    assertNull(tokenStorage.read())
                    assertFalse(core.moments.state.value.account.isSignedIn)
                    assertEquals(1, core.cards.savedCardCount())
                    assertEquals(1, core.learner.streak().currentCount)
                    assertEquals(1, refreshCalls.get())

                    // Case B: 403 ACCOUNT_SUSPENDED on refresh -> clears tokens & surfaces MomentsAccountSuspended
                    nextAccountResponseTokens = "ww_acc_2" to "ww_ref_2"
                    nextRefreshResponse =
                        MomentsRawHttpResponse.Http(
                            403,
                            """{"code":"ACCOUNT_SUSPENDED","message":"Suspended"}""",
                        )
                    assertIs<MomentsAccountOutcome.Connected>(
                        core.moments.signInWithProvider(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "tok-b",
                            displayName = "An Exp",
                        ),
                    )
                    val suspendedSync = assertIs<CircleSyncOutcome.Failed>(core.moments.syncCircleFriends())
                    assertIs<CoreError.MomentsAccountSuspended>(suspendedSync.error)
                    assertNull(tokenStorage.read())
                    assertFalse(core.moments.state.value.account.isSignedIn)
                    assertEquals(1, core.cards.savedCardCount())
                    assertEquals(1, core.learner.streak().currentCount)
                    assertEquals(2, refreshCalls.get())

                    // Case C: missing refreshToken in storage -> signs out immediately without hitting /sessions/refresh
                    nextAccountResponseTokens = "ww_acc_3" to "ww_ref_3"
                    assertIs<MomentsAccountOutcome.Connected>(
                        core.moments.signInWithProvider(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "tok-c",
                            displayName = "An Exp",
                        ),
                    )
                    tokenStorage.write(MomentsSessionTokens(accessToken = "ww_acc_3", refreshToken = null))
                    val missingRefresh = assertIs<MomentsInboxOutcome.Failed>(core.moments.refreshInbox())
                    assertEquals(CoreError.MomentsSessionExpired, missingRefresh.error)
                    assertEquals(2, refreshCalls.get(), "Must not call /sessions/refresh when refreshToken is absent")
                    assertNull(tokenStorage.read())
                    assertFalse(core.moments.state.value.account.isSignedIn)
                    assertEquals(1, core.cards.savedCardCount())
                    assertEquals(1, core.learner.streak().currentCount)
                }
            }
        }

    @Test
    fun `online and offline signOut clears Moments state and keeps Cards and Streak`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val signOutRequests = mutableListOf<MomentsRawHttpRequest>()
            var offlineSignOut = false

            val rawClient =
                object : MomentsRawHttpClient {
                    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse =
                        when {
                            request.url.endsWith("/sessions") ->
                                MomentsRawHttpResponse.Http(
                                    200,
                                    """
                                    {
                                      "access_token": "ww_acc_so",
                                      "refresh_token": "ww_ref_so",
                                      "expires_at_utc": "2026-12-06T09:00:00Z",
                                      "account": {
                                        "account_id": "acc_so_1",
                                        "display_name": "Minh SO",
                                        "discover_enabled": true,
                                        "circle_count": 1
                                      }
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
                                          "friendship_id": "fs-so",
                                          "friend_account_id": "acc_friend_so",
                                          "friend_display_name": "Lan",
                                          "created_at_utc": "2026-12-05T00:00:00Z"
                                        }
                                      ]
                                    }
                                    """.trimIndent(),
                                )
                            request.url.endsWith("/sessions/me") && request.method == "DELETE" -> {
                                signOutRequests.add(request)
                                if (offlineSignOut) {
                                    MomentsRawHttpResponse.NetworkError("Offline")
                                } else {
                                    MomentsRawHttpResponse.Http(200, """{"signed_out":true}""")
                                }
                            }
                            else -> MomentsRawHttpResponse.Http(200, """{"items":[]}""")
                        }
                }

            val transport =
                HttpMomentsTransport(
                    baseUrl = "https://moments.wordway.app/api/moments/v1",
                    httpClient = rawClient,
                    nowProvider = { clock.utcMs },
                )
            val tokenStorage = InMemorySecureTokenStorage()

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = clock,
                    momentsTransport = transport,
                    secureTokenStorage = tokenStorage,
                ).use { core ->
                    assertIs<TrackMutationOutcome.Succeeded>(core.learner.createTrack(TargetLanguage.EN, Level.A2))
                    val card =
                        assertIs<SaveCardOutcome.Created>(
                            assertIs<CardSaveOutcome.Saved>(
                                core.cards.createManualCard(
                                    ManualCardInput(
                                        term = "bicycle",
                                        partOfSpeech = PartOfSpeech.NOUN,
                                        sense = "xe đạp",
                                    ),
                                ),
                            ).outcome,
                        ).card
                    assertIs<RecallMutationOutcome.Recorded>(
                        core.cards.recordRecall(card.id, RecallSource.REVIEW, passed = true),
                    )

                    // Online signOut calls DELETE /sessions/me and clears tokens + Circle cache
                    assertIs<MomentsAccountOutcome.Connected>(
                        core.moments.signInWithProvider(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "tok-so-1",
                            displayName = "Minh SO",
                        ),
                    )
                    assertIs<CircleSyncOutcome.Synced>(core.moments.syncCircleFriends())
                    assertEquals(1, core.moments.circleFriends().size)

                    val onlineOut = assertIs<SignOutMomentsOutcome.SignedOut>(core.moments.signOut())
                    assertTrue(onlineOut.serverRevoked)
                    assertEquals(1, signOutRequests.size)
                    assertEquals("Bearer ww_acc_so", signOutRequests.single().headers["Authorization"])
                    assertNull(tokenStorage.read())
                    assertFalse(core.moments.state.value.account.isSignedIn)
                    assertTrue(core.moments.circleFriends().isEmpty())
                    assertEquals(1, core.cards.savedCardCount())
                    assertEquals(1, core.learner.streak().currentCount)

                    // Offline signOut still unconditionally clears local tokens + Moments caches
                    assertIs<MomentsAccountOutcome.Connected>(
                        core.moments.signInWithProvider(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "tok-so-2",
                            displayName = "Minh SO",
                        ),
                    )
                    assertIs<CircleSyncOutcome.Synced>(core.moments.syncCircleFriends())
                    offlineSignOut = true

                    val offlineOut = assertIs<SignOutMomentsOutcome.SignedOut>(core.moments.signOut())
                    assertFalse(offlineOut.serverRevoked)
                    assertNull(tokenStorage.read())
                    assertFalse(core.moments.state.value.account.isSignedIn)
                    assertTrue(core.moments.circleFriends().isEmpty())
                    assertEquals(1, core.cards.savedCardCount())
                    assertEquals(1, core.learner.streak().currentCount)
                }
            }
        }

    @Test
    fun `demo transport enforces single-session signOut and refresh-token replay revocation`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = InMemoryDemoMomentsTransport(clock = clock)

            val sessionA =
                assertIs<MomentsTransportResult.Success<MomentsSessionPayload>>(
                    transport.createSession(
                        provider = MomentAuthProvider.GOOGLE,
                        providerToken = "google-replay-user",
                        displayName = "Replay User",
                    ),
                ).value
            val sessionB =
                assertIs<MomentsTransportResult.Success<MomentsSessionPayload>>(
                    transport.createSession(
                        provider = MomentAuthProvider.GOOGLE,
                        providerToken = "google-replay-user",
                    ),
                ).value

            // Single-session sign-out revokes A without affecting B
            assertIs<MomentsTransportResult.Success<Unit>>(transport.signOutSession(sessionA.accessToken))
            assertIs<MomentsTransportFailure.Unauthorized>(
                assertIs<MomentsTransportResult.Failure>(transport.listFriends(sessionA.accessToken)).failure,
            )
            assertIs<MomentsTransportResult.Success<*>>(transport.listFriends(sessionB.accessToken))

            // Rotate B's refresh token -> new session B2 works
            val refB1 = assertNotNull(sessionB.refreshToken)
            val sessionB2 =
                assertIs<MomentsTransportResult.Success<MomentsSessionPayload>>(
                    transport.refreshSession(refB1),
                ).value
            assertIs<MomentsTransportResult.Success<*>>(transport.listFriends(sessionB2.accessToken))

            // Replaying already-rotated refB1 revokes ALL active sessions for this account (including B2!)
            assertIs<MomentsTransportFailure.Unauthorized>(
                assertIs<MomentsTransportResult.Failure>(transport.refreshSession(refB1)).failure,
            )
            assertIs<MomentsTransportFailure.Unauthorized>(
                assertIs<MomentsTransportResult.Failure>(transport.listFriends(sessionB2.accessToken)).failure,
            )
        }

    @Test
    fun `staggered 401 after completed refresh reuses rotated token without triggering a second refresh`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val refreshCalls = AtomicInteger(0)
            val staggeredCallEntered = CompletableDeferred<Unit>()
            val firstRefreshCompleted = CompletableDeferred<Unit>()

            val rawClient =
                object : MomentsRawHttpClient {
                    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse {
                        if (request.url.endsWith("/sessions")) {
                            return MomentsRawHttpResponse.Http(
                                200,
                                """
                                {
                                  "access_token": "ww_acc_v1",
                                  "refresh_token": "ww_ref_v1",
                                  "expires_at_utc": "2026-12-06T09:00:00Z",
                                  "account": {
                                    "account_id": "acc_stag",
                                    "display_name": "Staggered",
                                    "discover_enabled": false,
                                    "circle_count": 0
                                  }
                                }
                                """.trimIndent(),
                            )
                        }
                        if (request.url.endsWith("/sessions/refresh")) {
                            refreshCalls.incrementAndGet()
                            return MomentsRawHttpResponse.Http(
                                200,
                                """
                                {
                                  "access_token": "ww_acc_v2",
                                  "refresh_token": "ww_ref_v2",
                                  "expires_at_utc": "2026-12-07T09:00:00Z",
                                  "account": {
                                    "account_id": "acc_stag",
                                    "display_name": "Staggered",
                                    "discover_enabled": false,
                                    "circle_count": 0
                                  }
                                }
                                """.trimIndent(),
                            )
                        }
                        if (request.url.endsWith("/moments/sent") &&
                            request.headers["Authorization"] == "Bearer ww_acc_v1"
                        ) {
                            staggeredCallEntered.complete(Unit)
                            // Delay this 401 until the other caller has ALREADY finished refreshing to ww_acc_v2!
                            firstRefreshCompleted.await()
                            return MomentsRawHttpResponse.Http(
                                401,
                                """{"code":"UNAUTHORIZED","message":"Stale token"}""",
                            )
                        }
                        if (request.headers["Authorization"] == "Bearer ww_acc_v1") {
                            return MomentsRawHttpResponse.Http(
                                401,
                                """{"code":"UNAUTHORIZED","message":"Expired token"}""",
                            )
                        }
                        assertEquals("Bearer ww_acc_v2", request.headers["Authorization"])
                        return MomentsRawHttpResponse.Http(200, """{"items":[]}""")
                    }
                }

            val transport =
                HttpMomentsTransport(
                    baseUrl = "https://moments.wordway.app/api/moments/v1",
                    httpClient = rawClient,
                    nowProvider = { clock.utcMs },
                )
            val tokenStorage = InMemorySecureTokenStorage()

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = clock,
                    momentsTransport = transport,
                    secureTokenStorage = tokenStorage,
                ).use { core ->
                    assertIs<MomentsAccountOutcome.Connected>(
                        core.moments.signInWithProvider(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "tok-stag",
                            displayName = "Staggered",
                        ),
                    )
                    val slowCall = async { core.moments.listSentMoments() }
                    staggeredCallEntered.await()

                    // Fast caller fails 401 and completes refresh to ww_acc_v2
                    assertIs<CircleSyncOutcome.Synced>(core.moments.syncCircleFriends())
                    assertEquals(1, refreshCalls.get())
                    firstRefreshCompleted.complete(Unit)

                    // Slow caller now receives its delayed 401 for ww_acc_v1 -> reuses ww_acc_v2 without refreshing again!
                    assertIs<SentMomentsOutcome.Loaded>(slowCall.await())
                    assertEquals(1, refreshCalls.get())
                }
            }
        }

    @Test
    fun `signOut racing with an in-flight refresh does not allow stale refresh response to resurrect session`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val refreshEntered = CompletableDeferred<Unit>()
            val releaseRefresh = CompletableDeferred<Unit>()

            val rawClient =
                object : MomentsRawHttpClient {
                    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse =
                        when {
                            request.url.endsWith("/sessions") ->
                                MomentsRawHttpResponse.Http(
                                    200,
                                    """
                                    {
                                      "access_token": "ww_acc_race",
                                      "refresh_token": "ww_ref_race",
                                      "expires_at_utc": "2026-12-06T09:00:00Z",
                                      "account": {
                                        "account_id": "acc_race",
                                        "display_name": "Race",
                                        "discover_enabled": false,
                                        "circle_count": 0
                                      }
                                    }
                                    """.trimIndent(),
                                )
                            request.url.endsWith("/sessions/refresh") -> {
                                refreshEntered.complete(Unit)
                                releaseRefresh.await()
                                MomentsRawHttpResponse.Http(
                                    200,
                                    """
                                    {
                                      "access_token": "ww_acc_resurrected",
                                      "refresh_token": "ww_ref_resurrected",
                                      "expires_at_utc": "2026-12-07T09:00:00Z",
                                      "account": {
                                        "account_id": "acc_race",
                                        "display_name": "Race",
                                        "discover_enabled": false,
                                        "circle_count": 0
                                      }
                                    }
                                    """.trimIndent(),
                                )
                            }
                            request.url.endsWith("/sessions/me") && request.method == "DELETE" ->
                                MomentsRawHttpResponse.Http(200, """{"signed_out":true}""")
                            else ->
                                MomentsRawHttpResponse.Http(
                                    401,
                                    """{"code":"UNAUTHORIZED","message":"Expired"}""",
                                )
                        }
                }

            val transport =
                HttpMomentsTransport(
                    baseUrl = "https://moments.wordway.app/api/moments/v1",
                    httpClient = rawClient,
                    nowProvider = { clock.utcMs },
                )
            val tokenStorage = InMemorySecureTokenStorage()

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = clock,
                    momentsTransport = transport,
                    secureTokenStorage = tokenStorage,
                ).use { core ->
                    assertIs<MomentsAccountOutcome.Connected>(
                        core.moments.signInWithProvider(
                            provider = MomentAuthProvider.APPLE,
                            providerToken = "tok-race",
                            displayName = "Race",
                        ),
                    )
                    val syncJob = async { core.moments.syncCircleFriends() }
                    refreshEntered.await()

                    // User explicitly signs out while refresh is mid-flight
                    val signOutRes = assertIs<SignOutMomentsOutcome.SignedOut>(core.moments.signOut())
                    assertTrue(signOutRes.serverRevoked)
                    releaseRefresh.complete(Unit)

                    val syncOutcome = assertIs<CircleSyncOutcome.Failed>(syncJob.await())
                    assertEquals(CoreError.MomentsSessionExpired, syncOutcome.error)
                    assertNull(tokenStorage.read(), "Stale refresh must NOT write tokens back after signOut")
                    assertFalse(core.moments.state.value.account.isSignedIn)
                }
            }
        }

    @Test
    fun `v2 to v3 migration preserves legacy SQLite tokens into SecureTokenStoragePort before 2_sqm scrub`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val tokenStorage = InMemorySecureTokenStorage()
            val properties = Properties().apply { put("foreign_keys", "true") }

            JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, properties).use { driver ->
                WordwayDatabase.Schema.create(driver)

                val learnerId =
                    WordwayCore(driver = driver, clock = clock, secureTokenStorage = InMemorySecureTokenStorage())
                        .use { boot -> boot.learner.current().id }

                // Seed a raw v2 SQLite row with legacy plaintext access_token + refresh_token
                driver.execute(
                    identifier = null,
                    sql =
                        """
                        INSERT OR REPLACE INTO moments_account (
                            learner_id, account_id, display_name, auth_provider,
                            access_token, refresh_token, expires_at_utc_ms,
                            discover_enabled, age_gate_blocked, age_gate_blocked_at_utc_ms, updated_at_utc_ms
                        ) VALUES (
                            '$learnerId', 'acc_v2_preserved', 'An V2 Upgrade', 'GOOGLE',
                            'legacy_v2_access_tok', 'legacy_v2_refresh_tok', ${dec5th2026UtcMs + 86_400_000L},
                            1, 0, NULL, $dec5th2026UtcMs
                        );
                        """.trimIndent(),
                    parameters = 0,
                )

                // Run the shared v2 -> v3 migration wrapper (same path used by Android/iOS SQLite drivers)
                WordwayDatabaseMigrations.schema(tokenStorage).migrate(
                    driver = driver,
                    oldVersion = 2L,
                    newVersion = 3L,
                )

                // (a) Legacy tokens were copied into SecureTokenStoragePort BEFORE 2.sqm ran
                assertEquals(
                    MomentsSessionTokens("legacy_v2_access_tok", "legacy_v2_refresh_tok"),
                    tokenStorage.read(),
                )

                // (b) 2.sqm scrubbed SQLite plaintext token columns to NULL
                val (dbAccess, dbRefresh) = readSqliteTokens(driver)
                assertNull(dbAccess, "2.sqm must scrub access_token to NULL after preserving it")
                assertNull(dbRefresh, "2.sqm must scrub refresh_token to NULL after preserving it")

                // (c) Booting WordwayCore on the migrated v3 DB stays signed in seamlessly
                val transport = InMemoryDemoMomentsTransport(clock = clock)
                WordwayCore(
                    driver = driver,
                    clock = clock,
                    momentsTransport = transport,
                    secureTokenStorage = tokenStorage,
                ).use { core ->
                    assertTrue(core.moments.state.value.account.isSignedIn)
                    assertEquals("acc_v2_preserved", core.moments.account().accountId)
                    assertEquals("An V2 Upgrade", core.moments.account().displayName)
                    assertEquals(MomentAuthProvider.GOOGLE, core.moments.account().authProvider)
                    assertIs<FriendInviteOutcome.Created>(core.moments.createFriendInvite())
                }
            }
        }

    @Test
    fun `cancelling lead single-flight 401 refresh does not deadlock or cancel concurrent waiter`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val refreshCalls = AtomicInteger(0)
            val leadRefreshEntered = CompletableDeferred<Unit>()
            val waiter401Delivered = CompletableDeferred<Unit>()
            val holdLeadRefreshForever = CompletableDeferred<Unit>()

            val rawClient =
                object : MomentsRawHttpClient {
                    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse {
                        if (request.url.endsWith("/sessions")) {
                            return MomentsRawHttpResponse.Http(
                                200,
                                """
                                {
                                  "access_token": "ww_acc_cancel_old",
                                  "refresh_token": "ww_ref_cancel_old",
                                  "expires_at_utc": "2026-12-06T09:00:00Z",
                                  "account": {
                                    "account_id": "acc_cancel_1",
                                    "display_name": "Cancel Safe",
                                    "discover_enabled": false,
                                    "circle_count": 0
                                  }
                                }
                                """.trimIndent(),
                            )
                        }
                        if (request.url.endsWith("/sessions/refresh")) {
                            val attempt = refreshCalls.incrementAndGet()
                            if (attempt == 1) {
                                leadRefreshEntered.complete(Unit)
                                holdLeadRefreshForever.await()
                            }
                            return MomentsRawHttpResponse.Http(
                                200,
                                """
                                {
                                  "access_token": "ww_acc_cancel_new",
                                  "refresh_token": "ww_ref_cancel_new",
                                  "expires_at_utc": "2026-12-07T09:00:00Z",
                                  "account": {
                                    "account_id": "acc_cancel_1",
                                    "display_name": "Cancel Safe",
                                    "discover_enabled": false,
                                    "circle_count": 0
                                  }
                                }
                                """.trimIndent(),
                            )
                        }
                        if (request.headers["Authorization"] == "Bearer ww_acc_cancel_old") {
                            if (request.url.endsWith("/moments/sent")) {
                                waiter401Delivered.complete(Unit)
                            }
                            return MomentsRawHttpResponse.Http(
                                401,
                                """{"code":"UNAUTHORIZED","message":"Expired"}""",
                            )
                        }
                        assertEquals("Bearer ww_acc_cancel_new", request.headers["Authorization"])
                        return MomentsRawHttpResponse.Http(200, """{"items":[]}""")
                    }
                }

            val transport =
                HttpMomentsTransport(
                    baseUrl = "https://moments.wordway.app/api/moments/v1",
                    httpClient = rawClient,
                    nowProvider = { clock.utcMs },
                )
            val tokenStorage = InMemorySecureTokenStorage()

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = clock,
                    momentsTransport = transport,
                    secureTokenStorage = tokenStorage,
                ).use { core ->
                    assertIs<MomentsAccountOutcome.Connected>(
                        core.moments.signInWithProvider(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "tok-cancel-safe",
                            displayName = "Cancel Safe",
                        ),
                    )

                    val leadJob = async { core.moments.refreshInbox() }
                    leadRefreshEntered.await()

                    val waiterJob = async { core.moments.listSentMoments() }
                    waiter401Delivered.await()
                    repeat(3) { yield() }

                    // Cancel the lead coroutine while suspended in POST /sessions/refresh
                    leadJob.cancel()
                    leadJob.join()
                    assertTrue(leadJob.isCancelled)

                    // Waiter MUST NOT be cancelled or deadlocked; it elects itself lead and succeeds!
                    val waiterOutcome = waiterJob.await()
                    assertIs<SentMomentsOutcome.Loaded>(waiterOutcome)
                    assertEquals(2, refreshCalls.get())
                    assertEquals(
                        MomentsSessionTokens("ww_acc_cancel_new", "ww_ref_cancel_new"),
                        tokenStorage.read(),
                    )
                }
            }
        }
}
