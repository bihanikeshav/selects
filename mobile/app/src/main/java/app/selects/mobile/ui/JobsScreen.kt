package app.selects.mobile.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.selects.mobile.work.Heat
import app.selects.mobile.work.Jobs
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.PushedPage
import app.selects.mobile.ui.design.RowValue
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.head
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

const val SPACE_JOBS = "space:jobs"

/** What runs in the background now, what waits and for what, and when each job last did something. */
@Composable
fun JobsScreen(now: Jobs.Now?, contentPadding: PaddingValues, back: () -> Unit, pause: () -> Unit, resume: () -> Unit) {
    PushedPage("Background work", contentPadding, back) {
        if (now == null) return@PushedPage
        head(now.word, listOfNotNull(now.celsius?.let { "The battery is at ${it.roundToInt()} °C." }, "Work slows down at ${Heat.WARM.roundToInt()} °C and waits at ${Heat.HOT.roundToInt()} °C.").joinToString(" "))
        rows("Now", now.running)
        rows("Waiting", now.waiting)
        val stops = (now.running + now.waiting).any { it.pausable }
        if (now.paused || stops)
            item(key = "pause") {
                SelectsButton(if (now.paused) "Continue" else "Pause", if (now.paused) resume else pause, Modifier.padding(horizontal = Space.Gutter, vertical = Space.m), kind = if (now.paused) ButtonKind.Primary else ButtonKind.Secondary)
            }
        if (now.earlier.isNotEmpty()) {
            item(key = "earlier") { SectionHeader("Last worked") }
            now.earlier.forEach { row -> item(key = "last:${row.key}") { ListRow(row.name, trailing = { RowValue(whenWorked(row.last)) }) } }
        }
    }
}

private fun LazyListScope.rows(title: String, rows: List<Jobs.Row>) {
    if (rows.isEmpty()) return
    item(key = "head:$title") { SectionHeader(title) }
    rows.forEach { row ->
        item(key = "job:${row.key}") {
            Column {
                ListRow(row.name, subtitle = row.detail ?: "Starting")
                row.fraction?.let { far ->
                    LinearProgressIndicator(progress = { far }, modifier = Modifier.fillMaxWidth().padding(horizontal = Space.Gutter).height(2.dp), drawStopIndicator = {})
                }
            }
        }
    }
}

/** "02:14" today, "Yesterday", then "12 Dec". */
internal fun whenWorked(at: Long, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): String {
    val time = Instant.ofEpochMilli(at).atZone(zone)
    return when (time.toLocalDate()) {
        today -> DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault()).format(time)
        today.minusDays(1) -> "Yesterday"
        else -> DateTimeFormatter.ofPattern("d MMM", Locale.getDefault()).format(time)
    }
}
