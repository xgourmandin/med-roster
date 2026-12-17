package medroster.api

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import medroster.hospital.EstablishmentCategory
import medroster.hospital.FormalRecord
import medroster.hospital.HospitalAdmin
import medroster.hospital.HospitalConfiguration
import medroster.hospital.NightPeriod
import medroster.hospital.OncallService
import medroster.hospital.Outcome
import medroster.hospital.Service
import medroster.hospital.ServiceDraft
import medroster.hospital.ServiceDeletion
import medroster.hospital.User

@Serializable
data class RecordDto(val date: String, val reference: String)

/** A service as sent by clients. On PATCH, a missing field keeps its value. */
@Serializable
data class ServiceDto(
    val id: String? = null,
    val establishmentId: String? = null,
    val name: String? = null,
    val code: String? = null,
    val cadreIds: List<String>? = null,
    val nightPeriod: String? = null,
    val continuityDerogation: Boolean? = null,
    val discontinuousDerogation: Boolean? = null,
    val homeCare: Boolean? = null,
    val comiteSocialOpinion: RecordDto? = null,
    val dailyRest11hAgreement: Boolean? = null,
    val annualised: Boolean? = null,
    val collectiveAgreement: RecordDto? = null,
    val chambreDeVeille: Boolean? = null,
    val internatAllYear: Boolean? = null,
    val oncallService: String? = null,
)

@Serializable
data class HospitalDto(val establishmentId: String? = null, val artL5Establishment: Boolean = true, val category: String? = null)

/** A user who can be named as a service's cadre de santé. */
@Serializable
data class CadreDto(val id: String, val displayName: String? = null, val email: String? = null)

@Serializable
data class NightPeriodDto(val nightPeriod: String)

@Serializable
data class DeletionDto(val serviceId: String, val rostersDeleted: List<String>, val agentsUnassigned: List<String>)

@Serializable
data class ErrorDto(val error: String)

class BadRequest(message: String) : RuntimeException(message)

private fun RecordDto.toRecord() = FormalRecord(
    runCatching { LocalDate.parse(date) }.getOrElse { throw BadRequest("bad date $date") },
    reference,
)

private fun FormalRecord.toDto() = RecordDto(date.toString(), reference)

// @rule R-EFFECTIVE-007 only the two allowed night periods are accepted
private fun nightPeriod(label: String) = NightPeriod.parse(label) ?: throw BadRequest("bad night period $label")

/**
 * Overlays the fields the client sent on [base]. A field sent as null clears it
 * (an optional setting cleared is off); a field not sent keeps its value.
 */
fun ServiceDto.applyTo(base: ServiceDraft, sent: Set<String>): ServiceDraft {
    fun <T> pick(key: String, value: T, old: T): T = if (key in sent) value else old
    return base.copy(
        name = pick("name", name, base.name),
        code = pick("code", code, base.code),
        cadreIds = pick("cadreIds", cadreIds?.toSet(), base.cadreIds),
        nightPeriod = pick("nightPeriod", nightPeriod?.let(::nightPeriod), base.nightPeriod),
        continuityDerogation = pick("continuityDerogation", continuityDerogation, base.continuityDerogation),
        discontinuousDerogation = pick("discontinuousDerogation", discontinuousDerogation, base.discontinuousDerogation),
        homeCare = pick("homeCare", homeCare, base.homeCare),
        comiteSocialOpinion = pick("comiteSocialOpinion", comiteSocialOpinion?.toRecord(), base.comiteSocialOpinion),
        dailyRest11hAgreement = pick("dailyRest11hAgreement", dailyRest11hAgreement, base.dailyRest11hAgreement),
        annualised = pick("annualised", annualised, base.annualised),
        collectiveAgreement = pick("collectiveAgreement", collectiveAgreement?.toRecord(), base.collectiveAgreement),
        chambreDeVeille = pick("chambreDeVeille", chambreDeVeille, base.chambreDeVeille),
        internatAllYear = pick("internatAllYear", internatAllYear, base.internatAllYear),
        oncallService = pick(
            "oncallService",
            oncallService?.let { OncallService.fromCode(it) ?: throw BadRequest("bad on-call service $it") },
            base.oncallService,
        ),
    )
}

private suspend fun ApplicationCall.receiveService(): Pair<ServiceDto, Set<String>> {
    val json = receive<JsonObject>()
    val dto = runCatching { Json.decodeFromJsonElement(ServiceDto.serializer(), json) }
        .getOrElse { throw BadRequest("bad service: ${it.message}") }
    return dto to json.keys
}

fun Service.toDto() = ServiceDto(
    id = id,
    establishmentId = establishmentId,
    name = name,
    code = code,
    cadreIds = cadreIds.sorted(),
    nightPeriod = nightPeriod.label,
    continuityDerogation = continuityDerogation,
    discontinuousDerogation = discontinuousDerogation,
    homeCare = homeCare,
    comiteSocialOpinion = comiteSocialOpinion?.toDto(),
    dailyRest11hAgreement = dailyRest11hAgreement,
    annualised = annualised,
    collectiveAgreement = collectiveAgreement?.toDto(),
    chambreDeVeille = chambreDeVeille,
    internatAllYear = internatAllYear,
    oncallService = oncallService?.code,
)

private fun HospitalConfiguration.toDto() = HospitalDto(establishmentId, artL5Establishment, category?.code)

private fun ServiceDeletion.toDto() = DeletionDto(serviceId, rostersDeleted.map { it.period.toString() }, agentsUnassigned.map { it.id })

private suspend inline fun <T, reified D : Any> ApplicationCall.respondOutcome(
    outcome: Outcome<T>,
    success: HttpStatusCode = HttpStatusCode.OK,
    body: (T) -> D,
): Unit = when (outcome) {
    is Outcome.Done -> respond(success, body(outcome.value))
    Outcome.Forbidden -> respond(HttpStatusCode.Forbidden, ErrorDto("forbidden"))
    Outcome.NotFound -> respond(HttpStatusCode.NotFound, ErrorDto("not_found"))
    is Outcome.Rejected -> respond(HttpStatusCode.UnprocessableEntity, ErrorDto(outcome.reason))
}

private fun ApplicationCall.user(): User = principal<UserPrincipal>()!!.user

private fun ApplicationCall.id(): String = parameters["id"]!!

fun Route.hospitalRoutes(hospital: HospitalAdmin) = authenticate(AUTH) {
    route("/api/hospital") {
        get { call.respondOutcome(hospital.hospitalConfiguration(call.user())) { it.toDto() } }
        put {
            val dto = call.receive<HospitalDto>()
            val category = dto.category?.let { EstablishmentCategory.fromCode(it) ?: throw BadRequest("bad category $it") }
            call.respondOutcome(hospital.saveHospitalConfiguration(call.user(), dto.artL5Establishment, category)) { it.toDto() }
        }
    }
    // @rule R-ACCESS-006 only admins list the cadres they can assign to a service
    get("/api/cadres") {
        call.respondOutcome(hospital.cadresDeSante(call.user())) { list -> list.map { CadreDto(it.id, it.displayName, it.email) } }
    }
    route("/api/services") {
        get { call.respondOutcome(hospital.listServices(call.user())) { list -> list.map { it.toDto() } } }
        post {
            val (dto, sent) = call.receiveService()
            call.respondOutcome(hospital.createService(call.user(), dto.applyTo(ServiceDraft(), sent)), HttpStatusCode.Created) { it.toDto() }
        }
        route("/{id}") {
            get { call.respondOutcome(hospital.service(call.user(), call.id())) { it.toDto() } }
            patch {
                val (dto, sent) = call.receiveService()
                call.respondOutcome(hospital.updateService(call.user(), call.id()) { dto.applyTo(it, sent) }) { it.toDto() }
            }
            put("/night-period") {
                val dto = call.receive<NightPeriodDto>()
                call.respondOutcome(hospital.setNightPeriod(call.user(), call.id(), dto.nightPeriod)) { it.toDto() }
            }
            post("/cadres/{userId}") {
                call.respondOutcome(hospital.assignCadre(call.user(), call.id(), call.parameters["userId"]!!)) { it.toDto() }
            }
            delete("/cadres/{userId}") {
                call.respondOutcome(hospital.removeCadre(call.user(), call.id(), call.parameters["userId"]!!)) { it.toDto() }
            }
            delete {
                // @rule R-SERVICE-006 deletion needs an explicit confirmation
                val confirmed = call.request.queryParameters["confirm"] == "true"
                call.respondOutcome(hospital.deleteService(call.user(), call.id(), confirmed)) { it.toDto() }
            }
        }
    }
}
