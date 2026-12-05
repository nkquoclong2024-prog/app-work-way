package com.wordway.android.platform

import android.content.Context
import com.wordway.shared.core.engine.AppAttestationProvider
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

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
 * Platform App Attestation provider for Android `/api/cloud/v1` requests (ADR-0003).
 *
 * Resolution order:
 * 1. Optional Play Integrity token fetcher hook (production release builds).
 * 2. Optional `devAttestationSecret` HMAC-SHA256 signer (`ww-attest.<hex>`) matching
 *    `server/packages/cloud/src/security.ts` for staging / local integration testing.
 * 3. Fails closed (`null`) when neither is configured so unattested requests never hit Cloud.
 */
class AndroidAttestationProvider(
    private val playIntegrityTokenFetcher: (suspend (deviceId: String) -> String?)? = null,
    private val devAttestationSecret: String? = null,
) : AppAttestationProvider {
    override suspend fun attestationToken(deviceId: String): String? {
        val normalizedDeviceId = deviceId.trim()
        if (normalizedDeviceId.isEmpty()) return null

        val platformToken = playIntegrityTokenFetcher?.invoke(normalizedDeviceId)?.trim()
        if (!platformToken.isNullOrEmpty()) {
            return platformToken
        }

        val secret = devAttestationSecret?.trim().orEmpty()
        if (secret.isNotEmpty()) {
            return signHmacAttestationToken(normalizedDeviceId, secret)
        }

        return null
    }

    companion object {
        private const val HMAC_ALGORITHM = "HmacSHA256"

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
