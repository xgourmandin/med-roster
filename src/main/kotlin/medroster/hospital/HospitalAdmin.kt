package medroster.hospital

import java.time.YearMonth

/** The result of a use case: done, refused to this user, or rejected as invalid. */
sealed interface Outcome<out T> {
    data class Done<T>(val value: T) : Outcome<T>
    data object Forbidden : Outcome<Nothing>
    data object NotFound : Outcome<Nothing>
    data class Rejected(val reason: String) : Outcome<Nothing>
}

/** Use cases of the hospital and service configuration (feature F-001). */
class HospitalAdmin(private val store: HospitalStore) {

    // --- Hospital configuration ---------------------------------------------

    fun hospitalConfiguration(actor: User): Outcome<HospitalConfiguration> =
        if (AccessPolicy.canEditHospitalConfiguration(actor)) Outcome.Done(store.hospitalConfiguration())
        else Outcome.Forbidden

    /** Sets the establishment's own facts. */
    // @rule R-SERVICE-011
    fun saveHospitalConfiguration(
        actor: User,
        artL5Establishment: Boolean,
        category: EstablishmentCategory?,
    ): Outcome<HospitalConfiguration> {
        if (!AccessPolicy.canEditHospitalConfiguration(actor)) return Outcome.Forbidden
        return store.transaction {
            val updated = store.hospitalConfiguration().copy(
                artL5Establishment = artL5Establishment,
                category = category,
            )
            store.saveHospitalConfiguration(updated)
            Outcome.Done(updated)
        }
    }

    // --- Services ------------------------------------------------------------

    // @rule R-ACCESS-005
    fun listServices(actor: User): Outcome<List<Service>> {
        if (!AccessPolicy.canListServices(actor)) return Outcome.Forbidden
        return Outcome.Done(store.services().filter { AccessPolicy.canView(actor, it) })
    }

    // @rule R-ACCESS-003
    // @rule R-ACCESS-005
    fun service(actor: User, id: String): Outcome<Service> {
        val service = store.service(id) ?: return if (AccessPolicy.canConfigure(actor)) Outcome.NotFound else Outcome.Forbidden
        return if (AccessPolicy.canView(actor, service)) Outcome.Done(service) else Outcome.Forbidden
    }

    // @rule R-ACCESS-001
    fun createService(actor: User, draft: ServiceDraft): Outcome<Service> {
        if (!AccessPolicy.canConfigure(actor)) return Outcome.Forbidden
        if (!onlyCadres(draft)) return Outcome.Rejected("not_a_cadre_de_sante")
        return store.transaction {
            when (val v = ServiceRules.validate(store.newId(), draft, store.services())) {
                is Validated.Invalid -> Outcome.Rejected(v.rejection.code)
                is Validated.Valid -> {
                    store.insertService(v.service)
                    Outcome.Done(v.service)
                }
            }
        }
    }

    companion object {
        const val SERVICE_HAS_A_CYCLE = "service_has_a_cycle"
    }

    /** Replaces a service's details with [change] applied to them. */
    // @rule R-ACCESS-001
    // @rule R-ACCESS-003
    fun updateService(actor: User, id: String, change: (ServiceDraft) -> ServiceDraft): Outcome<Service> {
        if (!AccessPolicy.canConfigure(actor)) return Outcome.Forbidden
        return store.transaction {
            val current = store.service(id) ?: return@transaction Outcome.NotFound
            val draft = change(ServiceRules.toDraft(current))
            if (!onlyCadres(draft)) return@transaction Outcome.Rejected("not_a_cadre_de_sante")
            // @rule R-CYCLE-028 a service with a cycle is made annualised only once its cycle is deleted
            if (draft.annualised == true && !current.annualised && store.cycleOfService(id) != null) {
                return@transaction Outcome.Rejected(SERVICE_HAS_A_CYCLE)
            }
            when (val v = ServiceRules.validate(id, draft, store.services())) {
                is Validated.Invalid -> Outcome.Rejected(v.rejection.code)
                is Validated.Valid -> {
                    store.updateService(v.service)
                    Outcome.Done(v.service)
                }
            }
        }
    }

    /**
     * Sets a service's night period. Rosters already computed keep the night
     * period they were computed with.
     */
    // @rule R-EFFECTIVE-007
    // @rule R-SERVICE-007
    fun setNightPeriod(actor: User, id: String, label: String): Outcome<Service> {
        val period = NightPeriod.parse(label)
        if (!AccessPolicy.canConfigure(actor)) return Outcome.Forbidden
        if (period == null) return Outcome.Rejected("invalid_night_period")
        return updateService(actor, id) { it.copy(nightPeriod = period) }
    }

    /**
     * The users with the cadre de santé role, among whom an admin picks the
     * cadres responsible for a service.
     */
    // @rule R-ACCESS-006 picking a service's cadres is service configuration, done by an admin
    fun cadresDeSante(actor: User): Outcome<List<User>> {
        if (!AccessPolicy.canAssignCadres(actor)) return Outcome.Forbidden
        return Outcome.Done(store.usersWithRole(Role.CADRE_DE_SANTE))
    }

    // @rule R-ACCESS-004
    // @rule R-ACCESS-006
    fun assignCadre(actor: User, serviceId: String, cadreId: String): Outcome<Service> {
        if (!AccessPolicy.canAssignCadres(actor)) return Outcome.Forbidden
        return updateService(actor, serviceId) { it.copy(cadreIds = it.cadreIds.orEmpty() + cadreId) }
    }

    // @rule R-ACCESS-006
    fun removeCadre(actor: User, serviceId: String, cadreId: String): Outcome<Service> {
        if (!AccessPolicy.canAssignCadres(actor)) return Outcome.Forbidden
        return updateService(actor, serviceId) { it.copy(cadreIds = it.cadreIds.orEmpty() - cadreId) }
    }

    /**
     * Deletes a service once the admin confirmed it: its rosters go with it, its
     * agents stay, without a service, to be moved to another service later.
     */
    // @rule R-SERVICE-006
    fun deleteService(actor: User, id: String, confirmed: Boolean): Outcome<ServiceDeletion> {
        if (!AccessPolicy.canConfigure(actor)) return Outcome.Forbidden
        if (!confirmed) return Outcome.Rejected("confirmation_required")
        return store.transaction {
            store.service(id) ?: return@transaction Outcome.NotFound
            val rosters = store.rostersOfService(id)
            store.deleteRosters(rosters.map { it.id })
            val agents = store.agentsOfService(id).map { it.copy(serviceId = null) }
            agents.forEach(store::saveAgent)
            store.deleteService(id)
            Outcome.Done(ServiceDeletion(id, rosters, agents))
        }
    }

    /** The users named as a service's cadres de santé must have that role. */
    // @rule R-ACCESS-004
    private fun onlyCadres(draft: ServiceDraft): Boolean =
        draft.cadreIds.orEmpty().all { store.user(it)?.role == Role.CADRE_DE_SANTE }

    // --- Rosters (only what the service configuration needs) ----------------

    /** The night period the next roster computed for the service will use. */
    // @rule R-SERVICE-007
    fun nightPeriodForNextRoster(serviceId: String): NightPeriod? = store.service(serviceId)?.nightPeriod

    /** The agents the next roster computed for the service will include: its agents now. */
    // @rule R-AGENT-008
    fun agentsForNextRoster(serviceId: String): List<Agent> = store.agentsOfService(serviceId)

    /** The shift types the next roster computed for the service will use: its shift types now. */
    // @rule R-SHIFT-013
    fun shiftTypesForNextRoster(serviceId: String): List<ShiftType> = store.shiftTypesOfService(serviceId)

    /** Records a computed roster with the service's night period, agents and shift types at that time. */
    // @rule R-SERVICE-007
    // @rule R-AGENT-008
    // @rule R-SHIFT-013
    // @rule R-CYCLE-014 with the service's cycle at that time
    fun recordComputedRoster(serviceId: String, period: YearMonth): Roster? {
        val nightPeriod = nightPeriodForNextRoster(serviceId) ?: return null
        val agentIds = agentsForNextRoster(serviceId).map { it.id }.toSet()
        val roster = Roster(store.newId(), serviceId, period, nightPeriod, agentIds, shiftTypesForNextRoster(serviceId), store.cycleOfService(serviceId))
        store.insertRoster(roster)
        return roster
    }
}
