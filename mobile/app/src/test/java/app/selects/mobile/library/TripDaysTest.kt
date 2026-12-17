package app.selects.mobile.library

import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test
import app.selects.mobile.db.Photo

class TripDaysTest {
    private fun at(id: Long, day: Int, hour: Int, lat: Double? = 1.0) =
        Photo(id, "u$id", "p$id.jpg", "ready", null, null, null, "unreviewed", null, taken = LocalDateTime.of(2025, 3, day, hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli(), latitude = lat, longitude = lat)

    @Test
    fun daysAreNumberedAndNamedByTheirPlace() {
        val photos = listOf(at(3, 5, 9), at(1, 3, 10), at(2, 3, 18, lat = null), at(4, 5, 12))
        val days = tripDays(photos, { p -> if (p.id == 1L) "Luxor" else "Aswan" }, ZoneOffset.UTC)
        assertEquals(listOf("Day 1, Luxor", "Day 3, Aswan"), days.map { it.title })
        assertEquals(listOf("3 Mar", "5 Mar"), days.map { it.date })
        assertEquals(listOf(listOf(1L, 2L), listOf(3L, 4L)), days.map { d -> d.photos.map { it.id } })
    }

    @Test
    fun undatedPhotosAreTheirOwnDay() {
        val undated = Photo(9, "u9", "p9.jpg", "ready", null, null, null, "unreviewed", null)
        val days = tripDays(listOf(undated), { null }, ZoneOffset.UTC)
        assertEquals(listOf("No date"), days.map { it.title })
        assertEquals(listOf(null), days.map { it.date })
    }
}
