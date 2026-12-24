package app.moonrake.core.text

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Moonraker's timestamps, which are seconds since 1970, in words. */
object Dates {
    private val DAY = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)
    private val DAY_AND_YEAR = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)
    private val HOURS_24 = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
    private val HOURS_12 = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

    /** "Today", "Yesterday", "Dec 21", or "Dec 21, 2025" when it was another year. Null when there is no date. */
    fun day(seconds: Double, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String? {
        val d = at(seconds, zone) ?: return null
        val today = now.atZone(zone).toLocalDate()
        return when (ChronoUnit.DAYS.between(d.toLocalDate(), today)) {
            0L -> "Today"
            1L -> "Yesterday"
            else -> d.format(if (d.year == today.year) DAY else DAY_AND_YEAR)
        }
    }

    /** "Today, 14:02" or "Dec 21, 2:02 PM", as the phone is set. */
    fun moment(seconds: Double, clock24: Boolean, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String? {
        val day = day(seconds, now, zone) ?: return null
        return "$day, ${at(seconds, zone)?.format(if (clock24) HOURS_24 else HOURS_12)}"
    }

    private fun at(seconds: Double, zone: ZoneId): ZonedDateTime? =
        if (!seconds.isFinite() || seconds <= 0 || seconds > 1e11) null else Instant.ofEpochMilli((seconds * 1000).toLong()).atZone(zone)
}
