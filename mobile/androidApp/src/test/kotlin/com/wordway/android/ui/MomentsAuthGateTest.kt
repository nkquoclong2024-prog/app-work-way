package com.wordway.android.ui

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.wordway.android.platform.AndroidGoogleSignInResult
import com.wordway.shared.core.Clock
import com.wordway.shared.core.EmailOtpChallengeOutcome
import com.wordway.shared.core.Level
import com.wordway.shared.core.MomentsAccountOutcome
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.moments.InMemoryDemoMomentsTransport
import com.wordway.shared.core.moments.InMemorySecureTokenStorage
import com.wordway.shared.core.moments.MomentsTransport
import com.wordway.shared.db.WordwayDatabase
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MomentsAuthGateTest {
    private val fixedClock =
        object : Clock {
            // 2026-12-08T05:00:00Z (12:00 ICT)
            override val utcMs: Long = 1_796_706_000_000L
            override val tzOffsetMinutes: Int = 420
        }

    private fun withCore(
        transport: MomentsTransport = InMemoryDemoMomentsTransport(clock = fixedClock),
        tokenStorage: InMemorySecureTokenStorage = InMemorySecureTokenStorage(),
        block: suspend (WordwayCore, InMemorySecureTokenStorage) -> Unit,
    ) = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        WordwayDatabase.Schema.create(driver)
        val core =
            WordwayCore(
                driver = driver,
                clock = fixedClock,
                momentsTransport = transport,
                secureTokenStorage = tokenStorage,
            )
        try {
            block(core, tokenStorage)
        } finally {
            core.close()
            driver.close()
        }
    }

    @Test
    fun `unified Google sign-in handles cancel, unavailable, and 1-tap find-or-create without DOB or 16-plus gate`() =
        withCore { core, tokenStorage ->
            val cancelled =
                MomentsAuthCoordinator.submitGoogle(
                    core = core,
                    requestGoogleSignIn = { AndroidGoogleSignInResult.Cancelled },
                )
            assertIs<MomentsGoogleFlowResult.Cancelled>(cancelled)
            assertFalse(core.moments.state.value.account.isSignedIn)
            assertNull(tokenStorage.read())

            val unavailable =
                MomentsAuthCoordinator.submitGoogle(
                    core = core,
                    requestGoogleSignIn = { AndroidGoogleSignInResult.Unavailable("Google chưa cấu hình.") },
                )
            val err = assertIs<MomentsGoogleFlowResult.ProviderError>(unavailable)
            assertEquals("Google chưa cấu hình.", err.messageVi)
            assertFalse(core.moments.state.value.account.isSignedIn)

            // First tap creates account atomically via signInWithProvider with zero DOB / 16+ inputs
            val createdRes =
                MomentsAuthCoordinator.submitGoogle(
                    core = core,
                    requestGoogleSignIn = {
                        AndroidGoogleSignInResult.Success(
                            idToken = "google-sub-minh-001",
                            rawNonce = "nonce-raw-001",
                        )
                    },
                    displayName = "Minh",
                )
            val createdAccount =
                assertIs<MomentsAccountOutcome.Connected>(
                    assertIs<MomentsGoogleFlowResult.AccountOutcome>(createdRes).outcome,
                )
            assertEquals("Minh", createdAccount.account.displayName)
            assertTrue(core.moments.state.value.account.isSignedIn)
            assertNotNull(tokenStorage.read()?.accessToken)
            assertNull(MomentsAuthCoordinator.noticeForAccountOutcome(createdAccount))

            // Sign out and tap Google again -> seamlessly signs in returning account with same ID
            val originalAccountId = createdAccount.account.accountId
            core.moments.signOut()
            assertFalse(core.moments.state.value.account.isSignedIn)

            val returningRes =
                MomentsAuthCoordinator.submitGoogle(
                    core = core,
                    requestGoogleSignIn = {
                        AndroidGoogleSignInResult.Success(
                            idToken = "google-sub-minh-001",
                            rawNonce = "nonce-raw-002",
                        )
                    },
                )
            val returningAccount =
                assertIs<MomentsAccountOutcome.Connected>(
                    assertIs<MomentsGoogleFlowResult.AccountOutcome>(returningRes).outcome,
                )
            assertEquals(originalAccountId, returningAccount.account.accountId)
            assertTrue(core.moments.state.value.account.isSignedIn)
        }

    @Test
    fun `unified Email OTP validates inputs, creates or signs in seamlessly, and preserves local cards on sign-out`() =
        withCore { core, tokenStorage ->
            // Invalid email blocked cleanly before calling transport
            val badEmailReq = MomentsAuthCoordinator.requestEmailOtp(core = core, email = "not-an-email")
            assertIs<MomentsEmailOtpRequestResult.InvalidInput>(badEmailReq)

            val badCodeSubmit =
                MomentsAuthCoordinator.submitEmailOtp(
                    core = core,
                    email = "lan@example.com",
                    code = "12ab",
                    challengeId = null,
                )
            assertIs<MomentsEmailOtpSubmitResult.InvalidInput>(badCodeSubmit)

            // 1. New email requests OTP & signs in / creates account in one step
            val firstOtp = MomentsAuthCoordinator.requestEmailOtp(core = core, email = "lan@example.com")
            val firstChallenge =
                assertIs<EmailOtpChallengeOutcome.Sent>(
                    assertIs<MomentsEmailOtpRequestResult.ChallengeOutcome>(firstOtp).outcome,
                )

            val created =
                MomentsAuthCoordinator.submitEmailOtp(
                    core = core,
                    email = "lan@example.com",
                    code = InMemoryDemoMomentsTransport.DEMO_EMAIL_OTP_CODE,
                    challengeId = firstChallenge.challengeId,
                )
            val connectedFirst =
                assertIs<MomentsAccountOutcome.Connected>(
                    assertIs<MomentsEmailOtpSubmitResult.AccountOutcome>(created).outcome,
                )
            assertTrue(core.moments.state.value.account.isSignedIn)
            assertNotNull(tokenStorage.read()?.accessToken)

            // 2. Non-destructive sign-out preserves local Track/Cards while clearing Moments tokens
            core.learner.createTrack(targetLanguage = TargetLanguage.EN, level = Level.A2)
            core.cards.createManualCard(ManualCardInput(term = "coffee", sense = "cà phê"))
            val cardsBefore = core.cards.collection().size
            assertTrue(cardsBefore >= 1)

            core.moments.signOut()
            assertFalse(core.moments.state.value.account.isSignedIn)
            assertNull(tokenStorage.read())
            assertEquals(cardsBefore, core.cards.collection().size)

            // 3. Returning email signs right back in through the exact same unified flow (zero tab switching!)
            val secondOtp = MomentsAuthCoordinator.requestEmailOtp(core = core, email = "lan@example.com")
            val secondChallenge =
                assertIs<EmailOtpChallengeOutcome.Sent>(
                    assertIs<MomentsEmailOtpRequestResult.ChallengeOutcome>(secondOtp).outcome,
                )

            val returning =
                MomentsAuthCoordinator.submitEmailOtp(
                    core = core,
                    email = "lan@example.com",
                    code = InMemoryDemoMomentsTransport.DEMO_EMAIL_OTP_CODE,
                    challengeId = secondChallenge.challengeId,
                )
            val connectedSecond =
                assertIs<MomentsAccountOutcome.Connected>(
                    assertIs<MomentsEmailOtpSubmitResult.AccountOutcome>(returning).outcome,
                )
            assertEquals(connectedFirst.account.accountId, connectedSecond.account.accountId)
            assertTrue(core.moments.state.value.account.isSignedIn)
            assertNotNull(tokenStorage.read()?.accessToken)
        }
}
