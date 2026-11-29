// In Play's package: ProductDetails' JSON constructor is package-private, and this test feeds it the JSON shape
// Play returns so the mapping is checked against the real Billing Library classes, not hand-made fakes.
package com.android.billingclient.api

import dev.namdev.billingoauth.billing.BillingPeriod
import dev.namdev.billingoauth.billing.OfferText
import dev.namdev.billingoauth.billing.PlayMapping
import dev.namdev.billingoauth.billing.PurchaseState
import dev.namdev.billingoauth.billing.Recurrence
import dev.namdev.billingoauth.billing.ReplacementMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayMappingTest {

    private val productJson = """
        {"productId":"plus","type":"subs","title":"Plus (Sample)","name":"Plus","description":"Sync",
         "localizedIn":["en-US"],"skuDetailsToken":"sku-token",
         "subscriptionOfferDetails":[
           {"offerIdToken":"base-token","basePlanId":"monthly","offerTags":[],
            "pricingPhases":[{"priceAmountMicros":4990000,"priceCurrencyCode":"USD","formattedPrice":"$4.99",
                              "billingPeriod":"P1M","recurrenceMode":1,"billingCycleCount":0}]},
           {"offerIdToken":"trial-token","basePlanId":"monthly","offerId":"free-trial","offerTags":["free-trial"],
            "pricingPhases":[{"priceAmountMicros":0,"priceCurrencyCode":"USD","formattedPrice":"Free",
                              "billingPeriod":"P1W","recurrenceMode":2,"billingCycleCount":1},
                             {"priceAmountMicros":4990000,"priceCurrencyCode":"USD","formattedPrice":"$4.99",
                              "billingPeriod":"P1M","recurrenceMode":1,"billingCycleCount":0}]}]}
    """.trimIndent()

    @Test
    fun `maps Play product details with every offer and phase`() {
        val product = PlayMapping.product(ProductDetails(productJson))

        assertEquals("plus", product.productId)
        assertEquals(2, product.offers.size)
        val base = product.offers.first()
        assertNull(base.offerId)
        assertEquals("base-token", base.token)
        val trial = product.offers.last()
        assertEquals("free-trial", trial.offerId)
        assertEquals(listOf("free-trial"), trial.tags)
        assertEquals(BillingPeriod(weeks = 1), trial.phases.first().period)
        assertEquals(Recurrence.FINITE, trial.phases.first().recurrence)
        assertEquals("1-week free trial, then $4.99/month", OfferText.summary(trial))
    }

    private fun purchase(state: Int, acknowledged: Boolean = false, suspended: Boolean = false) = Purchase(
        """{"orderId":"GPA.1","packageName":"dev.namdev.billingoauth","productIds":["pro"],"purchaseTime":1,
            "purchaseState":$state,"purchaseToken":"tok","obfuscatedAccountId":"abc","quantity":1,
            "autoRenewing":true,"acknowledged":$acknowledged,"suspended":$suspended}""",
        "signature",
    )

    @Test
    fun `maps purchases including pending and suspended ones`() {
        val bought = PlayMapping.purchase(purchase(state = 0, acknowledged = true))
        assertEquals("tok", bought.purchaseToken)
        assertEquals(listOf("pro"), bought.productIds)
        assertEquals(PurchaseState.PURCHASED, bought.state)
        assertTrue(bought.acknowledged)
        assertEquals("abc", bought.obfuscatedAccountId)
        assertFalse(bought.suspended)

        // In the purchase JSON, 4 means pending.
        assertEquals(PurchaseState.PENDING, PlayMapping.purchase(purchase(state = 4)).state)
        assertTrue(PlayMapping.purchase(purchase(state = 0, suspended = true)).suspended)
    }

    @Test
    fun `replacement modes match the Billing Library constants`() {
        val mode = BillingFlowParams.SubscriptionUpdateParams.ReplacementMode::class.java
        ReplacementMode.entries.forEach { ours ->
            assertEquals(ours.name, mode.getField(ours.name).getInt(null), PlayMapping.replacementMode(ours))
            assertEquals(ours.playValue, PlayMapping.replacementMode(ours))
        }
    }
}
