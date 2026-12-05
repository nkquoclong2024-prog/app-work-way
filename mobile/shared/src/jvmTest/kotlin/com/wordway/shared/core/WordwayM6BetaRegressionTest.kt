package com.wordway.shared.core

import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.cards.CardEdit
import com.wordway.shared.core.cards.CardOrigin
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.engine.AskSubmissionOutcome
import com.wordway.shared.core.engine.LocalEngine
import com.wordway.shared.core.minigame.MinigameKind
import com.wordway.shared.core.moments.DirectMomentTtl
import com.wordway.shared.core.moments.HttpMomentsTransport
import com.wordway.shared.core.moments.InMemoryDemoMomentsTransport
import com.wordway.shared.core.moments.MomentAuthProvider
import com.wordway.shared.core.moments.MomentsRawHttpClient
import com.wordway.shared.core.moments.MomentsRawHttpRequest
import com.wordway.shared.core.moments.MomentsRawHttpResponse
import com.wordway.shared.core.moments.MomentsTransportFailure
import com.wordway.shared.core.moments.MomentsTransportResult
import com.wordway.shared.core.moments.SaveDiscoverMomentOutcome
import com.wordway.shared.core.moments.SaveMomentOutcome
import com.wordway.shared.core.moments.SendMomentOutcome
import com.wordway.shared.core.moments.SquarePhotoPayload
import com.wordway.shared.core.packs.DeviceCapabilities
import com.wordway.shared.core.packs.PlatformOs
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * M6 Beta Release Regression Suite exercising the full cross-epic P0 Wordway v1.0 learner journey
 * (EPIC-01 through EPIC-08) plus KMP HttpMomentsTransport OpenAPI wire serialization checks.
 */
class WordwayM6BetaRegressionTest {
    private val sampleSha = "f".repeat(64)
    private val dec5th2026UtcMs = 1_796_461_200_000L

    private fun squarePhoto(): SquarePhotoPayload =
        SquarePhotoPayload(
            localUri = "file:///photos/m6_square.webp",
            contentType = "image/webp",
            widthPx = 1080,
            heightPx = 1080,
            byteSize = 48_000,
            sha256 = sampleSha,
            exifStripped = true,
            facePlateBlurApplied = true,
        )

    @Test
    fun `full v1_0 cross-epic learner lifecycle passes seamlessly across EPIC-01 to EPIC-08`() =
        runTest {
            val clock = FakeClock(utcMs = dec5th2026UtcMs)
            val transport = InMemoryDemoMomentsTransport(clock = clock)
            val learnerCore =
                WordwayCore(
                    driver = createInMemorySqlDriver(),
                    clock = clock,
                    engine = LocalEngine.demo(),
                    momentsTransport = transport,
                )
            val friendCore =
                WordwayCore(
                    driver = createInMemorySqlDriver(),
                    clock = clock,
                    engine = LocalEngine.demo(),
                    momentsTransport = transport,
                )
            val vm = WordwayViewModel(learnerCore)

            // EPIC-03: DeviceTier assessment + offline core pack readiness
            val assessment =
                vm.assessDevice(
                    DeviceCapabilities(
                        os = PlatformOs.ANDROID,
                        totalRamMb = 8192,
                        availableMemoryMb = 4096,
                        freeStorageMb = 12_000,
                        hasNpuOrNeuralEngine = true,
                        osMajorVersion = 34,
                    ),
                )
            assertEquals(DeviceTier.A, assessment.tier)
            assertEquals(ProcessingMode.OFFLINE, vm.uiState.value.processingMode)

            // EPIC-01 & EPIC-02: Track creation -> Offline Demo Ask -> Save Card -> Edit -> ManualCard -> Review -> Streak
            vm.createTrack(TargetLanguage.EN, Level.A2)
            friendCore.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

            val askOutcome =
                assertIs<AskSubmissionOutcome.Completed>(
                    vm
                        .submitAsk(
                            questionText = "Cái cốc này tiếng Anh gọi là gì?",
                            photoUri = "demo://cup.jpg",
                        ).getOrThrow(),
                )
            assertTrue(askOutcome.cardCandidates.isNotEmpty())
            val savedAiCard =
                assertIs<SaveCardOutcome.Created>(
                    vm.saveCardCandidate(askOutcome.cardCandidates.first(), photoUri = "demo://cup.jpg").getOrThrow(),
                ).card
            vm.editCard(savedAiCard.id, CardEdit(sense = "cái cốc uống nước")).getOrThrow()

            val manualCard =
                assertIs<SaveCardOutcome.Created>(
                    vm
                        .createManualCard(
                            ManualCardInput(
                                term = "ticket",
                                sense = "vé tàu",
                                partOfSpeech = PartOfSpeech.NOUN,
                                topicName = "travel",
                                difficulty = Difficulty.A2,
                            ),
                        ).getOrThrow(),
                ).card

            // FSRS-5 Recall + Streak + EPIC-04 Progress + EPIC-05 Minigame + EPIC-06 WordCheck
            vm.recordRecall(savedAiCard.id, RecallSource.REVIEW, passed = true).getOrThrow()
            assertEquals(1, vm.streak().currentCount)
            assertTrue(vm.progressSnapshot().savedCardsTotal >= 2)
            val wc = vm.evaluateWordCheck(manualCard.id, "ticket").getOrThrow()
            assertTrue(wc.matched)
            val demoRound = vm.startDemoMinigameRound(MinigameKind.LISTEN_AND_PICK, maxQuestions = 3)
            assertEquals(3, demoRound.questions.size)

            // EPIC-07: Optional 16+ Moments account, symmetric Circle, DirectMoment + Widget + Withdrawal durability
            val me =
                vm
                    .createMomentsAccount(
                        provider = MomentAuthProvider.APPLE,
                        providerToken = "m6-learner",
                        displayName = "An",
                        dateOfBirth = "2000-05-10",
                        ageAttested16Plus = true,
                    ).getOrThrow()
            val friend =
                friendCore
                    .createMomentsAccount(
                        provider = MomentAuthProvider.EMAIL_OTP,
                        providerToken = "m6-friend",
                        displayName = "Binh",
                        dateOfBirth = "1999-08-12",
                        ageAttested16Plus = true,
                    ).getOrThrow()
            val invite = vm.createFriendInvite().getOrThrow()
            friendCore.acceptFriendInvite(invite.inviteCode).getOrThrow()
            vm.syncCircleFriends().getOrThrow()

            val sentDirect =
                assertIs<SendMomentOutcome.Sent>(
                    vm
                        .sendDirectMoment(
                            cardId = savedAiCard.id,
                            photo = squarePhoto(),
                            recipientAccountIds = listOf(requireNotNull(friend.accountId)),
                            ttl = DirectMomentTtl.DAYS_7,
                        ).getOrThrow(),
                ).moment

            friendCore.refreshMomentsInbox().getOrThrow()
            assertNotNull(friendCore.latestWidgetMoment())
            val friendSaved =
                assertIs<SaveMomentOutcome.Saved>(
                    friendCore.saveReceivedMomentAsCard(sentDirect.momentId).getOrThrow(),
                ).card
            assertEquals(CardOrigin.MOMENT, friendSaved.origin)
            vm.withdrawMoment(sentDirect.momentId).getOrThrow()
            friendCore.refreshMomentsInbox().getOrThrow()
            assertNull(friendCore.latestWidgetMoment())
            assertNotNull(friendCore.card(friendSaved.id))

            // EPIC-08: ManualCard rejected for Public, AI Card published Public, Discover opt-in & save
            val manualPubReject = vm.publishPublicMoment(manualCard.id, squarePhoto())
            assertIs<CoreError.ManualCardNotEligibleForDiscover>(assertIs<CoreResult.Failure>(manualPubReject).error)

            vm.setDiscoverEnabled(true).getOrThrow()
            val discover = vm.refreshDiscoverFeed(cursor = null, limit = 50).getOrThrow()
            assertTrue(discover.items.isNotEmpty())
            val firstDisc = discover.items.first()
            val discSaved =
                assertIs<SaveDiscoverMomentOutcome.Saved>(
                    vm.saveDiscoverMomentAsCard(firstDisc.momentId).getOrThrow(),
                ).card
            assertEquals(CardOrigin.MOMENT, discSaved.origin)

            // Account deletion preserves all offline Cards (F-85)
            val cardsBeforeDelete = vm.savedCardCount()
            assertEquals(24, vm.deleteMomentsAccount().getOrThrow())
            assertFalse(vm.momentsAccount().isSignedIn)
            assertEquals(cardsBeforeDelete, vm.savedCardCount())
            assertNotNull(me.accountId)
            vm.close()
        }

    @Test
    fun `HttpMomentsTransport enforces AC-08_2 wire query format and maps OpenAPI error codes accurately`() =
        runTest {
            val captured = mutableListOf<MomentsRawHttpRequest>()
            val fakeClient =
                object : MomentsRawHttpClient {
                    override suspend fun execute(request: MomentsRawHttpRequest): MomentsRawHttpResponse {
                        captured.add(request)
                        return when {
                            request.url.endsWith("/accounts") ->
                                MomentsRawHttpResponse.Http(
                                    statusCode = 403,
                                    body = """{"code":"AGE_GATE_UNDER_16","message":"Must be 16+"}""",
                                )
                            request.url.contains("/discover?") ->
                                MomentsRawHttpResponse.Http(
                                    statusCode = 200,
                                    body =
                                        """{"items":[{"moment_id":"m-1","sender_display_name":"Từ Wordway",""" +
                                            """"term":"baguette","sense":"bánh mì","part_of_speech":"noun",""" +
                                            """"phonetic":"/ba.ɡɛt/","topic":"food","difficulty":"A1",""" +
                                            """"target_language":"fr","native_language":"vi",""" +
                                            """"photo_url":"https://cdn.wordway.app/s.webp",""" +
                                            """"is_official_seed":true,"save_count":3}],"has_more":false}""",
                                )
                            request.url.endsWith("/saves") ->
                                MomentsRawHttpResponse.Http(
                                    statusCode = 410,
                                    body = """{"code":"MOMENT_GONE","message":"Withdrawn"}""",
                                )
                            else -> MomentsRawHttpResponse.Http(404, """{"code":"NOT_FOUND","message":"Missing"}""")
                        }
                    }
                }

            val httpTransport = HttpMomentsTransport("https://api.wordway.app/api/moments/v1", fakeClient)

            val under16 =
                httpTransport.createAccount(
                    provider = MomentAuthProvider.EMAIL_OTP,
                    providerToken = "tok",
                    displayName = "Teen",
                    dateOfBirth = "2012-01-01",
                    ageAttested16Plus = false,
                )
            assertIs<MomentsTransportFailure.AgeGateUnder16>(assertIs<MomentsTransportResult.Failure>(under16).failure)

            val batch =
                assertIs<MomentsTransportResult.Success<*>>(
                    httpTransport.fetchDiscoverBatch(
                        accessToken = "acc-tok",
                        targetLanguage = TargetLanguage.FR,
                        cursor = null,
                        limit = 50,
                    ),
                )
            assertNotNull(batch.value)
            val discoverReq = captured.first { it.url.contains("/discover") }
            assertEquals("https://api.wordway.app/api/moments/v1/discover?targetLanguage=fr&limit=50", discoverReq.url)

            val gone = httpTransport.recordMomentSave("acc-tok", "m-1")
            assertIs<MomentsTransportFailure.MomentGone>(assertIs<MomentsTransportResult.Failure>(gone).failure)
        }
}
