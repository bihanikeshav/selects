package app.selects.mobile.trips

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import app.selects.mobile.db.JobProgress
import app.selects.mobile.db.Photo
import app.selects.mobile.library.UiState

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TripsCacheTest {
    private fun photo(id: Long) = Photo(id, "content://media/external/images/media/$id", "p$id.jpg", "ready", null, null, null, "unreviewed", null)

    @Test
    fun savedTripsComeBackWithoutPhotosThatAreGone() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val p = (1L..5L).map(::photo)
        val groups =
            listOf(
                SmartGroup("trip:a", GroupKind.TRIP, p.subList(0, 3), "1-3 Mar", "Nepal", "Kathmandu"),
                SmartGroup("month:b", GroupKind.MONTH, p.subList(3, 4), "April", "April 2026"),
            )
        TripsCache.write(context, groups)
        val back = TripsCache.read(context, p.filter { it.id != 2L && it.id != 4L })!!
        assertEquals(1, back.size)
        assertEquals(listOf(1L, 3L), back.single().photos.map { it.id })
        assertEquals("Kathmandu", back.single().place)
        assertEquals(GroupKind.TRIP, back.single().kind)
    }

    @Test
    fun savedJourneysComeBackFromTheirTrips() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val p = (1L..6L).map(::photo)
        val a = SmartGroup("trip:2025-03-07:udaipur", GroupKind.TRIP, p.subList(0, 3), "7–8 Mar ’25", "7–8 Mar ’25", "Udaipur", onTheWay = listOf(p[5]))
        val b = SmartGroup("trip:2025-03-09:jodhpur", GroupKind.TRIP, p.subList(3, 6), "9–10 Mar ’25", "9–10 Mar ’25", "Jodhpur")
        val journey = SmartGroup("journey:2025-03-07", GroupKind.JOURNEY, p, "Mar ’25", "Mar ’25", "Rajasthan", listOf(a.key, b.key), "2 cities")
        TripsCache.write(context, listOf(journey, b, a))
        val back = TripsCache.read(context, p)!!
        assertEquals(listOf(journey.key, b.key, a.key), back.map { it.key })
        assertEquals(journey, back.first())
        // Only the first trip has been read: the journey waits for the rest.
        assertEquals(listOf(a.key), TripsCache.read(context, p.take(3), whole = true)!!.map { it.key })
    }

    @Test
    fun theFirstScreenHasThePhotosFromTheWay() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val p = (1L..4L).map(::photo)
        val trip = SmartGroup("trip:a", GroupKind.TRIP, p.subList(0, 3), "2-3 Jul", "2-3 Jul", "Delhi", onTheWay = listOf(p[3]))
        TripsCache.write(context, listOf(trip))
        TripsCache.writeGlances(context, mapOf(trip.key to TripGlance(2, 0, listOf(4L, 1L))))
        val first = TripsCache.firstIds(context)!!
        assertEquals("the clouds from the plane are the trip's picture", setOf(1L, 2L, 3L, 4L), first)
    }

    @Test
    fun progressShowsOnlyForRealWork() {
        assertEquals(false, UiState(scanning = true, analyzing = true, queued = 2).showProgress)
        assertEquals(true, UiState(analyzing = true, queued = 300).showProgress)
        assertEquals(true, UiState(paused = true).showProgress)
        assertEquals(true, UiState(analyzing = true, analysis = JobProgress("smarts", "Tagging", 10, 900, "running")).showProgress)
    }
}
