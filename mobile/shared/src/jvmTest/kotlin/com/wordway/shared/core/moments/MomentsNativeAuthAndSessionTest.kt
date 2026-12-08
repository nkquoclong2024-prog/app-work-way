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
import com.wordway.shared.core.MomentsSignUpEligibilityOutcome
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
                            core.moments.createAccount(
                                provider = MomentAuthProvider.GOOGLE,
                                providerToken = "google-id-token-1",
                                displayName = "An",
                                dateOfBirth = "2000-05-15",
                                ageAttested16Plus = true,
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
            assertEquals(4L, WordwayDatabase.Schema.version)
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
                        core1.moments.createAccount(
                            provider = MomentAuthProvider.APPLE,
                            providerToken = "apple-tok-1",
                            displayName = "Hoa",
                            dateOfBirth = "1999-03-20",
                            ageAttested16Plus = true,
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
    fun `validateSignUpEligibility blocks under-16 locally and locks device without calling transport`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            var transportInvoked = false
            val baseTransport = InMemoryDemoMomentsTransport(clock = clock)
            val guardTransport =
                object : MomentsTransport by baseTransport {
                    override suspend fun createAccount(
                        provider: MomentAuthProvider,
                        providerToken: String,
                        displayName: String,
                        dateOfBirth: String,
                        ageAttested16Plus: Boolean,
                        providerNonce: String?,
                    ): MomentsTransportResult<MomentsSessionPayload> {
                        transportInvoked = true
                        return baseTransport.createAccount(
                            provider = provider,
                            providerToken = providerToken,
                            displayName = displayName,
                            dateOfBirth = dateOfBirth,
                            ageAttested16Plus = ageAttested16Plus,
                            providerNonce = providerNonce,
                        )
                    }
                }

            createInMemorySqlDriver().use { driver ->
                WordwayCore(driver = driver, clock = clock, momentsTransport = guardTransport).use { core ->
                    // Invalid display name or DOB or missing attestation does NOT lock the device
                    val blankName = core.moments.validateSignUpEligibility("   ", "2000-01-01", true)
                    assertIs<MomentsSignUpEligibilityOutcome.InvalidInput>(blankName)
                    val tooLongName = core.moments.validateSignUpEligibility("A".repeat(51), "2000-01-01", true)
                    assertIs<MomentsSignUpEligibilityOutcome.InvalidInput>(tooLongName)
                    val badDob = core.moments.validateSignUpEligibility("Minh", "not-a-date", true)
                    assertIs<MomentsSignUpEligibilityOutcome.InvalidInput>(badDob)
                    val missingAttestation = core.moments.validateSignUpEligibility("Minh", "2000-01-01", false)
                    assertIs<MomentsSignUpEligibilityOutcome.InvalidInput>(missingAttestation)
                    assertFalse(core.moments.state.value.account.ageGateLockedUnder16)

                    // Under-16 immediately persists device lockout without touching transport
                    val locked = core.moments.validateSignUpEligibility("Minh Teen", "2010-12-06", true)
                    assertIs<MomentsSignUpEligibilityOutcome.LockedUnder16>(locked)
                    assertTrue(core.moments.state.value.account.ageGateLockedUnder16)
                    assertFalse(transportInvoked)

                    // Retrying with an adult DOB stays locked locally
                    val retryAdult = core.moments.validateSignUpEligibility("Minh Adult", "1998-01-01", true)
                    assertIs<MomentsSignUpEligibilityOutcome.LockedUnder16>(retryAdult)
                    assertFalse(transportInvoked)
                }
            }
        }

    @Test
    fun `ICT age boundary allows Vietnamese 16th birthday at 00_30 ICT and blocks at 23_59_59 ICT prior day`() =
        runTest {
            val ict0030OnDec6UtcMs = 1_796_491_800_000L // 2026-12-05T17:30:00Z = 2026-12-06 00:30 ICT
            val ict2359OnDec5UtcMs = 1_796_489_999_000L // 2026-12-05T16:59:59Z = 2026-12-05 23:59:59 ICT

            // At 00:30 ICT on 2026-12-06, DOB 2010-12-06 is 16 in Vietnam (even though still 2026-12-05 in UTC!)
            createInMemorySqlDriver().use { driver ->
                val clock = FakeClock(utcMs = ict0030OnDec6UtcMs)
                val transport = InMemoryDemoMomentsTransport(clock = clock)
                WordwayCore(driver = driver, clock = clock, momentsTransport = transport).use { core ->
                    val eligibility = core.moments.validateSignUpEligibility("Minh ICT", "2010-12-06", true)
                    assertIs<MomentsSignUpEligibilityOutcome.Eligible>(eligibility)
                    assertFalse(core.moments.state.value.account.ageGateLockedUnder16)

                    val created =
                        core.moments.createAccount(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "google-ict-16",
                            displayName = "Minh ICT",
                            dateOfBirth = "2010-12-06",
                            ageAttested16Plus = true,
                        )
                    assertIs<MomentsAccountOutcome.Connected>(created)
                    assertTrue(created.account.isSignedIn)
                }
            }

            // At 23:59:59 ICT on 2026-12-05, DOB 2010-12-06 is still 15 -> locked locally
            createInMemorySqlDriver().use { driver ->
                val clock = FakeClock(utcMs = ict2359OnDec5UtcMs)
                val transport = InMemoryDemoMomentsTransport(clock = clock)
                WordwayCore(driver = driver, clock = clock, momentsTransport = transport).use { core ->
                    val eligibility = core.moments.validateSignUpEligibility("Minh Early", "2010-12-06", true)
                    assertIs<MomentsSignUpEligibilityOutcome.LockedUnder16>(eligibility)
                    assertTrue(core.moments.state.value.account.ageGateLockedUnder16)
                }
            }
        }

    @Test
    fun `requestEmailOtp, encodeEmailOtpToken, and non-destructive Email OTP error outcomes work end to end`() =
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

                    // Wrong OTP code fails with Unauthorized
                    val wrongCodeToken =
                        core.moments.encodeEmailOtpToken(
                            email = "dev-minh@wordway.app",
                            code = "999999",
                            challengeId = sent1.challengeId,
                        )
                    val unauthorized =
                        core.moments.signInAccount(
                            provider = MomentAuthProvider.EMAIL_OTP,
                            providerToken = wrongCodeToken,
                        )
                    assertIs<MomentsAccountOutcome.Unauthorized>(unauthorized)

                    // Signing in before creating an account returns AccountNotFound WITHOUT consuming OTP
                    val notFound =
                        core.moments.signInAccount(
                            provider = MomentAuthProvider.EMAIL_OTP,
                            providerToken = encodedWithId,
                        )
                    assertIs<MomentsAccountOutcome.AccountNotFound>(notFound)
                    assertTrue(notFound.messageVi.contains("Tạo tài khoản"))

                    // Same OTP challenge still works immediately on Sign-Up!
                    val created =
                        assertIs<MomentsAccountOutcome.Connected>(
                            core.moments.createAccount(
                                provider = MomentAuthProvider.EMAIL_OTP,
                                providerToken = encodedWithId,
                                displayName = "Minh Dev",
                                dateOfBirth = "2000-04-10",
                                ageAttested16Plus = true,
                            ),
                        ).account
                    assertTrue(created.isSignedIn)
                    assertNotNull(tokenStorage.read()?.refreshToken)

                    // Request second OTP -> duplicate createAccount returns AccountAlreadyExists WITHOUT burning OTP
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
                    val alreadyExists =
                        core.moments.createAccount(
                            provider = MomentAuthProvider.EMAIL_OTP,
                            providerToken = encoded2,
                            displayName = "Minh Dup",
                            dateOfBirth = "2000-04-10",
                            ageAttested16Plus = true,
                        )
                    assertIs<MomentsAccountOutcome.AccountAlreadyExists>(alreadyExists)
                    assertTrue(alreadyExists.messageVi.contains("Đăng nhập"))

                    // Same OTP2 still works immediately on Sign-In!
                    val signedIn =
                        assertIs<MomentsAccountOutcome.Connected>(
                            core.moments.signInAccount(
                                provider = MomentAuthProvider.EMAIL_OTP,
                                providerToken = encoded2,
                            ),
                        ).account
                    assertEquals(created.accountId, signedIn.accountId)
                }
            }
        }

    @Test
    fun `HttpMomentsTransport encodes provider_nonce, decodes refresh_token, and maps auth error outcomes`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val captured = mutableListOf<MomentsRawHttpRequest>()
            var otpChallengeResponse: MomentsRawHttpResponse =
                MomentsRawHttpResponse.Http(
                    statusCode = 201,
                    body = """{"challenge_id":"ch-http-1","expires_at_utc":"2026-12-05T09:10:00Z"}""",
                )
            var accountsResponse: MomentsRawHttpResponse =
                MomentsRawHttpResponse.Http(
                    statusCode = 201,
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
            var sessionsResponse: MomentsRawHttpResponse =
                MomentsRawHttpResponse.Http(
                    statusCode = 404,
                    body = """{"code":"ACCOUNT_NOT_FOUND","message":"No account"}""",
                )

            val rawClient =
                object : MomentsRawHttpClient {
                    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse {
                        captured.add(request)
                        return when {
                            request.url.endsWith("/auth/email-otp") -> otpChallengeResponse
                            request.url.endsWith("/accounts") -> accountsResponse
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

                    // 2. POST /accounts sends provider_nonce and persists both access_token + refresh_token
                    val connected =
                        assertIs<MomentsAccountOutcome.Connected>(
                            core.moments.createAccount(
                                provider = MomentAuthProvider.GOOGLE,
                                providerToken = "google.jwt.token",
                                displayName = "Lan HTTP",
                                dateOfBirth = "1999-05-01",
                                ageAttested16Plus = true,
                                providerNonce = "nonce-create-123",
                            ),
                        ).account
                    assertEquals("acc_http_1", connected.accountId)
                    assertEquals(
                        MomentsSessionTokens("ww_acc_http_1", "ww_ref_http_1"),
                        tokenStorage.read(),
                    )
                    val createReq = captured.last { it.url.endsWith("/accounts") }
                    assertTrue(createReq.jsonBody.orEmpty().contains(""""provider_nonce":"nonce-create-123""""))

                    // 3. POST /sessions sends provider_nonce and maps 404 ACCOUNT_NOT_FOUND + 401 UNAUTHORIZED
                    val notFound =
                        assertIs<MomentsAccountOutcome.AccountNotFound>(
                            core.moments.signInAccount(
                                provider = MomentAuthProvider.APPLE,
                                providerToken = "apple.jwt.token",
                                providerNonce = "nonce-signin-456",
                            ),
                        )
                    assertTrue(notFound.messageVi.isNotBlank())
                    val signInReq = captured.last { it.url.endsWith("/sessions") }
                    assertTrue(signInReq.jsonBody.orEmpty().contains(""""provider_nonce":"nonce-signin-456""""))

                    sessionsResponse =
                        MomentsRawHttpResponse.Http(
                            statusCode = 401,
                            body = """{"code":"UNAUTHORIZED","message":"Nonce replay"}""",
                        )
                    assertIs<MomentsAccountOutcome.Unauthorized>(
                        core.moments.signInAccount(
                            provider = MomentAuthProvider.APPLE,
                            providerToken = "apple.jwt.token",
                        ),
                    )
                    val noNonceReq = captured.last { it.url.endsWith("/sessions") }
                    assertFalse(noNonceReq.jsonBody.orEmpty().contains("provider_nonce"))

                    // 4. POST /accounts 401 UNAUTHORIZED (wrong Sign-Up OTP / token) + 409 + 429 + 403
                    accountsResponse =
                        MomentsRawHttpResponse.Http(
                            statusCode = 401,
                            body = """{"code":"UNAUTHORIZED","message":"Invalid provider authentication token"}""",
                        )
                    val badSignUpOtp =
                        assertIs<MomentsAccountOutcome.Unauthorized>(
                            core.moments.createAccount(
                                provider = MomentAuthProvider.EMAIL_OTP,
                                providerToken =
                                    core.moments.encodeEmailOtpToken(
                                        email = "lan@wordway.app",
                                        code = "999999",
                                        challengeId = "ch-http-1",
                                    ),
                                displayName = "Lan HTTP",
                                dateOfBirth = "1999-05-01",
                                ageAttested16Plus = true,
                            ),
                        )
                    assertTrue(badSignUpOtp.messageVi.isNotBlank())

                    accountsResponse =
                        MomentsRawHttpResponse.Http(
                            statusCode = 409,
                            body = """{"code":"ACCOUNT_ALREADY_EXISTS","message":"Duplicate"}""",
                        )
                    assertIs<MomentsAccountOutcome.AccountAlreadyExists>(
                        core.moments.createAccount(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "google.jwt.token",
                            displayName = "Lan HTTP",
                            dateOfBirth = "1999-05-01",
                            ageAttested16Plus = true,
                        ),
                    )

                    accountsResponse =
                        MomentsRawHttpResponse.Http(
                            statusCode = 429,
                            body = """{"code":"RATE_LIMITED","message":"Too many attempts"}""",
                            headers = mapOf("retry-after" to "30"),
                        )
                    val rateLimitedAcc =
                        assertIs<MomentsAccountOutcome.RateLimited>(
                            core.moments.createAccount(
                                provider = MomentAuthProvider.GOOGLE,
                                providerToken = "google.jwt.token",
                                displayName = "Lan HTTP",
                                dateOfBirth = "1999-05-01",
                                ageAttested16Plus = true,
                            ),
                        )
                    assertEquals(30, rateLimitedAcc.retryAfterSeconds)

                    accountsResponse =
                        MomentsRawHttpResponse.Http(
                            statusCode = 403,
                            body = """{"code":"AGE_GATE_UNDER_16","message":"Under 16"}""",
                        )
                    assertIs<MomentsAccountOutcome.AgeGateUnder16>(
                        core.moments.createAccount(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "google.jwt.token",
                            displayName = "Lan HTTP",
                            dateOfBirth = "1999-05-01",
                            ageAttested16Plus = true,
                        ),
                    )
                    assertTrue(core.moments.state.value.account.ageGateLockedUnder16)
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
                        if (request.url.endsWith("/accounts")) {
                            return MomentsRawHttpResponse.Http(
                                201,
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
                        core.moments.createAccount(
                            provider = MomentAuthProvider.APPLE,
                            providerToken = "apple-sf-token",
                            displayName = "An SF",
                            dateOfBirth = "1999-01-01",
                            ageAttested16Plus = true,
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
                            request.url.endsWith("/accounts") ->
                                MomentsRawHttpResponse.Http(
                                    201,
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
                        core.moments.createAccount(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "tok-a",
                            displayName = "An Exp",
                            dateOfBirth = "1999-01-01",
                            ageAttested16Plus = true,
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
                        core.moments.createAccount(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "tok-b",
                            displayName = "An Exp",
                            dateOfBirth = "1999-01-01",
                            ageAttested16Plus = true,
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
                        core.moments.createAccount(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "tok-c",
                            displayName = "An Exp",
                            dateOfBirth = "1999-01-01",
                            ageAttested16Plus = true,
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
                            request.url.endsWith("/accounts") ->
                                MomentsRawHttpResponse.Http(
                                    201,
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
                        core.moments.createAccount(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "tok-so-1",
                            displayName = "Minh SO",
                            dateOfBirth = "1999-05-01",
                            ageAttested16Plus = true,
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
                        core.moments.createAccount(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "tok-so-2",
                            displayName = "Minh SO",
                            dateOfBirth = "1999-05-01",
                            ageAttested16Plus = true,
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
                    transport.createAccount(
                        provider = MomentAuthProvider.GOOGLE,
                        providerToken = "google-replay-user",
                        displayName = "Replay User",
                        dateOfBirth = "2000-01-01",
                        ageAttested16Plus = true,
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
                        if (request.url.endsWith("/accounts")) {
                            return MomentsRawHttpResponse.Http(
                                201,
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
                        core.moments.createAccount(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "tok-stag",
                            displayName = "Staggered",
                            dateOfBirth = "1999-01-01",
                            ageAttested16Plus = true,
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
                            request.url.endsWith("/accounts") ->
                                MomentsRawHttpResponse.Http(
                                    201,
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
                        core.moments.createAccount(
                            provider = MomentAuthProvider.APPLE,
                            providerToken = "tok-race",
                            displayName = "Race",
                            dateOfBirth = "1999-01-01",
                            ageAttested16Plus = true,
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
                        if (request.url.endsWith("/accounts")) {
                            return MomentsRawHttpResponse.Http(
                                201,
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
                        core.moments.createAccount(
                            provider = MomentAuthProvider.GOOGLE,
                            providerToken = "tok-cancel-safe",
                            displayName = "Cancel Safe",
                            dateOfBirth = "1999-01-01",
                            ageAttested16Plus = true,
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
