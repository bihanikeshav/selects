package app.selects.mobile.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.selects.mobile.NamelessPerson
import app.selects.mobile.NamingAnswers
import app.selects.mobile.PersonCard
import app.selects.mobile.Photo
import app.selects.mobile.ui.design.ActionSummary
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassActionBar
import app.selects.mobile.ui.design.LoadingState
import app.selects.mobile.ui.design.PushedPage
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.intro

/**
 * Gives names to people, one after the other, whoever is in the most photos first. Only people seen
 * well are shown, by their clearest photos: a face turned away or in the dark is never asked about.
 */
@Composable
fun NamePeopleScreen(
    /** Null while they are looked up. */
    waiting: List<NamelessPerson>?,
    people: List<PersonCard>,
    meId: Long?,
    contentPadding: PaddingValues,
    back: () -> Unit,
    answers: NamingAnswers,
    /** Leaving the page. */
    finished: () -> Unit = {},
) {
    // The list as it was when the page opened: each answer changes who is waiting.
    var queue by remember { mutableStateOf(waiting.orEmpty()) }
    LaunchedEffect(waiting) { if (queue.isEmpty()) queue = waiting.orEmpty() }
    var at by remember { mutableIntStateOf(0) }
    var answered by remember { mutableStateOf(false) }
    var looking by remember { mutableStateOf<Photo?>(null) }
    var name by remember(at) { mutableStateOf("") }
    val list = rememberLazyListState()
    val focus = LocalFocusManager.current
    LaunchedEffect(at) { list.scrollToItem(0) }
    DisposableEffect(Unit) { onDispose(finished) }
    val who = queue.getOrNull(at)
    fun next(tell: () -> Unit) {
        focus.clearFocus()
        tell()
        answered = true
        at++
    }

    PushedPage(
        if (who == null) "Name people" else "Who is this?",
        contentPadding,
        back,
        list = list,
        actions = {
            if (answered && at > 0)
                SelectsButton(
                    "Undo",
                    {
                        answers.undo()
                        answered = false
                        at--
                    },
                    kind = ButtonKind.Tertiary,
                    size = ButtonSize.S,
                )
        },
        actionBar =
            if (who == null) null
            else {
                {
                    GlassActionBar {
                        ActionSummary("%,d of %,d".format(at + 1, queue.size), if (who.photos == 1) "1 photo" else "%,d photos".format(who.photos))
                        SelectsButton("Stranger", { next { answers.stranger(who.card.person.id) } }, kind = ButtonKind.Secondary, size = ButtonSize.L)
                        SelectsButton("Skip", { next { answers.leave(who.card.person.id) } }, kind = ButtonKind.Secondary, size = ButtonSize.L)
                    }
                }
            },
    ) {
        if (who == null) {
            intro(null)
            if (waiting == null) {
                item(key = "loading") { LoadingState("Finding people") }
                return@PushedPage
            }
            item(key = "done") { EmptyState(Icons.Outlined.TaskAlt, "All done", "Everyone seen clearly has been looked at. Open a person to change their name.", action = "Done", onAction = back) }
            return@PushedPage
        }
        val id = who.card.person.id
        intro("In %,d photos. These show them best.".format(who.photos))
        who.shots.chunked(SHOTS).forEachIndexed { r, row ->
            item(key = "shots$id/$r") {
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.xxs), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                    row.forEach { (face, photo) ->
                        BoxWithConstraints(Modifier.weight(1f).clip(Corners.Thumb).clickable(role = Role.Button, onClickLabel = "See the photo") { looking = photo }) {
                            FaceAvatar(photo, face, maxWidth, shape = Corners.Thumb)
                        }
                    }
                    repeat(SHOTS - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        item(key = "name$id") {
            fun save() {
                if (name.isNotBlank()) next { answers.name(id, name.trim()) }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                OutlinedTextField(
                    name,
                    { name = it },
                    singleLine = true,
                    placeholder = { Text("Their name") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                    modifier = Modifier.weight(1f),
                )
                SelectsButton("Save", ::save, size = ButtonSize.M, enabled = name.isNotBlank())
            }
        }
        val known = people.filter { it.person.id != id && (it.person.named || it.person.id == meId) }
        if (known.isNotEmpty()) {
            val order = who.likely.withIndex().associate { it.value to it.index }
            item(key = "same") { SectionHeader("Or somebody named before", top = Space.s) }
            item(key = "known$id") {
                LazyRow(contentPadding = PaddingValues(horizontal = Space.Gutter, vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    items(known.sortedBy { order[it.person.id] ?: Int.MAX_VALUE }, key = { it.person.id }) { card ->
                        Column(
                            Modifier.width(72.dp).clip(Corners.Thumb).clickable(role = Role.Button) { next { answers.same(id, card.person.id) } },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            FaceAvatar(card.cover, card.face, 64.dp)
                            Text(
                                if (card.person.id == meId) "You" else card.person.name,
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
}

private const val SHOTS = 3
