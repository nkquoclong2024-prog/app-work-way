package com.wordway.shared.core

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.Mastery
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.cards.AutoSaveOutcome
import com.wordway.shared.core.cards.AutoSaveSkipReason
import com.wordway.shared.core.cards.CardCompleteness
import com.wordway.shared.core.cards.CardEdit
import com.wordway.shared.core.cards.CardOrigin
import com.wordway.shared.core.cards.CollectionFilter
import com.wordway.shared.core.cards.DuplicateResolution
import com.wordway.shared.core.cards.EditCardOutcome
import com.wordway.shared.core.cards.EditCollisionResolution
import com.wordway.shared.core.cards.IncompleteCardInput
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.db.createInMemorySqlDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WordwayCoreCardsTest {
    private fun cupCandidate(
        term: String = "cup",
        canonicalTerm: String = "cup",
        partOfSpeech: PartOfSpeech = PartOfSpeech.NOUN,
        sense: String = "cái cốc",
        topic: String = "Dining",
        difficulty: Difficulty = Difficulty.A1,
        targetLanguage: TargetLanguage = TargetLanguage.EN,
    ): CardCandidate =
        CardCandidate(
            term = term,
            canonicalTerm = canonicalTerm,
            partOfSpeech = partOfSpeech,
            sense = sense,
            phonetic = "/kʌp/",
            example =
                CardExample(
                    target = "I drink coffee from a cup.",
                    native = "Tôi uống cà phê bằng cái cốc.",
                ),
            topic = topic,
            difficulty = difficulty,
            targetLanguage = targetLanguage,
            nativeLanguage = LanguageCode.VI,
            confidence = 0.96,
        )

    private fun graduateCardToMastered(
        core: WordwayCore,
        clock: FakeClock,
        cardId: String,
    ) {
        var current = core.recordRecall(cardId, RecallSource.REVIEW, passed = true).getOrThrow().card
        while (current.mastery != Mastery.MASTERED) {
            clock.advanceDays(current.schedule.intervalDays.toLong())
            current = core.recordRecall(cardId, RecallSource.REVIEW, passed = true).getOrThrow().card
        }
    }

    @Test
    fun savesCardCandidateWithPhotoAndTopicPersistsAcrossRestartAndIsolatesPerTrack() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // 2026-12-04T02:00:00Z = 2026-12-04 09:00 +07:00
            val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)

            // Saving without an active Track fails cleanly.
            val noTrack = core.saveCardCandidate(cupCandidate(), photoUri = "file:///photos/cup-1.jpg")
            assertEquals(CoreResult.Failure(CoreError.NoActiveTrack), noTrack)

            val enTrack = core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
            val jaTrack = core.createTrack(TargetLanguage.JA, Level.A1, activate = false).getOrThrow()

            // Language mismatch against active EN track fails cleanly.
            val wrongLang =
                core.saveCardCandidate(
                    cupCandidate(term = "カップ", canonicalTerm = "カップ", targetLanguage = TargetLanguage.JA),
                )
            assertEquals(
                CoreResult.Failure(CoreError.TrackLanguageMismatch(TargetLanguage.EN, TargetLanguage.JA)),
                wrongLang,
            )

            // Save valid CardCandidate into active EN track.
            val outcome =
                core
                    .saveCardCandidate(
                        candidate = cupCandidate(term = "The Cup", canonicalTerm = "the cup"),
                        photoUri = "file:///photos/cup-1.jpg",
                    ).getOrThrow()
            val created = assertIs<SaveCardOutcome.Created>(outcome).card

            assertEquals(enTrack.id, created.trackId)
            assertEquals("The Cup", created.term)
            assertEquals("cup", created.canonicalTerm)
            assertEquals(PartOfSpeech.NOUN, created.partOfSpeech)
            assertEquals("cái cốc", created.sense)
            assertEquals("/kʌp/", created.phonetic)
            assertEquals("I drink coffee from a cup.", created.example?.target)
            assertEquals("Dining", created.topic?.name)
            assertEquals(Difficulty.A1, created.difficulty)
            assertEquals(CardCompleteness.COMPLETE, created.completeness)
            assertEquals(CardOrigin.AI, created.origin)
            assertFalse(created.isLearnerEdited)
            assertNull(created.sourceSender)
            assertEquals(Mastery.NEW, created.mastery)
            assertEquals("2026-12-04", created.dueLocalDay)
            assertEquals(0, created.schedule.intervalDays)
            assertEquals(0, created.schedule.totalRecalls)
            assertFalse(created.schedule.hasNonPronunciationPass)
            assertEquals(1, created.photos.size)
            assertEquals("file:///photos/cup-1.jpg", created.coverPhoto?.uri)
            assertTrue(created.coverPhoto!!.isCover)
            assertTrue(created.isEligibleForPublicMoment)
            assertEquals(1, core.savedCardCount())
            assertEquals(1, core.state.value.savedCardCount)

            // Switching to JA track isolates Collection completely (EC-14).
            core.switchActiveTrack(jaTrack.id).getOrThrow()
            assertEquals(emptyList(), core.collection())
            assertEquals(0, core.savedCardCount())
            assertEquals(0, core.state.value.savedCardCount)

            // Restarting WordwayCore and switching back to EN preserves persisted Card and Photo.
            val restarted = WordwayCore(driver = it, clock = clock)
            restarted.switchActiveTrack(enTrack.id).getOrThrow()
            val persisted = assertNotNull(restarted.card(created.id))
            assertEquals("cup", persisted.canonicalTerm)
            assertEquals("Dining", persisted.topic?.name)
            assertEquals("file:///photos/cup-1.jpg", persisted.coverPhoto?.uri)
            assertEquals(listOf(created.id), restarted.collection().map { card -> card.id })
        }
    }

    @Test
    fun ac02_1AutoMergesExactNormalizedDuplicateAttachingPhotoAndPreservingSchedule() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

            val first =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate = cupCandidate(term = "cup", canonicalTerm = "cup", sense = "cái cốc"),
                            photoUri = "file:///photos/cup-1.jpg",
                        ).getOrThrow(),
                ).card

            // Advance card to LEARNING via real public REVIEW recall (due in 3 days: 2026-12-07).
            val scheduledCard = core.recordRecall(first.id, RecallSource.REVIEW, passed = true).getOrThrow().card
            val scheduleBeforeMerge = scheduledCard.schedule
            assertEquals(Mastery.LEARNING, scheduleBeforeMerge.mastery)
            assertEquals("2026-12-07", scheduleBeforeMerge.dueLocalDay)

            // Re-capture with leading article, extra whitespace, and differently cased same sense.
            clock.advanceHours(2)
            val secondOutcome =
                core
                    .saveCardCandidate(
                        candidate =
                            cupCandidate(
                                term = "A  Cup",
                                canonicalTerm = "a   cup",
                                sense = "  Cái   Cốc ",
                            ),
                        photoUri = "file:///photos/cup-2.jpg",
                    ).getOrThrow()

            val merged = assertIs<SaveCardOutcome.AutoMerged>(secondOutcome)
            assertEquals(first.id, merged.card.id)
            assertEquals(1, core.savedCardCount())
            assertEquals(1, core.collection().size)
            assertEquals(2, merged.card.photos.size)
            assertEquals(
                listOf("file:///photos/cup-1.jpg", "file:///photos/cup-2.jpg"),
                merged.card.photos.map { photo -> photo.uri },
            )
            // Newest photo defaults as Collection cover.
            assertEquals("file:///photos/cup-2.jpg", merged.card.coverPhoto?.uri)
            assertEquals(1, merged.card.photos.count { photo -> photo.isCover })
            // Review due date and FSRS schedule remain completely preserved.
            assertEquals(scheduleBeforeMerge, merged.card.schedule)
            assertEquals("2026-12-07", merged.card.dueLocalDay)
            assertEquals(Mastery.LEARNING, merged.card.mastery)
        }
    }

    @Test
    fun ec11PromptsDuplicateMatchOnDifferentSenseAndSupportsMergeOrSeparateSense() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

            val original =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate = cupCandidate(term = "cup", canonicalTerm = "cup", sense = "cái cốc"),
                            photoUri = "file:///photos/cup-1.jpg",
                        ).getOrThrow(),
                ).card

            // Different AI-phrased sense on same canonical_term + POS returns DuplicateMatch without mutating DB.
            clock.advanceMinutes(10)
            val rephrasedCandidate =
                cupCandidate(
                    term = "the cup",
                    canonicalTerm = "the cup",
                    sense = "chiếc cúp vô địch",
                )
            val duplicate =
                assertIs<SaveCardOutcome.DuplicateMatch>(
                    core
                        .saveCardCandidate(
                            candidate = rephrasedCandidate,
                            photoUri = "file:///photos/trophy-1.jpg",
                        ).getOrThrow(),
                )
            assertEquals("cup", duplicate.canonicalTerm)
            assertEquals(PartOfSpeech.NOUN, duplicate.partOfSpeech)
            assertEquals("chiếc cúp vô địch", duplicate.incomingSense)
            assertEquals(listOf(original.id), duplicate.existingCards.map { card -> card.id })
            assertEquals(1, core.savedCardCount())
            assertEquals(1, core.card(original.id)!!.photos.size)

            // Option A: Learner chooses "Create separate Sense card".
            val separate =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate = rephrasedCandidate,
                            photoUri = "file:///photos/trophy-1.jpg",
                            resolution = DuplicateResolution.CreateSeparateSense,
                        ).getOrThrow(),
                ).card
            assertEquals(2, core.savedCardCount())
            assertEquals("chiếc cúp vô địch", separate.sense)

            // Option B: Another phrasing collides with both existing senses; learner chooses to merge into original.
            clock.advanceMinutes(10)
            val anotherPhrasing =
                cupCandidate(
                    term = "an   cup",
                    canonicalTerm = "an   cup",
                    sense = "ly uống nước",
                )
            val secondPrompt =
                assertIs<SaveCardOutcome.DuplicateMatch>(
                    core
                        .saveCardCandidate(
                            candidate = anotherPhrasing,
                            photoUri = "file:///photos/cup-3.jpg",
                        ).getOrThrow(),
                )
            assertEquals(2, secondPrompt.existingCards.size)

            val merged =
                assertIs<SaveCardOutcome.MergedIntoExisting>(
                    core
                        .saveCardCandidate(
                            candidate = anotherPhrasing,
                            photoUri = "file:///photos/cup-3.jpg",
                            resolution = DuplicateResolution.MergeIntoExisting(original.id),
                        ).getOrThrow(),
                )
            assertEquals(original.id, merged.card.id)
            assertEquals("cái cốc", merged.card.sense)
            assertEquals(2, merged.card.photos.size)
            assertEquals("file:///photos/cup-3.jpg", merged.card.coverPhoto?.uri)
            assertEquals(2, core.savedCardCount())

            // Different part_of_speech ("book" NOUN vs VERB) never collides.
            val bookNoun =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate =
                                cupCandidate(
                                    term = "book",
                                    canonicalTerm = "book",
                                    partOfSpeech = PartOfSpeech.NOUN,
                                    sense = "quyển sách",
                                ),
                        ).getOrThrow(),
                ).card
            val bookVerb =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate =
                                cupCandidate(
                                    term = "book",
                                    canonicalTerm = "book",
                                    partOfSpeech = PartOfSpeech.VERB,
                                    sense = "đặt chỗ",
                                ),
                        ).getOrThrow(),
                ).card
            assertEquals(PartOfSpeech.NOUN, bookNoun.partOfSpeech)
            assertEquals(PartOfSpeech.VERB, bookVerb.partOfSpeech)

            // Article stripping must not corrupt words starting with a/an/the or standalone articles.
            val anchor =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate = cupCandidate(term = "An Anchor", canonicalTerm = "an anchor", sense = "mỏ neo"),
                        ).getOrThrow(),
                ).card
            assertEquals("anchor", anchor.canonicalTerm)

            val standaloneThe =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate =
                                cupCandidate(
                                    term = "the",
                                    canonicalTerm = "the",
                                    partOfSpeech = PartOfSpeech.OTHER,
                                    sense = "mạo từ xác định",
                                ),
                        ).getOrThrow(),
                ).card
            assertEquals("the", standaloneThe.canonicalTerm)
        }
    }

    @Test
    fun f86CreatesManualCardEligibleForLearningAndDirectMomentsButIneligibleForPublicMoments() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

            val aiCard =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate = cupCandidate(term = "cup", canonicalTerm = "cup", sense = "cái cốc"),
                            photoUri = "file:///photos/cup-1.jpg",
                        ).getOrThrow(),
                ).card

            val manualCard =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .createManualCard(
                            ManualCardInput(
                                term = "The Notebook",
                                sense = "quyển sổ tay",
                                partOfSpeech = PartOfSpeech.NOUN,
                                phonetic = "/ˈnoʊt.bʊk/",
                                topicName = "Office",
                                difficulty = Difficulty.A2,
                                photoUri = "file:///photos/notebook-1.jpg",
                            ),
                        ).getOrThrow(),
                ).card

            assertEquals(CardOrigin.MANUAL, manualCard.origin)
            assertEquals("notebook", manualCard.canonicalTerm)
            assertEquals(CardCompleteness.COMPLETE, manualCard.completeness)
            assertTrue(manualCard.isManual)
            assertTrue(manualCard.isEligibleForReview)
            assertTrue(manualCard.isEligibleForMinigame)
            assertTrue(manualCard.isEligibleForDirectMoment)
            assertFalse(manualCard.isEligibleForPublicMoment)

            assertEquals(setOf(aiCard.id, manualCard.id), core.dueReviewCards().map { it.id }.toSet())
            assertEquals(setOf(aiCard.id, manualCard.id), core.minigameEligibleCards().map { it.id }.toSet())
            assertEquals(
                setOf(aiCard.id, manualCard.id),
                core.momentEligibleCards(publicOnly = false).map { it.id }.toSet(),
            )
            // Discover / PublicMoment excludes ManualCard (F-86).
            assertEquals(
                listOf(aiCard.id),
                core.momentEligibleCards(publicOnly = true).map { it.id },
            )
        }
    }

    @Test
    fun ac02_2CountsIncompleteCardInSavedCollectionButExcludesFromReviewMinigameAndMomentsUntilCompleted() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

            val completeCard =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate = cupCandidate(term = "cup", canonicalTerm = "cup", sense = "cái cốc"),
                            photoUri = "file:///photos/cup-1.jpg",
                        ).getOrThrow(),
                ).card

            // Background extraction fails for "menu", learner saves it as IncompleteCard (EC-10 / AC-02.2).
            clock.advanceMinutes(5)
            val incompleteCard =
                core
                    .saveIncompleteCard(
                        IncompleteCardInput(
                            term = "The Menu",
                            photoUri = "file:///photos/menu-1.jpg",
                        ),
                    ).getOrThrow()

            assertEquals(CardCompleteness.INCOMPLETE, incompleteCard.completeness)
            assertTrue(incompleteCard.isIncomplete)
            assertEquals("menu", incompleteCard.canonicalTerm)
            assertNull(incompleteCard.sense)
            assertFalse(incompleteCard.isEligibleForReview)
            assertFalse(incompleteCard.isEligibleForMinigame)
            assertFalse(incompleteCard.isEligibleForDirectMoment)
            assertFalse(incompleteCard.isEligibleForPublicMoment)

            // Counted in total saved cards & visible in Collection and Incomplete filter.
            assertEquals(2, core.savedCardCount())
            assertEquals(2, core.state.value.savedCardCount)
            assertEquals(setOf(completeCard.id, incompleteCard.id), core.collection().map { it.id }.toSet())
            assertEquals(
                listOf(incompleteCard.id),
                core.collection(CollectionFilter(completeness = CardCompleteness.INCOMPLETE)).map { it.id },
            )

            // Strictly excluded from due review, review-eligible, minigame, and Moments queries.
            assertEquals(listOf(completeCard.id), core.dueReviewCards().map { it.id })
            assertEquals(listOf(completeCard.id), core.reviewEligibleCards().map { it.id })
            assertEquals(listOf(completeCard.id), core.minigameEligibleCards().map { it.id })
            assertEquals(listOf(completeCard.id), core.momentEligibleCards(publicOnly = false).map { it.id })
            assertEquals(listOf(completeCard.id), core.momentEligibleCards(publicOnly = true).map { it.id })

            // Once background retry completes the card, it becomes eligible for review, minigames, and Moments.
            clock.advanceMinutes(10)
            val menuCandidate =
                cupCandidate(
                    term = "menu",
                    canonicalTerm = "menu",
                    partOfSpeech = PartOfSpeech.NOUN,
                    sense = "thực đơn",
                    topic = "Restaurant",
                    difficulty = Difficulty.A1,
                )
            val completed =
                assertIs<EditCardOutcome.Updated>(
                    core
                        .completeIncompleteCard(
                            cardId = incompleteCard.id,
                            candidate = menuCandidate,
                        ).getOrThrow(),
                ).card

            assertEquals(incompleteCard.id, completed.id)
            assertEquals(CardCompleteness.COMPLETE, completed.completeness)
            assertEquals("thực đơn", completed.sense)
            assertEquals("Restaurant", completed.topic?.name)
            assertEquals(listOf("file:///photos/menu-1.jpg"), completed.photos.map { it.uri })
            assertTrue(completed.isEligibleForReview)
            assertTrue(completed.isEligibleForPublicMoment)
            assertEquals(setOf(completeCard.id, incompleteCard.id), core.dueReviewCards().map { it.id }.toSet())
            assertEquals(setOf(completeCard.id, incompleteCard.id), core.minigameEligibleCards().map { it.id }.toSet())
            assertEquals(
                setOf(completeCard.id, incompleteCard.id),
                core.momentEligibleCards(publicOnly = true).map { it.id }.toSet(),
            )
        }
    }

    @Test
    fun ec13PreservesMasteryOnMetadataEditsSupportsResetOnTermSenseEditAndCompletesIncompleteCards() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420) // 2026-12-04
            val core = WordwayCore(driver = it, clock = clock)
            core.createTrack(TargetLanguage.EN, Level.B1).getOrThrow()

            val card =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate = cupCandidate(term = "cup", canonicalTerm = "cup", sense = "cái cốc"),
                            photoUri = "file:///photos/cup-1.jpg",
                        ).getOrThrow(),
                ).card

            // Graduate card to MASTERED strictly via public REVIEW recalls (2026-12-04 -> 12-07 -> 12-18).
            graduateCardToMastered(core, clock, card.id)
            val masteredSchedule = core.card(card.id)!!.schedule
            assertEquals(Mastery.MASTERED, masteredSchedule.mastery)

            // Editing Topic, Difficulty, Example, Phonetic NEVER alters Mastery (even if resetMastery = true).
            clock.advanceDays(2) // 2026-12-20
            val afterMetaEdit =
                assertIs<EditCardOutcome.Updated>(
                    core
                        .editCard(
                            cardId = card.id,
                            edit =
                                CardEdit(
                                    topicName = "Kitchen",
                                    difficulty = Difficulty.A2,
                                    example = CardExample(target = "Pass me the cup.", native = "Đưa tôi cái cốc."),
                                    phonetic = "/kʌp/ (US)",
                                    resetMastery = true,
                                ),
                        ).getOrThrow(),
                ).card

            assertEquals("Kitchen", afterMetaEdit.topic?.name)
            assertEquals(Difficulty.A2, afterMetaEdit.difficulty)
            assertEquals("Pass me the cup.", afterMetaEdit.example?.target)
            assertEquals(masteredSchedule, afterMetaEdit.schedule)
            assertEquals(Mastery.MASTERED, afterMetaEdit.mastery)
            assertTrue(afterMetaEdit.isLearnerEdited)

            // Editing Sense with resetMastery = false preserves schedule.
            val afterSenseKeep =
                assertIs<EditCardOutcome.Updated>(
                    core
                        .editCard(
                            cardId = card.id,
                            edit = CardEdit(sense = "cái tách uống trà", resetMastery = false),
                        ).getOrThrow(),
                ).card
            assertEquals("cái tách uống trà", afterSenseKeep.sense)
            assertEquals(masteredSchedule, afterSenseKeep.schedule)

            // Editing Term with resetMastery = true resets Mastery to NEW and schedule to initial (today = 2026-12-20).
            val afterTermReset =
                assertIs<EditCardOutcome.Updated>(
                    core
                        .editCard(
                            cardId = card.id,
                            edit = CardEdit(term = "The Teacup", resetMastery = true),
                        ).getOrThrow(),
                ).card
            assertEquals("The Teacup", afterTermReset.term)
            assertEquals("teacup", afterTermReset.canonicalTerm)
            assertEquals(Mastery.NEW, afterTermReset.mastery)
            assertEquals(0, afterTermReset.schedule.intervalDays)
            assertEquals(0, afterTermReset.schedule.totalRecalls)
            assertFalse(afterTermReset.schedule.hasNonPronunciationPass)
            assertEquals("2026-12-20", afterTermReset.dueLocalDay)

            // Manually editing an IncompleteCard: topic-only edit keeps INCOMPLETE; adding sense completes it.
            val incomplete =
                core
                    .saveIncompleteCard(
                        IncompleteCardInput(term = "menu", photoUri = "file:///photos/menu.jpg"),
                    ).getOrThrow()

            val stillIncomplete =
                assertIs<EditCardOutcome.Updated>(
                    core.editCard(incomplete.id, CardEdit(topicName = "Dining")).getOrThrow(),
                ).card
            assertEquals(CardCompleteness.INCOMPLETE, stillIncomplete.completeness)

            val manuallyCompleted =
                assertIs<EditCardOutcome.Updated>(
                    core.editCard(incomplete.id, CardEdit(sense = "thực đơn")).getOrThrow(),
                ).card
            assertEquals(CardCompleteness.COMPLETE, manuallyCompleted.completeness)
            assertTrue(manuallyCompleted.isLearnerEdited)
            assertTrue(core.reviewEligibleCards().any { it.id == incomplete.id })
        }
    }

    @Test
    fun ac02_3OffersMergeOnEditCollisionAndCombinesPhotosWithStrongerMasteredSchedule() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

            // Given: "cup" (1 photo, MASTERED) and "mug" (2 photos, LEARNING), both sense "cái cốc".
            val cup =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate = cupCandidate(term = "cup", canonicalTerm = "cup", sense = "cái cốc"),
                            photoUri = "file:///photos/cup-1.jpg",
                        ).getOrThrow(),
                ).card
            graduateCardToMastered(core, clock, cup.id)
            val masteredSchedule = core.card(cup.id)!!.schedule
            assertEquals(Mastery.MASTERED, masteredSchedule.mastery)

            clock.advanceMinutes(1)
            val mug =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate = cupCandidate(term = "mug", canonicalTerm = "mug", sense = "cái cốc"),
                            photoUri = "file:///photos/mug-1.jpg",
                        ).getOrThrow(),
                ).card
            clock.advanceMinutes(1)
            core
                .saveCardCandidate(
                    candidate = cupCandidate(term = "mug", canonicalTerm = "mug", sense = "cái cốc"),
                    photoUri = "file:///photos/mug-2.jpg",
                ).getOrThrow()
            val mugAfterRecall = core.recordRecall(mug.id, RecallSource.REVIEW, passed = true).getOrThrow().card
            assertEquals(Mastery.LEARNING, mugAfterRecall.mastery)

            // When: Learner edits "mug" Term to "The Cup" -> offers merge without mutating DB yet.
            clock.advanceMinutes(5)
            val offer =
                assertIs<EditCardOutcome.MergeOffered>(
                    core.editCard(mug.id, CardEdit(term = "The Cup")).getOrThrow(),
                )
            assertEquals(mug.id, offer.sourceCard.id)
            assertEquals(listOf(cup.id), offer.collidingCards.map { it.id })
            assertEquals(2, core.savedCardCount())

            // When: Learner confirms merge into "cup".
            val mergedOutcome =
                assertIs<EditCardOutcome.Merged>(
                    core
                        .editCard(
                            cardId = mug.id,
                            edit = CardEdit(term = "The Cup"),
                            collisionResolution = EditCollisionResolution.ConfirmMerge(cup.id),
                        ).getOrThrow(),
                )

            // Then: Only one "cup" card remains with all 3 photos and the MASTERED schedule (AC-02.3).
            assertEquals(cup.id, mergedOutcome.mergedCard.id)
            assertEquals(mug.id, mergedOutcome.deletedSourceCardId)
            assertEquals(1, core.savedCardCount())
            assertNull(core.card(mug.id))
            assertEquals(3, mergedOutcome.mergedCard.photos.size)
            assertEquals(
                setOf(
                    "file:///photos/mug-1.jpg",
                    "file:///photos/mug-2.jpg",
                    "file:///photos/cup-1.jpg",
                ),
                mergedOutcome.mergedCard.photos
                    .map { it.uri }
                    .toSet(),
            )
            assertEquals(1, mergedOutcome.mergedCard.photos.count { it.isCover })
            assertEquals(masteredSchedule, mergedOutcome.mergedCard.schedule)
            assertEquals(Mastery.MASTERED, mergedOutcome.mergedCard.mastery)
            assertEquals(masteredSchedule.dueLocalDay, mergedOutcome.mergedCard.dueLocalDay)

            // Verify merge tie-breaking: same Mastery keeps longer intervalDays, and deleteCard removes card.
            val bowl1 =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate = cupCandidate(term = "bowl", canonicalTerm = "bowl", sense = "cái bát"),
                            photoUri = "file:///photos/bowl-1.jpg",
                        ).getOrThrow(),
                ).card
            // Advance bowl1 via 2 REVIEW passes -> LEARNING at 11d.
            core.recordRecall(bowl1.id, RecallSource.REVIEW, passed = true).getOrThrow()
            clock.advanceDays(3)
            val bowl1Stronger = core.recordRecall(bowl1.id, RecallSource.REVIEW, passed = true).getOrThrow().card
            assertEquals(Mastery.LEARNING, bowl1Stronger.mastery)
            assertEquals(11, bowl1Stronger.schedule.intervalDays)

            val bowl2 =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate = cupCandidate(term = "dish", canonicalTerm = "dish", sense = "cái tô"),
                            photoUri = "file:///photos/bowl-2.jpg",
                        ).getOrThrow(),
                ).card
            // Advance bowl2 via 1 REVIEW pass -> LEARNING at 3d.
            val bowl2Weaker = core.recordRecall(bowl2.id, RecallSource.REVIEW, passed = true).getOrThrow().card
            assertEquals(Mastery.LEARNING, bowl2Weaker.mastery)
            assertEquals(3, bowl2Weaker.schedule.intervalDays)

            val mergedBowl = core.mergeCards(sourceCardId = bowl1.id, targetCardId = bowl2.id).getOrThrow()
            assertEquals(bowl2.id, mergedBowl.id)
            assertEquals(2, mergedBowl.photos.size)
            assertEquals(11, mergedBowl.schedule.intervalDays)
            assertEquals(bowl1Stronger.dueLocalDay, mergedBowl.dueLocalDay)

            core.deleteCard(mergedBowl.id).getOrThrow()
            assertNull(core.card(mergedBowl.id))
            assertEquals(1, core.savedCardCount())
        }
    }

    @Test
    fun rotatesReviewPhotosAcrossMultipleCapturesWithoutMutatingCollectionCover() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()

            val card =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate = cupCandidate(term = "cup", canonicalTerm = "cup", sense = "cái cốc"),
                            photoUri = "file:///photos/cup-1.jpg",
                        ).getOrThrow(),
                ).card
            val p1 = card.photos.single()
            assertEquals("file:///photos/cup-1.jpg", card.coverPhoto?.uri)

            // Newest attached photo defaults as Collection cover.
            clock.advanceMinutes(5)
            val afterP2 = core.addPhotoToCard(card.id, "file:///photos/cup-2.jpg").getOrThrow()
            assertEquals("file:///photos/cup-2.jpg", afterP2.coverPhoto?.uri)

            clock.advanceMinutes(5)
            val afterP3 = core.addPhotoToCard(card.id, "file:///photos/cup-3.jpg").getOrThrow()
            assertEquals("file:///photos/cup-3.jpg", afterP3.coverPhoto?.uri)
            assertEquals(3, afterP3.photos.size)

            // Learner explicitly chooses p1 as Collection cover.
            val withCustomCover = core.setCoverPhoto(card.id, p1.id).getOrThrow()
            assertEquals(p1.id, withCustomCover.coverPhoto?.id)

            // Six consecutive review photo selections rotate p1 -> p2 -> p3 -> p1 -> p2 -> p3.
            val shownUris = mutableListOf<String>()
            repeat(6) {
                clock.advanceMinutes(1)
                val selected = assertNotNull(core.nextReviewPhoto(card.id).getOrThrow())
                shownUris.add(selected.uri)
            }
            assertEquals(
                listOf(
                    "file:///photos/cup-1.jpg",
                    "file:///photos/cup-2.jpg",
                    "file:///photos/cup-3.jpg",
                    "file:///photos/cup-1.jpg",
                    "file:///photos/cup-2.jpg",
                    "file:///photos/cup-3.jpg",
                ),
                shownUris,
            )

            // Chosen Collection cover stays completely stable after rotation.
            val afterRotation = assertNotNull(core.card(card.id))
            assertEquals(p1.id, afterRotation.coverPhoto?.id)
            assertTrue(afterRotation.photos.all { photo -> photo.shownCount == 2 })

            // Newly added 4th photo has shownCount = 0 so it is selected first on the next review.
            clock.advanceMinutes(5)
            val afterP4 = core.addPhotoToCard(card.id, "file:///photos/cup-4.jpg", setAsCover = false).getOrThrow()
            assertEquals(p1.id, afterP4.coverPhoto?.id)
            clock.advanceMinutes(1)
            val nextAfterP4 = assertNotNull(core.nextReviewPhoto(card.id).getOrThrow())
            assertEquals("file:///photos/cup-4.jpg", nextAfterP4.uri)
            assertEquals(1, nextAfterP4.shownCount)
            assertEquals(p1.id, core.card(card.id)!!.coverPhoto?.id)

            // Removing the cover photo automatically promotes the newest remaining photo to cover.
            val afterRemovingCover = core.removePhotoFromCard(card.id, p1.id).getOrThrow()
            assertEquals(3, afterRemovingCover.photos.size)
            assertEquals("file:///photos/cup-4.jpg", afterRemovingCover.coverPhoto?.uri)

            // Text-only card with zero photos returns null cleanly from nextReviewPhoto.
            val textOnly =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .createManualCard(
                            ManualCardInput(term = "serendipity", sense = "sự tình cờ may mắn"),
                        ).getOrThrow(),
                ).card
            assertNull(core.nextReviewPhoto(textOnly.id).getOrThrow())
        }
    }

    @Test
    fun f24AutoAttachesActiveTripPerTrackAndFiltersCollectionByTripTopicMasteryAndCompleteness() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            val enTrack = core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
            val jaTrack = core.createTrack(TargetLanguage.JA, Level.A1, activate = false).getOrThrow()

            // Date validation rejects malformed dates and endDate < startDate.
            assertIs<CoreResult.Failure>(core.createTrip("Bad Date", "2026-02-30"))
            assertIs<CoreResult.Failure>(core.createTrip("Inverted", "2026-12-10", "2026-12-05"))

            // Create active Trip on EN track; verify state exposes activeTrip.
            val londonTrip =
                core
                    .createTrip(
                        name = "London 12/2026",
                        startDate = "2026-12-01",
                        endDate = "2026-12-10",
                        activate = true,
                    ).getOrThrow()
            assertTrue(londonTrip.isActive)
            assertEquals(londonTrip.id, core.activeTrip()?.id)
            assertEquals(
                londonTrip.id,
                core.state.value.activeTrip
                    ?.id,
            )

            // Cards saved while London Trip is active auto-attach to it (CardCandidate, ManualCard, IncompleteCard).
            val teaCard =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate =
                                cupCandidate(
                                    term = "tea",
                                    canonicalTerm = "tea",
                                    sense = "trà",
                                    topic = "Dining",
                                ),
                            photoUri = "file:///photos/tea.jpg",
                        ).getOrThrow(),
                ).card
            assertEquals(londonTrip.id, teaCard.tripId)

            clock.advanceMinutes(1)
            val subwayCard =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .createManualCard(
                            ManualCardInput(
                                term = "tube",
                                sense = "tàu điện ngầm",
                                topicName = "Transit",
                            ),
                        ).getOrThrow(),
                ).card
            assertEquals(londonTrip.id, subwayCard.tripId)

            clock.advanceMinutes(1)
            val incompleteTripCard =
                core
                    .saveIncompleteCard(
                        IncompleteCardInput(term = "receipt", topicName = "dining"),
                    ).getOrThrow()
            assertEquals(londonTrip.id, incompleteTripCard.tripId)
            // Case-insensitive Topic deduplication reuses the same Topic ("Dining").
            assertEquals(teaCard.topic?.id, incompleteTripCard.topic?.id)

            // Switching to JA track and creating an active Tokyo trip does not interfere with EN's active London trip.
            core.switchActiveTrack(jaTrack.id).getOrThrow()
            assertNull(core.activeTrip())
            val tokyoTrip = core.createTrip("Tokyo 12/2026", "2026-12-12", "2026-12-20").getOrThrow()
            assertEquals(tokyoTrip.id, core.activeTrip()?.id)

            // Switching back to EN preserves London as active trip.
            core.switchActiveTrack(enTrack.id).getOrThrow()
            assertEquals(londonTrip.id, core.activeTrip()?.id)

            // Activating a second trip on EN deactivates London trip; deactivating stops auto-attachment.
            val oxfordTrip = core.createTrip("Oxford Daytrip", "2026-12-11", "2026-12-11", activate = true).getOrThrow()
            assertEquals(oxfordTrip.id, core.activeTrip()?.id)
            assertFalse(core.trips().first { it.id == londonTrip.id }.isActive)

            core.setTripActive(oxfordTrip.id, active = false).getOrThrow()
            assertNull(core.activeTrip())
            assertNull(core.state.value.activeTrip)

            clock.advanceMinutes(1)
            val noTripCard =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate =
                                cupCandidate(
                                    term = "spoon",
                                    canonicalTerm = "spoon",
                                    sense = "cái thìa",
                                    topic = "Dining",
                                ),
                        ).getOrThrow(),
                ).card
            assertNull(noTripCard.tripId)

            // Promote teaCard to MASTERED and subwayCard to LEARNING strictly through public recordRecall APIs.
            graduateCardToMastered(core, clock, teaCard.id)
            core.recordRecall(subwayCard.id, RecallSource.REVIEW, passed = true).getOrThrow()

            val diningTopic = core.createTopic("Dining").getOrThrow()
            assertEquals(teaCard.topic?.id, diningTopic.id)
            assertEquals(listOf("Dining", "Transit"), core.topics().map { it.name })

            // Single-dimension filters: Trip, Topic, Mastery, IncompleteCard.
            assertEquals(
                setOf(teaCard.id, subwayCard.id, incompleteTripCard.id),
                core.collection(CollectionFilter(tripId = londonTrip.id)).map { it.id }.toSet(),
            )
            assertEquals(
                setOf(teaCard.id, incompleteTripCard.id, noTripCard.id),
                core.collection(CollectionFilter(topicId = diningTopic.id)).map { it.id }.toSet(),
            )
            assertEquals(
                listOf(teaCard.id),
                core.collection(CollectionFilter(mastery = Mastery.MASTERED)).map { it.id },
            )
            assertEquals(
                listOf(subwayCard.id),
                core.collection(CollectionFilter(mastery = Mastery.LEARNING)).map { it.id },
            )
            assertEquals(
                listOf(incompleteTripCard.id),
                core.collection(CollectionFilter(completeness = CardCompleteness.INCOMPLETE)).map { it.id },
            )

            // Combined filter: London Trip + Dining Topic + COMPLETE.
            assertEquals(
                listOf(teaCard.id),
                core
                    .collection(
                        CollectionFilter(
                            tripId = londonTrip.id,
                            topicId = diningTopic.id,
                            completeness = CardCompleteness.COMPLETE,
                        ),
                    ).map { it.id },
            )

            // Deleting a Trip detaches cards cleanly without deleting the cards themselves.
            core.deleteTrip(londonTrip.id).getOrThrow()
            assertNull(core.card(teaCard.id)!!.tripId)
            assertEquals(4, core.savedCardCount())
        }
    }

    @Test
    fun ac01_2AutoSavesOnlySingleNonCollidingCandidateWhenEnabledAndNeverAutoSavesMultiCandidateResponses() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
            val activeTrip = core.createTrip("Hanoi Food Walk", "2026-12-01", "2026-12-07").getOrThrow()

            val menuItems =
                listOf(
                    cupCandidate(term = "noodle soup", canonicalTerm = "noodle soup", sense = "phở", topic = "Food"),
                    cupCandidate(term = "baguette", canonicalTerm = "baguette", sense = "bánh mì", topic = "Food"),
                    cupCandidate(
                        term = "iced coffee",
                        canonicalTerm = "iced coffee",
                        sense = "cà phê đá",
                        topic = "Food",
                    ),
                )
            val singleCandidate = cupCandidate(term = "The Teapot", canonicalTerm = "the teapot", sense = "ấm trà")

            // 1. Auto-save is OFF by default -> even a single unique candidate requires manual confirmation.
            assertFalse(core.learner().autoSave)
            val whenDisabled =
                assertIs<AutoSaveOutcome.ManualConfirmationRequired>(
                    core.evaluateAutoSave(listOf(singleCandidate), photoUri = "file:///photos/teapot.jpg").getOrThrow(),
                )
            assertEquals(AutoSaveSkipReason.AUTO_SAVE_DISABLED, whenDisabled.reason)
            assertEquals(listOf(singleCandidate), whenDisabled.candidates)
            assertEquals(0, core.savedCardCount())

            // Enable auto-save (F-25).
            core.updateSettings(autoSave = true)

            // 2. AC-01.2: Menu photo yielding 3 CardCandidates NEVER auto-saves even with auto-save ON.
            val multiResult =
                assertIs<AutoSaveOutcome.ManualConfirmationRequired>(
                    core.evaluateAutoSave(menuItems, photoUri = "file:///photos/menu-3.jpg").getOrThrow(),
                )
            assertEquals(AutoSaveSkipReason.MULTIPLE_CANDIDATES, multiResult.reason)
            assertEquals(3, multiResult.candidates.size)
            assertEquals(0, core.savedCardCount())

            // 3. Empty candidates returns NO_CANDIDATES cleanly.
            val emptyResult =
                assertIs<AutoSaveOutcome.ManualConfirmationRequired>(
                    core.evaluateAutoSave(emptyList()).getOrThrow(),
                )
            assertEquals(AutoSaveSkipReason.NO_CANDIDATES, emptyResult.reason)

            // 4. Single candidate with zero canonical_term collision auto-saves with Photo & active Trip.
            val saved =
                assertIs<AutoSaveOutcome.AutoSaved>(
                    core
                        .evaluateAutoSave(
                            listOf(singleCandidate),
                            photoUri = "file:///photos/teapot-1.jpg",
                        ).getOrThrow(),
                ).card
            assertEquals("teapot", saved.canonicalTerm)
            assertEquals("file:///photos/teapot-1.jpg", saved.coverPhoto?.uri)
            assertEquals(activeTrip.id, saved.tripId)
            assertEquals(1, core.savedCardCount())

            // 5. Single candidate colliding on normalized canonical_term NEVER auto-saves or auto-merges.
            val collidingSameSense = cupCandidate(term = "a teapot", canonicalTerm = "a teapot", sense = "ấm trà")
            val collisionResult =
                assertIs<AutoSaveOutcome.ManualConfirmationRequired>(
                    core
                        .evaluateAutoSave(
                            listOf(collidingSameSense),
                            photoUri = "file:///photos/teapot-2.jpg",
                        ).getOrThrow(),
                )
            assertEquals(AutoSaveSkipReason.CANONICAL_TERM_COLLISION, collisionResult.reason)
            assertEquals(listOf(collidingSameSense), collisionResult.candidates)
            assertEquals(listOf(saved.id), collisionResult.collidingCards.map { it.id })
            // Verify zero side effects: still 1 card and still 1 photo!
            assertEquals(1, core.savedCardCount())
            assertEquals(1, core.card(saved.id)!!.photos.size)
        }
    }

    @Test
    fun enforcesDueDateTimezoneBoundaryMomentOriginSenderMetadataClearingAndCrossTrackGuards() {
        val driver = createInMemorySqlDriver()
        driver.use {
            // 2026-12-04 23:30 +07:00 (= 2026-12-04T16:30:00Z)
            val clock = FakeClock(utcMs = 1_796_401_800_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            val enTrack = core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
            val jaTrack = core.createTrack(TargetLanguage.JA, Level.A1, activate = false).getOrThrow()

            val trip = core.createTrip("Da Nang", "2026-12-01", "2026-12-05").getOrThrow()

            // Save a Moment-origin card with sourceSender and schedule due tomorrow (2026-12-05).
            val momentCard =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate = cupCandidate(term = "wave", canonicalTerm = "wave", sense = "con sóng"),
                            photoUri = "file:///photos/wave.jpg",
                            origin = CardOrigin.MOMENT,
                            sourceSender = "Minh",
                        ).getOrThrow(),
                ).card
            assertEquals(CardOrigin.MOMENT, momentCard.origin)
            assertEquals("Minh", momentCard.sourceSender)
            assertEquals(trip.id, momentCard.tripId)
            assertTrue(momentCard.isEligibleForPublicMoment)

            // Failing a REVIEW recall schedules the card due tomorrow (2026-12-05, interval = 1d, LEARNING).
            val scheduled = core.recordRecall(momentCard.id, RecallSource.REVIEW, passed = false).getOrThrow().card
            assertEquals("2026-12-05", scheduled.dueLocalDay)
            assertEquals(Mastery.LEARNING, scheduled.mastery)

            // At 23:30 local on 2026-12-04: not due yet, but review-eligible.
            assertEquals(emptyList(), core.dueReviewCards())
            assertEquals(listOf(momentCard.id), core.reviewEligibleCards().map { it.id })

            // Advance 45 minutes across local midnight -> 2026-12-05 00:15 +07:00 -> now due!
            clock.advanceMinutes(45)
            assertEquals(listOf(momentCard.id), core.dueReviewCards().map { it.id })

            // Clear topic & trip via editCard without altering Mastery.
            val cleared =
                assertIs<EditCardOutcome.Updated>(
                    core
                        .editCard(
                            cardId = momentCard.id,
                            edit = CardEdit(clearTopic = true, clearTrip = true),
                        ).getOrThrow(),
                ).card
            assertNull(cleared.topic)
            assertNull(cleared.tripId)
            assertEquals(Mastery.LEARNING, cleared.mastery)

            // KeepSeparateSense allows editing a card to a colliding canonical_term when sense differs.
            val secondWave =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            candidate = cupCandidate(term = "gesture", canonicalTerm = "gesture", sense = "vẫy tay"),
                        ).getOrThrow(),
                ).card
            val keptSeparate =
                assertIs<EditCardOutcome.Updated>(
                    core
                        .editCard(
                            cardId = secondWave.id,
                            edit = CardEdit(term = "wave"),
                            collisionResolution = EditCollisionResolution.KeepSeparateSense,
                        ).getOrThrow(),
                ).card
            assertEquals("wave", keptSeparate.canonicalTerm)
            assertEquals("vẫy tay", keptSeparate.sense)

            // Cross-track guards: switching to JA prevents editing/deleting/photo-rotating EN's card or using EN's trip.
            core.switchActiveTrack(jaTrack.id).getOrThrow()
            assertEquals(CoreResult.Failure(CoreError.CardNotFound(momentCard.id)), core.deleteCard(momentCard.id))
            assertEquals(CoreResult.Failure(CoreError.CardNotFound(momentCard.id)), core.nextReviewPhoto(momentCard.id))
            assertEquals(
                CoreResult.Failure(CoreError.TripNotFound(trip.id)),
                core.saveCardCandidate(
                    candidate =
                        cupCandidate(
                            term = "波",
                            canonicalTerm = "波",
                            sense = "con sóng",
                            targetLanguage = TargetLanguage.JA,
                        ),
                    tripId = trip.id,
                ),
            )
            // Switching back to EN confirms EN card is intact.
            core.switchActiveTrack(enTrack.id).getOrThrow()
            assertNotNull(core.card(momentCard.id))
        }
    }

    @Test
    fun ec11StripsArticlesByTargetLanguageOnlyAndNeverCorruptsFrenchOrJapaneseTerms() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)

            // English track strips a/an/the, never French articles.
            core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
            val enCup =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            cupCandidate(term = "a cup", canonicalTerm = "a cup", sense = "cái cốc"),
                        ).getOrThrow(),
                ).card
            assertEquals("cup", enCup.canonicalTerm)
            val enLoanword =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .createManualCard(
                            ManualCardInput(term = "le café", sense = "quán cà phê kiểu Pháp"),
                        ).getOrThrow(),
                ).card
            assertEquals("le café", enLoanword.canonicalTerm)

            // French track strips le/la/les/l'/un/une/des and NEVER strips English "an" or "a".
            core.createTrack(TargetLanguage.FR, Level.A2).getOrThrow()
            val frCafe =
                assertIs<SaveCardOutcome.Created>(
                    core
                        .saveCardCandidate(
                            cupCandidate(
                                term = "le café",
                                canonicalTerm = "le café",
                                sense = "cà phê",
                                targetLanguage = TargetLanguage.FR,
                            ),
                        ).getOrThrow(),
                ).card
            assertEquals("café", frCafe.canonicalTerm)

            val frWater =
                assertIs<SaveCardOutcome.Created>(
                    core.createManualCard(ManualCardInput(term = "L'eau", sense = "nước")).getOrThrow(),
                ).card
            assertEquals("eau", frWater.canonicalTerm)

            val frCroissant =
                assertIs<SaveCardOutcome.Created>(
                    core.createManualCard(ManualCardInput(term = "un croissant", sense = "bánh sừng bò")).getOrThrow(),
                ).card
            assertEquals("croissant", frCroissant.canonicalTerm)

            val frFlowers =
                assertIs<SaveCardOutcome.Created>(
                    core.createManualCard(ManualCardInput(term = "les fleurs", sense = "những bông hoa")).getOrThrow(),
                ).card
            assertEquals("fleurs", frFlowers.canonicalTerm)

            val frAnNouveau =
                assertIs<SaveCardOutcome.Created>(
                    core.createManualCard(ManualCardInput(term = "an nouveau", sense = "năm mới")).getOrThrow(),
                ).card
            assertEquals("an nouveau", frAnNouveau.canonicalTerm)

            val frAPriori =
                assertIs<SaveCardOutcome.Created>(
                    core.createManualCard(ManualCardInput(term = "a priori", sense = "tiên nghiệm")).getOrThrow(),
                ).card
            assertEquals("a priori", frAPriori.canonicalTerm)

            // Japanese track never strips English or French articles.
            core.createTrack(TargetLanguage.JA, Level.A1).getOrThrow()
            val jaTerm =
                assertIs<SaveCardOutcome.Created>(
                    core.createManualCard(ManualCardInput(term = "a カップ", sense = "cái cốc")).getOrThrow(),
                ).card
            assertEquals("a カップ", jaTerm.canonicalTerm)
        }
    }

    @Test
    fun f25AutoSaveDetectsCollisionAgainstExistingIncompleteCardAndNeverCreatesDuplicate() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_796_349_600_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            core.createTrack(TargetLanguage.EN, Level.A2).getOrThrow()
            core.updateSettings(autoSave = true)

            val incomplete =
                core
                    .saveIncompleteCard(
                        IncompleteCardInput(term = "The Menu", photoUri = "file:///photos/menu-incomplete.jpg"),
                    ).getOrThrow()
            assertEquals(1, core.savedCardCount())

            val candidate = cupCandidate(term = "a menu", canonicalTerm = "a menu", sense = "thực đơn")
            val outcome =
                assertIs<AutoSaveOutcome.ManualConfirmationRequired>(
                    core.evaluateAutoSave(listOf(candidate), photoUri = "file:///photos/menu-2.jpg").getOrThrow(),
                )
            assertEquals(AutoSaveSkipReason.CANONICAL_TERM_COLLISION, outcome.reason)
            assertEquals(listOf(incomplete.id), outcome.collidingCards.map { c -> c.id })
            assertEquals(1, core.savedCardCount())
        }
    }
}
