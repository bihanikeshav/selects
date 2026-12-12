package app.selects.mobile.ui.design

import android.provider.Settings
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import app.selects.mobile.ui.Motion
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import app.selects.mobile.ui.Selects
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.rememberHazeState

/**
 * The content that floating glass blurs. Provided by [GlassScaffold] (top bar, action bar) and
 * [GlassTabHost] (tab bar); each glass surface reads the nearest one.
 */
val LocalGlassHaze = compositionLocalOf<HazeState?> { null }

/** A haze state that only blurs when blur is available (API 31+, transparency not reduced). */
@Composable
fun rememberGlassState(): HazeState = rememberHazeState(blurEnabled = Selects.blurAvailable)

/**
 * Glass for the floating chrome layer only (tab bar, top bar after scroll, action bar, sheets,
 * viewer chrome). Never on content. Blur + tint + 1px hairline (with a top highlight) + soft shadow;
 * below API 31 or with Reduce transparency it is a solid surfaceContainer at 96%.
 *
 * [alpha] fades the whole material in and out (e.g. a top bar that turns glass once content
 * scrolls under it); at 0 nothing is drawn.
 */
@Composable
fun Modifier.glass(shape: Shape, alpha: Float = 1f, shadow: Boolean = true, bottomEdgeOnly: Boolean = false): Modifier {
    val style = Selects.glass
    val haze = LocalGlassHaze.current
    val blur = haze != null && Selects.blurAvailable
    val hazeStyle =
        remember(style) {
            HazeStyle(
                tints = listOf(HazeTint(style.tint)),
                blurRadius = style.blur,
                noiseFactor = style.noise,
                fallbackTint = HazeTint(style.fallback),
            )
        }
    if (alpha <= 0f) return this
    val edge =
        remember(style, alpha) {
            Brush.verticalGradient(
                0f to style.highlight.copy(alpha = style.highlight.alpha * alpha),
                0.4f to style.hairline.copy(alpha = style.hairline.alpha * alpha),
                1f to style.hairline.copy(alpha = style.hairline.alpha * alpha),
            )
        }
    return this
        .then(
            if (shadow)
                Modifier.dropShadow(
                    shape,
                    Shadow(radius = style.shadowBlur, color = style.shadow, offset = DpOffset(0.dp, style.shadowOffsetY), alpha = alpha),
                )
            else Modifier
        )
        .clip(shape)
        .then(
            if (blur) Modifier.hazeEffect(haze, hazeStyle) { this.alpha = alpha }
            else Modifier.background(style.fallback.copy(alpha = style.fallback.alpha * alpha))
        )
        .then(
            if (bottomEdgeOnly)
                Modifier.drawWithContent {
                    drawContent()
                    val y = size.height - 0.5.dp.toPx()
                    drawLine(style.hairline.copy(alpha = style.hairline.alpha * alpha), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                }
            else Modifier.border(1.dp, edge, shape)
        )
}

/**
 * The one gate for motion: [spec] as given, or a snap when the phone's "Remove animations" is on.
 * Every animation in the app goes through this (or [rememberReducedMotion]).
 */
@Composable
fun <T> motion(spec: FiniteAnimationSpec<T>): FiniteAnimationSpec<T> = if (rememberReducedMotion()) snap() else spec

/** Floating bars swapping in and out: a spring at damping 0.8 (barely any overshoot). */
@Composable
fun <T> swapSpring(): FiniteAnimationSpec<T> = motion(spring(dampingRatio = Motion.SwapDamping, stiffness = Motion.SwapStiffness))

/** A light haptic tick for a decision (keep, mark going, add to Best). */
@Composable
fun rememberTick(): (on: Boolean) -> Unit {
    val haptics = LocalHapticFeedback.current
    return remember(haptics) { { on -> haptics.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff) } }
}

/** True when the phone's "Remove animations" is on: motion snaps instead of animating. */
@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }
}
