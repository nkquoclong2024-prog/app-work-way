package com.wordway.shared.core.moments

import com.wordway.shared.core.ask.SessionLock

/**
 * Immutable Moments bearer credentials stored exclusively behind [SecureTokenStoragePort]
 * (hardware-backed AndroidKeyStore AES-256-GCM on Android; Security Keychain ThisDeviceOnly on iOS).
 */
data class MomentsSessionTokens(
    val accessToken: String,
    val refreshToken: String? = null,
)

/**
 * Narrow synchronous OS secure token storage port for Moments sessions (ADR-0008, ADR-0009).
 */
interface SecureTokenStoragePort {
    fun read(): MomentsSessionTokens?

    fun write(tokens: MomentsSessionTokens)

    fun clear()
}

/**
 * Thread-safe in-memory [SecureTokenStoragePort] default used in KMP JVM tests and local demos.
 */
class InMemorySecureTokenStorage : SecureTokenStoragePort {
    private val lock = SessionLock()
    private var stored: MomentsSessionTokens? = null

    override fun read(): MomentsSessionTokens? = lock.withLock { stored }

    override fun write(tokens: MomentsSessionTokens) {
        lock.withLock {
            stored = tokens
        }
    }

    override fun clear() {
        lock.withLock {
            stored = null
        }
    }
}
