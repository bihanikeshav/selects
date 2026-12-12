package app.selects.mobile.ui.design

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.selects.mobile.ui.Corners
import app.selects.mobile.ui.Motion
import app.selects.mobile.ui.Selects
import app.selects.mobile.ui.Space
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.launch

/**
 * A destination in the tab bar: [icon] is the outlined symbol shown while unselected,
 * [selectedIcon] the filled one shown only on the active tab.
 */
class TabItem(val label: String, val icon: ImageVector, val selectedIcon: ImageVector = icon)

/**
 * Screens that own a floating action bar ask the shell to hide the tab bar: one floating glass
 * element at the bottom, ever (review rule 1). [GlassScaffold] does this for any screen with an
 * action bar.
 */
@Stable
class TabBarHider {
    internal var requests by mutableIntStateOf(0)

    val hidden: Boolean
        get() = requests > 0
}

val LocalTabBarHider = staticCompositionLocalOf<TabBarHider?> { null }

/** The floating tab bar's height and its gap above the navigation bar. */
val TabBarHeight = 64.dp
val TabBarMargin = Space.xs

/**
 * The floating glass pill tab bar. The selected pill slides between tabs on a spring and stretches
 * a little on the way (its leading edge runs ahead of its trailing edge): the one liquid moment in
 * the app. Snaps when animations are off.
 */
@Composable
fun GlassTabBar(items: List<TabItem>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val reduced = rememberReducedMotion()
    // Both edges of the pill, in tab units: start = left edge, end = right edge.
    val start = remember { Animatable(selected.toFloat()) }
    val end = remember { Animatable(selected + 1f) }
    LaunchedEffect(selected) {
        if (reduced) {
            start.snapTo(selected.toFloat())
            end.snapTo(selected + 1f)
            return@LaunchedEffect
        }
        val right = selected > start.value
        val lead = spring<Float>(dampingRatio = 0.75f, stiffness = 400f)
        val trail = spring<Float>(dampingRatio = 0.75f, stiffness = 260f)
        launch { start.animateTo(selected.toFloat(), if (right) trail else lead) }
        launch { end.animateTo(selected + 1f, if (right) lead else trail) }
    }
    // The selected pill: the accent at low alpha. The selected icon and label are the solid accent.
    BoxWithConstraints(
        modifier.padding(horizontal = Space.Gutter).fillMaxWidth().height(TabBarHeight).glass(Corners.Pill).padding(Space.xxs).selectableGroup()
    ) {
        val each = maxWidth / items.size
        Box(
            Modifier.offset(x = each * start.value)
                .width(each * (end.value - start.value))
                .fillMaxHeight()
                .accentTint(Corners.Pill)
        )
        Row(Modifier.fillMaxSize()) {
            items.forEachIndexed { i, item ->
                val on = i == selected
                val tint by animateColorAsState(if (on) Selects.accent.text else scheme.onSurfaceVariant, motion(tween(Motion.StandardMs, easing = Motion.Standard)), label = "tab")
                Column(
                    Modifier.weight(1f)
                        .fillMaxHeight()
                        .clip(Corners.Pill)
                        .selectable(on, role = Role.Tab, onClick = { onSelect(i) }),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(if (on) item.selectedIcon else item.icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                    Text(item.label, style = Selects.type.labelMedium, color = tint, maxLines = 1, softWrap = false, modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
    }
}

/**
 * The app shell's frame: edge-to-edge content (the blur source) with the tab bar floating over it.
 * [content] receives the padding that clears the status bar at the top and, at the bottom, the
 * navigation bar plus the tab bar while it shows. Pass [systemBars] to override the window insets
 * (screenshot tests).
 */
@Composable
fun GlassTabHost(
    items: List<TabItem>,
    selected: Int,
    onSelect: (Int) -> Unit,
    showTabBar: Boolean,
    modifier: Modifier = Modifier,
    systemBars: PaddingValues? = null,
    overlay: @Composable BoxScope.(bottomChrome: Dp) -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val haze = rememberGlassState()
    val hider = remember { TabBarHider() }
    val visible = showTabBar && !hider.hidden
    val bars = systemBars
    val top = bars?.calculateTopPadding() ?: WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val nav = bars?.calculateBottomPadding() ?: WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottom = nav + if (visible) TabBarHeight + TabBarMargin else 0.dp
    Box(modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().hazeSource(haze).background(MaterialTheme.colorScheme.background)) {
            CompositionLocalProvider(LocalTabBarHider provides hider) { content(PaddingValues(top = top, bottom = bottom)) }
        }
        CompositionLocalProvider(LocalGlassHaze provides haze) {
            AnimatedVisibility(
                visible,
                // Swaps with the action bar on the same spring (damping 0.8), slide + fade.
                enter = fadeIn(swapSpring()) + slideInVertically(swapSpring()) { it },
                exit = fadeOut(swapSpring()) + slideOutVertically(swapSpring()) { it },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = nav + TabBarMargin),
            ) {
                GlassTabBar(items, selected, onSelect)
            }
        }
        overlay(bottom)
    }
}
