package com.wordway.shared.core.speech

import com.wordway.shared.core.ask.SessionLock

/**
 * Coordinates sequential RAM eviction and execution gating between on-device ONNX speech runtimes
 * (TTS/ASR) and Gemma 4 LiteRT-LM execution so <= 6 GB RAM devices avoid Android OOM and iOS
 * Jetsam kills (ADR-0010).
 */
class SpeechMemoryGate(
    private val isLowRamConstrained: () -> Boolean = { true },
) {
    private val lock = SessionLock()
    private var coreInferenceDepth: Int = 0
    private var activeSpeechExecutions: Int = 0
    private val evictionListeners = mutableListOf<() -> Unit>()

    val isCoreInferenceActive: Boolean
        get() = lock.withLock { coreInferenceDepth > 0 }

    val isSpeechExecutionActive: Boolean
        get() = lock.withLock { activeSpeechExecutions > 0 }

    fun registerEvictionListener(listener: () -> Unit) {
        lock.withLock {
            evictionListeners.add(listener)
        }
    }

    fun onBeforeCoreInference() {
        val constrained = runCatching { isLowRamConstrained() }.getOrDefault(true)
        val listenersSnapshot =
            lock.withLock {
                coreInferenceDepth += 1
                if (constrained) evictionListeners.toList() else emptyList()
            }
        listenersSnapshot.forEach { listener ->
            runCatching { listener() }
        }
    }

    /**
     * Unconditionally evicts all registered ONNX speech sessions (e.g. on OS `onTrimMemory` /
     * low-memory pressure regardless of total device RAM).
     */
    fun evictAll() {
        val listenersSnapshot = lock.withLock { evictionListeners.toList() }
        listenersSnapshot.forEach { listener ->
            runCatching { listener() }
        }
    }

    fun onAfterCoreInference() {
        lock.withLock {
            coreInferenceDepth = (coreInferenceDepth - 1).coerceAtLeast(0)
        }
    }

    fun canLoadOnnxSpeech(): Boolean {
        val constrained = runCatching { isLowRamConstrained() }.getOrDefault(true)
        return lock.withLock { !(coreInferenceDepth > 0 && constrained) }
    }

    fun tryAcquireSpeechExecution(): Boolean {
        val constrained = runCatching { isLowRamConstrained() }.getOrDefault(true)
        return lock.withLock {
            if (coreInferenceDepth > 0 && constrained) {
                false
            } else {
                activeSpeechExecutions += 1
                true
            }
        }
    }

    fun releaseSpeechExecution() {
        lock.withLock {
            activeSpeechExecutions = (activeSpeechExecutions - 1).coerceAtLeast(0)
        }
    }

    companion object {
        const val LOW_RAM_CONSTRAINED_THRESHOLD_MB: Int = 6144

        fun isLowRamConstrained(totalRamMb: Int?): Boolean =
            totalRamMb == null || totalRamMb <= LOW_RAM_CONSTRAINED_THRESHOLD_MB
    }
}
