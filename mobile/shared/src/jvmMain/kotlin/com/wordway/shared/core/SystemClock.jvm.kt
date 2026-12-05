package com.wordway.shared.core

import java.util.TimeZone

private object JvmSystemClock : Clock {
    override val utcMs: Long
        get() = System.currentTimeMillis()

    override val tzOffsetMinutes: Int
        get() = TimeZone.getDefault().getOffset(utcMs) / 60_000
}

actual fun systemClock(): Clock = JvmSystemClock
