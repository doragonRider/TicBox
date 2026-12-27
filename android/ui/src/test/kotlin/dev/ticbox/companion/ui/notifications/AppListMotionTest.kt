package dev.ticbox.companion.ui.notifications

import android.graphics.Bitmap
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import dev.ticbox.companion.api.NotificationAlertMode
import dev.ticbox.companion.api.NotificationAppAlertSettings
import dev.ticbox.companion.ui.PhoneApp
import dev.ticbox.companion.ui.designsystem.CompanionTheme
import java.io.File
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-rUS-w360dp-h720dp-mdpi")
class AppListMotionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun insertAndRemoveAtTheTopMiddleAndBottom() = exercise(null)

    @Test fun keepAnExpandedRowStill() = exercise(16)

    private fun exercise(expanded: Int?) {
        val initial = List(40) { PhoneApp("example.app$it", "App $it") }
        var rows by mutableStateOf(initial)
        compose.setContent {
            CompanionTheme {
                Surface {
                    val visible = rows
                    AppPageList(
                        PaddingValues(0.dp),
                        InstalledApps.Loaded(rows),
                        visible,
                        expanded?.let { "example.app$it" },
                        spacing = 8.dp,
                    ) {
                        items(visible, key = { it.packageName }) { app ->
                            val panel =
                                if (app.packageName == "example.app$expanded")
                                    AppAlertControls(
                                        NotificationAppAlertSettings(
                                            NotificationAlertMode.NEVER,
                                            NotificationAlertMode.ALWAYS,
                                        ),
                                        true,
                                        true,
                                        true,
                                        {},
                                        {},
                                        {},
                                        whitelist = true,
                                    )
                                else null
                            AppRow(app, panel != null, true, { null }, panel) {}
                        }
                    }
                }
            }
        }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(12)
        compose.waitForIdle()
        fun y(index: Int) =
            compose.onNodeWithTag("app_example.app$index").fetchSemanticsNode().boundsInRoot.top
        val pitch = y(14) - y(13)
        val top = y(13)
        val lower = if (expanded == null) 20 else 17
        val bottom = y(lower)
        val fixed = y(16)
        compose.mainClock.autoAdvance = false
        val dir = File(if (expanded == null) "build/motion" else "build/pinned").apply { mkdirs() }

        val cases =
            if (expanded == null) listOf(14 to 1f, 17 to 0.5f, 20 to 0f)
            else listOf(16 to 1f, 17 to 0f)
        for ((index, share) in cases) {
            for (adding in listOf(true, false)) {
                rows =
                    if (adding)
                        initial.toMutableList().apply {
                            add(index, PhoneApp("example.chat", "Chat"))
                        }
                    else initial
                val samples =
                    List(36) { frame ->
                        compose.mainClock.advanceTimeByFrame()
                        compose.waitForIdle()
                        if (frame == 0 || frame == 7 || frame == 14 || frame == 35)
                            File(dir, "$index-$adding-${frame.toString().padStart(2,'0')}.png")
                                .outputStream()
                                .use {
                                    compose
                                        .onRoot()
                                        .captureToImage()
                                        .asAndroidBitmap()
                                        .compress(Bitmap.CompressFormat.PNG, 100, it)
                                }
                        if (expanded != null)
                            assertEquals(fixed, y(16), 1f, "Panel moved at $index on frame $frame")
                        (y(13) - top) to (y(lower) - bottom)
                    }
                val expected = if (adding) -share * pitch to (1f - share) * pitch else 0f to 0f
                val (a, b) = samples.last()
                assertEquals(expected.first, a, 1f, "upper row at $index")
                assertEquals(expected.second, b, 1f, "lower row at $index")
                for ((upper, lowerShift) in samples) {
                    if (share == 1f) assertEquals(0f, lowerShift, 1f)
                    if (share == 0f) assertEquals(0f, upper, 1f)
                    if (share == 0.5f) assertEquals(-upper, lowerShift, 1f)
                }
                assertTrue(
                    samples.zipWithNext().all { (from, to) ->
                        abs(from.first - to.first) < pitch / 4 &&
                            abs(from.second - to.second) < pitch / 4
                    }
                )
            }
        }
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun newIconAndNameBlendInWithoutRemovingTheRow() {
        var row by mutableStateOf(PhoneApp("example.app", "Mail", iconKey = "blue"))
        val reads = mutableListOf<String>()
        compose.setContent {
            CompanionTheme {
                Surface {
                    AppRow(
                        row,
                        true,
                        true,
                        { app ->
                            reads += app.iconKey
                            createBitmap(40, 40)
                                .apply {
                                    eraseColor(
                                        if (app.iconKey == "blue") android.graphics.Color.BLUE
                                        else android.graphics.Color.RED
                                    )
                                }
                                .asImageBitmap()
                        },
                        null,
                    ) {}
                }
            }
        }
        compose.waitForIdle()
        fun pixel() = compose.onRoot().captureToImage().asAndroidBitmap().getPixel(36, 30)
        val first = pixel()
        compose.mainClock.autoAdvance = false
        row = row.copy(label = "Inbox", iconKey = "red")
        repeat(10) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        compose.waitForIdle()
        val middle = pixel()
        compose.onNodeWithText("Mail", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Inbox", useUnmergedTree = true).assertExists()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val last = pixel()
        compose.onNodeWithText("Inbox").assertExists()
        compose.onNodeWithText("Mail", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(listOf("blue", "red"), reads)
        assertEquals(android.graphics.Color.BLUE, first)
        assertEquals(android.graphics.Color.RED, last)
        assertTrue(middle != first && middle != last)
    }
}
