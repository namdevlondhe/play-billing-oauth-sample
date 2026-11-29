package dev.namdev.billingoauth.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PkceTest {

    @Test
    fun `matches the RFC 7636 example`() {
        val pkce = Pkce.fromVerifier("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", pkce.challenge)
        assertEquals("S256", pkce.method)
    }

    @Test
    fun `generated verifiers are long enough, URL safe and different every time`() {
        val a = Pkce.generate()
        val b = Pkce.generate()
        assertEquals(43, a.verifier.length)
        assertTrue(Regex("[A-Za-z0-9_-]+").matches(a.verifier))
        assertNotEquals(a.verifier, b.verifier)
    }

    @Test
    fun `rejects verifiers the RFC does not allow`() {
        listOf("short", "x".repeat(129), "has spaces in it and is long enough to pass the length rule").forEach {
            assertThrows(IllegalArgumentException::class.java) { Pkce.fromVerifier(it) }
        }
    }
}
