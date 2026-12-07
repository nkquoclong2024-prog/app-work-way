package com.wordway.shared.core.ask

internal actual class SessionLock {
    private val monitor = Any()

    actual fun <T> withLock(block: () -> T): T = synchronized(monitor, block)
}
