package app.selects.mobile.ui

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import app.selects.mobile.ui.design.SelectsSwitch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.selects.mobile.AppSettings
import app.selects.mobile.HomeTown
import app.selects.mobile.OfflinePlaces
import app.selects.mobile.UiState
import app.selects.mobile.formatBytes
import app.selects.mobile.Updates
import app.selects.mobile.ml.ModelStatus
import app.selects.mobile.ml.ModelsViewModel
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.LargeTitle
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.RowChevron
import app.selects.mobile.ui.design.RowValue
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SegmentedControl
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.SelectsIconButton
import app.selects.mobile.ui.design.TopBarHeight
import app.selects.mobile.ui.design.scrolledPast
import app.selects.mobile.ui.design.scrolledUnder
import app.selects.mobile.ui.design.InsetGroup
import app.selects.mobile.ui.design.InsetControl
import app.selects.mobile.ui.design.intro
import app.selects.mobile.ui.design.SearchField

/**
 * What the owner controls, as grouped inset sections (no dividers: rows are grouped by their
 * panel and spaced by their own height). Power-user detail (models, health) lives under Advanced.
 */
@Composable
fun SettingsScreen(
    state: UiState,
    contentPadding: PaddingValues,
    back: () -> Unit,
    openFolders: () -> Unit,
    openHomeTowns: () -> Unit,
    openAdvanced: () -> Unit,
    changed: () -> Unit,
    /** "Teach it your taste" across the latest trips. */
    teach: (() -> Unit)? = null,
    liked: () -> Unit = {},
    clearTaste: () -> Unit = {},
    openTotals: () -> Unit = {},
) {
    var clearing by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var strictness by remember { mutableStateOf(AppSettings.strictness(context)) }
    var blur by remember { mutableStateOf(AppSettings.keepMotionBlur(context)) }
    var eyes by remember { mutableStateOf(AppSettings.myEyesFirst(context)) }
    var charging by remember { mutableStateOf(AppSettings.chargingOnly(context)) }
    var abroadByCity by remember { mutableStateOf(AppSettings.tripsAbroadByCity(context)) }
    val tracked = state.folders.count { it.tracked }
    val list = rememberLazyListState()
    val topInset = contentPadding.calculateTopPadding()
    val picky = listOf("GENTLE" to "Gentle", "BALANCED" to "Balanced", "RUTHLESS" to "Ruthless")
    GlassScaffold(
        contentPadding,
        topBar = {
            GlassTopBar(
                "Settings",
                topInset = topInset,
                scrolledUnder = list.scrolledUnder(),
                showTitle = list.scrolledPast(0, topInset + TopBarHeight),
                navigation = back,
            )
        },
    ) { inner ->
        LazyColumn(state = list, contentPadding = inner, modifier = Modifier.fillMaxSize()) {
            item(key = "title") { LargeTitle("Settings") }
            item(key = "smarts") { Box(Modifier.padding(top = Space.s)) { PhotoSmarts() } }
            item(key = "picking-head") { SectionHeader("Picking") }
            item(key = "picking") {
                InsetGroup {
                    InsetControl("How picky") {
                        SegmentedControl(
                            picky.map { it.second },
                            picky.indexOfFirst { it.first == strictness }.let { if (it < 0) 1 else it },
                            { i ->
                                strictness = picky[i].first
                                AppSettings.setStrictness(context, picky[i].first)
                                changed()
                            },
                            Modifier.fillMaxWidth().padding(top = Space.s),
                        )
                        Text(
                            when (strictness) {
                                "GENTLE" -> "About 1 in 8 photos makes Best."
                                "RUTHLESS" -> "About 1 in 20 photos makes Best."
                                else -> "About 1 in 12 photos makes Best."
                            },
                            style = Selects.type.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            modifier = Modifier.padding(top = Space.xs),
                        )
                    }
                    Toggle("Keep artistic motion blur", "Never flags panning or long exposures as weak", blur) {
                        blur = it
                        AppSettings.setKeepMotionBlur(context, it)
                        changed()
                    }
                    Toggle("Your eyes open comes first", "In group shots, you over friends", eyes) {
                        eyes = it
                        AppSettings.setMyEyesFirst(context, it)
                        changed()
                    }
                }
            }
            if (teach != null) {
                item(key = "taste-head") { SectionHeader("Your taste") }
                item(key = "taste") {
                    InsetGroup {
                        ListRow("Teach it your taste", subtitle = "Tap the photos you like", link = true, onClick = teach)
                        ListRow("Photos you like", subtitle = "What Best is learned from", trailing = { RowChevron() }, onClick = liked)
                        ListRow("Clear your taste", subtitle = "Start again from nothing", onClick = { clearing = true })
                    }
                }
            }
            item(key = "appearance-head") { SectionHeader("Appearance") }
            item(key = "appearance") {
                InsetGroup {
                    InsetControl("Theme") {
                        SegmentedControl(
                            listOf("System", "Light", "Dark"),
                            Appearance.mode.ordinal,
                            { i ->
                                val mode = ThemeMode.entries[i]
                                Appearance.mode = mode
                                AppSettings.setThemeMode(context, mode.name)
                            },
                            Modifier.fillMaxWidth().padding(top = Space.s),
                        )
                    }
                    Toggle("Reduce transparency", "Solid bars instead of frosted glass", Appearance.reduceTransparency) {
                        Appearance.reduceTransparency = it
                        AppSettings.setReduceTransparency(context, it)
                    }
                }
            }
            item(key = "library-head") { SectionHeader("Library") }
            item(key = "library") {
                InsetGroup {
                    ListRow(
                        "Folders",
                        trailing = {
                            RowValue("Camera" + if (tracked > 1) " + ${tracked - 1}" else "")
                            RowChevron()
                        },
                        onClick = openFolders,
                    )
                    val towns = state.homeTowns.map { it.name } + listOfNotNull(state.detectedHome?.takeIf { d -> state.homeTowns.none { it.name == d } })
                    ListRow(
                        "Home towns",
                        subtitle = "Never counted as trips",
                        trailing = {
                            RowValue(
                                when {
                                    towns.isEmpty() -> "Add"
                                    towns.size == 1 -> towns[0]
                                    else -> "${towns[0]} + ${towns.size - 1}"
                                }
                            )
                            RowChevron()
                        },
                        onClick = openHomeTowns,
                    )
                    InsetControl("Trips abroad") {
                        SegmentedControl(
                            listOf("By country", "By city"),
                            if (abroadByCity) 1 else 0,
                            { i ->
                                abroadByCity = i == 1
                                AppSettings.setTripsAbroadByCity(context, i == 1)
                                changed()
                            },
                            Modifier.fillMaxWidth().padding(top = Space.s),
                        )
                    }
                    Toggle("Only work while charging", null, charging) {
                        charging = it
                        AppSettings.setChargingOnly(context, it)
                    }
                }
            }
            item(key = "app-head") { SectionHeader("App") }
            item(key = "app") {
                val update by Updates.state.collectAsStateWithLifecycle()
                UpdateSettings(update)
            }
            item(key = "advanced") {
                InsetGroup(Modifier.padding(top = Space.l)) {
                    ListRow("Your totals", trailing = { RowValue(formatBytes(state.totals.bytes)); RowChevron() }, onClick = openTotals)
                    ListRow("Advanced and diagnostics", onClick = openAdvanced)
                }
            }
        }
    }
    if (clearing) ClearTasteSheet({ clearing = false }, clearTaste)
}

/** All on-device models as one thing: ready, downloading, or one button to get them. */
@Composable
private fun PhotoSmarts(model: ModelsViewModel = viewModel()) {
    val ui by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val rows = ui.rows
    val total = rows.sumOf { it.spec.bytes }
    val size = Formatter.formatShortFileSize(context, total)
    val downloading = rows.filter { it.status == ModelStatus.DOWNLOADING || it.status == ModelStatus.QUEUED }
    val done = rows.sumOf { if (it.status == ModelStatus.READY) it.spec.bytes else it.done }
    val (title, detail, action) =
        when {
            rows.isEmpty() && ui.checking -> Triple("Getting AI photo picking ready", "One moment", null)
            // The technical reason (host, exception) stays in Advanced; here it is plain words.
            rows.isEmpty() -> Triple("Couldn't download models", "Check your connection", "Try again")
            downloading.isNotEmpty() -> Triple("Downloading AI photo picking", "${Formatter.formatShortFileSize(context, done)} of $size", null)
            rows.any { it.status == ModelStatus.FAILED } -> Triple("Download stopped", "Resumes where it stopped", "Try again")
            rows.all { it.status == ModelStatus.READY } -> Triple("AI photo picking is on", "Runs on this phone · $size", null)
            rows.any { it.status == ModelStatus.UPDATE_AVAILABLE } -> Triple("Update ready", "Better picking · $size", "Update")
            else -> Triple("Turn on AI photo picking", "Finds your best shots, on this phone · $size", "Download")
        }
    InsetGroup {
        ListRow(
            title,
            subtitle = detail,
            trailing =
                action?.let {
                    {
                        SelectsButton(
                            it,
                            {
                                when (it) {
                                    "Try again" -> if (rows.isEmpty()) model.check() else model.downloadAll()
                                    else -> model.downloadAll()
                                }
                            },
                            kind = ButtonKind.Primary,
                            size = ButtonSize.S,
                        )
                    }
                },
        )
        // The bar's slot is reserved while downloading, so the panel does not grow mid-download.
        if (downloading.isNotEmpty() && total > 0)
            LinearProgressIndicator(
                progress = { (done.toFloat() / total).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, bottom = Space.s).height(2.dp),
                drawStopIndicator = {},
            )
    }
}

/** Places the owner lives. Typed by name, matched against the offline place list. */
@Composable
fun HomeTownsScreen(
    state: UiState,
    contentPadding: PaddingValues,
    back: () -> Unit,
    search: (String) -> List<OfflinePlaces.Place>,
    describe: (OfflinePlaces.Place) -> String,
    add: (OfflinePlaces.Place) -> Unit,
    remove: (HomeTown) -> Unit,
) {
    var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
    val results = remember(query.text) { search(query.text) }
    val list = rememberLazyListState()
    val topInset = contentPadding.calculateTopPadding()
    val detected = state.detectedHome?.takeIf { d -> state.homeTowns.none { it.name == d } }
    GlassScaffold(
        contentPadding,
        topBar = {
            GlassTopBar(
                "Home towns",
                topInset = topInset,
                scrolledUnder = list.scrolledUnder(),
                showTitle = list.scrolledPast(0, topInset + TopBarHeight),
                navigation = back,
            )
        },
    ) { inner ->
        LazyColumn(state = list, contentPadding = inner, modifier = Modifier.fillMaxSize()) {
            item(key = "title") { LargeTitle("Home towns") }
            intro("Photos within 60 km of these never count as trips.")
            item(key = "towns-head") { SectionHeader("Your towns", count = state.homeTowns.size.takeIf { it > 0 }, top = Space.l) }
            item(key = "towns") {
                InsetGroup {
                    detected?.let { ListRow(it, subtitle = "Found from your photos") }
                    state.homeTowns.forEach { town ->
                        ListRow(
                            town.name,
                            trailing = { SelectsIconButton(Icons.Outlined.Close, "Remove ${town.name}", { remove(town) }, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                        )
                    }
                    if (state.homeTowns.isEmpty() && state.detectedHome == null) ListRow("None yet", subtitle = "Search below to add one")
                }
            }
            item(key = "add-head") { SectionHeader("Add a town") }
            item(key = "field") {
                SearchField(query, { query = it }, "Town or city", Modifier.fillMaxWidth().padding(horizontal = Space.Gutter))
            }
            items(results, key = { it.id }) { place ->
                ListRow(
                    describe(place),
                    onClick = {
                        add(place)
                        query = TextFieldValue("")
                    },
                )
            }
        }
    }
}

@Composable
private fun Toggle(title: String, detail: String?, on: Boolean, set: (Boolean) -> Unit) {
    ListRow(title, subtitle = detail, trailing = { SelectsSwitch(checked = on, onCheckedChange = set) }, onClick = { set(!on) })
}
