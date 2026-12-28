package dev.ticbox.companion.ui.device

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.material3.Surface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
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
class WatchLanguageMotionTest {
    @get:Rule val compose = createComposeRule()

    private val selections = mutableListOf<String?>()
    private val list
        get() = compose.onNodeWithTag("watch_languages")

    private val search
        get() = compose.onNodeWithTag("language_search")

    private val close
        get() = compose.onNodeWithContentDescription("Cancel")

    private val dialog
        get() = compose.onNode(isDialog())

    private fun open() {
        compose.setContent {
            CompanionTheme {
                Surface {
                    WatchLanguageOptions("en-US", null, true, { selections.add(it) })
                }
            }
        }
        compose.onNodeWithText("More languages").performClick()
        compose.waitForIdle()
    }

    private fun frame(name: String): Int {
        val bitmap = dialog.captureToImage().asAndroidBitmap()
        val path = File("build/language-motion/$name.png")
        path.parentFile?.mkdirs()
        path.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Color.alpha(bitmap.getPixel(4, 4))
    }

    @Test
    fun closeButtonSlidesDownAndFadesTheScrim() {
        open()
        val full = frame("open")
        val top = search.fetchSemanticsNode().boundsInRoot.top
        compose.mainClock.autoAdvance = false
        close.performClick()
        compose.mainClock.advanceTimeBy(64)
        val middle = frame("closing")
        assertTrue(search.fetchSemanticsNode().boundsInRoot.top > top)
        assertTrue(middle in 1 until full, "alpha $full -> $middle")
        compose.mainClock.advanceTimeBy(64)
        val end = frame("closing-end")
        assertTrue(end < middle, "alpha $middle -> $end")
        compose.mainClock.autoAdvance = true
        dialog.assertDoesNotExist()
        assertTrue(selections.isEmpty())
    }

    @Test
    fun aFlingFromOneRowDownStopsAtTheTopAndOnlyAnotherSwipeDismisses() {
        open()
        list.performScrollToIndex(1)
        compose.waitForIdle()
        val top = search.fetchSemanticsNode().boundsInRoot.top
        list.performTouchInput {
            swipeDown(startY = 15f, endY = height - 20f, durationMillis = 140)
        }
        compose.waitForIdle()
        search.assertIsDisplayed()
        assertEquals(top, search.fetchSemanticsNode().boundsInRoot.top)
        val full = frame("top")
        list.performTouchInput {
            down(Offset(centerX, 10f))
            moveBy(Offset(0f, 150f), 80)
        }
        compose.waitForIdle()
        val middle = frame("drag")
        assertTrue(middle in 1 until full, "alpha $full -> $middle")
        list.performTouchInput { moveBy(Offset(0f, 220f), 80) }
        compose.waitForIdle()
        val end = frame("drag-end")
        assertTrue(end in 1 until middle, "alpha $middle -> $end")
        list.performTouchInput { up() }
        compose.waitForIdle()
        dialog.assertDoesNotExist()
        assertTrue(selections.isEmpty())
    }

    @Test
    fun draggingTheHeaderWhileScrolledDoesNotDismissButOutsideTapStillWorks() {
        open()
        list.performScrollToIndex(30)
        compose.waitForIdle()
        val top = search.fetchSemanticsNode().boundsInRoot.top
        dialog.performTouchInput { swipeDown(startY = 100f, endY = 670f, durationMillis = 180) }
        compose.waitForIdle()
        assertEquals(top, search.fetchSemanticsNode().boundsInRoot.top)
        dialog.performTouchInput { click(Offset(10f, 6f)) }
        dialog.assertDoesNotExist()
        assertTrue(selections.isEmpty())
    }

    @Test
    fun aSingleDragFadesBothWaysAcrossTheDismissThreshold() {
        open()
        list.performScrollToIndex(0)
        compose.waitForIdle()
        val full = frame("turn-00")
        val start = search.fetchSemanticsNode().boundsInRoot.top
        list.performTouchInput { down(Offset(centerX, 8f)) }
        val samples = mutableListOf(full)
        // Keep the pointer down past the dismissal threshold, pause and then reverse direction.
        for (step in 1..36) {
            dialog.performTouchInput {
                repeat(2) { moveBy(Offset(0f, if (step <= 18) 26f else -26f), 16) }
            }
            compose.waitForIdle()
            samples += frame("turn-" + step.toString().padStart(2, '0'))
            if (step == 18) {
                compose.mainClock.advanceTimeBy(500)
                assertEquals(samples.last(), frame("held"), "A held sheet should not keep fading")
            }
        }
        dialog.performTouchInput { up() }
        compose.waitForIdle()
        assertTrue(samples[18] < full / 2 && samples[18] > 0, samples.toString())
        assertTrue(samples.take(19).zipWithNext().all { (a, b) -> a >= b }, samples.toString())
        assertTrue(samples.drop(18).zipWithNext().all { (a, b) -> a <= b }, samples.toString())
        assertTrue(samples.zipWithNext().all { (a, b) -> abs(a - b) <= 6 }, samples.toString())
        assertTrue(abs(full - samples.last()) < 4)
        assertEquals(start, search.fetchSemanticsNode().boundsInRoot.top, 1f)
        assertTrue(selections.isEmpty())
    }

    @Test
    fun aChoiceIsSentOnceAndClosesWithMotion() {
        open()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("watch_language_en-US").performClick()
        compose.mainClock.advanceTimeBy(64)
        assertEquals(listOf<String?>("en-US"), selections)
        dialog.assertExists()
        compose.mainClock.autoAdvance = true
        dialog.assertDoesNotExist()
    }
}
