package app.selects.mobile.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Position and jumping for either kind of lazy container. */
interface ScrollTarget {
    val total: Int
    val first: Int
    val visible: Int
    val scrolling: Boolean

    suspend fun jump(index: Int)
}

@Composable
fun rememberScrollTarget(state: LazyGridState): ScrollTarget =
    remember(state) {
        object : ScrollTarget {
            override val total get() = state.layoutInfo.totalItemsCount
            override val first get() = state.firstVisibleItemIndex
            override val visible get() = state.layoutInfo.visibleItemsInfo.size
            override val scrolling get() = state.isScrollInProgress

            override suspend fun jump(index: Int) = state.scrollToItem(index)
        }
    }

@Composable
fun rememberScrollTarget(state: LazyListState): ScrollTarget =
    remember(state) {
        object : ScrollTarget {
            override val total get() = state.layoutInfo.totalItemsCount
            override val first get() = state.firstVisibleItemIndex
            override val visible get() = state.layoutInfo.visibleItemsInfo.size
            override val scrolling get() = state.isScrollInProgress

            override suspend fun jump(index: Int) = state.scrollToItem(index)
        }
    }

/**
 * A thin handle on the right edge. It appears while scrolling; drag it to jump through long
 * lists. [label] names where the handle is (a year, a section) while dragging.
 */
@Composable
fun FastScroller(
    target: ScrollTarget,
    modifier: Modifier = Modifier,
    label: (Int) -> String? = { null },
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var trackHeight by remember { mutableIntStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var shown by remember { mutableStateOf(false) }
    val scrollable = target.total > target.visible * 3
    val scrolling = target.scrolling
    LaunchedEffect(scrolling, dragging) {
        if (scrolling || dragging) shown = true
        else {
            delay(1_400)
            shown = false
        }
    }
    if (!scrollable) return
    val range = (target.total - target.visible).coerceAtLeast(1)
    val fraction = if (dragging) dragFraction else (target.first.toFloat() / range).coerceIn(0f, 1f)
    val thumb = 48.dp
    val thumbPx = with(density) { thumb.toPx() }
    val offset = ((trackHeight - thumbPx) * fraction).toInt().coerceAtLeast(0)
    // The handle: 4dp at rest, 8dp (and the accent) while held.
    val width by animateFloatAsState(if (dragging) 8f else 4f, tween(Motion.StandardMs, easing = Motion.Standard), label = "thumb")
    fun seek(y: Float) {
        dragFraction = ((y - thumbPx / 2) / (trackHeight - thumbPx)).coerceIn(0f, 1f)
        scope.launch { target.jump((dragFraction * range).toInt()) }
    }
    Box(modifier.fillMaxHeight().width(36.dp).onSizeChanged { trackHeight = it.height }) {
        AnimatedVisibility(shown, enter = fadeIn(tween(Motion.StandardMs)), exit = fadeOut(tween(Motion.StandardMs)), modifier = Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize().pointerInput(trackHeight) {
                    detectVerticalDragGestures(
                        onDragStart = {
                            dragging = true
                            seek(it.y)
                        },
                        onDragEnd = { dragging = false },
                        onDragCancel = { dragging = false },
                    ) { change, _ ->
                        change.consume()
                        seek(change.position.y)
                    }
                }.pointerInput(trackHeight) { detectTapGestures { seek(it.y) } }
            ) {
                Box(
                    Modifier.align(Alignment.TopEnd)
                        .offset { IntOffset(0, offset) }
                        .padding(end = Space.xxs)
                        .size(width = width.dp, height = thumb)
                        .clip(Corners.Pill)
                        .background(
                            if (dragging) Selects.accent.fill
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        )
                )
            }
        }
        if (dragging)
            label((fraction * range).toInt())?.let { text ->
                Surface(
                    color = MaterialTheme.colorScheme.inverseSurface,
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                    shape = Corners.Pill,
                    modifier =
                        Modifier.align(Alignment.TopEnd)
                            .offset { IntOffset(-with(density) { Space.xxl.roundToPx() }, offset + with(density) { Space.xs.roundToPx() }) }
                            .wrapContentWidth(unbounded = true, align = Alignment.End),
                ) {
                    Text(text, style = Selects.type.labelLarge, maxLines = 1, modifier = Modifier.padding(horizontal = Space.m, vertical = Space.xs))
                }
            }
    }
}
