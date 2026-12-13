package app.selects.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.foundation.text.KeyboardOptions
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
import app.selects.mobile.ui.design.PushedPage
import app.selects.mobile.ui.design.SelectionMark
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.intro

/**
 * Puts names to the faces nobody matched, a dozen at a time. First the ones that look like someone:
 * "Is this Palak?", the likely ones already ticked. Then the rest: tap the ones you know, and call
 * the others strangers in one go.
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
) {
    var faces by remember { mutableStateOf<List<NamelessCard>?>(null) }
    var asking by remember { mutableStateOf(Asking()) }
    var round by remember { mutableStateOf(0) }
    var who by remember { mutableStateOf<NamelessCard?>(null) }
    var looking by remember { mutableStateOf<Photo?>(null) }
    var last by remember { mutableStateOf<Answered?>(null) }
    LaunchedEffect(round) {
        // Nothing can be answered while the faces are looked at again: the page would change under a tap.
        faces = null
        last = null
        faces = load(round > 0)
        asking = asking.copy(named = 0)
    }
    DisposableEffect(Unit) { onDispose(finished) }
    val all = faces
    val step = all?.let { asking.next(it, people.mapTo(HashSet()) { p -> p.person.id }) }
    // The guesses have run out: what was answered may have made the rest clearer.
    LaunchedEffect(step == null || step.person == null) { if (all != null && asking.named > 0 && step?.person == null) round++ }
    fun nameOf(id: Long) = if (id == meId) "you" else people.firstOrNull { it.person.id == id }?.person?.name ?: "them"
    var ticked by remember(step) { mutableStateOf(step?.ticked.orEmpty()) }
    fun answer(yes: List<NamelessCard>, next: Asking, no: List<NamelessCard> = emptyList(), person: Long? = null, tell: () -> Unit) {
        last = Answered(asking, yes, no, person)
        asking = next
        tell()
    }
    BackHandler(who != null) { who = null }

    PushedPage(
        if (step?.person != null) "Is this ${nameOf(step.person)}?" else "Who is this?",
        contentPadding,
        back,
        actions = {
            last?.let { (before, yes, no, person) ->
                SelectsButton(
                    "Undo",
                    {
                        asking = before
                        last = null
                        answers.undo(yes, no, person)
                    },
                    kind = ButtonKind.Tertiary,
                    size = ButtonSize.S,
                )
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
                            SelectsButton("Skip", { asking = asking.skip(step.faces) }, kind = ButtonKind.Secondary, size = ButtonSize.L)
                            SelectsButton(
                                if (yes.isEmpty()) "No" else "Yes",
                                {
                                    val no = step.faces - yes.toSet()
                                    answer(yes, asking.confirm(step, ticked), no, step.person) { answers.them(yes, no, step.person) }
                                },
                                size = ButtonSize.L,
                            )
                        } else {
                            ActionSummary("Know anyone?", left)
                            SelectsButton("Skip", { asking = asking.skip(step.faces) }, kind = ButtonKind.Secondary, size = ButtonSize.L)
                            SelectsButton("Strangers", { answer(step.faces, asking.answer(step.faces)) { answers.strangers(step.faces) } }, size = ButtonSize.L)
                        }
                    }
                }
            },
    ) {
        intro(
            when {
                all == null -> if (round > 0) "Looking again, with the names you gave." else "Gathering the faces nobody matched."
                step == null -> ""
                step.person != null -> "Untick any that are not ${nameOf(step.person)}. Hold one to see its photo."
                else -> "Tap the ones you know. Hold one to see its photo. Then call the rest strangers."
            }
        )
        if (all == null) return@PushedPage
        if (step == null) {
            item(key = "done") { EmptyState(Icons.Outlined.TaskAlt, "All done", "Every clear face has a name, or is a stranger. Skipped ones come back next time.") }
            return@PushedPage
        }
        step.person?.let { id ->
            item(key = "person") {
                val card = people.firstOrNull { it.person.id == id }
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
                    FaceAvatar(card?.cover, card?.face, 72.dp)
                    Text(
                        if (id == meId) "You" else card?.person?.name.orEmpty(),
                        style = Selects.type.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = Space.m),
                    )
                }
            }
        }
        step.faces.chunked(COLUMNS).forEach { row ->
            item(key = "row" + row.first().id) {
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                    row.forEach { n ->
                        val on = step.person != null && n.id in ticked
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            Box(
                                Modifier.clip(Corners.Pill)
                                    .combinedClickable(
                                        role = if (step.person != null) Role.Checkbox else Role.Button,
                                        onClick = { if (step.person == null) who = n else ticked = if (on) ticked - n.id else ticked + n.id },
                                        onLongClickLabel = "See the photo",
                                        onLongClick = { looking = n.photo },
                                    )
                                    .semantics { selected = on }
                            ) {
                                FaceAvatar(n.photo, n.face, 96.dp, Modifier.alpha(if (step.person == null || on) 1f else 0.4f))
                            }
                            if (on) SelectionMark(Modifier.align(Alignment.TopEnd))
                        }
                    }
                    repeat(COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
                }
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
            answer(listOf(n), next, tell = tell)
        }
        WhoSheet(
            n.photo,
            n.face,
            people,
            meId,
            n.likely.map { it.first },
            dismiss = { who = null },
            nobody = { done(asking.answer(listOf(n))) { answers.strangers(listOf(n)) } },
            someoneNew = { name -> done(asking.answer(listOf(n), named = true)) { answers.someoneNew(listOf(n), name) } },
        ) { id -> done(asking.answer(listOf(n), named = true, person = id)) { answers.them(listOf(n), emptyList(), id) } }
    }
}

/** The last answer, and what was asked [before] it. */
private data class Answered(val before: Asking, val yes: List<NamelessCard>, val no: List<NamelessCard>, val person: Long?)

/** One face, large, and everyone it could be, the likeliest first. */
@Composable
internal fun WhoSheet(
    photo: Photo?,
    face: app.selects.mobile.faces.Face?,
    people: List<PersonCard>,
    meId: Long?,
    likely: List<Long>,
    dismiss: () -> Unit,
    nobody: () -> Unit,
    /** Null where a new person cannot be added. */
    someoneNew: ((String) -> Unit)? = null,
    them: (Long) -> Unit,
) {
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf(TextFieldValue("")) }
    GlassSheet(onDismiss = dismiss, title = "Who is this?") {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            FaceAvatar(photo, face, 72.dp)
            Spacer(Modifier.weight(1f))
            if (someoneNew != null && !naming) SelectsButton("Someone new", { naming = true }, kind = ButtonKind.Secondary, size = ButtonSize.S)
            SelectsButton("A stranger", nobody, kind = ButtonKind.Secondary, size = ButtonSize.S)
        }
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
