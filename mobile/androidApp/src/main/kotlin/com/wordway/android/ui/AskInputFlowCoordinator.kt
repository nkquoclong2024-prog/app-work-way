package com.wordway.android.ui

import com.wordway.android.platform.SpeechDictationPolicy
import com.wordway.shared.core.ask.AskInputStyle
import com.wordway.shared.core.ask.AskPhase
import com.wordway.shared.core.ask.AskSession
import com.wordway.shared.core.ask.AskSessionState
import com.wordway.shared.core.speech.SpeechRecognitionResult
import com.wordway.shared.core.speech.SpeechRecognizerPort
import kotlinx.coroutines.CancellationException

data class CapturedCameraPhoto(
    val rawPhotoUri: String,
    val croppedPhotoUri: String,
)

enum class AskOverlayPresentation {
    NONE,
    THINKING_EDGE_GLOW,
    NOTICE_ONLY,
    SINGLE_VOCAB_RESULT,
    SCENARIO_CONVERSATION,
}

object AskInputFlowPolicy {
    fun classifyOverlay(state: AskSessionState): AskOverlayPresentation =
        when (state.phase) {
            AskPhase.Viewfinder -> AskOverlayPresentation.NONE
            is AskPhase.Thinking -> AskOverlayPresentation.THINKING_EDGE_GLOW
            is AskPhase.Queued,
            is AskPhase.Failed,
            ->
                if (state.activeScenario != null) {
                    AskOverlayPresentation.SCENARIO_CONVERSATION
                } else {
                    AskOverlayPresentation.NOTICE_ONLY
                }
            is AskPhase.Answered ->
                if (state.activeScenario != null) {
                    AskOverlayPresentation.SCENARIO_CONVERSATION
                } else {
                    AskOverlayPresentation.SINGLE_VOCAB_RESULT
                }
        }

    fun shouldShowTopBar(presentation: AskOverlayPresentation): Boolean =
        presentation == AskOverlayPresentation.NONE ||
            presentation == AskOverlayPresentation.SCENARIO_CONVERSATION

    fun shouldShowOfflineSetupCard(
        hasCameraPermission: Boolean,
        needsOfflineCoreSetup: Boolean,
        showResultOverlay: Boolean,
        inputStyle: AskInputStyle,
    ): Boolean =
        hasCameraPermission &&
            needsOfflineCoreSetup &&
            !showResultOverlay &&
            inputStyle != AskInputStyle.TEXT

    fun shouldHideBottomNavBar(
        showResultOverlay: Boolean,
        showCropSheet: Boolean = false,
        showPersonaSheet: Boolean = false,
        isImeVisible: Boolean = false,
    ): Boolean =
        showResultOverlay ||
            showCropSheet ||
            showPersonaSheet ||
            isImeVisible
}

/**
 * Pure-Kotlin coordinator for Wordway's 3-style camera [AskInputStyle] (`Chụp` · `Nói` · `Nhập`):
 * - `PHOTO`: instant auto-inference on shutter AND gallery pick, with clean return-to-live-camera reset.
 * - `VOICE`: anchors live frame strictly BEFORE starting ASR (or reuses an existing gallery photo)
 *   and supports editing misheard spoken questions without losing the anchored photo.
 * - `TEXT`: reliably attaches anchored or freshly captured live photo unless explicitly detached.
 */
class AskInputFlowCoordinator(
    private val askSession: AskSession,
    private val speechRecognizer: SpeechRecognizerPort,
    private val captureLiveFrame: suspend () -> CapturedCameraPhoto?,
    private val prepareGalleryPhoto: suspend (String) -> CapturedCameraPhoto,
    private val isLiveViewfinderReady: () -> Boolean,
) {
    private var hasEphemeralLiveAnchor: Boolean = false

    fun selectStyle(style: AskInputStyle) {
        askSession.setInputStyle(style)
    }

    fun hasAnchoredPhoto(state: AskSessionState = askSession.state.value): Boolean =
        !state.rawPhotoUri.isNullOrBlank() || !state.activeDisplayPhotoUri.isNullOrBlank()

    fun clearEphemeralLiveAnchor(): Boolean {
        if (!hasEphemeralLiveAnchor) return false
        hasEphemeralLiveAnchor = false
        askSession.clearAttachedPhoto()
        return true
    }

    suspend fun handleGalleryPhotoSelected(rawUri: String) {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("demo://", ignoreCase = true)) return
        hasEphemeralLiveAnchor = false
        val prepared = prepareGalleryPhoto(trimmed)
        askSession.attachCapturedPhoto(
            rawPhotoUri = prepared.rawPhotoUri,
            croppedPhotoUri = prepared.croppedPhotoUri,
        )
        if (askSession.state.value.inputStyle == AskInputStyle.PHOTO) {
            askSession.askPhoto()
        }
    }

    suspend fun triggerPhotoShutter() {
        val current = askSession.state.value
        hasEphemeralLiveAnchor = false
        if (current.activeScenarioSession == null && !hasAnchoredPhoto(current) && isLiveViewfinderReady()) {
            captureLiveFrame()?.let { captured ->
                askSession.attachCapturedPhoto(
                    rawPhotoUri = captured.rawPhotoUri,
                    croppedPhotoUri = captured.croppedPhotoUri,
                )
            }
        }
        askSession.askPhoto()
    }

    suspend fun triggerVoiceCapture(
        isFollowUp: Boolean,
        languageTag: String = SpeechDictationPolicy.DEFAULT_LOCALE_TAG,
        onPartial: (String) -> Unit = {},
        onRmsChanged: (Float) -> Unit = {},
        onFallbackToRawAudio: suspend (isFollowUp: Boolean) -> Unit = {},
        onNotice: (String) -> Unit = {},
    ) {
        val current = askSession.state.value
        var capturedEphemeralFrame = false
        // Regression guard (ADR-0010): anchor camera frame strictly BEFORE speech recognition begins
        // so movement while speaking never captures a blurry/shifted frame. Reuse existing gallery photo if anchored.
        if (!isFollowUp &&
            current.activeScenarioSession == null &&
            !hasAnchoredPhoto(current) &&
            isLiveViewfinderReady()
        ) {
            captureLiveFrame()?.let { captured ->
                askSession.attachCapturedPhoto(
                    rawPhotoUri = captured.rawPhotoUri,
                    croppedPhotoUri = captured.croppedPhotoUri,
                )
                capturedEphemeralFrame = true
                hasEphemeralLiveAnchor = true
            }
        }

        val result =
            try {
                speechRecognizer.listenOnce(
                    languageTag = languageTag,
                    onPartial = onPartial,
                    onRmsChanged = onRmsChanged,
                )
            } catch (cancelled: CancellationException) {
                if (capturedEphemeralFrame) {
                    clearEphemeralLiveAnchor()
                }
                throw cancelled
            }

        when (result) {
            is SpeechRecognitionResult.Transcript -> {
                val spoken = result.text.trim()
                if (spoken.isNotEmpty()) {
                    hasEphemeralLiveAnchor = false
                    if (isFollowUp) {
                        askSession.askFollowUp(questionText = spoken)
                    } else {
                        askSession.askPhoto(questionText = spoken)
                    }
                } else {
                    if (capturedEphemeralFrame) {
                        clearEphemeralLiveAnchor()
                    }
                    val notice = "Chưa nghe rõ câu hỏi. Hãy thử nói lại hoặc chuyển sang Nhập."
                    askSession.setStatusNotice(notice)
                    onNotice(notice)
                }
            }
            is SpeechRecognitionResult.Failed -> {
                if (result.shouldFallbackToAudio) {
                    onFallbackToRawAudio(isFollowUp)
                } else {
                    if (capturedEphemeralFrame) {
                        clearEphemeralLiveAnchor()
                    }
                    val notice = result.reason.ifBlank { "Chưa nghe rõ câu hỏi. Hãy thử nói lại nhé." }
                    askSession.setStatusNotice(notice)
                    onNotice(notice)
                }
            }
            is SpeechRecognitionResult.Unavailable -> {
                onFallbackToRawAudio(isFollowUp)
            }
            SpeechRecognitionResult.Cancelled -> {
                if (capturedEphemeralFrame) {
                    clearEphemeralLiveAnchor()
                }
            }
        }
    }

    fun resubmitEditedVoiceQuestion(editedText: String): Boolean {
        val trimmed = editedText.trim()
        if (trimmed.isEmpty()) return false
        hasEphemeralLiveAnchor = false
        askSession.askPhoto(questionText = trimmed)
        return true
    }

    fun detachTextPhoto() {
        hasEphemeralLiveAnchor = false
        askSession.clearAttachedPhoto()
    }

    suspend fun submitTextAsk(
        questionText: String,
        includePhoto: Boolean,
        isFollowUp: Boolean,
    ): Boolean {
        val trimmed = questionText.trim()
        if (trimmed.isEmpty()) return false
        hasEphemeralLiveAnchor = false
        val current = askSession.state.value
        val effectiveIncludePhoto = includePhoto && current.activeScenarioSession == null

        if (effectiveIncludePhoto && !isFollowUp && !hasAnchoredPhoto(current) && isLiveViewfinderReady()) {
            captureLiveFrame()?.let { captured ->
                askSession.attachCapturedPhoto(
                    rawPhotoUri = captured.rawPhotoUri,
                    croppedPhotoUri = captured.croppedPhotoUri,
                )
            }
        }

        if (isFollowUp) {
            askSession.askFollowUp(questionText = trimmed, includePhoto = effectiveIncludePhoto)
        } else {
            askSession.askText(
                questionText = trimmed,
                photoUri = null,
                includePhoto = effectiveIncludePhoto,
            )
        }
        return true
    }

    fun cancelThinking(onReturnToLiveCamera: () -> Unit = { returnToLiveCamera() }) {
        if (askSession.state.value.activeScenario != null) {
            speechRecognizer.cancel()
            askSession.cancelCurrentAsk()
        } else {
            onReturnToLiveCamera()
        }
    }

    fun returnToLiveCamera() {
        hasEphemeralLiveAnchor = false
        speechRecognizer.cancel()
        askSession.resetToViewfinder()
    }
}
