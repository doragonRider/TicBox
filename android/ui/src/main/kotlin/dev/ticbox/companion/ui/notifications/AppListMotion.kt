package dev.ticbox.companion.ui.notifications

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import dev.ticbox.companion.ui.PhoneApp
import dev.ticbox.companion.ui.designsystem.PageList
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Keep the visible, expanded alert panel under the user's finger. Otherwise preserve the average
 * position of the two rows at the viewport's third divisions. Above both -> compensate all the
 * displacement, between -> half, below -> none. Measure real offsets so expanded rows, variable
 * text sizes and batches work too.
 */
@Composable
internal fun AppPageList(
    padding: PaddingValues,
    apps: InstalledApps?,
    visible: List<PhoneApp>,
    expanded: String?,
    spacing: Dp,
    keyPrefix: String = "",
    content: LazyListScope.() -> Unit,
) {
    val list = rememberLazyListState()
    val motion = remember(list) { AppListMotion() }
    val scope = rememberCoroutineScope()
    val previous = motion.apps
    val updating =
        previous is InstalledApps.Loaded && apps is InstalledApps.Loaded && previous !== apps
    SideEffect {
        val old = motion.visible
        motion.apps = apps
        motion.visible = visible
        if (!updating || old.isEmpty() || visible.isEmpty()) return@SideEffect
        if (
            old.size == visible.size &&
                old.indices.all { old[it].packageName == visible[it].packageName }
        )
            return@SideEffect
        motion.adjustment?.cancel()
        if (list.isScrollInProgress) return@SideEffect

        val layout = list.layoutInfo
        val pinned = expanded?.let { name ->
            layout.visibleItemsInfo
                .firstOrNull {
                    it.key == keyPrefix + name &&
                        it.offset < layout.viewportEndOffset - layout.afterContentPadding &&
                        it.offset + it.size > layout.contentTop
                }
                ?.takeIf { visible.any { app -> app.packageName == name } }
        }
        val anchors =
            if (pinned != null) listOf(pinned.key to pinned.offset)
            else {
                val newRows = visible.associateBy { keyPrefix + it.packageName }
                val oldRows = old.associateBy { keyPrefix + it.packageName }
                layout.anchors { key ->
                    // Include the settings cards when they occupy the upper part of the page.
                    // A renamed row can move independently, so don't follow it across the list.
                    val row = oldRows[key]
                    if (row == null)
                        key == "sync" ||
                            key == "whitelist" ||
                            key == "mode" ||
                            key == "alerts" ||
                            key == "search"
                    else row.label == newRows[key]?.label
                }
            }
        if (anchors.isEmpty()) return@SideEffect
        motion.adjustment = scope.launch {
            val next = snapshotFlow { list.layoutInfo }.first { it !== layout }
            if (list.isScrollInProgress || next.viewportSize != layout.viewportSize) return@launch
            val offsets = next.visibleItemsInfo.associate { it.key to it.offset }
            val distances = anchors.mapNotNull { (key, y) -> offsets[key]?.minus(y) }
            if (distances.isEmpty()) {
                // A large batch or a rename can move the panel beyond the next measured window.
                if (pinned != null) {
                    val index =
                        pinned.index + visible.indexOfFirst { it.packageName == expanded } -
                            old.indexOfFirst { it.packageName == expanded }
                    list.requestScrollToItem(index, -pinned.offset)
                }
                return@launch
            }
            val shift = distances.average().toFloat()
            if (abs(shift) < 0.5f || abs(shift) > next.viewportSize.height) return@launch
            // A half-distance scroll needs half the settling threshold to finish in the
            // same frame as animateItem. A drag interrupts this default-priority scroll.
            list.animateScrollBy(
                shift,
                spring(
                    stiffness = Spring.StiffnessMediumLow,
                    visibilityThreshold = if (distances.first() != distances.last()) 0.5f else 1f,
                ),
            )
        }
    }
    PageList(
        padding,
        state = list,
        spacing = spacing,
        rowAnimation = {
            // Open the gap before drawing new text. Retire old text before its neighbours meet.
            if (updating)
                Modifier.animateItem(
                    fadeInSpec = tween(140, delayMillis = 115),
                    fadeOutSpec = tween(85),
                )
            else Modifier.animateItem(fadeOutSpec = tween(85))
        },
        content = content,
    )
}

private class AppListMotion {
    var apps: InstalledApps? = null
    var visible = emptyList<PhoneApp>()
    var adjustment: Job? = null
}

private val LazyListLayoutInfo.contentTop: Int
    get() {
        val search = visibleItemsInfo.firstOrNull { it.key == "search" && it.offset <= 0 }
        return if (search == null) 0 else maxOf(0, search.offset + search.size)
    }

private fun LazyListLayoutInfo.anchors(keep: (Any) -> Boolean): List<Pair<Any, Int>> {
    val top = contentTop
    val bottom = viewportEndOffset - afterContentPadding
    val rows = visibleItemsInfo.filter {
        it.offset + it.size > top && it.offset < bottom && keep(it.key)
    }
    if (rows.isEmpty()) return emptyList()
    return listOf(1, 2).map { part ->
        val y = top + (bottom - top) * part / 3
        val row = rows.minBy { maxOf(it.offset - y, y - (it.offset + it.size), 0) }
        row.key to row.offset
    }
}
