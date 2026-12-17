package app.selects.mobile

import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** One day of a trip as its page lists it. */
internal class TripDay(val title: String, val date: String?, val photos: List<Photo>)

/** "Day 3, Luxor" and "21 Mar": photos grouped by calendar day, named by where most were taken. */
internal fun tripDays(photos: List<Photo>, placeOf: (Photo) -> String?, zone: ZoneId = ZoneId.systemDefault()): List<TripDay> {
    val sorted = photos.sortedBy { it.taken }
    val start = sorted.firstOrNull { it.taken > 0 }?.let { Instant.ofEpochMilli(it.taken).atZone(zone).toLocalDate() }
    return sorted
        .groupBy { if (it.taken > 0) Instant.ofEpochMilli(it.taken).atZone(zone).toLocalDate() else null }
        .map { (date, items) ->
            val n = if (date != null && start != null) ChronoUnit.DAYS.between(start, date) + 1 else null
            val located = items.filter { it.latitude != null }
            val step = (located.size / 12).coerceAtLeast(1)
            val place =
                located.filterIndexed { i, _ -> i % step == 0 }.mapNotNull(placeOf).groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            val title = (if (n != null) "Day $n" else "No date") + (place?.let { ", $it" } ?: "")
            val dateText = date?.format(DayMonth)
            TripDay(title, dateText, items)
        }
}

/** The places of a trip's [best], where most were taken first; at most eight, for the filter chips. */
internal fun topPlaces(best: List<Verdict>, placeOf: (Photo) -> String?): List<String> =
    best.mapNotNull { placeOf(it.photo) }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.take(8)
