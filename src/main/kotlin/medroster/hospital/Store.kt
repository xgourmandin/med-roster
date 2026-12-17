package medroster.hospital

import java.util.UUID

/** Storage for the hospital configuration, services, agents and rosters. */
interface HospitalStore {
    /** Runs [block] atomically. */
    fun <T> transaction(block: () -> T): T

    fun newId(): String = UUID.randomUUID().toString()

    fun user(id: String): User?
    fun insertUser(user: User)
    /** The users with [role], for picking them in the configuration. */
    fun usersWithRole(role: Role): List<User>

    fun hospitalConfiguration(): HospitalConfiguration
    fun saveHospitalConfiguration(configuration: HospitalConfiguration)

    fun services(): List<Service>
    fun service(id: String): Service?
    fun insertService(service: Service)
    fun updateService(service: Service)
    fun deleteService(id: String)

    fun agents(): List<Agent>
    fun agent(id: String): Agent?
    fun agentsOfService(serviceId: String): List<Agent>
    fun saveAgent(agent: Agent)

    /** The service's shift types, in the order they were saved. */
    fun shiftTypesOfService(serviceId: String): List<ShiftType>
    /** Replaces all the service's shift types (and their staffing) with [shiftTypes]. */
    fun replaceShiftTypes(serviceId: String, shiftTypes: List<ShiftType>)

    /** The service's work cycle, if it has one. */
    fun cycleOfService(serviceId: String): Cycle?
    /** Inserts or replaces the service's cycle, with its assignments. */
    fun saveCycle(cycle: Cycle)
    fun deleteCycle(serviceId: String)

    fun rostersOfService(serviceId: String): List<Roster>
    fun insertRoster(roster: Roster)
    fun deleteRosters(ids: Collection<String>)
}

/** In-memory store, for tests and local runs without a database. */
class InMemoryHospitalStore : HospitalStore {
    private val users = LinkedHashMap<String, User>()
    private var configuration = HospitalConfiguration()
    private val services = LinkedHashMap<String, Service>()
    private val agents = LinkedHashMap<String, Agent>()
    private val rosters = LinkedHashMap<String, Roster>()
    private val shiftTypes = LinkedHashMap<String, List<ShiftType>>()
    private val cycles = LinkedHashMap<String, Cycle>()

    fun addUser(user: User) {
        users[user.id] = user
    }

    @Synchronized
    override fun <T> transaction(block: () -> T): T = block()

    override fun user(id: String): User? = users[id]
    override fun insertUser(user: User) = addUser(user)
    override fun usersWithRole(role: Role): List<User> = users.values.filter { it.role == role }

    override fun hospitalConfiguration(): HospitalConfiguration = configuration
    override fun saveHospitalConfiguration(configuration: HospitalConfiguration) {
        this.configuration = configuration
    }

    override fun services(): List<Service> = services.values.toList()
    override fun service(id: String): Service? = services[id]
    override fun insertService(service: Service) {
        services[service.id] = service
    }
    override fun updateService(service: Service) {
        services[service.id] = service
    }
    override fun deleteService(id: String) {
        services.remove(id)
        shiftTypes.remove(id)
        cycles.remove(id)
    }

    override fun agents(): List<Agent> = agents.values.toList()
    override fun agent(id: String): Agent? = agents[id]
    override fun agentsOfService(serviceId: String): List<Agent> = agents.values.filter { it.serviceId == serviceId }
    override fun saveAgent(agent: Agent) {
        agents[agent.id] = agent
    }

    override fun shiftTypesOfService(serviceId: String): List<ShiftType> = shiftTypes[serviceId].orEmpty()
    override fun replaceShiftTypes(serviceId: String, shiftTypes: List<ShiftType>) {
        this.shiftTypes[serviceId] = shiftTypes.toList()
    }

    override fun cycleOfService(serviceId: String): Cycle? = cycles[serviceId]
    override fun saveCycle(cycle: Cycle) {
        cycles[cycle.serviceId] = cycle
    }
    override fun deleteCycle(serviceId: String) {
        cycles.remove(serviceId)
    }

    override fun rostersOfService(serviceId: String): List<Roster> = rosters.values.filter { it.serviceId == serviceId }
    override fun insertRoster(roster: Roster) {
        rosters[roster.id] = roster
    }
    override fun deleteRosters(ids: Collection<String>) {
        ids.forEach { rosters.remove(it) }
    }
}
