package dev.namdev.billingoauth.auth

import kotlinx.serialization.Serializable
import java.security.SecureRandom

/**
 * A started sign-in, kept until the browser comes back. It is saved across process death: the browser may take
 * long enough for Android to kill the app.
 */
@Serializable
data class PendingAuthorization(
    val provider: ProviderId,
    val verifier: String,
    val state: String,
    val nonce: String?,
    val startedAtMs: Long,
) {
    val pkce: Pkce get() = Pkce.fromVerifier(verifier)

    companion object {
        fun start(provider: OAuthProvider, nowMs: Long, random: SecureRandom = SecureRandom()) = PendingAuthorization(
            provider = provider.id,
            verifier = Pkce.generate(random).verifier,
            state = randomToken(random),
            nonce = if (provider.profileSource == ProfileSource.ID_TOKEN) randomToken(random) else null,
            startedAtMs = nowMs,
        )
    }
}

object AuthorizationRequest {

    /** The URL to open in a Custom Tab (never a WebView: the user must see the real provider's page). */
    fun uri(provider: OAuthProvider, pending: PendingAuthorization): String {
        val pkce = pending.pkce
        val params = buildMap {
            put("response_type", "code")
            put("client_id", provider.clientId)
            put("redirect_uri", provider.redirectUri)
            put("scope", provider.scopes.joinToString(" "))
            put("state", pending.state)
            put("code_challenge", pkce.challenge)
            put("code_challenge_method", pkce.method)
            pending.nonce?.let { put("nonce", it) }
            putAll(provider.extraAuthorizationParams)
        }
        return provider.authorizationEndpoint + "?" + encodeQuery(params)
    }
}

sealed interface AuthorizationResult {
    data class Code(val code: String) : AuthorizationResult

    /** The user closed the page or pressed "Cancel" / "Deny". */
    data object Cancelled : AuthorizationResult

    /**
     * The `state` did not match the request this app started: the redirect may be forged (login CSRF) or stale.
     * Never exchange such a code.
     */
    data object StateMismatch : AuthorizationResult
    data class ProviderError(val error: String, val description: String?) : AuthorizationResult
    data class Malformed(val reason: String) : AuthorizationResult
}

object AuthorizationResponse {

    /** Checks the redirect the browser delivered against the request this app started. */
    fun parse(redirect: String, provider: OAuthProvider, pending: PendingAuthorization): AuthorizationResult {
        if (pending.provider != provider.id) {
            return AuthorizationResult.Malformed("Sign-in was started for ${pending.provider}")
        }
        if (!redirect.startsWith(provider.redirectUri)) return AuthorizationResult.Malformed("Unexpected redirect URI")
        val query = redirect.substringAfter('?', "").substringBefore('#')
        val params = parseQuery(query)
        if (params["state"] != pending.state) return AuthorizationResult.StateMismatch
        params["error"]?.let { error ->
            return if (error == "access_denied") {
                AuthorizationResult.Cancelled
            } else {
                AuthorizationResult.ProviderError(error, params["error_description"])
            }
        }
        val code = params["code"]?.takeIf { it.isNotBlank() }
            ?: return AuthorizationResult.Malformed("No code in redirect")
        return AuthorizationResult.Code(code)
    }
}
