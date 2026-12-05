package com.wordway.shared.core

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.core.cards.AutoSaveOutcome
import com.wordway.shared.core.cards.CardEdit
import com.wordway.shared.core.cards.CollectionFilter
import com.wordway.shared.core.cards.EditCardOutcome
import com.wordway.shared.core.cards.IncompleteCardInput
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.engine.AskStreamEvent
import com.wordway.shared.core.engine.FakeStreamingEngine
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WordwayViewModelTest {
    @Test
    fun emitsStateFlowUpdatesAcrossCloudConsentGatingTrackSwitchingAndWithdrawal() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_765_200_000_000L, tzOffsetMinutes = 420)
                val core = WordwayCore(driver = it, clock = clock)
                val viewModel = WordwayViewModel(core)
                val emissions = mutableListOf<WordwayUiState>()

                val collectJob =
                    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                        viewModel.uiState.collect { snapshot -> emissions.add(snapshot) }
                    }

                try {
                    // 1. Initial offline state.
                    assertEquals(ProcessingMode.OFFLINE, emissions.last().processingMode)
                    assertFalse(emissions.last().isCloudConsentActive)
                    assertNull(emissions.last().lastError)

                    // 2. Selecting CLOUD without consent surfaces CloudConsentRequired while staying OFFLINE.
                    viewModel.selectProcessingMode(ProcessingMode.CLOUD)
                    assertEquals(ProcessingMode.OFFLINE, emissions.last().processingMode)
                    assertEquals(CoreError.CloudConsentRequired, emissions.last().lastError)

                    // 3. Granting CLOUD_PROCESSING clears the error and flips consent state.
                    clock.advanceMinutes(1)
                    viewModel.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    assertTrue(emissions.last().isCloudConsentActive)
                    assertNull(emissions.last().lastError)

                    // 4. Selecting CLOUD now succeeds and emits ProcessingMode.CLOUD.
                    clock.advanceMinutes(1)
                    viewModel.selectProcessingMode(ProcessingMode.CLOUD)
                    assertEquals(ProcessingMode.CLOUD, emissions.last().processingMode)
                    assertNull(emissions.last().lastError)

                    // 5. Creating & switching tracks emits isolated activeTrack snapshots.
                    viewModel.createTrack(TargetLanguage.EN, Level.B1)
                    val enId = emissions.last().activeTrack!!.id
                    assertEquals(TargetLanguage.EN, emissions.last().activeTrack?.targetLanguage)
                    assertEquals(Level.B1, emissions.last().activeTrack?.level)

                    clock.advanceMinutes(1)
                    viewModel.createTrack(TargetLanguage.JA, Level.A1)
                    assertEquals(TargetLanguage.JA, emissions.last().activeTrack?.targetLanguage)
                    assertEquals(Level.A1, emissions.last().activeTrack?.level)

                    viewModel.switchActiveTrack(enId)
                    assertEquals(TargetLanguage.EN, emissions.last().activeTrack?.targetLanguage)
                    assertEquals(Level.B1, emissions.last().activeTrack?.level)

                    // 6. Withdrawing CLOUD_PROCESSING immediately emits OFFLINE + inactive Cloud consent.
                    val countBeforeWithdrawal = emissions.size
                    clock.advanceMinutes(1)
                    viewModel.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.WITHDRAWN)
                    assertTrue(emissions.size > countBeforeWithdrawal)
                    assertEquals(ProcessingMode.OFFLINE, emissions.last().processingMode)
                    assertFalse(emissions.last().isCloudConsentActive)

                    // 7. Duplicate track error surfaces lastError and dismissError clears it.
                    viewModel.createTrack(TargetLanguage.EN, Level.C1)
                    assertEquals(CoreError.TrackAlreadyExists(TargetLanguage.EN), emissions.last().lastError)
                    viewModel.dismissError()
                    assertNull(emissions.last().lastError)

                    // 8. Settings & DeviceTier updates flow through uiState.
                    viewModel.recordDeviceTier(DeviceTier.C)
                    assertEquals(DeviceTier.C, emissions.last().deviceTier)
                    assertEquals(ProcessingMode.CLOUD, emissions.last().recommendedProcessingMode)
                    assertEquals(ProcessingMode.OFFLINE, emissions.last().processingMode)

                    viewModel.updateSettings(autoSave = true, batterySaver = true, handsFree = true)
                    assertTrue(emissions.last().learner.autoSave)
                    assertTrue(emissions.last().learner.batterySaver)
                    assertTrue(emissions.last().learner.handsFree)
                } finally {
                    collectJob.cancel()
                    viewModel.close()
                }
            }
        }

    @Test
    fun synchronizesDirectWordwayCoreMutationsIntoViewModelStateFlow() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock()
                val core = WordwayCore(driver = it, clock = clock)
                val viewModel = WordwayViewModel(core)
                val emissions = mutableListOf<WordwayUiState>()

                val collectJob =
                    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                        viewModel.uiState.collect { snapshot -> emissions.add(snapshot) }
                    }

                try {
                    core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                    core.setProcessingMode(ProcessingMode.CLOUD).getOrThrow()
                    assertEquals(ProcessingMode.CLOUD, emissions.last().processingMode)
                    assertTrue(emissions.last().isCloudConsentActive)

                    // Direct withdrawal on WordwayCore must immediately update ViewModel's StateFlow.
                    core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.WITHDRAWN)
                    assertEquals(ProcessingMode.OFFLINE, emissions.last().processingMode)
                    assertFalse(emissions.last().isCloudConsentActive)
                } finally {
                    collectJob.cancel()
                    viewModel.close()
                }

                // Closing the ViewModel unsubscribes from further WordwayCore mutations.
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                assertFalse(viewModel.uiState.value.isCloudConsentActive)
            }
        }

    @Test
    fun delegatesCardPhotoTripTopicAutoSaveAndStreamingCommandsUpdatingUiState() =
        runTest {
            val driver = createInMemorySqlDriver()
            driver.use {
                val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
                val engine = FakeStreamingEngine()
                val core = WordwayCore(driver = it, clock = clock, engine = engine)
                val viewModel = WordwayViewModel(core)
                val emissions = mutableListOf<WordwayUiState>()
                val collectJob =
                    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                        viewModel.uiState.collect { snapshot -> emissions.add(snapshot) }
                    }

                try {
                    // Create active Track and Trip via ViewModel -> uiState.activeTrip emits.
                    viewModel.createTrack(TargetLanguage.EN, Level.A2)
                    val trip = viewModel.createTrip("Tokyo Trip", "2026-12-01", "2026-12-10").getOrThrow()
                    assertEquals(trip.id, emissions.last().activeTrip?.id)
                    assertEquals(listOf(trip.id), viewModel.trips().map { t -> t.id })

                    // Create Topic via ViewModel -> blank topic surfaces InvalidTopic in lastError.
                    assertIs<CoreResult.Failure>(viewModel.createTopic("   "))
                    assertIs<CoreError.InvalidTopic>(emissions.last().lastError)
                    val dining = viewModel.createTopic("Dining").getOrThrow()
                    assertNull(emissions.last().lastError)
                    assertEquals(listOf(dining.id), viewModel.topics().map { t -> t.id })

                    // Save CardCandidate via ViewModel -> savedCardCount, dueReviewCount, streakCount update in uiState.
                    val cupCandidate =
                        CardCandidate(
                            term = "cup",
                            canonicalTerm = "cup",
                            partOfSpeech = PartOfSpeech.NOUN,
                            sense = "cái cốc",
                            phonetic = "/kʌp/",
                            example = CardExample("A cup of tea.", "Một tách trà."),
                            topic = "Dining",
                            difficulty = Difficulty.A1,
                            targetLanguage = TargetLanguage.EN,
                            nativeLanguage = LanguageCode.VI,
                        )
                    val savedCup =
                        assertIs<SaveCardOutcome.Created>(
                            viewModel
                                .saveCardCandidate(
                                    cupCandidate,
                                    photoUri = "file:///photos/cup-1.jpg",
                                ).getOrThrow(),
                        ).card
                    assertEquals(1, emissions.last().savedCardCount)
                    assertEquals(1, emissions.last().dueReviewCount)
                    assertEquals(1, emissions.last().streakCount)
                    assertEquals(trip.id, savedCup.tripId)

                    // Photo commands via ViewModel: add, setCover, nextReviewPhoto, remove.
                    clock.advanceMinutes(1)
                    val withTwoPhotos = viewModel.addPhotoToCard(savedCup.id, "file:///photos/cup-2.jpg").getOrThrow()
                    assertEquals(2, withTwoPhotos.photos.size)
                    val firstPhotoId = withTwoPhotos.photos.first().id
                    val withCustomCover = viewModel.setCoverPhoto(savedCup.id, firstPhotoId).getOrThrow()
                    assertEquals(firstPhotoId, withCustomCover.coverPhoto?.id)
                    val shown = assertNotNull(viewModel.nextReviewPhoto(savedCup.id).getOrThrow())
                    assertEquals(1, shown.shownCount)
                    val afterRemove =
                        viewModel
                            .removePhotoFromCard(
                                savedCup.id,
                                withTwoPhotos.photos.last().id,
                            ).getOrThrow()
                    assertEquals(1, afterRemove.photos.size)

                    // ManualCard, IncompleteCard, Complete, Edit, Merge, Delete via ViewModel.
                    val manual =
                        assertIs<SaveCardOutcome.Created>(
                            viewModel.createManualCard(ManualCardInput(term = "plate", sense = "cái đĩa")).getOrThrow(),
                        ).card
                    assertEquals(2, emissions.last().savedCardCount)

                    val incomplete = viewModel.saveIncompleteCard(IncompleteCardInput(term = "bowl")).getOrThrow()
                    assertEquals(3, emissions.last().savedCardCount)
                    assertEquals(2, viewModel.dueReviewCards().size)

                    val bowlCandidate = cupCandidate.copy(term = "bowl", canonicalTerm = "bowl", sense = "cái bát")
                    assertIs<EditCardOutcome.Updated>(
                        viewModel.completeIncompleteCard(incomplete.id, bowlCandidate).getOrThrow(),
                    )
                    assertEquals(3, viewModel.reviewEligibleCards().size)

                    val edited =
                        assertIs<EditCardOutcome.Updated>(
                            viewModel.editCard(manual.id, CardEdit(topicName = "Dining")).getOrThrow(),
                        ).card
                    assertEquals("Dining", edited.topic?.name)
                    assertEquals(3, viewModel.collection(CollectionFilter(tripId = trip.id)).size)

                    val merged =
                        viewModel
                            .mergeCards(
                                sourceCardId = incomplete.id,
                                targetCardId = manual.id,
                            ).getOrThrow()
                    assertEquals(manual.id, merged.id)
                    assertEquals(2, emissions.last().savedCardCount)

                    // AutoSave via ViewModel.
                    viewModel.updateSettings(autoSave = true)
                    val kettleCandidate = cupCandidate.copy(term = "kettle", canonicalTerm = "kettle", sense = "ấm đun")
                    assertIs<AutoSaveOutcome.AutoSaved>(
                        viewModel.evaluateAutoSave(listOf(kettleCandidate)).getOrThrow(),
                    )
                    assertEquals(3, emissions.last().savedCardCount)

                    // Streaming Ask via ViewModel surfaces CloudConsentRequired in uiState.lastError when blocked,
                    // and emits progressive segments when offline.
                    val blockedStream =
                        viewModel
                            .streamAsk(
                                questionText = "Cloud without consent",
                                processingMode = ProcessingMode.CLOUD,
                            ).toList()
                    assertEquals(listOf(AskStreamEvent.Failed(CoreError.CloudConsentRequired)), blockedStream)
                    assertEquals(CoreError.CloudConsentRequired, emissions.last().lastError)

                    val offlineStream = viewModel.streamAsk(questionText = "Stream offline").toList()
                    assertIs<AskStreamEvent.Completed>(offlineStream.last())
                    assertNull(emissions.last().lastError)

                    // Delete Card & deactivate/delete Trip via ViewModel.
                    viewModel.deleteCard(manual.id).getOrThrow()
                    assertEquals(2, emissions.last().savedCardCount)
                    viewModel.setTripActive(trip.id, active = false).getOrThrow()
                    assertNull(emissions.last().activeTrip)
                    viewModel.deleteTrip(trip.id).getOrThrow()
                    assertEquals(emptyList(), viewModel.trips())
                } finally {
                    collectJob.cancel()
                    viewModel.close()
                }
            }
        }
}
