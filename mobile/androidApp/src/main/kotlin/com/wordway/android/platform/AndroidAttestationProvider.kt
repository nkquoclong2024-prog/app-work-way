package com.wordway.android.platform

import android.content.Context
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.IntegrityTokenRequest
import com.wordway.android.BuildConfig
import com.wordway.shared.core.engine.AppAttestationProvider
import com.wordway.shared.core.engine.CloudEngine
import kotlinx.coroutines.suspendCancellableCoroutine
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume

/**
 * Anonymous installation-scoped `X-Device-Id` persisted strictly on-device (never linked
 * to any Moments Account, per ADR-0003).
 */
class AndroidDeviceIdStore(
    private val context: Context,
) {
    fun getOrCreateDeviceId(): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_DEVICE_ID, null)?.trim()
        if (!existing.isNullOrEmpty()) {
            return existing
        }
        val created = UUID.randomUUID().toString()
        prefs.edit().putString(KEY_DEVICE_ID, created).apply()
        return created
    }

    companion object {
        private const val PREFS_NAME = "wordway_device_identity"
        private const val KEY_DEVICE_ID = "anonymous_device_id"
    }
}

/**
 * Bridge seam requesting a Google Play Integrity token bound to a deterministic
 * SHA-256 base64url nonce derived from the anonymous `X-Device-Id` (ADR-0003).
 */
interface PlayIntegrityTokenBridge {
    suspend fun requestIntegrityToken(
        deviceId: String,
        requestNonce: String,
    ): String?
}

/**
 * Invokes Google Play Integrity (`com.google.android.play:integrity`) directly to obtain
 * an attested token bound to the device's SHA-256 base64url nonce (ADR-0003).
 * Returns `null` cleanly on devices without Play Services so Release builds fail closed.
 */
class GooglePlayIntegritySdkBridge(
    private val context: Context,
    private val cloudProjectNumber: Long? = null,
) : PlayIntegrityTokenBridge {
    override suspend fun requestIntegrityToken(
        deviceId: String,
        requestNonce: String,
    ): String? {
        val trimmedNonce = requestNonce.trim()
        if (trimmedNonce.isEmpty()) return null

        val task =
            runCatching {
                val integrityManager = IntegrityManagerFactory.create(context.applicationContext)
                val requestBuilder = IntegrityTokenRequest.builder().setNonce(trimmedNonce)
                cloudProjectNumber?.takeIf { it > 0L }?.let { projectNum ->
                    requestBuilder.setCloudProjectNumber(projectNum)
                }
                integrityManager.requestIntegrityToken(requestBuilder.build())
            }.getOrNull() ?: return null

        return suspendCancellableCoroutine { continuation ->
            task
                .addOnSuccessListener { response ->
                    val token = response?.token()?.trim()?.takeIf { it.isNotEmpty() }
                    if (continuation.isActive) {
                        continuation.resume(token)
                    }
                }.addOnFailureListener {
                    if (continuation.isActive) {
                        continuation.resume(null)
                    }
                }.addOnCanceledListener {
                    if (continuation.isActive) {
                        continuation.resume(null)
                    }
                }
        }
    }
}

/**
 * Production Android App Attestation provider for `/api/cloud/v1` (ADR-0003).
 *
 * Resolution order:
 * 1. Invokes [playIntegrityBridge] (Google Play Integrity SDK or custom provider) with a
 *    SHA-256 base64url nonce bound to `X-Device-Id`.
 * 2. Falls back to staging HMAC-SHA256 (`ww-attest.<hex>`) ONLY when [isDebugBuild] is `true`
 *    AND [devAttestationSecret] (`WORDWAY_ATTESTATION_SECRET_DEV`) is explicitly configured.
 * 3. Fails closed (`null`) in release builds whenever Play Integrity is unavailable so unattested
 *    binaries never reach Cloud GPU inference.
 */
class AndroidPlayIntegrityProvider(
    private val playIntegrityBridge: PlayIntegrityTokenBridge? = null,
    private val devAttestationSecret: String? = null,
    private val isDebugBuild: Boolean = BuildConfig.DEBUG,
) : AppAttestationProvider {
    val attestationPlatform: String = CloudEngine.ATTESTATION_PLATFORM_ANDROID

    override suspend fun attestationToken(deviceId: String): String? {
        val normalizedDeviceId = deviceId.trim()
        if (normalizedDeviceId.isEmpty()) return null

        val nonce = computeDeviceBoundNonce(normalizedDeviceId)
        val platformToken =
            runCatching {
                playIntegrityBridge?.requestIntegrityToken(
                    deviceId = normalizedDeviceId,
                    requestNonce = nonce,
                )
            }.getOrNull()?.trim()
        if (!platformToken.isNullOrEmpty()) {
            return platformToken
        }

        // Release builds unconditionally fail closed when Play Integrity is unavailable (ADR-0003).
        if (!isDebugBuild) {
            return null
        }

        val secret = devAttestationSecret?.trim().orEmpty()
        if (secret.isNotEmpty()) {
            return signHmacAttestationToken(normalizedDeviceId, secret)
        }

        return null
    }

    companion object {
        private const val HMAC_ALGORITHM = "HmacSHA256"

        /**
         * Computes `base64url(SHA-256(normalizedDeviceId))` matching
         * `isPlayIntegrityNonceBoundToDevice` in `server/packages/cloud/src/security.ts`.
         */
        fun computeDeviceBoundNonce(deviceId: String): String {
            val payload = deviceId.trim().lowercase().toByteArray(Charsets.UTF_8)
            val digest = MessageDigest.getInstance("SHA-256").digest(payload)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }

        fun signHmacAttestationToken(
            deviceId: String,
            secret: String,
        ): String {
            val mac = Mac.getInstance(HMAC_ALGORITHM)
            mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), HMAC_ALGORITHM))
            val payload = deviceId.trim().lowercase().toByteArray(Charsets.UTF_8)
            val digest = mac.doFinal(payload)
            val hex = digest.joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xFF) }
            return "ww-attest.$hex"
        }
    }
}

/**
 * Backward-compatible convenience wrapper delegating to [AndroidPlayIntegrityProvider].
 */
class AndroidAttestationProvider(
    playIntegrityTokenFetcher: (suspend (deviceId: String) -> String?)? = null,
    devAttestationSecret: String? = null,
    isDebugBuild: Boolean = BuildConfig.DEBUG,
) : AppAttestationProvider {
    private val delegate =
        AndroidPlayIntegrityProvider(
            playIntegrityBridge =
                playIntegrityTokenFetcher?.let { fetcher ->
                    object : PlayIntegrityTokenBridge {
                        override suspend fun requestIntegrityToken(
                            deviceId: String,
                            requestNonce: String,
                        ): String? = fetcher(deviceId)
                    }
                },
            devAttestationSecret = devAttestationSecret,
            isDebugBuild = isDebugBuild,
        )

    val attestationPlatform: String = delegate.attestationPlatform

    override suspend fun attestationToken(deviceId: String): String? = delegate.attestationToken(deviceId)

    companion object {
        fun signHmacAttestationToken(
            deviceId: String,
            secret: String,
        ): String = AndroidPlayIntegrityProvider.signHmacAttestationToken(deviceId, secret)
    }
}
