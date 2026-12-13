package app.selects.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.selects.mobile.Asking
import app.selects.mobile.NamelessCard
import app.selects.mobile.PersonCard
import app.selects.mobile.Photo
import app.selects.mobile.WhoAnswers
import app.selects.mobile.ui.design.ActionSummary
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassActionBar
import app.selects.mobile.ui.design.GlassSheet
import app.selects.mobile.ui.design.LoadingState
import app.selects.mobile.ui.design.PushedPage
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SelectionMark
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.intro

/**
 * Puts names to faces, many at a time. First everyone who looks like someone known, single faces and
 * whole stacks together: "Is this Palak?", the likely ones ticked; held, one can be given to somebody
 * else. Then the rest: tap the ones you know, and mark the others as strangers.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun WhoScreen(
    people: List<PersonCard>,
    meId: Long?,
    contentPadding: PaddingValues,
    back: () -> Unit,
    /** Every face without a name; asked again once the guesses run out, since each answer teaches it more. */
    load: suspend (again: Boolean) -> List<NamelessCard>,
    answers: WhoAnswers,
    /** Leaving the page, with something answered or not. */
    finished: () -> Unit = {},
    /** Only finds more of this person. */
    only: Long? = null,
    /** The owner chose to go through all unknown faces: weaker guesses are asked about too. */
    unknown: Boolean = false,
) {
    var faces by remember { mutableStateOf<List<NamelessCard>?>(null) }
    var asking by remember { mutableStateOf(if (unknown) Asking(ask = app.selects.mobile.faces.Everywhere.GUESS) else Asking()) }
    var round by remember { mutableStateOf(0) }
    var who by remember { mutableStateOf<NamelessCard?>(null) }
    var looking by remember { mutableStateOf<Photo?>(null) }
    var last by remember { mutableStateOf<Asking?>(null) }
    LaunchedEffect(round) {
        // Nothing can be answered while the faces are looked at again: the page would change under a tap.
        faces = null
        last = null
        faces = load(round > 0)
        asking = asking.copy(named = 0)
    }
    DisposableEffect(Unit) { onDispose(finished) }
    val all = faces
    // Single photos that settle little stay folded until asked for.
    var more by remember { mutableStateOf(false) }
    val next = all?.let { asking.next(it, people.mapTo(HashSet()) { p -> p.person.id }, first = meId, only = only) }
    val step = next?.let { if (more && it.minor.isNotEmpty()) it.copy(faces = it.faces + it.minor, left = it.left + it.minor.size, minor = emptyList()) else it }
    // Going through all unknown faces, the folded ones come next; otherwise they are left alone.
    fun Asking.leaving(step: Asking.Step) = if (unknown) this else skip(step.minor)
    // The guesses have run out: what was answered may have made the rest clearer.
    LaunchedEffect(step == null || step.person == null) { if (all != null && asking.named > 0 && step?.person == null) round++ }
    fun nameOf(id: Long) = if (id == meId) "you" else people.firstOrNull { it.person.id == id }?.person?.name ?: "them"
    // What the owner ticked or unticked stays so when the page fills up again.
    var flips by remember { mutableStateOf(emptyMap<Pair<Long, Long>, Boolean>()) }
    val ticked: Set<Long> = step?.person?.let { p -> step.faces.filter { flips[it.id to p] ?: (it.id in step.ticked) }.mapTo(HashSet()) { it.id } }.orEmpty()
    fun answer(next: Asking, tell: () -> Unit) {
        last = asking
        asking = next
        tell()
    }
    BackHandler(who != null) { who = null }

    PushedPage(
        when {
            step?.person != null -> "Is this ${nameOf(step.person)}?"
            step != null -> "Who is this?"
            // Nothing is asked while the page loads or once it is done.
            only != null -> "Find more of ${nameOf(only)}"
            unknown -> "Unknown faces"
            else -> "Match faces"
        },
        contentPadding,
        back,
        actions = {
            last?.let { before ->
                SelectsButton(
                    "Undo",
                    {
                        asking = before
                        last = null
                        answers.undo()
                    },
                    kind = ButtonKind.Tertiary,
                    size = ButtonSize.S,
                )
            }
            // Who the question is about, to compare with: in sight however far the page is scrolled.
            step?.person?.let { id ->
                people.firstOrNull { it.person.id == id }?.let { card ->
                    Box(Modifier.padding(end = Space.xs).clip(Corners.Pill).clickable(enabled = card.cover != null, onClickLabel = "See the photo") { looking = card.cover }) { FaceAvatar(card.cover, card.face, 48.dp) }
                }
            }
        },
        actionBar =
            if (step == null) null
            else {
                {
                    GlassActionBar {
                        val left = "%,d left".format(step.left)
                        if (step.person != null) {
                            val yes = step.faces.filter { it.id in ticked }
                            ActionSummary(if (yes.isEmpty()) "None of these" else "%,d ticked".format(yes.size), left)
                            SelectsButton("Skip", { asking = asking.leaving(step).skip(step.faces) }, kind = ButtonKind.Secondary, size = ButtonSize.L)
                            SelectsButton(
                                if (yes.isEmpty()) "No" else "Yes",
                                {
                                    val no = step.notThem(ticked)
                                    answer(asking.leaving(step).confirm(step, ticked)) { answers.them(yes, no, step.person) }
                                },
                                size = ButtonSize.L,
                            )
                        } else {
                            ActionSummary("%,d faces".format(step.faces.size), left)
                            SelectsButton("Skip", { asking = asking.skip(step.faces) }, kind = ButtonKind.Secondary, size = ButtonSize.L)
                            SelectsButton("Strangers", { answer(asking.answer(step.faces)) { answers.strangers(step.faces, false) } }, size = ButtonSize.L)
                        }
                    }
                }
            },
    ) {
        intro(
            when {
                step == null -> null
                step.person != null -> "Untick wrong matches. Hold a face to choose another person."
                else -> "Tap a face to name it. Strangers marks all the others."
            }
        )
        if (all == null) {
            item(key = "loading") { LoadingState("Looking at faces") }
            return@PushedPage
        }
        if (step == null) {
            item(key = "done") { EmptyState(Icons.Outlined.TaskAlt, "All done", if (only != null) "No other faces look like ${nameOf(only)}." else "There are no faces left to check.", action = "Done", onAction = back) }
            return@PushedPage
        }
        // The likely ones first; below them the ones that need a look.
        val (likely, unsure) = if (step.person == null) step.faces to emptyList() else step.faces.partition { it.id in step.ticked }
        if (likely.isNotEmpty()) faceRows(likely, ticked, step.person != null, tap = { n -> if (step.person == null) who = n else flips = flips + ((n.id to step.person) to (n.id !in ticked)) }, hold = { who = it })
        if (unsure.isNotEmpty()) {
            item(key = "unsure") { SectionHeader("Less likely", count = unsure.size, top = if (likely.isEmpty()) Space.s else Space.l) }
            faceRows(unsure, ticked, true, tap = { n -> step.person?.let { p -> flips = flips + ((n.id to p) to (n.id !in ticked)) } }, hold = { who = it })
        }
        if (step.minor.isNotEmpty())
            item(key = "minor") {
                Box(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.m), contentAlignment = Alignment.Center) {
                    SelectsButton(if (step.minor.size == 1) "Show 1 single photo" else "Show %,d single photos".format(step.minor.size), { more = true }, kind = ButtonKind.Secondary, size = ButtonSize.M)
                }
            }
    }
    looking?.let { photo ->
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { looking = null },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim)) {
                ZoomablePhoto(photo, active = true, shared = false, onZoom = {}, onTap = { looking = null }, modifier = Modifier.fillMaxSize())
            }
        }
    }
    who?.let { n ->
        fun done(next: Asking, tell: () -> Unit) {
            who = null
            answer(next, tell)
        }
        WhoSheet(
            n.photo,
            n.face,
            people.filter { it.person.id != n.stack },
            meId,
            n.likely.map { it.first },
            dismiss = { who = null },
            nobody = { done(asking.answer(listOf(n))) { answers.strangers(listOf(n), true) } },
            look = {
                who = null
                looking = n.photo
            },
            someoneNew = { name -> done(asking.answer(listOf(n), named = true)) { answers.someoneNew(listOf(n), name) } },
        ) { id -> done(asking.answer(listOf(n), named = true, person = id)) { answers.them(listOf(n), emptyList(), id) } }
    }
}

/** Faces in rows of [COLUMNS]. [matching]: they are ticked or not, and say how many photos come along. */
@OptIn(ExperimentalFoundationApi::class)
private fun LazyListScope.faceRows(faces: List<NamelessCard>, ticked: Set<Long>, matching: Boolean, tap: (NamelessCard) -> Unit, hold: (NamelessCard) -> Unit) {
    faces.chunked(COLUMNS).forEach { row ->
        item(key = "row" + row.first().id) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                row.forEach { n ->
                    val on = matching && n.id in ticked
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box {
                            Box(
                                Modifier.clip(Corners.Pill)
                                    .combinedClickable(
                                        role = if (matching) Role.Checkbox else Role.Button,
                                        onClick = { tap(n) },
                                        onLongClickLabel = "Choose a person",
                                        onLongClick = { hold(n) },
                                    )
                                    .semantics { selected = on }
                            ) {
                                FaceAvatar(n.photo, n.face, 96.dp, Modifier.alpha(if (!matching || on) 1f else 0.4f), close = true)
                            }
                            if (on) SelectionMark(Modifier.align(Alignment.TopEnd))
                        }
                        if (matching)
                            Text(
                                if (n.photos == 1) "1 photo" else "%,d photos".format(n.photos),
                                style = Selects.type.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                modifier = Modifier.padding(top = Space.xxs),
                            )
                    }
                }
                repeat(COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** One face, large, and everyone it could be, the likeliest first. */
@Composable
internal fun WhoSheet(
    photo: Photo?,
    face: app.selects.mobile.faces.Face?,
    people: List<PersonCard>,
    meId: Long?,
    likely: List<Long>,
    dismiss: () -> Unit,
    /** Null where somebody has to be chosen. */
    nobody: (() -> Unit)?,
    /** Null where a new person cannot be added. */
    someoneNew: ((String) -> Unit)? = null,
    /** Shows the whole photo. */
    look: (() -> Unit)? = null,
    title: String = "Who is this?",
    /** Who this is taken to be now. */
    now: String? = null,
    them: (Long) -> Unit,
) {
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf(TextFieldValue("")) }
    GlassSheet(onDismiss = dismiss, title = title) {
        if (photo != null && face != null)
            Box(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.xs), contentAlignment = Alignment.Center) {
                // On its side a phone has little height, and the people below need some of it.
                val tallest = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.3f).dp.coerceAtMost(260.dp)
                RingedPhoto(photo, face, tallest = tallest, modifier = if (look == null) Modifier else Modifier.clickable(onClickLabel = "See the photo", onClick = look))
            }
        if (now != null)
            Text(
                "Now: $now",
                style = Selects.type.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.Gutter, vertical = Space.xxs),
            )
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            if (someoneNew != null && !naming) SelectsButton("Someone new", { naming = true }, kind = ButtonKind.Secondary, size = ButtonSize.S)
            if (nobody != null) SelectsButton("Nobody I know", nobody, kind = ButtonKind.Secondary, size = ButtonSize.S)
        }
        if (look != null)
            Text(
                "Tap the photo to enlarge it.",
                style = Selects.type.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.Gutter, vertical = Space.xs),
            )
        if (naming && someoneNew != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                OutlinedTextField(
                    name,
                    { name = it },
                    singleLine = true,
                    placeholder = { Text("Their name") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                    modifier = Modifier.weight(1f),
                )
                SelectsButton("Add", { someoneNew(name.text.trim()) }, size = ButtonSize.M, enabled = name.text.isNotBlank())
            }
        }
        val order = likely.withIndex().associate { it.value to it.index }
        val choices = people.sortedBy { order[it.person.id] ?: Int.MAX_VALUE }
        LazyVerticalGrid(
            GridCells.Fixed(4),
            contentPadding = PaddingValues(horizontal = Space.Gutter, vertical = Space.s),
            verticalArrangement = Arrangement.spacedBy(Space.m),
            horizontalArrangement = Arrangement.spacedBy(Space.xs),
            modifier = Modifier.heightIn(max = 420.dp),
        ) {
            items(choices.size, key = { choices[it].person.id }) { i ->
                val p = choices[i]
                Column(Modifier.clip(Corners.Thumb).clickable(role = Role.Button) { them(p.person.id) }, horizontalAlignment = Alignment.CenterHorizontally) {
                    FaceAvatar(p.cover, p.face, 56.dp)
                    Text(
                        if (p.person.id == meId) "You" else p.person.name,
                        style = Selects.type.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = Space.xxs),
                    )
                }
            }
        }
    }
}
