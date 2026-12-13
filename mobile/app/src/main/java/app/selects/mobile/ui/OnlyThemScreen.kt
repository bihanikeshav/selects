package app.selects.mobile.ui

import androidx.activity.compose.BackHandler
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import app.selects.mobile.PersonCard
import app.selects.mobile.Photo
import app.selects.mobile.formatBytes
import app.selects.mobile.ui.design.Badge
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassActionBar
import app.selects.mobile.ui.design.GlassSheet
import app.selects.mobile.ui.design.PhotoTile
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.PushedPage
import app.selects.mobile.ui.design.intro
import app.selects.mobile.ui.design.tileRows
import app.selects.mobile.ui.design.SheetText
import app.selects.mobile.ui.design.SheetButtons

/** How many photos go out in one share: WhatsApp and most chat apps take about this many at once. */
const val SEND_BATCH = 30

/**
 * Photos where this person is the only one: send them to the person in batches, then move them to
 * the phone's trash. Nothing starts selected (keep-first): tap photos to choose them, long-press
 * to look at one. Nothing is deleted outright: the trash keeps photos for 30 days.
 */
@Composable
fun OnlyThemScreen(
    card: PersonCard,
    photos: List<Photo>,
    contentPadding: PaddingValues,
    back: () -> Unit,
    open: (List<Photo>, Int) -> Unit,
    trash: (List<Photo>) -> Unit,
) {
    val context = LocalContext.current
    val name = card.person.name
    var picked by rememberSaveable(card.person.id) { mutableStateOf(setOf<Long>()) }
    var sent by rememberSaveable(card.person.id) { mutableStateOf(setOf<Long>()) }
    var confirm by remember { mutableStateOf(false) }
    var columns by remember { mutableIntStateOf(COLUMNS) }
    val pinch = rememberPinchFeedback()
    val chosen = photos.filter { it.id in picked }
    val bytes = chosen.sumOf { it.bytes }
    val unsent = chosen.filter { it.id !in sent }
    val all = photos.isNotEmpty() && chosen.size == photos.size
    // Back clears the choice first, then leaves.
    BackHandler(picked.isNotEmpty()) { picked = emptySet() }

    PushedPage(
        "Only $name",
        contentPadding,
        back,
        modifier = Modifier.pinchColumns(columns, pinch) { columns = it },
        actionBar =
            if (photos.isEmpty()) null
            else {
                {
                    GlassActionBar {
                        SelectsButton("Move to trash", { confirm = true }, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.L, enabled = chosen.isNotEmpty())
                        SelectsButton(
                            if (unsent.size > SEND_BATCH) "Send next %,d".format(SEND_BATCH) else if (unsent.isEmpty()) "Send" else "Send %,d".format(unsent.size),
                            {
                                val batch = unsent.take(SEND_BATCH)
                                if (share(context, batch, name)) sent = sent + batch.map { it.id }
                            },
                            Modifier.weight(1f),
                            size = ButtonSize.L,
                            enabled = unsent.isNotEmpty(),
                        )
                    }
                }
            },
        head = {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.xxs), verticalAlignment = Alignment.CenterVertically) {
                FaceAvatar(card.cover, card.face, Space.xxl)
                Text("Only $name", style = Selects.type.headlineMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = Space.s))
            }
        },
    ) {
        intro(if (photos.isEmpty()) null else "Photos that show only $name. Send them, then clear them.")
        if (photos.isEmpty()) {
            item(key = "empty") { EmptyState(Icons.Outlined.Person, "No photos", "Photos that show only $name are listed here.") }
            return@PushedPage
        }
        item(key = "status") {
            // What to do next, in one line that never changes height.
            Text(
                when {
                    chosen.isEmpty() -> "Tap photos to choose them, hold to look."
                    unsent.isEmpty() -> "All %,d sent. Clear them after they arrive.".format(chosen.size)
                    sent.isEmpty() -> "Sends %,d at a time. In WhatsApp, pick HD.".format(SEND_BATCH)
                    else -> "%,d sent, %,d to go.".format(chosen.size - unsent.size, unsent.size)
                },
                style = Selects.type.numeric(Selects.type.bodyMedium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.xs),
            )
        }
        item(key = "head") {
            SectionHeader(
                "Photos",
                meta = if (chosen.isEmpty()) "%,d".format(photos.size) else "%,d of %,d · %s".format(chosen.size, photos.size, formatBytes(bytes)),
                action = if (all) "Select none" else "Select all",
                onAction = { picked = if (all) emptySet() else photos.map { it.id }.toSet() },
                top = Space.l,
            )
        }
        tileRows(photos, { it.id }, captioned = false, columns = columns) { photo ->
            val on = photo.id in picked
            PhotoTile(
                photo,
                Modifier.fillMaxWidth().pinchTile(pinch),
                photoModifier = Modifier.sharedPhoto(photo.id),
                selected = on,
                onClick = { picked = if (on) picked - photo.id else picked + photo.id },
                onLongClick = { open(photos, photos.indexOf(photo)) },
                badge = if (photo.id in sent) ({ Badge("Sent") }) else null,
            )
        }
    }

    if (confirm) {
        val notSent = unsent.size
        GlassSheet(onDismiss = { confirm = false }, title = "Move %,d photo%s to trash?".format(chosen.size, if (chosen.size == 1) "" else "s")) {
            SheetText(
                (if (notSent > 0) "%,d not sent from here. ".format(notSent) else "") +
                    "%s · restore within 30 days.".format(formatBytes(bytes))
            )
            SheetButtons("Cancel", { confirm = false }, "Move to trash") {
                confirm = false
                trash(chosen)
            }
        }
    }
}

/** Opens the share sheet with [photos]; true when it opened. */
private fun share(context: Context, photos: List<Photo>, name: String): Boolean {
    if (photos.isEmpty()) return false
    val uris = ArrayList(photos.map { Uri.parse(it.uri) })
    val intent =
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    return runCatching { context.startActivity(Intent.createChooser(intent, "Send to $name")) }.isSuccess
}
