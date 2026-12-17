package app.selects.mobile.trips

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.selects.mobile.ui.Glance
import app.selects.mobile.ui.journeyCovers
import java.io.File
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import app.selects.mobile.db.Photo
import app.selects.mobile.library.Album
import app.selects.mobile.LastCrash

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VisitedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val map = WorldMap.read(GZIPInputStream(File("src/main/assets/map.bin").inputStream()))
    private val kerala = PlaceId("IN", "Kerala")
    private val india = PlaceId("IN")
    private var next = 0L

    private fun album(title: String, lat: Double?, lon: Double?, count: Int, kind: GroupKind = GroupKind.TRIP): Album {
        val photos = (0 until count).map { Photo(next, "u${next++}", "p", "ready", null, null, null, "unreviewed", null, taken = 1, latitude = lat, longitude = lon) }
        return Album(SmartGroup("$title:$next", kind, photos, "", ""), title, "", "", photos.take(4), 2025, false)
    }

    @Test
    fun photosShowTheCountriesAndStates() {
        val albums = listOf(album("Munnar", 10.09, 77.06, 5), album("Luxor", 25.69, 32.64, 4), album("No place", null, null, 9), album("Home", 25.57, 91.88, 3, GroupKind.MONTH))
        val been = Visited.fromPhotos(map, albums)
        assertTrue(been.containsAll(listOf(india, kerala, PlaceId("IN", "Meghalaya"), PlaceId("EG"))))
        assertEquals(setOf("IN", "EG"), been.map { it.country }.toSet())
        assertEquals("2 countries · 3 states", Visited.line(been))
    }

    @Test
    fun aGlimpseOrSomeoneElsesFolderIsNotAVisit() {
        assertTrue(Visited.fromPhotos(map, listOf(album("Stray", 25.69, 32.64, 2), album("Downloads", 10.09, 77.06, 40, GroupKind.FOLDER))).isEmpty())
    }

    @Test
    fun aBeachJustOffTheOutlineStillCounts() {
        // Varkala's cliff, and the sea a little in front of it; far out at sea is nowhere.
        assertEquals("Kerala", Visited.find(map.states, WorldMap.x(76.70), WorldMap.y(8.73))?.name)
        assertEquals("Kerala", Visited.find(map.states, WorldMap.x(76.66), WorldMap.y(8.73))?.name)
        assertNull(Visited.find(map.countries, WorldMap.x(65.0), WorldMap.y(10.0)))
        // Islands the outlines leave out: Abu Dhabi's, and Phi Phi.
        assertEquals(setOf("AE", "TH"), Visited.fromPhotos(map, listOf(album("Corniche", 24.47, 54.34, 5), album("Phi Phi", 7.74, 98.78, 5))).map { it.country }.toSet())
    }

    @Test
    fun aDisputedBorderLightsOnlyTheCountryThePhotosAreIn() {
        // Near Pangong: India on the country map, inside a neighbour's province on the state map.
        assertEquals(setOf("IN"), Visited.fromPhotos(map, listOf(album("Pangong", 34.3384, 78.9638, 5))).map { it.country }.toSet())
    }

    @Test
    fun markingByHandIsKeptAndCanBeUndone() {
        var marked = Visited.flip(emptySet(), kerala)
        assertTrue(india in Visited.withCountries(marked))
        marked = Visited.flip(marked, PlaceId("FR"))
        Visited.save(context, marked)
        assertEquals(setOf(kerala, PlaceId("FR")), Visited.marked(context))
        assertEquals(setOf(PlaceId("FR")), Visited.flip(marked, kerala))
        // Taking a country off takes its states with it.
        assertEquals(setOf(PlaceId("FR")), Visited.flip(marked, india))
    }

    @Test
    fun everyPlaceOnTheMapCanBeSavedAndRead() {
        (map.countries.map { PlaceId.of(it) } + map.states.filter { it.name.isNotBlank() }.map { PlaceId.ofState(it) }).forEach { assertEquals(it, PlaceId.parse("$it")) }
    }

    @Test
    fun aFoldedTripShowsItsThreeStrongestPlaces() {
        val places = listOf("Cairo" to 4, "Luxor" to 20, "Aswan" to 1, "Petra" to 12).map { (t, best) -> album(t, 1.0, 1.0, 5).let { it to Glance(true, best, 0, listOf(it.photos[2])) } }
        assertEquals(listOf(1, 3, 0).map { places[it].first.photos[2].id }, journeyCovers(places).map { it.id })
        assertEquals(1, journeyCovers(places.take(1)).size)
        assertTrue(journeyCovers(emptyList()).isEmpty())
    }

    @Test
    fun aCrashIsRememberedWithItsCause() {
        assertNull(LastCrash.line(context))
        LastCrash.note(context, RuntimeException("outer", OutOfMemoryError("Failed to allocate 65552 bytes")), 1_765_000_000_000)
        val line = LastCrash.line(context)!!
        assertTrue(line, "OutOfMemoryError, Failed to allocate 65552 bytes" in line && "VisitedTest.kt" in line)
        assertFalse("outer" in line)
    }
}
