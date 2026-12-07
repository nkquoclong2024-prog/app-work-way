package com.wordway.shared.core.ask

/**
 * Non-suspending mutual-exclusion lock guarding short critical sections inside [AskSession].
 * Because [withLock] takes a non-suspending lambda, Kotlin's type system prevents holding the
 * lock across any `suspend` call (Engine, ObjectCutoutPort, TextToSpeechPort).
 */
internal expect class SessionLock() {
    fun <T> withLock(block: () -> T): T
}
