package com.wordway.shared.core

import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackEntry
import com.wordway.shared.core.packs.ModelPackManager
import com.wordway.shared.core.packs.NetworkPolicy
import com.wordway.shared.db.Model_packs
import com.wordway.shared.db.WordwayDatabase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Deep KMP domain module owning ModelPack catalog, lifecycle, and active-core selection behind
 * an isolated [StateFlow] slice so 350ms progress ticks never recompose unrelated screens.
 */
class ModelPacksModule internal constructor(
    private val database: WordwayDatabase,
    private val learnerId: String,
    private val clock: Clock,
    private val modelPackManager: ModelPackManager,
    private val currentLearner: () -> Learner,
    private val invalidator: SliceInvalidator,
) {
    private val _state: MutableStateFlow<ModelPacksSlice>
    val state: StateFlow<ModelPacksSlice>
        get() = _state.asStateFlow()

    init {
        val persisted = loadPersistedModelPacks()
        _state = MutableStateFlow(buildSlice(persisted, currentLearner().activeCorePackId))
    }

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

    fun selectActiveCorePack(packId: String): CorePackActivationOutcome {
        val descriptor =
            ModelPackCatalog.descriptorFor(packId)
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
        database.learnerProfileQueries.updateActiveCorePackId(
            active_core_pack_id = descriptor.id,
            updated_at_utc_ms = clock.utcMs,
            id = learnerId,
        )
        invalidator.invalidate(DomainChange.LEARNER_PROFILE)
        return CorePackActivationOutcome.Activated(currentLearner())
    }

    fun startDownload(
        packId: String,
        freeStorageBytes: Long,
        networkPolicy: NetworkPolicy = NetworkPolicy(isOnWifi = true),
    ): ModelPackMutationOutcome =
        when (
            val result =
                modelPackManager.startDownload(
                    packId = packId,
                    freeStorageBytes = freeStorageBytes,
                    networkPolicy = networkPolicy,
                )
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
                modelPackManager.updateDownloadProgress(
                    packId = packId,
                    downloadedBytes = downloadedBytes,
                )
        ) {
            is CoreResult.Success -> ModelPackMutationOutcome.Succeeded(result.value)
            is CoreResult.Failure -> ModelPackMutationOutcome.Failed(result.error)
        }

    fun pauseDownload(packId: String): ModelPackMutationOutcome =
        when (val result = modelPackManager.pauseDownload(packId)) {
            is CoreResult.Success -> ModelPackMutationOutcome.Succeeded(result.value)
            is CoreResult.Failure -> ModelPackMutationOutcome.Failed(result.error)
        }

    fun completeDownload(
        packId: String,
        actualChecksumSha256: String,
    ): ModelPackMutationOutcome =
        when (
            val result =
                modelPackManager.completeDownload(
                    packId = packId,
                    actualChecksumSha256 = actualChecksumSha256,
                )
        ) {
            is CoreResult.Success -> ModelPackMutationOutcome.Succeeded(result.value)
            is CoreResult.Failure -> ModelPackMutationOutcome.Failed(result.error)
        }

    fun failDownload(
        packId: String,
        reason: String? = null,
    ): ModelPackMutationOutcome {
        val result =
            if (reason == null) {
                modelPackManager.failModelPackDownload(packId)
            } else {
                modelPackManager.failModelPackDownload(packId = packId, reason = reason)
            }
        return when (result) {
            is CoreResult.Success -> ModelPackMutationOutcome.Succeeded(result.value)
            is CoreResult.Failure -> ModelPackMutationOutcome.Failed(result.error)
        }
    }

    fun reconcileStorage(
        installedPackIdsOnDisk: Set<String>,
        partialBytesByPackId: Map<String, Long> = emptyMap(),
    ) {
        modelPackManager.reconcileModelPackStorage(
            installedPackIdsOnDisk = installedPackIdsOnDisk,
            partialBytesByPackId = partialBytesByPackId,
        )
    }

    fun removePack(packId: String): ModelPackRemoveOutcome {
        val result =
            invalidator.batch {
                val removed = modelPackManager.removePack(packId)
                if (removed is CoreResult.Success && currentLearner().activeCorePackId == packId) {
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
                    invalidator.invalidate(DomainChange.LEARNER_PROFILE)
                }
                removed
            }
        return when (result) {
            is CoreResult.Success -> ModelPackRemoveOutcome.Removed(packId)
            is CoreResult.Failure -> ModelPackRemoveOutcome.Failed(result.error)
        }
    }

    fun upsertPack(
        id: String,
        tier: ModelPackTier,
        targetLanguage: TargetLanguage?,
        version: String,
        sizeBytes: Long,
        downloadedBytes: Long,
        checksumSha256: String,
        status: ModelPackStatus,
    ): ModelPackMutationOutcome {
        val normalizedId = id.trim()
        val normalizedVersion = version.trim()
        if (normalizedId.isEmpty()) {
            return ModelPackMutationOutcome.Failed(CoreError.InvalidModelPack("ModelPack id must not be blank"))
        }
        if (normalizedVersion.isEmpty()) {
            return ModelPackMutationOutcome.Failed(CoreError.InvalidModelPack("ModelPack version must not be blank"))
        }
        if (sizeBytes < 0L || downloadedBytes < 0L || downloadedBytes > sizeBytes) {
            return ModelPackMutationOutcome.Failed(
                CoreError.InvalidModelPack("Invalid byte range: downloaded=$downloadedBytes, size=$sizeBytes"),
            )
        }
        if (tier == ModelPackTier.TARGET_LANGUAGE && targetLanguage == null) {
            return ModelPackMutationOutcome.Failed(
                CoreError.InvalidModelPack("TARGET_LANGUAGE pack requires a targetLanguage"),
            )
        }

        database.modelPacksQueries.upsertModelPack(
            id = normalizedId,
            learner_id = learnerId,
            tier = tier.name,
            target_language = targetLanguage?.isoCode,
            version = normalizedVersion,
            size_bytes = sizeBytes,
            downloaded_bytes = downloadedBytes,
            checksum_sha256 = checksumSha256,
            status = status.name,
            updated_at_utc_ms = clock.utcMs,
        )
        invalidator.invalidate(DomainChange.MODEL_PACKS_LIFECYCLE)
        val saved = requireNotNull(_state.value.packs.firstOrNull { it.id == normalizedId })
        return ModelPackMutationOutcome.Succeeded(saved)
    }

    fun deletePack(id: String) {
        database.modelPacksQueries.deleteModelPackById(
            id = id,
            learner_id = learnerId,
        )
        invalidator.invalidate(DomainChange.MODEL_PACKS_LIFECYCLE)
    }

    internal fun refresh(changes: Set<DomainChange>) {
        val current = _state.value
        val activeCoreId = currentLearner().activeCorePackId
        val needDbReload =
            DomainChange.MODEL_PACKS_LIFECYCLE in changes ||
                DomainChange.MODEL_PACKS_PROGRESS in changes
        val packs = if (needDbReload) loadPersistedModelPacks() else current.packs
        val updated = buildSlice(packs, activeCoreId)
        if (updated != current) {
            _state.value = updated
        }
    }

    private fun buildSlice(
        packs: List<ModelPack>,
        activeCorePackId: String,
    ): ModelPacksSlice {
        val catalog = modelPackManager.catalog(packs)
        val installedCoreIds =
            packs
                .filter { it.tier == ModelPackTier.CORE_OFFLINE && it.status == ModelPackStatus.INSTALLED }
                .map { it.id }
                .toSet()
        val descriptor =
            when {
                activeCorePackId in installedCoreIds -> ModelPackCatalog.descriptorFor(activeCorePackId)
                installedCoreIds.isNotEmpty() -> ModelPackCatalog.descriptorFor(installedCoreIds.first())
                else -> ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_PACK_ID)
            }
        return ModelPacksSlice(
            packs = packs,
            catalog = catalog,
            activeCorePackId = activeCorePackId,
            activeCorePackDescriptor = descriptor,
        )
    }

    internal fun loadPersistedModelPacks(): List<ModelPack> =
        database.modelPacksQueries
            .selectModelPacksByLearner(learnerId)
            .executeAsList()
            .map { it.toDomain() }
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
