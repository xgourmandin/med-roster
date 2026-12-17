package medroster.hospital

import java.time.DayOfWeek

/**
 * The rhythm of a rotation, beyond the legal rules: over a turn of the cycle,
 * an agent works one block of nights and one block of days, not alternating
 * them, with rest after the nights before the days start again.
 */
// @rule R-RHYTHM-003 only rotations that mix day and night shifts are concerned
object CycleRhythm {
    const val ALTERNATE = "day_and_night_shifts_alternate"
    const val TOO_LITTLE_REST_AFTER_NIGHTS = "fewer_than_2_rest_days_after_nights"

    // @rule R-RHYTHM-002 at least 2 rest days after a night period
    const val REST_DAYS_AFTER_NIGHTS = 2

    // @rule R-RHYTHM-001 at most one night period and one day period
    private const val MAX_CHANGES = 2

    private data class Worked(val position: Int, val night: Boolean)

    /**
     * The rhythm problems of a rotation, read over one turn of the cycle: its
     * lines end to end, the last one followed by the first. The turn is the
     * same from any starting line.
     */
    // @rule R-RHYTHM-001 one full turn of the cycle; rest days do not split a period
    // @rule R-RHYTHM-004 a problem per break, naming the line and the day
    fun problems(r: Int, rotation: CycleRotation, setting: CycleSetting): List<LineProblem> {
        if (rotation.nightOnly) return emptyList()
        val days = rotation.lines.size * 7
        val worked = rotation.lines.flatMapIndexed { l, line ->
            line.mapIndexedNotNull { d, id -> id?.let { setting.shifts[it] }?.let { Worked(7 * l + d, it.kind == ShiftKind.NIGHT) } }
        }
        // @rule R-RHYTHM-001 a single shift is one period at most: nothing to break
        if (worked.size < 2) return emptyList()
        // The shifts where the kind changes from the shift worked before (the last one before the first).
        val changes = worked.indices.filter { i -> worked[i].night != worked[(i + worked.size - 1) % worked.size].night }
        fun problem(position: Int, rule: String, reason: String) = LineProblem(r, position / 7, DayOfWeek.of(position % 7 + 1), rule, reason)
        val alternation = if (changes.size > MAX_CHANGES) changes.map { problem(worked[it].position, "R-RHYTHM-001", ALTERNATE) } else emptyList()
        // @rule R-RHYTHM-002 days between the last night and the day shift; no shift starts on them, so they are rest days (R-CYCLE-026)
        val rest = changes.filter { !worked[it].night }.mapNotNull { i ->
            val day = worked[i].position
            val lastNight = worked[(i + worked.size - 1) % worked.size].position
            val restDays = (day - lastNight).mod(days) - 1
            if (restDays < REST_DAYS_AFTER_NIGHTS) problem(day, "R-RHYTHM-002", TOO_LITTLE_REST_AFTER_NIGHTS) else null
        }
        return alternation + rest
    }
}
