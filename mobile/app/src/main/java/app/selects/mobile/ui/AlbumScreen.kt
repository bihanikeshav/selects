package app.selects.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.selects.mobile.Album
import app.selects.mobile.Photo
import app.selects.mobile.ui.design.Chip
import app.selects.mobile.ui.design.ChipRow
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.LargeTitle
import app.selects.mobile.ui.design.PhotoTile
import app.selects.mobile.ui.design.TopBarAction
import app.selects.mobile.ui.design.TopBarHeight
import app.selects.mobile.ui.design.scrolledPast
import app.selects.mobile.ui.design.scrolledUnder

/** Items above the photo rows: the large title, then its facts and filters. */
private const val HeadItems = 2

/** A month or a folder: every photo in a square grid. Pinch for bigger or smaller photos. */
@Composable
fun AlbumScreen(
    album: Album,
    contentPadding: PaddingValues,
    back: () -> Unit,
    open: (Int) -> Unit,
    rename: (String?) -> Unit,
) {
    var renaming by remember { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("All") }
    var columns by rememberSaveable { mutableIntStateOf(3) }
    val pinch = rememberPinchFeedback()
    val kept = album.photos.count { it.decision == "keep" }
    val rejected = album.photos.count { it.decision == "reject" }
    val visible =
        when (filter) {
            "Kept" -> album.photos.filter { it.decision == "keep" }
            "Rejected" -> album.photos.filter { it.decision == "reject" }
            else -> album.photos
        }
    val rows = remember(visible, columns) { visible.chunked(columns) }
    // Back shows everything again before it leaves the album.
    BackHandler(filter != "All") { filter = "All" }
    val list = rememberLazyListState()
    val topInset = contentPadding.calculateTopPadding()
    val months = remember { java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH) }

    GlassScaffold(
        contentPadding,
        topBar = {
            GlassTopBar(
                album.title,
                topInset = topInset,
                scrolledUnder = list.scrolledUnder(),
                showTitle = list.scrolledPast(0, topInset + TopBarHeight),
                navigation = back,
                actions = { TopBarAction(Icons.Outlined.Edit, "Rename album") { renaming = true } },
            )
        },
    ) { inner ->
        Box(Modifier.fillMaxSize()) {
            LazyColumn(state = list, contentPadding = inner, modifier = Modifier.fillMaxSize().pinchColumns(columns, pinch) { columns = it }) {
                item(key = "title") { LargeTitle(album.title) }
                item(key = "head") {
                    Column(Modifier.fillMaxWidth().padding(bottom = Space.m)) {
                            Text(
                                album.detail,
                                style = Selects.type.numeric(Selects.type.bodyMedium),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = Space.Gutter),
                            )
                            if (kept + rejected > 0)
                                ChipRow(Modifier.padding(top = Space.s)) {
                                    listOf("All" to album.photos.size, "Kept" to kept, "Rejected" to rejected)
                                        .filter { it.first == "All" || it.second > 0 }
                                        .forEach { (label, count) -> Chip("$label %,d".format(count), filter == label, { filter = label }) }
                                }
                    }
                }
                items(rows.size, key = { "row:$columns:${rows[it].first().id}" }) { r ->
                    val row = rows[r]
                    Row(Modifier.padding(start = Space.Gutter, end = Space.Gutter, bottom = Space.Grid), horizontalArrangement = Arrangement.spacedBy(Space.Grid)) {
                        row.forEach { photo ->
                            PhotoTile(
                                photo,
                                Modifier.weight(1f).pinchTile(pinch),
                                size = 320,
                                dimmed = photo.decision == "reject",
                                photoModifier = Modifier.sharedPhoto(photo.id),
                                onClick = { open(album.photos.indexOf(photo)) },
                                badge = if (photo.decision == "keep" || photo.decision == "reject") ({ DecisionMark(photo) }) else null,
                            )
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            FastScroller(
                rememberScrollTarget(list),
                Modifier.align(Alignment.TopEnd).padding(top = inner.calculateTopPadding() + Space.xs, bottom = inner.calculateBottomPadding()),
            ) { index ->
                rows.getOrNull(index - HeadItems)?.first()?.takeIf { it.taken > 0 }?.let {
                    java.time.Instant.ofEpochMilli(it.taken).atZone(java.time.ZoneId.systemDefault()).format(months)
                }
            }
        }
    }
    if (renaming) RenameDialog(album, { renaming = false }, rename)
}

/** Kept photos carry a small green mark; rejected ones a quiet one, and they fade back. */
@Composable
private fun DecisionMark(photo: Photo) {
    val keep = photo.decision == "keep"
    val colors = Selects.colors
    Box(
        Modifier.size(20.dp).clip(Corners.Pill).background(if (keep) colors.keep else colors.photoScrim),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (keep) Icons.Outlined.Check else Icons.Outlined.Close,
            contentDescription = if (keep) "Kept" else "Rejected",
            tint = if (keep) colors.onKeep else colors.onPhoto,
            modifier = Modifier.size(14.dp),
        )
    }
}

@Composable
fun RenameDialog(album: Album, dismiss: () -> Unit, rename: (String?) -> Unit) {
    var name by remember { mutableStateOf(album.title) }
    AlertDialog(
        onDismissRequest = dismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text("Rename album", style = Selects.type.titleLarge) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(80) },
                label = { Text("Album name") },
                singleLine = true,
                textStyle = Selects.type.bodyLarge,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    rename(name)
                    dismiss()
                },
                enabled = name.isNotBlank(),
            ) {
                Text("Save", style = Selects.type.labelLarge)
            }
        },
        dismissButton = {
            Row {
                if (album.renamed)
                    TextButton(
                        onClick = {
                            rename(null)
                            dismiss()
                        }
                    ) {
                        Text("Use suggested name", style = Selects.type.labelLarge)
                    }
                TextButton(onClick = dismiss) { Text("Cancel", style = Selects.type.labelLarge) }
            }
        },
    )
}
