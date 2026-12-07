package com.wordway.shared.core.speech

import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.engine.AskStreamEvent
import com.wordway.shared.core.engine.ResponseContract
import com.wordway.shared.core.engine.ResponseSegmentContract
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/**
 * Native TTS adapter implemented by Android TextToSpeech and iOS AVSpeechSynthesizer.
 */
interface TextToSpeechPort {
    fun hasVoiceFor(language: LanguageCode): Boolean

    suspend fun speak(
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String? = null,
    )

    fun stop()
}

@Serializable
data class TtsPreferences(
    val speechRate: Float = DEFAULT_SPEECH_RATE,
    val autoPlay: Boolean = true,
    val preferredVoices: Map<LanguageCode, String> = emptyMap(),
) {
    companion object {
        const val MIN_SPEECH_RATE = 0.5f
        const val SLOW_SPEECH_RATE = 0.75f
        const val DEFAULT_SPEECH_RATE = 1.0f
        const val MAX_SPEECH_RATE = 1.5f
    }
}

@Serializable
data class TtsWarning(
    val language: LanguageCode,
    val message: String,
)

@Serializable
data class TtsPlaybackState(
    val isSpeaking: Boolean = false,
    val activeSegmentSeq: Int? = null,
    val activeLanguage: LanguageCode? = null,
    val speechRate: Float = TtsPreferences.DEFAULT_SPEECH_RATE,
    val warnings: List<TtsWarning> = emptyList(),
)

/**
 * Streaming bilingual TTS orchestrator (PRD F-16..F-20, EC-09, AC-01.1).
 * Speaks language-tagged segments immediately as they stream in, switches voices per segment,
 * supports replay / slow / word-by-word controls, and degrades gracefully when a voice pack is missing.
 */
class TtsOrchestrator(
    private val port: TextToSpeechPort,
    initialPreferences: TtsPreferences = TtsPreferences(),
) {
    private val _preferences = MutableStateFlow(initialPreferences)
    val preferences: StateFlow<TtsPreferences> = _preferences.asStateFlow()

    private val _state = MutableStateFlow(TtsPlaybackState(speechRate = initialPreferences.speechRate))
    val state: StateFlow<TtsPlaybackState> = _state.asStateFlow()

    private var activeQueueJob: Job? = null
    private var activeSegmentChannel: Channel<ResponseSegmentContract>? = null
    internal var onStateListener: ((TtsPlaybackState) -> Unit)? = null
    internal var onPreferencesListener: ((TtsPreferences) -> Unit)? = null

    private fun updateState(transform: (TtsPlaybackState) -> TtsPlaybackState) {
        val next = transform(_state.value)
        _state.value = next
        onStateListener?.invoke(next)
    }

    fun updatePreferences(
        speechRate: Float? = null,
        autoPlay: Boolean? = null,
        voiceForLanguage: Pair<LanguageCode, String?>? = null,
    ): TtsPreferences {
        val current = _preferences.value
        val clampedRate =
            (speechRate ?: current.speechRate)
                .coerceIn(TtsPreferences.MIN_SPEECH_RATE, TtsPreferences.MAX_SPEECH_RATE)
        val nextVoices = current.preferredVoices.toMutableMap()
        if (voiceForLanguage != null) {
            val (lang, voiceId) = voiceForLanguage
            if (voiceId.isNullOrBlank()) {
                nextVoices.remove(lang)
            } else {
                nextVoices[lang] = voiceId.trim()
            }
        }
        val updated =
            current.copy(
                speechRate = clampedRate,
                autoPlay = autoPlay ?: current.autoPlay,
                preferredVoices = nextVoices,
            )
        _preferences.value = updated
        onPreferencesListener?.invoke(updated)
        updateState { it.copy(speechRate = clampedRate) }
        return updated
    }

    fun clearWarnings() {
        updateState { it.copy(warnings = emptyList()) }
    }

    suspend fun speakSegment(
        segment: ResponseSegmentContract,
        rateOverride: Float? = null,
    ) {
        val text = segment.text.trim()
        if (text.isEmpty()) return

        val prefs = _preferences.value
        val rate =
            (rateOverride ?: prefs.speechRate)
                .coerceIn(TtsPreferences.MIN_SPEECH_RATE, TtsPreferences.MAX_SPEECH_RATE)

        val warnings = _state.value.warnings.toMutableList()
        if (!port.hasVoiceFor(segment.lang) && warnings.none { it.language == segment.lang }) {
            warnings.add(
                TtsWarning(
                    language = segment.lang,
                    message =
                        "Thiết bị chưa cài giọng đọc ${
                            com.wordway.shared.core.WordwayDisplayLabels.languageNameVi(segment.lang)
                        }. Đang dùng giọng mặc định.",
                ),
            )
        }

        updateState {
            it.copy(
                isSpeaking = true,
                activeSegmentSeq = segment.seq,
                activeLanguage = segment.lang,
                speechRate = rate,
                warnings = warnings,
            )
        }
        try {
            port.speak(
                text = text,
                language = segment.lang,
                speechRate = rate,
                voiceId = prefs.preferredVoices[segment.lang],
            )
        } finally {
            updateState {
                it.copy(
                    isSpeaking = false,
                    activeSegmentSeq = null,
                    activeLanguage = null,
                )
            }
        }
    }

    suspend fun replayResponse(
        response: ResponseContract,
        slow: Boolean = false,
    ) {
        val rate = if (slow) TtsPreferences.SLOW_SPEECH_RATE else _preferences.value.speechRate
        for (segment in response.segments.sortedBy { it.seq }) {
            speakSegment(segment = segment, rateOverride = rate)
        }
    }

    suspend fun speakText(
        text: String,
        language: LanguageCode,
        slow: Boolean = false,
    ) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        val rate = if (slow) TtsPreferences.SLOW_SPEECH_RATE else _preferences.value.speechRate
        speakSegment(
            segment =
                ResponseSegmentContract(
                    seq = 0,
                    lang = language,
                    text = cleaned,
                ),
            rateOverride = rate,
        )
    }

    suspend fun speakWordByWord(
        text: String,
        language: LanguageCode,
    ) {
        val tokens =
            text
                .trim()
                .split(Regex("\\s+"))
                .filter { it.isNotEmpty() }
        tokens.forEachIndexed { idx, token ->
            speakSegment(
                segment =
                    ResponseSegmentContract(
                        seq = idx,
                        lang = language,
                        text = token,
                    ),
                rateOverride = TtsPreferences.SLOW_SPEECH_RATE,
            )
        }
    }

    /**
     * Attaches streaming auto-playback to WordwayViewModel.streamAsk(...) so Segment 0
     * starts speaking immediately before remaining segments or CardCandidates arrive (AC-01.1).
     */
    fun streamAndSpeak(events: Flow<AskStreamEvent>): Flow<AskStreamEvent> =
        events.onEach { event ->
            if (event is AskStreamEvent.Segment && _preferences.value.autoPlay) {
                speakSegment(event.segment)
            }
        }

    /**
     * Attaches non-blocking streaming auto-playback to [WordwayViewModel.streamAsk] so UI
     * receives [AskStreamEvent.ObjectDetected], [AskStreamEvent.TextDelta], [AskStreamEvent.Segment],
     * and [AskStreamEvent.CardCandidatesReady] immediately with zero TTS blocking while segments
     * play sequentially in [playbackScope].
     */
    fun streamAndSpeakAsync(
        events: Flow<AskStreamEvent>,
        playbackScope: CoroutineScope,
    ): Flow<AskStreamEvent> {
        activeQueueJob?.cancel()
        activeSegmentChannel?.close()
        val channel = Channel<ResponseSegmentContract>(Channel.UNLIMITED)
        activeSegmentChannel = channel
        activeQueueJob =
            playbackScope.launch {
                for (segment in channel) {
                    speakSegment(segment)
                }
            }
        return events
            .onEach { event ->
                if (event is AskStreamEvent.Segment && _preferences.value.autoPlay) {
                    channel.trySend(event.segment)
                }
            }.onCompletion {
                channel.close()
            }
    }

    fun stop() {
        activeQueueJob?.cancel()
        activeQueueJob = null
        activeSegmentChannel?.close()
        activeSegmentChannel = null
        port.stop()
        updateState {
            it.copy(
                isSpeaking = false,
                activeSegmentSeq = null,
                activeLanguage = null,
            )
        }
    }
}
