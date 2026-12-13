package app.selects.mobile.ui

import app.selects.mobile.ui.design.head
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.selects.mobile.ml.HealthRow
import app.selects.mobile.ml.ModelRow
import app.selects.mobile.ml.ModelStatus
import app.selects.mobile.ml.ModelsViewModel
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.LargeTitle
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.TopBarHeight
import app.selects.mobile.ui.design.scrolledPast
import app.selects.mobile.ui.design.scrolledUnder
import app.selects.mobile.ui.design.InsetGroup
import app.selects.mobile.ui.design.intro
import app.selects.mobile.ui.design.Flush

/** Power-user view: which models are on the phone, how fast they run, and whether things are healthy. */
@Composable
fun ModelsScreen(contentPadding: PaddingValues, back: () -> Unit, model: ModelsViewModel = viewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var source by remember(state.source) { mutableStateOf(state.source) }
    val list = rememberLazyListState()
    val topInset = contentPadding.calculateTopPadding()
    val scheme = MaterialTheme.colorScheme
    GlassScaffold(
        contentPadding,
        largeTitle = true,
        topBar = {
            GlassTopBar(
                "Diagnostics",
                topInset = topInset,
                scrolledUnder = list.scrolledUnder(),
                showTitle = list.scrolledPast(0, topInset + TopBarHeight),
                navigation = back,
            )
        },
    ) { inner ->
        LazyColumn(state = list, contentPadding = inner, modifier = Modifier.fillMaxSize()) {
            item(key = "title") { LargeTitle("Diagnostics") }
            if (state.rows.isEmpty()) intro("Models on this phone and their speed.")
            else head("%,d of %,d".format(state.rows.count { it.installed != null }, state.rows.size), "models on this phone" + (state.rows.count { it.status == ModelStatus.UPDATE_AVAILABLE }.takeIf { it > 0 }?.let { ". %,d can be updated.".format(it) } ?: "."))
            item(key = "source-head") { SectionHeader("Model list", top = Space.l) }
            item(key = "source") {
                Column(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter)) {
                    OutlinedTextField(
                        value = source,
                        onValueChange = { source = it },
                        singleLine = true,
                        textStyle = Selects.type.bodyMedium,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth().padding(top = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            state.message
                                ?: if (state.lastChecked > 0)
                                    "Checked " + DateUtils.getRelativeTimeSpanString(state.lastChecked, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                                else "Not checked yet",
                            style = Selects.type.labelMedium,
                            color = scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        SelectsButton(
                            if (state.checking) "Checking" else "Check for updates",
                            {
                                model.setSource(source)
                                model.check()
                            },
                            kind = ButtonKind.Tertiary,
                            size = ButtonSize.S,
                            enabled = !state.checking,
                            flush = Flush.End,
                        )
                    }
                    Row(Modifier.fillMaxWidth().padding(top = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                        SelectsButton(
                            "Download all",
                            model::downloadAll,
                            Modifier.weight(1f),
                            enabled = state.rows.any { it.status in setOf(ModelStatus.NOT_INSTALLED, ModelStatus.UPDATE_AVAILABLE, ModelStatus.FAILED) },
                        )
                        SelectsButton("Test speed", model::testAll, Modifier.weight(1f), kind = ButtonKind.Secondary, enabled = state.rows.any { it.status == ModelStatus.READY })
                    }
                }
            }
            item(key = "models-head") { SectionHeader("Models", count = state.rows.size.takeIf { it > 0 }) }
            if (state.rows.isEmpty())
                item(key = "none") {
                    Text(
                        "No model list yet. Check your connection, then check for updates.",
                        style = Selects.type.bodyMedium,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = Space.Gutter),
                    )
                }
            items(state.rows, key = { it.spec.id }) { row ->
                ModelCard(
                    row,
                    download = { model.download(row.spec.id) },
                    cancel = { model.cancel(row.spec.id) },
                    delete = { model.delete(row.spec.id) },
                    test = { model.test(row.spec.id) },
                    size = { Formatter.formatShortFileSize(context, it) },
                )
            }
            item(key = "health-head") { SectionHeader("Health") }
            item(key = "health") {
                InsetGroup {
                    state.health.forEach { HealthLine(it, reenable = model::reenableNpu) }
                }
            }
        }
    }
}

@Composable
private fun ModelCard(
    row: ModelRow,
    download: () -> Unit,
    cancel: () -> Unit,
    delete: () -> Unit,
    test: () -> Unit,
    size: (Long) -> String,
) {
    val scheme = MaterialTheme.colorScheme
    InsetGroup(Modifier.padding(bottom = Space.xs)) {
        Column(Modifier.padding(horizontal = Space.Gutter, vertical = Space.s)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(row.spec.name, style = Selects.type.titleMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(
                    when (row.status) {
                        ModelStatus.READY -> "Ready"
                        ModelStatus.DOWNLOADING -> "Downloading"
                        ModelStatus.QUEUED -> "Waiting"
                        ModelStatus.UPDATE_AVAILABLE -> "Update available"
                        ModelStatus.FAILED -> "Failed"
                        ModelStatus.NOT_INSTALLED -> "Not downloaded"
                    },
                    style = Selects.type.labelLarge,
                    color = if (row.status == ModelStatus.FAILED) scheme.error else scheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.padding(start = Space.xs),
                )
            }
            Text(row.spec.purpose, style = Selects.type.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(top = Space.xxs))
            Text(
                buildString {
                    append(if (row.installed != null && row.installed != row.spec.version) "v${row.installed} → v${row.spec.version}" else "v${row.spec.version}")
                    append(" · ${size(row.spec.bytes)} · ${row.spec.runtime.uppercase()}")
                },
                style = Selects.type.labelMedium,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(top = Space.xs),
            )
            if (row.speed == null)
                row.spec.expected?.let {
                    Text(
                        "About %.0f ms per photo, measured on a %s%s".format(it.ms.coerceAtLeast(1.0), it.phone, if (it.same) "" else " (similar chip)"),
                        style = Selects.type.labelMedium,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = Space.xxs),
                    )
                }
            if (row.status == ModelStatus.DOWNLOADING && row.total > 0) {
                LinearProgressIndicator(
                    progress = { (row.done.toFloat() / row.total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(top = Space.s).height(2.dp),
                    drawStopIndicator = {},
                )
                Text("${size(row.done)} of ${size(row.total)}", style = Selects.type.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1, modifier = Modifier.padding(top = Space.xxs))
            }
            row.error?.let { Text(it, style = Selects.type.bodyMedium, color = scheme.error, modifier = Modifier.padding(top = Space.xxs)) }
            row.speed?.let { speed ->
                Text(
                    "%s · %.1f ms per photo · loads in %.1f s · %d photos tested".format(speed.accelerator, speed.modelMs, speed.loadMs / 1000, speed.photos),
                    style = Selects.type.labelMedium,
                    color = scheme.onSurface,
                    modifier = Modifier.padding(top = Space.xxs),
                )
            }
            // Text buttons line their text up with the card's content; their padding sits outside it.
            Row(Modifier.padding(top = Space.xxs).offset(x = -Space.s)) {
                when (row.status) {
                    ModelStatus.DOWNLOADING, ModelStatus.QUEUED -> SelectsButton("Cancel", cancel, kind = ButtonKind.Tertiary, size = ButtonSize.S)
                    ModelStatus.READY -> SelectsButton(if (row.testing) "Testing" else "Test speed", test, kind = ButtonKind.Tertiary, size = ButtonSize.S, enabled = !row.testing)
                    ModelStatus.UPDATE_AVAILABLE -> SelectsButton("Update", download, kind = ButtonKind.Tertiary, size = ButtonSize.S)
                    else -> SelectsButton(if (row.status == ModelStatus.FAILED) "Retry" else "Download", download, kind = ButtonKind.Tertiary, size = ButtonSize.S)
                }
                if (row.installed != null) SelectsButton("Delete", delete, kind = ButtonKind.Tertiary, size = ButtonSize.S)
            }
        }
    }
}

/** One fact: its name on the left (fixed share of the row), the value on the right. */
@Composable
private fun HealthLine(row: HealthRow, reenable: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = Space.Gutter, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Text(row.label, style = Selects.type.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.weight(0.4f))
        Column(Modifier.weight(0.6f).padding(start = Space.s)) {
            Text(
                row.value,
                style = Selects.type.numeric(Selects.type.bodyMedium),
                color = if (row.ok == false) scheme.error else scheme.onSurface,
            )
            // An NPU turned off after a crash: the owner can try it again.
            row.reenableNpu?.let { id -> SelectsButton("Re-enable", { reenable(id) }, kind = ButtonKind.Tertiary, size = ButtonSize.S, flush = Flush.Start) }
        }
    }
}
