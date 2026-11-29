package dev.namdev.billingoauth.auth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException

@Serializable
data class TokenSet(
    val accessToken: String,
    val refreshToken: String? = null,
    val idToken: String? = null,
    val expiresAtMs: Long,
    val scope: String? = null,
    val issuedAtMs: Long = 0,
) {
    /**
     * Refresh a little early: a token that expires on the way to the server is as bad as an expired one. The
     * margin is at most a quarter of the token's lifetime, or short-lived tokens would be refreshed on every call.
     */
    fun expiresWithin(nowMs: Long, marginMs: Long = REFRESH_MARGIN_MS): Boolean {
        val margin = minOf(marginMs, (expiresAtMs - issuedAtMs) / LIFETIME_FRACTION)
        return nowMs + margin >= expiresAtMs
    }

    /**
     * Merges a refresh response into this set. Providers that do not rotate refresh tokens (Dropbox) leave the
     * field out, and a refresh does not always return a new ID token; the old ones stay valid in those cases.
     */
    fun refreshedWith(newer: TokenSet): TokenSet = newer.copy(
        refreshToken = newer.refreshToken ?: refreshToken,
        idToken = newer.idToken ?: idToken,
        scope = newer.scope ?: scope,
    )

    override fun toString(): String = "TokenSet(expiresAtMs=$expiresAtMs, refresh=${refreshToken != null})"

    companion object {
        const val REFRESH_MARGIN_MS = 60_000L
        private const val LIFETIME_FRACTION = 4
    }
}

sealed interface TokenResult {
    data class Success(val tokens: TokenSet) : TokenResult

    /** `invalid_grant`: the code or refresh token is used, expired or revoked. Only signing in again helps. */
    data class ReauthRequired(val description: String?) : TokenResult

    /** Offline or a server error: worth retrying later with the same tokens. */
    data class Unavailable(val reason: String) : TokenResult

    /** The request itself is wrong (client ID, redirect URI, scopes): a configuration problem. */
    data class Rejected(val error: String, val description: String?) : TokenResult
}

/** Talks to a provider's token endpoint as a public client: no client secret, PKCE instead. */
class TokenClient(private val transport: HttpTransport, private val clock: () -> Long) {

    suspend fun exchange(provider: OAuthProvider, code: String, pkce: Pkce): TokenResult = post(
        provider,
        mapOf(
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to provider.redirectUri,
            "client_id" to provider.clientId,
            "code_verifier" to pkce.verifier,
        ),
    )

    suspend fun refresh(provider: OAuthProvider, tokens: TokenSet): TokenResult {
        val refreshToken = tokens.refreshToken ?: return TokenResult.ReauthRequired("No refresh token")
        val result = post(
            provider,
            mapOf("grant_type" to "refresh_token", "refresh_token" to refreshToken, "client_id" to provider.clientId),
        )
        return if (result is TokenResult.Success) TokenResult.Success(tokens.refreshedWith(result.tokens)) else result
    }

    private suspend fun post(provider: OAuthProvider, fields: Map<String, String>): TokenResult {
        val sentAt = clock()
        val response = try {
            transport.execute(formRequest(provider.tokenEndpoint, fields))
        } catch (e: IOException) {
            return TokenResult.Unavailable(e.message ?: "Network error")
        }
        return when {
            response.isSuccess -> parseSuccess(response.body, sentAt)
            response.status >= SERVER_ERROR -> TokenResult.Unavailable("Token endpoint returned ${response.status}")
            else -> parseError(response.body, response.status)
        }
    }

    /** Expiry is counted from when the request was sent, so time spent on the network is not given away. */
    private fun parseSuccess(body: String, sentAtMs: Long): TokenResult = try {
        val json = JsonFormat.decodeFromString<TokenJson>(body)
        if (!json.tokenType.equals("bearer", ignoreCase = true)) {
            TokenResult.Rejected("unsupported_token_type", json.tokenType)
        } else {
            val lifetimeS = json.expiresIn ?: DEFAULT_LIFETIME_S
            TokenResult.Success(
                TokenSet(
                    accessToken = json.accessToken,
                    refreshToken = json.refreshToken,
                    idToken = json.idToken,
                    expiresAtMs = sentAtMs + lifetimeS * MS_PER_S,
                    scope = json.scope,
                    issuedAtMs = sentAtMs,
                ),
            )
        }
    } catch (e: SerializationException) {
        TokenResult.Unavailable("Unreadable token response: ${e.message}")
    } catch (e: IllegalArgumentException) {
        TokenResult.Unavailable("Unreadable token response: ${e.message}")
    }

    private fun parseError(body: String, status: Int): TokenResult {
        val error = runCatching { JsonFormat.decodeFromString<ErrorJson>(body) }.getOrNull()
            ?: return TokenResult.Rejected("http_$status", body.take(MAX_ERROR_LENGTH))
        return if (error.error == "invalid_grant") {
            TokenResult.ReauthRequired(error.description)
        } else {
            TokenResult.Rejected(error.error, error.description)
        }
    }

    @Serializable
    private class TokenJson(
        @SerialName("access_token") val accessToken: String,
        @SerialName("token_type") val tokenType: String,
        @SerialName("expires_in") val expiresIn: Long? = null,
        @SerialName("refresh_token") val refreshToken: String? = null,
        @SerialName("id_token") val idToken: String? = null,
        val scope: String? = null,
    )

    @Serializable
    private class ErrorJson(val error: String, @SerialName("error_description") val description: String? = null)

    private companion object {
        const val SERVER_ERROR = 500
        const val DEFAULT_LIFETIME_S = 3_600L
        const val MS_PER_S = 1_000L
        const val MAX_ERROR_LENGTH = 200
    }
}

internal val JsonFormat = Json { ignoreUnknownKeys = true }
