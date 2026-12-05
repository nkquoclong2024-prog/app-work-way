package com.wordway.shared.core

import platform.Foundation.NSDate
import platform.Foundation.NSTimeZone
import platform.Foundation.localTimeZone
import platform.Foundation.secondsFromGMT
import platform.Foundation.timeIntervalSince1970

private object IosSystemClock : Clock {
    override val utcMs: Long
        get() = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

    override val tzOffsetMinutes: Int
        get() = (NSTimeZone.localTimeZone.secondsFromGMT / 60L).toInt()
}

actual fun systemClock(): Clock = IosSystemClock
