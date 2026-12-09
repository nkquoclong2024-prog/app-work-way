package com.wordway.android.ui

import com.wordway.android.platform.SpeechDictationPolicy
import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.ResponseSegment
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
    THINKING_SPHERE,
    NOTICE_ONLY,
    SINGLE_VOCAB_RESULT,
}

object AskInputFlowPolicy {
    fun classifyOverlay(state: AskSessionState): AskOverlayPresentation =
        when (state.phase) {
            AskPhase.Viewfinder -> AskOverlayPresentation.NONE
            is AskPhase.Thinking -> AskOverlayPresentation.THINKING_SPHERE
            is AskPhase.Queued,
            is AskPhase.Failed,
            -> AskOverlayPresentation.NOTICE_ONLY
            is AskPhase.Answered -> AskOverlayPresentation.SINGLE_VOCAB_RESULT
        }

    fun shouldShowTopBar(presentation: AskOverlayPresentation): Boolean = presentation == AskOverlayPresentation.NONE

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

    fun shouldInterceptBack(
        presentation: AskOverlayPresentation,
        isListening: Boolean,
    ): Boolean = presentation != AskOverlayPresentation.NONE || isListening
}

private val EXAMPLE_LEAD_TAIL_REGEX =
    Regex("""(?:^|[\s.,;—–\-·]+)(?:Ví dụ|Example)\s*:?\s*$""", RegexOption.IGNORE_CASE)
private val EMPTY_WRAPPERS_REGEX = Regex("""\(\s*\)|\[\s*]|"\s*"|“\s*”|'\s*'""")
private val MULTI_SPACE_REGEX = Regex("""\s+""")
private val SPACE_BEFORE_PUNCT_REGEX = Regex("""\s+([.,;:!?])""")
private val STRAY_MID_SEP_REGEX = Regex("""([.!?])\s*[:;—–\-·]+\s*""")
private val TRAILING_SEP_REGEX = Regex("""[\s:;\-–—·,/]+$""")
private val LEADING_SEP_REGEX = Regex("""^[\s:;\-–—·,/]+""")

internal fun buildDedupedAskNote(
    segments: List<ResponseSegment>,
    candidate: CardCandidate?,
): String? {
    val combined =
        segments
            .map { it.text.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
            .trim()
    if (combined.isEmpty()) return null
    if (candidate == null) return combined

    var cleaned = combined
    val exampleCandidates =
        listOf(candidate.example.target.trim(), candidate.example.native.trim())
            .filter { it.length >= 4 }
            .sortedByDescending { it.length }

    var removedExample = false
    for (snippet in exampleCandidates) {
        val withLead = Regex("""(?:(?:Ví dụ|Example)\s*:?\s*)?${Regex.escape(snippet)}""", RegexOption.IGNORE_CASE)
        if (withLead.containsMatchIn(cleaned)) {
            cleaned = withLead.replace(cleaned, " ")
            removedExample = true
        }
    }

    if (removedExample) {
        cleaned = EMPTY_WRAPPERS_REGEX.replace(cleaned, " ")
        cleaned = MULTI_SPACE_REGEX.replace(cleaned, " ").trim()
        cleaned = EXAMPLE_LEAD_TAIL_REGEX.replace(cleaned, "").trim()
        cleaned = STRAY_MID_SEP_REGEX.replace(cleaned, "$1 ").trim()
        cleaned = TRAILING_SEP_REGEX.replace(cleaned, "").trim()
    }

    cleaned = SPACE_BEFORE_PUNCT_REGEX.replace(cleaned, "$1")
    cleaned = MULTI_SPACE_REGEX.replace(cleaned, " ").trim()
    cleaned = LEADING_SEP_REGEX.replace(cleaned, "").trim()
    if (cleaned.isEmpty()) return null

    // Suppress trivial echoes that only restate the card's Term and Sense already shown above.
    var remainder = cleaned
    for (known in listOf(candidate.term.trim(), candidate.sense.trim()).filter { it.isNotEmpty() }) {
        remainder = Regex(Regex.escape(known), RegexOption.IGNORE_CASE).replace(remainder, " ")
    }
    val meaningfulLetters = remainder.count { it.isLetterOrDigit() }
    if (meaningfulLetters <= 12) return null

    return cleaned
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
        if (!hasAnchoredPhoto(current) && isLiveViewfinderReady()) {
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
        if (!isFollowUp && !hasAnchoredPhoto(current) && isLiveViewfinderReady()) {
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

        if (includePhoto && !isFollowUp && !hasAnchoredPhoto(current) && isLiveViewfinderReady()) {
            captureLiveFrame()?.let { captured ->
                askSession.attachCapturedPhoto(
                    rawPhotoUri = captured.rawPhotoUri,
                    croppedPhotoUri = captured.croppedPhotoUri,
                )
            }
        }

        if (isFollowUp) {
            askSession.askFollowUp(questionText = trimmed, includePhoto = includePhoto)
        } else {
            askSession.askText(
                questionText = trimmed,
                photoUri = null,
                includePhoto = includePhoto,
            )
        }
        return true
    }

    fun cancelThinking(onReturnToLiveCamera: () -> Unit = { returnToLiveCamera() }) {
        onReturnToLiveCamera()
    }

    fun returnToLiveCamera() {
        hasEphemeralLiveAnchor = false
        speechRecognizer.cancel()
        askSession.resetToViewfinder()
    }
}
