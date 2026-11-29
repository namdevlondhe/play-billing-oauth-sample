package dev.namdev.billingoauth

import dev.namdev.billingoauth.auth.AccountManager
import dev.namdev.billingoauth.auth.AccountVault
import dev.namdev.billingoauth.auth.BlobStore
import dev.namdev.billingoauth.auth.PendingAuthorization
import dev.namdev.billingoauth.auth.PendingStore
import dev.namdev.billingoauth.auth.Providers
import dev.namdev.billingoauth.auth.SecretBox
import dev.namdev.billingoauth.auth.demo.DemoIdentityProvider
import dev.namdev.billingoauth.billing.DemoBillingGateway
import dev.namdev.billingoauth.billing.demo.DemoStore
import kotlinx.coroutines.CoroutineScope

/** The app wired to the demo store and demo identity provider, with a clock the test controls. */
class TestApp(private val scope: CoroutineScope) {
    var now = START_MS
    val idp = DemoIdentityProvider({ now })
    val store = DemoStore { now }
    val gateway = DemoBillingGateway(store)
    val opened = mutableListOf<String>()
    val pending = MemoryPendingStore()
    val accounts = AccountManager(AccountVault(MemoryBlobStore(), PlainBox), idp, { Providers.demo(it) }) { now }

    /** [inAppConsent] false makes demo providers go through the browser path, as real ones do. */
    fun controller(inAppConsent: Boolean = true) = AppController(
        scope = scope,
        accounts = accounts,
        providers = { Providers.demo(it) },
        transport = idp,
        gateway = gateway,
        pendingStore = pending,
        packageName = "dev.namdev.billingoauth",
        clock = { now },
        demoIdp = if (inAppConsent) idp else null,
        openUrl = { _, url -> opened += url },
    ).also { it.start() }

    companion object {
        /** 1 Dec 2026, 09:00 UTC. */
        const val START_MS = 1_796_115_600_000L
    }
}

class MemoryPendingStore : PendingStore {
    var value: PendingAuthorization? = null
    override fun save(pending: PendingAuthorization) {
        value = pending
    }
    override fun load() = value
    override fun clear() {
        value = null
    }
}

class MemoryBlobStore : BlobStore {
    private var bytes: ByteArray? = null
    override fun read() = bytes
    override fun write(bytes: ByteArray) {
        this.bytes = bytes
    }
    override fun delete() {
        bytes = null
    }
}

/** Robolectric has no Android Keystore; encryption itself is covered in auth-core. */
object PlainBox : SecretBox {
    override fun seal(plain: ByteArray) = plain
    override fun open(sealed: ByteArray) = sealed
}
