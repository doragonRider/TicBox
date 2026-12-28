package dev.ticbox.companion.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import dev.ticbox.companion.ui.navigation.GoogleServicesRoute
import dev.ticbox.companion.ui.navigation.PairingRoute
import dev.ticbox.companion.ui.session.SessionState
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-rUS-w390dp-h844dp-xhdpi")
class GoogleIdentityRenderTest {
    @get:Rule val compose = createComposeRule()
    private val context = RuntimeEnvironment.getApplication()
    private val watch = demoWatch(context)
    private var savedAccount: PhoneAccount? = null
    private val requests = mutableListOf<Boolean>()
    private val cancelled = CompletableDeferred<Unit>()
    private var stall = false
    private val identity =
        object : PhoneGoogleIdentity {
            override suspend fun saved() = savedAccount

            override suspend fun forget() {
                savedAccount = null
            }

            override suspend fun verify(rememberAccount: Boolean): PhoneVerification {
                requests.add(rememberAccount)
                if (stall) {
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled.complete(Unit)
                    }
                }
                val account = PhoneAccount("reader@example.org", 1800000000000)
                if (rememberAccount) savedAccount = account
                return PhoneVerification.Verified(account, rememberAccount)
            }
        }
    private val actions =
        object : SystemActions by NoSystemActions {
            override val googleIdentity = identity
        }
    private lateinit var nav: NavHostController

    private fun show(pairing: Boolean = false, demo: Boolean = false) {
        val session =
            when {
                pairing -> watch.session(key = "service", client = UnpairedClient())
                demo -> watch.session()
                else -> watch.session(key = "service")
            }
        val deps = TestDependencies(FakeSessions(SessionState.Ready(session)))
        compose.setContent {
            nav = rememberNavController()
            CompanionApp(deps, actions, nav)
        }
        compose.runOnIdle {
            if (pairing) nav.navigate(PairingRoute) else nav.navigate(GoogleServicesRoute)
        }
        compose.waitForIdle()
    }

    private fun text(id: Int) = compose.onNodeWithText(context.getString(id))

    private fun click(id: Int) {
        text(id).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun back() {
        compose.onNodeWithContentDescription(context.getString(R.string.action_back)).performClick()
        compose.waitForIdle()
    }

    private fun capture(name: String) {
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        val file = File("build/screens/google-$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use {
            compose
                .onRoot()
                .captureToImage()
                .asAndroidBitmap()
                .compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun pairingChecksWithoutStartingMigration() = pairing("en")

    @Config(qualifiers = "zh-rCN-w360dp-h780dp-xhdpi") @Test fun chinesePairing() = pairing("zh")

    private fun pairing(prefix: String) {
        val before = watch.pairing.state.value
        show(pairing = true)
        capture("$prefix-start")
        click(R.string.pair_transfer_watch)
        capture("$prefix-transfer")
        click(R.string.pair_keep_account)
        text(R.string.identity_remember).assertIsOff()
        capture("$prefix-keep")
        click(R.string.identity_verify)
        assertEquals(listOf(false), requests)
        assertNull(savedAccount)
        text(R.string.identity_verified).assertIsDisplayed()
        compose.onNodeWithTag("choose_watch").assertDoesNotExist()
        capture("$prefix-verified")
        back()
        click(R.string.pair_sign_out)
        compose.onNodeWithTag("choose_watch").assertDoesNotExist()
        capture("$prefix-signout")
        back()
        click(R.string.pair_no_account)
        compose.onNodeWithTag("choose_watch").performScrollTo()
        capture("$prefix-empty")
        back()
        back()
        click(R.string.pair_new_watch)
        compose.onNodeWithTag("choose_watch").performScrollTo()
        assertEquals(before, watch.pairing.state.value)
    }

    @Test
    fun rememberAndForgetFromSettings() {
        val before = watch.privacy.state.value
        show()
        capture("en-settings")
        click(R.string.identity_remember)
        click(R.string.identity_verify)
        assertEquals(listOf(true), requests)
        text(R.string.identity_verified_saved).assertIsDisplayed()
        capture("en-saved")
        back()
        compose.runOnIdle { nav.navigate(GoogleServicesRoute) }
        compose.onNodeWithText("reader@example.org").assertIsDisplayed()
        text(R.string.identity_verified_saved).assertDoesNotExist()
        click(R.string.identity_forget)
        assertNull(savedAccount)
        assertEquals(before, watch.privacy.state.value)
        compose.onNodeWithText("reader@example.org").assertDoesNotExist()
        text(R.string.google_cloud_sync_off).performScrollTo()
        capture("en-privacy")
    }

    @Test
    fun demoNeverUsesTheProviderOrStorage() {
        savedAccount = PhoneAccount("private@example.org", 123)
        show(demo = true)
        click(R.string.identity_verify)
        text(R.string.identity_remember).assertDoesNotExist()
        compose.onNodeWithText("private@example.org").assertDoesNotExist()
        text(R.string.identity_sample).assertIsDisplayed()
        capture("en-demo")
        assertEquals(emptyList(), requests)
    }

    @Test
    fun leavingThePrecheckCancelsPendingLogin() {
        show(pairing = true)
        click(R.string.pair_transfer_watch)
        click(R.string.pair_keep_account)
        stall = true
        click(R.string.identity_verify)
        back()
        compose.waitUntil(5000) { cancelled.isCompleted }
        assertNull(savedAccount)
    }
}
