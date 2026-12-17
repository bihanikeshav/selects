package app.selects.mobile.ui.design

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.dismiss
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.selects.mobile.ui.Corners
import app.selects.mobile.ui.Motion
import app.selects.mobile.ui.Selects
import app.selects.mobile.ui.Space
import dev.chrisbanes.haze.hazeSource

/** The top bar's own height, under the status bar. */
val TopBarHeight = 56.dp

/** The floating action bar's height (a 52dp button inside 6dp of glass). */
val ActionBarHeight = 64.dp

/** How visible the round glass discs behind top-bar buttons are (over a photo, before scrolling). */
private val LocalBarDiscs = compositionLocalOf { 0f }

/**
 * The hand-over between a screen's [LargeTitle] and its [GlassTopBar]. The title item reports how
 * far it has scrolled from where it rests; the bar draws the one visible title and transforms it
 * (translate + scale) from the large headline into its small centred title. [GlassScaffold] makes
 * one per screen that has a top bar.
 */
@Stable
class TitleCollapse {
    /** A [LargeTitle] is in this screen's content, and the bar draws it. */
    internal var present by mutableStateOf(false)
    internal var text by mutableStateOf("")
    /** Px the title item has scrolled up from its resting place. Huge once it has left the list. */
    internal var scrolled by mutableFloatStateOf(0f)
    /** The title item's resting top and height, px, in the scaffold's coordinates. */
    internal var restTop by mutableFloatStateOf(0f)
    internal var itemHeight by mutableFloatStateOf(0f)
    /** The scaffold's own top in the root, px. */
    internal var originY by mutableFloatStateOf(0f)
}

val LocalTitleCollapse = compositionLocalOf<TitleCollapse?> { null }

/**
 * The top bar: a 56dp row under the status bar, one pattern for every screen.
 *
 * With a [LargeTitle] at the top of the content, the bar owns that title and moves it with the
 * scroll: it rides up with the content, pins at the row's centre line and shrinks from the 28sp
 * headline to the 20sp small title while sliding from the gutter to the centre (a real translate +
 * scale, not a cross-fade). The glass fades in as content passes under the row. Media screens with
 * no large title start collapsed: [title] small and centred, and [scrolledUnder] / [showTitle]
 * drive the glass and the title instead. Over a photo ([overPhoto]) the buttons sit on small glass
 * discs until the bar itself turns glass. Fixed height: nothing below it ever moves.
 */
@Composable
fun GlassTopBar(
    title: String,
    topInset: Dp,
    scrolledUnder: Boolean,
    modifier: Modifier = Modifier,
    showTitle: Boolean = scrolledUnder,
    overPhoto: Boolean = false,
    navigation: (() -> Unit)? = null,
    navigationIcon: ImageVector = Icons.AutoMirrored.Outlined.ArrowBack,
    navigationLabel: String = "Back",
    actions: @Composable RowScope.() -> Unit = {},
) {
    val collapse = LocalTitleCollapse.current?.takeIf { it.present }
    val density = LocalDensity.current
    val animated by animateFloatAsState(if (scrolledUnder) 1f else 0f, motion(tween(Motion.StandardMs, easing = Motion.Standard)), label = "bar")
    val titleAlpha by animateFloatAsState(if (showTitle) 1f else 0f, motion(tween(Motion.StandardMs, easing = Motion.Standard)), label = "title")
    // With a large title, the glass follows the scroll: it fades in over 16dp as the content under
    // the title reaches the bottom of the row.
    val glassAlpha =
        if (collapse == null) animated
        else
            with(density) {
                val start = (collapse.restTop + collapse.itemHeight - (topInset + TopBarHeight).toPx()).coerceAtLeast(0f)
                ((collapse.scrolled - start) / Space.m.toPx()).coerceIn(0f, 1f)
            }
    val discs = if (overPhoto) 1f - glassAlpha else 0f
    var actionsWidth by remember { mutableIntStateOf(0) }
    Box(modifier.fillMaxWidth()) {
        Box(Modifier.matchParentSize().glass(RectangleShape, glassAlpha, shadow = false, bottomEdgeOnly = true))
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = topInset).height(TopBarHeight)) {
            if (collapse == null)
                Text(
                    title,
                    style = Selects.type.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 104.dp).graphicsLayer { alpha = titleAlpha },
                )
            else CollapsingTitle(collapse, topInset, maxWidth, navigation != null, actionsWidth)
            CompositionLocalProvider(LocalBarDiscs provides discs) {
                if (navigation != null)
                    Row(Modifier.align(Alignment.CenterStart).padding(start = Space.xs)) { TopBarAction(navigationIcon, navigationLabel, navigation) }
                Row(Modifier.align(Alignment.CenterEnd).onSizeChanged { actionsWidth = it.width }.padding(end = Space.xs), horizontalArrangement = Arrangement.spacedBy(0.dp), content = actions)
            }
        }
    }
}

/**
 * How far the large title has collapsed, 0 (resting under the row) to 1 (the small centred title),
 * for a title item that has scrolled [scrolled] px. [travel] is the distance its centre line rides
 * up before it pins on the row's centre line; the shrink takes at least 40dp of scroll.
 */
internal fun collapseFraction(scrolled: Float, travel: Float, minTravel: Float): Float =
    (scrolled / maxOf(travel, minTravel)).coerceIn(0f, 1f)

/** A title is set no smaller than this share of its size. */
private const val SMALLEST_TITLE = 0.5f

/** The one visible title of a screen with a [LargeTitle]: drawn by the bar, transformed by scroll. */
@Composable
private fun BoxScope.CollapsingTitle(collapse: TitleCollapse, topInset: Dp, barWidth: Dp, besideButton: Boolean, actionsWidth: Int) {
    val density = LocalDensity.current
    val line = lineHeight(Selects.type.headlineMedium)
    val small = Motion.CollapsedTitleScale
    // Docked, the title must clear two 48dp buttons on each side: cap its width so it fits at 20sp.
    val maxWidth = minOf(barWidth - Space.Gutter * 2, (barWidth - 104.dp * 2) / small)
    var width by remember { mutableIntStateOf(0) }
    // Level with the buttons, a title too long for the room beside them (or in large type) is set smaller. Only one
    // that would be too small to read, such as a very long name, is cut.
    val inRow = with(density) { collapse.restTop + Space.xxs.toPx() + line.toPx() / 2 - (topInset + TopBarHeight / 2).toPx() < 1.dp.toPx() }
    val room = (barWidth - (if (besideButton) 60.dp else Space.Gutter) - maxOf(Space.Gutter, with(density) { actionsWidth.toDp() })).coerceAtLeast(48.dp)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Text(
        collapse.text,
        style = Selects.type.headlineMedium,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier =
            Modifier.align(Alignment.CenterStart)
                .then(if (inRow) Modifier.wrapContentWidth(Alignment.Start, unbounded = true).widthIn(max = room / SMALLEST_TITLE) else Modifier.widthIn(max = maxWidth))
                .onSizeChanged { width = it.width }
                .clearAndSetSemantics {}
                .graphicsLayer {
                    with(density) {
                        // Where the title's centre line rests, relative to the row's centre line.
                        val rest = collapse.restTop + Space.xxs.toPx() + line.toPx() / 2 - (topInset + TopBarHeight / 2).toPx()
                        val f = collapseFraction(collapse.scrolled, rest, 40.dp.toPx())
                        val fit = if (inRow && width > room.toPx()) room.toPx() / width else 1f
                        val scale = fit * (1f + (small - 1f) * f)
                        transformOrigin = TransformOrigin(if (rtl) 1f else 0f, 0.5f)
                        scaleX = scale
                        scaleY = scale
                        // A tab root's title already sits in the bar's row: it only shrinks, in place,
                        // and makes room when a button (Cancel) appears before it.
                        val startX = (if (inRow && besideButton) 60.dp else Space.Gutter).toPx()
                        val centreX = if (inRow) startX else (barWidth.toPx() - width * scale) / 2
                        translationX = (startX + (centreX - startX) * f) * if (rtl) -1 else 1
                        // Rides up with the content, then pins on the row's centre line.
                        translationY = (rest - collapse.scrolled).coerceAtLeast(0f)
                    }
                },
    )
}

/** A top-bar button: 48dp touch, 24dp icon; on a glass disc while the bar floats over a photo. */
@Composable
fun TopBarAction(icon: ImageVector, contentDescription: String, onClick: () -> Unit) {
    val discs = LocalBarDiscs.current
    val source = remember { MutableInteractionSource() }
    val scale = pressScale(source)
    Box(
        Modifier.size(48.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(Corners.Pill)
            .clickable(interactionSource = source, indication = ripple(), role = Role.Button, onClickLabel = contentDescription, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(40.dp).glass(Corners.Pill, discs, shadow = false))
        Icon(icon, contentDescription = contentDescription, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
    }
}

/**
 * The large title at the top of a screen's content. Inside a [GlassScaffold] with a [GlassTopBar]
 * this item only holds the title's place (and its heading semantics): the bar draws the title and
 * collapses it into itself as this item scrolls. Anywhere else it draws itself.
 */
@Composable
fun LargeTitle(text: String, modifier: Modifier = Modifier) {
    val collapse = LocalTitleCollapse.current
    if (collapse != null) {
        SideEffect { collapse.text = text }
        DisposableEffect(collapse) {
            collapse.present = true
            // Scrolled out of the list (or gone): fully collapsed.
            onDispose { collapse.scrolled = 1e6f }
        }
    }
    Text(
        text,
        style = Selects.type.headlineMedium,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { heading() }
                .then(
                    if (collapse == null) Modifier
                    else
                        Modifier.alpha(0f).onGloballyPositioned { c ->
                            val y = c.positionInRoot().y - collapse.originY
                            collapse.itemHeight = c.size.height.toFloat()
                            collapse.scrolled = (collapse.restTop - y).coerceAtLeast(0f)
                        }
                )
                .padding(horizontal = Space.Gutter, vertical = Space.xxs),
    )
}

/** True once anything has scrolled under the top of the list. */
@Composable
fun LazyListState.scrolledUnder(): Boolean {
    val value by remember(this) { derivedStateOf { firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0 } }
    return value
}

/**
 * True once item [index] has scrolled up past [edge] (measured from the top of the list). With
 * [height], only the item's first [height] counts: a head block whose large title sits on top of an
 * intro line hands over to the bar's small title as soon as the title itself has gone.
 */
@Composable
fun LazyListState.scrolledPast(index: Int, edge: Dp, height: Dp? = null): Boolean {
    val density = LocalDensity.current
    val edgePx = with(density) { edge.toPx() }
    val heightPx = height?.let { with(density) { it.toPx() } }
    val value by
        remember(this, index, edgePx, heightPx) {
            derivedStateOf {
                val info = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
                // Item offsets start after the list's top content padding; edge is measured from the list's top.
                if (info == null) firstVisibleItemIndex > index
                else info.offset - layoutInfo.viewportStartOffset + (heightPx ?: info.size.toFloat()) <= edgePx
            }
        }
    return value
}

/** The height a [LargeTitle] takes (its line plus 4dp above and below), at the current font scale. */
@Composable
fun largeTitleHeight(): Dp = lineHeight(Selects.type.headlineMedium) + Space.xxs * 2

/** A grid's [scrolledUnder]: true once anything has scrolled under the top of the grid. */
@Composable
fun LazyGridState.scrolledUnder(): Boolean {
    val value by remember(this) { derivedStateOf { firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0 } }
    return value
}

/** A grid's [scrolledPast]: true once item [index] (or its first [height]) has scrolled up past [edge]. */
@Composable
fun LazyGridState.scrolledPast(index: Int, edge: Dp, height: Dp? = null): Boolean {
    val density = LocalDensity.current
    val edgePx = with(density) { edge.toPx() }
    val heightPx = height?.let { with(density) { it.toPx() } }
    val value by
        remember(this, index, edgePx, heightPx) {
            derivedStateOf {
                val info = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
                if (info == null) firstVisibleItemIndex > index
                else info.offset.y - layoutInfo.viewportStartOffset + (heightPx ?: info.size.height.toFloat()) <= edgePx
            }
        }
    return value
}

/**
 * The floating bar for a screen's primary action (or selection mode): a glass pill on the gutter,
 * above the tab bar. Holds Large buttons; the primary one usually takes the remaining width.
 */
@Composable
fun GlassActionBar(
    modifier: Modifier = Modifier,
    /** A row above the buttons inside the same glass (the viewer's filmstrip): one floating element. */
    top: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    if (top == null)
        Row(
            modifier.padding(horizontal = Space.Gutter).fillMaxWidth().height(ActionBarHeight).glass(Corners.Pill).padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(Space.xs),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    else
        Column(modifier.padding(horizontal = Space.Gutter).fillMaxWidth().glass(Corners.Tray).padding(6.dp)) {
            top()
            Row(
                Modifier.fillMaxWidth().height(ActionBarHeight - 12.dp),
                horizontalArrangement = Arrangement.spacedBy(Space.xs),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
}

/**
 * A [GlassActionBar] that says what its one action will do: a summary (title in tabular
 * titleMedium, one line of detail) and one Large button. Counts never jitter, lines never wrap.
 */
@Composable
fun SummaryActionBar(title: String, detail: String, button: String, enabled: Boolean = true, onClick: () -> Unit) {
    GlassActionBar {
        ActionSummary(title, detail)
        SelectsButton(button, onClick, size = ButtonSize.L, enabled = enabled)
    }
}

/**
 * A [SummaryActionBar] whose title carries a size that counts ([bytes], tabular): when the owner
 * clears and the photos leave, the total runs down to the new value instead of jumping.
 * [title] builds the line from the size as it is shown.
 */
@Composable
fun CountingActionBar(bytes: Long, title: (shownBytes: Long) -> String, detail: String, button: String, enabled: Boolean = true, onClick: () -> Unit) {
    val shown by animateFloatAsState(bytes.toFloat(), motion(tween(700, easing = Motion.Standard)), label = "total")
    GlassActionBar {
        ActionSummary(title(if (shown.toLong() == bytes) bytes else shown.toLong()), detail)
        SelectsButton(button, onClick, size = ButtonSize.L, enabled = enabled)
    }
}

/** The two-line summary that takes the free width of a [GlassActionBar]. */
@Composable
fun RowScope.ActionSummary(title: String, detail: String) {
    Column(Modifier.weight(1f).padding(start = Space.s)) {
        Text(title, style = Selects.type.numeric(Selects.type.titleMedium), color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(detail, style = Selects.type.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * A screen built on the glass system: scrolling content is the blur source; the top bar and the
 * action bar float over it. [contentPadding] comes from the shell (top = status bar, bottom =
 * navigation bar plus the tab bar when it shows). The padding handed to [content] already clears
 * every floating bar, plus 24dp of breathing room at the bottom.
 */
@Composable
fun GlassScaffold(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    topBar: (@Composable () -> Unit)? = null,
    /** Hero screens draw their first item under the status bar and the top bar. */
    contentUnderTopBar: Boolean = false,
    actionBar: (@Composable () -> Unit)? = null,
    /** The [LargeTitle] shares the top bar's row, level with the buttons: tabs, and pages with Back. */
    largeTitle: Boolean = false,
    content: @Composable (PaddingValues) -> Unit,
) {
    val haze = rememberGlassState()
    // One floating glass element at the bottom: a screen with an action bar hides the tab bar.
    if (actionBar != null) {
        val hider = LocalTabBarHider.current
        DisposableEffect(hider) {
            hider?.let { it.requests++ }
            onDispose { hider?.let { it.requests-- } }
        }
    }
    val top = contentPadding.calculateTopPadding()
    val bottom = contentPadding.calculateBottomPadding()
    val inner =
        PaddingValues(
            top =
                when {
                    contentUnderTopBar -> 0.dp
                    largeTitle -> top + (TopBarHeight - largeTitleHeight()) / 2
                    else -> top + if (topBar != null) TopBarHeight else 0.dp
                },
            bottom = bottom + (if (actionBar != null) ActionBarHeight + TabBarMargin else 0.dp) + Space.l,
        )
    val collapse = if (topBar != null) remember { TitleCollapse() } else null
    if (collapse != null) collapse.restTop = with(LocalDensity.current) { inner.calculateTopPadding().toPx() }
    // The action bar springs in and out (and the tab bar the other way); the last bar stays drawn
    // while it leaves.
    val lastBar = remember { BarHolder() }
    if (actionBar != null) lastBar.bar = actionBar
    CompositionLocalProvider(LocalGlassHaze provides haze, LocalTitleCollapse provides collapse) {
        Box(modifier.fillMaxSize().onGloballyPositioned { c -> collapse?.originY = c.positionInRoot().y }) {
            Box(Modifier.fillMaxSize().hazeSource(haze).background(MaterialTheme.colorScheme.background)) { content(inner) }
            if (topBar != null) Box(Modifier.align(Alignment.TopCenter)) { topBar() }
            // Sits exactly where the tab bar would, which it replaces.
            AnimatedVisibility(
                actionBar != null,
                enter = slideInVertically(swapSpring()) { it } + fadeIn(swapSpring()),
                exit = slideOutVertically(swapSpring()) { it } + fadeOut(swapSpring()),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + TabBarMargin),
            ) {
                lastBar.bar?.invoke()
            }
        }
    }
}

/** The last action bar a [GlassScaffold] showed, so it can animate out after the screen drops it. */
private class BarHolder {
    var bar: (@Composable () -> Unit)? = null
}

/** The sheet's edge, for tests. */
internal const val SHEET_TAG = "sheet"

/**
 * A bottom sheet (Material's sheet: drag, Back and scrim stay native). The sheet lives in its own
 * window where nothing can be blurred, so it is a fully opaque surfaceContainer with the glass
 * hairline edge: nothing behind it shows through.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassSheet(
    onDismiss: () -> Unit,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val glass = Selects.glass
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        shape = Corners.Sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
        scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f),
        // The edge and the handle are drawn inside: Material slides the sheet down from the top of
        // the screen within its own modifier, so an edge put there stays at the top.
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(Modifier.testTag(SHEET_TAG).fillMaxWidth().border(1.dp, glass.hairline, Corners.Sheet).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)).padding(bottom = Space.m)) {
            Box(
                Modifier.align(Alignment.CenterHorizontally)
                    .semantics { dismiss("Close") { onDismiss(); true } }
                    .padding(top = Space.s, bottom = Space.xs).width(36.dp).height(4.dp).clip(Corners.Pill)
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
            )
            if (title != null)
                Text(
                    title,
                    style = Selects.type.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.xs, bottom = Space.xs),
                )
            content()
        }
    }
}

/** Body copy in a [GlassSheet], on the gutter. */
@Composable
fun SheetText(text: String, modifier: Modifier = Modifier) {
    Text(text, style = Selects.type.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier.fillMaxWidth().padding(horizontal = Space.Gutter))
}

/** A sheet's two answers, equal width at the bottom: a grey way out and the accent confirm. */
@Composable
fun SheetButtons(cancel: String, onCancel: () -> Unit, confirm: String, enabled: Boolean = true, onConfirm: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        SelectsButton(cancel, onCancel, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.L)
        SelectsButton(confirm, onConfirm, Modifier.weight(1f), size = ButtonSize.L, enabled = enabled)
    }
}

/**
 * A pushed page that is one list: Back and the [LargeTitle] share the bar's row, as on the tabs,
 * then [content], which starts with a [PageHead] where the page holds something to count.
 * [actionBar] floats at the bottom in place of the tab bar.
 */
@Composable
fun PushedPage(
    title: String,
    contentPadding: PaddingValues,
    back: () -> Unit,
    modifier: Modifier = Modifier,
    list: LazyListState = rememberLazyListState(),
    actionBar: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    val topInset = contentPadding.calculateTopPadding()
    GlassScaffold(
        contentPadding,
        topBar = {
            GlassTopBar(
                title,
                topInset = topInset,
                scrolledUnder = list.scrolledUnder(),
                showTitle = list.scrolledPast(0, topInset + TopBarHeight),
                navigation = back,
                actions = actions,
            )
        },
        actionBar = actionBar,
        largeTitle = true,
    ) { inner ->
        LazyColumn(state = list, contentPadding = inner, modifier = modifier.fillMaxSize()) {
            item(key = "title") { LargeTitle(title) }
            content()
        }
    }
}

/** A page's padding with the side gutters, for grids that bleed their headers. */
fun PaddingValues.withGutter(): PaddingValues = PaddingValues(start = Space.Gutter, end = Space.Gutter, top = calculateTopPadding(), bottom = calculateBottomPadding())
