package dev.namdev.billingoauth.ui

import android.app.Activity
import android.app.Application
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import com.github.takahirom.roborazzi.captureRoboImage
import dev.namdev.billingoauth.DemoEvent
import dev.namdev.billingoauth.TestApp
import dev.namdev.billingoauth.auth.ProviderId
import dev.namdev.billingoauth.auth.RedirectInbox
import dev.namdev.billingoauth.billing.Tier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A scripted tour of the real app (controller, demo store, demo identity provider), one frame per step.
 * `./gradlew :app:recordRoborazziDebug` writes the frames and `scripts/make_demo_gif.py` turns them into
 * docs/demo.gif. A plain test run checks that the tour still works.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
class DemoFramesTest {

    @get:Rule
    val compose = createComposeRule()

    private val scope = CoroutineScope(UnconfinedTestDispatcher())
    private val app = TestApp(scope)
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).get()
    private var frame = 0

    @After
    fun tearDown() = scope.cancel()

    private fun capture() {
        compose.waitForIdle()
        frame++
        compose.onRoot().captureRoboImage("build/demo-frames/frame-%02d.png".format(frame))
    }

    private fun tap(text: String) = compose.onNode(hasText(text) and hasClickAction()).performClick()
    private fun scrollTo(text: String) = compose.onNode(hasScrollAction()).performScrollToNode(hasText(text))
    private fun top() = compose.onNode(hasScrollAction()).performScrollToIndex(0)

    @Test
    fun tour() {
        RedirectInbox.take()
        val controller = app.controller()
        compose.setContent {
            val state by controller.state.collectAsState()
            SampleTheme(dark = false) {
                HomeScreen(state, HomeActions.from(controller, activity), now = { app.now }, ticking = false)
            }
        }
        capture() // signed out: prices are shown, buying needs an account

        compose.onNode(hasText("Sign in") and hasClickAction(), useUnmergedTree = true)
        controller.signIn(activity, ProviderId.MICROSOFT); capture() // the provider's consent page (demo)
        tap("Allow"); capture() // signed in with PKCE; tokens stored encrypted
        tap("OK")

        scrollTo("Start 7-day free trial"); capture() // offers picked per user: Plus has a trial, Pro an intro price
        tap("Start 7-day free trial"); capture() // checkout with test cards
        tap("Test card, always approves"); capture() // verified, acknowledged, Plus unlocked
        tap("OK")

        scrollTo("Upgrade now"); tap("Upgrade now"); capture() // upgrade: prorated, starts now
        tap("Test card, always approves"); tap("OK")
        assertEquals(Tier.PRO, controller.state.value.access.tier)

        controller.demo(DemoEvent.FAIL_RENEWAL); top(); capture() // grace period: still Pro, asked to fix payment
        controller.demo(DemoEvent.END_GRACE); top(); capture() // account hold: features locked until fixed
        controller.demo(DemoEvent.FIX_PAYMENT); top(); capture() // fixed: Pro is back

        controller.demo(DemoEvent.EXPIRE_TOKENS)
        controller.callApi(ProviderId.MICROSOFT); top(); capture() // the API call refreshes the token first
        assertEquals(Tier.PRO, controller.state.value.access.tier)
    }
}
