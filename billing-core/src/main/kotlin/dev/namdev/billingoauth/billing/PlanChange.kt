package dev.namdev.billingoauth.billing

/** Play's `SubscriptionUpdateParams.ReplacementMode`, named for what the user experiences. */
enum class ReplacementMode(val playValue: Int) {
    /** Switch now; the unused time on the old plan is credited as extra time on the new one. */
    WITH_TIME_PRORATION(1),

    /** Switch now and pay the price difference for the rest of the current period; the renewal date stays. */
    CHARGE_PRORATED_PRICE(2),
    WITHOUT_PRORATION(3),

    /** Switch now, pay the full new price, and credit the unused time. */
    CHARGE_FULL_PRICE(5),

    /** Keep the current plan until it renews, then move to the new one. */
    DEFERRED(6),
}

/** What pressing a plan's button does, decided before anything is sent to Play. */
sealed interface PlanChange {
    data object NewPurchase : PlanChange

    data class Switch(val oldPurchaseToken: String, val mode: ReplacementMode, val upgrade: Boolean) : PlanChange

    /** The user already has this plan. */
    data object Current : PlanChange

    /** Play does not allow changes in this state; the user has to act in the Play subscription center. */
    data class ManageInPlay(val reason: String) : PlanChange

    data class NotNow(val reason: String) : PlanChange
}

object PlanChangePolicy {

    /**
     * How to move from the user's [current] subscription to [target]:
     * - a higher tier is an upgrade, charged now for the rest of the period, so the user gets it at once;
     * - a lower tier is deferred to the next renewal, so nobody loses time they paid for;
     * - the same tier on another billing period switches now and credits the unused time.
     */
    fun decide(current: SubscriptionRecord?, target: Plan, nowMs: Long): PlanChange {
        if (current == null || current.state == SubscriptionState.EXPIRED) return PlanChange.NewPurchase
        if (current.state == SubscriptionState.CANCELED && nowMs >= current.expiryMs) return PlanChange.NewPurchase
        return when (current.state) {
            SubscriptionState.PENDING ->
                PlanChange.NotNow("A payment for your ${current.tier.title} plan is still pending")
            SubscriptionState.ON_HOLD, SubscriptionState.PAUSED ->
                PlanChange.ManageInPlay("Your ${current.tier.title} plan is ${stateWord(current.state)}")
            SubscriptionState.CANCELED -> if (current.plan == target) {
                PlanChange.ManageInPlay("Restore your ${current.tier.title} plan in Google Play")
            } else {
                switch(current, target)
            }
            else -> when (target) {
                current.plan -> PlanChange.Current
                current.nextPlan -> PlanChange.NotNow("You move to this plan when the current one renews")
                else -> switch(current, target)
            }
        }
    }

    private fun switch(current: SubscriptionRecord, target: Plan): PlanChange.Switch {
        val from = current.tier
        val to = PlanCatalog.tierOf(target)
        val mode = when {
            to.ordinal > from.ordinal -> ReplacementMode.CHARGE_PRORATED_PRICE
            to.ordinal < from.ordinal -> ReplacementMode.DEFERRED
            else -> ReplacementMode.WITH_TIME_PRORATION
        }
        return PlanChange.Switch(current.purchaseToken, mode, upgrade = to.ordinal > from.ordinal)
    }

    private fun stateWord(state: SubscriptionState) = if (state == SubscriptionState.PAUSED) "paused" else "on hold"
}
