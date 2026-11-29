package dev.namdev.billingoauth.billing

import com.android.billingclient.api.BillingFlowParams.SubscriptionUpdateParams.ReplacementMode as PlayMode
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase

/** Play Billing Library types to the library-free types of billing-core. */
object PlayMapping {

    fun product(details: ProductDetails): Product = Product(
        productId = details.productId,
        title = details.name,
        offers = details.subscriptionOfferDetails.orEmpty().map { offer ->
            Offer(
                plan = Plan(details.productId, offer.basePlanId),
                offerId = offer.offerId,
                token = offer.offerToken,
                tags = offer.offerTags,
                phases = offer.pricingPhases.pricingPhaseList.map { phase ->
                    PricingPhase(
                        priceMicros = phase.priceAmountMicros,
                        currency = phase.priceCurrencyCode,
                        formattedPrice = phase.formattedPrice,
                        period = BillingPeriod.parse(phase.billingPeriod),
                        cycles = phase.billingCycleCount,
                        recurrence = Recurrence.fromPlay(phase.recurrenceMode),
                    )
                },
            )
        },
    )

    fun purchase(purchase: Purchase): PurchaseUpdate = PurchaseUpdate(
        purchaseToken = purchase.purchaseToken,
        productIds = purchase.products,
        state = if (purchase.purchaseState == Purchase.PurchaseState.PENDING) {
            PurchaseState.PENDING
        } else {
            PurchaseState.PURCHASED
        },
        acknowledged = purchase.isAcknowledged,
        autoRenewing = purchase.isAutoRenewing,
        obfuscatedAccountId = purchase.accountIdentifiers?.obfuscatedAccountId,
        suspended = purchase.isSuspended,
    )

    fun replacementMode(mode: ReplacementMode): Int = when (mode) {
        ReplacementMode.WITH_TIME_PRORATION -> PlayMode.WITH_TIME_PRORATION
        ReplacementMode.CHARGE_PRORATED_PRICE -> PlayMode.CHARGE_PRORATED_PRICE
        ReplacementMode.WITHOUT_PRORATION -> PlayMode.WITHOUT_PRORATION
        ReplacementMode.CHARGE_FULL_PRICE -> PlayMode.CHARGE_FULL_PRICE
        ReplacementMode.DEFERRED -> PlayMode.DEFERRED
    }
}

/**
 * Stand-in for a backend when the sample runs against real Play with no server. It trusts the device, cannot
 * tell a hold from a pause, and does not know expiry dates.
 *
 * Do not ship this. Send the token to a server that calls `purchases.subscriptionsv2.get` and listens to
 * real-time developer notifications; that server is the [PurchaseVerifier].
 */
class DeviceOnlyVerifier(private val basePlanOf: (productId: String) -> String?) : PurchaseVerifier {

    override suspend fun verify(purchase: PurchaseUpdate): Verification {
        val productId = purchase.productIds.firstOrNull() ?: return Verification.Rejected("No product")
        val state = when {
            purchase.state == PurchaseState.PENDING -> SubscriptionState.PENDING
            purchase.suspended -> SubscriptionState.ON_HOLD
            purchase.autoRenewing -> SubscriptionState.ACTIVE
            else -> SubscriptionState.CANCELED
        }
        val plan = Plan(productId, basePlanOf(productId).orEmpty())
        val record = SubscriptionRecord(purchase.purchaseToken, plan, state, Long.MAX_VALUE, purchase.acknowledged)
        return Verification.Verified(record)
    }

    /** Without a server, a subscription Play stopped listing can only be assumed over. */
    override suspend fun lookup(purchaseToken: String): Verification = Verification.Rejected("Not listed by Play")
}
