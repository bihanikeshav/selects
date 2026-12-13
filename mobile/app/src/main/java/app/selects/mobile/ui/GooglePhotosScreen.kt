package app.selects.mobile.ui

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import app.selects.mobile.ui.design.head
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
import androidx.compose.material.icons.outlined.PlayArrow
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.selects.mobile.GoogleBatchModel
import app.selects.mobile.GoogleBatches
import app.selects.mobile.GoogleUi
import app.selects.mobile.Photo
import app.selects.mobile.UiState
import app.selects.mobile.Verdict
import app.selects.mobile.Video
import app.selects.mobile.formatBytes
import app.selects.mobile.ui.design.Badge
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.Chip
import app.selects.mobile.ui.design.ChipRow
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
import app.selects.mobile.ui.design.SearchField
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SegmentedControl
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.SelectsIconButton
import app.selects.mobile.ui.design.SheetButtons
import app.selects.mobile.ui.design.SheetText
import app.selects.mobile.ui.design.SummaryActionBar
import app.selects.mobile.ui.design.intro
import app.selects.mobile.ui.design.tileRows
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.delay

const val GOOGLE_KEEP = "keep"
const val GOOGLE_REMOVE = "remove"
const val GOOGLE_WAIT = "wait"

private fun photos(count: Int) = "%,d photo%s".format(count, if (count == 1) "" else "s")

private fun videos(count: Int) = "%,d video%s".format(count, if (count == 1) "" else "s")

/** "12 photos and 2 videos". */
private fun things(list: List<Photo>): String {
    val films = list.count { it.source == GoogleBatches.VIDEO }
    return if (films == 0) photos(list.size) else if (films == list.size) videos(films) else photos(list.size - films) + " and " + videos(films)
}

private const val ANY = 0
private const val YEAR = 1
private const val MONTH = 2

private val COUNTRIES by lazy { Locale.getISOCountries().map { Locale.Builder().setRegion(it).build().getDisplayCountry(Locale.ENGLISH) }.sorted() }

/** Up to six countries whose name begins with [typed]; none once one is typed in full. */
internal fun countriesLike(typed: String): List<String> {
    val text = typed.trim()
    if (text.isEmpty() || COUNTRIES.any { it.equals(text, ignoreCase = true) }) return emptyList()
    return COUNTRIES.filter { it.startsWith(text, ignoreCase = true) }.take(6)
}

/** The way in: what sorting Google Photos is, or where the open batch stands. */
@Composable
fun GoogleRow(ui: GoogleUi, open: () -> Unit) {
    val batch = ui.saved.batch
    ListRow(
        if (batch == null) "Sort Google Photos" else batch.query?.let { "Google Photos, $it" } ?: "Google Photos batch",
        subtitle =
            when {
                batch == null -> "Download, sort and keep the best"
                ui.arrived + ui.videos == 0 -> "Tap to see what has arrived"
                else -> photos(ui.arrived) + " · " + formatBytes(ui.bytes + ui.videoBytes)
            },
        leading = { RowIcon(Icons.Outlined.CloudDownload) },
        onClick = open,
    )
}

/**
 * Google Photos, a batch at a time: choose a place, a time or both and download it in Google Photos; what arrives
 * is sorted here; finishing moves the chosen ones to the Selects album and takes the rest off the
 * phone, ready for the next batch.
 */
@Composable
fun GooglePhotosScreen(
    state: UiState,
    ui: GoogleUi,
    model: GoogleBatchModel,
    contentPadding: PaddingValues,
    back: () -> Unit,
    scan: () -> Unit,
    /** [scan], but not while the owner has reading paused. */
    poll: () -> Unit,
    loose: suspend (List<Photo>) -> List<Verdict>,
    openList: (String) -> Unit,
    pause: () -> Unit,
    resume: () -> Unit,
    finish: () -> Unit,
    askVideos: () -> Unit,
) {
    val known = remember(state.albums) { state.albums.flatMap { it.photos }.mapTo(HashSet()) { it.uri } }
    val now by rememberUpdatedState(known to state.working)
    val owner = LocalLifecycleOwner.current
    // Only while this page is in front: files keep arriving meanwhile, and are counted on return.
    LaunchedEffect(ui.saved.batch?.id) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                model.look(now.first, now.second, poll)
                delay(3_000)
            }
        }
    }
    LaunchedEffect(state.albums, state.culls, ui.saved.batch, ui.videos, ui.videoBytes) { model.sort(state, loose) }
    GooglePhotosPage(
        ui,
        state.working,
        contentPadding,
        back,
        start = { query, month, include -> model.start(query, month, include, scan) },
        openGoogle = { model.openGooglePhotos(ui.saved.batch?.query) },
        onlyBest = model::setOnlyBest,
        openList = openList,
        cancel = model::cancel,
        finish = finish,
        askVideos = askVideos,
        paused = state.paused,
        progress = { ProgressStrip(state, pause, resume) },
    )
}

@Composable
internal fun GooglePhotosPage(
    ui: GoogleUi,
    working: Boolean,
    contentPadding: PaddingValues,
    back: () -> Unit,
    start: (String?, YearMonth?, Boolean) -> Unit = { _, _, _ -> },
    openGoogle: () -> Unit = {},
    onlyBest: (Boolean) -> Unit = {},
    openList: (String) -> Unit = {},
    cancel: () -> Unit = {},
    finish: () -> Unit = {},
    askVideos: () -> Unit = {},
    today: LocalDate = LocalDate.now(),
    paused: Boolean = false,
    progress: @Composable () -> Unit = {},
) {
    val batch = ui.saved.batch
    val suggested = remember(ui.saved.months) { GoogleBatches.suggest(ui.saved.months, today) }
    var chosen by rememberSaveable(ui.saved.months.size) { mutableStateOf(suggested.toString()) }
    var year by rememberSaveable(ui.saved.months.size) { mutableIntStateOf(suggested.year) }
    var confirm by remember { mutableStateOf(false) }
    var ending by remember { mutableStateOf(false) }
    val month = YearMonth.parse(chosen)
    var place by rememberSaveable(ui.saved.batch == null, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
    var span by rememberSaveable { mutableIntStateOf(MONTH) }
    // The owner chose the time themselves: typing a place leaves it alone.
    var timed by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val search = GoogleBatches.query(place.text, year.takeIf { span == YEAR }, month.takeIf { span == MONTH })
    val countries = remember(place.text) { countriesLike(place.text) }
    val plan = ui.plan
    val ready = batch != null && plan != null && plan.photos > 0 && ui.settled && ui.unread == 0 && !working && !ui.finishing

    PushedPage(
        "Google Photos",
        contentPadding,
        back,
        actionBar = {
            when {
                batch == null ->
                    SummaryActionBar(search ?: "Name a place or a time", if (search != null) "Opens Google Photos" else "To find in Google Photos", "Open", enabled = search != null) {
                        start(search, month.takeIf { span == MONTH && place.text.isBlank() }, false)
                    }
                plan != null && plan.photos > 0 ->
                    SummaryActionBar(
                        "Frees " + formatBytes(plan.freed),
                        when {
                            ui.finishing -> "Finishing"
                            ui.unread > 0 || working || !ui.settled -> "Still sorting"
                            else -> "Then the next batch"
                        },
                        "Finish",
                        enabled = ready,
                    ) { confirm = true }
                else -> GlassActionBar { SelectsButton("Open Google Photos", openGoogle, Modifier.weight(1f), size = ButtonSize.L) }
            }
        },
    ) {
        if (batch == null) {
            if (ui.free > 0) head(formatBytes(ui.free), "free for photos to download and sort.") else intro("Choose photos to download and sort.")
            item(key = "where") {
                SearchField(
                    place,
                    {
                        // Naming a place asks for all of it, until a time is chosen.
                        if (!timed) span = if (it.text.isBlank()) MONTH else ANY
                        place = it
                    },
                    "Country or city, if any",
                    Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.m),
                    imeAction = ImeAction.Done,
                    onSearch = { focus.clearFocus() },
                )
            }
            if (countries.isNotEmpty())
                item(key = "countries") {
                    ChipRow(Modifier.padding(top = Space.xs)) {
                        countries.forEach { c ->
                            Chip(c, false, {
                                place = TextFieldValue(c, TextRange(c.length))
                                if (!timed) span = ANY
                                focus.clearFocus()
                            })
                        }
                    }
                }
            item(key = "when") {
                SegmentedControl(
                    listOf("Any time", "Year", "Month"),
                    span,
                    {
                        span = it
                        timed = true
                    },
                    Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.m),
                )
            }
            if (span != ANY)
                item(key = "year") {
                    Row(Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.xs, top = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                        Text("$year", style = Selects.type.titleLarge, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                        SelectsIconButton(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Year before", { year-- })
                        SelectsIconButton(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Year after", { if (year < today.year) year++ })
                    }
                }
            if (span == MONTH)
                item(key = "months") {
                    Column(Modifier.padding(horizontal = Space.Gutter), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        (1..12).chunked(4).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                                row.forEach { m ->
                                    val at = YearMonth.of(year, m)
                                    val done = at in ui.saved.months
                                    SelectsButton(
                                        at.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH),
                                        {
                                            chosen = at.toString()
                                            timed = true
                                        },
                                        Modifier.weight(1f),
                                        kind = if (at == month) ButtonKind.Primary else if (done) ButtonKind.Quiet else ButtonKind.Secondary,
                                        enabled = !at.isAfter(YearMonth.from(today)),
                                        contentDescription = GoogleBatches.label(at) + if (done) ", sorted" else "",
                                    )
                                }
                            }
                        }
                    }
                }
            if (span == MONTH && ui.saved.months.isNotEmpty())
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
                    "Google Photos opens with your search. If the search is empty, paste it.",
                    "Select the photos and videos and tap Download.",
                    "Return to this page. Photos are sorted as they arrive.",
                )
            }
            if (!ui.videosAllowed || ui.arrived > 0 || ui.videos > 0 || ui.saved.waiting.isNotEmpty()) item(key = "facts") {
                InsetGroup(Modifier.padding(top = Space.l)) {
                    if (!ui.videosAllowed) ListRow("Videos", subtitle = "Not allowed. Not changed.", trailing = { SelectsButton("Allow", askVideos, kind = ButtonKind.Secondary, size = ButtonSize.S) })
                    if (ui.arrived > 0 || ui.videos > 0)
                        ListRow(
                            listOfNotNull(photos(ui.arrived).takeIf { ui.arrived > 0 }, videos(ui.videos).takeIf { ui.videos > 0 }).joinToString(" and ") + " here",
                            subtitle = formatBytes(ui.bytes + ui.videoBytes) + " in Restored",
                            trailing = { SelectsButton("Sort these", { start(null, null, true) }, kind = ButtonKind.Secondary, size = ButtonSize.S) },
                        )
                    if (ui.saved.waiting.isNotEmpty()) ListRow(photos(ui.saved.waiting.size) + " waiting", subtitle = "Kept until the trip is complete")
                }
            }
            if (ui.marks.isNotEmpty()) {
                item(key = "list-head") { SectionHeader("Sorted so far") }
                item(key = "list") {
                    InsetGroup {
                        ListRow("Picked", trailing = { RowValue("%,d".format(ui.marks["picked"] ?: 0)) })
                        ListRow("Good, not in Best", trailing = { RowValue("%,d".format(ui.marks["fine"] ?: 0)) })
                        ListRow("Weak", subtitle = "Listed to delete from Google Photos", trailing = { RowValue("%,d".format(ui.marks["weak"] ?: 0)) })
                    }
                }
            }
            return@PushedPage
        }
        val nothing = ui.arrived == 0 && ui.videos == 0
        if (nothing) intro(batch.query ?: "Photos already downloaded")
        else head(formatBytes(ui.bytes + ui.videoBytes), "in " + listOfNotNull(photos(ui.arrived).takeIf { ui.arrived > 0 }, videos(ui.videos).takeIf { ui.videos > 0 }).joinToString(" and ") + (batch.query?.let { " from $it" } ?: " already downloaded") + ".")
        item(key = "arrived") {
            InsetGroup(Modifier.padding(top = Space.m)) {
                ListRow(
                    if (nothing) "Nothing has arrived yet" else "${formatBytes(ui.free)} free",
                    subtitle = if (ui.free in 1 until LOW_SPACE) (if (nothing) "${formatBytes(ui.free)} free. " else "") + "Finish this batch first." else if (nothing) "${formatBytes(ui.free)} free" else "On this phone",
                    trailing = { SelectsButton(if (nothing) "Open" else "Add more", openGoogle, kind = ButtonKind.Secondary, size = ButtonSize.S) },
                )
                if (ui.videos > 0) ListRow(videos(ui.videos), subtitle = formatBytes(ui.videoBytes) + " · removed unless you keep them")
            }
        }
        if (working || paused) item(key = "progress") { Box(Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.m)) { progress() } }
        if (plan != null && plan.photos > 0) {
            item(key = "sort-head") { SectionHeader("The sort") }
            item(key = "sort") {
                InsetGroup {
                    InsetControl("Keep on this phone") {
                        SegmentedControl(listOf("Only the best", "All but weak"), if (batch.onlyBest) 0 else 1, { onlyBest(it == 0) }, Modifier.fillMaxWidth().padding(top = Space.s))
                    }
                    Side("Keep", plan.keep, "To the Selects album") { openList(GOOGLE_KEEP) }
                    Side("Remove", plan.remove, "Stay in Google Photos") { openList(GOOGLE_REMOVE) }
                    if (plan.waiting.isNotEmpty()) Side("Wait", plan.waiting, "The trip may continue in the next batch") { openList(GOOGLE_WAIT) }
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
                "Keeps " + things(plan.keep) + " in the Selects album. " +
                    "Deletes " + things(plan.remove) + " from this phone for good, which frees " + formatBytes(plan.freed) + ". " +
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
    var playing by remember { mutableStateOf<Video?>(null) }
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
        open = { photo ->
            if (photo.source == GoogleBatches.VIDEO) playing = ui.films.firstOrNull { it.uri == photo.uri }
            else list.filter { it.source != GoogleBatches.VIDEO }.let { open(it, it.indexOf(photo)) }
        },
        length = { photo -> ui.films.firstOrNull { it.uri == photo.uri }?.durationMs },
    )
    playing?.let { VideoPlayer(it, { playing = null }) }
}

@Composable
internal fun GoogleListPage(
    kind: String,
    list: List<Photo>,
    contentPadding: PaddingValues,
    back: () -> Unit,
    move: (List<Photo>) -> Unit,
    dontWait: () -> Unit,
    open: (Photo) -> Unit,
    length: (Photo) -> Long? = { null },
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
        if (list.isEmpty()) {
            item(key = "empty") { EmptyState(Icons.Outlined.CloudDownload, "Nothing here", "The list updates as you choose.") }
            return@PushedPage
        }
        head(
            formatBytes(list.sumOf { it.bytes }),
            "in " + things(list) + ". " +
                when (kind) {
                    GOOGLE_KEEP -> "Tap photos to remove from this phone."
                    GOOGLE_REMOVE -> "Tap photos to keep on this phone."
                    else -> "The trip may continue in the next batch."
                },
        )
        item(key = "gap") { Spacer(Modifier.height(Space.m)) }
        tileRows(list, { it.id }, captioned = false, columns = 3) { photo ->
            val on = photo.id in picked
            PhotoTile(
                photo,
                Modifier.fillMaxWidth(),
                selected = on,
                onClick = { picked = if (on) picked - photo.id else picked + photo.id },
                onLongClick = { open(photo) },
                badge = if (photo.source == GoogleBatches.VIDEO) ({ Badge(length(photo)?.let { "%d:%02d".format(it / 60_000, it / 1000 % 60) } ?: "Video", icon = Icons.Outlined.PlayArrow) }) else null,
            )
        }
    }
}
