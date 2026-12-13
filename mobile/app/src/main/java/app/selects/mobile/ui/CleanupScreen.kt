package app.selects.mobile.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.selects.mobile.Cleanup
import app.selects.mobile.CleanupGroup
import app.selects.mobile.CleanupScope
import app.selects.mobile.Photo
import app.selects.mobile.UiState
import app.selects.mobile.formatBytes
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.LargeTitle
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.CoverCard
import app.selects.mobile.ui.design.cardRows
import app.selects.mobile.ui.design.RowIcon
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SegmentedControl
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.SkeletonLine
import app.selects.mobile.ui.design.TopBarHeight
import app.selects.mobile.ui.design.scrolledPast
import app.selects.mobile.ui.design.scrolledUnder

/** What each kind of clutter is called, in the order people think about it. */
internal fun cleanTitle(kind: String) =
    when (kind) {
        Cleanup.EXACT -> "Exact copies"
        Cleanup.SIMILAR -> "Bursts and retakes"
        Cleanup.RESAVED -> "Saved twice"
        Cleanup.LOW_DETAIL -> "Low detail"
        Cleanup.EXPOSURE -> "Blank shots"
        Cleanup.SCREENSHOTS -> "Old screenshots"
        Cleanup.REJECTED -> "You rejected"
        Cleanup.STRANGERS -> "Only strangers"
        Cleanup.FORWARDS -> "Forwards and memes"
        Cleanup.DONE -> "Done their job"
        Cleanup.SENSITIVE -> "IDs and cards"
        Cleanup.POSTERS -> "Posters and ads"
        Cleanup.CHATS -> "Chat screenshots"
        else -> if (app.selects.mobile.StoryBudget.isStory(kind)) "Extra takes from " + app.selects.mobile.StoryBudget.title(kind) else kind
    }

internal fun cleanExplain(kind: String) =
    when (kind) {
        Cleanup.EXACT -> "Same file, byte for byte. One copy always stays."
        Cleanup.SIMILAR -> "Shots of one moment. Confirm the keeper in each."
        Cleanup.RESAVED -> "Saved again, later or elsewhere. The first stays."
        Cleanup.LOW_DETAIL -> "Might be soft on purpose: mist, motion, mood."
        Cleanup.EXPOSURE -> "Nearly all black or white: pocket shots."
        Cleanup.SCREENSHOTS -> "Screenshots older than a month."
        Cleanup.STRANGERS -> "Only people you marked as strangers."
        Cleanup.FORWARDS -> "Memes, wishes and jokes people sent you."
        Cleanup.DONE -> "Old tickets, codes, receipts and payments."
        Cleanup.SENSITIVE -> "Aadhaar, PAN, cards, passports, bank details."
        Cleanup.POSTERS -> "Posters and offers. Some may be invites."
        Cleanup.CHATS -> "Chat screenshots sent to you."
        else ->
            if (app.selects.mobile.StoryBudget.isStory(kind)) "Repeats of the trip's best photos."
            else "Photos you marked Reject."
    }

/**
 * Kinds safe to clear in one go, so they start ticked: only byte-identical copies, where one copy
 * always stays. Everything else is a judgement call the owner makes, photo by photo or set by set.
 */
internal fun startsSelected(kind: String) = kind == Cleanup.EXACT

/** Counted as "Safe to clear" on the Clean up page; every other pile is "Worth a look". */
internal fun safeToClear(kind: String) = startsSelected(kind)

/** Where a photo lives, in words people recognise. */
fun Photo.location(): String {
    val path = relativePath.trimEnd('/')
    return when {
        path.isBlank() -> album
        path.substringAfterLast('/').equals(album, true) && path.count { it == '/' } <= 1 -> path
        else -> "$album  ($path)"
    }
}

/** A kind of clutter with what clearing it frees. */
internal data class Pile(val kind: String, val sets: List<CleanupGroup>) {
    val photos: List<Photo> = sets.flatMap { it.candidates }.distinctBy { it.id }
    val bytes: Long = photos.sumOf { it.bytes }
    val why: Map<Long, String> = sets.flatMap { it.why.entries }.associate { it.key to it.value }
}

internal fun piles(groups: List<CleanupGroup>): List<Pile> =
    groups.groupBy { it.kind }.map { (kind, sets) -> Pile(kind, sets) }.filter { it.photos.isNotEmpty() }.sortedByDescending { it.bytes }

/**
 * Clean up, at a glance: how much is safe to clear and how much is worth a look, the space savers,
 * then one row per kind of clutter. Each row opens that kind on its own page, where the photos to
 * clear are chosen.
 */
@Composable
fun CleanupScreen(
    state: UiState,
    contentPadding: PaddingValues,
    startDeep: () -> Unit,
    pause: () -> Unit,
    resume: () -> Unit,
    openKind: (String, CleanupScope) -> Unit,
    openSpace: (String) -> Unit = {},
    askVideos: () -> Unit = {},
    google: app.selects.mobile.GoogleUi? = null,
    openGoogle: () -> Unit = {},
) {
    var scope by rememberSaveable { mutableStateOf(CleanupScope.ALBUMS) }
    val groups = if (scope == CleanupScope.DEEP) state.deepCleanup else state.albumCleanup
    val piles = remember(groups) { piles(groups) }
    val safe = piles.filter { safeToClear(it.kind) }.flatMap { it.photos }.distinctBy { it.id }
    val safeIds = safe.mapTo(HashSet()) { it.id }
    val look = piles.filter { !safeToClear(it.kind) }.flatMap { it.photos }.distinctBy { it.id }.filter { it.id !in safeIds }
    val deepIntro = scope == CleanupScope.DEEP && !state.deepAvailable && !state.deepRequested
    val running = state.showProgress && (scope == CleanupScope.ALBUMS || state.deepRequested)
    val list = rememberLazyListState()
    val topInset = contentPadding.calculateTopPadding()

    GlassScaffold(
        contentPadding,
        largeTitle = true,
        topBar = {
            GlassTopBar(
                "Clean up",
                topInset = topInset,
                scrolledUnder = list.scrolledUnder(),
                showTitle = list.scrolledPast(0, topInset + Space.l),
            )
        },
    ) { inner ->
        LazyColumn(state = list, contentPadding = inner, modifier = Modifier.fillMaxSize()) {
            item(key = "title") { LargeTitle("Clean up") }
            item(key = "scope") {
                SegmentedControl(
                    listOf("Your albums", "Whole phone"),
                    if (scope == CleanupScope.DEEP) 1 else 0,
                    { scope = if (it == 1) CleanupScope.DEEP else CleanupScope.ALBUMS },
                    Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.s),
                )
            }
            item(key = "summary") {
                when {
                    deepIntro -> DeepIntro(state, startDeep)
                    !state.cleanupReady -> Checking()
                    else -> Summary(safe.sumOf { it.bytes }, safe.size, look.sumOf { it.bytes }, look.size, state.freedBytes, state.cleanupUpdating)
                }
            }
            if (state.totals.items > 0)
                item(key = "totals") {
                    ListRow(
                        "Freed so far",
                        Modifier.padding(top = Space.xs),
                        subtitle = "%,d photos and videos".format(state.totals.items),
                        leading = { RowIcon(Icons.Outlined.BarChart) },
                        value = formatBytes(state.totals.bytes),
                        onClick = { openSpace(SPACE_TOTALS) },
                    )
                }
            if (running)
                item(key = "progress") { Box(Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.m)) { ProgressStrip(state, pause, resume) } }
            state.received?.takeIf { it.status == "running" && it.total > it.done && !running }?.let { job ->
                item(key = "received") {
                    Progress("Reading WhatsApp, downloads and other folders, %,d of %,d".format(job.done, job.total), job.fraction)
                }
            }
            // Moving and removing other apps' files needs Android 11.
            if (google != null && android.os.Build.VERSION.SDK_INT >= 30)
                item(key = "google") { Box(Modifier.padding(top = Space.m)) { GoogleRow(google, openGoogle) } }
            spaceSection(state.space, openSpace, askVideos)
            if (!deepIntro && state.cleanupReady) {
                item(key = "clutter-head") { SectionHeader("Clutter", count = piles.sumOf { it.photos.size }.takeIf { it > 0 }, editorial = true) }
                if (piles.isEmpty())
                    item(key = "clear") {
                        Text(
                            if (scope == CleanupScope.ALBUMS) "Nothing to clear in your albums' %,d photos.".format(state.trackedCount)
                            else "Nothing to clear across your phone.",
                            style = Selects.type.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = Space.Gutter),
                        )
                    }
                // Clutter leads with the photos: a square mosaic per kind, two to a row.
                cardRows(piles, { it.kind }) { pile ->
                    CoverCard(
                        cleanTitle(pile.kind),
                        "%s · %,d photo%s".format(formatBytes(pile.bytes), pile.photos.size, if (pile.photos.size == 1) "" else "s"),
                        onClick = { openKind(pile.kind, scope) },
                    ) { m -> Collage(pile.photos.take(4), m) }
                }
                val protected = state.space.protectedPhotos
                val cleared = state.space.cleared
                if (protected.isNotEmpty() || cleared.isNotEmpty())
                    item(key = "kept-head") { SectionHeader("Kept and cleared", top = Space.s) }
                if (protected.isNotEmpty())
                    item(key = "protected") {
                        ListRow(
                            "Never suggested",
                            subtitle = "Kept out of Clean up",
                            leading = { RowIcon(Icons.Outlined.Shield) },
                            value = "%,d".format(protected.size),
                            onClick = { openSpace(SPACE_PROTECTED) },
                        )
                    }
                if (cleared.isNotEmpty())
                    item(key = "cleared") {
                        ListRow(
                            "Recently cleared",
                            subtitle = "%,d · bring any back".format(cleared.size),
                            leading = { RowIcon(Icons.Outlined.RestoreFromTrash) },
                            value = formatBytes(cleared.sumOf { it.bytes }),
                            onClick = { openSpace(SPACE_CLEARED) },
                        )
                    }
                item(key = "note") {
                    Text(
                        "Cleared items can be restored within 30 days.",
                        style = Selects.type.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.l),
                    )
                }
            }
        }
    }
}

/** One line of what is running and a hairline of progress. */
@Composable
internal fun Progress(text: String, fraction: Float?) {
    Column(Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.m)) {
        Text(text, style = Selects.type.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val bar = Modifier.fillMaxWidth().padding(top = Space.xs).height(2.dp)
        if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = bar, drawStopIndicator = {})
        else LinearProgressIndicator(bar)
    }
}

/**
 * The summary, honest about what is what: only exact copies count as "safe to clear"; every other
 * pile is "worth a look", a judgement call. Cleared space is described as it really is: in the
 * trash, freed when the trash empties. Numbers are tabular, so the count-up never jitters.
 */
@Composable
private fun Summary(safeBytes: Long, safeCount: Int, lookBytes: Long, lookCount: Int, inTrash: Long, updating: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val shown by animateFloatAsState(safeBytes.toFloat(), tween(900, easing = Motion.Standard), label = "safe")
    val nothing = safeBytes == 0L && lookBytes == 0L
    Column(Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.l)) {
        if (nothing) {
            Text("All clear", style = Selects.type.displayLarge, color = scheme.onSurface)
            Text("Nothing to look at right now.", style = Selects.type.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.xxs))
        } else {
            Text(
                formatBytes(shown.toLong()),
                style = Selects.type.numericDisplay,
                color = if (safeBytes == 0L) scheme.onSurfaceVariant else scheme.onSurface,
                maxLines = 1,
            )
            Text(
                if (safeCount == 0) "safe to clear: no exact copies" else "safe to clear · %,d exact cop%s, one of each stays".format(safeCount, if (safeCount == 1) "y" else "ies"),
                style = Selects.type.bodyMedium,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = Space.xxs),
            )
            if (lookBytes > 0)
                Row(Modifier.padding(top = Space.m), verticalAlignment = Alignment.CenterVertically) {
                    Text(formatBytes(lookBytes), style = Selects.type.numericTitle, color = scheme.onSurface, maxLines = 1)
                    Text(
                        "worth a look · %,d photo%s, your call".format(lookCount, if (lookCount == 1) "" else "s"),
                        style = Selects.type.bodyMedium,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = Space.xs),
                    )
                }
        }
        // What already happened, in one quiet line.
        val status =
            listOfNotNull(
                "Checking new photos".takeIf { updating },
                "${formatBytes(inTrash)} moved to trash today".takeIf { inTrash > 0 },
            )
        if (status.isNotEmpty())
            Text(
                status.joinToString(" · "),
                style = Selects.type.labelMedium,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = Space.m),
            )
    }
}

/** While the first check runs: the summary's own geometry, pulsing. */
@Composable
private fun Checking() {
    Column(Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.l)) {
        SkeletonLine(Selects.type.displayLarge, 0.45f)
        Text(
            "Looking for copies, bursts and low-detail shots.",
            style = Selects.type.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Space.xxs),
        )
        SkeletonLine(Selects.type.numericTitle, 0.7f, Modifier.padding(top = Space.m))
    }
}

@Composable
private fun DeepIntro(state: UiState, start: () -> Unit) {
    val others = state.folders.filterNot { it.tracked }.mapNotNull { it.covers.firstOrNull() }.take(4)
    Column(Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.l)) {
        if (others.isNotEmpty()) Collage(others, Modifier.padding(bottom = Space.m).fillMaxWidth().aspectRatio(2f))
        Text("Check every photo on your phone", style = Selects.type.titleLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
        Text(
            "All %,d photos, in the background.".format(state.galleryCount),
            style = Selects.type.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Space.xxs),
        )
        SelectsButton("Check the whole phone", start, Modifier.padding(top = Space.m), kind = ButtonKind.Primary, size = ButtonSize.M, enabled = state.hasAccess)
    }
}
