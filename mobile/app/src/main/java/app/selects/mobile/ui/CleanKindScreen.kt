package app.selects.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.selects.mobile.Cleanup
import app.selects.mobile.CleanupGroup
import app.selects.mobile.Photo
import app.selects.mobile.PhotoSignals
import app.selects.mobile.TripSpan
import app.selects.mobile.formatBytes
import app.selects.mobile.ui.design.Badge
import app.selects.mobile.ui.design.BadgeTone
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.CheckTone
import app.selects.mobile.ui.design.Flush
import app.selects.mobile.ui.design.PushedPage
import app.selects.mobile.ui.design.SheetButtons
import app.selects.mobile.ui.design.SheetText
import app.selects.mobile.ui.design.CountingActionBar
import androidx.activity.compose.BackHandler
import app.selects.mobile.ui.design.TileCaption
import app.selects.mobile.ui.design.TileCheck
import app.selects.mobile.ui.design.intro
import app.selects.mobile.ui.design.tileRows
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassSheet
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.PhotoTile
import app.selects.mobile.ui.design.RowThumb
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SelectsButton

/** Android takes this many in one trash request; more are cleared in a second round. */
internal const val TRASH_BATCH = 500

/** One set's photos with the one the owner keeps first ([keeperOf] holds the owner's own choices). */
private fun ordered(set: CleanupGroup, keeperOf: Map<String, Long>): Pair<Photo, List<Photo>>? {
    val everyone = listOfNotNull(set.keeper) + set.candidates
    val chosen = keeperOf[setKey(set)]?.let { id -> everyone.firstOrNull { it.id == id } } ?: set.keeper ?: return null
    return chosen to everyone.filter { it.id != chosen.id }
}

private fun setKey(set: CleanupGroup) = "s" + (set.keeper?.id ?: set.candidates.first().id)

private fun plural(n: Int, one: String, many: String) = if (n == 1) one else many

/**
 * One kind of clutter on its own page. Keep-first: nothing starts ticked except exact copies.
 * Bursts, retakes and a trip's extra takes are stacks with keep-the-best ([TakeStacksScreen]).
 * Every photo says why it is here. What will go is shown at full size with a red check, never dimmed, and unticking
 * one remembers it: it is not suggested again. Before Android's own prompt comes a last look at the
 * ones that most looked like keepers.
 */
@Composable
fun CleanKindScreen(
    kind: String,
    groups: List<CleanupGroup>,
    contentPadding: PaddingValues,
    back: () -> Unit,
    open: (List<Photo>, Int) -> Unit,
    clear: (Set<Long>) -> Unit,
    /** The pile ordered by likeness to a photo; null when that photo has not been read yet. */
    likeThis: (suspend (Photo, List<Photo>) -> List<Pair<Photo, Float>>?)? = null,
    spare: ((Photo, Set<Long>) -> Unit)? = null,
    /** Face, eye and aesthetic readings, for the reasons and the regret check. */
    signals: (Long) -> PhotoSignals? = { null },
    /** "Never suggest this" (true) or take it back (false). */
    protect: ((Photo, Boolean) -> Unit)? = null,
    /** For previews: what starts ticked instead of the default. */
    preselected: Set<Long>? = null,
    /** Where a photo was taken, for the stacks' captions. */
    placeOf: (Photo) -> String? = { null },
    /** Keeps the takes of a burst in less space; null when this phone cannot. */
    shrink: ((List<Photo>) -> Unit)? = null,
    trips: List<TripSpan> = emptyList(),
) {
    // Bursts, retakes and a trip's extra takes: stacks with keep-the-best.
    if (stackKind(kind)) {
        TakeStacksScreen(kind, groups, contentPadding, back, open, clear, signals, protect, placeOf, shrink, trips = trips)
        return
    }
    val pile = remember(groups, kind) { Pile(kind, groups.filter { it.kind == kind }) }
    val orders = listOf(Order.SUGGESTED, Order.TRIP, Order.NEWEST, Order.OLDEST, Order.LARGEST)
    val page = rememberTripPage("photos:$kind", pile.photos, trips, orders, { it.taken }, { it.bytes })
    val setPage = rememberTripPage("sets:$kind", pile.sets, trips, orders, { (it.keeper ?: it.candidates.first()).taken }, { s -> s.candidates.sumOf { it.bytes } })
    val all = page.items
    val sets = kind == Cleanup.EXACT || kind == Cleanup.RESAVED || kind == Cleanup.SIMILAR
    val keeperOf = emptyMap<String, Long>()
    // Every photo that could go: a set's other photos (the shown keeper never), or the whole grid.
    fun going(some: List<CleanupGroup>) = some.flatMap { s -> ordered(s, keeperOf)?.second.orEmpty() }.distinctBy { it.id }
    val goable = if (sets) going(setPage.items) else all
    var cleared by rememberSaveable(kind) { mutableStateOf(preselected ?: if (startsSelected(kind)) all.map { it.id }.toSet() else emptySet()) }
    // Photos the owner unticked: remembered, and marked "Keeping".
    var kept by rememberSaveable(kind) { mutableStateOf(emptySet<Long>()) }
    // Photos that left (moved to trash) drop out of the selection.
    // A trip that is out of view keeps its ticks: they count again once it is back on the page.
    LaunchedEffect(pile) { cleared = cleared intersect (if (sets) going(pile.sets) else pile.photos).map { it.id }.toSet() }
    fun tickAll(some: List<Photo>) {
        val ids = some.mapTo(HashSet()) { it.id }
        cleared = if (cleared.containsAll(ids)) cleared - ids else cleared + ids
    }
    fun tickWords(some: List<Photo>) = if (some.all { it.id in cleared }) "Untick all" else "Tick all"
    val chosen = goable.filter { it.id in cleared }
    val bytes = chosen.sumOf { it.bytes }
    val byId = remember(pile) { pile.sets.flatMap { listOfNotNull(it.keeper) + it.candidates }.associateBy { it.id } }
    val toggle: (Long) -> Unit = { id ->
        val photo = byId[id]
        if (id in cleared) {
            cleared = cleared - id
            kept = kept + id
            if (photo != null) protect?.invoke(photo, true)
        } else {
            cleared = cleared + id
            if (id in kept) {
                kept = kept - id
                if (photo != null) protect?.invoke(photo, false)
            }
        }
    }
    // "Keep photos like this": pick an example, then confirm the photos that look like it.
    val canSpare = !sets && likeThis != null && spare != null && all.size > 1
    var picking by remember(kind) { mutableStateOf(false) }
    var example by remember(kind) { mutableStateOf<Photo?>(null) }
    var matches by remember(kind) { mutableStateOf<List<Pair<Photo, Float>>?>(null) }
    var looking by remember(kind) { mutableStateOf(false) }
    // The photos the regret check is about, fixed when it opens so an unticked one stays in view.
    var regret by remember(kind) { mutableStateOf<List<Photo>?>(null) }
    LaunchedEffect(example) {
        val e = example ?: return@LaunchedEffect
        looking = true
        matches = likeThis?.invoke(e, all)
        looking = false
    }
    // System and predictive back leave "keep photos like this" picking before leaving the page.
    BackHandler(picking) { picking = false }
    val allTicked = goable.isNotEmpty() && chosen.size == goable.size

    PushedPage(
        cleanTitle(kind),
        contentPadding,
        back,
        actionBar =
            if (goable.isEmpty()) null
            else {
                {
                    // The size counts down as the cleared photos leave.
                    CountingActionBar(
                        bytes = bytes,
                        title = { shown -> if (chosen.isEmpty() && shown == 0L) "Nothing ticked" else "%,d going · %s".format(chosen.size, formatBytes(shown)) },
                        detail =
                            when {
                                chosen.isEmpty() -> "Tick photos to clear"
                                chosen.size > TRASH_BATCH -> "First %,d now · restore within 30 days".format(TRASH_BATCH)
                                else -> TRASH_LINE
                            },
                        button = if (chosen.size > TRASH_BATCH) "Clear %,d".format(TRASH_BATCH) else "Clear",
                        enabled = chosen.isNotEmpty(),
                    ) {
                        val batch = chosen.take(TRASH_BATCH)
                        // A copy always stays for exact copies and confirmed sets: nothing to second-guess.
                        val check = !sets && Cleanup.regretPicks(batch, 6, signals).isNotEmpty()
                        if (check) regret = batch else clear(batch.map { it.id }.toSet())
                    }
                }
            },
    ) {
        intro(if (goable.isEmpty() && pile.photos.isEmpty()) null else cleanExplain(kind))
        if (sets && pile.sets.size > 1) orderChips(setPage)
        if (!sets && pile.photos.size > 1) orderChips(page)
        if (canSpare)
            item(key = "spare") {
                // One fixed 48dp line in both states, so the grid below never moves.
                Row(Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.xs).height(Space.xxl), verticalAlignment = Alignment.CenterVertically) {
                    if (picking) {
                        Text("Choose a photo to keep. Similar photos are kept too.", style = Selects.type.bodyMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        SelectsButton("Cancel", { picking = false }, kind = ButtonKind.Tertiary, size = ButtonSize.S, flush = Flush.End)
                    } else SelectsButton("Keep photos like this", { picking = true }, kind = ButtonKind.Tertiary, size = ButtonSize.S, flush = Flush.Start)
                }
            }
        if (goable.isEmpty() && pile.photos.isEmpty()) {
            item(key = "empty") { EmptyState(Icons.Outlined.TaskAlt, "All clear", "Nothing left to review.") }
            return@PushedPage
        }
        item(key = "head") {
            SectionHeader(
                if (sets) "Sets" else "Photos",
                count = if (sets) setPage.items.size else all.size,
                action =
                    when {
                        goable.isEmpty() -> null
                        allTicked -> "Untick all"
                        else -> "Tick all"
                    },
                onAction = { tickAll(goable) },
                top = Space.l,
            )
        }
        if (sets) {
            val rows: Rows<CleanupGroup> = { some ->
                items(some, key = { setKey(it) }) { set -> KeepAndGo(set, cleared, kept, toggle, open, Modifier.animateItem()) }
            }
            if (setPage.byTrip)
                tripSections(setPage.sections, { s -> s.candidates.sumOf { it.bytes } }, { some -> going(some).takeIf { it.isNotEmpty() }?.let { g -> tickWords(g) to { tickAll(g) } } }, rows)
            else rows(setPage.items)
        } else {
            val captioned = pile.why.isNotEmpty()
            val rows: Rows<Photo> = { some ->
                tileRows(some, { it.id }, captioned) { photo ->
                    GoTile(photo, photo.id in cleared, photo.id in kept, { toggle(photo.id) }) {
                        if (picking) {
                            picking = false
                            matches = null
                            example = photo
                        } else open(all, all.indexOf(photo))
                    }
                    if (captioned) TileCaption(pile.why[photo.id].orEmpty())
                }
            }
            if (page.byTrip) tripSections(page.sections, { it.bytes }, { some -> tickWords(some) to { tickAll(some) } }, rows) else rows(all)
        }
    }

    example?.let { e ->
        LikeThisSheet(e, matches, looking, dismiss = { example = null }) { ids ->
            spare?.invoke(e, ids)
            example = null
        }
    }
    regret?.let { batch ->
        GlassSheet(onDismiss = { regret = null }) {
            RegretCheck(
                batch,
                total = chosen.size,
                picks = remember(batch) { Cleanup.regretPicks(batch, 6, signals) },
                cleared = cleared,
                toggle = toggle,
                open = { list, i -> open(list, i) },
                dismiss = { regret = null },
            ) {
                regret = null
                clear(batch.map { it.id }.filter { it in cleared }.toSet())
            }
        }
    }
}

/**
 * The photos of a pile that look like [example], closest first. The close ones start ticked; the
 * owner adjusts, and the ticked ones (and later photos like them) stay out of the pile.
 */
@Composable
private fun LikeThisSheet(example: Photo, matches: List<Pair<Photo, Float>>?, looking: Boolean, dismiss: () -> Unit, keep: (Set<Long>) -> Unit) {
    val shown = remember(matches) { matches.orEmpty().filter { it.second >= 0.5f } }
    var ticked by remember(matches) { mutableStateOf(shown.filter { it.second >= 0.75f }.map { it.first.id }.toSet()) }
    GlassSheet(onDismiss = dismiss, title = "Keep photos like this") {
        ListRow(
            "This photo and similar ones",
            subtitle =
                when {
                    looking -> "Finding similar photos"
                    matches == null -> "Not analysed yet. Only this photo is kept."
                    shown.isEmpty() -> "No similar photos here."
                    else -> "Similar new photos are also kept."
                },
            leading = { RowThumb(example) },
        )
        if (shown.isNotEmpty())
            Column(
                Modifier.padding(horizontal = Space.Gutter).padding(top = Space.xs).heightIn(max = Space.xxl * 8).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Space.Grid),
            ) {
                shown.chunked(4).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.Grid)) {
                        row.forEach { (photo, _) ->
                            val on = photo.id in ticked
                            PhotoTile(photo, Modifier.weight(1f), size = 240, selected = on, dimmed = !on, onClick = { ticked = if (on) ticked - photo.id else ticked + photo.id })
                        }
                        repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        SheetButtons("Cancel", dismiss, if (ticked.isEmpty()) "Keep this one" else "Keep %,d".format(ticked.size + 1), enabled = !looking) { keep(ticked) }
    }
}

/** Exact copies: the copy that stays, then the copies that can go, each with its folder. */
@Composable
private fun KeepAndGo(set: CleanupGroup, cleared: Set<Long>, kept: Set<Long>, toggle: (Long) -> Unit, open: (List<Photo>, Int) -> Unit, modifier: Modifier) {
    val everyone = listOfNotNull(set.keeper) + set.candidates
    Column(modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, bottom = Space.xs), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        everyone.chunked(COLUMNS).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                row.forEach { photo ->
                    Column(Modifier.weight(1f)) {
                        if (photo.id == set.keeper?.id)
                            PhotoTile(photo, Modifier.fillMaxWidth(), shape = Corners.Card, size = 320, onClick = { open(everyone, 0) }, badge = { Badge("Keeping", tone = BadgeTone.Keep) })
                        else GoTile(photo, photo.id in cleared, photo.id in kept, { toggle(photo.id) }) { open(everyone, everyone.indexOf(photo)) }
                        // The folder each copy is in.
                        TileCaption(photo.album.ifBlank { photo.location() })
                    }
                }
                repeat(COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/**
 * A photo that could go. Ticked: the filled red [TileCheck] with an X, and the photo springs to
 * dimmed and desaturated (with a haptic tick) so what stays reads at a glance; unticking springs it
 * back. Tapping opens it at full size and colour to judge. Unticked by the owner: "Keeping". The
 * check at the corner ticks (so does a long press); tapping the photo opens it.
 */
@Composable
private fun GoTile(photo: Photo, going: Boolean, kept: Boolean, toggle: () -> Unit, open: () -> Unit) {
    PhotoTile(
        photo,
        Modifier.fillMaxWidth(),
        shape = Corners.Card,
        size = 320,
        going = going,
        photoModifier = Modifier.sharedPhoto(photo.id),
        onClick = open,
        onLongClick = toggle,
        badge = if (kept && !going) ({ Badge("Keeping", tone = BadgeTone.Keep) }) else null,
        overlay = { TileCheck(going, if (going) "Keep this one" else "Clear this one", toggle, tone = CheckTone.Going) },
    )
}

/**
 * "Move 128 photos to trash?" with the few that look most like keepers to check first. Shown only
 * for judgement piles (never exact copies or confirmed sets) and only when something looks worth a
 * second look. Tapping one unticks it (and it is not suggested again).
 */
@Composable
fun RegretCheck(
    batch: List<Photo>,
    total: Int,
    picks: List<Photo>,
    cleared: Set<Long>,
    toggle: (Long) -> Unit,
    open: (List<Photo>, Int) -> Unit,
    dismiss: () -> Unit,
    go: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val going = batch.filter { it.id in cleared }
    Column(Modifier.fillMaxWidth()) {
        Text(
            "Move %,d %s to trash?".format(going.size, plural(going.size, "photo", "photos")),
            style = Selects.type.numericTitle,
            color = scheme.onSurface,
            maxLines = 1,
            modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.xs),
        )
        Text(
            "%s · restore within %d days".format(formatBytes(going.sumOf { it.bytes }), app.selects.mobile.Cleared.TRASH_DAYS),
            style = Selects.type.bodyMedium,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.xxs),
        )
        if (total > batch.size)
            Text(
                "Moves %,d of %,d now. The others stay ticked.".format(batch.size, total),
                style = Selects.type.numeric(Selects.type.bodyMedium),
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = Space.Gutter),
            )
        if (picks.isNotEmpty())
            Text(
                "Check these photos. Tap one to keep it.",
                style = Selects.type.labelLarge,
                color = scheme.onSurface,
                maxLines = 1,
                modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.l),
            )
        if (picks.isNotEmpty())
            Column(Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                picks.chunked(COLUMNS).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                        row.forEach { p ->
                            val on = p.id in cleared
                            PhotoTile(
                                p,
                                Modifier.weight(1f),
                                shape = Corners.Card,
                                size = 320,
                                onClick = { toggle(p.id) },
                                badge = { if (on) Badge("Going", tone = BadgeTone.Going) else Badge("Keeping", tone = BadgeTone.Keep) },
                            )
                        }
                        repeat(COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        SheetButtons("Cancel", dismiss, "Move to trash", enabled = going.isNotEmpty(), go)
    }
}

// ---- Shared by the clean-up pages (CleanKind, Space screens, Only them) --------------------------

/** Photos per row on the clean-up pages: big enough to judge, with a reason under each. */
internal const val COLUMNS = 3

/** What clearing really does, in one line: nothing is deleted outright. */
internal const val TRASH_LINE = "Restore within 30 days"
