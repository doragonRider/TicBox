package dev.ticbox.companion.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import dev.ticbox.companion.api.PairingClient
import dev.ticbox.companion.api.PairingFailure
import dev.ticbox.companion.api.PairingFailureKind
import dev.ticbox.companion.api.PairingPhase
import dev.ticbox.companion.api.PairingSnapshot
import dev.ticbox.companion.api.SetupClient
import dev.ticbox.companion.api.SetupFailure
import dev.ticbox.companion.api.SetupFailureKind
import dev.ticbox.companion.api.SetupPhase
import dev.ticbox.companion.api.SetupSnapshot
import dev.ticbox.companion.api.SetupStep
import dev.ticbox.companion.api.SetupStepProgress
import dev.ticbox.companion.api.SetupStepState
import dev.ticbox.companion.api.WatchAccountMatch
import dev.ticbox.companion.api.WatchClient
import dev.ticbox.companion.api.WatchSnapshot
import dev.ticbox.companion.ui.navigation.GoogleServicesRoute
import dev.ticbox.companion.ui.navigation.PairingRoute
import dev.ticbox.companion.ui.navigation.SetupRoute
import dev.ticbox.companion.ui.session.SessionState
import dev.ticbox.companion.ui.settings.GoogleIdentityPanel
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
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
    private var forgetFails = false
    private val requests = mutableListOf<Boolean>()
    private val cancelled = CompletableDeferred<Unit>()
    private var stall = false
    private var failure: PhoneVerification.Failure? = null
    private var picker: CompletableDeferred<Unit>? = null
    private var transfers = 0
    private val phoneClient =
        object : WatchClient by UnpairedClient() {
            override val state = MutableStateFlow(WatchSnapshot())
        }
    private val pairingClient =
        object : PairingClient by watch.pairing {
            override val state = MutableStateFlow(PairingSnapshot())

            override suspend fun transferWithAccount(account: WatchAccountMatch): Long {
                transfers++
                check(account.claim() && account.matches("test-sub", "reader@gmail.com"))
                account.clear()
                state.value = PairingSnapshot(operationId = 57, phase = PairingPhase.CONNECTING)
                return 57
            }
        }
    private val identity =
        object : PhoneGoogleIdentity {
            override suspend fun saved() = savedAccount

            override suspend fun forget() {
                if (forgetFails) error("Storage unavailable")
                savedAccount = null
            }

            override suspend fun verify(
                rememberAccount: Boolean,
                forTransfer: Boolean,
            ): PhoneVerification {
                requests.add(rememberAccount)
                picker?.await()
                failure?.let {
                    return it
                }
                if (stall) {
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled.complete(Unit)
                    }
                }
                val account =
                    PhoneAccount(
                        if (forTransfer) "reader@gmail.com" else "reader@example.org",
                        1800000000000,
                    )
                if (rememberAccount) savedAccount = account
                return PhoneVerification.Verified(
                    account,
                    rememberAccount,
                    if (forTransfer) WatchAccountMatch("test-sub", account.email) else null,
                )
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
                pairing ->
                    watch.session(key = "service", client = phoneClient).let {
                        it.copy(services = it.services.copy(pairing = pairingClient))
                    }
                demo -> watch.session()
                else -> {
                    phoneClient.state.value = watch.client.state.value
                    watch.session(key = "service", client = phoneClient)
                }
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

    private fun rememberSwitch() =
        text(R.string.identity_remember)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))

    private fun back() {
        compose.onNodeWithContentDescription(context.getString(R.string.action_back)).performClick()
        compose.waitForIdle()
    }

    private fun capture(name: String, settle: Boolean = true, dialog: Boolean = false) {
        if (settle) compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        val file = File("build/screens/google-$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use {
            val target = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
            target.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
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
        rememberSwitch().assertIsOff()
        capture("$prefix-keep")
        click(R.string.identity_verify)
        assertEquals(listOf(false), requests)
        assertNull(savedAccount)
        text(R.string.identity_verified).assertIsDisplayed()
        compose.onNodeWithTag("choose_watch").assertDoesNotExist()
        text(R.string.pair_keep_continue).performScrollTo().assertIsDisplayed()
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

    @Test fun phoneSwitchAwaitsWatch() = renderSwitch("en")

    @Config(qualifiers = "zh-rCN-w360dp-h780dp-xhdpi")
    @Test
    fun phoneSwitchAwaitsWatchChinese() = renderSwitch("zh")

    private fun renderSwitch(prefix: String) {
        val original = watch.client.state.value
        val link = original.connection.copy(phoneSwitch = true)
        phoneClient.state.value = original.copy(connection = link)
        val base = watch.session(key = "service", client = phoneClient)
        val setup =
            object : SetupClient by base.services.setup {
                override val state =
                    MutableStateFlow(
                        SetupSnapshot(
                            peer = link.peer,
                            sessionId = link.sessionId,
                            phase = SetupPhase.COMPLETED,
                            watchCompleteObserved = true,
                        )
                    )
            }
        pairingClient.state.value =
            PairingSnapshot(
                operationId = 7,
                phase = PairingPhase.COMPLETED,
                peer = link.peer,
                linkSessionId = link.sessionId,
                watchAccountMatched = true,
            )
        val session =
            base.copy(services = base.services.copy(setup = setup, pairing = pairingClient))
        val deps = TestDependencies(FakeSessions(SessionState.Ready(session)))
        compose.setContent {
            nav = rememberNavController()
            CompanionApp(deps, actions, nav)
        }
        compose.runOnIdle { nav.navigate(SetupRoute) }
        text(R.string.setup_complete_title).assertDoesNotExist()
        text(R.string.setup_checkin_option_title).assertDoesNotExist()
        text(R.string.setup_check_status).assertDoesNotExist()
        fun progress(completion: SetupStepState) =
            listOf(
                SetupStepProgress(SetupStep.INITIAL_DATA_PREPARATION, SetupStepState.SUCCEEDED),
                SetupStepProgress(SetupStep.COMPLETE, completion),
            )
        val running =
            SetupSnapshot(
                peer = link.peer,
                sessionId = link.sessionId,
                phase = SetupPhase.RUNNING,
                currentStep = SetupStep.COMPLETE,
                dataPreparationCompleted = true,
                phoneSwitch = true,
                progress = progress(SetupStepState.RUNNING),
            )
        setup.state.value = running
        capture("$prefix-switch-wait")
        text(R.string.setup_step_watch_finish).assertIsDisplayed()
        setup.state.value =
            running.copy(
                phase = SetupPhase.FAILED,
                progress = progress(SetupStepState.FAILED),
                failure = SetupFailure(SetupFailureKind.TIMEOUT, "phone_switch_not_confirmed"),
            )
        capture("$prefix-switch-timeout")
        text(R.string.setup_failure_timeout).assertIsDisplayed()
        click(R.string.transfer_report_button)
        compose.onNodeWithText("code=T14-02", substring = true).assertIsDisplayed()
        capture("$prefix-report", dialog = true)
        text(R.string.action_cancel).performClick()
        compose.waitForIdle()
        text(R.string.pair_transfer_watch).assertIsDisplayed()
        text(R.string.action_try_again).performScrollTo().assertIsDisplayed()
        text(R.string.setup_complete_title).assertDoesNotExist()
        setup.state.value =
            running.copy(
                phase = SetupPhase.COMPLETED,
                progress = progress(SetupStepState.SUCCEEDED),
                phoneSwitchConfirmed = true,
            )
        capture("$prefix-switch-done")
        text(R.string.setup_complete_body).assertIsDisplayed()
        phoneClient.state.value =
            original.copy(connection = link.copy(sessionId = link.sessionId + 1))
        compose.waitForIdle()
        text(R.string.setup_complete_title).assertDoesNotExist()
    }

    @Test
    fun setupDistinguishesWatchConfirmationFromPlayStoreAccess() {
        val base = watch.session(key = "service")
        val connection = base.client.state.value.connection
        pairingClient.state.value =
            PairingSnapshot(
                operationId = 57,
                phase = PairingPhase.COMPLETED,
                peer = connection.peer,
                linkSessionId = connection.sessionId,
                watchAccountMatched = true,
            )
        val session = base.copy(services = base.services.copy(pairing = pairingClient))
        val deps = TestDependencies(FakeSessions(SessionState.Ready(session)))
        compose.setContent {
            nav = rememberNavController()
            CompanionApp(deps, actions, nav)
        }
        compose.runOnIdle { nav.navigate(SetupRoute) }
        text(R.string.pair_keep_confirmed).performScrollTo().assertIsDisplayed()
        text(R.string.setup_account_skipped).assertDoesNotExist()
        capture("en-confirmed")
        pairingClient.state.value =
            pairingClient.state.value.copy(linkSessionId = connection.sessionId + 1)
        compose.waitForIdle()
        text(R.string.pair_keep_confirmed).assertDoesNotExist()
    }

    @Test
    fun keepRequiresFreshLoginAndExplicitSelectionAndReportsMismatch() {
        savedAccount = PhoneAccount("saved@example.org", 1800000000000)
        show(pairing = true)
        click(R.string.pair_transfer_watch)
        click(R.string.pair_keep_account)
        rememberSwitch().assertIsOn()
        text(R.string.pair_keep_continue).assertDoesNotExist()
        click(R.string.identity_verify)
        assertEquals(listOf(true), requests)
        assertEquals("reader@gmail.com", savedAccount?.email)
        assertEquals(0, transfers)
        click(R.string.pair_keep_continue)
        assertEquals(1, transfers)
        pairingClient.state.value =
            PairingSnapshot(
                operationId = 57,
                phase = PairingPhase.FAILED,
                associationObserved = true,
                bonded = true,
                failure = PairingFailure(PairingFailureKind.LINK, "transfer_mismatch"),
            )
        compose.waitForIdle()
        text(R.string.pair_keep_continue).assertDoesNotExist()
        text(R.string.pair_keep_mismatch).performScrollTo().assertIsDisplayed()
        capture("en-mismatch")
        click(R.string.transfer_report_button)
        compose.onNodeWithText("code=T10-17", substring = true).assertIsDisplayed()
        capture("en-match-report", dialog = true)
    }

    @Test
    fun signInFailureCanBeReviewedAndSavedWithoutSendingAnything() {
        val uri = Uri.parse("content://example.test/transfer-report")
        val stream = ByteArrayOutputStream()
        shadowOf(context.contentResolver).registerOutputStream(uri, stream)
        val launches = mutableListOf<String>()
        val documents =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry =
                    object : ActivityResultRegistry() {
                        override fun <I, O> onLaunch(
                            requestCode: Int,
                            contract: ActivityResultContract<I, O>,
                            input: I,
                            options: ActivityOptionsCompat?,
                        ) {
                            launches.add(input.toString())
                            dispatchResult(requestCode, uri)
                        }
                    }
            }
        failure = PhoneVerification.Failure.Network
        savedAccount = PhoneAccount("private@example.org", 1800000000000)
        val base = watch.session(key = "service", client = phoneClient)
        val deps = TestDependencies(FakeSessions(SessionState.Ready(base)))
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides documents) {
                nav = rememberNavController()
                CompanionApp(deps, actions, nav)
            }
        }
        compose.runOnIdle { nav.navigate(PairingRoute) }
        click(R.string.pair_transfer_watch)
        click(R.string.pair_keep_account)
        click(R.string.identity_verify)
        click(R.string.transfer_report_button)
        compose.onNodeWithText("code=T02-06", substring = true).assertIsDisplayed()
        text(R.string.action_cancel).performClick()
        compose.waitForIdle()
        assertTrue(launches.isEmpty())
        click(R.string.transfer_report_button)
        text(R.string.transfer_report_save).performClick()
        compose.waitUntil(5000) { stream.size() > 0 }
        assertEquals(listOf("ticbox-T02-06.txt"), launches)
        val content = stream.toString("UTF-8")
        assertTrue("stage=VERIFY" in content && "cause=NETWORK" in content)
        assertTrue("app=" + BuildConfig.TICBOX_VERSION in content)
        assertTrue("private" !in content && "1800000000000" !in content)
        assertEquals(0, transfers)
    }

    @Test
    fun missingCredentialAllowsExplicitRetry() {
        show()
        failure = PhoneVerification.Failure.NoCredential
        click(R.string.identity_verify)
        text(R.string.identity_none).assertIsDisplayed()
        capture("en-no-credential")
        failure = null
        click(R.string.identity_verify)
        text(R.string.identity_none).assertDoesNotExist()
        text(R.string.identity_verified).assertIsDisplayed()
        assertEquals(listOf(false, false), requests)
    }

    @Test
    fun rememberAndForgetFromSettings() {
        val before = watch.privacy.state.value
        show()
        rememberSwitch().assertIsOff()
        capture("en-settings")
        click(R.string.identity_remember_detail)
        rememberSwitch().assertIsOn()
        capture("en-remember")
        click(R.string.identity_verify)
        rememberSwitch().assertIsOn()
        assertEquals(listOf(true), requests)
        text(R.string.identity_verified_saved).assertIsDisplayed()
        capture("en-saved")
        back()
        compose.runOnIdle { nav.navigate(GoogleServicesRoute) }
        compose.onNodeWithText("reader@example.org").assertIsDisplayed()
        rememberSwitch().assertIsOn()
        text(R.string.identity_verified_saved).assertDoesNotExist()
        capture("en-reopened")
        click(R.string.identity_remember)
        capture("en-clear-dialog", dialog = true)
        text(R.string.action_cancel).performClick()
        rememberSwitch().assertIsOn()
        assertEquals("reader@example.org", savedAccount?.email)
        click(R.string.identity_forget)
        assertEquals("reader@example.org", savedAccount?.email)
        text(R.string.action_clear).performClick()
        rememberSwitch().assertIsOff()
        assertNull(savedAccount)
        assertEquals(before, watch.privacy.state.value)
        compose.onNodeWithText("reader@example.org").assertDoesNotExist()
        text(R.string.google_cloud_sync_off).performScrollTo()
        capture("en-privacy")
    }

    @Test
    fun switchingOffBeforeSavingOnlyWithdrawsTheOptIn() {
        show()
        click(R.string.identity_remember)
        click(R.string.identity_remember)
        rememberSwitch().assertIsOff()
        compose.onNode(isDialog()).assertDoesNotExist()
        click(R.string.identity_verify)
        assertEquals(listOf(false), requests)
        assertNull(savedAccount)
    }

    @Config(qualifiers = "zh-rCN-w360dp-h780dp-xhdpi")
    @Test
    fun switchStaysOnUntilTheSavedRecordIsActuallyCleared() {
        savedAccount = PhoneAccount("saved@example.org", 1797897600000)
        show()
        rememberSwitch().assertIsOn()
        capture("zh-reopened")
        forgetFails = true
        click(R.string.identity_remember)
        capture("zh-clear-dialog", dialog = true)
        text(R.string.action_clear).performClick()
        text(R.string.identity_storage_error).assertIsDisplayed()
        rememberSwitch().assertIsOn()
        compose.onNodeWithText("saved@example.org").assertIsDisplayed()
        forgetFails = false
        click(R.string.identity_remember)
        text(R.string.action_clear).performClick()
        rememberSwitch().assertIsOff()
        assertNull(savedAccount)
        text(R.string.identity_storage_error).assertDoesNotExist()
        back()
        compose.runOnIdle { nav.navigate(GoogleServicesRoute) }
        rememberSwitch().assertIsOff()
    }

    @Test
    fun cancellingForgetKeepsTheVerifiedTransferButClearingItRequiresNewVerification() {
        show(pairing = true)
        click(R.string.pair_transfer_watch)
        click(R.string.pair_keep_account)
        click(R.string.identity_remember)
        click(R.string.identity_verify)
        click(R.string.identity_remember)
        text(R.string.action_cancel).performClick()
        rememberSwitch().assertIsOn()
        text(R.string.pair_keep_continue).assertExists()
        click(R.string.identity_remember)
        text(R.string.action_clear).performClick()
        rememberSwitch().assertIsOff()
        text(R.string.pair_keep_continue).assertDoesNotExist()
        assertNull(savedAccount)
        assertEquals(0, transfers)
    }

    @Test
    fun unsuccessfulReplacementKeepsThePreviousAccountAndTheSwitchOn() {
        val previous = PhoneAccount("previous@example.org", 123)
        savedAccount = previous
        show()
        for (problem in
            listOf(
                PhoneVerification.Failure.Cancelled,
                PhoneVerification.Failure.Invalid,
                PhoneVerification.Failure.Save,
            )) {
            failure = problem
            click(R.string.identity_verify)
            assertEquals(previous, savedAccount)
            rememberSwitch().assertIsOn()
            compose.onNodeWithText(previous.email).assertIsDisplayed()
        }
        assertEquals(listOf(true, true, true), requests)
    }

    @Test
    fun savingAndForgettingMoveTheNextSectionGradually() {
        show()
        fun top() = text(R.string.google_account).fetchSemanticsNode().boundsInRoot.top
        click(R.string.identity_remember)
        val start = top()
        compose.mainClock.autoAdvance = false
        text(R.string.identity_verify).performClick()
        compose.mainClock.advanceTimeBy(80)
        val opening = top()
        capture("en-saving", settle = false)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val end = top()
        assertTrue(start < opening && opening < end)
        click(R.string.identity_forget)
        compose.mainClock.autoAdvance = false
        text(R.string.action_clear).performClick()
        compose.mainClock.advanceTimeBy(80)
        val closing = top()
        compose.onNodeWithText("reader@example.org").assertIsDisplayed()
        text(R.string.identity_forget).assertIsNotEnabled()
        capture("en-forgetting", settle = false)
        assertTrue(start < closing && closing < end)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(start, top())
    }

    @Test
    fun replacingASavedAccountFadesBetweenRows() {
        savedAccount = PhoneAccount("previous@example.org", 123)
        show()
        rememberSwitch().assertIsOn()
        compose.mainClock.autoAdvance = false
        text(R.string.identity_verify).performClick()
        compose.mainClock.advanceTimeBy(80)
        compose.onNodeWithText("previous@example.org").assertExists()
        compose.onNodeWithText("reader@example.org").assertExists()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithText("previous@example.org").assertDoesNotExist()
        compose.onNodeWithText("reader@example.org").assertIsDisplayed()
        rememberSwitch().assertIsOn()
        assertEquals(listOf(true), requests)
    }

    @Test
    fun watchReconnectDoesNotCancelThePhonePickerOrDiscardItsResult() {
        show()
        val connected = phoneClient.state.value
        val pending = CompletableDeferred<Unit>()
        picker = pending
        click(R.string.identity_remember)
        click(R.string.identity_verify)
        phoneClient.state.value = WatchSnapshot()
        compose.waitForIdle()
        rememberSwitch().assertIsOn().assertIsNotEnabled()
        pending.complete(Unit)
        compose.waitForIdle()
        text(R.string.identity_verified_saved).assertIsDisplayed()
        phoneClient.state.value = connected
        compose.waitForIdle()
        text(R.string.identity_verified_saved).assertIsDisplayed()
        rememberSwitch().assertIsOn()
        assertEquals(listOf(true), requests)
        assertEquals("reader@example.org", savedAccount?.email)
    }

    @Test
    fun providerCancellationAndTimeoutAreVisibleWithoutAutomaticRetry() {
        show()
        click(R.string.identity_remember)
        failure = PhoneVerification.Failure.Cancelled
        click(R.string.identity_verify)
        text(R.string.identity_incomplete).assertIsDisplayed()
        rememberSwitch().assertIsOn()
        capture("en-incomplete")
        failure = PhoneVerification.Failure.TimedOut
        click(R.string.identity_verify)
        text(R.string.identity_timeout).assertIsDisplayed()
        text(R.string.identity_incomplete).assertDoesNotExist()
        assertEquals(listOf(true, true), requests)
        assertNull(savedAccount)
    }

    @Test
    fun restoringAnInterruptedPickerOnlyRestoresTheNotice() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(LocalSystemActions provides actions) {
                Column { GoogleIdentityPanel(demo = false) }
            }
        }
        stall = true
        text(R.string.identity_remember).performClick()
        text(R.string.identity_verify).performClick()
        compose.waitForIdle()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        text(R.string.identity_interrupted).assertIsDisplayed()
        rememberSwitch().assertIsOff()
        assertEquals(listOf(true), requests)
        assertNull(savedAccount)
    }

    @Test
    fun newlyConnectedWatchFadesOutKeepAndBlocksOutgoingTransfer() {
        show(pairing = true)
        click(R.string.pair_transfer_watch)
        click(R.string.pair_keep_account)
        click(R.string.identity_verify)
        text(R.string.pair_keep_continue).performScrollTo()
        compose.mainClock.autoAdvance = false
        phoneClient.state.value = watch.client.state.value
        compose.mainClock.advanceTimeBy(80)
        text(R.string.pair_keep_mode).assertExists()
        text(R.string.pair_keep_continue).performClick()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        text(R.string.pair_keep_continue).assertDoesNotExist()
        assertEquals(0, transfers)
    }

    @Test
    fun phaseLabelFadesBetweenPairingSteps() {
        show(pairing = true)
        pairingClient.state.value = PairingSnapshot(phase = PairingPhase.BONDING)
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        pairingClient.state.value = PairingSnapshot(phase = PairingPhase.CONNECTING)
        compose.mainClock.advanceTimeBy(80)
        text(R.string.pairing_phase_bonding).assertExists()
        text(R.string.pairing_phase_connecting).assertExists()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        text(R.string.pairing_phase_bonding).assertDoesNotExist()
        text(R.string.pairing_phase_connecting).assertIsDisplayed()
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
        rememberSwitch().assertIsNotEnabled()
        back()
        compose.waitUntil(5000) { cancelled.isCompleted }
        assertNull(savedAccount)
    }
}
