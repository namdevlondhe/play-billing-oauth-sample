package dev.namdev.billingoauth.billing

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest

enum class PurchaseState { PURCHASED, PENDING }

/** A purchase as the device sees it, from `onPurchasesUpdated` or `queryPurchasesAsync`. */
data class PurchaseUpdate(
    val purchaseToken: String,
    val productIds: List<String>,
    val state: PurchaseState,
    val acknowledged: Boolean,
    val autoRenewing: Boolean,
    /** What the app passed as `setObfuscatedAccountId` when the purchase started. */
    val obfuscatedAccountId: String? = null,
    /** On hold or paused (Billing Library 8.1+ lists these when asked to). */
    val suspended: Boolean = false,
)

sealed interface Verification {
    /** [replaces] is Play's `linkedPurchaseToken`: the subscription this one upgraded or downgraded from. */
    data class Verified(val record: SubscriptionRecord, val replaces: String? = null) : Verification
    data class Rejected(val reason: String) : Verification

    /** The backend could not be reached; the purchase is kept by Play and checked again on the next sync. */
    data class Unavailable(val reason: String) : Verification
}

/**
 * The backend check. A real one sends the token to a server that calls the Play Developer API
 * (`purchases.subscriptionsv2.get`), because only the server can trust the answer and see grace periods, holds and
 * pauses. The device must never be the only judge of a purchase.
 */
interface PurchaseVerifier {
    suspend fun verify(purchase: PurchaseUpdate): Verification

    /**
     * The current state of a subscription Play no longer lists on the device: on hold, paused, expired or refunded.
     * The server knows from Play's real-time developer notifications.
     */
    suspend fun lookup(purchaseToken: String): Verification
}

fun interface Acknowledger {
    suspend fun acknowledge(purchaseToken: String): BillingCode
}

sealed interface PurchaseOutcome {
    val purchaseToken: String

    data class Granted(val record: SubscriptionRecord, val acknowledgedNow: Boolean) : PurchaseOutcome {
        override val purchaseToken: String get() = record.purchaseToken
    }

    data class Pending(override val purchaseToken: String) : PurchaseOutcome
    data class Rejected(override val purchaseToken: String, val reason: String) : PurchaseOutcome

    /** Bought while signed in to another account in this app; not granted to this one. */
    data class OtherAccount(override val purchaseToken: String) : PurchaseOutcome
    data class VerifyLater(override val purchaseToken: String, val reason: String) : PurchaseOutcome

    /** Granted, but Play was not told; retried on the next sync. Play refunds purchases left unacknowledged. */
    data class AcknowledgeLater(val record: SubscriptionRecord, val code: BillingCode) : PurchaseOutcome {
        override val purchaseToken: String get() = record.purchaseToken
    }
}

/** The verified subscriptions of the signed-in user, by purchase token. */
class EntitlementLedger {
    private val mutableRecords = MutableStateFlow<Map<String, SubscriptionRecord>>(emptyMap())
    val records: StateFlow<Map<String, SubscriptionRecord>> = mutableRecords

    fun put(record: SubscriptionRecord) = mutableRecords.update { it + (record.purchaseToken to record) }
    fun remove(purchaseToken: String) = mutableRecords.update { it - purchaseToken }
    fun clear() = mutableRecords.update { emptyMap() }
}

/**
 * Turns purchases reported by Play into entitlements: verify on the backend, grant, then acknowledge, in that order.
 * Purchases arrive twice (the listener and the next query), so everything here is idempotent, and calls are
 * serialised so two deliveries of one token never race.
 */
class PurchaseProcessor(
    private val verifier: PurchaseVerifier,
    private val acknowledger: Acknowledger,
    private val ledger: EntitlementLedger,
    private val accountId: () -> String?,
) {
    private val mutex = Mutex()
    private val acknowledged = mutableSetOf<String>()

    suspend fun process(purchases: List<PurchaseUpdate>): List<PurchaseOutcome> =
        mutex.withLock { purchases.map { processOne(it) } }

    /**
     * A full refresh with everything `queryPurchasesAsync` returned. Play leaves holds, pauses and ended
     * subscriptions out of that list, so known subscriptions that are missing are looked up on the backend: a
     * hold must be shown to the user, an expired one dropped. Offline, the last known state is kept.
     */
    suspend fun sync(owned: List<PurchaseUpdate>): List<PurchaseOutcome> = mutex.withLock {
        val outcomes = owned.map { processOne(it) }
        val tokens = owned.mapTo(mutableSetOf()) { it.purchaseToken }
        ledger.records.value.keys.filter { it !in tokens }.forEach { token ->
            when (val verification = verifier.lookup(token)) {
                is Verification.Verified -> if (verification.record.state == SubscriptionState.EXPIRED) {
                    ledger.remove(token)
                } else {
                    ledger.put(verification.record)
                }
                is Verification.Rejected -> ledger.remove(token)
                is Verification.Unavailable -> Unit
            }
        }
        outcomes
    }

    private suspend fun processOne(purchase: PurchaseUpdate): PurchaseOutcome {
        val token = purchase.purchaseToken
        val owner = purchase.obfuscatedAccountId
        val current = accountId()
        if (owner != null && current != null && owner != current) return PurchaseOutcome.OtherAccount(token)

        return when (val verification = verifier.verify(purchase)) {
            is Verification.Rejected -> {
                ledger.remove(token)
                PurchaseOutcome.Rejected(token, verification.reason)
            }
            is Verification.Unavailable -> PurchaseOutcome.VerifyLater(token, verification.reason)
            is Verification.Verified -> grant(purchase, verification)
        }
    }

    private suspend fun grant(purchase: PurchaseUpdate, verification: Verification.Verified): PurchaseOutcome {
        val record = verification.record
        verification.replaces?.let { ledger.remove(it) }
        ledger.put(record)
        if (purchase.state == PurchaseState.PENDING || record.state == SubscriptionState.PENDING) {
            return PurchaseOutcome.Pending(record.purchaseToken)
        }
        if (purchase.acknowledged || record.purchaseToken in acknowledged) {
            return PurchaseOutcome.Granted(record, acknowledgedNow = false)
        }
        val code = acknowledger.acknowledge(record.purchaseToken)
        if (code != BillingCode.OK) return PurchaseOutcome.AcknowledgeLater(record, code)
        acknowledged += record.purchaseToken
        ledger.put(record.copy(acknowledged = true))
        return PurchaseOutcome.Granted(record.copy(acknowledged = true), acknowledgedNow = true)
    }
}

/**
 * Play's `obfuscatedAccountId` ties a purchase to an app account. It must not contain personal data, so the app
 * sends a SHA-256 of its own user ID (64 hex characters, Play's maximum length).
 */
object AccountBinding {
    fun obfuscatedId(appUserId: String): String =
        MessageDigest.getInstance("SHA-256").digest(appUserId.toByteArray()).joinToString("") { "%02x".format(it) }
}
