package dev.ticbox.companion.ui.device

import dev.ticbox.companion.api.DeviceCommandResult
import dev.ticbox.companion.api.DeviceCommandStatus
import dev.ticbox.companion.api.DeviceSettingsClient
import dev.ticbox.companion.ui.R
import dev.ticbox.companion.ui.demoWatch
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WatchLanguageReadbackTest {
    private val base = demoWatch(RuntimeEnvironment.getApplication()).deviceSettings
    private var actual: String? = "fr-CA"
    private var reads = 0
    private val device =
        object : DeviceSettingsClient by base {
            override suspend fun readWatchLanguage(): String? {
                reads++
                return actual
            }

            override suspend fun setLanguageTags(languageTags: String?) =
                DeviceCommandResult(
                    DeviceCommandStatus.PERSISTED_AND_SUBMITTED,
                    submittedLanguageTag = languageTags ?: "fr-CA",
                )
        }

    @Test
    fun catalogPreservesRegionsAndSearchesBothNamesAndTags() {
        val rows = watchLanguages(Locale.US)
        assertEquals(75, rows.size)
        assertEquals(75, rows.map { it.tag }.distinct().size)
        assertFalse(rows.any { it.tag == "en-XA" })
        assertTrue(rows.single { it.matches("nl-be") }.matches("Dutch"))
        assertTrue(rows.single { it.matches("fr-CA") }.matches("Français"))
        assertTrue(rows.any { it.tag == "tr-CY" })
        assertEquals("he-IL", watchLanguageTag("iw-IL"))
        assertEquals("zh-TW", watchLanguageTag("zh-Hant-TW"))
        assertEquals("zh-HK", watchLanguageTag("zh-HK"))
        assertEquals("en-CA", watchLanguageTag("en-CA"))
        assertEquals("fr-CA", watchLanguageTag("fr-CA,en-US"))
    }

    @Test
    fun prefetchIsSilentAndLateApplicationOnlyConfirmsTheLastSelection() = runTest {
        val tracker = WatchLanguageReadback(backgroundScope)
        val events = mutableListOf<WatchLanguageResult>()
        backgroundScope.launch { tracker.results.collect { events.add(it) } }
        tracker.enter(device, 1)
        runCurrent()
        assertEquals("fr-CA", tracker.applied.value)
        assertTrue(events.isEmpty())
        tracker.select(device, "en-US")
        advanceTimeBy(400)
        tracker.select(device, "zh-HK")
        advanceTimeBy(1000)
        assertEquals(2, reads)
        assertTrue(events.isEmpty())
        actual = "zh-Hant-HK"
        advanceTimeBy(1700)
        assertEquals(
            listOf(WatchLanguageResult(R.string.preferences_language_applied, "zh-HK")),
            events,
        )
        assertEquals("zh-HK", tracker.applied.value)
    }

    @Test
    fun distinguishesFallbackMissingBridgeAndResolvedPhoneDefault() = runTest {
        val tracker = WatchLanguageReadback(backgroundScope)
        val events = mutableListOf<WatchLanguageResult>()
        backgroundScope.launch { tracker.results.collect { events.add(it) } }
        tracker.enter(device, 1)
        runCurrent()
        tracker.select(device, "nl-BE")
        advanceTimeBy(2600)
        assertEquals(
            WatchLanguageResult(R.string.preferences_language_not_applied, "fr-CA"),
            events.single(),
        )
        tracker.select(device, null)
        advanceTimeBy(900)
        assertEquals(
            WatchLanguageResult(R.string.preferences_language_applied, "fr-CA"),
            events.last(),
        )
        actual = null
        tracker.select(device, "zh-CN")
        advanceTimeBy(900)
        assertNull(tracker.applied.value)
        assertEquals(WatchLanguageResult(R.string.preferences_language_unconfirmed), events.last())
        tracker.select(device, "en-GB")
        tracker.enter(null, 0)
        advanceTimeBy(4000)
        assertEquals(3, events.size)
    }
}
