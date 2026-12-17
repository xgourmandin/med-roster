package medroster.api

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import medroster.hospital.Agent
import medroster.hospital.AgentAdded
import medroster.hospital.AgentDraft
import medroster.hospital.AgentManagement
import medroster.hospital.AgentStatus
import medroster.hospital.Outcome
import medroster.hospital.Team
import medroster.hospital.User
import medroster.hospital.WorkPattern

/** An agent as sent by clients. On PATCH, a missing field keeps its value. */
@Serializable
data class AgentDto(
    val id: String? = null,
    val serviceId: String? = null,
    val firstName: String? = null,
    val lastName: String? = null,
    val email: String? = null,
    val team: String? = null,
    val workPattern: String? = null,
    val corps: String? = null,
    val fullTime: Boolean? = null,
    val status: String? = null,
    val timeCountedInDays: Boolean? = null,
)

@Serializable
data class AgentAddedDto(val agent: AgentDto, val created: Boolean, val changed: Boolean)

@Serializable
data class ExistingAgentDto(val email: String)

/** Overlays the fields the client sent on [base]; a field sent as null clears it. */
fun AgentDto.applyTo(base: AgentDraft, sent: Set<String>): AgentDraft {
    fun <T> pick(key: String, value: T, old: T): T = if (key in sent) value else old
    return base.copy(
        firstName = pick("firstName", firstName, base.firstName),
        lastName = pick("lastName", lastName, base.lastName),
        email = pick("email", email, base.email),
        team = pick("team", team?.let { Team.fromCode(it) ?: throw BadRequest("bad team $it") }, base.team),
        workPattern = pick("workPattern", workPattern?.let { WorkPattern.fromCode(it) ?: throw BadRequest("bad work pattern $it") }, base.workPattern),
        corps = pick("corps", corps, base.corps),
        fullTime = pick("fullTime", fullTime, base.fullTime),
        status = pick("status", status?.let { AgentStatus.fromCode(it) ?: throw BadRequest("bad status $it") }, base.status),
        timeCountedInDays = pick("timeCountedInDays", timeCountedInDays, base.timeCountedInDays),
    )
}

fun Agent.toDto() = AgentDto(
    id = id,
    serviceId = serviceId,
    firstName = firstName,
    lastName = lastName,
    email = email,
    team = team?.code,
    workPattern = workPattern?.code,
    corps = corps,
    fullTime = fullTime,
    status = status?.code,
    timeCountedInDays = timeCountedInDays,
)

private fun AgentAdded.toDto() = AgentAddedDto(agent.toDto(), created, changed)

private suspend fun ApplicationCall.receiveAgent(): Pair<AgentDto, Set<String>> {
    val json = receive<JsonObject>()
    val dto = runCatching { Json.decodeFromJsonElement(AgentDto.serializer(), json) }
        .getOrElse { throw BadRequest("bad agent: ${it.message}") }
    return dto to json.keys
}

private suspend inline fun <T, reified D : Any> ApplicationCall.respondAgentOutcome(
    outcome: Outcome<T>,
    success: (T) -> HttpStatusCode = { HttpStatusCode.OK },
    body: (T) -> D,
): Unit = when (outcome) {
    is Outcome.Done -> respond(success(outcome.value), body(outcome.value))
    Outcome.Forbidden -> respond(HttpStatusCode.Forbidden, ErrorDto("forbidden"))
    Outcome.NotFound -> respond(HttpStatusCode.NotFound, ErrorDto("not_found"))
    is Outcome.Rejected -> respond(HttpStatusCode.UnprocessableEntity, ErrorDto(outcome.reason))
}

private fun ApplicationCall.user(): User = principal<UserPrincipal>()!!.user

fun Route.agentRoutes(agents: AgentManagement) = authenticate(AUTH) {
    route("/api/services/{id}/agents") {
        get {
            call.respondAgentOutcome(agents.agentsOfService(call.user(), call.parameters["id"]!!)) { list -> list.map { it.toDto() } }
        }
        // A new agent, with their sign-in account.
        post {
            val (dto, sent) = call.receiveAgent()
            call.respondAgentOutcome(
                agents.createAgent(call.user(), call.parameters["id"]!!, dto.applyTo(AgentDraft(), sent)),
                success = { HttpStatusCode.Created },
            ) { it.toDto() }
        }
        // The existing agents the user could add here, with their current service.
        get("/suggestions") {
            call.respondAgentOutcome(agents.agentSuggestions(call.user(), call.parameters["id"]!!)) { list -> list.map { it.toDto() } }
        }
        // An existing agent, by email.
        post("/existing") {
            val dto = call.receive<ExistingAgentDto>()
            call.respondAgentOutcome(agents.addExistingAgent(call.user(), call.parameters["id"]!!, dto.email)) { it.toDto() }
        }
    }
    patch("/api/agents/{agentId}") {
        val (dto, sent) = call.receiveAgent()
        call.respondAgentOutcome(agents.updateAgent(call.user(), call.parameters["agentId"]!!) { dto.applyTo(it, sent) }) { it.toDto() }
    }
}
