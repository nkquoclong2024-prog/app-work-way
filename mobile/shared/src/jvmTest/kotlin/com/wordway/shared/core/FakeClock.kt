package com.wordway.shared.core

internal class FakeClock(
    override var utcMs: Long = 1_765_000_000_000L,
    override var tzOffsetMinutes: Int = 420, // Asia/Ho_Chi_Minh (+07:00)
) : Clock {
    fun advanceMinutes(minutes: Long) {
        utcMs += minutes * 60_000L
    }

    fun advanceHours(hours: Long) {
        utcMs += hours * 3_600_000L
    }

    fun advanceDays(days: Long) {
        utcMs += days * 86_400_000L
    }

    fun rewindMillis(millis: Long) {
        utcMs -= millis
    }

    fun rewindMinutes(minutes: Long) {
        utcMs -= minutes * 60_000L
    }

    fun rewindDays(days: Long) {
        utcMs -= days * 86_400_000L
    }

    fun travel(
        elapsedHours: Long,
        newTzOffsetMinutes: Int,
    ) {
        utcMs += elapsedHours * 3_600_000L
        tzOffsetMinutes = newTzOffsetMinutes
    }
}
