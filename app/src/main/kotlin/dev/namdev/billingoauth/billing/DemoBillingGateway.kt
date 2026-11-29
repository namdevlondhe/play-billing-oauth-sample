package dev.namdev.billingoauth.billing

import android.app.Activity
import dev.namdev.billingoauth.billing.demo.DemoCard
import dev.namdev.billingoauth.billing.demo.DemoStore
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** A purchase sheet waiting for the user to pick a test card. */
data class DemoCheckout(val offer: Offer, val change: PlanChange, val obfuscatedAccountId: String?)

/**
 * The demo store behind the same interface as Play. [launch] opens an in-app checkout sheet instead of Play's, and
 * its result comes back on [purchaseUpdates] like `onPurchasesUpdated`.
 */
class DemoBillingGateway(val store: DemoStore) : BillingGateway {

    override val isDemo = true

    private val updates = MutableSharedFlow<PurchasesUpdate>(extraBufferCapacity = 8)
    override val purchaseUpdates: SharedFlow<PurchasesUpdate> = updates
    override val verifier: PurchaseVerifier = store.verifier
    override val acknowledger = Acknowledger { store.acknowledge(it) }

    private val mutableCheckout = MutableStateFlow<DemoCheckout?>(null)
    val checkout: StateFlow<DemoCheckout?> = mutableCheckout

    override suspend fun connect() = BillingCode.OK
    override suspend fun products() = ProductsResult(BillingCode.OK, store.products())
    override suspend fun ownedPurchases() = OwnedResult(BillingCode.OK, store.queryPurchases())

    override fun launch(
        activity: Activity,
        offer: Offer,
        change: PlanChange,
        obfuscatedAccountId: String?,
    ): BillingCode {
        mutableCheckout.value = DemoCheckout(offer, change, obfuscatedAccountId)
        return BillingCode.OK
    }

    fun pay(card: DemoCard) {
        val checkout = mutableCheckout.value ?: return
        mutableCheckout.value = null
        val result = store.purchase(checkout.offer, checkout.change, checkout.obfuscatedAccountId, card)
        updates.tryEmit(PurchasesUpdate(result.code, listOfNotNull(result.purchase)))
    }

    fun cancelCheckout() {
        if (mutableCheckout.value == null) return
        mutableCheckout.value = null
        updates.tryEmit(PurchasesUpdate(BillingCode.USER_CANCELED, emptyList()))
    }

    override fun disconnect() = Unit
}
