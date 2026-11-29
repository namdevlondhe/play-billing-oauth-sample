package dev.namdev.billingoauth.billing

/**
 * The subscription states the Play Developer API (`purchases.subscriptionsv2`) reports to a backend. The app on the
 * device only sees "purchased" or "pending"; these finer states come from the server that verified the purchase.
 */
enum class SubscriptionState {
    PENDING,
    ACTIVE,

    /** A renewal payment failed; Play keeps retrying and the user keeps access meanwhile. */
    IN_GRACE_PERIOD,

    /** The grace period ran out; access is suspended until the payment method is fixed. */
    ON_HOLD,
    PAUSED,

    /** Will not renew, but stays usable until [SubscriptionRecord.expiryMs]. */
    CANCELED,
    EXPIRED,
}

/** One verified subscription, as the backend reported it. */
data class SubscriptionRecord(
    val purchaseToken: String,
    val plan: Plan,
    val state: SubscriptionState,
    /** End of the paid period, or of the grace period while in one. */
    val expiryMs: Long,
    val acknowledged: Boolean = true,
    /** When a paused subscription restarts. */
    val resumeAtMs: Long? = null,
    /** A downgrade waiting for the next renewal. */
    val nextPlan: Plan? = null,
) {
    val tier: Tier get() = PlanCatalog.tierOf(plan)
}

/** Something the user needs to know about their subscription, shown above everything else. */
sealed interface Notice {
    /** Access continues; ask the user to fix the payment before [fixByMs]. */
    data class PaymentIssue(val tier: Tier, val fixByMs: Long) : Notice

    /** Access is suspended until the user fixes the payment in Google Play. */
    data class OnHold(val tier: Tier) : Notice
    data class Paused(val tier: Tier, val resumesAtMs: Long?) : Notice

    /** Cancelled but still paid for: offer to resubscribe before [endsAtMs]. */
    data class Ending(val tier: Tier, val endsAtMs: Long) : Notice

    /** Waiting for a cash or bank payment to clear. */
    data class PaymentPending(val tier: Tier) : Notice
}

/** What the user may use right now and why. */
data class Access(val tier: Tier, val notice: Notice? = null, val subscription: SubscriptionRecord? = null) {
    fun allows(feature: Feature): Boolean = tier.includes(feature.tier)

    companion object {
        val Free = Access(Tier.FREE)
    }
}

object EntitlementResolver {

    /**
     * The access [records] grant at [nowMs]. The highest tier that is usable wins. A notice comes from that
     * subscription if it has one (grace period, cancelled), otherwise from the most urgent unusable one: a Pro
     * subscription on hold matters even while an old Plus one still runs.
     */
    fun resolve(records: Collection<SubscriptionRecord>, nowMs: Long): Access {
        val usable = records.filter { grantsAccess(it, nowMs) }.maxByOrNull { it.tier.ordinal }
        val tier = usable?.tier ?: Tier.FREE
        val notice = usable?.let { notice(it) }
            ?: records.filter { it !== usable && it.tier.ordinal >= tier.ordinal && it.state in Blocked }
                .minByOrNull { Blocked.indexOf(it.state) }
                ?.let { notice(it) }
        return Access(tier, notice, usable)
    }

    fun grantsAccess(record: SubscriptionRecord, nowMs: Long): Boolean = when (record.state) {
        SubscriptionState.ACTIVE -> true
        SubscriptionState.IN_GRACE_PERIOD, SubscriptionState.CANCELED -> nowMs < record.expiryMs
        else -> false
    }

    private fun notice(record: SubscriptionRecord): Notice? = when (record.state) {
        SubscriptionState.IN_GRACE_PERIOD -> Notice.PaymentIssue(record.tier, record.expiryMs)
        SubscriptionState.CANCELED -> Notice.Ending(record.tier, record.expiryMs)
        SubscriptionState.ON_HOLD -> Notice.OnHold(record.tier)
        SubscriptionState.PAUSED -> Notice.Paused(record.tier, record.resumeAtMs)
        SubscriptionState.PENDING -> Notice.PaymentPending(record.tier)
        SubscriptionState.ACTIVE, SubscriptionState.EXPIRED -> null
    }

    /** Unusable states worth telling the user about, most urgent first. */
    private val Blocked = listOf(SubscriptionState.ON_HOLD, SubscriptionState.PENDING, SubscriptionState.PAUSED)
}
