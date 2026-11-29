package dev.namdev.billingoauth.auth

import dev.namdev.billingoauth.auth.demo.DemoIdentityProvider
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountManagerTest {

    private var now = 1_700_000_000_000L
    private val idp = DemoIdentityProvider({ now })
    private val store = MemoryStore()
    private val vault = AccountVault(store, XorBox())
    private val manager = AccountManager(vault, idp, { Providers.demo(it) }) { now }

    private suspend fun signIn(id: ProviderId): LinkedAccount {
        val provider = Providers.demo(id)
        val pending = PendingAuthorization.start(provider, now)
        val redirect = idp.authorize(AuthorizationRequest.uri(provider, pending), approve = true)
        val account = (OAuthSignIn(idp) { now }.complete(provider, pending, redirect) as SignInResult.Success).account
        manager.link(account)
        idp.requests.clear()
        return account
    }

    private fun refreshCalls() = idp.requests.count { it.form["grant_type"] == "refresh_token" }

    @Test
    fun `a fresh token is returned without a network call`() = runTest {
        val account = signIn(ProviderId.MICROSOFT)
        val expected = AccessToken.Ready(account.tokens!!.accessToken, refreshed = false)
        assertEquals(expected, manager.accessToken(ProviderId.MICROSOFT))
        assertTrue(idp.requests.isEmpty())
    }

    @Test
    fun `parallel callers after expiry share one refresh`() = runTest {
        signIn(ProviderId.MICROSOFT)
        now += 10 * 60_000
        val tokens = List(10) { async { manager.accessToken(ProviderId.MICROSOFT) } }.awaitAll()

        assertEquals(1, refreshCalls())
        val values = tokens.map { (it as AccessToken.Ready).value }.toSet()
        assertEquals(1, values.size)
        assertTrue(idp.isAccessTokenValid(values.single()))
    }

    @Test
    fun `rotated refresh tokens replace the old ones`() = runTest {
        val first = signIn(ProviderId.MICROSOFT).tokens!!.refreshToken
        manager.expireAccessToken(ProviderId.MICROSOFT)
        manager.accessToken(ProviderId.MICROSOFT)
        val second = manager.account(ProviderId.MICROSOFT)!!.tokens!!.refreshToken
        assertTrue(first != second)

        // Dropbox does not rotate: the same refresh token keeps working.
        val dropbox = signIn(ProviderId.DROPBOX).tokens!!.refreshToken
        manager.expireAccessToken(ProviderId.DROPBOX)
        manager.accessToken(ProviderId.DROPBOX)
        assertEquals(dropbox, manager.account(ProviderId.DROPBOX)!!.tokens!!.refreshToken)
    }

    @Test
    fun `revoked access asks for a new sign-in but keeps the account listed`() = runTest {
        signIn(ProviderId.DROPBOX)
        idp.revokeAll(ProviderId.DROPBOX)
        manager.expireAccessToken(ProviderId.DROPBOX)

        assertEquals(AccessToken.ReauthRequired, manager.accessToken(ProviderId.DROPBOX))
        val account = manager.account(ProviderId.DROPBOX)!!
        assertTrue(account.needsReauth)
        assertNull(account.tokens)

        signIn(ProviderId.DROPBOX)
        assertFalse(manager.account(ProviderId.DROPBOX)!!.needsReauth)
    }

    @Test
    fun `tokens outlive a restart of the demo provider, like a real provider's`() = runTest {
        signIn(ProviderId.MICROSOFT)
        manager.expireAccessToken(ProviderId.MICROSOFT)
        val restarted = AccountManager(vault, DemoIdentityProvider({ now }), { Providers.demo(it) }) { now }

        assertTrue((restarted.accessToken(ProviderId.MICROSOFT) as AccessToken.Ready).refreshed)
    }

    @Test
    fun `offline refresh keeps the tokens for later`() = runTest {
        signIn(ProviderId.MICROSOFT)
        manager.expireAccessToken(ProviderId.MICROSOFT)
        idp.offline = true

        assertTrue(manager.accessToken(ProviderId.MICROSOFT) is AccessToken.Unavailable)
        idp.offline = false
        assertTrue((manager.accessToken(ProviderId.MICROSOFT) as AccessToken.Ready).refreshed)
    }

    @Test
    fun `the first linked account stays primary and re-linking keeps its place`() = runTest {
        signIn(ProviderId.GOOGLE)
        signIn(ProviderId.DROPBOX)
        signIn(ProviderId.GOOGLE)
        assertEquals(listOf(ProviderId.GOOGLE, ProviderId.DROPBOX), manager.accounts.value.map { it.provider })
        assertEquals(ProviderId.GOOGLE, manager.primary!!.provider)
    }

    @Test
    fun `sign-in-only accounts have no access token`() = runTest {
        manager.link(LinkedAccount(ProviderId.GOOGLE, "sub", "Alex"))
        assertEquals(AccessToken.SignInOnly, manager.accessToken(ProviderId.GOOGLE))
        assertEquals(AccessToken.NotLinked, manager.accessToken(ProviderId.MICROSOFT))
    }

    @Test
    fun `unlinking revokes the token and forgets the account`() = runTest {
        val token = signIn(ProviderId.DROPBOX).tokens!!.accessToken
        manager.unlink(ProviderId.DROPBOX)

        assertNull(manager.account(ProviderId.DROPBOX))
        assertFalse(idp.isAccessTokenValid(token))
        assertNull(store.bytes)
    }

    @Test
    fun `accounts survive a restart encrypted, and an unreadable vault is wiped`() = runTest {
        val account = signIn(ProviderId.MICROSOFT)
        assertFalse(account.tokens!!.accessToken.toByteArray().toList().windowed(8).any { window ->
            store.bytes!!.toList().windowed(8).contains(window)
        })
        assertEquals(listOf(account), AccountVault(store, XorBox()).load())

        store.bytes = byteArrayOf(1, 2, 3)
        assertEquals(emptyList<LinkedAccount>(), AccountVault(store, XorBox()).load())
        assertNull(store.bytes)
    }

    private class MemoryStore : BlobStore {
        var bytes: ByteArray? = null
        override fun read() = bytes
        override fun write(bytes: ByteArray) {
            this.bytes = bytes
        }
        override fun delete() {
            bytes = null
        }
    }

    /** Stands in for the Keystore in JVM tests; the app uses AES-GCM. */
    private class XorBox : SecretBox {
        override fun seal(plain: ByteArray) = plain.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        override fun open(sealed: ByteArray) = seal(sealed)
    }

    @Test
    fun `the test box round-trips`() {
        val box = XorBox()
        assertArrayEquals("abc".toByteArray(), box.open(box.seal("abc".toByteArray())))
    }
}
