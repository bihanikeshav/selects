package app.selects.mobile.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import app.selects.mobile.db.Photo

class BorrowedPlacesTest {
    private val minute = 60_000L

    private fun photo(id: Long, at: Long, place: Pair<Double, Double>? = null, album: String = "Camera", path: String = "DCIM/$album/") =
        Photo(id = id, uri = "content://p/$id", name = "$id.jpg", status = "ready", preview = null, score = null, reason = "", decision = "", error = null, taken = 1_697_900_000_000 + at * minute, album = album, relativePath = path, latitude = place?.first, longitude = place?.second)

    private val abuDhabi = 24.47 to 54.34

    private fun fill(vararg others: Photo) = photo(1, 100).let { p -> BorrowedPlaces.fill(listOf(p), others.toList() + p).single() }

    @Test
    fun aRawTakenMinutesAwayTellsWhereThePhoneWas() {
        val found = fill(photo(2, 110, abuDhabi, "Expert RAW"))
        assertEquals(abuDhabi, found.latitude to found.longitude)
    }

    @Test
    fun nothingIsGuessedFromAfarOrFromOtherPeople() {
        assertNull("hours apart", fill(photo(2, 200, abuDhabi, "Expert RAW")).latitude)
        assertNull("someone else's photo", fill(photo(2, 101, abuDhabi, "WhatsApp Images", "WhatsApp/Media/WhatsApp Images/")).latitude)
        assertNull("in the air between two cities", fill(photo(2, 60, 41.3 to 69.27), photo(3, 140, abuDhabi)).latitude)
    }

    @Test
    fun aPhotoWithItsOwnPlaceKeepsIt() {
        val own = photo(1, 100, 48.85 to 2.35)
        assertEquals(listOf(own), BorrowedPlaces.fill(listOf(own), listOf(own, photo(2, 100, abuDhabi))))
    }
}
