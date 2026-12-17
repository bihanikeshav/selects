package app.selects.mobile.gallery

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryDatesTest {
    private val taken = 1_741_600_000L
    private val now = 1_790_000_000L

    @Test
    fun onlyCopiesBesideTheirOriginalsAreLate() {
        assertTrue(GalleryDates.isLate(taken, now, "DCIM/Camera/"))
        assertTrue(GalleryDates.isLate(taken, now, "Movies/Selects/"))
        assertFalse("already in its place", GalleryDates.isLate(taken, taken, "DCIM/Camera/"))
        assertFalse("no date to give it", GalleryDates.isLate(0, now, "DCIM/Camera/"))
        // Made to be posted: these belong at the top.
        assertFalse(GalleryDates.isLate(taken, now, "Pictures/Selects/Instagram/Ladakh/"))
        assertFalse(GalleryDates.isLate(taken, now, "Pictures/Selects/Ladakh/carousel/"))
    }
}
