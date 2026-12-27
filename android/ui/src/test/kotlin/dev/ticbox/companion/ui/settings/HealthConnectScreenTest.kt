package dev.ticbox.companion.ui.settings

import androidx.activity.ComponentDialog
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import dev.ticbox.companion.api.HealthConnectAvailability
import dev.ticbox.companion.api.HealthConnectChangeTiming
import dev.ticbox.companion.api.HealthConnectClient
import dev.ticbox.companion.api.HealthConnectRun
import dev.ticbox.companion.api.HealthConnectSettings
import dev.ticbox.companion.api.HealthConnectState
import dev.ticbox.companion.api.HealthConnectSyncPhase
import dev.ticbox.companion.ui.CompanionApp
import dev.ticbox.companion.ui.FakeSessions
import dev.ticbox.companion.ui.NoSystemActions
import dev.ticbox.companion.ui.R
import dev.ticbox.companion.ui.TestDependencies
import dev.ticbox.companion.ui.demoWatch
import dev.ticbox.companion.ui.navigation.HealthConnectRoute
import dev.ticbox.companion.ui.session
import dev.ticbox.companion.ui.session.SessionState
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w360dp-h720dp")
class HealthConnectScreenTest {
    @get:Rule val compose = createComposeRule()
    private val context = RuntimeEnvironment.getApplication()
    private val settings = HealthConnectSettings(enabled = true, includeRoutes = true)
    private val calls = mutableListOf<Pair<String, HealthConnectChangeTiming>>()
    private val client =
        object : HealthConnectClient by HealthConnectClient.UNAVAILABLE {
            override val state =
                MutableStateFlow(
                    HealthConnectState(
                        initialized = true,
                        settings = settings,
                        availability = HealthConnectAvailability.AVAILABLE,
                        phase = HealthConnectSyncPhase.SYNCING,
                        running = HealthConnectRun(settings),
                    )
                )

            override suspend fun setEnabled(enabled: Boolean, timing: HealthConnectChangeTiming) {
                calls += "export=$enabled" to timing
                state.value =
                    state.value.copy(
                        settings = settings.copy(enabled = enabled, includeRoutes = false)
                    )
            }

            override suspend fun setIncludeRoutes(
                enabled: Boolean,
                timing: HealthConnectChangeTiming,
            ) {
                calls += "routes=$enabled" to timing
            }
        }

    private fun show() {
        val original = demoWatch(context).session()
        val session = original.copy(services = original.services.copy(healthConnect = client))
        val dependencies = TestDependencies(FakeSessions(SessionState.Ready(session)))
        lateinit var nav: NavHostController
        compose.setContent {
            nav = rememberNavController()
            CompanionApp(dependencies, NoSystemActions, nav)
        }
        compose.waitForIdle()
        compose.runOnUiThread { nav.navigate(HealthConnectRoute) }
        compose.waitForIdle()
    }

    private fun text(id: Int) = compose.onNodeWithText(context.getString(id))

    private fun prompt(toggle: Int, message: Int) {
        text(toggle).performScrollTo().performClick()
        text(R.string.health_connect_sync_active).assertIsDisplayed()
        text(message).assertIsDisplayed()
        text(toggle).assertIsOn()
        assertTrue(calls.isEmpty())
    }

    @Test
    fun continueExportShowsWhenTheNewSettingsTakeEffect() {
        show()
        prompt(R.string.health_connect_enabled, R.string.health_connect_disable_export)
        text(R.string.health_connect_continue_sync).assertIsDisplayed().performClick()
        text(R.string.health_connect_sync_active).assertDoesNotExist()
        text(R.string.health_connect_pending_change).performScrollTo().assertIsDisplayed()
        assertEquals(listOf("export=false" to HealthConnectChangeTiming.AFTER_SYNC), calls)
    }

    @Test
    @Config(qualifiers = "de-rDE-w320dp-h640dp")
    fun stopNowForRoutesDoesNotDisableExport() {
        show()
        prompt(R.string.health_connect_routes, R.string.health_connect_disable_routes)
        text(R.string.health_connect_continue_sync).assertIsDisplayed()
        text(R.string.health_connect_stop_sync).assertIsDisplayed().performClick()
        text(R.string.health_connect_sync_active).assertDoesNotExist()
        assertEquals(listOf("routes=false" to HealthConnectChangeTiming.STOP_NOW), calls)
    }

    @Test
    fun backLeavesTheSwitchAndRunningSyncUntouched() {
        show()
        prompt(R.string.health_connect_routes, R.string.health_connect_disable_routes)
        compose.runOnUiThread {
            (ShadowDialog.getLatestDialog() as ComponentDialog)
                .onBackPressedDispatcher
                .onBackPressed()
        }
        text(R.string.health_connect_sync_active).assertDoesNotExist()
        text(R.string.health_connect_routes).assertIsOn()
        assertTrue(calls.isEmpty())
    }

    @Test
    fun completedSyncDismissesPromptAndNextToggleNeedsNoConfirmation() {
        show()
        prompt(R.string.health_connect_enabled, R.string.health_connect_disable_export)
        client.state.value =
            client.state.value.copy(phase = HealthConnectSyncPhase.COMPLETED, running = null)
        compose.waitForIdle()
        text(R.string.health_connect_sync_active).assertDoesNotExist()
        assertTrue(calls.isEmpty())
        text(R.string.health_connect_enabled).assertIsOn().performClick()
        compose.waitForIdle()
        assertEquals(listOf("export=false" to HealthConnectChangeTiming.STOP_NOW), calls)
    }
}
