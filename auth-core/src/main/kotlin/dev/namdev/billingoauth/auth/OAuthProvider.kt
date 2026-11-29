package dev.namdev.billingoauth.auth

import kotlinx.serialization.Serializable

@Serializable
enum class ProviderId(val title: String) {
    GOOGLE("Google"),
    MICROSOFT("Microsoft"),
    DROPBOX("Dropbox"),
}

/** Where the provider says who the user is. */
enum class ProfileSource {
    /** OpenID Connect: the ID token returned with the access token. */
    ID_TOKEN,

    /** A plain OAuth 2.0 provider: call its account API with the access token. */
    ACCOUNT_API,
}

/** Everything needed to run an authorization code flow with PKCE against one provider, as a public client. */
data class OAuthProvider(
    val id: ProviderId,
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
    val clientId: String,
    val redirectUri: String,
    val scopes: List<String>,
    val profileSource: ProfileSource,
    val extraAuthorizationParams: Map<String, String> = emptyMap(),
    /** For [ProfileSource.ID_TOKEN]: who may issue the ID token. */
    val issuer: Regex? = null,
    val accountEndpoint: String? = null,
    val revocationEndpoint: String? = null,
    /** An API call the sample makes with the access token, to show refreshing at work. */
    val apiEndpoint: String? = null,
    val apiMethod: String = "GET",
    /** True when every refresh returns a new refresh token and invalidates the old one. */
    val rotatesRefreshTokens: Boolean = false,
    val isDemo: Boolean = false,
)

object Providers {
    /** Registered with each provider as a "mobile / native" redirect URI; the app's manifest handles it. */
    const val REDIRECT_URI = "dev.namdev.billingoauth://oauth2redirect"

    /**
     * Microsoft identity platform (v2.0), any work, school or personal account (`common`). A public client: no
     * secret, PKCE required. `offline_access` asks for a refresh token; `User.Read` is for Microsoft Graph.
     */
    fun microsoft(clientId: String, redirectUri: String = REDIRECT_URI, tenant: String = "common") = OAuthProvider(
        id = ProviderId.MICROSOFT,
        authorizationEndpoint = "https://login.microsoftonline.com/$tenant/oauth2/v2.0/authorize",
        tokenEndpoint = "https://login.microsoftonline.com/$tenant/oauth2/v2.0/token",
        clientId = clientId,
        redirectUri = redirectUri,
        scopes = listOf("openid", "profile", "email", "offline_access", "User.Read"),
        profileSource = ProfileSource.ID_TOKEN,
        extraAuthorizationParams = mapOf("prompt" to "select_account"),
        issuer = Regex("""https://login\.microsoftonline\.com/[0-9a-f-]{36}/v2\.0"""),
        apiEndpoint = "https://graph.microsoft.com/v1.0/me",
        rotatesRefreshTokens = true,
    )

    /**
     * Dropbox OAuth 2.0 with PKCE. `token_access_type=offline` is what makes Dropbox return a refresh token; its
     * access tokens last four hours and the refresh token does not rotate.
     */
    fun dropbox(appKey: String, redirectUri: String = REDIRECT_URI) = OAuthProvider(
        id = ProviderId.DROPBOX,
        authorizationEndpoint = "https://www.dropbox.com/oauth2/authorize",
        tokenEndpoint = "https://api.dropboxapi.com/oauth2/token",
        clientId = appKey,
        redirectUri = redirectUri,
        scopes = listOf("account_info.read"),
        profileSource = ProfileSource.ACCOUNT_API,
        extraAuthorizationParams = mapOf("token_access_type" to "offline"),
        accountEndpoint = "https://api.dropboxapi.com/2/users/get_current_account",
        apiEndpoint = "https://api.dropboxapi.com/2/users/get_current_account",
        apiMethod = "POST",
        revocationEndpoint = "https://api.dropboxapi.com/2/auth/token/revoke",
    )

    /**
     * The same provider pointed at the in-process [dev.namdev.billingoauth.auth.demo.DemoIdentityProvider]: same
     * flow, same token handling, only the endpoints differ. Google sign-in on a real build uses Credential Manager
     * instead, so its demo stands in for that.
     */
    fun demo(id: ProviderId, redirectUri: String = REDIRECT_URI): OAuthProvider {
        val base = "${DEMO_BASE}/${id.name.lowercase()}"
        val openId = id != ProviderId.DROPBOX
        return OAuthProvider(
            id = id,
            authorizationEndpoint = "$base/authorize",
            tokenEndpoint = "$base/token",
            clientId = "demo-${id.name.lowercase()}-client",
            redirectUri = redirectUri,
            scopes = if (openId) OpenIdScopes else listOf("account_info.read"),
            profileSource = if (openId) ProfileSource.ID_TOKEN else ProfileSource.ACCOUNT_API,
            extraAuthorizationParams = if (openId) emptyMap() else mapOf("token_access_type" to "offline"),
            issuer = if (openId) Regex(Regex.escape(base)) else null,
            accountEndpoint = if (openId) null else "$base/account",
            apiEndpoint = "$base/account",
            apiMethod = "POST",
            revocationEndpoint = "$base/revoke",
            rotatesRefreshTokens = id == ProviderId.MICROSOFT,
            isDemo = true,
        )
    }

    private val OpenIdScopes = listOf("openid", "profile", "email", "offline_access")

    /** `.invalid` is reserved (RFC 2606): these URLs can never reach a real server. */
    const val DEMO_BASE = "https://demo-idp.invalid"
}
