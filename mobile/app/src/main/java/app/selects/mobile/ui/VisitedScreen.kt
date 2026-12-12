package app.selects.mobile.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.selects.mobile.PlaceId
import app.selects.mobile.UiState
import app.selects.mobile.Visited
import app.selects.mobile.WorldMap
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.PushedPage
import app.selects.mobile.ui.design.SearchField
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SelectsButton
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Every country and state by name, ready to search. */
private class Atlas(map: WorldMap) {
    val countries: Map<PlaceId, String> =
        // A few places have states on the map but no outline of their own (Kosovo): the phone knows their names.
        (map.states.map { PlaceId(PlaceId.of(it).country) }.distinct().associateWith { Locale("", it.country).getDisplayCountry(Locale.ENGLISH) } +
                map.countries.filter { it.name.isNotBlank() }.associate { PlaceId.of(it) to it.name })
            .filterValues { it.isNotBlank() }
            .toList()
            .sortedBy { it.second }
            .toMap()
    val states: Map<String, List<PlaceId>> =
        map.states.filter { it.name.isNotBlank() }.map(PlaceId::ofState).distinct().groupBy { it.country }.mapValues { (_, l) -> l.sortedBy { it.state } }

    fun name(place: PlaceId) = place.state ?: countries[place] ?: place.country

    fun find(text: String): List<PlaceId> {
        fun fits(name: String) = name.startsWith(text, true) || name.contains(" $text", true)
        return countries.filterValues(::fits).keys.toList() + countries.keys.flatMap { c -> states[c.country].orEmpty().filter { fits(it.state!!) } }
    }
}

/** The owner's travel record: places their photos show, and places they add by hand. */
@Composable
fun VisitedScreen(state: UiState, contentPadding: PaddingValues, back: () -> Unit, worldMap: WorldMap? = null) {
    val context = LocalContext.current
    val map by
        produceState(worldMap) {
            if (value == null) value = withContext(Dispatchers.IO) { runCatching { WorldMap.load(context) }.getOrNull() }
        }
    val atlas = remember(map) { map?.let(::Atlas) }
    val photos by
        produceState(emptySet<PlaceId>(), map, state.albums) {
            val m = map ?: return@produceState
            value = if (worldMap != null) Visited.fromPhotos(m, state.albums) else withContext(Dispatchers.Default) { Visited.fromPhotos(m, state.albums) }
        }
    var marked by remember { mutableStateOf(Visited.marked(context)) }
    var text by remember { mutableStateOf(TextFieldValue("")) }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    val been = remember(photos, marked) { Visited.withCountries(photos + marked) }
    val query = text.text.trim()

    fun flip(place: PlaceId) {
        marked = Visited.flip(marked, place)
        Visited.save(context, marked)
    }

    PushedPage("Places you've been", contentPadding, back) {
        item(key = "total") {
            Text(
                Visited.line(been),
                style = Selects.type.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.Gutter),
            )
        }
        item(key = "find") {
            SearchField(
                text,
                { text = it },
                "Find a country or state",
                Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.m, bottom = Space.xs),
            )
        }
        val a = atlas ?: return@PushedPage

        fun row(place: PlaceId, subtitle: String?, onClick: (() -> Unit)?) =
            item(key = "$place") {
                ListRow(
                    a.name(place),
                    Modifier.padding(start = if (place.state != null && query.isEmpty()) Space.l else 0.dp),
                    subtitle = subtitle,
                    trailing = {
                        if (place in photos) Text("From photos", style = Selects.type.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else
                            SelectsButton(
                                if (place in been) "Remove" else "Add",
                                { flip(place) },
                                kind = if (place in been) ButtonKind.Tertiary else ButtonKind.Secondary,
                                size = ButtonSize.S,
                            )
                    },
                    onClick = onClick,
                )
            }

        if (query.isNotEmpty()) {
            val found = a.find(query).take(40)
            found.forEach { p -> row(p, if (p.state != null) a.name(PlaceId(p.country)) else null, null) }
            if (found.isEmpty()) item(key = "none") { ListRow("No place by that name") }
            return@PushedPage
        }

        fun country(c: PlaceId) {
            val all = a.states[c.country].orEmpty()
            val (seen, rest) = all.partition { it in been }
            val line =
                when {
                    all.size < 2 -> null
                    seen.isEmpty() -> "Choose states"
                    else -> seen.joinToString { it.state!! }
                }
            row(c, line, if (line == null) null else ({ opened = if (opened == c.country) null else c.country }))
            if (opened == c.country) (seen + rest).forEach { row(it, null, null) }
        }
        val (visited, others) = a.countries.keys.partition { it in been }
        if (visited.isNotEmpty()) item(key = "been") { SectionHeader("Been there", count = visited.size) }
        visited.forEach(::country)
        item(key = "others") { SectionHeader(if (visited.isEmpty()) "Countries" else "Everywhere else", count = others.size) }
        others.forEach(::country)
    }
}
