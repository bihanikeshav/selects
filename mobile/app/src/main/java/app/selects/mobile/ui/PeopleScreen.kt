package app.selects.mobile.ui

import android.graphics.Bitmap
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PersonOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.selects.mobile.PersonCard
import app.selects.mobile.Photo
import app.selects.mobile.UiState
import app.selects.mobile.faces.Face
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.Chip
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassSheet
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.LargeTitle
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.LoadingState
import app.selects.mobile.ui.design.PageIntro
import app.selects.mobile.ui.design.PhotoTile
import app.selects.mobile.ui.design.RowChevron
import app.selects.mobile.ui.design.RowIcon
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SegmentedControl
import app.selects.mobile.ui.design.SelectionMark
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.SheetButtons
import app.selects.mobile.ui.design.SkeletonBlock
import app.selects.mobile.ui.design.SkeletonLine
import app.selects.mobile.ui.design.TopBarAction
import app.selects.mobile.ui.design.TopBarHeight
import app.selects.mobile.ui.design.bleed
import app.selects.mobile.ui.design.scrolledPast
import app.selects.mobile.ui.design.scrolledUnder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val avatars =
    object : LruCache<Long, ImageBitmap>(200) {
        // Without its picture a face has to be cut again.
        override fun entryRemoved(evicted: Boolean, key: Long, old: ImageBitmap, new: ImageBitmap?) {
            if (new == null) sharpest.remove(key)
        }
    }

/** The size each face was last cut from its photo for, while it is in [avatars]: one that is small there too is not tried again. */
private val sharpest = LruCache<Long, Int>(2000)

/** Face sizes: one per context, never in between. */
private object AvatarSize {
    /** A person in the People grid: four to a row. */
    val Grid = 72.dp
    /** A person's own page. */
    val Header = 72.dp
    /** A strip of faces (statues, pickers). */
    val Strip = 56.dp
    /** A list row's leading face. */
    val Row = 48.dp
}

/**
 * Where a face's round picture is cut, in a picture [w] by [h]: the face in the middle, with some
 * room around it. Near the edge of the photo there is less room; only then is the square moved
 * inwards. [close]: hardly any room, so that somebody beside them is not in it too.
 */
internal fun faceSquare(face: Face, w: Int, h: Int, close: Boolean = false): android.graphics.Rect {
    val x = (face.x + face.w / 2) * w
    val y = (face.y + face.h / 2) * h
    val long = max(face.w * w, face.h * h)
    val least = long * 1.1f
    val room = 2 * min(min(x, w - x), min(y, h - y))
    val side = min(room, long * if (close) 1.2f else 1.6f).coerceAtLeast(least).roundToInt().coerceIn(1, min(w, h))
    val left = (x - side / 2f).roundToInt().coerceIn(0, w - side)
    val top = (y - side / 2f).roundToInt().coerceIn(0, h - side)
    return android.graphics.Rect(left, top, left + side, top + side)
}

/**
 * A round face crop with some room around the face. The photo's thumbnail shows at once; a face too
 * small in it is then cut from the photo itself, or it would be a blur nobody can name.
 */
@Composable
fun FaceAvatar(photo: Photo?, face: Face?, size: Dp, modifier: Modifier = Modifier, close: Boolean = false, shape: androidx.compose.ui.graphics.Shape = Corners.Pill) {
    val context = LocalContext.current
    val wanted = with(androidx.compose.ui.platform.LocalDensity.current) { size.roundToPx() }
    // One cache for both cuts of a face.
    val key = face?.let { it.id * 2 + if (close) 1 else 0 } ?: -1L
    var image by remember(key) { mutableStateOf(if (face == null) null else avatars.get(key)) }
    LaunchedEffect(key, wanted) {
        if (photo == null || face == null) return@LaunchedEffect
        if (image == null)
            image =
                Images.thumbnail(context, photo, 512)?.let { thumb ->
                    withContext(Dispatchers.Default) {
                        runCatching {
                                val bitmap = thumb.asAndroidBitmap().let { if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it }
                                val at = faceSquare(face, bitmap.width, bitmap.height, close)
                                Bitmap.createBitmap(bitmap, at.left, at.top, at.width(), at.height()).asImageBitmap()
                            }
                            .getOrNull()
                    }
                }
        if ((image?.width ?: 0) < wanted * 3 / 4 && sharpest.get(key).let { it == null || it < wanted })
            Images.part(context, photo, wanted) { w, h -> faceSquare(face, w, h, close) }?.let { sharp ->
                sharpest.put(key, wanted)
                if (sharp.width > (image?.width ?: 0)) image = sharp
            }
        image?.let { avatars.put(key, it) }
    }
    Box(modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        image?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

/** Everyone found in the photos. The owner is asked once which one is them. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PeopleScreen(
    state: UiState,
    contentPadding: PaddingValues,
    back: (() -> Unit)?,
    open: (PersonCard) -> Unit,
    setMe: (Long) -> Unit,
    markArt: (List<Long>) -> Unit = {},
    keepPeople: (List<Long>) -> Unit = {},
    strangers: (List<Long>) -> Unit = {},
    hide: (List<Long>) -> Unit = {},
    openStrangerPhotos: () -> Unit = {},
    openWithout: () -> Unit = {},
    openWho: () -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    val me = state.people.firstOrNull { it.person.id == state.meId }
    var showHidden by remember { mutableStateOf(false) }
    var noStrangers by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptyList<Long>()) }
    fun done() {
        selecting = false
        selected = emptyList()
    }
    BackHandler(selecting) { done() }
    val grid = rememberLazyGridState()
    val title = if (selecting) (if (selected.isEmpty()) "Select people" else "%,d selected".format(selected.size)) else "People"
    val scheme = MaterialTheme.colorScheme

    // Selection actions ride in the top bar: the bottom keeps its one floating element (the tab bar).
    GlassScaffold(
        contentPadding,
        largeTitle = back == null,
        topBar = {
            GlassTopBar(
                title,
                topInset = contentPadding.calculateTopPadding(),
                scrolledUnder = grid.scrolledUnder(),
                showTitle = grid.scrolledPast(0, contentPadding.calculateTopPadding() + TopBarHeight),
                navigation = if (selecting) ({ done() }) else back,
                navigationIcon = if (selecting) Icons.Outlined.Close else Icons.AutoMirrored.Outlined.ArrowBack,
                navigationLabel = if (selecting) "Cancel" else "Back",
                actions = {
                    if (selecting) {
                        val ids = selected
                        SelectsButton("Hide", { hide(ids); done() }, kind = ButtonKind.Tertiary, size = ButtonSize.S, enabled = ids.isNotEmpty())
                        SelectsButton("Strangers", { strangers(ids); done() }, kind = ButtonKind.Tertiary, size = ButtonSize.S, enabled = ids.isNotEmpty())
                    } else if (state.people.isNotEmpty())
                        Box {
                            TopBarAction(Icons.Outlined.MoreVert, "More") { menu = true }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text("Merge people") },
                                    onClick = {
                                        menu = false
                                        openWho()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Select multiple") },
                                    onClick = {
                                        menu = false
                                        selecting = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(if (state.strangerPhotos.isEmpty()) "Stranger photos" else "Stranger photos (%,d)".format(state.strangerPhotos.size)) },
                                    onClick = {
                                        menu = false
                                        if (state.strangerPhotos.isEmpty()) noStrangers = true else openStrangerPhotos()
                                    },
                                )
                            }
                        }
                },
            )
        },
    ) { inner ->
        // Four faces to a row, left-aligned so a short last row keeps the same rhythm.
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            state = grid,
            contentPadding = PaddingValues(start = Space.Gutter, end = Space.Gutter, top = inner.calculateTopPadding(), bottom = inner.calculateBottomPadding()),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "title") { LargeTitle(title, Modifier.bleed()) }
            if (!state.peopleLoaded) item(span = { GridItemSpan(maxLineSpan) }, key = "loading") { LoadingState("Loading people", Modifier.bleed()) }
            else if (state.people.isNotEmpty() || state.hiddenPeople.isNotEmpty())
            item(span = { GridItemSpan(maxLineSpan) }, key = "intro") {
                PageIntro(
                    when {
                        state.people.isEmpty() -> ""
                        selecting -> "Tap faces to add or remove them."
                        else -> "Tap to name someone. Hold to select."
                    },
                    Modifier.bleed(),
                )
            }
            if (state.peopleLoaded && state.people.isEmpty() && state.hiddenPeople.isEmpty())
                item(span = { GridItemSpan(maxLineSpan) }, key = "empty") {
                    EmptyState(Icons.Outlined.Face, "No faces yet", "Faces are listed after your photos are analysed.", Modifier.bleed())
                }
            if (me != null && !state.meConfirmed && !selecting)
                item(span = { GridItemSpan(maxLineSpan) }, key = "me") {
                    ListRow(
                        "Is this you?",
                        Modifier.bleed().padding(top = Space.s).animateItem(),
                        subtitle = "Used for stories and picks.",
                        leading = { FaceAvatar(me.cover, me.face, AvatarSize.Row) },
                        trailing = { SelectsButton("Yes", { setMe(me.person.id) }, kind = ButtonKind.Secondary, size = ButtonSize.S) },
                    )
                }
            if (state.people.isNotEmpty() && !selecting)
                item(span = { GridItemSpan(maxLineSpan) }, key = "without") {
                    ListRow(
                        "Clear photos without someone",
                        Modifier.bleed().padding(top = Space.xs).animateItem(),
                        subtitle = "Choose who to keep photos of",
                        leading = { RowIcon(Icons.Outlined.PersonOff) },
                        onClick = openWithout,
                    )
                }
            val questions = state.doubts.values.sum()
            if (questions > 0 && !selecting)
                item(span = { GridItemSpan(maxLineSpan) }, key = "who") {
                    ListRow(
                        "Match faces",
                        Modifier.bleed().animateItem(),
                        subtitle = if (questions == 1) "1 question" else "%,d questions".format(questions),
                        leading = { RowIcon(Icons.Outlined.Face) },
                        onClick = openWho,
                    )
                }
            if (state.artHints.isNotEmpty() && !selecting)
                item(span = { GridItemSpan(maxLineSpan) }, key = "art") { ArtSection(state.artHints, open, markArt, keepPeople, Modifier.animateItem()) }
            if (state.people.isNotEmpty() || !state.peopleLoaded)
                item(span = { GridItemSpan(maxLineSpan) }, key = "everyone") {
                    SectionHeader("Everyone", Modifier.bleed(), count = state.people.size.takeIf { state.peopleLoaded }, top = Space.l)
                }
            if (!state.peopleLoaded)
                items(12, key = { "placeholder$it" }) {
                    Column(Modifier.padding(bottom = Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
                        SkeletonBlock(Modifier.size(AvatarSize.Grid), Corners.Pill)
                        SkeletonLine(Selects.type.labelLarge, 0.6f, Modifier.padding(top = Space.xs))
                        SkeletonLine(Selects.type.labelMedium, 0.4f)
                    }
                }
            items(state.people, key = { it.person.id }) { card ->
                val id = card.person.id
                val picked = id in selected
                fun toggle() {
                    selected = if (picked) selected - id else selected + id
                }
                val isMe = id == state.meId
                PersonCell(
                    card,
                    name = if (isMe) (if (state.meConfirmed) "You" else "You?") else card.person.name,
                    detail = "%,d photos".format(card.person.photos),
                    picked = picked,
                    dimmed = selecting && !picked,
                    modifier =
                        Modifier.animateItem()
                            .combinedClickable(
                                onClick = { if (selecting) toggle() else open(card) },
                                onLongClick = {
                                    selecting = true
                                    toggle()
                                },
                            ),
                )
            }
            if (state.hiddenPeople.isNotEmpty() && !selecting) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "hidden-head") {
                    SectionHeader(
                        "Hidden",
                        Modifier.bleed(),
                        count = state.hiddenPeople.size,
                        action = if (showHidden) "Close" else "Show",
                        onAction = { showHidden = !showHidden },
                        top = Space.s,
                        link = true,
                    )
                }
                if (showHidden)
                    items(state.hiddenPeople, key = { "h" + it.person.id }) { card ->
                        PersonCell(
                            card,
                            name = if (card.person.id == state.meId) "You" else card.person.name,
                            detail =
                                when (card.person.kind) {
                                    app.selects.mobile.faces.Person.ART -> "Statue or art"
                                    app.selects.mobile.faces.Person.STRANGER -> "Stranger"
                                    else -> "Hidden"
                                },
                            picked = false,
                            dimmed = true,
                            modifier = Modifier.animateItem().clickable { open(card) },
                        )
                    }
            }
        }
    }
    if (noStrangers)
        AlertDialog(
            onDismissRequest = { noStrangers = false },
            confirmButton = { TextButton(onClick = { noStrangers = false }) { Text("OK") } },
            title = { Text("No stranger photos") },
            text = { Text("Mark people as strangers first. Photos that show only strangers are then listed here.") },
        )
}

/** One person in the grid: a fixed 88dp face, one line of name, one line of detail. */
@Composable
private fun PersonCell(card: PersonCard, name: String, detail: String, picked: Boolean, dimmed: Boolean, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier.padding(bottom = Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            FaceAvatar(
                card.cover,
                card.face,
                AvatarSize.Grid,
                Modifier.then(if (picked) Modifier.border(3.dp, scheme.primary, Corners.Pill) else Modifier).alpha(if (dimmed) 0.55f else 1f),
            )
            if (picked) SelectionMark(Modifier.align(Alignment.TopEnd))
        }
        Text(
            name,
            style = Selects.type.labelLarge,
            color = if (dimmed && !picked) scheme.onSurfaceVariant else scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = Space.xs),
        )
        Text(detail, style = Selects.type.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

/** "Statues and artwork?": their faces in a row, one tap to move them all out of People. */
@Composable
private fun ArtSection(cards: List<PersonCard>, open: (PersonCard) -> Unit, markArt: (List<Long>) -> Unit, keepPeople: (List<Long>) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier.bleed()) {
        SectionHeader("Statues or art?", count = cards.size, top = Space.l)
        Text(
            "These may be statues or paintings.",
            style = Selects.type.bodyMedium,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = Space.Gutter),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = Space.Gutter),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            modifier = Modifier.padding(vertical = Space.s),
        ) {
            items(cards.size, key = { cards[it].person.id }) { i ->
                Column(
                    Modifier.width(AvatarSize.Strip + Space.xs).clip(Corners.Thumb).clickable(role = Role.Button) { open(cards[i]) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    FaceAvatar(cards[i].cover, cards[i].face, AvatarSize.Strip)
                    Text(cards[i].person.name, style = Selects.type.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = Space.xxs))
                }
            }
        }
        Row(Modifier.padding(horizontal = Space.Gutter), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            SelectsButton("Move out", { markArt(cards.map { it.person.id }) }, kind = ButtonKind.Secondary, size = ButtonSize.M)
            SelectsButton("They're people", { keepPeople(cards.map { it.person.id }) }, kind = ButtonKind.Tertiary, size = ButtonSize.M)
        }
    }
}

/** One person: their photos, and the few things the owner can say about them. */
@Composable
fun PersonScreen(
    card: PersonCard,
    state: UiState,
    contentPadding: PaddingValues,
    photos: List<Photo>,
    back: () -> Unit,
    open: (List<Photo>, Int) -> Unit,
    rename: (String?) -> Unit,
    setMe: () -> Unit,
    merge: (Long) -> Unit,
    hide: () -> Unit,
    show: () -> Unit,
    mark: (String) -> Unit,
    only: Int,
    openOnly: () -> Unit,
    /** Of [photos], the ones the owner is in too. */
    together: Set<Long> = emptySet(),
    /** Photos of them (and of the owner, when true), best first. */
    best: suspend (List<Photo>, Boolean) -> List<Photo> = { list, _ -> list },
    setCover: (Photo) -> Unit = {},
    openFlipbook: () -> Unit = {},
    /** The faces that may be theirs, to say which are. Only offered when there are some. */
    findMore: (() -> Unit)? = null,
) {
    var sort by rememberSaveable(card.person.id) { mutableIntStateOf(0) }
    var withMe by rememberSaveable(card.person.id) { mutableStateOf(false) }
    val some = remember(photos, together, withMe) { if (withMe) photos.filter { it.id in together } else photos }
    var ranked by remember(some) { mutableStateOf<List<Photo>?>(null) }
    LaunchedEffect(some, sort) { if (sort == 1 && ranked == null) ranked = best(some, withMe) }
    // Until the best are worked out, the order stays as it was.
    val listed = if (sort == 1) ranked ?: some else some
    var covering by remember { mutableStateOf<Photo?>(null) }
    var renaming by remember { mutableStateOf(false) }
    var merging by remember { mutableStateOf(false) }
    var columns by remember { mutableIntStateOf(4) }
    val pinch = rememberPinchFeedback()
    val isMe = card.person.id == state.meId && state.meConfirmed
    val name = if (isMe) "You" else card.person.name
    val settled = isMe || card.person.named
    val away = card.person.hidden || card.person.kind != null
    val grid = rememberLazyGridState()
    val scheme = MaterialTheme.colorScheme
    GlassScaffold(
        contentPadding,
        topBar = {
            GlassTopBar(
                name,
                topInset = contentPadding.calculateTopPadding(),
                scrolledUnder = grid.scrolledUnder(),
                showTitle = grid.scrolledPast(0, contentPadding.calculateTopPadding() + TopBarHeight),
                navigation = back,
                actions = {
                    TopBarAction(Icons.Outlined.Edit, "Rename") { renaming = true }
                    // Seldom needed once it is clear who this is.
                    if (settled)
                        Box {
                            var menu by remember { mutableStateOf(false) }
                            TopBarAction(Icons.Outlined.MoreVert, "More") { menu = true }
                            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                                @Composable
                                fun entry(text: String, action: () -> Unit) =
                                    DropdownMenuItem(
                                        text = { Text(text) },
                                        onClick = {
                                            menu = false
                                            action()
                                        },
                                    )
                                if (!isMe) entry("This is me", setMe)
                                entry("Same as…") { merging = true }
                                if (!away) {
                                    entry("Statue or artwork") { mark(app.selects.mobile.faces.Person.ART) }
                                    entry("Stranger") { mark(app.selects.mobile.faces.Person.STRANGER) }
                                    entry("Hide", hide)
                                }
                            }
                        }
                },
            )
        },
    ) { inner ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = grid,
            contentPadding = PaddingValues(start = Space.Gutter, end = Space.Gutter, top = inner.calculateTopPadding(), bottom = inner.calculateBottomPadding()),
            horizontalArrangement = Arrangement.spacedBy(Space.Grid),
            verticalArrangement = Arrangement.spacedBy(Space.Grid),
            modifier = Modifier.fillMaxSize().pinchColumns(columns, pinch) { columns = it },
        ) {
            // The face and name are item 0: the bar's small title appears once they have gone under it.
            item(span = { GridItemSpan(maxLineSpan) }, key = "head") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FaceAvatar(card.cover, card.face, AvatarSize.Header)
                    Column(Modifier.weight(1f).padding(start = Space.m)) {
                        Text(name, style = Selects.type.headlineMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("%,d photos".format(photos.size), style = Selects.type.numeric(Selects.type.bodyMedium), color = scheme.onSurfaceVariant, maxLines = 1)
                        val alone = !isMe && only > 0
                        val flips = photos.size >= app.selects.mobile.Flipbook.FEWEST && card.person.kind == null
                        if (alone || flips)
                            FlowRow(Modifier.padding(top = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                                if (flips) SelectsButton("Flipbook", openFlipbook, kind = ButtonKind.Secondary, size = ButtonSize.S)
                                if (alone) SelectsButton("Only them", openOnly, kind = ButtonKind.Secondary, size = ButtonSize.S)
                            }
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }, key = "actions") {
                Column(Modifier.padding(bottom = Space.s)) {
                    if (!settled || away) Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), modifier = Modifier.padding(top = Space.m)) {
                        if (!settled) SelectsButton("This is me", setMe, kind = ButtonKind.Secondary, size = ButtonSize.S)
                        if (!settled) SelectsButton("Same as…", { merging = true }, kind = ButtonKind.Secondary, size = ButtonSize.S)
                        if (away) SelectsButton("Show again", show, kind = ButtonKind.Secondary, size = ButtonSize.S)
                        else
                            Box {
                                var menu by remember { mutableStateOf(false) }
                                SelectsButton("More", { menu = true }, kind = ButtonKind.Secondary, size = ButtonSize.S)
                                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                                    DropdownMenuItem(
                                        text = { Text("Statue or artwork") },
                                        onClick = {
                                            menu = false
                                            mark(app.selects.mobile.faces.Person.ART)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Stranger") },
                                        onClick = {
                                            menu = false
                                            mark(app.selects.mobile.faces.Person.STRANGER)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Hide") },
                                        onClick = {
                                            menu = false
                                            hide()
                                        },
                                    )
                                }
                            }
                    }
                    if (card.person.kind != null || card.person.hidden)
                        Text(
                            when (card.person.kind) {
                                app.selects.mobile.faces.Person.ART -> "Statue or art. Not used in picks or stories."
                                app.selects.mobile.faces.Person.STRANGER -> "Stranger. Not listed in People."
                                else -> "Hidden. Not listed in People."
                            },
                            style = Selects.type.bodyMedium,
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = Space.s),
                        )
                    val doubts = state.doubts[card.person.id] ?: 0
                    if (findMore != null && doubts > 0 && (isMe || card.person.named) && card.person.kind == null && !card.person.hidden)
                        ListRow(
                            if (isMe) "Find more of you" else "Find more of ${card.person.name}",
                            Modifier.bleed().padding(top = Space.xs),
                            subtitle = if (doubts == 1) "1 question" else "%,d questions".format(doubts),
                            leading = { RowIcon(Icons.Outlined.Face) },
                            onClick = findMore,
                        )
                    Row(Modifier.fillMaxWidth().padding(top = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalAlignment = Alignment.CenterVertically) {
                        SegmentedControl(listOf("By date", "Best first"), sort, { sort = it }, Modifier.weight(1f))
                        if (!isMe && together.isNotEmpty()) Chip("With you", withMe, { withMe = !withMe })
                    }
                    Text(
                        "Hold a photo to make it the cover.",
                        style = Selects.type.bodyMedium,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = Space.s),
                    )
                }
            }
            items(listed.size, key = { listed[it].id }) { i ->
                PhotoTile(
                    listed[i],
                    Modifier.animateItem().pinchTile(pinch),
                    photoModifier = Modifier.sharedPhoto(listed[i].id),
                    onClick = { open(listed, i) },
                    onLongClick = { covering = listed[i] },
                )
            }
        }
    }
    covering?.let { photo ->
        GlassSheet(onDismiss = { covering = null }, title = if (isMe) "Use as your cover?" else "Use as the cover?") {
            PhotoTile(photo, Modifier.padding(horizontal = Space.Gutter, vertical = Space.s).size(160.dp))
            SheetButtons("Cancel", { covering = null }, "Use this photo") {
                covering = null
                setCover(photo)
            }
        }
    }
    if (renaming) {
        var text by remember { mutableStateOf(if (card.person.named) card.person.name else "") }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Name") },
            text = { OutlinedTextField(text, { text = it }, singleLine = true, placeholder = { Text(card.person.name) }) },
            confirmButton = {
                TextButton(
                    onClick = {
                        rename(text)
                        renaming = false
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
    if (merging)
        GlassSheet(onDismiss = { merging = false }, title = "Same person as") {
            LazyVerticalGrid(
                GridCells.Fixed(4),
                contentPadding = PaddingValues(horizontal = Space.Gutter, vertical = Space.s),
                verticalArrangement = Arrangement.spacedBy(Space.m),
                horizontalArrangement = Arrangement.spacedBy(Space.xs),
                modifier = Modifier.heightIn(max = 420.dp),
            ) {
                items(state.people.filter { it.person.id != card.person.id }, key = { it.person.id }) { other ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier =
                            Modifier.clip(Corners.Thumb).clickable(role = Role.Button) {
                                merge(other.person.id)
                                merging = false
                            },
                    ) {
                        FaceAvatar(other.cover, other.face, AvatarSize.Strip)
                        Text(
                            if (other.person.id == state.meId) "You" else other.person.name,
                            style = Selects.type.labelMedium,
                            color = scheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = Space.xxs),
                        )
                    }
                }
            }
        }
}
