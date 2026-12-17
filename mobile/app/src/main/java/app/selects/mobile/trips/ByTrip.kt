package app.selects.mobile.trips

import app.selects.mobile.util.localDate
import java.time.ZoneId
import kotlin.math.max
import app.selects.mobile.library.Album

/** A trip as the time it covers: from its first photo to its last. */
data class TripSpan(val key: String, val title: String, val dates: String, val from: Long, val to: Long)

/** What was taken on one trip, or on none ([trip] is null). */
data class TripSection<T>(val trip: TripSpan?, val items: List<T>) {
    val key: String
        get() = trip?.key ?: EVERYDAY

    companion object {
        const val EVERYDAY = "everyday"
    }
}

/**
 * Sorts anything with a date into the trips it was taken on. It goes by time and not by album, so
 * videos, and photos already in the trash, find their trip too.
 */
object ByTrip {
    fun spans(albums: List<Album>): List<TripSpan> =
        albums.filter { it.group.kind == GroupKind.TRIP && it.photos.isNotEmpty() }
            .map { a -> TripSpan(a.key, a.title, a.group.dateLabel, a.photos.minOf { it.taken }, a.photos.maxOf { it.taken }) }
            .sortedByDescending { it.from }

    /** One section per trip, the newest trip first, then what was taken on no trip. Items keep their order. */
    fun <T> sections(items: List<T>, trips: List<TripSpan>, taken: (T) -> Long, zone: ZoneId = ZoneId.systemDefault()): List<TripSection<T>> {
        fun day(ms: Long) = localDate(ms, zone)
        val days = trips.map { it to day(it.from)..day(it.to) }
        // The whole first and last day count: a video can be earlier than the first photo. When two
        // trips share a day, the one nearer in time has it.
        fun tripOf(at: Long): TripSpan? {
            if (at <= 0) return null
            val on = day(at)
            return days.filter { on in it.second }.map { it.first }.minByOrNull { max(0L, max(it.from - at, at - it.to)) }
        }
        val by = items.groupBy { tripOf(taken(it)) }
        return by.keys.sortedByDescending { it?.from ?: Long.MIN_VALUE }.map { TripSection(it, by.getValue(it)) }
    }
}
