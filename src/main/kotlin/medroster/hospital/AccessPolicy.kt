package medroster.hospital

/** Who may see and change the hospital configuration and its services. */
object AccessPolicy {
    /** Only admins configure the hospital: create services, edit and delete any of them. */
    // @rule R-ACCESS-001
    // @rule R-ACCESS-003
    fun canConfigure(user: User): Boolean = user.role == Role.ADMIN

    /** Assigning or removing a service's cadres de santé is service configuration. */
    // @rule R-ACCESS-006
    fun canAssignCadres(user: User): Boolean = canConfigure(user)

    /** The establishment's facts are set in the hospital configuration, by an admin. */
    // @rule R-SERVICE-011
    fun canEditHospitalConfiguration(user: User): Boolean = user.role == Role.ADMIN

    /** Whether the user may list services at all. */
    // @rule R-ACCESS-005
    fun canListServices(user: User): Boolean = when (user.role) {
        Role.ADMIN, Role.CADRE_DE_SANTE -> true
        Role.AGENT -> false
    }

    /** Admins see every service; a cadre de santé only those they are responsible for; others none. */
    // @rule R-ACCESS-003
    // @rule R-ACCESS-005
    fun canView(user: User, service: Service): Boolean = when (user.role) {
        Role.ADMIN -> true
        Role.CADRE_DE_SANTE -> user.id in service.cadreIds
        Role.AGENT -> false
    }
}
