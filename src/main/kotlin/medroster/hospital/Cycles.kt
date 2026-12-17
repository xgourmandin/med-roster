package medroster.hospital

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** What a day of a cycle line may hold besides a shift type. */
// @rule R-CYCLE-007 one of the service's shift types, or rest
const val REST = "rest"

/**
 * One rotation of a cycle: as many lines as the cycle has weeks, each line
 * one week (Monday to Sunday). A day holds a shift type id, or null for rest.
 */
// @rule R-CYCLE-016 a rotation has as many lines as the cycle has weeks
// @rule R-CYCLE-017 one corps per rotation
// @rule R-CYCLE-021 a rotation may be night only
// @rule R-CYCLE-022 corps, night only, lines
data class CycleRotation(
    val corps: String,
    val nightOnly: Boolean,
    val lines: List<List<String?>>,
)

/** The rotation an agent follows, and the line they start the cycle on (0-based). */
// @rule R-CYCLE-016 an agent follows one rotation, from a starting line
data class CycleAssignment(val agentId: String, val rotation: Int, val startingLine: Int)

/**
 * A service's work cycle: its length in weeks and its rotations, the number
 * of night-only rotations asked for each corps, and the agents assigned to it.
 */
// @rule R-CYCLE-004 a single cycle per service, with its own length
// @rule R-CYCLE-022 weeks and rotations
// @rule R-CYCLE-024 night-only rotations per corps
data class Cycle(
    val id: String,
    val serviceId: String,
    val weeks: Int,
    val nightOnlyRotations: Map<String, Int>,
    val rotations: List<CycleRotation>,
    val assignments: List<CycleAssignment> = emptyList(),
) {
    fun toDraft(): CycleDraft = CycleDraft(
        weeks = weeks,
        nightOnlyRotations = nightOnlyRotations,
        rotations = rotations.map { r ->
            RotationDraft(r.corps, r.nightOnly, r.lines.map { line -> line.map { listOf(it ?: REST) } })
        },
    )
}

/**
 * A cycle as entered or computed. A day is a list of entries, each a shift
 * type id or [REST]; an empty list is rest.
 */
data class CycleDraft(
    val weeks: Int? = null,
    val nightOnlyRotations: Map<String, Int?>? = null,
    val rotations: List<RotationDraft> = emptyList(),
)

data class RotationDraft(
    val corps: String? = null,
    val nightOnly: Boolean? = null,
    val lines: List<List<List<String>>> = emptyList(),
)

/** Why a cycle cannot be taken as entered (it cannot be saved, even as a draft). */
enum class CycleRejection(val code: String) {
    WEEKS_OUT_OF_RANGE("cycle_weeks_out_of_range"),
    ROTATION_LINES_DIFFER_FROM_CYCLE_WEEKS("rotation_lines_differ_from_cycle_weeks"),
    LINE_NOT_A_WEEK("line_not_a_week"),
    MORE_THAN_ONE_SHIFT_IN_A_DAY("more_than_one_shift_in_a_day"),
    INVALID_CORPS("invalid_corps"),
    NEGATIVE_NIGHT_ONLY_ROTATIONS("negative_night_only_rotations"),
}

/**
 * A rule a cycle line breaks. [rotation] and [line] are 0-based; [line] and
 * [day] are null for a check that covers the whole rotation or a whole week.
 */
// @rule R-CYCLE-027 every problem names the line, the day and the rule broken, except the average (the rotation only)
data class LineProblem(
    val rotation: Int,
    val line: Int?,
    val day: DayOfWeek?,
    val rule: String,
    val reason: String,
)

/** A day of the week on which the lines of a corps do not give a shift its staffing. */
// @rule R-CYCLE-019
data class CoverageProblem(
    val day: DayOfWeek,
    val shiftTypeId: String,
    val corps: String,
    val expected: Int,
    val actual: Int,
)

/** What checking a cycle found. A cycle with no problem is valid; otherwise it is a draft. */
// @rule R-CYCLE-020 a cycle with problems is a draft
data class CycleCheck(val lineProblems: List<LineProblem>, val coverageProblems: List<CoverageProblem>) {
    val valid: Boolean get() = lineProblems.isEmpty() && coverageProblems.isEmpty()
    val status: CycleStatus get() = if (valid) CycleStatus.VALID else CycleStatus.DRAFT
}

// @rule R-CYCLE-020
enum class CycleStatus(val code: String) {
    VALID("valid"),
    DRAFT("draft"),
}

/** A shift type as the cycle checks see it: its times and whether it is a day or a night shift. */
data class CycleShift(val id: String, val code: String, val times: ShiftTimes, val kind: ShiftKind)

/** What a service's cycle is checked against. */
data class CycleSetting(
    val shifts: Map<String, CycleShift>,
    /** Staffing per shift type id. */
    val staffing: Map<String, Staffing>,
    val dailyRest11hAgreement: Boolean,
) {
    companion object {
        fun of(service: Service, shiftTypes: List<ShiftType>): CycleSetting = CycleSetting(
            shifts = shiftTypes.associate { it.id to CycleShift(it.id, it.code, it.times, ShiftRules.kind(it.times, service.nightPeriod)) },
            staffing = shiftTypes.associate { it.id to it.staffing },
            dailyRest11hAgreement = service.dailyRest11hAgreement,
        )
    }
}

/** The working-time and rest limits a cycle line must follow, one function per rule. */
object CycleRules {
    const val DAY = 24 * 60
    const val WEEK = 7 * DAY

    // @rule R-CYCLE-001 at least one week, at most 12
    const val MIN_WEEKS = 1
    const val MAX_WEEKS = 12

    fun weeksAllowed(weeks: Int): Boolean = weeks in MIN_WEEKS..MAX_WEEKS

    /** The days of a cycle of that many weeks, in order: whole weeks starting on a Monday. */
    // @rule R-CYCLE-006
    fun days(weeks: Int): List<DayOfWeek> = List(weeks * 7) { DayOfWeek.of(it % 7 + 1) }

    /** The minutes a shift counts for: its whole length, breaks included. */
    // @rule R-CYCLE-011
    fun countedMinutes(times: ShiftTimes): Int = times.durationMinutes

    /** The rule setting the daily rest: 12 h, or 11 h under a collective agreement. */
    // @rule R-REST-001 12 h
    // @rule R-REST-002 11 h with the collective agreement
    fun dailyRestRule(agreement11h: Boolean): String = if (agreement11h) "R-REST-002" else "R-REST-001"

    fun minDailyRestMinutes(agreement11h: Boolean): Int = if (agreement11h) 11 * 60 else 12 * 60

    // @rule R-REST-001
    // @rule R-REST-002
    fun dailyRestAllowed(gapMinutes: Long, agreement11h: Boolean): Boolean = gapMinutes >= minDailyRestMinutes(agreement11h)

    const val DAILY_REST_UNDER_MINIMUM = "daily_rest_under_minimum"

    // @rule R-REST-003 at least 36 consecutive hours in the week
    fun weeklyRestReason(longestRestMinutes: Long): String? = if (longestRestMinutes >= 36 * 60) null else "weekly_rest_under_36h"

    // @rule R-WEEKLY-002 at most 44 h in a week
    fun weeklyHoursReason(minutes: Long): String? = if (minutes <= 44 * 60) null else "weekly_hours_over_44h"

    // @rule R-WEEKLY-001 at most 48 h over any rolling 7 days
    fun rollingWindowReason(minutes: Long): String? = if (minutes <= 48 * 60) null else "rolling_7_days_over_48h"

    /** The average weekly minutes over the cycle. */
    // @rule R-WEEKLY-003
    fun averageWeeklyMinutes(weekMinutes: List<Long>): Double = weekMinutes.sum().toDouble() / weekMinutes.size

    /** At most 39 h a week on average over the cycle; there is no lower target. */
    // @rule R-WEEKLY-003
    // @rule R-CYCLE-012 no target average, only the caps
    fun averageReason(weekMinutes: List<Long>): String? = if (averageWeeklyMinutes(weekMinutes) <= 39.0 * 60) null else "average_over_39h"

    /**
     * Why a fortnight's rest days break the rule, or null: [restDays] are the
     * day indexes 0..13 of the fortnight (0 = Monday of its first week).
     */
    // @rule R-REST-004 4 rest days, 2 of them consecutive including a Sunday
    fun fortnightRestReason(restDays: Set<Int>): String? {
        if (restDays.count { it in 0..13 } < 4) return "fewer_than_4_rest_days"
        val sundayPairs = listOf(5 to 6, 6 to 7, 12 to 13)
        if (sundayPairs.none { (a, b) -> a in restDays && b in restDays }) return "no_consecutive_pair_with_sunday"
        return null
    }

    /** The first day of the fixed fortnight [date] falls in, fortnights running from the cycle's start Monday. */
    // @rule R-REST-005 fixed fortnights aligned on the cycle start, not rolling windows
    fun fortnightStart(cycleStart: LocalDate, date: LocalDate): LocalDate =
        cycleStart.plusDays(Math.floorDiv(ChronoUnit.DAYS.between(cycleStart, date), 14L) * 14)

    /** Why the fixed fortnight starting on [fortnight] breaks the rest-day rule, or null. */
    // @rule R-REST-005
    fun fortnightRestReason(fortnight: LocalDate, restDates: Collection<LocalDate>): String? =
        fortnightRestReason(restDates.map { ChronoUnit.DAYS.between(fortnight, it).toInt() }.filter { it in 0..13 }.toSet())

    /** A rest day is a calendar day on which no shift starts; a night shift ending on it does not make it worked. */
    // @rule R-CYCLE-026 the morning a night shift ends on can still be a rest day
    fun isRestDay(day: LocalDate, shifts: List<Pair<LocalDateTime, LocalDateTime>>): Boolean {
        val from = day.atStartOfDay()
        val to = day.plusDays(1).atStartOfDay()
        return shifts.none { (start, _) -> start >= from && start < to }
    }

    /** The line an agent who started on [startingLine] follows in [week] (1-based) of a cycle of [weeks] weeks. */
    // @rule R-CYCLE-016 the next line each week, back to the first after the last
    fun lineOfWeek(startingLine: Int, week: Int, weeks: Int): Int = (startingLine + week - 1).mod(weeks)

    /** The sequences of lines the agents of a rotation follow: one per starting line. */
    // @rule R-CYCLE-023 checks run from every starting line
    fun startingSequences(weeks: Int): List<List<Int>> = List(weeks) { start -> List(weeks) { lineOfWeek(start, it + 1, weeks) } }
}

/** Turns a cycle draft into a cycle, or says why it cannot be taken. */
object CycleDrafts {
    sealed interface Result {
        data class Valid(val weeks: Int, val nightOnlyRotations: Map<String, Int>, val rotations: List<CycleRotation>) : Result
        data class Invalid(val rejection: CycleRejection) : Result
    }

    fun validate(draft: CycleDraft): Result {
        val weeks = draft.weeks ?: return Result.Invalid(CycleRejection.WEEKS_OUT_OF_RANGE)
        // @rule R-CYCLE-001
        if (!CycleRules.weeksAllowed(weeks)) return Result.Invalid(CycleRejection.WEEKS_OUT_OF_RANGE)
        // @rule R-CYCLE-024 set per corps, 0 unless set
        val nightOnly = draft.nightOnlyRotations.orEmpty()
        // @rule R-AGENT-011 the corps are the fixed list
        if (nightOnly.keys.any { it !in AgentRules.CORPS }) return Result.Invalid(CycleRejection.INVALID_CORPS)
        if (nightOnly.values.any { it != null && it < 0 }) return Result.Invalid(CycleRejection.NEGATIVE_NIGHT_ONLY_ROTATIONS)
        val rotations = draft.rotations.map { r ->
            val corps = r.corps?.trim()
            // @rule R-CYCLE-017 a rotation belongs to one corps
            if (corps == null || corps !in AgentRules.CORPS) return Result.Invalid(CycleRejection.INVALID_CORPS)
            // @rule R-CYCLE-016 as many lines as the cycle has weeks
            if (r.lines.size != weeks) return Result.Invalid(CycleRejection.ROTATION_LINES_DIFFER_FROM_CYCLE_WEEKS)
            val lines = r.lines.map { line ->
                // @rule R-CYCLE-006 a line is one week, Monday to Sunday
                if (line.size != CycleRules.days(1).size) return Result.Invalid(CycleRejection.LINE_NOT_A_WEEK)
                line.map { entries ->
                    val shifts = entries.map(String::trim).filter { it.isNotEmpty() && it != REST }.distinct()
                    // @rule R-CYCLE-007 at most one shift type in a day
                    if (shifts.size > 1) return Result.Invalid(CycleRejection.MORE_THAN_ONE_SHIFT_IN_A_DAY)
                    shifts.singleOrNull()
                }
            }
            CycleRotation(corps, r.nightOnly ?: false, lines)
        }
        return Result.Valid(weeks, AgentRules.CORPS.associateWith { nightOnly[it] ?: 0 }, rotations)
    }

    /** The draft with one day of one line changed to [entry] (a shift type id or [REST]). */
    // @rule R-CYCLE-015 any day of any line can be changed by hand
    fun withDay(draft: CycleDraft, rotation: Int, line: Int, day: DayOfWeek, entry: String): CycleDraft =
        draft.copy(
            rotations = draft.rotations.mapIndexed { r, rot ->
                if (r != rotation) rot
                else rot.copy(lines = rot.lines.mapIndexed { l, days -> if (l != line) days else days.mapIndexed { d, e -> if (d == day.value - 1) listOf(entry) else e } })
            },
        )
}

/**
 * Checks a cycle against the working-time and rest rules, line by line and
 * from every starting line, across the end of the cycle back to its start,
 * and its coverage of the staffing requirement.
 */
// @rule R-CYCLE-027 checked as soon as computed or edited, before saving
// @rule R-CYCLE-010 checks run across the end of the cycle back to its start
// @rule R-CYCLE-023 from every starting line of every rotation
object CycleChecker {
    private const val DAY = CycleRules.DAY

    /** A shift worked in a sequence: its position (day index in the sequence) and its absolute minutes. */
    /** Any Monday: the dates a sequence's days are laid on, so that the date rules apply to them. */
    private val SEQUENCE_START: LocalDate = LocalDate.of(2001, 1, 1)

    private data class Worked(val position: Int, val start: Long, val end: Long)

    fun check(weeks: Int, rotations: List<CycleRotation>, setting: CycleSetting): CycleCheck =
        CycleCheck(lineProblems(weeks, rotations, setting), coverageProblems(coverage(rotations, setting), setting.staffing))

    /** Every rule problem of every rotation, rotation-wide ones first, then by line and day. */
    fun lineProblems(weeks: Int, rotations: List<CycleRotation>, setting: CycleSetting): List<LineProblem> =
        rotations.flatMapIndexed { r, rotation ->
            dayContentProblems(r, rotation, setting) + nightOnlyProblems(r, rotation, setting) +
                averageProblems(r, rotation, setting) + sequenceProblems(r, weeks, rotation, setting) +
                // @rule R-RHYTHM-004 a cycle set by hand gets the rhythm problems, and so is a draft
                CycleRhythm.problems(r, rotation, setting)
        }.distinct().sortedWith(compareBy<LineProblem>({ it.rotation }, { it.line ?: -1 }, { it.day?.value ?: 0 }))

    /** Days holding a shift type the service does not have. */
    // @rule R-CYCLE-007 one of the service's shift types, or rest
    fun dayContentProblems(r: Int, rotation: CycleRotation, setting: CycleSetting): List<LineProblem> =
        rotation.lines.flatMapIndexed { l, line ->
            line.mapIndexedNotNull { d, id ->
                if (id != null && id !in setting.shifts) LineProblem(r, l, DayOfWeek.of(d + 1), "R-CYCLE-007", "unknown_shift_type") else null
            }
        }

    /** Day shifts in a night-only rotation. */
    // @rule R-CYCLE-021 a night-only rotation holds only night shifts and rest
    fun nightOnlyProblems(r: Int, rotation: CycleRotation, setting: CycleSetting): List<LineProblem> =
        if (!rotation.nightOnly) emptyList()
        else rotation.lines.flatMapIndexed { l, line ->
            line.mapIndexedNotNull { d, id ->
                val shift = id?.let { setting.shifts[it] }
                if (shift != null && shift.kind != ShiftKind.NIGHT) LineProblem(r, l, DayOfWeek.of(d + 1), "R-CYCLE-021", "day_shift_in_night_only_rotation") else null
            }
        }

    /** The rotation's weekly minutes: every agent of it works each line once over the cycle. */
    // @rule R-WEEKLY-003
    // @rule R-CYCLE-012
    fun averageProblems(r: Int, rotation: CycleRotation, setting: CycleSetting): List<LineProblem> {
        val weekMinutes = rotation.lines.map { line -> line.sumOf { id -> id?.let { setting.shifts[it] }?.let { CycleRules.countedMinutes(it.times).toLong() } ?: 0L } }
        if (weekMinutes.isEmpty()) return emptyList()
        return listOfNotNull(CycleRules.averageReason(weekMinutes)?.let { LineProblem(r, null, null, "R-WEEKLY-003", it) })
    }

    /**
     * One starting line's view of a rotation: the agent's sequence of lines,
     * repeated enough to cover what crosses its ends and every fixed fortnight.
     */
    private class Sequence(sequence: List<Int>, rotation: CycleRotation, setting: CycleSetting) {
        val weeks = sequence.size
        val days = weeks * 7
        /** An odd number of weeks needs two rounds before the fixed fortnights line up again. */
        val rounds = if (weeks % 2 == 0) 1 else 2
        /** The positions checked: the rounds of the cycle; one more round before and after is laid out around them. */
        val span = 0 until rounds * days
        private val lines = sequence
        fun lineAt(position: Int): Int = lines[position.mod(days) / 7]
        fun dayAt(position: Int): DayOfWeek = DayOfWeek.of(position.mod(7) + 1)
        /** The position of the day in the cycle as saved: line by line, Monday to Sunday. */
        fun original(position: Int): Int = lineAt(position) * 7 + position.mod(7)
        val worked: List<Worked> = (-days until (rounds + 1) * days).mapNotNull { p ->
            val shift = rotation.lines[lineAt(p)][p.mod(7)]?.let { setting.shifts[it] } ?: return@mapNotNull null
            val start = p.toLong() * DAY + shift.times.startMinute
            Worked(p, start, start + CycleRules.countedMinutes(shift.times))
        }
        fun minutesIn(from: Long, to: Long): Long = worked.sumOf { w -> (minOf(w.end, to) - maxOf(w.start, from)).coerceAtLeast(0) }
        // @rule R-CYCLE-026 a rest day is a day on which no shift starts
        fun restDay(position: Int): Boolean = CycleRules.isRestDay(dateAt(position), worked.map { dateTimeAt(it.start) to dateTimeAt(it.end) })
        /** Positions as dates: position 0 is the Monday the agent's sequence starts on. */
        fun dateAt(position: Int): LocalDate = SEQUENCE_START.plusDays(position.toLong())
        fun dateTimeAt(minute: Long): LocalDateTime = SEQUENCE_START.atStartOfDay().plusMinutes(minute)
    }

    /** Runs a check on the sequence seen from every starting line of the rotation. */
    // @rule R-CYCLE-023 from every starting line
    private fun fromEveryStart(weeks: Int, rotation: CycleRotation, setting: CycleSetting, check: (Sequence) -> List<LineProblem>): List<LineProblem> =
        CycleRules.startingSequences(weeks).flatMap { check(Sequence(it, rotation, setting)) }.distinct()

    /** Gaps between two shifts shorter than the daily rest, the last day of the cycle being followed by the first. */
    // @rule R-REST-001 the daily rest (12 h)
    // @rule R-REST-002 11 h under the collective agreement
    // @rule R-CYCLE-010 across the end of the cycle back to its start
    fun dailyRestProblems(r: Int, weeks: Int, rotation: CycleRotation, setting: CycleSetting): List<LineProblem> =
        fromEveryStart(weeks, rotation, setting) { s ->
            s.worked.zipWithNext().mapNotNull { (a, b) ->
                if (b.position !in s.span || CycleRules.dailyRestAllowed(b.start - a.end, setting.dailyRest11hAgreement)) return@mapNotNull null
                val wraps = s.original(b.position) <= s.original(a.position)
                LineProblem(r, s.lineAt(b.position), s.dayAt(b.position), "R-REST-001",
                    if (wraps) "daily_rest_between_last_and_first_day" else CycleRules.DAILY_REST_UNDER_MINIMUM)
            }
        }

    /** Weeks (lines) with more than 44 hours. */
    // @rule R-WEEKLY-002
    fun weeklyHoursProblems(r: Int, weeks: Int, rotation: CycleRotation, setting: CycleSetting): List<LineProblem> =
        fromEveryStart(weeks, rotation, setting) { s ->
            (0 until s.rounds * weeks).mapNotNull { week ->
                val from = week.toLong() * CycleRules.WEEK
                CycleRules.weeklyHoursReason(s.minutesIn(from, from + CycleRules.WEEK))?.let { reason ->
                    // Named by the day the week's hours go over the limit.
                    val day = (0 until 7).first { d -> CycleRules.weeklyHoursReason(s.minutesIn(from, from + (d + 1L) * DAY)) != null }
                    LineProblem(r, s.lineAt(week * 7 + day), s.dayAt(week * 7 + day), "R-WEEKLY-002", reason)
                }
            }
        }

    /** Weeks (lines) whose longest rest inside the week is under 36 hours. */
    // @rule R-REST-003
    fun weeklyRestProblems(r: Int, weeks: Int, rotation: CycleRotation, setting: CycleSetting): List<LineProblem> =
        fromEveryStart(weeks, rotation, setting) { s ->
            (0 until s.rounds * weeks).mapNotNull { week ->
                val from = week.toLong() * CycleRules.WEEK
                val to = from + CycleRules.WEEK
                var longest = 0L
                var cursor = from
                for (w in s.worked.filter { it.start < to && it.end > from }) {
                    longest = maxOf(longest, maxOf(w.start, from) - cursor)
                    cursor = maxOf(cursor, minOf(w.end, to))
                }
                longest = maxOf(longest, to - cursor)
                // Named by the week's Sunday, the day the week is over.
                CycleRules.weeklyRestReason(longest)?.let { LineProblem(r, s.lineAt(week * 7 + 6), DayOfWeek.SUNDAY, "R-REST-003", it) }
            }
        }

    /**
     * Days starting a 7-day window with more than 48 hours. Windows start at
     * any time: the most worked 7 days start as a shift starts or end as one
     * ends, so those are the windows checked, named by the day they start on.
     */
    // @rule R-WEEKLY-001 every rolling 7-day window
    fun rollingWindowProblems(r: Int, weeks: Int, rotation: CycleRotation, setting: CycleSetting): List<LineProblem> =
        fromEveryStart(weeks, rotation, setting) { s ->
            val first = s.span.first.toLong() * DAY
            val last = (s.span.last + 1).toLong() * DAY
            s.worked.flatMap { listOf(it.start, it.end - CycleRules.WEEK) }.filter { it in first until last }.distinct().sorted().mapNotNull { from ->
                val p = Math.floorDiv(from, DAY.toLong()).toInt()
                CycleRules.rollingWindowReason(s.minutesIn(from, from + CycleRules.WEEK))?.let { LineProblem(r, s.lineAt(p), s.dayAt(p), "R-WEEKLY-001", it) }
            }
        }

    /** Fixed fortnights, from the start of each agent's cycle, without their rest days; named by their last day, a Sunday. */
    // @rule R-REST-004
    // @rule R-REST-005 fixed fortnights from the start of the agent's cycle
    fun fortnightProblems(r: Int, weeks: Int, rotation: CycleRotation, setting: CycleSetting): List<LineProblem> =
        fromEveryStart(weeks, rotation, setting) { s ->
            val start = s.dateAt(0)
            s.span.groupBy { CycleRules.fortnightStart(start, s.dateAt(it)) }.mapNotNull { (fortnight, positions) ->
                val restDates = positions.filter { s.restDay(it) }.map { s.dateAt(it) }
                val last = positions.last()
                CycleRules.fortnightRestReason(fortnight, restDates)?.let { LineProblem(r, s.lineAt(last), s.dayAt(last), "R-REST-004", it) }
            }
        }

    private fun sequenceProblems(r: Int, weeks: Int, rotation: CycleRotation, setting: CycleSetting): List<LineProblem> =
        dailyRestProblems(r, weeks, rotation, setting) + weeklyHoursProblems(r, weeks, rotation, setting) +
            weeklyRestProblems(r, weeks, rotation, setting) + rollingWindowProblems(r, weeks, rotation, setting) +
            fortnightProblems(r, weeks, rotation, setting)

    /** The number of lines of each corps working each shift type on each day of the week. */
    // @rule R-CYCLE-019 each line is followed by one agent each week
    fun coverage(rotations: List<CycleRotation>, setting: CycleSetting): Map<DayOfWeek, Map<String, Map<String, Int>>> =
        DayOfWeek.entries.associateWith { day ->
            setting.shifts.keys.associateWith { id ->
                AgentRules.CORPS.associateWith { corps ->
                    rotations.filter { it.corps == corps }.sumOf { r -> r.lines.count { it[day.value - 1] == id } }
                }
            }
        }

    /** Days, shifts and corps whose count differs from the staffing requirement (weekday or weekend numbers). */
    // @rule R-CYCLE-019 exact, every day, weekday or weekend numbers
    fun coverageProblems(actual: Map<DayOfWeek, Map<String, Map<String, Int>>>, staffing: Map<String, Staffing>): List<CoverageProblem> =
        actual.entries.sortedBy { it.key }.flatMap { (day, byShift) ->
            val kind = if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) DayKind.WEEKEND else DayKind.WEEKDAY
            byShift.flatMap { (id, byCorps) ->
                val required = staffing[id]?.on(kind).orEmpty()
                (required.keys + byCorps.keys).distinct().mapNotNull { corps ->
                    val expected = required[corps] ?: 0
                    val count = byCorps[corps] ?: 0
                    if (expected != count) CoverageProblem(day, id, corps, expected, count) else null
                }
            }
        }
}
