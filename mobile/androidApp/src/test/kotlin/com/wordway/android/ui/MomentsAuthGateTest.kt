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
    fun `under-16 date of birth on Sign-Up locks device locally without launching Google OAuth`() =
        withCore { core, tokenStorage ->
            var googleLaunched = false
            val result =
                MomentsAuthCoordinator.submitGoogle(
                    core = core,
                    draft =
                        MomentsAuthDraft(
                            tab = MomentsAuthTab.SIGN_UP,
                            displayName = "Bé An",
                            dateOfBirth = "2012-05-10",
                            ageAttested16Plus = true,
                        ),
                    requestGoogleSignIn = {
                        googleLaunched = true
                        AndroidGoogleSignInResult.Success("google-id-token", "raw-nonce-1")
                    },
                )

            val blocked = assertIs<MomentsGoogleFlowResult.BlockedBeforeOAuth>(result)
            assertTrue(blocked.lockedUnder16)
            assertFalse(googleLaunched, "Google OAuth must NEVER launch for under-16 Sign-Up")
            assertTrue(core.moments.state.value.account.ageGateLockedUnder16)
            assertFalse(core.moments.state.value.account.isSignedIn)
            assertNull(tokenStorage.read())
        }

    @Test
    fun `missing 16-plus attestation or under-16 DOB blocks Email OTP before sending challenge`() =
        withCore { core, _ ->
            val missingAttest =
                MomentsAuthCoordinator.requestEmailOtp(
                    core = core,
                    draft =
                        MomentsAuthDraft(
                            tab = MomentsAuthTab.SIGN_UP,
                            displayName = "Minh",
                            dateOfBirth = "2004-08-15",
                            ageAttested16Plus = false,
                        ),
                    email = "minh@example.com",
                )
            val blockedAttest = assertIs<MomentsEmailOtpRequestResult.BlockedBeforeOtp>(missingAttest)
            assertFalse(blockedAttest.lockedUnder16)
            assertFalse(core.moments.state.value.account.ageGateLockedUnder16)

            val under16Otp =
                MomentsAuthCoordinator.requestEmailOtp(
                    core = core,
                    draft =
                        MomentsAuthDraft(
                            tab = MomentsAuthTab.SIGN_UP,
                            displayName = "Bé Bi",
                            dateOfBirth = "2013-01-01",
                            ageAttested16Plus = true,
                        ),
                    email = "bi@example.com",
                )
            val blockedAge = assertIs<MomentsEmailOtpRequestResult.BlockedBeforeOtp>(under16Otp)
            assertTrue(blockedAge.lockedUnder16)
            assertTrue(core.moments.state.value.account.ageGateLockedUnder16)
        }

    @Test
    fun `eligible 16-plus Google Sign-Up connects account, stores secure tokens, and handles cancellation`() =
        withCore { core, tokenStorage ->
            val adultSignUp =
                MomentsAuthDraft(
                    tab = MomentsAuthTab.SIGN_UP,
                    displayName = "Minh",
                    dateOfBirth = "2004-08-15",
                    ageAttested16Plus = true,
                )
            val cancelled =
                MomentsAuthCoordinator.submitGoogle(
                    core = core,
                    draft = adultSignUp,
                    requestGoogleSignIn = { AndroidGoogleSignInResult.Cancelled },
                )
            assertIs<MomentsGoogleFlowResult.Cancelled>(cancelled)
            assertFalse(core.moments.state.value.account.isSignedIn)

            val result =
                MomentsAuthCoordinator.submitGoogle(
                    core = core,
                    draft = adultSignUp,
                    requestGoogleSignIn = {
                        AndroidGoogleSignInResult.Success(
                            idToken = "google-sub-minh-001",
                            rawNonce = "nonce-raw-001",
                        )
                    },
                )
            val accountRes = assertIs<MomentsGoogleFlowResult.AccountOutcome>(result)
            val connected = assertIs<MomentsAccountOutcome.Connected>(accountRes.outcome)
            assertEquals("Minh", connected.account.displayName)
            assertTrue(core.moments.state.value.account.isSignedIn)
            assertNotNull(tokenStorage.read()?.accessToken)
            assertNull(MomentsAuthCoordinator.noticeForAccountOutcome(connected))
        }

    @Test
    fun `Email OTP AccountNotFound and AccountAlreadyExists suggest tab switch without burning code`() =
        withCore { core, tokenStorage ->
            val signInDraft = MomentsAuthDraft(tab = MomentsAuthTab.SIGN_IN)
            val lanSignUpDraft =
                MomentsAuthDraft(
                    tab = MomentsAuthTab.SIGN_UP,
                    displayName = "Lan",
                    dateOfBirth = "2002-04-20",
                    ageAttested16Plus = true,
                )

            // 1. Learner tries Sign-In first with a new email -> AccountNotFound + switch to Sign-Up
            val firstOtp =
                MomentsAuthCoordinator.requestEmailOtp(
                    core = core,
                    draft = signInDraft,
                    email = "lan@example.com",
                )
            val firstChallenge =
                assertIs<EmailOtpChallengeOutcome.Sent>(
                    assertIs<MomentsEmailOtpRequestResult.ChallengeOutcome>(firstOtp).outcome,
                )

            val signInAttempt =
                MomentsAuthCoordinator.submitEmailOtp(
                    core = core,
                    draft = signInDraft,
                    email = "lan@example.com",
                    code = InMemoryDemoMomentsTransport.DEMO_EMAIL_OTP_CODE,
                    challengeId = firstChallenge.challengeId,
                )
            val notFoundOutcome =
                assertIs<MomentsAccountOutcome.AccountNotFound>(
                    assertIs<MomentsEmailOtpSubmitResult.AccountOutcome>(signInAttempt).outcome,
                )
            val switchToSignUpNotice = MomentsAuthCoordinator.noticeForAccountOutcome(notFoundOutcome)
            assertEquals(MomentsAuthTab.SIGN_UP, switchToSignUpNotice?.suggestedTab)

            // Same OTP code & challengeId still work immediately after switching to Sign-Up!
            val signUpWithSameCode =
                MomentsAuthCoordinator.submitEmailOtp(
                    core = core,
                    draft = lanSignUpDraft,
                    email = "lan@example.com",
                    code = InMemoryDemoMomentsTransport.DEMO_EMAIL_OTP_CODE,
                    challengeId = firstChallenge.challengeId,
                )
            assertIs<MomentsAccountOutcome.Connected>(
                assertIs<MomentsEmailOtpSubmitResult.AccountOutcome>(signUpWithSameCode).outcome,
            )
            assertTrue(core.moments.state.value.account.isSignedIn)

            // 2. Non-destructive sign-out preserves local Track/Cards while clearing Moments tokens
            core.learner.createTrack(targetLanguage = TargetLanguage.EN, level = Level.A2)
            core.cards.createManualCard(ManualCardInput(term = "coffee", sense = "cà phê"))
            val cardsBefore = core.cards.collection().size
            assertTrue(cardsBefore >= 1)

            core.moments.signOut()
            assertFalse(core.moments.state.value.account.isSignedIn)
            assertNull(tokenStorage.read())
            assertEquals(cardsBefore, core.cards.collection().size)

            // 3. Learner tries Sign-Up again with existing email -> AccountAlreadyExists + switch to Sign-In
            val secondOtp =
                MomentsAuthCoordinator.requestEmailOtp(
                    core = core,
                    draft = lanSignUpDraft,
                    email = "lan@example.com",
                )
            val secondChallenge =
                assertIs<EmailOtpChallengeOutcome.Sent>(
                    assertIs<MomentsEmailOtpRequestResult.ChallengeOutcome>(secondOtp).outcome,
                )

            val duplicateSignUp =
                MomentsAuthCoordinator.submitEmailOtp(
                    core = core,
                    draft = lanSignUpDraft,
                    email = "lan@example.com",
                    code = InMemoryDemoMomentsTransport.DEMO_EMAIL_OTP_CODE,
                    challengeId = secondChallenge.challengeId,
                )
            val alreadyExistsOutcome =
                assertIs<MomentsAccountOutcome.AccountAlreadyExists>(
                    assertIs<MomentsEmailOtpSubmitResult.AccountOutcome>(duplicateSignUp).outcome,
                )
            val switchToSignInNotice = MomentsAuthCoordinator.noticeForAccountOutcome(alreadyExistsOutcome)
            assertEquals(MomentsAuthTab.SIGN_IN, switchToSignInNotice?.suggestedTab)

            // Same OTP code & challengeId work immediately after switching to Sign-In!
            val signInWithSameCode =
                MomentsAuthCoordinator.submitEmailOtp(
                    core = core,
                    draft = signInDraft,
                    email = "lan@example.com",
                    code = InMemoryDemoMomentsTransport.DEMO_EMAIL_OTP_CODE,
                    challengeId = secondChallenge.challengeId,
                )
            assertIs<MomentsAccountOutcome.Connected>(
                assertIs<MomentsEmailOtpSubmitResult.AccountOutcome>(signInWithSameCode).outcome,
            )
            assertTrue(core.moments.state.value.account.isSignedIn)
            assertNotNull(tokenStorage.read()?.accessToken)
        }

    @Test
    fun `formatDateOfBirthIso pads valid calendar dates and rejects invalid calendar dates`() {
        assertEquals("2002-09-05", formatDateOfBirthIso("5", "9", "2002"))
        assertEquals("2000-02-29", formatDateOfBirthIso("29", "2", "2000"))
        assertEquals("1999-12-31", formatDateOfBirthIso("31", "12", "1999"))

        assertNull(formatDateOfBirthIso("31", "2", "2000"))
        assertNull(formatDateOfBirthIso("29", "2", "2001"))
        assertNull(formatDateOfBirthIso("0", "5", "2000"))
        assertNull(formatDateOfBirthIso("5", "13", "2000"))
        assertNull(formatDateOfBirthIso("5", "9", "02"))
        assertNull(formatDateOfBirthIso("", "9", "2002"))
        assertNull(formatDateOfBirthIso("ab", "9", "2002"))

        val signUpTabLabel = MomentsAuthTab.SIGN_UP.shortTabLabelVi
        val signInTabLabel = MomentsAuthTab.SIGN_IN.shortTabLabelVi
        assertTrue(signUpTabLabel.isNotBlank() && signInTabLabel.isNotBlank())
        assertTrue(signUpTabLabel != signInTabLabel, "Sign-Up and Sign-In tab labels must be distinct")
        assertTrue(
            signUpTabLabel.length <= 16 && signInTabLabel.length <= 16,
            "Segmented auth tab labels must fit single-line pills (<= 16 chars)",
        )
        assertTrue(signUpTabLabel.contains("16+"), "Sign-Up segmented label must preserve the 16+ age-gate cue")
    }
}
