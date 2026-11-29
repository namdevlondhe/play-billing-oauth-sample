package dev.namdev.billingoauth.auth

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class TokenClientTest {

    private val provider = Providers.dropbox("app-key")
    private val sent = mutableListOf<HttpRequest>()
    private var reply: () -> HttpResponse = {
        HttpResponse(200, """{"access_token":"at","token_type":"bearer","expires_in":14400}""")
    }
    private var now = 1_000_000L
    private val client = TokenClient({ request -> sent += request; reply() }) { now }
    private val pkce = Pkce.generate()

    @Test
    fun `the code exchange sends the verifier and no secret`() = runTest {
        val result = client.exchange(provider, "the-code", pkce)

        val request = sent.single()
        assertEquals("https://api.dropboxapi.com/oauth2/token", request.url)
        assertEquals("application/x-www-form-urlencoded", request.headers["Content-Type"])
        assertEquals(
            mapOf(
                "grant_type" to "authorization_code",
                "code" to "the-code",
                "redirect_uri" to Providers.REDIRECT_URI,
                "client_id" to "app-key",
                "code_verifier" to pkce.verifier,
            ),
            request.form,
        )
        assertEquals(TokenResult.Success(TokenSet("at", expiresAtMs = now + 14_400_000, issuedAtMs = now)), result)
    }

    @Test
    fun `expiry is counted from when the request was sent`() = runTest {
        reply = {
            now += 5_000
            HttpResponse(200, """{"access_token":"at","token_type":"Bearer","expires_in":60}""")
        }
        val tokens = (client.exchange(provider, "c", pkce) as TokenResult.Success).tokens
        assertEquals(1_000_000L + 60_000, tokens.expiresAtMs)
        // A one-minute token is refreshed in its last 15 seconds, not on every call.
        assertFalse(tokens.expiresWithin(1_000_000L + 44_000))
        assertTrue(tokens.expiresWithin(1_000_000L + 45_000))
        val long = tokens.copy(expiresAtMs = 1_000_000L + 3_600_000)
        assertTrue(long.expiresWithin(1_000_000L + 3_540_000))
    }

    @Test
    fun `invalid_grant means signing in again, other client errors are configuration problems`() = runTest {
        reply = { HttpResponse(400, """{"error":"invalid_grant","error_description":"revoked"}""") }
        assertEquals(TokenResult.ReauthRequired("revoked"), client.exchange(provider, "c", pkce))
        reply = { HttpResponse(401, """{"error":"invalid_client"}""") }
        assertEquals(TokenResult.Rejected("invalid_client", null), client.exchange(provider, "c", pkce))
        reply = { HttpResponse(400, "<html>oops</html>") }
        assertEquals(TokenResult.Rejected("http_400", "<html>oops</html>"), client.exchange(provider, "c", pkce))
    }

    @Test
    fun `network and server failures can be retried`() = runTest {
        reply = { throw IOException("no route") }
        assertEquals(TokenResult.Unavailable("no route"), client.exchange(provider, "c", pkce))
        reply = { HttpResponse(503, "") }
        assertTrue(client.exchange(provider, "c", pkce) is TokenResult.Unavailable)
        reply = { HttpResponse(200, "not json") }
        assertTrue(client.exchange(provider, "c", pkce) is TokenResult.Unavailable)
    }

    @Test
    fun `only bearer tokens are accepted`() = runTest {
        reply = { HttpResponse(200, """{"access_token":"at","token_type":"mac"}""") }
        assertEquals(TokenResult.Rejected("unsupported_token_type", "mac"), client.exchange(provider, "c", pkce))
    }

    @Test
    fun `a refresh without a new refresh token keeps the old one`() = runTest {
        val old = TokenSet("old-at", refreshToken = "rt", idToken = "id", expiresAtMs = 0)
        val refreshed = (client.refresh(provider, old) as TokenResult.Success).tokens

        assertEquals("refresh_token", sent.single().form["grant_type"])
        assertEquals("rt", sent.single().form["refresh_token"])
        assertEquals(
            TokenSet("at", refreshToken = "rt", idToken = "id", expiresAtMs = now + 14_400_000, issuedAtMs = now),
            refreshed,
        )
    }

    @Test
    fun `tokens never show up in logs`() {
        val text = TokenSet("secret-at", refreshToken = "secret-rt", expiresAtMs = 5).toString()
        assertFalse("secret" in text)
    }
}
