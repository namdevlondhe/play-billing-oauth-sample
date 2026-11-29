package dev.namdev.billingoauth.billing

import dev.namdev.billingoauth.billing.SubscriptionState.ACTIVE
import dev.namdev.billingoauth.billing.SubscriptionState.CANCELED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanChangeTest {

    private val now = 10 * DAY

    private fun decide(current: SubscriptionRecord?, target: Plan) = PlanChangePolicy.decide(current, target, now)

    @Test
    fun `without a subscription it is a new purchase`() {
        assertEquals(PlanChange.NewPurchase, decide(null, PlusMonthly))
        assertEquals(PlanChange.NewPurchase, decide(record(PlusMonthly, SubscriptionState.EXPIRED), PlusMonthly))
        assertEquals(PlanChange.NewPurchase, decide(record(PlusMonthly, CANCELED, expiryMs = now), PlusMonthly))
    }

    @Test
    fun `upgrades apply now, downgrades wait for the renewal`() {
        val plus = record(PlusMonthly, ACTIVE, token = "plus")
        val upgrade = PlanChange.Switch("plus", ReplacementMode.CHARGE_PRORATED_PRICE, upgrade = true)
        assertEquals(upgrade, decide(plus, ProMonthly))
        val pro = record(ProMonthly, ACTIVE, token = "pro")
        assertEquals(PlanChange.Switch("pro", ReplacementMode.DEFERRED, upgrade = false), decide(pro, PlusMonthly))
    }

    @Test
    fun `changing only the billing period credits the unused time`() {
        val change = decide(record(PlusMonthly, ACTIVE, token = "plus"), PlusYearly)
        assertEquals(PlanChange.Switch("plus", ReplacementMode.WITH_TIME_PRORATION, upgrade = false), change)
    }

    @Test
    fun `the current plan and a scheduled downgrade cannot be bought again`() {
        val pro = record(ProMonthly, ACTIVE).copy(nextPlan = PlusMonthly)
        assertEquals(PlanChange.Current, decide(pro, ProMonthly))
        assertTrue(decide(pro, PlusMonthly) is PlanChange.NotNow)
    }

    @Test
    fun `blocked states send the user to Google Play`() {
        assertTrue(decide(record(PlusMonthly, SubscriptionState.ON_HOLD), ProMonthly) is PlanChange.ManageInPlay)
        assertTrue(decide(record(PlusMonthly, SubscriptionState.PAUSED), PlusMonthly) is PlanChange.ManageInPlay)
        assertTrue(decide(record(PlusMonthly, SubscriptionState.PENDING), ProMonthly) is PlanChange.NotNow)
        // A cancelled plan that still runs is restored in Play; another plan can be bought over it.
        val cancelled = record(PlusMonthly, CANCELED, expiryMs = now + DAY, token = "c")
        assertTrue(decide(cancelled, PlusMonthly) is PlanChange.ManageInPlay)
        val overCancelled = PlanChange.Switch("c", ReplacementMode.CHARGE_PRORATED_PRICE, upgrade = true)
        assertEquals(overCancelled, decide(cancelled, ProMonthly))
    }
}
