package dev.namdev.billingoauth

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.namdev.billingoauth.ui.HomeActions
import dev.namdev.billingoauth.ui.HomeScreen
import dev.namdev.billingoauth.ui.SampleTheme

class MainActivity : ComponentActivity() {

    private val controller get() = (application as SampleApp).controller

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val state by controller.state.collectAsStateWithLifecycle()
            SampleTheme {
                HomeScreen(state, HomeActions.from(controller, this))
            }
        }
    }

    /** Purchases can change outside the app (Play subscription center, another device, a renewal). */
    override fun onResume() {
        super.onResume()
        controller.refresh()
    }
}
