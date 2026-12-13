package app.selects.mobile.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import app.selects.mobile.GroupKind
import app.selects.mobile.Saved
import app.selects.mobile.UiState
import app.selects.mobile.formatBytes
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.PushedPage
import app.selects.mobile.ui.design.RowValue
import app.selects.mobile.ui.design.SectionHeader
import java.time.Instant
import java.time.ZoneId

const val SPACE_TOTALS = "space:totals"

private fun Saved.Kind.title() =
    when (this) {
        Saved.Kind.CLEARED -> "Photos cleared"
        Saved.Kind.VIDEO -> "Videos made smaller"
        Saved.Kind.CUT -> "Videos cut to the good part"
        Saved.Kind.PHOTO -> "Photos made smaller"
        Saved.Kind.RAW -> "RAW files saved as JPEG"
    }

/** Everything Selects has done so far: the space it freed, where that came from, and the library. */
@Composable
fun TotalsScreen(state: UiState, contentPadding: PaddingValues, back: () -> Unit) {
    val totals = state.totals
    val scheme = MaterialTheme.colorScheme
    val trips = remember(state.albums) { state.albums.filter { it.group.kind == GroupKind.TRIP } }
    val days =
        remember(trips) {
            val zone = ZoneId.systemDefault()
            trips.flatMapTo(HashSet()) { t -> t.photos.map { Instant.ofEpochMilli(it.taken).atZone(zone).toLocalDate() } }.size
        }
    val waiting = state.space.cleared.sumOf { it.bytes }
    PushedPage("Your totals", contentPadding, back) {
        item(key = "freed") {
            Column(Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.m)) {
                Text(formatBytes(totals.bytes), style = Selects.type.numericDisplay, color = scheme.onSurface, maxLines = 1)
                Text(
                    "freed so far, from %,d photos and videos".format(totals.items),
                    style = Selects.type.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = Space.xxs),
                )
                if (waiting > 0)
                    Text(
                        "%s is still in the trash, and is free once that empties.".format(formatBytes(waiting)),
                        style = Selects.type.bodyMedium,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = Space.xxs),
                    )
            }
        }
        item(key = "space-head") { SectionHeader("Space freed") }
        total("This month", null, formatBytes(totals.thisMonth))
        Saved.Kind.entries.forEach { kind -> totals.parts[kind]?.let { total(kind.title(), "%,d so far".format(it.items), formatBytes(it.bytes)) } }
        if (totals.earlier.items > 0) total("Before this list began", "%,d photos and videos".format(totals.earlier.items), formatBytes(totals.earlier.bytes))
        item(key = "library-head") { SectionHeader("Your library") }
        total("Photos looked through", null, "%,d".format(state.trackedCount))
        total("Trips", "%,d day%s away".format(days, if (days == 1) "" else "s"), "%,d".format(trips.size))
        if (state.people.isNotEmpty()) total("People", null, "%,d".format(state.people.size))
        if (totals.googleKept + totals.googleRemoved > 0)
            total("Sorted from Google Photos", "%,d kept · %,d removed".format(totals.googleKept, totals.googleRemoved), "%,d".format(totals.googleKept + totals.googleRemoved))
    }
}

private fun LazyListScope.total(title: String, detail: String?, value: String) =
    item(key = "total:$title") { ListRow(title, subtitle = detail, trailing = { RowValue(value) }) }
