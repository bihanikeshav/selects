package app.selects.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.outlined.ThumbsUpDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.selects.mobile.Photo
import app.selects.mobile.TasteAnswer
import app.selects.mobile.TasteOutcome
import app.selects.mobile.TasteRound
import app.selects.mobile.TasteRounds
import app.selects.mobile.ml.LearnedTaste
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassActionBar
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassSheet
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.LargeTitle
import app.selects.mobile.ui.design.PhotoTile
import app.selects.mobile.ui.design.PushedPage
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.SheetButtons
import app.selects.mobile.ui.design.SheetText
import app.selects.mobile.ui.design.SkeletonBlock
import app.selects.mobile.ui.design.accentFill
import app.selects.mobile.ui.design.intro
import app.selects.mobile.ui.design.rememberTick
import app.selects.mobile.ui.design.tileRows
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** The progress bar: one 4dp segment per screen, 2dp apart. */
private val ProgressHeight = 4.dp

/** Where a session stands: the screen, and what is tapped on every screen so far. One of these per step, for Undo. */
private data class Step(val index: Int, val liked: Map<Int, Set<Long>>)

/**
 * "Teach it your taste": a few screens of six photos, tap the ones you like, then what the answers
 * changed in Best. Every tap and every Next can be undone. [load] picks the photos; [finish] saves (null: it could not, and the last screen stays)
 * the answers, refits and re-sorts; [keep] saves what was answered when the owner leaves early.
 */
@Composable
fun TasteSession(
    contentPadding: PaddingValues,
    back: () -> Unit,
    load: suspend () -> List<TasteRound>,
    finish: suspend (List<TasteAnswer>) -> TasteOutcome?,
    keep: (List<TasteAnswer>) -> Unit = {},
    /** Forgets the session just answered. */
    putBack: (() -> Unit)? = null,
    open: (List<Photo>, Int) -> Unit = { _, _ -> },
) {
    val scope = rememberCoroutineScope()
    var session by remember { mutableIntStateOf(0) }
    var rounds by remember { mutableStateOf<List<TasteRound>?>(null) }
    var steps by remember { mutableStateOf(listOf(Step(0, emptyMap()))) }
    var outcome by remember { mutableStateOf<TasteOutcome?>(null) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(session) {
        rounds = null
        steps = listOf(Step(0, emptyMap()))
        outcome = null
        rounds = load()
    }
    val now = steps.last()
    val list = rounds
    fun answers(screens: Int) = list.orEmpty().take(screens).mapIndexed { i, r -> TasteAnswer(r, now.liked[i].orEmpty()) }
    val leave = {
        // Screens that were passed count; the one left open counts only if something was tapped.
        val given = answers(now.index + if (now.liked[now.index].isNullOrEmpty()) 0 else 1)
        if (outcome == null && !saving && given.isNotEmpty()) keep(given)
        back()
    }
    BackHandler(onBack = leave)
    val done = outcome
    when {
        done != null -> TasteDoneScreen(
                done,
                contentPadding,
                back,
                again = { session++ },
                putBack =
                    putBack?.let { undo ->
                        {
                            undo()
                            back()
                        }
                    },
                open = open,
            )
        // While loading or saving, the screen's own geometry waits in place: nothing moves when it lands.
        saving -> RoundFrame(contentPadding, leave, "Updating Best", list?.size ?: 0, list?.size ?: 0, null)
        list == null -> RoundFrame(contentPadding, leave, "Finding photos", 0, 0, null)
        list.isEmpty() ->
            GlassScaffold(contentPadding, topBar = { TasteBar(contentPadding, back) }) { inner ->
                EmptyState(
                    Icons.Outlined.ThumbsUpDown,
                    "Nothing to compare yet",
                    "Photos appear once this trip's photos are read.",
                    Modifier.padding(inner),
                    action = "Back",
                    onAction = back,
                )
            }
        else -> {
            val liked = now.liked[now.index].orEmpty()
            TasteRoundScreen(
                list[now.index],
                liked,
                now.index,
                list.size,
                contentPadding,
                leave,
                tap = { id -> steps = steps + now.copy(liked = now.liked + (now.index to if (id in liked) liked - id else liked + id)) },
                undo = if (steps.size > 1) ({ steps = steps.dropLast(1) }) else null,
                next = {
                    if (now.index + 1 < list.size) steps = steps + now.copy(index = now.index + 1)
                    else {
                        saving = true
                        scope.launch {
                            outcome = finish(answers(list.size))
                            saving = false
                        }
                    }
                },
                ahead = list.getOrNull(now.index + 1)?.photos.orEmpty(),
            )
        }
    }
}

@Composable
private fun TasteBar(contentPadding: PaddingValues, back: () -> Unit, title: String = "") {
    GlassTopBar(title.ifEmpty { "Your taste" }, topInset = contentPadding.calculateTopPadding(), scrolledUnder = false, showTitle = true, navigation = back)
}

/** One screen: six whole photos, uncropped so the framing can be judged. Tap the ones you like, hold to see one large. */
@Composable
fun TasteRoundScreen(
    round: TasteRound,
    liked: Set<Long>,
    index: Int,
    total: Int,
    contentPadding: PaddingValues,
    back: () -> Unit,
    tap: (Long) -> Unit,
    undo: (() -> Unit)?,
    next: () -> Unit,
    ahead: List<Photo> = emptyList(),
) {
    // Shown over the session, which would start again if another page were opened on top of it.
    var whole by remember(round) { mutableStateOf<Photo?>(null) }
    val context = LocalContext.current
    // The next screen is decoded while this one is looked at, so it opens sharp.
    LaunchedEffect(round, ahead) { (round.photos + ahead).forEach { Images.full(context, it, CHOICE_PX) } }
    Box(Modifier.fillMaxSize()) {
        RoundFrame(contentPadding, back, "Tap the ones you like", index, total, round, liked, tap, { whole = it }, undo, next)
        whole?.let { p ->
            BackHandler { whole = null }
            // Pinch or double-tap to zoom in on the photo's own detail; one tap closes.
            Box(Modifier.fillMaxSize().background(Color.Black)) { ZoomablePhoto(p, active = true, shared = false, onZoom = {}, onTap = { whole = null }, modifier = Modifier.fillMaxSize()) }
        }
    }
}

/**
 * The fixed frame: question and count on one line, a segmented progress bar, two columns of three
 * slots whose size never depends on the photos, and Undo and Next in the floating action bar.
 * [round] null shows the slots as placeholders.
 */
@Composable
private fun RoundFrame(
    contentPadding: PaddingValues,
    back: () -> Unit,
    heading: String,
    index: Int,
    total: Int,
    round: TasteRound?,
    liked: Set<Long> = emptySet(),
    tap: (Long) -> Unit = {},
    view: (Photo) -> Unit = {},
    undo: (() -> Unit)? = null,
    next: () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    GlassScaffold(
        contentPadding,
        topBar = { TasteBar(contentPadding, back, round?.title.orEmpty()) },
        actionBar = {
            GlassActionBar {
                SelectsButton("Undo", { undo?.invoke() }, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.L, enabled = undo != null)
                SelectsButton(if (liked.isEmpty()) "None of these" else "Next", next, Modifier.weight(1.4f), size = ButtonSize.L, enabled = round != null)
            }
        },
    ) { inner ->
        // The action bar's padding already includes 24dp of air; the slots stop 12dp above it.
        Column(Modifier.fillMaxSize().padding(top = inner.calculateTopPadding(), bottom = inner.calculateBottomPadding() - Space.s)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter), verticalAlignment = Alignment.CenterVertically) {
                Text(heading, style = Selects.type.titleLarge, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (total > 0)
                    Text(
                        "%,d of %,d".format((index + 1).coerceAtMost(total), total),
                        style = Selects.type.labelLarge,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(start = Space.s),
                    )
            }
            SegmentedProgress(index, total, Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.s))
            Column(Modifier.weight(1f).fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.m), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                repeat(TasteRounds.SIZE / 2) { row ->
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                        repeat(2) { col ->
                            val slot = Modifier.weight(1f).fillMaxHeight()
                            val photo = round?.photos?.getOrNull(row * 2 + col)
                            if (photo != null) Choice(photo, photo.id in liked, slot, { tap(photo.id) }, { view(photo) })
                            else if (round == null) SkeletonBlock(slot)
                            else Spacer(slot)
                        }
                    }
                }
            }
        }
    }
}

/** The longest side a photo is decoded to here: more than its slot has on any phone, so it is never stretched. */
private const val CHOICE_PX = 1600

/**
 * The photo itself, not Android's small copy of it, which looks soft at this size and would be
 * judged as blur. The small copy only shows, dimmed, until the photo is decoded.
 */
@Composable
private fun SharpPhoto(photo: Photo) {
    val context = LocalContext.current
    var image by remember(photo.uri) { mutableStateOf(Images.cachedFull(photo, CHOICE_PX)) }
    // A file that cannot be decoded keeps its small copy, shown plainly.
    var failed by remember(photo.uri) { mutableStateOf(false) }
    LaunchedEffect(photo.uri) {
        if (image == null) image = Images.full(context, photo, CHOICE_PX)
        failed = image == null
    }
    val shown = image
    if (shown != null) Image(shown, contentDescription = null, contentScale = ContentScale.Fit, filterQuality = FilterQuality.Medium, modifier = Modifier.fillMaxSize())
    else Thumb(photo, Modifier.fillMaxSize().alpha(if (failed) 1f else 0.5f), size = 720, contentScale = ContentScale.Fit, placeholder = Color.Transparent)
}

/** A photo to like or pass over: shown whole in its slot, with a ring and a tick once liked. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Choice(photo: Photo, liked: Boolean, modifier: Modifier, onClick: () -> Unit, onView: () -> Unit) {
    val tick = rememberTick()
    val ring = Selects.accent.fill
    Box(
        modifier
            .clip(Corners.Card)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .combinedClickable(
                role = Role.Checkbox,
                onClickLabel = if (liked) "Take back" else "Like this photo",
                onClick = {
                    tick(!liked)
                    onClick()
                },
                onLongClickLabel = "View large",
                onLongClick = onView,
            )
            .semantics { selected = liked }
    ) {
        SharpPhoto(photo)
        if (liked) {
            Box(Modifier.fillMaxSize().border(3.dp, ring, Corners.Card))
            Box(Modifier.align(Alignment.TopEnd).padding(Space.xs).size(32.dp).accentFill(Corners.Pill), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Check, contentDescription = null, tint = Selects.accent.onFill, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/** One 4dp segment per screen: answered = ink, current = half ink, still to come = hairline. */
@Composable
private fun SegmentedProgress(index: Int, total: Int, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().height(ProgressHeight), horizontalArrangement = Arrangement.spacedBy(Space.Grid)) {
        if (total <= 0) Box(Modifier.fillMaxSize().clip(Corners.Pill).background(scheme.outlineVariant))
        else
            repeat(total) { i ->
                val color =
                    when {
                        i < index -> scheme.onSurface
                        i == index -> scheme.onSurface.copy(alpha = 0.4f)
                        else -> scheme.outlineVariant
                    }
                Box(Modifier.weight(1f).fillMaxHeight().clip(Corners.Pill).background(color))
            }
    }
}

/**
 * Every photo the taste is learned from, as a grid to prune: tap the ones that are not your taste
 * any more and take them off. The photos themselves are never touched. [remove] refits without
 * them; [undo] brings the last removal back.
 */
@Composable
fun LikedScreen(
    photos: List<Photo>?,
    contentPadding: PaddingValues,
    back: () -> Unit,
    open: (List<Photo>, Int) -> Unit,
    remove: (Set<Long>) -> Unit,
    undo: (() -> Unit)?,
    clear: () -> Unit,
    teach: () -> Unit,
) {
    var picked by remember { mutableStateOf(setOf<Long>()) }
    var confirm by remember { mutableStateOf(false) }
    val list = photos.orEmpty()
    val chosen = picked.intersect(list.mapTo(HashSet()) { it.id })
    BackHandler(chosen.isNotEmpty()) { picked = emptySet() }
    PushedPage(
        "Photos you like",
        contentPadding,
        back,
        actionBar = {
            GlassActionBar {
                if (chosen.isNotEmpty())
                    SelectsButton(
                        "Not my taste · %,d".format(chosen.size),
                        {
                            remove(chosen)
                            picked = emptySet()
                        },
                        Modifier.weight(1f),
                        size = ButtonSize.L,
                    )
                else {
                    SelectsButton("Undo", { undo?.invoke() }, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.L, enabled = undo != null)
                    SelectsButton("Add more", teach, Modifier.weight(1f), size = ButtonSize.L)
                }
            }
        },
    ) {
        intro("Best is learned from these. Tap any that aren't your taste.")
        if (photos == null) return@PushedPage
        if (list.isEmpty()) {
            item(key = "empty") { EmptyState(Icons.Outlined.ThumbUp, "No photos yet", "Photos you like while teaching it, or add to Best, show up here.") }
            return@PushedPage
        }
        item(key = "head") { SectionHeader("Photos", count = list.size, action = "Clear all", onAction = { confirm = true }, top = Space.l) }
        tileRows(list, { it.id }, captioned = false, columns = 3) { photo ->
            val on = photo.id in chosen
            PhotoTile(
                photo,
                Modifier.fillMaxWidth(),
                selected = on,
                onClick = { picked = if (on) picked - photo.id else picked + photo.id },
                onLongClick = { open(list, list.indexOf(photo)) },
            )
        }
    }
    if (confirm) ClearTasteSheet({ confirm = false }, clear)
}

/** Asked before the taste is forgotten. */
@Composable
fun ClearTasteSheet(dismiss: () -> Unit, clear: () -> Unit) {
    GlassSheet(onDismiss = dismiss, title = "Clear your taste?") {
        SheetText("Best goes back to its usual picks. Your photos and anything you added to Best stay.")
        SheetButtons("Cancel", dismiss, "Clear") {
            dismiss()
            clear()
        }
    }
}

/** What the app makes of the owner's likes so far, in one line. */
internal fun tasteLine(outcome: TasteOutcome): String {
    val likes = (LearnedTaste.MIN_LABELS - outcome.answers + 1) / 2
    val proof = outcome.proof
    return when {
        outcome.answers < LearnedTaste.MIN_LABELS -> "About %,d more like%s and it can start to help.".format(likes, if (likes == 1) "" else "s")
        proof == null || outcome.weight <= 0.0 -> "Your likes don't follow one line yet, so Best is left alone."
        else -> "It now guesses %d in 10 of your choices. The better it guesses, the more it counts.".format((10.0 * proof.right / proof.asked).roundToInt())
    }
}

/**
 * After a session: what the app learned, and the photos it would now pick differently, trip by trip.
 * [putBack] forgets this session's answers, and Best is as it was.
 */
@Composable
fun TasteDoneScreen(
    outcome: TasteOutcome,
    contentPadding: PaddingValues,
    back: () -> Unit,
    again: () -> Unit,
    putBack: (() -> Unit)? = null,
    open: (List<Photo>, Int) -> Unit = { _, _ -> },
) {
    val scheme = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    val titlePx = with(LocalDensity.current) { LargeTitleBlock.toPx() }
    val swapped = outcome.swapped
    val title = if (swapped == 0) "Best stays the same" else "%,d photo%s swapped".format(swapped, if (swapped == 1) "" else "s")
    GlassScaffold(
        contentPadding,
        topBar = { GlassTopBar(title, topInset = contentPadding.calculateTopPadding(), scrolledUnder = scroll.value > 0, showTitle = scroll.value > titlePx, navigation = back) },
        actionBar = {
            GlassActionBar {
                if (swapped > 0 && putBack != null) SelectsButton("Put back", putBack, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.L)
                else SelectsButton("Teach more", again, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.L)
                SelectsButton(if (swapped > 0) "Keep" else "Done", back, Modifier.weight(1f), size = ButtonSize.L)
            }
        },
    ) { inner ->
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(inner)) {
            LargeTitle(title)
            Text(
                tasteLine(outcome),
                style = Selects.type.bodyLarge,
                color = scheme.onSurface,
                modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.xxs),
            )
            if (swapped > 0)
                Text(
                    "Best in these trips, after your likes. No photo is deleted, and what you added yourself stays.",
                    style = Selects.type.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.xxs),
                )
            outcome.changes.forEach { c ->
                SectionHeader(c.title)
                if (c.added.isNotEmpty()) Moved("Now in Best", c.added, open)
                if (c.removed.isNotEmpty()) Moved("No longer in Best", c.removed, open)
            }
        }
    }
}

/** The large title's block (32dp line + 4dp above and below): past it, the small title takes over. */
private val LargeTitleBlock = 40.dp

/** Photos that moved, four to a row in fixed 4:5 slots (no second carousel on the page). */
@Composable
private fun Moved(title: String, photos: List<Photo>, open: (List<Photo>, Int) -> Unit) {
    Text(
        "%s · %,d".format(title, photos.size),
        style = Selects.type.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.xs, bottom = Space.xs),
    )
    Column(Modifier.padding(horizontal = Space.Gutter), verticalArrangement = Arrangement.spacedBy(Space.Related)) {
        photos.chunked(4).forEachIndexed { r, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(Space.Related)) {
                row.forEachIndexed { c, p ->
                    PhotoTile(p, Modifier.weight(1f), aspect = 4f / 5f, shape = Corners.Card, sharp = true, onClick = { open(photos, r * 4 + c) })
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
