package com.wordway.shared.core

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.Mastery
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.cards.CardOrigin
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.moments.DirectMomentTtl
import com.wordway.shared.core.moments.InMemoryDemoMomentsTransport
import com.wordway.shared.core.moments.MomentAuthProvider
import com.wordway.shared.core.moments.MomentReportReason
import com.wordway.shared.core.moments.PushTokenPlatform
import com.wordway.shared.core.moments.SaveMomentOutcome
import com.wordway.shared.core.moments.SendMomentOutcome
import com.wordway.shared.core.moments.SquarePhotoPayload
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WordwayM4MomentsCircleSafetyTest {
    private val sampleSha256 = "a".repeat(64)
    private val dec5th2026UtcMs = 1_796_461_200_000L

    private fun validSquarePhoto(uri: String = "file:///photos/matcha_1080.webp"): SquarePhotoPayload =
        SquarePhotoPayload(
            localUri = uri,
            contentType = "image/webp",
            widthPx = 1080,
            heightPx = 1080,
            byteSize = 64_000,
            sha256 = sampleSha256,
            exifStripped = true,
            facePlateBlurApplied = true,
        )

    private fun cardCandidate(
        term: String,
        sense: String,
        targetLanguage: TargetLanguage = TargetLanguage.EN,
    ): CardCandidate =
        CardCandidate(
            term = term,
            canonicalTerm = term.lowercase(),
            partOfSpeech = PartOfSpeech.NOUN,
            sense = sense,
            phonetic = "/$term/",
            example = CardExample(target = "Here is $term.", native = "Đây là $sense."),
            topic = "cafe",
            difficulty = Difficulty.A2,
            targetLanguage = targetLanguage,
            nativeLanguage = LanguageCode.VI,
        )

    @Test
    fun `AC-07_4 under-16 age gate locks Moments locally while offline core learning stays intact`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = InMemoryDemoMomentsTransport(clock = clock)
            val core = WordwayCore(driver = createInMemorySqlDriver(), clock = clock, momentsTransport = transport)

            // 1 day before 16th birthday -> blocked and locked locally
            val under16 =
                core.createMomentsAccount(
                    provider = MomentAuthProvider.EMAIL_OTP,
                    providerToken = "young-learner-otp",
                    displayName = "Minh Teen",
                    dateOfBirth = "2010-12-06",
                    ageAttested16Plus = true,
                )
            val failure = assertIs<CoreResult.Failure>(under16)
            assertEquals(CoreError.MomentsAgeGateLocked, failure.error)
            assertTrue(core.momentsAccount().ageGateLockedUnder16)
            assertFalse(core.momentsAccount().isSignedIn)

            // Retrying immediately with a fake older DOB stays blocked locally (F-84)
            val retryAttempt =
                core.createMomentsAccount(
                    provider = MomentAuthProvider.EMAIL_OTP,
                    providerToken = "young-learner-otp-2",
                    displayName = "Minh Fake",
                    dateOfBirth = "1998-01-01",
                    ageAttested16Plus = true,
                )
            assertEquals(CoreError.MomentsAgeGateLocked, assertIs<CoreResult.Failure>(retryAttempt).error)

            // Offline core learning continues seamlessly with zero Account required
            val track = core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
            assertEquals(TargetLanguage.EN, track.targetLanguage)
            val manual =
                core
                    .createManualCard(
                        ManualCardInput(
                            term = "notebook",
                            partOfSpeech = PartOfSpeech.NOUN,
                            sense = "sổ tay",
                        ),
                    ).getOrThrow()
            assertIs<SaveCardOutcome.Created>(manual)
            assertEquals(1, core.savedCardCount())
        }

    @Test
    fun `missing 16-plus checkbox on adult DOB returns validation error without permanently locking device`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = InMemoryDemoMomentsTransport(clock = clock)
            val core = WordwayCore(driver = createInMemorySqlDriver(), clock = clock, momentsTransport = transport)

            // Adult DOB (2003-05-15, age 23) who forgot to tick the 16+ checkbox must NOT be device-locked
            val missingCheckbox =
                core.createMomentsAccount(
                    provider = MomentAuthProvider.EMAIL_OTP,
                    providerToken = "minh@wordway.app",
                    displayName = "Minh",
                    dateOfBirth = "2003-05-15",
                    ageAttested16Plus = false,
                )
            val failure = assertIs<CoreResult.Failure>(missingCheckbox)
            assertIs<CoreError.InvalidMomentInput>(failure.error)
            assertFalse(core.momentsAccount().ageGateLockedUnder16)
            assertFalse(core.momentsAccount().isSignedIn)

            // Immediately ticking the checkbox and submitting succeeds cleanly
            val created =
                core
                    .createMomentsAccount(
                        provider = MomentAuthProvider.EMAIL_OTP,
                        providerToken = "minh@wordway.app",
                        displayName = "Minh",
                        dateOfBirth = "2003-05-15",
                        ageAttested16Plus = true,
                    ).getOrThrow()
            assertTrue(created.isSignedIn)
            assertFalse(created.ageGateLockedUnder16)
        }

    @Test
    fun `demo Moments transport rehydrates session across restart and supports demo invite`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val sharedDriver = createInMemorySqlDriver()

            // Session 1: create Moments account, connect demo friend, enable Discover
            val transport1 = InMemoryDemoMomentsTransport(clock = clock)
            val core1 = WordwayCore(driver = sharedDriver, clock = clock, momentsTransport = transport1)
            core1.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
            val acc1 =
                core1
                    .createMomentsAccount(
                        provider = MomentAuthProvider.EMAIL_OTP,
                        providerToken = "minh@wordway.app",
                        displayName = "Minh",
                        dateOfBirth = "2003-05-15",
                        ageAttested16Plus = true,
                    ).getOrThrow()
            assertTrue(acc1.isSignedIn)

            // Accept built-in local demo invite so solo beta testers can exercise Circle + Widget
            val demoFriend = core1.acceptFriendInvite(InMemoryDemoMomentsTransport.DEMO_FRIEND_INVITE_CODE).getOrThrow()
            assertTrue(demoFriend.displayName.isNotBlank())
            val inbox1 = core1.refreshMomentsInbox().getOrThrow()
            assertTrue(inbox1.isNotEmpty(), "Demo friend should deliver at least one sample Moment")
            core1.setDiscoverEnabled(true).getOrThrow()

            // Session 2 (simulated app restart): fresh InMemoryDemoMomentsTransport + same SQLite DB
            val transport2 = InMemoryDemoMomentsTransport(clock = clock)
            val core2 = WordwayCore(driver = sharedDriver, clock = clock, momentsTransport = transport2)

            assertTrue(core2.momentsAccount().isSignedIn)
            // Every Moments action MUST succeed without 401 UNAUTHORIZED after restart!
            val inviteAfterRestart = core2.createFriendInvite().getOrThrow()
            assertTrue(inviteAfterRestart.inviteCode.isNotBlank())
            val discoverAfterRestart = core2.refreshDiscoverFeed().getOrThrow()
            assertTrue(discoverAfterRestart.items.isNotEmpty())
            val friendsAfterRestart = core2.syncCircleFriends().getOrThrow()
            assertEquals(1, friendsAfterRestart.size)
            assertEquals(demoFriend.accountId, friendsAfterRestart.single().accountId)

            // Delete account also succeeds cleanly after restart
            core2.deleteMomentsAccount().getOrThrow()
            assertFalse(core2.momentsAccount().isSignedIn)
        }

    @Test
    fun `AC-07_1 and AC-07_2 DirectMoment snapshot survives withdrawal`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = InMemoryDemoMomentsTransport(clock = clock)

            val lanCore = WordwayCore(driver = createInMemorySqlDriver(), clock = clock, momentsTransport = transport)
            val minhCore = WordwayCore(driver = createInMemorySqlDriver(), clock = clock, momentsTransport = transport)
            lanCore.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
            minhCore.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

            val lanAcc =
                lanCore
                    .createMomentsAccount(
                        provider = MomentAuthProvider.EMAIL_OTP,
                        providerToken = "lan-token",
                        displayName = "Lan",
                        dateOfBirth = "2002-03-10",
                        ageAttested16Plus = true,
                    ).getOrThrow()
            val minhAcc =
                minhCore
                    .createMomentsAccount(
                        provider = MomentAuthProvider.APPLE,
                        providerToken = "minh-token",
                        displayName = "Minh",
                        dateOfBirth = "2001-07-22",
                        ageAttested16Plus = true,
                    ).getOrThrow()

            val invite = lanCore.createFriendInvite().getOrThrow()
            minhCore.acceptFriendInvite(invite.inviteCode).getOrThrow()
            lanCore.syncCircleFriends().getOrThrow()
            assertEquals(1, lanCore.circleFriends().size)
            assertEquals(1, minhCore.circleFriends().size)

            // Lan creates a Card and advances its Mastery locally
            val created =
                assertIs<SaveCardOutcome.Created>(
                    lanCore.saveCardCandidate(cardCandidate("matcha latte", "trà xanh sữa")).getOrThrow(),
                ).card
            lanCore.recordRecall(created.id, RecallSource.MINIGAME, passed = true).getOrThrow()

            // Lan sends immutable DirectMoment to Minh
            val sent =
                assertIs<SendMomentOutcome.Sent>(
                    lanCore
                        .sendDirectMoment(
                            cardId = created.id,
                            photo = validSquarePhoto(),
                            recipientAccountIds = listOf(requireNotNull(minhAcc.accountId)),
                            ttl = DirectMomentTtl.DAYS_7,
                        ).getOrThrow(),
                ).moment

            // Minh refreshes inbox and sees Moment on home-screen widget snapshot (F-74)
            val inbox = minhCore.refreshMomentsInbox().getOrThrow()
            assertEquals(1, inbox.size)
            assertEquals("matcha latte", inbox.first().term)
            val widget = assertNotNull(minhCore.latestWidgetMoment())
            assertEquals(sent.momentId, widget.momentId)
            assertEquals("Lan", widget.senderDisplayName)

            // Minh saves Moment as an independent Card -> fresh NEW mastery, origin MOMENT, sourceSender set
            val savedOutcome =
                assertIs<SaveMomentOutcome.Saved>(
                    minhCore.saveReceivedMomentAsCard(sent.momentId).getOrThrow(),
                )
            assertFalse(savedOutcome.trackCreated)
            assertEquals(CardOrigin.MOMENT, savedOutcome.card.origin)
            assertEquals(Mastery.NEW, savedOutcome.card.schedule.mastery)
            assertEquals(lanAcc.accountId, savedOutcome.card.sourceSender)

            // Lan sees Minh in saved_by_friends (F-79)
            val sentItems = lanCore.listSentMoments().getOrThrow()
            assertEquals(1, sentItems.first().saveCount)
            assertEquals(
                "Minh",
                sentItems
                    .first()
                    .savedByFriends
                    .first()
                    .displayName,
            )

            // Lan withdraws the Moment -> vanishes from Minh inbox & widget; saved Card stays intact (AC-07.1)
            lanCore.withdrawMoment(sent.momentId).getOrThrow()
            val refreshedInbox = minhCore.refreshMomentsInbox().getOrThrow()
            assertTrue(refreshedInbox.isEmpty())
            assertNull(minhCore.latestWidgetMoment())
            val preservedCard = assertNotNull(minhCore.card(savedOutcome.card.id))
            assertEquals("matcha latte", preservedCard.term)
            assertEquals("trà xanh sữa", preservedCard.sense)
        }

    @Test
    fun `AC-07_3 saving a received Moment in an unconfigured language prompts then creates the missing Track`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = InMemoryDemoMomentsTransport(clock = clock)
            val minhCore = WordwayCore(driver = createInMemorySqlDriver(), clock = clock, momentsTransport = transport)
            minhCore.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

            val minhAcc =
                minhCore
                    .createMomentsAccount(
                        provider = MomentAuthProvider.GOOGLE,
                        providerToken = "minh-ja-token",
                        displayName = "Minh",
                        dateOfBirth = "2000-02-02",
                        ageAttested16Plus = true,
                    ).getOrThrow()

            val jaMoment =
                transport.seedFriendMoment(
                    senderAccountId = "friend-kenji-001",
                    senderDisplayName = "Kenji",
                    recipientAccountId = requireNotNull(minhAcc.accountId),
                    term = "ラーメン",
                    sense = "mì ramen",
                    targetLanguage = TargetLanguage.JA,
                )
            minhCore.refreshMomentsInbox().getOrThrow()

            // First attempt without createMissingTrack returns TrackRequired prompt (AC-07.3)
            val prompt =
                assertIs<SaveMomentOutcome.TrackRequired>(
                    minhCore.saveReceivedMomentAsCard(jaMoment.momentId, createMissingTrack = false).getOrThrow(),
                )
            assertEquals(TargetLanguage.JA, prompt.targetLanguage)

            // Confirming with createMissingTrack = true creates the JA Track and saves the Card into it
            val saved =
                assertIs<SaveMomentOutcome.Saved>(
                    minhCore.saveReceivedMomentAsCard(jaMoment.momentId, createMissingTrack = true).getOrThrow(),
                )
            assertTrue(saved.trackCreated)
            assertTrue(minhCore.tracks().any { it.targetLanguage == TargetLanguage.JA })
            val jaTrack = minhCore.tracks().first { it.targetLanguage == TargetLanguage.JA }
            minhCore.switchActiveTrack(jaTrack.id).getOrThrow()
            assertEquals(1, minhCore.savedCardCount())
            assertEquals("ラーメン", minhCore.collection().first().term)
        }

    @Test
    fun `AC-07_5 and EC-37 block severs Circle, clears widget, and anonymizes saved Cards`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = InMemoryDemoMomentsTransport(clock = clock)
            val minhCore = WordwayCore(driver = createInMemorySqlDriver(), clock = clock, momentsTransport = transport)
            minhCore.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

            val minhAcc =
                minhCore
                    .createMomentsAccount(
                        provider = MomentAuthProvider.EMAIL_OTP,
                        providerToken = "minh-block-token",
                        displayName = "Minh",
                        dateOfBirth = "1999-09-09",
                        ageAttested16Plus = true,
                    ).getOrThrow()

            val senderId = "friend-tuan-009"
            val seeded =
                transport.seedFriendMoment(
                    senderAccountId = senderId,
                    senderDisplayName = "Tuan",
                    recipientAccountId = requireNotNull(minhAcc.accountId),
                    term = "croissant",
                    sense = "bánh sừng bò",
                )
            minhCore.refreshMomentsInbox().getOrThrow()
            assertNotNull(minhCore.latestWidgetMoment())

            val savedCard =
                assertIs<SaveMomentOutcome.Saved>(
                    minhCore.saveReceivedMomentAsCard(seeded.momentId).getOrThrow(),
                ).card
            assertEquals(senderId, savedCard.sourceSender)

            // Report Moment & register push token before blocking
            minhCore.reportMoment(seeded.momentId, MomentReportReason.INAPPROPRIATE_IMAGE, "Off-topic").getOrThrow()
            assertEquals(1, transport.reportCount())
            minhCore.registerPushToken(PushTokenPlatform.ANDROID_FCM, "fcm-device-token-1234567890").getOrThrow()
            assertEquals(
                "fcm-device-token-1234567890",
                transport.registeredPushToken(requireNotNull(minhAcc.accountId), PushTokenPlatform.ANDROID_FCM),
            )

            // Block Tuan -> friendship severed, cached Moments + widget cleared, saved Card kept with source_sender = null
            val blockOutcome = minhCore.blockSender(senderId, "Tuan").getOrThrow()
            assertTrue(blockOutcome.friendshipSevered)
            assertEquals(1, blockOutcome.cachedMomentsRemoved)
            assertEquals(1, blockOutcome.savedCardsAnonymized)
            assertTrue(minhCore.circleFriends().isEmpty())
            assertTrue(minhCore.cachedInboxMoments().isEmpty())
            assertNull(minhCore.latestWidgetMoment())

            val keptCard = assertNotNull(minhCore.card(savedCard.id))
            assertEquals("croissant", keptCard.term)
            assertNull(keptCard.sourceSender)
        }

    @Test
    fun `EC-36 EC-39 EC-40 offline outbox, widget isolation, and account deletion`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = InMemoryDemoMomentsTransport(clock = clock)
            val core = WordwayCore(driver = createInMemorySqlDriver(), clock = clock, momentsTransport = transport)
            val viewModel = WordwayViewModel(core)
            core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

            val me =
                viewModel
                    .createMomentsAccount(
                        provider = MomentAuthProvider.EMAIL_OTP,
                        providerToken = "me-offline-token",
                        displayName = "Hoa",
                        dateOfBirth = "2000-01-01",
                        ageAttested16Plus = true,
                    ).getOrThrow()
            val friendCore =
                WordwayCore(
                    driver = createInMemorySqlDriver(),
                    clock = clock,
                    momentsTransport = transport,
                )
            val friend =
                friendCore
                    .createMomentsAccount(
                        provider = MomentAuthProvider.EMAIL_OTP,
                        providerToken = "friend-offline-token",
                        displayName = "Nam",
                        dateOfBirth = "2000-01-02",
                        ageAttested16Plus = true,
                    ).getOrThrow()

            val invite = viewModel.createFriendInvite().getOrThrow()
            friendCore.acceptFriendInvite(invite.inviteCode).getOrThrow()
            viewModel.syncCircleFriends().getOrThrow()

            // Non-friend Moment is never cached or shown on widget (EC-39)
            transport.seedFriendMoment(
                senderAccountId = "stranger-999",
                senderDisplayName = "Stranger",
                recipientAccountId = requireNotNull(me.accountId),
                term = "spam",
                sense = "rác",
                ensureFriends = false,
            )
            viewModel.refreshMomentsInbox().getOrThrow()
            assertTrue(viewModel.cachedInboxMoments().isEmpty())
            assertNull(viewModel.latestWidgetMoment())

            val card =
                assertIs<SaveCardOutcome.Created>(
                    viewModel.saveCardCandidate(cardCandidate("espresso", "cà phê đậm")).getOrThrow(),
                ).card

            // Rejects audio MIME type and non-square photo (PRD 8.3, F-82)
            val audioReject =
                viewModel.sendDirectMoment(
                    cardId = card.id,
                    photo = validSquarePhoto().copy(contentType = "audio/mp4"),
                    recipientAccountIds = listOf(requireNotNull(friend.accountId)),
                )
            assertIs<CoreError.InvalidMomentInput>(assertIs<CoreResult.Failure>(audioReject).error)

            val nonSquareReject =
                viewModel.sendDirectMoment(
                    cardId = card.id,
                    photo = validSquarePhoto().copy(widthPx = 1080, heightPx = 720),
                    recipientAccountIds = listOf(requireNotNull(friend.accountId)),
                )
            assertIs<CoreError.InvalidMomentInput>(assertIs<CoreResult.Failure>(nonSquareReject).error)

            // Offline send queues cleanly into pending_moment_outbox and drains when back online (EC-36)
            val queued =
                assertIs<SendMomentOutcome.QueuedOffline>(
                    viewModel
                        .sendDirectMoment(
                            cardId = card.id,
                            photo = validSquarePhoto(),
                            recipientAccountIds = listOf(requireNotNull(friend.accountId)),
                            isOffline = true,
                        ).getOrThrow(),
                )
            assertEquals(1, viewModel.pendingMomentSends().size)
            assertEquals(card.id, queued.pending.cardId)

            val drained = viewModel.retryPendingMoments().getOrThrow()
            assertEquals(1, drained.sentCount)
            assertEquals(0, drained.remainingCount)
            assertEquals(1, friendCore.refreshMomentsInbox().getOrThrow().size)

            // Account deletion clears Moments state & returns 24h hard-delete window while keeping offline Cards (F-85)
            val deleteHours = viewModel.deleteMomentsAccount().getOrThrow()
            assertEquals(24, deleteHours)
            assertFalse(viewModel.momentsAccount().isSignedIn)
            assertEquals(1, viewModel.savedCardCount())
            viewModel.close()
        }
}
