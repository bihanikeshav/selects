package app.selects.mobile.ui

import androidx.compose.ui.unit.dp
import app.selects.mobile.ui.design.ToolRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.selects.mobile.trips.ByTrip
import app.selects.mobile.trips.TripSection
import app.selects.mobile.trips.TripSpan
import app.selects.mobile.util.formatBytes
import app.selects.mobile.ui.design.Chip
import app.selects.mobile.ui.design.ChipRow
import app.selects.mobile.ui.design.SectionHeader

/** How a pile is laid out. */
internal enum class Order(val label: String) {
    SUGGESTED("Suggested"),
    TRIP("By trip"),
    NEWEST("Newest"),
    OLDEST("Oldest"),
    LARGEST("Largest"),
    TAKEN("Date taken"),
    LEAVING("Days left"),
}

/** A page's rows for some of its items. */
internal typealias Rows<T> = LazyListScope.(List<T>) -> Unit

/**
 * A pile as its page shows it: in one list, or by trip. Narrowed to one trip, [items] is only that
 * trip's, and a page's button acts on [items] alone, so nothing out of sight is ever cleared.
 */
internal class TripPage<T>(
    /** The order in use. */
    val order: Order,
    val orders: List<Order>,
    val items: List<T>,
    /** The trips on the page; empty when it is one list. */
    val sections: List<TripSection<T>>,
    /** Every trip with something in the pile, to narrow the page to. */
    val trips: List<TripSection<T>>,
    /** The trip the page is narrowed to. */
    val narrowed: String?,
    val setOrder: (Order) -> Unit,
    val narrow: (String?) -> Unit,
) {
    val byTrip: Boolean
        get() = order == Order.TRIP

    /** The same trips with only the items that pass [test]. */
    fun sectionsWith(test: (T) -> Boolean): List<TripSection<T>> =
        sections.mapNotNull { s -> s.items.filter(test).takeIf { it.isNotEmpty() }?.let { s.copy(items = it) } }
}

/** "By trip" is only offered when something in the pile was taken on a trip. */
@Composable
internal fun <T> rememberTripPage(
    name: String,
    items: List<T>,
    trips: List<TripSpan>,
    orders: List<Order>,
    taken: (T) -> Long,
    bytes: (T) -> Long,
    /** When it goes for good, for [Order.LEAVING]. */
    leaving: (T) -> Long = { 0 },
    /** The order inside a trip; null keeps the pile's own. */
    inTrip: Comparator<T>? = null,
    /** For previews: the order to begin with. */
    start: Order = orders.first(),
): TripPage<T> {
    var wanted by rememberSaveable(name) { mutableStateOf(start) }
    var only by rememberSaveable(name) { mutableStateOf<String?>(null) }
    val sections = remember(items, trips) { ByTrip.sections(if (inTrip == null) items else items.sortedWith(inTrip), trips, taken) }
    val offered = if (sections.any { it.trip != null }) orders else orders - Order.TRIP
    val order = wanted.takeIf { it in offered } ?: offered.first()
    val byTrip = order == Order.TRIP
    // A trip whose last item has gone lets go of the page.
    val narrowed = only?.takeIf { key -> byTrip && sections.any { it.key == key } }
    val shown = if (!byTrip) emptyList() else if (narrowed == null) sections else sections.filter { it.key == narrowed }
    val list =
        remember(items, sections, order, narrowed) {
            when (order) {
                Order.SUGGESTED -> items
                Order.TRIP -> shown.flatMap { it.items }
                Order.NEWEST, Order.TAKEN -> items.sortedByDescending(taken)
                Order.OLDEST -> items.sortedBy(taken)
                Order.LARGEST -> items.sortedByDescending(bytes)
                Order.LEAVING -> items.sortedBy(leaving)
            }
        }
    return TripPage(order, offered, list, shown, if (byTrip) sections else emptyList(), narrowed, { wanted = it }, { only = it })
}

private fun TripSection<*>.title(): String = trip?.title ?: "Not on a trip"

/**
 * One line above the items: the chips that choose the order and [action] for all that is shown (its
 * words and what it does). By trip, a second line chooses the one trip to look at.
 */
internal fun LazyListScope.orderChips(page: TripPage<*>, action: Pair<String, () -> Unit>? = null) {
    val orders = page.orders.takeIf { it.size > 1 }.orEmpty()
    if (orders.isEmpty() && action == null) return
    item(key = "order") {
        Column(Modifier.padding(top = Space.s, bottom = if (page.byTrip) 0.dp else Space.xs)) {
            ToolRow(action?.first, { action?.second?.invoke() }) { orders.forEach { o -> Chip(o.label, page.order == o, { page.setOrder(o) }) } }
            if (page.trips.size > 1)
                ChipRow(Modifier.padding(top = Space.xxs)) {
                    Chip("All trips", page.narrowed == null, { page.narrow(null) })
                    page.trips.forEach { s -> Chip(s.title(), page.narrowed == s.key, { page.narrow(s.key) }) }
                }
        }
    }
}

/**
 * One heading per trip, with the trip's dates and size and one action for the whole trip
 * ([action]: its words and what it does, or null), then the trip's items as [rows].
 */
internal fun <T> LazyListScope.tripSections(
    sections: List<TripSection<T>>,
    bytes: (T) -> Long,
    action: (List<T>) -> Pair<String, () -> Unit>?,
    rows: Rows<T>,
) {
    sections.forEachIndexed { i, s ->
        item(key = "trip:" + s.key) {
            val act = action(s.items)
            Column {
                SectionHeader(s.title(), count = s.items.size, action = act?.first, onAction = act?.second, top = if (i == 0) Space.l else Space.Section)
                Note(listOfNotNull(s.trip?.dates?.takeIf { it.isNotBlank() && it != s.trip.title }, formatBytes(s.items.sumOf(bytes))).joinToString(" · "))
            }
        }
        rows(s.items)
    }
}
