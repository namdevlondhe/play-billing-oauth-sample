package dev.namdev.billingoauth.ui

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollAction
import dev.namdev.billingoauth.AppState
import dev.namdev.billingoauth.DemoConsent
import dev.namdev.billingoauth.DemoEvent
import dev.namdev.billingoauth.PlanCard
import dev.namdev.billingoauth.ProviderOption
import dev.namdev.billingoauth.auth.LinkedAccount
import dev.namdev.billingoauth.auth.ProviderId
import dev.namdev.billingoauth.auth.TokenSet
import dev.namdev.billingoauth.auth.demo.DemoUser
import dev.namdev.billingoauth.billing.Access
import dev.namdev.billingoauth.billing.BillingPeriod
import dev.namdev.billingoauth.billing.DemoCheckout
import dev.namdev.billingoauth.billing.Notice
import dev.namdev.billingoauth.billing.Offer
import dev.namdev.billingoauth.billing.Plan
import dev.namdev.billingoauth.billing.PlanCatalog
import dev.namdev.billingoauth.billing.PlanChange
import dev.namdev.billingoauth.billing.PricingPhase
import dev.namdev.billingoauth.billing.Recurrence
import dev.namdev.billingoauth.billing.ReplacementMode
import dev.namdev.billingoauth.billing.Tier
import dev.namdev.billingoauth.billing.demo.DemoCard
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val now = 1_796_115_600_000L
    private val calls = mutableListOf<String>()
    private val actions = HomeActions(
        signIn = { calls += "signIn $it" },
        callApi = { calls += "callApi $it" },
        answerConsent = { calls += "consent $it" },
        choose = { calls += "choose ${it.tier}" },
        manage = { calls += "manage" },
        pay = { calls += "pay $it" },
        cancelCheckout = { calls += "cancel" },
        demo = { calls += "demo $it" },
        dismissMessage = { calls += "dismiss" },
    )

    private val providers = ProviderId.entries.map { ProviderOption(it, demo = true) }
    private val plus = Plan(PlanCatalog.PLUS, PlanCatalog.MONTHLY)
    private val account = LinkedAccount(
        ProviderId.MICROSOFT,
        "m-1",
        "Alex Demo",
        "alex@example.com",
        TokenSet("at", "rt", expiresAtMs = now + 42_000, issuedAtMs = now - 18_000),
    )

    private fun card(tier: Tier, action: String, enabled: Boolean, saving: Int? = null) = PlanCard(
        plan = Plan(if (tier == Tier.PLUS) PlanCatalog.PLUS else PlanCatalog.PRO, PlanCatalog.MONTHLY),
        tier = tier,
        summary = "7-day free trial, then $4.99/month",
        action = action,
        enabled = enabled,
        change = PlanChange.NewPurchase,
        offerToken = "t-$tier",
        savingPercent = saving,
    )

    private fun show(state: AppState) = compose.setContent {
        SampleTheme(dark = false) { HomeScreen(state, actions, now = { now }, ticking = false) }
    }

    private fun scrollTo(text: String) = compose.onNode(hasScrollAction()).performScrollToNode(hasText(text))

    @Test
    fun `signed out, every plan asks to sign in and paid features are locked`() {
        show(AppState(providers = providers, plans = listOf(card(Tier.PLUS, "Sign in to subscribe", enabled = false))))

        compose.onAllNodesWithText("Sign in")[0].performClick()
        assertEquals(listOf("signIn GOOGLE"), calls)
        scrollTo("Sign in to subscribe")
        compose.onNode(hasText("Sign in to subscribe") and hasClickAction()).assertIsNotEnabled()
        scrollTo("Sync across devices")
        compose.onNodeWithContentDescription("Sync across devices: Needs Plus").assertIsDisplayed()
    }

    @Test
    fun `a linked account shows its token countdown and calls its API`() {
        show(AppState(providers = providers, accounts = listOf(account)))

        compose.onNodeWithText("Alex Demo · alex@example.com").assertIsDisplayed()
        compose.onNodeWithText("Access token: 0:42").assertIsDisplayed()
        compose.onNodeWithText("primary").assertIsDisplayed()
        compose.onNodeWithText("Call API").performClick()
        assertEquals(listOf("callApi MICROSOFT"), calls)
    }

    @Test
    fun `the notice explains the problem and offers the fix`() {
        val access = Access(Tier.PLUS, Notice.PaymentIssue(Tier.PLUS, now + 3 * 86_400_000L))
        show(AppState(providers = providers, accounts = listOf(account), access = access))

        compose.onNodeWithText(
            "Your Plus payment didn't go through. Update it by 4 Dec 2026 to keep your plan.",
        ).assertIsDisplayed()
        compose.onNodeWithText("Fix payment").performClick()
        assertEquals(listOf("manage"), calls)
    }

    @Test
    fun `an enabled plan button chooses the plan and shows the saving`() {
        show(
            AppState(
                providers = providers,
                accounts = listOf(account),
                basePlan = PlanCatalog.YEARLY,
                plans = listOf(card(Tier.PRO, "Upgrade now", enabled = true, saving = 16)),
            ),
        )
        scrollTo("Upgrade now")
        compose.onNodeWithText("Save 16%").assertIsDisplayed()
        compose.onNode(hasText("Upgrade now") and hasClickAction()).assertIsEnabled().performClick()
        assertEquals(listOf("choose PRO"), calls)
    }

    @Test
    fun `the demo consent page answers allow or cancel`() {
        val consent = DemoConsent(ProviderId.DROPBOX, "uri", DemoUser("d", "Alex Demo", "alex@dropbox.example"))
        show(AppState(providers = providers, consent = consent))

        compose.onNodeWithText("View your basic account information").assertIsDisplayed()
        compose.onNodeWithText("Allow").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(listOf("consent true", "consent false"), calls)
    }

    @Test
    fun `the demo checkout explains a deferred switch and pays with the chosen card`() {
        val offer = Offer(
            plus,
            null,
            "token",
            phases = listOf(PricingPhase(4_990_000, "USD", "$4.99", BillingPeriod.Month, 0, Recurrence.INFINITE)),
        )
        val checkout = DemoCheckout(offer, PlanChange.Switch("old", ReplacementMode.DEFERRED, upgrade = false), "acc")
        show(AppState(providers = providers, checkout = checkout))

        compose.onNodeWithText("Starts at your next renewal. Nothing changes until then.").assertIsDisplayed()
        compose.onNodeWithText("Test card, approves after a delay").performClick()
        assertEquals(listOf("pay ${DemoCard.SLOW}"), calls)
    }

    @Test
    fun `messages can be dismissed and demo events are sent`() {
        show(AppState(providers = providers, message = "Signed in"))
        compose.onNodeWithText("OK").performClick()
        scrollTo("Renewal fails")
        compose.onNodeWithText("Renewal fails").performClick()
        assertEquals(listOf("dismiss", "demo ${DemoEvent.FAIL_RENEWAL}"), calls)
    }

    @Test
    fun `notice texts cover every case`() {
        assertEquals(
            "Plus is on hold because a payment failed. Fix it to get your features back." to "Fix payment",
            noticeText(Notice.OnHold(Tier.PLUS)),
        )
        assertEquals("Waiting for your Pro payment to clear." to null, noticeText(Notice.PaymentPending(Tier.PRO)))
        assertEquals("Plus is paused." to "Resume", noticeText(Notice.Paused(Tier.PLUS, null)))
        assertEquals("expired", formatCountdown(0))
        assertEquals("12:05", formatCountdown(725_000))
    }
}
