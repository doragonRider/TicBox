package dev.ticbox.companion.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import dev.ticbox.companion.api.DeviceCommandResult
import dev.ticbox.companion.api.DeviceCommandStatus
import dev.ticbox.companion.api.DeviceSettingsClient
import dev.ticbox.companion.api.DndSyncClient
import dev.ticbox.companion.api.DndSyncMode
import dev.ticbox.companion.api.DndSyncState
import dev.ticbox.companion.api.HealthConnectAvailability
import dev.ticbox.companion.api.HealthConnectClient
import dev.ticbox.companion.api.HealthConnectSettings
import dev.ticbox.companion.api.HealthConnectState
import dev.ticbox.companion.api.HealthConnectSyncPhase
import dev.ticbox.companion.api.NotificationAlertPatchClient
import dev.ticbox.companion.api.NotificationAlertPatchMode
import dev.ticbox.companion.api.NotificationAlertPatchPhase
import dev.ticbox.companion.api.NotificationAlertPatchSnapshot
import dev.ticbox.companion.api.NotificationAlertPatchState
import dev.ticbox.companion.api.WhitelistStatus
import dev.ticbox.companion.ui.navigation.DndRoute
import dev.ticbox.companion.ui.navigation.HealthConnectRoute
import dev.ticbox.companion.ui.navigation.LanguageRoute
import dev.ticbox.companion.ui.navigation.WatchPreferencesRoute
import dev.ticbox.companion.ui.session.SessionState
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast

/**
 * Native Compose captures in ui/build/screens. Check geometry too, since overlapping controls can
 * still receive test clicks through the semantics tree.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-rUS-w390dp-h844dp-xhdpi")
class SettingsRenderTest {
    @get:Rule val compose = createComposeRule()
    private val context = RuntimeEnvironment.getApplication()
    private val watch = demoWatch(context)
    private val health =
        object : HealthConnectClient by HealthConnectClient.UNAVAILABLE {
            override val state =
                MutableStateFlow(
                    HealthConnectState(
                        initialized = true,
                        availability = HealthConnectAvailability.AVAILABLE,
                    )
                )
        }
    private val dnd =
        object : DndSyncClient by DndSyncClient.UNAVAILABLE {
            override val state = MutableStateFlow(DndSyncState(connected = true))
            override val whitelistStatus = MutableStateFlow(WhitelistStatus.IDLE)
        }
    private val patch =
        object : NotificationAlertPatchClient by watch.notificationAlertPatch {
            override val state =
                MutableStateFlow(
                    NotificationAlertPatchState(
                        NotificationAlertPatchPhase.READY,
                        NotificationAlertPatchSnapshot(
                            optedIn = true,
                            optInSurvivedReboot = true,
                            running = true,
                            hooked = true,
                            mode = NotificationAlertPatchMode.ALL,
                            issue = null,
                        ),
                        current = true,
                    )
                )
        }

    @Test
    fun readbackHighlightsInPlaceAndShowsOneShortToastAfterConfirmation() {
        val initial = CompletableDeferred<String?>()
        val verified = CompletableDeferred<String?>()
        var calls = 0
        val device =
            object : DeviceSettingsClient by watch.deviceSettings {
                override suspend fun readWatchLanguage(): String? {
                    calls++
                    return if (calls == 1) initial.await() else verified.await()
                }

                override suspend fun setLanguageTags(languageTags: String?) =
                    DeviceCommandResult(
                        DeviceCommandStatus.PERSISTED_AND_SUBMITTED,
                        submittedLanguageTag = languageTags,
                    )
            }
        val base = watch.session()
        val session = base.copy(services = base.services.copy(deviceSettings = device))
        val deps = TestDependencies(FakeSessions(SessionState.Ready(session)))
        lateinit var nav: NavHostController
        compose.setContent {
            nav = rememberNavController()
            CompanionApp(deps, NoSystemActions, nav)
        }
        compose.runOnIdle { nav.navigate(WatchPreferencesRoute) }
        val more = compose.onNodeWithText("More languages")
        more.performScrollTo()
        assertEquals(1, calls)
        more.performClick()
        compose.onNodeWithTag("language_search").performTextInput("pt-")
        val first = compose.onNodeWithTag("watch_language_pt-BR")
        val before = first.getBoundsInRoot()
        initial.complete("pt-BR")
        compose.waitUntil(5000) {
            compose.waitForIdle()
            compose
                .onAllNodes(androidx.compose.ui.test.hasText("On watch · Portuguese (Brazil)"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(before, first.getBoundsInRoot())
        compose.onNodeWithContentDescription("On watch · Portuguese (Brazil)").assertIsDisplayed()
        compose.onNodeWithTag("watch_language_pt-PT").performClick()
        compose.waitUntil(5000) {
            compose.waitForIdle()
            calls == 2
        }
        assertEquals(0, ShadowToast.shownToastCount())
        more.assertIsDisplayed().performClick()
        compose.onNodeWithText("Loading…").assertDoesNotExist()
        verified.complete("pt-PT")
        compose.waitUntil(5000) {
            compose.waitForIdle()
            ShadowToast.shownToastCount() > 0
        }
        assertEquals("Applied Portuguese (Portugal)", ShadowToast.getTextOfLatestToast())
        assertEquals(Toast.LENGTH_SHORT, ShadowToast.getLatestToast().duration)
        assertEquals(2, calls)
    }

    @Test fun english() = render("en")

    @Test @Config(qualifiers = "zh-rCN-w360dp-h800dp-night-xhdpi") fun chinese() = render("zh")

    @Test @Config(qualifiers = "de-rDE-w320dp-h640dp-xhdpi") fun narrow() = render("de")

    @Test
    @Config(qualifiers = "ja-rJP-w320dp-h640dp-xhdpi")
    fun ja() = render("ja", languageOnly = true)

    @Test
    @Config(qualifiers = "ko-rKR-w320dp-h640dp-xhdpi")
    fun ko() = render("ko", languageOnly = true)

    @Test @Config(qualifiers = "ru-rRU-w360dp-h800dp-xhdpi") fun russian() = render("ru")

    @Test
    @Config(qualifiers = "fr-rFR-w320dp-h640dp-xhdpi")
    fun fr() = render("fr", languageOnly = true)

    @Test
    @Config(qualifiers = "es-rES-w320dp-h640dp-xhdpi")
    fun es() = render("es", languageOnly = true)

    @Test
    @Config(qualifiers = "pt-rBR-w320dp-h640dp-xhdpi")
    fun portuguese() = render("pt-BR", languageOnly = true)

    @Test
    @Config(qualifiers = "it-rIT-w320dp-h640dp-xhdpi")
    fun it() = render("it", languageOnly = true)

    @Test
    @Config(qualifiers = "zh-rTW-w320dp-h640dp-xhdpi")
    fun traditionalChinese() = render("zh-TW", languageOnly = true)

    private fun render(prefix: String, languageOnly: Boolean = false) {
        val base = watch.session(key = "real", dnd = dnd, notificationAlertPatch = patch)
        val session = base.copy(services = base.services.copy(healthConnect = health))
        val apps =
            listOf(
                PhoneApp("com.chat", "Chat"),
                PhoneApp("com.mail", "Mail"),
                PhoneApp("com.work", "Work"),
            )
        runBlocking { apps.forEach { watch.notifications.setPackageEnabled(it.packageName, true) } }
        val deps = TestDependencies(FakeSessions(SessionState.Ready(session)), FakePhoneApps(apps))
        lateinit var nav: NavHostController
        compose.setContent {
            nav = rememberNavController()
            CompanionApp(deps, NoSystemActions, nav)
        }
        fun open(route: Any) {
            compose.waitForIdle()
            compose.runOnUiThread { nav.navigate(route) }
            compose.waitForIdle()
        }
        fun save(name: String, dialog: Boolean = false) {
            compose.mainClock.advanceTimeBy(1000)
            compose.waitForIdle()
            val file = File("build/screens/$prefix-$name.png")
            file.parentFile?.mkdirs()
            file.outputStream().use {
                val target = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
                target
                    .captureToImage()
                    .asAndroidBitmap()
                    .compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        fun text(id: Int) = compose.onNodeWithText(context.getString(id))
        fun top() {
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
            compose.waitForIdle()
        }
        fun languages() {
            open(WatchPreferencesRoute)
            if (!languageOnly) save("watch")
            text(R.string.dnd_page).performScrollTo()
            text(R.string.language_english).assertIsDisplayed()
            text(R.string.language_simplified_chinese).assertIsDisplayed()
            val more = text(R.string.preferences_more_languages).assertIsDisplayed()
            save("languages")
            more.performClick()
            compose.onNodeWithTag("language_search").assertIsDisplayed()
            save("language-picker", dialog = true)
            compose.onNodeWithTag("language_search").performTextInput("zh-")
            save("language-filter", dialog = true)
            compose
                .onNodeWithTag("watch_languages")
                .performScrollToNode(hasTestTag("watch_language_zh-TW"))
            compose.onNodeWithTag("watch_language_zh-TW").assertIsDisplayed().performClick()
            compose.waitUntil(5000) {
                compose.waitForIdle()
                watch.deviceSettings.state.value.preferences.languageTags == "zh-TW"
            }
            save("language-selected")
            compose.onNodeWithText("中文（繁體，台灣）").assertIsDisplayed()
        }
        if (languageOnly) return languages()
        open(LanguageRoute)
        val language = AppLanguage.fromTag(prefix)
        text(language.label).performScrollTo().assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(language, deps.preferences.language.value)
        save("app-language")
        open(HealthConnectRoute)
        save("health")
        text(R.string.health_connect_enabled).assertIsDisplayed()
        text(R.string.health_connect_update_required).assertDoesNotExist()
        health.state.value =
            health.state.value.copy(availability = HealthConnectAvailability.UPDATE_REQUIRED)
        save("unavailable")
        assertTrue(
            text(R.string.health_connect_update_required).getBoundsInRoot().bottom <
                text(R.string.health_connect_enabled).getBoundsInRoot().top
        )
        health.state.value =
            health.state.value.copy(
                availability = HealthConnectAvailability.AVAILABLE,
                settings = HealthConnectSettings(enabled = true),
                phase = HealthConnectSyncPhase.NEEDS_PERMISSION,
            )
        save("permission")
        text(R.string.health_connect_grant).assertIsDisplayed()
        text(R.string.health_connect_sync).assertDoesNotExist()
        health.state.value =
            health.state.value.copy(
                phase = HealthConnectSyncPhase.COMPLETED,
                inserted = 15,
                lastSyncAtMillis = 1772230770000L,
                requiredPermissions = setOf("steps"),
                grantedPermissions = setOf("steps"),
            )
        compose.waitForIdle()
        text(R.string.health_connect_note).performScrollTo()
        save("results")
        languages()
        val applied = patch.state.value
        patch.state.value =
            applied.copy(snapshot = applied.snapshot?.copy(mode = NotificationAlertPatchMode.OFF))
        open(DndRoute)
        save("setup")
        assertTrue(
            text(R.string.dnd_whitelist_note).getBoundsInRoot().bottom <
                text(R.string.dnd_whitelist_setup).getBoundsInRoot().top
        )
        patch.state.value = applied
        save("dnd")
        compose.onNodeWithTag("dnd_whitelist").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.waitUntil(5000) {
            compose.onAllNodes(hasTestTag("app_com.chat")).fetchSemanticsNodes().isNotEmpty()
        }
        save("list")
        val back =
            compose
                .onNodeWithContentDescription(context.getString(R.string.action_back))
                .getBoundsInRoot()
        val title = text(R.string.dnd_page).assertIsDisplayed().getBoundsInRoot()
        val filter =
            compose
                .onNodeWithContentDescription(context.getString(R.string.notifications_filter))
                .getBoundsInRoot()
        assertTrue(
            back.right <= title.left && title.right > title.left && title.right <= filter.left
        )
        val toggle = compose.onNodeWithTag("dnd_whitelist").getBoundsInRoot()
        val note = text(R.string.dnd_whitelist_note).getBoundsInRoot()
        val search = compose.onNodeWithTag("app_search").getBoundsInRoot()
        assertTrue(toggle.bottom <= note.top && note.bottom < search.top)
        compose
            .onNodeWithTag("app_com.chat")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        save("apps")
        runBlocking { watch.notifications.setSoundEnabled(false) }
        compose.waitForIdle()
        top()
        save("locked")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag("app_com.chat"))
        compose.onNodeWithTag("alert_vibration_com.chat_ALWAYS").performScrollTo()
        save("controls")
        compose.onNodeWithTag("alerts_com.chat").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        top()
        dnd.state.value = DndSyncState(DndSyncMode.FOLLOW_PHONE, phoneDnd = false, connected = true)
        dnd.whitelistStatus.value = WhitelistStatus.FAILED
        compose.mainClock.advanceTimeBy(1000)
        compose.waitForIdle()
        text(R.string.dnd_whitelist_failed).performScrollTo()
        text(R.string.action_try_again).performScrollTo()
        save("failed")
        val error = text(R.string.dnd_whitelist_failed).getBoundsInRoot()
        assertTrue(compose.onNodeWithTag("dnd_whitelist").getBoundsInRoot().bottom < error.top)
    }
}
