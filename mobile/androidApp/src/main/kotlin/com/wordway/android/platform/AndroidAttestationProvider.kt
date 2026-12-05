package com.wordway.android.platform

import android.content.Context
import com.wordway.android.BuildConfig
import com.wordway.shared.core.engine.AppAttestationProvider
import com.wordway.shared.core.engine.CloudEngine
import kotlinx.coroutines.suspendCancellableCoroutine
import java.lang.reflect.Proxy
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
 * Invokes Google Play Integrity (`com.google.android.play.core.integrity.IntegrityManagerFactory`)
 * whenever the Play Integrity SDK is linked in the APK/AAB, returning `null` cleanly otherwise.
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
                val factoryClass = Class.forName(INTEGRITY_MANAGER_FACTORY_CLASS)
                val createMethod = factoryClass.getMethod("create", Context::class.java)
                val integrityManager = createMethod.invoke(null, context.applicationContext) ?: return null

                val requestClass = Class.forName(INTEGRITY_TOKEN_REQUEST_CLASS)
                val builder = requestClass.getMethod("builder").invoke(null) ?: return null
                builder.javaClass.getMethod("setNonce", String::class.java).invoke(builder, trimmedNonce)
                cloudProjectNumber?.let { projectNum ->
                    runCatching {
                        builder.javaClass
                            .getMethod("setCloudProjectNumber", Long::class.javaPrimitiveType)
                            .invoke(builder, projectNum)
                    }
                }
                val tokenRequest = builder.javaClass.getMethod("build").invoke(builder) ?: return null
                val requestMethod =
                    integrityManager.javaClass.getMethod("requestIntegrityToken", requestClass)
                requestMethod.invoke(integrityManager, tokenRequest)
            }.getOrNull() ?: return null

        return awaitPlayServicesTaskToken(task)
    }

    private suspend fun awaitPlayServicesTaskToken(task: Any): String? =
        suspendCancellableCoroutine { continuation ->
            val registered =
                runCatching {
                    val onSuccessClass = Class.forName(GMS_ON_SUCCESS_LISTENER_CLASS)
                    val onFailureClass = Class.forName(GMS_ON_FAILURE_LISTENER_CLASS)
                    val onCanceledClass = Class.forName(GMS_ON_CANCELED_LISTENER_CLASS)
                    val loader = task.javaClass.classLoader

                    val successProxy =
                        Proxy.newProxyInstance(loader, arrayOf(onSuccessClass)) { _, method, args ->
                            if (method.name == "onSuccess") {
                                val response = args?.firstOrNull()
                                val token =
                                    runCatching {
                                        response
                                            ?.javaClass
                                            ?.getMethod("token")
                                            ?.invoke(response) as? String
                                    }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                                if (continuation.isActive) {
                                    continuation.resume(token)
                                }
                            }
                            null
                        }
                    val failureProxy =
                        Proxy.newProxyInstance(loader, arrayOf(onFailureClass)) { _, method, _ ->
                            if (method.name == "onFailure" && continuation.isActive) {
                                continuation.resume(null)
                            }
                            null
                        }
                    val canceledProxy =
                        Proxy.newProxyInstance(loader, arrayOf(onCanceledClass)) { _, method, _ ->
                            if (method.name == "onCanceled" && continuation.isActive) {
                                continuation.resume(null)
                            }
                            null
                        }

                    task.javaClass.getMethod("addOnSuccessListener", onSuccessClass).invoke(task, successProxy)
                    task.javaClass.getMethod("addOnFailureListener", onFailureClass).invoke(task, failureProxy)
                    task.javaClass.getMethod("addOnCanceledListener", onCanceledClass).invoke(task, canceledProxy)
                    true
                }.getOrDefault(false)

            if (!registered && continuation.isActive) {
                continuation.resume(null)
            }
        }

    companion object {
        private const val INTEGRITY_MANAGER_FACTORY_CLASS =
            "com.google.android.play.core.integrity.IntegrityManagerFactory"
        private const val INTEGRITY_TOKEN_REQUEST_CLASS =
            "com.google.android.play.core.integrity.IntegrityTokenRequest"
        private const val GMS_ON_SUCCESS_LISTENER_CLASS = "com.google.android.gms.tasks.OnSuccessListener"
        private const val GMS_ON_FAILURE_LISTENER_CLASS = "com.google.android.gms.tasks.OnFailureListener"
        private const val GMS_ON_CANCELED_LISTENER_CLASS = "com.google.android.gms.tasks.OnCanceledListener"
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
