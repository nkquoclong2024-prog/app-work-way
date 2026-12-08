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
import com.wordway.shared.core.moments.InMemorySecureTokenStorage
import com.wordway.shared.core.moments.MomentAuthProvider
import com.wordway.shared.core.moments.MomentReportReason
import com.wordway.shared.core.moments.PushTokenPlatform
import com.wordway.shared.core.moments.SquarePhotoPayload
import com.wordway.shared.core.moments.TestMomentsTransport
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
            val transport = TestMomentsTransport(clock = clock)
            createInMemorySqlDriver().use { driver ->
                WordwayCore(driver = driver, clock = clock, momentsTransport = transport).use { core ->
                    // 1 day before 16th birthday -> blocked and locked locally
                    val under16 =
                        core.moments.createAccount(
                            provider = MomentAuthProvider.EMAIL_OTP,
                            providerToken = "young-learner-otp",
                            displayName = "Minh Teen",
                            dateOfBirth = "2010-12-06",
                            ageAttested16Plus = true,
                        )
                    assertIs<MomentsAccountOutcome.AgeGateUnder16>(under16)
                    assertTrue(core.moments.account().ageGateLockedUnder16)
                    assertFalse(core.moments.account().isSignedIn)

                    // Retrying immediately with a fake older DOB stays blocked locally (F-84)
                    val retryAttempt =
                        core.moments.createAccount(
                            provider = MomentAuthProvider.EMAIL_OTP,
                            providerToken = "young-learner-otp-2",
                            displayName = "Minh Fake",
                            dateOfBirth = "1998-01-01",
                            ageAttested16Plus = true,
                        )
                    assertIs<MomentsAccountOutcome.AgeGateUnder16>(retryAttempt)

                    // Offline core learning continues seamlessly with zero Account required
                    val track =
                        assertIs<TrackMutationOutcome.Succeeded>(
                            core.learner.createTrack(TargetLanguage.EN, Level.A2),
                        ).track
                    assertEquals(TargetLanguage.EN, track.targetLanguage)
                    val manual =
                        assertIs<CardSaveOutcome.Saved>(
                            core.cards.createManualCard(
                                ManualCardInput(
                                    term = "notebook",
                                    partOfSpeech = PartOfSpeech.NOUN,
                                    sense = "sổ tay",
                                ),
                            ),
                        ).outcome
                    assertIs<SaveCardOutcome.Created>(manual)
                    assertEquals(1, core.cards.savedCardCount())
                }
            }
        }

    @Test
    fun `missing 16-plus checkbox on adult DOB returns validation error without permanently locking device`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = TestMomentsTransport(clock = clock)
            createInMemorySqlDriver().use { driver ->
                WordwayCore(driver = driver, clock = clock, momentsTransport = transport).use { core ->
                    // Adult DOB (2003-05-15, age 23) who forgot to tick the 16+ checkbox must NOT be device-locked
                    val missingCheckbox =
                        core.moments.createAccount(
                            provider = MomentAuthProvider.EMAIL_OTP,
                            providerToken = "minh@wordway.app",
                            displayName = "Minh",
                            dateOfBirth = "2003-05-15",
                            ageAttested16Plus = false,
                        )
                    val failure = assertIs<MomentsAccountOutcome.Failed>(missingCheckbox)
                    assertIs<CoreError.InvalidMomentInput>(failure.error)
                    assertFalse(core.moments.account().ageGateLockedUnder16)
                    assertFalse(core.moments.account().isSignedIn)

                    // Immediately ticking the checkbox and submitting succeeds cleanly
                    val created =
                        assertIs<MomentsAccountOutcome.Connected>(
                            core.moments.createAccount(
                                provider = MomentAuthProvider.EMAIL_OTP,
                                providerToken = "minh@wordway.app",
                                displayName = "Minh",
                                dateOfBirth = "2003-05-15",
                                ageAttested16Plus = true,
                            ),
                        ).account
                    assertTrue(created.isSignedIn)
                    assertFalse(created.ageGateLockedUnder16)
                }
            }
        }

    @Test
    fun `demo Moments transport rehydrates session across restart and supports demo invite`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            createInMemorySqlDriver().use { sharedDriver ->
                val sharedTokenStorage = InMemorySecureTokenStorage()
                // Session 1: create Moments account, connect demo friend, enable Discover
                val transport1 = InMemoryDemoMomentsTransport(clock = clock)
                val demoFriendAccountId: String
                WordwayCore(
                    driver = sharedDriver,
                    clock = clock,
                    momentsTransport = transport1,
                    secureTokenStorage = sharedTokenStorage,
                ).use { core1 ->
                    assertIs<TrackMutationOutcome.Succeeded>(core1.learner.createTrack(TargetLanguage.EN, Level.A2))
                    val acc1 =
                        assertIs<MomentsAccountOutcome.Connected>(
                            core1.moments.createAccount(
                                provider = MomentAuthProvider.EMAIL_OTP,
                                providerToken = "minh@wordway.app",
                                displayName = "Minh",
                                dateOfBirth = "2003-05-15",
                                ageAttested16Plus = true,
                            ),
                        ).account
                    assertTrue(acc1.isSignedIn)

                    // Accept built-in local demo invite so solo beta testers can exercise Circle + Widget
                    val demoFriend =
                        assertIs<CircleFriendOutcome.Added>(
                            core1.moments.acceptFriendInvite(InMemoryDemoMomentsTransport.DEMO_FRIEND_INVITE_CODE),
                        ).friend
                    assertTrue(demoFriend.displayName.isNotBlank())
                    demoFriendAccountId = demoFriend.accountId
                    val inbox1 = assertIs<MomentsInboxOutcome.Loaded>(core1.moments.refreshInbox()).moments
                    assertTrue(inbox1.isNotEmpty(), "Demo friend should deliver at least one sample Moment")
                    assertIs<DiscoverToggleOutcome.Updated>(core1.moments.setDiscoverEnabled(true))
                }

                // Session 2 (simulated app restart): fresh InMemoryDemoMomentsTransport + same SQLite DB + Keystore
                val transport2 = InMemoryDemoMomentsTransport(clock = clock)
                WordwayCore(
                    driver = sharedDriver,
                    clock = clock,
                    momentsTransport = transport2,
                    secureTokenStorage = sharedTokenStorage,
                ).use { core2 ->
                    assertTrue(core2.moments.account().isSignedIn)
                    // Every Moments action MUST succeed without 401 UNAUTHORIZED after restart!
                    val inviteAfterRestart =
                        assertIs<FriendInviteOutcome.Created>(core2.moments.createFriendInvite()).invite
                    assertTrue(inviteAfterRestart.inviteCode.isNotBlank())
                    val discoverAfterRestart =
                        assertIs<DiscoverFeedOutcome.Loaded>(core2.moments.refreshDiscoverFeed()).feedState
                    assertTrue(discoverAfterRestart.items.isNotEmpty())
                    val friendsAfterRestart =
                        assertIs<CircleSyncOutcome.Synced>(core2.moments.syncCircleFriends()).friends
                    assertEquals(1, friendsAfterRestart.size)
                    assertEquals(demoFriendAccountId, friendsAfterRestart.single().accountId)

                    // Delete account also succeeds cleanly after restart
                    assertIs<DeleteMomentsAccountOutcome.Deleted>(core2.moments.deleteAccount())
                    assertFalse(core2.moments.account().isSignedIn)
                }
            }
        }

    @Test
    fun `AC-07_1 and AC-07_2 DirectMoment snapshot survives withdrawal`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = TestMomentsTransport(clock = clock)

            createInMemorySqlDriver().use { lanDriver ->
                createInMemorySqlDriver().use { minhDriver ->
                    WordwayCore(driver = lanDriver, clock = clock, momentsTransport = transport).use { lanCore ->
                        WordwayCore(driver = minhDriver, clock = clock, momentsTransport = transport).use { minhCore ->
                            assertIs<TrackMutationOutcome.Succeeded>(
                                lanCore.learner.createTrack(TargetLanguage.EN, Level.A2),
                            )
                            assertIs<TrackMutationOutcome.Succeeded>(
                                minhCore.learner.createTrack(TargetLanguage.EN, Level.A2),
                            )

                            val lanAcc =
                                assertIs<MomentsAccountOutcome.Connected>(
                                    lanCore.moments.createAccount(
                                        provider = MomentAuthProvider.EMAIL_OTP,
                                        providerToken = "lan-token",
                                        displayName = "Lan",
                                        dateOfBirth = "2002-03-10",
                                        ageAttested16Plus = true,
                                    ),
                                ).account
                            val minhAcc =
                                assertIs<MomentsAccountOutcome.Connected>(
                                    minhCore.moments.createAccount(
                                        provider = MomentAuthProvider.APPLE,
                                        providerToken = "minh-token",
                                        displayName = "Minh",
                                        dateOfBirth = "2001-07-22",
                                        ageAttested16Plus = true,
                                    ),
                                ).account

                            val invite =
                                assertIs<FriendInviteOutcome.Created>(lanCore.moments.createFriendInvite()).invite
                            assertIs<CircleFriendOutcome.Added>(minhCore.moments.acceptFriendInvite(invite.inviteCode))
                            assertIs<CircleSyncOutcome.Synced>(lanCore.moments.syncCircleFriends())
                            assertEquals(1, lanCore.moments.circleFriends().size)
                            assertEquals(1, minhCore.moments.circleFriends().size)

                            // Lan creates a Card and advances its Mastery locally
                            val created =
                                assertIs<SaveCardOutcome.Created>(
                                    assertIs<CardSaveOutcome.Saved>(
                                        lanCore.cards.saveCandidate(cardCandidate("matcha latte", "trà xanh sữa")),
                                    ).outcome,
                                ).card
                            assertIs<RecallMutationOutcome.Recorded>(
                                lanCore.cards.recordRecall(created.id, RecallSource.MINIGAME, passed = true),
                            )

                            // Lan sends immutable DirectMoment to Minh
                            val sent =
                                assertIs<DirectMomentSendOutcome.Sent>(
                                    lanCore.moments.sendDirectMoment(
                                        cardId = created.id,
                                        photo = validSquarePhoto(),
                                        recipientAccountIds = listOf(requireNotNull(minhAcc.accountId)),
                                        ttl = DirectMomentTtl.DAYS_7,
                                    ),
                                ).moment

                            // Minh refreshes inbox and sees Moment on home-screen widget snapshot (F-74)
                            val inbox = assertIs<MomentsInboxOutcome.Loaded>(minhCore.moments.refreshInbox()).moments
                            assertEquals(1, inbox.size)
                            assertEquals("matcha latte", inbox.first().term)
                            val widget = assertNotNull(minhCore.moments.latestWidgetMoment())
                            assertEquals(sent.momentId, widget.momentId)
                            assertEquals("Lan", widget.senderDisplayName)

                            // Minh saves Moment as an independent Card -> fresh NEW mastery, origin MOMENT, sourceSender set
                            val savedOutcome =
                                assertIs<SaveReceivedMomentOutcome.Saved>(
                                    minhCore.moments.saveReceivedMomentAsCard(sent.momentId),
                                )
                            assertFalse(savedOutcome.trackCreated)
                            assertEquals(CardOrigin.MOMENT, savedOutcome.card.origin)
                            assertEquals(Mastery.NEW, savedOutcome.card.schedule.mastery)
                            assertEquals(lanAcc.accountId, savedOutcome.card.sourceSender)

                            // Lan sees Minh in saved_by_friends (F-79)
                            val sentItems =
                                assertIs<SentMomentsOutcome.Loaded>(lanCore.moments.listSentMoments()).items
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
                            assertIs<MomentsActionOutcome.Succeeded>(lanCore.moments.withdrawMoment(sent.momentId))
                            val refreshedInbox =
                                assertIs<MomentsInboxOutcome.Loaded>(minhCore.moments.refreshInbox()).moments
                            assertTrue(refreshedInbox.isEmpty())
                            assertNull(minhCore.moments.latestWidgetMoment())
                            val preservedCard = assertNotNull(minhCore.cards.card(savedOutcome.card.id))
                            assertEquals("matcha latte", preservedCard.term)
                            assertEquals("trà xanh sữa", preservedCard.sense)
                        }
                    }
                }
            }
        }

    @Test
    fun `AC-07_3 saving a received Moment in an unconfigured language prompts then creates the missing Track`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = TestMomentsTransport(clock = clock)
            createInMemorySqlDriver().use { driver ->
                WordwayCore(driver = driver, clock = clock, momentsTransport = transport).use { minhCore ->
                    assertIs<TrackMutationOutcome.Succeeded>(minhCore.learner.createTrack(TargetLanguage.EN, Level.A2))

                    val minhAcc =
                        assertIs<MomentsAccountOutcome.Connected>(
                            minhCore.moments.createAccount(
                                provider = MomentAuthProvider.GOOGLE,
                                providerToken = "minh-ja-token",
                                displayName = "Minh",
                                dateOfBirth = "2000-02-02",
                                ageAttested16Plus = true,
                            ),
                        ).account

                    val jaMoment =
                        transport.seedFriendMoment(
                            senderAccountId = "friend-kenji-001",
                            senderDisplayName = "Kenji",
                            recipientAccountId = requireNotNull(minhAcc.accountId),
                            term = "ラーメン",
                            sense = "mì ramen",
                            targetLanguage = TargetLanguage.JA,
                        )
                    assertIs<MomentsInboxOutcome.Loaded>(minhCore.moments.refreshInbox())

                    // First attempt without createMissingTrack returns TrackRequired prompt (AC-07.3)
                    val prompt =
                        assertIs<SaveReceivedMomentOutcome.TrackRequired>(
                            minhCore.moments.saveReceivedMomentAsCard(jaMoment.momentId, createMissingTrack = false),
                        )
                    assertEquals(TargetLanguage.JA, prompt.targetLanguage)
                    assertEquals(
                        MissingTrackRequirement(jaMoment.momentId, TargetLanguage.JA),
                        minhCore.moments.state.value.missingTrackRequirement,
                    )

                    // Confirming with createMissingTrack = true creates the JA Track and saves the Card into it
                    val saved =
                        assertIs<SaveReceivedMomentOutcome.Saved>(
                            minhCore.moments.saveReceivedMomentAsCard(jaMoment.momentId, createMissingTrack = true),
                        )
                    assertTrue(saved.trackCreated)
                    assertTrue(minhCore.learner.tracks().any { it.targetLanguage == TargetLanguage.JA })
                    val jaTrack = minhCore.learner.tracks().first { it.targetLanguage == TargetLanguage.JA }
                    assertIs<TrackMutationOutcome.Succeeded>(minhCore.learner.switchActiveTrack(jaTrack.id))
                    assertEquals(1, minhCore.cards.savedCardCount())
                    val jaCollection = minhCore.cards.collection()
                    assertEquals("ラーメン", jaCollection.first().term)
                }
            }
        }

    @Test
    fun `AC-07_5 and EC-37 block severs Circle, clears widget, and anonymizes saved Cards`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = TestMomentsTransport(clock = clock)
            createInMemorySqlDriver().use { driver ->
                WordwayCore(driver = driver, clock = clock, momentsTransport = transport).use { minhCore ->
                    assertIs<TrackMutationOutcome.Succeeded>(minhCore.learner.createTrack(TargetLanguage.EN, Level.A2))

                    val minhAcc =
                        assertIs<MomentsAccountOutcome.Connected>(
                            minhCore.moments.createAccount(
                                provider = MomentAuthProvider.EMAIL_OTP,
                                providerToken = "minh-block-token",
                                displayName = "Minh",
                                dateOfBirth = "1999-09-09",
                                ageAttested16Plus = true,
                            ),
                        ).account

                    val senderId = "friend-tuan-009"
                    val seeded =
                        transport.seedFriendMoment(
                            senderAccountId = senderId,
                            senderDisplayName = "Tuan",
                            recipientAccountId = requireNotNull(minhAcc.accountId),
                            term = "croissant",
                            sense = "bánh sừng bò",
                        )
                    assertIs<MomentsInboxOutcome.Loaded>(minhCore.moments.refreshInbox())
                    assertNotNull(minhCore.moments.latestWidgetMoment())

                    val savedCard =
                        assertIs<SaveReceivedMomentOutcome.Saved>(
                            minhCore.moments.saveReceivedMomentAsCard(seeded.momentId),
                        ).card
                    assertEquals(senderId, savedCard.sourceSender)

                    // Report Moment & register push token before blocking
                    assertIs<MomentReportOutcome.Reported>(
                        minhCore.moments.reportMoment(
                            seeded.momentId,
                            MomentReportReason.INAPPROPRIATE_IMAGE,
                            "Off-topic",
                        ),
                    )
                    assertEquals(1, transport.reportCount())
                    assertIs<MomentsActionOutcome.Succeeded>(
                        minhCore.moments.registerPushToken(
                            PushTokenPlatform.ANDROID_FCM,
                            "fcm-device-token-1234567890",
                        ),
                    )
                    assertEquals(
                        "fcm-device-token-1234567890",
                        transport.registeredPushToken(requireNotNull(minhAcc.accountId), PushTokenPlatform.ANDROID_FCM),
                    )

                    // Block Tuan -> friendship severed, cached Moments + widget cleared, saved Card kept with source_sender = null
                    val blockOutcome =
                        assertIs<BlockSenderActionOutcome.Blocked>(
                            minhCore.moments.blockSender(senderId, "Tuan"),
                        ).outcome
                    assertTrue(blockOutcome.friendshipSevered)
                    assertEquals(1, blockOutcome.cachedMomentsRemoved)
                    assertEquals(1, blockOutcome.savedCardsAnonymized)
                    assertTrue(minhCore.moments.circleFriends().isEmpty())
                    assertTrue(minhCore.moments.inboxMoments().isEmpty())
                    assertNull(minhCore.moments.latestWidgetMoment())

                    val keptCard = assertNotNull(minhCore.cards.card(savedCard.id))
                    assertEquals("croissant", keptCard.term)
                    assertNull(keptCard.sourceSender)
                }
            }
        }

    @Test
    fun `EC-36 EC-39 EC-40 offline outbox, widget isolation, and account deletion`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = TestMomentsTransport(clock = clock)
            createInMemorySqlDriver().use { driver ->
                createInMemorySqlDriver().use { friendDriver ->
                    WordwayCore(driver = driver, clock = clock, momentsTransport = transport).use { core ->
                        WordwayCore(
                            driver = friendDriver,
                            clock = clock,
                            momentsTransport = transport,
                        ).use { friendCore ->
                            assertIs<TrackMutationOutcome.Succeeded>(
                                core.learner.createTrack(TargetLanguage.EN, Level.A2),
                            )

                            val me =
                                assertIs<MomentsAccountOutcome.Connected>(
                                    core.moments.createAccount(
                                        provider = MomentAuthProvider.EMAIL_OTP,
                                        providerToken = "me-offline-token",
                                        displayName = "Hoa",
                                        dateOfBirth = "2000-01-01",
                                        ageAttested16Plus = true,
                                    ),
                                ).account
                            val friend =
                                assertIs<MomentsAccountOutcome.Connected>(
                                    friendCore.moments.createAccount(
                                        provider = MomentAuthProvider.EMAIL_OTP,
                                        providerToken = "friend-offline-token",
                                        displayName = "Nam",
                                        dateOfBirth = "2000-01-02",
                                        ageAttested16Plus = true,
                                    ),
                                ).account

                            val invite = assertIs<FriendInviteOutcome.Created>(core.moments.createFriendInvite()).invite
                            assertIs<CircleFriendOutcome.Added>(
                                friendCore.moments.acceptFriendInvite(invite.inviteCode),
                            )
                            assertIs<CircleSyncOutcome.Synced>(core.moments.syncCircleFriends())

                            // Non-friend Moment is never cached or shown on widget (EC-39)
                            transport.seedFriendMoment(
                                senderAccountId = "stranger-999",
                                senderDisplayName = "Stranger",
                                recipientAccountId = requireNotNull(me.accountId),
                                term = "spam",
                                sense = "rác",
                                ensureFriends = false,
                            )
                            assertIs<MomentsInboxOutcome.Loaded>(core.moments.refreshInbox())
                            assertTrue(core.moments.inboxMoments().isEmpty())
                            assertNull(core.moments.latestWidgetMoment())

                            val card =
                                assertIs<SaveCardOutcome.Created>(
                                    assertIs<CardSaveOutcome.Saved>(
                                        core.cards.saveCandidate(cardCandidate("espresso", "cà phê đậm")),
                                    ).outcome,
                                ).card

                            // Rejects audio MIME type and non-square photo (PRD 8.3, F-82)
                            val audioReject =
                                core.moments.sendDirectMoment(
                                    cardId = card.id,
                                    photo = validSquarePhoto().copy(contentType = "audio/mp4"),
                                    recipientAccountIds = listOf(requireNotNull(friend.accountId)),
                                )
                            assertIs<CoreError.InvalidMomentInput>(
                                assertIs<DirectMomentSendOutcome.Failed>(audioReject).error,
                            )

                            val nonSquareReject =
                                core.moments.sendDirectMoment(
                                    cardId = card.id,
                                    photo = validSquarePhoto().copy(widthPx = 1080, heightPx = 720),
                                    recipientAccountIds = listOf(requireNotNull(friend.accountId)),
                                )
                            assertIs<CoreError.InvalidMomentInput>(
                                assertIs<DirectMomentSendOutcome.Failed>(nonSquareReject).error,
                            )

                            // Offline send queues cleanly into pending_moment_outbox and drains when back online (EC-36)
                            val queued =
                                assertIs<DirectMomentSendOutcome.QueuedOffline>(
                                    core.moments.sendDirectMoment(
                                        cardId = card.id,
                                        photo = validSquarePhoto(),
                                        recipientAccountIds = listOf(requireNotNull(friend.accountId)),
                                        isOffline = true,
                                    ),
                                )
                            assertEquals(1, core.moments.pendingSends().size)
                            assertEquals(card.id, queued.pending.cardId)

                            val drained =
                                assertIs<RetryPendingMomentsOutcome.Drained>(core.moments.retryPendingMoments()).result
                            assertEquals(1, drained.sentCount)
                            assertEquals(0, drained.remainingCount)
                            assertEquals(
                                1,
                                assertIs<MomentsInboxOutcome.Loaded>(friendCore.moments.refreshInbox()).moments.size,
                            )

                            // Account deletion clears Moments state & returns 24h hard-delete window while keeping offline Cards (F-85)
                            val deleteHours =
                                assertIs<DeleteMomentsAccountOutcome.Deleted>(
                                    core.moments.deleteAccount(),
                                ).hardDeleteHours
                            assertEquals(24, deleteHours)
                            assertFalse(core.moments.account().isSignedIn)
                            assertEquals(1, core.cards.savedCardCount())
                        }
                    }
                }
            }
        }

    @Test
    fun `saving received DirectMoment with uppercase or padded term normalizes canonicalTerm without crashing`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = TestMomentsTransport(clock = clock)
            createInMemorySqlDriver().use { driver ->
                WordwayCore(driver = driver, clock = clock, momentsTransport = transport).use { minhCore ->
                    assertIs<TrackMutationOutcome.Succeeded>(minhCore.learner.createTrack(TargetLanguage.EN, Level.A2))

                    val minhAcc =
                        assertIs<MomentsAccountOutcome.Connected>(
                            minhCore.moments.createAccount(
                                provider = MomentAuthProvider.EMAIL_OTP,
                                providerToken = "minh-upper-direct",
                                displayName = "Minh",
                                dateOfBirth = "2001-05-10",
                                ageAttested16Plus = true,
                            ),
                        ).account

                    val parisMoment =
                        transport.seedFriendMoment(
                            senderAccountId = "friend-claire-001",
                            senderDisplayName = "Claire",
                            recipientAccountId = requireNotNull(minhAcc.accountId),
                            term = "Paris",
                            sense = "thủ đô Paris",
                            targetLanguage = TargetLanguage.EN,
                        )
                    val icedCoffeeMoment =
                        transport.seedFriendMoment(
                            senderAccountId = "friend-claire-001",
                            senderDisplayName = "Claire",
                            recipientAccountId = requireNotNull(minhAcc.accountId),
                            term = "  Iced Coffee  ",
                            sense = "cà phê đá",
                            targetLanguage = TargetLanguage.EN,
                        )
                    val articleMoment =
                        transport.seedFriendMoment(
                            senderAccountId = "friend-claire-001",
                            senderDisplayName = "Claire",
                            recipientAccountId = requireNotNull(minhAcc.accountId),
                            term = "  The  Espresso  ",
                            sense = "cà phê espresso",
                            targetLanguage = TargetLanguage.EN,
                        )

                    assertIs<MomentsInboxOutcome.Loaded>(minhCore.moments.refreshInbox())

                    val savedParis =
                        assertIs<SaveReceivedMomentOutcome.Saved>(
                            minhCore.moments.saveReceivedMomentAsCard(parisMoment.momentId),
                        ).card
                    assertEquals("Paris", savedParis.term)
                    assertEquals("paris", savedParis.canonicalTerm)

                    val savedIcedCoffee =
                        assertIs<SaveReceivedMomentOutcome.Saved>(
                            minhCore.moments.saveReceivedMomentAsCard(icedCoffeeMoment.momentId),
                        ).card
                    assertEquals("Iced Coffee", savedIcedCoffee.term)
                    assertEquals("iced coffee", savedIcedCoffee.canonicalTerm)

                    val savedArticle =
                        assertIs<SaveReceivedMomentOutcome.Saved>(
                            minhCore.moments.saveReceivedMomentAsCard(articleMoment.momentId),
                        ).card
                    assertEquals("The  Espresso", savedArticle.term)
                    assertEquals("espresso", savedArticle.canonicalTerm)
                }
            }
        }
}
