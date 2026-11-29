package dev.namdev.billingoauth.auth

import dev.namdev.billingoauth.auth.demo.DemoIdentityProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The whole authorization code flow against the strict demo provider. */
class SignInTest {

    private var now = 1_700_000_000_000L
    private val idp = DemoIdentityProvider({ now })
    private val signIn = OAuthSignIn(idp) { now }

    private fun start(id: ProviderId): Pair<OAuthProvider, PendingAuthorization> {
        val provider = Providers.demo(id)
        return provider to PendingAuthorization.start(provider, now)
    }

    @Test
    fun `an OpenID Connect provider signs in with the ID token`() = runTest {
        val (provider, pending) = start(ProviderId.MICROSOFT)
        val redirect = idp.authorize(AuthorizationRequest.uri(provider, pending), approve = true)
        val result = signIn.complete(provider, pending, redirect)

        val account = (result as SignInResult.Success).account
        assertEquals(ProviderId.MICROSOFT, account.provider)
        assertEquals("m-2002", account.subject)
        assertEquals("Alex Demo", account.displayName)
        assertEquals("microsoft:m-2002", account.appUserId)
        assertTrue(account.tokens!!.refreshToken != null)
    }

    @Test
    fun `a plain OAuth provider signs in through its account API`() = runTest {
        val (provider, pending) = start(ProviderId.DROPBOX)
        val redirect = idp.authorize(AuthorizationRequest.uri(provider, pending), approve = true)
        val account = (signIn.complete(provider, pending, redirect) as SignInResult.Success).account

        assertEquals("dbid:3003", account.subject)
        assertEquals("alex.demo@dropbox.example", account.email)
        val accountCall = idp.requests.last()
        assertEquals("Bearer ${account.tokens!!.accessToken}", accountCall.headers["Authorization"])
    }

    @Test
    fun `denying consent is a quiet cancel`() = runTest {
        val (provider, pending) = start(ProviderId.GOOGLE)
        val redirect = idp.authorize(AuthorizationRequest.uri(provider, pending), approve = false)
        assertEquals(SignInResult.Cancelled, signIn.complete(provider, pending, redirect))
    }

    @Test
    fun `a stolen code is useless without the verifier`() = runTest {
        val (provider, pending) = start(ProviderId.MICROSOFT)
        val redirect = idp.authorize(AuthorizationRequest.uri(provider, pending), approve = true)
        // The attacker has the redirect (and its state) but a verifier of their own.
        val attacker = pending.copy(verifier = Pkce.generate().verifier)
        val result = signIn.complete(provider, attacker, redirect)

        assertTrue(result is SignInResult.Failed)
        // The code is spent now; the real app cannot be tricked into reusing it either.
        assertTrue(signIn.complete(provider, pending, redirect) is SignInResult.Failed)
    }

    @Test
    fun `a redirect from a sign-in this app did not start is refused before any network call`() = runTest {
        val (provider, pending) = start(ProviderId.MICROSOFT)
        val (_, other) = start(ProviderId.MICROSOFT)
        val redirect = idp.authorize(AuthorizationRequest.uri(provider, other), approve = true)

        val result = signIn.complete(provider, pending, redirect)
        assertEquals(SignInResult.Failed("This sign-in link was not started here"), result)
        assertTrue(idp.requests.isEmpty())
    }

    @Test
    fun `an ID token replayed into another sign-in fails the nonce check`() = runTest {
        val (provider, pending) = start(ProviderId.MICROSOFT)
        val redirect = idp.authorize(AuthorizationRequest.uri(provider, pending), approve = true)
        val result = signIn.complete(provider, pending.copy(nonce = "another-sign-in"), redirect)
        assertEquals(SignInResult.Failed("ID token rejected: Nonce does not match this sign-in"), result)
    }

    @Test
    fun `offline exchange fails with a retry hint`() = runTest {
        val (provider, pending) = start(ProviderId.DROPBOX)
        val redirect = idp.authorize(AuthorizationRequest.uri(provider, pending), approve = true)
        idp.offline = true
        val result = signIn.complete(provider, pending, redirect)
        assertEquals(SignInResult.Failed("Couldn't reach Dropbox. Try again."), result)
    }
}
