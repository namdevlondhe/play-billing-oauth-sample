package dev.namdev.billingoauth.billing

import dev.namdev.billingoauth.billing.Recovery.RETRY

/** Play's `BillingResponseCode`, kept as an enum so the rules below are testable without the Billing Library. */
enum class BillingCode(val playValue: Int) {
    SERVICE_TIMEOUT(-3),
    FEATURE_NOT_SUPPORTED(-2),
    SERVICE_DISCONNECTED(-1),
    OK(0),
    USER_CANCELED(1),
    SERVICE_UNAVAILABLE(2),
    BILLING_UNAVAILABLE(3),
    ITEM_UNAVAILABLE(4),
    DEVELOPER_ERROR(5),
    ERROR(6),
    ITEM_ALREADY_OWNED(7),
    ITEM_NOT_OWNED(8),
    NETWORK_ERROR(12),
    ;

    companion object {
        fun fromPlay(value: Int): BillingCode = entries.firstOrNull { it.playValue == value } ?: ERROR
    }
}

/** What to do after a failed billing call. */
enum class Recovery {
    /** Nothing to show: the user closed the purchase sheet themselves. */
    NONE,

    /** A transient problem: offer "Try again". */
    RETRY,

    /** The user may already own it (bought on another device, or the result was lost): query purchases again. */
    REFRESH_PURCHASES,

    /** Retrying will not help in this app session. */
    GIVE_UP,
}

data class BillingProblem(val code: BillingCode, val message: String?, val recovery: Recovery)

object BillingErrors {

    fun describe(code: BillingCode): BillingProblem? = when (code) {
        BillingCode.OK -> null
        BillingCode.USER_CANCELED -> BillingProblem(code, null, Recovery.NONE)
        BillingCode.ITEM_ALREADY_OWNED ->
            BillingProblem(code, "You already have this plan. Restoring it now.", Recovery.REFRESH_PURCHASES)
        BillingCode.ITEM_NOT_OWNED ->
            BillingProblem(code, "That plan isn't on this Google account any more.", Recovery.REFRESH_PURCHASES)
        BillingCode.SERVICE_DISCONNECTED, BillingCode.SERVICE_TIMEOUT, BillingCode.SERVICE_UNAVAILABLE,
        BillingCode.NETWORK_ERROR ->
            BillingProblem(code, "Google Play couldn't be reached. Check your connection and try again.", RETRY)
        BillingCode.ERROR -> BillingProblem(code, "The purchase didn't go through. Try again.", Recovery.RETRY)
        BillingCode.BILLING_UNAVAILABLE -> BillingProblem(
            code,
            "Purchases aren't available. Make sure the Play Store is signed in and up to date.",
            Recovery.GIVE_UP,
        )
        BillingCode.ITEM_UNAVAILABLE ->
            BillingProblem(code, "This plan isn't sold in your country right now.", Recovery.GIVE_UP)
        BillingCode.FEATURE_NOT_SUPPORTED ->
            BillingProblem(code, "Update the Play Store to change plans.", Recovery.GIVE_UP)
        BillingCode.DEVELOPER_ERROR ->
            BillingProblem(code, "This build isn't set up for Google Play billing.", Recovery.GIVE_UP)
    }
}

/**
 * Back-off for reconnecting to the Play billing service: 1, 2, 4, 8 then 16 seconds, at most [maxAttempts] times
 * in a row. A successful connection resets it.
 */
class ReconnectPolicy(private val maxAttempts: Int = DEFAULT_ATTEMPTS, private val baseDelayMs: Long = BASE_DELAY_MS) {
    private var attempts = 0

    /** The delay before the next attempt, or null to stop trying. */
    fun nextDelayMs(): Long? {
        if (attempts >= maxAttempts) return null
        return (baseDelayMs shl attempts++).coerceAtMost(MAX_DELAY_MS)
    }

    fun onConnected() {
        attempts = 0
    }

    private companion object {
        const val DEFAULT_ATTEMPTS = 5
        const val BASE_DELAY_MS = 1_000L
        const val MAX_DELAY_MS = 16_000L
    }
}
