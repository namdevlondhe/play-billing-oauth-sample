package dev.namdev.billingoauth.billing.demo

import dev.namdev.billingoauth.billing.BillingCode
import dev.namdev.billingoauth.billing.BillingPeriod
import dev.namdev.billingoauth.billing.Offer
import dev.namdev.billingoauth.billing.Plan
import dev.namdev.billingoauth.billing.PlanCatalog
import dev.namdev.billingoauth.billing.PlanChange
import dev.namdev.billingoauth.billing.PricingPhase
import dev.namdev.billingoauth.billing.Product
import dev.namdev.billingoauth.billing.PurchaseState
import dev.namdev.billingoauth.billing.PurchaseUpdate
import dev.namdev.billingoauth.billing.PurchaseVerifier
import dev.namdev.billingoauth.billing.Recurrence
import dev.namdev.billingoauth.billing.ReplacementMode
import dev.namdev.billingoauth.billing.SubscriptionRecord
import dev.namdev.billingoauth.billing.SubscriptionState
import dev.namdev.billingoauth.billing.Verification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Test payment methods, like the ones Play offers to license testers. */
enum class DemoCard(val title: String) {
    APPROVED("Test card, always approves"),
    SLOW("Test card, approves after a delay"),
    DECLINED("Test card, always declines"),
}

data class DemoPurchaseResult(val code: BillingCode, val purchase: PurchaseUpdate? = null)

/**
 * Google Play and the app's backend in one in-memory object, so the whole subscription lifecycle can be shown and
 * tested without a Play Console account: offers with trial eligibility, pending payments, upgrades and deferred
 * downgrades, grace periods, account holds, pauses, cancellations and expiry.
 *
 * The app talks to it through the same interfaces as the real thing; nothing else in the app knows it is a demo.
 * Each lifecycle event is its own small function, which is why the class has many.
 */
@Suppress("TooManyFunctions")
class DemoStore(private val clock: () -> Long) {

    private class Subscription(var record: SubscriptionRecord, val accountId: String?, val replaces: String?)

    private val subscriptions = linkedMapOf<String, Subscription>()
    private var nextToken = 1
    private var trialUsed = false
    private var introUsed = false

    private val mutableVersion = MutableStateFlow(0)

    /** Bumped on every change made outside a purchase (renewals, failed payments …), so the app can refresh. */
    val version: StateFlow<Int> = mutableVersion

    fun products(): List<Product> = PlanCatalog.productIds.map { productId ->
        val title = PlanCatalog.tierOf(productId).title
        Product(productId, title, offers(productId))
    }

    fun purchase(offer: Offer, change: PlanChange, accountId: String?, card: DemoCard): DemoPurchaseResult {
        if (card == DemoCard.DECLINED) return DemoPurchaseResult(BillingCode.ERROR)
        val existing = subscriptions.values.firstOrNull { live(it.record) }
        if (change is PlanChange.NewPurchase && existing != null && existing.record.plan == offer.plan) {
            return DemoPurchaseResult(BillingCode.ITEM_ALREADY_OWNED)
        }
        val now = clock()
        val token = "demo-token-${nextToken++}"
        val record = when (change) {
            is PlanChange.Switch -> switch(change, offer.plan, token, now)
                ?: return DemoPurchaseResult(BillingCode.ITEM_NOT_OWNED)
            else -> firstPurchase(offer, token, now)
        }
        val pending = card == DemoCard.SLOW
        val stored = if (pending) record.copy(state = SubscriptionState.PENDING) else record
        subscriptions[token] = Subscription(stored, accountId, (change as? PlanChange.Switch)?.oldPurchaseToken)
        return DemoPurchaseResult(BillingCode.OK, update(token))
    }

    fun acknowledge(purchaseToken: String): BillingCode {
        val subscription = subscriptions[purchaseToken] ?: return BillingCode.ITEM_NOT_OWNED
        subscription.record = subscription.record.copy(acknowledged = true)
        return BillingCode.OK
    }

    /** What `queryPurchasesAsync` returns: pending and usable subscriptions only, never holds, pauses or expired. */
    fun queryPurchases(): List<PurchaseUpdate> = subscriptions.keys.mapNotNull { update(it) }

    /** The backend's answer for a purchase token. */
    val verifier = object : PurchaseVerifier {
        override suspend fun verify(purchase: PurchaseUpdate) = lookup(purchase.purchaseToken)

        override suspend fun lookup(purchaseToken: String): Verification {
            val subscription = subscriptions[purchaseToken] ?: return Verification.Rejected("Unknown purchase token")
            return Verification.Verified(subscription.record, subscription.replaces)
        }
    }

    /** The subscription the demo controls act on: the newest one that is not over. */
    fun latest(): SubscriptionRecord? =
        subscriptions.values.lastOrNull { it.record.state != SubscriptionState.EXPIRED }?.record

    // Lifecycle events that happen on Play's side, triggered from the demo controls.

    fun completePendingPayment() = change(SubscriptionState.PENDING) { it.copy(state = SubscriptionState.ACTIVE) }

    fun renew() = changeAny(setOf(SubscriptionState.ACTIVE, SubscriptionState.IN_GRACE_PERIOD)) {
        val plan = it.nextPlan ?: it.plan
        it.copy(plan = plan, nextPlan = null, state = SubscriptionState.ACTIVE, expiryMs = clock() + periodMs(plan))
    }

    fun failRenewal() = change(SubscriptionState.ACTIVE) {
        it.copy(state = SubscriptionState.IN_GRACE_PERIOD, expiryMs = clock() + GRACE_MS)
    }

    fun endGracePeriod() = change(SubscriptionState.IN_GRACE_PERIOD) { it.copy(state = SubscriptionState.ON_HOLD) }

    fun fixPayment() = changeAny(setOf(SubscriptionState.IN_GRACE_PERIOD, SubscriptionState.ON_HOLD)) {
        it.copy(state = SubscriptionState.ACTIVE, expiryMs = clock() + periodMs(it.plan))
    }

    fun cancel() = changeAny(setOf(SubscriptionState.ACTIVE, SubscriptionState.IN_GRACE_PERIOD)) {
        it.copy(state = SubscriptionState.CANCELED, nextPlan = null)
    }

    fun pause() = change(SubscriptionState.ACTIVE) {
        it.copy(state = SubscriptionState.PAUSED, resumeAtMs = it.expiryMs + periodMs(it.plan))
    }

    fun resume() = change(SubscriptionState.PAUSED) {
        it.copy(state = SubscriptionState.ACTIVE, resumeAtMs = null, expiryMs = clock() + periodMs(it.plan))
    }

    fun expire() = changeAny(SubscriptionState.entries.toSet()) {
        it.copy(state = SubscriptionState.EXPIRED, expiryMs = minOf(it.expiryMs, clock()))
    }

    private fun firstPurchase(offer: Offer, token: String, now: Long): SubscriptionRecord {
        if (offer.offerId == TRIAL) trialUsed = true
        if (offer.offerId == INTRO) introUsed = true
        val firstPeriod = offer.phases.first().length ?: offer.regular.period
        val expiry = now + daysMs(firstPeriod)
        return SubscriptionRecord(token, offer.plan, SubscriptionState.ACTIVE, expiry, acknowledged = false)
    }

    private fun switch(change: PlanChange.Switch, target: Plan, token: String, now: Long): SubscriptionRecord? {
        val old = subscriptions[change.oldPurchaseToken]?.takeIf { live(it.record) } ?: return null
        val from = old.record
        old.record = from.copy(state = SubscriptionState.EXPIRED, expiryMs = now)
        val expiry = when (change.mode) {
            ReplacementMode.DEFERRED -> from.expiryMs
            ReplacementMode.CHARGE_PRORATED_PRICE -> from.expiryMs
            ReplacementMode.WITHOUT_PRORATION -> from.expiryMs
            ReplacementMode.WITH_TIME_PRORATION -> now + creditMs(from, target, now)
            ReplacementMode.CHARGE_FULL_PRICE -> now + periodMs(target) + creditMs(from, target, now)
        }
        val plan = if (change.mode == ReplacementMode.DEFERRED) from.plan else target
        val next = if (change.mode == ReplacementMode.DEFERRED) target else null
        return SubscriptionRecord(token, plan, SubscriptionState.ACTIVE, expiry, acknowledged = false, nextPlan = next)
    }

    /** The unused time of [from], converted to time on [target] at its price. */
    private fun creditMs(from: SubscriptionRecord, target: Plan, now: Long): Long {
        val unused = (from.expiryMs - now).coerceAtLeast(0)
        return (unused * pricePerDay(from.plan) / pricePerDay(target)).toLong()
    }

    private fun pricePerDay(plan: Plan): Double {
        val regular = offers(plan.productId, ignoreEligibility = true)
            .first { it.isBasePlan && it.plan == plan }
            .regular
        return regular.priceMicros / regular.period.approxDays
    }

    private fun update(token: String): PurchaseUpdate? {
        val subscription = subscriptions.getValue(token)
        val record = subscription.record
        if (!live(record) && record.state != SubscriptionState.PENDING) return null
        return PurchaseUpdate(
            purchaseToken = token,
            productIds = listOf(record.plan.productId),
            state = if (record.state == SubscriptionState.PENDING) PurchaseState.PENDING else PurchaseState.PURCHASED,
            acknowledged = record.acknowledged,
            autoRenewing = record.state != SubscriptionState.CANCELED,
            obfuscatedAccountId = subscription.accountId,
        )
    }

    private fun live(record: SubscriptionRecord) = when (record.state) {
        SubscriptionState.ACTIVE, SubscriptionState.IN_GRACE_PERIOD -> true
        SubscriptionState.CANCELED -> clock() < record.expiryMs
        else -> false
    }

    private fun change(from: SubscriptionState, edit: (SubscriptionRecord) -> SubscriptionRecord) =
        changeAny(setOf(from), edit)

    private fun changeAny(from: Set<SubscriptionState>, edit: (SubscriptionRecord) -> SubscriptionRecord): Boolean {
        val subscription = subscriptions.values.lastOrNull { it.record.state in from } ?: return false
        subscription.record = edit(subscription.record)
        mutableVersion.update { it + 1 }
        return true
    }

    private fun offers(productId: String, ignoreEligibility: Boolean = false): List<Offer> {
        val prices = Prices.getValue(productId)
        val base = listOf(
            offer(Plan(productId, PlanCatalog.MONTHLY), null, phase(prices.first, BillingPeriod.Month)),
            offer(Plan(productId, PlanCatalog.YEARLY), null, phase(prices.second, BillingPeriod.Year)),
        )
        val monthly = Plan(productId, PlanCatalog.MONTHLY)
        val promotions = when (productId) {
            PlanCatalog.PLUS -> listOf(
                offer(monthly, TRIAL, free(BillingPeriod(days = 7)), phase(prices.first, BillingPeriod.Month)),
            ).takeIf { ignoreEligibility || !trialUsed }
            else -> listOf(
                offer(
                    monthly,
                    INTRO,
                    phase(PRO_INTRO_MICROS, BillingPeriod.Month, Recurrence.FINITE, cycles = 3),
                    phase(prices.first, BillingPeriod.Month),
                ),
            ).takeIf { ignoreEligibility || !introUsed }
        }
        return base + promotions.orEmpty()
    }

    private fun offer(plan: Plan, offerId: String?, vararg phases: PricingPhase) = Offer(
        plan = plan,
        offerId = offerId,
        token = "offer:$plan:${offerId ?: "base"}",
        tags = listOfNotNull(offerId),
        phases = phases.toList(),
    )

    private fun free(period: BillingPeriod) = PricingPhase(0, CURRENCY, "Free", period, 1, Recurrence.FINITE)

    private fun phase(
        micros: Long,
        period: BillingPeriod,
        recurrence: Recurrence = Recurrence.INFINITE,
        cycles: Int = 0,
    ) = PricingPhase(micros, CURRENCY, format(micros), period, cycles, recurrence)

    private fun periodMs(plan: Plan) =
        daysMs(if (PlanCatalog.isYearly(plan)) BillingPeriod.Year else BillingPeriod.Month)

    private fun daysMs(period: BillingPeriod) = (period.approxDays * DAY_MS).toLong()

    companion object {
        const val TRIAL = "free-trial"
        const val INTRO = "intro-price"
        private const val CURRENCY = "USD"
        private const val DAY_MS = 86_400_000L
        private const val GRACE_MS = 7 * DAY_MS
        private const val MICROS = 1_000_000.0
        private const val PRO_INTRO_MICROS = 4_990_000L

        /** Monthly and yearly prices in micros. */
        private val Prices = mapOf(
            PlanCatalog.PLUS to (4_990_000L to 49_990_000L),
            PlanCatalog.PRO to (9_990_000L to 99_990_000L),
        )

        private fun format(micros: Long) = "$" + "%.2f".format(java.util.Locale.ROOT, micros / MICROS)
    }
}
