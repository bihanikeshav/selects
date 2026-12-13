package app.selects.mobile.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.selects.mobile.Album
import app.selects.mobile.Photo
import app.selects.mobile.TripCull
import app.selects.mobile.Verdict
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassActionBar
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.LargeTitle
import app.selects.mobile.ui.design.PhotoTile
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.TileCaption
import app.selects.mobile.ui.design.TileCheck
import app.selects.mobile.ui.design.TopBarHeight
import app.selects.mobile.ui.design.bleed
import app.selects.mobile.ui.design.largeTitleHeight
import app.selects.mobile.ui.design.rememberTick
import app.selects.mobile.ui.design.scrolledPast
import app.selects.mobile.ui.design.scrolledUnder

/** The reason block under the photo: two lines and a 48dp thumb, always the same height. */
private val ReasonBlock = 72.dp

/**
 * "To review", one photo at a time: the photo, why it is here, and three answers on the glass
 * bar. The list is fixed when the screen opens, so decisions do not reshuffle what comes next.
 */
@Composable
fun ReviewScreen(
    album: Album,
    cull: TripCull?,
    contentPadding: PaddingValues,
    back: () -> Unit,
    decide: (Photo, String) -> Unit,
) {
    val queue = remember(album.key) { cull?.review.orEmpty() }
    val byId = remember(album.key) { album.photos.associateBy { it.id } }
    var index by rememberSaveable(album.key) { mutableIntStateOf(0) }
    val topInset = contentPadding.calculateTopPadding()
    if (queue.isEmpty() || index >= queue.size) {
        GlassScaffold(
            contentPadding,
            topBar = { GlassTopBar(album.title, topInset = topInset, scrolledUnder = false, showTitle = true, navigation = back) },
        ) { inner ->
            EmptyState(
                Icons.Outlined.DoneAll,
                if (queue.isEmpty()) "Nothing to review" else "All done",
                if (queue.isEmpty()) "No photos are waiting for a decision." else "You went through %,d photos.".format(queue.size),
                Modifier.fillMaxSize().padding(inner),
                action = "Back to the trip",
                onAction = back,
            )
        }
        return
    }
    val item = queue[index]
    val tick = rememberTick()
    GlassScaffold(
        contentPadding,
        topBar = { GlassTopBar(album.title, topInset = topInset, scrolledUnder = false, showTitle = true, navigation = back) },
        actionBar = {
            GlassActionBar {
                SelectsButton(
                    "Reject",
                    {
                        decide(item.photo, "reject")
                        index++
                    },
                    Modifier.weight(1f),
                    kind = ButtonKind.Secondary,
                    size = ButtonSize.L,
                )
                SelectsButton("Later", { index++ }, kind = ButtonKind.Tertiary, size = ButtonSize.L)
                SelectsButton(
                    "Keep",
                    {
                        tick(true)
                        decide(item.photo, "keep")
                        index++
                    },
                    Modifier.weight(1f),
                    size = ButtonSize.L,
                )
            }
        },
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner)) {
            // Where we are: a count with a reserved width and a hairline of progress.
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "%,d of %,d".format(index + 1, queue.size),
                    style = Selects.type.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
                LinearProgressIndicator(
                    progress = { index.toFloat() / queue.size },
                    modifier = Modifier.weight(1f).padding(start = Space.s).height(2.dp),
                    drawStopIndicator = {},
                )
            }
            AnimatedContent(
                item,
                transitionSpec = { fadeIn(tween(Motion.StandardMs, easing = Motion.Standard)) togetherWith fadeOut(tween(Motion.StandardMs, easing = Motion.Standard)) },
                label = "review",
                modifier = Modifier.weight(1f).padding(top = Space.s),
            ) { v ->
                Column(Modifier.fillMaxSize()) {
                    FullPhoto(v.photo, Modifier.weight(1f).fillMaxWidth().padding(horizontal = Space.Gutter).clip(Corners.Card).background(MaterialTheme.colorScheme.surfaceContainerLow))
                    Reason(v, v.betterTake?.let(byId::get))
                }
            }
        }
    }
}

@Composable
private fun Reason(v: Verdict, better: Photo?) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().height(ReasonBlock).padding(horizontal = Space.Gutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(v.reason, style = Selects.type.titleMedium, color = scheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (better != null) {
            Column(Modifier.padding(start = Space.s), horizontalAlignment = Alignment.End) {
                Thumb(better, Modifier.size(48.dp).clip(Corners.Thumb), size = 192)
                Text("Better take", style = Selects.type.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1, softWrap = false)
            }
        }
    }
}

/**
 * Rejected photos, looked at before anything is deleted. Each starts marked for trash; tap the
 * corner to rescue it, tap the photo to see it large. Rescued photos are kept.
 */
@Composable
fun RejectedScreen(
    album: Album,
    cull: TripCull?,
    contentPadding: PaddingValues,
    back: () -> Unit,
    open: (List<Photo>, Int) -> Unit,
    keep: (Photo) -> Unit,
    trash: (List<Photo>) -> Unit,
) {
    val rejected = remember(album.key, cull) { cull?.rejected.orEmpty() }
    var rescued by remember(album.key) { mutableStateOf(setOf<Long>()) }
    val doomed = rejected.filter { it.photo.id !in rescued }
    val grid = rememberLazyGridState()
    val topInset = contentPadding.calculateTopPadding()
    GlassScaffold(
        contentPadding,
        topBar = {
            GlassTopBar(
                "Weak ones",
                topInset = topInset,
                scrolledUnder = grid.scrolledUnder(),
                showTitle = grid.scrolledPast(0, contentPadding.calculateTopPadding() + TopBarHeight, largeTitleHeight()),
                navigation = back,
            )
        },
        actionBar = {
            GlassActionBar {
                SelectsButton(
                    "Keep all",
                    {
                        rejected.forEach { keep(it.photo) }
                        back()
                    },
                    Modifier.weight(1f),
                    kind = ButtonKind.Secondary,
                    size = ButtonSize.L,
                )
                SelectsButton(
                    "Trash %,d".format(doomed.size),
                    {
                        rejected.filter { it.photo.id in rescued }.forEach { keep(it.photo) }
                        trash(doomed.map { it.photo })
                    },
                    Modifier.weight(1f),
                    size = ButtonSize.L,
                    enabled = doomed.isNotEmpty(),
                )
            }
        },
    ) { inner ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            state = grid,
            contentPadding = PaddingValues(start = Space.Gutter, end = Space.Gutter, top = inner.calculateTopPadding(), bottom = inner.calculateBottomPadding()),
            horizontalArrangement = Arrangement.spacedBy(Space.Related),
            verticalArrangement = Arrangement.spacedBy(Space.s),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "head") {
                Column(Modifier.padding(bottom = Space.xs)) {
                    LargeTitle("Weak ones", Modifier.bleed())
                    Text(
                        "Marked for trash. Tap the circle to keep one.",
                        style = Selects.type.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = Space.xxs),
                    )
                }
            }
            itemsIndexed(rejected, key = { _, v -> v.photo.id }) { i, v ->
                val saved = v.photo.id in rescued
                Column {
                    PhotoTile(
                        v.photo,
                        Modifier.fillMaxWidth(),
                        aspect = 1f,
                        shape = Corners.Card,
                        dimmed = !saved,
                        onClick = { open(rejected.map { it.photo }, i) },
                        overlay = {
                            TileCheck(
                                saved,
                                if (saved) "Keeping, tap to trash" else "Keep this photo",
                                { rescued = if (saved) rescued - v.photo.id else rescued + v.photo.id },
                            )
                        },
                    )
                    TileCaption(v.reason)
                }
            }
        }
    }
}
