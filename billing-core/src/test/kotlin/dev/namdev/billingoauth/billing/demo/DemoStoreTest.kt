package dev.namdev.billingoauth.billing.demo

import dev.namdev.billingoauth.billing.BillingCode
import dev.namdev.billingoauth.billing.EntitlementLedger
import dev.namdev.billingoauth.billing.EntitlementResolver
import dev.namdev.billingoauth.billing.Notice
import dev.namdev.billingoauth.billing.Offer
import dev.namdev.billingoauth.billing.OfferPicker
import dev.namdev.billingoauth.billing.Plan
import dev.namdev.billingoauth.billing.PlanCatalog
import dev.namdev.billingoauth.billing.PlanChange
import dev.namdev.billingoauth.billing.PlanChangePolicy
import dev.namdev.billingoauth.billing.PurchaseProcessor
import dev.namdev.billingoauth.billing.Tier
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs the demo store through the same processor and rules the app uses. */
class DemoStoreTest {

    private var now = 1_000L
    private val store = DemoStore { now }
    private val ledger = EntitlementLedger()
    private val processor = PurchaseProcessor(store.verifier, store::acknowledge, ledger) { "me" }

    private fun access() = EntitlementResolver.resolve(ledger.records.value.values, now)

    private fun best(productId: String, basePlan: String = PlanCatalog.MONTHLY): Offer =
        OfferPicker.best(store.products().first { it.productId == productId }.offersFor(basePlan))!!

    private suspend fun buy(offer: Offer, card: DemoCard = DemoCard.APPROVED): BillingCode {
        val change = PlanChangePolicy.decide(access().subscription ?: store.latest(), offer.plan, now)
        val result = store.purchase(offer, change, "me", card)
        result.purchase?.let { processor.process(listOf(it)) }
        return result.code
    }

    private suspend fun sync() = processor.sync(store.queryPurchases())

    @Test
    fun `a free trial is offered once`() = runTest {
        assertEquals(DemoStore.TRIAL, best(PlanCatalog.PLUS).offerId)
        assertEquals(BillingCode.OK, buy(best(PlanCatalog.PLUS)))
        assertEquals(Tier.PLUS, access().tier)
        assertNull(best(PlanCatalog.PLUS).offerId)
    }

    @Test
    fun `upgrading moves to the new tier at once and acknowledges the new token`() = runTest {
        buy(best(PlanCatalog.PLUS))
        buy(best(PlanCatalog.PRO))

        assertEquals(Tier.PRO, access().tier)
        assertEquals(1, ledger.records.value.size)
        assertTrue(ledger.records.value.values.single().acknowledged)
    }

    @Test
    fun `a downgrade keeps the paid tier until the renewal`() = runTest {
        buy(best(PlanCatalog.PRO))
        buy(best(PlanCatalog.PLUS))
        assertEquals(Tier.PRO, access().tier)
        assertEquals(Plan(PlanCatalog.PLUS, PlanCatalog.MONTHLY), access().subscription!!.nextPlan)

        store.renew()
        sync()
        assertEquals(Tier.PLUS, access().tier)
    }

    @Test
    fun `a failed renewal goes through grace period and account hold`() = runTest {
        buy(best(PlanCatalog.PLUS))
        store.failRenewal()
        sync()
        assertTrue(access().notice is Notice.PaymentIssue)
        assertEquals(Tier.PLUS, access().tier)

        store.endGracePeriod()
        sync()
        assertEquals(Tier.FREE, access().tier)
        assertEquals(Notice.OnHold(Tier.PLUS), access().notice)
        assertTrue(PlanChangePolicy.decide(store.latest(), best(PlanCatalog.PRO).plan, now) is PlanChange.ManageInPlay)

        store.fixPayment()
        processor.process(listOfNotNull(store.queryPurchases().firstOrNull()))
        assertEquals(Tier.PLUS, access().tier)
        assertNull(access().notice)
    }

    @Test
    fun `a slow card stays pending until the payment clears`() = runTest {
        buy(best(PlanCatalog.PLUS), DemoCard.SLOW)
        assertEquals(Notice.PaymentPending(Tier.PLUS), access().notice)

        store.completePendingPayment()
        sync()
        assertEquals(Tier.PLUS, access().tier)
        assertTrue(ledger.records.value.values.single().acknowledged)
    }

    @Test
    fun `declined cards and plans already owned are reported like Play does`() = runTest {
        assertEquals(BillingCode.ERROR, buy(best(PlanCatalog.PLUS), DemoCard.DECLINED))
        buy(best(PlanCatalog.PLUS))
        val again = store.purchase(best(PlanCatalog.PLUS), PlanChange.NewPurchase, "me", DemoCard.APPROVED)
        assertEquals(BillingCode.ITEM_ALREADY_OWNED, again.code)
    }

    @Test
    fun `a cancelled plan runs out at the end of its period`() = runTest {
        buy(best(PlanCatalog.PLUS, PlanCatalog.YEARLY))
        store.cancel()
        sync()
        assertTrue(access().notice is Notice.Ending)

        now = access().subscription!!.expiryMs
        sync()
        assertEquals(Tier.FREE, access().tier)
    }
}
