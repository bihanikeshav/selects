package app.selects.mobile.ui

import app.selects.mobile.util.count
import app.selects.mobile.ui.design.head
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import app.selects.mobile.trips.GroupKind
import app.selects.mobile.cleanup.Saved
import app.selects.mobile.library.UiState
import app.selects.mobile.util.formatBytes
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
        Saved.Kind.CUT -> "Videos cut"
        Saved.Kind.PHOTO -> "Photos made smaller"
        Saved.Kind.RAW -> "RAW files saved as JPEG"
    }

/** Everything Selects has done so far: the space it freed, where that came from, and the library. */
@Composable
fun TotalsScreen(state: UiState, contentPadding: PaddingValues, back: () -> Unit) {
    val totals = state.totals
    val trips = remember(state.albums) { state.albums.filter { it.group.kind == GroupKind.TRIP } }
    val days =
        remember(trips) {
            val zone = ZoneId.systemDefault()
            trips.flatMapTo(HashSet()) { t -> t.photos.map { Instant.ofEpochMilli(it.taken).atZone(zone).toLocalDate() } }.size
        }
    val waiting = state.space.cleared.sumOf { it.bytes }
    PushedPage("Your totals", contentPadding, back) {
        head(
            formatBytes(totals.bytes),
            "Freed from %,d photos and videos.".format(totals.items) + if (waiting > 0) " In the trash: %s.".format(formatBytes(waiting)) else "",
        )
        item(key = "space-head") { SectionHeader("Space freed") }
        total("This month", null, formatBytes(totals.thisMonth))
        Saved.Kind.entries.forEach { kind -> totals.parts[kind]?.let { total(kind.title(), "%,d so far".format(it.items), formatBytes(it.bytes)) } }
        if (totals.earlier.items > 0) total("Earlier", "%,d photos and videos".format(totals.earlier.items), formatBytes(totals.earlier.bytes))
        item(key = "library-head") { SectionHeader("Your library") }
        total("Photos reviewed", null, "%,d".format(state.trackedCount))
        total("Trips", "${count(days, "day")} away", "%,d".format(trips.size))
        if (state.people.isNotEmpty()) total("People", null, "%,d".format(state.people.size))
        if (totals.googleKept + totals.googleRemoved > 0)
            total("Sorted from Google Photos", "%,d kept · %,d removed".format(totals.googleKept, totals.googleRemoved), "%,d".format(totals.googleKept + totals.googleRemoved))
    }
}

private fun LazyListScope.total(title: String, detail: String?, value: String) =
    item(key = "total:$title") { ListRow(title, subtitle = detail, trailing = { RowValue(value) }) }
