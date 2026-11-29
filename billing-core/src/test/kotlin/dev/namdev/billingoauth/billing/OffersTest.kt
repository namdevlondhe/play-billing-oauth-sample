package dev.namdev.billingoauth.billing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OffersTest {

    private val base = offer(PlusMonthly, null, price(4_990_000, "P1M"))
    private val trial = offer(PlusMonthly, "trial", price(0, "P7D", Recurrence.FINITE, 1), price(4_990_000, "P1M"))
    private val intro = offer(
        ProMonthly,
        "intro",
        price(4_990_000, "P1M", Recurrence.FINITE, 3),
        price(9_990_000, "P1M"),
    )
    private val yearly = offer(PlusYearly, null, price(49_990_000, "P1Y"))

    @Test
    fun `first-year cost counts each payment once`() {
        assertEquals(12 * 4_990_000L, base.costMicros())
        assertEquals(3 * 4_990_000L + 9 * 9_990_000L, intro.costMicros())
        assertEquals(49_990_000L, yearly.costMicros())
        // A 7-day trial pushes all twelve monthly payments into the year still; the trial is not free money.
        assertEquals(12 * 4_990_000L, trial.costMicros())
    }

    @Test
    fun `the cheapest offer wins and a tie prefers the promotion`() {
        assertEquals(trial, OfferPicker.best(listOf(base, trial)))
        assertEquals(base, OfferPicker.best(listOf(base, trial), excludeTags = setOf("trial")))
        assertNull(OfferPicker.best(emptyList()))
    }

    @Test
    fun `yearly saving is rounded down`() {
        // 49.99 against 12 x 4.99 = 59.88 is 16.5% cheaper; never promise 17.
        assertEquals(16, OfferPicker.yearlySavingPercent(base, yearly))
        val dearYearly = offer(PlusYearly, null, price(69_990_000, "P1Y"))
        assertNull(OfferPicker.yearlySavingPercent(base, dearYearly))
    }

    @Test
    fun `different currencies are never compared`() {
        val rupees = offer(PlusYearly, null, price(4_990_000_000, "P1Y").copy(currency = "INR"))
        assertNull(OfferPicker.yearlySavingPercent(base, rupees))
    }

    @Test
    fun `describes offers the way a paywall should`() {
        assertEquals("$4.99/month", OfferText.summary(base))
        assertEquals("7-day free trial, then $4.99/month", OfferText.summary(trial))
        assertEquals("$4.99/month for 3 months, then $9.99/month", OfferText.summary(intro))
        val quarterly = offer(PlusMonthly, null, price(12_990_000, "P3M"))
        assertEquals("$12.99 every 3 months", OfferText.summary(quarterly))
        val once = price(9_990_000, "P3M", Recurrence.NON_RECURRING, 1)
        val upfront = offer(PlusMonthly, "upfront", once, price(4_990_000, "P1M"))
        assertEquals("$9.99 for 3 months, then $4.99/month", OfferText.summary(upfront))
    }

    @Test
    fun `the button names the trial when there is one`() {
        assertEquals("Start 7-day free trial", OfferText.callToAction(trial))
        assertEquals("Subscribe", OfferText.callToAction(intro))
    }
}
