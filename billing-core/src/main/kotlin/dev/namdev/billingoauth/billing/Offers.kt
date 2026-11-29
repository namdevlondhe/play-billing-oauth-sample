package dev.namdev.billingoauth.billing

import kotlin.math.ceil
import kotlin.math.floor

/** Play's `RecurrenceMode`: 1 infinite (the base plan price), 2 a fixed number of cycles, 3 a single payment. */
enum class Recurrence(val playValue: Int) {
    INFINITE(1),
    FINITE(2),
    NON_RECURRING(3),
    ;

    companion object {
        fun fromPlay(value: Int): Recurrence = entries.firstOrNull { it.playValue == value }
            ?: throw IllegalArgumentException("Unknown recurrence mode $value")
    }
}

/** One step of an offer's price, e.g. "free for 7 days" or "₹99/month for 3 months". */
data class PricingPhase(
    val priceMicros: Long,
    val currency: String,
    /** Formatted by Play for the user's country; shown as is. */
    val formattedPrice: String,
    val period: BillingPeriod,
    val cycles: Int,
    val recurrence: Recurrence,
) {
    val isFree: Boolean get() = priceMicros == 0L

    /** How long the phase lasts, or null for the base plan price, which repeats until cancelled. */
    val length: BillingPeriod? get() = if (recurrence == Recurrence.INFINITE) null else period * cycles.coerceAtLeast(1)
}

/**
 * One way to buy a base plan, as returned for this user. Play only returns offers the user is eligible for, so a
 * free trial is missing for someone who already had one. A null [offerId] is the base plan at its regular price.
 */
data class Offer(
    val plan: Plan,
    val offerId: String?,
    /** Passed back to Play to buy this exact offer. */
    val token: String,
    val tags: List<String> = emptyList(),
    val phases: List<PricingPhase>,
) {
    init {
        require(phases.isNotEmpty()) { "An offer needs at least one pricing phase" }
    }

    val isBasePlan: Boolean get() = offerId == null

    /** The price the user pays after any trial or introductory phase. */
    val regular: PricingPhase get() = phases.last()

    val freeTrial: PricingPhase? get() = phases.firstOrNull()?.takeIf { it.isFree && phases.size > 1 }

    /**
     * What the user pays during the first [horizon] (a year by default), counting each payment at the start of its
     * period. Used to pick the best offer and to compare plans fairly.
     */
    fun costMicros(horizon: BillingPeriod = BillingPeriod.Year): Long {
        var remainingDays = horizon.approxDays
        var cost = 0L
        for (phase in phases) {
            if (remainingDays <= EPSILON) break
            val phaseDays = phase.period.approxDays
            val payments = ceil(remainingDays / phaseDays - EPSILON).toLong()
            val count = when (phase.recurrence) {
                Recurrence.INFINITE -> payments
                Recurrence.FINITE -> minOf(phase.cycles.toLong(), payments)
                Recurrence.NON_RECURRING -> 1L
            }
            cost += count * phase.priceMicros
            remainingDays -= count * phaseDays
        }
        return cost
    }

    private companion object {
        const val EPSILON = 1e-6
    }
}

/** A subscription product from Play with every offer this user can buy. */
data class Product(val productId: String, val title: String, val offers: List<Offer>) {
    fun offersFor(basePlanId: String): List<Offer> = offers.filter { it.plan.basePlanId == basePlanId }
}

object OfferPicker {

    /**
     * The offer to show for one base plan: the cheapest over the first year, so a free trial or an intro price wins
     * over the regular price. On a tie, a developer offer is preferred to the plain base plan.
     */
    fun best(offers: List<Offer>, excludeTags: Set<String> = emptySet()): Offer? = offers
        .filter { offer -> offer.tags.none { it in excludeTags } }
        .minWithOrNull(compareBy<Offer> { it.costMicros() }.thenBy { it.isBasePlan })

    /**
     * How much cheaper the yearly plan is than twelve months of the monthly one, as a whole percentage rounded down
     * (never promise more than the real saving). Null when the currencies differ or there is no saving.
     */
    fun yearlySavingPercent(monthly: Offer, yearly: Offer): Int? {
        val perMonth = monthly.regular
        val perYear = yearly.regular
        if (perMonth.currency != perYear.currency || perMonth.isFree) return null
        val monthlyPerDay = perMonth.priceMicros / perMonth.period.approxDays
        val yearlyPerDay = perYear.priceMicros / perYear.period.approxDays
        val saving = floor((1 - yearlyPerDay / monthlyPerDay) * PERCENT).toInt()
        return saving.takeIf { it > 0 }
    }

    private const val PERCENT = 100
}

/** The words a paywall shows for an offer. Prices come from Play already formatted for the user. */
object OfferText {

    /** "7-day free trial, then ₹199.00/month" or "₹99.00/month for 3 months, then ₹199.00/month". */
    fun summary(offer: Offer): String = offer.phases.joinToString(", then ") { phase(it) }

    /** The text of the buy button. */
    fun callToAction(offer: Offer): String {
        val trial = offer.freeTrial ?: return "Subscribe"
        return "Start ${(trial.length ?: trial.period).adjective} free trial"
    }

    fun phase(phase: PricingPhase): String {
        val length = phase.length
        return when {
            length == null -> phase.formattedPrice + every(phase.period)
            phase.isFree -> "${length.adjective} free trial"
            phase.recurrence == Recurrence.FINITE && phase.cycles > 1 ->
                "${phase.formattedPrice}${every(phase.period)} for ${length.duration}"
            else -> "${phase.formattedPrice} for ${length.duration}"
        }
    }

    /** "/month" reads well for one unit; "every 3 months" for more. */
    private fun every(period: BillingPeriod): String =
        if (' ' in period.label) " every ${period.label}" else "/${period.label}"
}
