package com.wordway.shared.core

import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.PronunciationAssessment
import com.wordway.shared.contracts.RecallSource
import com.wordway.shared.core.cards.AutoSaveOutcome
import com.wordway.shared.core.cards.Card
import com.wordway.shared.core.cards.CardEdit
import com.wordway.shared.core.cards.CardManager
import com.wordway.shared.core.cards.CardOrigin
import com.wordway.shared.core.cards.CollectionFilter
import com.wordway.shared.core.cards.DuplicateResolution
import com.wordway.shared.core.cards.EditCardOutcome
import com.wordway.shared.core.cards.EditCollisionResolution
import com.wordway.shared.core.cards.IncompleteCardInput
import com.wordway.shared.core.cards.LocalDateCodec
import com.wordway.shared.core.cards.ManualCardInput
import com.wordway.shared.core.cards.SaveCardOutcome
import com.wordway.shared.core.cards.Topic
import com.wordway.shared.core.cards.Trip
import com.wordway.shared.core.engine.AskEngineCoordinator
import com.wordway.shared.core.engine.EngineFailure
import com.wordway.shared.core.minigame.ArcadeBlitzState
import com.wordway.shared.core.minigame.ArcadeBlitzStepResult
import com.wordway.shared.core.minigame.LetterScrambleEvaluation
import com.wordway.shared.core.minigame.MinigameAnswerOutcome
import com.wordway.shared.core.minigame.MinigameAvailability
import com.wordway.shared.core.minigame.MinigameEngine
import com.wordway.shared.core.minigame.MinigameKind
import com.wordway.shared.core.minigame.MinigamePreferences
import com.wordway.shared.core.minigame.MinigameQuestion
import com.wordway.shared.core.minigame.MinigameRound
import com.wordway.shared.core.minigame.MinigameRules
import com.wordway.shared.core.progress.DailyGoal
import com.wordway.shared.core.progress.ProgressSnapshot
import com.wordway.shared.core.progress.ProgressTracker
import com.wordway.shared.core.progress.WindowRetentionMetric
import com.wordway.shared.core.progress.XpProgress
import com.wordway.shared.core.review.PronunciationAttemptRecord
import com.wordway.shared.core.review.RecallRecord
import com.wordway.shared.core.review.ReviewScheduler
import com.wordway.shared.core.speech.PronunciationBandLabels
import com.wordway.shared.core.speech.PronunciationCapability
import com.wordway.shared.core.speech.PronunciationCapabilityResolver
import com.wordway.shared.core.speech.PronunciationFeedback
import com.wordway.shared.core.speech.WordCheckEvaluator
import com.wordway.shared.db.WordwayDatabase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Deep KMP domain module owning Cards, Photos, Trips, Topics, FSRS-5 Review, Pronunciation,
 * Progress, and Minigames behind a single lightweight [StateFlow] slice with monotonic [CardsSlice.revision].
 */
class CardsModule internal constructor(
    private val database: WordwayDatabase,
    private val learnerId: String,
    private val clock: Clock,
    private val cardManager: CardManager,
    private val reviewScheduler: ReviewScheduler,
    private val progressTracker: ProgressTracker,
    private val minigameEngine: MinigameEngine,
    private val askCoordinator: AskEngineCoordinator,
    private val currentLearner: () -> Learner,
    private val activeTrack: () -> Track?,
    private val isPronunciationPamReady: () -> Boolean,
    private val currentStreak: () -> com.wordway.shared.core.streak.StreakState,
    private val learningDays: () -> List<com.wordway.shared.core.streak.LearningDay>,
    private val invalidator: SliceInvalidator,
) {
    private val _state: MutableStateFlow<CardsSlice>
    val state: StateFlow<CardsSlice>
        get() = _state.asStateFlow()

    init {
        _state = MutableStateFlow(loadInitialSlice())
    }

    // --- Card CRUD & Photos ---

    fun saveCandidate(
        candidate: CardCandidate,
        photoUri: String? = null,
        tripId: String? = null,
        origin: CardOrigin = CardOrigin.AI,
        sourceSender: String? = null,
        resolution: DuplicateResolution = DuplicateResolution.PromptOnSenseMismatch,
    ): CardSaveOutcome {
        val result =
            cardManager.saveCardCandidate(
                activeTrack = activeTrack(),
                candidate = candidate,
                photoUri = photoUri,
                tripId = tripId,
                origin = origin,
                sourceSender = sourceSender,
                resolution = resolution,
            )
        if (result is CoreResult.Success && result.value !is SaveCardOutcome.DuplicateMatch) {
            if (result.value is SaveCardOutcome.Created) {
                invalidator.invalidate(DomainChange.CARDS, DomainChange.STREAK, DomainChange.XP)
            } else {
                invalidator.invalidate(DomainChange.CARDS, DomainChange.STREAK)
            }
        }
        return when (result) {
            is CoreResult.Success -> CardSaveOutcome.Saved(result.value)
            is CoreResult.Failure -> CardSaveOutcome.Failed(result.error)
        }
    }

    fun evaluateAutoSave(
        candidates: List<CardCandidate>,
        photoUri: String? = null,
        tripId: String? = null,
    ): AutoSaveEvaluationOutcome {
        val result =
            cardManager.evaluateAutoSave(
                activeTrack = activeTrack(),
                autoSaveEnabled = currentLearner().autoSave,
                candidates = candidates,
                photoUri = photoUri,
                tripId = tripId,
            )
        if (result is CoreResult.Success && result.value is AutoSaveOutcome.AutoSaved) {
            invalidator.invalidate(DomainChange.CARDS, DomainChange.STREAK, DomainChange.XP)
        }
        return when (result) {
            is CoreResult.Success -> AutoSaveEvaluationOutcome.Evaluated(result.value)
            is CoreResult.Failure -> AutoSaveEvaluationOutcome.Failed(result.error)
        }
    }

    fun createManualCard(
        input: ManualCardInput,
        resolution: DuplicateResolution = DuplicateResolution.PromptOnSenseMismatch,
    ): CardSaveOutcome {
        val result =
            cardManager.createManualCard(
                activeTrack = activeTrack(),
                input = input,
                resolution = resolution,
            )
        if (result is CoreResult.Success && result.value !is SaveCardOutcome.DuplicateMatch) {
            if (result.value is SaveCardOutcome.Created) {
                invalidator.invalidate(DomainChange.CARDS, DomainChange.STREAK, DomainChange.XP)
            } else {
                invalidator.invalidate(DomainChange.CARDS, DomainChange.STREAK)
            }
        }
        return when (result) {
            is CoreResult.Success -> CardSaveOutcome.Saved(result.value)
            is CoreResult.Failure -> CardSaveOutcome.Failed(result.error)
        }
    }

    fun saveIncompleteCard(input: IncompleteCardInput): CardMutationOutcome {
        val result =
            cardManager.saveIncompleteCard(
                activeTrack = activeTrack(),
                input = input,
            )
        if (result is CoreResult.Success) {
            invalidator.invalidate(DomainChange.CARDS, DomainChange.STREAK, DomainChange.XP)
        }
        return when (result) {
            is CoreResult.Success -> CardMutationOutcome.Succeeded(result.value)
            is CoreResult.Failure -> CardMutationOutcome.Failed(result.error)
        }
    }

    fun completeIncompleteCard(
        cardId: String,
        candidate: CardCandidate,
        photoUri: String? = null,
        collisionResolution: EditCollisionResolution = EditCollisionResolution.OfferMerge,
    ): CardEditOutcome {
        val result =
            cardManager.completeIncompleteCard(
                activeTrack = activeTrack(),
                cardId = cardId,
                candidate = candidate,
                photoUri = photoUri,
                collisionResolution = collisionResolution,
            )
        if ((result is CoreResult.Success && result.value !is EditCardOutcome.MergeOffered) ||
            (result is CoreResult.Failure && result.error is CoreError.ClockRollbackDetected)
        ) {
            invalidator.invalidate(DomainChange.CARDS, DomainChange.STREAK)
        }
        return when (result) {
            is CoreResult.Success -> CardEditOutcome.Succeeded(result.value)
            is CoreResult.Failure -> CardEditOutcome.Failed(result.error)
        }
    }

    fun editCard(
        cardId: String,
        edit: CardEdit,
        collisionResolution: EditCollisionResolution = EditCollisionResolution.OfferMerge,
    ): CardEditOutcome {
        val result =
            cardManager.editCard(
                activeTrack = activeTrack(),
                cardId = cardId,
                edit = edit,
                collisionResolution = collisionResolution,
            )
        if ((result is CoreResult.Success && result.value !is EditCardOutcome.MergeOffered) ||
            (result is CoreResult.Failure && result.error is CoreError.ClockRollbackDetected)
        ) {
            invalidator.invalidate(DomainChange.CARDS, DomainChange.STREAK)
        }
        return when (result) {
            is CoreResult.Success -> CardEditOutcome.Succeeded(result.value)
            is CoreResult.Failure -> CardEditOutcome.Failed(result.error)
        }
    }

    fun mergeCards(
        sourceCardId: String,
        targetCardId: String,
    ): CardMutationOutcome {
        val result =
            cardManager.mergeCards(
                activeTrack = activeTrack(),
                sourceCardId = sourceCardId,
                targetCardId = targetCardId,
            )
        if (result is CoreResult.Success) {
            invalidator.invalidate(DomainChange.CARDS)
        }
        return when (result) {
            is CoreResult.Success -> CardMutationOutcome.Succeeded(result.value)
            is CoreResult.Failure -> CardMutationOutcome.Failed(result.error)
        }
    }

    fun deleteCard(cardId: String): CardDeleteOutcome {
        val result = cardManager.deleteCard(activeTrack = activeTrack(), cardId = cardId)
        if (result is CoreResult.Success) {
            invalidator.invalidate(DomainChange.CARDS)
        }
        return when (result) {
            is CoreResult.Success -> CardDeleteOutcome.Deleted(cardId)
            is CoreResult.Failure -> CardDeleteOutcome.Failed(result.error)
        }
    }

    fun addPhotoToCard(
        cardId: String,
        uri: String,
        setAsCover: Boolean = true,
    ): CardMutationOutcome {
        val result =
            cardManager.addPhotoToCard(
                activeTrack = activeTrack(),
                cardId = cardId,
                uri = uri,
                setAsCover = setAsCover,
            )
        if (result is CoreResult.Success) {
            invalidator.invalidate(DomainChange.CARDS)
        }
        return when (result) {
            is CoreResult.Success -> CardMutationOutcome.Succeeded(result.value)
            is CoreResult.Failure -> CardMutationOutcome.Failed(result.error)
        }
    }

    fun setCoverPhoto(
        cardId: String,
        photoId: String,
    ): CardMutationOutcome {
        val result =
            cardManager.setCoverPhoto(
                activeTrack = activeTrack(),
                cardId = cardId,
                photoId = photoId,
            )
        if (result is CoreResult.Success) {
            invalidator.invalidate(DomainChange.CARDS)
        }
        return when (result) {
            is CoreResult.Success -> CardMutationOutcome.Succeeded(result.value)
            is CoreResult.Failure -> CardMutationOutcome.Failed(result.error)
        }
    }

    fun removePhotoFromCard(
        cardId: String,
        photoId: String,
    ): CardMutationOutcome {
        val result =
            cardManager.removePhotoFromCard(
                activeTrack = activeTrack(),
                cardId = cardId,
                photoId = photoId,
            )
        if (result is CoreResult.Success) {
            invalidator.invalidate(DomainChange.CARDS)
        }
        return when (result) {
            is CoreResult.Success -> CardMutationOutcome.Succeeded(result.value)
            is CoreResult.Failure -> CardMutationOutcome.Failed(result.error)
        }
    }

    fun nextReviewPhoto(cardId: String): NextPhotoOutcome =
        when (val result = cardManager.nextReviewPhoto(activeTrack = activeTrack(), cardId = cardId)) {
            is CoreResult.Success -> NextPhotoOutcome.Resolved(result.value)
            is CoreResult.Failure -> NextPhotoOutcome.Failed(result.error)
        }

    // --- Trips & Topics ---

    fun trips(): List<Trip> = cardManager.trips(activeTrackId = activeTrack()?.id)

    fun activeTrip(): Trip? = _state.value.activeTrip

    fun createTrip(
        name: String,
        startDate: String,
        endDate: String? = null,
        activate: Boolean = true,
    ): TripMutationOutcome {
        val result =
            cardManager.createTrip(
                activeTrack = activeTrack(),
                name = name,
                startDate = startDate,
                endDate = endDate,
                activate = activate,
            )
        if (result is CoreResult.Success) {
            invalidator.invalidate(DomainChange.TRIPS)
        }
        return when (result) {
            is CoreResult.Success -> TripMutationOutcome.Succeeded(result.value)
            is CoreResult.Failure -> TripMutationOutcome.Failed(result.error)
        }
    }

    fun setTripActive(
        tripId: String,
        active: Boolean,
    ): TripMutationOutcome {
        val result =
            cardManager.setTripActive(
                activeTrack = activeTrack(),
                tripId = tripId,
                active = active,
            )
        if (result is CoreResult.Success) {
            invalidator.invalidate(DomainChange.TRIPS)
        }
        return when (result) {
            is CoreResult.Success -> TripMutationOutcome.Succeeded(result.value)
            is CoreResult.Failure -> TripMutationOutcome.Failed(result.error)
        }
    }

    fun deleteTrip(tripId: String): TripDeleteOutcome {
        val result = cardManager.deleteTrip(activeTrack = activeTrack(), tripId = tripId)
        if (result is CoreResult.Success) {
            invalidator.invalidate(DomainChange.TRIPS, DomainChange.CARDS)
        }
        return when (result) {
            is CoreResult.Success -> TripDeleteOutcome.Deleted(tripId)
            is CoreResult.Failure -> TripDeleteOutcome.Failed(result.error)
        }
    }

    fun topics(): List<Topic> = cardManager.topics()

    fun createTopic(name: String): TopicMutationOutcome =
        when (val result = cardManager.createTopic(name)) {
            is CoreResult.Success -> TopicMutationOutcome.Succeeded(result.value)
            is CoreResult.Failure -> TopicMutationOutcome.Failed(result.error)
        }

    // --- Queries ---

    fun card(cardId: String): Card? = cardManager.card(cardId = cardId, activeTrackId = activeTrack()?.id)

    fun collection(filter: CollectionFilter = CollectionFilter()): List<Card> =
        cardManager.collection(activeTrackId = activeTrack()?.id, filter = filter)

    fun savedCardCount(): Int = _state.value.savedCardCount

    fun dueReviewCards(): List<Card> = cardManager.dueReviewCards(activeTrackId = activeTrack()?.id)

    fun reviewEligibleCards(): List<Card> = cardManager.reviewEligibleCards(activeTrackId = activeTrack()?.id)

    fun minigameEligibleCards(): List<Card> = cardManager.minigameEligibleCards(activeTrackId = activeTrack()?.id)

    fun momentEligibleCards(publicOnly: Boolean = false): List<Card> =
        cardManager.momentEligibleCards(activeTrackId = activeTrack()?.id, publicOnly = publicOnly)

    fun reviewQueue(limit: Int? = null): List<Card> =
        reviewScheduler.reviewQueue(activeTrack = activeTrack(), limit = limit)

    // --- Review, Pronunciation, Progress & Minigames ---

    fun recordRecall(
        cardId: String,
        source: RecallSource,
        passed: Boolean,
    ): RecallMutationOutcome {
        val result =
            reviewScheduler.recordRecall(
                activeTrack = activeTrack(),
                cardId = cardId,
                source = source,
                passed = passed,
            )
        if (result is CoreResult.Success && passed) {
            invalidator.invalidate(DomainChange.CARDS, DomainChange.STREAK, DomainChange.XP)
        } else if (result is CoreResult.Success ||
            (result is CoreResult.Failure && result.error is CoreError.ClockRollbackDetected)
        ) {
            invalidator.invalidate(DomainChange.CARDS, DomainChange.STREAK)
        }
        return when (result) {
            is CoreResult.Success -> RecallMutationOutcome.Recorded(result.value)
            is CoreResult.Failure -> RecallMutationOutcome.Failed(result.error)
        }
    }

    fun recallsForCard(cardId: String): List<RecallRecord> =
        reviewScheduler.recallsForCard(activeTrackId = activeTrack()?.id, cardId = cardId)

    fun recordPronunciationAttempt(
        cardId: String,
        band: Band,
        assessment: PronunciationAssessment? = null,
        audioUri: String? = null,
    ): PronunciationRecordOutcome {
        val result =
            reviewScheduler.recordPronunciationAttempt(
                activeTrack = activeTrack(),
                cardId = cardId,
                band = band,
                assessment = assessment,
                audioUri = audioUri,
            )
        if (result is CoreResult.Success && result.value.recallOutcome != null) {
            invalidator.invalidate(DomainChange.CARDS, DomainChange.STREAK, DomainChange.XP)
        } else if (result is CoreResult.Failure && result.error is CoreError.ClockRollbackDetected) {
            invalidator.invalidate(DomainChange.CARDS, DomainChange.STREAK)
        }
        return when (result) {
            is CoreResult.Success -> PronunciationRecordOutcome.Recorded(result.value)
            is CoreResult.Failure -> PronunciationRecordOutcome.Failed(result.error)
        }
    }

    fun pronunciationHistoryForCard(cardId: String): List<PronunciationAttemptRecord> =
        reviewScheduler.pronunciationHistoryForCard(activeTrackId = activeTrack()?.id, cardId = cardId)

    fun pronunciationCapability(): PronunciationCapability = _state.value.pronunciationCapability

    fun evaluateWordCheck(
        cardId: String,
        spokenTranscript: String,
    ): WordCheckMutationOutcome {
        val track = activeTrack() ?: return WordCheckMutationOutcome.Failed(CoreError.NoActiveTrack)
        val card = card(cardId) ?: return WordCheckMutationOutcome.Failed(CoreError.CardNotFound(cardId))
        val outcome =
            WordCheckEvaluator.evaluate(
                expectedTerm = card.term,
                spokenTranscript = spokenTranscript,
                targetLanguage = track.targetLanguage,
            )
        if (outcome.matched && card.isEligibleForMinigame) {
            when (val recallResult = recordRecall(cardId = card.id, source = RecallSource.MINIGAME, passed = true)) {
                is RecallMutationOutcome.Failed -> return WordCheckMutationOutcome.Failed(recallResult.error)
                is RecallMutationOutcome.Recorded -> Unit
            }
        }
        return WordCheckMutationOutcome.Evaluated(outcome)
    }

    suspend fun evaluateCardPronunciation(
        cardId: String,
        audioUri: String,
        saveAudioForReplay: Boolean = false,
        processingMode: ProcessingMode = currentLearner().processingMode,
    ): PronunciationEvaluationOutcome {
        val track = activeTrack() ?: return PronunciationEvaluationOutcome.Failed(CoreError.NoActiveTrack)
        val card = card(cardId) ?: return PronunciationEvaluationOutcome.Failed(CoreError.CardNotFound(cardId))

        val capability =
            PronunciationCapabilityResolver.resolve(
                targetLanguage = track.targetLanguage,
                processingMode = processingMode,
                isOfflinePamPackInstalled = isPronunciationPamReady(),
            )
        when (capability) {
            PronunciationCapability.LISTEN_AND_REPEAT_ONLY ->
                return PronunciationEvaluationOutcome.Evaluated(
                    PronunciationFeedback.LanguageNotCalibrated(track.targetLanguage),
                )
            PronunciationCapability.WORD_CHECK_ONLY_OFFLINE ->
                return PronunciationEvaluationOutcome.Evaluated(
                    PronunciationFeedback.OfflinePamUnavailable(),
                )
            PronunciationCapability.CALIBRATED_PAM_CLOUD,
            PronunciationCapability.CALIBRATED_PAM_OFFLINE,
            -> Unit
        }

        val engineResult =
            askCoordinator.assessPronunciation(
                referenceTerm = card.term,
                audioUri = audioUri,
                trackId = track.id,
                processingMode = processingMode,
            )

        return when (engineResult) {
            is CoreResult.Failure -> {
                val err = engineResult.error
                if (err is CoreError.EngineRequestFailed) {
                    val failure = err.failure
                    if (failure is EngineFailure.InvalidRequest) {
                        when (failure.code) {
                            "WORD_MISMATCH" ->
                                return PronunciationEvaluationOutcome.Evaluated(
                                    PronunciationFeedback.WrongWordSpoken(card.term),
                                )
                            "AUDIO_QUALITY_LOW" ->
                                return PronunciationEvaluationOutcome.Evaluated(
                                    PronunciationFeedback.AudioQualityRejected(),
                                )
                            "OUT_OF_LEXICON" ->
                                return PronunciationEvaluationOutcome.Evaluated(
                                    PronunciationFeedback.OutOfLexicon(),
                                )
                            "LANGUAGE_NOT_CALIBRATED" ->
                                return PronunciationEvaluationOutcome.Evaluated(
                                    PronunciationFeedback.LanguageNotCalibrated(track.targetLanguage),
                                )
                        }
                    }
                }
                PronunciationEvaluationOutcome.Failed(err)
            }
            is CoreResult.Success -> {
                val assessment = engineResult.value
                val persistedAudio = if (saveAudioForReplay) audioUri else null
                when (
                    val attemptRes =
                        recordPronunciationAttempt(
                            cardId = card.id,
                            band = assessment.band,
                            assessment = assessment,
                            audioUri = persistedAudio,
                        )
                ) {
                    is PronunciationRecordOutcome.Failed ->
                        PronunciationEvaluationOutcome.Failed(attemptRes.error)
                    is PronunciationRecordOutcome.Recorded ->
                        PronunciationEvaluationOutcome.Evaluated(
                            PronunciationFeedback.BandEvaluated(
                                band = assessment.band,
                                bandLabelVi = PronunciationBandLabels.labelVi(assessment.band),
                                phonemesToPractice = PronunciationBandLabels.phonemesNeedingPractice(assessment),
                                assessment = assessment,
                                recallRecorded = attemptRes.outcome.recallOutcome != null,
                            ),
                        )
                }
            }
        }
    }

    fun dailyGoal(): DailyGoal = progressTracker.currentDailyGoal(currentLearner().dailyGoalMinutes)

    fun updateDailyGoal(goal: DailyGoal): DailyGoal =
        progressTracker.updateDailyGoal(
            goal = goal,
            currentDailyGoalMinutes = currentLearner().dailyGoalMinutes,
        )

    fun progressSnapshot(): ProgressSnapshot =
        progressTracker.snapshot(
            learner = currentLearner(),
            activeTrack = activeTrack(),
            trackCards = collection(),
            trackTrips = trips(),
            streak = currentStreak(),
            learningDays = learningDays(),
        )

    fun progressRetentionForWindow(windowDays: Int): WindowRetentionMetric =
        progressTracker.computeWindowRetention(
            activeTrack = activeTrack(),
            trackCards = collection(),
            learningDays = learningDays(),
            windowDays = windowDays,
        )

    fun minigamePreferences(): MinigamePreferences = minigameEngine.currentPreferences()

    fun updateMinigamePreferences(preferences: MinigamePreferences): MinigamePreferences =
        minigameEngine.updatePreferences(preferences)

    fun minigameDailyPoints(): Int = minigameEngine.dailyPointsEarned()

    fun minigameAvailability(
        osOfflineAsrAvailable: Boolean = true,
        remainingCloudAsks: Int? = null,
        includeObjectHunt: Boolean = true,
    ): List<MinigameAvailability> =
        minigameEngine.evaluateAvailability(
            eligibleCards = minigameEligibleCards(),
            targetLanguage = activeTrack()?.targetLanguage,
            processingMode = currentLearner().processingMode,
            osOfflineAsrAvailable = osOfflineAsrAvailable,
            remainingCloudAsks = remainingCloudAsks,
            includeObjectHunt = includeObjectHunt,
        )

    fun startMinigameRound(
        kind: MinigameKind,
        maxQuestions: Int = 5,
    ): MinigameRound? =
        if (kind == MinigameKind.ARCADE_BLITZ) {
            startArcadeBlitzRound(maxQuestions = maxQuestions.coerceAtLeast(12))
        } else {
            minigameEngine.startRound(
                kind = kind,
                eligibleCards = minigameEligibleCards(),
                maxQuestions = maxQuestions,
            )
        }

    fun startArcadeBlitzRound(maxQuestions: Int = 16): MinigameRound =
        minigameEngine.startArcadeBlitzRound(
            eligibleCards = minigameEligibleCards(),
            targetLanguage = activeTrack()?.targetLanguage ?: TargetLanguage.EN,
            maxQuestions = maxQuestions,
        )

    fun startDemoMinigameRound(
        kind: MinigameKind,
        maxQuestions: Int = 4,
    ): MinigameRound =
        minigameEngine.startDemoRound(
            kind = kind,
            targetLanguage = activeTrack()?.targetLanguage ?: TargetLanguage.EN,
            maxQuestions = maxQuestions,
        )

    fun submitMinigameAnswer(
        question: MinigameQuestion,
        correct: Boolean,
    ): MinigameAnswerOutcome {
        val outcome = minigameEngine.submitAnswer(question = question, correct = correct)
        if (question.isDemoRound && correct && outcome.pointsAwarded > 0) {
            awardLearnerXp(outcome.pointsAwarded)
        }
        return outcome
    }

    fun completeMinigameRound(
        gameTitleVi: String,
        totalQuestions: Int,
        correctCount: Int,
        elapsedSeconds: Int,
    ): LearningSessionSummary {
        val summary =
            LearningSessionSummary.fromMinigame(
                gameTitleVi = gameTitleVi,
                totalQuestions = totalQuestions,
                correctCount = correctCount,
                elapsedSeconds = elapsedSeconds,
                streakDays = currentStreak().currentCount,
            )
        if (totalQuestions > 0 && correctCount >= totalQuestions) {
            awardLearnerXp(XpProgress.XP_PERFECT_ROUND_BONUS)
        }
        return summary
    }

    fun completeReviewSession(
        reviewedCount: Int,
        passedCount: Int,
        elapsedSeconds: Int,
    ): LearningSessionSummary {
        val summary =
            LearningSessionSummary.fromReview(
                reviewedCount = reviewedCount,
                passedCount = passedCount,
                elapsedSeconds = elapsedSeconds,
                streakDays = currentStreak().currentCount,
            )
        if (reviewedCount > 0 && passedCount >= reviewedCount) {
            awardLearnerXp(XpProgress.XP_PERFECT_ROUND_BONUS)
        }
        return summary
    }

    private fun awardLearnerXp(delta: Int) {
        if (delta <= 0) return
        database.learnerProfileQueries.addLearnerXp(
            total_xp = delta.toLong(),
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )
        invalidator.invalidate(DomainChange.XP)
    }

    fun stepArcadeBlitz(
        state: ArcadeBlitzState,
        cardId: String,
        correct: Boolean,
    ): ArcadeBlitzStepResult = MinigameRules.stepArcadeBlitz(state = state, cardId = cardId, correct = correct)

    fun letterScramblePrefixHint(
        tiles: List<String>,
        targetTerm: String,
        selectedIndices: List<Int>,
    ): List<Int> =
        MinigameRules.letterScramblePrefixHint(
            tiles = tiles,
            targetTerm = targetTerm,
            selectedIndices = selectedIndices,
        )

    fun evaluateLetterScramble(
        tiles: List<String>,
        targetTerm: String,
        selectedIndices: List<Int>,
    ): LetterScrambleEvaluation =
        MinigameRules.evaluateLetterScramble(
            tiles = tiles,
            targetTerm = targetTerm,
            selectedIndices = selectedIndices,
        )

    fun recordArcadeBlitzScore(score: Int): ArcadeScoreOutcome {
        val track = activeTrack() ?: return ArcadeScoreOutcome.Failed(CoreError.NoActiveTrack)
        val clamped = score.coerceAtLeast(0)
        val best = maxOf(track.arcadeBestScore, clamped)
        if (best != track.arcadeBestScore) {
            database.tracksQueries.updateTrackArcadeBestScore(
                arcade_best_score = best.toLong(),
                updated_at_utc_ms = clock.utcMs,
                id = track.id,
                learner_id = learnerId,
            )
            invalidator.invalidate(DomainChange.TRACKS)
        }
        return ArcadeScoreOutcome.Recorded(best)
    }

    internal fun refresh(changes: Set<DomainChange>) {
        val current = _state.value
        val track = activeTrack()
        val trackId = track?.id
        val trackChanged =
            DomainChange.ACTIVE_TRACK in changes || trackId != current.activeTrackId
        val needSummaryQuery =
            trackChanged ||
                DomainChange.CARDS in changes ||
                DomainChange.TRACKS in changes
        val needTripQuery =
            trackChanged || DomainChange.TRIPS in changes

        val nextActiveTrip =
            if (needTripQuery) {
                cardManager.activeTrip(trackId)
            } else {
                current.activeTrip
            }

        val (savedCount, masteredCount, dueCount) =
            if (needSummaryQuery) {
                loadTrackCardSummary(track)
            } else {
                Triple(current.savedCardCount, current.masteredCardCount, current.dueReviewCount)
            }

        val nextCapability =
            PronunciationCapabilityResolver.resolve(
                targetLanguage = track?.targetLanguage,
                processingMode = currentLearner().processingMode,
                isOfflinePamPackInstalled = isPronunciationPamReady(),
            )

        val bumpRevision =
            DomainChange.CARDS in changes ||
                DomainChange.TRIPS in changes ||
                DomainChange.XP in changes ||
                trackChanged
        val nextRevision = if (bumpRevision) current.revision + 1L else current.revision

        val updated =
            CardsSlice(
                activeTrackId = trackId,
                activeTrip = nextActiveTrip,
                savedCardCount = savedCount,
                masteredCardCount = masteredCount,
                dueReviewCount = dueCount,
                pronunciationCapability = nextCapability,
                revision = nextRevision,
            )
        if (updated != current) {
            _state.value = updated
        }
    }

    private fun loadInitialSlice(): CardsSlice {
        val track = activeTrack()
        val trackId = track?.id
        val activeTrip = cardManager.activeTrip(trackId)
        val (savedCount, masteredCount, dueCount) = loadTrackCardSummary(track)
        val capability =
            PronunciationCapabilityResolver.resolve(
                targetLanguage = track?.targetLanguage,
                processingMode = currentLearner().processingMode,
                isOfflinePamPackInstalled = isPronunciationPamReady(),
            )
        return CardsSlice(
            activeTrackId = trackId,
            activeTrip = activeTrip,
            savedCardCount = savedCount,
            masteredCardCount = masteredCount,
            dueReviewCount = dueCount,
            pronunciationCapability = capability,
            revision = 0L,
        )
    }

    private fun loadTrackCardSummary(track: Track?): Triple<Int, Int, Int> {
        if (track == null) return Triple(0, 0, 0)
        val todayLocalDay = LocalDateCodec.localDateString(clock)
        val row =
            database.cardsQueries
                .selectTrackCardSummary(
                    trackId = track.id,
                    todayLocalDay = todayLocalDay,
                ).executeAsOne()
        val total = row.total_count.toInt()
        val mastered = row.mastered_count.toInt()
        val rawDue = row.due_raw_count.toInt()
        val reviewedToday = row.reviewed_today_count.toInt()
        val remainingCap = (track.dailyReviewCap - reviewedToday).coerceAtLeast(0)
        val due = minOf(rawDue, remainingCap)
        return Triple(total, mastered, due)
    }
}
