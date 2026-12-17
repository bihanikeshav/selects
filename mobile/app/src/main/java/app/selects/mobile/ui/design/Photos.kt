package app.selects.mobile.ui.design

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.runtime.getValue
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import app.selects.mobile.ui.Motion
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import app.selects.mobile.ui.Selects
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.selects.mobile.db.Photo
import app.selects.mobile.ui.Corners
import app.selects.mobile.ui.Space
import app.selects.mobile.ui.Thumb
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridScope

/** Carousel item widths. One per carousel, never wrap-content. */
object CarouselWidth {
    /** Hero carousels (Best). */
    val Large = 164.dp
    /** Secondary carousels (close calls, bursts). */
    val Medium = 140.dp
}

/**
 * A photo in a fixed-aspect slot: never wrap-content, so neighbours always line up. Optional badge
 * slot at the top-start, a selection ring, a dimmed state, and press scale for cards.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhotoTile(
    photo: Photo,
    modifier: Modifier = Modifier,
    aspect: Float = 1f,
    shape: Shape = Corners.Tile,
    size: Int = 384,
    sharp: Boolean = false,
    selected: Boolean = false,
    dimmed: Boolean = false,
    /** Marked to go to the trash: springs to dimmed and desaturated, and back when unmarked. */
    going: Boolean = false,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    /** Cards press in (0.97); dense grid tiles do not. */
    pressable: Boolean = shape != Corners.Tile,
    photoModifier: Modifier = Modifier,
    badge: (@Composable BoxScope.() -> Unit)? = null,
    overlay: (@Composable BoxScope.() -> Unit)? = null,
) {
    val source = remember { MutableInteractionSource() }
    val scale = if (pressable) pressScale(source) else 1f
    // The ring sits on the photo, in the solid accent.
    val ring = Selects.accent.fill
    val gone by animateFloatAsState(if (going) 1f else 0f, motion(spring(dampingRatio = Motion.SwapDamping, stiffness = Spring.StiffnessMediumLow)), label = "going")
    Box(
        modifier
            .aspectRatio(aspect)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .then(
                if (onClick != null || onLongClick != null)
                    Modifier.combinedClickable(interactionSource = source, indication = ripple(), onClick = { onClick?.invoke() }, onLongClick = onLongClick)
                else Modifier
            )
    ) {
        Thumb(
            photo,
            photoModifier
                .fillMaxSize()
                .then(if (dimmed) Modifier.alpha(0.55f) else Modifier)
                .graphicsLayer { alpha = 1f - (1f - Motion.GoingAlpha) * gone }
                .saturation { 1f - (1f - Motion.GoingSaturation) * gone },
            size = size,
            sharp = sharp,
        )
        overlay?.invoke(this)
        if (badge != null) Box(Modifier.align(Alignment.TopStart).padding(Space.xs)) { badge() }
        if (selected) {
            Box(Modifier.fillMaxSize().border(3.dp, ring, shape))
            SelectionMark(Modifier.align(Alignment.TopEnd).padding(Space.xs))
        }
    }
}

/**
 * Draws the content through a saturation [ColorMatrix] (1 = as is, 0 = grey). Read in the draw
 * phase, so an animated value never recomposes.
 */
fun Modifier.saturation(amount: () -> Float): Modifier =
    drawWithContent {
        val sat = amount()
        if (sat >= 0.999f) {
            drawContent()
            return@drawWithContent
        }
        val paint = Paint().apply { colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(sat) }) }
        drawIntoCanvas { canvas ->
            canvas.saveLayer(Rect(Offset.Zero, size), paint)
            drawContent()
            canvas.restore()
        }
    }

/**
 * A per-photo action on a tile (e.g. "Add to Best"): a 32dp frosted circle with a 48dp touch
 * target, placed top-end on the tile. Content cannot blur itself, so it uses the solid glass tint.
 * For an on/off choice use [TileCheck] instead.
 */
@Composable
fun BoxScope.TileAction(icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val glass = Selects.glass
    val source = remember { MutableInteractionSource() }
    val scale = pressScale(source)
    val tick = rememberTick()
    Box(
        modifier
            .align(Alignment.TopEnd)
            .size(48.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClickLabel = contentDescription) {
                tick(true)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(32.dp).clip(Corners.Pill).background(glass.fallback).border(1.dp, glass.hairline, Corners.Pill),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = contentDescription, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(20.dp))
        }
    }
}

/** The 24dp accent tick on a selected item (a photo in selection mode, a picked face). Not tappable. */
@Composable
fun SelectionMark(modifier: Modifier = Modifier) {
    Box(modifier.size(24.dp).accentFill(Corners.Pill), contentAlignment = Alignment.Center) {
        Icon(Icons.Outlined.Check, contentDescription = "Selected", tint = Selects.accent.onFill, modifier = Modifier.size(16.dp))
    }
}

/** What a [TileCheck] means when it is on. */
enum class CheckTone {
    /** Chosen / kept / included: an accent disc with a tick. */
    Choose,
    /** Going to the trash: a red disc with an ink X. The one "going" signal on a tile (no extra badge). */
    Going,
}

/**
 * The per-photo on/off on a tile (rule 4): a 32dp circle at the tile's top end, 48dp to touch. Off:
 * an empty white ring on the photo scrim, readable on any photo. On: filled per [tone]. Announced
 * as a checkbox; [label] says what tapping does.
 */
@Composable
fun BoxScope.TileCheck(checked: Boolean, label: String, onToggle: () -> Unit, modifier: Modifier = Modifier, tone: CheckTone = CheckTone.Choose) {
    val colors = Selects.colors
    val going = tone == CheckTone.Going
    val content = if (going) colors.onGoing else Selects.accent.onFill
    val source = remember { MutableInteractionSource() }
    val scale = pressScale(source)
    val tick = rememberTick()
    Box(
        modifier
            .align(Alignment.TopEnd)
            .size(48.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .toggleable(checked, interactionSource = source, indication = null, role = Role.Checkbox, onValueChange = {
                tick(it)
                onToggle()
            })
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(32.dp)
                .then(
                    when {
                        // Chosen: the accent disc; Going: a flat red one.
                        checked && !going -> Modifier.accentFill(Corners.Pill)
                        checked -> Modifier.clip(Corners.Pill).background(colors.going)
                        else -> Modifier.clip(Corners.Pill).background(colors.photoScrim).border(1.5.dp, colors.onPhoto.copy(alpha = 0.9f), Corners.Pill)
                    }
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) Icon(if (going) Icons.Outlined.Close else Icons.Outlined.Check, contentDescription = null, tint = content, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * A caption under a photo tile: labelMedium, onSurfaceVariant, 8dp below the tile, and always two
 * lines tall, so a one-line caption never makes its tile shorter than its neighbour. Write our own
 * copy to fit two lines at a third of the screen; ellipsis is only for user content (names).
 */
@Composable
fun TileCaption(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = Selects.type.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        minLines = 2,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(top = Space.xs),
    )
}

/**
 * Photos in rows of [columns] inside a LazyColumn, inset to the gutter. Captioned tiles (a
 * [TileCaption] under each) get 8dp gaps and 16dp between rows; plain ones sit in the dense 2dp grid.
 */
fun <T> LazyListScope.tileRows(
    items: List<T>,
    key: (T) -> Any,
    captioned: Boolean,
    columns: Int = 3,
    tile: @Composable (T) -> Unit,
) {
    val gap = if (captioned) Space.xs else Space.Grid
    items.chunked(columns).forEach { row ->
        item(key = "row:$columns:${key(row.first())}") {
            Row(
                Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, bottom = if (captioned) Space.m else Space.Grid),
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                row.forEach { Column(Modifier.weight(1f)) { tile(it) } }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/**
 * A horizontal carousel: fixed item width, 12dp gaps, inset to the gutter, snapping to the start of
 * an item.
 */
@Composable
fun <T> Carousel(
    items: List<T>,
    key: (T) -> Any,
    itemWidth: Dp,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    content: @Composable (item: T, index: Int) -> Unit,
) {
    LazyRow(
        state = state,
        contentPadding = PaddingValues(horizontal = Space.Gutter),
        horizontalArrangement = Arrangement.spacedBy(Space.Carousel),
        flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Start),
        modifier = modifier.fillMaxWidth(),
    ) {
        items(items.size, key = { key(items[it]) }) { i -> Box(Modifier.width(itemWidth)) { content(items[i], i) } }
    }
}

/**
 * A photo-led card in a two-column grid: a square cover ([cover], e.g. a 2x2 mosaic, 16dp corners),
 * then a one-line title and one line of detail (a size, a count). The whole card is the tap and
 * presses in like every card.
 */
@Composable
fun CoverCard(title: String, detail: String, onClick: () -> Unit, modifier: Modifier = Modifier, cover: @Composable (Modifier) -> Unit) {
    val source = remember { MutableInteractionSource() }
    val scale = pressScale(source)
    Column(
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
    ) {
        cover(Modifier.fillMaxWidth().aspectRatio(1f).clip(Corners.Card))
        Text(title, style = Selects.type.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = Space.xs))
        Text(detail, style = Selects.type.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
    }
}

/** Items two to a row inside a LazyColumn, on the gutter, 12dp apart and 24dp between rows. */
fun <T> LazyListScope.cardRows(items: List<T>, key: (T) -> Any, card: @Composable (T) -> Unit) {
    items.chunked(2).forEach { row ->
        item(key = "cards:${key(row.first())}") {
            Row(Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, bottom = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                row.forEach { Box(Modifier.weight(1f)) { card(it) } }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** A grid item across the whole row: titles, headers and empty states. */
fun LazyGridScope.fullItem(key: Any, content: @Composable LazyGridItemScope.() -> Unit) = item(key = key, span = { GridItemSpan(maxLineSpan) }, content = content)
