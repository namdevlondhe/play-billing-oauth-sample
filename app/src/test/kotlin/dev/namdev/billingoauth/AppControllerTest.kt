package dev.namdev.billingoauth

import android.app.Activity
import android.app.Application
import dev.namdev.billingoauth.auth.AuthorizationRequest
import dev.namdev.billingoauth.auth.ProviderId
import dev.namdev.billingoauth.auth.Providers
import dev.namdev.billingoauth.auth.RedirectInbox
import dev.namdev.billingoauth.auth.parseQuery
import dev.namdev.billingoauth.billing.Notice
import dev.namdev.billingoauth.billing.PlanCatalog
import dev.namdev.billingoauth.billing.PlanChange
import dev.namdev.billingoauth.billing.SubscriptionState
import dev.namdev.billingoauth.billing.Tier
import dev.namdev.billingoauth.billing.demo.DemoCard
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The whole app below the UI: demo sign-in, the paywall rules, purchases and the subscription lifecycle. A plain
 * Application keeps SampleApp's own controller out of the way (it would consume redirects too).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppControllerTest {

    private val errors = mutableListOf<Throwable>()
    private val scope = CoroutineScope(
        SupervisorJob() + UnconfinedTestDispatcher() + CoroutineExceptionHandler { _, e -> errors += e },
    )
    private val app = TestApp(scope)
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).get()
    /** Lazy: the browser-path test builds its own, and two controllers would share the redirect inbox. */
    private val controller by lazy { app.controller() }

    private val state get() = controller.state.value

    @Before
    fun setUp() {
        RedirectInbox.take()
    }

    @After
    fun tearDown() {
        scope.cancel()
        errors.firstOrNull()?.let { throw AssertionError("Coroutine failed", it) }
    }

    private fun signIn(provider: ProviderId) {
        controller.signIn(activity, provider)
        assertEquals(provider, state.consent?.provider)
        controller.answerConsent(approve = true)
    }

    private fun card(tier: Tier) = state.plans.first { it.tier == tier }

    private fun buy(tier: Tier, payWith: DemoCard = DemoCard.APPROVED) {
        controller.choose(activity, card(tier))
        assertNotNull(state.checkout)
        controller.pay(payWith)
    }

    @Test
    fun `signed out, the paywall shows prices but asks to sign in`() {
        assertEquals(StoreStatus.READY, state.store)
        assertEquals(listOf(Tier.PLUS, Tier.PRO), state.plans.map { it.tier })
        assertEquals("7-day free trial, then $4.99/month", card(Tier.PLUS).summary)
        assertTrue(state.plans.all { it.action == "Sign in to subscribe" && !it.enabled })
    }

    @Test
    fun `signing in through the demo consent page links the account`() {
        signIn(ProviderId.MICROSOFT)

        assertEquals("Alex Demo", state.primary?.displayName)
        assertEquals("Signed in with Microsoft as Alex Demo", state.message)
        assertEquals("Start 7-day free trial", card(Tier.PLUS).action)
        assertTrue(card(Tier.PLUS).enabled)
    }

    @Test
    fun `denying consent changes nothing`() {
        controller.signIn(activity, ProviderId.DROPBOX)
        controller.answerConsent(approve = false)
        assertTrue(state.accounts.isEmpty())
        assertNull(state.message)
    }

    @Test
    fun `the browser path completes from the redirect, and a stale redirect is refused`() {
        val browser = app.controller(inAppConsent = false)
        browser.signIn(activity, ProviderId.DROPBOX)
        val uri = app.opened.single()
        assertEquals("S256", parseQuery(uri.substringAfter('?'))["code_challenge_method"])

        RedirectInbox.deliver(app.idp.authorize(uri, approve = true))
        assertEquals(ProviderId.DROPBOX, browser.state.value.primary?.provider)
        assertNull(app.pending.value)

        // The same redirect again: the sign-in it belonged to is over.
        RedirectInbox.deliver(app.idp.authorize(uri, approve = true))
        assertEquals("That sign-in has expired. Start again.", browser.state.value.message)
    }

    @Test
    fun `a trial purchase unlocks Plus and is acknowledged`() {
        signIn(ProviderId.GOOGLE)
        buy(Tier.PLUS)

        assertEquals(Tier.PLUS, state.access.tier)
        assertEquals("You're on Plus. Thanks!", state.message)
        assertTrue(state.current!!.acknowledged)
        assertEquals("Your plan", card(Tier.PLUS).action)
        assertFalse(card(Tier.PLUS).enabled)
        // The trial is used up: the next offer is the regular price.
        assertEquals("$4.99/month", card(Tier.PLUS).summary)
    }

    @Test
    fun `upgrades apply now and downgrades wait for the renewal`() {
        signIn(ProviderId.GOOGLE)
        buy(Tier.PLUS)
        assertEquals("Upgrade now", card(Tier.PRO).action)
        buy(Tier.PRO)
        assertEquals(Tier.PRO, state.access.tier)

        assertEquals("Switch at renewal", card(Tier.PLUS).action)
        buy(Tier.PLUS)
        assertEquals(Tier.PRO, state.access.tier)
        assertEquals(PlanCatalog.PLUS, state.current!!.nextPlan?.productId)

        controller.demo(DemoEvent.RENEW)
        assertEquals(Tier.PLUS, state.access.tier)
    }

    @Test
    fun `the yearly toggle shows yearly prices and the saving`() {
        controller.selectBasePlan(PlanCatalog.YEARLY)
        assertEquals("$49.99/year", card(Tier.PLUS).summary)
        assertEquals(16, card(Tier.PLUS).savingPercent)
    }

    @Test
    fun `a failed renewal warns first, then holds, and fixing it restores access`() {
        signIn(ProviderId.GOOGLE)
        buy(Tier.PLUS)

        controller.demo(DemoEvent.FAIL_RENEWAL)
        assertTrue(state.access.notice is Notice.PaymentIssue)
        assertEquals(Tier.PLUS, state.access.tier)

        controller.demo(DemoEvent.END_GRACE)
        assertEquals(Tier.FREE, state.access.tier)
        assertEquals(Notice.OnHold(Tier.PLUS), state.access.notice)
        val pro = card(Tier.PRO)
        assertTrue(pro.change is PlanChange.ManageInPlay)
        controller.choose(activity, pro)
        assertEquals(
            "https://play.google.com/store/account/subscriptions?sku=plus&package=dev.namdev.billingoauth",
            app.opened.last(),
        )

        controller.demo(DemoEvent.FIX_PAYMENT)
        assertEquals(Tier.PLUS, state.access.tier)
        assertNull(state.access.notice)
    }

    @Test
    fun `a slow payment is pending until it clears`() {
        signIn(ProviderId.GOOGLE)
        buy(Tier.PLUS, DemoCard.SLOW)
        assertEquals(Notice.PaymentPending(Tier.PLUS), state.access.notice)
        assertFalse(card(Tier.PRO).enabled)

        controller.demo(DemoEvent.CLEAR_PAYMENT)
        assertEquals(Tier.PLUS, state.access.tier)
    }

    @Test
    fun `cancelling the sheet is silent and a declined card says so`() {
        signIn(ProviderId.GOOGLE)
        controller.dismissMessage()
        controller.choose(activity, card(Tier.PLUS))
        controller.cancelCheckout()
        assertNull(state.message)

        buy(Tier.PLUS, DemoCard.DECLINED)
        assertEquals(Tier.FREE, state.access.tier)
        assertEquals("The purchase didn't go through. Try again.", state.message)
    }

    @Test
    fun `a subscription stays with the account that bought it`() {
        signIn(ProviderId.MICROSOFT)
        buy(Tier.PRO)
        controller.unlink(ProviderId.MICROSOFT)
        signIn(ProviderId.DROPBOX)

        assertEquals(Tier.FREE, state.access.tier)
        assertEquals("A subscription on this device belongs to another account.", state.message)

        controller.unlink(ProviderId.DROPBOX)
        signIn(ProviderId.MICROSOFT)
        assertEquals(Tier.PRO, state.access.tier)
    }

    @Test
    fun `API calls refresh expired tokens and report revoked access`() {
        signIn(ProviderId.DROPBOX)
        controller.callApi(ProviderId.DROPBOX)
        assertEquals("Dropbox API: HTTP 200", state.apiLog.first())

        controller.demo(DemoEvent.EXPIRE_TOKENS)
        controller.callApi(ProviderId.DROPBOX)
        assertEquals("Dropbox API: HTTP 200, after refreshing the token", state.apiLog.first())

        controller.demo(DemoEvent.REVOKE_DROPBOX)
        controller.demo(DemoEvent.EXPIRE_TOKENS)
        controller.callApi(ProviderId.DROPBOX)
        assertEquals("Dropbox: access was revoked, sign in again", state.apiLog.first())
        assertTrue(state.primary!!.needsReauth)
    }

    @Test
    fun `cancelling keeps access until the paid period ends`() {
        signIn(ProviderId.GOOGLE)
        controller.selectBasePlan(PlanCatalog.YEARLY)
        buy(Tier.PLUS)
        controller.demo(DemoEvent.CANCEL)

        assertEquals(SubscriptionState.CANCELED, state.current!!.state)
        assertTrue(state.access.notice is Notice.Ending)
        app.now = state.current!!.expiryMs
        controller.refresh()
        assertEquals(Tier.FREE, state.access.tier)
    }

    @Test
    fun `the consent request is a real PKCE authorization request`() {
        controller.signIn(activity, ProviderId.MICROSOFT)
        val params = parseQuery(state.consent!!.uri.substringAfter('?'))
        assertEquals(app.pending.value!!.state, params["state"])
        assertEquals(app.pending.value!!.pkce.challenge, params["code_challenge"])
        val expected = AuthorizationRequest.uri(Providers.demo(ProviderId.MICROSOFT), app.pending.value!!)
        assertEquals(expected, state.consent!!.uri)
    }
}
