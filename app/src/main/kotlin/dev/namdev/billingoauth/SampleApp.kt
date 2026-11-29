package dev.namdev.billingoauth

import android.app.Application
import android.content.Context
import dev.namdev.billingoauth.auth.AccountManager
import dev.namdev.billingoauth.auth.AccountVault
import dev.namdev.billingoauth.auth.CustomTabLauncher
import dev.namdev.billingoauth.auth.FileBlobStore
import dev.namdev.billingoauth.auth.GoogleSignIn
import dev.namdev.billingoauth.auth.HttpRequest
import dev.namdev.billingoauth.auth.HttpTransport
import dev.namdev.billingoauth.auth.KeystoreSecretBox
import dev.namdev.billingoauth.auth.OAuthProvider
import dev.namdev.billingoauth.auth.PrefsPendingStore
import dev.namdev.billingoauth.auth.ProviderId
import dev.namdev.billingoauth.auth.Providers
import dev.namdev.billingoauth.auth.UrlConnectionTransport
import dev.namdev.billingoauth.auth.demo.DemoIdentityProvider
import dev.namdev.billingoauth.billing.DemoBillingGateway
import dev.namdev.billingoauth.billing.PlayBillingGateway
import dev.namdev.billingoauth.billing.demo.DemoStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/** Which providers and which store are real in this build; see app/build.gradle.kts. */
data class AppConfig(
    val googleServerClientId: String = BuildConfig.GOOGLE_SERVER_CLIENT_ID,
    val microsoftClientId: String = BuildConfig.MICROSOFT_CLIENT_ID,
    val dropboxAppKey: String = BuildConfig.DROPBOX_APP_KEY,
    val playBilling: Boolean = BuildConfig.PLAY_BILLING,
) {
    fun provider(id: ProviderId): OAuthProvider = when (id) {
        ProviderId.MICROSOFT -> microsoftClientId.takeIf { it.isNotBlank() }?.let { Providers.microsoft(it) }
        ProviderId.DROPBOX -> dropboxAppKey.takeIf { it.isNotBlank() }?.let { Providers.dropbox(it) }
        // Real Google sign-in goes through Credential Manager, not this OAuth flow.
        ProviderId.GOOGLE -> null
    } ?: Providers.demo(id)
}

/** Sends demo-provider URLs to the in-app identity provider and everything else to the network. */
class RoutingTransport(private val demo: HttpTransport, private val network: HttpTransport) : HttpTransport {
    override suspend fun execute(request: HttpRequest) =
        if (request.url.startsWith(Providers.DEMO_BASE)) demo.execute(request) else network.execute(request)
}

class SampleApp : Application() {
    lateinit var controller: AppController
        private set

    override fun onCreate() {
        super.onCreate()
        controller = createController(this, AppConfig())
        controller.start()
    }

    companion object {
        fun createController(context: Context, config: AppConfig): AppController {
            val clock = System::currentTimeMillis
            val idp = DemoIdentityProvider(clock)
            val transport = RoutingTransport(idp, UrlConnectionTransport())
            // noBackupFilesDir: tokens must never end up in a cloud backup.
            val vault = AccountVault(FileBlobStore(File(context.noBackupFilesDir, "accounts.bin")), KeystoreSecretBox())
            val accounts = AccountManager(vault, transport, config::provider, clock)
            val gateway = if (config.playBilling) PlayBillingGateway(context) else DemoBillingGateway(DemoStore(clock))
            val google = config.googleServerClientId.takeIf { it.isNotBlank() }?.let(::GoogleSignIn)
            return AppController(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
                accounts = accounts,
                providers = config::provider,
                transport = transport,
                gateway = gateway,
                pendingStore = PrefsPendingStore(context),
                packageName = context.packageName,
                clock = clock,
                demoIdp = idp,
                openUrl = { activity, url -> CustomTabLauncher.open(activity, url) },
                googleSignIn = google?.let { g -> { activity, nonce -> g.signIn(activity, nonce) } },
            )
        }
    }
}
