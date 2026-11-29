package dev.namdev.billingoauth

import android.app.Activity
import dev.namdev.billingoauth.auth.AccessToken
import dev.namdev.billingoauth.auth.AccountManager
import dev.namdev.billingoauth.auth.AuthorizationRequest
import dev.namdev.billingoauth.auth.HttpRequest
import dev.namdev.billingoauth.auth.HttpTransport
import dev.namdev.billingoauth.auth.LinkedAccount
import dev.namdev.billingoauth.auth.OAuthProvider
import dev.namdev.billingoauth.auth.OAuthSignIn
import dev.namdev.billingoauth.auth.PendingAuthorization
import dev.namdev.billingoauth.auth.PendingStore
import dev.namdev.billingoauth.auth.ProviderId
import dev.namdev.billingoauth.auth.RedirectInbox
import dev.namdev.billingoauth.auth.SignInResult
import dev.namdev.billingoauth.auth.demo.DemoIdentityProvider
import dev.namdev.billingoauth.auth.demo.DemoUser
import dev.namdev.billingoauth.billing.Access
import dev.namdev.billingoauth.billing.AccountBinding
import dev.namdev.billingoauth.billing.BillingCode
import dev.namdev.billingoauth.billing.BillingErrors
import dev.namdev.billingoauth.billing.BillingGateway
import dev.namdev.billingoauth.billing.DemoBillingGateway
import dev.namdev.billingoauth.billing.DemoCheckout
import dev.namdev.billingoauth.billing.EntitlementLedger
import dev.namdev.billingoauth.billing.EntitlementResolver
import dev.namdev.billingoauth.billing.Offer
import dev.namdev.billingoauth.billing.OfferPicker
import dev.namdev.billingoauth.billing.OfferText
import dev.namdev.billingoauth.billing.Plan
import dev.namdev.billingoauth.billing.PlanCatalog
import dev.namdev.billingoauth.billing.PlanChange
import dev.namdev.billingoauth.billing.PlanChangePolicy
import dev.namdev.billingoauth.billing.Product
import dev.namdev.billingoauth.billing.PurchaseOutcome
import dev.namdev.billingoauth.billing.PurchaseProcessor
import dev.namdev.billingoauth.billing.PurchaseUpdate
import dev.namdev.billingoauth.billing.Recovery
import dev.namdev.billingoauth.billing.ReplacementMode
import dev.namdev.billingoauth.billing.SubscriptionRecord
import dev.namdev.billingoauth.billing.SubscriptionState
import dev.namdev.billingoauth.billing.Tier
import dev.namdev.billingoauth.billing.demo.DemoCard
import dev.namdev.billingoauth.billing.manageSubscriptionUrl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

enum class StoreStatus { CONNECTING, READY, UNAVAILABLE }

/** A sign-in method on the account card. [demo] providers run against the in-app identity provider. */
data class ProviderOption(val id: ProviderId, val demo: Boolean)

/** The demo provider's consent page, shown in the app instead of a browser. */
data class DemoConsent(val provider: ProviderId, val uri: String, val user: DemoUser)

/** One plan on the paywall, with everything decided: price text, button text and what the button does. */
data class PlanCard(
    val plan: Plan,
    val tier: Tier,
    val summary: String,
    val action: String,
    val enabled: Boolean,
    val change: PlanChange,
    val offerToken: String,
    val savingPercent: Int? = null,
)

data class AppState(
    val providers: List<ProviderOption> = emptyList(),
    val accounts: List<LinkedAccount> = emptyList(),
    val access: Access = Access.Free,
    /** The subscription plan changes are decided against, even when it grants nothing (on hold, pending). */
    val current: SubscriptionRecord? = null,
    val basePlan: String = PlanCatalog.MONTHLY,
    val plans: List<PlanCard> = emptyList(),
    val store: StoreStatus = StoreStatus.CONNECTING,
    val demoBilling: Boolean = true,
    val message: String? = null,
    val consent: DemoConsent? = null,
    val checkout: DemoCheckout? = null,
    val apiLog: List<String> = emptyList(),
    val offline: Boolean = false,
) {
    val primary: LinkedAccount? get() = accounts.firstOrNull()
}

/** Things that happen on the store's or the provider's side, triggered from the demo panel. */
enum class DemoEvent(val title: String) {
    CLEAR_PAYMENT("Payment clears"),
    RENEW("Renew now"),
    FAIL_RENEWAL("Renewal fails"),
    END_GRACE("Grace period ends"),
    FIX_PAYMENT("Payment fixed"),
    CANCEL("Cancel"),
    PAUSE("Pause"),
    RESUME("Resume"),
    EXPIRE("Expire"),
    EXPIRE_TOKENS("Expire access tokens"),
    REVOKE_DROPBOX("Dropbox access revoked"),
    TOGGLE_OFFLINE("Network on/off"),
}

/**
 * The app's single state holder. The UI renders [state] and calls these methods; billing and sign-in rules live in
 * billing-core and auth-core, and this class only wires them to the gateway, the browser and the screen.
 */
// Constructor injection of every collaborator keeps the controller testable on the JVM with demo parts.
@Suppress("TooManyFunctions", "LongParameterList")
class AppController(
    private val scope: CoroutineScope,
    private val accounts: AccountManager,
    private val providers: (ProviderId) -> OAuthProvider,
    private val transport: HttpTransport,
    private val gateway: BillingGateway,
    private val pendingStore: PendingStore,
    private val packageName: String,
    private val clock: () -> Long,
    private val demoIdp: DemoIdentityProvider? = null,
    private val openUrl: (Activity, String) -> Unit = { _, _ -> },
    private val googleSignIn: (suspend (Activity, String) -> SignInResult)? = null,
) {
    private val ledger = EntitlementLedger()
    private val processor = PurchaseProcessor(gateway.verifier, gateway.acknowledger, ledger) {
        accounts.primary?.let { AccountBinding.obfuscatedId(it.appUserId) }
    }
    private val signIn = OAuthSignIn(transport, clock)
    private var products: List<Product> = emptyList()

    private val mutableState = MutableStateFlow(
        AppState(
            providers = ProviderId.entries.map { id ->
                val native = id == ProviderId.GOOGLE && googleSignIn != null
                ProviderOption(id, demo = providers(id).isDemo && !native)
            },
            demoBilling = gateway.isDemo,
        ),
    )
    val state: StateFlow<AppState> = mutableState

    fun start() {
        scope.launch {
            accounts.accounts.collect { list -> mutableState.update { it.copy(accounts = list) } }
        }
        scope.launch {
            // Purchases belong to the primary account; when it changes, nothing carries over.
            accounts.accounts.map { it.firstOrNull()?.appUserId }.distinctUntilChanged().collect {
                ledger.clear()
                refresh()
            }
        }
        scope.launch { ledger.records.collect { recompute() } }
        scope.launch { gateway.purchaseUpdates.collect { onPurchasesUpdated(it.code, it.purchases) } }
        (gateway as? DemoBillingGateway)?.let { demo ->
            scope.launch { demo.checkout.collect { checkout -> mutableState.update { it.copy(checkout = checkout) } } }
        }
        scope.launch {
            RedirectInbox.redirect.filterNotNull().collect {
                RedirectInbox.take()?.let { uri -> completeSignIn(uri) }
            }
        }
    }

    // Sign-in

    fun signIn(activity: Activity, provider: ProviderId) {
        val config = providers(provider)
        val google = googleSignIn
        if (provider == ProviderId.GOOGLE && google != null) {
            scope.launch {
                val nonce = PendingAuthorization.start(config, clock()).nonce.orEmpty()
                handle(google(activity, nonce))
            }
            return
        }
        val pending = PendingAuthorization.start(config, clock())
        pendingStore.save(pending)
        val uri = AuthorizationRequest.uri(config, pending)
        val idp = demoIdp
        if (config.isDemo && idp != null) {
            mutableState.update { it.copy(consent = DemoConsent(provider, uri, idp.userFor(provider))) }
        } else {
            openUrl(activity, uri)
        }
    }

    /** The demo consent page's buttons; the answer travels through the same redirect handling as a browser's. */
    fun answerConsent(approve: Boolean) {
        val consent = mutableState.value.consent ?: return
        val idp = demoIdp ?: return
        mutableState.update { it.copy(consent = null) }
        scope.launch { completeSignIn(idp.authorize(consent.uri, approve)) }
    }

    private suspend fun completeSignIn(redirect: String) {
        val pending = pendingStore.load()
        pendingStore.clear()
        if (pending == null) {
            show("That sign-in has expired. Start again.")
            return
        }
        handle(signIn.complete(providers(pending.provider), pending, redirect))
    }

    private fun handle(result: SignInResult) {
        when (result) {
            is SignInResult.Success -> {
                accounts.link(result.account)
                show("Signed in with ${result.account.provider.title} as ${result.account.displayName}")
            }
            SignInResult.Cancelled -> Unit
            is SignInResult.Failed -> show(result.message)
        }
    }

    fun unlink(provider: ProviderId) {
        scope.launch {
            accounts.unlink(provider)
            show("${provider.title} unlinked")
        }
    }

    /** Calls the provider's API, refreshing the access token first if it is about to expire. */
    fun callApi(provider: ProviderId) {
        scope.launch {
            val config = providers(provider)
            val line = when (val token = accounts.accessToken(provider)) {
                is AccessToken.Ready -> {
                    val endpoint = config.apiEndpoint ?: return@launch
                    val status = try {
                        val auth = mapOf("Authorization" to "Bearer ${token.value}")
                        transport.execute(HttpRequest(config.apiMethod, endpoint, auth)).status
                    } catch (e: IOException) {
                        return@launch log("${provider.title}: offline (${e.message})")
                    }
                    "${provider.title} API: HTTP $status" + if (token.refreshed) ", after refreshing the token" else ""
                }
                AccessToken.ReauthRequired -> "${provider.title}: access was revoked, sign in again"
                is AccessToken.Unavailable -> "${provider.title}: couldn't refresh (${token.reason})"
                AccessToken.SignInOnly -> "${provider.title}: signed in, no API access requested"
                AccessToken.NotLinked -> "${provider.title}: not linked"
            }
            log(line)
        }
    }

    // Billing

    fun selectBasePlan(basePlanId: String) {
        mutableState.update { it.copy(basePlan = basePlanId) }
        recompute()
    }

    fun choose(activity: Activity, card: PlanCard) {
        val state = mutableState.value
        val account = state.primary ?: return show("Sign in to subscribe")
        when (val change = card.change) {
            is PlanChange.ManageInPlay -> manageSubscription(activity)
            is PlanChange.NotNow -> show(change.reason)
            PlanChange.Current -> Unit
            PlanChange.NewPurchase, is PlanChange.Switch -> {
                val offer = products.flatMap { it.offers }.firstOrNull { it.token == card.offerToken } ?: return
                val code = gateway.launch(activity, offer, change, AccountBinding.obfuscatedId(account.appUserId))
                if (code != BillingCode.OK) onPurchasesUpdated(code, emptyList())
            }
        }
    }

    fun manageSubscription(activity: Activity) =
        openUrl(activity, manageSubscriptionUrl(packageName, mutableState.value.current?.plan?.productId))

    fun pay(card: DemoCard) = (gateway as? DemoBillingGateway)?.pay(card)

    fun cancelCheckout() = (gateway as? DemoBillingGateway)?.cancelCheckout()

    /** Products and owned purchases, again. Called on start, on resume, and after anything that may change them. */
    fun refresh() {
        scope.launch {
            val code = gateway.connect()
            if (code != BillingCode.OK) {
                mutableState.update { it.copy(store = StoreStatus.UNAVAILABLE) }
                BillingErrors.describe(code)?.message?.let(::show)
                return@launch
            }
            val result = gateway.products()
            if (result.code == BillingCode.OK) products = result.products
            val status = if (products.isEmpty()) StoreStatus.UNAVAILABLE else StoreStatus.READY
            mutableState.update { it.copy(store = status) }
            if (accounts.primary == null) {
                ledger.clear()
            } else {
                val owned = gateway.ownedPurchases()
                if (owned.code == BillingCode.OK) report(processor.sync(owned.purchases), quiet = true)
            }
            recompute()
        }
    }

    private fun onPurchasesUpdated(code: BillingCode, purchases: List<PurchaseUpdate>) {
        if (code == BillingCode.OK) {
            scope.launch {
                report(processor.process(purchases), quiet = false)
                // Offer eligibility changes after a purchase (a trial is used up): ask Play again.
                refresh()
            }
            return
        }
        val problem = BillingErrors.describe(code) ?: return
        problem.message?.let(::show)
        if (problem.recovery == Recovery.REFRESH_PURCHASES) refresh()
    }

    private fun report(outcomes: List<PurchaseOutcome>, quiet: Boolean) {
        val line = outcomes.firstNotNullOfOrNull { outcome ->
            when (outcome) {
                is PurchaseOutcome.Granted -> if (quiet) null else "You're on ${outcome.record.tier.title}. Thanks!"
                is PurchaseOutcome.Pending -> if (quiet) null else "Payment pending. Your plan starts when it clears."
                is PurchaseOutcome.Rejected -> "That purchase couldn't be verified."
                is PurchaseOutcome.OtherAccount -> "A subscription on this device belongs to another account."
                is PurchaseOutcome.VerifyLater -> "Couldn't check your purchase. It will be checked again."
                is PurchaseOutcome.AcknowledgeLater -> null
            }
        }
        line?.let(::show)
        recompute()
    }

    private fun recompute() {
        val now = clock()
        val records = ledger.records.value.values
        val access = EntitlementResolver.resolve(records, now)
        val current = access.subscription ?: records
            .filter { it.state in Blocking }
            .maxByOrNull { it.tier.ordinal }
        mutableState.update { state ->
            val plans = plans(state.basePlan, current, signedIn = state.primary != null, now)
            state.copy(access = access, current = current, plans = plans)
        }
    }

    private fun plans(basePlan: String, current: SubscriptionRecord?, signedIn: Boolean, now: Long): List<PlanCard> =
        products.mapNotNull { product ->
            val offer = OfferPicker.best(product.offersFor(basePlan)) ?: return@mapNotNull null
            val change = PlanChangePolicy.decide(current, offer.plan, now)
            val monthly = OfferPicker.best(product.offersFor(PlanCatalog.MONTHLY))
            val saving = if (basePlan == PlanCatalog.YEARLY && monthly != null) {
                OfferPicker.yearlySavingPercent(monthly, offer)
            } else {
                null
            }
            PlanCard(
                plan = offer.plan,
                tier = PlanCatalog.tierOf(offer.plan),
                summary = OfferText.summary(offer),
                action = if (signedIn) actionText(change, offer) else "Sign in to subscribe",
                enabled = signedIn && change != PlanChange.Current && change !is PlanChange.NotNow,
                change = change,
                offerToken = offer.token,
                savingPercent = saving,
            )
        }

    private fun actionText(change: PlanChange, offer: Offer): String = when (change) {
        PlanChange.NewPurchase -> OfferText.callToAction(offer)
        is PlanChange.Switch -> when {
            change.upgrade -> "Upgrade now"
            change.mode == ReplacementMode.DEFERRED -> "Switch at renewal"
            else -> "Switch to ${offer.plan.basePlanId}"
        }
        PlanChange.Current -> "Your plan"
        is PlanChange.ManageInPlay -> "Manage in Google Play"
        is PlanChange.NotNow -> change.reason
    }

    // Demo panel

    fun demo(event: DemoEvent) {
        val store = (gateway as? DemoBillingGateway)?.store
        val idp = demoIdp
        when (event) {
            DemoEvent.CLEAR_PAYMENT -> store?.completePendingPayment()
            DemoEvent.RENEW -> store?.renew()
            DemoEvent.FAIL_RENEWAL -> store?.failRenewal()
            DemoEvent.END_GRACE -> store?.endGracePeriod()
            DemoEvent.FIX_PAYMENT -> store?.fixPayment()
            DemoEvent.CANCEL -> store?.cancel()
            DemoEvent.PAUSE -> store?.pause()
            DemoEvent.RESUME -> store?.resume()
            DemoEvent.EXPIRE -> store?.expire()
            DemoEvent.EXPIRE_TOKENS -> ProviderId.entries.forEach(accounts::expireAccessToken)
            DemoEvent.REVOKE_DROPBOX -> idp?.revokeAll(ProviderId.DROPBOX)
            DemoEvent.TOGGLE_OFFLINE -> idp?.let {
                it.offline = !it.offline
                mutableState.update { state -> state.copy(offline = it.offline) }
            }
        }
        refresh()
    }

    fun dismissMessage() = mutableState.update { it.copy(message = null) }

    private fun show(message: String) = mutableState.update { it.copy(message = message) }

    private fun log(line: String) = mutableState.update { it.copy(apiLog = (listOf(line) + it.apiLog).take(LOG_LINES)) }

    private companion object {
        const val LOG_LINES = 4
        val Blocking = setOf(SubscriptionState.ON_HOLD, SubscriptionState.PAUSED, SubscriptionState.PENDING)
    }
}
