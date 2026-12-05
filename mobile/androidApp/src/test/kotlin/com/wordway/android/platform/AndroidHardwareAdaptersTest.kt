package com.wordway.android.platform

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AndroidHardwareAdaptersTest {
    @Test
    fun `resolveCameraAvailability returns UNAVAILABLE when hardware absent or CameraX bind fails`() {
        assertEquals(
            CameraAvailabilityState.UNAVAILABLE,
            CameraFallbackPolicy.resolveAvailability(
                hasPermission = true,
                hasCameraHardware = false,
                permissionPreviouslyRequested = false,
                bindFailed = false,
            ),
        )
        assertEquals(
            CameraAvailabilityState.UNAVAILABLE,
            CameraFallbackPolicy.resolveAvailability(
                hasPermission = true,
                hasCameraHardware = true,
                permissionPreviouslyRequested = true,
                bindFailed = true,
            ),
        )
    }

    @Test
    fun `resolveCameraAvailability distinguishes PERMISSION_REQUIRED, PERMISSION_DENIED, and LIVE_READY`() {
        assertEquals(
            CameraAvailabilityState.PERMISSION_REQUIRED,
            CameraFallbackPolicy.resolveAvailability(
                hasPermission = false,
                hasCameraHardware = true,
                permissionPreviouslyRequested = false,
                bindFailed = false,
            ),
        )
        assertEquals(
            CameraAvailabilityState.PERMISSION_DENIED,
            CameraFallbackPolicy.resolveAvailability(
                hasPermission = false,
                hasCameraHardware = true,
                permissionPreviouslyRequested = true,
                bindFailed = false,
            ),
        )
        assertEquals(
            CameraAvailabilityState.LIVE_READY,
            CameraFallbackPolicy.resolveAvailability(
                hasPermission = true,
                hasCameraHardware = true,
                permissionPreviouslyRequested = true,
                bindFailed = false,
            ),
        )
    }

    @Test
    fun `buildWavHeader writes standard 44-byte RIFF WAVE PCM header matching payload length`() {
        val pcmBytes = 32_000 // 1 second of 16kHz 16-bit mono PCM
        val header = WavPcmEncoder.buildWavHeader(pcmDataSizeBytes = pcmBytes)

        assertEquals(44, header.size)
        assertEquals("RIFF", header.copyOfRange(0, 4).decodeToString())
        assertEquals("WAVE", header.copyOfRange(8, 12).decodeToString())
        assertEquals("fmt ", header.copyOfRange(12, 16).decodeToString())
        assertEquals("data", header.copyOfRange(36, 40).decodeToString())

        // Little-endian RIFF chunk size = 36 + pcmBytes
        val riffChunkSize = readLeInt(header, 4)
        assertEquals(36 + pcmBytes, riffChunkSize)
        // Little-endian data subchunk size = pcmBytes
        val dataChunkSize = readLeInt(header, 40)
        assertEquals(pcmBytes, dataChunkSize)
    }

    @Test
    fun `computeNormalizedAmplitude returns 0 for silence and stays bounded in 0-1 for loud speech`() {
        val silence = ShortArray(256) { 0 }
        assertEquals(0f, WavPcmEncoder.computeNormalizedAmplitude(silence, silence.size))

        val moderateSpeech = ShortArray(256) { idx -> if (idx % 2 == 0) 6000 else -6000 }
        val modLevel = WavPcmEncoder.computeNormalizedAmplitude(moderateSpeech, moderateSpeech.size)
        assertTrue(modLevel > 0.15f && modLevel < 0.85f, "Expected moderate amplitude, got $modLevel")

        val clipping = ShortArray(256) { Short.MAX_VALUE }
        val maxLevel = WavPcmEncoder.computeNormalizedAmplitude(clipping, clipping.size)
        assertEquals(1f, maxLevel)
    }

    @Test
    fun `resolveAudioAvailability handles missing mic, denied permission, and runtime init failure`() {
        assertEquals(
            AudioCaptureAvailability.UNAVAILABLE,
            WavPcmEncoder.resolveAudioAvailability(
                hasPermission = true,
                hasMicrophoneHardware = false,
                initFailed = false,
            ),
        )
        assertEquals(
            AudioCaptureAvailability.PERMISSION_REQUIRED,
            WavPcmEncoder.resolveAudioAvailability(
                hasPermission = false,
                hasMicrophoneHardware = true,
                initFailed = false,
            ),
        )
        assertEquals(
            AudioCaptureAvailability.UNAVAILABLE,
            WavPcmEncoder.resolveAudioAvailability(
                hasPermission = true,
                hasMicrophoneHardware = true,
                initFailed = true,
            ),
        )
        assertEquals(
            AudioCaptureAvailability.READY,
            WavPcmEncoder.resolveAudioAvailability(
                hasPermission = true,
                hasMicrophoneHardware = true,
                initFailed = false,
            ),
        )
    }

    private fun readLeInt(
        bytes: ByteArray,
        offset: Int,
    ): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
