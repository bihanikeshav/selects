package app.selects.mobile.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.MaterialTheme
import app.selects.mobile.ui.design.SelectsSwitch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.selects.mobile.FolderInfo
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.LargeTitle
import app.selects.mobile.ui.design.head
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.RowThumb
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.TopBarHeight
import app.selects.mobile.ui.design.scrolledPast
import app.selects.mobile.ui.design.scrolledUnder

/** Which folders make albums. Every row is the same height; the switch is the whole row's tap. */
@Composable
fun FoldersScreen(
    folders: List<FolderInfo>,
    contentPadding: PaddingValues,
    back: () -> Unit,
    toggle: (FolderInfo, Boolean) -> Unit,
) {
    val (on, off) = folders.partition { it.tracked }
    val list = rememberLazyListState()
    val topInset = contentPadding.calculateTopPadding()
    GlassScaffold(
        contentPadding,
        largeTitle = true,
        topBar = {
            GlassTopBar(
                "Folders",
                topInset = topInset,
                scrolledUnder = list.scrolledUnder(),
                showTitle = list.scrolledPast(0, topInset + TopBarHeight),
                navigation = back,
            )
        },
    ) { inner ->
        Box(Modifier.fillMaxSize()) {
            LazyColumn(state = list, contentPadding = inner, modifier = Modifier.fillMaxSize()) {
                item(key = "title") { LargeTitle("Folders") }
                if (folders.isNotEmpty()) head("%,d of %,d".format(on.size, folders.size), "folders make your albums. Clean up checks all of them.")
                if (on.isNotEmpty()) {
                    item(key = "on") { SectionHeader("In your albums", count = on.size, top = Space.l) }
                    items(on, key = { it.id }) { FolderRow(it, toggle) }
                }
                if (off.isNotEmpty()) {
                    item(key = "off") { SectionHeader("Other folders", count = off.size, top = if (on.isEmpty()) Space.l else Space.Section) }
                    items(off, key = { it.id }) { FolderRow(it, toggle) }
                }
                if (folders.isEmpty())
                    item(key = "empty") { EmptyState(Icons.Outlined.Folder, "No folders yet", "Folders are listed after the gallery is read.", Modifier.padding(top = Space.s)) }
            }
            FastScroller(
                rememberScrollTarget(list),
                Modifier.align(Alignment.TopEnd).padding(top = inner.calculateTopPadding() + Space.xs, bottom = inner.calculateBottomPadding()),
            )
        }
    }
}

@Composable
private fun FolderRow(folder: FolderInfo, toggle: (FolderInfo, Boolean) -> Unit) {
    val path = folder.path.trimEnd('/').takeIf { it.isNotBlank() && !it.equals(folder.name, true) }
    ListRow(
        folder.name,
        subtitle = "%,d photos".format(folder.count) + (path?.let { " · $it" } ?: ""),
        leading = { RowThumb(folder.covers.firstOrNull()) },
        trailing = { SelectsSwitch(checked = folder.tracked, onCheckedChange = { toggle(folder, it) }) },
        onClick = { toggle(folder, !folder.tracked) },
    )
}
