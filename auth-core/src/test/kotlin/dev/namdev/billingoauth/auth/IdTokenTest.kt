package dev.namdev.billingoauth.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.Base64

class IdTokenTest {

    private val provider = Providers.microsoft("client-123")
    private val issuer = "https://login.microsoftonline.com/9188040d-6c67-4c5b-b112-36a304b66dad/v2.0"

    private fun jwt(payload: String) =
        "eyJhbGciOiJSUzI1NiJ9." + Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray()) + ".sig"

    private fun claims(aud: String = "\"client-123\"", iss: String = issuer, exp: Long = 2_000, nonce: String = "n") =
        IdTokens.decode(
            jwt(
                """{"iss":"$iss","sub":"abc","aud":$aud,"exp":$exp,"nonce":"$nonce",""" +
                    """"name":"Alex","preferred_username":"alex@example.com"}""",
            ),
        )

    @Test
    fun `reads the claims an app needs`() {
        val claims = claims()
        assertEquals("abc", claims.subject)
        assertEquals(listOf("client-123"), claims.audience)
        assertEquals("Alex", claims.name)
        assertEquals("alex@example.com", claims.email)
        assertEquals(listOf("a", "client-123"), claims(aud = """["a","client-123"]""").audience)
    }

    @Test
    fun `accepts a token issued to this app for this sign-in`() {
        assertNull(IdTokens.problem(claims(), provider, "n", nowMs = 1_000_000))
    }

    @Test
    fun `rejects tokens for another app, issuer or sign-in, and expired ones`() {
        val now = 1_000_000L
        assertEquals("Issued for another app", IdTokens.problem(claims(aud = "\"other\""), provider, "n", now))
        val evil = claims(iss = "https://evil.example")
        assertEquals("Issued by https://evil.example", IdTokens.problem(evil, provider, "n", now))
        val replayed = claims(nonce = "replayed")
        assertEquals("Nonce does not match this sign-in", IdTokens.problem(replayed, provider, "n", now))
        // Five minutes of clock skew are tolerated, not more.
        assertNull(IdTokens.problem(claims(exp = 1_000), provider, "n", nowMs = 1_000_000 + 299_000))
        assertEquals("Expired", IdTokens.problem(claims(exp = 1_000), provider, "n", nowMs = 1_000_000 + 301_000))
    }

    @Test
    fun `garbage is not a token`() {
        listOf("", "a.b", jwt("""{"sub":"x"}""")).forEach { token ->
            assertThrows(IllegalArgumentException::class.java) { IdTokens.decode(token) }
        }
    }
}
