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
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import medroster.hospital.DayKind
import medroster.hospital.Outcome
import medroster.hospital.ServiceShifts
import medroster.hospital.ShiftKind
import medroster.hospital.ShiftTimes
import medroster.hospital.ShiftType
import medroster.hospital.ShiftTypeDraft
import medroster.hospital.StaffingDraft
import medroster.hospital.User

/** Staffing as sent and returned: number of agents per corps, for weekdays and weekends. */
@Serializable
data class StaffingDto(
    val weekday: Map<String, Int?> = emptyMap(),
    val weekend: Map<String, Int?> = emptyMap(),
)

/**
 * A shift type as sent by clients and returned. Times are "HH:MM"; an end at
 * or before the start is on the next day. `kind` (day or night) is only
 * returned: it is worked out from the service's night period. On PATCH, a
 * missing field keeps its value.
 */
@Serializable
data class ShiftTypeDto(
    val id: String? = null,
    val name: String? = null,
    val code: String? = null,
    val color: String? = null,
    val startTime: String? = null,
    val endTime: String? = null,
    val kind: String? = null,
    val staffing: StaffingDto? = null,
)

private fun clock(text: String?): Int? =
    text?.let { ShiftTimes.parseClock(it) ?: throw BadRequest("bad time $it (expected HH:MM)") }

private fun StaffingDto.toDraft() = StaffingDraft(mapOf(DayKind.WEEKDAY to weekday, DayKind.WEEKEND to weekend))

/** Overlays the fields the client sent on [base]. Both times must be sent together. */
fun ShiftTypeDto.applyTo(base: ShiftTypeDraft, sent: Set<String>): ShiftTypeDraft {
    fun <T> pick(key: String, value: T, old: T): T = if (key in sent) value else old
    val periods = when {
        "startTime" in sent || "endTime" in sent -> {
            val start = clock(startTime)
            val end = clock(endTime)
            if (start != null && end != null) listOf(ShiftTimes(start, end)) else emptyList()
        }
        else -> base.periods
    }
    return base.copy(
        name = pick("name", name, base.name),
        code = pick("code", code, base.code),
        color = pick("color", color, base.color),
        periods = periods,
        staffing = pick("staffing", staffing?.toDraft(), base.staffing),
    )
}

fun ShiftType.toDto(kind: ShiftKind?) = ShiftTypeDto(
    id = id,
    name = name,
    code = code,
    color = color,
    startTime = times.startClock,
    endTime = times.endClock,
    kind = kind?.code,
    staffing = StaffingDto(staffing.on(DayKind.WEEKDAY), staffing.on(DayKind.WEEKEND)),
)

private suspend fun ApplicationCall.receiveShiftType(): Pair<ShiftTypeDto, Set<String>> {
    val json = receive<JsonObject>()
    val dto = runCatching { Json.decodeFromJsonElement(ShiftTypeDto.serializer(), json) }
        .getOrElse { throw BadRequest("bad shift type: ${it.message}") }
    return dto to json.keys
}

private suspend fun ApplicationCall.receiveShiftTypes(): List<ShiftTypeDraft> {
    val list = receive<List<JsonObject>>()
    return list.map { json ->
        val dto = runCatching { Json.decodeFromJsonElement(ShiftTypeDto.serializer(), json) }
            .getOrElse { throw BadRequest("bad shift type: ${it.message}") }
        dto.applyTo(ShiftTypeDraft(id = dto.id), json.keys)
    }
}

private suspend inline fun <T, reified D : Any> ApplicationCall.respondShiftOutcome(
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

fun Route.shiftRoutes(shifts: ServiceShifts) = authenticate(AUTH) {
    route("/api/services/{id}/shift-types") {
        suspend fun ApplicationCall.respondAll(outcome: Outcome<List<ShiftType>>, success: HttpStatusCode = HttpStatusCode.OK) {
            val serviceId = parameters["id"]!!
            val kinds = (shifts.kinds(user(), serviceId) as? Outcome.Done)?.value.orEmpty()
            respondShiftOutcome(outcome, success) { list -> list.map { it.toDto(kinds[it.id]) } }
        }
        get { call.respondAll(shifts.shiftTypes(call.user(), call.parameters["id"]!!)) }
        // Replaces all the service's shift types; an item with an id changes that shift type.
        put { call.respondAll(shifts.saveShiftTypes(call.user(), call.parameters["id"]!!, call.receiveShiftTypes())) }
        post {
            val (dto, sent) = call.receiveShiftType()
            val serviceId = call.parameters["id"]!!
            val outcome = shifts.addShiftType(call.user(), serviceId, dto.applyTo(ShiftTypeDraft(), sent))
            val kinds = (shifts.kinds(call.user(), serviceId) as? Outcome.Done)?.value.orEmpty()
            call.respondShiftOutcome(outcome, HttpStatusCode.Created) { it.toDto(kinds[it.id]) }
        }
        patch("/{shiftTypeId}") {
            val (dto, sent) = call.receiveShiftType()
            val serviceId = call.parameters["id"]!!
            val outcome = shifts.updateShiftType(call.user(), serviceId, call.parameters["shiftTypeId"]!!) { dto.applyTo(it, sent) }
            val kinds = (shifts.kinds(call.user(), serviceId) as? Outcome.Done)?.value.orEmpty()
            call.respondShiftOutcome(outcome) { it.toDto(kinds[it.id]) }
        }
        delete("/{shiftTypeId}") {
            call.respondAll(shifts.deleteShiftType(call.user(), call.parameters["id"]!!, call.parameters["shiftTypeId"]!!))
        }
    }
}
