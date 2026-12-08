package com.wordway.android.platform

import android.speech.SpeechRecognizer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidSpeechRecognizerAdapterTest {
    @Test
    fun resolvesOnDeviceSystemPermissionAndUnavailableStates() {
        assertEquals(
            SpeechRecognitionAvailability.ON_DEVICE_READY,
            SpeechDictationPolicy.resolveAvailability(
                hasRecordPermission = true,
                isOnDeviceAvailable = true,
                isSystemRecognitionAvailable = true,
            ),
        )
        assertEquals(
            SpeechRecognitionAvailability.SYSTEM_READY,
            SpeechDictationPolicy.resolveAvailability(
                hasRecordPermission = true,
                isOnDeviceAvailable = false,
                isSystemRecognitionAvailable = true,
            ),
        )
        assertEquals(
            SpeechRecognitionAvailability.PERMISSION_REQUIRED,
            SpeechDictationPolicy.resolveAvailability(
                hasRecordPermission = false,
                isOnDeviceAvailable = true,
                isSystemRecognitionAvailable = true,
            ),
        )
        assertEquals(
            SpeechRecognitionAvailability.UNAVAILABLE,
            SpeechDictationPolicy.resolveAvailability(
                hasRecordPermission = true,
                isOnDeviceAvailable = false,
                isSystemRecognitionAvailable = false,
            ),
        )
    }

    @Test
    fun fallsBackToMultimodalAudioWhenOfflineLanguageUnavailableAndNoPartialTranscript() {
        assertTrue(
            SpeechDictationPolicy.shouldFallbackToMultimodalAudio(
                errorCode = SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
                partialTranscript = "",
            ),
        )
        assertTrue(
            SpeechDictationPolicy.shouldFallbackToMultimodalAudio(
                errorCode = SpeechRecognizer.ERROR_NETWORK,
                partialTranscript = "   ",
            ),
        )
        // If partial transcript already captured the spoken question, prefer it over fallback audio
        assertFalse(
            SpeechDictationPolicy.shouldFallbackToMultimodalAudio(
                errorCode = SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                partialTranscript = "Cái cốc này tiếng Anh là gì",
            ),
        )
        // Permission and busy errors must NOT silently fall back to raw microphone recording
        assertFalse(
            SpeechDictationPolicy.shouldFallbackToMultimodalAudio(
                errorCode = SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
                partialTranscript = "",
            ),
        )
        assertFalse(
            SpeechDictationPolicy.shouldFallbackToMultimodalAudio(
                errorCode = SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                partialTranscript = "",
            ),
        )
    }

    @Test
    fun normalizesRmsDbAndSelectsBestTranscript() {
        assertEquals(0f, SpeechDictationPolicy.normalizeRmsDb(-5f))
        assertEquals(0f, SpeechDictationPolicy.normalizeRmsDb(Float.NaN))
        assertEquals(1f, SpeechDictationPolicy.normalizeRmsDb(14f))
        assertTrue(SpeechDictationPolicy.normalizeRmsDb(4f) in 0.45f..0.55f)

        assertEquals(
            "What is this?",
            SpeechDictationPolicy.selectBestTranscript(listOf("  ", "What is this?"), "What"),
        )
        assertEquals(
            "Cái này là gì",
            SpeechDictationPolicy.selectBestTranscript(emptyList(), "  Cái này là gì "),
        )
        assertNull(SpeechDictationPolicy.selectBestTranscript(null, "   "))
    }
}
