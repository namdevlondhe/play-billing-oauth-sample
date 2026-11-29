package dev.namdev.billingoauth.billing

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Google Play Billing Library 8. The callbacks are wrapped in suspend functions here rather than with billing-ktx,
 * whose 8.x builds need a newer Kotlin compiler than this project uses.
 */
class PlayBillingGateway(context: Context) : BillingGateway {

    override val isDemo = false

    private val updates = MutableSharedFlow<PurchasesUpdate>(extraBufferCapacity = 8)
    override val purchaseUpdates: SharedFlow<PurchasesUpdate> = updates

    private val listener = PurchasesUpdatedListener { result, purchases ->
        updates.tryEmit(PurchasesUpdate(result.code(), purchases.orEmpty().map(PlayMapping::purchase)))
    }

    private val client = BillingClient.newBuilder(context)
        .setListener(listener)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder().enableOneTimeProducts().enablePrepaidPlans().build(),
        )
        // Library 8: reconnects by itself when a call finds the service disconnected.
        .enableAutoServiceReconnection()
        .build()

    private val details = mutableMapOf<String, ProductDetails>()
    private val launchedBasePlans = mutableMapOf<String, String>()
    private val reconnect = ReconnectPolicy()

    override val verifier: PurchaseVerifier = DeviceOnlyVerifier { launchedBasePlans[it] }

    override val acknowledger = Acknowledger { token ->
        val params = AcknowledgePurchaseParams.newBuilder().setPurchaseToken(token).build()
        suspendCancellableCoroutine { continuation ->
            client.acknowledgePurchase(params) { result -> continuation.resume(result.code()) }
        }
    }

    /** Connects, retrying with back-off while Play is temporarily unreachable. */
    override suspend fun connect(): BillingCode {
        if (client.isReady) return BillingCode.OK
        while (true) {
            val code = startConnection()
            if (code == BillingCode.OK) {
                reconnect.onConnected()
                return code
            }
            val retryable = BillingErrors.describe(code)?.recovery == Recovery.RETRY
            val wait = reconnect.nextDelayMs()
            if (!retryable || wait == null) return code
            delay(wait)
        }
    }

    private suspend fun startConnection(): BillingCode = suspendCancellableCoroutine { continuation ->
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (continuation.isActive) continuation.resume(result.code())
            }

            override fun onBillingServiceDisconnected() {
                if (continuation.isActive) continuation.resume(BillingCode.SERVICE_DISCONNECTED)
            }
        })
    }

    override suspend fun products(): ProductsResult {
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(
                PlanCatalog.productIds.map {
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(it)
                        .setProductType(BillingClient.ProductType.SUBS)
                        .build()
                },
            )
            .build()
        return suspendCancellableCoroutine { continuation ->
            client.queryProductDetailsAsync(params) { result, query ->
                val list = query.productDetailsList
                list.forEach { details[it.productId] = it }
                continuation.resume(ProductsResult(result.code(), list.map(PlayMapping::product)))
            }
        }
    }

    /** Includes suspended subscriptions (on hold or paused) so the app can tell the user how to fix them. */
    override suspend fun ownedPurchases(): OwnedResult {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
            .includeSuspendedSubscriptions(true)
            .build()
        return suspendCancellableCoroutine { continuation ->
            client.queryPurchasesAsync(params) { result, purchases ->
                continuation.resume(OwnedResult(result.code(), purchases.map(PlayMapping::purchase)))
            }
        }
    }

    override fun launch(
        activity: Activity,
        offer: Offer,
        change: PlanChange,
        obfuscatedAccountId: String?,
    ): BillingCode {
        val product = details[offer.plan.productId] ?: return BillingCode.ITEM_UNAVAILABLE
        val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(product)
            .setOfferToken(offer.token)
            .build()
        val builder = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(productParams))
        obfuscatedAccountId?.let(builder::setObfuscatedAccountId)
        if (change is PlanChange.Switch) {
            builder.setSubscriptionUpdateParams(
                BillingFlowParams.SubscriptionUpdateParams.newBuilder()
                    .setOldPurchaseToken(change.oldPurchaseToken)
                    .setSubscriptionReplacementMode(PlayMapping.replacementMode(change.mode))
                    .build(),
            )
        }
        launchedBasePlans[offer.plan.productId] = offer.plan.basePlanId
        return client.launchBillingFlow(activity, builder.build()).code()
    }

    override fun disconnect() = client.endConnection()

    private fun BillingResult.code() = BillingCode.fromPlay(responseCode)
}
