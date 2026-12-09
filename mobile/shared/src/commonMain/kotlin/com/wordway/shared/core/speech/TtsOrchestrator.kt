package com.wordway.shared.core.speech

import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.WordwayDisplayLabels
import com.wordway.shared.core.ask.SessionLock
import com.wordway.shared.core.engine.AskStreamEvent
import com.wordway.shared.core.engine.ResponseContract
import com.wordway.shared.core.engine.ResponseSegmentContract
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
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
    val isSynthesizing: Boolean = false,
    val activeUtteranceKey: String? = null,
)

/**
 * Streaming bilingual TTS orchestrator (PRD F-16..F-20, EC-09, AC-01.1, ADR-0014).
 * Enforces monotonic generation-token single-flight latest-wins cancellation across all screens,
 * coalesces duplicate taps on the active utterance, exposes synthesizing/speaking state for
 * speaker-button feedback, and degrades gracefully when a voice pack is missing.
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

    private var playbackGeneration: Long = 0L
    private var activePlaybackJob: Job? = null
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
                val current = _state.value
                val updated = transform(current)
                if (updated == current) {
                    null to emptyList()
                } else {
                    _state.value = updated
                    updated to stateListeners.toList()
                }
            }
        if (next != null) {
            listeners.forEach { it(next) }
        }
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
        val slow = rateOverride == TtsPreferences.SLOW_SPEECH_RATE
        val key = utteranceKey(text = text, language = segment.lang, slow = slow)
        val generation =
            claimPlaybackGeneration(
                utteranceKey = key,
                initialLanguage = segment.lang,
                initialSeq = segment.seq,
                markActiveImmediately = true,
            )
        runSingleFlight(generation) {
            speakSegmentForGeneration(
                generation = generation,
                segment = segment.copy(text = text),
                rateOverride = rateOverride,
                utteranceKey = key,
                clearOnFinish = false,
            )
        }
    }

    suspend fun replayResponse(
        response: ResponseContract,
        slow: Boolean = false,
    ) {
        val segments = response.segments.sortedBy { it.seq }.filter { it.text.isNotBlank() }
        if (segments.isEmpty()) return
        val rate = if (slow) TtsPreferences.SLOW_SPEECH_RATE else lock.withLock { _preferences.value.speechRate }
        val key = "response|${response.responseId}|$slow"
        val first = segments.first()
        val generation =
            claimPlaybackGeneration(
                utteranceKey = key,
                initialLanguage = first.lang,
                initialSeq = first.seq,
                markActiveImmediately = true,
            )
        runSingleFlight(generation) {
            for (segment in segments) {
                if (!isGenerationCurrent(generation)) break
                speakSegmentForGeneration(
                    generation = generation,
                    segment = segment,
                    rateOverride = rate,
                    utteranceKey = key,
                    clearOnFinish = false,
                )
            }
        }
    }

    suspend fun speakText(
        text: String,
        language: LanguageCode,
        slow: Boolean = false,
    ) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        val key = utteranceKey(text = cleaned, language = language, slow = slow)
        val shouldCoalesce =
            lock.withLock {
                val current = _state.value
                (current.isSpeaking || current.isSynthesizing) && current.activeUtteranceKey == key
            }
        if (shouldCoalesce) return

        val rate = if (slow) TtsPreferences.SLOW_SPEECH_RATE else lock.withLock { _preferences.value.speechRate }
        val generation =
            claimPlaybackGeneration(
                utteranceKey = key,
                initialLanguage = language,
                initialSeq = 0,
                markActiveImmediately = true,
            )
        runSingleFlight(generation) {
            speakSegmentForGeneration(
                generation = generation,
                segment =
                    ResponseSegmentContract(
                        seq = 0,
                        lang = language,
                        text = cleaned,
                    ),
                rateOverride = rate,
                utteranceKey = key,
                clearOnFinish = false,
            )
        }
    }

    suspend fun speakWordByWord(
        text: String,
        language: LanguageCode,
    ) {
        val tokens = tokenizeForWordByWord(text = text, language = language)
        if (tokens.isEmpty()) return
        val key = "words|${language.isoCode}|${text.trim()}"
        val generation =
            claimPlaybackGeneration(
                utteranceKey = key,
                initialLanguage = language,
                initialSeq = 0,
                markActiveImmediately = true,
            )
        runSingleFlight(generation) {
            tokens.forEachIndexed { idx, token ->
                if (!isGenerationCurrent(generation)) return@runSingleFlight
                speakSegmentForGeneration(
                    generation = generation,
                    segment =
                        ResponseSegmentContract(
                            seq = idx,
                            lang = language,
                            text = token,
                        ),
                    rateOverride = TtsPreferences.SLOW_SPEECH_RATE,
                    utteranceKey = key,
                    clearOnFinish = false,
                )
            }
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
            val streamGeneration =
                claimPlaybackGeneration(
                    utteranceKey = null,
                    initialLanguage = null,
                    initialSeq = null,
                    markActiveImmediately = false,
                )
            val createdJob =
                playbackScope.launch(start = CoroutineStart.LAZY) {
                    try {
                        for (segment in channel) {
                            if (!isGenerationCurrent(streamGeneration)) break
                            speakSegmentForGeneration(
                                generation = streamGeneration,
                                segment = segment,
                                rateOverride = null,
                                utteranceKey = "stream|$streamGeneration|${segment.seq}",
                                clearOnFinish = true,
                            )
                        }
                    } finally {
                        lock.withLock {
                            if (activeSegmentChannel === channel) {
                                activeSegmentChannel = null
                            }
                        }
                        clearPlaybackStateIfCurrent(streamGeneration)
                    }
                }
            val accepted =
                lock.withLock {
                    if (playbackGeneration == streamGeneration) {
                        activeSegmentChannel = channel
                        activeQueueJob = createdJob
                        true
                    } else {
                        false
                    }
                }
            if (accepted) {
                createdJob.invokeOnCompletion {
                    lock.withLock {
                        if (activeQueueJob === createdJob) {
                            activeQueueJob = null
                        }
                    }
                }
                createdJob.start()
            } else {
                channel.close()
                createdJob.cancel()
            }
            try {
                events.collect { event ->
                    if (event is AskStreamEvent.Segment &&
                        lock.withLock { _preferences.value.autoPlay && playbackGeneration == streamGeneration }
                    ) {
                        channel.trySend(event.segment)
                    }
                    emit(event)
                }
            } finally {
                channel.close()
            }
        }

    fun stop() {
        var stoppedGen = 0L
        val (prevPlayback, prevQueue, prevChannel) =
            lock.withLock {
                playbackGeneration += 1L
                stoppedGen = playbackGeneration
                val oldPlayback = activePlaybackJob
                val oldQueue = activeQueueJob
                val oldChannel = activeSegmentChannel
                activePlaybackJob = null
                activeQueueJob = null
                activeSegmentChannel = null
                Triple(oldPlayback, oldQueue, oldChannel)
            }
        prevPlayback?.cancel()
        prevQueue?.cancel()
        prevChannel?.close()
        port.stop()
        lock.withLock {
            if (playbackGeneration == stoppedGen) {
                updateState {
                    it.copy(
                        isSpeaking = false,
                        isSynthesizing = false,
                        activeSegmentSeq = null,
                        activeLanguage = null,
                        activeUtteranceKey = null,
                    )
                }
            }
        }
    }

    private fun isGenerationCurrent(generation: Long): Boolean = lock.withLock { playbackGeneration == generation }

    private fun claimPlaybackGeneration(
        utteranceKey: String?,
        initialLanguage: LanguageCode?,
        initialSeq: Int?,
        markActiveImmediately: Boolean,
    ): Long {
        val claimed =
            lock.withLock {
                val current = _state.value
                val wasActive =
                    activePlaybackJob?.isActive == true ||
                        activeQueueJob?.isActive == true ||
                        current.isSpeaking ||
                        current.isSynthesizing
                playbackGeneration += 1L
                val nextGen = playbackGeneration
                val oldPlayback = activePlaybackJob
                val oldQueue = activeQueueJob
                val oldChannel = activeSegmentChannel
                activePlaybackJob = null
                activeQueueJob = null
                activeSegmentChannel = null
                val (nextState, listeners) =
                    if (markActiveImmediately) {
                        val updated =
                            current.copy(
                                isSpeaking = true,
                                isSynthesizing = true,
                                activeSegmentSeq = initialSeq,
                                activeLanguage = initialLanguage,
                                activeUtteranceKey = utteranceKey,
                            )
                        _state.value = updated
                        if (updated != current) {
                            updated to stateListeners.toList()
                        } else {
                            null to emptyList()
                        }
                    } else {
                        null to emptyList()
                    }
                ClaimedGeneration(
                    generation = nextGen,
                    wasActive = wasActive,
                    previousPlaybackJob = oldPlayback,
                    previousQueueJob = oldQueue,
                    previousChannel = oldChannel,
                    stateToPublish = nextState,
                    listeners = listeners,
                )
            }

        claimed.previousPlaybackJob?.cancel()
        claimed.previousQueueJob?.cancel()
        claimed.previousChannel?.close()
        if (claimed.wasActive) {
            runCatching { port.stop() }
        }
        if (claimed.stateToPublish != null) {
            claimed.listeners.forEach { it(claimed.stateToPublish) }
        }
        return claimed.generation
    }

    private suspend fun runSingleFlight(
        generation: Long,
        block: suspend () -> Unit,
    ) {
        try {
            coroutineScope {
                val child = launch(start = CoroutineStart.LAZY) { block() }
                val accepted =
                    lock.withLock {
                        if (playbackGeneration == generation) {
                            activePlaybackJob = child
                            true
                        } else {
                            false
                        }
                    }
                if (!accepted) {
                    child.cancel()
                    return@coroutineScope
                }
                child.start()
                try {
                    child.join()
                } finally {
                    lock.withLock {
                        if (activePlaybackJob === child) {
                            activePlaybackJob = null
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            val superseded = lock.withLock { playbackGeneration != generation }
            if (!superseded) {
                runCatching { port.stop() }
            }
            if (!superseded || !currentCoroutineContext().isActive) {
                throw cancelled
            }
        } finally {
            clearPlaybackStateIfCurrent(generation)
        }
    }

    private suspend fun speakSegmentForGeneration(
        generation: Long,
        segment: ResponseSegmentContract,
        rateOverride: Float?,
        utteranceKey: String,
        clearOnFinish: Boolean,
    ) {
        val text = segment.text.trim()
        if (text.isEmpty() || !isGenerationCurrent(generation)) return

        val hasVoice = port.hasVoiceFor(segment.lang)
        val dispatch =
            lock.withLock {
                if (playbackGeneration != generation) {
                    return@withLock null
                }
                val prefs = _preferences.value
                val effectiveRate =
                    (rateOverride ?: prefs.speechRate)
                        .coerceIn(TtsPreferences.MIN_SPEECH_RATE, TtsPreferences.MAX_SPEECH_RATE)
                val current = _state.value
                val updatedWarnings =
                    if (!hasVoice && current.warnings.none { it.language == segment.lang }) {
                        current.warnings +
                            TtsWarning(
                                language = segment.lang,
                                message =
                                    "Thiết bị chưa cài giọng đọc ${
                                        WordwayDisplayLabels.languageNameVi(segment.lang)
                                    }. Đang dùng giọng mặc định.",
                            )
                    } else {
                        current.warnings
                    }
                val updatedState =
                    current.copy(
                        isSpeaking = true,
                        isSynthesizing = true,
                        activeSegmentSeq = segment.seq,
                        activeLanguage = segment.lang,
                        activeUtteranceKey = utteranceKey,
                        speechRate = effectiveRate,
                        warnings = updatedWarnings,
                    )
                val changed = updatedState != current
                _state.value = updatedState
                SpeakDispatch(
                    rate = effectiveRate,
                    voiceId = prefs.preferredVoices[segment.lang],
                    state = if (changed) updatedState else null,
                    listeners = if (changed) stateListeners.toList() else emptyList(),
                )
            } ?: return

        if (dispatch.state != null) {
            dispatch.listeners.forEach { it(dispatch.state) }
        }
        if (!isGenerationCurrent(generation)) return

        try {
            port.speak(
                text = text,
                language = segment.lang,
                speechRate = dispatch.rate,
                voiceId = dispatch.voiceId,
            )
        } finally {
            if (clearOnFinish) {
                clearPlaybackStateIfCurrent(generation)
            }
        }
    }

    private fun clearPlaybackStateIfCurrent(generation: Long) {
        val (next, listeners) =
            lock.withLock {
                if (playbackGeneration != generation) {
                    return@withLock null to emptyList()
                }
                val current = _state.value
                val cleared =
                    current.copy(
                        isSpeaking = false,
                        isSynthesizing = false,
                        activeSegmentSeq = null,
                        activeLanguage = null,
                        activeUtteranceKey = null,
                    )
                if (cleared == current) {
                    return@withLock null to emptyList()
                }
                _state.value = cleared
                cleared to stateListeners.toList()
            }
        if (next != null) {
            listeners.forEach { it(next) }
        }
    }

    private data class ClaimedGeneration(
        val generation: Long,
        val wasActive: Boolean,
        val previousPlaybackJob: Job?,
        val previousQueueJob: Job?,
        val previousChannel: Channel<ResponseSegmentContract>?,
        val stateToPublish: TtsPlaybackState?,
        val listeners: List<(TtsPlaybackState) -> Unit>,
    )

    private data class PrefsUpdate(
        val preferences: TtsPreferences,
        val state: TtsPlaybackState,
        val prefsListeners: List<(TtsPreferences) -> Unit>,
        val stateListeners: List<(TtsPlaybackState) -> Unit>,
    )

    private data class SpeakDispatch(
        val rate: Float,
        val voiceId: String?,
        val state: TtsPlaybackState?,
        val listeners: List<(TtsPlaybackState) -> Unit>,
    )

    companion object {
        private const val STREAM_CHANNEL_CAPACITY = 64

        fun utteranceKey(
            text: String,
            language: LanguageCode,
            slow: Boolean = false,
        ): String = "${language.isoCode}|$slow|${text.trim()}"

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
