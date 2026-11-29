package dev.namdev.billingoauth.billing

/**
 * A billing period as Google Play reports it: an ISO 8601 duration such as `P1M`, `P1Y`, `P3M`, `P1W` or `P7D`.
 * Play only uses years, months, weeks and days.
 */
data class BillingPeriod(val years: Int = 0, val months: Int = 0, val weeks: Int = 0, val days: Int = 0) {

    init {
        require(years >= 0 && months >= 0 && weeks >= 0 && days >= 0) { "Negative period" }
        require(years + months + weeks + days > 0) { "Empty period" }
    }

    /** An average length, good for comparing prices per month; never for computing renewal dates. */
    val approxDays: Double get() = years * DAYS_PER_YEAR + months * DAYS_PER_MONTH + weeks * DAYS_PER_WEEK + days

    /** "month", "3 months", "year", "7 days": the words after "/" or "every". */
    val label: String
        get() = parts().singleOrNull()?.takeIf { it.first == 1 }?.second ?: duration

    /** "7-day", "1-month", "1-year": for "7-day free trial". */
    val adjective: String
        get() = parts().joinToString(" ") { (count, unit) -> "$count-$unit" }

    /** "1 month", "3 months", "7 days": for "for 3 months". */
    val duration: String
        get() = parts().joinToString(" ") { (count, unit) -> if (count == 1) "1 $unit" else "$count ${unit}s" }

    /** This period repeated [times] times. */
    operator fun times(times: Int): BillingPeriod {
        require(times > 0) { "Repeat count must be positive" }
        return BillingPeriod(years * times, months * times, weeks * times, days * times)
    }

    private fun parts(): List<Pair<Int, String>> =
        listOf(years to "year", months to "month", weeks to "week", days to "day").filter { it.first > 0 }

    override fun toString(): String = buildString {
        append('P')
        if (years > 0) append(years).append('Y')
        if (months > 0) append(months).append('M')
        if (weeks > 0) append(weeks).append('W')
        if (days > 0) append(days).append('D')
    }

    companion object {
        private const val DAYS_PER_YEAR = 365.2425
        private const val DAYS_PER_MONTH = DAYS_PER_YEAR / 12
        private const val DAYS_PER_WEEK = 7.0
        private val Pattern = Regex("""P(?:(\d+)Y)?(?:(\d+)M)?(?:(\d+)W)?(?:(\d+)D)?""")

        val Month = BillingPeriod(months = 1)
        val Year = BillingPeriod(years = 1)

        fun parse(iso: String): BillingPeriod {
            val match = Pattern.matchEntire(iso.trim()) ?: throw IllegalArgumentException("Not a billing period: $iso")
            val parts = match.groupValues.drop(1).map { it.toIntOrZero() }
            return BillingPeriod(years = parts[0], months = parts[1], weeks = parts[2], days = parts[3])
        }

        private fun String.toIntOrZero() = if (isEmpty()) 0 else toInt()
    }
}
