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
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable
import medroster.hospital.CheckedCycle
import medroster.hospital.CycleCheck
import medroster.hospital.CycleDraft
import medroster.hospital.CycleProposal
import medroster.hospital.CycleRotation
import medroster.hospital.Outcome
import medroster.hospital.REST
import medroster.hospital.RotationDraft
import medroster.hospital.ServiceCycles
import medroster.hospital.User

/** A rotation: its corps, whether it is night only, and its lines (one per week), each 7 days of a shift type id or null for rest. */
@Serializable
data class RotationDto(val corps: String? = null, val nightOnly: Boolean = false, val lines: List<List<String?>> = emptyList())

/** A cycle as sent: its length in weeks, its rotations, and the night-only rotations asked for each corps. */
@Serializable
data class CycleDraftDto(
    val weeks: Int? = null,
    val nightOnlyRotations: Map<String, Int?> = emptyMap(),
    val rotations: List<RotationDto> = emptyList(),
)

/** What to compute a cycle from: its length and the night-only rotations of each corps. */
@Serializable
data class ComputeCycleDto(val weeks: Int? = null, val nightOnlyRotations: Map<String, Int?> = emptyMap())

/** A rule broken by a line: rotation and line from 0, day 1 (Monday) to 7 (Sunday); line and day are null for a whole rotation or week. */
@Serializable
data class LineProblemDto(val rotation: Int, val line: Int?, val day: Int?, val rule: String, val reason: String)

/** A day of the week (1 = Monday) whose lines do not give a shift the staffing of a corps. */
@Serializable
data class CoverageProblemDto(val day: Int, val shiftTypeId: String, val corps: String, val expected: Int, val actual: Int)

@Serializable
data class AssignmentDto(val agentId: String? = null, val rotation: Int, val startingLine: Int)

/** A cycle with what checking it found; status is valid or draft. Not saved yet when id is null. */
@Serializable
data class CycleDto(
    val id: String? = null,
    val weeks: Int,
    val nightOnlyRotations: Map<String, Int>,
    val rotations: List<RotationDto>,
    val assignments: List<AssignmentDto> = emptyList(),
    val status: String,
    val problems: List<LineProblemDto>,
    val coverageProblems: List<CoverageProblemDto>,
)

@Serializable
data class ServiceCycleDto(val cycle: CycleDto?)

private fun CycleRotation.toDto() = RotationDto(corps, nightOnly, lines)

private fun CycleCheck.problemsDto() = lineProblems.map { LineProblemDto(it.rotation, it.line, it.day?.value, it.rule, it.reason) }
private fun CycleCheck.coverageDto() = coverageProblems.map { CoverageProblemDto(it.day.value, it.shiftTypeId, it.corps, it.expected, it.actual) }

fun CheckedCycle.toDto() = CycleDto(
    id = cycle.id,
    weeks = cycle.weeks,
    nightOnlyRotations = cycle.nightOnlyRotations,
    rotations = cycle.rotations.map { it.toDto() },
    assignments = cycle.assignments.map { AssignmentDto(it.agentId, it.rotation, it.startingLine) },
    status = check.status.code,
    problems = check.problemsDto(),
    coverageProblems = check.coverageDto(),
)

fun CycleProposal.toDto() = CycleDto(
    weeks = weeks,
    nightOnlyRotations = nightOnlyRotations,
    rotations = rotations.map { it.toDto() },
    status = check.status.code,
    problems = check.problemsDto(),
    coverageProblems = check.coverageDto(),
)

private fun CycleDraftDto.toDraft() = CycleDraft(
    weeks = weeks,
    nightOnlyRotations = nightOnlyRotations,
    rotations = rotations.map { r -> RotationDraft(r.corps, r.nightOnly, r.lines.map { line -> line.map { listOf(it ?: REST) } }) },
)

private suspend inline fun <T, reified D : Any> ApplicationCall.respondCycleOutcome(
    outcome: Outcome<T>,
    success: HttpStatusCode = HttpStatusCode.OK,
    body: (T) -> D,
): Unit = when (outcome) {
    is Outcome.Done -> respond(success, body(outcome.value))
    Outcome.Forbidden -> respond(HttpStatusCode.Forbidden, ErrorDto("forbidden"))
    Outcome.NotFound -> respond(HttpStatusCode.NotFound, ErrorDto("not_found"))
    is Outcome.Rejected -> respond(HttpStatusCode.UnprocessableEntity, ErrorDto(outcome.reason))
}

/** The next step of a use case that succeeded; any other outcome as it is. */
private inline fun <T, R> Outcome<T>.then(next: (T) -> Outcome<R>): Outcome<R> = when (this) {
    is Outcome.Done -> next(value)
    Outcome.Forbidden -> Outcome.Forbidden
    Outcome.NotFound -> Outcome.NotFound
    is Outcome.Rejected -> this
}

private fun ApplicationCall.user(): User = principal<UserPrincipal>()!!.user

private suspend fun ApplicationCall.draft(): CycleDraft =
    runCatching { receive<CycleDraftDto>() }.getOrElse { throw BadRequest("bad cycle: ${it.message}") }.toDraft()

/** A service's work cycle (feature F-004). */
fun Route.cycleRoutes(cycles: ServiceCycles) = authenticate(AUTH) {
    route("/api/services/{id}/cycle") {
        get { call.respondCycleOutcome(cycles.cycle(call.user(), call.parameters["id"]!!)) { ServiceCycleDto(it?.toDto()) } }
        // Computes a cycle and checks it; nothing is saved.
        post("/compute") {
            val body = runCatching { call.receive<ComputeCycleDto>() }.getOrElse { throw BadRequest("bad request: ${it.message}") }
            call.respondCycleOutcome(cycles.compute(call.user(), call.parameters["id"]!!, body.weeks, body.nightOnlyRotations)) { it.toDto() }
        }
        // Checks a cycle as edited; nothing is saved.
        post("/check") { call.respondCycleOutcome(cycles.check(call.user(), call.parameters["id"]!!, call.draft())) { it.toDto() } }
        post { call.respondCycleOutcome(cycles.create(call.user(), call.parameters["id"]!!, call.draft()), HttpStatusCode.Created) { it.toDto() } }
        put { call.respondCycleOutcome(cycles.update(call.user(), call.parameters["id"]!!, call.draft())) { it.toDto() } }
        delete {
            when (val o = cycles.delete(call.user(), call.parameters["id"]!!)) {
                is Outcome.Done -> call.respond(HttpStatusCode.NoContent)
                else -> call.respondCycleOutcome(o) { it }
            }
        }
        put("/assignments/{agentId}") {
            val body = runCatching { call.receive<AssignmentDto>() }.getOrElse { throw BadRequest("bad assignment: ${it.message}") }
            val user = call.user()
            val outcome = cycles.assign(user, call.parameters["id"]!!, call.parameters["agentId"]!!, body.rotation, body.startingLine)
            call.respondCycleOutcome(outcome.then { cycles.cycle(user, it.serviceId) }) { ServiceCycleDto(it?.toDto()) }
        }
        delete("/assignments/{agentId}") {
            val user = call.user()
            val outcome = cycles.unassign(user, call.parameters["id"]!!, call.parameters["agentId"]!!)
            call.respondCycleOutcome(outcome.then { cycles.cycle(user, it.serviceId) }) { ServiceCycleDto(it?.toDto()) }
        }
    }
}
