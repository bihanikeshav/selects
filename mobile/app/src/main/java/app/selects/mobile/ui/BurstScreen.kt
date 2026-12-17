package app.selects.mobile.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import app.selects.mobile.library.Album
import app.selects.mobile.db.Photo
import app.selects.mobile.cull.Stack
import app.selects.mobile.cull.StackWalk
import app.selects.mobile.cull.TakeStack
import app.selects.mobile.util.formatBytes
import app.selects.mobile.ui.design.Badge
import app.selects.mobile.ui.design.BadgeTone
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.PhotoTile
import app.selects.mobile.ui.design.SummaryActionBar
import app.selects.mobile.ui.design.motion
import androidx.compose.material.icons.outlined.TaskAlt
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.GlassActionBar
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.SelectsButton
import kotlinx.coroutines.launch

/** The info line under the photo: one 48dp row, so the strip below never moves between takes. */
private val InfoRow = 48.dp

/** Takes in the strip: the row thumbnail size. */
private val TakeThumb = 48.dp

/**
 * Bursts, one at a time: flip through the takes, the suggested one is starred with why, and one
 * tap keeps it (the other takes go to Weak ones) or keeps them all. Then on to the next burst.
 */
@Composable
fun BurstScreen(
    album: Album,
    stacks: List<Stack>,
    start: Int,
    contentPadding: PaddingValues,
    back: () -> Unit,
    keepOnly: (keep: Photo, others: List<Photo>) -> Unit,
    keepAll: (List<Photo>) -> Unit,
    signals: Map<Long, app.selects.mobile.cull.PhotoSignals> = emptyMap(),
    /** Saves these again in less space; null where the phone cannot. */
    shrink: ((List<Photo>) -> Unit)? = null,
) {
    var index by rememberSaveable(album.key) { mutableIntStateOf(start.coerceIn(0, (stacks.size - 1).coerceAtLeast(0))) }
    if (stacks.isEmpty() || index >= stacks.size) {
        LaunchedEffect(Unit) { back() }
        return
    }
    val stack = stacks[index]
    // The take on screen, per burst; the action bar keeps that one.
    var shown by rememberSaveable(album.key, index) { mutableIntStateOf(stack.photos.indexOf(stack.pick).coerceAtLeast(0)) }
    val current = stack.photos[shown.coerceIn(0, stack.photos.lastIndex)]
    var keeping by remember(index) { mutableStateOf(false) }
    // The one on screen stays as it is. Keeping them all overrules an earlier reject.
    val smaller = if (shrink == null) emptyList() else app.selects.mobile.media.PhotoShrink.worthwhile(stack.photos.filter { it.id != current.id }.map { it.copy(decision = "keep") })
    fun keepThemAll() {
        keeping = false
        keepAll(stack.photos)
        index++
    }
    if (keeping)
        KeepAllSheet(stack.photos.size, smaller, "The photo on screen stays", { keeping = false }, ::keepThemAll) {
            shrink?.invoke(smaller)
            keepThemAll()
        }
    GlassScaffold(
        contentPadding,
        topBar = {
            GlassTopBar(
                "Burst %,d of %,d".format(index + 1, stacks.size),
                topInset = contentPadding.calculateTopPadding(),
                scrolledUnder = false,
                showTitle = true,
                navigation = back,
            )
        },
        actionBar = {
            GlassActionBar {
                SelectsButton(
                    "Keep all",
                    { if (smaller.isEmpty()) keepThemAll() else keeping = true },
                    Modifier.weight(1f),
                    kind = ButtonKind.Secondary,
                    size = ButtonSize.L,
                )
                SelectsButton(
                    if (stack.chosenByYou && current.id == stack.pick.id) "Keep my pick" else "Keep this one",
                    {
                        keepOnly(current, stack.photos.filter { it.id != current.id })
                        index++
                    },
                    Modifier.weight(1f),
                    size = ButtonSize.L,
                )
            }
        },
    ) { inner ->
        AnimatedContent(
            index,
            transitionSpec = { fadeIn(tween(Motion.StandardMs, easing = Motion.Standard)) togetherWith fadeOut(tween(Motion.StandardMs, easing = Motion.Standard)) },
            label = "burst",
            modifier = Modifier.fillMaxSize().padding(inner),
        ) { i ->
            BurstPicker(stacks[i], signals, onShow = { shown = it })
        }
    }
}

@Composable
private fun BurstPicker(stack: Stack, signals: Map<Long, app.selects.mobile.cull.PhotoSignals>, onShow: (Int) -> Unit) {
    val photos = stack.photos
    val pager = rememberPagerState(initialPage = photos.indexOf(stack.pick).coerceAtLeast(0)) { photos.size }
    val scope = rememberCoroutineScope()
    val page = pager.currentPage.coerceIn(0, photos.lastIndex)
    val current = photos[page]
    LaunchedEffect(page) { onShow(page) }
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        HorizontalPager(
            pager,
            beyondViewportPageCount = 1,
            key = { photos[it].id },
            pageSpacing = Space.s,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = Space.Gutter).clip(Corners.Card),
        ) { p ->
            // A fixed frame: the take is shown whole inside it, so the slot never changes size.
            FullPhoto(photos[p], Modifier.fillMaxSize().clip(Corners.Card).background(scheme.surfaceContainerLow), active = p == pager.settledPage)
        }
        // Which take this is and why: one line, always the same height.
        Row(
            Modifier.fillMaxWidth().height(InfoRow).padding(horizontal = Space.Gutter),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val mark =
                when {
                    current.id == stack.pick.id -> Icons.Rounded.Star to (if (stack.chosenByYou) "Your pick" else "Suggested")
                    stack.chosenByYou && current.id == stack.suggested.id -> Icons.Outlined.StarOutline to "Suggested"
                    else -> null
                }
            if (mark != null) {
                // "Your pick" / "Suggested" is information, not a button.
                Icon(mark.first, contentDescription = null, tint = Selects.colors.link, modifier = Modifier.size(20.dp))
                Text(mark.second, style = Selects.type.labelLarge, color = Selects.colors.link, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = Space.xxs, end = Space.xs))
            }
            val eyes = app.selects.mobile.cull.PeoplePicks.eyes(signals[current.id])
            val group = if (eyes.faces >= app.selects.mobile.cull.PeoplePicks.GROUP) "%d of %d with eyes open".format(eyes.open, eyes.faces) else null
            Text(
                (listOfNotNull(group) + stack.why[current.id].orEmpty().filter { group == null || "eyes" !in it.lowercase() }).joinToString(", ").ifEmpty { "Take %,d of %,d".format(page + 1, photos.size) },
                style = Selects.type.bodyMedium,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        LazyRow(contentPadding = PaddingValues(horizontal = Space.Gutter), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            itemsIndexed(photos, key = { _, p -> p.id }) { i, p ->
                Box(
                    Modifier.size(TakeThumb)
                        .clip(Corners.Thumb)
                        .then(if (i == page) Modifier.border(2.dp, scheme.onSurface, Corners.Thumb) else Modifier)
                        .clickable { scope.launch { pager.animateScrollToPage(i) } }
                ) {
                    Thumb(p, Modifier.fillMaxSize().padding(if (i == page) 3.dp else 0.dp).clip(Corners.Thumb))
                    val star =
                        when {
                            p.id == stack.pick.id -> Icons.Rounded.Star
                            stack.chosenByYou && p.id == stack.suggested.id -> Icons.Outlined.StarOutline
                            else -> null
                        }
                    if (star != null)
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(Space.xxs).size(18.dp).clip(Corners.Pill).background(Selects.colors.photoScrim),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(star, contentDescription = if (p.id == stack.pick.id) (if (stack.chosenByYou) "Your pick" else "Suggested") else "Suggested", tint = Selects.colors.onPhoto, modifier = Modifier.size(12.dp))
                        }
                }
            }
        }
    }
}

// ---- Stacks of takes (Clean up's bursts and a trip's extra takes) -------------------------------

/** "Keep all": as they are, or ([takes]) in less space. Only asked when there is space to win. */
@Composable
internal fun KeepAllSheet(count: Int, takes: List<Photo>, stays: String, dismiss: () -> Unit, full: () -> Unit, smaller: () -> Unit) {
    app.selects.mobile.ui.design.GlassSheet(onDismiss = dismiss, title = "Keep all %,d?".format(count)) {
        app.selects.mobile.ui.design.SheetText(
            "%s at full quality. The other%s can be made smaller at the same resolution. Saves about %s.\n\n".format(stays, if (count == 2) "" else "s", formatBytes(app.selects.mobile.media.PhotoShrink.saving(takes))) +
                "HDR brightness and motion photo clips are not copied. The originals stay until you clear them."
        )
        app.selects.mobile.ui.design.SheetButtons("Full size", full, "Make smaller", onConfirm = smaller)
    }
}

/** A take in the strip under the large photo: a fixed square, tap to make it the best. */
private val StripTake = 72.dp

/**
 * One stack, opened: the best take large with why it is the best, every take in the strip below
 * (the ones that would go dimmed, the way a Going tile looks), and one tap on a take makes it the
 * best. Shared by the stack's own page and the one-by-one walkthrough.
 */
@Composable
internal fun TakesView(stack: TakeStack, best: Photo, reasons: List<String>, choose: (Photo) -> Unit, open: (Int) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val going = remember(stack, best) { stack.clears(best).map { it.id }.toSet() }
    val strip = rememberLazyListState()
    LaunchedEffect(stack.key) { strip.scrollToItem(0) }
    Column(modifier.fillMaxSize()) {
        // A fixed frame: the best take shown whole, so the slot never changes size between takes.
        Box(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = Space.Gutter).clip(Corners.Card).background(scheme.surfaceContainerLow)
                .clickable { open(stack.takes.indexOf(best).coerceAtLeast(0)) }
        ) {
            Crossfade(best, animationSpec = motion(tween(Motion.StandardMs, easing = Motion.Standard)), label = "best") { shown ->
                FullPhoto(shown, Modifier.fillMaxSize())
            }
        }
        // Why this one: one 48dp line, the same height with or without reasons.
        Row(
            Modifier.fillMaxWidth().height(InfoRow).padding(horizontal = Space.Gutter),
            horizontalArrangement = Arrangement.spacedBy(Space.xxs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Badge("Best", tone = BadgeTone.Keep)
            reasons.take(3).forEach { Badge(it, tone = if (it == "Camera's pick") BadgeTone.Info else BadgeTone.Neutral) }
        }
        LazyRow(state = strip, contentPadding = PaddingValues(horizontal = Space.Gutter), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            items(stack.takes, key = { it.id }) { p ->
                PhotoTile(
                    p,
                    Modifier.size(StripTake),
                    shape = Corners.Thumb,
                    size = 240,
                    selected = p.id == best.id,
                    going = p.id in going,
                    onClick = { choose(p) },
                )
            }
        }
    }
}

/**
 * A stack on its own page: the best large, the takes below, "Keep best, clear N" for this stack
 * (or keep every take). Back returns to the stacks with nothing cleared.
 */
@Composable
internal fun StackScreen(
    stack: TakeStack,
    best: Photo,
    reasons: List<String>,
    contentPadding: PaddingValues,
    back: () -> Unit,
    choose: (Photo) -> Unit,
    open: (Int) -> Unit,
    keepAll: () -> Unit,
    keepBest: () -> Unit,
) {
    val going = stack.clears(best)
    GlassScaffold(
        contentPadding,
        topBar = {
            GlassTopBar("%,d takes".format(stack.takes.size), topInset = contentPadding.calculateTopPadding(), scrolledUnder = false, showTitle = true, navigation = back)
        },
        actionBar = {
            GlassActionBar {
                SelectsButton("Keep all", keepAll, kind = ButtonKind.Secondary, size = ButtonSize.L)
                SelectsButton(
                    if (going.isEmpty()) "Keep best" else "Keep best, clear %,d".format(going.size),
                    keepBest,
                    Modifier.weight(1f),
                    size = ButtonSize.L,
                    enabled = going.isNotEmpty(),
                )
            }
        },
    ) { inner ->
        TakesView(stack, best, reasons, choose, open, Modifier.padding(top = inner.calculateTopPadding(), bottom = inner.calculateBottomPadding() - Space.l + Space.s))
    }
}

/**
 * "Go one by one": one stack per screen, "3 of 14" in the bar. Keep best queues the other takes,
 * Keep all clears nothing of it, a tap on a take makes it the best; each answer moves on. At the
 * end, what will go, then the same confirm as everywhere. Back leaves with nothing cleared.
 */
@Composable
internal fun StackWalkScreen(
    walk: StackWalk,
    reasons: (TakeStack, Photo) -> List<String>,
    contentPadding: PaddingValues,
    update: (StackWalk) -> Unit,
    open: (TakeStack, Int) -> Unit,
    confirm: (List<Photo>) -> Unit,
    /** Answers "Keep all" for this stack. */
    keepAll: (TakeStack) -> Unit = { update(walk.keepAll()) },
) {
    val stack = walk.current
    val topInset = contentPadding.calculateTopPadding()
    if (stack == null) {
        // The end: what will go, before anything does.
        val queued = walk.queued
        val bytes = queued.sumOf { it.bytes }
        val stacks = walk.stacks.size - walk.keptAll.size
        GlassScaffold(
            contentPadding,
            topBar = { GlassTopBar("All %,d seen".format(walk.stacks.size), topInset = topInset, scrolledUnder = false, showTitle = true, navigation = { update(walk.back()) }) },
            actionBar = {
                if (queued.isEmpty()) SummaryActionBar("Nothing to clear", "All photos stay", "Done") { update(walk.back()) }
                else SummaryActionBar("Clearing %,d takes · %s".format(queued.size, formatBytes(bytes)), "Restore within 30 days", "Clear") { confirm(queued) }
            },
        ) { inner ->
            Column(Modifier.fillMaxSize().padding(inner), verticalArrangement = Arrangement.Center) {
                EmptyState(
                    Icons.Outlined.TaskAlt,
                    if (queued.isEmpty()) "All photos kept" else "Best of %,d %s stays".format(stacks, if (stacks == 1) "stack" else "stacks"),
                    when {
                        walk.keptAll.isEmpty() -> "The other photos are cleared."
                        walk.keptAll.size == 1 -> "1 burst kept. It is not suggested again."
                        else -> "%,d bursts kept. They are not suggested again.".format(walk.keptAll.size)
                    },
                )
            }
        }
        return
    }
    val best = walk.best ?: stack.best
    GlassScaffold(
        contentPadding,
        topBar = {
            GlassTopBar("%,d of %,d".format(walk.index + 1, walk.stacks.size), topInset = topInset, scrolledUnder = false, showTitle = true, navigation = { update(walk.back()) })
        },
        actionBar = {
            GlassActionBar {
                SelectsButton("Keep all", { keepAll(stack) }, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.L)
                SelectsButton("Keep best", { update(walk.keepBest()) }, Modifier.weight(1f), size = ButtonSize.L)
            }
        },
    ) { inner ->
        val fade = motion(tween<Float>(Motion.StandardMs, easing = Motion.Standard))
        AnimatedContent(
            walk.index,
            transitionSpec = { fadeIn(fade) togetherWith fadeOut(fade) },
            label = "walk",
            modifier = Modifier.fillMaxSize().padding(top = inner.calculateTopPadding(), bottom = inner.calculateBottomPadding() - Space.l + Space.s),
        ) { i ->
            val s = walk.stacks.getOrNull(i) ?: return@AnimatedContent
            val b = if (s.key == stack.key) best else s.bestOf(walk.chosen[s.key])
            TakesView(s, b, reasons(s, b), choose = { update(walk.changeBest(it.id)) }, open = { open(s, it) })
        }
    }
}
