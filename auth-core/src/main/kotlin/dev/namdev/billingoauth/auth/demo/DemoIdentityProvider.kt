package dev.namdev.billingoauth.auth.demo

import dev.namdev.billingoauth.auth.HttpRequest
import dev.namdev.billingoauth.auth.HttpResponse
import dev.namdev.billingoauth.auth.HttpTransport
import dev.namdev.billingoauth.auth.Pkce
import dev.namdev.billingoauth.auth.ProviderId
import dev.namdev.billingoauth.auth.Providers
import dev.namdev.billingoauth.auth.encodeQuery
import dev.namdev.billingoauth.auth.parseQuery
import dev.namdev.billingoauth.auth.randomToken
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64

data class DemoUser(val subject: String, val name: String, val email: String)

/**
 * An OAuth 2.0 / OpenID Connect authorization server that lives in the app, for [Providers.demo] providers. It
 * is strict on purpose so the client code is really exercised: PKCE is checked, codes work once, redirect URIs and
 * client IDs must match, refresh tokens rotate where the real provider rotates them, and access can be revoked.
 *
 * Its ID tokens are unsigned (`alg: none`), which is acceptable only because they never leave the device.
 */
class DemoIdentityProvider(
    private val clock: () -> Long,
    private val random: SecureRandom = SecureRandom(),
) : HttpTransport {

    /** Short on purpose: a demo should show a refresh within a minute. */
    var accessTokenLifetimeS: Long = DEFAULT_LIFETIME_S

    /** Makes every call fail like a phone without a connection. */
    var offline: Boolean = false

    private inner class Session(val provider: ProviderId, val clientId: String, val scope: String) {
        val user: DemoUser get() = userFor(provider)
    }

    /** What a token stands for. Tokens carry it themselves, so they stay valid after the app restarts. */
    private inner class TokenClaims(val session: Session, val generation: Int, val expiresAtMs: Long)

    /** An issued authorization code and what it was issued for. */
    private class Grant(val session: Session, val redirectUri: String, val challenge: String, val nonce: String?)

    private val codes = mutableMapOf<String, Grant>()
    private val usedRefreshTokens = mutableSetOf<String>()
    private val revokedAccessTokens = mutableSetOf<String>()

    /** Bumped by [revokeAll]; tokens from an older generation are dead. Forgotten on restart, which is fine here. */
    private val generations = mutableMapOf<ProviderId, Int>()

    /** Every request the app sent, for tests and the demo's network log. */
    val requests = mutableListOf<HttpRequest>()

    fun userFor(provider: ProviderId): DemoUser = when (provider) {
        ProviderId.GOOGLE -> DemoUser("g-1001", "Alex Demo", "alex.demo@gmail.example")
        ProviderId.MICROSOFT -> DemoUser("m-2002", "Alex Demo", "alex.demo@outlook.example")
        ProviderId.DROPBOX -> DemoUser("dbid:3003", "Alex Demo", "alex.demo@dropbox.example")
    }

    /**
     * What the consent page does when the user answers: returns the redirect the browser would deliver. Errors in
     * the request itself are reported the way real providers do, as an error redirect.
     */
    fun authorize(authorizationUri: String, approve: Boolean): String {
        val provider = providerOf(authorizationUri)
        val params = parseQuery(authorizationUri.substringAfter('?', ""))
        val redirectUri = params["redirect_uri"].orEmpty()
        val reply = mutableMapOf<String, String>()
        params["state"]?.let { reply["state"] = it }
        val problem = when {
            params["response_type"] != "code" -> "unsupported_response_type"
            params["client_id"] != Providers.demo(provider).clientId -> "unauthorized_client"
            params["code_challenge_method"] != "S256" || params["code_challenge"].isNullOrEmpty() -> "invalid_request"
            !approve -> "access_denied"
            else -> null
        }
        if (problem != null) {
            reply["error"] = problem
        } else {
            val code = randomToken(random)
            codes[code] = Grant(
                session = Session(provider, params.getValue("client_id"), params["scope"].orEmpty()),
                redirectUri = redirectUri,
                challenge = params.getValue("code_challenge"),
                nonce = params["nonce"],
            )
            reply["code"] = code
        }
        return redirectUri + "?" + encodeQuery(reply)
    }

    /** The user removes the app from their account settings: every token of [provider] stops working. */
    fun revokeAll(provider: ProviderId) {
        generations[provider] = generation(provider) + 1
    }

    fun isAccessTokenValid(token: String): Boolean = accessSession(token) != null

    override suspend fun execute(request: HttpRequest): HttpResponse {
        requests += request
        if (offline) throw IOException("Demo network is offline")
        val provider = providerOf(request.url)
        return when (request.url.substringAfterLast('/')) {
            "token" -> token(provider, request.form)
            "account" -> account(request)
            "revoke" -> {
                bearer(request)?.let { revokedAccessTokens += it }
                HttpResponse(OK, "null")
            }
            else -> HttpResponse(NOT_FOUND, """{"error":"not_found"}""")
        }
    }

    private fun token(provider: ProviderId, form: Map<String, String>): HttpResponse = when (form["grant_type"]) {
        "authorization_code" -> exchange(provider, form)
        "refresh_token" -> refresh(provider, form)
        else -> error("unsupported_grant_type")
    }

    private fun exchange(provider: ProviderId, form: Map<String, String>): HttpResponse {
        // A code works once, even if the exchange then fails.
        val grant = codes.remove(form["code"]) ?: return error("invalid_grant", "Unknown or used code")
        val verifier = form["code_verifier"] ?: return error("invalid_request", "Missing code_verifier")
        return when {
            grant.session.provider != provider || grant.session.clientId != form["client_id"] -> error("invalid_client")
            grant.redirectUri != form["redirect_uri"] -> error("invalid_grant", "redirect_uri does not match")
            runCatching { Pkce.fromVerifier(verifier).challenge }.getOrNull() != grant.challenge ->
                error("invalid_grant", "PKCE verification failed")
            else -> issue(grant.session, grant.nonce, newRefreshToken = true)
        }
    }

    private fun refresh(provider: ProviderId, form: Map<String, String>): HttpResponse {
        val token = form["refresh_token"].orEmpty()
        val session = claims(token, REFRESH_PREFIX)
            ?.takeIf { token !in usedRefreshTokens && it.generation >= generation(provider) }
            ?.session
            ?.takeIf { it.provider == provider && it.clientId == form["client_id"] }
            ?: return error("invalid_grant", "Refresh token revoked or unknown")
        val rotates = Providers.demo(provider).rotatesRefreshTokens
        if (rotates) usedRefreshTokens += token
        return issue(session, nonce = null, newRefreshToken = rotates)
    }

    private fun issue(session: Session, nonce: String?, newRefreshToken: Boolean): HttpResponse {
        val access = token(ACCESS_PREFIX, session, clock() + accessTokenLifetimeS * MS_PER_S)
        val body = buildJsonObject {
            put("token_type", "Bearer")
            put("access_token", access)
            put("expires_in", accessTokenLifetimeS)
            put("scope", session.scope)
            if (newRefreshToken) {
                put("refresh_token", token(REFRESH_PREFIX, session, expiresAtMs = Long.MAX_VALUE))
            }
            if (session.provider != ProviderId.DROPBOX) put("id_token", idToken(session, nonce))
        }
        return HttpResponse(OK, body.toString())
    }

    private fun account(request: HttpRequest): HttpResponse {
        val session = bearer(request)?.let(::accessSession)
            ?: return HttpResponse(UNAUTHORIZED, """{"error":"invalid_access_token"}""")
        val body = buildJsonObject {
            put("account_id", session.user.subject)
            putJsonObject("name") { put("display_name", session.user.name) }
            put("email", session.user.email)
        }
        return HttpResponse(OK, body.toString())
    }

    private fun idToken(session: Session, nonce: String?): String {
        val now = clock() / MS_PER_S
        val claims = buildJsonObject {
            put("iss", "${Providers.DEMO_BASE}/${session.provider.name.lowercase()}")
            put("sub", session.user.subject)
            put("aud", session.clientId)
            put("iat", now)
            put("exp", now + ID_TOKEN_LIFETIME_S)
            nonce?.let { put("nonce", it) }
            put("name", session.user.name)
            put("email", session.user.email)
        }
        val header = buildJsonObject {
            put("alg", "none")
            put("typ", "JWT")
        }
        return encode(header.toString()) + "." + encode(claims.toString()) + "."
    }

    private fun generation(provider: ProviderId) = generations[provider] ?: 0

    /** `prefix + base64url(provider|client|scope|generation|expiry) + "." + random`. */
    private fun token(prefix: String, session: Session, expiresAtMs: Long): String {
        val fields = listOf(
            session.provider.name,
            session.clientId,
            session.scope,
            generation(session.provider),
            expiresAtMs,
        )
        return prefix + encode(fields.joinToString(SEPARATOR)) + "." + randomToken(random)
    }

    private fun claims(token: String, prefix: String): TokenClaims? {
        if (!token.startsWith(prefix)) return null
        val payload = token.removePrefix(prefix).substringBefore('.')
        val fields = runCatching { String(Base64.getUrlDecoder().decode(payload)).split(SEPARATOR) }.getOrNull()
        if (fields == null || fields.size != TOKEN_FIELDS) return null
        val provider = ProviderId.entries.firstOrNull { it.name == fields[FIELD_PROVIDER] } ?: return null
        val session = Session(provider, clientId = fields[FIELD_CLIENT], scope = fields[FIELD_SCOPE])
        return TokenClaims(session, fields[FIELD_GENERATION].toInt(), fields[FIELD_EXPIRY].toLong())
    }

    private fun accessSession(token: String): Session? = claims(token, ACCESS_PREFIX)
        ?.takeIf { token !in revokedAccessTokens && it.generation >= generation(it.session.provider) }
        ?.takeIf { clock() < it.expiresAtMs }
        ?.session

    private fun error(code: String, description: String? = null) = HttpResponse(
        BAD_REQUEST,
        buildJsonObject {
            put("error", code)
            description?.let { put("error_description", JsonPrimitive(it)) }
        }.toString(),
    )

    private fun bearer(request: HttpRequest) = request.headers["Authorization"]?.removePrefix("Bearer ")

    private fun providerOf(url: String): ProviderId {
        val segment = url.removePrefix(Providers.DEMO_BASE + "/").substringBefore('/').substringBefore('?')
        return ProviderId.entries.firstOrNull { it.name.lowercase() == segment }
            ?: throw IllegalArgumentException("Not a demo provider URL: $url")
    }

    private fun encode(json: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())

    private companion object {
        const val DEFAULT_LIFETIME_S = 60L
        const val ACCESS_PREFIX = "demo-at-"
        const val REFRESH_PREFIX = "demo-rt-"
        const val SEPARATOR = "|"
        const val TOKEN_FIELDS = 5
        const val FIELD_PROVIDER = 0
        const val FIELD_CLIENT = 1
        const val FIELD_SCOPE = 2
        const val FIELD_GENERATION = 3
        const val FIELD_EXPIRY = 4
        const val ID_TOKEN_LIFETIME_S = 3_600L
        const val MS_PER_S = 1_000L
        const val OK = 200
        const val BAD_REQUEST = 400
        const val UNAUTHORIZED = 401
        const val NOT_FOUND = 404
    }
}
