package dev.namdev.billingoauth.auth

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.browser.customtabs.CustomTabsIntent
import dev.namdev.billingoauth.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json

/**
 * Opens the provider's authorization page in a Custom Tab. The user sees the real site and its address bar, can
 * use the passwords saved in their browser, and the app never touches the password. A WebView would allow none of
 * that and most providers block it.
 */
object CustomTabLauncher {
    fun open(context: Context, uri: String) {
        val intent = CustomTabsIntent.Builder().setShowTitle(true).build()
        intent.launchUrl(context, Uri.parse(uri))
    }
}

/** Keeps the started sign-in: the verifier and state are needed when the browser comes back. */
interface PendingStore {
    fun save(pending: PendingAuthorization)
    fun load(): PendingAuthorization?
    fun clear()
}

/** Survives process death while the browser is in front. */
class PrefsPendingStore(context: Context) : PendingStore {
    private val prefs = context.getSharedPreferences("oauth_pending", Context.MODE_PRIVATE)

    override fun save(pending: PendingAuthorization) =
        prefs.edit().putString(KEY, Json.encodeToString(PendingAuthorization.serializer(), pending)).apply()

    override fun load(): PendingAuthorization? = prefs.getString(KEY, null)
        ?.let { runCatching { Json.decodeFromString(PendingAuthorization.serializer(), it) }.getOrNull() }

    override fun clear() = prefs.edit().remove(KEY).apply()

    private companion object {
        const val KEY = "pending"
    }
}

/** The last redirect delivered by the browser, waiting for the app to pick it up. */
object RedirectInbox {
    private val mutableRedirect = MutableStateFlow<String?>(null)
    val redirect: StateFlow<String?> = mutableRedirect

    fun deliver(uri: String) {
        mutableRedirect.value = uri
    }

    fun take(): String? = mutableRedirect.value.also { mutableRedirect.value = null }
}

/**
 * The target of `dev.namdev.billingoauth://oauth2redirect`. It never draws: it hands the URL to [RedirectInbox],
 * brings the main screen back over the Custom Tab, and finishes.
 */
class OAuthRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.data?.toString()?.let(RedirectInbox::deliver)
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }
}
