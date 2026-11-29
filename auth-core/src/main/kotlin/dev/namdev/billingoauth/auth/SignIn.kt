package dev.namdev.billingoauth.auth

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.io.IOException

/** One provider account linked to the app. */
@Serializable
data class LinkedAccount(
    val provider: ProviderId,
    /** The provider's stable user ID: `sub` for OpenID Connect, `account_id` for Dropbox. Never the email. */
    val subject: String,
    val displayName: String,
    val email: String? = null,
    /** Null for Google sign-in through Credential Manager, which proves identity but grants no API access. */
    val tokens: TokenSet? = null,
    /** The refresh token stopped working; the account stays listed until the user signs in again. */
    val needsReauth: Boolean = false,
) {
    /** The app's own user ID for this account. Never shown, never sent to Play as is. */
    val appUserId: String get() = "${provider.name.lowercase()}:$subject"
}

sealed interface SignInResult {
    data class Success(val account: LinkedAccount) : SignInResult
    data object Cancelled : SignInResult
    data class Failed(val message: String) : SignInResult
}

/**
 * The authorization code flow with PKCE, from the redirect to a [LinkedAccount]: check the redirect, exchange the
 * code, check the ID token or call the account API, and build the account. Opening the browser is the app's job.
 */
class OAuthSignIn(private val transport: HttpTransport, private val clock: () -> Long) {
    private val tokens = TokenClient(transport, clock)

    suspend fun complete(provider: OAuthProvider, pending: PendingAuthorization, redirect: String): SignInResult {
        val result = AuthorizationResponse.parse(redirect, provider, pending)
        if (result !is AuthorizationResult.Code) return failure(provider, result)
        val exchange = tokens.exchange(provider, result.code, pending.pkce)
        if (exchange !is TokenResult.Success) return failure(provider, exchange)
        return when (provider.profileSource) {
            ProfileSource.ID_TOKEN -> fromIdToken(provider, pending, exchange.tokens)
            ProfileSource.ACCOUNT_API -> fromAccountApi(provider, exchange.tokens)
        }
    }

    private fun failure(provider: OAuthProvider, result: AuthorizationResult): SignInResult = when (result) {
        is AuthorizationResult.Code -> error("Not a failure")
        AuthorizationResult.Cancelled -> SignInResult.Cancelled
        AuthorizationResult.StateMismatch -> SignInResult.Failed("This sign-in link was not started here")
        is AuthorizationResult.ProviderError ->
            SignInResult.Failed("${provider.id.title} refused: ${result.description ?: result.error}")
        is AuthorizationResult.Malformed -> SignInResult.Failed(result.reason)
    }

    private fun failure(provider: OAuthProvider, result: TokenResult): SignInResult = when (result) {
        is TokenResult.Success -> error("Not a failure")
        is TokenResult.Unavailable -> SignInResult.Failed("Couldn't reach ${provider.id.title}. Try again.")
        is TokenResult.ReauthRequired -> SignInResult.Failed("The sign-in expired. Try again.")
        is TokenResult.Rejected -> SignInResult.Failed("${provider.id.title} rejected the app: ${result.error}")
    }

    private fun fromIdToken(provider: OAuthProvider, pending: PendingAuthorization, tokenSet: TokenSet): SignInResult {
        val idToken = tokenSet.idToken ?: return SignInResult.Failed("${provider.id.title} sent no ID token")
        val claims = try {
            IdTokens.decode(idToken)
        } catch (e: IllegalArgumentException) {
            return SignInResult.Failed("Unreadable ID token: ${e.message}")
        } catch (e: SerializationException) {
            return SignInResult.Failed("Unreadable ID token: ${e.message}")
        }
        val problem = IdTokens.problem(claims, provider, pending.nonce, clock())
        if (problem != null) return SignInResult.Failed("ID token rejected: $problem")
        val name = claims.name ?: claims.email ?: provider.id.title + " user"
        return SignInResult.Success(LinkedAccount(provider.id, claims.subject, name, claims.email, tokenSet))
    }

    private suspend fun fromAccountApi(provider: OAuthProvider, tokenSet: TokenSet): SignInResult {
        val endpoint = provider.accountEndpoint ?: return SignInResult.Failed("No account endpoint configured")
        val response = try {
            // Dropbox RPC endpoints without arguments take no body and no Content-Type.
            transport.execute(HttpRequest("POST", endpoint, mapOf("Authorization" to "Bearer ${tokenSet.accessToken}")))
        } catch (e: IOException) {
            return SignInResult.Failed("Couldn't load your ${provider.id.title} account: ${e.message}")
        }
        if (!response.isSuccess) {
            return SignInResult.Failed("${provider.id.title} account API returned ${response.status}")
        }
        val account = runCatching { JsonFormat.decodeFromString<AccountJson>(response.body) }.getOrNull()
            ?: return SignInResult.Failed("Unreadable ${provider.id.title} account")
        return SignInResult.Success(
            LinkedAccount(provider.id, account.accountId, account.name.displayName, account.email, tokenSet),
        )
    }

    @Serializable
    private class AccountJson(
        @SerialName("account_id") val accountId: String,
        val name: Name,
        val email: String? = null,
    )

    @Serializable
    private class Name(@SerialName("display_name") val displayName: String)
}
