package dev.namdev.billingoauth.billing

internal const val DAY = 86_400_000L

internal val PlusMonthly = Plan(PlanCatalog.PLUS, PlanCatalog.MONTHLY)
internal val PlusYearly = Plan(PlanCatalog.PLUS, PlanCatalog.YEARLY)
internal val ProMonthly = Plan(PlanCatalog.PRO, PlanCatalog.MONTHLY)

internal fun price(micros: Long, period: String, recurrence: Recurrence = Recurrence.INFINITE, cycles: Int = 0) =
    PricingPhase(
        micros,
        "USD",
        "$" + "%.2f".format(java.util.Locale.ROOT, micros / 1e6),
        BillingPeriod.parse(period),
        cycles,
        recurrence,
    )

internal fun offer(plan: Plan, offerId: String?, vararg phases: PricingPhase) =
    Offer(plan, offerId, "token-$plan-$offerId", listOfNotNull(offerId), phases.toList())

internal fun record(
    plan: Plan,
    state: SubscriptionState,
    expiryMs: Long = 30 * DAY,
    token: String = "t-$plan-$state",
) = SubscriptionRecord(token, plan, state, expiryMs)
