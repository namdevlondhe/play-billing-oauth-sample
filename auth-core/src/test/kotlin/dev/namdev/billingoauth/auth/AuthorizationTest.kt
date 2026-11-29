package dev.namdev.billingoauth.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthorizationTest {

    private val microsoft = Providers.microsoft("client-123")
    private val dropbox = Providers.dropbox("app-key")
    private val pending = PendingAuthorization.start(microsoft, nowMs = 0)
    private val redirect = Providers.REDIRECT_URI

    @Test
    fun `the request carries PKCE, state and the provider's own parameters`() {
        val uri = AuthorizationRequest.uri(microsoft, pending)
        val params = parseQuery(uri.substringAfter('?'))

        assertTrue(uri.startsWith("https://login.microsoftonline.com/common/oauth2/v2.0/authorize?"))
        assertEquals("code", params["response_type"])
        assertEquals("client-123", params["client_id"])
        assertEquals(redirect, params["redirect_uri"])
        assertEquals(pending.state, params["state"])
        assertEquals(pending.nonce, params["nonce"])
        assertEquals(pending.pkce.challenge, params["code_challenge"])
        assertEquals("S256", params["code_challenge_method"])
        assertEquals("openid profile email offline_access User.Read", params["scope"])
        assertTrue("scope=openid%20profile" in uri)
        assertFalse("code_verifier" in uri || pending.verifier in uri)
    }

    @Test
    fun `plain OAuth providers get no nonce but their extra parameters`() {
        val dropboxPending = PendingAuthorization.start(dropbox, nowMs = 0)
        val params = parseQuery(AuthorizationRequest.uri(dropbox, dropboxPending).substringAfter('?'))
        assertNull(dropboxPending.nonce)
        assertNull(params["nonce"])
        assertEquals("offline", params["token_access_type"])
    }

    private fun parse(query: String) = AuthorizationResponse.parse("$redirect?$query", microsoft, pending)

    @Test
    fun `a matching redirect yields the code`() {
        assertEquals(AuthorizationResult.Code("abc"), parse("code=abc&state=${pending.state}"))
        assertEquals(AuthorizationResult.Code("a b"), parse("code=a%20b&state=${pending.state}#fragment"))
    }

    @Test
    fun `a redirect with someone else's state is refused`() {
        assertEquals(AuthorizationResult.StateMismatch, parse("code=abc&state=forged"))
        assertEquals(AuthorizationResult.StateMismatch, parse("code=abc"))
    }

    @Test
    fun `errors are told apart from cancelling`() {
        assertEquals(AuthorizationResult.Cancelled, parse("error=access_denied&state=${pending.state}"))
        assertEquals(
            AuthorizationResult.ProviderError("invalid_scope", "Bad scope"),
            parse("error=invalid_scope&error_description=Bad%20scope&state=${pending.state}"),
        )
        assertTrue(parse("state=${pending.state}") is AuthorizationResult.Malformed)
    }

    @Test
    fun `redirects for another app or provider are refused`() {
        val other = AuthorizationResponse.parse("evil://cb?code=abc&state=${pending.state}", microsoft, pending)
        assertTrue(other is AuthorizationResult.Malformed)
        val wrongProvider = AuthorizationResponse.parse("$redirect?code=abc&state=${pending.state}", dropbox, pending)
        assertTrue(wrongProvider is AuthorizationResult.Malformed)
    }
}
