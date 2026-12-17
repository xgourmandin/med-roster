package medroster.hospital

import com.google.ortools.Loader
import com.google.ortools.sat.BoolVar
import com.google.ortools.sat.CpModel
import com.google.ortools.sat.CpSolver
import com.google.ortools.sat.CpSolverStatus
import com.google.ortools.sat.LinearExpr
import java.time.DayOfWeek

/** What computing a cycle gave: its rotations, or the corps whose staffing could not be met. */
sealed interface CycleComputation {
    data class Computed(val rotations: List<CycleRotation>) : CycleComputation
    data class Failed(val corps: String) : CycleComputation
}

/**
 * Computes a cycle with the CP-SAT solver: for each corps, the night-only
 * rotations asked for and as few other rotations as let the lines meet the
 * staffing requirement exactly while following the working-time and rest
 * rules. The solver works with limits at least as strict as the checks of
 * [CycleChecker], so what it computes passes them.
 */
// @rule R-CYCLE-015 computed from the shift types, the staffing and the rules
// @rule R-CYCLE-018 the number of rotations is worked out to meet the staffing
// @rule R-CYCLE-024 the night-only rotations asked for each corps
// @rule R-RHYTHM-005 no cycle meeting the staffing under the legal and rhythm rules: the computation fails
class CycleSolver(private val secondsPerAttempt: Double = 20.0, private val maxRotations: Int = 40) {
    init {
        Loader.loadNativeLibraries()
    }

    fun compute(weeks: Int, nightOnlyRotations: Map<String, Int>, setting: CycleSetting): CycleComputation {
        val rotations = mutableListOf<CycleRotation>()
        for (corps in AgentRules.CORPS.sorted()) {
            val nightOnly = nightOnlyRotations[corps] ?: 0
            rotations += computeCorps(corps, weeks, nightOnly, setting) ?: return CycleComputation.Failed(corps)
        }
        return CycleComputation.Computed(rotations)
    }

    private fun demand(corps: String, setting: CycleSetting): Map<Int, Map<String, Int>> = (0 until 7).associateWith { d ->
        val kind = if (d >= 5) DayKind.WEEKEND else DayKind.WEEKDAY
        setting.shifts.keys.associateWith { id -> setting.staffing[id]?.on(kind)?.get(corps) ?: 0 }
    }

    private fun computeCorps(corps: String, weeks: Int, nightOnly: Int, setting: CycleSetting): List<CycleRotation>? {
        val demand = demand(corps, setting)
        val totalMinutes = demand.entries.sumOf { (_, byShift) -> byShift.entries.sumOf { (id, n) -> n.toLong() * CycleRules.countedMinutes(setting.shifts.getValue(id).times) } }
        if (totalMinutes == 0L && nightOnly == 0) return emptyList()
        val perRotation = 39L * 60 * weeks
        val byHours = ((totalMinutes + perRotation - 1) / perRotation).toInt() - nightOnly
        val byLines = (demand.values.maxOf { it.values.sum() } + weeks - 1) / weeks - nightOnly
        val dayShifts = setting.shifts.values.filter { it.kind != ShiftKind.NIGHT }.map { it.id }.toSet()
        val byDayShifts = (demand.values.maxOf { byShift -> byShift.filterKeys { it in dayShifts }.values.sum() } + weeks - 1) / weeks
        var mixed = maxOf(0, byHours, byLines, byDayShifts)
        while (nightOnly + mixed <= maxRotations) {
            solve(corps, weeks, nightOnly, mixed, demand, setting)?.let { return it }
            mixed++
        }
        return null
    }

    private fun solve(
        corps: String,
        weeks: Int,
        nightOnly: Int,
        mixed: Int,
        demand: Map<Int, Map<String, Int>>,
        setting: CycleSetting,
    ): List<CycleRotation>? {
        val days = weeks * 7
        val day = CycleRules.DAY.toLong()
        val model = CpModel()
        val count = nightOnly + mixed
        val shifts = setting.shifts.values.sortedBy { it.times.startMinute }

        // x[r][t][shift id]: rotation r works the shift on day t of its lines laid end to end.
        val x = List(count) { r ->
            List(days) { t ->
                shifts.filter { r >= nightOnly || it.kind == ShiftKind.NIGHT }
                    .associate { it.id to model.newBoolVar("x_${r}_${t}_${it.code}") }
            }
        }
        fun at(r: Int, t: Int): Map<String, BoolVar> = x[r][t.mod(days)]

        /** Minutes of the shift started on day offset [o] (relative) that fall in [from, to) (relative minutes). */
        fun inside(shift: CycleShift, o: Int, from: Long, to: Long): Long {
            val start = o * day + shift.times.startMinute
            val end = start + CycleRules.countedMinutes(shift.times)
            return (minOf(end, to) - maxOf(start, from)).coerceAtLeast(0)
        }

        /** Adds sum(minutes of shifts inside a window of [length] from [offset] minutes after day t's midnight) <= limit. */
        fun limit(r: Int, t: Int, length: Long, limit: Long, offset: Long = 0) {
            val coefficients = LinkedHashMap<BoolVar, Long>()
            for (o in -1..((offset + length) / day).toInt()) {
                for ((id, v) in at(r, t + o)) {
                    val m = inside(setting.shifts.getValue(id), o, offset, offset + length)
                    if (m > 0) coefficients[v] = (coefficients[v] ?: 0L) + m
                }
            }
            if (coefficients.isEmpty()) return
            model.addLessOrEqual(LinearExpr.weightedSum(coefficients.keys.toTypedArray(), coefficients.values.toLongArray()), limit)
        }

        val windowOffsets = (listOf(0L) + shifts.flatMap { s -> listOf(s.times.startMinute.toLong(), (s.times.startMinute + CycleRules.countedMinutes(s.times)).toLong().mod(day)) }).distinct()
        val minRest = CycleRules.minDailyRestMinutes(setting.dailyRest11hAgreement).toLong()
        val restDay = List(count) { r -> List(days) { t -> model.newBoolVar("rest_${r}_$t") } }

        for (r in 0 until count) {
            for (t in 0 until days) {
                // @rule R-CYCLE-007 at most one shift a day
                model.addAtMostOne(at(r, t).values.toList())

                // @rule R-REST-001 / R-REST-002 the daily rest between two shifts, across the cycle's end too
                for ((id1, v1) in at(r, t)) for (o in 1..2) for ((id2, v2) in at(r, t + o)) {
                    val a = setting.shifts.getValue(id1)
                    val b = setting.shifts.getValue(id2)
                    val gap = o * day + b.times.startMinute - (a.times.startMinute + CycleRules.countedMinutes(a.times))
                    if (gap < minRest) model.addBoolOr(arrayOf(v1.not(), v2.not()))
                }

                // @rule R-CYCLE-026 a rest day is a day on which no shift starts
                val touching = at(r, t).values.toList()
                touching.forEach { v -> model.addBoolOr(arrayOf(restDay[r][t].not(), v.not())) }
                model.addBoolOr((touching.map { it } + restDay[r][t]).toTypedArray())

                // @rule R-WEEKLY-001 48 h over any 7 days: windows starting as a shift starts, or ending as one ends
                windowOffsets.forEach { limit(r, t, CycleRules.WEEK.toLong(), 48L * 60, it) }
            }
            for (l in 0 until weeks) {
                // @rule R-WEEKLY-002 44 h a week
                limit(r, 7 * l, CycleRules.WEEK.toLong(), 44L * 60)
                // @rule R-REST-003 36 h of rest in the week: two whole rest days in a row inside it
                val pairs = (0 until 6).map { d ->
                    model.newBoolVar("pair_${r}_${l}_$d").also { p ->
                        model.addImplication(p, restDay[r][7 * l + d])
                        model.addImplication(p, restDay[r][7 * l + d + 1])
                    }
                }
                model.addBoolOr(pairs.toTypedArray())
                // @rule R-REST-004 / R-REST-005 / R-CYCLE-023 the fortnight starting on each line
                val second = (l + 1) % weeks
                val fortnight = (0 until 7).map { restDay[r][7 * l + it] } + (0 until 7).map { restDay[r][7 * second + it] }
                model.addGreaterOrEqual(LinearExpr.sum(fortnight.toTypedArray()), 4)
                val sundayPairs = listOf(5 to 6, 6 to 7, 12 to 13).map { (a, b) ->
                    model.newBoolVar("sunday_${r}_${l}_$a").also { q ->
                        model.addImplication(q, fortnight[a])
                        model.addImplication(q, fortnight[b])
                    }
                }
                model.addBoolOr(sundayPairs.toTypedArray())
            }
            // @rule R-RHYTHM-003 night-only rotations are not concerned by the rhythm
            if (r >= nightOnly) rhythm(model, r, days, ::at, setting)
            // @rule R-WEEKLY-003 39 h a week on average over the cycle
            val all = (0 until days).flatMap { t -> at(r, t).map { (id, v) -> v to CycleRules.countedMinutes(setting.shifts.getValue(id).times).toLong() } }
            if (all.isNotEmpty()) {
                model.addLessOrEqual(LinearExpr.weightedSum(all.map { it.first }.toTypedArray(), all.map { it.second }.toLongArray()), 39L * 60 * weeks)
            }
        }

        // @rule R-CYCLE-019 exactly the staffing, every day of the week
        for (d in 0 until 7) for (shift in shifts) {
            val vars = (0 until count).flatMap { r -> (0 until weeks).mapNotNull { l -> at(r, 7 * l + d)[shift.id] } }
            val required = demand.getValue(d)[shift.id] ?: 0
            if (vars.isEmpty()) {
                if (required != 0) return null
            } else {
                model.addEquality(LinearExpr.sum(vars.toTypedArray()), required.toLong())
            }
        }

        val solver = CpSolver()
        solver.parameters.maxTimeInSeconds = secondsPerAttempt
        solver.parameters.numWorkers = 8
        val status = solver.solve(model)
        if (status != CpSolverStatus.OPTIMAL && status != CpSolverStatus.FEASIBLE) return null
        return List(count) { r ->
            CycleRotation(
                corps = corps,
                nightOnly = r < nightOnly,
                lines = List(weeks) { l ->
                    List(7) { d -> at(r, 7 * l + d).entries.firstOrNull { solver.booleanValue(it.value) }?.key }
                },
            )
        }
    }

    /**
     * A mixed rotation keeps one block of nights and one block of days over a
     * turn of the cycle: each day carries the block it belongs to (rest days
     * may belong to either), and the block changes at most twice around the
     * cycle. A day shift comes at least [CycleRhythm.REST_DAYS_AFTER_NIGHTS]
     * rest days after a night.
     */
    // @rule R-RHYTHM-001 at most one night period and one day period per turn of the cycle
    // @rule R-RHYTHM-002 at least 2 rest days between the last night and the next day shift
    // @rule R-RHYTHM-004 a computed cycle follows the rhythm rules
    private fun rhythm(model: CpModel, r: Int, days: Int, at: (Int, Int) -> Map<String, BoolVar>, setting: CycleSetting) {
        fun kind(id: String) = setting.shifts.getValue(id).kind
        val night = List(days) { t -> model.newBoolVar("night_block_${r}_$t") }
        for (t in 0 until days) {
            for ((id, v) in at(r, t)) {
                if (kind(id) == ShiftKind.NIGHT) model.addImplication(v, night[t]) else model.addImplication(v, night[t].not())
            }
        }
        val changes = (0 until days).map { t ->
            model.newBoolVar("block_change_${r}_$t").also { c ->
                val a = night[t]
                val b = night[(t + days - 1) % days]
                // c >= a xor b
                model.addBoolOr(arrayOf(c, a.not(), b))
                model.addBoolOr(arrayOf(c, a, b.not()))
            }
        }
        model.addLessOrEqual(LinearExpr.sum(changes.toTypedArray()), 2)
        for (t in 0 until days) for ((id1, v1) in at(r, t)) if (kind(id1) == ShiftKind.NIGHT) {
            for (o in 1..CycleRhythm.REST_DAYS_AFTER_NIGHTS) for ((id2, v2) in at(r, t + o)) {
                if (kind(id2) != ShiftKind.NIGHT) model.addBoolOr(arrayOf(v1.not(), v2.not()))
            }
        }
    }

    companion object {
        /** The day of the week of day [d] (0 = Monday) of a line. */
        fun dayOf(d: Int): DayOfWeek = DayOfWeek.of(d + 1)
    }
}
