package medroster.hospital

import java.time.DayOfWeek
import java.time.YearMonth

/** A cycle with what checking it found now. */
data class CheckedCycle(val cycle: Cycle, val check: CycleCheck)

/** A cycle that is not saved yet (computed or edited), with what checking it found. */
data class CycleProposal(
    val weeks: Int,
    val nightOnlyRotations: Map<String, Int>,
    val rotations: List<CycleRotation>,
    val check: CycleCheck,
) {
    fun toDraft(): CycleDraft = Cycle("", "", weeks, nightOnlyRotations, rotations).toDraft()
}

/** Why an agent cannot follow a rotation of the cycle. */
enum class AssignmentRejection(val code: String) {
    NO_CYCLE("service_has_no_cycle"),
    AGENT_NOT_IN_SERVICE("agent_not_in_service"),
    NO_SUCH_LINE("no_such_line"),
    PART_TIME_NOT_HANDLED("part_time_not_handled"),
    ROTATION_OF_ANOTHER_CORPS("rotation_of_another_corps"),
    NIGHT_TEAM_AGENT_ON_DAY_ROTATION("night_team_agent_on_day_rotation"),
}

/** Use cases of a service's work cycle (feature F-004). */
class ServiceCycles(
    private val store: HospitalStore,
    private val hospital: HospitalAdmin,
    private val solver: () -> CycleSolver = { CycleSolver() },
) {
    /** The service, if it exists and the user may configure its cycle. */
    // @rule R-CYCLE-005 an admin any service, a cadre de santé their own services
    private fun serviceToConfigure(actor: User, serviceId: String): Outcome<Service> {
        val service = store.service(serviceId)
            ?: return if (actor.role == Role.ADMIN) Outcome.NotFound else Outcome.Forbidden
        return if (AccessPolicy.canConfigureCycle(actor, service)) Outcome.Done(service) else Outcome.Forbidden
    }

    private fun setting(service: Service): CycleSetting = CycleSetting.of(service, store.shiftTypesOfService(service.id))

    /** The service's cycle as saved, checked against the service as it is now, or null when it has none. */
    // @rule R-CYCLE-020 a cycle with problems is a draft
    fun cycle(actor: User, serviceId: String): Outcome<CheckedCycle?> {
        val service = when (val s = serviceToConfigure(actor, serviceId)) {
            is Outcome.Done -> s.value
            else -> return s.refusal()
        }
        val cycle = currentCycle(service) ?: return Outcome.Done(null)
        return Outcome.Done(CheckedCycle(cycle, CycleChecker.check(cycle.weeks, cycle.rotations, setting(service))))
    }

    /**
     * The cycle with only the assignments that still hold: agents still in the
     * service whose details still let them follow their rotation (an agent
     * changed to part time, another corps or the night team since is off it).
     */
    // @rule R-CYCLE-008
    // @rule R-CYCLE-017
    // @rule R-CYCLE-021
    private fun currentCycle(service: Service): Cycle? = store.cycleOfService(service.id)?.let { cycle ->
        val agents = store.agentsOfService(service.id).associateBy { it.id }
        cycle.copy(assignments = cycle.assignments.filter { a ->
            val agent = agents[a.agentId]
            val rotation = cycle.rotations.getOrNull(a.rotation)
            agent != null && rotation != null && assignmentRejection(agent, rotation) == null
        })
    }

    /**
     * Computes a cycle of [weeks] weeks for the service, with the night-only
     * rotations asked for each corps, and checks it. Nothing is saved.
     */
    // @rule R-CYCLE-015 computed by the application
    // @rule R-CYCLE-018 the user picks the weeks; the rotations are worked out
    // @rule R-CYCLE-024 the night-only rotations each corps gets, 0 unless set
    // @rule R-CYCLE-027 checked as soon as it is computed
    fun compute(actor: User, serviceId: String, weeks: Int?, nightOnlyRotations: Map<String, Int?>?): Outcome<CycleProposal> {
        val service = when (val s = serviceToConfigure(actor, serviceId)) {
            is Outcome.Done -> s.value
            else -> return s.refusal()
        }
        // @rule R-CYCLE-013 an annualised service has no cycle
        if (service.annualised) return Outcome.Rejected(CYCLE_WHEN_ANNUALISED)
        val valid = when (val v = CycleDrafts.validate(CycleDraft(weeks, nightOnlyRotations))) {
            is CycleDrafts.Result.Invalid -> return Outcome.Rejected(v.rejection.code)
            is CycleDrafts.Result.Valid -> v
        }
        val setting = setting(service)
        return when (val computed = solver().compute(valid.weeks, valid.nightOnlyRotations, setting)) {
            // @rule R-CYCLE-018
            // @rule R-RHYTHM-005 refused when no cycle meets the staffing under the legal and rhythm rules
            is CycleComputation.Failed -> Outcome.Rejected("staffing_cannot_be_met")
            is CycleComputation.Computed -> Outcome.Done(
                CycleProposal(valid.weeks, valid.nightOnlyRotations, computed.rotations, CycleChecker.check(valid.weeks, computed.rotations, setting)),
            )
        }
    }

    /** Checks a cycle as entered or edited, before it is saved. */
    // @rule R-CYCLE-027 checked as soon as it is edited, before saving
    // @rule R-CYCLE-015 the checks run again after a change by hand
    fun check(actor: User, serviceId: String, draft: CycleDraft): Outcome<CycleProposal> {
        val service = when (val s = serviceToConfigure(actor, serviceId)) {
            is Outcome.Done -> s.value
            else -> return s.refusal()
        }
        // @rule R-CYCLE-013 an annualised service has no cycle
        if (service.annualised) return Outcome.Rejected(CYCLE_WHEN_ANNUALISED)
        return when (val v = CycleDrafts.validate(draft)) {
            is CycleDrafts.Result.Invalid -> Outcome.Rejected(v.rejection.code)
            is CycleDrafts.Result.Valid -> Outcome.Done(CycleProposal(v.weeks, v.nightOnlyRotations, v.rotations, CycleChecker.check(v.weeks, v.rotations, setting(service))))
        }
    }

    /** Changes one day of one line of a cycle being edited, and checks it again. */
    // @rule R-CYCLE-015 any day of any line, then the checks run again
    fun changeDay(actor: User, serviceId: String, draft: CycleDraft, rotation: Int, line: Int, day: DayOfWeek, entry: String): Outcome<CycleProposal> =
        check(actor, serviceId, CycleDrafts.withDay(draft, rotation, line, day, entry))

    /** Saves the service's first cycle; a cycle with problems is saved as a draft. */
    // @rule R-CYCLE-004 a single cycle per service
    // @rule R-CYCLE-020 saved even with problems, as a draft
    fun create(actor: User, serviceId: String, draft: CycleDraft): Outcome<CheckedCycle> = store.transaction {
        save(actor, serviceId, draft, creating = true)
    }

    /** Replaces the service's cycle; rosters already computed keep the cycle they were computed from. */
    // @rule R-CYCLE-005 created and changed by admins and the service's cadres
    // @rule R-CYCLE-014 rosters already computed are not changed
    fun update(actor: User, serviceId: String, draft: CycleDraft): Outcome<CheckedCycle> = store.transaction {
        save(actor, serviceId, draft, creating = false)
    }

    private fun save(actor: User, serviceId: String, draft: CycleDraft, creating: Boolean): Outcome<CheckedCycle> {
        val service = when (val s = serviceToConfigure(actor, serviceId)) {
            is Outcome.Done -> s.value
            else -> return s.refusal()
        }
        // @rule R-CYCLE-013
        if (service.annualised) return Outcome.Rejected(CYCLE_WHEN_ANNUALISED)
        val existing = store.cycleOfService(serviceId)
        // @rule R-CYCLE-004 a single cycle per service
        if (creating && existing != null) return Outcome.Rejected("service_already_has_a_cycle")
        if (!creating && existing == null) return Outcome.NotFound
        val v = when (val r = CycleDrafts.validate(draft)) {
            is CycleDrafts.Result.Invalid -> return Outcome.Rejected(r.rejection.code)
            is CycleDrafts.Result.Valid -> r
        }
        val kept = existing?.assignments.orEmpty().filter { a ->
            val rotation = v.rotations.getOrNull(a.rotation)
            val agent = store.agent(a.agentId)
            rotation != null && agent != null && a.startingLine < v.weeks && assignmentRejection(agent, rotation) == null
        }
        val cycle = Cycle(existing?.id ?: store.newId(), serviceId, v.weeks, v.nightOnlyRotations, v.rotations, kept)
        store.saveCycle(cycle)
        return Outcome.Done(CheckedCycle(cycle, CycleChecker.check(cycle.weeks, cycle.rotations, setting(service))))
    }

    /** Deletes the service's cycle; rosters already computed keep it. */
    // @rule R-CYCLE-014 deleting is allowed, existing rosters unchanged
    fun delete(actor: User, serviceId: String): Outcome<Unit> = store.transaction {
        when (val s = serviceToConfigure(actor, serviceId)) {
            is Outcome.Done -> if (store.cycleOfService(serviceId) == null) Outcome.NotFound else Outcome.Done(store.deleteCycle(serviceId))
            else -> s.refusal()
        }
    }

    /** Why the agent cannot follow the rotation, or null. */
    // @rule R-CYCLE-008 full-time agents only
    // @rule R-CYCLE-017 a rotation of their own corps
    // @rule R-CYCLE-021 a night-team agent only follows night-only rotations; a day/night agent any
    // @rule R-SHIFT-010 a night-team agent works night shifts only
    fun assignmentRejection(agent: Agent, rotation: CycleRotation): AssignmentRejection? = when {
        !agent.fullTime -> AssignmentRejection.PART_TIME_NOT_HANDLED
        agent.corps != rotation.corps -> AssignmentRejection.ROTATION_OF_ANOTHER_CORPS
        agent.team == Team.NUIT && !rotation.nightOnly -> AssignmentRejection.NIGHT_TEAM_AGENT_ON_DAY_ROTATION
        else -> null
    }

    /** Has the agent follow a rotation of the service's cycle from a starting line, instead of any earlier one. */
    // @rule R-CYCLE-016 one rotation and a starting line per agent
    fun assign(actor: User, serviceId: String, agentId: String, rotation: Int, startingLine: Int): Outcome<Cycle> = store.transaction {
        val service = when (val s = serviceToConfigure(actor, serviceId)) {
            is Outcome.Done -> s.value
            else -> return@transaction s.refusal()
        }
        val cycle = currentCycle(service) ?: return@transaction Outcome.Rejected(AssignmentRejection.NO_CYCLE.code)
        val agent = store.agent(agentId)?.takeIf { it.serviceId == serviceId }
            ?: return@transaction Outcome.Rejected(AssignmentRejection.AGENT_NOT_IN_SERVICE.code)
        val target = cycle.rotations.getOrNull(rotation)
        if (target == null || startingLine !in 0 until cycle.weeks) return@transaction Outcome.Rejected(AssignmentRejection.NO_SUCH_LINE.code)
        assignmentRejection(agent, target)?.let { return@transaction Outcome.Rejected(it.code) }
        // @rule R-CYCLE-016 one cycle per agent
        val updated = cycle.copy(assignments = cycle.assignments.filter { it.agentId != agentId } + CycleAssignment(agentId, rotation, startingLine))
        store.saveCycle(updated)
        Outcome.Done(updated)
    }

    /** Takes the agent off the service's cycle. */
    fun unassign(actor: User, serviceId: String, agentId: String): Outcome<Cycle> = store.transaction {
        val service = when (val s = serviceToConfigure(actor, serviceId)) {
            is Outcome.Done -> s.value
            else -> return@transaction s.refusal()
        }
        val cycle = currentCycle(service) ?: return@transaction Outcome.NotFound
        val updated = cycle.copy(assignments = cycle.assignments.filter { it.agentId != agentId })
        store.saveCycle(updated)
        Outcome.Done(updated)
    }

    /**
     * Records a roster computed from the service's cycle for [period]. Only a
     * cycle with no problem can be used; the roster keeps the cycle as it was.
     */
    // @rule R-CYCLE-004 rosters are computed from the service's cycle
    // @rule R-CYCLE-020 only a cycle with no problem
    // @rule R-CYCLE-014 the roster keeps the cycle it was computed from
    fun computeRoster(serviceId: String, period: YearMonth): Outcome<Roster> = store.transaction {
        val service = store.service(serviceId) ?: return@transaction Outcome.NotFound
        // @rule R-CYCLE-013 an annualised service has no cycle: one kept from before it was annualised is not used
        if (service.annualised) return@transaction Outcome.Rejected(CYCLE_WHEN_ANNUALISED)
        val cycle = store.cycleOfService(serviceId) ?: return@transaction Outcome.Rejected(AssignmentRejection.NO_CYCLE.code)
        if (!CycleChecker.check(cycle.weeks, cycle.rotations, setting(service)).valid) return@transaction Outcome.Rejected("cycle_has_problems")
        hospital.recordComputedRoster(serviceId, period)?.let { Outcome.Done(it) } ?: Outcome.NotFound
    }

    private fun Outcome<*>.refusal(): Outcome<Nothing> = when (this) {
        is Outcome.Done -> error("not a refusal")
        Outcome.Forbidden -> Outcome.Forbidden
        Outcome.NotFound -> Outcome.NotFound
        is Outcome.Rejected -> this
    }

    companion object {
        // @rule R-CYCLE-013
        const val CYCLE_WHEN_ANNUALISED = "service_is_annualised"
    }
}
