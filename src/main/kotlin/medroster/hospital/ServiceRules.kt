package medroster.hospital

/** Why a service cannot be saved. */
enum class ServiceRejection(val code: String) {
    MISSING_NAME("missing_name"),
    MISSING_CODE("missing_code"),
    NO_CADRE("no_cadre"),
    MISSING_NIGHT_PERIOD("missing_night_period"),
    DEROGATION_WITHOUT_COMITE_SOCIAL_OPINION("derogation_without_comite_social_opinion"),
    AGREEMENT_SETTING_WITHOUT_COLLECTIVE_AGREEMENT("agreement_setting_without_collective_agreement"),
    DUPLICATE_NAME("duplicate_name"),
    DUPLICATE_CODE("duplicate_code"),
}

sealed interface Validated {
    data class Valid(val service: Service) : Validated
    data class Invalid(val rejection: ServiceRejection) : Validated
}

object ServiceRules {
    /**
     * Turns a draft into a service, or says why it cannot be saved. [others] are
     * the establishment's other services, for uniqueness.
     */
    fun validate(id: String, draft: ServiceDraft, others: Collection<Service>): Validated {
        // @rule R-SERVICE-009 name, code, at least one cadre and the night period are mandatory
        val name = draft.name?.trim().orEmpty()
        if (name.isEmpty()) return Validated.Invalid(ServiceRejection.MISSING_NAME)
        val code = draft.code?.trim().orEmpty()
        if (code.isEmpty()) return Validated.Invalid(ServiceRejection.MISSING_CODE)
        val cadreIds = draft.cadreIds.orEmpty()
        if (cadreIds.isEmpty()) return Validated.Invalid(ServiceRejection.NO_CADRE)
        val nightPeriod = draft.nightPeriod ?: return Validated.Invalid(ServiceRejection.MISSING_NIGHT_PERIOD)

        // @rule R-SERVICE-009 an optional setting left empty is off
        val continuityDerogation = draft.continuityDerogation ?: false
        val discontinuousDerogation = draft.discontinuousDerogation ?: false
        val dailyRest11hAgreement = draft.dailyRest11hAgreement ?: false
        val annualised = draft.annualised ?: false

        // @rule R-SERVICE-003 derogations need the comité social's opinion on record
        if ((continuityDerogation || discontinuousDerogation) && draft.comiteSocialOpinion == null) {
            return Validated.Invalid(ServiceRejection.DEROGATION_WITHOUT_COMITE_SOCIAL_OPINION)
        }
        // @rule R-SERVICE-004 the 11 h rest agreement and annualisation need the collective agreement on record
        if ((dailyRest11hAgreement || annualised) && draft.collectiveAgreement == null) {
            return Validated.Invalid(ServiceRejection.AGREEMENT_SETTING_WITHOUT_COLLECTIVE_AGREEMENT)
        }

        // @rule R-SERVICE-005 name and code are each unique in the establishment
        // @rule R-SERVICE-012 regardless of letter case
        val rest = others.filter { it.id != id }
        if (rest.any { it.name.equals(name, ignoreCase = true) }) return Validated.Invalid(ServiceRejection.DUPLICATE_NAME)
        if (rest.any { it.code.equals(code, ignoreCase = true) }) return Validated.Invalid(ServiceRejection.DUPLICATE_CODE)

        return Validated.Valid(
            Service(
                id = id,
                // @rule R-SERVICE-008 every service belongs to the single establishment
                establishmentId = HospitalConfiguration.THE_ESTABLISHMENT,
                name = name,
                code = code,
                cadreIds = cadreIds,
                nightPeriod = nightPeriod,
                continuityDerogation = continuityDerogation,
                discontinuousDerogation = discontinuousDerogation,
                homeCare = draft.homeCare ?: false,
                comiteSocialOpinion = draft.comiteSocialOpinion,
                dailyRest11hAgreement = dailyRest11hAgreement,
                annualised = annualised,
                collectiveAgreement = draft.collectiveAgreement,
                chambreDeVeille = draft.chambreDeVeille ?: false,
                internatAllYear = draft.internatAllYear ?: false,
                oncallService = draft.oncallService,
            ),
        )
    }

    /** A saved service back as a draft, to apply a partial change to it. */
    fun toDraft(service: Service): ServiceDraft = ServiceDraft(
        name = service.name,
        code = service.code,
        cadreIds = service.cadreIds,
        nightPeriod = service.nightPeriod,
        continuityDerogation = service.continuityDerogation,
        discontinuousDerogation = service.discontinuousDerogation,
        homeCare = service.homeCare,
        comiteSocialOpinion = service.comiteSocialOpinion,
        dailyRest11hAgreement = service.dailyRest11hAgreement,
        annualised = service.annualised,
        collectiveAgreement = service.collectiveAgreement,
        chambreDeVeille = service.chambreDeVeille,
        internatAllYear = service.internatAllYear,
        oncallService = service.oncallService,
    )
}
