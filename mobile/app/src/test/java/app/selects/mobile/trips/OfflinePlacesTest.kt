package app.selects.mobile.trips

import java.io.File
import java.util.zip.GZIPInputStream
import org.junit.Assert.*
import org.junit.Test
import app.selects.mobile.db.Photo

class OfflinePlacesTest {
    private val places =
        OfflinePlaces.read(
            listOf(
                    "1\tLeh\t34.165\t77.584\tIN\t37475\tIN.41\tLadakh",
                    "2\tShymkent\t42.31\t69.60\tKZ\t1200000\tKZ.1\tShymkent",
                    "3\tDateline\t0\t179.99\tFJ\t20000\tFJ.1\tIslands",
                    "4\tKargil\t34.553\t76.134\tIN\t16716\tIN.41\tLadakh",
                    "5\tDiskit\t34.6\t77.55\tIN\t5000\tIN.41\tLadakh",
                    "6\tTurkistan\t43.30\t68.27\tKZ\t160000\tKZ.2\tTurkistan Region",
                    "7\tTaraz\t42.90\t71.37\tKZ\t358000\tKZ.3\tZhambyl",
                    "8\tLenger\t42.18\t69.88\tKZ\t25000\tKZ.2\tTurkistan Region",
                )
                .joinToString("\n")
                .byteInputStream()
        )

    private fun photo(id: Long, lat: Double? = 34.165, lon: Double? = 77.584, day: Long = 1) =
        Photo(
            id,
            "$id",
            "$id.jpg",
            "catalog",
            null,
            null,
            null,
            "unreviewed",
            null,
            taken = day * 86_400_000L + id * 15 * 60_000L,
            latitude = lat,
            longitude = lon,
        )

    @Test
    fun bundledDataContainsRealTravelLocations() {
        val bundled =
            GZIPInputStream(File("src/main/assets/places.bin").inputStream())
                .use(OfflinePlaces::read)
        assertEquals("Leh", bundled.lookup(34.165, 77.584)?.label)
        assertEquals("Shymkent", bundled.lookup(42.31, 69.60)?.label)
    }

    @Test
    fun largeCitiesNameTheirNeighbourhoodsButNotSeparateCities() {
        val bundled =
            GZIPInputStream(File("src/main/assets/places.bin").inputStream())
                .use(OfflinePlaces::read)
        // Dharavi, Meenambakkam, Yunusobod, Gharroli and Samalka sit inside these metros.
        assertEquals("Mumbai", bundled.lookup(19.05, 72.86667)?.label)
        assertEquals("Chennai", bundled.lookup(12.98456, 80.1747)?.label)
        assertEquals("Tashkent", bundled.lookup(41.37139, 69.27944)?.label)
        assertEquals("Delhi", bundled.lookup(28.6167, 77.33207)?.label)
        assertEquals("Delhi", bundled.lookup(28.53499, 77.09079)?.label)
        // A distinct city next to a metro keeps its own name.
        assertEquals("Gandhinagar", bundled.lookup(23.21667, 72.68333)?.label)
        assertEquals("Sepang", bundled.lookup(2.6931, 101.7498)?.label)
    }

    @Test
    fun unknownAndInvalidLocationsNeverInventNames() {
        assertNull(places.lookup(Double.NaN, 77.0))
        assertNull(places.lookup(91.0, 77.0))
        assertNull(places.lookup(20.0, -100.0))
        assertNull(places.labelFor(listOf(photo(1))))
        assertNull(
            places.labelFor(listOf(photo(1).copy(taken = 1_000), photo(2).copy(taken = 121_000)))
        )
        assertNull(places.labelFor((1L..10L).map { photo(it, if (it == 1L) 34.165 else null) }))
    }

    @Test
    fun nearbyLabelsAndDateLineSearchRemainHonest() {
        assertEquals("Near Leh", places.lookup(34.4, 77.584)?.label)
        assertEquals("Dateline", places.lookup(0.0, -179.99)?.label)
    }

    @Test
    fun burstsCannotHideOtherStopsButStraysDoNotBlockNames() {
        assertEquals("Leh", places.labelFor((1L..10L).map { photo(it) }))
        // Each day counts equally: 50 photos in Leh do not outvote a day in Shymkent.
        val trip =
            (1L..50L).map { photo(it) } +
                listOf(photo(101, 42.31, 69.60, 3), photo(102, 42.31, 69.60, 3))
        assertEquals("Leh & Shymkent", places.labelFor(trip))
        // One photo elsewhere (an airport, a bad GPS fix) is under 15% and is ignored.
        assertEquals("Leh", places.labelFor((1L..10L).map { photo(it) } + photo(11, 42.31, 69.60)))
    }

    @Test
    fun threeStopsUseTheirSharedRegionOrNothing() {
        val ladakh =
            listOf(
                photo(1),
                photo(2),
                photo(3, 34.553, 76.134, 2),
                photo(4, 34.553, 76.134, 2),
                photo(5, 34.6, 77.55, 3),
                photo(6, 34.6, 77.55, 3),
            )
        assertEquals("Ladakh", places.labelFor(ladakh, home = "IN"))
        // Stops across countries share no region or country.
        assertNull(places.labelFor(ladakh + photo(7, 42.31, 69.60, 4), home = "IN"))
    }

    @Test
    fun tripsAbroadUseTheCountryButHomeTripsDoNot() {
        val kazakhstan =
            listOf(
                photo(1, 42.31, 69.60, 1),
                photo(2, 42.31, 69.60, 1),
                photo(3, 43.30, 68.27, 2),
                photo(4, 43.30, 68.27, 2),
                photo(5, 42.90, 71.37, 3),
                photo(6, 42.90, 71.37, 3),
            )
        assertEquals("Kazakhstan", places.labelFor(kazakhstan, home = "IN"))
        // At home, a tour through several regions names its main stops instead.
        assertEquals("Shymkent, Turkistan & more", places.labelFor(kazakhstan, home = "KZ"))
    }

    @Test
    fun aSuburbJoinsItsCityUnlessMostPhotosWereTakenThere() {
        fun days(lat: Double, lon: Double, vararg days: Long) =
            days.flatMap { day -> listOf(photo(day * 2, lat, lon, day), photo(day * 2 + 1, lat, lon, day)) }
        val shymkent = days(42.31, 69.60, 1, 2, 3)
        assertEquals("Shymkent", places.labelFor(shymkent + days(42.18, 69.88, 4)))
        assertEquals("Lenger & Shymkent", places.labelFor(days(42.18, 69.88, 1, 2, 3) + days(42.31, 69.60, 4)))
    }

    @Test
    fun homeCountryIsWhereMostLocatedPhotosAre() {
        val photos = (1L..5L).map { photo(it) } + photo(6, 42.31, 69.60) + photo(7, null, null)
        assertEquals("IN", places.homeCountry(photos))
        assertNull(places.homeCountry(listOf(photo(1, null, null))))
    }
}
