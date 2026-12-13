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
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PersonOff
import androidx.compose.material.icons.outlined.PlayCircle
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
import app.selects.mobile.MergeHint
import app.selects.mobile.PersonCard
import app.selects.mobile.Photo
import app.selects.mobile.UiState
import app.selects.mobile.faces.Face
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassSheet
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.LargeTitle
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.PageIntro
import app.selects.mobile.ui.design.PhotoTile
import app.selects.mobile.ui.design.RowChevron
import app.selects.mobile.ui.design.Chip
import app.selects.mobile.ui.design.RowIcon
import app.selects.mobile.ui.design.SegmentedControl
import app.selects.mobile.ui.design.SheetButtons
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SelectionMark
import app.selects.mobile.ui.design.SelectsButton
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

private val avatars = LruCache<Long, ImageBitmap>(200)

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

/** A round face crop, cut from the photo's thumbnail with some room around the face. */
@Composable
fun FaceAvatar(photo: Photo?, face: Face?, size: Dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var image by remember(face?.id) { mutableStateOf(face?.let { avatars.get(it.id) }) }
    LaunchedEffect(face?.id) {
        if (image != null || photo == null || face == null) return@LaunchedEffect
        val thumb = Images.thumbnail(context, photo, 512) ?: return@LaunchedEffect
        image =
            withContext(Dispatchers.Default) {
                runCatching {
                        val bitmap = thumb.asAndroidBitmap().let { if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it }
                        val side = max(face.w * bitmap.width, face.h * bitmap.height) * 1.6f
                        val cx = (face.x + face.w / 2) * bitmap.width
                        val cy = (face.y + face.h / 2) * bitmap.height
                        val left = (cx - side / 2).roundToInt().coerceIn(0, bitmap.width - 1)
                        val top = (cy - side / 2).roundToInt().coerceIn(0, bitmap.height - 1)
                        val s = min(side.roundToInt(), min(bitmap.width - left, bitmap.height - top)).coerceAtLeast(1)
                        Bitmap.createBitmap(bitmap, left, top, s, s).asImageBitmap().also { avatars.put(face.id, it) }
                    }
                    .getOrNull()
            }
    }
    Box(modifier.size(size).clip(Corners.Pill).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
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
    same: (MergeHint, String?) -> Unit,
    different: (MergeHint) -> Unit,
    markArt: (List<Long>) -> Unit = {},
    keepPeople: (List<Long>) -> Unit = {},
    strangers: (List<Long>) -> Unit = {},
    hide: (List<Long>) -> Unit = {},
    openStrangerPhotos: () -> Unit = {},
    openWithout: () -> Unit = {},
    openWho: () -> Unit = {},
) {
    var merging by remember { mutableStateOf(false) }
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
                                    text = { Text(if (state.mergeHints.isEmpty()) "Merge people" else "Merge people (%,d)".format(state.mergeHints.size)) },
                                    onClick = {
                                        menu = false
                                        merging = true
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
            item(span = { GridItemSpan(maxLineSpan) }, key = "intro") {
                PageIntro(
                    when {
                        !state.peopleLoaded -> "Gathering faces"
                        state.people.isEmpty() -> ""
                        selecting -> "Tap faces to add or remove them."
                        else -> "Tap to name someone. Hold to select."
                    },
                    Modifier.bleed(),
                )
            }
            if (state.peopleLoaded && state.people.isEmpty() && state.hiddenPeople.isEmpty())
                item(span = { GridItemSpan(maxLineSpan) }, key = "empty") {
                    EmptyState(Icons.Outlined.Face, "No faces yet", "They appear once Selects has read your photos.", Modifier.bleed())
                }
            if (me != null && !state.meConfirmed && !selecting)
                item(span = { GridItemSpan(maxLineSpan) }, key = "me") {
                    ListRow(
                        "Is this you?",
                        Modifier.bleed().padding(top = Space.s).animateItem(),
                        subtitle = "Stories are built around you.",
                        leading = { FaceAvatar(me.cover, me.face, AvatarSize.Row) },
                        trailing = { SelectsButton("Yes", { setMe(me.person.id) }, kind = ButtonKind.Secondary, size = ButtonSize.S) },
                    )
                }
            if (state.people.isNotEmpty() && !selecting)
                item(span = { GridItemSpan(maxLineSpan) }, key = "without") {
                    ListRow(
                        "Clear photos without someone",
                        Modifier.bleed().padding(top = Space.xs).animateItem(),
                        subtitle = "Choose who matters, see the rest",
                        leading = { RowIcon(Icons.Outlined.PersonOff) },
                        onClick = openWithout,
                    )
                }
            if (state.people.isNotEmpty() && !selecting)
                item(span = { GridItemSpan(maxLineSpan) }, key = "who") {
                    ListRow(
                        "Name unknown faces",
                        Modifier.bleed().animateItem(),
                        subtitle = "A dozen at a time",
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
    if (merging)
        GlassSheet(onDismiss = { merging = false }, title = "Merge people") {
            Text(
                "After each yes, more like them come next.",
                style = Selects.type.bodyMedium,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = Space.Gutter),
            )
            val hint = state.mergeHints.firstOrNull()
            if (hint != null) SamePersonCard(hint, state.mergeHints.size, state.meId, same, different)
            else
                Text(
                    "No likely matches right now.",
                    style = Selects.type.bodyLarge,
                    color = scheme.onSurface,
                    modifier = Modifier.padding(horizontal = Space.Gutter, vertical = Space.l),
                )
        }
    if (noStrangers)
        AlertDialog(
            onDismissRequest = { noStrangers = false },
            confirmButton = { TextButton(onClick = { noStrangers = false }) { Text("OK") } },
            title = { Text("No stranger photos") },
            text = { Text("Mark people as strangers first (Select multiple, or a person's More menu). Photos with only strangers in them then show up here.") },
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

/**
 * "Same person?" One suggested pair at a time: the two faces side by side, an optional name, and
 * two answers. The next pair fades in after each answer.
 */
@Composable
private fun SamePersonCard(hint: MergeHint, remaining: Int, meId: Long?, same: (MergeHint, String?) -> Unit, different: (MergeHint) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    AnimatedContent(
        targetState = hint,
        transitionSpec = { fadeIn(tween(Motion.StandardMs, easing = Motion.Standard)) togetherWith fadeOut(tween(Motion.StandardMs, easing = Motion.Standard)) },
        contentKey = { it.a.person.id to it.b.person.id },
        label = "same-person",
    ) { h ->
        var name by remember(h.a.person.id, h.b.person.id) { mutableStateOf("") }
        val needsName = !h.a.person.named && !h.b.person.named && h.a.person.id != meId && h.b.person.id != meId
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter)) {
            Row(Modifier.padding(top = Space.l), verticalAlignment = Alignment.CenterVertically) {
                Text("Same person?", style = Selects.type.titleMedium, color = scheme.onSurface, maxLines = 1, modifier = Modifier.weight(1f))
                Text(if (remaining == 1) "Last one" else "%,d to check".format(remaining), style = Selects.type.labelLarge, color = scheme.onSurfaceVariant, maxLines = 1)
            }
            Row(
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(vertical = Space.l),
            ) {
                HintFace(h.a, meId)
                HintFace(h.b, meId)
            }
            if (needsName)
                OutlinedTextField(
                    name,
                    { name = it },
                    singleLine = true,
                    placeholder = { Text("Their name (optional)") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth().padding(bottom = Space.m),
                )
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), modifier = Modifier.fillMaxWidth()) {
                SelectsButton("Different", { different(h) }, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.L)
                SelectsButton("Same person", { same(h, name.takeIf { needsName }) }, Modifier.weight(1f), size = ButtonSize.L)
            }
        }
    }
}

/** "Statues and artwork?": their faces in a row, one tap to move them all out of People. */
@Composable
private fun ArtSection(cards: List<PersonCard>, open: (PersonCard) -> Unit, markArt: (List<Long>) -> Unit, keepPeople: (List<Long>) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier.bleed()) {
        SectionHeader("Statues or art?", count = cards.size, top = Space.l)
        Text(
            "These look like statues or paintings.",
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

@Composable
private fun HintFace(card: PersonCard, meId: Long?) {
    val scheme = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(AvatarSize.Grid + Space.xl)) {
        FaceAvatar(card.cover, card.face, AvatarSize.Grid)
        Text(
            if (card.person.id == meId) "You" else card.person.name,
            style = Selects.type.titleMedium,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = Space.xs),
        )
        Text("%,d photos".format(card.person.photos), style = Selects.type.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1)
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
                actions = { TopBarAction(Icons.Outlined.Edit, "Rename") { renaming = true } },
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
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }, key = "actions") {
                Column(Modifier.padding(bottom = Space.s)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), modifier = Modifier.padding(top = Space.m)) {
                        if (!isMe) SelectsButton("This is me", setMe, kind = ButtonKind.Secondary, size = ButtonSize.S)
                        SelectsButton("Same as…", { merging = true }, kind = ButtonKind.Secondary, size = ButtonSize.S)
                        if (card.person.hidden || card.person.kind != null) SelectsButton("Show again", show, kind = ButtonKind.Secondary, size = ButtonSize.S)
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
                                        text = { Text("Just a stranger") },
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
                                app.selects.mobile.faces.Person.ART -> "Statue or art: left out of picks and stories."
                                app.selects.mobile.faces.Person.STRANGER -> "Marked as a stranger: not in People."
                                else -> "Hidden from People."
                            },
                            style = Selects.type.bodyMedium,
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = Space.s),
                        )
                    if (!isMe && only > 0)
                        ListRow(
                            "Only ${card.person.name}",
                            Modifier.bleed().padding(top = Space.xs),
                            subtitle = "%,d photos with nobody else".format(only),
                            leading = { RowIcon(Icons.Outlined.Person) },
                            onClick = openOnly,
                        )
                    if (photos.size >= app.selects.mobile.Flipbook.FEWEST && card.person.kind == null)
                        ListRow(
                            "Flipbook",
                            Modifier.bleed(),
                            subtitle = if (isMe) "Your face stays still, the years fly by" else "Their face stays still, the years fly by",
                            leading = { RowIcon(Icons.Outlined.PlayCircle) },
                            onClick = openFlipbook,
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
