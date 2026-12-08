package com.wordway.shared.core.speech

import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.ask.SessionLock
import com.wordway.shared.core.engine.AskStreamEvent
import com.wordway.shared.core.engine.ResponseContract
import com.wordway.shared.core.engine.ResponseSegmentContract
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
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
    private val lock = SessionLock()

    private val _preferences = MutableStateFlow(initialPreferences)
    val preferences: StateFlow<TtsPreferences> = _preferences.asStateFlow()

    private val _state = MutableStateFlow(TtsPlaybackState(speechRate = initialPreferences.speechRate))
    val state: StateFlow<TtsPlaybackState> = _state.asStateFlow()

    private var activeQueueJob: Job? = null
    private var activeSegmentChannel: Channel<ResponseSegmentContract>? = null
    private val stateListeners = mutableListOf<(TtsPlaybackState) -> Unit>()
    private val preferencesListeners = mutableListOf<(TtsPreferences) -> Unit>()

    internal fun addStateListener(listener: (TtsPlaybackState) -> Unit): () -> Unit {
        lock.withLock { stateListeners.add(listener) }
        return {
            lock.withLock { stateListeners.remove(listener) }
        }
    }

    internal fun addPreferencesListener(listener: (TtsPreferences) -> Unit): () -> Unit {
        lock.withLock { preferencesListeners.add(listener) }
        return {
            lock.withLock { preferencesListeners.remove(listener) }
        }
    }

    private fun updateState(transform: (TtsPlaybackState) -> TtsPlaybackState) {
        val (next, listeners) =
            lock.withLock {
                val updated = transform(_state.value)
                _state.value = updated
                updated to stateListeners.toList()
            }
        listeners.forEach { it(next) }
    }

    fun updatePreferences(
        speechRate: Float? = null,
        autoPlay: Boolean? = null,
        voiceForLanguage: Pair<LanguageCode, String?>? = null,
    ): TtsPreferences {
        val (updated, nextState, prefsListeners, stateListenersSnapshot) =
            lock.withLock {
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
                val nextPrefs =
                    current.copy(
                        speechRate = clampedRate,
                        autoPlay = autoPlay ?: current.autoPlay,
                        preferredVoices = nextVoices,
                    )
                _preferences.value = nextPrefs
                val stateAfter = _state.value.copy(speechRate = clampedRate)
                _state.value = stateAfter
                PrefsUpdate(nextPrefs, stateAfter, preferencesListeners.toList(), stateListeners.toList())
            }
        prefsListeners.forEach { it(updated) }
        stateListenersSnapshot.forEach { it(nextState) }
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

        val hasVoice = port.hasVoiceFor(segment.lang)
        val (rate, preferredVoice, nextState, listeners) =
            lock.withLock {
                val prefs = _preferences.value
                val effectiveRate =
                    (rateOverride ?: prefs.speechRate)
                        .coerceIn(TtsPreferences.MIN_SPEECH_RATE, TtsPreferences.MAX_SPEECH_RATE)
                val currentWarnings = _state.value.warnings
                val updatedWarnings =
                    if (!hasVoice && currentWarnings.none { it.language == segment.lang }) {
                        currentWarnings +
                            TtsWarning(
                                language = segment.lang,
                                message =
                                    "Thiết bị chưa cài giọng đọc ${
                                        WordwayDisplayLabels.languageNameVi(segment.lang)
                                    }. Đang dùng giọng mặc định.",
                            )
                    } else {
                        currentWarnings
                    }
                val updatedState =
                    _state.value.copy(
                        isSpeaking = true,
                        activeSegmentSeq = segment.seq,
                        activeLanguage = segment.lang,
                        speechRate = effectiveRate,
                        warnings = updatedWarnings,
                    )
                _state.value = updatedState
                SpeakDispatch(
                    rate = effectiveRate,
                    voiceId = prefs.preferredVoices[segment.lang],
                    state = updatedState,
                    listeners = stateListeners.toList(),
                )
            }
        listeners.forEach { it(nextState) }
        try {
            port.speak(
                text = text,
                language = segment.lang,
                speechRate = rate,
                voiceId = preferredVoice,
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
        val rate = if (slow) TtsPreferences.SLOW_SPEECH_RATE else lock.withLock { _preferences.value.speechRate }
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
        val rate = if (slow) TtsPreferences.SLOW_SPEECH_RATE else lock.withLock { _preferences.value.speechRate }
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
        val tokens = tokenizeForWordByWord(text = text, language = language)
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
     * Attaches non-blocking streaming auto-playback to Ask stream events so UI receives
     * [AskStreamEvent.ObjectDetected], [AskStreamEvent.TextDelta], [AskStreamEvent.Segment],
     * and [AskStreamEvent.CardCandidatesReady] immediately while segments play sequentially
     * in [playbackScope]. Queue creation and playback startup are deferred until Flow collection.
     */
    fun streamAndSpeakAsync(
        events: Flow<AskStreamEvent>,
        playbackScope: CoroutineScope,
    ): Flow<AskStreamEvent> =
        flow {
            val channel = Channel<ResponseSegmentContract>(capacity = STREAM_CHANNEL_CAPACITY)
            val (prevJob, prevChannel, createdJob) =
                lock.withLock {
                    val oldJob = activeQueueJob
                    val oldChannel = activeSegmentChannel
                    val nextJob =
                        playbackScope.launch(start = CoroutineStart.LAZY) {
                            for (segment in channel) {
                                speakSegment(segment)
                            }
                        }
                    activeSegmentChannel = channel
                    activeQueueJob = nextJob
                    Triple(oldJob, oldChannel, nextJob)
                }
            prevJob?.cancel()
            prevChannel?.close()
            createdJob.start()
            try {
                events.collect { event ->
                    if (event is AskStreamEvent.Segment && lock.withLock { _preferences.value.autoPlay }) {
                        channel.trySend(event.segment)
                    }
                    emit(event)
                }
            } finally {
                channel.close()
            }
        }

    fun stop() {
        val (prevJob, prevChannel) =
            lock.withLock {
                val oldJob = activeQueueJob
                val oldChannel = activeSegmentChannel
                activeQueueJob = null
                activeSegmentChannel = null
                oldJob to oldChannel
            }
        prevJob?.cancel()
        prevChannel?.close()
        port.stop()
        updateState {
            it.copy(
                isSpeaking = false,
                activeSegmentSeq = null,
                activeLanguage = null,
            )
        }
    }

    private data class PrefsUpdate(
        val preferences: TtsPreferences,
        val state: TtsPlaybackState,
        val prefsListeners: List<(TtsPreferences) -> Unit>,
        val stateListeners: List<(TtsPlaybackState) -> Unit>,
    )

    private data class SpeakDispatch(
        val rate: Float,
        val voiceId: String?,
        val state: TtsPlaybackState,
        val listeners: List<(TtsPlaybackState) -> Unit>,
    )

    companion object {
        private const val STREAM_CHANNEL_CAPACITY = 64
        private val CJK_PUNCTUATION =
            setOf(
                '。',
                '、',
                '！',
                '？',
                '，',
                '；',
                '：',
                '「',
                '」',
                '『',
                '』',
                '（',
                '）',
                '・',
                '.',
                ',',
                '!',
                '?',
                ';',
                ':',
                '(',
                ')',
                '[',
                ']',
                '"',
                '\'',
                '“',
                '”',
                '‘',
                '’',
            )

        internal fun tokenizeForWordByWord(
            text: String,
            language: LanguageCode,
        ): List<String> {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return emptyList()
            if (language != LanguageCode.JA && language != LanguageCode.ZH) {
                return trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
            }
            val result = mutableListOf<String>()
            val asciiBuffer = StringBuilder()

            fun flushAscii() {
                if (asciiBuffer.isNotEmpty()) {
                    result.add(asciiBuffer.toString())
                    asciiBuffer.clear()
                }
            }

            for (ch in trimmed) {
                when {
                    ch.isWhitespace() || ch in CJK_PUNCTUATION -> flushAscii()
                    ch.code < 128 && ch.isLetterOrDigit() -> asciiBuffer.append(ch)
                    else -> {
                        flushAscii()
                        result.add(ch.toString())
                    }
                }
            }
            flushAscii()
            return result
        }
    }
}
