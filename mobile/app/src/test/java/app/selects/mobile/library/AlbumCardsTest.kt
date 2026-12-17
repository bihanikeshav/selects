package app.selects.mobile.library

import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.selects.mobile.db.Photo
import app.selects.mobile.trips.GroupKind
import app.selects.mobile.trips.SmartGroup

class AlbumCardsTest {
    private val utc = ZoneOffset.UTC

    private fun photo(id: Long, score: Int? = null, taken: Long = id * 1_000) = Photo(id, "u$id", "p$id.jpg", "ready", null, score, null, "unreviewed", null, taken = taken)

    private fun group(kind: GroupKind, count: Int, place: String? = null) =
        SmartGroup("k", kind, (1L..count).map { photo(it) }, "3–5 Mar", "March 2025", place = place)

    @Test
    fun aTripIsNamedByItsPlace() {
        val a = albumCard(group(GroupKind.TRIP, 12, "Goa"), emptyMap(), utc)
        assertEquals("Goa", a.title)
        assertEquals("3–5 Mar · 12 photos", a.subtitle)
        assertEquals("3–5 Mar · 12 photos", a.detail)
        assertEquals(1970, a.year)
        assertFalse(a.renamed)
    }

    @Test
    fun aTripWithoutAPlaceIsItsDates() {
        val a = albumCard(group(GroupKind.TRIP, 1), emptyMap(), utc)
        assertEquals("3–5 Mar", a.title)
        assertEquals("1 photo", a.subtitle)
    }

    @Test
    fun theOwnersNameWins() {
        val a = albumCard(group(GroupKind.TRIP, 2, "Goa"), mapOf("k" to "Beach week"), utc)
        assertEquals("Beach week", a.title)
        assertEquals("3–5 Mar · Goa · 2 photos", a.detail)
        assertTrue(a.renamed)
    }

    @Test
    fun aMonthShowsItsPlaceAndCount() {
        val a = albumCard(group(GroupKind.MONTH, 3, "Pune"), emptyMap(), utc)
        assertEquals("March 2025", a.title)
        assertEquals("Pune · 3 photos", a.subtitle)
    }

    @Test
    fun fourOrFewerPhotosAreTheirOwnCovers() {
        val photos = (1L..4).map { photo(it) }
        assertEquals(photos, quarterCovers(photos))
    }

    @Test
    fun coversAreTheBestOfEachQuarter() {
        val photos = (1L..8).map { photo(it, score = if (it % 2 == 0L) 90 else 10) }
        assertEquals(listOf(2L, 4L, 6L, 8L), quarterCovers(photos).map { it.id })
    }

    @Test
    fun unscoredQuartersTakeTheirMiddlePhoto() {
        val photos = (1L..8).map { photo(it) }
        assertEquals(listOf(2L, 4L, 6L, 8L), quarterCovers(photos).map { it.id })
    }
}
