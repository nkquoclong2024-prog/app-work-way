package com.wordway.shared.core

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.cards.CardOrigin
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.moments.DiscoverBatchPage
import com.wordway.shared.core.moments.InMemoryDemoMomentsTransport
import com.wordway.shared.core.moments.MomentAuthProvider
import com.wordway.shared.core.moments.MomentModerationStatus
import com.wordway.shared.core.moments.MomentReportReason
import com.wordway.shared.core.moments.MomentsTransport
import com.wordway.shared.core.moments.MomentsTransportResult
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

class WordwayM5DiscoverPublicMomentsTest {
    private val sampleSha = "d".repeat(64)
    private val dec5th2026UtcMs = 1_796_461_200_000L

    private fun blurredPhoto(uri: String = "file:///photos/pub_1080.webp"): SquarePhotoPayload =
        SquarePhotoPayload(
            localUri = uri,
            contentType = "image/webp",
            widthPx = 1080,
            heightPx = 1080,
            byteSize = 64_000,
            sha256 = sampleSha,
            exifStripped = true,
            facePlateBlurApplied = true,
        )

    private fun aiCandidate(
        term: String,
        sense: String,
        topic: String,
        difficulty: Difficulty,
        targetLanguage: TargetLanguage = TargetLanguage.EN,
    ): CardCandidate =
        CardCandidate(
            term = term,
            canonicalTerm = term.lowercase(),
            partOfSpeech = PartOfSpeech.NOUN,
            sense = sense,
            phonetic = "/$term/",
            example = CardExample(target = "This is $term.", native = "Đây là $sense."),
            topic = topic,
            difficulty = difficulty,
            targetLanguage = targetLanguage,
            nativeLanguage = LanguageCode.VI,
        )

    @Test
    fun `AC-08_1 and AC-08_2 Discover keeps non-friends off widget and ranks locally`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = TestMomentsTransport(clock = clock)

            createInMemorySqlDriver().use { chiDriver ->
                createInMemorySqlDriver().use { binhDriver ->
                    WordwayCore(driver = chiDriver, clock = clock, momentsTransport = transport).use { chiCore ->
                        WordwayCore(driver = binhDriver, clock = clock, momentsTransport = transport).use { binhCore ->
                            assertIs<TrackMutationOutcome.Succeeded>(
                                chiCore.learner.createTrack(TargetLanguage.EN, Level.B1),
                            )
                            assertIs<TrackMutationOutcome.Succeeded>(
                                binhCore.learner.createTrack(TargetLanguage.EN, Level.B1),
                            )

                            assertIs<MomentsAccountOutcome.Connected>(
                                chiCore.moments.createAccount(
                                    provider = MomentAuthProvider.EMAIL_OTP,
                                    providerToken = "chi-m5",
                                    displayName = "Chi",
                                    dateOfBirth = "2000-01-01",
                                    ageAttested16Plus = true,
                                ),
                            )
                            assertIs<MomentsAccountOutcome.Connected>(
                                binhCore.moments.createAccount(
                                    provider = MomentAuthProvider.EMAIL_OTP,
                                    providerToken = "binh-m5",
                                    displayName = "Binh",
                                    dateOfBirth = "2000-02-02",
                                    ageAttested16Plus = true,
                                ),
                            )

                            // Binh builds local "food" Collection at B1 level (never sent to server)
                            assertIs<CardSaveOutcome.Saved>(
                                binhCore.cards.saveCandidate(aiCandidate("pho", "phở", "food", Difficulty.B1)),
                            )
                            assertIs<CardSaveOutcome.Saved>(
                                binhCore.cards.saveCandidate(aiCandidate("banh mi", "bánh mì", "food", Difficulty.B1)),
                            )

                            // Chi (NOT in Binh's Circle) publishes 2 EN PublicMoments: one A1 transport, one B1 food
                            val transportCard =
                                assertIs<SaveCardOutcome.Created>(
                                    assertIs<CardSaveOutcome.Saved>(
                                        chiCore.cards.saveCandidate(
                                            aiCandidate("bus stop", "trạm xe buýt", "transport", Difficulty.A1),
                                        ),
                                    ).outcome,
                                ).card
                            val foodCard =
                                assertIs<SaveCardOutcome.Created>(
                                    assertIs<CardSaveOutcome.Saved>(
                                        chiCore.cards.saveCandidate(
                                            aiCandidate("sourdough", "bánh mì men tự nhiên", "food", Difficulty.B1),
                                        ),
                                    ).outcome,
                                ).card

                            val pubTransport =
                                assertIs<PublishPublicMomentOutcome.Published>(
                                    chiCore.moments.publishPublicMoment(transportCard.id, blurredPhoto()),
                                ).moment
                            val pubFood =
                                assertIs<PublishPublicMomentOutcome.Published>(
                                    chiCore.moments.publishPublicMoment(foodCard.id, blurredPhoto()),
                                ).moment

                            // Discover is disabled by default (F-87)
                            val beforeOptIn = binhCore.moments.refreshDiscoverFeed()
                            assertEquals(
                                CoreError.DiscoverNotEnabled,
                                assertIs<DiscoverFeedOutcome.Failed>(beforeOptIn).error,
                            )

                            assertIs<DiscoverToggleOutcome.Updated>(binhCore.moments.setDiscoverEnabled(true))
                            assertIs<MomentsInboxOutcome.Loaded>(binhCore.moments.refreshInbox())
                            val feedState =
                                assertIs<DiscoverFeedOutcome.Loaded>(
                                    binhCore.moments.refreshDiscoverFeed(cursor = null, limit = 50),
                                ).feedState

                            // AC-08.1: Non-friend PublicMoments NEVER enter inbox or Home-Screen Widget
                            assertTrue(binhCore.moments.inboxMoments().isEmpty())
                            assertNull(binhCore.moments.latestWidgetMoment())

                            // AC-08.2: Network request contained ONLY targetLanguage, cursor, limit
                            assertEquals(1, transport.recordedDiscoverRequests.size)
                            val wireReq = transport.recordedDiscoverRequests.single()
                            assertEquals(TargetLanguage.EN, wireReq.targetLanguage)
                            assertNull(wireReq.cursor)
                            assertEquals(50, wireReq.limit)

                            // On-device DiscoverRanker puts B1 "food" community Moment #1, A1 "transport" #2, seeds below (EC-41)
                            assertTrue(feedState.items.size >= 3)
                            assertEquals(pubFood.momentId, feedState.items[0].momentId)
                            assertEquals(pubTransport.momentId, feedState.items[1].momentId)
                            assertFalse(feedState.items[0].isOfficialSeed)
                            assertTrue(feedState.items.drop(2).all { it.isOfficialSeed })
                        }
                    }
                }
            }
        }

    @Test
    fun `AC-08_3 F-86 F-91 blocks ManualCard and unblurred photos, and hides PENDING or REJECTED PublicMoments`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = TestMomentsTransport(clock = clock)

            createInMemorySqlDriver().use { chiDriver ->
                createInMemorySqlDriver().use { binhDriver ->
                    WordwayCore(driver = chiDriver, clock = clock, momentsTransport = transport).use { chiCore ->
                        WordwayCore(driver = binhDriver, clock = clock, momentsTransport = transport).use { binhCore ->
                            assertIs<TrackMutationOutcome.Succeeded>(
                                chiCore.learner.createTrack(TargetLanguage.FR, Level.A2),
                            )
                            assertIs<TrackMutationOutcome.Succeeded>(
                                binhCore.learner.createTrack(TargetLanguage.FR, Level.A2),
                            )

                            assertIs<MomentsAccountOutcome.Connected>(
                                chiCore.moments.createAccount(
                                    provider = MomentAuthProvider.APPLE,
                                    providerToken = "chi-gate",
                                    displayName = "Chi",
                                    dateOfBirth = "1999-05-05",
                                    ageAttested16Plus = true,
                                ),
                            )
                            assertIs<MomentsAccountOutcome.Connected>(
                                binhCore.moments.createAccount(
                                    provider = MomentAuthProvider.GOOGLE,
                                    providerToken = "binh-gate",
                                    displayName = "Binh",
                                    dateOfBirth = "1999-06-06",
                                    ageAttested16Plus = true,
                                ),
                            )
                            assertIs<DiscoverToggleOutcome.Updated>(binhCore.moments.setDiscoverEnabled(true))

                            // F-86: ManualCard cannot be published publicly
                            val manual =
                                assertIs<SaveCardOutcome.Created>(
                                    assertIs<CardSaveOutcome.Saved>(
                                        chiCore.cards.createManualCard(
                                            ManualCardInput(
                                                term = "fromage",
                                                sense = "phô mai",
                                                partOfSpeech = PartOfSpeech.NOUN,
                                            ),
                                        ),
                                    ).outcome,
                                ).card
                            val manualFail = chiCore.moments.publishPublicMoment(manual.id, blurredPhoto())
                            assertIs<CoreError.ManualCardNotEligibleForDiscover>(
                                assertIs<PublishPublicMomentOutcome.Failed>(manualFail).error,
                            )

                            // F-91: Unblurred photo rejected for PUBLIC Moment
                            val aiCard =
                                assertIs<SaveCardOutcome.Created>(
                                    assertIs<CardSaveOutcome.Saved>(
                                        chiCore.cards.saveCandidate(
                                            aiCandidate(
                                                "macaron",
                                                "bánh macaron",
                                                "food",
                                                Difficulty.A2,
                                                TargetLanguage.FR,
                                            ),
                                        ),
                                    ).outcome,
                                ).card
                            val blurFail =
                                chiCore.moments.publishPublicMoment(
                                    aiCard.id,
                                    blurredPhoto().copy(facePlateBlurApplied = false),
                                )
                            assertIs<CoreError.InvalidMomentInput>(
                                assertIs<PublishPublicMomentOutcome.Failed>(blurFail).error,
                            )

                            // AC-08.3: PENDING PublicMoment never surfaces in Discover
                            transport.forcePendingPublicModeration = true
                            val pendingPub =
                                assertIs<PublishPublicMomentOutcome.Published>(
                                    chiCore.moments.publishPublicMoment(aiCard.id, blurredPhoto()),
                                ).moment
                            assertEquals(MomentModerationStatus.PENDING, pendingPub.moderationStatus)

                            // AC-08.3: REJECTED PublicMoment shows reason to sender in sent history and never surfaces in Discover
                            transport.forcePendingPublicModeration = false
                            transport.forceRejectPublicReason = "Content does not meet learning guidelines."
                            val rejectedPub =
                                assertIs<PublishPublicMomentOutcome.Published>(
                                    chiCore.moments.publishPublicMoment(aiCard.id, blurredPhoto()),
                                ).moment
                            assertEquals(MomentModerationStatus.REJECTED, rejectedPub.moderationStatus)
                            assertEquals("Content does not meet learning guidelines.", rejectedPub.rejectionReason)

                            val sentHistory =
                                assertIs<SentMomentsOutcome.Loaded>(chiCore.moments.listSentMoments()).items
                            val rejectedInSent =
                                assertNotNull(sentHistory.firstOrNull { it.moment.momentId == rejectedPub.momentId })
                            assertEquals(MomentModerationStatus.REJECTED, rejectedInSent.moment.moderationStatus)
                            assertEquals(
                                "Content does not meet learning guidelines.",
                                rejectedInSent.moment.rejectionReason,
                            )

                            val frDiscover =
                                assertIs<DiscoverFeedOutcome.Loaded>(binhCore.moments.refreshDiscoverFeed()).feedState
                            assertTrue(
                                frDiscover.items.none {
                                    it.momentId == pendingPub.momentId || it.momentId == rejectedPub.momentId
                                },
                            )
                            assertTrue(frDiscover.items.all { it.targetLanguage == TargetLanguage.FR })
                        }
                    }
                }
            }
        }

    @Test
    fun `AC-08_4 EC-41 EC-42 French cold-start seeds, seen exclusion, and MOMENT_GONE`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = TestMomentsTransport(clock = clock)

            createInMemorySqlDriver().use { binhDriver ->
                WordwayCore(driver = binhDriver, clock = clock, momentsTransport = transport).use { binhCore ->
                    assertIs<TrackMutationOutcome.Succeeded>(binhCore.learner.createTrack(TargetLanguage.FR, Level.A1))
                    assertIs<MomentsAccountOutcome.Connected>(
                        binhCore.moments.createAccount(
                            provider = MomentAuthProvider.EMAIL_OTP,
                            providerToken = "binh-fr-cold",
                            displayName = "Binh",
                            dateOfBirth = "2001-03-03",
                            ageAttested16Plus = true,
                        ),
                    )
                    assertIs<DiscoverToggleOutcome.Updated>(binhCore.moments.setDiscoverEnabled(true))

                    val initial = assertIs<DiscoverFeedOutcome.Loaded>(binhCore.moments.refreshDiscoverFeed()).feedState
                    assertEquals(3, initial.items.size)
                    assertTrue(initial.items.all { it.targetLanguage == TargetLanguage.FR && it.isOfficialSeed })

                    // Save 1st French seed -> independent Card created with origin MOMENT & removed via seen_moment_ids
                    val firstId = initial.items[0].momentId
                    val saveOut =
                        assertIs<SaveDiscoverActionOutcome.Saved>(binhCore.moments.saveDiscoverMomentAsCard(firstId))
                    assertEquals(CardOrigin.MOMENT, saveOut.card.origin)
                    assertEquals(1, binhCore.cards.savedCardCount())

                    // Report 2nd French seed -> removed via seen_moment_ids
                    val secondId = initial.items[1].momentId
                    assertIs<MomentReportOutcome.Reported>(
                        binhCore.moments.reportDiscoverMoment(secondId, MomentReportReason.OTHER),
                    )

                    // Server withdraws 3rd item before Binh taps Save -> EC-42 MomentGone gracefully evicts it
                    val thirdId = initial.items[2].momentId
                    transport.withdrawMomentAsServer(thirdId)
                    val goneOut =
                        assertIs<SaveDiscoverActionOutcome.MomentGone>(
                            binhCore.moments.saveDiscoverMomentAsCard(thirdId),
                        )
                    assertEquals(thirdId, goneOut.momentId)

                    // Refreshing now yields clean exhausted empty state — NEVER mixes English or unapproved Moments (AC-08.4)
                    val exhausted =
                        assertIs<DiscoverFeedOutcome.Loaded>(binhCore.moments.refreshDiscoverFeed()).feedState
                    assertTrue(exhausted.items.isEmpty())
                    val notice = assertNotNull(exhausted.exhaustedNoticeVi)
                    assertTrue(notice.contains("FR"))
                    assertEquals(notice, binhCore.moments.state.value.discoverExhaustedNoticeVi)
                }
            }
        }

    @Test
    fun `saving Discover PublicMoment with uppercase or padded term normalizes canonicalTerm without crashing`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val baseTransport = InMemoryDemoMomentsTransport(clock = clock)

            createInMemorySqlDriver().use { chiDriver ->
                createInMemorySqlDriver().use { binhDriver ->
                    WordwayCore(driver = chiDriver, clock = clock, momentsTransport = baseTransport).use { chiCore ->
                        assertIs<TrackMutationOutcome.Succeeded>(
                            chiCore.learner.createTrack(TargetLanguage.EN, Level.A2),
                        )
                        assertIs<MomentsAccountOutcome.Connected>(
                            chiCore.moments.createAccount(
                                provider = MomentAuthProvider.EMAIL_OTP,
                                providerToken = "chi-upper-discover",
                                displayName = "Chi",
                                dateOfBirth = "2000-01-01",
                                ageAttested16Plus = true,
                            ),
                        )

                        val parisCard =
                            assertIs<SaveCardOutcome.Created>(
                                assertIs<CardSaveOutcome.Saved>(
                                    chiCore.cards.saveCandidate(
                                        aiCandidate("Paris", "thủ đô Paris", "travel", Difficulty.A1),
                                    ),
                                ).outcome,
                            ).card
                        val parisPublic =
                            assertIs<PublishPublicMomentOutcome.Published>(
                                chiCore.moments.publishPublicMoment(parisCard.id, blurredPhoto()),
                            ).moment

                        val coffeeCard =
                            assertIs<SaveCardOutcome.Created>(
                                assertIs<CardSaveOutcome.Saved>(
                                    chiCore.cards.saveCandidate(
                                        aiCandidate("Iced Coffee", "cà phê đá", "cafe", Difficulty.A1),
                                    ),
                                ).outcome,
                            ).card
                        val coffeePublic =
                            assertIs<PublishPublicMomentOutcome.Published>(
                                chiCore.moments.publishPublicMoment(coffeeCard.id, blurredPhoto()),
                            ).moment

                        val paddedTransport =
                            object : MomentsTransport by baseTransport {
                                override suspend fun fetchDiscoverBatch(
                                    accessToken: String,
                                    targetLanguage: TargetLanguage,
                                    cursor: String?,
                                    limit: Int,
                                ): MomentsTransportResult<DiscoverBatchPage> =
                                    when (
                                        val res =
                                            baseTransport.fetchDiscoverBatch(accessToken, targetLanguage, cursor, limit)
                                    ) {
                                        is MomentsTransportResult.Failure -> res
                                        is MomentsTransportResult.Success ->
                                            MomentsTransportResult.Success(
                                                res.value.copy(
                                                    items =
                                                        res.value.items.map { item ->
                                                            if (item.momentId == coffeePublic.momentId) {
                                                                item.copy(term = "  Iced Coffee  ")
                                                            } else {
                                                                item
                                                            }
                                                        },
                                                ),
                                            )
                                    }
                            }

                        WordwayCore(
                            driver = binhDriver,
                            clock = clock,
                            momentsTransport = paddedTransport,
                        ).use { binhCore ->
                            assertIs<TrackMutationOutcome.Succeeded>(
                                binhCore.learner.createTrack(TargetLanguage.EN, Level.A2),
                            )
                            assertIs<MomentsAccountOutcome.Connected>(
                                binhCore.moments.createAccount(
                                    provider = MomentAuthProvider.EMAIL_OTP,
                                    providerToken = "binh-upper-discover",
                                    displayName = "Binh",
                                    dateOfBirth = "2000-02-02",
                                    ageAttested16Plus = true,
                                ),
                            )
                            assertIs<DiscoverToggleOutcome.Updated>(binhCore.moments.setDiscoverEnabled(true))
                            assertIs<DiscoverFeedOutcome.Loaded>(binhCore.moments.refreshDiscoverFeed(limit = 50))

                            val savedParis =
                                assertIs<SaveDiscoverActionOutcome.Saved>(
                                    binhCore.moments.saveDiscoverMomentAsCard(parisPublic.momentId),
                                ).card
                            assertEquals("Paris", savedParis.term)
                            assertEquals("paris", savedParis.canonicalTerm)

                            val savedCoffee =
                                assertIs<SaveDiscoverActionOutcome.Saved>(
                                    binhCore.moments.saveDiscoverMomentAsCard(coffeePublic.momentId),
                                ).card
                            assertEquals("Iced Coffee", savedCoffee.term)
                            assertEquals("iced coffee", savedCoffee.canonicalTerm)
                        }
                    }
                }
            }
        }
}
