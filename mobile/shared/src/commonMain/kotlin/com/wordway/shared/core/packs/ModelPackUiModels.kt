package com.wordway.shared.core.packs

import com.wordway.shared.core.CoreError
import com.wordway.shared.core.CoreErrorFormatter
import com.wordway.shared.core.ModelPack
import com.wordway.shared.core.ModelPackStatus
import com.wordway.shared.core.ModelPackTier

/**
 * UI-ready stage projection for a single [ModelPack] item, carrying both sealed stage semantics
 * and raw numeric telemetry so Android Compose and iOS SwiftUI render with zero merging or guard math.
 */
sealed interface PackStage {
    data object NotDownloaded : PackStage

    data class Downloading(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long,
        val etaSeconds: Long?,
        val statusDetailVi: String? = null,
    ) : PackStage

    data class Verifying(
        val totalBytes: Long,
        val statusDetailVi: String? = null,
    ) : PackStage

    data class Paused(
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : PackStage

    data class Installed(
        val totalBytes: Long,
        val isActiveCore: Boolean,
    ) : PackStage

    data class Failed(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val messageVi: String,
    ) : PackStage

    data class MirrorUnavailable(
        val noticeVi: String,
    ) : PackStage
}

data class ModelPackItemUi(
    val descriptor: ModelPackDescriptor,
    val stage: PackStage,
    val status: ModelPackStatus,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val progressFraction: Float,
    val percent: Int,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long? = null,
    val errorMessageVi: String? = null,
    val isActiveCore: Boolean = false,
    val statusDetailVi: String? = null,
)

private const val MAX_INCOMPLETE_FRACTION = 0.9999f

/**
 * Computes an honest download percentage in `0..100`, floored and capped at `99` whenever
 * `downloadedBytes < totalBytes` so an incomplete transfer never rounds up to `100%`.
 */
fun downloadPercent(
    downloadedBytes: Long,
    totalBytes: Long,
): Int {
    if (totalBytes <= 0L || downloadedBytes <= 0L) return 0
    if (downloadedBytes >= totalBytes) return 100
    val raw =
        if (downloadedBytes <= Long.MAX_VALUE / 100L) {
            (downloadedBytes * 100L) / totalBytes
        } else {
            ((downloadedBytes.toDouble() / totalBytes.toDouble()) * 100.0).toLong()
        }
    return raw.toInt().coerceIn(0, 99)
}

/**
 * Computes a download fraction in `0f..1f`, strictly below `1f` whenever
 * `downloadedBytes < totalBytes`.
 */
fun downloadProgressFraction(
    downloadedBytes: Long,
    totalBytes: Long,
): Float {
    if (totalBytes <= 0L || downloadedBytes <= 0L) return 0f
    if (downloadedBytes >= totalBytes) return 1f
    return (downloadedBytes.toDouble() / totalBytes.toDouble())
        .toFloat()
        .coerceIn(0f, MAX_INCOMPLETE_FRACTION)
}

/**
 * Pre-projected onboarding banner state for the Ask viewfinder when offline core is not yet ready.
 */
sealed interface OfflineSetupBannerState {
    data object Hidden : OfflineSetupBannerState

    data class NeedsDownload(
        val packId: String,
        val displayName: String,
        val totalBytes: Long,
        val isResume: Boolean,
        val downloadedBytes: Long = 0L,
        val errorMessageVi: String? = null,
    ) : OfflineSetupBannerState

    data class Downloading(
        val packId: String,
        val displayName: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val progressFraction: Float,
        val percent: Int,
        val speedBytesPerSec: Long,
        val etaSeconds: Long?,
        val statusDetailVi: String? = null,
    ) : OfflineSetupBannerState

    data class Verifying(
        val packId: String,
        val displayName: String,
        val totalBytes: Long,
        val statusDetailVi: String? = null,
    ) : OfflineSetupBannerState
}

/**
 * Non-destructive confirmation prompt emitted when Wi-Fi policy or free storage blocks a download.
 */
sealed interface PackPrompt {
    data class WifiRequired(
        val packId: String,
        val displayName: String,
        val remainingBytes: Long,
        val messageVi: String,
    ) : PackPrompt

    data class InsufficientStorage(
        val packId: String,
        val displayName: String,
        val requiredBytes: Long,
        val availableBytes: Long,
        val messageVi: String,
    ) : PackPrompt
}

enum class PackPromptChoice {
    ALLOW_CELLULAR_AND_RETRY,
    DISMISS,
}

sealed interface BenchmarkUiState {
    data object Idle : BenchmarkUiState

    data class Running(
        val packId: String,
    ) : BenchmarkUiState

    data class Completed(
        val metrics: OfflineBenchmarkMetrics,
        val passed: Boolean,
        val summaryVi: String,
    ) : BenchmarkUiState

    data class Failed(
        val packId: String,
        val messageVi: String,
    ) : BenchmarkUiState
}

/**
 * Complete independently observable state slice for [com.wordway.shared.core.ModelPacksModule].
 * 350ms transfer telemetry updates ONLY this StateFlow in RAM with zero SQLite writes and zero
 * wakeups on `Learner`, `Ask`, `Cards`, or `Moments`.
 */
data class ModelPacksUiState(
    val items: List<ModelPackItemUi> = emptyList(),
    val visibleV1Items: List<ModelPackItemUi> = emptyList(),
    val speechPackItems: List<ModelPackItemUi> = emptyList(),
    val packs: List<ModelPack> = emptyList(),
    val catalog: List<ModelPackEntry> = emptyList(),
    val activeCorePackId: String = ModelPackCatalog.CORE_OFFLINE_PACK_ID,
    val activeCorePackDescriptor: ModelPackDescriptor? = null,
    val allowCellularDownload: Boolean = false,
    val offlineSetupBanner: OfflineSetupBannerState = OfflineSetupBannerState.Hidden,
    val activePrompt: PackPrompt? = null,
    val benchmark: BenchmarkUiState = BenchmarkUiState.Idle,
) {
    val isOfflineCoreReady: Boolean
        get() =
            packs.any {
                it.tier == ModelPackTier.CORE_OFFLINE && it.status == ModelPackStatus.INSTALLED
            }
}

// ---------------------------------------------------------------------------
// Concrete SKIE-Exhaustive Learner-Intent Outcomes — ModelPacks
// ---------------------------------------------------------------------------

sealed interface PackDownloadOutcome {
    data class Started(
        val packId: String,
        val resumeOffsetBytes: Long,
    ) : PackDownloadOutcome

    data class AlreadyInstalled(
        val packId: String,
    ) : PackDownloadOutcome

    data class AlreadyDownloading(
        val packId: String,
    ) : PackDownloadOutcome

    data class PromptRequired(
        val prompt: PackPrompt,
    ) : PackDownloadOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : PackDownloadOutcome
}

sealed interface PackPauseOutcome {
    data class Paused(
        val packId: String,
        val downloadedBytes: Long,
    ) : PackPauseOutcome

    data class NotDownloading(
        val packId: String,
    ) : PackPauseOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : PackPauseOutcome
}

sealed interface PackRemoveOutcome {
    data class Removed(
        val packId: String,
    ) : PackRemoveOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : PackRemoveOutcome
}

sealed interface BenchmarkTriggerOutcome {
    data class Started(
        val packId: String,
    ) : BenchmarkTriggerOutcome

    data class AlreadyRunning(
        val packId: String,
    ) : BenchmarkTriggerOutcome

    data class NotInstalled(
        val packId: String,
        val messageVi: String = "Chưa thể đo tốc độ. Hãy đảm bảo gói AI ngoại tuyến đã tải xong.",
    ) : BenchmarkTriggerOutcome

    data object Unavailable : BenchmarkTriggerOutcome

    data class Failed(
        val error: CoreError,
        val messageVi: String = CoreErrorFormatter.formatVi(error),
    ) : BenchmarkTriggerOutcome
}
