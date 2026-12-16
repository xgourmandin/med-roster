package medroster.hospital

import java.math.BigDecimal
import java.math.RoundingMode

/** A shift's clock times, "HH:MM-HH:MM"; an end at or before the start is on the next day. */
data class ShiftTimes(val startMinute: Int, val endMinute: Int) {
    /** Length in minutes; an end at or before the start is on the next day. */
    val durationMinutes: Int get() = if (endMinute <= startMinute) endMinute + 24 * 60 - startMinute else endMinute - startMinute

    val startClock: String get() = clock(startMinute)
    val endClock: String get() = clock(endMinute)

    companion object {
        private val CLOCK = Regex("""^([01]\d|2[0-3]):([0-5]\d)$""")

        /** "HH:MM" as minutes after midnight, or null. */
        fun parseClock(text: String): Int? =
            CLOCK.matchEntire(text.trim())?.destructured?.let { (h, m) -> h.toInt() * 60 + m.toInt() }

        fun clock(minute: Int): String = "%02d:%02d".format(minute / 60, minute % 60)

        private val FORMAT = Regex("""^([01]\d|2[0-3]):([0-5]\d)-([01]\d|2[0-3]):([0-5]\d)$""")

        fun parse(text: String): ShiftTimes? {
            val m = FORMAT.matchEntire(text) ?: return null
            val (sh, sm, eh, em) = m.destructured
            return ShiftTimes(sh.toInt() * 60 + sm.toInt(), eh.toInt() * 60 + em.toInt())
        }
    }
}

data class NightHours(val hours: BigDecimal, val nightPeriodUsed: NightPeriod)

object NightHoursCounter {
    private const val DAY = 24 * 60

    /**
     * Night hours of a shift, counted against its service's night period, or the
     * default night period when the service has none.
     */
    // @rule R-EFFECTIVE-007
    fun count(shift: ShiftTimes, serviceNightPeriod: NightPeriod?): NightHours {
        val period = serviceNightPeriod ?: NightPeriod.DEFAULT
        val minutes = nightMinutes(shift, period)
        val hours = BigDecimal(minutes).divide(BigDecimal(60), 4, RoundingMode.HALF_UP).stripTrailingZeros()
        return NightHours(hours, period)
    }

    /** Minutes of the shift inside the night period. */
    fun nightMinutes(shift: ShiftTimes, period: NightPeriod): Int {
        val start = shift.startMinute
        val end = if (shift.endMinute <= shift.startMinute) shift.endMinute + DAY else shift.endMinute
        val nightLength = (period.endMinute + DAY - period.startMinute) % DAY
        var minutes = 0
        // Night windows that can overlap a shift of at most 24 h starting on day 0.
        for (dayOffset in -1..1) {
            val nightStart = period.startMinute + dayOffset * DAY
            val nightEnd = nightStart + nightLength
            minutes += maxOf(0, minOf(end, nightEnd) - maxOf(start, nightStart))
        }
        return minutes
    }
}
