package app.selects.mobile.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.ViewCarousel
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.selects.mobile.Album
import app.selects.mobile.Culling
import app.selects.mobile.FriendBundle
import app.selects.mobile.InstaFrames
import app.selects.mobile.PersonCard
import app.selects.mobile.Photo
import app.selects.mobile.PhotoRole
import app.selects.mobile.PhotoSignals
import app.selects.mobile.Selection
import app.selects.mobile.ShareSets
import app.selects.mobile.StrayCard
import app.selects.mobile.TripCull
import app.selects.mobile.ui.design.Badge
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.Carousel
import app.selects.mobile.ui.design.CarouselWidth
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassActionBar
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassSheet
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.LargeTitle
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.PhotoTile
import app.selects.mobile.ui.design.RowChevron
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.SelectsIconButton
import app.selects.mobile.ui.design.TopBarHeight
import app.selects.mobile.ui.design.scrolledPast
import app.selects.mobile.ui.design.scrolledUnder
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.selects.mobile.ui.design.TileCheck

/** Instagram's feed shape. */
private const val Feed = 4f / 5f

/** One slide in the order list: a two-line row (72dp) with a 4:5 thumb 60dp tall. */
private val SlideRow = 72.dp
private val SlideThumbHeight = 60.dp

/**
 * An Instagram carousel from the trip's Best: up to ten in a pleasing order, each cropped 4:5
 * around its faces. Drag the handle to reorder, swap any slide for another Best photo or a close
 * call, then save the frames to Pictures/Selects/<trip>/carousel and open Instagram.
 */
@Composable
fun CarouselScreen(album: Album, cull: TripCull?, contentPadding: PaddingValues, placeOf: (Photo) -> String?, back: () -> Unit, open: (List<Photo>, Int) -> Unit = { _, _ -> }) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val signals = cull?.signals.orEmpty()
    val strength =
        remember(cull) {
            val sorted = cull?.verdicts.orEmpty().map { it.photo }.distinctBy { it.id }.sortedWith(Culling.ORDER)
            val model = Selection.model(sorted, signals)
            sorted.indices.associate { sorted[it].id to model.g[it] }
        }
    val suggested = remember(cull) { ShareSets.carousel(cull?.best.orEmpty(), placeOf, strength = { strength[it.id] ?: 0.0 }) }
    val slides = remember(suggested) { mutableStateListOf<Photo>().apply { addAll(suggested) } }
    val roles = remember(cull) { cull?.verdicts.orEmpty().associate { it.photo.id to it.role } }
    var swapping by remember { mutableStateOf<Int?>(null) }
    var exporting by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val topInset = contentPadding.calculateTopPadding()
    val scheme = MaterialTheme.colorScheme

    fun export() {
        exporting = true
        scope.launch {
            val chosen = slides.toList()
            val uris =
                withContext(Dispatchers.IO) {
                    runCatching { ShareSets.exportCarousel(context, album.title, chosen) { p -> ShareSets.frame(p, signals[p.id]) } }.getOrDefault(emptyList())
                }
            exporting = false
            if (uris.isEmpty()) {
                Toast.makeText(context, "Could not save the carousel. Try again.", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val caption = InstaFrames.caption(album.title, album.group.dateLabel, chosen.mapNotNull(placeOf))
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Caption", caption))
            Toast.makeText(context, "Saved to Pictures/Selects/${ShareSets.folder(album.title)}/carousel. Caption copied.", Toast.LENGTH_LONG).show()
            ShareSets.share(context, uris, "image/jpeg", ShareSets.INSTAGRAM, "Post to", caption)
        }
    }

    GlassScaffold(
        contentPadding,
        topBar = {
            GlassTopBar(
                "Instagram carousel",
                topInset = topInset,
                scrolledUnder = list.scrolledUnder(),
                showTitle = list.scrolledPast(0, topInset + TopBarHeight),
                navigation = back,
            )
        },
        actionBar =
            if (slides.isEmpty()) null
            else {
                {
                    GlassActionBar {
                        SelectsButton(
                            if (exporting) "Saving…" else "Save %,d and post".format(slides.size),
                            ::export,
                            Modifier.weight(1f),
                            size = ButtonSize.L,
                            icon = Icons.Outlined.IosShare,
                            enabled = !exporting,
                        )
                    }
                }
            },
    ) { inner ->
        LazyColumn(state = list, contentPadding = inner, modifier = Modifier.fillMaxSize()) {
            item(key = "title") { LargeTitle("Instagram carousel") }
            item(key = "sub") {
                Text(
                    if (slides.isEmpty()) "Up to 10 from Best, 4:5." else "%,d from Best, 4:5. Opens and ends strong.".format(slides.size),
                    style = Selects.type.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.xxs),
                )
            }
            if (slides.isEmpty())
                item(key = "empty") { EmptyState(Icons.Outlined.ViewCarousel, "Nothing to post yet", "Best is empty for this trip.", action = "Back to the trip", onAction = back) }
            else {
                // How it will look, swiped through.
                item(key = "preview") {
                    Carousel(slides.toList(), key = { it.id }, itemWidth = CarouselWidth.Large, modifier = Modifier.padding(top = Space.l)) { p, i ->
                        Box(Modifier.fillMaxWidth().aspectRatio(Feed).clip(Corners.Card).clickable { open(slides.toList(), i) }) {
                            Cropped45(p, signals[p.id], Modifier.fillMaxSize())
                            Badge("%d".format(i + 1), Modifier.align(Alignment.TopStart).padding(Space.xs))
                        }
                    }
                }
                item(key = "order") {
                    SectionHeader(
                        "Order",
                        count = slides.size,
                        action = if (slides.size < ShareSets.CAROUSEL_MAX) "Add a photo" else null,
                        onAction = { swapping = -1 },
                    )
                }
                item(key = "rows") { ReorderList(slides, signals, roles, placeOf, swap = { swapping = it }) }
            }
        }
    }
    swapping?.let { at ->
        val taken = slides.map { it.id }.toSet()
        val options = (cull?.best.orEmpty() + cull?.closeCalls.orEmpty()).map { it.photo }.filter { it.id !in taken }.distinctBy { it.id }
        SwapSheet(options, close = { swapping = null }) { p ->
            if (at in slides.indices) slides[at] = p else if (slides.size < ShareSets.CAROUSEL_MAX) slides += p
            swapping = null
        }
    }
}

/** The slides, one fixed 72dp row each with a drag handle: drag up or down to move one. */
@Composable
private fun ReorderList(slides: MutableList<Photo>, signals: Map<Long, PhotoSignals>, roles: Map<Long, PhotoRole>, placeOf: (Photo) -> String?, swap: (Int) -> Unit) {
    val rowPx = with(LocalDensity.current) { SlideRow.toPx() }
    var dragging by remember { mutableStateOf<Long?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    val scheme = MaterialTheme.colorScheme
    Column {
        slides.forEachIndexed { i, p ->
            key(p.id) {
                val active = dragging == p.id
                Row(
                    Modifier.fillMaxWidth()
                        .height(SlideRow)
                        .zIndex(if (active) 1f else 0f)
                        .graphicsLayer { translationY = if (active) offset else 0f }
                        .background(if (active) scheme.surfaceContainerHigh else Color.Transparent)
                        .padding(start = Space.Gutter, end = Space.xxs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("%d".format(i + 1), style = Selects.type.labelLarge, color = scheme.onSurfaceVariant, maxLines = 1, modifier = Modifier.width(Space.l))
                    Box(Modifier.height(SlideThumbHeight).aspectRatio(Feed).clip(Corners.Thumb)) { Cropped45(p, signals[p.id], Modifier.fillMaxSize(), size = 256) }
                    Column(Modifier.weight(1f).padding(start = Space.m)) {
                        Text(roleLabel(roles[p.id], i, slides.size), style = Selects.type.titleMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(placeOf(p) ?: "Somewhere", style = Selects.type.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    SelectsIconButton(Icons.Outlined.SwapHoriz, "Swap photo ${i + 1}", { swap(i) }, tint = scheme.onSurfaceVariant)
                    Box(
                        Modifier.size(48.dp).pointerInput(p.id) {
                            detectDragGestures(
                                onDragStart = {
                                    dragging = p.id
                                    offset = 0f
                                },
                                onDragEnd = {
                                    dragging = null
                                    offset = 0f
                                },
                                onDragCancel = {
                                    dragging = null
                                    offset = 0f
                                },
                            ) { change, drag ->
                                change.consume()
                                offset += drag.y
                                val at = slides.indexOfFirst { it.id == p.id }
                                if (offset > rowPx / 2 && at < slides.size - 1) {
                                    slides.add(at + 1, slides.removeAt(at))
                                    offset -= rowPx
                                } else if (offset < -rowPx / 2 && at > 0) {
                                    slides.add(at - 1, slides.removeAt(at))
                                    offset += rowPx
                                }
                            }
                        },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Outlined.DragHandle, contentDescription = "Drag to reorder", tint = scheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
                    }
                }
            }
        }
    }
}

private fun roleLabel(role: PhotoRole?, i: Int, n: Int): String {
    val what =
        when (role) {
            PhotoRole.OWNER -> "You"
            PhotoRole.OWNER_GROUP -> "You and friends"
            PhotoRole.GROUP -> "Group"
            PhotoRole.FRIEND -> "A friend"
            PhotoRole.SCENE -> "View"
            PhotoRole.FOOD -> "Food"
            PhotoRole.DETAIL -> "Detail"
            else -> "Photo"
        }
    return when (i) {
        0 -> "$what · opener"
        n - 1 -> "$what · closer"
        else -> what
    }
}

@Composable
private fun SwapSheet(options: List<Photo>, close: () -> Unit, pick: (Photo) -> Unit) {
    GlassSheet(onDismiss = close, title = "Swap in") {
        Text(
            if (options.isEmpty()) "Everything from Best is already in." else "From Best and the close calls",
            style = Selects.type.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, bottom = Space.s),
        )
        LazyVerticalGrid(
            GridCells.Fixed(3),
            contentPadding = PaddingValues(horizontal = Space.Gutter),
            horizontalArrangement = Arrangement.spacedBy(Space.Grid),
            verticalArrangement = Arrangement.spacedBy(Space.Grid),
            modifier = Modifier.heightIn(max = 520.dp),
        ) {
            items(options.size, key = { options[it].id }) { i -> PhotoTile(options[i], aspect = Feed, onClick = { pick(options[i]) }) }
        }
    }
}

/** A photo cropped 4:5 the way it will be posted (around its faces, else the middle, or whole when it is too wide). */
@Composable
fun Cropped45(photo: Photo, signals: PhotoSignals?, modifier: Modifier = Modifier, size: Int = 512) {
    FramedPhoto(photo, app.selects.mobile.InstaFormat.FEED, { aspect -> ShareSets.frame(photo, signals, aspect) }, modifier, size)
}

// ---- Friend bundles ---------------------------------------------------------------------------

/** One row per friend in the trip, opening a preview to send them their photos. */
@Composable
fun FriendBundlesScreen(
    album: Album,
    bundles: List<FriendBundle>,
    contentPadding: PaddingValues,
    back: () -> Unit,
    /** Faces in the trip that matched nobody. */
    strays: List<StrayCard> = emptyList(),
    people: List<PersonCard> = emptyList(),
    meId: Long? = null,
    /** (stray, person): they are the same. */
    isThem: (Long, Long) -> Unit = { _, _ -> },
    isNobody: (Long) -> Unit = {},
    openBundle: (FriendBundle) -> Unit,
) {
    // Answered ones leave at once; the list itself follows a moment later.
    var answered by remember(album.key) { mutableStateOf(emptySet<Long>()) }
    var asking by remember(album.key) { mutableStateOf<StrayCard?>(null) }
    val open = strays.filter { it.card.person.id !in answered }
    fun nameOf(id: Long) = if (id == meId) "you" else people.firstOrNull { it.person.id == id }?.person?.name
    val list = rememberLazyListState()
    val topInset = contentPadding.calculateTopPadding()
    GlassScaffold(
        contentPadding,
        topBar = {
            GlassTopBar(
                "Send to friends",
                topInset = topInset,
                scrolledUnder = list.scrolledUnder(),
                showTitle = list.scrolledPast(0, topInset + TopBarHeight),
                navigation = back,
            )
        },
    ) { inner ->
        LazyColumn(state = list, contentPadding = inner, modifier = Modifier.fillMaxSize()) {
            item(key = "title") { LargeTitle("Send to friends") }
            item(key = "sub") {
                Text(
                    "Everyone from ${album.title}, sent as originals.",
                    style = Selects.type.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.xxs, bottom = Space.s),
                )
            }
            if (bundles.isEmpty())
                item(key = "empty") { EmptyState(Icons.Outlined.Groups, "No friends found yet", "They appear once the trip's faces are read.") }
            itemsIndexed(bundles, key = { _, b -> b.personId }) { _, b ->
                ListRow(
                    b.name,
                    subtitle = "%,d photo%s together".format(b.photos.size, if (b.photos.size == 1) "" else "s"),
                    leading = { FaceAvatar(b.card?.cover ?: b.photos.first(), b.card?.face, 48.dp) },
                    onClick = { openBundle(b) },
                )
            }
            if (open.isNotEmpty()) {
                item(key = "strays") { SectionHeader("Who is this?", count = open.size, top = Space.l) }
                items(open.size, key = { "s" + open[it].card.person.id }) { i ->
                    val s = open[i]
                    val guess = s.likely.firstOrNull()?.takeIf { it.second >= GUESS }?.let { nameOf(it.first) }
                    ListRow(
                        if (guess == null) "Someone" else "Maybe $guess",
                        Modifier.animateItem(),
                        subtitle = "In %,d photo%s".format(s.photos.size, if (s.photos.size == 1) "" else "s"),
                        leading = { FaceAvatar(s.card.cover, s.card.face, 48.dp) },
                        onClick = { asking = s },
                    )
                }
            }
        }
    }
    asking?.let { s ->
        fun answer(then: () -> Unit) {
            answered = answered + s.card.person.id
            asking = null
            then()
        }
        GlassSheet(onDismiss = { asking = null }, title = "Who is this?") {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                FaceAvatar(s.card.cover, s.card.face, 72.dp)
                Spacer(Modifier.weight(1f))
                SelectsButton("Nobody I know", { answer { isNobody(s.card.person.id) } }, kind = ButtonKind.Secondary, size = ButtonSize.M)
            }
            val order = s.likely.withIndex().associate { it.value.first to it.index }
            val choices = people.sortedBy { order[it.person.id] ?: Int.MAX_VALUE }
            LazyVerticalGrid(
                GridCells.Fixed(4),
                contentPadding = PaddingValues(horizontal = Space.Gutter, vertical = Space.s),
                verticalArrangement = Arrangement.spacedBy(Space.m),
                horizontalArrangement = Arrangement.spacedBy(Space.xs),
                modifier = Modifier.heightIn(max = 420.dp),
            ) {
                items(choices.size, key = { choices[it].person.id }) { i ->
                    val p = choices[i]
                    Column(
                        Modifier.clip(Corners.Thumb).clickable(role = Role.Button) { answer { isThem(s.card.person.id, p.person.id) } },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        FaceAvatar(p.cover, p.face, 56.dp)
                        Text(
                            if (p.person.id == meId) "You" else p.person.name,
                            style = Selects.type.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = Space.xxs),
                        )
                    }
                }
            }
        }
    }
}

/** A stray this alike to someone gets their name as a guess: well under what joins them without asking. */
private const val GUESS = 0.35f

/** A friend's photos from the trip, all chosen to start; tap the circle to leave one out, then send. */
@Composable
fun FriendBundleScreen(bundle: FriendBundle, contentPadding: PaddingValues, back: () -> Unit, open: (List<Photo>, Int) -> Unit = { _, _ -> }) {
    val context = LocalContext.current
    val left = remember(bundle.personId) { mutableStateListOf<Long>() }
    val chosen = bundle.photos.filter { it.id !in left }
    val grid = rememberLazyGridState()
    val scheme = MaterialTheme.colorScheme
    GlassScaffold(
        contentPadding,
        topBar = {
            GlassTopBar(
                bundle.name,
                topInset = contentPadding.calculateTopPadding(),
                scrolledUnder = grid.scrolledUnder(),
                showTitle = grid.scrolledPast(0, contentPadding.calculateTopPadding() + TopBarHeight),
                navigation = back,
            )
        },
        actionBar = {
            GlassActionBar {
                SelectsIconButton(
                    Icons.Outlined.IosShare,
                    "Share",
                    { if (chosen.isNotEmpty()) ShareSets.shareOriginals(context, chosen, null, "Send to ${bundle.name}") },
                    filled = true,
                    size = ButtonSize.L.height,
                )
                SelectsButton(
                    "WhatsApp %,d".format(chosen.size),
                    { ShareSets.shareOriginals(context, chosen, ShareSets.WHATSAPP, "Send to ${bundle.name}") },
                    Modifier.weight(1f),
                    size = ButtonSize.L,
                    enabled = chosen.isNotEmpty(),
                )
            }
        },
    ) { inner ->
        LazyVerticalGrid(
            GridCells.Fixed(3),
            state = grid,
            contentPadding = PaddingValues(start = Space.Gutter, end = Space.Gutter, top = inner.calculateTopPadding(), bottom = inner.calculateBottomPadding()),
            horizontalArrangement = Arrangement.spacedBy(Space.Grid),
            verticalArrangement = Arrangement.spacedBy(Space.Grid),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "head") {
                Row(Modifier.padding(top = Space.xxs, bottom = Space.m), verticalAlignment = Alignment.CenterVertically) {
                    FaceAvatar(bundle.card?.cover ?: bundle.photos.first(), bundle.card?.face, 48.dp)
                    Column(Modifier.weight(1f).padding(start = Space.m)) {
                        Text("Photos with ${bundle.name}", style = Selects.type.titleLarge, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "%,d of %,d chosen · originals".format(chosen.size, bundle.photos.size),
                            style = Selects.type.numeric(Selects.type.bodyMedium),
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
            items(bundle.photos.size, key = { bundle.photos[it].id }) { i ->
                val p = bundle.photos[i]
                val on = p.id !in left
                PhotoTile(
                    p,
                    dimmed = !on,
                    onClick = { open(bundle.photos, i) },
                    overlay = { TileCheck(on, if (on) "Leave out" else "Put back", { if (on) left += p.id else left -= p.id }) },
                )
            }
        }
    }
}
