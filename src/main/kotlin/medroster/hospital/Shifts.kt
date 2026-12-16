package medroster.hospital

import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.random.Random

/** Whether a shift type is a day or a night shift: worked out, never chosen. */
// @rule R-SHIFT-007
enum class ShiftKind(val code: String) {
    DAY("day"),
    NIGHT("night"),
}

/** The days a staffing requirement can differ on: weekdays and weekends, nothing else. */
// @rule R-SHIFT-012
// @rule R-SHIFT-018 public holidays are no day kind of their own
enum class DayKind(val code: String) {
    WEEKDAY("weekday"),
    WEEKEND("weekend");

    companion object {
        fun fromCode(code: String): DayKind? = entries.firstOrNull { it.code == code }

        // @rule R-SHIFT-018 a public holiday counts as the weekday or weekend day it falls on
        fun of(date: LocalDate): DayKind =
            if (date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY) WEEKEND else WEEKDAY
    }
}

/**
 * The number of agents of each corps a shift needs, for weekdays and for
 * weekends. Every corps has a number (0 when none is needed).
 */
// @rule R-SHIFT-002 per shift type and per corps
// @rule R-SHIFT-011 the exact number the final roster must reach
// @rule R-SHIFT-012 weekdays and weekends set separately
data class Staffing(val byDay: Map<DayKind, Map<String, Int>>) {
    fun on(day: DayKind): Map<String, Int> = byDay[day].orEmpty()

    // @rule R-SHIFT-018
    fun on(date: LocalDate): Map<String, Int> = on(DayKind.of(date))

    companion object {
        val NONE = Staffing(DayKind.entries.associateWith { AgentRules.CORPS.associateWith { 0 } })
    }
}

/** A staffing requirement as entered: a number may be missing (null or absent). */
data class StaffingDraft(val byDay: Map<DayKind, Map<String, Int?>> = emptyMap())

/**
 * A shift type as entered. Every field may be missing: [ShiftRules] decides
 * what is required. [periods] holds the shift's work periods; a valid shift
 * type has exactly one. [id] names the saved shift type the draft changes.
 */
// @rule R-SHIFT-003
data class ShiftTypeDraft(
    val id: String? = null,
    val name: String? = null,
    val code: String? = null,
    val color: String? = null,
    val periods: List<ShiftTimes>? = null,
    val staffing: StaffingDraft? = null,
)

/** A shift type of a service, with the staffing it requires. */
// @rule R-SHIFT-001 a service's own shift types
// @rule R-SHIFT-003
// @rule R-SHIFT-006 a single continuous period
data class ShiftType(
    val id: String,
    val name: String,
    val code: String,
    val color: String,
    val times: ShiftTimes,
    val staffing: Staffing,
) {
    /** The recorded fields by name, in the order the shift type record lists them. */
    // @rule R-SHIFT-003
    fun details(): Map<String, Any?> = linkedMapOf(
        "name" to name,
        "code" to code,
        "color" to color,
        "start_time" to times.startClock,
        "end_time" to times.endClock,
    )

    fun toDraft(): ShiftTypeDraft = ShiftTypeDraft(
        id = id,
        name = name,
        code = code,
        color = color,
        periods = listOf(times),
        staffing = StaffingDraft(staffing.byDay),
    )
}

/** Why a service's shift types cannot be saved. */
enum class ShiftRejection(val code: String) {
    MISSING_NAME("missing_name"),
    MISSING_CODE("missing_code"),
    MISSING_TIMES("missing_times"),
    SPLIT_SHIFT("split_shift"),
    EXCEEDS_DAILY_LIMIT("exceeds_daily_limit"),
    DUPLICATE_NAME("duplicate_name"),
    DUPLICATE_CODE("duplicate_code"),
    OVERLAPPING_SHIFTS("overlapping_shifts"),
    INVALID_CORPS("invalid_corps"),
    NEGATIVE_STAFFING("negative_staffing"),
}

sealed interface ShiftsValidated {
    data class Valid(val shiftTypes: List<ShiftType>) : ShiftsValidated
    data class Invalid(val rejection: ShiftRejection) : ShiftsValidated
}

object ShiftRules {
    private const val DAY_MINUTES = 24 * 60

    /** A shift type with more than half of its time inside the night period is a night shift. */
    // @rule R-SHIFT-007 worked out from the service's night period
    // @rule R-SHIFT-016 more than half inside it: night; anything else, partial overlap included: day
    fun kind(times: ShiftTimes, nightPeriod: NightPeriod): ShiftKind =
        if (2 * NightHoursCounter.nightMinutes(times, nightPeriod) > times.durationMinutes) ShiftKind.NIGHT else ShiftKind.DAY

    /**
     * The longest a shift type of that kind may last in the service: the
     * continuous daily limit of its kind (9 h by day, 10 h by night), or the
     * 12 h amplitude when the service has the continuity derogation.
     */
    // @rule R-SHIFT-008 (limits of R-DAILY-001, R-DAILY-002 and R-DAILY-003)
    fun maxMinutes(kind: ShiftKind, service: Service): Int = when {
        service.continuityDerogation -> 12 * 60
        kind == ShiftKind.NIGHT -> 10 * 60
        else -> 9 * 60
    }

    /** Whether an agent of that team may work a shift of that kind. */
    // @rule R-SHIFT-010 a night-team agent works night shifts only
    // @rule R-SHIFT-017 a day-team agent may also work nights (the team is a preference)
    fun mayWork(team: Team?, kind: ShiftKind): Boolean = team != Team.NUIT || kind == ShiftKind.NIGHT

    /**
     * Turns the drafts of all the service's shift types into shift types, or
     * says why they cannot be saved. A draft without an id is a new shift type.
     */
    fun validate(service: Service, drafts: List<ShiftTypeDraft>, newId: () -> String, random: Random): ShiftsValidated {
        val checked = mutableListOf<Pair<ShiftTypeDraft, Triple<String, String, ShiftTimes>>>()
        for (draft in drafts) {
            // @rule R-SHIFT-006 a single continuous period
            if (draft.periods.orEmpty().size > 1) return ShiftsValidated.Invalid(ShiftRejection.SPLIT_SHIFT)
            // @rule R-SHIFT-014 name, code, start and end time are mandatory
            val name = draft.name?.trim().orEmpty()
            if (name.isEmpty()) return ShiftsValidated.Invalid(ShiftRejection.MISSING_NAME)
            val code = draft.code?.trim().orEmpty()
            if (code.isEmpty()) return ShiftsValidated.Invalid(ShiftRejection.MISSING_CODE)
            val times = draft.periods?.singleOrNull() ?: return ShiftsValidated.Invalid(ShiftRejection.MISSING_TIMES)
            // @rule R-SHIFT-008 checked against the daily limits when saved
            if (times.durationMinutes > maxMinutes(kind(times, service.nightPeriod), service)) {
                return ShiftsValidated.Invalid(ShiftRejection.EXCEEDS_DAILY_LIMIT)
            }
            checked += draft to Triple(name, code, times)
        }

        // @rule R-SHIFT-004 name and code are each unique within the service
        // @rule R-SHIFT-015 regardless of letter case
        val names = checked.map { it.second.first.lowercase() }
        if (names.size != names.toSet().size) return ShiftsValidated.Invalid(ShiftRejection.DUPLICATE_NAME)
        val codes = checked.map { it.second.second.lowercase() }
        if (codes.size != codes.toSet().size) return ShiftsValidated.Invalid(ShiftRejection.DUPLICATE_CODE)

        // @rule R-SHIFT-005 the service's shift types do not overlap in time
        val allTimes = checked.map { it.second.third }
        for (i in allTimes.indices) for (j in i + 1 until allTimes.size) {
            if (overlap(allTimes[i], allTimes[j])) return ShiftsValidated.Invalid(ShiftRejection.OVERLAPPING_SHIFTS)
        }

        val staffings = checked.map { (draft, _) ->
            when (val s = staffing(draft.staffing)) {
                is Either.Left -> return ShiftsValidated.Invalid(s.value)
                is Either.Right -> s.value
            }
        }

        // @rule R-SHIFT-014 an empty colour becomes a random colour no other shift type of the service uses
        val used = checked.mapNotNull { it.first.color?.trim()?.takeIf(String::isNotEmpty)?.lowercase() }.toMutableSet()
        val shiftTypes = checked.mapIndexed { i, (draft, fields) ->
            val (name, code, times) = fields
            val color = draft.color?.trim()?.takeIf(String::isNotEmpty) ?: randomColor(used, random).also { used += it.lowercase() }
            ShiftType(draft.id ?: newId(), name, code, color, times, staffings[i])
        }
        return ShiftsValidated.Valid(shiftTypes)
    }

    /** Two shift types overlap when they share a minute of the day; ends may cross midnight. */
    // @rule R-SHIFT-005
    fun overlap(a: ShiftTimes, b: ShiftTimes): Boolean {
        val aEnd = a.startMinute + a.durationMinutes
        return (-1..1).any { offset ->
            val bStart = b.startMinute + offset * DAY_MINUTES
            val bEnd = bStart + b.durationMinutes
            a.startMinute < bEnd && bStart < aEnd
        }
    }

    private sealed interface Either<out L, out R> {
        data class Left<L>(val value: L) : Either<L, Nothing>
        data class Right<R>(val value: R) : Either<Nothing, R>
    }

    // @rule R-SHIFT-002 a number per corps, for each shift type
    // @rule R-SHIFT-011 0 allowed, empty is 0, a negative number refused
    // @rule R-SHIFT-012 for weekdays and for weekends
    private fun staffing(draft: StaffingDraft?): Either<ShiftRejection, Staffing> {
        val byDay = draft?.byDay.orEmpty()
        // @rule R-AGENT-011 the corps are the fixed list
        if (byDay.values.any { day -> day.keys.any { it !in AgentRules.CORPS } }) return Either.Left(ShiftRejection.INVALID_CORPS)
        if (byDay.values.any { day -> day.values.any { it != null && it < 0 } }) return Either.Left(ShiftRejection.NEGATIVE_STAFFING)
        return Either.Right(
            Staffing(DayKind.entries.associateWith { day -> AgentRules.CORPS.associateWith { byDay[day]?.get(it) ?: 0 } }),
        )
    }

    private fun randomColor(used: Set<String>, random: Random): String {
        while (true) {
            val color = "#%06X".format(random.nextInt(0x1000000))
            if (color.lowercase() !in used) return color
        }
    }
}
