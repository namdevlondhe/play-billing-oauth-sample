package dev.namdev.billingoauth.billing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BillingErrorsTest {

    @Test
    fun `every Play response code has a rule`() {
        assertNull(BillingErrors.describe(BillingCode.OK))
        BillingCode.entries.filter { it != BillingCode.OK }.forEach { code ->
            val problem = BillingErrors.describe(code)!!
            assertEquals(code, problem.code)
            assertEquals(problem.recovery == Recovery.NONE, problem.message == null)
        }
    }

    @Test
    fun `a cancelled sheet is silent and an owned plan is restored`() {
        assertEquals(Recovery.NONE, BillingErrors.describe(BillingCode.USER_CANCELED)!!.recovery)
        assertEquals(Recovery.REFRESH_PURCHASES, BillingErrors.describe(BillingCode.ITEM_ALREADY_OWNED)!!.recovery)
        assertEquals(Recovery.RETRY, BillingErrors.describe(BillingCode.SERVICE_DISCONNECTED)!!.recovery)
        assertEquals(Recovery.GIVE_UP, BillingErrors.describe(BillingCode.BILLING_UNAVAILABLE)!!.recovery)
    }

    @Test
    fun `unknown codes are treated as a generic error`() {
        assertEquals(BillingCode.ERROR, BillingCode.fromPlay(99))
        assertEquals(BillingCode.NETWORK_ERROR, BillingCode.fromPlay(12))
    }

    @Test
    fun `reconnects back off and stop, until a connection resets them`() {
        val policy = ReconnectPolicy(maxAttempts = 6)
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 16_000L, null), List(7) { policy.nextDelayMs() })
        policy.onConnected()
        assertEquals(1_000L, policy.nextDelayMs())
    }
}
