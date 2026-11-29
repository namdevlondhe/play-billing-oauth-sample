package dev.namdev.billingoauth.billing

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PurchaseProcessorTest {

    private val events = mutableListOf<String>()
    private val backend = mutableMapOf<String, Verification>()
    private var ackCode = BillingCode.OK
    private var account: String? = "me"
    private val ledger = EntitlementLedger()

    private val processor = PurchaseProcessor(
        verifier = object : PurchaseVerifier {
            override suspend fun verify(purchase: PurchaseUpdate): Verification {
                events += "verify ${purchase.purchaseToken}"
                return backend[purchase.purchaseToken] ?: Verification.Rejected("unknown")
            }

            override suspend fun lookup(purchaseToken: String): Verification {
                events += "lookup $purchaseToken"
                return backend[purchaseToken] ?: Verification.Rejected("unknown")
            }
        },
        acknowledger = { token ->
            events += "ack $token"
            ackCode
        },
        ledger = ledger,
        accountId = { account },
    )

    private fun purchase(
        token: String,
        state: PurchaseState = PurchaseState.PURCHASED,
        acknowledged: Boolean = false,
        owner: String? = "me",
    ) = PurchaseUpdate(token, listOf("plus"), state, acknowledged, autoRenewing = true, obfuscatedAccountId = owner)

    private fun verified(token: String, state: SubscriptionState = SubscriptionState.ACTIVE, replaces: String? = null) {
        val unacknowledged = record(PlusMonthly, state, token = token).copy(acknowledged = false)
        backend[token] = Verification.Verified(unacknowledged, replaces)
    }

    @Test
    fun `verifies before granting and acknowledges after`() = runTest {
        verified("a")
        val outcome = processor.process(listOf(purchase("a"))).single()

        assertEquals(listOf("verify a", "ack a"), events)
        assertTrue(outcome is PurchaseOutcome.Granted && outcome.acknowledgedNow)
        assertEquals(true, ledger.records.value.getValue("a").acknowledged)
    }

    @Test
    fun `a purchase the backend rejects is neither granted nor acknowledged`() = runTest {
        val outcome = processor.process(listOf(purchase("forged"))).single()

        assertEquals(PurchaseOutcome.Rejected("forged", "unknown"), outcome)
        assertEquals(listOf("verify forged"), events)
        assertTrue(ledger.records.value.isEmpty())
    }

    @Test
    fun `a pending payment is recorded but not acknowledged`() = runTest {
        verified("p", SubscriptionState.PENDING)
        val outcome = processor.process(listOf(purchase("p", PurchaseState.PENDING))).single()

        assertEquals(PurchaseOutcome.Pending("p"), outcome)
        assertEquals(listOf("verify p"), events)
        assertEquals(Tier.FREE, EntitlementResolver.resolve(ledger.records.value.values, 0).tier)
    }

    @Test
    fun `the same purchase delivered twice at once is acknowledged once`() = runTest {
        verified("a")
        listOf(async { processor.process(listOf(purchase("a"))) }, async { processor.sync(listOf(purchase("a"))) })
            .awaitAll()

        assertEquals(1, events.count { it == "ack a" })
    }

    @Test
    fun `a failed acknowledgement keeps access and is retried on the next sync`() = runTest {
        verified("a")
        ackCode = BillingCode.SERVICE_DISCONNECTED
        val first = processor.process(listOf(purchase("a"))).single()
        assertTrue(first is PurchaseOutcome.AcknowledgeLater)
        assertEquals(Tier.PLUS, EntitlementResolver.resolve(ledger.records.value.values, 0).tier)

        ackCode = BillingCode.OK
        val second = processor.sync(listOf(purchase("a"))).single()
        assertTrue(second is PurchaseOutcome.Granted && second.acknowledgedNow)
    }

    @Test
    fun `a purchase made by another app account is not granted`() = runTest {
        verified("a")
        val foreign = processor.process(listOf(purchase("a", owner = "someone"))).single()
        assertEquals(PurchaseOutcome.OtherAccount("a"), foreign)
        assertTrue(events.isEmpty())
        // Purchases made before the app knew any account are fine.
        account = null
        assertTrue(processor.process(listOf(purchase("a", owner = "someone"))).single() is PurchaseOutcome.Granted)
    }

    @Test
    fun `an upgrade replaces the subscription it came from`() = runTest {
        verified("old")
        processor.process(listOf(purchase("old")))
        verified("new", replaces = "old")
        processor.process(listOf(purchase("new")))

        assertEquals(setOf("new"), ledger.records.value.keys)
    }

    @Test
    fun `sync asks the backend about subscriptions Play stopped listing`() = runTest {
        listOf("expired", "held", "refunded", "offline").forEach {
            ledger.put(record(PlusMonthly, SubscriptionState.ACTIVE, token = it))
        }
        verified("expired", SubscriptionState.EXPIRED)
        verified("held", SubscriptionState.ON_HOLD)
        backend["offline"] = Verification.Unavailable("no network")
        processor.sync(emptyList())

        val records = ledger.records.value
        assertEquals(setOf("held", "offline"), records.keys)
        assertEquals(SubscriptionState.ON_HOLD, records.getValue("held").state)
        assertEquals(SubscriptionState.ACTIVE, records.getValue("offline").state)
    }

    @Test
    fun `an unreachable backend leaves the purchase for later`() = runTest {
        backend["a"] = Verification.Unavailable("offline")
        assertEquals(PurchaseOutcome.VerifyLater("a", "offline"), processor.process(listOf(purchase("a"))).single())
        assertEquals(listOf("verify a"), events)
    }

    @Test
    fun `account binding is a stable hash that reveals nothing`() {
        val id = AccountBinding.obfuscatedId("microsoft:12345")
        assertEquals(64, id.length)
        assertEquals(id, AccountBinding.obfuscatedId("microsoft:12345"))
        assertTrue("12345" !in id)
    }
}
