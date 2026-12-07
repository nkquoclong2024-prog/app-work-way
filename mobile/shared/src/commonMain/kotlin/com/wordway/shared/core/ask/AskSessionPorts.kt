package com.wordway.shared.core.ask

/**
 * Output of on-device subject segmentation producing a transparent die-cut [ObjectSticker] PNG.
 */
data class ObjectStickerResult(
    val stickerUri: String?,
    val usedOnDeviceSegmenter: Boolean = false,
    val foregroundCoverage: Float = 0f,
)

/**
 * Platform port satisfied by Android MediaPipe MagicTouch, iOS Vision Foreground Instance Mask,
 * and deterministic JVM test doubles.
 */
interface ObjectCutoutPort {
    suspend fun segmentToSticker(
        sourcePhotoUri: String,
        tapNormalizedX: Float = 0.5f,
        tapNormalizedY: Float = 0.5f,
        batterySaver: Boolean = false,
    ): ObjectStickerResult
}

object NoOpObjectCutoutPort : ObjectCutoutPort {
    override suspend fun segmentToSticker(
        sourcePhotoUri: String,
        tapNormalizedX: Float,
        tapNormalizedY: Float,
        batterySaver: Boolean,
    ): ObjectStickerResult = ObjectStickerResult(stickerUri = null)
}

/**
 * Narrow connectivity probe so [AskSession] decides whether Cloud Asks queue locally offline
 * without UI views hardcoding `isOffline = false`.
 */
interface ConnectivityPort {
    fun isOffline(): Boolean
}

object AlwaysOnlineConnectivityPort : ConnectivityPort {
    override fun isOffline(): Boolean = false
}
