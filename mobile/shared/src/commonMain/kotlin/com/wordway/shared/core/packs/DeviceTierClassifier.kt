package com.wordway.shared.core.packs

import com.wordway.shared.core.DeviceTier
import com.wordway.shared.core.Learner
import com.wordway.shared.core.ProcessingMode
import kotlinx.serialization.Serializable

@Serializable
enum class PlatformOs {
    ANDROID,
    IOS,
}

@Serializable
enum class DeviceLimitation {
    INSUFFICIENT_RAM,
    INSUFFICIENT_JETSAM_HEADROOM,
    INSUFFICIENT_STORAGE,
    NO_NPU_ACCELERATOR,
    BENCHMARK_LATENCY_HIGH,
    OS_VERSION_UNSUPPORTED,
}

@Serializable
data class DeviceCapabilities(
    val os: PlatformOs,
    val totalRamMb: Int,
    val availableMemoryMb: Int,
    val freeStorageMb: Long,
    val hasNpuOrNeuralEngine: Boolean,
    val osMajorVersion: Int,
    val benchmarkLatencyMs: Long? = null,
)

@Serializable
data class DeviceTierThresholds(
    val androidMinOsVersion: Int = 26,
    val iosMinOsVersion: Int = 16,
    val tierAMinRamMb: Int = 8192,
    val tierBMinRamMb: Int = 6144,
    val iosTierAMinJetsamMb: Int = 3200,
    val iosTierBMinJetsamMb: Int = 2400,
    val requiredFreeStorageMb: Long = 4096L,
    val maxAcceptableBenchmarkLatencyMs: Long = 3500L,
) {
    companion object {
        val DEFAULT = DeviceTierThresholds()
    }
}

@Serializable
data class DeviceAssessment(
    val capabilities: DeviceCapabilities,
    val tier: DeviceTier,
    val recommendedProcessingMode: ProcessingMode,
    val offlineBenchmarkPassed: Boolean?,
    val canRunOffline: Boolean,
    val requiredFreeStorageMb: Long,
    val limitations: List<DeviceLimitation>,
)

/**
 * Classifies hardware probes into OS-specific DeviceTier (A/B/C) and ProcessingMode
 * recommendations per PRD F-32, F-33, F-28, and ADR-0002.
 */
object DeviceTierClassifier {
    fun assess(
        capabilities: DeviceCapabilities,
        thresholds: DeviceTierThresholds = DeviceTierThresholds.DEFAULT,
    ): DeviceAssessment {
        val limitations = mutableListOf<DeviceLimitation>()

        val minOs =
            when (capabilities.os) {
                PlatformOs.ANDROID -> thresholds.androidMinOsVersion
                PlatformOs.IOS -> thresholds.iosMinOsVersion
            }
        if (capabilities.osMajorVersion < minOs) {
            limitations.add(DeviceLimitation.OS_VERSION_UNSUPPORTED)
        }
        if (capabilities.freeStorageMb < thresholds.requiredFreeStorageMb) {
            limitations.add(DeviceLimitation.INSUFFICIENT_STORAGE)
        }
        if (capabilities.totalRamMb < thresholds.tierBMinRamMb) {
            limitations.add(DeviceLimitation.INSUFFICIENT_RAM)
        }
        if (capabilities.os == PlatformOs.IOS &&
            capabilities.availableMemoryMb < thresholds.iosTierBMinJetsamMb
        ) {
            limitations.add(DeviceLimitation.INSUFFICIENT_JETSAM_HEADROOM)
        }
        if (!capabilities.hasNpuOrNeuralEngine) {
            limitations.add(DeviceLimitation.NO_NPU_ACCELERATOR)
        }

        val benchmarkPassed =
            capabilities.benchmarkLatencyMs?.let { latencyMs ->
                val passed = latencyMs in 1L..thresholds.maxAcceptableBenchmarkLatencyMs
                if (!passed) {
                    limitations.add(DeviceLimitation.BENCHMARK_LATENCY_HIGH)
                }
                passed
            }

        val hasBlockingConstraint =
            DeviceLimitation.OS_VERSION_UNSUPPORTED in limitations ||
                DeviceLimitation.INSUFFICIENT_STORAGE in limitations ||
                DeviceLimitation.INSUFFICIENT_RAM in limitations ||
                DeviceLimitation.INSUFFICIENT_JETSAM_HEADROOM in limitations

        val qualifiesForTierA =
            !hasBlockingConstraint &&
                capabilities.totalRamMb >= thresholds.tierAMinRamMb &&
                capabilities.hasNpuOrNeuralEngine &&
                (
                    capabilities.os == PlatformOs.ANDROID ||
                        capabilities.availableMemoryMb >= thresholds.iosTierAMinJetsamMb
                )

        val tier =
            when {
                hasBlockingConstraint -> DeviceTier.C
                qualifiesForTierA -> DeviceTier.A
                else -> DeviceTier.B
            }

        val recommended = Learner.recommendProcessingMode(tier, benchmarkPassed)
        val canRunOffline =
            !hasBlockingConstraint && (tier == DeviceTier.A || benchmarkPassed != false)

        return DeviceAssessment(
            capabilities = capabilities,
            tier = tier,
            recommendedProcessingMode = recommended,
            offlineBenchmarkPassed = benchmarkPassed,
            canRunOffline = canRunOffline,
            requiredFreeStorageMb = thresholds.requiredFreeStorageMb,
            limitations = limitations.distinct(),
        )
    }
}
