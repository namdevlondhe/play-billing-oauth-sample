package dev.namdev.billingoauth.billing

import dev.namdev.billingoauth.billing.SubscriptionState.ACTIVE
import dev.namdev.billingoauth.billing.SubscriptionState.CANCELED
import dev.namdev.billingoauth.billing.SubscriptionState.EXPIRED
import dev.namdev.billingoauth.billing.SubscriptionState.IN_GRACE_PERIOD
import dev.namdev.billingoauth.billing.SubscriptionState.ON_HOLD
import dev.namdev.billingoauth.billing.SubscriptionState.PAUSED
import dev.namdev.billingoauth.billing.SubscriptionState.PENDING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EntitlementsTest {

    private val now = 10 * DAY

    private fun resolve(vararg records: SubscriptionRecord) = EntitlementResolver.resolve(records.toList(), now)

    @Test
    fun `no subscription is the free tier`() {
        assertEquals(Access.Free, resolve())
        assertTrue(Access.Free.allows(Feature.NOTES))
        assertFalse(Access.Free.allows(Feature.CLOUD_SYNC))
    }

    @Test
    fun `an active subscription unlocks its tier and the ones below`() {
        val access = resolve(record(ProMonthly, ACTIVE))
        assertEquals(Tier.PRO, access.tier)
        assertNull(access.notice)
        assertTrue(Feature.entries.all { access.allows(it) })
    }

    @Test
    fun `a grace period keeps access and asks for a new payment method`() {
        val access = resolve(record(PlusMonthly, IN_GRACE_PERIOD, expiryMs = now + 3 * DAY))
        assertEquals(Tier.PLUS, access.tier)
        assertEquals(Notice.PaymentIssue(Tier.PLUS, now + 3 * DAY), access.notice)
        assertEquals(Tier.FREE, resolve(record(PlusMonthly, IN_GRACE_PERIOD, expiryMs = now - 1)).tier)
    }

    @Test
    fun `a cancelled plan runs until its paid period ends`() {
        val access = resolve(record(PlusMonthly, CANCELED, expiryMs = now + DAY))
        assertEquals(Tier.PLUS, access.tier)
        assertEquals(Notice.Ending(Tier.PLUS, now + DAY), access.notice)
        assertEquals(Access.Free, resolve(record(PlusMonthly, CANCELED, expiryMs = now)))
    }

    @Test
    fun `holds, pauses and pending payments give no access but explain why`() {
        assertEquals(Access(Tier.FREE, Notice.OnHold(Tier.PLUS)), resolve(record(PlusMonthly, ON_HOLD)))
        assertEquals(Access(Tier.FREE, Notice.PaymentPending(Tier.PRO)), resolve(record(ProMonthly, PENDING)))
        val paused = record(PlusMonthly, PAUSED).copy(resumeAtMs = now + 20 * DAY)
        assertEquals(Access(Tier.FREE, Notice.Paused(Tier.PLUS, now + 20 * DAY)), resolve(paused))
        assertEquals(Access.Free, resolve(record(PlusMonthly, EXPIRED)))
    }

    @Test
    fun `the highest usable tier wins, but a higher tier on hold is still reported`() {
        val plus = record(PlusMonthly, ACTIVE)
        val access = resolve(plus, record(ProMonthly, ON_HOLD))
        assertEquals(Tier.PLUS, access.tier)
        assertEquals(plus, access.subscription)
        assertEquals(Notice.OnHold(Tier.PRO), access.notice)
        // A lower tier on hold is noise next to an active higher one.
        assertNull(resolve(record(ProMonthly, ACTIVE), record(PlusMonthly, ON_HOLD)).notice)
    }
}
