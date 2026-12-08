package com.wordway.android.platform

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.wordway.shared.core.moments.MomentsSessionTokens
import com.wordway.shared.core.moments.SecureTokenStoragePort
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.InvalidAlgorithmParameterException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface KeystoreSecretKeyProvider {
    fun getOrCreateKey(): SecretKey

    fun getExistingKey(): SecretKey?

    fun deleteKey()
}

interface TokenCiphertextStore {
    fun getString(key: String): String?

    fun putString(
        key: String,
        value: String,
    )

    fun remove(key: String)
}

internal class AndroidKeyStoreSecretKeyProvider(
    private val keyAlias: String,
) : KeystoreSecretKeyProvider {
    override fun getOrCreateKey(): SecretKey {
        getExistingKey()?.let { return it }
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE_PROVIDER)
        val spec =
            KeyGenParameterSpec
                .Builder(
                    keyAlias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(AES_KEY_BITS)
                .setRandomizedEncryptionRequired(false)
                .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    override fun getExistingKey(): SecretKey? =
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply { load(null) }
            keyStore.getKey(keyAlias, null) as? SecretKey
        }.getOrNull()

    override fun deleteKey() {
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply { load(null) }
            if (keyStore.containsAlias(keyAlias)) {
                keyStore.deleteEntry(keyAlias)
            }
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val AES_KEY_BITS = 256
    }
}

internal class SharedPrefsTokenCiphertextStore(
    context: Context,
    prefsName: String,
) : TokenCiphertextStore {
    private val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(
        key: String,
        value: String,
    ) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}

/**
 * Hardware-backed [SecureTokenStoragePort] encrypting Moments bearer and refresh tokens
 * with `AndroidKeyStore` AES-256-GCM (random 12-byte IV per write, 128-bit auth tag) into
 * private non-backed-up `SharedPreferences` (ADR-0009).
 */
class AndroidKeystoreTokenStorage(
    private val secretKeyProvider: KeystoreSecretKeyProvider,
    private val ciphertextStore: TokenCiphertextStore,
    private val ivGenerator: () -> ByteArray = ::generateRandomGcmIv,
) : SecureTokenStoragePort {
    constructor(
        context: Context,
        keyAlias: String = DEFAULT_KEY_ALIAS,
        prefsName: String = DEFAULT_PREFS_NAME,
    ) : this(
        secretKeyProvider = AndroidKeyStoreSecretKeyProvider(keyAlias),
        ciphertextStore = SharedPrefsTokenCiphertextStore(context.applicationContext, prefsName),
    )

    private val lock = Any()

    override fun read(): MomentsSessionTokens? =
        synchronized(lock) {
            val encoded = ciphertextStore.getString(KEY_ENCRYPTED_SESSION)?.trim()
            if (encoded.isNullOrEmpty()) return null
            val decrypted =
                runCatching {
                    decryptPayload(encoded)
                }.getOrNull()
            if (decrypted == null) {
                ciphertextStore.remove(KEY_ENCRYPTED_SESSION)
            }
            decrypted
        }

    override fun write(tokens: MomentsSessionTokens) {
        synchronized(lock) {
            val accessToken = tokens.accessToken.trim()
            if (accessToken.isEmpty()) {
                ciphertextStore.remove(KEY_ENCRYPTED_SESSION)
                return
            }
            val refreshToken = tokens.refreshToken?.trim()?.takeIf { it.isNotEmpty() }
            val plaintext = encodeTokensJson(accessToken = accessToken, refreshToken = refreshToken)

            val encrypted =
                runCatching {
                    encryptPayload(plaintext = plaintext, key = secretKeyProvider.getOrCreateKey())
                }.recoverCatching {
                    secretKeyProvider.deleteKey()
                    encryptPayload(plaintext = plaintext, key = secretKeyProvider.getOrCreateKey())
                }.getOrNull()

            if (encrypted != null) {
                ciphertextStore.putString(KEY_ENCRYPTED_SESSION, encrypted)
            } else {
                ciphertextStore.remove(KEY_ENCRYPTED_SESSION)
            }
        }
    }

    override fun clear() {
        synchronized(lock) {
            ciphertextStore.remove(KEY_ENCRYPTED_SESSION)
        }
    }

    private fun encryptPayload(
        plaintext: ByteArray,
        key: SecretKey,
    ): String {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        val iv =
            try {
                val candidateIv = ivGenerator()
                require(candidateIv.size == GCM_IV_LENGTH_BYTES) { "GCM IV must be 12 bytes" }
                cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, candidateIv))
                candidateIv
            } catch (_: InvalidAlgorithmParameterException) {
                cipher.init(Cipher.ENCRYPT_MODE, key)
                val generatedIv = cipher.iv
                require(generatedIv != null && generatedIv.size == GCM_IV_LENGTH_BYTES) {
                    "Keystore-generated GCM IV must be 12 bytes"
                }
                generatedIv
            }
        val ciphertext = cipher.doFinal(plaintext)
        val combined = ByteArray(iv.size + ciphertext.size)
        iv.copyInto(combined, destinationOffset = 0)
        ciphertext.copyInto(combined, destinationOffset = iv.size)
        return "$PAYLOAD_VERSION_PREFIX${Base64.getEncoder().encodeToString(combined)}"
    }

    private fun decryptPayload(encoded: String): MomentsSessionTokens? {
        if (!encoded.startsWith(PAYLOAD_VERSION_PREFIX)) return null
        val payloadBase64 = encoded.removePrefix(PAYLOAD_VERSION_PREFIX)
        val combined = Base64.getDecoder().decode(payloadBase64)
        if (combined.size <= GCM_IV_LENGTH_BYTES + GCM_TAG_LENGTH_BYTES) return null

        val key = secretKeyProvider.getExistingKey() ?: return null
        val iv = combined.copyOfRange(0, GCM_IV_LENGTH_BYTES)
        val ciphertext = combined.copyOfRange(GCM_IV_LENGTH_BYTES, combined.size)

        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        val plaintextBytes = cipher.doFinal(ciphertext)
        return decodeTokensJson(plaintextBytes)
    }

    private fun encodeTokensJson(
        accessToken: String,
        refreshToken: String?,
    ): ByteArray {
        val obj =
            buildJsonObject {
                put(JSON_ACCESS_TOKEN, accessToken)
                if (refreshToken != null) {
                    put(JSON_REFRESH_TOKEN, refreshToken)
                }
            }
        return obj.toString().toByteArray(Charsets.UTF_8)
    }

    private fun decodeTokensJson(bytes: ByteArray): MomentsSessionTokens? {
        val jsonObject = Json.parseToJsonElement(String(bytes, Charsets.UTF_8)).jsonObject
        val accessToken =
            jsonObject[JSON_ACCESS_TOKEN]
                ?.jsonPrimitive
                ?.contentOrNull
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
        val refreshToken =
            jsonObject[JSON_REFRESH_TOKEN]
                ?.jsonPrimitive
                ?.contentOrNull
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        return MomentsSessionTokens(accessToken = accessToken, refreshToken = refreshToken)
    }

    companion object {
        const val DEFAULT_KEY_ALIAS = "wordway_moments_session_aes256_gcm_v1"
        const val DEFAULT_PREFS_NAME = "wordway_moments_secure_tokens"
        const val KEY_ENCRYPTED_SESSION = "moments_session_v1"

        private const val PAYLOAD_VERSION_PREFIX = "v1:"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val GCM_TAG_LENGTH_BYTES = GCM_TAG_LENGTH_BITS / 8
        private const val JSON_ACCESS_TOKEN = "accessToken"
        private const val JSON_REFRESH_TOKEN = "refreshToken"

        private val secureRandom = SecureRandom()

        internal fun generateRandomGcmIv(): ByteArray =
            ByteArray(GCM_IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
    }
}
