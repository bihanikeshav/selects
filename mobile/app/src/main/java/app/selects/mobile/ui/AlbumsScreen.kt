package app.selects.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.selects.mobile.Album
import app.selects.mobile.AppSettings
import app.selects.mobile.GroupKind
import app.selects.mobile.Photo
import app.selects.mobile.TripCull
import app.selects.mobile.UiState
import app.selects.mobile.WorldMap
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.Flush
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.LargeTitle
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.PushedPage
import app.selects.mobile.ui.design.RowChevron
import app.selects.mobile.ui.design.RowIcon
import app.selects.mobile.ui.design.RowThumb
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SegmentedControl
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.SkeletonBlock
import app.selects.mobile.ui.design.TopBarAction
import app.selects.mobile.ui.design.pressScale
import app.selects.mobile.ui.design.scrolledUnder

/** A single trip's photo slot. Every trip is the same size, the latest one too. */
private const val TripAspect = 2f

/** One entry on the home list, with the label the fast scroller shows while it is under the thumb. */
private class HomeItem(val key: String, val label: String?, val content: @Composable () -> Unit)

/**
 * Home: every trip, newest first, under its year. A trip to one place is one photo card. Several
 * trips back to back are a big title with its cities branching off it, each one opening that trip;
 * a tap on the title folds them into one card that mixes their best photos. The same trips can be seen on a map. Months and folders are
 * one row at the end, on their own page.
 */
@Composable
fun AlbumsScreen(
    state: UiState,
    contentPadding: PaddingValues,
    openAlbum: (Album) -> Unit,
    openSearch: () -> Unit,
    openSettings: () -> Unit,
    allowLocation: () -> Unit,
    pause: () -> Unit,
    resume: () -> Unit,
    openHomeTowns: () -> Unit = openSettings,
    openEveryday: () -> Unit = {},
    openVisited: () -> Unit = {},
    /** An update waiting, or downloading; nothing otherwise. */
    notice: (@Composable () -> Unit)? = null,
    startOnMap: Boolean = false,
    worldMap: WorldMap? = null,
) {
    val context = LocalContext.current
    var map by rememberSaveable { mutableStateOf(startOnMap) }
    var folded by remember { mutableStateOf(AppSettings.foldedJourneys(context)) }
    // Journeys stand in for their trips, which branch off them; everything else by date.
    val byKey = remember(state.albums) { state.albums.associateBy { it.key } }
    val trips =
        remember(state.albums) {
            val inJourneys = state.albums.filter { it.group.kind == GroupKind.JOURNEY }.flatMap { it.group.chapters }.toSet()
            state.albums.filter { it.group.kind == GroupKind.JOURNEY || (it.group.kind == GroupKind.TRIP && it.key !in inJourneys) }
        }
    val everyday = remember(state.albums) { state.albums.filter(::everyday) }
    val list = rememberLazyListState()
    val topInset = contentPadding.calculateTopPadding()
    val showMap = map && trips.isNotEmpty()

    val head = buildList {
        add(HomeItem("title", null) { LargeTitle("Trips") })
        if (trips.isNotEmpty())
            add(
                HomeItem("view", null) {
                    SegmentedControl(
                        listOf("List", "Map"),
                        if (map) 1 else 0,
                        { map = it == 1 },
                        Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.s),
                    )
                }
            )
    }
    val entries = buildList {
        addAll(head)
        if (notice != null) add(HomeItem("notice", null, notice))
        if (state.loaded && state.stage != null) add(HomeItem("stage", null) { Stage(state.stage) })
        if (state.showProgress)
            add(HomeItem("progress", null) { Box(Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.s)) { ProgressStrip(state, pause, resume) } })
        if (state.loaded && !state.locationAccess) add(HomeItem("location", null) { PlacePrompt(allowLocation) })
        else if (state.loaded && !state.homeKnown && state.albums.isNotEmpty()) add(HomeItem("home-prompt", null) { HomePrompt(openHomeTowns) })
        when {
            !state.loaded || (state.albums.isEmpty() && state.working) -> add(HomeItem("skeleton", null) { Starting(state.stage) })
            state.albums.isEmpty() ->
                add(
                    HomeItem("empty", null) {
                        EmptyState(
                            Icons.Outlined.Folder,
                            "No photos here yet",
                            "Pick the folders your photos live in.",
                            Modifier.padding(top = Space.l),
                            action = "Open settings",
                            onAction = openSettings,
                        )
                    }
                )
            else -> {
                trips.groupBy { it.year }.forEach { (year, inYear) ->
                    add(HomeItem("year$year", "$year") { YearHeader(year) })
                    inYear.forEach { album ->
                        if (album.group.kind != GroupKind.JOURNEY) {
                            add(HomeItem("trip:${album.key}", "$year") { TripCard(album, glance(album, state)) { openAlbum(album) } })
                            return@forEach
                        }
                        val open = album.key !in folded
                        add(
                            HomeItem("journey:${album.key}", "$year") {
                                val flip = {
                                    folded = if (open) folded + album.key else folded - album.key
                                    AppSettings.setFoldedJourneys(context, folded)
                                }
                                if (open) JourneyHeader(album, flip)
                                else
                                    FoldedJourney(
                                        album,
                                        journeyCovers(album.group.chapters.mapNotNull(byKey::get).map { it to glance(it, state) }).ifEmpty { album.covers.take(1) },
                                        flip,
                                    )
                            }
                        )
                        if (open) {
                            album.group.chapters.mapNotNull(byKey::get).forEach { city ->
                                add(HomeItem("city:${city.key}", "$year") { CityRow(city, glance(city, state)) { openAlbum(city) } })
                            }
                            add(HomeItem("whole:${album.key}", "$year") { WholeTripRow { openAlbum(album) } })
                        }
                    }
                }
                if (everyday.isNotEmpty())
                    add(
                        HomeItem("everyday", null) {
                            ListRow(
                                "Months and folders",
                                Modifier.padding(top = Space.l),
                                subtitle = "Photos from everyday life",
                                leading = { RowThumb(everyday.first().covers.firstOrNull()) },
                                value = "%,d".format(everyday.size),
                                onClick = openEveryday,
                            )
                        }
                    )
                add(HomeItem("visited", null) { ListRow("Places you've been", subtitle = "Your travel record", leading = { RowIcon(Icons.Outlined.Place) }, onClick = openVisited) })
            }
        }
    }

    GlassScaffold(
        contentPadding,
        largeTitle = true,
        topBar = {
            GlassTopBar(
                "Trips",
                topInset = topInset,
                scrolledUnder = !showMap && list.scrolledUnder(),
                actions = {
                    TopBarAction(Icons.Outlined.Search, "Search photos", openSearch)
                    TopBarAction(Icons.Outlined.Settings, "Settings", openSettings)
                },
            )
        },
    ) { inner ->
        if (showMap)
            TripMapView(
                trips = remember(state.albums) { state.albums.filter { it.group.kind == GroupKind.TRIP } },
                albums = state.albums,
                openVisited = openVisited,
                journeys = remember(state.albums) { state.albums.filter { it.group.kind == GroupKind.JOURNEY } },
                coverOf = { album -> glance(album, state).picks.firstOrNull() ?: album.covers.firstOrNull() },
                contentPadding = inner,
                open = openAlbum,
                head = { head.forEach { it.content() } },
                preloaded = worldMap,
            )
        else
            Box(Modifier.fillMaxSize()) {
                LazyColumn(state = list, contentPadding = inner, modifier = Modifier.fillMaxSize()) {
                    items(entries.size, key = { entries[it].key }) { i ->
                        // What is below slides into place when a journey folds or opens.
                        Box(Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)) { entries[i].content() }
                    }
                }
                FastScroller(
                    rememberScrollTarget(list),
                    Modifier.align(Alignment.TopEnd).padding(top = inner.calculateTopPadding() + Space.xs, bottom = inner.calculateBottomPadding()),
                ) {
                    entries.getOrNull(it)?.label
                }
            }
    }
}

/** Albums that are not trips: months, folders, busy runs of days without a place. */
private fun everyday(album: Album) = album.group.kind != GroupKind.TRIP && album.group.kind != GroupKind.JOURNEY

/** Months and folders by year, two to a row. */
@Composable
fun EverydayScreen(state: UiState, contentPadding: PaddingValues, back: () -> Unit, openAlbum: (Album) -> Unit) {
    val years = remember(state.albums) { state.albums.filter(::everyday).groupBy { it.year } }
    PushedPage("Months and folders", contentPadding, back) {
        years.entries.forEachIndexed { i, (year, albums) ->
            item(key = "year$year") { SectionHeader("$year", count = albums.size, top = if (i == 0) Space.l else Space.Section) }
            albums.chunked(2).forEach { pair ->
                item(key = "row:${pair.first().key}") {
                    Row(Modifier.padding(start = Space.Gutter, end = Space.Gutter, bottom = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        pair.forEach { album -> AlbumCard(album, Modifier.weight(1f)) { openAlbum(album) } }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** The year, small and quiet: trips carry the big type. */
@Composable
private fun YearHeader(year: Int) {
    Text(
        "$year",
        style = Selects.type.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.l, bottom = Space.xs).semantics { heading() },
    )
}

/** What the library is doing right now, in one quiet line. */
@Composable
private fun Stage(text: String) {
    Row(Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.xxs), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text,
            style = Selects.type.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = Space.xs),
        )
    }
}

/** One quiet line while photos are read in the background, and a hairline of progress; pausing keeps what is done. */
@Composable
fun ProgressStrip(state: UiState, pause: () -> Unit, resume: () -> Unit) {
    val job = if (state.scanning) state.scan else state.analysis
    val counting = job != null && job.total > 0 && job.status == "running"
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    state.paused -> "Paused"
                    state.scanning -> "Looking for new photos"
                    counting -> "${job!!.stage}, %,d of %,d".format(job.done, job.total)
                    else -> "Getting photos ready"
                },
                style = Selects.type.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            SelectsButton(
                if (state.paused) "Resume" else "Pause",
                if (state.paused) resume else pause,
                Modifier.padding(start = Space.xs),
                kind = ButtonKind.Tertiary,
                size = ButtonSize.S,
                flush = Flush.End,
            )
        }
        // The bar's slot is always there, so pausing never moves what is below.
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (!state.paused) {
                if (counting) LinearProgressIndicator(progress = { job!!.fraction }, modifier = Modifier.fillMaxSize(), drawStopIndicator = {})
                else LinearProgressIndicator(Modifier.fillMaxSize())
            }
        }
    }
}

/** Ask once for photo locations, in a solid inset panel. */
@Composable
private fun PlacePrompt(allow: () -> Unit) {
    Box(Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.m).clip(Corners.Card).background(MaterialTheme.colorScheme.surfaceContainerLow)) {
        ListRow(
            "Find your trips",
            subtitle = "Uses photo places, never live GPS",
            leading = { RowIcon(Icons.Outlined.Place) },
            trailing = { SelectsButton("Allow", allow, kind = ButtonKind.Secondary, size = ButtonSize.S) },
        )
    }
}

/** A trip card's sort details: this session's sort, or the saved one until it is ready. */
data class Glance(val known: Boolean, val best: Int, val review: Int, val picks: List<Photo>) {
    val line: String?
        get() = if (!known) null else if (review > 0) "%,d to review".format(review) else "All reviewed"
}

fun glance(album: Album, state: UiState): Glance {
    state.culls[album.key]?.let { c -> return Glance(true, c.best.size, c.toReview, c.best.map { it.photo }) }
    val saved = state.glances[album.key] ?: return Glance(false, 0, 0, emptyList())
    val byId = album.photos.associateBy { it.id }
    return Glance(true, saved.best, saved.review, saved.picks.mapNotNull(byId::get))
}

/** One line on what is left to do in a trip. */
fun cullLine(cull: TripCull?): String? =
    when {
        cull == null -> null
        cull.toReview > 0 -> "%,d to review".format(cull.toReview)
        else -> "All reviewed"
    }

/** A trip to one place: its best photo with the name and dates on it. One size for every trip. */
@Composable
private fun TripCard(album: Album, glance: Glance, open: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val scale = pressScale(source)
    val cover = glance.picks.firstOrNull() ?: album.covers.firstOrNull()
    val colors = Selects.colors
    Box(
        Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.xxs, bottom = Space.m)
            .fillMaxWidth()
            .aspectRatio(TripAspect)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(Corners.Card)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(interactionSource = source, indication = null, onClick = open)
    ) {
        cover?.let { Thumb(it, Modifier.fillMaxSize(), size = 720) }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to colors.photoScrim)))
        Column(Modifier.align(Alignment.BottomStart).padding(Space.m)) {
            Text(album.title, style = Selects.type.titleLarge, color = colors.onPhoto, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                datesAndPhotos(album),
                style = Selects.type.numeric(Selects.type.bodyMedium),
                color = colors.onPhoto,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun datesAndPhotos(album: Album): String =
    listOfNotNull(album.group.dateLabel.takeIf { it != album.title }, "%,d photo%s".format(album.photos.size, if (album.photos.size == 1) "" else "s")).joinToString(" · ")

/** The best photo of up to three of a journey's places: those with the most good photos, in the order they were visited. */
internal fun journeyCovers(places: List<Pair<Album, Glance>>): List<Photo> {
    val strongest = places.sortedByDescending { (album, glance) -> if (glance.known) glance.best else album.photos.size / 4 }.distinctBy { it.first.title }.take(3)
    return places.filter { it in strongest }.mapNotNull { (album, glance) -> glance.picks.firstOrNull() ?: album.covers.firstOrNull() }.distinctBy { it.id }
}

/** Photos side by side in one frame, each melting into the next. */
@Composable
private fun MeltedPhotos(photos: List<Photo>, modifier: Modifier) {
    BoxWithConstraints(modifier) {
        val share = maxWidth / photos.size
        val melt = if (photos.size == 1) 0.dp else share * 0.36f
        photos.forEachIndexed { i, photo ->
            Thumb(
                photo,
                Modifier.offset(x = if (i == 0) 0.dp else share * i - melt / 2)
                    .width(share + if (i == 0 || i == photos.lastIndex) melt / 2 else melt)
                    .fillMaxHeight()
                    .then(
                        if (i == 0) Modifier
                        else
                        // Its own layer, so only this photo's edge fades, over the one before it.
                        Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
                                drawContent()
                                drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), endX = melt.toPx()), blendMode = BlendMode.DstIn)
                            }
                    ),
                size = if (photos.size == 1) 720 else 512,
            )
        }
    }
}

/** A journey folded up: one card like any trip's, its best places melting into each other. A tap shows the places. */
@Composable
private fun FoldedJourney(album: Album, photos: List<Photo>, unfold: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val scale = pressScale(source)
    val colors = Selects.colors
    Box(
        Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.xxs, bottom = Space.m)
            .fillMaxWidth()
            .aspectRatio(TripAspect)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(Corners.Card)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(interactionSource = source, indication = null, onClickLabel = "Show the cities", role = Role.Button, onClick = unfold)
            .semantics { stateDescription = "Folded up" }
    ) {
        if (photos.isNotEmpty()) MeltedPhotos(photos, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to colors.photoScrim)))
        Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(Space.m), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(album.title, style = Selects.type.titleLarge, color = colors.onPhoto, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(album.subtitle, style = Selects.type.numeric(Selects.type.bodyMedium), color = colors.onPhoto, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null, tint = colors.onPhoto, modifier = Modifier.padding(start = Space.s).size(24.dp))
        }
    }
}

/** An open journey's big title. The whole line folds its cities away into one card. */
@Composable
private fun JourneyHeader(album: Album, fold: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(onClickLabel = "Fold up", role = Role.Button, onClick = fold)
            .semantics { stateDescription = "Open" }
            .padding(start = Space.Gutter, end = Space.Gutter, top = Space.s, bottom = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(album.title, style = Selects.type.headlineMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                album.subtitle,
                style = Selects.type.numeric(Selects.type.bodyMedium),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            Icons.Outlined.KeyboardArrowDown,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = Space.s).size(24.dp).graphicsLayer { rotationZ = 180f },
        )
    }
}

private val BranchHeight = 72.dp
private val BranchIndent = 32.dp

/** The line down from a journey's title and its curve into this row; [last] ends it there. */
@Composable
private fun Modifier.branch(last: Boolean): Modifier {
    val color = MaterialTheme.colorScheme.outline
    return drawBehind {
        val x = (Space.Gutter + 6.dp).toPx()
        val end = (Space.Gutter + BranchIndent - Space.xs).toPx()
        val middle = size.height / 2
        val bend = 12.dp.toPx()
        val line = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round)
        val curve =
            Path().apply {
                moveTo(x, 0f)
                lineTo(x, middle - bend)
                quadraticTo(x, middle, x + bend, middle)
                lineTo(end, middle)
            }
        drawPath(curve, color, style = line)
        if (!last) drawLine(color, Offset(x, middle - bend), Offset(x, size.height), line.width)
    }
}

/** One city (or country) of a journey, on its branch: a smaller photo, its name and dates. */
@Composable
private fun CityRow(album: Album, glance: Glance, open: () -> Unit) {
    val cover = glance.picks.firstOrNull() ?: album.covers.firstOrNull()
    Row(
        Modifier.fillMaxWidth().height(BranchHeight).clickable(onClick = open).branch(last = false).padding(start = Space.Gutter + BranchIndent, end = Space.Gutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(84.dp).height(60.dp).clip(Corners.Thumb).background(MaterialTheme.colorScheme.surfaceContainerHigh)) { cover?.let { Thumb(it, Modifier.fillMaxSize()) } }
        Column(Modifier.weight(1f).padding(start = Space.s)) {
            Text(album.title, style = Selects.type.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                datesAndPhotos(album),
                style = Selects.type.numeric(Selects.type.bodyMedium),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The end of the branch: the whole journey as one, with its Best and its story. */
@Composable
private fun WholeTripRow(open: () -> Unit) {
    Row(
        Modifier.padding(bottom = Space.m).fillMaxWidth().height(48.dp).clickable(onClick = open).branch(last = true).padding(start = Space.Gutter + BranchIndent, end = Space.Gutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Best of the whole trip", style = Selects.type.labelLarge, color = Selects.colors.link, maxLines = 1, modifier = Modifier.weight(1f))
        RowChevron()
    }
}

/** A month or folder: four photos in a square, its name and one line under it (always one line each). */
@Composable
fun AlbumCard(album: Album, modifier: Modifier = Modifier, open: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val scale = pressScale(source)
    Column(
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clickable(interactionSource = source, indication = null, onClick = open)
    ) {
        Collage(album.covers, Modifier.fillMaxWidth().aspectRatio(1f))
        Text(
            album.title,
            style = Selects.type.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = Space.xs),
        )
        Text(album.subtitle, style = Selects.type.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Four photos in one frame. Fewer photos fill the frame differently, never with gaps. */
@Composable
fun Collage(photos: List<Photo>, modifier: Modifier = Modifier) {
    val gap = Space.Grid
    Box(modifier.clip(Corners.Card).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        when (photos.size) {
            0 -> {}
            1 -> Thumb(photos[0], Modifier.fillMaxSize(), size = 512)
            2 -> Row(horizontalArrangement = Arrangement.spacedBy(gap)) { photos.forEach { Thumb(it, Modifier.weight(1f).fillMaxHeight()) } }
            3 ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    Thumb(photos[0], Modifier.weight(1f).fillMaxHeight(), size = 512)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(gap)) {
                        Thumb(photos[1], Modifier.weight(1f).fillMaxWidth())
                        Thumb(photos[2], Modifier.weight(1f).fillMaxWidth())
                    }
                }
            else ->
                Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                    listOf(0, 2).forEach { row ->
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            Thumb(photos[row], Modifier.weight(1f).fillMaxHeight())
                            Thumb(photos[row + 1], Modifier.weight(1f).fillMaxHeight())
                        }
                    }
                }
        }
    }
}

/** First launch: what is happening, over the exact shape of what is coming. */
@Composable
private fun Starting(stage: String?) {
    Column(Modifier.fillMaxWidth().padding(top = Space.m)) {
        Text(
            stage ?: "Opening your library",
            style = Selects.type.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = Space.Gutter),
        )
        Text(
            "Everything stays on this phone.",
            style = Selects.type.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, bottom = Space.m),
        )
        repeat(3) {
            SkeletonBlock(Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.xxs, bottom = Space.m).fillMaxWidth().aspectRatio(TripAspect))
        }
    }
}
