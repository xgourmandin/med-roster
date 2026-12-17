package medroster

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.serialization.Serializable
import medroster.api.AUTH
import medroster.api.Authenticator
import medroster.api.BadRequest
import medroster.api.ErrorDto
import medroster.api.SupabaseAgentAccounts
import medroster.api.SupabaseAuthenticator
import medroster.api.agentRoutes
import medroster.api.cycleRoutes
import medroster.api.shiftRoutes
import medroster.api.UserPrincipal
import medroster.api.hospitalRoutes
import medroster.hospital.AgentAccounts
import medroster.hospital.AgentManagement
import medroster.hospital.HospitalAdmin
import medroster.hospital.ServiceCycles
import medroster.hospital.ServiceShifts
import medroster.hospital.HospitalStore
import medroster.hospital.InMemoryHospitalStore
import medroster.hospital.JooqHospitalStore
import medroster.hospital.LocalAgentAccounts
import org.slf4j.LoggerFactory

@Serializable
data class Health(val status: String)

fun main() {
    val port = System.getenv("PORT")?.toInt() ?: 8080
    val supabaseUrl = System.getenv("SUPABASE_URL") ?: "http://127.0.0.1:54321"
    val store = store()
    val authenticator = SupabaseAuthenticator(supabaseUrl, store)
    val agents = AgentManagement(store, accounts(supabaseUrl, store))
    embeddedServer(Netty, port = port) { HospitalAdmin(store).let { hospital -> module(hospital, authenticator, agents, ServiceShifts(store), ServiceCycles(store, hospital)) } }.start(wait = true)
}

/**
 * Agents' sign-in accounts: Supabase Auth invitations when the store is
 * Postgres (SUPABASE_SERVICE_ROLE_KEY required to create agents), local ids
 * with the in-memory store.
 */
private fun accounts(supabaseUrl: String, store: HospitalStore): AgentAccounts {
    if (store is InMemoryHospitalStore) return LocalAgentAccounts()
    val key = System.getenv("SUPABASE_SERVICE_ROLE_KEY")
    if (key == null) {
        LoggerFactory.getLogger("medroster").warn("SUPABASE_SERVICE_ROLE_KEY is not set: new agents cannot be created")
        return AgentAccounts { _, _, _ -> null }
    }
    return SupabaseAgentAccounts(supabaseUrl, key)
}

/** Postgres when DATABASE_URL (JDBC URL) is set, else an empty in-memory store. */
private fun store(): HospitalStore {
    val url = System.getenv("DATABASE_URL")
    if (url == null) {
        LoggerFactory.getLogger("medroster").warn("DATABASE_URL is not set: using an in-memory store")
        return InMemoryHospitalStore()
    }
    val config = HikariConfig().apply {
        jdbcUrl = url
        System.getenv("DATABASE_USER")?.let { username = it }
        System.getenv("DATABASE_PASSWORD")?.let { password = it }
    }
    return JooqHospitalStore(HikariDataSource(config))
}

fun Application.module(
    hospital: HospitalAdmin? = null,
    authenticator: Authenticator? = null,
    agents: AgentManagement? = null,
    shifts: ServiceShifts? = null,
    cycles: ServiceCycles? = null,
) {
    install(ContentNegotiation) { json() }
    install(StatusPages) {
        exception<BadRequest> { call, e -> call.respond(HttpStatusCode.BadRequest, ErrorDto(e.message ?: "bad_request")) }
        exception<BadRequestException> { call, e -> call.respond(HttpStatusCode.BadRequest, ErrorDto(e.message ?: "bad_request")) }
    }
    if (authenticator != null) {
        install(Authentication) {
            bearer(AUTH) {
                authenticate { credential -> authenticator.authenticate(credential.token)?.let(::UserPrincipal) }
            }
        }
    }
    routing {
        get("/health") { call.respond(Health("ok")) }
        if (hospital != null && authenticator != null) hospitalRoutes(hospital)
        if (agents != null && authenticator != null) agentRoutes(agents)
        if (shifts != null && authenticator != null) shiftRoutes(shifts)
        if (cycles != null && authenticator != null) cycleRoutes(cycles)
    }
}
