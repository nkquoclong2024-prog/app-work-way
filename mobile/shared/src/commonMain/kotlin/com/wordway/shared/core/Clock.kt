package com.wordway.shared.core

/**
 * Deterministic injectable time source providing UTC epoch milliseconds
 * and the device's local timezone offset in minutes from UTC.
 */
interface Clock {
    val utcMs: Long
    val tzOffsetMinutes: Int
}

expect fun systemClock(): Clock
