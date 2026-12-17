// The tai adapter for F-001, F-002 and F-003: maps the generated steps (tests/spec/)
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

/**
 * One hospital, built through the real use cases. Names in the spec's facts
 * (services, cadres, agents) are mapped to the ids the code generates.
 */
class World {
    val store = InMemoryHospitalStore()
    val hospital = HospitalAdmin(store)
    val agentManagement = AgentManagement(store, LocalAgentAccounts())
    val shifts = ServiceShifts(store, kotlin.random.Random(7))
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

val invariants: Map<String, Invariant> = mapOf(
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
