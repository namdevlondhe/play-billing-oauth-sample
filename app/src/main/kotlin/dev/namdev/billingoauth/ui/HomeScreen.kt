package dev.namdev.billingoauth.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.namdev.billingoauth.AppController
import dev.namdev.billingoauth.AppState
import dev.namdev.billingoauth.DemoEvent
import dev.namdev.billingoauth.PlanCard
import dev.namdev.billingoauth.auth.ProviderId
import dev.namdev.billingoauth.billing.demo.DemoCard
import kotlinx.coroutines.delay

/** Everything the screen can ask for. A plain bundle of lambdas keeps the screen testable without a controller. */
data class HomeActions(
    val signIn: (ProviderId) -> Unit = {},
    val unlink: (ProviderId) -> Unit = {},
    val callApi: (ProviderId) -> Unit = {},
    val answerConsent: (Boolean) -> Unit = {},
    val selectBasePlan: (String) -> Unit = {},
    val choose: (PlanCard) -> Unit = {},
    val manage: () -> Unit = {},
    val pay: (DemoCard) -> Unit = {},
    val cancelCheckout: () -> Unit = {},
    val demo: (DemoEvent) -> Unit = {},
    val dismissMessage: () -> Unit = {},
) {
    companion object {
        fun from(controller: AppController, activity: Activity) = HomeActions(
            signIn = { controller.signIn(activity, it) },
            unlink = controller::unlink,
            callApi = controller::callApi,
            answerConsent = controller::answerConsent,
            selectBasePlan = controller::selectBasePlan,
            choose = { controller.choose(activity, it) },
            manage = { controller.manageSubscription(activity) },
            pay = controller::pay,
            cancelCheckout = controller::cancelCheckout,
            demo = controller::demo,
            dismissMessage = controller::dismissMessage,
        )
    }
}

@Composable
fun HomeScreen(
    state: AppState,
    actions: HomeActions,
    modifier: Modifier = Modifier,
    now: () -> Long = System::currentTimeMillis,
    /** Tests switch the one-second clock off so the screen settles. */
    ticking: Boolean = true,
) {
    var nowMs by remember { mutableLongStateOf(now()) }
    if (ticking) {
        LaunchedEffect(Unit) {
            while (true) {
                delay(TICK_MS)
                nowMs = now()
            }
        }
    }

    Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
            contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item { Header(state) }
            state.access.notice?.let { notice ->
                item { NoticeBanner(notice, actions.manage, Modifier.widthIn(max = MAX_WIDTH)) }
            }
            item { AccountCard(state, nowMs, actions, Modifier.widthIn(max = MAX_WIDTH)) }
            item { PlanStatusCard(state, actions.manage, Modifier.widthIn(max = MAX_WIDTH)) }
            item { Paywall(state, actions, Modifier.widthIn(max = MAX_WIDTH)) }
            item { FeaturesCard(state.access, Modifier.widthIn(max = MAX_WIDTH)) }
            if (state.demoBilling || state.providers.any { it.demo }) {
                item { DemoPanel(state, actions.demo, Modifier.widthIn(max = MAX_WIDTH)) }
            }
        }

        state.message?.let { MessageBar(it, actions.dismissMessage, Modifier.align(Alignment.BottomCenter)) }

        state.consent?.let { consent ->
            BackHandler { actions.answerConsent(false) }
            ConsentSheet(consent, actions.answerConsent)
        }
        state.checkout?.let { checkout ->
            BackHandler { actions.cancelCheckout() }
            CheckoutSheet(checkout, actions.pay, actions.cancelCheckout)
        }
    }
}

@Composable
private fun Header(state: AppState) {
    Row(
        Modifier.widthIn(max = MAX_WIDTH).padding(top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "Billing & Sign-in",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        if (state.demoBilling) Tag("Demo store", SampleColors.Demo)
    }
}

private val MAX_WIDTH = 640.dp
private const val TICK_MS = 1_000L
