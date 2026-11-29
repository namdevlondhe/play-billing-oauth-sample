package dev.namdev.billingoauth.auth

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

data class IdTokenClaims(
    val issuer: String,
    val subject: String,
    val audience: List<String>,
    val expiresAtS: Long,
    val nonce: String?,
    val name: String?,
    val email: String?,
)

/**
 * Reads and checks an OpenID Connect ID token.
 *
 * The signature is not checked here. OpenID Connect Core 1.0, section 3.1.3.7, allows that when the token came
 * straight from the token endpoint over TLS, which is the only way this app receives one. A backend that is sent
 * an ID token as proof of identity must verify the signature against the provider's published keys.
 */
object IdTokens {

    fun decode(jwt: String): IdTokenClaims {
        val parts = jwt.split('.')
        require(parts.size == JWT_PARTS) { "An ID token has three parts" }
        val payload = JsonFormat.parseToJsonElement(base64UrlDecode(parts[1]).decodeToString()).jsonObject
        return IdTokenClaims(
            issuer = requireNotNull(payload.string("iss")) { "No issuer" },
            subject = requireNotNull(payload.string("sub")) { "No subject" },
            audience = when (val aud = payload["aud"]) {
                is JsonArray -> aud.mapNotNull { (it as? JsonPrimitive)?.content }
                is JsonPrimitive -> listOf(aud.content)
                else -> emptyList()
            },
            expiresAtS = requireNotNull((payload["exp"] as? JsonPrimitive)?.longOrNull) { "No expiry" },
            nonce = payload.string("nonce"),
            name = payload.string("name"),
            email = payload.string("email") ?: payload.string("preferred_username"),
        )
    }

    /** The checks of OpenID Connect Core 3.1.3.7 that apply without a signature; null when the token is fine. */
    fun problem(claims: IdTokenClaims, provider: OAuthProvider, expectedNonce: String?, nowMs: Long): String? = when {
        provider.issuer?.matches(claims.issuer) == false -> "Issued by ${claims.issuer}"
        provider.clientId !in claims.audience -> "Issued for another app"
        expectedNonce != null && claims.nonce != expectedNonce -> "Nonce does not match this sign-in"
        claims.expiresAtS * MS_PER_S + CLOCK_SKEW_MS < nowMs -> "Expired"
        else -> null
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private const val JWT_PARTS = 3
    private const val MS_PER_S = 1_000L
    private const val CLOCK_SKEW_MS = 5 * 60_000L
}
