package dev.namdev.billingoauth.billing

/** What a user can do. Higher tiers include everything below them. */
enum class Tier(val title: String) {
    FREE("Free"),
    PLUS("Plus"),
    PRO("Pro"),
    ;

    fun includes(other: Tier): Boolean = ordinal >= other.ordinal
}

enum class Feature(val title: String, val tier: Tier) {
    NOTES("Notes on one device", Tier.FREE),
    CLOUD_SYNC("Sync across devices", Tier.PLUS),
    CLOUD_IMPORT("Import from Dropbox and OneDrive", Tier.PLUS),
    SHARED_SPACES("Shared spaces for a team", Tier.PRO),
    VERSION_HISTORY("Full version history", Tier.PRO),
}

/** A base plan of a subscription product, e.g. `plus` / `monthly`. Both IDs are set in the Play Console. */
data class Plan(val productId: String, val basePlanId: String) {
    override fun toString(): String = "$productId/$basePlanId"
}

/** The products this app sells. The IDs must match the subscriptions created in the Play Console. */
object PlanCatalog {
    const val PLUS = "plus"
    const val PRO = "pro"
    const val MONTHLY = "monthly"
    const val YEARLY = "yearly"

    val productIds: List<String> = listOf(PLUS, PRO)

    fun tierOf(productId: String): Tier = when (productId) {
        PLUS -> Tier.PLUS
        PRO -> Tier.PRO
        else -> Tier.FREE
    }

    fun tierOf(plan: Plan): Tier = tierOf(plan.productId)

    fun isYearly(plan: Plan): Boolean = plan.basePlanId == YEARLY
}
