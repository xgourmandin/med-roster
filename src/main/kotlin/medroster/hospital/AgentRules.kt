package medroster.hospital

/** Why an agent cannot be saved or added. */
enum class AgentRejection(val code: String) {
    MISSING_FIRST_NAME("missing_first_name"),
    MISSING_LAST_NAME("missing_last_name"),
    MISSING_EMAIL("missing_email"),
    MISSING_CORPS("missing_corps"),
    INVALID_CORPS("invalid_corps"),
    DUPLICATE_EMAIL("duplicate_email"),
    AGENT_IN_ANOTHER_SERVICE("agent_in_another_service"),
}

sealed interface AgentValidated {
    /** The agent's facts, ready to save; the id and service are set by the caller. */
    data class Valid(val agent: (id: String, serviceId: String?) -> Agent) : AgentValidated
    data class Invalid(val rejection: AgentRejection) : AgentValidated
}

object AgentRules {
    /** The corps (type) an agent can have: nurse or nursing assistant, a fixed list. */
    // @rule R-AGENT-011
    val CORPS: Set<String> = setOf("infirmiers", "aides_soignants")

    /** Two emails are the same email whatever their letter case. */
    // @rule R-AGENT-007
    fun sameEmail(a: String, b: String): Boolean = a.trim().equals(b.trim(), ignoreCase = true)

    /**
     * Turns a draft into an agent, or says why it cannot be saved. [others] are
     * the other agents, for email uniqueness.
     */
    fun validate(draft: AgentDraft, others: Collection<Agent>): AgentValidated {
        // @rule R-AGENT-002 first name, last name and email are mandatory
        val firstName = draft.firstName?.trim().orEmpty()
        if (firstName.isEmpty()) return AgentValidated.Invalid(AgentRejection.MISSING_FIRST_NAME)
        val lastName = draft.lastName?.trim().orEmpty()
        if (lastName.isEmpty()) return AgentValidated.Invalid(AgentRejection.MISSING_LAST_NAME)
        val email = draft.email?.trim().orEmpty()
        if (email.isEmpty()) return AgentValidated.Invalid(AgentRejection.MISSING_EMAIL)

        // @rule R-AGENT-003 the email identifies the agent: unique among agents
        // @rule R-AGENT-007 regardless of letter case
        if (others.any { sameEmail(it.email, email) }) return AgentValidated.Invalid(AgentRejection.DUPLICATE_EMAIL)

        // @rule R-AGENT-002 the corps is mandatory too
        val corps = draft.corps?.trim().orEmpty()
        if (corps.isEmpty()) return AgentValidated.Invalid(AgentRejection.MISSING_CORPS)
        // @rule R-AGENT-011 one corps, from the fixed list
        if (corps !in CORPS) return AgentValidated.Invalid(AgentRejection.INVALID_CORPS)

        return AgentValidated.Valid { id, serviceId ->
            Agent(
                id = id,
                firstName = firstName,
                lastName = lastName,
                email = email,
                serviceId = serviceId,
                // @rule R-AGENT-002 dispositions are optional: full time by default, the others unset
                team = draft.team,
                workPattern = draft.workPattern,
                corps = corps,
                fullTime = draft.fullTime ?: true,
                status = draft.status,
                timeCountedInDays = draft.timeCountedInDays,
            )
        }
    }

    /** The agent's current facts as a draft, to apply a change to. */
    fun toDraft(agent: Agent) = AgentDraft(
        firstName = agent.firstName,
        lastName = agent.lastName,
        email = agent.email,
        team = agent.team,
        workPattern = agent.workPattern,
        corps = agent.corps,
        fullTime = agent.fullTime,
        status = agent.status,
        timeCountedInDays = agent.timeCountedInDays,
    )
}
