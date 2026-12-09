package com.wordway.shared.core

import com.wordway.shared.core.ask.SessionLock
import com.wordway.shared.core.packs.BenchmarkTriggerOutcome
import com.wordway.shared.core.packs.BenchmarkUiState
import com.wordway.shared.core.packs.DeviceCapabilities
import com.wordway.shared.core.packs.ModelPackArchiveFormat
import com.wordway.shared.core.packs.ModelPackBenchmarkPort
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackEntry
import com.wordway.shared.core.packs.ModelPackHttpProtocol
import com.wordway.shared.core.packs.ModelPackItemUi
import com.wordway.shared.core.packs.ModelPackManager
import com.wordway.shared.core.packs.ModelPackRole
import com.wordway.shared.core.packs.ModelPackStoragePort
import com.wordway.shared.core.packs.ModelPackTransferPort
import com.wordway.shared.core.packs.ModelPacksUiState
import com.wordway.shared.core.packs.NetworkPolicy
import com.wordway.shared.core.packs.NoOpModelPackStoragePort
import com.wordway.shared.core.packs.NoOpModelPackTransferPort
import com.wordway.shared.core.packs.OfflineBenchmarkMetrics
import com.wordway.shared.core.packs.OfflineSetupBannerState
import com.wordway.shared.core.packs.PackDownloadOutcome
import com.wordway.shared.core.packs.PackPauseOutcome
import com.wordway.shared.core.packs.PackPrompt
import com.wordway.shared.core.packs.PackPromptChoice
import com.wordway.shared.core.packs.PackRemoveOutcome
import com.wordway.shared.core.packs.PackStage
import com.wordway.shared.core.packs.PartFileWriter
import com.wordway.shared.core.packs.SingleHopOutcome
import com.wordway.shared.core.packs.SingleHopRequest
import com.wordway.shared.core.packs.TransferCancellationToken
import com.wordway.shared.core.packs.downloadPercent
import com.wordway.shared.core.packs.downloadProgressFraction
import com.wordway.shared.core.speech.OnnxSpeechPackManifest
import com.wordway.shared.db.Model_packs
import com.wordway.shared.db.WordwayDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

/**
 * Deep KMP domain module owning ModelPack catalog, resumable HTTP Range transfers (`200`/`206`/`416`,
 * 8-hop RFC 3986 redirects), SHA-256 verification, atomic commits, crash-window startup disk
 * reconciliation, two-cadence persistence (350ms in-memory EMA ticks vs >=2 MB SQLite checkpoints),
 * and automatic post-install `DeviceTier` benchmark calibration per ADR-0008.
 */
class ModelPacksModule internal constructor(
    private val database: WordwayDatabase,
    private val learnerId: String,
    private val clock: Clock,
    private val modelPackManager: ModelPackManager,
    private val currentLearner: () -> Learner,
    private val invalidator: SliceInvalidator,
    private val transferPort: ModelPackTransferPort = NoOpModelPackTransferPort,
    private val storagePort: ModelPackStoragePort = NoOpModelPackStoragePort,
    private val benchmarkPort: ModelPackBenchmarkPort? = null,
    val mirrorBaseUrl: String = "",
    private val catalogDescriptors: List<ModelPackDescriptor> = ModelPackCatalog.entries,
    private val onDeviceCalibrated: (OfflineBenchmarkMetrics, DeviceCapabilities?) -> Unit = { _, _ -> },
    private val onOfflineCoreInstalled: (packId: String, installedFilePath: String) -> Unit = { _, _ -> },
    private val monotonicTimeMs: () -> Long = defaultMonotonicTimeProvider(),
    private val progressEmitIntervalMs: Long = DEFAULT_PROGRESS_EMIT_INTERVAL_MS,
    private val checkpointIntervalBytes: Long = DEFAULT_CHECKPOINT_INTERVAL_BYTES,
    parentScope: CoroutineScope? = null,
) : AutoCloseable {
    private data class LiveTransferTelemetry(
        val downloadedBytes: Long = 0L,
        val totalBytes: Long = 0L,
        val speedBytesPerSec: Long = 0L,
        val etaSeconds: Long? = null,
        val isVerifying: Boolean = false,
        val statusDetailVi: String? = null,
        val errorMessageVi: String? = null,
    )

    private data class ActiveTransfer(
        val token: Long,
        val job: Job,
        val cancellation: TransferCancellationToken,
    )

    private sealed interface HopStepOutcome {
        data class StreamCompleted(
            val downloadedBytes: Long,
            val totalBytes: Long,
        ) : HopStepOutcome

        data object RetryFromZeroOn416 : HopStepOutcome

        data class AlreadyCompleteOnDisk(
            val totalBytes: Long,
        ) : HopStepOutcome

        data class Failed(
            val reasonVi: String,
        ) : HopStepOutcome

        data object Stopped : HopStepOutcome
    }

    // Lock ordering invariant: dbLock -> stateLock (stateLock is strictly a leaf lock;
    // never invokes SQLite, storagePort, or transferPort).
    private val dbLock = SessionLock()
    private val stateLock = SessionLock()

    private val ownsScope: Boolean = parentScope == null
    private val moduleScope: CoroutineScope =
        parentScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var shuttingDown: Boolean = false
    private var nextTransferToken: Long = 0L
    private val activeTransfers = mutableMapOf<String, ActiveTransfer>()
    private val pausedPacks = mutableSetOf<String>()
    private val removedPacks = mutableSetOf<String>()
    private val liveTelemetryByPackId = mutableMapOf<String, LiveTransferTelemetry>()
    private var allowCellularDownload: Boolean = false
    private var activePrompt: PackPrompt? = null
    private var benchmarkUiState: BenchmarkUiState = BenchmarkUiState.Idle
    private var activeBenchmarkJob: Job? = null
    private var activeBenchmarkCancellation: TransferCancellationToken? = null
    private var cachedPersistedPacks: List<ModelPack>

    private val _state: MutableStateFlow<ModelPacksUiState>
    val state: StateFlow<ModelPacksUiState>
        get() = _state.asStateFlow()

    init {
        val persisted = loadPersistedModelPacks()
        cachedPersistedPacks = persisted
        _state = MutableStateFlow(buildUiState(persisted, currentLearner().activeCorePackId))
    }

    // -----------------------------------------------------------------------
    // Read Queries
    // -----------------------------------------------------------------------

    fun packs(): List<ModelPack> = _state.value.packs

    fun catalog(): List<ModelPackEntry> = _state.value.catalog

    fun isOfflineCoreReady(): Boolean = _state.value.isOfflineCoreReady

    fun isTargetLanguagePackReady(targetLanguage: TargetLanguage): Boolean {
        if (targetLanguage == TargetLanguage.EN && isOfflineCoreReady()) {
            return true
        }
        return _state.value.packs.any {
            it.tier == ModelPackTier.TARGET_LANGUAGE &&
                it.targetLanguage == targetLanguage &&
                it.status == ModelPackStatus.INSTALLED
        }
    }

    fun isPronunciationPamReady(): Boolean =
        _state.value.packs.any {
            it.tier == ModelPackTier.PRONUNCIATION_PAM && it.status == ModelPackStatus.INSTALLED
        }

    fun activeCoreDescriptor(): ModelPackDescriptor? = _state.value.activeCorePackDescriptor

    fun installedFilePath(packId: String): String? {
        val descriptor = descriptorFor(packId) ?: return null
        val isInstalledInDb =
            _state.value.packs.any { it.id == descriptor.id && it.status == ModelPackStatus.INSTALLED }
        if (!isInstalledInDb) return null
        return storagePort.installedFilePath(descriptor)
    }

    fun installedDirectoryPath(packId: String): String? {
        val descriptor = descriptorFor(packId) ?: return null
        val isInstalledInDb =
            _state.value.packs.any { it.id == descriptor.id && it.status == ModelPackStatus.INSTALLED }
        if (!isInstalledInDb) return null
        return storagePort.installedDirectoryPath(descriptor)
    }

    fun activeInstalledCoreFilePath(): String? = activeCoreDescriptor()?.id?.let(::installedFilePath)

    fun onboardingSpeechPackIds(targetLanguage: TargetLanguage): List<String> =
        ModelPackCatalog.onboardingSpeechPackIds(targetLanguage)

    fun optionalOnboardingAsrPackId(targetLanguage: TargetLanguage): String? =
        ModelPackCatalog.optionalOnboardingAsrPackId(targetLanguage)

    private fun descriptorFor(packId: String): ModelPackDescriptor? = catalogDescriptors.firstOrNull { it.id == packId }

    // -----------------------------------------------------------------------
    // High-Level Learner-Intent API (ADR-0008)
    // -----------------------------------------------------------------------

    fun setAllowCellularDownload(allowed: Boolean) {
        stateLock.withLock {
            allowCellularDownload = allowed
            if (allowed && activePrompt is PackPrompt.WifiRequired) {
                activePrompt = null
            }
        }
        emitUiStateInMemory()
    }

    fun resolvePrompt(choice: PackPromptChoice): PackDownloadOutcome? {
        val prompt =
            stateLock.withLock {
                val current = activePrompt
                activePrompt = null
                if (choice == PackPromptChoice.ALLOW_CELLULAR_AND_RETRY && current is PackPrompt.WifiRequired) {
                    allowCellularDownload = true
                }
                current
            }
        emitUiStateInMemory()
        if (choice == PackPromptChoice.ALLOW_CELLULAR_AND_RETRY && prompt is PackPrompt.WifiRequired) {
            return downloadPack(packId = prompt.packId, allowCellularOverride = true)
        }
        return null
    }

    fun downloadPack(
        packId: String,
        allowCellularOverride: Boolean? = null,
    ): PackDownloadOutcome {
        val descriptor =
            descriptorFor(packId)
                ?: return PackDownloadOutcome.Failed(CoreError.ModelPackNotFound(packId))

        val alreadyActive =
            stateLock.withLock {
                val existing = activeTransfers[packId]
                existing != null &&
                    existing.job.isActive &&
                    packId !in pausedPacks &&
                    packId !in removedPacks
            }
        if (alreadyActive) {
            return PackDownloadOutcome.AlreadyDownloading(packId)
        }

        val targetValidationError = validateDownloadTarget(descriptor)
        if (targetValidationError != null) {
            val error = CoreError.InvalidModelPack(targetValidationError)
            val diskPartBytes = currentPartialBytes(descriptor)
            dbLock.withLock {
                modelPackManager.failModelPackDownload(packId, targetValidationError)
                stateLock.withLock {
                    if (activeTransfers[packId]?.job?.isActive != true) {
                        liveTelemetryByPackId[packId] =
                            LiveTransferTelemetry(
                                downloadedBytes = diskPartBytes,
                                totalBytes = descriptor.sizeBytes,
                                errorMessageVi = targetValidationError,
                            )
                    }
                }
            }
            emitUiStateInMemory()
            return PackDownloadOutcome.Failed(error, targetValidationError)
        }
        val resolvedUrl = requireNotNull(descriptor.resolveDownloadUrl(mirrorBaseUrl))

        val effectiveAllowCellular =
            allowCellularOverride ?: stateLock.withLock { allowCellularDownload }
        val onWifi = transferPort.isOnWifi()
        val freeBytes = storagePort.freeStorageBytes()
        val existingOnDiskPath =
            if (descriptor.isDirectoryPack) {
                storagePort.installedDirectoryPath(descriptor)
            } else {
                storagePort.installedFilePath(descriptor)
            }
        val existingPack = _state.value.packs.firstOrNull { it.id == packId }
        if (existingPack?.status == ModelPackStatus.INSTALLED && existingOnDiskPath != null) {
            stateLock.withLock {
                liveTelemetryByPackId.remove(packId)
                if (activePrompt?.packIdOrNull() == packId) activePrompt = null
            }
            emitUiStateInMemory()
            return PackDownloadOutcome.AlreadyInstalled(packId)
        }

        val diskPartSize = currentPartialBytes(descriptor)
        val expectedResumeBytes =
            if (diskPartSize > 0L) {
                diskPartSize
            } else if (existingPack != null &&
                existingPack.version == descriptor.version &&
                existingPack.checksumSha256.equals(descriptor.checksumSha256, ignoreCase = true)
            ) {
                existingPack.downloadedBytes.coerceIn(0L, descriptor.sizeBytes)
            } else {
                0L
            }
        val remainingBytes = (descriptor.sizeBytes - expectedResumeBytes).coerceAtLeast(0L)
        val requiredFreeBytes = descriptor.requiredFreeBytesForResume(expectedResumeBytes)

        // Non-destructive guard prompts (do NOT flip persisted status to FAILED)
        if (!onWifi && !effectiveAllowCellular) {
            val prompt =
                PackPrompt.WifiRequired(
                    packId = packId,
                    displayName = descriptor.displayName,
                    remainingBytes = remainingBytes,
                    messageVi = CoreErrorFormatter.formatVi(CoreError.WifiRequiredForModelPack(packId)),
                )
            stateLock.withLock { activePrompt = prompt }
            emitUiStateInMemory()
            return PackDownloadOutcome.PromptRequired(prompt)
        }

        if (freeBytes < requiredFreeBytes) {
            val storageError =
                CoreError.InsufficientStorageForModelPack(
                    packId = packId,
                    requiredBytes = requiredFreeBytes,
                    availableBytes = freeBytes,
                )
            val prompt =
                PackPrompt.InsufficientStorage(
                    packId = packId,
                    displayName = descriptor.displayName,
                    requiredBytes = requiredFreeBytes,
                    availableBytes = freeBytes,
                    messageVi = CoreErrorFormatter.formatVi(storageError),
                )
            stateLock.withLock { activePrompt = prompt }
            emitUiStateInMemory()
            return PackDownloadOutcome.PromptRequired(prompt)
        }

        val networkPolicy =
            NetworkPolicy(
                isOnWifi = onWifi,
                allowCellularDownload = effectiveAllowCellular,
            )
        val startResult =
            dbLock.withLock {
                modelPackManager.startDownload(
                    packId = packId,
                    freeStorageBytes = freeBytes,
                    networkPolicy = networkPolicy,
                    diskResumeBytes = expectedResumeBytes,
                )
            }
        when (startResult) {
            is CoreResult.Failure -> {
                val msg = CoreErrorFormatter.formatVi(startResult.error)
                return PackDownloadOutcome.Failed(startResult.error, msg)
            }
            is CoreResult.Success -> {
                if (startResult.value.status == ModelPackStatus.INSTALLED && existingOnDiskPath != null) {
                    stateLock.withLock { liveTelemetryByPackId.remove(packId) }
                    emitUiStateInMemory()
                    return PackDownloadOutcome.AlreadyInstalled(packId)
                }
            }
        }

        val launchPlan: Triple<PackDownloadOutcome?, ActiveTransfer?, ActiveTransfer?> =
            stateLock.withLock {
                if (shuttingDown) {
                    Triple(
                        PackDownloadOutcome.Failed(
                            CoreError.InvalidModelPack("ModelPacksModule đã đóng"),
                            "Trình tải gói AI đã tạm đóng.",
                        ),
                        null,
                        null,
                    )
                } else {
                    val existing = activeTransfers[packId]
                    if (existing != null &&
                        existing.job.isActive &&
                        packId !in pausedPacks &&
                        packId !in removedPacks
                    ) {
                        Triple(PackDownloadOutcome.AlreadyDownloading(packId), null, null)
                    } else {
                        pausedPacks.remove(packId)
                        removedPacks.remove(packId)
                        if (activePrompt?.packIdOrNull() == packId) {
                            activePrompt = null
                        }
                        val myToken = ++nextTransferToken
                        val cancelToken = TransferCancellationToken()
                        liveTelemetryByPackId[packId] =
                            LiveTransferTelemetry(
                                downloadedBytes = diskPartSize,
                                totalBytes = descriptor.sizeBytes,
                            )
                        val previousJobToDrain = existing?.job
                        val job =
                            moduleScope.launch(start = CoroutineStart.LAZY) {
                                runTransferWithPriorDrain(
                                    descriptor = descriptor,
                                    initialUrl = resolvedUrl,
                                    transferToken = myToken,
                                    cancellation = cancelToken,
                                    priorJob = previousJobToDrain,
                                )
                            }
                        val created = ActiveTransfer(token = myToken, job = job, cancellation = cancelToken)
                        activeTransfers[packId] = created
                        Triple(null, existing, created)
                    }
                }
            }
        val immediateOutcome = launchPlan.first
        if (immediateOutcome != null) {
            return immediateOutcome
        }
        val priorTransfer = launchPlan.second
        val newTransfer = requireNotNull(launchPlan.third)

        priorTransfer?.cancellation?.cancel()
        priorTransfer?.job?.cancel()
        emitUiStateInMemory()

        newTransfer.job.invokeOnCompletion {
            stateLock.withLock {
                if (activeTransfers[packId]?.token == newTransfer.token) {
                    activeTransfers.remove(packId)
                }
            }
        }
        newTransfer.job.start()
        return PackDownloadOutcome.Started(packId = packId, resumeOffsetBytes = diskPartSize)
    }

    fun pauseDownload(packId: String): PackPauseOutcome {
        val descriptor =
            descriptorFor(packId)
                ?: return PackPauseOutcome.Failed(CoreError.ModelPackNotFound(packId))

        val transferToCancel =
            stateLock.withLock {
                pausedPacks.add(packId)
                activeTransfers[packId]
            }
        transferToCancel?.cancellation?.cancel()
        transferToCancel?.job?.cancel()

        val diskBytes = currentPartialBytes(descriptor)
        val dbResult =
            dbLock.withLock {
                val stillPaused =
                    stateLock.withLock {
                        packId in pausedPacks && packId !in removedPacks && !shuttingDown
                    }
                if (!stillPaused) {
                    null
                } else {
                    if (diskBytes > 0L) {
                        modelPackManager.updateDownloadProgress(packId, diskBytes)
                    }
                    modelPackManager.pauseDownload(packId)
                }
            } ?: return PackPauseOutcome.NotDownloading(packId)
        return when (dbResult) {
            is CoreResult.Success -> {
                val bytes = dbResult.value.downloadedBytes
                stateLock.withLock {
                    if (packId in pausedPacks && packId !in removedPacks) {
                        liveTelemetryByPackId[packId] =
                            LiveTransferTelemetry(
                                downloadedBytes = bytes,
                                totalBytes = descriptor.sizeBytes,
                            )
                    }
                }
                emitUiStateInMemory()
                PackPauseOutcome.Paused(packId = packId, downloadedBytes = bytes)
            }
            is CoreResult.Failure -> {
                if (dbResult.error is CoreError.ModelPackNotFound) {
                    PackPauseOutcome.NotDownloading(packId)
                } else {
                    PackPauseOutcome.Failed(dbResult.error)
                }
            }
        }
    }

    fun removePack(packId: String): PackRemoveOutcome {
        val descriptor = descriptorFor(packId)
        val persistedExists = _state.value.packs.any { it.id == packId }
        if (descriptor == null && !persistedExists) {
            return PackRemoveOutcome.Failed(CoreError.ModelPackNotFound(packId))
        }
        val transferToCancel =
            stateLock.withLock {
                removedPacks.add(packId)
                pausedPacks.remove(packId)
                liveTelemetryByPackId.remove(packId)
                if (activePrompt?.packIdOrNull() == packId) {
                    activePrompt = null
                }
                activeTransfers.remove(packId)
            }
        transferToCancel?.cancellation?.cancel()
        transferToCancel?.job?.cancel()

        val result =
            dbLock.withLock {
                if (descriptor != null) {
                    runCatching {
                        storagePort.deletePackFiles(descriptor, deleteInstalled = true, deletePart = true)
                    }
                }
                invalidator.batch {
                    val removed = modelPackManager.removePack(packId)
                    if (removed is CoreResult.Success) {
                        var profileMutated = false
                        if (currentLearner().activeCorePackId == packId) {
                            val remaining = loadPersistedModelPacks()
                            val nextInstalledCoreId =
                                remaining
                                    .firstOrNull {
                                        it.tier == ModelPackTier.CORE_OFFLINE &&
                                            it.status == ModelPackStatus.INSTALLED &&
                                            it.id != packId
                                    }?.id
                                    ?: ModelPackCatalog.CORE_OFFLINE_PACK_ID
                            database.learnerProfileQueries.updateActiveCorePackId(
                                active_core_pack_id = nextInstalledCoreId,
                                updated_at_utc_ms = clock.utcMs,
                                id = learnerId,
                            )
                            profileMutated = true
                        }
                        if (currentLearner().preferredTtsPackId == packId) {
                            database.learnerProfileQueries.updatePreferredTtsPackId(
                                preferred_tts_pack_id = null,
                                updated_at_utc_ms = clock.utcMs,
                                id = learnerId,
                            )
                            profileMutated = true
                        }
                        if (profileMutated) {
                            invalidator.invalidate(DomainChange.LEARNER_PROFILE)
                        }
                    }
                    removed
                }
            }
        return when (result) {
            is CoreResult.Success -> PackRemoveOutcome.Removed(packId)
            is CoreResult.Failure -> PackRemoveOutcome.Failed(result.error)
        }
    }

    fun activateCorePack(packId: String): CorePackActivationOutcome {
        val descriptor =
            descriptorFor(packId)
                ?: return CorePackActivationOutcome.Failed(CoreError.ModelPackNotFound(packId))
        if (descriptor.tier != ModelPackTier.CORE_OFFLINE) {
            return CorePackActivationOutcome.Failed(
                CoreError.InvalidModelPack("Pack '$packId' is not a CORE_OFFLINE model pack"),
            )
        }
        val persisted = _state.value.packs.firstOrNull { it.id == packId }
        if (persisted == null || persisted.status != ModelPackStatus.INSTALLED) {
            return CorePackActivationOutcome.Failed(
                CoreError.InvalidModelPack("Model pack '$packId' must be installed before activation"),
            )
        }
        dbLock.withLock {
            database.learnerProfileQueries.updateActiveCorePackId(
                active_core_pack_id = descriptor.id,
                updated_at_utc_ms = clock.utcMs,
                id = learnerId,
            )
            invalidator.invalidate(DomainChange.LEARNER_PROFILE)
        }
        return CorePackActivationOutcome.Activated(currentLearner())
    }

    /**
     * Startup disk reconciliation:
     * 1. Scans real `.litertlm` and `.part` files via [storagePort].
     * 2. Crash-window recovery: if an installed file already exists on disk while SQLite is missing
     *    or still `DOWNLOADING`/`PAUSED`/`FAILED`/`NOT_DOWNLOADED` (process crashed between
     *    [ModelPackStoragePort.atomicCommitPart] and SQLite commit), verifies its SHA-256 and
     *    promotes straight to `INSTALLED` (or purges the corrupted artifact).
     * 3. Reconciles missing installed files (`INSTALLED -> NOT_DOWNLOADED`) and interrupted transfers
     *    (`DOWNLOADING -> PAUSED` with exact `.part` byte length).
     */
    fun reconcileOnStartup() {
        val scan = storagePort.scanFiles(catalogDescriptors)
        val validInstalledIds = scan.installedPackIds.toMutableSet()
        val partialBytes = scan.partialBytesByPackId.toMutableMap()

        dbLock.withLock {
            val persistedById = loadPersistedModelPacks().associateBy { it.id }
            for (descriptor in catalogDescriptors) {
                if (descriptor.id in scan.installedPackIds) {
                    val existing = persistedById[descriptor.id]
                    val shouldVerifyInstalled =
                        existing == null ||
                            existing.status != ModelPackStatus.INSTALLED ||
                            descriptor.isDirectoryPack
                    if (shouldVerifyInstalled) {
                        val actualSha =
                            storagePort.computeSha256Hex(
                                descriptor = descriptor,
                                fromPartFile = false,
                            )
                        if (actualSha != null &&
                            actualSha.trim().equals(descriptor.checksumSha256.trim(), ignoreCase = true)
                        ) {
                            if (existing == null || existing.status != ModelPackStatus.INSTALLED) {
                                invalidator.batch {
                                    modelPackManager.completeDownload(descriptor.id, actualSha)
                                    autoActivateTtsPackLocked(descriptor)
                                }
                            }
                            runCatching {
                                storagePort.deletePackFiles(
                                    descriptor = descriptor,
                                    deleteInstalled = false,
                                    deletePart = true,
                                )
                            }
                            partialBytes.remove(descriptor.id)
                        } else {
                            validInstalledIds.remove(descriptor.id)
                            val deletePart = !descriptor.isDirectoryPack
                            runCatching {
                                storagePort.deletePackFiles(
                                    descriptor = descriptor,
                                    deleteInstalled = true,
                                    deletePart = deletePart,
                                )
                            }
                            if (deletePart) {
                                partialBytes.remove(descriptor.id)
                            }
                        }
                    }
                } else if (descriptor.isDirectoryPack) {
                    val markerSha =
                        storagePort.computeSha256Hex(
                            descriptor = descriptor,
                            fromPartFile = false,
                        )
                    val hasValidMarker =
                        markerSha != null &&
                            markerSha.trim().equals(descriptor.checksumSha256.trim(), ignoreCase = true)
                    if (!hasValidMarker) {
                        runCatching {
                            storagePort.deletePackFiles(
                                descriptor = descriptor,
                                deleteInstalled = true,
                                deletePart = false,
                            )
                        }
                    }
                }
            }
            modelPackManager.reconcileModelPackStorage(
                installedPackIdsOnDisk = validInstalledIds,
                partialBytesByPackId = partialBytes,
            )
        }
        stateLock.withLock {
            val activeIds = activeTransfers.keys
            liveTelemetryByPackId.keys.retainAll(activeIds)
        }
        emitUiStateInMemory()
    }

    fun runBenchmark(packId: String? = null): BenchmarkTriggerOutcome {
        val runner = benchmarkPort ?: return BenchmarkTriggerOutcome.Unavailable
        val targetPackId =
            packId
                ?: activeCoreDescriptor()?.id
                ?: ModelPackCatalog.CORE_OFFLINE_PACK_ID
        val descriptor =
            descriptorFor(targetPackId)
                ?: return BenchmarkTriggerOutcome.Failed(CoreError.ModelPackNotFound(targetPackId))
        val installedPath =
            storagePort.installedFilePath(descriptor)
                ?: return BenchmarkTriggerOutcome.NotInstalled(targetPackId)
        val isInstalled =
            _state.value.packs.any { it.id == targetPackId && it.status == ModelPackStatus.INSTALLED }
        if (!isInstalled) {
            return BenchmarkTriggerOutcome.NotInstalled(targetPackId)
        }

        val cancelToken = TransferCancellationToken()
        val benchmarkLaunch: Pair<BenchmarkTriggerOutcome?, Job?> =
            stateLock.withLock {
                if (shuttingDown) {
                    BenchmarkTriggerOutcome.Unavailable to null
                } else {
                    val current = benchmarkUiState
                    if (current is BenchmarkUiState.Running && activeBenchmarkJob?.isActive == true) {
                        BenchmarkTriggerOutcome.AlreadyRunning(current.packId) to null
                    } else {
                        benchmarkUiState = BenchmarkUiState.Running(targetPackId)
                        activeBenchmarkCancellation = cancelToken
                        val job =
                            moduleScope.launch(start = CoroutineStart.LAZY) {
                                executeBenchmark(
                                    runner = runner,
                                    packId = targetPackId,
                                    installedPath = installedPath,
                                    cancellation = cancelToken,
                                    updateUiState = true,
                                )
                            }
                        activeBenchmarkJob = job
                        null to job
                    }
                }
            }
        val earlyBenchmarkOutcome = benchmarkLaunch.first
        if (earlyBenchmarkOutcome != null) {
            return earlyBenchmarkOutcome
        }
        val jobToStart = requireNotNull(benchmarkLaunch.second)
        emitUiStateInMemory()
        jobToStart.start()
        return BenchmarkTriggerOutcome.Started(targetPackId)
    }

    override fun close() {
        val shutdownTargets =
            stateLock.withLock {
                shuttingDown = true
                val transfers = activeTransfers.values.toList()
                activeTransfers.clear()
                val bCancel = activeBenchmarkCancellation
                activeBenchmarkCancellation = null
                val bJob = activeBenchmarkJob
                activeBenchmarkJob = null
                Triple(transfers, bCancel, bJob)
            }
        shutdownTargets.first.forEach { transfer ->
            transfer.cancellation.cancel()
            transfer.job.cancel()
        }
        shutdownTargets.second?.cancel()
        shutdownTargets.third?.cancel()
        if (ownsScope) {
            moduleScope.cancel()
        }
    }

    // -----------------------------------------------------------------------
    // Low-Level Persisted State Helpers (for direct catalog / DB tests)
    // -----------------------------------------------------------------------

    fun startDownload(
        packId: String,
        freeStorageBytes: Long,
        networkPolicy: NetworkPolicy = NetworkPolicy(isOnWifi = true),
    ): ModelPackMutationOutcome =
        when (
            val result =
                dbLock.withLock {
                    modelPackManager.startDownload(
                        packId = packId,
                        freeStorageBytes = freeStorageBytes,
                        networkPolicy = networkPolicy,
                    )
                }
        ) {
            is CoreResult.Success -> ModelPackMutationOutcome.Succeeded(result.value)
            is CoreResult.Failure -> ModelPackMutationOutcome.Failed(result.error)
        }

    fun updateDownloadProgress(
        packId: String,
        downloadedBytes: Long,
    ): ModelPackMutationOutcome =
        when (
            val result =
                dbLock.withLock {
                    modelPackManager.updateDownloadProgress(
                        packId = packId,
                        downloadedBytes = downloadedBytes,
                    )
                }
        ) {
            is CoreResult.Success -> ModelPackMutationOutcome.Succeeded(result.value)
            is CoreResult.Failure -> ModelPackMutationOutcome.Failed(result.error)
        }

    fun completeDownload(
        packId: String,
        actualChecksumSha256: String,
    ): ModelPackMutationOutcome =
        when (
            val result =
                dbLock.withLock {
                    invalidator.batch {
                        val completed =
                            modelPackManager.completeDownload(
                                packId = packId,
                                actualChecksumSha256 = actualChecksumSha256,
                            )
                        if (completed is CoreResult.Success) {
                            descriptorFor(packId)?.let(::autoActivateTtsPackLocked)
                        }
                        completed
                    }
                }
        ) {
            is CoreResult.Success -> ModelPackMutationOutcome.Succeeded(result.value)
            is CoreResult.Failure -> ModelPackMutationOutcome.Failed(result.error)
        }

    fun failDownload(
        packId: String,
        reason: String? = null,
    ): ModelPackMutationOutcome {
        val result =
            dbLock.withLock {
                if (reason == null) {
                    modelPackManager.failModelPackDownload(packId)
                } else {
                    modelPackManager.failModelPackDownload(packId = packId, reason = reason)
                }
            }
        return when (result) {
            is CoreResult.Success -> ModelPackMutationOutcome.Succeeded(result.value)
            is CoreResult.Failure -> ModelPackMutationOutcome.Failed(result.error)
        }
    }

    // -----------------------------------------------------------------------
    // Internal Transfer Execution Engine
    // -----------------------------------------------------------------------

    private suspend fun runTransferWithPriorDrain(
        descriptor: ModelPackDescriptor,
        initialUrl: String,
        transferToken: Long,
        cancellation: TransferCancellationToken,
        priorJob: Job?,
    ) {
        if (priorJob != null) {
            priorJob.cancel()
            withContext(NonCancellable) {
                priorJob.join()
            }
        }
        val packId = descriptor.id
        if (!isCurrentToken(packId, transferToken)) {
            cleanupFilesIfRemoved(descriptor)
            return
        }
        if (isPaused(packId) || cancellation.isCancelled || !currentCoroutineContext().isActive) {
            handleStopOrRemoval(descriptor, transferToken)
            return
        }
        executeTransfer(
            descriptor = descriptor,
            initialUrl = initialUrl,
            transferToken = transferToken,
            cancellation = cancellation,
        )
    }

    private suspend fun executeTransfer(
        descriptor: ModelPackDescriptor,
        initialUrl: String,
        transferToken: Long,
        cancellation: TransferCancellationToken,
    ) {
        if (descriptor.archiveFormat == ModelPackArchiveFormat.MULTI_FILE_MANIFEST) {
            executeMultiFileTransfer(
                descriptor = descriptor,
                transferToken = transferToken,
                cancellation = cancellation,
            )
            return
        }
        val packId = descriptor.id
        try {
            var initialOffset = storagePort.partFileSize(descriptor).coerceAtLeast(0L)
            if (descriptor.sizeBytes > 0L && initialOffset > descriptor.sizeBytes) {
                storagePort.deletePackFiles(descriptor, deleteInstalled = false, deletePart = true)
                initialOffset = 0L
            }

            setTelemetryIfCurrent(
                packId = packId,
                transferToken = transferToken,
                telemetry =
                    LiveTransferTelemetry(
                        downloadedBytes = initialOffset,
                        totalBytes = descriptor.sizeBytes,
                    ),
            )

            var downloaded = initialOffset
            var effectiveTotal = descriptor.sizeBytes
            var lastCheckpointedPackBytes = initialOffset

            if (!(descriptor.sizeBytes > 0L && initialOffset == descriptor.sizeBytes)) {
                var currentOffset = initialOffset
                var completedStream = false
                for (attempt in 0..MAX_416_RETRIES) {
                    when (
                        val hopResult =
                            executeRedirectLoop(
                                spec =
                                    RedirectTransferSpec(
                                        packId = packId,
                                        initialUrl = initialUrl,
                                        initialFileOffset = currentOffset,
                                        expectedFileBytes = descriptor.sizeBytes,
                                        completedPackBytes = 0L,
                                        packTotalBytes = descriptor.sizeBytes,
                                        useFileTotalAsPackTotal = true,
                                        transferToken = transferToken,
                                        initialCheckpointedPackBytes = lastCheckpointedPackBytes,
                                    ),
                                cancellation = cancellation,
                                openWriter = { writeOffset -> storagePort.openPartWriter(descriptor, writeOffset) },
                                onPackCheckpointed = { checkpointed -> lastCheckpointedPackBytes = checkpointed },
                            )
                    ) {
                        is HopStepOutcome.StreamCompleted -> {
                            downloaded = hopResult.downloadedBytes
                            effectiveTotal = hopResult.totalBytes
                            completedStream = true
                            break
                        }
                        is HopStepOutcome.AlreadyCompleteOnDisk -> {
                            downloaded = hopResult.totalBytes
                            effectiveTotal = hopResult.totalBytes
                            completedStream = true
                            break
                        }
                        HopStepOutcome.RetryFromZeroOn416 -> {
                            if (attempt < MAX_416_RETRIES) {
                                storagePort.deletePackFiles(
                                    descriptor = descriptor,
                                    deleteInstalled = false,
                                    deletePart = true,
                                )
                                currentOffset = 0L
                                setTelemetryIfCurrent(
                                    packId = packId,
                                    transferToken = transferToken,
                                    telemetry =
                                        LiveTransferTelemetry(
                                            downloadedBytes = 0L,
                                            totalBytes = descriptor.sizeBytes,
                                        ),
                                )
                                continue
                            } else {
                                recordFailure(
                                    descriptor = descriptor,
                                    reasonVi = "Dải byte tải tiếp không hợp lệ (HTTP 416).",
                                    transferToken = transferToken,
                                )
                                return
                            }
                        }
                        is HopStepOutcome.Failed -> {
                            recordFailure(
                                descriptor = descriptor,
                                reasonVi = hopResult.reasonVi,
                                transferToken = transferToken,
                            )
                            return
                        }
                        HopStepOutcome.Stopped -> {
                            handleStopOrRemoval(descriptor, transferToken)
                            return
                        }
                    }
                }
                if (!completedStream) {
                    recordFailure(
                        descriptor = descriptor,
                        reasonVi = "Dải byte tải tiếp không hợp lệ (HTTP 416).",
                        transferToken = transferToken,
                    )
                    return
                }
            }

            if (!isCurrentToken(packId, transferToken)) {
                cleanupFilesIfRemoved(descriptor)
                return
            }
            if (isPaused(packId) || cancellation.isCancelled || !currentCoroutineContext().isActive) {
                recordPause(descriptor, effectiveTotal, transferToken)
                return
            }
            if (effectiveTotal > 0L && downloaded < effectiveTotal) {
                recordFailure(
                    descriptor = descriptor,
                    reasonVi = "Kết nối kết thúc sớm ($downloaded/$effectiveTotal byte) — nhấn tiếp tục tải.",
                    transferToken = transferToken,
                )
                return
            }

            // SHA-256 verification phase (in-memory UI stage only — 0 SQLite writes)
            setTelemetryIfCurrent(
                packId = packId,
                transferToken = transferToken,
                telemetry =
                    LiveTransferTelemetry(
                        downloadedBytes = downloaded,
                        totalBytes = effectiveTotal,
                        isVerifying = true,
                    ),
            )

            val actualSha256 =
                storagePort.computeSha256Hex(
                    descriptor = descriptor,
                    fromPartFile = true,
                    cancellation = cancellation,
                )

            if (!isCurrentToken(packId, transferToken)) {
                cleanupFilesIfRemoved(descriptor)
                return
            }
            if (isPaused(packId) || cancellation.isCancelled || !currentCoroutineContext().isActive) {
                recordPause(descriptor, effectiveTotal, transferToken)
                return
            }

            if (actualSha256 != null &&
                actualSha256.trim().equals(descriptor.checksumSha256.trim(), ignoreCase = true)
            ) {
                var commitFailureMsg: String? = null
                val installedPath =
                    dbLock.withLock {
                        if (!isCurrentToken(packId, transferToken) || isPaused(packId) || isShuttingDown()) {
                            cleanupFilesIfRemovedLocked(descriptor)
                            null
                        } else {
                            val committed =
                                try {
                                    storagePort.atomicCommitPart(descriptor)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    runCatching {
                                        storagePort.deletePackFiles(
                                            descriptor = descriptor,
                                            deleteInstalled = true,
                                            deletePart = true,
                                        )
                                    }
                                    val failureVi =
                                        if (descriptor.archiveFormat == ModelPackArchiveFormat.ZIP_ARCHIVE) {
                                            "Không thể giải nén gói mô hình (tệp lưu trữ bị hỏng hoặc không an toàn) — nhấn thử lại."
                                        } else {
                                            "Không thể hoàn tất lưu tệp gói AI — nhấn thử lại."
                                        }
                                    commitFailureMsg = failureVi
                                    modelPackManager.updateDownloadProgress(packId, 0L)
                                    modelPackManager.failModelPackDownload(packId, failureVi)
                                    null
                                }
                            if (committed != null) {
                                invalidator.batch {
                                    modelPackManager.completeDownload(packId, actualSha256)
                                    autoActivateTtsPackLocked(descriptor)
                                }
                                stateLock.withLock {
                                    if (activeTransfers[packId]?.token == transferToken) {
                                        liveTelemetryByPackId.remove(packId)
                                    }
                                }
                            }
                            committed
                        }
                    }
                val failureMessage = commitFailureMsg
                if (failureMessage != null) {
                    setTelemetryIfCurrent(
                        packId = packId,
                        transferToken = transferToken,
                        telemetry =
                            LiveTransferTelemetry(
                                downloadedBytes = 0L,
                                totalBytes = descriptor.sizeBytes,
                                errorMessageVi = failureMessage,
                            ),
                    )
                    return
                }
                if (installedPath == null) return
                emitUiStateInMemory()

                if (descriptor.tier == ModelPackTier.CORE_OFFLINE) {
                    runCatching { onOfflineCoreInstalled(packId, installedPath) }
                    schedulePostInstallCalibration(packId = packId, installedPath = installedPath)
                }
            } else {
                val mismatchMsg = "Tệp tải về bị lỗi kiểm tra SHA-256 — nhấn thử lại."
                val recordedMismatch =
                    dbLock.withLock {
                        if (!isCurrentToken(packId, transferToken) || isShuttingDown()) {
                            cleanupFilesIfRemovedLocked(descriptor)
                            false
                        } else {
                            storagePort.deletePackFiles(
                                descriptor = descriptor,
                                deleteInstalled = false,
                                deletePart = true,
                            )
                            modelPackManager.updateDownloadProgress(packId, 0L)
                            modelPackManager.failModelPackDownload(packId, mismatchMsg)
                            true
                        }
                    }
                if (!recordedMismatch) return
                setTelemetryIfCurrent(
                    packId = packId,
                    transferToken = transferToken,
                    telemetry =
                        LiveTransferTelemetry(
                            downloadedBytes = 0L,
                            totalBytes = descriptor.sizeBytes,
                            errorMessageVi = mismatchMsg,
                        ),
                )
            }
        } catch (cancelled: CancellationException) {
            handleStopOrRemoval(descriptor, transferToken)
            throw cancelled
        } catch (_: Exception) {
            if (isShuttingDown() ||
                !isCurrentToken(packId, transferToken) ||
                isPaused(packId) ||
                cancellation.isCancelled ||
                !currentCoroutineContext().isActive
            ) {
                handleStopOrRemoval(descriptor, transferToken)
            } else {
                val reason = "Không thể tải gói AI lúc này — nhấn thử lại."
                recordFailure(descriptor, reason, transferToken)
            }
        } finally {
            cleanupFilesIfRemoved(descriptor)
        }
    }

    private suspend fun shouldAbortMultiFileTransfer(
        descriptor: ModelPackDescriptor,
        transferToken: Long,
        cancellation: TransferCancellationToken,
    ): Boolean {
        if (!isCurrentToken(descriptor.id, transferToken)) {
            cleanupFilesIfRemoved(descriptor)
            return true
        }
        if (isPaused(descriptor.id) || cancellation.isCancelled || !currentCoroutineContext().isActive) {
            recordPause(descriptor, descriptor.sizeBytes, transferToken)
            return true
        }
        return false
    }

    private fun emitMultiFileProgressTelemetry(
        packId: String,
        transferToken: Long,
        candidateBytes: Long,
        floorBytes: Long,
        totalBytes: Long,
        statusDetailVi: String? = null,
    ): Long {
        val displayedBytes = maxOf(candidateBytes, floorBytes).coerceAtMost(totalBytes)
        setTelemetryIfCurrent(
            packId = packId,
            transferToken = transferToken,
            telemetry =
                LiveTransferTelemetry(
                    downloadedBytes = displayedBytes,
                    totalBytes = totalBytes,
                    statusDetailVi = statusDetailVi,
                ),
        )
        return displayedBytes
    }

    private suspend fun executeMultiFileTransfer(
        descriptor: ModelPackDescriptor,
        transferToken: Long,
        cancellation: TransferCancellationToken,
    ) {
        val packId = descriptor.id
        try {
            val initialStaged = currentPartialBytes(descriptor)
            var reportedFloorBytes = initialStaged
            var lastCheckpointedPackBytes = initialStaged

            setTelemetryIfCurrent(
                packId = packId,
                transferToken = transferToken,
                telemetry =
                    LiveTransferTelemetry(
                        downloadedBytes = initialStaged,
                        totalBytes = descriptor.sizeBytes,
                    ),
            )

            var completedBytes = 0L
            val totalFiles = descriptor.remoteFiles.size
            for ((index, remoteFile) in descriptor.remoteFiles.withIndex()) {
                if (shouldAbortMultiFileTransfer(descriptor, transferToken, cancellation)) return

                val safePath =
                    OnnxSpeechPackManifest.normalizeRelativePath(
                        remoteFile.relativePath,
                        requireOnnxExtension = false,
                    )
                if (safePath == null || safePath == OnnxSpeechPackManifest.MANIFEST_FILE_NAME) {
                    recordFailure(
                        descriptor = descriptor,
                        reasonVi = "Đường dẫn tệp gói mô hình không hợp lệ.",
                        transferToken = transferToken,
                    )
                    return
                }
                val fileUrl = descriptor.resolveRemoteFileUrl(remoteFile, mirrorBaseUrl)
                if (fileUrl == null || !ModelPackHttpProtocol.isHttpOrHttpsUrl(fileUrl)) {
                    recordFailure(
                        descriptor = descriptor,
                        reasonVi = "URL tải gói model không hợp lệ — chỉ hỗ trợ HTTP/HTTPS.",
                        transferToken = transferToken,
                    )
                    return
                }

                val existingSize = storagePort.stagedFileSize(descriptor, safePath).coerceAtLeast(0L)
                var startOffset = 0L
                var alreadyVerified = false
                if (existingSize == remoteFile.sizeBytes && remoteFile.sizeBytes > 0L) {
                    emitMultiFileProgressTelemetry(
                        packId = packId,
                        transferToken = transferToken,
                        candidateBytes = completedBytes,
                        floorBytes = reportedFloorBytes,
                        totalBytes = descriptor.sizeBytes,
                        statusDetailVi = "Đang kiểm tra tệp đã tải (${index + 1}/$totalFiles)...",
                    )
                    val stagedSha =
                        storagePort.computeStagedFileSha256Hex(
                            descriptor = descriptor,
                            relativePath = safePath,
                            cancellation = cancellation,
                        )
                    if (shouldAbortMultiFileTransfer(descriptor, transferToken, cancellation)) return
                    if (stagedSha != null &&
                        stagedSha.trim().equals(remoteFile.checksumSha256.trim(), ignoreCase = true)
                    ) {
                        alreadyVerified = true
                    } else {
                        startOffset = 0L
                        reportedFloorBytes = completedBytes
                    }
                } else if (existingSize > remoteFile.sizeBytes) {
                    startOffset = 0L
                    reportedFloorBytes = completedBytes
                } else {
                    startOffset = existingSize
                }

                if (!alreadyVerified) {
                    emitMultiFileProgressTelemetry(
                        packId = packId,
                        transferToken = transferToken,
                        candidateBytes = completedBytes + startOffset,
                        floorBytes = reportedFloorBytes,
                        totalBytes = descriptor.sizeBytes,
                    )
                    var currentFileOffset = startOffset
                    var fileDownloaded = startOffset
                    var completedStream = false
                    for (attempt in 0..MAX_416_RETRIES) {
                        when (
                            val hopResult =
                                executeRedirectLoop(
                                    spec =
                                        RedirectTransferSpec(
                                            packId = packId,
                                            initialUrl = fileUrl,
                                            initialFileOffset = currentFileOffset,
                                            expectedFileBytes = remoteFile.sizeBytes,
                                            completedPackBytes = completedBytes,
                                            packTotalBytes = descriptor.sizeBytes,
                                            useFileTotalAsPackTotal = false,
                                            transferToken = transferToken,
                                            initialCheckpointedPackBytes = lastCheckpointedPackBytes,
                                        ),
                                    cancellation = cancellation,
                                    openWriter = { writeOffset ->
                                        storagePort.openStagedFileWriter(
                                            descriptor = descriptor,
                                            relativePath = safePath,
                                            startOffset = writeOffset,
                                        )
                                    },
                                    onPackCheckpointed = { checkpointed ->
                                        lastCheckpointedPackBytes = checkpointed
                                    },
                                )
                        ) {
                            is HopStepOutcome.StreamCompleted -> {
                                fileDownloaded = hopResult.downloadedBytes
                                completedStream = true
                                break
                            }
                            is HopStepOutcome.AlreadyCompleteOnDisk -> {
                                fileDownloaded = hopResult.totalBytes
                                completedStream = true
                                break
                            }
                            HopStepOutcome.RetryFromZeroOn416 -> {
                                if (attempt < MAX_416_RETRIES) {
                                    storagePort.openStagedFileWriter(descriptor, safePath, 0L).use {}
                                    currentFileOffset = 0L
                                    reportedFloorBytes = completedBytes
                                    setTelemetryIfCurrent(
                                        packId = packId,
                                        transferToken = transferToken,
                                        telemetry =
                                            LiveTransferTelemetry(
                                                downloadedBytes = completedBytes,
                                                totalBytes = descriptor.sizeBytes,
                                            ),
                                    )
                                    continue
                                } else {
                                    recordFailure(
                                        descriptor = descriptor,
                                        reasonVi = "Dải byte tải tiếp không hợp lệ (HTTP 416).",
                                        transferToken = transferToken,
                                    )
                                    return
                                }
                            }
                            is HopStepOutcome.Failed -> {
                                recordFailure(
                                    descriptor = descriptor,
                                    reasonVi = hopResult.reasonVi,
                                    transferToken = transferToken,
                                )
                                return
                            }
                            HopStepOutcome.Stopped -> {
                                handleStopOrRemoval(descriptor, transferToken)
                                return
                            }
                        }
                    }
                    if (!completedStream) {
                        recordFailure(
                            descriptor = descriptor,
                            reasonVi = "Dải byte tải tiếp không hợp lệ (HTTP 416).",
                            transferToken = transferToken,
                        )
                        return
                    }

                    if (shouldAbortMultiFileTransfer(descriptor, transferToken, cancellation)) return
                    if (remoteFile.sizeBytes > 0L && fileDownloaded < remoteFile.sizeBytes) {
                        recordFailure(
                            descriptor = descriptor,
                            reasonVi =
                                "Kết nối kết thúc sớm ($fileDownloaded/${remoteFile.sizeBytes} byte) — nhấn tiếp tục tải.",
                            transferToken = transferToken,
                        )
                        return
                    }

                    emitMultiFileProgressTelemetry(
                        packId = packId,
                        transferToken = transferToken,
                        candidateBytes = completedBytes + fileDownloaded,
                        floorBytes = reportedFloorBytes,
                        totalBytes = descriptor.sizeBytes,
                        statusDetailVi = "Đang xác minh tệp (${index + 1}/$totalFiles)...",
                    )

                    val actualFileSha =
                        storagePort.computeStagedFileSha256Hex(
                            descriptor = descriptor,
                            relativePath = safePath,
                            cancellation = cancellation,
                        )
                    if (shouldAbortMultiFileTransfer(descriptor, transferToken, cancellation)) return
                    if (actualFileSha == null ||
                        !actualFileSha.trim().equals(remoteFile.checksumSha256.trim(), ignoreCase = true)
                    ) {
                        recordResettableFailure(
                            descriptor = descriptor,
                            transferToken = transferToken,
                            reasonVi = "Tệp $safePath bị lỗi kiểm tra SHA-256 — nhấn thử lại.",
                            deleteInstalled = false,
                        )
                        return
                    }
                }

                completedBytes += remoteFile.sizeBytes
                reportedFloorBytes =
                    emitMultiFileProgressTelemetry(
                        packId = packId,
                        transferToken = transferToken,
                        candidateBytes = completedBytes,
                        floorBytes = reportedFloorBytes,
                        totalBytes = descriptor.sizeBytes,
                    )
                if (completedBytes - lastCheckpointedPackBytes >= checkpointIntervalBytes) {
                    dbLock.withLock {
                        if (isActiveTransfer(packId, transferToken) && !isShuttingDown()) {
                            val clamped = completedBytes.coerceIn(0L, descriptor.sizeBytes)
                            modelPackManager.updateDownloadProgress(packId, clamped)
                            lastCheckpointedPackBytes = completedBytes
                        }
                    }
                }
            }

            if (shouldAbortMultiFileTransfer(descriptor, transferToken, cancellation)) return

            val speechManifest = descriptor.speechManifest
            if (speechManifest == null && ModelPackCatalog.isSpeechPack(descriptor)) {
                recordResettableFailure(
                    descriptor = descriptor,
                    transferToken = transferToken,
                    reasonVi = "Thiếu cấu hình manifest cho gói giọng nói — nhấn thử lại.",
                    deleteInstalled = false,
                )
                return
            }
            val manifestJson = speechManifest?.toJson().orEmpty()

            setTelemetryIfCurrent(
                packId = packId,
                transferToken = transferToken,
                telemetry =
                    LiveTransferTelemetry(
                        downloadedBytes = descriptor.sizeBytes,
                        totalBytes = descriptor.sizeBytes,
                        isVerifying = true,
                        statusDetailVi = "Đang hoàn tất cài đặt gói...",
                    ),
            )

            var commitFailureMsg: String? = null
            val installedPath =
                dbLock.withLock {
                    if (!isCurrentToken(packId, transferToken) || isPaused(packId) || isShuttingDown()) {
                        cleanupFilesIfRemovedLocked(descriptor)
                        null
                    } else {
                        val committed =
                            try {
                                storagePort.atomicCommitStagedDirectory(
                                    descriptor = descriptor,
                                    manifestJson = manifestJson,
                                    verifiedBundleSha256 = descriptor.checksumSha256,
                                )
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                runCatching {
                                    storagePort.deletePackFiles(
                                        descriptor = descriptor,
                                        deleteInstalled = true,
                                        deletePart = true,
                                    )
                                }
                                val failureVi = "Không thể hoàn tất lưu thư mục gói giọng nói — nhấn thử lại."
                                commitFailureMsg = failureVi
                                modelPackManager.updateDownloadProgress(packId, 0L)
                                modelPackManager.failModelPackDownload(packId, failureVi)
                                null
                            }
                        if (committed != null) {
                            invalidator.batch {
                                modelPackManager.completeDownload(packId, descriptor.checksumSha256)
                                autoActivateTtsPackLocked(descriptor)
                            }
                            stateLock.withLock {
                                if (activeTransfers[packId]?.token == transferToken) {
                                    liveTelemetryByPackId.remove(packId)
                                }
                            }
                        }
                        committed
                    }
                }
            val failureMessage = commitFailureMsg
            if (failureMessage != null) {
                setTelemetryIfCurrent(
                    packId = packId,
                    transferToken = transferToken,
                    telemetry =
                        LiveTransferTelemetry(
                            downloadedBytes = 0L,
                            totalBytes = descriptor.sizeBytes,
                            errorMessageVi = failureMessage,
                        ),
                )
                return
            }
            if (installedPath == null) return
            emitUiStateInMemory()
        } catch (cancelled: CancellationException) {
            handleStopOrRemoval(descriptor, transferToken)
            throw cancelled
        } catch (_: Exception) {
            if (isShuttingDown() ||
                !isCurrentToken(packId, transferToken) ||
                isPaused(packId) ||
                cancellation.isCancelled ||
                !currentCoroutineContext().isActive
            ) {
                handleStopOrRemoval(descriptor, transferToken)
            } else {
                val reason = "Không thể tải gói AI lúc này — nhấn thử lại."
                recordFailure(descriptor, reason, transferToken)
            }
        } finally {
            cleanupFilesIfRemoved(descriptor)
        }
    }

    private fun recordResettableFailure(
        descriptor: ModelPackDescriptor,
        transferToken: Long,
        reasonVi: String,
        deleteInstalled: Boolean,
    ) {
        val packId = descriptor.id
        val recorded =
            dbLock.withLock {
                if (!isCurrentToken(packId, transferToken) || isShuttingDown()) {
                    cleanupFilesIfRemovedLocked(descriptor)
                    false
                } else {
                    runCatching {
                        storagePort.deletePackFiles(
                            descriptor = descriptor,
                            deleteInstalled = deleteInstalled,
                            deletePart = true,
                        )
                    }
                    modelPackManager.updateDownloadProgress(packId, 0L)
                    modelPackManager.failModelPackDownload(packId, reasonVi)
                    true
                }
            }
        if (!recorded) return
        setTelemetryIfCurrent(
            packId = packId,
            transferToken = transferToken,
            telemetry =
                LiveTransferTelemetry(
                    downloadedBytes = 0L,
                    totalBytes = descriptor.sizeBytes,
                    errorMessageVi = reasonVi,
                ),
        )
    }

    private fun validateDownloadTarget(descriptor: ModelPackDescriptor): String? {
        if (descriptor.archiveFormat != ModelPackArchiveFormat.MULTI_FILE_MANIFEST) {
            val resolvedUrl = descriptor.resolveDownloadUrl(mirrorBaseUrl)
            return when {
                resolvedUrl == null ->
                    descriptor.customMirrorNoticeVi
                        ?: "Gói model này cần máy chủ mirror nội bộ để tải về."
                !ModelPackHttpProtocol.isHttpOrHttpsUrl(resolvedUrl) ->
                    "URL tải gói model không hợp lệ — chỉ hỗ trợ HTTP/HTTPS."
                else -> null
            }
        }
        if (descriptor.remoteFiles.isEmpty()) {
            return "Gói mô hình đa tệp thiếu danh sách tệp tải về."
        }
        if (ModelPackCatalog.isSpeechPack(descriptor) && descriptor.speechManifest == null) {
            return "Thiếu cấu hình manifest cho gói giọng nói."
        }
        for (remoteFile in descriptor.remoteFiles) {
            val safePath =
                OnnxSpeechPackManifest.normalizeRelativePath(
                    remoteFile.relativePath,
                    requireOnnxExtension = false,
                )
            if (safePath == null || safePath == OnnxSpeechPackManifest.MANIFEST_FILE_NAME) {
                return "Đường dẫn tệp gói mô hình không hợp lệ."
            }
            val resolvedFileUrl = descriptor.resolveRemoteFileUrl(remoteFile, mirrorBaseUrl)
            if (resolvedFileUrl == null) {
                return descriptor.customMirrorNoticeVi
                    ?: "Gói model này cần máy chủ mirror nội bộ để tải về."
            }
            if (!ModelPackHttpProtocol.isHttpOrHttpsUrl(resolvedFileUrl)) {
                return "URL tải gói model không hợp lệ — chỉ hỗ trợ HTTP/HTTPS."
            }
        }
        return null
    }

    private fun currentPartialBytes(descriptor: ModelPackDescriptor): Long =
        if (descriptor.archiveFormat == ModelPackArchiveFormat.MULTI_FILE_MANIFEST) {
            descriptor.remoteFiles
                .sumOf { remoteFile ->
                    storagePort
                        .stagedFileSize(descriptor, remoteFile.relativePath)
                        .coerceIn(0L, remoteFile.sizeBytes)
                }.coerceIn(0L, descriptor.sizeBytes)
        } else {
            storagePort.partFileSize(descriptor).coerceIn(0L, descriptor.sizeBytes)
        }

    private data class RedirectTransferSpec(
        val packId: String,
        val initialUrl: String,
        val initialFileOffset: Long,
        val expectedFileBytes: Long,
        val completedPackBytes: Long,
        val packTotalBytes: Long,
        val useFileTotalAsPackTotal: Boolean,
        val transferToken: Long,
        val initialCheckpointedPackBytes: Long,
    )

    private suspend fun executeRedirectLoop(
        spec: RedirectTransferSpec,
        cancellation: TransferCancellationToken,
        openWriter: (startOffset: Long) -> PartFileWriter,
        onPackCheckpointed: (Long) -> Unit,
    ): HopStepOutcome {
        val packId = spec.packId
        val initialFileOffset = spec.initialFileOffset
        val expectedFileBytes = spec.expectedFileBytes
        val completedPackBytes = spec.completedPackBytes
        val packTotalBytes = spec.packTotalBytes
        val useFileTotalAsPackTotal = spec.useFileTotalAsPackTotal
        val transferToken = spec.transferToken
        val initialCheckpointedPackBytes = spec.initialCheckpointedPackBytes
        var currentUrl = spec.initialUrl

        for (hop in 0..ModelPackHttpProtocol.MAX_REDIRECT_HOPS) {
            if (!isActiveTransfer(packId, transferToken) || cancellation.isCancelled) {
                return HopStepOutcome.Stopped
            }
            if (!ModelPackHttpProtocol.isHttpOrHttpsUrl(currentUrl)) {
                return HopStepOutcome.Failed("URL tải xuống không hợp lệ.")
            }

            val request =
                SingleHopRequest(
                    url = currentUrl,
                    rangeHeader = if (initialFileOffset > 0L) "bytes=$initialFileOffset-" else null,
                    headers =
                        mapOf(
                            "Accept-Encoding" to "identity",
                            "User-Agent" to ModelPackHttpProtocol.USER_AGENT,
                        ),
                )

            var writer: PartFileWriter? = null
            var fileDownloaded = initialFileOffset
            var effectiveFileTotal = expectedFileBytes
            var protocolErrorVi: String? = null
            var lastCheckpointedPackBytes = initialCheckpointedPackBytes

            var windowStartMs = monotonicTimeMs()
            var windowBytes = 0L
            var smoothedBps = 0L
            var lastEmitMs = windowStartMs

            val hopOutcome =
                try {
                    transferPort.executeSingleHop(
                        request = request,
                        cancellation = cancellation,
                        onHeaders = { headers ->
                            when (headers.statusCode) {
                                in ModelPackHttpProtocol.REDIRECT_STATUS_CODES -> false
                                ModelPackHttpProtocol.HTTP_PARTIAL -> {
                                    val parsed = ModelPackHttpProtocol.parseContentRange(headers.contentRange)
                                    val writeOffset =
                                        when {
                                            parsed == null -> initialFileOffset
                                            parsed.start == initialFileOffset -> initialFileOffset
                                            parsed.start == 0L -> 0L
                                            else -> {
                                                protocolErrorVi =
                                                    "Máy chủ trả về dải dữ liệu tải tiếp không khớp — nhấn thử lại."
                                                return@executeSingleHop false
                                            }
                                        }
                                    effectiveFileTotal =
                                        parsed?.total?.takeIf { it > 0L }
                                            ?: headers.contentLength?.takeIf { it > 0L }?.let { writeOffset + it }
                                            ?: expectedFileBytes
                                    fileDownloaded = writeOffset
                                    if (completedPackBytes + writeOffset < lastCheckpointedPackBytes) {
                                        lastCheckpointedPackBytes = completedPackBytes + writeOffset
                                        onPackCheckpointed(lastCheckpointedPackBytes)
                                    }
                                    writer = openWriter(writeOffset)
                                    true
                                }
                                ModelPackHttpProtocol.HTTP_OK -> {
                                    effectiveFileTotal =
                                        headers.contentLength?.takeIf { it > 0L } ?: expectedFileBytes
                                    fileDownloaded = 0L
                                    if (completedPackBytes < lastCheckpointedPackBytes) {
                                        lastCheckpointedPackBytes = completedPackBytes
                                        onPackCheckpointed(lastCheckpointedPackBytes)
                                    }
                                    writer = openWriter(0L)
                                    true
                                }
                                else -> false
                            }
                        },
                        onChunk = { buffer, length ->
                            if (length <= 0) return@executeSingleHop
                            if (!isActiveTransfer(packId, transferToken) || cancellation.isCancelled) {
                                cancellation.cancel()
                                return@executeSingleHop
                            }
                            val activeWriter = writer ?: return@executeSingleHop
                            activeWriter.write(buffer, 0, length)
                            fileDownloaded += length
                            windowBytes += length

                            val aggregateTotal =
                                if (useFileTotalAsPackTotal) {
                                    effectiveFileTotal
                                } else {
                                    packTotalBytes.takeIf { it > 0L } ?: (completedPackBytes + effectiveFileTotal)
                                }
                            val aggregateDownloaded =
                                if (useFileTotalAsPackTotal) {
                                    fileDownloaded
                                } else {
                                    (completedPackBytes + fileDownloaded).coerceAtMost(aggregateTotal)
                                }

                            val nowMs = monotonicTimeMs()
                            if (nowMs - lastEmitMs >= progressEmitIntervalMs) {
                                val elapsedMs = (nowMs - windowStartMs).coerceAtLeast(1L)
                                val instantBps = (windowBytes * 1000L) / elapsedMs
                                smoothedBps =
                                    if (smoothedBps == 0L) {
                                        instantBps
                                    } else {
                                        (smoothedBps * 6L + instantBps * 4L) / 10L
                                    }
                                val etaSeconds =
                                    if (smoothedBps > 0L && aggregateTotal > aggregateDownloaded) {
                                        ((aggregateTotal - aggregateDownloaded) + smoothedBps - 1L) / smoothedBps
                                    } else {
                                        null
                                    }
                                // Cadence 1: 350ms RAM-only telemetry (0 SQLite reads/writes!)
                                setTelemetryIfCurrent(
                                    packId = packId,
                                    transferToken = transferToken,
                                    telemetry =
                                        LiveTransferTelemetry(
                                            downloadedBytes = aggregateDownloaded,
                                            totalBytes = aggregateTotal,
                                            speedBytesPerSec = smoothedBps,
                                            etaSeconds = etaSeconds,
                                        ),
                                )
                                windowStartMs = nowMs
                                windowBytes = 0L
                                lastEmitMs = nowMs
                            }

                            // Cadence 2: Coarse >= 2 MB SQLite resume checkpoint
                            if (aggregateDownloaded - lastCheckpointedPackBytes >= checkpointIntervalBytes) {
                                dbLock.withLock {
                                    if (isActiveTransfer(packId, transferToken) && !isShuttingDown()) {
                                        val clamped = aggregateDownloaded.coerceIn(0L, packTotalBytes)
                                        modelPackManager.updateDownloadProgress(packId, clamped)
                                        lastCheckpointedPackBytes = aggregateDownloaded
                                        onPackCheckpointed(lastCheckpointedPackBytes)
                                    }
                                }
                            }
                        },
                    )
                } finally {
                    writer?.let { activeWriter ->
                        runCatching { activeWriter.sync() }
                        runCatching { activeWriter.close() }
                    }
                }

            when (hopOutcome) {
                SingleHopOutcome.Cancelled -> return HopStepOutcome.Stopped
                is SingleHopOutcome.TransportError -> {
                    if (!isActiveTransfer(packId, transferToken) || cancellation.isCancelled) {
                        return HopStepOutcome.Stopped
                    }
                    return HopStepOutcome.Failed(
                        "Mất kết nối khi tải — nhấn tiếp tục tải.",
                    )
                }
                is SingleHopOutcome.Completed -> {
                    val headers = hopOutcome.headers
                    if (headers.statusCode in ModelPackHttpProtocol.REDIRECT_STATUS_CODES) {
                        val location = headers.location?.trim()
                        if (location.isNullOrEmpty()) {
                            return HopStepOutcome.Failed(
                                "Phản hồi chuyển hướng HTTP ${headers.statusCode} thiếu Location header.",
                            )
                        }
                        if (hop == ModelPackHttpProtocol.MAX_REDIRECT_HOPS) {
                            return HopStepOutcome.Failed(
                                "Quá số lần chuyển hướng tối đa (${ModelPackHttpProtocol.MAX_REDIRECT_HOPS}).",
                            )
                        }
                        val nextUrl =
                            ModelPackHttpProtocol.resolveRedirectUrl(currentUrl, location)
                                ?: return HopStepOutcome.Failed(
                                    "Chuyển hướng sang giao thức hoặc địa chỉ không hợp lệ.",
                                )
                        currentUrl = nextUrl
                        continue
                    }

                    val err = protocolErrorVi
                    if (err != null) {
                        return HopStepOutcome.Failed(err)
                    }

                    return when (headers.statusCode) {
                        ModelPackHttpProtocol.HTTP_OK,
                        ModelPackHttpProtocol.HTTP_PARTIAL,
                        -> {
                            if (!isActiveTransfer(packId, transferToken) || cancellation.isCancelled) {
                                HopStepOutcome.Stopped
                            } else {
                                HopStepOutcome.StreamCompleted(
                                    downloadedBytes = fileDownloaded,
                                    totalBytes = effectiveFileTotal,
                                )
                            }
                        }
                        ModelPackHttpProtocol.HTTP_RANGE_NOT_SATISFIABLE -> {
                            if (initialFileOffset > 0L && initialFileOffset == expectedFileBytes) {
                                HopStepOutcome.AlreadyCompleteOnDisk(expectedFileBytes)
                            } else {
                                HopStepOutcome.RetryFromZeroOn416
                            }
                        }
                        else ->
                            HopStepOutcome.Failed(
                                "Máy chủ trả về lỗi HTTP ${headers.statusCode} — nhấn thử lại.",
                            )
                    }
                }
            }
        }
        return HopStepOutcome.Failed(
            "Quá số lần chuyển hướng tối đa (${ModelPackHttpProtocol.MAX_REDIRECT_HOPS}).",
        )
    }

    private fun schedulePostInstallCalibration(
        packId: String,
        installedPath: String,
    ) {
        val runner = benchmarkPort ?: return
        val cancelToken = TransferCancellationToken()
        val jobToStart =
            stateLock.withLock {
                if (shuttingDown || activeBenchmarkJob?.isActive == true) {
                    null
                } else {
                    activeBenchmarkCancellation = cancelToken
                    val job =
                        moduleScope.launch(start = CoroutineStart.LAZY) {
                            executeBenchmark(
                                runner = runner,
                                packId = packId,
                                installedPath = installedPath,
                                cancellation = cancelToken,
                                updateUiState = false,
                            )
                        }
                    activeBenchmarkJob = job
                    job
                }
            } ?: return
        jobToStart.start()
    }

    private suspend fun executeBenchmark(
        runner: ModelPackBenchmarkPort,
        packId: String,
        installedPath: String,
        cancellation: TransferCancellationToken,
        updateUiState: Boolean,
    ) {
        try {
            val metrics =
                try {
                    runner.runBenchmark(
                        packId = packId,
                        installedFilePath = installedPath,
                        cancellation = cancellation,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }

            if (cancellation.isCancelled || isShuttingDown()) return

            if (metrics != null) {
                val capabilities = runCatching { runner.probeDeviceCapabilities() }.getOrNull()
                // Updates recommendedProcessingMode only — never overrides Learner's chosen ProcessingMode.
                onDeviceCalibrated(metrics, capabilities)
                if (updateUiState) {
                    val passed = metrics.passedLatencyThreshold()
                    val summary = ModelPackHttpProtocol.formatBenchmarkSummaryVi(metrics, passed)
                    stateLock.withLock {
                        benchmarkUiState =
                            BenchmarkUiState.Completed(
                                metrics = metrics,
                                passed = passed,
                                summaryVi = summary,
                            )
                    }
                    emitUiStateInMemory()
                }
            } else if (updateUiState) {
                stateLock.withLock {
                    benchmarkUiState =
                        BenchmarkUiState.Failed(
                            packId = packId,
                            messageVi = "Chưa thể đo tốc độ. Hãy đảm bảo gói AI ngoại tuyến đã tải xong.",
                        )
                }
                emitUiStateInMemory()
            }
        } catch (cancelled: CancellationException) {
            if (updateUiState && !isShuttingDown()) {
                stateLock.withLock { benchmarkUiState = BenchmarkUiState.Idle }
                emitUiStateInMemory()
            }
            throw cancelled
        } finally {
            stateLock.withLock {
                if (activeBenchmarkCancellation === cancellation) {
                    activeBenchmarkCancellation = null
                    activeBenchmarkJob = null
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Stop / Pause / Failure / Refresh Helpers
    // -----------------------------------------------------------------------

    private fun handleStopOrRemoval(
        descriptor: ModelPackDescriptor,
        transferToken: Long,
    ) {
        val packId = descriptor.id
        if (isShuttingDown()) return
        if (!isCurrentToken(packId, transferToken)) {
            cleanupFilesIfRemoved(descriptor)
            return
        }
        if (isPaused(packId)) {
            recordPause(descriptor, descriptor.sizeBytes, transferToken)
        }
    }

    private fun recordPause(
        descriptor: ModelPackDescriptor,
        totalBytes: Long,
        transferToken: Long,
    ) {
        val packId = descriptor.id
        if (isShuttingDown() || !isCurrentToken(packId, transferToken)) return
        val savedBytes = currentPartialBytes(descriptor)
        val persisted =
            dbLock.withLock {
                if (!isCurrentToken(packId, transferToken) || isShuttingDown()) {
                    false
                } else {
                    modelPackManager.updateDownloadProgress(packId, savedBytes)
                    modelPackManager.pauseDownload(packId)
                    true
                }
            }
        if (!persisted) return
        setTelemetryIfCurrent(
            packId = packId,
            transferToken = transferToken,
            telemetry =
                LiveTransferTelemetry(
                    downloadedBytes = savedBytes,
                    totalBytes = totalBytes.takeIf { it > 0L } ?: descriptor.sizeBytes,
                ),
        )
    }

    private fun recordFailure(
        descriptor: ModelPackDescriptor,
        reasonVi: String,
        transferToken: Long,
    ) {
        val packId = descriptor.id
        if (isShuttingDown() || !isCurrentToken(packId, transferToken)) return
        val savedBytes = currentPartialBytes(descriptor)
        val persisted =
            dbLock.withLock {
                if (!isCurrentToken(packId, transferToken) || isShuttingDown()) {
                    false
                } else {
                    if (savedBytes > 0L) {
                        modelPackManager.updateDownloadProgress(packId, savedBytes)
                    }
                    modelPackManager.failModelPackDownload(packId, reasonVi)
                    true
                }
            }
        if (!persisted) return
        setTelemetryIfCurrent(
            packId = packId,
            transferToken = transferToken,
            telemetry =
                LiveTransferTelemetry(
                    downloadedBytes = savedBytes,
                    totalBytes = descriptor.sizeBytes,
                    errorMessageVi = reasonVi,
                ),
        )
    }

    private fun isCurrentToken(
        packId: String,
        transferToken: Long,
    ): Boolean =
        stateLock.withLock {
            activeTransfers[packId]?.token == transferToken && packId !in removedPacks
        }

    private fun isActiveTransfer(
        packId: String,
        transferToken: Long,
    ): Boolean =
        stateLock.withLock {
            activeTransfers[packId]?.token == transferToken &&
                packId !in pausedPacks &&
                packId !in removedPacks &&
                !shuttingDown
        }

    private fun isPaused(packId: String): Boolean = stateLock.withLock { packId in pausedPacks }

    private fun isShuttingDown(): Boolean = stateLock.withLock { shuttingDown }

    private fun cleanupFilesIfRemoved(descriptor: ModelPackDescriptor) {
        dbLock.withLock {
            cleanupFilesIfRemovedLocked(descriptor)
        }
    }

    private fun cleanupFilesIfRemovedLocked(descriptor: ModelPackDescriptor) {
        val removed = stateLock.withLock { descriptor.id in removedPacks }
        if (removed) {
            runCatching {
                storagePort.deletePackFiles(descriptor, deleteInstalled = true, deletePart = true)
            }
        }
    }

    private fun setTelemetryIfCurrent(
        packId: String,
        transferToken: Long,
        telemetry: LiveTransferTelemetry,
    ) {
        val updated =
            stateLock.withLock {
                if (activeTransfers[packId]?.token != transferToken || packId in removedPacks || shuttingDown) {
                    false
                } else {
                    liveTelemetryByPackId[packId] = telemetry
                    true
                }
            }
        if (updated) {
            emitUiStateInMemory()
        }
    }

    internal fun refresh(changes: Set<DomainChange>) {
        val activeCoreId = currentLearner().activeCorePackId
        val needDbReload =
            DomainChange.MODEL_PACKS_LIFECYCLE in changes ||
                DomainChange.MODEL_PACKS_PROGRESS in changes
        val packs =
            if (needDbReload) {
                loadPersistedModelPacks().also { loaded ->
                    stateLock.withLock { cachedPersistedPacks = loaded }
                }
            } else {
                stateLock.withLock { cachedPersistedPacks }
            }
        val next = buildUiState(packs, activeCoreId)
        if (next != _state.value) {
            _state.value = next
        }
    }

    private fun emitUiStateInMemory() {
        val packs = stateLock.withLock { cachedPersistedPacks }
        val activeCoreId = currentLearner().activeCorePackId
        val next = buildUiState(packs, activeCoreId)
        if (next != _state.value) {
            _state.value = next
        }
    }

    private fun buildUiState(
        packs: List<ModelPack>,
        activeCorePackId: String,
    ): ModelPacksUiState {
        val catalog = modelPackManager.catalog(packs)
        val installedCoreIds =
            packs
                .filter { it.tier == ModelPackTier.CORE_OFFLINE && it.status == ModelPackStatus.INSTALLED }
                .map { it.id }
                .toSet()
        val effectiveActiveCoreId =
            when {
                activeCorePackId in installedCoreIds -> activeCorePackId
                installedCoreIds.isNotEmpty() -> installedCoreIds.first()
                else -> activeCorePackId
            }
        val activeDescriptor =
            descriptorFor(effectiveActiveCoreId)
                ?: descriptorFor(ModelPackCatalog.CORE_OFFLINE_PACK_ID)
                ?: catalogDescriptors.firstOrNull { it.tier == ModelPackTier.CORE_OFFLINE }

        val (telemetrySnapshot, allowCellularSnapshot, promptSnapshot, benchmarkSnapshot) =
            stateLock.withLock {
                UiSnapshot(
                    telemetry = liveTelemetryByPackId.toMap(),
                    allowCellular = allowCellularDownload,
                    prompt = activePrompt,
                    benchmark = benchmarkUiState,
                )
            }

        val items =
            catalog.map { entry ->
                projectItem(
                    entry = entry,
                    telemetry = telemetrySnapshot[entry.descriptor.id],
                    isActiveCore =
                        entry.descriptor.tier == ModelPackTier.CORE_OFFLINE &&
                            entry.status == ModelPackStatus.INSTALLED &&
                            entry.descriptor.id == activeDescriptor?.id,
                )
            }
        val visibleV1 = items.filter { ModelPackCatalog.isVisibleInV1Release(it.descriptor) }
        val speechPacks =
            items.filter {
                ModelPackCatalog.isSpeechPack(it.descriptor) &&
                    it.descriptor.isDirectoryPack
            }
        val offlineReady = installedCoreIds.isNotEmpty()
        val banner = projectOfflineSetupBanner(offlineReady, items, activeCorePackId)

        return ModelPacksUiState(
            items = items,
            visibleV1Items = visibleV1,
            speechPackItems = speechPacks,
            packs = packs,
            catalog = catalog,
            activeCorePackId = activeCorePackId,
            activeCorePackDescriptor = activeDescriptor,
            allowCellularDownload = allowCellularSnapshot,
            offlineSetupBanner = banner,
            activePrompt = promptSnapshot,
            benchmark = benchmarkSnapshot,
        )
    }

    private fun projectItem(
        entry: ModelPackEntry,
        telemetry: LiveTransferTelemetry?,
        isActiveCore: Boolean,
    ): ModelPackItemUi {
        val desc = entry.descriptor
        val totalBytes = telemetry?.totalBytes?.takeIf { it > 0L } ?: desc.sizeBytes
        val downloadedBytes =
            when {
                entry.status == ModelPackStatus.INSTALLED -> desc.sizeBytes
                entry.status == ModelPackStatus.DOWNLOADING && telemetry != null -> telemetry.downloadedBytes
                entry.status == ModelPackStatus.PAUSED && entry.downloadedBytes > 0L -> entry.downloadedBytes
                telemetry != null && telemetry.downloadedBytes > 0L -> telemetry.downloadedBytes
                else -> entry.downloadedBytes
            }
        val progress = downloadProgressFraction(downloadedBytes, totalBytes)
        val percent = downloadPercent(downloadedBytes, totalBytes)
        val needsCustomMirror =
            desc.requiresCustomMirror &&
                desc.resolveDownloadUrl(mirrorBaseUrl) == null &&
                entry.status != ModelPackStatus.INSTALLED
        val errorMessageVi =
            entry.lastErrorReason?.takeIf { it.isNotBlank() }
                ?: telemetry?.errorMessageVi?.takeIf { it.isNotBlank() }
                ?: if (needsCustomMirror) desc.customMirrorNoticeVi else null
        val liveStatusDetailVi = telemetry?.statusDetailVi?.takeIf { it.isNotBlank() }

        val stage =
            when {
                entry.status == ModelPackStatus.INSTALLED ->
                    PackStage.Installed(totalBytes = desc.sizeBytes, isActiveCore = isActiveCore)
                needsCustomMirror ->
                    PackStage.MirrorUnavailable(
                        noticeVi =
                            desc.customMirrorNoticeVi
                                ?: "Gói model này cần máy chủ mirror nội bộ để tải về.",
                    )
                entry.status == ModelPackStatus.DOWNLOADING && telemetry?.isVerifying == true ->
                    PackStage.Verifying(
                        totalBytes = totalBytes,
                        statusDetailVi = liveStatusDetailVi,
                    )
                entry.status == ModelPackStatus.DOWNLOADING ->
                    PackStage.Downloading(
                        downloadedBytes = downloadedBytes,
                        totalBytes = totalBytes,
                        speedBytesPerSec = telemetry?.speedBytesPerSec ?: 0L,
                        etaSeconds = telemetry?.etaSeconds,
                        statusDetailVi = liveStatusDetailVi,
                    )
                entry.status == ModelPackStatus.PAUSED ->
                    PackStage.Paused(downloadedBytes = downloadedBytes, totalBytes = totalBytes)
                entry.status == ModelPackStatus.FAILED ->
                    PackStage.Failed(
                        downloadedBytes = downloadedBytes,
                        totalBytes = totalBytes,
                        messageVi = errorMessageVi ?: "Tải gói AI thất bại — nhấn thử lại.",
                    )
                else -> PackStage.NotDownloaded
            }
        val statusDetailVi =
            when (stage) {
                is PackStage.Downloading -> stage.statusDetailVi
                is PackStage.Verifying -> stage.statusDetailVi
                else -> null
            }

        return ModelPackItemUi(
            descriptor = desc,
            stage = stage,
            status = entry.status,
            downloadedBytes = downloadedBytes,
            totalBytes = totalBytes,
            progressFraction = progress,
            percent = percent,
            speedBytesPerSec = if (stage is PackStage.Downloading) stage.speedBytesPerSec else 0L,
            etaSeconds = if (stage is PackStage.Downloading) stage.etaSeconds else null,
            errorMessageVi = errorMessageVi,
            isActiveCore = isActiveCore,
            statusDetailVi = statusDetailVi,
        )
    }

    private fun projectOfflineSetupBanner(
        isOfflineCoreReady: Boolean,
        items: List<ModelPackItemUi>,
        activeCorePackId: String,
    ): OfflineSetupBannerState {
        if (isOfflineCoreReady) return OfflineSetupBannerState.Hidden
        val primary =
            items.firstOrNull { it.descriptor.id == activeCorePackId }
                ?: items.firstOrNull { it.descriptor.id == ModelPackCatalog.CORE_OFFLINE_PACK_ID }
                ?: return OfflineSetupBannerState.Hidden

        return when (val stage = primary.stage) {
            is PackStage.Verifying ->
                OfflineSetupBannerState.Verifying(
                    packId = primary.descriptor.id,
                    displayName = primary.descriptor.displayName,
                    totalBytes = stage.totalBytes,
                    statusDetailVi = stage.statusDetailVi,
                )
            is PackStage.Downloading ->
                OfflineSetupBannerState.Downloading(
                    packId = primary.descriptor.id,
                    displayName = primary.descriptor.displayName,
                    downloadedBytes = stage.downloadedBytes,
                    totalBytes = stage.totalBytes,
                    progressFraction = primary.progressFraction,
                    percent = primary.percent,
                    speedBytesPerSec = stage.speedBytesPerSec,
                    etaSeconds = stage.etaSeconds,
                    statusDetailVi = stage.statusDetailVi,
                )
            is PackStage.Paused ->
                OfflineSetupBannerState.NeedsDownload(
                    packId = primary.descriptor.id,
                    displayName = primary.descriptor.displayName,
                    totalBytes = stage.totalBytes,
                    isResume = true,
                    downloadedBytes = stage.downloadedBytes,
                )
            is PackStage.Failed ->
                OfflineSetupBannerState.NeedsDownload(
                    packId = primary.descriptor.id,
                    displayName = primary.descriptor.displayName,
                    totalBytes = stage.totalBytes,
                    isResume = stage.downloadedBytes > 0L,
                    downloadedBytes = stage.downloadedBytes,
                    errorMessageVi = stage.messageVi,
                )
            is PackStage.NotDownloaded,
            is PackStage.MirrorUnavailable,
            is PackStage.Installed,
            ->
                OfflineSetupBannerState.NeedsDownload(
                    packId = primary.descriptor.id,
                    displayName = primary.descriptor.displayName,
                    totalBytes = primary.totalBytes,
                    isResume = false,
                    errorMessageVi = primary.errorMessageVi,
                )
        }
    }

    private data class UiSnapshot(
        val telemetry: Map<String, LiveTransferTelemetry>,
        val allowCellular: Boolean,
        val prompt: PackPrompt?,
        val benchmark: BenchmarkUiState,
    )

    private fun autoActivateTtsPackLocked(descriptor: ModelPackDescriptor) {
        if (descriptor.packRole != ModelPackRole.SPEECH_TTS || !descriptor.isDirectoryPack) return
        val currentPreferred = currentLearner().preferredTtsPackId
        val preferredDescriptor = currentPreferred?.let(::descriptorFor)
        val preferredStillInstalled =
            currentPreferred != null &&
                preferredDescriptor != null &&
                preferredDescriptor.packRole == ModelPackRole.SPEECH_TTS &&
                preferredDescriptor.isDirectoryPack &&
                loadPersistedModelPacks().any {
                    it.id == currentPreferred && it.status == ModelPackStatus.INSTALLED
                }
        if (preferredStillInstalled) return
        database.learnerProfileQueries.updatePreferredTtsPackId(
            preferred_tts_pack_id = descriptor.id,
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )
        invalidator.invalidate(DomainChange.LEARNER_PROFILE, DomainChange.MODEL_PACKS_LIFECYCLE)
    }

    internal fun loadPersistedModelPacks(): List<ModelPack> =
        database.modelPacksQueries
            .selectModelPacksByLearner(learnerId)
            .executeAsList()
            .map { it.toDomain() }

    companion object {
        const val DEFAULT_PROGRESS_EMIT_INTERVAL_MS = 350L
        const val DEFAULT_CHECKPOINT_INTERVAL_BYTES = 2L * 1024L * 1024L
        private const val MAX_416_RETRIES = 1

        internal fun defaultMonotonicTimeProvider(): () -> Long {
            val origin = TimeSource.Monotonic.markNow()
            return { origin.elapsedNow().inWholeMilliseconds }
        }
    }
}

private fun PackPrompt.packIdOrNull(): String =
    when (this) {
        is PackPrompt.WifiRequired -> packId
        is PackPrompt.InsufficientStorage -> packId
    }

private fun Model_packs.toDomain(): ModelPack =
    ModelPack(
        id = id,
        tier = ModelPackTier.valueOf(tier),
        targetLanguage = target_language?.let { TargetLanguage.fromIsoCode(it) },
        version = version,
        sizeBytes = size_bytes,
        downloadedBytes = downloaded_bytes,
        checksumSha256 = checksum_sha256,
        status = ModelPackStatus.valueOf(status),
        updatedAtUtcMs = updated_at_utc_ms,
    )
