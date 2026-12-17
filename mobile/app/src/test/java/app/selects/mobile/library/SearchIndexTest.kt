package app.selects.mobile.library

import app.selects.mobile.faces.Person
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.selects.mobile.db.Photo
import app.selects.mobile.trips.GroupKind
import app.selects.mobile.trips.SmartGroup

class SearchIndexTest {
    private fun photo(id: Long, lat: Double? = null, lon: Double? = null) =
        Photo(id, "u$id", "p$id.jpg", "ready", null, null, null, "unreviewed", null, taken = id * 1_000, latitude = lat, longitude = lon)

    private fun card(id: Long, name: String, named: Boolean = true) = PersonCard(Person(id, name, named, null, false, false, null, 1, 1), null, null)

    @Test
    fun placesComeFromGpsAndTripNames() {
        val goa = listOf(photo(1, 15.5, 73.8), photo(2, 15.5, 73.8))
        val pune = photo(3, 18.5, 73.9)
        val trip = Album(SmartGroup("t", GroupKind.TRIP, listOf(pune), "", "", place = "Pune · Lonavala"), "Pune", "", "", emptyList(), 2025, false)
        val index = placeIndex(goa + pune, listOf(trip)) { p -> if (p.latitude == 15.5) "Near Goa" else "Pune" }
        assertEquals(setOf("goa", "pune", "lonavala"), index.keys)
        assertEquals("Goa", index.getValue("goa").name)
        // Newest first.
        assertEquals(listOf(2L, 1L), index.getValue("goa").photos.map { it.id })
        assertEquals(listOf(3L), index.getValue("pune").photos.map { it.id })
    }

    @Test
    fun aPhotoWithoutGpsHasNoPlace() {
        assertTrue(placeIndex(listOf(photo(1)), emptyList()) { "Goa" }.isEmpty())
    }

    @Test
    fun namesFindPeopleAndMe() {
        val names = nameIndex(listOf(card(1, "Asha Rao"), card(2, "P2", named = false)), meId = 9)
        assertEquals(setOf(1L), names["asha"])
        assertEquals(setOf(1L), names["asha rao"])
        assertEquals(setOf(9L), names["me"])
        assertNull(names["p2"])
    }
}
