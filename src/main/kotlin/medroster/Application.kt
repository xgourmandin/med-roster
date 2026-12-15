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
import medroster.api.SupabaseAuthenticator
import medroster.api.UserPrincipal
import medroster.api.hospitalRoutes
import medroster.hospital.HospitalAdmin
import medroster.hospital.HospitalStore
import medroster.hospital.InMemoryHospitalStore
import medroster.hospital.JooqHospitalStore
import org.slf4j.LoggerFactory

@Serializable
data class Health(val status: String)

fun main() {
    val port = System.getenv("PORT")?.toInt() ?: 8080
    val supabaseUrl = System.getenv("SUPABASE_URL") ?: "http://127.0.0.1:54321"
    val store = store()
    val authenticator = SupabaseAuthenticator(supabaseUrl, store)
    embeddedServer(Netty, port = port) { module(HospitalAdmin(store), authenticator) }.start(wait = true)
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

fun Application.module(hospital: HospitalAdmin? = null, authenticator: Authenticator? = null) {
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
    }
}
