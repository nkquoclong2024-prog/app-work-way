package com.wordway.shared.core.cards

import com.wordway.shared.core.Clock

internal object LocalDateCodec {
    private const val MILLIS_PER_SECOND: Long = 1_000L
    private const val MILLIS_PER_MINUTE: Long = 60_000L
    private const val MILLIS_PER_HOUR: Long = 3_600_000L
    private const val MILLIS_PER_DAY: Long = 86_400_000L
    private val ISO_DATE_REGEX = Regex("""^\d{4}-\d{2}-\d{2}$""")
    private val ISO_TIMESTAMP_REGEX =
        Regex("""^(\d{4}-\d{2}-\d{2})[Tt ](\d{2}):(\d{2}):(\d{2})(?:\.(\d{1,9}))?(Z|z|([+-])(\d{2}):?(\d{2}))$""")

    /**
     * Pure-KMP ISO-8601 UTC / offset timestamp parser returning Unix epoch milliseconds,
     * or `null` if [raw] is not a valid calendar date-time with timezone designator.
     */
    fun parseIso8601UtcToEpochMs(raw: String): Long? {
        val trimmed = raw.trim()
        val match = ISO_TIMESTAMP_REGEX.matchEntire(trimmed) ?: return null
        val datePart = match.groupValues[1]
        if (!isValidIsoDate(datePart)) return null
        val hour = match.groupValues[2].toIntOrNull() ?: return null
        val minute = match.groupValues[3].toIntOrNull() ?: return null
        val second = match.groupValues[4].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59 || second !in 0..60) return null

        val clampedSecond = second.coerceAtMost(59)
        val fracDigits = match.groupValues[5]
        val millisPart =
            if (fracDigits.isEmpty()) {
                0L
            } else {
                fracDigits.take(3).padEnd(3, '0').toLongOrNull() ?: return null
            }

        val tzPart = match.groupValues[6]
        val offsetMs =
            if (tzPart == "Z" || tzPart == "z") {
                0L
            } else {
                val sign = if (match.groupValues[7] == "-") -1L else 1L
                val offHour = match.groupValues[8].toIntOrNull() ?: return null
                val offMin = match.groupValues[9].toIntOrNull() ?: return null
                if (offHour !in 0..23 || offMin !in 0..59) return null
                sign * (offHour * MILLIS_PER_HOUR + offMin * MILLIS_PER_MINUTE)
            }

        val epochDay = isoDateToEpochDay(datePart)
        val timeOfDayMs =
            hour * MILLIS_PER_HOUR +
                minute * MILLIS_PER_MINUTE +
                clampedSecond * MILLIS_PER_SECOND +
                millisPart
        return epochDay * MILLIS_PER_DAY + timeOfDayMs - offsetMs
    }

    fun localDateString(clock: Clock): String = localDateString(clock.utcMs, clock.tzOffsetMinutes)

    fun localDateString(
        utcMs: Long,
        tzOffsetMinutes: Int,
    ): String {
        val epochDay = localEpochDay(utcMs, tzOffsetMinutes)
        return epochDayToIsoDate(epochDay)
    }

    fun localEpochDay(clock: Clock): Long = localEpochDay(clock.utcMs, clock.tzOffsetMinutes)

    fun localEpochDay(
        utcMs: Long,
        tzOffsetMinutes: Int,
    ): Long {
        val localMs = utcMs + tzOffsetMinutes.toLong() * MILLIS_PER_MINUTE
        return localMs.floorDiv(MILLIS_PER_DAY)
    }

    fun isoDateToEpochDay(isoDate: String): Long {
        require(isValidIsoDate(isoDate)) { "Invalid ISO date: $isoDate" }
        val year = isoDate.substring(0, 4).toLong()
        val month = isoDate.substring(5, 7).toLong()
        val day = isoDate.substring(8, 10).toLong()
        val y = if (month <= 2L) year - 1L else year
        val era = (if (y >= 0L) y else y - 399L) / 400L
        val yoe = y - era * 400L
        val doy = (153L * (month + if (month > 2L) -3L else 9L) + 2L) / 5L + day - 1L
        val doe = yoe * 365L + yoe / 4L - yoe / 100L + doy
        return era * 146_097L + doe - 719_468L
    }

    fun addDays(
        isoDate: String,
        days: Int,
    ): String = epochDayToIsoDate(isoDateToEpochDay(isoDate) + days.toLong())

    fun isValidIsoDate(value: String): Boolean {
        if (!ISO_DATE_REGEX.matches(value)) return false
        val year = value.substring(0, 4).toInt()
        val month = value.substring(5, 7).toInt()
        val day = value.substring(8, 10).toInt()
        if (month !in 1..12) return false
        val maxDay = daysInMonth(year, month)
        return day in 1..maxDay
    }

    fun epochDayToIsoDate(epochDay: Long): String {
        // Howard Hinnant's civil-from-days algorithm (proleptic Gregorian calendar)
        val z = epochDay + 719_468L
        val era = (if (z >= 0L) z else z - 146_096L) / 146_097L
        val doe = z - era * 146_097L
        val yoe = (doe - doe / 1_460L + doe / 36_524L - doe / 146_096L) / 365L
        val y = yoe + era * 400L
        val doy = doe - (365L * yoe + yoe / 4L - yoe / 100L)
        val mp = (5L * doy + 2L) / 153L
        val day = (doy - (153L * mp + 2L) / 5L + 1L).toInt()
        val month = (mp + if (mp < 10L) 3L else -9L).toInt()
        val year = (y + if (month <= 2) 1L else 0L).toInt()
        return "${pad4(year)}-${pad2(month)}-${pad2(day)}"
    }

    private fun daysInMonth(
        year: Int,
        month: Int,
    ): Int =
        when (month) {
            1, 3, 5, 7, 8, 10, 12 -> 31
            4, 6, 9, 11 -> 30
            2 -> if (isLeapYear(year)) 29 else 28
            else -> 0
        }

    private fun isLeapYear(year: Int): Boolean = (year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)

    private fun pad2(value: Int): String = value.toString().padStart(2, '0')

    private fun pad4(value: Int): String = value.toString().padStart(4, '0')
}
