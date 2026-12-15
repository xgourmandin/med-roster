// The tai adapter for F-001: maps the generated steps (tests/spec/) onto the
// real code in medroster.hospital. It holds no expected values: it sets up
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
     * Agents are written to the store directly: agent management (R-ACCESS-002)
     * is a later feature, so F-001 has no use case that creates them.
     */
    fun saveAgents(service: Service, agents: List<*>) {
        agents.forEachIndexed { i, a ->
            val name = if (a is Map<*, *>) a["name"] as String else a as String
            val team = (a as? Map<*, *>)?.get("team")?.let { Team.fromCode(it as String) ?: error("bad team $it") }
            val pattern = (a as? Map<*, *>)?.get("work_pattern")?.let { WorkPattern.fromCode(it as String) ?: error("bad pattern $it") }
            store.saveAgent(Agent("agent-$i-$name", name, team, pattern, service.id))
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

class F001Adapter : Adapter {
    private var world = World()
    private val facts = LinkedHashMap<String, Any?>()
    private val results = LinkedHashMap<String, Any?>()

    override fun reset() {
        world = World()
        facts.clear()
        results.clear()
    }

    override fun setContext(context: String) {
        // F-001 has a single context (fph_agent): nothing changes with it.
    }

    override fun set(key: String, value: Any?) {
        facts[key] = value
    }

    override fun get(key: String): Any? {
        if (!results.containsKey(key)) throw AssertionError("the action did not produce \"$key\"; results: $results")
        return results[key]
    }

    private fun actor(): User = world.user(facts["user_role"] as String).also { world.assignTo(it, strings(facts["user_services"])) }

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
                    results["agents_kept"] = kept.map { it.name }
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
            else -> {
                val name = openDetailsOf.matchEntire(action)?.groupValues?.get(1)
                    ?: throw AssertionError("tests/TaiAdapter.kt does not map the action \"$action\"")
                val user = actor()
                results["allowed"] = allowed(w.hospital.service(user, w.ensureService(name).id))
            }
        }
    }
}

val adapter: Adapter = F001Adapter()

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
)
