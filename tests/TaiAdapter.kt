// The tai adapter for F-001 and F-002: maps the generated steps (tests/spec/)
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
import medroster.hospital.ShiftTimes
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
}

private fun strings(value: Any?): List<String> = (value as List<*>?).orEmpty().map { it as String }

private fun allowed(outcome: Outcome<*>): Boolean = outcome is Outcome.Done

private fun reason(outcome: Outcome<*>): String? = (outcome as? Outcome.Rejected)?.reason

private val serviceFactKeys = setOf(
    "comite_social_opinion", "continuity_derogation", "discontinuous_derogation", "home_care",
    "collective_agreement", "daily_rest_11h_agreement", "annualised",
)

private val openDetailsOf = Regex("the user opens the details of (.+)")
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
        val role = facts["user_role"] as String? ?: return world.admin
        val services = strings(facts["user_services"]) + listOfNotNull(facts["user_service"] as String?)
        return world.user(role).also { world.assignTo(it, services) }
    }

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
                }
            }
            "the service is saved" -> {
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
            else -> {
                val target = addedTo.matchEntire(action)?.groupValues?.get(1)
                val name = openDetailsOf.matchEntire(action)?.groupValues?.get(1)
                when {
                    target != null -> addTo(target)
                    name != null -> {
                        val user = actor()
                        results["allowed"] = allowed(w.hospital.service(user, w.ensureService(name).id))
                    }
                    else -> throw AssertionError("tests/TaiAdapter.kt does not map the action \"$action\"")
                }
            }
        }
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
            val derogation = Arb.boolean().bind()
            val agreement = Arb.boolean().bind()
            mapOf(
                "service" to mapOf(
                    "code" to "C" + Arb.int(1..999).bind(),
                    "name" to Arb.element(serviceNames).bind(),
                    "night_period" to Arb.element(nightLabels).bind(),
                    "cadres" to Arb.list(Arb.element(cadreNames), 1..3).bind().distinct(),
                    "continuity_derogation" to derogation,
                    "comite_social_opinion" to (if (derogation) arbRecord.bind() else null),
                    "home_care" to Arb.boolean().bind(),
                    "annualised" to agreement,
                    "collective_agreement" to (if (agreement) arbRecord.bind() else null),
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
                w.done(w.hospital.createService(w.admin, w.baseDraft()))
                val establishment = w.done(w.hospital.hospitalConfiguration(w.admin)).establishmentId
                w.store.services().all { it.establishmentId == establishment }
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
            mapOf("establishment_category" to Arb.element(EstablishmentCategory.entries.map { it.code }).orNull().bind(), "user_role" to Arb.element(roles).bind())
        },
        holds = { f, _ ->
            hold { w ->
                val actor = w.user(f["user_role"] as String)
                val category = (f["establishment_category"] as String?)?.let { EstablishmentCategory.fromCode(it)!! }
                val outcome = w.hospital.saveHospitalConfiguration(actor, true, category)
                allowed(outcome) == (actor.role == Role.ADMIN) &&
                    (outcome !is Outcome.Done || w.store.hospitalConfiguration().category == category)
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
)
