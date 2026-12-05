package com.wordway.shared.core

import java.util.TimeZone

private object AndroidSystemClock : Clock {
    override val utcMs: Long
        get() = System.currentTimeMillis()

    override val tzOffsetMinutes: Int
        get() = TimeZone.getDefault().getOffset(utcMs) / 60_000
}

actual fun systemClock(): Clock = AndroidSystemClock
