package com.wordway.android.platform

import android.speech.SpeechRecognizer
import com.wordway.shared.core.LanguageCode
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

    @Test
    fun `port adapter checks per-language on-device and network ASR readiness honestly`() {
        fun bridge(
            availability: SpeechRecognitionAvailability,
            onDevice: Boolean,
            online: Boolean,
            defaultLang: LanguageCode? = LanguageCode.VI,
        ): SpeechDictationBridge =
            object : SpeechDictationBridge {
                override fun currentAvailability(): SpeechRecognitionAvailability = availability

                override fun isOnDeviceRecognitionAvailable(): Boolean = onDevice

                override fun isNetworkConnected(): Boolean = online

                override fun deviceDefaultLanguage(): LanguageCode? = defaultLang

                override fun startListening(
                    localeTag: String,
                    onPartial: (String) -> Unit,
                    onRmsChanged: (Float) -> Unit,
                    onResult: (SpeechDictationResult) -> Unit,
                ): Boolean = false

                override fun stopListening() = Unit

                override fun cancel() = Unit
            }

        // Offline phone with VI system locale + OS on-device ASR -> ready for VI, NOT falsely ready for EN/JA/KO/FR
        val offlineOnDeviceVi =
            AndroidSpeechRecognizerPortAdapter(
                bridge(
                    availability = SpeechRecognitionAvailability.ON_DEVICE_READY,
                    onDevice = true,
                    online = false,
                    defaultLang = LanguageCode.VI,
                ),
            )
        assertTrue(offlineOnDeviceVi.isAvailable(LanguageCode.VI))
        assertFalse(offlineOnDeviceVi.isAvailable(LanguageCode.EN))
        assertFalse(offlineOnDeviceVi.isAvailable(LanguageCode.JA))
        assertFalse(offlineOnDeviceVi.isAvailable(LanguageCode.KO))
        assertFalse(offlineOnDeviceVi.isAvailable(LanguageCode.FR))

        // SYSTEM_READY offline (no on-device, no network) -> unavailable for all languages
        val offlineSystemOnly =
            AndroidSpeechRecognizerPortAdapter(
                bridge(
                    availability = SpeechRecognitionAvailability.SYSTEM_READY,
                    onDevice = false,
                    online = false,
                ),
            )
        assertFalse(offlineSystemOnly.isAvailable(LanguageCode.VI))
        assertFalse(offlineSystemOnly.isAvailable(LanguageCode.EN))

        // SYSTEM_READY online -> available when network is connected
        val onlineSystem =
            AndroidSpeechRecognizerPortAdapter(
                bridge(
                    availability = SpeechRecognitionAvailability.SYSTEM_READY,
                    onDevice = false,
                    online = true,
                ),
            )
        assertTrue(onlineSystem.isAvailable(LanguageCode.EN))
        assertTrue(onlineSystem.isAvailable(LanguageCode.JA))

        // Permission denied / unavailable -> always false even online
        val deniedOnline =
            AndroidSpeechRecognizerPortAdapter(
                bridge(
                    availability = SpeechRecognitionAvailability.PERMISSION_REQUIRED,
                    onDevice = true,
                    online = true,
                ),
            )
        assertFalse(deniedOnline.isAvailable(LanguageCode.VI))
        assertFalse(deniedOnline.isAvailable(LanguageCode.EN))

        // OFFLINE ProcessingMode (requireOnDeviceOnly = true) MUST NOT return true solely because Wi-Fi is on
        val offlineModeOnWifi =
            AndroidSpeechRecognizerPortAdapter(
                object : SpeechDictationBridge {
                    override fun currentAvailability(): SpeechRecognitionAvailability =
                        SpeechRecognitionAvailability.ON_DEVICE_READY

                    override fun isOnDeviceRecognitionAvailable(): Boolean = true

                    override fun isNetworkConnected(): Boolean = true

                    override fun requireOnDeviceOnly(): Boolean = true

                    override fun deviceDefaultLanguage(): LanguageCode = LanguageCode.VI

                    override fun startListening(
                        localeTag: String,
                        onPartial: (String) -> Unit,
                        onRmsChanged: (Float) -> Unit,
                        onResult: (SpeechDictationResult) -> Unit,
                    ): Boolean = true

                    override fun stopListening() = Unit

                    override fun cancel() = Unit
                },
            )
        assertTrue(offlineModeOnWifi.isAvailable(LanguageCode.VI))
        assertFalse(offlineModeOnWifi.isAvailable(LanguageCode.EN))
        assertFalse(offlineModeOnWifi.isAvailable(LanguageCode.JA))
    }
}
