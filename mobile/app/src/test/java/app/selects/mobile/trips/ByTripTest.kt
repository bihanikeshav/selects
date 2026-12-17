package app.selects.mobile.trips

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class ByTripTest {
    private val zone = ZoneId.of("Asia/Kolkata")

    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private val ladakh = TripSpan("a", "Ladakh", "", at("2026-03-26T08:00"), at("2026-04-02T18:00"))
    private val munnar = TripSpan("b", "Munnar", "", at("2026-01-12T09:00"), at("2026-01-16T20:00"))

    private fun tripsOf(vararg taken: Long, trips: List<TripSpan> = listOf(munnar, ladakh)) =
        ByTrip.sections(taken.toList(), trips, { it }, zone).map { it.trip?.title to it.items }

    @Test
    fun newestTripFirstAndEverydayLast() {
        val home = at("2026-02-10T12:00")
        val m = at("2026-01-13T12:00")
        val l = at("2026-03-30T12:00")
        assertEquals(listOf("Ladakh" to listOf(l), "Munnar" to listOf(m), null to listOf(home)), tripsOf(home, m, l))
    }

    @Test
    fun theWholeFirstAndLastDayCount() {
        val early = at("2026-03-26T05:10")
        val late = at("2026-04-02T23:50")
        val after = at("2026-04-03T00:10")
        assertEquals(listOf("Ladakh" to listOf(early, late), null to listOf(after)), tripsOf(early, late, after))
    }

    @Test
    fun aDaySharedByTwoTripsGoesToTheNearer() {
        val next = TripSpan("c", "Delhi", "", at("2026-04-02T21:00"), at("2026-04-04T12:00"))
        val stillThere = at("2026-04-02T18:30")
        val arrived = at("2026-04-02T20:30")
        assertEquals(listOf("Delhi" to listOf(arrived), "Ladakh" to listOf(stillThere)), tripsOf(stillThere, arrived, trips = listOf(ladakh, next)))
    }

    @Test
    fun noDateIsNoTrip() = assertEquals(listOf(null to listOf(0L)), tripsOf(0L))
}
