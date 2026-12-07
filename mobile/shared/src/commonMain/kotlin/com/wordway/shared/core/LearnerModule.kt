package com.wordway.shared.core

import com.wordway.shared.core.engine.AskEngineCoordinator
import com.wordway.shared.core.packs.DeviceAssessment
import com.wordway.shared.core.packs.DeviceCapabilities
import com.wordway.shared.core.packs.DeviceTierClassifier
import com.wordway.shared.core.packs.DeviceTierThresholds
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.OfflineBenchmarkMetrics
import com.wordway.shared.core.scenarios.CuratedScenarioCatalog
import com.wordway.shared.core.scenarios.OfflineAsrStrategy
import com.wordway.shared.core.streak.LearningDay
import com.wordway.shared.core.streak.StreakState
import com.wordway.shared.core.streak.StreakTracker
import com.wordway.shared.db.Consents
import com.wordway.shared.db.Learner_profile
import com.wordway.shared.db.Tracks
import com.wordway.shared.db.WordwayDatabase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

/**
 * Deep KMP domain module owning the Learner profile, Tracks, Consents, DeviceTier assessment,
 * and Streak state behind a single independently observable [StateFlow] slice.
 */
class LearnerModule internal constructor(
    private val database: WordwayDatabase,
    private val learnerId: String,
    initialLearner: Learner,
    private val clock: Clock,
    private val idGenerator: IdGenerator,
    private val streakTracker: StreakTracker,
    private val askCoordinator: AskEngineCoordinator,
    private val invalidator: SliceInvalidator,
    private val onActiveTrackSwitched: () -> Unit,
    private val onCloudConsentWithdrawn: () -> Unit,
) {
    private var latestDeviceAssessment: DeviceAssessment? = null

    private val _state: MutableStateFlow<LearnerSlice>
    val state: StateFlow<LearnerSlice>
        get() = _state.asStateFlow()

    init {
        val tracks = loadTracks()
        val activeTrack = initialLearner.activeTrackId?.let { activeId -> tracks.firstOrNull { it.id == activeId } }
        val activeConsents = loadActiveConsents()
        val streak = streakTracker.currentStreak()
        _state =
            MutableStateFlow(
                LearnerSlice(
                    learner = initialLearner,
                    tracks = tracks,
                    activeTrack = activeTrack,
                    activeConsents = activeConsents,
                    recommendedProcessingMode = initialLearner.recommendedProcessingMode,
                    deviceAssessment = latestDeviceAssessment,
                    streak = streak,
                ),
            )
    }

    fun current(): Learner = _state.value.learner

    fun tracks(): List<Track> = _state.value.tracks

    fun activeTrack(): Track? = _state.value.activeTrack

    fun createTrack(
        targetLanguage: TargetLanguage,
        level: Level,
        dailyReviewCap: Int = WordwayCore.DEFAULT_DAILY_REVIEW_CAP,
        activate: Boolean = true,
    ): TrackMutationOutcome {
        if (dailyReviewCap <= 0) {
            return TrackMutationOutcome.Failed(CoreError.InvalidDailyReviewCap(dailyReviewCap))
        }

        val nativeLanguage = _state.value.learner.nativeLanguage
        val existing =
            database.tracksQueries
                .selectTrackByLanguages(
                    learner_id = learnerId,
                    native_language = nativeLanguage.isoCode,
                    target_language = targetLanguage.isoCode,
                ).executeAsOneOrNull()
        if (existing != null) {
            return TrackMutationOutcome.Failed(CoreError.TrackAlreadyExists(targetLanguage))
        }

        val now = clock.utcMs
        val trackId = idGenerator.nextId()
        val shouldActivate = activate || _state.value.learner.activeTrackId == null

        database.transaction {
            database.tracksQueries.insertTrack(
                id = trackId,
                learner_id = learnerId,
                native_language = nativeLanguage.isoCode,
                target_language = targetLanguage.isoCode,
                level = level.name,
                daily_review_cap = dailyReviewCap.toLong(),
                created_at_utc_ms = now,
                updated_at_utc_ms = now,
            )
            if (shouldActivate) {
                database.learnerProfileQueries.updateActiveTrack(
                    active_track_id = trackId,
                    updated_at_utc_ms = now,
                    id = learnerId,
                )
            }
        }

        if (shouldActivate) {
            invalidator.invalidate(
                DomainChange.LEARNER_PROFILE,
                DomainChange.TRACKS,
                DomainChange.ACTIVE_TRACK,
            )
            onActiveTrackSwitched()
        } else {
            invalidator.invalidate(DomainChange.TRACKS)
        }
        val created = requireNotNull(_state.value.tracks.firstOrNull { it.id == trackId })
        return TrackMutationOutcome.Succeeded(created)
    }

    fun switchActiveTrack(trackId: String): TrackMutationOutcome {
        val existing =
            database.tracksQueries
                .selectTrackById(id = trackId, learner_id = learnerId)
                .executeAsOneOrNull()
                ?: return TrackMutationOutcome.Failed(CoreError.TrackNotFound(trackId))

        database.learnerProfileQueries.updateActiveTrack(
            active_track_id = existing.id,
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )

        invalidator.invalidate(DomainChange.LEARNER_PROFILE, DomainChange.ACTIVE_TRACK)
        onActiveTrackSwitched()
        return TrackMutationOutcome.Succeeded(requireNotNull(_state.value.activeTrack))
    }

    fun updateTrackLevel(
        trackId: String,
        level: Level,
    ): TrackMutationOutcome {
        database.tracksQueries
            .selectTrackById(id = trackId, learner_id = learnerId)
            .executeAsOneOrNull()
            ?: return TrackMutationOutcome.Failed(CoreError.TrackNotFound(trackId))

        database.tracksQueries.updateTrackLevel(
            level = level.name,
            updated_at_utc_ms = clock.utcMs,
            id = trackId,
            learner_id = learnerId,
        )

        invalidator.invalidate(DomainChange.TRACKS)
        val updated = requireNotNull(_state.value.tracks.firstOrNull { it.id == trackId })
        return TrackMutationOutcome.Succeeded(updated)
    }

    fun updateTrackDailyReviewCap(
        trackId: String,
        dailyReviewCap: Int,
    ): TrackMutationOutcome {
        if (dailyReviewCap <= 0) {
            return TrackMutationOutcome.Failed(CoreError.InvalidDailyReviewCap(dailyReviewCap))
        }
        database.tracksQueries
            .selectTrackById(id = trackId, learner_id = learnerId)
            .executeAsOneOrNull()
            ?: return TrackMutationOutcome.Failed(CoreError.TrackNotFound(trackId))

        database.tracksQueries.updateTrackDailyReviewCap(
            daily_review_cap = dailyReviewCap.toLong(),
            updated_at_utc_ms = clock.utcMs,
            id = trackId,
            learner_id = learnerId,
        )

        invalidator.invalidate(DomainChange.TRACKS, DomainChange.CARDS)
        val updated = requireNotNull(_state.value.tracks.firstOrNull { it.id == trackId })
        return TrackMutationOutcome.Succeeded(updated)
    }

    fun setProcessingMode(mode: ProcessingMode): LearnerMutationOutcome {
        if (mode == ProcessingMode.CLOUD && !hasActiveConsent(ConsentType.CLOUD_PROCESSING)) {
            return LearnerMutationOutcome.Failed(CoreError.CloudConsentRequired)
        }

        database.learnerProfileQueries.updateProcessingMode(
            processing_mode = mode.name,
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )
        invalidator.invalidate(DomainChange.LEARNER_PROFILE)
        return LearnerMutationOutcome.Succeeded(_state.value.learner)
    }

    fun setAutoSave(enabled: Boolean): Learner =
        persistSettings(
            autoSave = enabled,
            batterySaver = _state.value.learner.batterySaver,
            handsFree = _state.value.learner.handsFree,
        )

    fun setBatterySaver(enabled: Boolean): Learner =
        persistSettings(
            autoSave = _state.value.learner.autoSave,
            batterySaver = enabled,
            handsFree = _state.value.learner.handsFree,
        )

    fun setHandsFree(enabled: Boolean): Learner =
        persistSettings(
            autoSave = _state.value.learner.autoSave,
            batterySaver = _state.value.learner.batterySaver,
            handsFree = enabled,
        )

    fun setPersona(persona: Persona): Learner {
        database.learnerProfileQueries.updatePersona(
            persona = persona.name,
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )
        invalidator.invalidate(DomainChange.LEARNER_PROFILE)
        return _state.value.learner
    }

    fun recordDeviceTier(
        tier: DeviceTier,
        offlineBenchmarkPassed: Boolean? = null,
    ): Learner {
        database.learnerProfileQueries.updateDeviceTier(
            device_tier = tier.name,
            offline_benchmark_passed = offlineBenchmarkPassed?.let { if (it) 1L else 0L },
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )
        invalidator.invalidate(DomainChange.LEARNER_PROFILE)
        return _state.value.learner
    }

    fun assessDevice(
        capabilities: DeviceCapabilities,
        thresholds: DeviceTierThresholds = DeviceTierThresholds.DEFAULT,
    ): DeviceAssessment {
        val assessment = DeviceTierClassifier.assess(capabilities = capabilities, thresholds = thresholds)
        latestDeviceAssessment = assessment
        recordDeviceTier(
            tier = assessment.tier,
            offlineBenchmarkPassed = assessment.offlineBenchmarkPassed,
        )
        return assessment
    }

    fun recordOfflineBenchmark(metrics: OfflineBenchmarkMetrics): Learner {
        val passed = metrics.passedLatencyThreshold()
        val encoded = benchmarkJson.encodeToString(OfflineBenchmarkMetrics.serializer(), metrics)
        database.learnerProfileQueries.updateLastBenchmark(
            offline_benchmark_passed = if (passed) 1L else 0L,
            last_benchmark_json = encoded,
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )
        invalidator.invalidate(DomainChange.LEARNER_PROFILE)
        return _state.value.learner
    }

    fun hasActiveConsent(type: ConsentType): Boolean = type in _state.value.activeConsents

    fun consentHistory(type: ConsentType? = null): List<ConsentRecord> =
        if (type == null) {
            database.consentsQueries
                .selectConsentsByLearner(learnerId)
                .executeAsList()
                .map { it.toDomain() }
        } else {
            database.consentsQueries
                .selectConsentsByLearnerAndType(learner_id = learnerId, consent_type = type.name)
                .executeAsList()
                .map { it.toDomain() }
        }

    fun recordConsent(
        type: ConsentType,
        decision: ConsentDecision,
        policyVersion: String = WordwayCore.DEFAULT_CONSENT_POLICY_VERSION,
    ): ConsentRecord =
        recordConsentInternal(
            type = type,
            decision = decision,
            policyVersion = policyVersion,
        ).first

    suspend fun withdrawCloudConsent(
        policyVersion: String = WordwayCore.DEFAULT_CONSENT_POLICY_VERSION,
    ): ConsentRecord {
        val (record, cancelledHandles) =
            recordConsentInternal(
                type = ConsentType.CLOUD_PROCESSING,
                decision = ConsentDecision.WITHDRAWN,
                policyVersion = policyVersion,
            )
        askCoordinator.awaitEngineCancellations(cancelledHandles)
        return record
    }

    fun streak(): StreakState = streakTracker.currentStreak()

    fun learningDays(): List<LearningDay> = streakTracker.learningDays()

    fun offlineAsrStrategyFor(targetLanguage: TargetLanguage): OfflineAsrStrategy =
        CuratedScenarioCatalog.offlineAsrStrategy(targetLanguage)

    internal fun createTrackInternal(
        targetLanguage: TargetLanguage,
        level: Level,
        activate: Boolean,
    ): CoreResult<Track> =
        when (val outcome = createTrack(targetLanguage = targetLanguage, level = level, activate = activate)) {
            is TrackMutationOutcome.Succeeded -> CoreResult.Success(outcome.track)
            is TrackMutationOutcome.Failed -> CoreResult.Failure(outcome.error)
        }

    internal fun refresh(changes: Set<DomainChange>) {
        val current = _state.value
        val nextLearner =
            if (DomainChange.LEARNER_PROFILE in changes) {
                loadLearnerProfile()
            } else {
                current.learner
            }
        val nextTracks =
            if (DomainChange.TRACKS in changes) {
                loadTracks()
            } else {
                current.tracks
            }
        val nextActiveTrack =
            if (DomainChange.LEARNER_PROFILE in changes ||
                DomainChange.TRACKS in changes ||
                DomainChange.ACTIVE_TRACK in changes
            ) {
                nextLearner.activeTrackId?.let { activeId -> nextTracks.firstOrNull { it.id == activeId } }
            } else {
                current.activeTrack
            }
        val nextConsents =
            if (DomainChange.CONSENTS in changes) {
                loadActiveConsents()
            } else {
                current.activeConsents
            }
        val nextStreak =
            if (DomainChange.STREAK in changes) {
                streakTracker.currentStreak()
            } else {
                current.streak
            }

        val updated =
            LearnerSlice(
                learner = nextLearner,
                tracks = nextTracks,
                activeTrack = nextActiveTrack,
                activeConsents = nextConsents,
                recommendedProcessingMode = nextLearner.recommendedProcessingMode,
                deviceAssessment = latestDeviceAssessment,
                streak = nextStreak,
            )
        if (updated != current) {
            _state.value = updated
        }
    }

    private fun persistSettings(
        autoSave: Boolean,
        batterySaver: Boolean,
        handsFree: Boolean,
    ): Learner {
        database.learnerProfileQueries.updateSettings(
            auto_save_enabled = if (autoSave) 1L else 0L,
            battery_saver_enabled = if (batterySaver) 1L else 0L,
            hands_free_enabled = if (handsFree) 1L else 0L,
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )
        invalidator.invalidate(DomainChange.LEARNER_PROFILE)
        return _state.value.learner
    }

    private fun recordConsentInternal(
        type: ConsentType,
        decision: ConsentDecision,
        policyVersion: String,
    ): Pair<ConsentRecord, List<AskEngineCoordinator.InFlightRequestHandle>> {
        val normalizedPolicyVersion = policyVersion.trim()
        require(normalizedPolicyVersion.isNotEmpty()) { "policyVersion must not be blank" }

        val now = clock.utcMs
        val tzOffset = clock.tzOffsetMinutes
        val recordId = idGenerator.nextId()
        val isCloudWithdrawal =
            type == ConsentType.CLOUD_PROCESSING && decision == ConsentDecision.WITHDRAWN

        var modeDowngraded = false
        database.transaction {
            database.consentsQueries.insertConsent(
                id = recordId,
                learner_id = learnerId,
                consent_type = type.name,
                decision = decision.name,
                policy_version = normalizedPolicyVersion,
                recorded_at_utc_ms = now,
                recorded_tz_offset_minutes = tzOffset.toLong(),
            )
            if (isCloudWithdrawal) {
                if (_state.value.learner.processingMode == ProcessingMode.CLOUD) {
                    modeDowngraded = true
                    database.learnerProfileQueries.updateProcessingMode(
                        processing_mode = ProcessingMode.OFFLINE.name,
                        updated_at_utc_ms = now,
                        id = learnerId,
                    )
                }
                askCoordinator.markInFlightCloudAsksCancelledInDb(now)
            }
        }

        val cancelledHandles =
            if (isCloudWithdrawal) {
                onCloudConsentWithdrawn()
                askCoordinator.cancelInFlightCloudHandlesSync()
            } else {
                emptyList()
            }

        if (isCloudWithdrawal) {
            if (modeDowngraded) {
                invalidator.invalidate(
                    DomainChange.CONSENTS,
                    DomainChange.LEARNER_PROFILE,
                    DomainChange.QUEUED_ASKS,
                )
            } else {
                invalidator.invalidate(DomainChange.CONSENTS, DomainChange.QUEUED_ASKS)
            }
        } else {
            invalidator.invalidate(DomainChange.CONSENTS)
        }

        val record =
            ConsentRecord(
                id = recordId,
                type = type,
                decision = decision,
                policyVersion = normalizedPolicyVersion,
                recordedAtUtcMs = now,
                recordedTzOffsetMinutes = tzOffset,
            )
        return record to cancelledHandles
    }

    private fun loadLearnerProfile(): Learner =
        requireNotNull(
            database.learnerProfileQueries.selectLearnerProfile().executeAsOneOrNull(),
        ) { "Learner profile missing after initialization" }.toDomain()

    private fun loadTracks(): List<Track> =
        database.tracksQueries
            .selectTracksByLearner(learnerId)
            .executeAsList()
            .map { it.toDomain() }

    private fun loadActiveConsents(): Set<ConsentType> =
        database.consentsQueries
            .selectLatestConsentsByLearner(learnerId, learnerId)
            .executeAsList()
            .filter { it.decision == ConsentDecision.GRANTED.name }
            .map { ConsentType.valueOf(it.consent_type) }
            .toSet()

    companion object {
        internal val benchmarkJson =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
    }
}

internal fun Learner_profile.toDomain(): Learner =
    Learner(
        id = id,
        nativeLanguage = LanguageCode.fromIsoCode(native_language),
        activeTrackId = active_track_id,
        processingMode = ProcessingMode.valueOf(processing_mode),
        deviceTier = device_tier?.let { DeviceTier.valueOf(it) },
        offlineBenchmarkPassed = offline_benchmark_passed?.let { it != 0L },
        autoSave = auto_save_enabled != 0L,
        batterySaver = battery_saver_enabled != 0L,
        handsFree = hands_free_enabled != 0L,
        persona = runCatching { Persona.valueOf(persona) }.getOrDefault(Persona.BUDDY),
        activeCorePackId = active_core_pack_id.ifBlank { ModelPackCatalog.CORE_OFFLINE_PACK_ID },
        lastBenchmark =
            last_benchmark_json
                ?.takeIf { it.isNotBlank() }
                ?.let { raw ->
                    runCatching {
                        LearnerModule.benchmarkJson.decodeFromString(OfflineBenchmarkMetrics.serializer(), raw)
                    }.getOrNull()
                },
        createdAtUtcMs = created_at_utc_ms,
        updatedAtUtcMs = updated_at_utc_ms,
    )

internal fun Tracks.toDomain(): Track =
    Track(
        id = id,
        learnerId = learner_id,
        nativeLanguage = LanguageCode.fromIsoCode(native_language),
        targetLanguage = TargetLanguage.fromIsoCode(target_language),
        level = Level.valueOf(level),
        dailyReviewCap = daily_review_cap.toInt(),
        arcadeBestScore = arcade_best_score.toInt().coerceAtLeast(0),
        createdAtUtcMs = created_at_utc_ms,
        updatedAtUtcMs = updated_at_utc_ms,
    )

private fun Consents.toDomain(): ConsentRecord =
    ConsentRecord(
        id = id,
        type = ConsentType.valueOf(consent_type),
        decision = ConsentDecision.valueOf(decision),
        policyVersion = policy_version,
        recordedAtUtcMs = recorded_at_utc_ms,
        recordedTzOffsetMinutes = recorded_tz_offset_minutes.toInt(),
    )
