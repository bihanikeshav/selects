package app.selects.mobile.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ThumbsUpDown
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.selects.mobile.Photo
import app.selects.mobile.TasteAnswer
import app.selects.mobile.TasteOutcome
import app.selects.mobile.TastePair
import app.selects.mobile.ml.LearnedTaste
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassActionBar
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.LargeTitle
import app.selects.mobile.ui.design.PhotoTile
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.SkeletonBlock
import kotlinx.coroutines.launch

/** The progress bar: one 4dp segment per question, 2dp apart. */
private val ProgressHeight = 4.dp

/**
 * "Teach it your taste": about twenty quick "Which do you like more?" questions, then what the
 * answers changed in Best. [load] picks the pairs; [finish] saves the answers, refits and re-sorts.
 */
@Composable
fun TasteSession(
    contentPadding: PaddingValues,
    back: () -> Unit,
    load: suspend () -> List<TastePair>,
    finish: suspend (List<TasteAnswer>) -> TasteOutcome,
    open: (List<Photo>, Int) -> Unit = { _, _ -> },
) {
    val scope = rememberCoroutineScope()
    var round by remember { mutableIntStateOf(0) }
    var pairs by remember { mutableStateOf<List<TastePair>?>(null) }
    var index by remember { mutableIntStateOf(0) }
    val answers = remember { mutableStateListOf<TasteAnswer>() }
    var outcome by remember { mutableStateOf<TasteOutcome?>(null) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(round) {
        pairs = null
        index = 0
        answers.clear()
        outcome = null
        pairs = load()
    }
    fun next(answer: TasteAnswer?) {
        val list = pairs ?: return
        answer?.let { answers += it }
        if (index + 1 < list.size) index++
        else {
            saving = true
            scope.launch {
                outcome = finish(answers.toList())
                saving = false
            }
        }
    }
    val done = outcome
    val list = pairs
    when {
        done != null -> TasteDoneScreen(done, contentPadding, back, again = { round++ }, open = open)
        // While loading or saving, the pair's own geometry waits in place: nothing moves when it lands.
        saving -> PairFrame(contentPadding, back, "Updating Best", index, list?.size ?: 0, pair = null)
        list == null -> PairFrame(contentPadding, back, "Finding pairs", 0, 0, pair = null)
        list.isEmpty() ->
            GlassScaffold(contentPadding, topBar = { TasteBar(contentPadding, back) }) { inner ->
                EmptyState(
                    Icons.Outlined.ThumbsUpDown,
                    "Nothing to compare yet",
                    "Pairs appear once this trip's photos are read.",
                    Modifier.padding(inner),
                    action = "Back",
                    onAction = back,
                )
            }
        else -> {
            val pair = list[index]
            TastePairScreen(
                pair,
                index,
                list.size,
                contentPadding,
                back,
                choose = { id -> next(TasteAnswer(pair, id)) },
                both = { next(TasteAnswer(pair, null, both = true)) },
                neither = { next(TasteAnswer(pair, null, neither = true)) },
                skip = { next(null) },
                view = { p -> open(listOf(p), 0) },
            )
        }
    }
}

@Composable
private fun TasteBar(contentPadding: PaddingValues, back: () -> Unit) {
    GlassTopBar("Your taste", topInset = contentPadding.calculateTopPadding(), scrolledUnder = false, showTitle = true, navigation = back)
}

/** One question: two equal photo slots (stacked on a phone, side by side when wide), tap the one you prefer, hold to see it whole. */
@Composable
fun TastePairScreen(
    pair: TastePair,
    index: Int,
    total: Int,
    contentPadding: PaddingValues,
    back: () -> Unit,
    choose: (Long) -> Unit,
    both: () -> Unit,
    neither: () -> Unit,
    skip: () -> Unit,
    view: (Photo) -> Unit = {},
) {
    PairFrame(contentPadding, back, "Which do you like more?", index, total, pair, choose, both, neither, skip, view)
}

/**
 * The pair screen's fixed frame: question and count on one line, a segmented progress bar, two
 * slots that split the space evenly (their size never depends on the photos), and the three
 * other answers in the floating action bar. [pair] null shows the slots as placeholders.
 */
@Composable
private fun PairFrame(
    contentPadding: PaddingValues,
    back: () -> Unit,
    heading: String,
    index: Int,
    total: Int,
    pair: TastePair?,
    choose: (Long) -> Unit = {},
    both: () -> Unit = {},
    neither: () -> Unit = {},
    skip: () -> Unit = {},
    view: (Photo) -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    GlassScaffold(
        contentPadding,
        topBar = { TasteBar(contentPadding, back) },
        actionBar = { AnswerBar(both, neither, skip, enabled = pair != null) },
    ) { inner ->
        // The action bar's padding already includes 24dp of air; the slots stop 12dp above it.
        Column(Modifier.fillMaxSize().padding(top = inner.calculateTopPadding(), bottom = inner.calculateBottomPadding() - Space.s)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter), verticalAlignment = Alignment.CenterVertically) {
                Text(heading, style = Selects.type.titleLarge, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (total > 0)
                    Text(
                        "%,d of %,d".format(index + 1, total),
                        style = Selects.type.labelLarge,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(start = Space.s),
                    )
            }
            SegmentedProgress(index, total, Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.s))
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.m)) {
                val wide = maxWidth > maxHeight * 0.9f
                val slot: @Composable (Modifier, Photo?) -> Unit = { m, p ->
                    if (p == null) SkeletonBlock(m)
                    else Choice(p, m, { choose(p.id) }, { view(p) })
                }
                if (wide)
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                        slot(Modifier.weight(1f).fillMaxHeight(), pair?.left)
                        slot(Modifier.weight(1f).fillMaxHeight(), pair?.right)
                    }
                else
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        slot(Modifier.weight(1f).fillMaxWidth(), pair?.left)
                        slot(Modifier.weight(1f).fillMaxWidth(), pair?.right)
                    }
            }
        }
    }
}

/**
 * A photo to choose: it fills its fixed slot (cropped, centred), so the two slots read as two equal
 * cards with no letterbox bars. Tap prefers it; a long press opens it whole.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Choice(photo: Photo, modifier: Modifier, onClick: () -> Unit, onView: () -> Unit) {
    Box(
        modifier
            .clip(Corners.Card)
            .combinedClickable(role = Role.Button, onClickLabel = "Prefer this photo", onClick = onClick, onLongClickLabel = "View whole photo", onLongClick = onView)
    ) {
        Thumb(photo, Modifier.fillMaxSize(), size = 720, contentScale = ContentScale.Crop)
    }
}

/** One 4dp segment per question: answered = ink, current = half ink, still to come = hairline. */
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
 * The three other answers are actions, not a selection: the floating action bar like every other
 * screen, three equal neutral thirds (Both and Neither grey, Skip quiet text).
 */
@Composable
private fun AnswerBar(both: () -> Unit, neither: () -> Unit, skip: () -> Unit, enabled: Boolean) {
    GlassActionBar {
        // Three equal thirds, all neutral: the choice itself is tapping a photo, so no answer here
        // spends the accent. Skip is the quiet one.
        SelectsButton("Both", both, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.L, enabled = enabled)
        SelectsButton("Neither", neither, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.L, enabled = enabled)
        SelectsButton("Skip", skip, Modifier.weight(1f), kind = ButtonKind.Quiet, size = ButtonSize.L, enabled = enabled)
    }
}

/** After a session: how Best moved, with the photos that came in and went out. */
@Composable
fun TasteDoneScreen(outcome: TasteOutcome, contentPadding: PaddingValues, back: () -> Unit, again: () -> Unit, open: (List<Photo>, Int) -> Unit = { _, _ -> }) {
    val scheme = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    val left = LearnedTaste.MIN_LABELS - outcome.answers
    val titlePx = with(LocalDensity.current) { LargeTitleBlock.toPx() }
    GlassScaffold(
        contentPadding,
        topBar = {
            GlassTopBar(
                "Best changed",
                topInset = contentPadding.calculateTopPadding(),
                scrolledUnder = scroll.value > 0,
                showTitle = scroll.value > titlePx,
                navigation = back,
            )
        },
        actionBar = {
            GlassActionBar {
                SelectsButton("Teach more", again, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.L)
                SelectsButton("Done", back, Modifier.weight(1f), size = ButtonSize.L)
            }
        },
    ) { inner ->
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(inner)) {
            LargeTitle("Best changed")
            Text(
                "%,d came in, %,d went out.".format(outcome.added.size, outcome.removed.size),
                style = Selects.type.numeric(Selects.type.bodyLarge),
                color = scheme.onSurface,
                maxLines = 1,
                modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.xxs),
            )
            Text(
                if (left > 0) "Answer %,d more to start shaping Best.".format(left)
                else "Your taste is %d%% of the ranking now (%,d answers).".format((outcome.weight * 100).toInt(), outcome.answers),
                style = Selects.type.bodyMedium,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.xxs),
            )
            if (outcome.added.isNotEmpty()) Moved("Came in", outcome.added, open)
            if (outcome.removed.isNotEmpty()) Moved("Went out", outcome.removed, open)
            if (outcome.added.isEmpty() && outcome.removed.isEmpty() && left <= 0)
                Text(
                    "Best already matched your answers.",
                    style = Selects.type.bodyLarge,
                    color = scheme.onSurface,
                    modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.l),
                )
        }
    }
}

/** The large title's block (32dp line + 4dp above and below): past it, the small title takes over. */
private val LargeTitleBlock = 40.dp

/** Photos that moved, four to a row in fixed 4:5 slots (no second carousel on the page). */
@Composable
private fun Moved(title: String, photos: List<Photo>, open: (List<Photo>, Int) -> Unit) {
    SectionHeader(title, count = photos.size)
    Column(Modifier.padding(horizontal = Space.Gutter), verticalArrangement = Arrangement.spacedBy(Space.Related)) {
        photos.chunked(4).forEachIndexed { r, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(Space.Related)) {
                row.forEachIndexed { c, p ->
                    PhotoTile(p, Modifier.weight(1f), aspect = 4f / 5f, shape = Corners.Card, onClick = { open(photos, r * 4 + c) })
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
