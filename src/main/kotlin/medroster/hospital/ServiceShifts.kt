package medroster.hospital

import java.time.LocalDate
import kotlin.random.Random

/** Use cases of a service's shift types and staffing requirement (feature F-003). */
class ServiceShifts(private val store: HospitalStore, private val random: Random = Random.Default) {

    /** The service, if it exists and the user may configure its shifts. */
    // @rule R-ACCESS-008
    private fun serviceToConfigure(actor: User, serviceId: String): Outcome<Service> {
        val service = store.service(serviceId)
            ?: return if (actor.role == Role.ADMIN) Outcome.NotFound else Outcome.Forbidden
        return if (AccessPolicy.canConfigureShifts(actor, service)) Outcome.Done(service) else Outcome.Forbidden
    }

    /** The service's shift types, for the people who configure them. */
    // @rule R-ACCESS-008
    fun shiftTypes(actor: User, serviceId: String): Outcome<List<ShiftType>> =
        when (val s = serviceToConfigure(actor, serviceId)) {
            is Outcome.Done -> Outcome.Done(store.shiftTypesOfService(serviceId))
            else -> s.refusal()
        }

    /** Whether each shift type is a day or a night shift, from the service's night period. */
    // @rule R-SHIFT-007
    // @rule R-SHIFT-016
    fun kinds(actor: User, serviceId: String): Outcome<Map<String, ShiftKind>> =
        when (val s = serviceToConfigure(actor, serviceId)) {
            is Outcome.Done -> Outcome.Done(
                store.shiftTypesOfService(serviceId).associate { it.id to ShiftRules.kind(it.times, s.value.nightPeriod) },
            )
            else -> s.refusal()
        }

    /**
     * Replaces all the service's shift types, with their staffing. A service
     * may have none. Rosters already computed keep the shift types they were
     * computed with.
     */
    // @rule R-SHIFT-001 configured per service
    // @rule R-SHIFT-009 a service may have no shift type
    // @rule R-SHIFT-013 rosters already computed are not changed
    fun saveShiftTypes(actor: User, serviceId: String, drafts: List<ShiftTypeDraft>): Outcome<List<ShiftType>> {
        val service = when (val s = serviceToConfigure(actor, serviceId)) {
            is Outcome.Done -> s.value
            else -> return s.refusal()
        }
        return store.transaction {
            when (val v = ShiftRules.validate(service, drafts, store::newId, random)) {
                is ShiftsValidated.Invalid -> Outcome.Rejected(v.rejection.code)
                is ShiftsValidated.Valid -> {
                    store.replaceShiftTypes(service.id, v.shiftTypes)
                    Outcome.Done(v.shiftTypes)
                }
            }
        }
    }

    /** Adds a shift type to the service, checked with its other shift types. */
    fun addShiftType(actor: User, serviceId: String, draft: ShiftTypeDraft): Outcome<ShiftType> =
        change(actor, serviceId) { current -> current + draft.copy(id = null) }
            .map { saved -> saved.last() }

    /** Changes one shift type of the service. */
    fun updateShiftType(actor: User, serviceId: String, shiftTypeId: String, change: (ShiftTypeDraft) -> ShiftTypeDraft): Outcome<ShiftType> {
        var found = false
        return change(actor, serviceId) { current ->
            current.map { if (it.id == shiftTypeId) change(it).copy(id = shiftTypeId).also { found = true } else it }
        }.let { if (it is Outcome.Done && !found) Outcome.NotFound else it }
            .map { saved -> saved.single { it.id == shiftTypeId } }
    }

    /** Sets the staffing requirement of one shift type of the service. */
    // @rule R-SHIFT-002
    fun setStaffing(actor: User, serviceId: String, shiftTypeId: String, staffing: StaffingDraft): Outcome<ShiftType> =
        updateShiftType(actor, serviceId, shiftTypeId) { it.copy(staffing = staffing) }

    /** Deletes one shift type of the service; rosters already computed keep it. */
    // @rule R-SHIFT-013
    fun deleteShiftType(actor: User, serviceId: String, shiftTypeId: String): Outcome<List<ShiftType>> {
        var found = false
        return change(actor, serviceId) { current ->
            found = current.any { it.id == shiftTypeId }
            current.filter { it.id != shiftTypeId }
        }.let { if (it is Outcome.Done && !found) Outcome.NotFound else it }
    }

    private fun change(actor: User, serviceId: String, edit: (List<ShiftTypeDraft>) -> List<ShiftTypeDraft>): Outcome<List<ShiftType>> =
        store.transaction {
            when (val s = serviceToConfigure(actor, serviceId)) {
                is Outcome.Done -> saveShiftTypes(actor, serviceId, edit(store.shiftTypesOfService(serviceId).map { it.toDraft() }))
                else -> s.refusal()
            }
        }

    /** The number of agents of each corps each shift type requires on that date, by shift type code. */
    // @rule R-SHIFT-012 weekday or weekend
    // @rule R-SHIFT-018 public holidays have no requirement of their own
    fun staffingOn(serviceId: String, date: LocalDate): Map<String, Map<String, Int>> =
        store.shiftTypesOfService(serviceId).associate { it.code to it.staffing.on(date) }

    /** Whether the agent may work that shift type of the service, given the agent's team. */
    // @rule R-SHIFT-010
    // @rule R-SHIFT-017
    fun mayWork(agent: Agent, shiftType: ShiftType, service: Service): Boolean =
        ShiftRules.mayWork(agent.team, ShiftRules.kind(shiftType.times, service.nightPeriod))

    private fun <T, R> Outcome<T>.map(f: (T) -> R): Outcome<R> = when (this) {
        is Outcome.Done -> Outcome.Done(f(value))
        Outcome.Forbidden -> Outcome.Forbidden
        Outcome.NotFound -> Outcome.NotFound
        is Outcome.Rejected -> this
    }

    private fun Outcome<*>.refusal(): Outcome<Nothing> = when (this) {
        is Outcome.Done -> error("not a refusal")
        Outcome.Forbidden -> Outcome.Forbidden
        Outcome.NotFound -> Outcome.NotFound
        is Outcome.Rejected -> this
    }
}
