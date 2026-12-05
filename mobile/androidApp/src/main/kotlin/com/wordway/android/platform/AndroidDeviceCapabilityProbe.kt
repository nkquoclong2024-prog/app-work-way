package com.wordway.android.platform

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs
import com.wordway.shared.core.packs.DeviceCapabilities
import com.wordway.shared.core.packs.PlatformOs

/**
 * Probes real Android hardware telemetry for KMP DeviceTierClassifier (F-32, F-33).
 */
class AndroidDeviceCapabilityProbe(
    private val context: Context,
) {
    fun probe(benchmarkLatencyMs: Long? = null): DeviceCapabilities {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)

        val bytesPerMb = 1024L * 1024L
        val totalRamMb = (memInfo.totalMem / bytesPerMb).toInt().coerceAtLeast(0)
        val availRamMb = (memInfo.availMem / bytesPerMb).toInt().coerceAtLeast(0)

        val statFs = StatFs(context.filesDir.absolutePath)
        val freeStorageMb = statFs.availableBytes / bytesPerMb

        val hasNpu = detectNpuSupport(totalRamMb = totalRamMb)

        return DeviceCapabilities(
            os = PlatformOs.ANDROID,
            totalRamMb = totalRamMb,
            availableMemoryMb = availRamMb,
            freeStorageMb = freeStorageMb,
            hasNpuOrNeuralEngine = hasNpu,
            osMajorVersion = Build.VERSION.SDK_INT,
            benchmarkLatencyMs = benchmarkLatencyMs,
        )
    }

    private fun detectNpuSupport(totalRamMb: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return false
        }
        val soc = Build.SOC_MODEL.lowercase()
        val hasKnownNpuSoc =
            soc.contains("tensor") ||
                soc.contains("sm8") ||
                soc.contains("sm7") ||
                soc.contains("dimensity") ||
                soc.contains("exynos")
        return hasKnownNpuSoc || totalRamMb >= 8192
    }
}
