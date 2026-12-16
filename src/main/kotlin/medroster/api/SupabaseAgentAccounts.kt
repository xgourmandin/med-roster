package medroster.api

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import medroster.hospital.AgentAccounts
import org.slf4j.LoggerFactory

/**
 * Creates an agent's Supabase Auth account by inviting their email (Supabase
 * sends a sign-in link), with the service-role key of the project.
 */
// @rule R-AGENT-006 every agent is a user who signs in with their email
class SupabaseAgentAccounts(supabaseUrl: String, private val serviceRoleKey: String) : AgentAccounts {
    private val invite = URI("${supabaseUrl.trimEnd('/')}/auth/v1/invite")
    private val http = HttpClient.newHttpClient()
    private val log = LoggerFactory.getLogger(SupabaseAgentAccounts::class.java)

    override fun create(email: String, firstName: String, lastName: String): String? {
        val body = buildJsonObject {
            put("email", email)
            put("data", buildJsonObject { put("first_name", firstName); put("last_name", lastName) })
        }
        val request = HttpRequest.newBuilder(invite)
            .header("apikey", serviceRoleKey)
            .header("Authorization", "Bearer $serviceRoleKey")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build()
        val response = runCatching { http.send(request, HttpResponse.BodyHandlers.ofString()) }
            .getOrElse { log.warn("Supabase invite failed", it); return null }
        if (response.statusCode() !in 200..299) {
            log.warn("Supabase invite refused ({}): {}", response.statusCode(), response.body())
            return null
        }
        return runCatching { (Json.parseToJsonElement(response.body()) as JsonObject)["id"]?.jsonPrimitive?.content }.getOrNull()
    }
}
