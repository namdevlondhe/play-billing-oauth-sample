package dev.namdev.billingoauth.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.namdev.billingoauth.DemoConsent
import dev.namdev.billingoauth.auth.ProviderId
import dev.namdev.billingoauth.billing.DemoCheckout
import dev.namdev.billingoauth.billing.OfferText
import dev.namdev.billingoauth.billing.PlanCatalog
import dev.namdev.billingoauth.billing.PlanChange
import dev.namdev.billingoauth.billing.ReplacementMode
import dev.namdev.billingoauth.billing.demo.DemoCard

/** A bottom sheet over a scrim. Hand-made rather than ModalBottomSheet so screenshot tests are deterministic. */
@Composable
private fun Sheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                // Swallow taps so they don't reach the scrim.
                .clickable(remember { MutableInteractionSource() }, indication = null) {}
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) { content() }
    }
}

/** Stands in for the provider's sign-in page that a Custom Tab would show. */
@Composable
fun ConsentSheet(consent: DemoConsent, onAnswer: (Boolean) -> Unit) {
    Sheet(onDismiss = { onAnswer(false) }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "${consent.provider.title} (demo)",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Tag("demo-idp.invalid", SampleColors.Demo)
        }
        Text(
            "Signed in as ${consent.user.name} · ${consent.user.email}",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text("Billing & Sign-in sample wants to:", fontWeight = FontWeight.SemiBold)
        scopesFor(consent.provider).forEach { scope ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = SampleColors.Success)
                Text(scope)
            }
        }
        Text(
            "A real build opens this page in a Custom Tab on the provider's own site.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { onAnswer(false) }, modifier = Modifier.weight(1f)) { Text("Cancel") }
            Button(onClick = { onAnswer(true) }, modifier = Modifier.weight(1f)) { Text("Allow") }
        }
    }
}

private fun scopesFor(provider: ProviderId): List<String> = when (provider) {
    ProviderId.DROPBOX -> listOf("View your basic account information", "Stay connected when you're not using the app")
    else -> listOf("See your name and email address", "Stay signed in (refresh token)")
}

/** Stands in for Play's purchase sheet, with test cards like Play's license testers get. */
@Composable
fun CheckoutSheet(checkout: DemoCheckout, onPay: (DemoCard) -> Unit, onCancel: () -> Unit) {
    Sheet(onDismiss = onCancel) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Demo checkout", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Tag("no real payment", SampleColors.Demo)
        }
        val plan = checkout.offer.plan
        Text(
            "${PlanCatalog.tierOf(plan).title} · ${plan.basePlanId}",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(OfferText.summary(checkout.offer))
        changeNote(checkout.change)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider()
        DemoCard.entries.forEach { card ->
            TextButton(onClick = { onPay(card) }, modifier = Modifier.fillMaxWidth()) {
                Text(card.title, modifier = Modifier.fillMaxWidth())
            }
        }
        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
    }
}

private fun changeNote(change: PlanChange): String? = (change as? PlanChange.Switch)?.let {
    when (it.mode) {
        ReplacementMode.CHARGE_PRORATED_PRICE -> "Starts now. You pay the difference for the rest of this period."
        ReplacementMode.DEFERRED -> "Starts at your next renewal. Nothing changes until then."
        ReplacementMode.WITH_TIME_PRORATION -> "Starts now. Unused time is credited to the new plan."
        ReplacementMode.CHARGE_FULL_PRICE -> "Starts now at the full price; unused time is credited."
        ReplacementMode.WITHOUT_PRORATION -> "Starts now; the price changes at the next renewal."
    }
}

@Composable
fun MessageBar(message: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(16.dp)
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .background(SampleColors.Ink, RoundedCornerShape(12.dp))
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(message, color = Color.White, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = onDismiss) { Text("OK", color = Color(0xFF9DB7FF)) }
    }
}
