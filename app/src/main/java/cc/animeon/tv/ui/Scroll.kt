@file:OptIn(ExperimentalFoundationApi::class)

package cc.animeon.tv.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.min

/**
 * Compose 1.7 uses a "pivot" scroll on TV devices (focused item jumps to 30% of the viewport).
 * These specs give calmer, predictable D-pad scrolling.
 */

/** Keeps the focused child fully visible with margins; does not scroll if it already is. */
class MarginSpec(private val startPx: Float, private val endPx: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val trailing = offset + size
        val limit = containerSize - endPx
        return when {
            offset < startPx -> offset - startPx
            trailing > limit -> min(trailing - limit, offset - startPx)
            else -> 0f
        }
    }
}

/** Aligns the focused child to a fixed start position (Google TV style rows). */
class StartAlignSpec(private val startPx: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - startPx
}

/** Home screen: hero focused -> scroll to the very top; otherwise the focused row is aligned near the top. */
class HomeSpec(
    private val list: LazyListState,
    private val topPx: Float,
    private val atTop: () -> Boolean,
) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        if (atTop()) {
            return if (list.firstVisibleItemIndex == 0) -list.firstVisibleItemScrollOffset.toFloat() else -containerSize
        }
        return offset - topPx
    }
}

@Composable
fun ProvideMarginScroll(start: Dp = 56.dp, end: Dp = 56.dp, content: @Composable () -> Unit) {
    val d = LocalDensity.current
    val spec = remember(d, start, end) { with(d) { MarginSpec(start.toPx(), end.toPx()) } }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

@Composable
fun ProvideStartAlign(start: Dp, content: @Composable () -> Unit) {
    val d = LocalDensity.current
    val spec = remember(d, start) { with(d) { StartAlignSpec(start.toPx()) } }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

@Composable
fun ProvideHomeScroll(list: LazyListState, top: Dp, atTop: () -> Boolean, content: @Composable () -> Unit) {
    val d = LocalDensity.current
    val spec = remember(d, list, top) { with(d) { HomeSpec(list, top.toPx(), atTop) } }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}
