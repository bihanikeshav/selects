package app.selects.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.selects.mobile.library.PersonCard
import app.selects.mobile.db.Photo
import app.selects.mobile.util.formatBytes
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassSheet
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.LoadingState
import app.selects.mobile.ui.design.PhotoTile
import app.selects.mobile.ui.design.PushedPage
import app.selects.mobile.ui.design.RowIcon
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SegmentedControl
import app.selects.mobile.ui.design.SelectionMark
import app.selects.mobile.ui.design.SheetButtons
import app.selects.mobile.ui.design.SheetText
import app.selects.mobile.ui.design.SummaryActionBar
import app.selects.mobile.ui.design.intro
import app.selects.mobile.ui.design.tileRows

/**
 * Photos of people in which none of the chosen ones was found, to clear. Nothing starts ticked. A
 * face the app could not place puts a photo under "Not sure", since it may be a chosen person after all.
 */
@Composable
fun WithoutScreen(
    people: List<PersonCard>,
    meId: Long?,
    contentPadding: PaddingValues,
    back: () -> Unit,
    /** (surely, perhaps) without these people. */
    find: suspend (Set<Long>) -> Pair<List<Photo>, List<Photo>>,
    open: (List<Photo>, Int) -> Unit,
    trash: (List<Photo>) -> Unit,
    /** Changes when photos went, so they are looked for again. */
    version: Any? = null,
    /** What [find] said last time, at once; null when it was never asked. */
    saved: suspend (Set<Long>) -> Pair<List<Photo>, List<Photo>>? = { null },
) {
    var chosen by rememberSaveable { mutableStateOf(listOfNotNull(meId)) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var ticked by rememberSaveable { mutableStateOf(setOf<Long>()) }
    var found by remember { mutableStateOf<Pair<List<Photo>, List<Photo>>?>(null) }
    var confirm by remember { mutableStateOf(false) }
    // What was found last time is shown at once, but nothing goes before it is looked up again.
    var checked by remember { mutableStateOf(false) }
    var columns by remember { mutableIntStateOf(3) }
    val pinch = rememberPinchFeedback()
    LaunchedEffect(chosen, version) {
        checked = false
        confirm = false
        if (chosen.isNotEmpty()) saved(chosen.toSet())?.let { found = it }
        val next = if (chosen.isEmpty()) null else find(chosen.toSet())
        found = next
        // Someone added may be in what was ticked: those are no longer offered.
        val offered = next?.let { (a, b) -> (a + b).mapTo(HashSet()) { it.id } }.orEmpty()
        ticked = ticked intersect offered
        checked = true
    }
    val shown = found?.let { if (tab == 0) it.first else it.second }.orEmpty()
    val going = found?.let { it.first + it.second }.orEmpty().filter { it.id in ticked }.take(TRASH_BATCH)
    BackHandler(ticked.isNotEmpty()) { ticked = emptySet() }

    PushedPage(
        "Photos without",
        contentPadding,
        back,
        modifier = Modifier.pinchColumns(columns, pinch) { columns = it },
        actionBar =
            if (found == null) null
            else {
                {
                    SummaryActionBar(
                        if (going.isEmpty()) "Nothing ticked" else "%,d going · %s".format(going.size, formatBytes(going.sumOf { it.bytes })),
                        if (going.isEmpty()) "Tick photos to clear" else TRASH_LINE,
                        "Clear",
                        enabled = going.isNotEmpty() && checked,
                    ) {
                        confirm = true
                    }
                }
            },
    ) {
        intro("Select people. Photos without them are listed.")
        item(key = "people") {
            LazyRow(contentPadding = PaddingValues(horizontal = Space.Gutter, vertical = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                items(people, key = { it.person.id }) { card ->
                    val id = card.person.id
                    val on = id in chosen
                    Column(
                        Modifier.width(64.dp).clip(Corners.Thumb).clickable(role = Role.Checkbox) { chosen = if (on) chosen - id else chosen + id }.semantics { selected = on },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box {
                            FaceAvatar(
                                card.cover,
                                card.face,
                                56.dp,
                                Modifier.then(if (on) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, Corners.Pill) else Modifier).alpha(if (on) 1f else 0.55f),
                            )
                            if (on) SelectionMark(Modifier.align(Alignment.TopEnd))
                        }
                        Text(
                            if (id == meId) "You" else card.person.name,
                            style = Selects.type.labelMedium,
                            color = if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = Space.xxs),
                        )
                    }
                }
            }
        }
        val both = found
        if (chosen.isEmpty()) {
            item(key = "nobody") { EmptyState(Icons.Outlined.Group, "Nobody chosen", "Tap the people whose photos you want to keep.", page = false) }
            return@PushedPage
        }
        if (both == null) {
            item(key = "loading") { LoadingState("Finding photos", page = false) }
            return@PushedPage
        }
        item(key = "tabs") {
            SegmentedControl(
                listOf("Not in these · %,d".format(both.first.size), "Not sure · %,d".format(both.second.size)),
                tab,
                { tab = it },
                Modifier.fillMaxWidth().padding(horizontal = Space.Gutter),
            )
        }
        item(key = "why") {
            Text(
                if (tab == 0) "Check before clearing. People far away or facing away can be missed."
                else "Somebody here could not be recognised. Look before clearing.",
                style = Selects.type.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.s),
            )
        }
        if (shown.isEmpty()) {
            item(key = "empty") { EmptyState(Icons.Outlined.TaskAlt, "Nothing here", if (tab == 0) "No photos to list. Check Not sure." else "All faces were recognised.", page = false) }
            return@PushedPage
        }
        val all = shown.all { it.id in ticked }
        item(key = "head") {
            SectionHeader(
                "Photos",
                meta = "%,d".format(shown.size),
                // Uncertain ones are only ever ticked one by one.
                action = if (tab == 1) null else if (all) "Select none" else "Select all",
                onAction = { ticked = if (all) ticked - shown.map { it.id }.toSet() else ticked + shown.map { it.id } },
                top = Space.l,
            )
        }
        tileRows(shown, { it.id }, captioned = false, columns = columns) { photo ->
            val on = photo.id in ticked
            PhotoTile(
                photo,
                Modifier.fillMaxWidth().pinchTile(pinch),
                photoModifier = Modifier.sharedPhoto(photo.id),
                selected = on,
                onClick = { ticked = if (on) ticked - photo.id else ticked + photo.id },
                onLongClick = { open(shown, shown.indexOf(photo)) },
            )
        }
    }
    if (confirm)
        GlassSheet(onDismiss = { confirm = false }, title = "Clear %,d photo%s?".format(going.size, if (going.size == 1) "" else "s")) {
            val doubtful = found?.second.orEmpty().count { it.id in ticked }
            SheetText((if (doubtful > 0) "%,d may show someone you chose. ".format(doubtful) else "") + "Restore within 30 days.")
            SheetButtons("Cancel", { confirm = false }, "Clear") {
                confirm = false
                trash(going)
            }
        }
}
