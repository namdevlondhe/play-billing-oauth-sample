package dev.namdev.billingoauth.billing

import android.app.Activity
import kotlinx.coroutines.flow.SharedFlow

/** What `onPurchasesUpdated` reports after a purchase flow. */
data class PurchasesUpdate(val code: BillingCode, val purchases: List<PurchaseUpdate>)

data class ProductsResult(val code: BillingCode, val products: List<Product>)

data class OwnedResult(val code: BillingCode, val purchases: List<PurchaseUpdate>)

/**
 * The store as the app sees it. [PlayBillingGateway] is Google Play; [DemoBillingGateway] is the in-memory demo
 * store. Everything above this interface is the same for both.
 */
interface BillingGateway {
    val isDemo: Boolean
    val purchaseUpdates: SharedFlow<PurchasesUpdate>
    val verifier: PurchaseVerifier
    val acknowledger: Acknowledger

    suspend fun connect(): BillingCode
    suspend fun products(): ProductsResult
    suspend fun ownedPurchases(): OwnedResult

    /** Starts the purchase sheet; its result arrives on [purchaseUpdates]. */
    fun launch(activity: Activity, offer: Offer, change: PlanChange, obfuscatedAccountId: String?): BillingCode

    fun disconnect()
}

/** Play's subscription center, opened on one subscription when [productId] is known. */
fun manageSubscriptionUrl(packageName: String, productId: String?): String =
    if (productId == null) {
        "https://play.google.com/store/account/subscriptions"
    } else {
        "https://play.google.com/store/account/subscriptions?sku=$productId&package=$packageName"
    }
