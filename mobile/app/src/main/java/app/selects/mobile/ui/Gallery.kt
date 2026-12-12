package app.selects.mobile.ui

import androidx.compose.runtime.Stable
import androidx.compose.animation.core.tween
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.composed
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput

/** Set by the navigation host so a photo can fly between its thumbnail and the viewer. */
@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedScope = compositionLocalOf<SharedTransitionScope?> { null }
val LocalScreenScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

/** The same photo in a grid and in the viewer animates between the two. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedPhoto(id: Long): Modifier {
    val shared = LocalSharedScope.current ?: return this
    val screen = LocalScreenScope.current ?: return this
    return with(shared) { this@sharedPhoto.sharedElement(rememberSharedContentState("photo-$id"), screen) }
}

/** Live size of a grid's photos while it is pinched: 1 at rest. Only the photos read it. */
@Stable
class PinchFeedback {
    internal val scale = Animatable(1f)
}

@Composable
fun rememberPinchFeedback(): PinchFeedback = remember { PinchFeedback() }

/** A grid photo that grows and shrinks under the fingers while its grid is pinched. */
fun Modifier.pinchTile(feedback: PinchFeedback): Modifier =
    graphicsLayer {
        val s = feedback.scale.value
        scaleX = s
        scaleY = s
    }

/**
 * Two-finger pinch on a grid: spread for bigger photos (fewer per row), pinch for more. The photos
 * (only the photos, via [pinchTile]) follow the fingers, the grid swaps to the next column count
 * when they get there, and they ease back to rest on release. One finger still scrolls; only
 * multi-touch is consumed.
 */
fun Modifier.pinchColumns(columns: Int, feedback: PinchFeedback, min: Int = 2, max: Int = 7, set: (Int) -> Unit): Modifier =
    composed {
        val latest by rememberUpdatedState(columns)
        val setLatest by rememberUpdatedState(set)
        val scope = rememberCoroutineScope()
        pointerInput(feedback) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var current = latest
                // Photo size on screen relative to the current layout.
                var live = feedback.scale.value
                var pinching = false
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.changes.none { it.pressed }) break
                    if (event.changes.count { it.pressed } >= 2) {
                        pinching = true
                        live *= event.calculateZoom()
                        // Swap halfway (in scale) to the next layout, whose photos are that much
                        // bigger or smaller, so they carry on from the size they are.
                        if (current > min && live > swapAt(current, current - 1)) {
                            live /= current.toFloat() / (current - 1)
                            current--
                            setLatest(current)
                        } else if (current < max && live < swapAt(current, current + 1)) {
                            live /= current.toFloat() / (current + 1)
                            current++
                            setLatest(current)
                        }
                        val shown = live.coerceIn(0.8f, 1.25f)
                        scope.launch { feedback.scale.snapTo(shown) }
                        event.changes.forEach { it.consume() }
                    }
                }
                // Settle with the system's standard curve.
                if (pinching) scope.launch { feedback.scale.animateTo(1f, tween(Motion.StandardMs, easing = Motion.Standard)) }
            }
        }
    }

/** The on-screen scale at which [from] columns gives way to [to]: halfway, with a little give. */
internal fun swapAt(from: Int, to: Int): Float {
    val ratio = from.toFloat() / to
    val half = kotlin.math.sqrt(ratio)
    return if (ratio > 1f) half * 1.04f else half / 1.04f
}
