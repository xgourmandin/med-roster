// The tai adapter for F-001 to F-005: maps the generated steps (tests/spec/)
// onto the real code in medroster.hospital. It holds no expected values: it sets up
// data through the real use cases, runs them and reports what they returned.
package tai

import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.orNull
import io.kotest.property.arbitrary.shuffle
import io.kotest.property.arbitrary.subsequence
import java.time.LocalDate
import java.time.YearMonth
import medroster.hospital.Agent
import medroster.hospital.AgentAdded
import medroster.hospital.AgentDraft
import medroster.hospital.AgentManagement
import medroster.hospital.AgentStatus
import medroster.hospital.LocalAgentAccounts
import medroster.hospital.EstablishmentCategory
import medroster.hospital.FormalRecord
import medroster.hospital.HospitalAdmin
import medroster.hospital.InMemoryHospitalStore
import medroster.hospital.NightHoursCounter
import medroster.hospital.NightPeriod
import medroster.hospital.OncallService
import medroster.hospital.Outcome
import medroster.hospital.Role
import medroster.hospital.Service
import medroster.hospital.ServiceDraft
import medroster.hospital.DayKind
import medroster.hospital.ServiceShifts
import medroster.hospital.ShiftKind
import medroster.hospital.ShiftRules
import medroster.hospital.ShiftTimes
import medroster.hospital.ShiftType
import medroster.hospital.ShiftTypeDraft
import medroster.hospital.StaffingDraft
import medroster.hospital.Team
import medroster.hospital.User
import medroster.hospital.WorkPattern
import medroster.hospital.Cycle
import medroster.hospital.CycleChecker
import medroster.hospital.CycleDraft
import medroster.hospital.CycleDrafts
import medroster.hospital.CycleProposal
import medroster.hospital.CycleRotation
import medroster.hospital.CycleRules
import medroster.hospital.CycleSetting
import medroster.hospital.CoverageProblem
import medroster.hospital.LineProblem
import medroster.hospital.REST
import medroster.hospital.RotationDraft
import medroster.hospital.ServiceCycles
import medroster.hospital.CycleSolver
import medroster.hospital.Staffing
import java.time.DayOfWeek
import java.time.LocalDateTime

/**
 * One hospital, built through the real use cases. Names in the spec's facts
 * (services, cadres, agents) are mapped to the ids the code generates.
 */
class World {
    val store = InMemoryHospitalStore()
    val hospital = HospitalAdmin(store)
    val agentManagement = AgentManagement(store, LocalAgentAccounts())
    val shifts = ServiceShifts(store, kotlin.random.Random(7))
    val cycles = ServiceCycles(store, hospital, solver = { sharedSolver })
    val admin = User("admin", Role.ADMIN).also(store::addUser)
    private val fixtureCadre = cadre("fixture-cadre")

    fun cadre(name: String): User =
        store.user(name) ?: User(name, Role.CADRE_DE_SANTE).also(store::addUser)

    fun user(role: String, id: String = "current-user"): User =
        User(id, Role.fromCode(role) ?: error("unknown user_role $role")).also(store::addUser)

    /** A draft that passes validation, for facts that only describe part of a service. */
    fun baseDraft(name: String = "Fixture service"): ServiceDraft = ServiceDraft(
        name = name,
        code = name.uppercase(),
        cadreIds = setOf(fixtureCadre.id),
        nightPeriod = NightPeriod.DEFAULT,
    )

    fun serviceByName(name: String): Service? = store.services().firstOrNull { it.name == name }

    /** The service of that name, created by the admin if it does not exist yet. */
    fun ensureService(name: String): Service =
        serviceByName(name) ?: done(hospital.createService(admin, baseDraft(name)))

    /** Makes [user] a cadre de santé of each named service (when the user is one). */
    fun assignTo(user: User, services: List<String>) {
        if (user.role != Role.CADRE_DE_SANTE) return
        services.forEach { done(hospital.assignCadre(admin, ensureService(it).id, user.id)) }
    }

    fun <T> done(outcome: Outcome<T>): T =
        (outcome as? Outcome.Done)?.value ?: error("fixture setup failed: $outcome")

    /** Overlays the spec's service facts (flat or as a `service` object) on [base]. */
    fun draft(base: ServiceDraft, facts: Map<String, Any?>): ServiceDraft {
        var d = base
        for ((key, value) in facts) {
            d = when (key) {
                "name" -> d.copy(name = value as String?)
                "code" -> d.copy(code = value as String?)
                "cadres" -> d.copy(cadreIds = (value as List<*>?)?.map { cadre(it as String).id }?.toSet())
                "night_period" -> d.copy(nightPeriod = (value as String?)?.let { NightPeriod.parse(it) ?: error("bad night period $it") })
                "continuity_derogation" -> d.copy(continuityDerogation = value as Boolean?)
                "discontinuous_derogation" -> d.copy(discontinuousDerogation = value as Boolean?)
                "home_care" -> d.copy(homeCare = value as Boolean?)
                "comite_social_opinion" -> d.copy(comiteSocialOpinion = record(value))
                "daily_rest_11h_agreement" -> d.copy(dailyRest11hAgreement = value as Boolean?)
                "annualised" -> d.copy(annualised = value as Boolean?)
                "collective_agreement" -> d.copy(collectiveAgreement = record(value))
                "chambre_de_veille" -> d.copy(chambreDeVeille = value as Boolean?)
                "internat_all_year" -> d.copy(internatAllYear = value as Boolean?)
                "oncall_service" -> d.copy(oncallService = (value as String?)?.let { OncallService.fromCode(it) ?: error("bad oncall $it") })
                else -> d
            }
        }
        return d
    }

    private fun record(value: Any?): FormalRecord? = (value as Map<*, *>?)?.let {
        FormalRecord(LocalDate.parse(it["date"] as String), it["reference"] as String)
    }

    /**
     * A saved service's details (Service.details(), in its order) in the spec's
     * vocabulary: the field "cadres_de_sante" is "cadres" in the examples, and
     * values become JSON-like literals.
     */
    fun facts(service: Service): Map<String, Any?> = service.details().entries.associate { (field, value) ->
        val key = if (field == "cadres_de_sante") "cadres" else field
        key to when (value) {
            is NightPeriod -> value.label
            is OncallService -> value.code
            is FormalRecord -> mapOf("date" to value.date.toString(), "reference" to value.reference)
            is Set<*> -> value.toList()
            else -> value
        }
    }

    /**
     * The F-001 examples' agents ("A", or {name, team, work_pattern}), created
     * in the service by the admin through the real use case. The name is the
     * first name; the last name and the email are fixture values.
     */
    fun saveAgents(service: Service, agents: List<*>) {
        agents.forEach { a ->
            val name = if (a is Map<*, *>) a["name"] as String else a as String
            val facts = (a as? Map<*, *>).orEmpty().filterKeys { it != "name" }
            @Suppress("UNCHECKED_CAST")
            val draft = agentDraft(AgentDraft(firstName = name, lastName = "Fixture", email = "${name.lowercase()}@fixture.test", corps = FIXTURE_CORPS), facts as Map<String, Any?>)
            done(agentManagement.createAgent(admin, service.id, draft))
        }
    }

    /** Overlays the spec's agent facts on [base]. */
    fun agentDraft(base: AgentDraft, facts: Map<String, Any?>): AgentDraft {
        var d = base
        for ((key, value) in facts) {
            d = when (key) {
                "first_name" -> d.copy(firstName = value as String?)
                "last_name" -> d.copy(lastName = value as String?)
                "email" -> d.copy(email = value as String?)
                "team" -> d.copy(team = (value as String?)?.let { Team.fromCode(it) ?: error("bad team $it") })
                "work_pattern" -> d.copy(workPattern = (value as String?)?.let { WorkPattern.fromCode(it) ?: error("bad pattern $it") })
                "corps" -> d.copy(corps = value as String?)
                "full_time" -> d.copy(fullTime = value as Boolean?)
                "agent_status" -> d.copy(status = (value as String?)?.let { AgentStatus.fromCode(it) ?: error("bad status $it") })
                "time_counted_in_days" -> d.copy(timeCountedInDays = value as Boolean?)
                else -> d
            }
        }
        return d
    }

    /** A new agent's draft: fixture identity under the spec's facts. */
    fun newAgentDraft(facts: Map<String, Any?>, email: String = "fixture.agent@chu.fr"): AgentDraft =
        agentDraft(AgentDraft(firstName = "Fixture", lastName = "Agent", email = email, corps = FIXTURE_CORPS), facts)

    /**
     * An existing agent with that email, in the named service or, for a null
     * service, without one: created by the admin in a holding service that the
     * admin then deletes (agents outlive their service).
     */
    fun existingAgent(email: String, serviceName: String?): Agent {
        val home = ensureService(serviceName ?: "Holding service")
        val agent = done(agentManagement.createAgent(admin, home.id, newAgentDraft(emptyMap(), email))).agent
        if (serviceName == null) done(hospital.deleteService(admin, home.id, confirmed = true))
        return store.agent(agent.id)!!
    }

    fun serviceName(id: String?): String? = id?.let { store.service(it)?.name }

    /** A saved agent's facts in the spec's vocabulary (service by name, codes for enums). */
    fun facts(agent: Agent): Map<String, Any?> = agent.details().mapValues { (field, value) ->
        when (value) {
            is Team -> value.code
            is WorkPattern -> value.code
            is AgentStatus -> value.code
            else -> if (field == "service") serviceName(value as String?) else value
        }
    }

    fun recordRosters(service: Service, periods: List<*>) {
        periods.forEach { hospital.recordComputedRoster(service.id, YearMonth.parse(it as String)) }
    }

    // --- F-003: shift types and staffing -------------------------------------

    /**
     * A service for shift-type facts, created by the admin: the fixture service
     * with the given facts (night_period, continuity_derogation...) on top. The
     * fixture has the continuity derogation (with the comité social's opinion on
     * record), so the 12 h shifts of the examples that say nothing about the
     * derogation are within the daily limits; examples about the limits set it.
     */
    fun shiftService(name: String, facts: Map<String, Any?> = emptyMap()): Service {
        serviceByName(name)?.let { return it }
        val base = baseDraft(name).copy(
            continuityDerogation = true,
            comiteSocialOpinion = FormalRecord(LocalDate.of(2026, 1, 15), "CSE-FIXTURE"),
        )
        @Suppress("UNCHECKED_CAST")
        return done(hospital.createService(admin, draft(base, facts.filterKeys { it != "code" && it != "shift_types" })))
    }
}

/** A clock time "HH:MM" as minutes. */
fun minutes(clock: Any?): Int = ShiftTimes.parseClock(clock as String) ?: error("bad time $clock")

/** The explicit times of a shift-type fact, if it gives a start or an end. */
fun explicitTimes(fact: Any?): List<ShiftTimes> {
    val m = fact as? Map<*, *> ?: return emptyList()
    val periods = (m["periods"] as List<*>?)?.map { p -> (p as Map<*, *>).let { ShiftTimes(minutes(it["start_time"]), minutes(it["end_time"])) } }
    if (periods != null) return periods
    if (m["start_time"] != null && m["end_time"] != null) return listOf(ShiftTimes(minutes(m["start_time"]), minutes(m["end_time"])))
    return emptyList()
}

/**
 * Fixture times for the shift types of an example that gives none: 2-hour
 * slots that overlap neither the example's own times nor each other.
 */
class Slots(taken: List<ShiftTimes>) {
    private val used = taken.toMutableList()
    fun next(): ShiftTimes {
        val slot = (0 until 24).map { ShiftTimes(it * 60, (it * 60 + 120) % 1440) }
            .first { s -> used.none { ShiftRules.overlap(it, s) } }
        used += slot
        return slot
    }
}

/**
 * A shift-type fact as a draft: a bare string is a code; a map gives the
 * fields under the spec's names. Examples about other things leave out the
 * name or the times: a missing name gets a fixture name and missing times
 * (no start, end or periods given) get a free fixture slot. The code is never
 * filled in.
 */
fun shiftDraft(fact: Any?, slots: Slots): ShiftTypeDraft {
    val m: Map<*, *> = if (fact is String) mapOf("code" to fact) else fact as Map<*, *>
    val explicit = m.containsKey("start_time") || m.containsKey("end_time") || m.containsKey("periods")
    return ShiftTypeDraft(
        name = if (m.containsKey("name")) m["name"] as String? else "Fixture ${m["code"] ?: "shift"}",
        code = m["code"] as String?,
        color = m["color"] as String?,
        periods = if (explicit) exactPeriods(m) else listOf(slots.next()),
    )
}

/** A shift-type fact as a draft with only the fields it gives: no fixture values. */
fun exactShiftDraft(m: Map<*, *>): ShiftTypeDraft = ShiftTypeDraft(
    name = m["name"] as String?,
    code = m["code"] as String?,
    color = m["color"] as String?,
    periods = exactPeriods(m),
)

private fun exactPeriods(m: Map<*, *>): List<ShiftTimes> =
    (m["periods"] as List<*>?)?.map { p -> (p as Map<*, *>).let { ShiftTimes(minutes(it["start_time"]), minutes(it["end_time"])) } }
        ?: if (m["start_time"] != null && m["end_time"] != null) listOf(ShiftTimes(minutes(m["start_time"]), minutes(m["end_time"]))) else emptyList()

/**
 * A staffing fact of one shift type as a draft: either numbers per corps,
 * which apply to weekdays and weekends alike, or {weekday: ..., weekend: ...}.
 */
fun staffingDraft(fact: Any?): StaffingDraft {
    val m = fact as Map<*, *>
    fun numbers(x: Any?): Map<String, Int?> = (x as Map<*, *>?).orEmpty().entries.associate { (k, v) -> k as String to (v as Number?)?.toInt() }
    return if (m.keys.any { it == "weekday" || it == "weekend" }) {
        StaffingDraft(mapOf(DayKind.WEEKDAY to numbers(m["weekday"]), DayKind.WEEKEND to numbers(m["weekend"])))
    } else {
        StaffingDraft(mapOf(DayKind.WEEKDAY to numbers(m), DayKind.WEEKEND to numbers(m)))
    }
}

/** A saved staffing in the spec's shape: one map when weekdays and weekends need the same, else both. */
fun staffingFacts(t: ShiftType): Any = t.staffing.on(DayKind.WEEKDAY).let { weekday ->
    val weekend = t.staffing.on(DayKind.WEEKEND)
    if (weekday == weekend) weekday else mapOf("weekday" to weekday, "weekend" to weekend)
}

/**
 * The shift-type drafts of an example: its shift types (codes or maps), then
 * the shift types its staffing names that are not among them, each with the
 * staffing given for its code.
 */
fun shiftDrafts(shiftTypes: List<*>, staffing: Map<*, *>?): List<ShiftTypeDraft> {
    val facts = shiftTypes + staffing.orEmpty().keys.filter { code -> shiftTypes.none { it == code || (it as? Map<*, *>)?.get("code") == code } }
    val slots = Slots(facts.flatMap(::explicitTimes))
    return facts.map { fact ->
        val draft = shiftDraft(fact, slots)
        staffing?.get(draft.code)?.let { draft.copy(staffing = staffingDraft(it)) } ?: draft
    }
}

/**
 * Whether an agent of the given team may work a shift type of the given kind:
 * the agent is created in a service, and the shift type is given times whose
 * kind, worked out by the code, is the one the example names (the service's
 * whole night period for a night shift, 08:00-16:00 for a day shift).
 */
fun agentMayWork(w: World, agent: Map<*, *>, shiftType: Map<*, *>): Boolean {
    val service = w.shiftService("Fixture service")
    val night = service.nightPeriod
    val times = if (shiftType["kind"] == "night") ShiftTimes(night.startMinute, night.endMinute) else ShiftTimes(8 * 60, 16 * 60)
    val saved = w.done(w.shifts.addShiftType(w.admin, service.id, ShiftTypeDraft(name = "Fixture", code = shiftType["code"] as String, periods = listOf(times))))
    check(w.done(w.shifts.kinds(w.admin, service.id))[saved.id]?.code == shiftType["kind"]) { "fixture shift is not of kind ${shiftType["kind"]}" }
    @Suppress("UNCHECKED_CAST")
    val created = w.done(w.agentManagement.createAgent(w.admin, service.id, w.newAgentDraft(agent as Map<String, Any?>))).agent
    return w.shifts.mayWork(created, saved, service)
}

private fun strings(value: Any?): List<String> = (value as List<*>?).orEmpty().map { it as String }

private fun allowed(outcome: Outcome<*>): Boolean = outcome is Outcome.Done

private fun reason(outcome: Outcome<*>): String? = (outcome as? Outcome.Rejected)?.reason

private val serviceFactKeys = setOf(
    "comite_social_opinion", "continuity_derogation", "discontinuous_derogation", "home_care",
    "collective_agreement", "daily_rest_11h_agreement", "annualised",
)

private val openDetailsOf = Regex("the user opens the details of (.+)")
private val suggestionsFor = Regex("the user looks for an existing agent to add to (.+)")
private val addedTo = Regex("(?:the agent is added to|the user adds the agent to) (.+)")

class HospitalAdapter : Adapter {
    private var world = World()
    private val facts = LinkedHashMap<String, Any?>()
    private val results = LinkedHashMap<String, Any?>()

    override fun reset() {
        world = World()
        facts.clear()
        results.clear()
    }

    override fun setContext(context: String) {
        // F-001 and F-002 have a single context (fph_agent): nothing changes with it.
    }

    override fun set(key: String, value: Any?) {
        facts[key] = value
    }

    override fun get(key: String): Any? {
        if (!results.containsKey(key)) throw AssertionError("the action did not produce \"$key\"; results: $results")
        return results[key]
    }

    /** The acting user: of the given role and services, or the admin when no role is given. */
    private fun actor(): User {
        // F-003 examples give the user as {role, services}.
        (facts["user"] as Map<*, *>?)?.let { u ->
            return world.user(u["role"] as String).also { world.assignTo(it, strings(u["services"])) }
        }
        val role = facts["user_role"] as String? ?: return world.admin
        val services = strings(facts["user_services"]) + listOfNotNull(facts["user_service"] as String?)
        return world.user(role).also { world.assignTo(it, services) }
    }

    /** The service of an F-003 example: named by a string, or described by a map (code, night period...). */
    private fun shiftServiceOf(fact: Any?): Service = when (fact) {
        is String -> world.shiftService(fact)
        is Map<*, *> -> @Suppress("UNCHECKED_CAST") world.shiftService(fact["code"] as String? ?: "Fixture service", fact as Map<String, Any?>)
        else -> world.shiftService("Fixture service")
    }

    /** Records what saving shift types produced: allowed, reason, saved, staffing by code. */
    private fun shiftsSaved(outcome: Outcome<List<ShiftType>>) {
        results["allowed"] = allowed(outcome)
        results["saved"] = allowed(outcome)
        results["reason"] = reason(outcome)
        if (outcome is Outcome.Done) results["staffing"] = outcome.value.associate { it.code to staffingFacts(it) }
    }

    /** The service's shift types and staffing, as given by the example, saved by the admin. */
    private fun saveShiftsOf(service: Service, shiftTypes: List<*>, staffing: Map<*, *>?): Outcome<List<ShiftType>> =
        world.shifts.saveShiftTypes(world.admin, service.id, shiftDrafts(shiftTypes, staffing))

    /** Records what adding an agent produced, in the spec's vocabulary. */
    private fun added(outcome: Outcome<AgentAdded>, agentId: String?) {
        val w = world
        results["allowed"] = allowed(outcome)
        results["reason"] = reason(outcome)
        val id = (outcome as? Outcome.Done)?.value?.agent?.id ?: agentId
        val agent = id?.let { w.store.agent(it) }
        if (outcome is Outcome.Done) {
            results["agent_created"] = outcome.value.created
            results["changed"] = outcome.value.changed
        }
        if (agent != null) {
            results += w.facts(agent).filterKeys { it in setOf("full_time", "team", "work_pattern", "corps") }
            results["agent_service"] = w.serviceName(agent.serviceId)
            val user = w.store.user(agent.id)
            results["user_exists"] = user != null
            results["user_email"] = user?.email
            results["user_role"] = user?.role?.code
        }
    }

    override fun perform(action: String) {
        val w = world
        when (action) {
            "the user edits the details of any service" -> {
                val service = w.ensureService("Fixture service")
                results["allowed"] = allowed(w.hospital.updateService(actor(), service.id) { it.copy(homeCare = true) })
            }
            "the user creates a new service" ->
                results["allowed"] = allowed(w.hospital.createService(actor(), w.baseDraft("New service")))
            "the user opens the service's details" -> {
                val user = actor()
                results["allowed"] = allowed(w.hospital.service(user, w.ensureService(facts["service"] as String).id))
            }
            "the user changes the service's night period" -> {
                val user = actor()
                val service = w.ensureService(facts["service"] as String)
                results["allowed"] = allowed(w.hospital.setNightPeriod(user, service.id, NightPeriod.FROM_22_TO_07.label))
            }
            "the responsibilities are saved" -> {
                val pairs = if (facts.containsKey("cadre")) strings(facts["services"]).map { facts["cadre"] as String to it }
                else strings(facts["cadres"]).map { it to facts["service"] as String }
                results["allowed"] = pairs.all { (cadre, service) ->
                    allowed(w.hospital.assignCadre(w.admin, w.ensureService(service).id, w.cadre(cadre).id))
                }
            }
            "the user lists services" -> {
                strings(facts["services"]).forEach { w.ensureService(it) }
                val outcome = w.hospital.listServices(actor())
                results["allowed"] = allowed(outcome)
                if (outcome is Outcome.Done) results["visible_services"] = outcome.value.map { it.name }
            }
            "the user assigns the cadre to the service" -> {
                val service = w.ensureService(facts["service"] as String)
                results["allowed"] = allowed(w.hospital.assignCadre(actor(), service.id, w.cadre(facts["cadre"] as String).id))
            }
            "the shift's night hours are counted" -> {
                val shift = ShiftTimes.parse(facts["shift"] as String) ?: error("bad shift ${facts["shift"]}")
                val period = (facts["service_night_period"] as String?)?.let { NightPeriod.parse(it) ?: error("bad night period $it") }
                val counted = NightHoursCounter.count(shift, period)
                results["night_hours"] = counted.hours
                results["night_period_used"] = counted.nightPeriodUsed.label
            }
            "the service's night period is set" -> {
                val service = w.ensureService("Fixture service")
                results["allowed"] = allowed(w.hospital.setNightPeriod(w.admin, service.id, facts["requested_service_night_period"] as String))
            }
            "the admin saves the service" -> {
                val given = facts["service"] as Map<*, *>?
                val flat = facts.filterKeys { it in serviceFactKeys }
                @Suppress("UNCHECKED_CAST")
                val draft = w.draft(w.draft(w.baseDraft(), flat), (given ?: emptyMap<String, Any?>()) as Map<String, Any?>)
                val outcome = w.hospital.createService(w.admin, draft)
                results["allowed"] = allowed(outcome)
                results["reason"] = reason(outcome)
                if (outcome is Outcome.Done) {
                    val saved = w.facts(w.done(w.hospital.service(w.admin, outcome.value.id)))
                    // Fields of the saved service (in its own order) that hold the given value.
                    results["saved_fields_include"] = saved.keys.filter { k -> given.orEmpty().containsKey(k) && saved[k] == given!![k] }
                    results["annualised"] = saved["annualised"]
                    results["continuity_derogation"] = saved["continuity_derogation"]
                    // F-003: the service's shift types and staffing, saved with it.
                    val shiftTypes = given?.get("shift_types") as List<*>?
                    val staffing = facts["staffing"] as Map<*, *>?
                    if (shiftTypes != null || staffing != null) {
                        val shifts = saveShiftsOf(outcome.value, shiftTypes.orEmpty(), staffing)
                        shiftsSaved(shifts)
                        results["allowed"] = allowed(shifts)
                    }
                }
            }
            "the service is saved" -> if (!facts.containsKey("agents")) {
                // F-003: the service with its shift types and staffing.
                val given = facts["service"] as Map<*, *>?
                shiftsSaved(saveShiftsOf(shiftServiceOf(given), given?.get("shift_types") as List<*>? ?: emptyList<Any>(), facts["staffing"] as Map<*, *>?))
            } else {
                // The service holds the agents first, then the admin saves it.
                val service = w.ensureService(facts["service"] as String)
                w.saveAgents(service, facts["agents"] as List<*>)
                results["allowed"] = allowed(w.hospital.updateService(w.admin, service.id) { it.copy(homeCare = true) })
            }
            "the admin saves the new service" -> {
                (facts["existing_services"] as List<*>).forEach {
                    @Suppress("UNCHECKED_CAST")
                    w.done(w.hospital.createService(w.admin, w.draft(w.baseDraft(), it as Map<String, Any?>)))
                }
                @Suppress("UNCHECKED_CAST")
                val outcome = w.hospital.createService(w.admin, w.draft(w.baseDraft(), facts["new_service"] as Map<String, Any?>))
                results["allowed"] = allowed(outcome)
                results["reason"] = reason(outcome)
            }
            "the admin deletes the service" -> {
                val service = w.ensureService(facts["service"] as String)
                w.saveAgents(service, (facts["agents"] as List<*>?).orEmpty())
                w.recordRosters(service, (facts["rosters"] as List<*>?).orEmpty())
                val agentIds = w.store.agentsOfService(service.id).map { it.id }.toSet()
                val outcome = w.hospital.deleteService(w.admin, service.id, facts["confirmed"] as Boolean)
                results["service_deleted"] = w.store.service(service.id) == null
                if (outcome is Outcome.Done) {
                    results["rosters_deleted"] = outcome.value.rostersDeleted.map { it.period.toString() }
                    val kept = w.store.agents().filter { it.id in agentIds }
                    results["agents_kept"] = kept.map { it.firstName }
                    // One value when every kept agent has the same service; the list otherwise.
                    val serviceIds = kept.map { it.serviceId }.distinct()
                    results["agents_service"] = if (serviceIds.size == 1) serviceIds.single() else serviceIds
                }
            }
            "the admin changes the service's night period" -> {
                val before = NightPeriod.parse(facts["roster_2026_03_night_period"] as String) ?: error("bad night period")
                val service = w.done(w.hospital.createService(w.admin, w.baseDraft().copy(nightPeriod = before)))
                val roster = w.hospital.recordComputedRoster(service.id, YearMonth.of(2026, 3)) ?: error("roster not recorded")
                w.done(w.hospital.setNightPeriod(w.admin, service.id, facts["new_night_period"] as String))
                results["roster_2026_03_night_period"] = w.store.rostersOfService(service.id).single { it.id == roster.id }.nightPeriod.label
                results["next_roster_night_period"] = w.hospital.nightPeriodForNextRoster(service.id)?.label
            }
            "the admin creates a service" -> {
                val service = w.done(w.hospital.createService(w.admin, w.baseDraft()))
                results["service_establishment"] = service.establishmentId
            }
            "the user saves the hospital configuration" -> {
                val category = (facts["establishment_category"] as String?)?.let { EstablishmentCategory.fromCode(it) ?: error("bad category $it") }
                results["allowed"] = allowed(w.hospital.saveHospitalConfiguration(actor(), true, category))
            }
            "the user changes the establishment category" ->
                results["allowed"] = allowed(w.hospital.saveHospitalConfiguration(actor(), true, EstablishmentCategory.L5_5))
            // --- F-002: agents of a service ---------------------------------
            "the user edits the agent" -> {
                val agent = w.existingAgent("edited.agent@chu.fr", facts["agent_service"] as String)
                results["allowed"] = allowed(w.agentManagement.updateAgent(actor(), agent.id) { it.copy(team = Team.NUIT) })
            }
            "the user adds an agent to the service" -> {
                val user = actor()
                val service = w.ensureService(facts["service"] as String)
                results["allowed"] = allowed(w.agentManagement.createAgent(user, service.id, w.newAgentDraft(emptyMap())))
            }
            "the agent is saved" -> {
                @Suppress("UNCHECKED_CAST")
                val given = facts["agent"] as Map<String, Any?>
                val outcome = w.agentManagement.createAgent(actor(), w.ensureService("cardiologie").id, w.agentDraft(AgentDraft(), given))
                results["allowed"] = allowed(outcome)
                if (outcome is Outcome.Done) {
                    val saved = w.facts(w.store.agent(outcome.value.agent.id)!!)
                    // Fields of the saved agent (in its own order) that hold the given value.
                    results["saved_fields_include"] = saved.keys.filter { k -> given.containsKey(k) && saved[k] == given[k] }
                }
            }
            "the agent is added" -> {
                val service = w.ensureService("cardiologie")
                (facts["existing_agents"] as List<*>).forEach { w.existingAgent((it as Map<*, *>)["email"] as String, service.name) }
                @Suppress("UNCHECKED_CAST")
                added(w.agentManagement.createAgent(actor(), service.id, w.agentDraft(AgentDraft(), facts["new_agent"] as Map<String, Any?>)), null)
            }
            "the agent is added to the service" -> {
                val service = w.ensureService(facts["service"] as String)
                val agent = w.existingAgent(facts["agent"] as String, facts["agent_service"] as String?)
                val periods = strings(facts["computed_rosters"])
                w.recordRosters(service, periods)
                added(w.agentManagement.addExistingAgent(actor(), service.id, agent.email), agent.id)
                val rosters = w.store.rostersOfService(service.id)
                periods.forEach { p ->
                    results["roster_${p.replace('-', '_')}_includes_agent"] = agent.id in rosters.single { it.period.toString() == p }.agentIds
                }
                // The next roster: computed for the month after the last one computed.
                val nextPeriod = rosters.maxOfOrNull { it.period }?.plusMonths(1) ?: YearMonth.of(2027, 1)
                results["next_roster_includes_agent"] = agent.id in w.hospital.recordComputedRoster(service.id, nextPeriod)!!.agentIds
            }
            // --- F-003: shift types and staffing ------------------------------
            "the user changes the day shift's required nurses from 4 to 5" -> {
                val service = shiftServiceOf(facts["service"])
                val day = w.done(saveShiftsOf(service, listOf(mapOf("code" to "J", "start_time" to "08:00", "end_time" to "16:00")), mapOf("J" to mapOf("infirmiers" to 4L)))).single()
                val user = actor()
                val outcome = w.shifts.setStaffing(user, service.id, day.id, staffingDraft(mapOf("infirmiers" to 5L)))
                results["allowed"] = allowed(outcome)
            }
            "the user changes a shift type of the service" -> {
                val service = shiftServiceOf(facts["service"])
                val shift = w.done(saveShiftsOf(service, listOf("J"), null)).single()
                val user = actor()
                results["allowed"] = allowed(w.shifts.updateShiftType(user, service.id, shift.id) { it.copy(name = "Renamed") })
            }
            "the services are saved" -> {
                results["allowed"] = (facts["services"] as List<*>).map { it as Map<*, *> }.all { s ->
                    allowed(saveShiftsOf(shiftServiceOf(s), s["shift_types"] as List<*>? ?: emptyList<Any>(), null))
                }
            }
            "the service's shift types are saved" -> {
                val given = facts["service"] as Map<*, *>
                shiftsSaved(saveShiftsOf(shiftServiceOf(given), given["shift_types"] as List<*>, null))
            }
            "the shift type is saved" -> {
                val service = shiftServiceOf(facts["service"])
                val given = facts["shift_type"] as Map<*, *>
                val outcome = w.shifts.addShiftType(w.admin, service.id, shiftDraft(given, Slots(explicitTimes(given))))
                results["allowed"] = allowed(outcome)
                results["reason"] = reason(outcome)
                if (outcome is Outcome.Done) {
                    results["kind"] = w.done(w.shifts.kinds(w.admin, service.id))[outcome.value.id]?.code
                    val saved = w.done(w.shifts.shiftTypes(w.admin, service.id)).single { it.id == outcome.value.id }.details()
                    // Fields of the saved shift type (in its own order) that hold the given value.
                    results["saved_fields_include"] = saved.keys.filter { k -> given.containsKey(k) && saved[k] == given[k] }
                }
            }
            "the new shift type is saved" -> {
                val serviceFact = facts["service"]
                val service = shiftServiceOf(serviceFact)
                val existing = (facts["existing_shift_types"] as List<*>?) ?: ((serviceFact as? Map<*, *>)?.get("shift_types") as List<*>?).orEmpty()
                val new = facts["new_shift_type"] as Map<*, *>
                val slots = Slots((existing + listOf(new)).flatMap(::explicitTimes))
                w.done(w.shifts.saveShiftTypes(w.admin, service.id, existing.map { shiftDraft(it, slots) }))
                val outcome = w.shifts.addShiftType(w.admin, service.id, shiftDraft(new, slots))
                results["allowed"] = allowed(outcome)
                results["saved"] = allowed(outcome)
                results["reason"] = reason(outcome)
                if (outcome is Outcome.Done) {
                    val color = outcome.value.color
                    results["color_set"] = color.isNotBlank()
                    // The other shift types' colours that the new colour is not.
                    results["color_not_in"] = w.done(w.shifts.shiftTypes(w.admin, service.id))
                        .filter { it.id != outcome.value.id }.map { it.color }.filter { !it.equals(color, ignoreCase = true) }
                }
            }
            "the agent is checked for the shift" -> checkAgentForShift()
            "the cadre deletes shift type N12 and the February roster is computed" -> {
                val service = shiftServiceOf(facts["service"])
                val cadre = w.cadre("Cadre of ${service.name}")
                w.done(w.hospital.assignCadre(w.admin, service.id, cadre.id))
                val computed = facts["computed_roster"] as Map<*, *>
                val saved = w.done(saveShiftsOf(service, computed["shifts"] as List<*>, null))
                val month = YearMonth.parse(computed["month"] as String)
                w.hospital.recordComputedRoster(service.id, month) ?: error("roster not recorded")
                w.done(w.shifts.deleteShiftType(cadre, service.id, saved.single { it.code == "N12" }.id))
                val next = month.plusMonths(1)
                w.hospital.recordComputedRoster(service.id, next) ?: error("roster not recorded")
                w.store.rostersOfService(service.id).forEach { r ->
                    results["roster_${r.period.toString().replace('-', '_')}_shifts"] = r.shiftTypes.map { it.code }
                }
            }
            "the staffing requirement for the day is read" -> {
                val service = shiftServiceOf(facts["service"])
                val staffing = facts["staffing"] as Map<*, *>
                w.done(saveShiftsOf(service, emptyList<Any>(), staffing))
                results += w.shifts.staffingOn(service.id, LocalDate.parse(facts["date"] as String))
            }
            else -> {
                val target = addedTo.matchEntire(action)?.groupValues?.get(1)
                val name = openDetailsOf.matchEntire(action)?.groupValues?.get(1)
                val suggestionsTarget = suggestionsFor.matchEntire(action)?.groupValues?.get(1)
                when {
                    target != null -> addTo(target)
                    suggestionsTarget != null -> suggest(suggestionsTarget)
                    name != null -> {
                        val user = actor()
                        results["allowed"] = allowed(w.hospital.service(user, w.ensureService(name).id))
                    }
                    CycleSteps(w, facts, results).perform(action) -> Unit
                    else -> throw AssertionError("tests/TaiAdapter.kt does not map the action \"$action\"")
                }
            }
        }
    }

    private fun checkAgentForShift() {
        results["allowed"] = agentMayWork(world, facts["agent"] as Map<*, *>, facts["shift_type"] as Map<*, *>)
    }

    /**
     * "the user looks for an existing agent to add to X": the given agents
     * (email to service name, null for none) exist; records whether the user
     * may look and the suggested emails, in the order the code gives them.
     */
    private fun suggest(target: String) {
        val w = world
        (facts["agents"] as Map<*, *>?).orEmpty().forEach { (email, service) -> w.existingAgent(email as String, service as String?) }
        val user = actor()
        val outcome = w.agentManagement.agentSuggestions(user, w.ensureService(target).id)
        results["allowed"] = allowed(outcome)
        results["suggested"] = (outcome as? Outcome.Done)?.value?.map { it.email }
    }

    /**
     * "the agent is added to X" / "the user adds the agent to X": a new agent
     * (given as an object, not existing) is created in X; an existing agent
     * (given by email, or agent_exists) is put in X.
     */
    private fun addTo(target: String) {
        val w = world
        val user = actor()
        val service = w.ensureService(target)
        val given = facts["agent"]
        val exists = facts["agent_exists"] as Boolean? ?: (given !is Map<*, *>)
        if (!exists) {
            @Suppress("UNCHECKED_CAST")
            added(w.agentManagement.createAgent(user, service.id, w.agentDraft(AgentDraft(), given as Map<String, Any?>)), null)
        } else {
            val email = (given as? Map<*, *>)?.get("email") as String? ?: given as String? ?: "moved.agent@chu.fr"
            val agent = w.existingAgent(email, facts["agent_service"] as String?)
            added(w.agentManagement.addExistingAgent(user, service.id, agent.email), agent.id)
        }
    }
}

val adapter: Adapter = HospitalAdapter()

// --- Invariants: arbitraries in the vocabulary of each rule's `given`, and a
// check that runs the real code. ---------------------------------------------

private val roles = listOf("admin", "cadre_de_sante", "agent")
private val serviceNames = listOf("cardiologie", "pediatrie", "pneumologie", "urgences", "reanimation")
private val serviceCodes = listOf("CARDIO", "PEDIA", "PNEUMO", "URG", "REA", "ONCO")
private val cadreNames = listOf("Dupont", "Martin", "Durand", "Bernard")
private val nightLabels = NightPeriod.entries.map { it.label }
private val arbRecord: Arb<Map<String, Any?>> = arbitrary {
    mapOf("date" to LocalDate.of(2026, 1, 1).plusDays(Arb.int(0..700).bind().toLong()).toString(), "reference" to "REF-" + Arb.int(1..999).bind())
}
private val arbClock: Arb<String> = arbitrary { "%02d:%02d".format(Arb.int(0..23).bind(), Arb.element(0, 15, 30, 45).bind()) }

/**
 * Independent oracle for night hours: walks the shift minute by minute and
 * counts the minutes whose clock time is inside the night period.
 */
private fun nightMinutes(shift: String, period: NightPeriod): Int {
    val (s, e) = shift.split("-").map { t -> t.split(":").let { it[0].toInt() * 60 + it[1].toInt() } }
    val length = if (e <= s) e + 1440 - s else e - s
    return (0 until length).count { m ->
        val clock = (s + m) % 1440
        if (period.startMinute > period.endMinute) clock >= period.startMinute || clock < period.endMinute
        else clock >= period.startMinute && clock < period.endMinute
    }
}

private fun subset(names: List<String>): Arb<List<String>> = Arb.subsequence(names)

private fun hold(block: (World) -> Boolean): Boolean = block(World())

/** The corps of R-AGENT-011, in the spec's vocabulary. */
private val corpsValues = listOf("infirmiers", "aides_soignants")

private val emails = listOf("marie.durand@chu.fr", "paul.martin@chu.fr", "lea.bernard@chu.fr", "jean.petit@chu.fr")
private fun randomCase(text: String, upper: List<Boolean>): String =
    text.mapIndexed { i, c -> if (upper[i]) c.uppercaseChar() else c }.joinToString("")

/** The corps a fixture agent gets when the spec does not name one (the corps is mandatory). */
const val FIXTURE_CORPS = "infirmiers"

/** Agent facts in the vocabulary of the examples' `agent`. */
private fun arbAgent(withDispositions: Boolean): Arb<Map<String, Any?>> = arbitrary {
    val agent = linkedMapOf<String, Any?>(
        "email" to Arb.element(emails).bind(),
        "first_name" to Arb.element("Marie", "Paul", "Léa").bind(),
        "last_name" to Arb.element("Durand", "Martin", "Bernard").bind(),
        "corps" to Arb.element(corpsValues).bind(),
    )
    if (withDispositions) {
        if (Arb.boolean().bind()) agent["team"] = Arb.element(Team.entries.map { it.code }).bind()
        if (Arb.boolean().bind()) agent["work_pattern"] = Arb.element(WorkPattern.entries.map { it.code }).bind()
        if (Arb.boolean().bind()) agent["full_time"] = Arb.boolean().bind()
        if (Arb.boolean().bind()) agent["agent_status"] = Arb.element(AgentStatus.entries.map { it.code }).bind()
        if (Arb.boolean().bind()) agent["time_counted_in_days"] = Arb.boolean().bind()
    }
    agent
}

/** A new agent is refused as a duplicate exactly when an existing agent has the same email, ignoring case. */
private fun uniqueEmail(f: Facts): Boolean = hold { w ->
    val service = w.ensureService("cardiologie")
    val existing = (f["existing_agents"] as List<*>).map { (it as Map<*, *>)["email"] as String }
    existing.forEach { w.existingAgent(it, service.name) }
    @Suppress("UNCHECKED_CAST")
    val new = f["new_agent"] as Map<String, Any?>
    val clash = existing.any { it.lowercase() == (new["email"] as String).lowercase() }
    val outcome = w.agentManagement.createAgent(w.admin, service.id, w.agentDraft(AgentDraft(), new))
    allowed(outcome) == !clash && (!clash || reason(outcome) == "duplicate_email")
}


private val shiftCodes = listOf("J12", "N12", "M", "S", "N")
private val shiftNames = listOf("Jour 12 h", "Nuit 12 h", "Matin", "Soir", "Nuit")
private val colors = listOf("#FFD54F", "#4FC3F7", "#81C784", "#E57373", "#BA68C8")

/** A shift-type fact with a code and times on a 30-minute grid, lasting a number of hours in [hours]. */
private fun arbShift(code: String, hours: IntRange): Arb<Map<String, Any?>> = arbitrary {
    val start = Arb.int(0..47).bind() * 30
    val length = Arb.int(hours).bind() * 60 + Arb.element(0, 30).bind()
    mapOf("code" to code, "start_time" to ShiftTimes.clock(start), "end_time" to ShiftTimes.clock((start + length) % 1440))
}

private fun arbKindFacts(): Arb<Map<String, Any?>> = arbitrary {
    mapOf("service" to mapOf("night_period" to Arb.element(nightLabels).bind()), "shift_type" to arbShift(Arb.element(shiftCodes).bind(), 1..10).bind())
}

/** The saved shift type's kind is night exactly when more than half its minutes are in the night period (oracle: minute walk). */
private fun kindHolds(f: Facts): Boolean = hold { w ->
    val service = f["service"] as Map<*, *>
    val given = f["shift_type"] as Map<*, *>
    val period = NightPeriod.parse(service["night_period"] as String)!!
    val shift = "${given["start_time"]}-${given["end_time"]}"
    val length = ShiftTimes.parse(shift)!!.let { if (it.endMinute <= it.startMinute) it.endMinute + 1440 - it.startMinute else it.endMinute - it.startMinute }
    val expected = if (2 * nightMinutes(shift, period) > length) "night" else "day"
    @Suppress("UNCHECKED_CAST")
    val s = w.shiftService("Fixture service", service as Map<String, Any?>)
    val outcome = w.shifts.addShiftType(w.admin, s.id, shiftDraft(given, Slots(emptyList())))
    // Never refused for overlapping the night period only in part; always given a kind.
    outcome is Outcome.Done && w.done(w.shifts.kinds(w.admin, s.id))[outcome.value.id]?.code == expected
}

val invariants: Map<String, Invariant> = cycleInvariants() + mapOf(
    "R-ACCESS-001" to Invariant(
        arb = arbitrary { mapOf("user_role" to Arb.element(roles).bind()) },
        holds = { f, _ ->
            hold { w ->
                val actor = w.user(f["user_role"] as String)
                val isAdmin = actor.role == Role.ADMIN
                val service = w.ensureService("Existing")
                allowed(w.hospital.createService(actor, w.baseDraft("Created"))) == isAdmin &&
                    allowed(w.hospital.updateService(actor, service.id) { it.copy(homeCare = true) }) == isAdmin
            }
        },
    ),
    "R-ACCESS-003" to Invariant(
        arb = arbitrary {
            mapOf(
                "service" to Arb.element(serviceNames).bind(),
                "user_role" to Arb.element(roles).bind(),
                "user_services" to subset(serviceNames).bind(),
            )
        },
        holds = { f, _ ->
            hold { w ->
                val actor = w.user(f["user_role"] as String)
                val mine = strings(f["user_services"])
                w.assignTo(actor, mine)
                val service = w.ensureService(f["service"] as String)
                val canView = actor.role == Role.ADMIN || (actor.role == Role.CADRE_DE_SANTE && service.name in mine)
                allowed(w.hospital.service(actor, service.id)) == canView &&
                    allowed(w.hospital.setNightPeriod(actor, service.id, NightPeriod.FROM_22_TO_07.label)) == (actor.role == Role.ADMIN)
            }
        },
    ),
    "R-ACCESS-004" to Invariant(
        arb = arbitrary {
            if (Arb.boolean().bind()) mapOf("cadre" to Arb.element(cadreNames).bind(), "services" to Arb.list(Arb.element(serviceNames), 1..5).bind().distinct())
            else mapOf("cadres" to Arb.list(Arb.element(cadreNames), 1..4).bind().distinct(), "service" to Arb.element(serviceNames).bind())
        },
        holds = { f, _ ->
            hold { w ->
                val pairs = if (f.containsKey("cadre")) strings(f["services"]).map { f["cadre"] as String to it }
                else strings(f["cadres"]).map { it to f["service"] as String }
                pairs.all { (c, s) -> allowed(w.hospital.assignCadre(w.admin, w.ensureService(s).id, w.cadre(c).id)) } &&
                    pairs.all { (c, s) -> w.cadre(c).id in w.serviceByName(s)!!.cadreIds }
            }
        },
    ),
    "R-ACCESS-005" to Invariant(
        arb = arbitrary {
            mapOf(
                "services" to subset(serviceNames).bind(),
                "user_role" to Arb.element(roles).bind(),
                "user_services" to subset(serviceNames).bind(),
            )
        },
        holds = { f, _ ->
            hold { w ->
                strings(f["services"]).forEach { w.ensureService(it) }
                val actor = w.user(f["user_role"] as String)
                w.assignTo(actor, strings(f["user_services"]))
                val all = w.store.services()
                val listed = w.hospital.listServices(actor)
                val expectedVisible = when (actor.role) {
                    Role.ADMIN -> all.map { it.name }.toSet()
                    Role.CADRE_DE_SANTE -> strings(f["user_services"]).toSet()
                    Role.AGENT -> null
                }
                val listOk = if (expectedVisible == null) listed is Outcome.Forbidden
                else listed is Outcome.Done && listed.value.map { it.name }.toSet() == expectedVisible
                listOk && all.all { s -> allowed(w.hospital.service(actor, s.id)) == (expectedVisible?.contains(s.name) == true) }
            }
        },
    ),
    "R-ACCESS-006" to Invariant(
        arb = arbitrary {
            mapOf("cadre" to Arb.element(cadreNames).bind(), "service" to Arb.element(serviceNames).bind(), "user_role" to Arb.element(roles).bind())
        },
        holds = { f, _ ->
            hold { w ->
                val actor = w.user(f["user_role"] as String)
                val service = w.ensureService(f["service"] as String)
                val cadre = w.cadre(f["cadre"] as String)
                val isAdmin = actor.role == Role.ADMIN
                allowed(w.hospital.assignCadre(actor, service.id, cadre.id)) == isAdmin &&
                    allowed(w.hospital.removeCadre(actor, service.id, cadre.id)) == isAdmin
            }
        },
    ),
    "R-EFFECTIVE-007" to Invariant(
        arb = arbitrary {
            if (Arb.boolean().bind()) mapOf("service_night_period" to Arb.element(nightLabels).orNull().bind(), "shift" to "${arbClock.bind()}-${arbClock.bind()}")
            else mapOf("requested_service_night_period" to Arb.element(nightLabels + listOf("20:00-05:00", "21:00-07:00", "23:00-08:00")).bind())
        },
        holds = { f, _ ->
            hold { w ->
                if (f.containsKey("shift")) {
                    val shift = ShiftTimes.parse(f["shift"] as String)!!
                    val period = (f["service_night_period"] as String?)?.let { NightPeriod.parse(it)!! }
                    val counted = NightHoursCounter.count(shift, period)
                    val used = period ?: NightPeriod.DEFAULT
                    counted.nightPeriodUsed == used && counted.hours.multiply(java.math.BigDecimal(60)).toInt() == nightMinutes(f["shift"] as String, used)
                } else {
                    val requested = f["requested_service_night_period"] as String
                    val service = w.ensureService("Fixture service")
                    val outcome = w.hospital.setNightPeriod(w.admin, service.id, requested)
                    allowed(outcome) == (requested in nightLabels) &&
                        (outcome !is Outcome.Done || outcome.value.nightPeriod.label == requested)
                }
            }
        },
    ),
    "R-SERVICE-001" to Invariant(
        arb = arbitrary {
            val continuity = Arb.boolean().bind()
            val discontinuous = Arb.boolean().bind()
            val annualised = Arb.boolean().bind()
            val dailyRest = Arb.boolean().bind()
            mapOf(
                "service" to mapOf(
                    "code" to "C" + Arb.int(1..999).bind(),
                    "name" to Arb.element(serviceNames).bind(),
                    "night_period" to Arb.element(nightLabels).bind(),
                    "cadres" to Arb.list(Arb.element(cadreNames), 1..3).bind().distinct(),
                    "continuity_derogation" to continuity,
                    "discontinuous_derogation" to discontinuous,
                    "comite_social_opinion" to (if (continuity || discontinuous) arbRecord.bind() else null),
                    "home_care" to Arb.boolean().bind(),
                    "annualised" to annualised,
                    "daily_rest_11h_agreement" to dailyRest,
                    "collective_agreement" to (if (annualised || dailyRest) arbRecord.bind() else null),
                    "chambre_de_veille" to Arb.boolean().bind(),
                    "internat_all_year" to Arb.boolean().bind(),
                    "oncall_service" to Arb.element(OncallService.entries.map { it.code }).orNull().bind(),
                ),
            )
        },
        holds = { f, _ ->
            hold { w ->
                @Suppress("UNCHECKED_CAST")
                val given = f["service"] as Map<String, Any?>
                val outcome = w.hospital.createService(w.admin, w.draft(w.baseDraft(), given))
                outcome is Outcome.Done && w.facts(w.done(w.hospital.service(w.admin, outcome.value.id))).let { saved ->
                    given.all { (k, v) ->
                        if (k == "cadres") (saved[k] as List<*>).toSet() == strings(v).map { w.cadre(it).id }.toSet() else saved[k] == v
                    }
                }
            }
        },
    ),
    "R-SERVICE-002" to Invariant(
        arb = arbitrary {
            mapOf(
                "agents" to Arb.list(Arb.element(Team.entries.map { it.code }), 1..6).bind().mapIndexed { i, t -> mapOf("name" to "A$i", "team" to t) },
                "service" to Arb.element(serviceNames).bind(),
            )
        },
        holds = { f, _ ->
            hold { w ->
                val service = w.ensureService(f["service"] as String)
                w.saveAgents(service, f["agents"] as List<*>)
                val before = w.store.agentsOfService(service.id).associate { it.id to it.team }
                // Agents of any mix of teams: the service still saves, and each agent keeps its own team.
                allowed(w.hospital.updateService(w.admin, service.id) { it.copy(homeCare = true) }) &&
                    w.store.agentsOfService(service.id).associate { it.id to it.team } == before &&
                    before.values.map { it?.code.orEmpty() }.sorted() == (f["agents"] as List<*>).map { (it as Map<*, *>)["team"] as String }.sorted()
            }
        },
    ),
    "R-SERVICE-003" to Invariant(
        arb = arbitrary {
            mapOf(
                "comite_social_opinion" to arbRecord.orNull().bind(),
                "continuity_derogation" to Arb.boolean().orNull().bind(),
                "discontinuous_derogation" to Arb.boolean().orNull().bind(),
            )
        },
        holds = { f, _ ->
            hold { w ->
                val draft = w.draft(w.baseDraft(), f)
                val derogation = draft.continuityDerogation == true || draft.discontinuousDerogation == true
                allowed(w.hospital.createService(w.admin, draft)) == (!derogation || draft.comiteSocialOpinion != null)
            }
        },
    ),
    "R-SERVICE-004" to Invariant(
        arb = arbitrary {
            mapOf(
                "annualised" to Arb.boolean().orNull().bind(),
                "collective_agreement" to arbRecord.orNull().bind(),
                "daily_rest_11h_agreement" to Arb.boolean().orNull().bind(),
            )
        },
        holds = { f, _ ->
            hold { w ->
                val draft = w.draft(w.baseDraft(), f)
                val setting = draft.annualised == true || draft.dailyRest11hAgreement == true
                allowed(w.hospital.createService(w.admin, draft)) == (!setting || draft.collectiveAgreement != null)
            }
        },
    ),
    "R-SERVICE-005" to Invariant(
        arb = arbitrary {
            val names = Arb.subsequence(serviceNames).bind()
            val codes = Arb.shuffle(serviceCodes).bind().take(names.size)
            mapOf(
                "existing_services" to names.zip(codes).map { (n, c) -> mapOf("code" to c, "name" to n) },
                "new_service" to mapOf("code" to Arb.element(serviceCodes).bind(), "name" to Arb.element(serviceNames).bind()),
            )
        },
        holds = { f, _ ->
            hold { w ->
                @Suppress("UNCHECKED_CAST")
                val existing = f["existing_services"] as List<Map<String, Any?>>
                existing.forEach { w.done(w.hospital.createService(w.admin, w.draft(w.baseDraft(), it))) }
                @Suppress("UNCHECKED_CAST")
                val new = f["new_service"] as Map<String, Any?>
                val clash = existing.any { it["name"] == new["name"] || it["code"] == new["code"] }
                allowed(w.hospital.createService(w.admin, w.draft(w.baseDraft(), new))) == !clash
            }
        },
    ),
    "R-SERVICE-012" to Invariant(
        arb = arbitrary {
            val names = Arb.subsequence(serviceNames).bind()
            val codes = Arb.shuffle(serviceCodes).bind().take(names.size)
            val upperCode = Arb.boolean().bind()
            val upperName = Arb.boolean().bind()
            val code = Arb.element(serviceCodes).bind()
            val name = Arb.element(serviceNames).bind()
            mapOf(
                "existing_services" to names.zip(codes).map { (n, c) -> mapOf("code" to c, "name" to n) },
                "new_service" to mapOf(
                    "code" to if (upperCode) code else code.lowercase(),
                    "name" to if (upperName) name.uppercase() else name.replaceFirstChar { it.uppercase() },
                ),
            )
        },
        holds = { f, _ ->
            hold { w ->
                @Suppress("UNCHECKED_CAST")
                val existing = f["existing_services"] as List<Map<String, Any?>>
                existing.forEach { w.done(w.hospital.createService(w.admin, w.draft(w.baseDraft(), it))) }
                @Suppress("UNCHECKED_CAST")
                val new = f["new_service"] as Map<String, Any?>
                fun same(a: Any?, b: Any?) = (a as String).equals(b as String, ignoreCase = true)
                val clash = existing.any { same(it["name"], new["name"]) || same(it["code"], new["code"]) }
                allowed(w.hospital.createService(w.admin, w.draft(w.baseDraft(), new))) == !clash
            }
        },
    ),
    "R-SERVICE-006" to Invariant(
        arb = arbitrary {
            mapOf(
                "agents" to Arb.list(Arb.element("A", "B", "C", "D"), 0..4).bind().distinct(),
                "confirmed" to Arb.boolean().bind(),
                "rosters" to Arb.subsequence(listOf("2026-01", "2026-02", "2026-03", "2026-04")).bind(),
                "service" to Arb.element(serviceNames).bind(),
            )
        },
        holds = { f, _ ->
            hold { w ->
                val service = w.ensureService(f["service"] as String)
                w.saveAgents(service, (f["agents"] as List<*>?).orEmpty())
                w.recordRosters(service, (f["rosters"] as List<*>?).orEmpty())
                val agentIds = w.store.agentsOfService(service.id).map { it.id }.toSet()
                val rosterCount = w.store.rostersOfService(service.id).size
                w.hospital.deleteService(w.admin, service.id, f["confirmed"] as Boolean)
                val agents = w.store.agents().filter { it.id in agentIds }
                agents.size == agentIds.size &&
                    if (f["confirmed"] == true) w.store.service(service.id) == null && w.store.rostersOfService(service.id).isEmpty() && agents.all { it.serviceId == null }
                    else w.store.service(service.id) != null && w.store.rostersOfService(service.id).size == rosterCount && agents.all { it.serviceId == service.id }
            }
        },
    ),
    "R-SERVICE-007" to Invariant(
        arb = arbitrary {
            mapOf("new_night_period" to Arb.element(nightLabels).bind(), "roster_2026_03_night_period" to Arb.element(nightLabels).bind())
        },
        holds = { f, _ ->
            hold { w ->
                val before = NightPeriod.parse(f["roster_2026_03_night_period"] as String)!!
                val service = w.done(w.hospital.createService(w.admin, w.baseDraft().copy(nightPeriod = before)))
                val roster = w.hospital.recordComputedRoster(service.id, YearMonth.of(2026, 3))!!
                w.done(w.hospital.setNightPeriod(w.admin, service.id, f["new_night_period"] as String))
                w.store.rostersOfService(service.id).single { it.id == roster.id }.nightPeriod == before &&
                    w.hospital.nightPeriodForNextRoster(service.id)?.label == f["new_night_period"]
            }
        },
    ),
    "R-SERVICE-008" to Invariant(
        arb = arbitrary { mapOf("establishments" to 1L, "services" to Arb.subsequence(serviceNames).bind()) },
        holds = { f, _ ->
            hold { w ->
                strings(f["services"]).forEach { w.ensureService(it) }
                val created = w.done(w.hospital.createService(w.admin, w.baseDraft()))
                val establishment = w.done(w.hospital.hospitalConfiguration(w.admin)).establishmentId
                // One establishment: every service, read back through the use case, carries the same id as the configuration.
                val listed = w.done(w.hospital.listServices(w.admin))
                listed.map { it.establishmentId }.toSet() == setOf(establishment) &&
                    listed.size == strings(f["services"]).size + 1 &&
                    w.done(w.hospital.service(w.admin, created.id)).establishmentId == establishment
            }
        },
    ),
    "R-SERVICE-009" to Invariant(
        arb = arbitrary {
            mapOf(
                "service" to mapOf(
                    "cadres" to Arb.subsequence(cadreNames).bind(),
                    "code" to Arb.element("CARDIO", "", "  ").orNull().bind(),
                    "name" to Arb.element("Cardiologie", "", " ").orNull().bind(),
                    "night_period" to Arb.element(nightLabels).orNull().bind(),
                ),
            )
        },
        holds = { f, _ ->
            hold { w ->
                @Suppress("UNCHECKED_CAST")
                val given = f["service"] as Map<String, Any?>
                // Only the given fields: no fixture defaults for the mandatory ones.
                val draft = w.draft(ServiceDraft(), given)
                val complete = !draft.name.isNullOrBlank() && !draft.code.isNullOrBlank() &&
                    !draft.cadreIds.isNullOrEmpty() && draft.nightPeriod != null
                val outcome = w.hospital.createService(w.admin, draft)
                allowed(outcome) == complete && (outcome !is Outcome.Done || outcome.value.let {
                    !it.continuityDerogation && !it.discontinuousDerogation && !it.homeCare && !it.dailyRest11hAgreement &&
                        !it.annualised && !it.chambreDeVeille && !it.internatAllYear
                })
            }
        },
    ),
    "R-SERVICE-010" to Invariant(
        arb = arbitrary {
            mapOf(
                "agents" to Arb.list(Arb.element(WorkPattern.entries.map { it.code }), 1..6).bind().mapIndexed { i, p -> mapOf("name" to "A$i", "work_pattern" to p) },
                "service" to Arb.element(serviceNames).bind(),
            )
        },
        holds = { f, _ ->
            hold { w ->
                val service = w.ensureService(f["service"] as String)
                w.saveAgents(service, f["agents"] as List<*>)
                val before = w.store.agentsOfService(service.id).associate { it.id to it.workPattern }
                // Agents of any mix of work patterns: the service still saves, and each agent keeps its own.
                allowed(w.hospital.updateService(w.admin, service.id) { it.copy(homeCare = true) }) &&
                    w.store.agentsOfService(service.id).associate { it.id to it.workPattern } == before &&
                    before.values.map { it?.code.orEmpty() }.sorted() == (f["agents"] as List<*>).map { (it as Map<*, *>)["work_pattern"] as String }.sorted()
            }
        },
    ),
    "R-SERVICE-011" to Invariant(
        arb = arbitrary {
            mapOf(
                "establishment_category" to Arb.element(EstablishmentCategory.entries.map { it.code }).orNull().bind(),
                "art_l5_establishment" to Arb.boolean().bind(),
                "user_role" to Arb.element(roles).bind(),
            )
        },
        holds = { f, _ ->
            hold { w ->
                val actor = w.user(f["user_role"] as String)
                val category = (f["establishment_category"] as String?)?.let { EstablishmentCategory.fromCode(it)!! }
                val artL5 = f["art_l5_establishment"] as Boolean? ?: w.store.hospitalConfiguration().artL5Establishment
                val before = w.store.hospitalConfiguration()
                val outcome = w.hospital.saveHospitalConfiguration(actor, artL5, category)
                val after = w.store.hospitalConfiguration()
                allowed(outcome) == (actor.role == Role.ADMIN) &&
                    if (outcome is Outcome.Done) after.category == category && after.artL5Establishment == artL5
                    else after == before
            }
        },
    ),
    // --- F-002 -------------------------------------------------------------
    "R-ACCESS-002" to Invariant(
        arb = arbitrary {
            // A single service as in the examples, or (key user_services) a cadre of several.
            val several = Arb.boolean().bind()
            mapOf(
                "agent_service" to Arb.element(serviceNames).orNull().bind(),
                "user_role" to Arb.element(roles).bind(),
                if (several) "user_services" to subset(serviceNames).bind() else "user_service" to Arb.element(serviceNames).bind(),
            )
        },
        holds = { f, _ ->
            hold { w ->
                val from = f["agent_service"] as String?
                val agent = w.existingAgent("edited.agent@chu.fr", from)
                val mine = strings(f["user_services"]) + listOfNotNull(f["user_service"] as String?)
                val actor = w.user(f["user_role"] as String).also { w.assignTo(it, mine) }
                // A cadre manages only the agents of their own services; admins the whole hospital (R-ACCESS-001); agents nobody.
                val expected = when (actor.role) {
                    Role.ADMIN -> true
                    Role.CADRE_DE_SANTE -> from != null && from in mine
                    Role.AGENT -> false
                }
                val outcome = w.agentManagement.updateAgent(actor, agent.id) { it.copy(team = Team.NUIT) }
                allowed(outcome) == expected && (w.store.agent(agent.id)!!.team == Team.NUIT) == expected
            }
        },
    ),
    "R-ACCESS-007" to Invariant(
        arb = arbitrary {
            mapOf(
                "service" to Arb.element(serviceNames).bind(),
                "user_role" to Arb.element(roles).bind(),
                "user_services" to subset(serviceNames).bind(),
            )
        },
        holds = { f, _ ->
            hold { w ->
                val actor = w.user(f["user_role"] as String).also { w.assignTo(it, strings(f["user_services"])) }
                val service = w.ensureService(f["service"] as String)
                val expected = when (actor.role) {
                    Role.ADMIN -> true
                    Role.CADRE_DE_SANTE -> f["service"] in strings(f["user_services"])
                    Role.AGENT -> false
                }
                val outcome = w.agentManagement.createAgent(actor, service.id, w.newAgentDraft(emptyMap()))
                allowed(outcome) == expected && w.store.agentsOfService(service.id).isNotEmpty() == expected
            }
        },
    ),
    "R-AGENT-001" to Invariant(
        arb = arbitrary { mapOf("agent" to arbAgent(withDispositions = true).bind()) },
        holds = { f, _ ->
            hold { w ->
                @Suppress("UNCHECKED_CAST")
                val given = f["agent"] as Map<String, Any?>
                val outcome = w.agentManagement.createAgent(w.admin, w.ensureService("cardiologie").id, w.agentDraft(AgentDraft(), given))
                // Every given fact is recorded on the saved agent, under the same field, and so is its service.
                outcome is Outcome.Done && w.store.agent(outcome.value.agent.id)!!.let { agent ->
                    w.serviceName(agent.serviceId) == "cardiologie" &&
                        w.facts(agent).let { saved -> given.all { (k, v) -> saved.containsKey(k) && saved[k] == v } }
                }
            }
        },
    ),
    "R-AGENT-002" to Invariant(
        arb = arbitrary {
            val identity = Arb.element("Marie", "", "  ").orNull()
            val agent = linkedMapOf<String, Any?>(
                "first_name" to identity.bind(),
                "last_name" to Arb.element("Durand", "", " ").orNull().bind(),
                "email" to Arb.element("marie.durand@chu.fr", "", " ").orNull().bind(),
            )
            // The corps is absent, given empty or given a value, valid or not.
            if (Arb.boolean().bind()) agent["corps"] = Arb.element(corpsValues + listOf("socio_educatifs", "", " ", null)).bind()
            // Each other disposition is absent, given empty (null) or given a value.
            val dispositions = listOf<Pair<String, List<Any?>>>(
                "full_time" to listOf(true, false),
                "team" to Team.entries.map { it.code },
                "work_pattern" to WorkPattern.entries.map { it.code },
                "agent_status" to AgentStatus.entries.map { it.code },
                "time_counted_in_days" to listOf(true, false),
            )
            for ((key, values) in dispositions) {
                if (Arb.boolean().bind()) agent[key] = Arb.element(values + listOf(null)).bind()
            }
            mapOf("agent" to agent)
        },
        holds = { f, _ ->
            hold { w ->
                @Suppress("UNCHECKED_CAST")
                val given = f["agent"] as Map<String, Any?>
                fun blank(k: String) = (given[k] as String?).isNullOrBlank()
                val missing = listOf("first_name", "last_name", "email", "corps").filter(::blank).map { "missing_$it" }
                val outcome = w.agentManagement.createAgent(w.admin, w.ensureService("cardiologie").id, w.agentDraft(AgentDraft(), given))
                if (missing.isNotEmpty()) {
                    outcome is Outcome.Rejected && outcome.reason in missing
                } else if (given["corps"] !in corpsValues) {
                    outcome is Outcome.Rejected && outcome.reason == "invalid_corps"
                } else {
                    // Full time when left empty; any other disposition left empty (absent, null or blank) is unset.
                    fun empty(v: Any?) = v == null || (v is String && v.isBlank())
                    outcome is Outcome.Done && w.facts(w.store.agent(outcome.value.agent.id)!!).let { saved ->
                        saved["full_time"] == (given["full_time"] ?: true) &&
                            saved["corps"] == given["corps"] &&
                            listOf("team", "work_pattern", "agent_status", "time_counted_in_days").all { k ->
                                if (empty(given[k])) saved[k] == null else saved[k] == given[k]
                            }
                    }
                }
            }
        },
    ),
    "R-AGENT-003" to Invariant(
        arb = arbitrary {
            mapOf(
                "existing_agents" to Arb.subsequence(emails).bind().map { mapOf("email" to it) },
                "new_agent" to mapOf("email" to Arb.element(emails).bind(), "first_name" to "Marie", "last_name" to "Durand", "corps" to Arb.element(corpsValues).bind()),
            )
        },
        holds = { f, _ -> uniqueEmail(f) },
    ),
    "R-AGENT-004" to Invariant(
        arb = arbitrary {
            mapOf(
                "agent" to Arb.element(emails).bind(),
                "agent_service" to Arb.element(serviceNames).orNull().bind(),
                "targets" to Arb.list(Arb.element(serviceNames), 1..4).bind(),
            )
        },
        holds = { f, _ ->
            hold { w ->
                val agent = w.existingAgent(f["agent"] as String, f["agent_service"] as String?)
                // The admin adds the agent to service after service: each time it ends up in that one service only.
                // The rule's example (no targets) adds the agent to cardiologie.
                val targets = strings(f["targets"]).ifEmpty { listOf("cardiologie") }
                targets.all { target ->
                    val service = w.ensureService(target)
                    allowed(w.agentManagement.addExistingAgent(w.admin, service.id, agent.email)) &&
                        w.store.agent(agent.id)!!.serviceId == service.id
                }
            }
        },
    ),
    "R-AGENT-005" to Invariant(
        arb = arbitrary {
            val email = Arb.element(emails).bind()
            if (Arb.boolean().bind()) mapOf("agent" to mapOf("email" to email, "first_name" to "Marie", "last_name" to "Durand", "corps" to Arb.element(corpsValues).bind()), "agent_exists" to false)
            else mapOf("agent" to email, "agent_exists" to true, "agent_service" to null)
        },
        holds = { f, _ ->
            hold { w ->
                val service = w.ensureService("cardiologie")
                if (f["agent_exists"] == true) {
                    val agent = w.existingAgent(f["agent"] as String, null)
                    val before = w.store.agents().size
                    val outcome = w.agentManagement.addExistingAgent(w.admin, service.id, agent.email)
                    outcome is Outcome.Done && !outcome.value.created && outcome.value.agent.id == agent.id &&
                        w.store.agent(agent.id)!!.serviceId == service.id && w.store.agents().size == before
                } else {
                    @Suppress("UNCHECKED_CAST")
                    val outcome = w.agentManagement.createAgent(w.admin, service.id, w.agentDraft(AgentDraft(), f["agent"] as Map<String, Any?>))
                    outcome is Outcome.Done && outcome.value.created && w.store.agent(outcome.value.agent.id)!!.serviceId == service.id
                }
            }
        },
    ),
    "R-AGENT-006" to Invariant(
        arb = arbitrary { mapOf("agent" to arbAgent(withDispositions = false).bind()) },
        holds = { f, _ ->
            hold { w ->
                @Suppress("UNCHECKED_CAST")
                val given = f["agent"] as Map<String, Any?>
                val outcome = w.agentManagement.createAgent(w.admin, w.ensureService("cardiologie").id, w.agentDraft(AgentDraft(), given))
                outcome is Outcome.Done && w.store.user(outcome.value.agent.id).let { u ->
                    u != null && u.role == Role.AGENT && u.email == given["email"]
                }
            }
        },
    ),
    "R-AGENT-007" to Invariant(
        arb = arbitrary {
            val email = Arb.element(emails).bind()
            mapOf(
                // Both the existing and the new emails come in any letter case.
                "existing_agents" to Arb.subsequence(emails).bind().map { e ->
                    mapOf("email" to randomCase(e, Arb.list(Arb.boolean(), e.length..e.length).bind()))
                },
                "new_agent" to mapOf(
                    "email" to randomCase(email, Arb.list(Arb.boolean(), email.length..email.length).bind()),
                    "first_name" to "Marie",
                    "last_name" to "Durand",
                    "corps" to Arb.element(corpsValues).bind(),
                ),
            )
        },
        holds = { f, _ -> uniqueEmail(f) },
    ),
    "R-AGENT-008" to Invariant(
        arb = arbitrary {
            mapOf(
                "agent" to Arb.element(emails).bind(),
                "computed_rosters" to Arb.subsequence(listOf("2026-01", "2026-02", "2026-03", "2026-04")).bind(),
                "service" to Arb.element(serviceNames).bind(),
                // How the agent comes into the service: an existing agent without a service,
                // a new agent, or an admin transfer from another service.
                "via" to Arb.element("unassigned", "new", "transfer").bind(),
            )
        },
        holds = { f, _ ->
            hold { w ->
                val service = w.ensureService(f["service"] as String)
                val email = f["agent"] as String
                val via = f["via"] as String? ?: "unassigned"
                val other = if (via == "transfer") serviceNames.first { it != service.name } else null
                val existing = if (via == "new") null else w.existingAgent(email, other)
                w.recordRosters(service, strings(f["computed_rosters"]))
                val before = w.store.rostersOfService(service.id).associate { it.id to it.agentIds }
                val agent = existing?.also { w.done(w.agentManagement.addExistingAgent(w.admin, service.id, it.email)) }
                    ?: w.done(w.agentManagement.createAgent(w.admin, service.id, w.newAgentDraft(emptyMap(), email))).agent
                val next = w.hospital.recordComputedRoster(service.id, YearMonth.of(2027, 1))!!
                // Rosters computed before are unchanged; the next one computed includes the agent.
                w.store.rostersOfService(service.id).filter { it.id in before }.all { it.agentIds == before[it.id] } &&
                    agent.id in next.agentIds
            }
        },
    ),
    "R-AGENT-009" to Invariant(
        arb = arbitrary {
            mapOf(
                "agent_service" to Arb.element(serviceNames).orNull().bind(),
                "user_role" to Arb.element(roles).bind(),
                "user_services" to subset(serviceNames).bind(),
                "target" to Arb.element(serviceNames).bind(),
            ).let { if (it["user_role"] == "agent") it + ("user_services" to emptyList<String>()) else it }
        },
        holds = { f, _ ->
            hold { w ->
                val from = f["agent_service"] as String?
                // The rule's examples (no target) add the agent to cardiologie.
                val target = f["target"] as String? ?: "cardiologie"
                val actor = w.user(f["user_role"] as String).also { w.assignTo(it, strings(f["user_services"])) }
                val agent = w.existingAgent("moved.agent@chu.fr", from)
                val service = w.ensureService(target)
                val outcome = w.agentManagement.addExistingAgent(actor, service.id, agent.email)
                val mayAdd = actor.role == Role.ADMIN || target in strings(f["user_services"])
                val expected = mayAdd && (from == null || from == target || actor.role == Role.ADMIN)
                allowed(outcome) == expected &&
                    w.serviceName(w.store.agent(agent.id)!!.serviceId) == (if (expected) target else from)
            }
        },
    ),
    "R-AGENT-012" to Invariant(
        arb = arbitrary {
            mapOf(
                "agents" to emails.associateWith { Arb.element(serviceNames).orNull().bind() },
                "user_role" to Arb.element(roles).bind(),
                "user_services" to subset(serviceNames).bind(),
                "target" to Arb.element(serviceNames).bind(),
            ).let { if (it["user_role"] == "agent") it + ("user_services" to emptyList<String>()) else it }
        },
        holds = { f, _ ->
            hold { w ->
                // The rule's examples (no target) look for an agent to add to cardiologie.
                val target = f["target"] as String? ?: "cardiologie"
                val agents = (f["agents"] as Map<*, *>?).orEmpty()
                agents.forEach { (email, service) -> w.existingAgent(email as String, service as String?) }
                val actor = w.user(f["user_role"] as String).also { w.assignTo(it, strings(f["user_services"])) }
                val outcome = w.agentManagement.agentSuggestions(actor, w.ensureService(target).id)
                val mayAdd = actor.role == Role.ADMIN || target in strings(f["user_services"])
                // Exactly the agents the user could add: no service, or (admin) another service.
                val addable = agents.filter { (_, service) -> service == null || (actor.role == Role.ADMIN && service != target) }.keys
                if (!mayAdd) !allowed(outcome)
                else allowed(outcome) && (outcome as Outcome.Done).value.map { it.email }.toSet() == addable &&
                    outcome.value.size == addable.size
            }
        },
    ),
    "R-AGENT-011" to Invariant(
        arb = arbitrary {
            mapOf(
                "agent" to mapOf(
                    "email" to Arb.element(emails).bind(),
                    "first_name" to "Marie",
                    "last_name" to "Durand",
                    "corps" to Arb.element(corpsValues + listOf("socio_educatifs", "medecins", "Infirmiers", "infirmiers,aides_soignants")).bind(),
                ),
            )
        },
        holds = { f, _ ->
            hold { w ->
                @Suppress("UNCHECKED_CAST")
                val given = f["agent"] as Map<String, Any?>
                val outcome = w.agentManagement.createAgent(w.admin, w.ensureService("cardiologie").id, w.agentDraft(AgentDraft(), given))
                // Accepted, and recorded as given, exactly when the corps is one of the list; otherwise refused as invalid.
                if (given["corps"] in corpsValues) {
                    outcome is Outcome.Done && w.store.agent(outcome.value.agent.id)!!.corps == given["corps"]
                } else {
                    outcome is Outcome.Rejected && outcome.reason == "invalid_corps"
                }
            }
        },
    ),
    "R-AGENT-010" to Invariant(
        arb = arbitrary {
            mapOf("agent" to Arb.element(emails).bind(), "agent_service" to Arb.element(serviceNames).bind(), "user_role" to Arb.element("admin", "cadre_de_sante").bind())
        },
        holds = { f, _ ->
            hold { w ->
                val name = f["agent_service"] as String
                val actor = (f["user_role"] as String?)?.let { w.user(it).also { u -> w.assignTo(u, listOf(name)) } } ?: w.admin
                val agent = w.existingAgent(f["agent"] as String, name)
                val outcome = w.agentManagement.addExistingAgent(actor, w.ensureService(name).id, agent.email)
                outcome is Outcome.Done && !outcome.value.changed && w.store.agent(agent.id) == agent
            }
        },
    ),
    // --- F-003 -------------------------------------------------------------
    "R-ACCESS-008" to Invariant(
        arb = arbitrary {
            mapOf(
                "service" to Arb.element(serviceCodes).bind(),
                "user" to mapOf("role" to Arb.element(roles).bind(), "services" to subset(serviceCodes).bind()),
            )
        },
        holds = { f, _ ->
            hold { w ->
                val service = w.shiftService(f["service"] as String)
                val shift = w.done(w.shifts.saveShiftTypes(w.admin, service.id, shiftDrafts(listOf("J"), null))).single()
                val u = f["user"] as Map<*, *>
                val actor = w.user(u["role"] as String).also { w.assignTo(it, strings(u["services"])) }
                val expected = when (actor.role) {
                    Role.ADMIN -> true
                    Role.CADRE_DE_SANTE -> f["service"] in strings(u["services"])
                    Role.AGENT -> false
                }
                // Every way of configuring shifts and staffing is allowed exactly to admins and the service's cadres,
                // while the service's details stay admin-only (R-ACCESS-003).
                allowed(w.shifts.setStaffing(actor, service.id, shift.id, staffingDraft(mapOf("infirmiers" to 5L)))) == expected &&
                    allowed(w.shifts.updateShiftType(actor, service.id, shift.id) { it.copy(name = "Renamed") }) == expected &&
                    allowed(w.shifts.addShiftType(actor, service.id, ShiftTypeDraft(name = "Soir", code = "S", periods = listOf(ShiftTimes(14 * 60, 20 * 60))))) == expected &&
                    allowed(w.shifts.shiftTypes(actor, service.id)) == expected &&
                    allowed(w.shifts.deleteShiftType(actor, service.id, shift.id)) == expected &&
                    allowed(w.hospital.updateService(actor, service.id) { it.copy(homeCare = true) }) == (actor.role == Role.ADMIN)
            }
        },
    ),
    "R-SHIFT-001" to Invariant(
        arb = arbitrary {
            val codes = Arb.shuffle(serviceCodes).bind().take(Arb.int(1..4).bind())
            mapOf("services" to codes.map { mapOf("code" to it, "shift_types" to Arb.subsequence(shiftCodes).bind()) })
        },
        holds = { f, _ ->
            hold { w ->
                val services = (f["services"] as List<*>).map { it as Map<*, *> }
                val saved = services.map { s ->
                    val service = w.shiftService(s["code"] as String)
                    allowed(w.shifts.saveShiftTypes(w.admin, service.id, shiftDrafts(s["shift_types"] as List<*>, null)))
                }
                // Each service keeps its own shift types, whatever the others have.
                saved.all { it } && services.all { s ->
                    w.done(w.shifts.shiftTypes(w.admin, w.serviceByName(s["code"] as String)!!.id)).map { it.code } == strings(s["shift_types"])
                }
            }
        },
    ),
    "R-SHIFT-002" to Invariant(
        arb = arbitrary {
            val codes = Arb.subsequence(shiftCodes).bind()
            mapOf(
                "service" to mapOf("shift_types" to codes),
                "staffing" to codes.associateWith { corpsValues.associateWith { Arb.int(0..9).bind().toLong() } },
            )
        },
        holds = { f, _ ->
            hold { w ->
                val service = w.shiftService("Fixture service")
                val staffing = f["staffing"] as Map<*, *>
                val outcome = w.shifts.saveShiftTypes(w.admin, service.id, shiftDrafts(strings((f["service"] as Map<*, *>)["shift_types"]), staffing))
                // One number per shift type and corps, kept as given.
                outcome is Outcome.Done && w.done(w.shifts.shiftTypes(w.admin, service.id)).all { t ->
                    val given = (staffing[t.code] as Map<*, *>).mapValues { (it.value as Number).toInt() }
                    DayKind.entries.all { day -> t.staffing.on(day) == given }
                }
            }
        },
    ),
    "R-SHIFT-003" to Invariant(
        arb = arbitrary { mapOf("shift_type" to arbShift(Arb.element(shiftCodes).bind(), 1..8).bind() + ("name" to Arb.element(shiftNames).bind()) + ("color" to Arb.element(colors).bind())) },
        holds = { f, _ ->
            hold { w ->
                val given = f["shift_type"] as Map<*, *>
                val service = w.shiftService("Fixture service")
                val outcome = w.shifts.addShiftType(w.admin, service.id, exactShiftDraft(given))
                outcome is Outcome.Done && w.done(w.shifts.shiftTypes(w.admin, service.id)).single().details().let { saved ->
                    listOf("name", "code", "color", "start_time", "end_time").all { saved[it] == given[it] }
                }
            }
        },
    ),
    "R-SHIFT-004" to Invariant(
        arb = arbitrary {
            if (Arb.boolean().bind()) {
                val shift = mapOf("code" to Arb.element(shiftCodes).bind(), "name" to Arb.element(shiftNames).bind())
                mapOf("services" to Arb.shuffle(serviceCodes).bind().take(Arb.int(2..3).bind()).map { mapOf("code" to it, "shift_types" to listOf(shift)) })
            } else {
                val existing = Arb.subsequence(shiftCodes.zip(shiftNames)).bind().map { (c, n) -> mapOf("code" to c, "name" to n) }
                mapOf(
                    "existing_shift_types" to existing,
                    "new_shift_type" to mapOf("code" to Arb.element(shiftCodes).bind(), "name" to Arb.element(shiftNames).bind()),
                    "service" to Arb.element(serviceCodes).bind(),
                )
            }
        },
        holds = { f, _ ->
            hold { w ->
                if (f.containsKey("services")) {
                    // The same name and code in different services: allowed.
                    (f["services"] as List<*>).map { it as Map<*, *> }.all { s ->
                        allowed(w.shifts.saveShiftTypes(w.admin, w.shiftService(s["code"] as String).id, shiftDrafts(s["shift_types"] as List<*>, null)))
                    }
                } else {
                    val service = w.shiftService(f["service"] as String)
                    val existing = (f["existing_shift_types"] as List<*>).map { it as Map<*, *> }
                    val new = f["new_shift_type"] as Map<*, *>
                    val drafts = shiftDrafts(existing + listOf(new), null)
                    w.done(w.shifts.saveShiftTypes(w.admin, service.id, drafts.dropLast(1)))
                    val clash = existing.any { it["name"] == new["name"] || it["code"] == new["code"] }
                    allowed(w.shifts.addShiftType(w.admin, service.id, drafts.last())) == !clash
                }
            }
        },
    ),
    "R-SHIFT-005" to Invariant(
        arb = arbitrary {
            val codes = Arb.shuffle(shiftCodes).bind().take(Arb.int(2..3).bind())
            mapOf("service" to mapOf("shift_types" to codes.map { arbShift(it, 1..8).bind() }))
        },
        holds = { f, _ ->
            hold { w ->
                val shifts = ((f["service"] as Map<*, *>)["shift_types"] as List<*>).map { it as Map<*, *> }
                // Oracle: the minutes of the day each shift covers, walking the clock across midnight.
                fun covered(m: Map<*, *>): Set<Int> {
                    val start = minutes(m["start_time"])
                    val end = minutes(m["end_time"])
                    val length = if (end <= start) end + 1440 - start else end - start
                    return (0 until length).map { (start + it) % 1440 }.toSet()
                }
                val overlapping = shifts.indices.any { i -> (i + 1 until shifts.size).any { j -> covered(shifts[i]).intersect(covered(shifts[j])).isNotEmpty() } }
                val outcome = w.shifts.saveShiftTypes(w.admin, w.shiftService("Fixture service").id, shiftDrafts(shifts, null))
                allowed(outcome) == !overlapping && (!overlapping || reason(outcome) == "overlapping_shifts")
            }
        },
    ),
    "R-SHIFT-006" to Invariant(
        arb = arbitrary {
            val periods = Arb.int(1..3).bind()
            mapOf("shift_type" to mapOf(
                "code" to Arb.element(shiftCodes).bind(),
                "periods" to (0 until periods).map { i ->
                    val start = i * 8 * 60 + Arb.element(0, 60, 120).bind()
                    mapOf("start_time" to ShiftTimes.clock(start), "end_time" to ShiftTimes.clock(start + Arb.int(3..5).bind() * 60))
                },
            ))
        },
        holds = { f, _ ->
            hold { w ->
                val given = f["shift_type"] as Map<*, *>
                val split = (given["periods"] as List<*>).size > 1
                val outcome = w.shifts.addShiftType(w.admin, w.shiftService("Fixture service").id, shiftDraft(given, Slots(emptyList())))
                if (split) reason(outcome) == "split_shift" else allowed(outcome)
            }
        },
    ),
    "R-SHIFT-007" to Invariant(
        arb = arbKindFacts(),
        holds = { f, _ -> kindHolds(f) },
    ),
    "R-SHIFT-008" to Invariant(
        arb = arbitrary {
            mapOf(
                "service" to mapOf("continuity_derogation" to Arb.boolean().bind(), "night_period" to Arb.element(nightLabels).bind()),
                "shift_type" to arbShift(Arb.element(shiftCodes).bind(), 1..14).bind(),
            )
        },
        holds = { f, _ ->
            hold { w ->
                val service = f["service"] as Map<*, *>
                val given = f["shift_type"] as Map<*, *>
                val period = NightPeriod.parse(service["night_period"] as String)!!
                val shift = "${given["start_time"]}-${given["end_time"]}"
                val length = ShiftTimes.parse(shift)!!.let { if (it.endMinute <= it.startMinute) it.endMinute + 1440 - it.startMinute else it.endMinute - it.startMinute }
                val night = 2 * nightMinutes(shift, period) > length
                // Oracle: 12 h with the continuity derogation, otherwise 10 h at night and 9 h by day.
                val limit = if (service["continuity_derogation"] == true) 12 * 60 else if (night) 10 * 60 else 9 * 60
                val outcome = w.shifts.addShiftType(w.admin, w.shiftService("Fixture service", @Suppress("UNCHECKED_CAST") (service as Map<String, Any?>)).id, shiftDraft(given, Slots(emptyList())))
                allowed(outcome) == (length <= limit) && (length <= limit || reason(outcome) == "exceeds_daily_limit")
            }
        },
    ),
    "R-SHIFT-009" to Invariant(
        arb = arbitrary { mapOf("service" to mapOf("code" to Arb.element(serviceCodes).bind(), "shift_types" to emptyList<String>())) },
        holds = { f, _ ->
            hold { w ->
                val service = w.shiftService((f["service"] as Map<*, *>)["code"] as String)
                // No shift type at all, and back to none after having some: both allowed.
                val none = w.shifts.saveShiftTypes(w.admin, service.id, emptyList())
                val some = w.done(w.shifts.saveShiftTypes(w.admin, service.id, shiftDrafts(listOf("J", "N"), null)))
                some.forEach { w.done(w.shifts.deleteShiftType(w.admin, service.id, it.id)) }
                allowed(none) && w.done(w.shifts.shiftTypes(w.admin, service.id)).isEmpty()
            }
        },
    ),
    "R-SHIFT-010" to Invariant(
        arb = arbitrary { mapOf("agent" to mapOf("team" to "nuit"), "shift_type" to mapOf("code" to Arb.element(shiftCodes).bind(), "kind" to Arb.element("day", "night").bind())) },
        holds = { f, _ ->
            hold { w ->
                val shift = f["shift_type"] as Map<*, *>
                agentMayWork(w, f["agent"] as Map<*, *>, shift) == (shift["kind"] == "night")
            }
        },
    ),
    "R-SHIFT-011" to Invariant(
        arb = arbitrary {
            mapOf("staffing" to Arb.subsequence(shiftCodes).bind().associateWith {
                Arb.subsequence(corpsValues).bind().associateWith { Arb.int(-3..9).bind().toLong() }
            })
        },
        holds = { f, _ ->
            hold { w ->
                val staffing = f["staffing"] as Map<*, *>
                val negative = staffing.values.any { (it as Map<*, *>).values.any { n -> (n as Number).toLong() < 0 } }
                val service = w.shiftService("Fixture service")
                val outcome = w.shifts.saveShiftTypes(w.admin, service.id, shiftDrafts(emptyList<Any>(), staffing))
                if (negative) {
                    reason(outcome) == "negative_staffing"
                } else {
                    // Every corps has a number on every shift: the given one, or 0.
                    outcome is Outcome.Done && outcome.value.all { t ->
                        val given = staffing[t.code] as Map<*, *>
                        DayKind.entries.all { day -> t.staffing.on(day) == corpsValues.associateWith { c -> (given[c] as Number?)?.toInt() ?: 0 } }
                    }
                }
            }
        },
    ),
    "R-SHIFT-012" to Invariant(
        arb = arbitrary {
            mapOf("staffing" to Arb.subsequence(shiftCodes).bind().associateWith {
                mapOf(
                    "weekday" to corpsValues.associateWith { Arb.int(0..9).bind().toLong() },
                    "weekend" to corpsValues.associateWith { Arb.int(0..9).bind().toLong() },
                )
            })
        },
        holds = { f, _ ->
            hold { w ->
                val staffing = f["staffing"] as Map<*, *>
                val service = w.shiftService("Fixture service")
                w.done(w.shifts.saveShiftTypes(w.admin, service.id, shiftDrafts(emptyList<Any>(), staffing)))
                fun given(code: String, day: String) = ((staffing[code] as Map<*, *>)[day] as Map<*, *>).mapValues { (it.value as Number).toInt() }
                // A Monday to a Sunday: weekdays get the weekday numbers, Saturday and Sunday the weekend ones.
                (0L..6L).map { LocalDate.of(2027, 3, 1).plusDays(it) }.all { date ->
                    val day = if (date.dayOfWeek.value >= 6) "weekend" else "weekday"
                    w.shifts.staffingOn(service.id, date) == staffing.keys.associate { it as String to given(it, day) }
                }
            }
        },
    ),
    "R-SHIFT-013" to Invariant(
        arb = arbitrary {
            val shifts = Arb.subsequence(shiftCodes).bind().ifEmpty { listOf("J") }
            mapOf(
                "computed_roster" to mapOf("month" to Arb.element("2026-11", "2027-01", "2027-06").bind(), "shifts" to shifts),
                "service" to Arb.element(serviceCodes).bind(),
                "change" to Arb.element("delete", "staffing", "times").bind(),
                "changed_shift" to Arb.element(shifts).bind(),
            )
        },
        holds = { f, _ ->
            hold { w ->
                val service = w.shiftService(f["service"] as String)
                val cadre = w.cadre("Cadre of ${service.name}")
                w.done(w.hospital.assignCadre(w.admin, service.id, cadre.id))
                val computed = f["computed_roster"] as Map<*, *>
                val saved = w.done(w.shifts.saveShiftTypes(w.admin, service.id, shiftDrafts(computed["shifts"] as List<*>, null)))
                val month = YearMonth.parse(computed["month"] as String)
                val first = w.hospital.recordComputedRoster(service.id, month)!!
                // The example deletes N12; generated facts delete or change any shift type.
                val target = saved.single { it.code == (f["changed_shift"] as String? ?: "N12") }
                when (f["change"] as String? ?: "delete") {
                    "delete" -> w.done(w.shifts.deleteShiftType(cadre, service.id, target.id))
                    "staffing" -> w.done(w.shifts.setStaffing(cadre, service.id, target.id, staffingDraft(mapOf("infirmiers" to 7L))))
                    else -> w.done(w.shifts.updateShiftType(cadre, service.id, target.id) { it.copy(periods = listOf(ShiftTimes(20 * 60, 21 * 60 + 30))) })
                }
                val current = w.done(w.shifts.shiftTypes(w.admin, service.id))
                val next = w.hospital.recordComputedRoster(service.id, month.plusMonths(1))!!
                val rosters = w.store.rostersOfService(service.id)
                rosters.single { it.id == first.id }.shiftTypes == saved && rosters.single { it.id == next.id }.shiftTypes == current
            }
        },
    ),
    "R-SHIFT-014" to Invariant(
        arb = arbitrary {
            if (Arb.boolean().bind()) {
                val full = arbShift(Arb.element(shiftCodes).bind(), 1..8).bind() + ("name" to Arb.element(shiftNames).bind()) + ("color" to Arb.element(colors).bind())
                val keys = Arb.subsequence(listOf("name", "code", "color", "start_time", "end_time")).bind()
                mapOf("shift_type" to full.filterKeys { it in keys })
            } else {
                val used = Arb.subsequence(colors).bind()
                mapOf(
                    "new_shift_type" to arbShift("NEW", 1..2).bind().plus("name" to "New shift"),
                    "service" to mapOf("shift_types" to used.mapIndexed { i, c -> mapOf("code" to "S$i", "color" to c) }),
                )
            }
        },
        holds = { f, _ ->
            hold { w ->
                val service = w.shiftService("Fixture service")
                if (f.containsKey("shift_type")) {
                    val given = f["shift_type"] as Map<*, *>
                    val complete = listOf("name", "code", "start_time", "end_time").all { (given[it] as String?)?.isNotBlank() == true }
                    val outcome = w.shifts.addShiftType(w.admin, service.id, exactShiftDraft(given))
                    // The given colour is kept; with none, a colour is picked anyway.
                    allowed(outcome) == complete && (outcome !is Outcome.Done || outcome.value.color.isNotBlank() && (given["color"] == null || outcome.value.color == given["color"]))
                } else {
                    val existing = ((f["service"] as Map<*, *>)["shift_types"] as List<*>).map { it as Map<*, *> }
                    val new = f["new_shift_type"] as Map<*, *>
                    val drafts = shiftDrafts(existing + listOf(new), null)
                    w.done(w.shifts.saveShiftTypes(w.admin, service.id, drafts.dropLast(1)))
                    val outcome = w.shifts.addShiftType(w.admin, service.id, drafts.last())
                    // A colour is picked, and no other shift type of the service has it.
                    outcome is Outcome.Done && outcome.value.color.isNotBlank() &&
                        existing.none { (it["color"] as String).equals(outcome.value.color, ignoreCase = true) }
                }
            }
        },
    ),
    "R-SHIFT-015" to Invariant(
        arb = arbitrary {
            val existing = Arb.subsequence(shiftCodes.zip(shiftNames)).bind().map { (c, n) -> mapOf("code" to c, "name" to n) }
            val code = Arb.element(shiftCodes).bind()
            val name = Arb.element(shiftNames).bind()
            mapOf(
                "existing_shift_types" to existing,
                "new_shift_type" to mapOf(
                    "code" to randomCase(code.lowercase(), Arb.list(Arb.boolean(), code.length..code.length).bind()),
                    "name" to randomCase(name.lowercase(), Arb.list(Arb.boolean(), name.length..name.length).bind()),
                ),
                "service" to Arb.element(serviceCodes).bind(),
            )
        },
        holds = { f, _ ->
            hold { w ->
                val service = w.shiftService(f["service"] as String)
                val existing = (f["existing_shift_types"] as List<*>).map { it as Map<*, *> }
                val new = f["new_shift_type"] as Map<*, *>
                val drafts = shiftDrafts(existing + listOf(new), null)
                w.done(w.shifts.saveShiftTypes(w.admin, service.id, drafts.dropLast(1)))
                fun same(a: Any?, b: Any?) = (a as String).equals(b as String, ignoreCase = true)
                val clash = existing.any { same(it["name"], new["name"]) || same(it["code"], new["code"]) }
                allowed(w.shifts.addShiftType(w.admin, service.id, drafts.last())) == !clash
            }
        },
    ),
    "R-SHIFT-016" to Invariant(
        arb = arbKindFacts(),
        holds = { f, _ -> kindHolds(f) },
    ),
    "R-SHIFT-017" to Invariant(
        arb = arbitrary { mapOf("agent" to mapOf("team" to "jour"), "shift_type" to mapOf("code" to Arb.element(shiftCodes).bind(), "kind" to Arb.element("day", "night").bind())) },
        holds = { f, _ -> hold { w -> agentMayWork(w, f["agent"] as Map<*, *>, f["shift_type"] as Map<*, *>) } },
    ),
    "R-SHIFT-018" to Invariant(
        arb = arbitrary {
            val date = LocalDate.of(2027, 1, 1).plusDays(Arb.int(0..364).bind().toLong())
            mapOf(
                "date" to date.toString(),
                "staffing" to Arb.subsequence(shiftCodes).bind().associateWith {
                    mapOf(
                        "weekday" to Arb.subsequence(corpsValues).bind().associateWith { Arb.int(0..9).bind().toLong() },
                        "weekend" to Arb.subsequence(corpsValues).bind().associateWith { Arb.int(0..9).bind().toLong() },
                    )
                },
                "weekday" to date.dayOfWeek.name.lowercase(),
            )
        },
        holds = { f, _ ->
            hold { w ->
                val staffing = f["staffing"] as Map<*, *>
                val date = LocalDate.parse(f["date"] as String)
                val service = w.shiftService("Fixture service")
                w.done(w.shifts.saveShiftTypes(w.admin, service.id, shiftDrafts(emptyList<Any>(), staffing)))
                // Any date, public holidays included, takes the weekday or weekend numbers of its day of the week.
                val day = if (date.dayOfWeek.value >= 6) "weekend" else "weekday"
                w.shifts.staffingOn(service.id, date) == staffing.entries.associate { (code, byDay) ->
                    code as String to corpsValues.associateWith { c -> (((byDay as Map<*, *>)[day] as Map<*, *>)[c] as Number?)?.toInt() ?: 0 }
                }
            }
        },
    ),
)

// --- F-004: the service's work cycle -------------------------------------------------
//
// Conventions of the F-004 steps (fixture values, never expected ones):
// - A cycle example runs on a service created by the admin, named by the example's
//   service code or "Fixture service", with the continuity derogation (12 h shifts)
//   and, when the context or the example says so, the 11 h daily rest agreement or
//   annualisation (with the collective agreement on record).
// - Shift types given as {code: "HH:MM-HH:MM"} keep their times; a bare code takes
//   the times every F-004 example gives it (J12 07:00-19:00, N12 19:00-07:00), any
//   other code a free 2-hour slot.
// - A line written as {"W1 Mon": code, ...} is rest on every day it does not name.
// - An example that gives no staffing describes a cycle's lines alone: "the cycle is
//   checked" then reports the full check of those lines (every working-time and rest
//   rule), not the coverage check, which needs a staffing requirement (R-CYCLE-019
//   examples give one).
// - A cycle computed without a length given is computed over 2 weeks.
// - "problems" are every line problem the check found, the rhythm rules' (F-005)
//   included; "rhythm_problems" are those of the rhythm rules alone.

/** One solver for the whole run: it loads OR-Tools' native libraries once. */
val sharedSolver: CycleSolver by lazy { CycleSolver(secondsPerAttempt = 10.0) }

/** The times every F-004 example that gives times gives these codes. */
private val fixtureShiftTimes = mapOf("J12" to "07:00-19:00", "N12" to "19:00-07:00")

private val dayNames = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

private fun dayOf(name: String): DayOfWeek = DayOfWeek.of(dayNames.indexOf(name) + 1).also { require(name in dayNames) { "bad day $name" } }

/** "W2 Tue" as (line 1, Tuesday); "Tue" as (line 0, Tuesday). */
private fun lineDay(key: String): Pair<Int, DayOfWeek> {
    val parts = key.split(" ")
    return if (parts.size == 2) (parts[0].removePrefix("W").toInt() - 1) to dayOf(parts[1]) else 0 to dayOf(parts[0])
}

/** A line problem in the spec's vocabulary: lines from 1, days as "W1 Tue". */
private fun problemFacts(p: LineProblem): Map<String, Any?> = buildMap {
    if (p.line != null) put("line", (p.line + 1).toLong())
    if (p.day != null) put("day", (if (p.line != null) "W${p.line + 1} " else "") + dayNames[p.day.value - 1])
    put("rule", p.rule)
}

private fun coverageFacts(p: CoverageProblem, codes: Map<String, String>): Map<String, Any?> = mapOf(
    "actual" to p.actual.toLong(), "corps" to p.corps, "day" to dayNames[p.day.value - 1],
    "expected" to p.expected.toLong(), "shift" to (codes[p.shiftTypeId] ?: p.shiftTypeId),
)

/** A service for cycle facts, with its shift types (and their staffing) saved by the admin; ids by code. */
class CycleService(val service: Service, val ids: Map<String, String>) {
    val codes: Map<String, String> = ids.entries.associate { (code, id) -> id to code }

    /** A day of a line as entries the code takes: shift type ids, [REST], or a code the service does not have. */
    fun entries(fact: Any?): List<String> = when (fact) {
        null, REST -> listOf(REST)
        is String -> listOf(ids[fact] ?: fact)
        is List<*> -> fact.map { ids[it as String] ?: it }
        else -> error("bad day $fact")
    }

    fun line(days: List<*>): List<List<String>> = days.map(::entries)

    /** A line given as {"W1 Mon": code, ...}, for line [line] of the cycle: rest on the days it does not name. */
    fun lineFrom(days: Map<*, *>, line: Int): List<List<String>> = (1..7).map { d ->
        val key = days.keys.firstOrNull { k -> lineDay(k as String).let { it.first == line && it.second.value == d } }
        entries(key?.let { days[it] })
    }

    fun setting(w: World): CycleSetting = CycleSetting.of(w.store.service(service.id)!!, w.store.shiftTypesOfService(service.id))

    /** A saved cycle's details in the spec's vocabulary: shift type codes, rest. */
    fun details(cycle: Cycle): Map<String, Any?> = linkedMapOf(
        "weeks" to cycle.weeks.toLong(),
        "rotations" to cycle.rotations.map { r ->
            mapOf("corps" to r.corps, "lines" to r.lines.map { line -> line.map { id -> id?.let { codes[it] ?: it } ?: REST } }, "night_only" to r.nightOnly)
        },
    )
}

fun World.cycleService(context: Map<String, Any?>, serviceFact: Any?, shiftTypes: Any?, staffing: Map<*, *>?): CycleService {
    val serviceFacts = (serviceFact as? Map<*, *>).orEmpty()
    val name = (serviceFact as? String) ?: (serviceFacts["code"] as String?) ?: "Fixture service"
    val agreement = context["daily_rest_11h_agreement"] == true
    val annualised = serviceFacts["annualised"] == true
    val facts = buildMap<String, Any?> {
        put("daily_rest_11h_agreement", agreement)
        put("annualised", annualised)
        if (agreement || annualised) put("collective_agreement", mapOf("date" to "2026-01-15", "reference" to "ACC-FIXTURE"))
    }
    val service = shiftService(name, facts)
    val codes: List<String> = when (shiftTypes) {
        is Map<*, *> -> shiftTypes.keys.map { it as String }
        is List<*> -> shiftTypes.map { it as String }
        else -> emptyList()
    }
    val all = (codes + staffing.orEmpty().keys.map { it as String }).distinct()
    if (all.isNotEmpty()) {
        val explicit = all.mapNotNull { code -> ((shiftTypes as? Map<*, *>)?.get(code) as String? ?: fixtureShiftTimes[code])?.let { ShiftTimes.parse(it) } }
        val slots = Slots(explicit)
        val drafts = all.map { code ->
            val times = ((shiftTypes as? Map<*, *>)?.get(code) as String? ?: fixtureShiftTimes[code])?.let { ShiftTimes.parse(it) } ?: slots.next()
            ShiftTypeDraft(name = "Fixture $code", code = code, periods = listOf(times), staffing = staffing?.get(code)?.let(::staffingDraft))
        }
        done(shifts.saveShiftTypes(admin, service.id, drafts))
    }
    return CycleService(service, store.shiftTypesOfService(service.id).associate { it.code to it.id })
}

/** A cycle draft of [weeks] weeks with one rotation of the given lines (codes), of the fixture corps unless given. */
private fun CycleService.draft(weeks: Int, lines: List<List<List<String>>>, corps: String = FIXTURE_CORPS, nightOnly: Boolean = false) =
    CycleDraft(weeks = weeks, rotations = listOf(RotationDraft(corps, nightOnly, lines)))

private fun restLine(): List<List<String>> = List(7) { listOf(REST) }

private fun hoursOf(minutes: Number): Any = (minutes.toDouble() / 60).let { if (it == Math.floor(it)) it.toLong() else it }

class CycleSteps(private val w: World, private val facts: Map<String, Any?>, private val results: MutableMap<String, Any?>) {
    private fun service(serviceFact: Any? = facts["service"], shiftTypes: Any? = facts["shift_types"], staffing: Map<*, *>? = facts["staffing"] as Map<*, *>?) =
        w.cycleService(facts, serviceFact, shiftTypes, staffing)

    private fun outcome(outcome: Outcome<*>) {
        results["allowed"] = outcome is Outcome.Done
        results["reason"] = (outcome as? Outcome.Rejected)?.reason
    }

    /** The outcome of one rule's check on a cycle: allowed when it found nothing, else the first problem's reason. */
    private fun ruleCheck(problems: List<LineProblem>) {
        results["allowed"] = problems.isEmpty()
        results["reason"] = problems.firstOrNull()?.reason
    }

    /** Checks the draft with the real use case; a draft the code refuses gives the refusal. */
    private fun checked(cs: CycleService, draft: CycleDraft): CycleProposal? =
        when (val o = w.cycles.check(w.admin, cs.service.id, draft)) {
            is Outcome.Done -> o.value
            else -> { outcome(o); null }
        }

    fun perform(action: String): Boolean {
        when (action) {
            "the cycle is defined" -> {
                val cs = service()
                val o = w.cycles.check(w.admin, cs.service.id, CycleDraft(weeks = (facts["cycle_weeks"] as Number).toInt()))
                results["allowed"] = o is Outcome.Done && o.value.check.valid
            }
            "the cycle is saved" -> saveCycle()
            "a second cycle is saved for the service" -> {
                val given = facts["service"] as Map<*, *>
                val cs = service(shiftTypes = (given["cycle"] as Map<*, *>)["shift_types"])
                val weeks = ((given["cycle"] as Map<*, *>)["weeks"] as Number).toInt()
                w.done(w.cycles.create(w.admin, cs.service.id, CycleDraft(weeks = weeks)))
                outcome(w.cycles.create(w.admin, cs.service.id, CycleDraft(weeks = weeks)))
            }
            "the service is made annualised" -> {
                val given = facts["service"] as Map<*, *>
                val cs = service(serviceFact = given.filterKeys { it != "cycle" })
                (given["cycle"] as Map<*, *>?)?.let { w.done(w.cycles.create(w.admin, cs.service.id, CycleDraft(weeks = (it["weeks"] as Number).toInt()))) }
                outcome(w.hospital.updateService(w.admin, cs.service.id) {
                    it.copy(annualised = true, collectiveAgreement = it.collectiveAgreement ?: FormalRecord(LocalDate.of(2026, 1, 15), "ACC-FIXTURE"))
                })
            }
            "a cycle is saved for the service" -> {
                val cs = service()
                outcome(w.cycles.create(w.admin, cs.service.id, CycleDraft(weeks = 1)))
            }
            "the user saves the service's cycle" -> {
                val u = facts["user"] as Map<*, *>
                val cs = service()
                val actor = w.user(u["role"] as String).also { w.assignTo(it, strings(u["services"])) }
                outcome(w.cycles.create(actor, cs.service.id, CycleDraft(weeks = 1)))
            }
            "the cycle's days are listed" -> {
                val days = CycleRules.days(((facts["cycle"] as Map<*, *>)["weeks"] as Number).toInt())
                results["days"] = days.size.toLong()
                results["first_day"] = days.first().name.lowercase()
                results["last_day"] = days.last().name.lowercase()
            }
            "the cycle is checked" -> checkCycle()
            "the cycle is computed" -> computeCycle()
            "the cycle's rhythm is checked" -> checkRhythm()
            "the user changes the day" -> changeDay()
            "the agent is assigned to a cycle line", "the agent is assigned to the rotation" -> assignAgent()
            "the agent's weeks are listed" -> {
                val names = strings(facts["rotation_lines"])
                val weeks = ((facts["cycle"] as Map<*, *>)["weeks"] as Number).toInt()
                val start = names.indexOf((facts["agent"] as Map<*, *>)["starting_line"])
                (1..4).forEach { results["week_$it"] = names[CycleRules.lineOfWeek(start, it, weeks)] }
            }
            "the cadre changes the cycle to 4 weeks and the February roster is computed" -> changeAndComputeRosters()
            "a roster is computed from the cycle" -> {
                val cs = service(shiftTypes = listOf("J12"))
                val status = (facts["cycle"] as Map<*, *>)["status"]
                val saved = w.done(w.cycles.create(w.admin, cs.service.id, draftWithStatus(cs, status as String)))
                check(saved.check.status.code == status) { "fixture cycle is not $status" }
                outcome(w.cycles.computeRoster(cs.service.id, YearMonth.of(2027, 1)))
            }
            "the shift's hours are counted in the cycle" -> {
                val t = facts["shift_type"] as Map<*, *>
                results["hours"] = hoursOf(CycleRules.countedMinutes(ShiftTimes(minutes(t["start_time"]), minutes(t["end_time"]))))
            }
            "the day is checked as a rest day" -> {
                val shifts = (facts["shifts"] as List<*>).map { s -> (s as Map<*, *>).let { LocalDateTime.parse(it["start"] as String) to LocalDateTime.parse(it["end"] as String) } }
                results["rest_day"] = CycleRules.isRestDay(LocalDate.parse(facts["day"] as String), shifts)
            }
            "the gap between shifts is checked" -> {
                val gap = java.time.Duration.between(LocalDateTime.parse(facts["shift_end"] as String), LocalDateTime.parse(facts["next_shift_start"] as String)).toMinutes()
                results["allowed"] = CycleRules.dailyRestAllowed(gap, facts["daily_rest_11h_agreement"] == true)
            }
            "the week is checked" -> {
                val reason = (facts["scheduled_hours_in_week"] as Number?)?.let { CycleRules.weeklyHoursReason((it.toDouble() * 60).toLong()) }
                    ?: (facts["longest_rest_in_week_hours"] as Number?)?.let { CycleRules.weeklyRestReason((it.toDouble() * 60).toLong()) }
                results["allowed"] = reason == null
            }
            "the 7-day window is checked" ->
                results["allowed"] = CycleRules.rollingWindowReason(((facts["hours_in_7_days_incl_overtime"] as Number).toDouble() * 60).toLong()) == null
            "every rolling 7-day window is checked" ->
                results["allowed"] = facts.filterKeys { it.startsWith("hours_") }.values.all { CycleRules.rollingWindowReason(((it as Number).toDouble() * 60).toLong()) == null }
            "the fortnight is checked" -> {
                val days = strings(facts["rest_days_in_two_weeks"]).map { val (d, week) = it.split(" "); (week.removePrefix("W").toInt() - 1) * 7 + dayNames.indexOf(d) }
                val reason = CycleRules.fortnightRestReason(days.toSet())
                results["allowed"] = reason == null
                results["reason"] = reason
            }
            else -> {
                val fortnight = Regex("the fortnight (\\S+) to (\\S+) is checked").matchEntire(action) ?: return false
                val start = LocalDate.parse(facts["cycle_start"] as String)
                val from = LocalDate.parse(fortnight.groupValues[1])
                check(CycleRules.fortnightStart(start, from) == from) { "$from does not start a fixed fortnight" }
                val reason = CycleRules.fortnightRestReason(from, strings(facts["rest_days"]).map(LocalDate::parse))
                results["allowed"] = reason == null
                results["reason"] = reason
            }
        }
        return true
    }

    /** A cycle of one week whose status (worked out by the code) is the one asked: a valid all-rest week, or a J12 shift the staffing (0) does not ask for. */
    private fun draftWithStatus(cs: CycleService, status: String): CycleDraft {
        val line = restLine().toMutableList()
        if (status == "draft") line[0] = listOf(cs.ids.getValue("J12"))
        return cs.draft(1, listOf(line))
    }

    private fun saveCycle() {
        val cycle = facts["cycle"] as Map<*, *>?
        when {
            facts["service"] is Map<*, *> -> {
                val given = facts["service"] as Map<*, *>
                val c = given["cycle"] as Map<*, *>
                val cs = service(shiftTypes = c["shift_types"])
                outcome(w.cycles.create(w.admin, cs.service.id, CycleDraft(weeks = (c["weeks"] as Number).toInt())))
                results["service_cycles"] = listOfNotNull(w.store.cycleOfService(cs.service.id)).size.toLong()
            }
            cycle?.containsKey("problems") == true -> {
                // A cycle with the given daily-rest problems: on each day named, a J12 shift right after an N12 shift.
                val cs = service(shiftTypes = listOf("J12", "N12"))
                val problems = (cycle["problems"] as List<*>).map { it as Map<*, *> }
                check(problems.all { it["rule"] == "R-REST-001" }) { "fixture only builds daily-rest problems" }
                val weeks = problems.maxOf { (it["line"] as Number).toInt() }
                val lines = MutableList(weeks) { restLine().toMutableList() }
                problems.forEach { p ->
                    val line = (p["line"] as Number).toInt() - 1
                    val day = dayOf(p["day"] as String).value - 1
                    lines[line][day] = listOf(cs.ids.getValue("J12"))
                    val before = line * 7 + day - 1
                    lines[before.mod(weeks * 7) / 7][before.mod(7)] = listOf(cs.ids.getValue("N12"))
                }
                val o = w.cycles.create(w.admin, cs.service.id, cs.draft(weeks, lines))
                results["saved"] = o is Outcome.Done
                if (o is Outcome.Done) results["status"] = o.value.check.status.code
            }
            else -> {
                val given = cycle!!
                val rotations = (given["rotations"] as List<*>).map { it as Map<*, *> }
                val cs = service(shiftTypes = rotations.flatMap { r -> (r["lines"] as List<*>).flatMap { it as List<*> } }.map { it as String }.filter { it != REST }.distinct())
                val draft = CycleDraft(
                    weeks = (given["weeks"] as Number).toInt(),
                    rotations = rotations.map { r -> RotationDraft(r["corps"] as String?, r["night_only"] as Boolean?, (r["lines"] as List<*>).map { cs.line(it as List<*>) }) },
                )
                val o = w.cycles.create(w.admin, cs.service.id, draft)
                results["saved"] = o is Outcome.Done
                if (o is Outcome.Done) {
                    val saved = cs.details(w.store.cycleOfService(cs.service.id)!!)
                    results["saved_fields_include"] = saved.keys.filter { k -> given.containsKey(k) && same(saved[k], given[k]) }
                }
            }
        }
    }

    private fun checkCycle() {
        when {
            facts.containsKey("line_day") -> {
                val cs = service(shiftTypes = facts["service_shift_types"])
                val line = restLine().toMutableList().also { it[0] = cs.entries(facts["line_day"]) }
                val p = checked(cs, cs.draft(1, listOf(line))) ?: return
                ruleCheck(p.check.lineProblems)
            }
            facts.containsKey("scheduled_hours_per_week") -> {
                val minutes = (facts["scheduled_hours_per_week"] as List<*>).map { ((it as Number).toDouble() * 60).toLong() }
                check(minutes.size == (facts["cycle_weeks"] as Number).toInt()) { "one number per week of the cycle" }
                val reason = CycleRules.averageReason(minutes)
                results["allowed"] = reason == null
                results["reason"] = reason
                results["average_weekly_hours"] = hoursOf(CycleRules.averageWeeklyMinutes(minutes))
            }
            facts.containsKey("infirmiers_lines_on_J12") -> {
                // A cycle whose infirmiers lines are on J12 as many times as the example says on each day:
                // one rotation of as many lines as the largest count, line i on J12 on the days counting more than i.
                // Only the days the example names are reported: the others are rest in this fixture.
                val cs = service(shiftTypes = listOf("J12"))
                val j12 = cs.ids.getValue("J12")
                val counts = dayNames.associateWith { ((facts["infirmiers_lines_on_J12"] as Map<*, *>)[it] as Number?)?.toInt() }
                val weeks = maxOf(1, counts.values.filterNotNull().maxOrNull() ?: 0)
                val lines = List(weeks) { i -> dayNames.map { d -> listOf(if (i < (counts[d] ?: 0)) j12 else REST) } }
                val p = checked(cs, cs.draft(weeks, lines)) ?: return
                val named = counts.filterValues { it != null }.keys
                results["problems"] = p.check.coverageProblems.filter { dayNames[it.day.value - 1] in named }.map { coverageFacts(it, cs.codes) }
            }
            facts.containsKey("rotation") -> {
                val r = facts["rotation"] as Map<*, *>
                val lines = (r["lines"] as List<*>).map { it as List<*> }
                val cs = service(shiftTypes = lines.flatten().map { it as String }.filter { it != REST }.distinct())
                val p = checked(cs, cs.draft(lines.size, lines.map(cs::line), nightOnly = r["night_only"] as Boolean)) ?: return
                ruleCheck(p.check.lineProblems)
            }
            facts["rotation_lines"] is Map<*, *> -> {
                val named = facts["rotation_lines"] as Map<*, *>
                val cs = service()
                val names = named.keys.map { it as String }
                val p = checked(cs, cs.draft(((facts["cycle"] as Map<*, *>)["weeks"] as Number).toInt(), names.map { cs.line(named[it] as List<*>) })) ?: return
                results["sequences_checked"] = CycleRules.startingSequences(p.weeks).map { seq -> seq.map { names[it] } }
                results["allowed"] = p.check.lineProblems.isEmpty()
            }
            facts["rotation_lines"] is List<*> -> {
                val cs = service()
                checked(cs, cs.draft(((facts["cycle"] as Map<*, *>)["weeks"] as Number).toInt(), strings(facts["rotation_lines"]).map { restLine() }))
                    ?.let { ruleCheck(it.check.lineProblems) }
            }
            facts["line"] is Map<*, *> -> {
                val cs = service()
                val weeks = ((facts["cycle"] as Map<*, *>)["weeks"] as Number).toInt()
                val p = checked(cs, cs.draft(weeks, (0 until weeks).map { cs.lineFrom(facts["line"] as Map<*, *>, it) })) ?: return
                ruleCheck(p.check.lineProblems)
            }
            else -> throw AssertionError("tests/TaiAdapter.kt does not map \"the cycle is checked\" for $facts")
        }
    }

    private fun proposalResults(cs: CycleService, p: CycleProposal, lineProblemsOnly: Boolean) {
        results["computed"] = true
        results["problems"] = p.check.lineProblems.map(::problemFacts) +
            if (lineProblemsOnly) emptyList() else p.check.coverageProblems.map { coverageFacts(it, cs.codes) }
        results["night_only_rotations"] = p.nightOnlyRotations.mapValues { it.value.toLong() }
        val infirmiers = p.rotations.filter { it.corps == "infirmiers" }
        results["infirmiers_lines_per_rotation"] = infirmiers.map { it.lines.size.toLong() }.distinct().singleOrNull()
        results["infirmiers_lines_cover_staffing_every_day"] = p.check.coverageProblems.none { it.corps == "infirmiers" }
        results["rhythm_problems"] = p.check.lineProblems.filter(::isRhythmProblem).map(::problemFacts)
    }

    /**
     * "the cycle's rhythm is checked": the example's rotation, checked with the
     * real use case; the step reports the rhythm rules' problems (the example
     * lines are not meant to meet the legal rules or a staffing).
     */
    private fun checkRhythm() {
        val cs = service(shiftTypes = cycleCodes)
        val rotation = facts["rotation"] as Map<*, *>
        val weeks = ((facts["cycle"] as Map<*, *>)["weeks"] as Number).toInt()
        val lines = (rotation["lines"] as List<*>).map { cs.line(it as List<*>) }
        val p = checked(cs, cs.draft(weeks, lines, nightOnly = rotation["night_only"] == true)) ?: return
        val rhythm = p.check.lineProblems.filter(::isRhythmProblem)
        ruleCheck(rhythm)
        results["problems"] = rhythm.map(::problemFacts)
        results["status"] = p.check.status.code
    }

    private fun computeCycle() {
        if (facts.containsKey("days")) {
            // The example gives the computed cycle's days: the cycle as computed is checked like any other.
            val cs = service()
            val line = facts["line"]
            check(line == 1L) { "fixture builds line 1 only" }
            val p = checked(cs, cs.draft(1, listOf(cs.lineFrom(facts["days"] as Map<*, *>, 0)))) ?: return
            proposalResults(cs, p, lineProblemsOnly = true)
            return
        }
        val given = facts["service"] as Map<*, *>?
        val cs = service(serviceFact = given, shiftTypes = given?.get("shift_types") ?: facts["shift_types"], staffing = (given?.get("staffing") ?: facts["staffing"]) as Map<*, *>?)
        val weeks = ((facts["cycle"] as Map<*, *>?)?.get("weeks") as Number?)?.toInt() ?: 2
        @Suppress("UNCHECKED_CAST")
        val nightOnly = (facts["night_only_rotations"] as Map<String, Any?>?)?.mapValues { (it.value as Number?)?.toInt() }
        when (val o = w.cycles.compute(w.admin, cs.service.id, weeks, nightOnly)) {
            is Outcome.Done -> proposalResults(cs, o.value, lineProblemsOnly = false)
            else -> { results["computed"] = false; results["reason"] = (o as? Outcome.Rejected)?.reason }
        }
    }

    private fun changeDay() {
        val cs = service(shiftTypes = listOf((facts["edit"] as Map<*, *>)["to"] as String))
        val edit = facts["edit"] as Map<*, *>
        val line = (edit["line"] as Number).toInt() - 1
        // The computed cycle of the example: one rotation of rest lines, with no problem (checked below).
        val before = cs.draft(line + 1, List(line + 1) { restLine() })
        val computed = checked(cs, before) ?: return
        check(computed.check.lineProblems.map(::problemFacts) == (facts["computed_cycle"] as Map<*, *>)["problems"]) { "fixture cycle differs from the example" }
        check(before.rotations[0].lines[line][dayOf(edit["day"] as String).value - 1] == cs.entries(edit["from"])) { "fixture day differs" }
        val changed = w.done(w.cycles.changeDay(w.admin, cs.service.id, before, 0, line, dayOf(edit["day"] as String), cs.entries(edit["to"]).single()))
        val edited = CycleDrafts.withDay(before, 0, line, dayOf(edit["day"] as String), cs.entries(edit["to"]).single())
        results["checks_run_again"] = changed.toDraft() == edited.copy(nightOnlyRotations = changed.nightOnlyRotations) &&
            changed.check == CycleChecker.check(changed.weeks, changed.rotations, cs.setting(w)) && changed.check != computed.check
    }

    private fun assignAgent() {
        val cs = service()
        @Suppress("UNCHECKED_CAST")
        val agentFacts = (facts["agent"] as Map<String, Any?>?).orEmpty()
        val rotation = (facts["rotation"] as Map<*, *>?).orEmpty()
        val agent = w.done(w.agentManagement.createAgent(w.admin, cs.service.id, w.newAgentDraft(agentFacts))).agent
        val corps = rotation["corps"] as String? ?: agent.corps ?: FIXTURE_CORPS
        w.done(w.cycles.create(w.admin, cs.service.id, cs.draft(1, listOf(restLine()), corps = corps, nightOnly = rotation["night_only"] as Boolean? ?: false)))
        outcome(w.cycles.assign(w.admin, cs.service.id, agent.id, 0, 0))
    }

    private fun changeAndComputeRosters() {
        val cs = service()
        val cadre = w.cadre("Cadre of ${cs.service.name}")
        w.done(w.hospital.assignCadre(w.admin, cs.service.id, cadre.id))
        val computed = facts["computed_roster"] as Map<*, *>
        val weeks = ((facts["cycle"] as Map<*, *>)["weeks"] as Number).toInt()
        check(weeks == (computed["cycle_weeks"] as Number).toInt()) { "the computed roster used the service's cycle" }
        w.done(w.cycles.create(cadre, cs.service.id, CycleDraft(weeks = weeks)))
        val month = YearMonth.parse(computed["month"] as String)
        w.done(w.cycles.computeRoster(cs.service.id, month))
        w.done(w.cycles.update(cadre, cs.service.id, CycleDraft(weeks = 4)))
        w.done(w.cycles.computeRoster(cs.service.id, month.plusMonths(1)))
        w.store.rostersOfService(cs.service.id).forEach { r ->
            results["roster_${r.period.toString().replace('-', '_')}_cycle_weeks"] = r.cycle?.weeks?.toLong()
        }
    }
}

// --- F-004 invariants -------------------------------------------------------------------

private val cycleCodes = listOf("J12", "N12")
private val restOrShift = listOf("J12", "N12", REST)

/** A random line of 7 days, each J12, N12 or rest. */
private fun Arb.Companion.line(): Arb<List<String>> = Arb.list(Arb.element(restOrShift), 7..7)

/** The context facts of an invariant's context, as the generated scenarios set them. */
private fun contextFacts(context: String): Map<String, Any?> =
    if (context == "repos_quotidien_11h") mapOf("daily_rest_11h_agreement" to true) else emptyMap()

/** Runs [block] on a fresh world with a cycle service of J12 and N12 (no staffing). */
private fun <T> onCycleService(context: String, staffing: Map<*, *>? = null, block: (World, CycleService) -> T): T {
    val w = World()
    return block(w, w.cycleService(contextFacts(context), null, cycleCodes, staffing))
}

private fun hoursFact(h: Int): Long = h.toLong()

// --- F-005: the rhythm of a cycle --------------------------------------------------------

private fun isRhythmProblem(p: LineProblem): Boolean = p.rule.startsWith("R-RHYTHM-")

/** A random rotation of [weeks] lines of J12, N12 and rest, in the vocabulary of the F-005 examples. */
private fun rhythmFacts(weeks: Int, lines: List<List<String>>, nightOnly: Boolean): Facts =
    mapOf("cycle" to mapOf("weeks" to weeks.toLong()), "rotation" to mapOf("lines" to lines, "night_only" to nightOnly))

private fun rhythmArb(): Arb<Facts> = arbitrary {
    val weeks = Arb.int(1..4).bind()
    rhythmFacts(weeks, List(weeks) { Arb.line().bind() }, false)
}

/** Runs "the cycle's rhythm is checked" on [f] and gives its results. */
private fun rhythmResults(f: Facts, context: String): Map<String, Any?> =
    LinkedHashMap<String, Any?>().also { CycleSteps(World(), contextFacts(context) + f, it).perform("the cycle's rhythm is checked") }

/** The worked days of a rotation's turn, as (position, code), position = 7 * line + day. */
private fun workedDays(f: Facts): List<Pair<Int, String>> =
    ((f["rotation"] as Map<*, *>)["lines"] as List<*>).flatMapIndexed { l, line ->
        (line as List<*>).mapIndexedNotNull { d, code -> if (code == REST) null else (7 * l + d) to code as String }
    }

private fun positionFacts(position: Int): Map<String, Any?> =
    mapOf("line" to (position / 7 + 1).toLong(), "day" to "W${position / 7 + 1} ${dayNames[position % 7]}")

/** Oracle for R-RHYTHM-001: where each run of same-kind shifts starts around the turn (rest skipped, last run joining the first). */
private fun runStarts(f: Facts): List<Map<String, Any?>> {
    val worked = workedDays(f)
    val kinds = worked.map { it.second }
    return worked.filterIndexed { i, _ -> kinds[i] != kinds[(i + kinds.size - 1) % kinds.size] }.map { positionFacts(it.first) }
}

/** Oracle for R-RHYTHM-002: day shifts whose previous worked shift is a night started on one of the 2 days before. */
private fun dayShiftsTooSoon(f: Facts): List<Map<String, Any?>> {
    val worked = workedDays(f)
    val days = ((f["cycle"] as Map<*, *>)["weeks"] as Number).toInt() * 7
    val at = worked.toMap()
    return worked.filter { (p, code) ->
        code == "J12" && worked.size > 1 && run {
            val before = (1..2).map { at[(p - it).mod(days)] }
            before[0] == "N12" || (before[0] == null && before[1] == "N12")
        }
    }.map { positionFacts(it.first) }
}

private fun found(r: Map<String, Any?>, rule: String): List<Map<*, *>> =
    (r["problems"] as List<*>).map { it as Map<*, *> }.filter { it["rule"] == rule }.map { it.filterKeys { k -> k != "rule" } }

fun rhythmInvariants(): Map<String, Invariant> = mapOf(
    "R-RHYTHM-001" to Invariant(
        arb = rhythmArb(),
        holds = { f, context ->
            val starts = runStarts(f)
            val r = rhythmResults(f, context)
            val found = found(r, "R-RHYTHM-001")
            // At most one night run and one day run: no problem; otherwise one problem where each run starts.
            (if (starts.size <= 2) found.isEmpty() else found.toSet() == starts.toSet() && found.size == starts.size) &&
                r["allowed"] == (starts.size <= 2 && dayShiftsTooSoon(f).isEmpty())
        },
    ),
    "R-RHYTHM-002" to Invariant(
        arb = rhythmArb(),
        holds = { f, context ->
            found(rhythmResults(f, context), "R-RHYTHM-002") == dayShiftsTooSoon(f)
        },
    ),
    "R-RHYTHM-003" to Invariant(
        arb = arbitrary {
            // Night-only rotations hold nights and rest only (R-CYCLE-021), in any order.
            val weeks = Arb.int(1..4).bind()
            rhythmFacts(weeks, List(weeks) { Arb.list(Arb.element("N12", REST), 7..7).bind() }, true)
        },
        holds = { f, context -> rhythmResults(f, context).let { it["allowed"] == true && it["problems"] == emptyList<Any>() } },
    ),
    "R-RHYTHM-004" to Invariant(
        arb = rhythmArb(),
        holds = { f, context ->
            // A rotation set by hand: a rhythm break gives problems naming a line and a day, and the cycle is a draft.
            val r = rhythmResults(f, context)
            val problems = (r["problems"] as List<*>).map { it as Map<*, *> }
            val breaks = runStarts(f).size > 2 || dayShiftsTooSoon(f).isNotEmpty()
            problems.isNotEmpty() == breaks && problems.all { it["line"] != null && it["day"] != null } && (!breaks || r["status"] == "draft")
        },
    ),
    "R-RHYTHM-005" to Invariant(
        arb = arbitrary {
            mapOf(
                // Day and night staffing, so that mixed rotations hold both kinds of shift.
                "cycle" to mapOf("weeks" to Arb.int(2..4).bind().toLong()),
                "shift_types" to mapOf("J12" to "07:00-19:00", "N12" to "19:00-07:00"),
                "staffing" to mapOf("J12" to mapOf("infirmiers" to Arb.int(1..2).bind().toLong()), "N12" to mapOf("infirmiers" to Arb.int(1..2).bind().toLong())),
            )
        },
        holds = { f, context ->
            val r = LinkedHashMap<String, Any?>()
            CycleSteps(World(), contextFacts(context) + f, r).perform("the cycle is computed")
            // Computed: the cycle follows the rhythm rules. Otherwise refused, with the reason of an unmet staffing.
            if (r["computed"] == true) r["rhythm_problems"] == emptyList<Any>() && r["problems"] == emptyList<Any>() else r["reason"] == "staffing_cannot_be_met"
        },
    ),
)

fun cycleInvariants(): Map<String, Invariant> = rhythmInvariants() + mapOf(
    "R-CYCLE-004" to Invariant(
        arb = arbitrary { mapOf("service" to mapOf("code" to "CARDIO", "cycle" to mapOf("shift_types" to Arb.subsequence(cycleCodes).bind(), "weeks" to Arb.int(1..12).bind().toLong()))) },
        holds = { f, context ->
            val cycle = (f["service"] as Map<*, *>)["cycle"] as Map<*, *>
            val w = World()
            val cs = w.cycleService(contextFacts(context), "CARDIO", cycle["shift_types"], null)
            val draft = CycleDraft(weeks = (cycle["weeks"] as Number).toInt())
            val first = w.cycles.create(w.admin, cs.service.id, draft)
            val second = w.cycles.create(w.admin, cs.service.id, draft)
            first is Outcome.Done && second == Outcome.Rejected("service_already_has_a_cycle") &&
                w.store.cycleOfService(cs.service.id)?.weeks == draft.weeks
        },
    ),
    "R-CYCLE-005" to Invariant(
        arb = arbitrary {
            mapOf("service" to Arb.element("CARDIO", "PEDIA").bind(), "user" to mapOf("role" to Arb.element("admin", "cadre_de_sante", "agent").bind(), "services" to Arb.subsequence(listOf("CARDIO", "PEDIA")).bind()))
        },
        holds = { f, context ->
            val w = World()
            val u = f["user"] as Map<*, *>
            val cs = w.cycleService(contextFacts(context), f["service"], null, null)
            val actor = w.user(u["role"] as String).also { w.assignTo(it, strings(u["services"])) }
            val expected = u["role"] == "admin" || (u["role"] == "cadre_de_sante" && f["service"] in strings(u["services"]))
            val created = w.cycles.create(actor, cs.service.id, CycleDraft(weeks = 2)) is Outcome.Done
            if (!created) w.done(w.cycles.create(w.admin, cs.service.id, CycleDraft(weeks = 2)))
            created == expected && (w.cycles.update(actor, cs.service.id, CycleDraft(weeks = 3)) is Outcome.Done) == expected
        },
    ),
    "R-CYCLE-006" to Invariant(
        arb = arbitrary { mapOf("cycle" to mapOf("weeks" to Arb.int(1..12).bind().toLong())) },
        holds = { f, _ ->
            val weeks = ((f["cycle"] as Map<*, *>)["weeks"] as Number).toInt()
            val days = CycleRules.days(weeks)
            days.size == weeks * 7 && days.chunked(7).all { it.first() == DayOfWeek.MONDAY && it.last() == DayOfWeek.SUNDAY }
        },
    ),
    "R-CYCLE-007" to Invariant(
        arb = arbitrary {
            val day: Any = when (Arb.int(0..2).bind()) {
                0 -> Arb.element(listOf("J12", "N12", "M7", REST)).bind()
                1 -> Arb.subsequence(listOf("J12", "N12", "M7")).bind()
                else -> REST
            }
            mapOf("line_day" to day, "service_shift_types" to Arb.subsequence(cycleCodes).bind())
        },
        holds = { f, context ->
            val w = World()
            val cs = w.cycleService(contextFacts(context), null, f["service_shift_types"], null)
            val day = f["line_day"]
            val named = (if (day is List<*>) day.map { it as String } else listOf(day as String)).filter { it != REST }
            val line = restLine().toMutableList().also { it[0] = cs.entries(day) }
            when (val o = w.cycles.check(w.admin, cs.service.id, cs.draft(1, listOf(line)))) {
                is Outcome.Rejected -> named.size > 1 && o.reason == "more_than_one_shift_in_a_day"
                is Outcome.Done -> named.size <= 1 &&
                    CycleChecker.dayContentProblems(0, o.value.rotations[0], cs.setting(w)).map { it.reason } ==
                    named.filter { it !in cs.ids }.map { "unknown_shift_type" }
                else -> false
            }
        },
    ),
    "R-CYCLE-008" to Invariant(
        arb = arbitrary { mapOf("agent" to mapOf("full_time" to Arb.boolean().bind())) },
        holds = { f, context ->
            val results = LinkedHashMap<String, Any?>()
            CycleSteps(World(), contextFacts(context) + f, results).perform("the agent is assigned to a cycle line")
            results["allowed"] == (f["agent"] as Map<*, *>)["full_time"] &&
                (results["allowed"] == true || results["reason"] == "part_time_not_handled")
        },
    ),
    "R-CYCLE-027" to Invariant(
        arb = arbitrary { mapOf("days" to dayNames.associate { "W1 $it" to Arb.element(restOrShift).bind() }, "line" to 1L) },
        holds = { f, context ->
            val w = World()
            val cs = w.cycleService(contextFacts(context), null, f["shift_types"] ?: cycleCodes, null)
            run {
                val o = w.cycles.check(w.admin, cs.service.id, cs.draft(1, listOf(cs.lineFrom(f["days"] as Map<*, *>, 0))))
                // Checked before saving: nothing is saved, and every day-level problem names its line and day.
                o is Outcome.Done && w.store.cycleOfService(cs.service.id) == null &&
                    // Every problem names its line, day and rule; the cycle's average (R-WEEKLY-003) belongs to no single line or day.
                    o.value.check.lineProblems.all { it.rule.startsWith("R-") && it.rotation == 0 && (if (it.rule == "R-WEEKLY-003") it.line == null && it.day == null else it.line == 0 && it.day != null) }
            }
        },
    ),
    "R-CYCLE-010" to Invariant(
        arb = arbitrary { mapOf("cycle" to mapOf("weeks" to 1L), "line" to dayNames.associate { "W1 $it" to Arb.element(restOrShift).bind() }) },
        holds = { f, context ->
            onCycleService(context) { w, cs ->
                // The cycle repeats: one week, or the same week twice, gives daily-rest problems on the same days.
                val week = cs.lineFrom(f["line"] as Map<*, *>, 0)
                val setting = cs.setting(w)
                val one = w.done(w.cycles.check(w.admin, cs.service.id, cs.draft(1, listOf(week))))
                val two = w.done(w.cycles.check(w.admin, cs.service.id, cs.draft(2, listOf(week, week))))
                val oneWeek = CycleChecker.dailyRestProblems(0, 1, one.rotations[0], setting)
                // In a one-week cycle, a short rest ending on Monday crosses from the cycle's end back to its start.
                oneWeek.map { it.day }.toSet() == CycleChecker.dailyRestProblems(0, 2, two.rotations[0], setting).map { it.day }.toSet() &&
                    oneWeek.all { (it.reason == "daily_rest_between_last_and_first_day") == (it.day == DayOfWeek.MONDAY) }
            }
        },
    ),
    "R-CYCLE-011" to Invariant(
        // A start and an end that differ (an end before the start is the next day).
        arb = arbitrary {
            val start = Arb.int(0..95).bind() * 15
            mapOf("shift_type" to mapOf("code" to "X", "start_time" to ShiftTimes.clock(start), "end_time" to ShiftTimes.clock((start + Arb.int(1..95).bind() * 15) % 1440)))
        },
        holds = { f, _ ->
            val t = f["shift_type"] as Map<*, *>
            val start = minutes(t["start_time"])
            val end = minutes(t["end_time"])
            CycleRules.countedMinutes(ShiftTimes(start, end)) == (end - start).mod(1440)
        },
    ),
    "R-CYCLE-012" to Invariant(
        arb = arbitrary {
            val weeks = Arb.int(1..4).bind()
            mapOf("cycle_weeks" to weeks.toLong(), "scheduled_hours_per_week" to List(weeks) { hoursFact(Arb.int(0..48).bind()) })
        },
        holds = { f, _ ->
            val hours = (f["scheduled_hours_per_week"] as List<*>).map { (it as Number).toLong() }
            // No lower target: any average up to 39 h is allowed.
            (CycleRules.averageReason(hours.map { it * 60 }) == null) == (hours.sum() <= 39 * hours.size)
        },
    ),
    "R-CYCLE-013" to Invariant(
        arb = arbitrary { mapOf("service" to mapOf("annualised" to Arb.boolean().bind())) },
        holds = { f, context ->
            val annualised = (f["service"] as Map<*, *>)["annualised"] == true
            val w = World()
            val cs = w.cycleService(contextFacts(context), f["service"], null, null)
            val created = w.cycles.create(w.admin, cs.service.id, CycleDraft(weeks = 1))
            val computed = w.cycles.compute(w.admin, cs.service.id, 1, null)
            val refused = Outcome.Rejected("service_is_annualised")
            if (annualised) created == refused && computed == refused && w.cycles.check(w.admin, cs.service.id, CycleDraft(weeks = 1)) == refused
            else created is Outcome.Done && computed is Outcome.Done
        },
    ),
    "R-CYCLE-014" to Invariant(
        arb = arbitrary { mapOf("cycle" to mapOf("weeks" to Arb.int(1..12).bind().toLong()), "new_weeks" to Arb.int(1..12).bind().toLong(), "delete" to Arb.boolean().bind()) },
        holds = { f, context ->
            val w = World()
            val cs = w.cycleService(contextFacts(context), "CARDIO", null, null)
            val weeks = ((f["cycle"] as Map<*, *>)["weeks"] as Number).toInt()
            w.done(w.cycles.create(w.admin, cs.service.id, CycleDraft(weeks = weeks)))
            val first = w.done(w.cycles.computeRoster(cs.service.id, YearMonth.of(2027, 1)))
            // The examples change the cycle to 4 weeks.
            val newWeeks = (f["new_weeks"] as Number?)?.toInt() ?: 4
            if (f["delete"] == true) w.done(w.cycles.delete(w.admin, cs.service.id))
            else w.done(w.cycles.update(w.admin, cs.service.id, CycleDraft(weeks = newWeeks)))
            val kept = w.store.rostersOfService(cs.service.id).single { it.id == first.id }.cycle?.weeks == weeks
            val next = w.cycles.computeRoster(cs.service.id, YearMonth.of(2027, 2))
            kept && if (f["delete"] == true) next is Outcome.Rejected else (next as Outcome.Done).value.cycle?.weeks == newWeeks
        },
    ),
    "R-CYCLE-015" to Invariant(
        arb = arbitrary {
            mapOf("service" to mapOf(
                "shift_types" to mapOf("J12" to "07:00-19:00", "N12" to "19:00-07:00"),
                "staffing" to mapOf("J12" to mapOf("infirmiers" to Arb.int(0..2).bind().toLong()), "N12" to mapOf("infirmiers" to Arb.int(0..1).bind().toLong())),
            ))
        },
        holds = { f, context ->
            if (!f.containsKey("service")) {
                val results = LinkedHashMap<String, Any?>()
                CycleSteps(World(), contextFacts(context) + f, results).perform("the user changes the day")
                return@Invariant results["checks_run_again"] == true
            }
            val given = f["service"] as Map<*, *>
            val w = World()
            val cs = w.cycleService(contextFacts(context), null, given["shift_types"], given["staffing"] as Map<*, *>)
            when (val o = w.cycles.compute(w.admin, cs.service.id, 2, null)) {
                is Outcome.Done -> {
                    val p = o.value
                    // What is computed is checked, and checked again after any change by hand.
                    val first = p.rotations.firstOrNull()
                    val changed = if (first == null) p else w.done(w.cycles.changeDay(w.admin, cs.service.id, p.toDraft(), 0, 0, DayOfWeek.MONDAY, REST))
                    p.check.valid && p.check == CycleChecker.check(p.weeks, p.rotations, cs.setting(w)) &&
                        changed.check == CycleChecker.check(changed.weeks, changed.rotations, cs.setting(w))
                }
                else -> false
            }
        },
    ),
    "R-CYCLE-016" to Invariant(
        arb = arbitrary {
            val weeks = Arb.int(1..12).bind()
            mapOf("cycle" to mapOf("weeks" to weeks.toLong()), "starting_line" to Arb.int(0 until weeks).bind().toLong(), "lines" to Arb.int(1..13).bind().toLong())
        },
        holds = { f, context ->
            val weeks = ((f["cycle"] as Map<*, *>)["weeks"] as Number).toInt()
            // The examples name the lines (rotation_lines) and the agent's starting line by name.
            val names = strings(f["rotation_lines"])
            val start = (f["starting_line"] as Number?)?.toInt() ?: names.indexOf((f["agent"] as Map<*, *>?)?.get("starting_line")).coerceAtLeast(0)
            val lines = (f["lines"] as Number?)?.toInt() ?: names.size.takeIf { it > 0 } ?: weeks
            val sequence = (1..2 * weeks).map { CycleRules.lineOfWeek(start, it, weeks) }
            // Next line each week, back to the first after the last: each line once per cycle, in order.
            val rotates = sequence.take(weeks).toSet().size == weeks && sequence.zipWithNext().all { (a, b) -> b == (a + 1) % weeks } && sequence[0] == start
            onCycleService(context) { w, cs ->
                val o = w.cycles.check(w.admin, cs.service.id, cs.draft(weeks, List(lines) { restLine() }))
                rotates && (o is Outcome.Done) == (lines == weeks) && (lines == weeks || o == Outcome.Rejected("rotation_lines_differ_from_cycle_weeks"))
            }
        },
    ),
    "R-CYCLE-017" to Invariant(
        arb = arbitrary { mapOf("agent" to mapOf("corps" to Arb.element(corpsValues).bind()), "rotation" to mapOf("corps" to Arb.element(corpsValues).bind())) },
        holds = { f, context ->
            val results = LinkedHashMap<String, Any?>()
            val w = World()
            CycleSteps(w, contextFacts(context) + f, results).perform("the agent is assigned to the rotation")
            val sameCorps = (f["agent"] as Map<*, *>)["corps"] == (f["rotation"] as Map<*, *>)["corps"]
            // An agent assigned, then moved to the other corps, no longer follows the rotation.
            val stays = if (!sameCorps) true else {
                val agent = w.store.agents().single()
                val other = corpsValues.first { it != agent.corps }
                w.done(w.agentManagement.updateAgent(w.admin, agent.id) { it.copy(corps = other) })
                w.done(w.cycles.cycle(w.admin, agent.serviceId!!))!!.cycle.assignments.isEmpty()
            }
            results["allowed"] == sameCorps && stays
        },
    ),
    "R-CYCLE-018" to Invariant(
        arb = arbitrary {
            mapOf(
                "cycle" to mapOf("weeks" to Arb.int(1..4).bind().toLong()),
                "shift_types" to mapOf("J12" to "07:00-19:00", "N12" to "19:00-07:00"),
                "staffing" to mapOf("J12" to mapOf("infirmiers" to Arb.int(0..2).bind().toLong(), "aides_soignants" to Arb.int(0..1).bind().toLong()), "N12" to mapOf("infirmiers" to Arb.int(0..1).bind().toLong())),
            )
        },
        holds = { f, context ->
            val w = World()
            val cs = w.cycleService(contextFacts(context), null, f["shift_types"], f["staffing"] as Map<*, *>)
            val weeks = ((f["cycle"] as Map<*, *>)["weeks"] as Number).toInt()
            val o = w.cycles.compute(w.admin, cs.service.id, weeks, null)
            // Computed: every rotation has the cycle's weeks as lines, and the staffing is met with no problem at all.
            // A 1-week cycle repeats the same week, so an agent who works a Sunday never rests one: with weekend
            // staffing, no number of rotations can follow R-REST-004, and the computation says so.
            when (o) {
                is Outcome.Done -> o.value.rotations.all { it.lines.size == weeks } && o.value.check.valid
                is Outcome.Rejected -> weeks == 1 && o.reason == "staffing_cannot_be_met" &&
                    ((f["staffing"] as Map<*, *>).values.any { (it as Map<*, *>).values.any { n -> (n as Number).toLong() > 0 } })
                else -> false
            }
        },
    ),
    "R-CYCLE-019" to Invariant(
        arb = arbitrary {
            mapOf(
                "infirmiers_lines_on_J12" to Arb.subsequence(dayNames).bind().associateWith { Arb.int(0..5).bind().toLong() },
                "staffing" to mapOf("J12" to mapOf("weekday" to mapOf("infirmiers" to Arb.int(0..5).bind().toLong()), "weekend" to mapOf("infirmiers" to Arb.int(0..5).bind().toLong()))),
            )
        },
        holds = { f, context ->
            val results = LinkedHashMap<String, Any?>()
            CycleSteps(World(), contextFacts(context) + f, results).perform("the cycle is checked")
            val staffing = (f["staffing"] as Map<*, *>)["J12"] as Map<*, *>
            val expected = (f["infirmiers_lines_on_J12"] as Map<*, *>).entries.mapNotNull { (day, n) ->
                val kind = if (day == "Sat" || day == "Sun") "weekend" else "weekday"
                val required = ((staffing[kind] as Map<*, *>)["infirmiers"] as Number).toLong()
                if (required != n) Triple(day, required, n) else null
            }
            (results["problems"] as List<*>).map { (it as Map<*, *>).let { p -> Triple(p["day"], p["expected"], p["actual"]) } }.toSet() == expected.toSet()
        },
    ),
    "R-CYCLE-020" to Invariant(
        // Half the draws are all-rest lines, which have no problem: both branches (valid, draft) are drawn.
        arb = arbitrary { mapOf("line" to if (Arb.boolean().bind()) List(7) { REST } else Arb.line().bind()) },
        holds = { f, context ->
            val cycle = f["cycle"] as Map<*, *>?
            if (cycle != null) {
                // The examples: a cycle with problems is saved as a draft; a draft cannot be used to compute a roster.
                val results = LinkedHashMap<String, Any?>()
                val steps = CycleSteps(World(), contextFacts(context) + f, results)
                return@Invariant if (cycle.containsKey("problems")) steps.perform("the cycle is saved") && results["saved"] == true && results["status"] == "draft"
                else steps.perform("a roster is computed from the cycle") && results["allowed"] == false
            }
            onCycleService(context) { w, cs ->
                val saved = w.cycles.create(w.admin, cs.service.id, cs.draft(1, listOf(cs.line(f["line"] as List<*>))))
                // Saved whatever its problems; a draft cannot be used to compute a roster.
                saved is Outcome.Done && (saved.value.check.status.code == "draft") == !saved.value.check.valid &&
                    (w.cycles.computeRoster(cs.service.id, YearMonth.of(2027, 1)) is Outcome.Done) == saved.value.check.valid
            }
        },
    ),
    "R-CYCLE-021" to Invariant(
        arb = arbitrary {
            mapOf("rotation" to mapOf("night_only" to Arb.boolean().bind(), "lines" to listOf(Arb.line().bind())), "agent" to mapOf("team" to Arb.element(Team.entries.map { it.code }).bind()))
        },
        holds = { f, context ->
            val r = f["rotation"] as Map<*, *>
            val nightOnly = r["night_only"] == true
            val line = ((r["lines"] as List<*>?)?.single() as List<*>?) ?: List(7) { REST }
            val dayShifts = onCycleService(context) { w, cs ->
                val p = w.done(w.cycles.check(w.admin, cs.service.id, cs.draft(1, listOf(cs.line(line)), nightOnly = nightOnly)))
                CycleChecker.nightOnlyProblems(0, p.rotations[0], cs.setting(w)).size
            }
            val results = LinkedHashMap<String, Any?>()
            CycleSteps(World(), contextFacts(context) + mapOf("agent" to (f["agent"] ?: emptyMap<String, Any?>()), "rotation" to mapOf("night_only" to nightOnly)), results)
                .perform("the agent is assigned to the rotation")
            val team = (f["agent"] as Map<*, *>?)?.get("team")
            dayShifts == (if (nightOnly) line.count { it == "J12" } else 0) &&
                results["allowed"] == (team != "nuit" || nightOnly)
        },
    ),
    "R-CYCLE-022" to Invariant(
        arb = arbitrary {
            val weeks = Arb.int(1..3).bind()
            mapOf("cycle" to mapOf("weeks" to weeks.toLong(), "rotations" to List(Arb.int(0..2).bind()) {
                mapOf("corps" to Arb.element(corpsValues).bind(), "night_only" to Arb.boolean().bind(), "lines" to List(weeks) { Arb.line().bind() })
            }))
        },
        holds = { f, context ->
            val results = LinkedHashMap<String, Any?>()
            CycleSteps(World(), contextFacts(context) + f, results).perform("the cycle is saved")
            results["saved"] == true && results["saved_fields_include"] == listOf("weeks", "rotations")
        },
    ),
    "R-CYCLE-023" to Invariant(
        arb = arbitrary { mapOf("cycle" to mapOf("weeks" to Arb.int(1..4).bind().toLong()), "start_line" to Arb.line().bind()) },
        holds = { f, context ->
            val weeks = ((f["cycle"] as Map<*, *>)["weeks"] as Number).toInt()
            onCycleService(context) { w, cs ->
                // A rotation whose first line is the given one and whose others are rest: whatever the agent's
                // starting line, the problems found are the same as for the rotation rotated to start there.
                // The example names its lines (rotation_lines); drawn facts give the first line, the others rest.
                val named = f["rotation_lines"] as Map<*, *>?
                val lines = named?.values?.map { cs.line(it as List<*>) } ?: (listOf(cs.line(f["start_line"] as List<*>)) + List(weeks - 1) { restLine() })
                val base = w.done(w.cycles.check(w.admin, cs.service.id, cs.draft(weeks, lines))).check.lineProblems.map { it.rule to it.reason }.toSet()
                CycleRules.startingSequences(weeks) == (0 until weeks).map { s -> (0 until weeks).map { (s + it) % weeks } } &&
                    (0 until weeks).all { s ->
                        val rotated = (0 until weeks).map { lines[(s + it) % weeks] }
                        w.done(w.cycles.check(w.admin, cs.service.id, cs.draft(weeks, rotated))).check.lineProblems.map { it.rule to it.reason }.toSet() == base
                    }
            }
        },
    ),
    "R-CYCLE-024" to Invariant(
        arb = arbitrary { mapOf("night_only_rotations" to Arb.subsequence(corpsValues).bind().associateWith { Arb.int(0..2).bind().toLong() }) },
        holds = { f, context ->
            onCycleService(context) { w, cs ->
                @Suppress("UNCHECKED_CAST")
                val asked = (f["night_only_rotations"] as Map<String, Number>).mapValues { it.value.toInt() }
                val p = w.done(w.cycles.compute(w.admin, cs.service.id, 1, asked))
                corpsValues.all { c -> p.nightOnlyRotations[c] == (asked[c] ?: 0) && p.rotations.count { it.corps == c && it.nightOnly } == (asked[c] ?: 0) }
            }
        },
    ),
    "R-CYCLE-026" to Invariant(
        arb = arbitrary {
            val start = LocalDateTime.of(2026, 3, 1, 0, 0).plusMinutes(Arb.int(0..(3 * 96)).bind() * 15L)
            mapOf("day" to "2026-03-02", "shifts" to listOf(mapOf("code" to "X", "start" to start.toString(), "end" to start.plusMinutes(Arb.int(1..48).bind() * 15L).toString())))
        },
        holds = { f, _ ->
            val shifts = (f["shifts"] as List<*>).map { s -> (s as Map<*, *>).let { LocalDateTime.parse(it["start"] as String) to LocalDateTime.parse(it["end"] as String) } }
            val day = LocalDate.parse(f["day"] as String)
            // A day is a rest day when no shift starts on it.
            CycleRules.isRestDay(day, shifts) == shifts.none { it.first.toLocalDate() == day }
        },
    ),
    "R-CYCLE-028" to Invariant(
        arb = arbitrary { mapOf("service" to buildMap { put("annualised", false); if (Arb.boolean().bind()) put("cycle", mapOf("weeks" to Arb.int(1..12).bind().toLong())) }) },
        holds = { f, context ->
            val results = LinkedHashMap<String, Any?>()
            val w = World()
            CycleSteps(w, contextFacts(context) + f, results).perform("the service is made annualised")
            val hasCycle = (f["service"] as Map<*, *>).containsKey("cycle")
            // Refused while the cycle exists; once it is deleted, the service can be annualised.
            val serviceId = w.store.services().single().id
            val afterDelete = !hasCycle || (w.done(w.cycles.delete(w.admin, serviceId)).let { true } &&
                w.hospital.updateService(w.admin, serviceId) { it.copy(annualised = true, collectiveAgreement = it.collectiveAgreement ?: FormalRecord(LocalDate.of(2026, 1, 15), "ACC-FIXTURE")) } is Outcome.Done)
            results["allowed"] == !hasCycle && (!hasCycle || results["reason"] == "service_has_a_cycle") && afterDelete
        },
    ),
    "R-REST-003" to Invariant(
        arb = arbitrary { mapOf("longest_rest_in_week_hours" to Arb.int(0..72).bind().toLong()) },
        holds = { f, _ -> (CycleRules.weeklyRestReason((f["longest_rest_in_week_hours"] as Number).toLong() * 60) == null) == ((f["longest_rest_in_week_hours"] as Number).toLong() >= 36) },
    ),
    "R-REST-004" to Invariant(
        arb = arbitrary { mapOf("rest_days_in_two_weeks" to Arb.subsequence((0 until 14).map { "${dayNames[it % 7]} W${it / 7 + 1}" }).bind()) },
        holds = { f, _ ->
            val days = strings(f["rest_days_in_two_weeks"]).map { val (d, wk) = it.split(" "); (wk.removePrefix("W").toInt() - 1) * 7 + dayNames.indexOf(d) }.toSet()
            val reason = CycleRules.fortnightRestReason(days)
            // Two rest days in a row, one of them a Sunday (the fortnight's Sundays are its days 6 and 13).
            val sundayPair = (0 until 13).any { a -> a in days && a + 1 in days && (a == 6 || a + 1 == 6 || a == 13 || a + 1 == 13) }
            reason == when {
                days.size < 4 -> "fewer_than_4_rest_days"
                !sundayPair -> "no_consecutive_pair_with_sunday"
                else -> null
            }
        },
    ),
    "R-REST-005" to Invariant(
        arb = arbitrary {
            mapOf("cycle_start" to "2026-03-02", "rest_days" to Arb.subsequence((0 until 42).map { LocalDate.of(2026, 3, 2).plusDays(it.toLong()).toString() }).bind(), "date" to LocalDate.of(2026, 3, 2).plusDays(Arb.int(0..41).bind().toLong()).toString())
        },
        holds = { f, _ ->
            val start = LocalDate.parse(f["cycle_start"] as String)
            val date = LocalDate.parse(f["date"] as String? ?: f["cycle_start"] as String)
            val fortnight = CycleRules.fortnightStart(start, date)
            val rest = strings(f["rest_days"]).map(LocalDate::parse)
            // Fixed fortnights from the cycle start: the fortnight of a date starts a multiple of 14 days after it.
            // Rest days outside the fortnight do not count for it.
            java.time.temporal.ChronoUnit.DAYS.between(start, fortnight) % 14 == 0L && !date.isBefore(fortnight) && date.isBefore(fortnight.plusDays(14)) &&
                CycleRules.fortnightRestReason(fortnight, rest) == CycleRules.fortnightRestReason(fortnight, rest.filter { !it.isBefore(fortnight) && it.isBefore(fortnight.plusDays(14)) })
        },
    ),
    "R-WEEKLY-001" to Invariant(
        arb = arbitrary { mapOf("hours_in_7_days_incl_overtime" to Arb.int(0..72).bind().toLong()) },
        holds = { f, _ ->
            // Every window given (one, or several as in the examples) is checked.
            val windows = f.filterKeys { it.startsWith("hours_") }.values.map { (it as Number).toLong() }
            windows.all { CycleRules.rollingWindowReason(it * 60) == null } == windows.all { it <= 48 }
        },
    ),
    "R-WEEKLY-002" to Invariant(
        arb = arbitrary { mapOf("scheduled_hours_in_week" to Arb.int(0..72).bind().toLong()) },
        holds = { f, _ -> (CycleRules.weeklyHoursReason((f["scheduled_hours_in_week"] as Number).toLong() * 60) == null) == ((f["scheduled_hours_in_week"] as Number).toLong() <= 44) },
    ),
    "R-WEEKLY-003" to Invariant(
        arb = arbitrary {
            val weeks = Arb.int(1..6).bind()
            mapOf("cycle_weeks" to weeks.toLong(), "scheduled_hours_per_week" to List(weeks) { Arb.int(0..48).bind().toLong() })
        },
        holds = { f, _ ->
            val hours = (f["scheduled_hours_per_week"] as List<*>).map { (it as Number).toLong() }
            (CycleRules.averageReason(hours.map { it * 60 }) == null) == (hours.sum() <= 39 * hours.size)
        },
    ),
)
