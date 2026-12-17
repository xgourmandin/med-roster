package medroster.hospital

/**
 * Creates the sign-in account of a new agent and returns its user id, or null
 * when the account could not be created.
 */
// @rule R-AGENT-006
fun interface AgentAccounts {
    fun create(email: String, firstName: String, lastName: String): String?
}

/** What adding an agent to a service did. */
data class AgentAdded(
    val agent: Agent,
    /** A new agent was created (rather than an existing one put in the service). */
    val created: Boolean,
    /** Something changed: false when the agent already was in the service. */
    val changed: Boolean,
)

/** Use cases of the agents of a service (feature F-002). */
class AgentManagement(private val store: HospitalStore, private val accounts: AgentAccounts) {

    /** The service, if it exists and the user may add agents to it. */
    private fun serviceToAddTo(actor: User, serviceId: String): Outcome<Service> {
        val service = store.service(serviceId)
            ?: return if (actor.role == Role.ADMIN) Outcome.NotFound else Outcome.Forbidden
        // @rule R-ACCESS-007
        return if (AccessPolicy.canAddAgentsTo(actor, service)) Outcome.Done(service) else Outcome.Forbidden
    }

    /** The agents of a service, for the people who manage them. */
    // @rule R-ACCESS-002
    fun agentsOfService(actor: User, serviceId: String): Outcome<List<Agent>> =
        when (val s = serviceToAddTo(actor, serviceId)) {
            is Outcome.Done -> Outcome.Done(store.agentsOfService(serviceId))
            else -> s.refusal()
        }

    /**
     * Creates a new agent in the service, with their sign-in account (role
     * agent). Rosters already computed for the service do not change.
     */
    // @rule R-AGENT-005 a new agent
    // @rule R-AGENT-006
    // @rule R-AGENT-008
    fun createAgent(actor: User, serviceId: String, draft: AgentDraft): Outcome<AgentAdded> {
        val service = when (val s = serviceToAddTo(actor, serviceId)) {
            is Outcome.Done -> s.value
            else -> return s.refusal()
        }
        return store.transaction {
            when (val v = AgentRules.validate(draft, store.agents())) {
                is AgentValidated.Invalid -> Outcome.Rejected(v.rejection.code)
                is AgentValidated.Valid -> {
                    val agent = v.agent("pending", service.id)
                    // @rule R-AGENT-006 every agent is a user with the agent role, signing in with their email
                    val userId = accounts.create(agent.email, agent.firstName, agent.lastName)
                        ?: return@transaction Outcome.Rejected("account_creation_failed")
                    store.insertUser(User(userId, Role.AGENT, agent.email))
                    val saved = agent.copy(id = userId)
                    store.saveAgent(saved)
                    Outcome.Done(AgentAdded(saved, created = true, changed = true))
                }
            }
        }
    }

    /**
     * Puts an existing agent, found by email, in the service. An agent without
     * a service can be taken by anyone who may add agents to the service; an
     * agent of another service only by an admin, who transfers them.
     */
    // @rule R-AGENT-005 an existing agent without a service
    // @rule R-AGENT-008
    fun addExistingAgent(actor: User, serviceId: String, email: String): Outcome<AgentAdded> {
        val service = when (val s = serviceToAddTo(actor, serviceId)) {
            is Outcome.Done -> s.value
            else -> return s.refusal()
        }
        return store.transaction {
            // @rule R-AGENT-003 @rule R-AGENT-007 the email identifies the agent, whatever its case
            val agent = store.agents().firstOrNull { AgentRules.sameEmail(it.email, email) }
                ?: return@transaction Outcome.NotFound
            when {
                // @rule R-AGENT-010 already in the service: nothing to do
                agent.serviceId == service.id -> Outcome.Done(AgentAdded(agent, created = false, changed = false))
                // @rule R-AGENT-005 @rule R-AGENT-004 an agent without a service joins this one
                agent.serviceId == null -> move(agent, service)
                // @rule R-AGENT-009 only an admin transfers an agent from another service
                AccessPolicy.canTransferAgents(actor) -> move(agent, service)
                else -> Outcome.Rejected(AgentRejection.AGENT_IN_ANOTHER_SERVICE.code)
            }
        }
    }

    /**
     * The existing agents the user could add to the service, to suggest when
     * adding one: agents without a service, and for an admin also the agents
     * of other services. Agents already in the service are left out.
     */
    // @rule R-AGENT-012
    fun agentSuggestions(actor: User, serviceId: String): Outcome<List<Agent>> {
        // @rule R-ACCESS-007 only the people who may add agents to the service
        val service = when (val s = serviceToAddTo(actor, serviceId)) {
            is Outcome.Done -> s.value
            else -> return s.refusal()
        }
        return Outcome.Done(
            store.agents()
                .filter { it.serviceId == null || (it.serviceId != service.id && AccessPolicy.canTransferAgents(actor)) }
                .sortedWith(compareBy({ it.lastName.lowercase() }, { it.firstName.lowercase() }, { it.email.lowercase() })),
        )
    }

    // @rule R-AGENT-004 the agent leaves any previous service
    private fun move(agent: Agent, service: Service): Outcome<AgentAdded> {
        val moved = agent.copy(serviceId = service.id)
        store.saveAgent(moved)
        return Outcome.Done(AgentAdded(moved, created = false, changed = true))
    }

    /**
     * Changes an agent's name and work dispositions. The email is the agent's
     * sign-in identity and the service changes only by adding the agent to
     * another one: neither changes here.
     */
    // @rule R-ACCESS-001
    // @rule R-ACCESS-002
    fun updateAgent(actor: User, agentId: String, change: (AgentDraft) -> AgentDraft): Outcome<Agent> =
        store.transaction {
            val agent = store.agent(agentId)
                ?: return@transaction if (actor.role == Role.ADMIN) Outcome.NotFound else Outcome.Forbidden
            val service = agent.serviceId?.let(store::service)
            if (!AccessPolicy.canManageAgent(actor, service)) return@transaction Outcome.Forbidden
            val draft = change(AgentRules.toDraft(agent)).copy(email = agent.email)
            when (val v = AgentRules.validate(draft, store.agents().filter { it.id != agent.id })) {
                is AgentValidated.Invalid -> Outcome.Rejected(v.rejection.code)
                is AgentValidated.Valid -> {
                    val saved = v.agent(agent.id, agent.serviceId)
                    store.saveAgent(saved)
                    Outcome.Done(saved)
                }
            }
        }

    private fun Outcome<*>.refusal(): Outcome<Nothing> = when (this) {
        is Outcome.Done -> error("not a refusal")
        Outcome.Forbidden -> Outcome.Forbidden
        Outcome.NotFound -> Outcome.NotFound
        is Outcome.Rejected -> this
    }
}

/** Accounts without an identity provider, for tests and local runs: a new user id per agent. */
class LocalAgentAccounts : AgentAccounts {
    override fun create(email: String, firstName: String, lastName: String): String = java.util.UUID.randomUUID().toString()
}
