package dev.namdev.billingoauth.billing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BillingPeriodTest {

    @Test
    fun `parses the periods Play uses`() {
        assertEquals(BillingPeriod(months = 1), BillingPeriod.parse("P1M"))
        assertEquals(BillingPeriod(years = 1), BillingPeriod.parse("P1Y"))
        assertEquals(BillingPeriod(weeks = 1), BillingPeriod.parse("P1W"))
        assertEquals(BillingPeriod(days = 7), BillingPeriod.parse("P7D"))
        assertEquals(BillingPeriod(months = 3), BillingPeriod.parse("P3M"))
        assertEquals("P1Y6M", BillingPeriod.parse("P1Y6M").toString())
    }

    @Test
    fun `rejects anything that is not a billing period`() {
        listOf("", "P", "1M", "PT1H", "P-1M", "month").forEach { text ->
            assertThrows(IllegalArgumentException::class.java) { BillingPeriod.parse(text) }
        }
    }

    @Test
    fun `reads naturally in every position`() {
        val month = BillingPeriod.parse("P1M")
        val quarter = BillingPeriod.parse("P3M")
        val week = BillingPeriod.parse("P7D")
        assertEquals("month", month.label)
        assertEquals("3 months", quarter.label)
        assertEquals("1-month", month.adjective)
        assertEquals("7-day", week.adjective)
        assertEquals("1 month", month.duration)
        assertEquals("7 days", week.duration)
        assertEquals("3 months", (month * 3).duration)
    }

    @Test
    fun `twelve months last as long as a year`() {
        assertEquals(BillingPeriod.Year.approxDays, (BillingPeriod.Month * 12).approxDays, 1e-9)
    }
}
