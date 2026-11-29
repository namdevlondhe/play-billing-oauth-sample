package dev.namdev.billingoauth.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.namdev.billingoauth.AppState
import dev.namdev.billingoauth.DemoEvent
import dev.namdev.billingoauth.PlanCard
import dev.namdev.billingoauth.ProviderOption
import dev.namdev.billingoauth.StoreStatus
import dev.namdev.billingoauth.auth.LinkedAccount
import dev.namdev.billingoauth.auth.ProviderId
import dev.namdev.billingoauth.billing.Access
import dev.namdev.billingoauth.billing.Feature
import dev.namdev.billingoauth.billing.Notice
import dev.namdev.billingoauth.billing.PlanCatalog
import dev.namdev.billingoauth.billing.SubscriptionState

@Composable
fun SectionCard(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
fun Tag(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(
        text,
        color = color,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier
            .border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 3.dp),
    )
}

// Notice

@Composable
fun NoticeBanner(notice: Notice, onManage: () -> Unit, modifier: Modifier = Modifier) {
    val (icon, color, background) = when (notice) {
        is Notice.PaymentIssue, is Notice.PaymentPending ->
            Triple(Icons.Filled.Warning, SampleColors.Warning, SampleColors.WarningBg)
        is Notice.OnHold -> Triple(Icons.Filled.Warning, SampleColors.Danger, SampleColors.DangerBg)
        is Notice.Paused, is Notice.Ending -> Triple(Icons.Filled.Info, SampleColors.Info, SampleColors.InfoBg)
    }
    val (text, action) = noticeText(notice)
    Row(
        modifier
            .fillMaxWidth()
            .background(background, RoundedCornerShape(16.dp))
            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(icon, contentDescription = null, tint = color)
        Text(
            text,
            color = SampleColors.Ink,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        action?.let { TextButton(onClick = onManage) { Text(it, color = color, fontWeight = FontWeight.SemiBold) } }
    }
}

/** The words for each notice, written for the user, plus the label of the button that fixes it. */
fun noticeText(notice: Notice): Pair<String, String?> = when (notice) {
    is Notice.PaymentIssue ->
        "Your ${notice.tier.title} payment didn't go through. " +
            "Update it by ${formatDate(notice.fixByMs)} to keep your plan." to
            "Fix payment"
    is Notice.OnHold ->
        "${notice.tier.title} is on hold because a payment failed. Fix it to get your features back." to "Fix payment"
    is Notice.Paused -> {
        val date = notice.resumesAtMs?.let(::formatDate)
        "${notice.tier.title} is paused" + (date?.let { " until $it" } ?: "") + "." to "Resume"
    }
    is Notice.Ending ->
        "${notice.tier.title} ends on ${formatDate(notice.endsAtMs) ?: "the end of this period"}." to "Resubscribe"
    is Notice.PaymentPending -> "Waiting for your ${notice.tier.title} payment to clear." to null
}

// Accounts

@Composable
fun AccountCard(state: AppState, nowMs: Long, actions: HomeActions, modifier: Modifier = Modifier) {
    SectionCard("Accounts", modifier) {
        if (state.accounts.isEmpty()) {
            Text(
                "Sign in to subscribe. Your plan follows the account, not the phone.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        state.providers.forEach { option ->
            val account = state.accounts.firstOrNull { it.provider == option.id }
            ProviderRow(option, account, primary = account != null && account == state.primary, nowMs, actions)
        }
        state.apiLog.forEach { line ->
            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ProviderRow(
    option: ProviderOption,
    account: LinkedAccount?,
    primary: Boolean,
    nowMs: Long,
    actions: HomeActions,
) {
    val linked = account != null && !account.needsReauth
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Avatar(option.id, Modifier.padding(top = 2.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(option.id.title, fontWeight = FontWeight.SemiBold)
                if (option.demo) Tag("demo", SampleColors.Demo)
                if (primary) Tag("primary", SampleColors.Brand)
            }
            val detail = when {
                account == null -> "Not linked"
                account.needsReauth -> "Access revoked. Sign in again."
                else -> listOfNotNull(account.displayName, account.email).joinToString(" · ")
            }
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            account?.tokens?.let { tokens ->
                Text(
                    "Access token: ${formatCountdown(tokens.expiresAtMs - nowMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (linked) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (account?.tokens != null) LinkButton("Call API") { actions.callApi(option.id) }
                    LinkButton("Unlink") { actions.unlink(option.id) }
                }
            }
        }
        if (!linked) Button(onClick = { actions.signIn(option.id) }) { Text("Sign in") }
    }
}

/** A compact text action that sits under the account details. */
@Composable
private fun LinkButton(text: String, onClick: () -> Unit) {
    Text(
        text,
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier
            .clickable(onClickLabel = text, role = Role.Button, onClick = onClick)
            .padding(vertical = 6.dp),
    )
}

@Composable
private fun Avatar(id: ProviderId, modifier: Modifier = Modifier) {
    val color = when (id) {
        ProviderId.GOOGLE -> SampleColors.Google
        ProviderId.MICROSOFT -> SampleColors.Microsoft
        ProviderId.DROPBOX -> SampleColors.Dropbox
    }
    Box(modifier.size(36.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
        Text(id.title.take(1), color = Color.White, fontWeight = FontWeight.Bold)
    }
}

// Plan

@Composable
fun PlanStatusCard(state: AppState, onManage: () -> Unit, modifier: Modifier = Modifier) {
    val current = state.current
    SectionCard("Your plan", modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                state.access.tier.title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            current?.let { Tag(stateLabel(it.state), stateColor(it.state)) }
        }
        val next = current?.nextPlan
        val detail = when {
            current == null -> "Notes on this device. Upgrade to sync and share."
            current.state == SubscriptionState.CANCELED ->
                "Doesn't renew. Paid until ${formatDate(current.expiryMs) ?: "the end of the period"}."
            next != null -> "Moves to ${PlanCatalog.tierOf(next).title} on ${formatDate(current.expiryMs)}."
            current.state == SubscriptionState.ACTIVE ->
                formatDate(current.expiryMs)?.let { "Renews on $it." } ?: "Renews automatically."
            else -> null
        }
        detail?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (current != null) OutlinedButton(onClick = onManage) { Text("Manage in Google Play") }
    }
}

fun stateLabel(state: SubscriptionState): String = when (state) {
    SubscriptionState.PENDING -> "Payment pending"
    SubscriptionState.ACTIVE -> "Active"
    SubscriptionState.IN_GRACE_PERIOD -> "Payment issue"
    SubscriptionState.ON_HOLD -> "On hold"
    SubscriptionState.PAUSED -> "Paused"
    SubscriptionState.CANCELED -> "Cancelled"
    SubscriptionState.EXPIRED -> "Expired"
}

private fun stateColor(state: SubscriptionState): Color = when (state) {
    SubscriptionState.ACTIVE -> SampleColors.Success
    SubscriptionState.IN_GRACE_PERIOD, SubscriptionState.PENDING -> SampleColors.Warning
    SubscriptionState.ON_HOLD, SubscriptionState.EXPIRED -> SampleColors.Danger
    SubscriptionState.PAUSED, SubscriptionState.CANCELED -> SampleColors.Info
}

// Paywall

@Composable
fun Paywall(state: AppState, actions: HomeActions, modifier: Modifier = Modifier) {
    SectionCard("Plans", modifier) {
        val periods = listOf(PlanCatalog.MONTHLY to "Monthly", PlanCatalog.YEARLY to "Yearly")
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            periods.forEachIndexed { index, (id, label) ->
                SegmentedButton(
                    selected = state.basePlan == id,
                    onClick = { actions.selectBasePlan(id) },
                    shape = SegmentedButtonDefaults.itemShape(index, periods.size),
                ) { Text(label) }
            }
        }
        if (state.plans.isEmpty()) {
            Text(
                if (state.store == StoreStatus.CONNECTING) "Loading plans…" else "Plans aren't available right now.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        state.plans.forEach { card -> PlanRow(card, current = card.plan == state.current?.plan, actions.choose) }
    }
}

@Composable
private fun PlanRow(card: PlanCard, current: Boolean, onChoose: (PlanCard) -> Unit) {
    val border = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    Column(
        Modifier
            .fillMaxWidth()
            .border(if (current) 2.dp else 1.dp, border, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(card.tier.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            card.savingPercent?.let { Tag("Save $it%", SampleColors.Success) }
        }
        Text(card.summary, style = MaterialTheme.typography.bodyMedium)
        Text(
            Feature.entries.filter { it.tier == card.tier }.joinToString(" · ") { it.title },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(2.dp))
        Button(onClick = { onChoose(card) }, enabled = card.enabled, modifier = Modifier.fillMaxWidth()) {
            Text(card.action)
        }
    }
}

// Features

@Composable
fun FeaturesCard(access: Access, modifier: Modifier = Modifier) {
    SectionCard("Features", modifier) {
        Feature.entries.forEach { feature ->
            val allowed = access.allows(feature)
            FeatureRow(
                feature.title,
                if (allowed) Icons.Filled.CheckCircle else Icons.Filled.Lock,
                if (allowed) SampleColors.Success else MaterialTheme.colorScheme.onSurfaceVariant,
                if (allowed) "Included" else "Needs ${feature.tier.title}",
            )
        }
    }
}

@Composable
private fun FeatureRow(title: String, icon: ImageVector, tint: Color, status: String) {
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = "$title: $status" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Text(title, modifier = Modifier.weight(1f))
        Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// Demo

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DemoPanel(state: AppState, onEvent: (DemoEvent) -> Unit, modifier: Modifier = Modifier) {
    SectionCard("Demo controls", modifier) {
        Text(
            "Make things happen on the store's or the provider's side, then watch the app react.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DemoEvent.entries
                .filter { state.demoBilling || it in AuthEvents }
                .forEach { event ->
                    val label = if (event == DemoEvent.TOGGLE_OFFLINE) {
                        if (state.offline) "Go online" else "Go offline"
                    } else {
                        event.title
                    }
                    AssistChip(onClick = { onEvent(event) }, label = { Text(label) })
                }
        }
    }
}

private val AuthEvents = setOf(DemoEvent.EXPIRE_TOKENS, DemoEvent.REVOKE_DROPBOX, DemoEvent.TOGGLE_OFFLINE)
