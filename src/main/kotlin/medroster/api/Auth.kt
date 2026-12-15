package medroster.api

import com.auth0.jwk.JwkProviderBuilder
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import java.net.URI
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.TimeUnit
import medroster.hospital.HospitalStore
import medroster.hospital.User

/** Turns a bearer token into the application user it belongs to. */
fun interface Authenticator {
    fun authenticate(token: String): User?
}

/**
 * Verifies Supabase Auth access tokens against the project's JWKS (ES256 or
 * RS256) and looks the user up in `app_users`.
 */
class SupabaseAuthenticator(supabaseUrl: String, private val store: HospitalStore) : Authenticator {
    private val issuer = "${supabaseUrl.trimEnd('/')}/auth/v1"
    private val jwks = JwkProviderBuilder(URI("$issuer/.well-known/jwks.json").toURL())
        .cached(10, 1, TimeUnit.HOURS)
        .rateLimited(10, 1, TimeUnit.MINUTES)
        .build()

    override fun authenticate(token: String): User? = runCatching {
        val decoded = JWT.decode(token)
        val key = jwks.get(decoded.keyId).publicKey
        val algorithm = when (key) {
            is ECPublicKey -> Algorithm.ECDSA256(key, null)
            is RSAPublicKey -> Algorithm.RSA256(key, null)
            else -> return null
        }
        val verified = JWT.require(algorithm).withIssuer(issuer).withAudience("authenticated").build().verify(token)
        store.user(verified.subject)
    }.getOrNull()
}

/** Name of the bearer authentication of the API. */
const val AUTH = "supabase"

/** The authenticated application user of a request. */
data class UserPrincipal(val user: User)
