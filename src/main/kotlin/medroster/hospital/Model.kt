package medroster.hospital

import java.time.LocalDate
import java.time.YearMonth

/** Application roles. */
enum class Role(val code: String) {
    ADMIN("admin"),
    CADRE_DE_SANTE("cadre_de_sante"),
    AGENT("agent");

    companion object {
        fun fromCode(code: String): Role? = entries.firstOrNull { it.code == code }
    }
}

/** A user of the application. Agents sign in with their email. */
data class User(val id: String, val role: Role, val email: String? = null, val displayName: String? = null)

/**
 * The night period a service counts its shifts' night hours against.
 */
// @rule R-EFFECTIVE-007
enum class NightPeriod(val label: String, val startMinute: Int, val endMinute: Int) {
    FROM_21_TO_06("21:00-06:00", 21 * 60, 6 * 60),
    FROM_22_TO_07("22:00-07:00", 22 * 60, 7 * 60);

    companion object {
        // @rule R-EFFECTIVE-007
        val DEFAULT = FROM_21_TO_06

        /** Only the two allowed values parse; anything else is null. */
        // @rule R-EFFECTIVE-007
        fun parse(label: String): NightPeriod? = entries.firstOrNull { it.label == label }
    }
}

/** A formal record (comité social opinion, collective agreement): its date and reference. */
data class FormalRecord(val date: LocalDate, val reference: String)

/** The on-call type of a service that changes the work-time rules. */
enum class OncallService(val code: String) {
    PRELEVEMENT_TRANSPLANTATION("prelevement_transplantation");

    companion object {
        fun fromCode(code: String): OncallService? = entries.firstOrNull { it.code == code }
    }
}

/** Category of an art. L5 CGFP establishment, when it is one of 4°, 5° or 6°. */
enum class EstablishmentCategory(val code: String) {
    L5_4("L5_4"),
    L5_5("L5_5"),
    L5_6("L5_6");

    companion object {
        fun fromCode(code: String): EstablishmentCategory? = entries.firstOrNull { it.code == code }
    }
}

/**
 * The details of a service as entered by an admin. Every field may be missing:
 * [ServiceRules.validate] decides what is required.
 */
// @rule R-SERVICE-001
data class ServiceDraft(
    val name: String? = null,
    val code: String? = null,
    val cadreIds: Set<String>? = null,
    val nightPeriod: NightPeriod? = null,
    val continuityDerogation: Boolean? = null,
    val discontinuousDerogation: Boolean? = null,
    val homeCare: Boolean? = null,
    val comiteSocialOpinion: FormalRecord? = null,
    val dailyRest11hAgreement: Boolean? = null,
    val annualised: Boolean? = null,
    val collectiveAgreement: FormalRecord? = null,
    val chambreDeVeille: Boolean? = null,
    val internatAllYear: Boolean? = null,
    val oncallService: OncallService? = null,
)

/**
 * A saved hospital service: the details later needed to compute its rosters.
 * The day/night team and the work pattern are not here: they belong to each agent.
 */
// @rule R-SERVICE-001
// @rule R-SERVICE-002
// @rule R-SERVICE-010
data class Service(
    val id: String,
    // @rule R-SERVICE-008
    val establishmentId: String,
    val name: String,
    val code: String,
    // @rule R-ACCESS-004
    val cadreIds: Set<String>,
    val nightPeriod: NightPeriod,
    // @rule R-SERVICE-003
    val continuityDerogation: Boolean,
    val discontinuousDerogation: Boolean,
    val homeCare: Boolean,
    val comiteSocialOpinion: FormalRecord?,
    // @rule R-SERVICE-004
    val dailyRest11hAgreement: Boolean,
    val annualised: Boolean,
    val collectiveAgreement: FormalRecord?,
    val chambreDeVeille: Boolean,
    val internatAllYear: Boolean,
    val oncallService: OncallService?,
) {
    /** The recorded details by field name, in the order the service record lists them. */
    // @rule R-SERVICE-001
    fun details(): Map<String, Any?> = linkedMapOf(
        "name" to name,
        "code" to code,
        "cadres_de_sante" to cadreIds,
        "night_period" to nightPeriod,
        "continuity_derogation" to continuityDerogation,
        "discontinuous_derogation" to discontinuousDerogation,
        "home_care" to homeCare,
        "comite_social_opinion" to comiteSocialOpinion,
        "daily_rest_11h_agreement" to dailyRest11hAgreement,
        "annualised" to annualised,
        "collective_agreement" to collectiveAgreement,
        "chambre_de_veille" to chambreDeVeille,
        "internat_all_year" to internatAllYear,
        "oncall_service" to oncallService,
    )
}

enum class Team(val code: String) {
    JOUR("jour"),
    NUIT("nuit"),
    JOUR_ET_NUIT("jour_et_nuit");

    companion object {
        fun fromCode(code: String): Team? = entries.firstOrNull { it.code == code }
    }
}

enum class WorkPattern(val code: String) {
    CONTINU("continu"),
    DISCONTINU("discontinu");

    companion object {
        fun fromCode(code: String): WorkPattern? = entries.firstOrNull { it.code == code }
    }
}

/** Special statuses of an agent that change the work-time rules. */
enum class AgentStatus(val code: String) {
    MI_TEMPS_THERAPEUTIQUE("mi_temps_therapeutique"),
    TEMPS_PARTIEL_L612_3("temps_partiel_L612_3");

    companion object {
        fun fromCode(code: String): AgentStatus? = entries.firstOrNull { it.code == code }
    }
}

/**
 * An agent as entered when they are added or edited. Every field may be
 * missing: [AgentRules.validate] decides what is required.
 */
// @rule R-AGENT-001
data class AgentDraft(
    val firstName: String? = null,
    val lastName: String? = null,
    val email: String? = null,
    val team: Team? = null,
    val workPattern: WorkPattern? = null,
    val corps: String? = null,
    val fullTime: Boolean? = null,
    val status: AgentStatus? = null,
    val timeCountedInDays: Boolean? = null,
)

/**
 * An agent: who they are, and the work dispositions later needed to compute
 * rosters. The team and work pattern are the agent's own, not the service's.
 * The id is also the id of the agent's application user (role agent).
 * A null service means the agent has no service.
 */
// @rule R-AGENT-001
// @rule R-AGENT-004
// @rule R-AGENT-006
// @rule R-SERVICE-002
// @rule R-SERVICE-010
data class Agent(
    val id: String,
    val firstName: String,
    val lastName: String,
    val email: String,
    // @rule R-AGENT-004 at most one service at a time
    val serviceId: String?,
    val team: Team? = null,
    val workPattern: WorkPattern? = null,
    val corps: String? = null,
    // @rule R-AGENT-002 full time by default
    val fullTime: Boolean = true,
    val status: AgentStatus? = null,
    val timeCountedInDays: Boolean? = null,
) {
    /** The recorded facts by field name, in the order the agent record lists them. */
    // @rule R-AGENT-001
    fun details(): Map<String, Any?> = linkedMapOf(
        "first_name" to firstName,
        "last_name" to lastName,
        "email" to email,
        "service" to serviceId,
        "team" to team,
        "work_pattern" to workPattern,
        "corps" to corps,
        "full_time" to fullTime,
        "agent_status" to status,
        "time_counted_in_days" to timeCountedInDays,
    )
}

/**
 * A roster already computed for a service, with the night period and the
 * agents it was computed with.
 */
// @rule R-SERVICE-007
// @rule R-AGENT-008
// @rule R-SHIFT-013 and the shift types it was computed with
// @rule R-CYCLE-014 and the cycle it was computed from
data class Roster(
    val id: String,
    val serviceId: String,
    val period: YearMonth,
    val nightPeriod: NightPeriod,
    val agentIds: Set<String> = emptySet(),
    val shiftTypes: List<ShiftType> = emptyList(),
    val cycle: Cycle? = null,
)

/** The hospital configuration: the single establishment's own facts. */
// @rule R-SERVICE-008
// @rule R-SERVICE-011
data class HospitalConfiguration(
    val establishmentId: String = THE_ESTABLISHMENT,
    val artL5Establishment: Boolean = true,
    val category: EstablishmentCategory? = null,
) {
    companion object {
        /** The application manages exactly one establishment. */
        // @rule R-SERVICE-008
        const val THE_ESTABLISHMENT = "the_establishment"
    }
}

/** What happened when a service was deleted. */
data class ServiceDeletion(
    val serviceId: String,
    val rostersDeleted: List<Roster>,
    val agentsUnassigned: List<Agent>,
)
