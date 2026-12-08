package com.wordway.shared.core.speech

import com.wordway.shared.core.ask.SessionLock

/**
 * Coordinates sequential RAM eviction between on-device ONNX speech runtimes (TTS/ASR) and
 * Gemma 4 LiteRT-LM execution so <= 6 GB RAM devices avoid Android OOM and iOS Jetsam kills
 * (ADR-0010).
 */
class SpeechMemoryGate(
    private val isLowRamConstrained: () -> Boolean = { true },
) {
    private val lock = SessionLock()
    private var coreInferenceDepth: Int = 0
    private val evictionListeners = mutableListOf<() -> Unit>()

    val isCoreInferenceActive: Boolean
        get() = lock.withLock { coreInferenceDepth > 0 }

    fun registerEvictionListener(listener: () -> Unit) {
        lock.withLock {
            evictionListeners.add(listener)
        }
    }

    fun onBeforeCoreInference() {
        val listenersSnapshot =
            lock.withLock {
                coreInferenceDepth += 1
                evictionListeners.toList()
            }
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
        val active = isCoreInferenceActive
        val constrained = runCatching { isLowRamConstrained() }.getOrDefault(true)
        return !(active && constrained)
    }

    companion object {
        const val LOW_RAM_CONSTRAINED_THRESHOLD_MB: Int = 6144
    }
}
