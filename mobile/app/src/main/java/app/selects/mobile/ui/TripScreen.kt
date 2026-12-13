package app.selects.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import app.selects.mobile.ui.design.rememberReducedMotion
import android.text.format.Formatter
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material.icons.outlined.ThumbsUpDown
import androidx.compose.material.icons.outlined.ViewCarousel
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.selects.mobile.Album
import app.selects.mobile.Photo
import app.selects.mobile.PhotoRole
import app.selects.mobile.TripCull
import app.selects.mobile.TripMoment
import app.selects.mobile.Verdict
import app.selects.mobile.ui.design.Badge
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.Carousel
import app.selects.mobile.ui.design.CarouselWidth
import app.selects.mobile.ui.design.Chip
import app.selects.mobile.ui.design.ChipRow
import app.selects.mobile.ui.design.GlassActionBar
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassSheet
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.PhotoTile
import app.selects.mobile.ui.design.RowChevron
import app.selects.mobile.ui.design.RowIcon
import app.selects.mobile.ui.design.RowThumb
import app.selects.mobile.ui.design.RowValue
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.SelectsIconButton
import app.selects.mobile.ui.design.SkeletonCarousel
import app.selects.mobile.ui.design.TileAction
import app.selects.mobile.ui.design.TileCaption
import app.selects.mobile.ui.design.TopBarAction
import app.selects.mobile.ui.design.TopBarHeight
import app.selects.mobile.ui.design.scrolledPast

/** Photo slots on this screen. Fixed, so nothing ever changes height as photos load. */
private const val Portrait = 4f / 5f

/**
 * One trip, culled: its best photos first, then what needs the owner's eye (each with its
 * reason), then everything worth keeping by day. Making the story is the one primary action, on
 * the floating glass bar above the tabs.
 */
@Composable
fun TripScreen(
    album: Album,
    cull: TripCull?,
    contentPadding: PaddingValues,
    placeOf: (Photo) -> String?,
    back: () -> Unit,
    open: (List<Photo>, Int) -> Unit,
    review: () -> Unit,
    story: () -> Unit,
    openRejected: () -> Unit,
    rename: (String?) -> Unit,
    openBurst: (Int) -> Unit = {},
    /** Photos that repeat one of the trip's best (same people, same half hour), and how to open them. */
    extras: List<Photo> = emptyList(),
    /** The picture chosen last time, until the trip is sorted. */
    savedCover: Photo? = null,
    openExtras: () -> Unit = {},
    /** Puts a close call (or any candidate) in Best; takes a pick out, so the next one moves up. */
    addToBest: (Photo) -> Unit = {},
    removeFromBest: (Photo) -> Unit = {},
    /** Best photo whose reason shows from the start (long-press shows it otherwise). */
    peek: Long? = null,
    /** Coverage moment opened from the start, by index. */
    openMoment: Int? = null,
    /** "Set your taste": quick "Which do you like more?" pairs from this trip. */
    teach: (() -> Unit)? = null,
    /** Share sets: an Instagram carousel from Best, and each friend's photos. */
    carousel: (() -> Unit)? = null,
    friends: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val list = rememberLazyListState()
    var place by rememberSaveable { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    val places =
        remember(cull) {
            cull?.best.orEmpty().mapNotNull { placeOf(it.photo) }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.take(8)
        }
    fun List<Verdict>.at(): List<Verdict> = if (place == null) this else filter { placeOf(it.photo) == place }
    // The strongest first: what opens the page is the best the trip has.
    val best = remember(cull) { cull?.strongest.orEmpty() }.at()
    val closeCalls = cull?.closeCalls.orEmpty().at()
    val moments = cull?.moments.orEmpty()
    val needs = cull?.review.orEmpty().at()
    val stacks = cull?.stacks.orEmpty()
    val rejected = cull?.rejected.orEmpty()
    var peeked by remember(peek) { mutableStateOf(peek) }
    var moment by remember(openMoment) { mutableStateOf(openMoment) }
    // Back closes what is open on the page (a Best photo's reason, a moment, a place filter) before
    // it leaves the trip.
    BackHandler(peeked != null || moment != null || place != null) {
        when {
            peeked != null -> peeked = null
            moment != null -> moment = null
            else -> place = null
        }
    }
    val cover = cull?.covers?.firstOrNull() ?: savedCover ?: album.covers.firstOrNull()
    var columns by rememberSaveable { mutableIntStateOf(4) }
    val pinch = rememberPinchFeedback()
    val weakIds = remember(cull) { rejected.map { it.photo.id }.toHashSet() }
    val goodPhotos =
        remember(album.photos, weakIds, place) {
            album.photos.filter { it.id !in weakIds && (place == null || placeOf(it) == place) }.sortedBy { it.taken }
        }
    val goodDays = remember(goodPhotos) { tripDays(goodPhotos, placeOf) }
    val canShare = cull != null && best.isNotEmpty() && (carousel != null || friends != null)
    val canTeach = cull != null && teach != null && best.isNotEmpty()
    val topInset = contentPadding.calculateTopPadding()
    val underBar = list.scrolledPast(0, topInset + TopBarHeight)
    // Pulling down at the top grows the hero a little (instead of the stretch), and it springs back.
    val pull = remember { Animatable(0f) }
    val reduced = rememberReducedMotion()
    val pullScope = rememberCoroutineScope()
    val stretch = remember(reduced) { heroStretch(pull, pullScope, enabled = !reduced) }

    GlassScaffold(
        contentPadding,
        contentUnderTopBar = true,
        topBar = {
            GlassTopBar(
                album.title,
                topInset = topInset,
                scrolledUnder = underBar,
                overPhoto = true,
                navigation = back,
                actions = { TopBarAction(Icons.Outlined.Edit, "Rename") { renaming = true } },
            )
        },
        actionBar =
            if (cull == null) null
            else {
                {
                    GlassActionBar {
                        if (canShare) SelectsIconButton(Icons.Outlined.IosShare, "Share", { sharing = true }, filled = true, size = ButtonSize.L.height)
                        SelectsButton("Make the story", story, Modifier.weight(1f), size = ButtonSize.L, icon = Icons.Outlined.Slideshow)
                    }
                }
            },
    ) { inner ->
        LazyColumn(
            state = list,
            contentPadding = inner,
            modifier = Modifier.fillMaxSize().nestedScroll(stretch).pinchColumns(columns, pinch) { columns = it },
        ) {
            item(key = "head") {
                Hero(
                    album,
                    cover,
                    scrolled = { if (list.firstVisibleItemIndex == 0) list.firstVisibleItemScrollOffset.toFloat() else 0f },
                    pull = { pull.value },
                )
            }
            if (places.size > 1)
                item(key = "places") {
                    ChipRow(Modifier.padding(top = Space.s)) {
                        Chip("All places", place == null, { place = null })
                        places.forEach { name -> Chip(name, place == name, { place = if (place == name) null else name }) }
                    }
                }
            if (cull == null)
                item(key = "sorting") {
                    Column {
                        SectionHeader("Best of the trip", meta = "Sorting this trip", top = Space.l)
                        SkeletonCarousel(CarouselWidth.Large, Portrait, count = 3)
                    }
                }
            if (best.isNotEmpty()) {
                item(key = "best") { SectionHeader("Best of the trip", count = best.size, action = "See all", onAction = { open(best.map { it.photo }, 0) }, top = Space.l, editorial = true, link = true) }
                item(key = "bestRow") {
                    Carousel(best, key = { it.photo.id }, itemWidth = CarouselWidth.Large) { v, i ->
                        BestCard(
                            v,
                            reason = reasonChip(v, placeOf(v.photo)),
                            revealed = peeked == v.photo.id,
                            onOpen = { open(best.map { it.photo }, i) },
                            onReveal = { peeked = if (peeked == v.photo.id) null else v.photo.id },
                            onRemove = {
                                peeked = null
                                removeFromBest(v.photo)
                            },
                        )
                    }
                }
            }
            if (closeCalls.isNotEmpty()) {
                item(key = "close") { SectionHeader("Close calls", count = closeCalls.size, editorial = true) }
                item(key = "closeRow") {
                    Carousel(closeCalls, key = { it.photo.id }, itemWidth = CarouselWidth.Medium) { v, i ->
                        CloseCallCard(v, { open(closeCalls.map { it.photo }, i) }) { addToBest(v.photo) }
                    }
                }
            }
            if (moments.size >= 2 && place == null)
                item(key = "coverage") {
                    Coverage(moments, cull, placeOf, moment, { moment = if (moment == it) null else it }, open, addToBest)
                }
            if (needs.isNotEmpty()) {
                item(key = "review") { SectionHeader("To review", count = needs.size, action = "Start", onAction = review, link = true) }
                item(key = "reviewRow") {
                    Row(Modifier.padding(horizontal = Space.Gutter), horizontalArrangement = Arrangement.spacedBy(Space.Related)) {
                        needs.take(3).forEachIndexed { i, v ->
                            Column(Modifier.weight(1f)) {
                                PhotoTile(v.photo, Modifier.fillMaxWidth(), aspect = 1f, shape = Corners.Card, sharp = true, onClick = { open(needs.map { it.photo }, i) })
                                TileCaption(v.reason)
                            }
                        }
                        repeat(3 - needs.take(3).size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            if (stacks.isNotEmpty()) {
                item(key = "bursts") { SectionHeader("Bursts", count = stacks.size, action = "Go through", onAction = { openBurst(0) }, link = true) }
                item(key = "burstRow") {
                    Row(Modifier.padding(horizontal = Space.Gutter), horizontalArrangement = Arrangement.spacedBy(Space.Related)) {
                        stacks.take(3).forEachIndexed { i, s ->
                            PhotoTile(
                                s.pick,
                                Modifier.weight(1f),
                                aspect = 1f,
                                shape = Corners.Card,
                                sharp = true,
                                onClick = { openBurst(i) },
                                badge = { Badge("%,d takes".format(s.photos.size)) },
                            )
                        }
                        repeat(3 - stacks.take(3).size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            if (canTeach || extras.isNotEmpty() || rejected.isNotEmpty()) {
                item(key = "tune") { SectionHeader("Fine-tune") }
                if (canTeach)
                    item(key = "teach") {
                        ListRow(
                            "Set your taste",
                            subtitle = "Compare 20 pairs of photos",
                            leading = { RowThumb(cover) },
                            value = "20",
                            link = true,
                            onClick = teach,
                        )
                    }
                if (extras.isNotEmpty())
                    item(key = "extras") {
                        ListRow(
                            "Extra takes",
                            subtitle = "%,d photos in bursts".format(extras.size),
                            leading = { RowThumb(extras.first()) },
                            value = Formatter.formatShortFileSize(context, extras.sumOf { it.bytes }),
                            onClick = openExtras,
                        )
                    }
                if (rejected.isNotEmpty())
                    item(key = "weak") {
                        ListRow(
                            "Weak ones",
                            subtitle = "%,d · %s".format(rejected.size, rejectedSummary(rejected).lowercase()),
                            leading = { RowThumb(rejected.first().photo) },
                            value = Formatter.formatShortFileSize(context, cull?.rejectedBytes ?: 0),
                            onClick = openRejected,
                        )
                    }
            }
            // Everything worth keeping, by day. Pinch for bigger or smaller photos.
            item(key = "good") { SectionHeader("Good ones", count = goodPhotos.size) }
            goodDays.forEachIndexed { d, day ->
                item(key = "day:${day.title}:${day.photos.first().id}") {
                    Row(
                        Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = if (d == 0) 0.dp else Space.m, bottom = Space.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(day.title, style = Selects.type.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        day.date?.let { Text(it, style = Selects.type.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
                    }
                }
                day.photos.chunked(columns).forEach { row ->
                    item(key = "row:$columns:${row.first().id}") {
                        Row(Modifier.padding(start = Space.Gutter, end = Space.Gutter, bottom = Space.Grid), horizontalArrangement = Arrangement.spacedBy(Space.Grid)) {
                            row.forEach { photo ->
                                PhotoTile(
                                    photo,
                                    Modifier.weight(1f).pinchTile(pinch),
                                    photoModifier = Modifier.sharedPhoto(photo.id),
                                    onClick = { open(goodPhotos, goodPhotos.indexOf(photo)) },
                                )
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
            // Airports and the city the flight left from: here to find, never in Best or on the cover.
            val way = album.group.onTheWay
            if (way.isNotEmpty() && place == null) {
                item(key = "way") { SectionHeader("On the way", count = way.size) }
                way.chunked(columns).forEach { row ->
                    item(key = "way:$columns:${row.first().id}") {
                        Row(Modifier.padding(start = Space.Gutter, end = Space.Gutter, bottom = Space.Grid), horizontalArrangement = Arrangement.spacedBy(Space.Grid)) {
                            row.forEach { photo -> PhotoTile(photo, Modifier.weight(1f), onClick = { open(way, way.indexOf(photo)) }) }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
    if (sharing)
        GlassSheet(onDismiss = { sharing = false }, title = "Share") {
            carousel?.let {
                ListRow(
                    "Instagram carousel",
                    subtitle = "Up to 10 from Best, 4:5",
                    leading = { RowIcon(Icons.Outlined.ViewCarousel) },
                    onClick = {
                        sharing = false
                        it()
                    },
                )
            }
            friends?.let {
                ListRow(
                    "Send to friends",
                    subtitle = "Each friend's photos, as originals",
                    leading = { RowIcon(Icons.Outlined.Groups) },
                    onClick = {
                        sharing = false
                        it()
                    },
                )
            }
        }
    if (renaming) RenameDialog(album, { renaming = false }, rename)
}

/** The cover, full-bleed 4:5 under the glass top bar, with the trip's title and one line of facts. */
@Composable
internal fun Hero(album: Album, cover: Photo?, scrolled: () -> Float, pull: () -> Float, line: String = "${album.group.dateLabel} · %,d photos".format(album.photos.size)) {
    val ground = MaterialTheme.colorScheme.background
    val dark = Selects.dark
    val colors = Selects.colors
    Box(Modifier.fillMaxWidth().aspectRatio(Portrait).clipToBounds()) {
        // Parallax: the photo moves at half the scroll; a pull at the top grows it slightly.
        val photo =
            Modifier.fillMaxSize().graphicsLayer {
                translationY = scrolled() * 0.5f
                val grow = 1f + (pull() / size.height).coerceIn(0f, 1f) * 0.5f
                scaleX = grow
                scaleY = grow
                transformOrigin = TransformOrigin(0.5f, 0f)
            }
        if (cover != null) Thumb(cover, photo, size = 1024, sharp = true)
        else Box(photo.background(MaterialTheme.colorScheme.surfaceContainerHigh))
        // A soft wash under the status bar for the bar's buttons.
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to ground.copy(alpha = if (dark) 0.55f else 0.35f), 0.14f to Color.Transparent)))
        // Under the title only: a short, steep scrim over the bottom quarter. Dark: it runs into the
        // black page. Light: a dark text scrim, so the photo keeps its colour (no white fog) and the
        // white title stays legible on snow.
        Box(
            Modifier.fillMaxSize()
                .background(
                    if (dark) Brush.verticalGradient(0.72f to Color.Transparent, 0.9f to ground.copy(alpha = 0.8f), 1f to ground)
                    else Brush.verticalGradient(0.66f to Color.Transparent, 0.86f to Color.Black.copy(alpha = 0.38f), 1f to Color.Black.copy(alpha = 0.55f))
                )
        )
        Column(Modifier.align(Alignment.BottomStart).padding(start = Space.Gutter, end = Space.Gutter, bottom = Space.m)) {
            val shadow = Shadow(Color.Black.copy(alpha = if (dark) 0f else 0.35f), Offset(0f, 2f), 16f)
            Text(album.title, style = Selects.type.heroTitle.copy(shadow = shadow), color = colors.onPhoto, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                line,
                style = Selects.type.numeric(Selects.type.bodyMedium).copy(shadow = shadow),
                color = colors.onPhoto.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = Space.xxs),
            )
        }
    }
}

/**
 * The hero's pull: drags past the top of the list are taken (at half rate) into [pull], which the
 * hero turns into a slight grow; scrolling back up gives it back first, and letting go springs it
 * to rest.
 */
internal fun heroStretch(pull: Animatable<Float, *>, scope: kotlinx.coroutines.CoroutineScope, enabled: Boolean): NestedScrollConnection =
    object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (!enabled || pull.value <= 0f || available.y >= 0f) return Offset.Zero
            val used = maxOf(available.y, -pull.value)
            scope.launch { pull.snapTo(pull.value + used) }
            return Offset(0f, used)
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (!enabled || available.y <= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
            scope.launch { pull.snapTo(pull.value + available.y * 0.5f) }
            return Offset(0f, available.y)
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (pull.value > 0f) pull.animateTo(0f, spring(dampingRatio = Motion.SwapDamping, stiffness = Spring.StiffnessMediumLow))
            return Velocity.Zero
        }
    }

/** "You, Leh · best light of the day": who, where, and what stood out. */
internal fun reasonChip(v: Verdict, place: String?): String {
    val who =
        when (v.role) {
            PhotoRole.OWNER -> "You"
            PhotoRole.OWNER_GROUP -> "You and friends"
            PhotoRole.GROUP -> "Group"
            PhotoRole.FRIEND -> "A friend"
            PhotoRole.SCENE -> "View"
            PhotoRole.FOOD -> "Food"
            PhotoRole.DETAIL -> "Detail"
            else -> null
        }
    val head = listOfNotNull(who, place).joinToString(", ")
    val what = v.highlight ?: v.reason.lowercase()
    return if (head.isEmpty()) what.replaceFirstChar { it.uppercase() } else "$head · $what"
}

/** A Best photo. Long-press shows why it was picked and a way to take it out of Best. */
@Composable
internal fun BestCard(v: Verdict, reason: String, revealed: Boolean, onOpen: () -> Unit, onReveal: () -> Unit, onRemove: () -> Unit) {
    PhotoTile(
        v.photo,
        Modifier.fillMaxWidth(),
        aspect = Portrait,
        shape = Corners.Card,
        size = 512,
        sharp = true,
        onClick = onOpen,
        onLongClick = onReveal,
        overlay = if (revealed) ({ Reveal(reason, onRemove) }) else null,
    )
}

@Composable
private fun BoxScope.Reveal(reason: String, onRemove: () -> Unit) {
    val colors = Selects.colors
    Box(Modifier.matchParentSize().background(Brush.verticalGradient(0.4f to Color.Transparent, 1f to colors.photoScrim)))
    Row(
        Modifier.align(Alignment.TopEnd)
            .padding(Space.xxs)
            .minimumInteractiveComponentSize()
            .clip(Corners.Pill)
            .background(colors.photoScrim)
            .clickable(role = Role.Button, onClick = onRemove)
            .padding(start = Space.xs, end = Space.s, top = Space.xxs, bottom = Space.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Close, contentDescription = null, tint = colors.onPhoto, modifier = Modifier.size(16.dp))
        Text("Remove", style = Selects.type.labelMedium, color = colors.onPhoto, maxLines = 1, modifier = Modifier.padding(start = Space.xxs))
    }
    Text(
        reason,
        style = Selects.type.labelMedium,
        color = colors.onPhoto,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.align(Alignment.BottomStart).padding(Space.s),
    )
}

/** A runner-up: the photo with a "+" to put it in Best, and why it lost (two lines, always). */
@Composable
private fun CloseCallCard(v: Verdict, onOpen: () -> Unit, onAdd: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        PhotoTile(
            v.photo,
            Modifier.fillMaxWidth(),
            aspect = Portrait,
            shape = Corners.Card,
            sharp = true,
            onClick = onOpen,
            overlay = { TileAction(Icons.Outlined.Add, "Add to Best", onAdd) },
        )
        TileCaption(v.missed ?: "Just below the limit for Best")
    }
}

/**
 * The trip's moments (a day at a place) as a compact two-column grid of fixed-height cells, each
 * with its picks or marked as a gap. Tapping one shows its strongest photos, so a gap can be filled
 * in one tap. Long trips show the first eight until "Show all".
 */
@Composable
private fun Coverage(
    moments: List<TripMoment>,
    cull: TripCull?,
    placeOf: (Photo) -> String?,
    selected: Int?,
    select: (Int) -> Unit,
    open: (List<Photo>, Int) -> Unit,
    addToBest: (Photo) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val byId = remember(cull) { cull?.verdicts.orEmpty().associateBy { it.photo.id } }
    val firstDay = moments.minOf { it.day }
    val gaps = moments.count { it.best.isEmpty() }
    var all by rememberSaveable { mutableStateOf(false) }
    val limit = 8
    val shown = if (all || moments.size <= limit) moments.indices.toList() else (0 until limit).toList()
    Column(Modifier.fillMaxWidth().animateContentSize(tween(Motion.StandardMs, easing = Motion.Standard))) {
        SectionHeader(
            "Coverage",
            meta =
                when (gaps) {
                    0 -> "no gaps"
                    1 -> "1 gap"
                    else -> "%,d gaps".format(gaps)
                },
            action = if (moments.size > limit) (if (all) "Show less" else "Show all") else null,
            onAction = { all = !all },
            link = true,
        )
        Column(Modifier.padding(horizontal = Space.Gutter), verticalArrangement = Arrangement.spacedBy(Space.Related)) {
            shown.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(Space.Related)) {
                    pair.forEach { i ->
                        val m = moments[i]
                        val gap = m.best.isEmpty()
                        val on = selected == i
                        val name = m.photos.firstNotNullOfOrNull { id -> byId[id]?.photo?.let(placeOf) }
                        val ink = if (on) scheme.onPrimaryContainer else scheme.onSurface
                        val soft = if (on) scheme.onPrimaryContainer else scheme.onSurfaceVariant
                        Row(
                            Modifier.weight(1f)
                                .height(48.dp)
                                .clip(Corners.Thumb)
                                .then(
                                    when {
                                        on -> Modifier.background(scheme.primaryContainer)
                                        gap -> Modifier.border(1.dp, scheme.outline, Corners.Thumb)
                                        else -> Modifier.background(scheme.surfaceContainerHigh)
                                    }
                                )
                                .selectable(on, role = Role.Tab) { select(i) }
                                .padding(horizontal = Space.s),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Day %,d · %s".format(m.day - firstDay + 1, name ?: "Somewhere"),
                                style = Selects.type.labelLarge,
                                color = ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                if (gap) "No pick" else if (m.best.size == 1) "1 pick" else "%,d picks".format(m.best.size),
                                style = Selects.type.labelMedium,
                                color = soft,
                                maxLines = 1,
                                modifier = Modifier.padding(start = Space.xs),
                            )
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        val m = selected?.let(moments::getOrNull)
        if (m != null) {
            val top = m.candidates.mapNotNull { byId[it] }
            val name = m.photos.firstNotNullOfOrNull { id -> byId[id]?.photo?.let(placeOf) }
            Text(
                if (m.best.isEmpty()) "No pick at ${name ?: "this spot"}. Other photos:" else "More from ${name ?: "here"}:",
                style = Selects.type.bodyMedium,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.m, bottom = Space.xs),
            )
            if (top.isEmpty())
                Text("No other photos here", style = Selects.type.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = Space.Gutter))
            else
                Row(Modifier.padding(horizontal = Space.Gutter), horizontalArrangement = Arrangement.spacedBy(Space.Related)) {
                    top.take(4).forEachIndexed { i, v ->
                        Column(Modifier.weight(1f)) {
                            PhotoTile(
                                v.photo,
                                Modifier.fillMaxWidth(),
                                aspect = Portrait,
                                shape = Corners.Card,
                                sharp = true,
                                onClick = { open(top.map { it.photo }, i) },
                                overlay = { TileAction(Icons.Outlined.Add, "Add to Best", { addToBest(v.photo) }) },
                            )
                            TileCaption(v.missed ?: "Not picked")
                        }
                    }
                    repeat(4 - top.take(4).size) { Spacer(Modifier.weight(1f)) }
                }
        }
    }
}

/** "Blurry, duplicates, pocket shots", from the most common reasons. */
private fun rejectedSummary(rejected: List<Verdict>): String {
    val kinds =
        rejected.map {
            val r = it.reason.lowercase()
            when {
                "similar" in r || "duplicate" in r -> "duplicates"
                "blur" in r || "soft" in r || "shak" in r || "focus" in r -> "blurry"
                "dark" in r || "pocket" in r -> "too dark"
                "screenshot" in r -> "screenshots"
                "you rejected" in r -> "your rejects"
                else -> "weak shots"
            }
        }
    return kinds.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(3).joinToString(", ") { it.key }
        .replaceFirstChar { it.uppercase() }
}

private class TripDay(val title: String, val date: String?, val photos: List<Photo>)

/** "Day 3, Luxor" and "21 Mar": photos grouped by calendar day, named by where most were taken. */
private fun tripDays(photos: List<Photo>, placeOf: (Photo) -> String?): List<TripDay> {
    val zone = java.time.ZoneId.systemDefault()
    val sorted = photos.sortedBy { it.taken }
    val start = sorted.firstOrNull { it.taken > 0 }?.let { java.time.Instant.ofEpochMilli(it.taken).atZone(zone).toLocalDate() }
    return sorted
        .groupBy { if (it.taken > 0) java.time.Instant.ofEpochMilli(it.taken).atZone(zone).toLocalDate() else null }
        .map { (date, items) ->
            val n = if (date != null && start != null) java.time.temporal.ChronoUnit.DAYS.between(start, date) + 1 else null
            val located = items.filter { it.latitude != null }
            val step = (located.size / 12).coerceAtLeast(1)
            val place =
                located.filterIndexed { i, _ -> i % step == 0 }.mapNotNull(placeOf).groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            val title = (if (n != null) "Day $n" else "No date") + (place?.let { ", $it" } ?: "")
            val dateText = date?.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.ENGLISH))
            TripDay(title, dateText, items)
        }
}
