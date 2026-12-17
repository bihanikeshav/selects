package app.selects.mobile.trips

import app.selects.mobile.ui.Pin
import app.selects.mobile.ui.cluster
import app.selects.mobile.ui.clusterName
import java.io.File
import java.util.zip.GZIPInputStream
import org.junit.Assert.*
import org.junit.Test
import app.selects.mobile.db.Photo
import app.selects.mobile.library.Album

class WorldMapTest {
    private val map = WorldMap.read(GZIPInputStream(File("src/main/assets/map.bin").inputStream()))

    private fun country(lat: Double, lon: Double, from: List<WorldMap.Shape> = map.countries) = from.firstOrNull { it.contains(WorldMap.x(lon), WorldMap.y(lat)) }

    @Test
    fun placesFallInTheirCountryAndState() {
        assertEquals("EG", country(25.69, 32.64)?.code)
        assertEquals("JO", country(30.33, 35.44)?.code)
        assertEquals("NP", country(27.70, 85.32)?.code)
        // India's own boundary edition.
        assertEquals("IN", country(34.15, 77.58)?.code)
        assertEquals("IN", country(35.92, 74.31)?.code)
        assertEquals("EG", country(25.69, 32.64, map.coarse)?.code)
        assertEquals("Meghalaya", country(25.57, 91.88, map.states)?.name)
        assertEquals("Kerala", country(10.09, 77.06, map.states)?.name)
        assertNull(country(10.0, 65.0))
    }

    private fun pin(id: Long, x: Float, y: Float, photos: Int = 1): Pin {
        val p = (0 until photos).map { Photo(id * 100 + it, "u$id-$it", "p", "ready", null, null, null, "unreviewed", null, taken = 1) }
        return Pin(Album(SmartGroup("trip:$id", GroupKind.TRIP, p, "", ""), "T$id", "", "", p, 2025, false), x, y)
    }

    @Test
    fun pinsThatWouldOverlapShareOneUnderTheBiggestTrip() {
        val pins = listOf(pin(1, 10f, 10f), pin(2, 11f, 10f, photos = 5), pin(3, 40f, 10f))
        val near = cluster(pins, 5f, 5f)
        assertEquals(listOf("trip:2", "trip:3"), near.map { it.lead.album.key }.sorted())
        assertEquals(2, near.first { it.lead.album.key == "trip:2" }.pins.size)
        // Closer in, the same pins stand apart.
        assertEquals(3, cluster(pins, 0.5f, 0.5f).size)
    }

    @Test
    fun groupedPinsAreNamedByWhatTheyShare() {
        assertEquals("Delhi", clusterName(listOf("Delhi", "Delhi"), listOf(null, null), listOf("India", "India")))
        assertEquals("Kerala", clusterName(listOf("Munnar", "Varkala"), listOf("Kerala", "Kerala"), listOf("India", "India")))
        assertEquals("India", clusterName(listOf("Munnar", "Delhi"), listOf("Kerala", "Delhi"), listOf("India", "India")))
        assertEquals("Egypt +1", clusterName(listOf("Egypt", "Jordan"), listOf("Qina", "Ma`an"), listOf("Egypt", "Jordan")))
        // One trip over the border does not rename twenty.
        assertEquals("India", clusterName(listOf("A", "B", "C", "D", "Nepal"), List(5) { null }, List(4) { "India" } + "Nepal"))
        assertEquals("Egypt +2", clusterName(listOf("Egypt", "Jordan", "Oman"), listOf(null, null, null), listOf("Egypt", "Jordan", "Oman")))
    }
}
