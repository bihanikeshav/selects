package app.selects.mobile.ui

import androidx.activity.compose.BackHandler
import android.content.Context
import android.util.Log
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.selects.mobile.Album
import app.selects.mobile.PersonCard
import app.selects.mobile.Photo
import app.selects.mobile.UiState
import app.selects.mobile.ml.PhotoSearch
import app.selects.mobile.ml.TextSearch
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.PhotoTile
import app.selects.mobile.ui.design.RowChevron
import app.selects.mobile.ui.design.RowThumb
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SkeletonLine
import app.selects.mobile.ui.design.SkeletonBlock
import app.selects.mobile.ui.design.TopBarAction
import app.selects.mobile.ui.design.TopBarHeight
import app.selects.mobile.ui.design.glass
import app.selects.mobile.ui.design.pressScale
import app.selects.mobile.ui.design.rememberReducedMotion
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import app.selects.mobile.ui.design.SearchField
import app.selects.mobile.ui.design.bleed
import app.selects.mobile.ui.design.scrolledUnder

/** Photos taken in one place, as search shows it. */
private class PlaceHit(val name: String, val photos: List<Photo>)

/** Why the photo grid is empty or partial, said plainly. */
private enum class PhotoNote { NO_MODEL, NOT_READ, FAILED, NONE_FOUND }

private data class Found(
    val query: String,
    val people: List<PersonCard> = emptyList(),
    val places: List<PlaceHit> = emptyList(),
    val trips: List<Album> = emptyList(),
    val photos: List<Photo> = emptyList(),
    /** Total photos for a person or place when the grid shows only the newest. */
    val photoTotal: Int = 0,
    val note: PhotoNote? = null,
    val searching: Boolean = false,
    /** Screenshots, tickets and documents whose words match (read on the phone). */
    val words: List<Photo> = emptyList(),
)

/** The last results, so coming back from a photo shows them at once, at the same scroll. */
private var lastFound: Found? = null

/** Most photos shown for a person or place alone; the person's page has them all. */
private const val FILTER_LIMIT = 600

/** Search results: four photos a row, 2dp apart, like every dense grid. */
private const val Columns = 4

/** The face avatars in the people row. */
private val Avatar = 64.dp

/**
 * Search like a photo app should: people by name, places and trips, and what is in the photos
 * ("pyramids", "temple at night"), all on the phone. "Asha beach" finds Asha's beach photos.
 */
@Composable
fun SearchScreen(
    state: UiState,
    contentPadding: PaddingValues,
    back: () -> Unit,
    placeOf: (Photo) -> String?,
    photosOf: (Long) -> List<Photo>,
    openAlbum: (Album) -> Unit,
    openPerson: (Long) -> Unit,
    openPhotos: (List<Photo>, Int) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { if (field.text.isEmpty()) runCatching { focus.requestFocus() } }
    DisposableEffect(Unit) {
        TextSearch.hold()
        onDispose { TextSearch.release() }
    }
    // Leaving the app: free the NPU now rather than in 30 seconds.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { TextSearch.closeNow() }

    // The photos search can open: everything in the library's albums.
    val corpus = remember(state.albums) { state.albums.flatMap { it.photos }.distinctBy { it.id } }
    val byId = remember(corpus) { corpus.associateBy { it.id } }
    // Null while the place index is built: the Places row shows skeletons in its final geometry.
    val placesOrNull by produceState<Map<String, PlaceHit>?>(null, corpus) { value = withContext(Dispatchers.Default) { placeIndex(corpus, state.albums, placeOf) } }
    val places = placesOrNull.orEmpty()
    val people = remember(state.people, state.meId, state.meConfirmed) { state.people.filter { it.person.named || (it.person.id == state.meId && state.meConfirmed) } }
    val names = remember(people, state.meId, state.meConfirmed) { nameIndex(people, state.meId.takeIf { state.meConfirmed }) }
    val modelInstalled = remember { TextSearch.installed(context) != null }
    // The packed photo index loads while the owner types the first word.
    LaunchedEffect(modelInstalled) { if (modelInstalled) runCatching { TextSearch.index(context) } }

    val q = field.text.trim()
    var found by remember { mutableStateOf(lastFound?.takeIf { it.query == q } ?: Found("")) }
    SideEffect { lastFound = found }
    LaunchedEffect(q, corpus, places, names) {
        if (q.isEmpty()) {
            found = Found("")
            return@LaunchedEffect
        }
        // A new query waits for typing to pause; a library refresh redoes the same one quietly.
        val fresh = q != found.query
        if (fresh) delay(300)
        found = search(context, q, corpus, byId, places, people, names, state, photosOf) { if (fresh) found = it }
    }

    // Back clears the query first, then leaves search.
    BackHandler(field.text.isNotEmpty()) { field = TextFieldValue("") }
    fun pick(name: String) {
        field = TextFieldValue(name, TextRange(name.length))
    }
    val grid = rememberLazyGridState()
    val topInset = contentPadding.calculateTopPadding()
    GlassScaffold(
        contentPadding,
        topBar = {
            SearchBar(topInset, grid.scrolledUnder(), found.searching, back) {
                SearchField(
                    field,
                    { field = it },
                    "People, places, things",
                    Modifier.weight(1f).focusRequester(focus),
                    onSearch = { focusManager.clearFocus() },
                )
            }
        },
    ) { inner ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(Columns),
            state = grid,
            contentPadding =
                PaddingValues(start = Space.Gutter, end = Space.Gutter, top = inner.calculateTopPadding(), bottom = inner.calculateBottomPadding()),
            horizontalArrangement = Arrangement.spacedBy(Space.Grid),
            verticalArrangement = Arrangement.spacedBy(Space.Grid),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (q.isEmpty()) {
                explore(state.people, places.values.sortedByDescending { it.photos.size }.take(6), placesOrNull == null && corpus.isNotEmpty(), modelInstalled, state.meId, openPerson, { pick(it.name) })
                return@LazyVerticalGrid
            }
            val shown = found.takeIf { it.query.isNotEmpty() } ?: return@LazyVerticalGrid
            val headers = Headers()
            if (shown.people.isNotEmpty()) {
                header(headers, "People", count = shown.people.size)
                full("people") { PeopleRow(shown.people, state.meId, openPerson) }
            }
            if (shown.places.isNotEmpty()) {
                header(headers, "Places", count = shown.places.size)
                places(shown.places) { place ->
                    if (q.equals(place.name, ignoreCase = true)) openPhotos(place.photos, 0) else pick(place.name)
                }
            }
            if (shown.trips.isNotEmpty()) {
                header(headers, "Trips", count = shown.trips.size)
                shown.trips.forEach { album -> full("trip-${album.key}") { TripResult(album) { openAlbum(album) } } }
            }
            val photos = shown.photos
            if (photos.isNotEmpty()) {
                header(headers, "Photos", meta = if (shown.photoTotal > photos.size) "newest %,d of %,d".format(photos.size, shown.photoTotal) else "%,d".format(photos.size))
                items(photos.size, key = { "p" + photos[it].id }) { i ->
                    PhotoTile(photos[i], size = 320, photoModifier = Modifier.sharedPhoto(photos[i].id), onClick = { openPhotos(photos, i) })
                }
            }
            if (shown.words.isNotEmpty()) {
                header(headers, "Words in screenshots", count = shown.words.size)
                items(shown.words.size, key = { "w" + shown.words[it].id }) { i ->
                    PhotoTile(shown.words[i], size = 320, onClick = { openPhotos(shown.words, i) })
                }
            }
            val nothing = shown.people.isEmpty() && shown.places.isEmpty() && shown.trips.isEmpty() && shown.words.isEmpty()
            if (shown.note == PhotoNote.NONE_FOUND && nothing)
                full("none") {
                    EmptyState(Icons.Outlined.SearchOff, "No results", "Nothing matches \"${shown.query}\".", Modifier.bleed().padding(top = Space.s))
                }
            else {
                val note =
                    when (shown.note) {
                        PhotoNote.NO_MODEL -> "Searching inside photos needs the text model: Settings, Advanced. People, places and trips still work."
                        PhotoNote.NOT_READ -> "Photos are still being read. Searching inside them works once that is done."
                        PhotoNote.FAILED -> "Searching inside photos is not working on this phone right now. People, places and trips still work."
                        PhotoNote.NONE_FOUND -> "No photos clearly match \"${shown.query}\"."
                        null -> if (shown.searching && photos.isEmpty()) "Looking through your photos" else null
                    }
                if (note != null)
                    full("note") {
                        Text(note, style = Selects.type.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.l))
                    }
            }
        }
    }
}

/**
 * The search bar: back, then the field, on the top bar's 56dp row. Clear over the page until
 * results scroll under it, then glass. A hairline of progress runs along its bottom edge while
 * photos are ranked.
 */
@Composable
private fun SearchBar(topInset: Dp, scrolledUnder: Boolean, searching: Boolean, back: () -> Unit, field: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val reduced = rememberReducedMotion()
    val glassAlpha by animateFloatAsState(if (scrolledUnder) 1f else 0f, if (reduced) androidx.compose.animation.core.snap() else tween(Motion.StandardMs, easing = Motion.Standard), label = "bar")
    Box(Modifier.fillMaxWidth().glass(RectangleShape, glassAlpha, shadow = false, bottomEdgeOnly = true).padding(top = topInset).height(TopBarHeight)) {
        Row(Modifier.fillMaxSize().padding(start = Space.xs, end = Space.Gutter), verticalAlignment = Alignment.CenterVertically) {
            TopBarAction(Icons.AutoMirrored.Outlined.ArrowBack, "Back", back)
            Spacer(Modifier.width(Space.xxs))
            field()
        }
        if (searching) LinearProgressIndicator(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp))
    }
}

private fun LazyGridScope.full(key: String, content: @Composable () -> Unit) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }

/** Counts section headers, so the first one sits close under the bar and the rest keep the section rhythm. */
private class Headers(var n: Int = 0)

private fun LazyGridScope.header(headers: Headers, text: String, count: Int? = null, meta: String? = null) {
    val top = if (headers.n++ == 0) Space.xs else Space.Section
    full("h-$text") { SectionHeader(text, Modifier.bleed(), count = count, meta = meta, top = top) }
}

/** Places three to a row, every one the same tile: a square cover photo, the name and how many. */
private fun LazyGridScope.places(places: List<PlaceHit>, open: (PlaceHit) -> Unit) {
    val covers = coverOrder(places)
    places.chunked(PlacesPerRow).forEach { row ->
        full("places-${row.first().name}") {
            Row(Modifier.padding(bottom = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                row.forEach { place -> PlaceCard(place, covers[place.name].orEmpty(), Modifier.weight(1f)) { open(place) } }
                repeat(PlacesPerRow - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

private const val PlacesPerRow = 3

/** Before typing: who and where, one tap away. */
private fun LazyGridScope.explore(
    people: List<PersonCard>,
    places: List<PlaceHit>,
    placesLoading: Boolean,
    modelInstalled: Boolean,
    meId: Long?,
    openPerson: (Long) -> Unit,
    pick: (PlaceHit) -> Unit,
) {
    val headers = Headers()
    if (people.isNotEmpty()) {
        header(headers, "People")
        full("people") { PeopleRow(people.take(20), meId, openPerson) }
    }
    if (places.isNotEmpty()) {
        header(headers, "Places")
        places(places, pick)
    } else if (placesLoading) {
        header(headers, "Places")
        full("places-loading") {
            Row(Modifier.padding(bottom = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                repeat(PlacesPerRow) {
                    Column(Modifier.weight(1f)) {
                        SkeletonBlock(Modifier.fillMaxWidth().aspectRatio(1f))
                        SkeletonLine(Selects.type.titleMedium, 0.7f, Modifier.padding(top = Space.xs))
                        SkeletonLine(Selects.type.labelMedium, 0.45f)
                    }
                }
            }
        }
    }
    full("hint") {
        Text(
            if (modelInstalled) "Search for what is in a photo, like \"sunset\", \"temple at night\" or \"dog\". Add a name or a place to narrow it: \"Asha beach\"."
            else "Search people, places and trips. Searching inside photos turns on once the text model is downloaded (Settings, Advanced).",
            style = Selects.type.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = if (headers.n == 0) Space.xs else Space.l),
        )
    }
}

/** Faces in one row (the one sideways row on this screen): 64dp, name under each, one line. */
@Composable
private fun PeopleRow(people: List<PersonCard>, meId: Long?, open: (Long) -> Unit) {
    LazyRow(
        Modifier.bleed(),
        contentPadding = PaddingValues(horizontal = Space.Gutter),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        items(people, key = { it.person.id }) { card ->
            Column(
                Modifier.width(Avatar).clip(Corners.Thumb).clickable(role = Role.Button) { open(card.person.id) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                FaceAvatar(card.cover, card.face, Avatar)
                Text(
                    if (card.person.id == meId) "You" else card.person.name,
                    style = Selects.type.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = Space.xs),
                )
            }
        }
    }
}

/**
 * Each place's cover candidates, best first: its newest photo that is not already another tile's
 * cover (a town and the trip it belongs to share photos, and two tiles must not show the same one),
 * then its own photos in order, so a cover that will not load falls back to the next.
 */
private fun coverOrder(places: List<PlaceHit>): Map<String, List<Photo>> {
    val used = HashSet<Long>()
    return places.associate { place ->
        val own = place.photos.take(CoverTries)
        val cover = place.photos.firstOrNull { it.id !in used } ?: place.photos.firstOrNull()
        cover?.let { used += it.id }
        place.name to (listOfNotNull(cover) + own.filter { it.id != cover?.id })
    }
}

/** How many of a place's photos a tile tries before it gives up on a cover. */
private const val CoverTries = 4

@Composable
private fun PlaceCard(place: PlaceHit, candidates: List<Photo>, modifier: Modifier = Modifier, open: () -> Unit) {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val scale = pressScale(source)
    Column(
        modifier
            .graphicsLayerScale(scale)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = open)
    ) {
        PlaceCover(candidates, Modifier.fillMaxWidth().aspectRatio(1f).clip(Corners.Card))
        Text(
            place.name,
            style = Selects.type.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = Space.xs),
        )
        Text("%,d photos".format(place.photos.size), style = Selects.type.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

/**
 * A place's one square cover: the skeleton pulses while it loads, then the first candidate that
 * loads swaps in. If none load, the slot settles to a still placeholder instead of pulsing forever.
 */
@Composable
private fun PlaceCover(candidates: List<Photo>, modifier: Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val loaded by
        androidx.compose.runtime.produceState<Pair<androidx.compose.ui.graphics.ImageBitmap?, Boolean>>(
            candidates.firstNotNullOfOrNull { Images.cached(it, CoverSize) }.let { it to (it != null) },
            candidates,
        ) {
            if (value.first != null) return@produceState
            for (photo in candidates) {
                Images.thumbnail(context, photo, CoverSize)?.let {
                    value = it to true
                    return@produceState
                }
            }
            value = null to true
        }
    val (image, done) = loaded
    Box(modifier) {
        when {
            image != null -> androidx.compose.foundation.Image(image, contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
            done -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh))
            else -> SkeletonBlock(Modifier.fillMaxSize())
        }
    }
}

private const val CoverSize = 384

private fun Modifier.graphicsLayerScale(scale: Float): Modifier =
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }

@Composable
private fun TripResult(album: Album, open: () -> Unit) {
    ListRow(
        album.title,
        Modifier.bleed(),
        subtitle = album.subtitle,
        leading = { RowThumb(album.covers.firstOrNull()) },
        onClick = open,
    )
}

/** Town name to the photos taken there (newest first), from GPS and from trip place names. */
private fun placeIndex(corpus: List<Photo>, albums: List<Album>, placeOf: (Photo) -> String?): Map<String, PlaceHit> {
    val names = HashMap<Long, String?>()
    val byPlace = LinkedHashMap<String, Pair<String, LinkedHashSet<Photo>>>()
    fun add(name: String, photos: Collection<Photo>) {
        val clean = name.removePrefix("Near ").trim()
        if (clean.length < 2) return
        byPlace.getOrPut(clean.lowercase(Locale.ROOT)) { clean to LinkedHashSet() }.second.addAll(photos)
    }
    corpus.forEach { photo ->
        val lat = photo.latitude ?: return@forEach
        val lon = photo.longitude ?: return@forEach
        // Lookups are shared by photos within about a kilometre.
        val cell = (Math.round(lat * 100) shl 32) xor (Math.round(lon * 100) and 0xffffffffL)
        val name = if (cell in names) names[cell] else runCatching { placeOf(photo) }.getOrNull().also { names[cell] = it }
        name?.let { add(it, listOf(photo)) }
    }
    albums.forEach { album -> album.group.place?.split(',', '&', '·')?.forEach { add(it, album.photos) } }
    return byPlace.mapValues { (_, v) -> PlaceHit(v.first, v.second.sortedByDescending { it.taken }) }
}

/** Lowercase names, first names and "me" to person ids. */
private fun nameIndex(people: List<PersonCard>, meId: Long?): Map<String, Set<Long>> {
    val out = HashMap<String, MutableSet<Long>>()
    people.forEach { card -> if (card.person.named) PhotoSearch.nameKeys(card.person.name).forEach { out.getOrPut(it) { LinkedHashSet() } += card.person.id } }
    if (meId != null) out.getOrPut("me") { LinkedHashSet() } += meId
    return out
}

/** One search. [partial] shows people, places and trips at once, before the photos are ranked. */
private suspend fun search(
    context: Context,
    q: String,
    corpus: List<Photo>,
    byId: Map<Long, Photo>,
    places: Map<String, PlaceHit>,
    people: List<PersonCard>,
    names: Map<String, Set<Long>>,
    state: UiState,
    photosOf: (Long) -> List<Photo>,
    partial: (Found) -> Unit,
): Found {
    val parsed = PhotoSearch.parse(q, names, places.keys)
    // Prefixes of three letters or more suggest people and places while typing.
    val words = PhotoSearch.words(q).filter { it.length >= 3 }
    val lower = q.lowercase(Locale.ROOT)

    val peopleHits =
        people.filter { card ->
            card.person.id in parsed.people ||
                (card.person.named && PhotoSearch.words(card.person.name).any { n -> words.any { n.startsWith(it) } })
        }
    val placeHits =
        (parsed.places.mapNotNull { places[it] } +
                places.values.filter { p -> p.name.lowercase(Locale.ROOT).let { name -> name.startsWith(lower) || words.any { name.startsWith(it) } } })
            .distinctBy { it.name }
            .sortedByDescending { it.photos.size }
            .take(10)
    val tripHits =
        state.albums
            .filter { a ->
                val fields = listOfNotNull(a.title, a.group.place, a.group.dateLabel, a.subtitle).map { it.lowercase(Locale.ROOT) }
                fields.any { it.contains(lower) } || parsed.places.any { p -> fields.any { it.contains(p) } }
            }
            .take(12)
    val wordHits =
        withContext(Dispatchers.IO) {
            runCatching {
                    val ids = app.selects.mobile.TextStore(context).use { it.search(q, 60) }
                    if (ids.isEmpty()) emptyList() else app.selects.mobile.PhotoStore(context).use { it.photosById(ids) }.sortedByDescending { it.taken }
                }
                .getOrDefault(emptyList())
        }
    val base = Found(q, peopleHits, placeHits, tripHits, searching = true, words = wordHits)
    partial(base)

    // Photos allowed by the people and places named: all of the people, in any of the places.
    val allowed: List<Photo> =
        withContext(Dispatchers.IO) {
            var set: Set<Long>? = null
            parsed.people.forEach { id ->
                val ids = runCatching { photosOf(id) }.getOrDefault(emptyList()).mapTo(HashSet()) { it.id }
                set = set?.intersect(ids) ?: ids
            }
            if (parsed.places.isNotEmpty()) {
                val inPlaces = parsed.places.flatMap { places[it]?.photos.orEmpty() }.mapTo(HashSet()) { it.id }
                set = set?.intersect(inPlaces) ?: inPlaces
            }
            set?.mapNotNull(byId::get)?.sortedByDescending { it.taken } ?: corpus
        }

    if (parsed.content.isEmpty()) {
        if (!parsed.filtered) return base.copy(searching = false)
        return base.copy(photos = allowed.take(FILTER_LIMIT), photoTotal = allowed.size, searching = false, note = PhotoNote.NONE_FOUND.takeIf { allowed.isEmpty() })
    }
    return try {
        val probes = TextSearch.probes(context, parsed.content) ?: return base.copy(searching = false, note = PhotoNote.NO_MODEL)
        val index = TextSearch.index(context)
        if (index.size == 0) return base.copy(searching = false, note = PhotoNote.NOT_READ)
        val hits = withContext(Dispatchers.Default) { PhotoSearch.rank(index, probes, within = allowed.map { it.id }) }
        val photos = hits.mapNotNull { byId[it.id] }
        base.copy(photos = photos, searching = false, note = PhotoNote.NONE_FOUND.takeIf { photos.isEmpty() })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Log.w("SelectsSearch", "Search failed: ${e.message}")
        base.copy(searching = false, note = PhotoNote.FAILED)
    }
}
