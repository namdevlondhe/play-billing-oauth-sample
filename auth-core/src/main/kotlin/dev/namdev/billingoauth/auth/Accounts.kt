package dev.namdev.billingoauth.auth

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import java.io.IOException
import java.security.GeneralSecurityException

/** Encryption for data at rest. On Android: an AES-GCM key in the Android Keystore that never leaves it. */
interface SecretBox {
    fun seal(plain: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
}

/** Where the sealed bytes live: a private file on Android. */
interface BlobStore {
    fun read(): ByteArray?
    fun write(bytes: ByteArray)
    fun delete()
}

/** Linked accounts and their tokens, encrypted as one blob. */
class AccountVault(private val store: BlobStore, private val box: SecretBox) {

    /**
     * An unreadable vault (the Keystore key was lost after a backup restore, or the data was corrupted) is wiped:
     * the user signs in again, which is better than a crash loop.
     */
    fun load(): List<LinkedAccount> {
        val sealed = store.read() ?: return emptyList()
        return runCatching { JsonFormat.decodeFromString(Serializer, box.open(sealed).decodeToString()) }
            .getOrElse { error ->
                val unreadable = error is SerializationException || error is IllegalArgumentException ||
                    error is GeneralSecurityException
                if (!unreadable) throw error
                store.delete()
                emptyList()
            }
    }

    fun save(accounts: List<LinkedAccount>) {
        if (accounts.isEmpty()) {
            store.delete()
        } else {
            store.write(box.seal(JsonFormat.encodeToString(Serializer, accounts).toByteArray()))
        }
    }

    private companion object {
        val Serializer = ListSerializer(LinkedAccount.serializer())
    }
}

sealed interface AccessToken {
    data class Ready(val value: String, val refreshed: Boolean) : AccessToken
    data object NotLinked : AccessToken

    /** Linked for sign-in only (Google through Credential Manager): there is no access token to give. */
    data object SignInOnly : AccessToken
    data object ReauthRequired : AccessToken
    data class Unavailable(val reason: String) : AccessToken
}

/**
 * The linked accounts of the app user. The first linked account is the primary one: its ID is what purchases are
 * tied to. Access tokens are refreshed on demand, at most once at a time per provider, so ten parallel API calls
 * after a long pause cause one refresh, not ten (with rotating refresh tokens, ten would sign the user out).
 */
class AccountManager(
    private val vault: AccountVault,
    transport: HttpTransport,
    private val providers: (ProviderId) -> OAuthProvider?,
    private val clock: () -> Long,
) {
    private val tokenClient = TokenClient(transport, clock)
    private val revoker = transport
    private val mutableAccounts = MutableStateFlow(vault.load())
    private val refreshLocks = ProviderId.entries.associateWith { Mutex() }

    val accounts: StateFlow<List<LinkedAccount>> = mutableAccounts

    val primary: LinkedAccount? get() = mutableAccounts.value.firstOrNull()

    fun account(provider: ProviderId): LinkedAccount? = mutableAccounts.value.firstOrNull { it.provider == provider }

    /** Adds or replaces the account of [account]'s provider, keeping its place in the list. */
    fun link(account: LinkedAccount) = edit { list ->
        val index = list.indexOfFirst { it.provider == account.provider }
        if (index < 0) list + account else list.toMutableList().also { it[index] = account }
    }

    /**
     * Removes the account and asks the provider to revoke its tokens, best effort: if that fails offline the
     * tokens are still deleted here, and they expire on their own.
     */
    suspend fun unlink(provider: ProviderId) {
        val account = account(provider) ?: return
        edit { list -> list.filter { it.provider != provider } }
        val endpoint = providers(provider)?.revocationEndpoint ?: return
        val token = account.tokens?.accessToken ?: return
        try {
            revoker.execute(HttpRequest("POST", endpoint, mapOf("Authorization" to "Bearer $token")))
        } catch (_: IOException) {
            // Already removed locally; nothing more to do.
        }
    }

    suspend fun accessToken(provider: ProviderId): AccessToken {
        val lock = refreshLocks.getValue(provider)
        return lock.withLock {
            // Read inside the lock: a caller that waited sees the tokens the previous holder just refreshed.
            val account = account(provider) ?: return@withLock AccessToken.NotLinked
            if (account.needsReauth) return@withLock AccessToken.ReauthRequired
            val tokens = account.tokens ?: return@withLock AccessToken.SignInOnly
            if (!tokens.expiresWithin(clock())) return@withLock AccessToken.Ready(tokens.accessToken, refreshed = false)
            refresh(account, tokens)
        }
    }

    /** For a demo control and tests: make the provider's access token look expired. */
    fun expireAccessToken(provider: ProviderId) = edit { list ->
        list.map { if (it.provider == provider) it.copy(tokens = it.tokens?.copy(expiresAtMs = 0)) else it }
    }

    private suspend fun refresh(account: LinkedAccount, tokens: TokenSet): AccessToken {
        val provider = providers(account.provider)
            ?: return AccessToken.Unavailable("${account.provider.title} is not set up")
        return when (val result = tokenClient.refresh(provider, tokens)) {
            is TokenResult.Success -> {
                link(account.copy(tokens = result.tokens))
                AccessToken.Ready(result.tokens.accessToken, refreshed = true)
            }
            is TokenResult.ReauthRequired, is TokenResult.Rejected -> {
                link(account.copy(tokens = null, needsReauth = true))
                AccessToken.ReauthRequired
            }
            is TokenResult.Unavailable -> AccessToken.Unavailable(result.reason)
        }
    }

    private fun edit(change: (List<LinkedAccount>) -> List<LinkedAccount>) {
        mutableAccounts.update(change)
        vault.save(mutableAccounts.value)
    }
}
