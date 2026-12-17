package app.selects.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.selects.mobile.library.IsThisAnswers
import app.selects.mobile.library.IsThisPerson
import app.selects.mobile.db.Photo
import app.selects.mobile.ui.design.ActionSummary
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassActionBar
import app.selects.mobile.ui.design.LoadingState
import app.selects.mobile.ui.design.PushedPage
import app.selects.mobile.ui.design.SelectsButton

/** One face after the other that is probably somebody on the People page: yes, no, or skip. No names are asked for. */
@Composable
fun IsThisScreen(
    /** Null while they are looked up. */
    waiting: List<IsThisPerson>?,
    meId: Long?,
    contentPadding: PaddingValues,
    back: () -> Unit,
    answers: IsThisAnswers,
    /** Leaving the page. */
    finished: () -> Unit = {},
) {
    // The list as it was when the page opened: each answer changes what is waiting.
    var queue by remember { mutableStateOf(waiting.orEmpty()) }
    LaunchedEffect(waiting) { if (queue.isEmpty()) queue = waiting.orEmpty() }
    var at by remember { mutableIntStateOf(0) }
    var answered by remember { mutableStateOf(false) }
    var looking by remember { mutableStateOf<Photo?>(null) }
    val list = rememberLazyListState()
    LaunchedEffect(at) { list.scrollToItem(0) }
    DisposableEffect(Unit) { onDispose(finished) }
    val ask = queue.getOrNull(at)
    fun next(tell: () -> Unit) {
        tell()
        answered = true
        at++
    }
    val you = ask != null && ask.card.person.id == meId

    PushedPage(
        if (ask == null) "Check faces" else if (you) "Is this you?" else "Is this ${ask.card.person.name}?",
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
            if (ask == null) null
            else {
                {
                    GlassActionBar {
                        ActionSummary("%,d of %,d".format(at + 1, queue.size), "Faces")
                        SelectsButton("Skip", { next { answers.skip(ask.face.id) } }, kind = ButtonKind.Tertiary, size = ButtonSize.L)
                        SelectsButton("No", { next { answers.no(ask.face.id, ask.card.person.id) } }, kind = ButtonKind.Secondary, size = ButtonSize.L)
                        SelectsButton("Yes", { next { answers.yes(ask.face.id, ask.card.person.id) } }, size = ButtonSize.L)
                    }
                }
            },
    ) {
        if (ask == null) {
            item(key = "end") {
                if (waiting == null) LoadingState("Finding faces")
                else EmptyState(Icons.Outlined.TaskAlt, "All done", "No more faces to check.", action = "Done", onAction = back)
            }
            return@PushedPage
        }
        item(key = "face${ask.face.id}") {
            Box(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.s), contentAlignment = Alignment.Center) {
                BoxWithConstraints(Modifier.widthIn(max = 420.dp).fillMaxWidth().clip(Corners.Card).clickable(role = Role.Button, onClickLabel = "See the photo") { looking = ask.photo }) {
                    FaceAvatar(ask.photo, ask.face, maxWidth, shape = Corners.Card)
                }
            }
        }
        item(key = "who${ask.face.id}") {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                FaceAvatar(ask.card.cover, ask.card.face, 72.dp)
                Text(if (you) "You" else ask.card.person.name, style = Selects.type.titleMedium, color = MaterialTheme.colorScheme.onSurface)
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
