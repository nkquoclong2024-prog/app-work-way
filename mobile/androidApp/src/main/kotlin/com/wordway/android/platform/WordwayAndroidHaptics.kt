package com.wordway.android.platform

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View

enum class WordwayHapticKind {
    SUCCESS,
    ERROR,
    TAP,
}

/**
 * Causal Android haptic feedback gated by `learner.hapticsEnabled` with API 26-29 safe fallbacks.
 */
object WordwayAndroidHaptics {
    fun resolveConstant(
        kind: WordwayHapticKind,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): Int =
        when (kind) {
            WordwayHapticKind.SUCCESS ->
                if (sdkInt >= Build.VERSION_CODES.R) {
                    HapticFeedbackConstants.CONFIRM
                } else {
                    HapticFeedbackConstants.VIRTUAL_KEY
                }
            WordwayHapticKind.ERROR ->
                if (sdkInt >= Build.VERSION_CODES.R) {
                    HapticFeedbackConstants.REJECT
                } else {
                    HapticFeedbackConstants.LONG_PRESS
                }
            WordwayHapticKind.TAP -> HapticFeedbackConstants.CLOCK_TICK
        }

    fun performSuccess(
        view: View?,
        enabled: Boolean,
    ) {
        perform(view = view, enabled = enabled, kind = WordwayHapticKind.SUCCESS)
    }

    fun performError(
        view: View?,
        enabled: Boolean,
    ) {
        perform(view = view, enabled = enabled, kind = WordwayHapticKind.ERROR)
    }

    fun performTap(
        view: View?,
        enabled: Boolean,
    ) {
        perform(view = view, enabled = enabled, kind = WordwayHapticKind.TAP)
    }

    private fun perform(
        view: View?,
        enabled: Boolean,
        kind: WordwayHapticKind,
    ) {
        if (!enabled || view == null) return
        runCatching {
            view.performHapticFeedback(resolveConstant(kind))
        }
    }
}
