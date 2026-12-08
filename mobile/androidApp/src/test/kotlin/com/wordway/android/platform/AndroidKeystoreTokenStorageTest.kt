package com.wordway.android.platform

import com.wordway.shared.core.moments.MomentsSessionTokens
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidKeystoreTokenStorageTest {
    private class InMemorySecretKeyProvider(
        private var key: SecretKey? = generateAes256Key(),
    ) : KeystoreSecretKeyProvider {
        override fun getOrCreateKey(): SecretKey = key ?: generateAes256Key().also { key = it }

        override fun getExistingKey(): SecretKey? = key

        override fun deleteKey() {
            key = null
        }

        fun replaceKey(next: SecretKey?) {
            key = next
        }

        companion object {
            fun generateAes256Key(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        }
    }

    private class InMemoryCiphertextStore : TokenCiphertextStore {
        val values = linkedMapOf<String, String>()

        override fun getString(key: String): String? = values[key]

        override fun putString(
            key: String,
            value: String,
        ) {
            values[key] = value
        }

        override fun remove(key: String) {
            values.remove(key)
        }
    }

    @Test
    fun `encrypts and decrypts access and refresh tokens with AES-256-GCM without storing plaintext`() {
        val keyProvider = InMemorySecretKeyProvider()
        val store = InMemoryCiphertextStore()
        val storage = AndroidKeystoreTokenStorage(secretKeyProvider = keyProvider, ciphertextStore = store)

        val expected =
            MomentsSessionTokens(
                accessToken = "ww_acc_live_secret_token_001",
                refreshToken = "ww_ref_live_secret_token_999",
            )
        storage.write(expected)

        val storedCiphertext = store.values.values.singleOrNull()
        assertNotNull(storedCiphertext)
        assertTrue(storedCiphertext.startsWith("v1:"))
        assertFalse(storedCiphertext.contains(expected.accessToken))
        assertFalse(storedCiphertext.contains(requireNotNull(expected.refreshToken)))

        assertEquals(expected, storage.read())
    }

    @Test
    fun `round-trips access token cleanly when refresh token is null`() {
        val storage =
            AndroidKeystoreTokenStorage(
                secretKeyProvider = InMemorySecretKeyProvider(),
                ciphertextStore = InMemoryCiphertextStore(),
            )
        val expected = MomentsSessionTokens(accessToken = "ww_acc_only_token", refreshToken = null)
        storage.write(expected)

        assertEquals(expected, storage.read())
    }

    @Test
    fun `generates a distinct 12-byte random IV on every write`() {
        val store = InMemoryCiphertextStore()
        val storage =
            AndroidKeystoreTokenStorage(
                secretKeyProvider = InMemorySecretKeyProvider(),
                ciphertextStore = store,
            )
        val tokens = MomentsSessionTokens(accessToken = "ww_acc_same", refreshToken = "ww_ref_same")

        storage.write(tokens)
        val firstPayload = requireNotNull(store.values.values.singleOrNull())
        val firstRaw = Base64.getDecoder().decode(firstPayload.removePrefix("v1:"))
        val firstIv = firstRaw.copyOfRange(0, 12)

        storage.write(tokens)
        val secondPayload = requireNotNull(store.values.values.singleOrNull())
        val secondRaw = Base64.getDecoder().decode(secondPayload.removePrefix("v1:"))
        val secondIv = secondRaw.copyOfRange(0, 12)

        assertEquals(12, firstIv.size)
        assertEquals(12, secondIv.size)
        assertFalse(firstIv.contentEquals(secondIv), "Each AES-GCM write must use a fresh 12-byte IV")
        assertNotEquals(firstPayload, secondPayload)
        assertEquals(tokens, storage.read())
    }

    @Test
    fun `fails closed and clears stored entry when ciphertext or GCM auth tag is tampered`() {
        val store = InMemoryCiphertextStore()
        val storage =
            AndroidKeystoreTokenStorage(
                secretKeyProvider = InMemorySecretKeyProvider(),
                ciphertextStore = store,
            )
        storage.write(MomentsSessionTokens(accessToken = "ww_acc_tamper", refreshToken = "ww_ref_tamper"))

        val key = store.values.keys.single()
        val original = requireNotNull(store.values[key])
        val raw = Base64.getDecoder().decode(original.removePrefix("v1:"))
        // Flip a bit in the GCM authentication tag at the end of the payload.
        raw[raw.lastIndex] = (raw[raw.lastIndex].toInt() xor 0xFF).toByte()
        store.putString(key, "v1:${Base64.getEncoder().encodeToString(raw)}")

        assertNull(storage.read(), "Tampered GCM ciphertext must fail closed to null")
        assertTrue(store.values.isEmpty(), "Corrupt ciphertext entry must be cleared on failure")
    }

    @Test
    fun `fails closed and clears stored entry on malformed payload or wrong decryption key`() {
        val keyProvider = InMemorySecretKeyProvider()
        val store = InMemoryCiphertextStore()
        val storage = AndroidKeystoreTokenStorage(secretKeyProvider = keyProvider, ciphertextStore = store)

        // 1. Corrupt non-versioned / invalid base64 payload
        store.putString(AndroidKeystoreTokenStorage.KEY_ENCRYPTED_SESSION, "corrupt-not-v1")
        assertNull(storage.read())
        assertTrue(store.values.isEmpty())

        // 2. Truncated v1 payload shorter than IV + GCM tag
        val tooShort = Base64.getEncoder().encodeToString(ByteArray(16) { 1 })
        store.putString(AndroidKeystoreTokenStorage.KEY_ENCRYPTED_SESSION, "v1:$tooShort")
        assertNull(storage.read())
        assertTrue(store.values.isEmpty())

        // 3. Wrong key after keystore rotation
        storage.write(MomentsSessionTokens(accessToken = "ww_acc_old_key", refreshToken = "ww_ref_old_key"))
        keyProvider.replaceKey(InMemorySecretKeyProvider.generateAes256Key())
        assertNull(storage.read())
        assertTrue(store.values.isEmpty())

        // 4. Missing key in keystore
        storage.write(MomentsSessionTokens(accessToken = "ww_acc_deleted_key", refreshToken = null))
        keyProvider.replaceKey(null)
        assertNull(storage.read())
        assertTrue(store.values.isEmpty())
    }

    @Test
    fun `clear removes persisted ciphertext and blank accessToken clears instead of writing`() {
        val store = InMemoryCiphertextStore()
        val storage =
            AndroidKeystoreTokenStorage(
                secretKeyProvider = InMemorySecretKeyProvider(),
                ciphertextStore = store,
            )
        storage.write(MomentsSessionTokens(accessToken = "ww_acc_clear", refreshToken = "ww_ref_clear"))
        assertNotNull(storage.read())

        storage.clear()
        assertNull(storage.read())
        assertTrue(store.values.isEmpty())

        storage.write(MomentsSessionTokens(accessToken = "ww_acc_active", refreshToken = null))
        storage.write(MomentsSessionTokens(accessToken = "   ", refreshToken = "ignored"))
        assertNull(storage.read())
        assertTrue(store.values.isEmpty())
    }
}
