package app.selects.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.TaskAlt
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
import androidx.compose.ui.text.style.TextOverflow
import app.selects.mobile.Cleanup
import app.selects.mobile.CleanupGroup
import app.selects.mobile.Photo
import app.selects.mobile.PhotoShrink
import app.selects.mobile.PhotoSignals
import app.selects.mobile.StackWalk
import app.selects.mobile.StoryBudget
import app.selects.mobile.TakeStack
import app.selects.mobile.TakeStacks
import app.selects.mobile.formatBytes
import app.selects.mobile.ui.design.Badge
import app.selects.mobile.ui.design.BadgeTone
import app.selects.mobile.ui.design.CountingActionBar
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.TripSpan
import app.selects.mobile.ui.design.GlassSheet
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.PhotoTile
import app.selects.mobile.ui.design.PushedPage
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.RowIcon
import app.selects.mobile.ui.design.SheetButtons
import app.selects.mobile.ui.design.SheetText
import app.selects.mobile.ui.design.intro
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Kinds shown as stacks with keep-the-best: bursts and retakes, re-saves, a trip's extra takes. */
internal fun stackKind(kind: String) = kind == Cleanup.SIMILAR || kind == Cleanup.RESAVED || StoryBudget.isStory(kind)

/** Where a stacks page is: the grid, one stack open, or the walkthrough. */
internal object StacksView {
    const val GRID = "grid"
    const val WALK = "walk"

    fun open(key: String) = "open:$key"
}

private fun stacksIntro(kind: String) =
    when {
        StoryBudget.isStory(kind) -> "Repeats of %s's Best. The Best ones stay.".format(StoryBudget.title(kind))
        kind == Cleanup.RESAVED -> "The same photo saved again. The first one stays."
        else -> "Each stack is one moment. Its best take stays."
    }

private val CaptionTime = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.getDefault())

/**
 * Takes of one moment as stacks: the best on top with two cards peeking behind it, "6 takes", and
 * when and where. Nothing about deleting on the grid. Tap a stack to check its best (or choose
 * another); "Keep best of all" clears every other take after one confirm; "One by one" walks the
 * stacks one per screen. Keeping a stack whole remembers it, so it is not suggested again.
 */
@Composable
fun TakeStacksScreen(
    kind: String,
    groups: List<CleanupGroup>,
    contentPadding: PaddingValues,
    back: () -> Unit,
    open: (List<Photo>, Int) -> Unit,
    clear: (Set<Long>) -> Unit,
    signals: (Long) -> PhotoSignals? = { null },
    protect: ((Photo, Boolean) -> Unit)? = null,
    placeOf: (Photo) -> String? = { null },
    /** Keeps every take, the others in less space; null when this phone cannot. */
    shrink: ((List<Photo>) -> Unit)? = null,
    /** For previews: where the page starts ([StacksView]), and how far into the walkthrough. */
    start: String = StacksView.GRID,
    walkFrom: Int = 0,
    trips: List<TripSpan> = emptyList(),
) {
    val all = remember(groups, kind) { TakeStacks.of(groups.filter { it.kind == kind }) }
    // The owner's chosen best per stack, and stacks kept whole this visit.
    var chosen by rememberSaveable(kind) { mutableStateOf(emptyMap<String, Long>()) }
    var hidden by rememberSaveable(kind) { mutableStateOf(emptySet<String>()) }
    var view by rememberSaveable(kind) { mutableStateOf(start) }
    var walk by remember(kind) { mutableStateOf(if (start == StacksView.WALK) (0 until walkFrom).fold(StackWalk(all)) { w, i -> if (i % 4 == 3) w.keepAll() else w.keepBest() } else null) }
    var confirm by remember(kind) { mutableStateOf<List<Photo>?>(null) }
    var smaller by remember(kind) { mutableStateOf<List<TakeStack>?>(null) }
    // "Keep all" of one stack, with space to win: as they are, or smaller?
    var keeping by remember(kind) { mutableStateOf<TakeStack?>(null) }
    val left = remember(all, hidden) { all.filter { it.key !in hidden } }
    // One trip's extra takes are all from that trip already.
    val orders = if (StoryBudget.isStory(kind)) listOf(Order.OLDEST) else listOf(Order.OLDEST, Order.TRIP, Order.NEWEST)
    val page = rememberTripPage("stacks:$kind", left, trips, orders, { it.best.taken }, { s -> s.takes.sumOf { it.bytes } })
    val stacks = page.items
    val going = TakeStacks.clearing(stacks, chosen)
    fun reasons(s: TakeStack, best: Photo): List<String> =
        buildList {
            if (best.id in s.locked && StoryBudget.isStory(kind)) add("In Best")
            addAll(Cleanup.keeperReasons(best, s.takes.filter { it.id != best.id }, signals).filter { it != "Best balance of the set" || isEmpty() })
        }.take(3)
    fun keepWhole(s: TakeStack) {
        s.takes.forEach { protect?.invoke(it, true) }
        hidden = hidden + s.key
    }
    // Only the takes that are not the best, and only of bursts: elsewhere the extra copies are no use.
    fun shrinkable(of: List<TakeStack>): List<Photo> =
        if (shrink == null || kind != Cleanup.SIMILAR) emptyList() else PhotoShrink.worthwhile(of.flatMap { s -> s.clears(s.bestOf(chosen[s.key])) }.distinctBy { it.id })
    fun caption(p: Photo): String {
        val time = if (p.taken > 0) Instant.ofEpochMilli(p.taken).atZone(ZoneId.systemDefault()).format(CaptionTime) else null
        return listOfNotNull(time, placeOf(p)?.takeIf { it.isNotBlank() }).joinToString(" · ").ifEmpty { p.album }
    }
    BackHandler(view != StacksView.GRID) {
        view = StacksView.GRID
        walk = null
    }

    val opened = view.removePrefix("open:").takeIf { view.startsWith("open:") }?.let { key -> stacks.firstOrNull { it.key == key } }
    val walking = walk
    fun walkTo(from: StackWalk, next: StackWalk) {
        (next.keptAll - from.keptAll.toSet()).forEach(::keepWhole)
        chosen = chosen + next.chosen
        if (next.exited) {
            walk = null
            view = StacksView.GRID
        } else walk = next
    }
    fun keepAllOf(s: TakeStack) {
        keeping = null
        val now = walk
        if (view == StacksView.WALK && now != null) walkTo(now, now.keepAll())
        else {
            keepWhole(s)
            view = StacksView.GRID
        }
    }
    when {
        view == StacksView.WALK && walking != null ->
            StackWalkScreen(
                walking,
                ::reasons,
                contentPadding,
                update = { next -> walkTo(walking, next) },
                open = { s, i -> open(s.takes, i) },
                confirm = { confirm = it },
                keepAll = { s ->
                    // The best picked on this screen is the one that stays as it is.
                    chosen = chosen + walking.chosen
                    if (shrinkable(listOf(s)).isEmpty()) keepAllOf(s) else keeping = s
                },
            )
        opened != null -> {
            val best = opened.bestOf(chosen[opened.key])
            StackScreen(
                opened,
                best,
                reasons(opened, best),
                contentPadding,
                back = { view = StacksView.GRID },
                choose = { chosen = chosen + (opened.key to it.id) },
                open = { i -> open(opened.takes, i) },
                keepAll = { if (shrinkable(listOf(opened)).isEmpty()) keepAllOf(opened) else keeping = opened },
                keepBest = { confirm = opened.clears(best) },
            )
        }
        else ->
            PushedPage(
                // The trip's name goes in the intro: the title never needs an ellipsis.
                if (StoryBudget.isStory(kind)) "Extra takes" else cleanTitle(kind),
                contentPadding,
                back,
                actionBar =
                    if (going.isEmpty()) null
                    else {
                        {
                            CountingActionBar(
                                bytes = going.sumOf { it.bytes },
                                title = { shown -> "%,d takes · %s".format(going.size, formatBytes(shown)) },
                                detail = if (going.size > TRASH_BATCH) "First %,d now. Best ones stay".format(TRASH_BATCH) else "The best of each stack stays",
                                button = "Keep best of all",
                            ) { confirm = going.take(TRASH_BATCH) }
                        }
                    },
            ) {
                intro(stacksIntro(kind))
                if (stacks.isEmpty()) {
                    item(key = "empty") { EmptyState(Icons.Outlined.TaskAlt, "All clear", "No more takes to look at here.") }
                    return@PushedPage
                }
                orderChips(page)
                item(key = "head") {
                    SectionHeader(
                        "Stacks",
                        count = stacks.size,
                        action = "One by one",
                        onAction = {
                            walk = StackWalk(stacks, chosen = chosen)
                            view = StacksView.WALK
                        },
                        top = Space.l,
                    )
                }
                val takes = shrinkable(stacks)
                if (takes.isNotEmpty())
                    item(key = "smaller") {
                        ListRow(
                            "Keep them all, smaller",
                            subtitle = "Shrink the other takes instead",
                            leading = { RowIcon(Icons.Outlined.Compress) },
                            value = "~" + formatBytes(PhotoShrink.saving(takes)),
                            onClick = { smaller = stacks },
                        )
                    }
                val rows: Rows<TakeStack> = { some ->
                    some.chunked(2).forEach { row ->
                        item(key = "row" + row.first().key) {
                            Row(
                                Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, bottom = Space.m).animateItem(),
                                horizontalArrangement = Arrangement.spacedBy(Space.s),
                            ) {
                                row.forEach { s ->
                                    StackCard(s, s.bestOf(chosen[s.key]), caption(s.bestOf(chosen[s.key])), { view = StacksView.open(s.key) }, Modifier.weight(1f))
                                }
                                if (row.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
                if (page.byTrip)
                    tripSections(
                        page.sections,
                        { s -> s.clears(s.bestOf(chosen[s.key])).sumOf { it.bytes } },
                        { some -> TakeStacks.clearing(some, chosen).takeIf { it.isNotEmpty() }?.let { takes -> "Keep best" to { confirm = takes.take(TRASH_BATCH) } } },
                        rows,
                    )
                else rows(stacks)
            }
    }

    keeping?.let { s ->
        val takes = shrinkable(listOf(s))
        KeepAllSheet(s.takes.size, takes, "The best stays", { keeping = null }, { keepAllOf(s) }) {
            shrink?.invoke(takes)
            keepAllOf(s)
        }
    }

    smaller?.let { some ->
        val takes = shrinkable(some)
        GlassSheet(onDismiss = { smaller = null }, title = "Shrink %,d photo%s?".format(takes.size, if (takes.size == 1) "" else "s")) {
            SheetText(
                "Every take stays, at the same resolution, in about half the space: %s less. The best of each stack is left alone. ".format(formatBytes(PhotoShrink.saving(takes))) +
                    "The extra brightness of HDR and the clips of motion photos are not copied.\n\nYou compare them before any original goes."
            )
            SheetButtons("Cancel", { smaller = null }, "Shrink") {
                shrink?.invoke(takes)
                // Decided: these stacks are not brought up again.
                hidden = hidden + some.map { it.key }
                smaller = null
                view = StacksView.GRID
            }
        }
    }

    confirm?.let { batch ->
        GlassSheet(onDismiss = { confirm = null }) {
            RegretCheck(
                batch,
                total = batch.size,
                picks = emptyList(),
                cleared = batch.map { it.id }.toSet(),
                toggle = {},
                open = open,
                dismiss = { confirm = null },
            ) {
                clear(batch.map { it.id }.toSet())
                confirm = null
                walk = null
                view = StacksView.GRID
            }
        }
    }
}

/**
 * One stack on the grid: its best take (marked Best, with the count of takes) and two cards
 * peeking out above it. A fixed stack: the same geometry for 2 takes or 20.
 */
@Composable
internal fun StackCard(stack: TakeStack, best: Photo, caption: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier) {
        Box(Modifier.fillMaxWidth()) {
            Box(Modifier.matchParentSize().padding(horizontal = Space.m).clip(Corners.Card).background(scheme.surfaceContainerHigh))
            Box(Modifier.matchParentSize().padding(start = Space.xs, end = Space.xs, top = Space.xxs).clip(Corners.Card).background(scheme.surfaceContainerHighest))
            PhotoTile(
                best,
                Modifier.fillMaxWidth().padding(top = Space.xs),
                shape = Corners.Card,
                size = 512,
                onClick = onClick,
                badge = { Badge("Best", tone = BadgeTone.Keep) },
                overlay = { Badge("%,d takes".format(stack.takes.size), Modifier.align(Alignment.BottomEnd).padding(Space.xs)) },
            )
        }
        Text(
            caption,
            style = Selects.type.labelMedium,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = Space.xs),
        )
    }
}
