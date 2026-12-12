package app.selects.mobile.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.selects.mobile.GoogleBatchModel
import app.selects.mobile.GoogleBatches
import app.selects.mobile.GoogleUi
import app.selects.mobile.Photo
import app.selects.mobile.UiState
import app.selects.mobile.Verdict
import app.selects.mobile.formatBytes
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.Flush
import app.selects.mobile.ui.design.GlassActionBar
import app.selects.mobile.ui.design.GlassSheet
import app.selects.mobile.ui.design.InsetControl
import app.selects.mobile.ui.design.InsetGroup
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.PhotoTile
import app.selects.mobile.ui.design.PushedPage
import app.selects.mobile.ui.design.RowIcon
import app.selects.mobile.ui.design.RowThumb
import app.selects.mobile.ui.design.RowValue
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SegmentedControl
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.SelectsIconButton
import app.selects.mobile.ui.design.SheetButtons
import app.selects.mobile.ui.design.SheetText
import app.selects.mobile.ui.design.SummaryActionBar
import app.selects.mobile.ui.design.intro
import app.selects.mobile.ui.design.tileRows
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.delay

const val GOOGLE_KEEP = "keep"
const val GOOGLE_REMOVE = "remove"
const val GOOGLE_WAIT = "wait"

private fun photos(count: Int) = "%,d photo%s".format(count, if (count == 1) "" else "s")

/** The way in: what sorting Google Photos is, or where the open batch stands. */
@Composable
fun GoogleRow(ui: GoogleUi, open: () -> Unit) {
    val batch = ui.saved.batch
    ListRow(
        if (batch == null) "Sort Google Photos" else batch.month?.let { "Google Photos, " + GoogleBatchModel.label(it) } ?: "Google Photos batch",
        subtitle =
            when {
                ui.proof != null -> "One photo to check before going on"
                batch == null -> "Download a month, keep the best"
                ui.arrived == 0 -> "Tap to see what has arrived"
                else -> photos(ui.arrived) + " · " + formatBytes(ui.bytes)
            },
        leading = { RowIcon(Icons.Outlined.CloudDownload) },
        onClick = open,
    )
}

/**
 * Google Photos, a batch at a time: choose a month and download it in Google Photos; what arrives
 * is sorted here; finishing moves the chosen ones to the Selects album and takes the rest off the
 * phone, ready for the next month.
 */
@Composable
fun GooglePhotosScreen(
    state: UiState,
    ui: GoogleUi,
    model: GoogleBatchModel,
    contentPadding: PaddingValues,
    back: () -> Unit,
    scan: () -> Unit,
    loose: suspend (List<Photo>) -> List<Verdict>,
    openList: (String) -> Unit,
    pause: () -> Unit,
    resume: () -> Unit,
    finish: () -> Unit,
) {
    val known = remember(state.albums) { state.albums.flatMap { it.photos }.mapTo(HashSet()) { it.uri } }
    val now by rememberUpdatedState(known to state.working)
    val owner = LocalLifecycleOwner.current
    // Only while this page is in front: files keep arriving meanwhile, and are counted on return.
    LaunchedEffect(ui.saved.batch?.id) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                model.look(now.first, now.second, scan)
                delay(3_000)
            }
        }
    }
    LaunchedEffect(state.albums, state.culls, ui.saved.batch) { model.sort(state, loose) }
    GooglePhotosPage(
        ui,
        state.working,
        contentPadding,
        back,
        start = { month, include -> model.start(month, include, scan) },
        openGoogle = { model.openGooglePhotos(ui.saved.batch?.month) },
        onlyBest = model::setOnlyBest,
        openList = openList,
        cancel = model::cancel,
        proved = { model.proved(it) },
        finish = finish,
        progress = { ProgressStrip(state, pause, resume) },
    )
}

@Composable
internal fun GooglePhotosPage(
    ui: GoogleUi,
    working: Boolean,
    contentPadding: PaddingValues,
    back: () -> Unit,
    start: (YearMonth?, Boolean) -> Unit = { _, _ -> },
    openGoogle: () -> Unit = {},
    onlyBest: (Boolean) -> Unit = {},
    openList: (String) -> Unit = {},
    cancel: () -> Unit = {},
    proved: (Boolean) -> Unit = {},
    finish: () -> Unit = {},
    today: LocalDate = LocalDate.now(),
    progress: @Composable () -> Unit = {},
) {
    val batch = ui.saved.batch
    val suggested = remember(ui.saved.months) { GoogleBatches.suggest(ui.saved.months, today) }
    var chosen by rememberSaveable(ui.saved.months.size) { mutableStateOf(suggested.toString()) }
    var year by rememberSaveable(ui.saved.months.size) { mutableIntStateOf(suggested.year) }
    var confirm by remember { mutableStateOf(false) }
    var ending by remember { mutableStateOf(false) }
    val month = YearMonth.parse(chosen)
    val plan = ui.plan
    val ready = batch != null && plan != null && plan.photos > 0 && ui.unread == 0 && !working && !ui.finishing

    PushedPage(
        "Google Photos",
        contentPadding,
        back,
        actionBar = {
            when {
                ui.proof != null ->
                    GlassActionBar {
                        SelectsButton("It's gone", { proved(false) }, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.L)
                        SelectsButton("It's there", { proved(true) }, Modifier.weight(1f), size = ButtonSize.L)
                    }
                batch == null -> GlassActionBar { SelectsButton("Download " + GoogleBatchModel.label(month), { start(month, false) }, Modifier.weight(1f), size = ButtonSize.L) }
                plan != null && plan.photos > 0 ->
                    SummaryActionBar(
                        if (ui.blocked) "Keeps %,d".format(plan.keep.size) else "Frees " + formatBytes(plan.freed),
                        when {
                            ui.finishing -> "Finishing"
                            ui.unread > 0 || working -> "Still sorting"
                            else -> "Then the next batch"
                        },
                        "Finish",
                        enabled = ready,
                    ) { confirm = true }
                else -> GlassActionBar { SelectsButton("Open Google Photos", openGoogle, Modifier.weight(1f), size = ButtonSize.L) }
            }
        },
    ) {
        if (ui.proof != null) {
            intro("One photo was taken off this phone, to be sure.")
            item(key = "proof") {
                InsetGroup(Modifier.padding(top = Space.m)) {
                    ListRow(
                        if (ui.proofTaken > 0) Instant.ofEpochMilli(ui.proofTaken).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH)) else "Find this photo",
                        subtitle = ui.proof,
                        leading = { RowThumb(ui.proofFile?.let(::copyOf)) },
                        trailing = { SelectsButton("Open", openGoogle, kind = ButtonKind.Secondary, size = ButtonSize.S) },
                    )
                }
            }
            item(key = "proof-why") {
                Steps(
                    "Look for it in Google Photos.",
                    "If it is still there, removing photos here is safe, and you won't be asked again.",
                    "If it is gone, it comes back to this phone and nothing more is removed.",
                )
            }
            return@PushedPage
        }
        if (batch == null) {
            intro("Sort your cloud photos a month at a time.")
            item(key = "year") {
                Row(Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.xs, top = Space.m), verticalAlignment = Alignment.CenterVertically) {
                    Text("$year", style = Selects.type.titleLarge, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    SelectsIconButton(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Year before", { year-- })
                    SelectsIconButton(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Year after", { if (year < today.year) year++ })
                }
            }
            item(key = "months") {
                Column(Modifier.padding(horizontal = Space.Gutter), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    (1..12).chunked(4).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                            row.forEach { m ->
                                val at = YearMonth.of(year, m)
                                val done = at in ui.saved.months
                                SelectsButton(
                                    at.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH),
                                    { chosen = at.toString() },
                                    Modifier.weight(1f),
                                    kind = if (at == month) ButtonKind.Primary else if (done) ButtonKind.Quiet else ButtonKind.Secondary,
                                    enabled = !at.isAfter(YearMonth.from(today)),
                                    contentDescription = GoogleBatchModel.label(at) + if (done) ", sorted" else "",
                                )
                            }
                        }
                    }
                }
            }
            if (ui.saved.months.isNotEmpty())
                item(key = "done") {
                    Text(
                        "Months without a box are already sorted.",
                        style = Selects.type.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.xs),
                    )
                }
            item(key = "how") {
                Steps(
                    "Google Photos opens. Paste the month in its search: it is already copied.",
                    "Select the photos and tap Download.",
                    "Come back here. They are sorted as they arrive, with their dates and places.",
                )
            }
            item(key = "facts") {
                InsetGroup(Modifier.padding(top = Space.l)) {
                    ListRow("Free space", trailing = { RowValue(formatBytes(ui.free)) })
                    if (ui.arrived > 0)
                        ListRow(
                            photos(ui.arrived) + " already here",
                            subtitle = formatBytes(ui.bytes) + " in Restored",
                            trailing = { SelectsButton("Sort these", { start(null, true) }, kind = ButtonKind.Secondary, size = ButtonSize.S) },
                        )
                    if (ui.saved.waiting.isNotEmpty()) ListRow(photos(ui.saved.waiting.size) + " waiting", subtitle = "For the rest of their trip")
                }
            }
            if (ui.marks.isNotEmpty()) {
                item(key = "list-head") { SectionHeader("Sorted so far") }
                item(key = "list") {
                    InsetGroup {
                        ListRow("Picked", trailing = { RowValue("%,d".format(ui.marks["picked"] ?: 0)) })
                        ListRow("Good, not picked", trailing = { RowValue("%,d".format(ui.marks["fine"] ?: 0)) })
                        ListRow("Weak", subtitle = "Listed, to clear from Google later", trailing = { RowValue("%,d".format(ui.marks["weak"] ?: 0)) })
                    }
                }
            }
            return@PushedPage
        }
        intro(batch.month?.let { GoogleBatchModel.label(it) } ?: "Photos already downloaded")
        item(key = "arrived") {
            InsetGroup(Modifier.padding(top = Space.m)) {
                ListRow(
                    if (ui.arrived == 0) "Nothing has arrived yet" else photos(ui.arrived) + " · " + formatBytes(ui.bytes),
                    subtitle = if (ui.free in 1 until LOW_SPACE) "Only ${formatBytes(ui.free)} free: finish this one first" else "${formatBytes(ui.free)} free",
                    trailing = { SelectsButton(if (ui.arrived == 0) "Open" else "Add more", openGoogle, kind = ButtonKind.Secondary, size = ButtonSize.S) },
                )
                if (ui.videos > 0) ListRow("%,d video%s".format(ui.videos, if (ui.videos == 1) "" else "s"), subtitle = "Stay in Restored, never removed here")
            }
        }
        if (working) item(key = "progress") { Box(Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.m)) { progress() } }
        if (plan != null && plan.photos > 0) {
            item(key = "sort-head") { SectionHeader("The sort") }
            item(key = "sort") {
                InsetGroup {
                    InsetControl("Keep on this phone") {
                        SegmentedControl(listOf("Only the best", "All but weak"), if (batch.onlyBest) 0 else 1, { onlyBest(it == 0) }, Modifier.fillMaxWidth().padding(top = Space.s))
                    }
                    Side("Keep", plan.keep, "To the Selects album") { openList(GOOGLE_KEEP) }
                    Side(if (ui.blocked) "Not picked" else "Remove", plan.remove, if (ui.blocked) "Stay in Restored" else "Stay in Google Photos") { openList(GOOGLE_REMOVE) }
                    if (plan.waiting.isNotEmpty()) Side("Wait", plan.waiting, "Their trip may go on") { openList(GOOGLE_WAIT) }
                }
            }
        }
        item(key = "cancel") {
            SelectsButton("Stop this batch", { ending = true }, Modifier.padding(start = Space.Gutter, top = Space.l), kind = ButtonKind.Tertiary, flush = Flush.Start)
        }
    }
    if (confirm && plan != null)
        GlassSheet(onDismiss = { confirm = false }, title = "Finish this batch?") {
            SheetText(
                "Keeps " + photos(plan.keep.size) + " in the Selects album. " +
                    (if (ui.blocked) "" else "Deletes " + photos(plan.remove.size) + " from this phone for good, which frees " + formatBytes(plan.freed) + ". ") +
                    "Google Photos keeps its own copies. Android asks you before each step."
            )
            SheetButtons("Cancel", { confirm = false }, "Finish") {
                confirm = false
                finish()
            }
        }
    if (ending)
        GlassSheet(onDismiss = { ending = false }, title = "Stop this batch?") {
            SheetText("Every downloaded photo stays in Restored. Nothing is moved or removed.")
            SheetButtons("Keep sorting", { ending = false }, "Stop") {
                ending = false
                cancel()
            }
        }
}

/** The kept copy, as a photo to show. */
private fun copyOf(path: String) =
    Photo(id = -1, uri = Uri.fromFile(File(path)).toString(), name = "", status = "ready", preview = null, score = null, reason = null, decision = "unreviewed", error = null)

/** Below this, downloading more may fill the phone. */
private const val LOW_SPACE = 3L * 1_073_741_824

@Composable
private fun Side(title: String, photos: List<Photo>, detail: String, open: () -> Unit) =
    ListRow(title, subtitle = detail, leading = { RowThumb(photos.firstOrNull()) }, value = "%,d".format(photos.size), onClick = if (photos.isEmpty()) null else open)

/** What to do, as short numbered lines. */
@Composable
private fun Steps(vararg lines: String) {
    Column(Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        lines.forEachIndexed { i, line ->
            Row {
                Text("${i + 1}", style = Selects.type.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = Space.s))
                Text(line, style = Selects.type.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

/** One side of the sort as a grid: tap photos that belong on the other side, hold to look. */
@Composable
fun GoogleListScreen(
    kind: String,
    ui: GoogleUi,
    model: GoogleBatchModel,
    contentPadding: PaddingValues,
    back: () -> Unit,
    loose: suspend (List<Photo>) -> List<Verdict>,
    state: UiState,
    open: (List<Photo>, Int) -> Unit,
) {
    // A choice made here is sorted in at once, so the grid shows it.
    LaunchedEffect(state.albums, state.culls, ui.saved.batch) { model.sort(state, loose) }
    val list = ui.plan?.let { p -> when (kind) { GOOGLE_KEEP -> p.keep; GOOGLE_REMOVE -> p.remove; else -> p.waiting } }.orEmpty()
    GoogleListPage(
        kind,
        list,
        contentPadding,
        back,
        move = { model.choose(it, kind != GOOGLE_KEEP) },
        dontWait = {
            model.dontWait()
            back()
        },
        open = open,
    )
}

@Composable
internal fun GoogleListPage(
    kind: String,
    list: List<Photo>,
    contentPadding: PaddingValues,
    back: () -> Unit,
    move: (List<Photo>) -> Unit,
    dontWait: () -> Unit,
    open: (List<Photo>, Int) -> Unit,
) {
    var picked by rememberSaveable(kind) { mutableStateOf(setOf<Long>()) }
    val chosen = list.filter { it.id in picked }
    val button = if (kind == GOOGLE_KEEP) "Remove" else "Keep"
    PushedPage(
        when (kind) { GOOGLE_KEEP -> "Keep"; GOOGLE_REMOVE -> "Remove"; else -> "Waiting" },
        contentPadding,
        back,
        actionBar = {
            GlassActionBar {
                if (kind == GOOGLE_WAIT) SelectsButton("Don't wait", dontWait, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.L)
                SelectsButton(
                    if (chosen.isEmpty()) button else "$button %,d".format(chosen.size),
                    {
                        move(chosen)
                        picked = emptySet()
                    },
                    Modifier.weight(1f),
                    size = ButtonSize.L,
                    enabled = chosen.isNotEmpty(),
                )
            }
        },
    ) {
        intro(
            when (kind) {
                GOOGLE_KEEP -> "Tap any you don't need on this phone."
                GOOGLE_REMOVE -> "Tap any you want to keep on this phone."
                else -> "Their trip may go on in the next batch."
            }
        )
        if (list.isEmpty()) {
            item(key = "empty") { EmptyState(Icons.Outlined.CloudDownload, "Nothing here", "Photos change sides as you choose.") }
            return@PushedPage
        }
        item(key = "head") { SectionHeader("Photos", meta = "%,d · %s".format(list.size, formatBytes(list.sumOf { it.bytes })), top = Space.l) }
        tileRows(list, { it.id }, captioned = false, columns = 3) { photo ->
            val on = photo.id in picked
            PhotoTile(
                photo,
                Modifier.fillMaxWidth(),
                selected = on,
                onClick = { picked = if (on) picked - photo.id else picked + photo.id },
                onLongClick = { open(list, list.indexOf(photo)) },
            )
        }
    }
}
