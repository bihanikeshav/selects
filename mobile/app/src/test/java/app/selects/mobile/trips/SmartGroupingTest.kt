package app.selects.mobile.trips

import app.selects.mobile.util.dateRange
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import app.selects.mobile.db.Photo
import app.selects.mobile.gallery.AlbumNaming

private val utc = ZoneOffset.UTC
private const val HOUR = 3_600_000L
private var nextId = 1L

private fun at(date: String, hour: Int = 12) =
    LocalDate.parse(date).atStartOfDay(utc).toInstant().toEpochMilli() + hour * HOUR

private fun photo(time: Long, lat: Double? = null, lon: Double? = null, album: String = "Camera") =
    Photo(nextId++, "content://media/external/images/media/$nextId", "$nextId.jpg", "catalog", null, null, null, "unreviewed", null,
        taken = time, album = album, albumId = album.lowercase(), latitude = lat, longitude = lon, source = "gallery")

private val bengaluru = 12.97 to 77.59
private val cairo = 30.04 to 31.24
private val luxor = 25.69 to 32.64
private val amman = 31.95 to 35.93
private val darchula = 29.85 to 80.54
private val pithoragarh = 29.58 to 80.21
private val pune = 18.52 to 73.86
private val udaipur = 24.58 to 73.71
private val chittorgarh = 24.88 to 74.62
private val jodhpur = 26.24 to 73.02
private val bangkok = 13.75 to 100.50
private val chiangMai = 18.79 to 98.98
private val phuket = 7.88 to 98.39
private val paris = 48.86 to 2.35
private val lyon = 45.76 to 4.84
private val rome = 41.90 to 12.50
private val florence = 43.77 to 11.25
private val madrid = 40.42 to -3.70
private val barcelona = 41.39 to 2.17

private fun day(date: String, place: Pair<Double, Double>?, count: Int = 10) =
    (0 until count).map { photo(at(date, 8 + it % 12), place?.first, place?.second) }

private fun days(from: String, count: Int, place: Pair<Double, Double>?, perDay: Int = 10) =
    (0 until count).flatMap { day(LocalDate.parse(from).plusDays(it.toLong()).toString(), place, perDay) }

/** 105 days at home (Jan, Feb, then 5 Apr–19 May 2025): enough to be home without being told. */
private fun home(): List<Photo> = days("2025-01-01", 59, bengaluru) + days("2025-04-05", 46, bengaluru)

private val places =
    mapOf(
        bengaluru to ("IN" to "Bengaluru"), cairo to ("EG" to "Cairo"), luxor to ("EG" to "Luxor"), amman to ("JO" to "Amman"),
        darchula to ("NP" to "Darchula"), pithoragarh to ("IN" to "Pithoragarh"), pune to ("IN" to "Pune"),
        udaipur to ("IN" to "Udaipur"), chittorgarh to ("IN" to "Chittorgarh"), jodhpur to ("IN" to "Jodhpur"),
        bangkok to ("TH" to "Bangkok"), chiangMai to ("TH" to "Chiang Mai"), phuket to ("TH" to "Phuket"),
        paris to ("FR" to "Paris"), lyon to ("FR" to "Lyon"), rome to ("IT" to "Rome"), florence to ("IT" to "Florence"),
        madrid to ("ES" to "Madrid"), barcelona to ("ES" to "Barcelona"),
    )

private fun nearest(lat: Double, lon: Double) =
    places.entries.minBy { (it.key.first - lat) * (it.key.first - lat) + (it.key.second - lon) * (it.key.second - lon) }

private fun country(lat: Double, lon: Double) = nearest(lat, lon).value.first

/** A town name only within ~30 km, like the offline lookup. */
private fun city(lat: Double, lon: Double) =
    nearest(lat, lon).takeIf { abs(it.key.first - lat) < .3 && abs(it.key.second - lon) < .3 }?.value?.second

private fun plan(photos: List<Photo>, homes: List<Pair<Double, Double>> = emptyList(), byCity: Boolean = false) =
    SmartGrouping.plan(photos, utc, ::country, homes, ::city, byCity)

private fun groups(photos: List<Photo>, homes: List<Pair<Double, Double>> = emptyList(), byCity: Boolean = false) =
    plan(photos, homes, byCity).groups

private fun trips(photos: List<Photo>, homes: List<Pair<Double, Double>> = emptyList(), byCity: Boolean = false) =
    groups(photos, homes, byCity).filter { it.kind == GroupKind.TRIP }

private fun assertConserved(photos: List<Photo>, groups: List<SmartGroup>) {
    // Journeys repeat their trips' photos; every photo is in exactly one other album, or on the way to it.
    assertEquals(photos.map { it.id }.sorted(), groups.filter { it.kind != GroupKind.JOURNEY }.flatMap { it.photos + it.onTheWay }.map { it.id }.sorted())
}

class SmartGroupingTest {
    /** Photos of one day at two places, one after the other. */
    private fun travelDay(date: String, vararg parts: Pair<Pair<Double, Double>?, Int>): List<Photo> {
        var hour = 4
        return parts.flatMap { (place, n) -> (0 until n).map { photo(at(date, hour) + it * 60_000L, place?.first, place?.second) }.also { hour += 4 } }
    }

    @Test
    fun theCityTheFlightLeftFromIsOnTheWayNotInTheTrip() {
        val leaving = travelDay("2025-03-16", pune to 4, null to 1, cairo to 12)
        val photos = home() + leaving + day("2025-03-17", cairo) + day("2025-03-18", luxor)
        val result = groups(photos)
        assertConserved(photos, result)
        val trip = result.single { it.kind == GroupKind.TRIP }
        assertEquals(leaving.take(4).map { it.id }, trip.onTheWay.map { it.id })
        assertTrue(trip.photos.none { it.latitude == pune.first })
        // The name saved for the trip stays with it.
        assertEquals("trip:2025-03-16:eg", trip.key)
    }

    @Test
    fun homePhotosOnTheDayOfLeavingAndOfComingBackAreOnTheWay() {
        val out = travelDay("2025-03-16", bengaluru to 3, udaipur to 12)
        val back = travelDay("2025-03-18", udaipur to 12, bengaluru to 3)
        val photos = home() + out + day("2025-03-17", udaipur) + back
        val result = groups(photos)
        assertConserved(photos, result)
        val trip = result.single { it.kind == GroupKind.TRIP }
        assertEquals((out.take(3) + back.takeLast(3)).map { it.id }, trip.onTheWay.map { it.id })
        assertEquals(34, trip.photos.size)
    }

    @Test
    fun aBorderDayIsSharedBetweenTheTwoTrips() {
        val border = travelDay("2025-03-18", cairo to 4, amman to 12)
        val photos = home() + days("2025-03-16", 2, cairo, 15) + border + day("2025-03-19", amman, 15)
        val result = groups(photos)
        assertConserved(photos, result)
        val byPlace = result.filter { it.kind == GroupKind.TRIP }.associateBy { it.place }
        assertEquals(34, byPlace.getValue("Egypt").photos.size)
        assertEquals(27, byPlace.getValue("Jordan").photos.size)
        assertTrue(byPlace.values.all { it.onTheWay.isEmpty() })
    }

    @Test
    fun aTripAwayFromHomeIsOneAlbumIncludingUntaggedPhotos() {
        val trip =
            day("2025-03-16", cairo) + day("2025-03-17", null, 5) + day("2025-03-18", luxor) + day("2025-03-19", luxor)
        val photos = home() + trip
        val result = groups(photos)
        assertConserved(photos, result)
        val trips = result.filter { it.kind == GroupKind.TRIP }
        assertEquals(1, trips.size)
        assertEquals(trip.map { it.id }.toSet(), trips.single().photos.map { it.id }.toSet())
        assertEquals("trip:2025-03-16:eg", trips.single().key)
        assertEquals("Egypt", trips.single().place)
        assertEquals("16–19 Mar ’25", trips.single().dateLabel)
    }

    @Test
    fun everydayPhotosAtHomeFormMonthlyAlbums() {
        val result = groups(home())
        assertEquals(listOf("month:2025-05", "month:2025-04", "month:2025-02", "month:2025-01"), result.map { it.key })
        assertEquals("May", result.first().title)
        assertEquals("May 2025", result.first().dateLabel)
    }

    @Test
    fun movingBetweenTwoForeignCountriesStartsANewTrip() {
        val photos = home() + day("2025-03-16", cairo) + day("2025-03-17", luxor) + day("2025-03-18", amman) + day("2025-03-19", amman)
        val trips = groups(photos).filter { it.kind == GroupKind.TRIP }
        assertEquals(listOf("trip:2025-03-18:jo", "trip:2025-03-16:eg"), trips.map { it.key })
    }

    @Test
    fun crossingABorderNearHomeDoesNotSplitATrip() {
        val photos = home() + day("2025-03-11", darchula) + day("2025-03-12", pithoragarh) + day("2025-03-13", darchula)
        assertEquals(1, groups(photos).count { it.kind == GroupKind.TRIP })
    }

    @Test
    fun aLongJumpAfterADayWithoutPhotosIsANewJourney() {
        // Uttarakhand, a quiet day, then a road trip from Pune: 1,300 km apart.
        val photos = home() + day("2025-03-11", pithoragarh) + day("2025-03-12", pithoragarh) + day("2025-03-14", pune) + day("2025-03-15", pune)
        assertEquals(listOf("trip:2025-03-14:pune", "trip:2025-03-11:pithoragarh"), groups(photos).filter { it.kind == GroupKind.TRIP }.map { it.key })
    }

    @Test
    fun theHomeAirportAndAShortOutingWithFewPhotosAreNotTrips() {
        val airport = 13.20 to 77.71 // 27 km from the city centre
        val photos = home() + day("2025-03-07", airport) + day("2025-03-08", cairo, count = 3)
        val result = groups(photos)
        assertConserved(photos, result)
        assertTrue(result.none { it.kind == GroupKind.TRIP })
    }

    @Test
    fun monthsWithOnlyAFewPhotosGatherIntoOneAlbumPerYear() {
        val photos = home() + day("2025-07-04", bengaluru, 3) + day("2025-09-12", bengaluru, 2) + day("2024-11-02", null, 4)
        val result = groups(photos)
        assertConserved(photos, result)
        val more2025 = result.single { it.key == "more:2025" }
        assertEquals(GroupKind.MORE, more2025.kind)
        assertEquals("More from 2025", more2025.title)
        assertEquals(5, more2025.photos.size)
        assertEquals(4, result.single { it.key == "more:2024" }.photos.size)
    }

    @Test
    fun busyDaysWithoutLocationFormTheirOwnAlbum() {
        // No GPS at all: a three-day burst of 60 photos is probably a trip or an event.
        val burst = day("2024-12-22", null, 20) + day("2024-12-23", null, 20) + day("2024-12-24", null, 20)
        val quiet = day("2024-12-02", null, 9) + day("2024-12-28", null, 9)
        val result = groups(burst + quiet)
        assertConserved(burst + quiet, result)
        val run = result.single { it.kind == GroupKind.RUN }
        assertEquals(burst.map { it.id }.toSet(), run.photos.map { it.id }.toSet())
        assertEquals("22–24 Dec ’24", run.dateLabel)
        assertEquals(18, result.single { it.key == "month:2024-12" }.photos.size)
    }

    @Test
    fun foldersThePersonMadeStayWhole() {
        val ladakh =
            day("2024-06-01", 34.16 to 77.58).map { it.copy(album = "Ladakh", albumId = "ladakh") } +
                day("2024-06-09", null).map { it.copy(album = "Ladakh", albumId = "ladakh") }
        val result = groups(home() + ladakh)
        val folder = result.single { it.kind == GroupKind.FOLDER }
        assertEquals("Ladakh", folder.title)
        assertEquals("folder:ladakh", folder.key)
        assertEquals(ladakh.size, folder.photos.size)
    }

    @Test
    fun fifteenDaysInACityIsATripNotHome() {
        val stay = days("2025-06-01", 15, pune)
        val photos = home() + stay
        val result = groups(photos)
        assertConserved(photos, result)
        val trip = result.single { it.kind == GroupKind.TRIP }
        assertEquals(stay.map { it.id }.toSet(), trip.photos.map { it.id }.toSet())
        assertEquals("Pune", trip.place)
    }

    @Test
    fun aNewLibraryWithAFewWeeksSomewhereHasNoHome() {
        // The old rule called 15 days across three months home. Now only 100+ days, or the owner, do.
        val photos = listOf("2025-01", "2025-02", "2025-03", "2025-04").flatMap { m -> listOf("05", "10", "15", "20", "25").flatMap { day("$m-$it", bengaluru) } }
        val result = plan(photos)
        assertFalse(result.homeKnown)
        assertEquals(setOf("IN"), result.homeCountries)
    }

    @Test
    fun aHundredDaysMakeAHomeAndItsCountryIsHomeCountry() {
        val result = plan(home() + day("2025-03-16", cairo) + day("2025-03-17", cairo))
        assertTrue(result.homeKnown)
        assertEquals(setOf("IN"), result.homeCountries)
        assertEquals(1, result.groups.count { it.kind == GroupKind.TRIP })
        assertTrue(result.groups.filter { it.kind == GroupKind.TRIP }.none { t -> t.photos.any { it.latitude == bengaluru.first } })
    }

    @Test
    fun theOwnersHomeTownWins() {
        // Thirty days in Pune and no history anywhere else: Pune is home because the owner said so.
        val photos = days("2025-06-01", 30, pune) + day("2025-07-10", cairo) + day("2025-07-11", cairo)
        assertEquals(2, trips(photos).size)
        val owned = plan(photos, homes = listOf(pune))
        assertTrue(owned.homeKnown)
        assertEquals(setOf("IN"), owned.homeCountries)
        assertEquals(listOf("trip:2025-07-10:eg"), owned.groups.filter { it.kind == GroupKind.TRIP }.map { it.key })
    }

    @Test
    fun aRoadTripAtHomeIsOneTripPerCityAndPassThroughsJoinANeighbour() {
        val udaipurDays = day("2025-03-07", udaipur) + day("2025-03-08", udaipur)
        val passThrough = day("2025-03-09", chittorgarh, 3)
        val jodhpurDays = day("2025-03-10", jodhpur, 15) + day("2025-03-11", jodhpur, 15)
        val photos = home() + udaipurDays + passThrough + jodhpurDays
        val result = groups(photos)
        assertConserved(photos, result)
        val trips = result.filter { it.kind == GroupKind.TRIP }
        assertEquals(listOf("Jodhpur", "Udaipur"), trips.map { it.place })
        assertEquals(listOf("trip:2025-03-09:jodhpur", "trip:2025-03-07:udaipur"), trips.map { it.key })
        assertEquals((jodhpurDays + passThrough).map { it.id }.toSet(), trips[0].photos.map { it.id }.toSet())
    }

    @Test
    fun theSameCityAfterAShortHopStaysOneTrip() {
        val photos = home() + day("2025-03-07", udaipur) + day("2025-03-08", chittorgarh, 4) + day("2025-03-09", udaipur)
        val trips = trips(photos)
        assertEquals(1, trips.size)
        assertEquals("Udaipur", trips.single().place)
        assertEquals(24, trips.single().photos.size)
        // A busy day out and back is still one visit.
        val dayOut = home() + days("2025-03-07", 2, udaipur) + day("2025-03-09", chittorgarh, 30) + days("2025-03-10", 2, udaipur)
        assertEquals(listOf("Udaipur"), trips(dayOut).map { it.place })
    }

    @Test
    fun aTripAbroadIsOneTripPerCountryWithItsCitiesInside() {
        val photos = home() + days("2025-03-07", 3, bangkok) + days("2025-03-10", 3, chiangMai) + days("2025-03-13", 2, phuket)
        val trip = trips(photos).single()
        assertEquals("Thailand", trip.place)
        assertEquals("trip:2025-03-07:th", trip.key)
        assertEquals(setOf("Bangkok", "Chiang Mai", "Phuket"), trip.photos.mapNotNull { city(it.latitude!!, it.longitude!!) }.toSet())
    }

    @Test
    fun byCityAbroadSplitsACountryTripIntoCities() {
        val photos = home() + days("2025-03-07", 3, bangkok) + days("2025-03-10", 3, chiangMai) + day("2025-03-13", phuket, 3)
        val trips = trips(photos, byCity = true)
        assertEquals(listOf("Chiang Mai", "Bangkok"), trips.map { it.place })
        assertEquals(listOf("trip:2025-03-10:chiang-mai", "trip:2025-03-07:bangkok"), trips.map { it.key })
    }

    @Test
    fun aLongJourneyAcrossEuropeIsOneTripPerCountry() {
        val france = days("2025-06-01", 15, paris) + days("2025-06-16", 15, lyon)
        val italy = days("2025-07-01", 15, rome) + days("2025-07-16", 15, florence)
        val spain = days("2025-07-31", 15, madrid) + days("2025-08-15", 15, barcelona)
        val photos = home() + france + italy + spain
        val result = groups(photos)
        assertConserved(photos, result)
        val trips = result.filter { it.kind == GroupKind.TRIP }
        assertEquals(listOf("Spain", "Italy", "France"), trips.map { it.place })
        assertEquals(france.map { it.id }.toSet(), trips[2].photos.map { it.id }.toSet())
        trips.forEach { trip -> assertEquals(2, trip.photos.mapNotNull { city(it.latitude!!, it.longitude!!) }.distinct().size) }
        assertEquals(6, trips(photos, byCity = true).size)
    }

    @Test
    fun aLibraryWithNoHomeDoesNotCollapseIntoOneTrip() {
        val everyday = (0 until 20).flatMap { day(LocalDate.parse("2025-01-01").plusDays(it * 2L).toString(), bengaluru) }
        val photos = everyday + days("2025-02-15", 3, pune) + days("2025-02-20", 3, bengaluru) + days("2025-03-01", 3, cairo)
        val result = plan(photos)
        assertFalse(result.homeKnown)
        assertConserved(photos, result.groups)
        val trips = result.groups.filter { it.kind == GroupKind.TRIP }
        // Without a home every located day is away, but each stay is its own trip, never one chain.
        assertEquals(4, trips.size)
        trips.forEach { trip -> assertEquals(1, trip.photos.mapNotNull { city(it.latitude!!, it.longitude!!) }.distinct().size) }
        assertEquals(days("2025-03-01", 3, cairo).size, trips.single { it.place == "Egypt" }.photos.size)
        assertTrue(trips.any { it.place == "Pune" })
    }

    @Test
    fun keysAreStableAndOldNamesCarryOver() {
        val photos = home() + day("2025-03-16", cairo) + day("2025-03-17", cairo) + day("2025-03-18", luxor) + day("2025-03-19", luxor)
        assertEquals(trips(photos).map { it.key }, trips(photos).map { it.key })
        val trip = trips(photos).single()
        // Named before trips had a place in their key.
        val names = mapOf("trip:2025-03-16" to "Honeymoon", "month:2025-01" to "January")
        assertEquals("Honeymoon", AlbumNaming.customName(trip, names))
        // The other abroad setting finds the same name from either key.
        val cairoTrip = trips(photos, byCity = true).single { it.key.startsWith("trip:2025-03-16:") }
        assertEquals("trip:2025-03-16:cairo", cairoTrip.key)
        assertEquals("Honeymoon", AlbumNaming.customName(cairoTrip, mapOf("trip:2025-03-16:eg" to "Honeymoon")))
        assertEquals("Nile", AlbumNaming.customName(cairoTrip, mapOf("trip:2025-03-16:cairo" to "Nile", "trip:2025-03-16" to "Honeymoon")))
        assertEquals(listOf("trip:2025-03-16", "trip:2025-03-16:cairo"), AlbumNaming.aliases("trip:2025-03-16:eg", names.keys + "trip:2025-03-16:cairo" + "trip:2025-03-17:x"))
        assertNull(AlbumNaming.customName(SmartGroup("month:2025-02", GroupKind.MONTH, trip.photos, "", ""), names))
        // A trip the grouping named keeps that name.
        assertEquals("Egypt", AlbumNaming.name(trip) { "Somewhere" }.place)
    }

    private fun journeys(photos: List<Photo>, byCity: Boolean = false) = groups(photos, byCity = byCity).filter { it.kind == GroupKind.JOURNEY }

    @Test
    fun tripsBackToBackAreOneJourneyAndKeepTheirKeys() {
        val photos = home() + days("2025-03-07", 2, udaipur) + days("2025-03-09", 2, jodhpur)
        val trips = trips(photos)
        val journey = journeys(photos).single()
        assertEquals("journey:2025-03-07", journey.key)
        assertEquals(listOf("trip:2025-03-07:udaipur", "trip:2025-03-09:jodhpur"), journey.chapters)
        assertEquals(listOf("trip:2025-03-09:jodhpur", "trip:2025-03-07:udaipur"), trips.map { it.key })
        assertEquals("2 cities", journey.stops)
        assertEquals("Mar ’25", journey.dateLabel)
        assertEquals(40, journey.photos.size)
    }

    @Test
    fun quietDaysBetweenTripsStillChain() {
        // Two days without photos between Udaipur and Jodhpur: still the same journey.
        val photos = home() + days("2025-03-07", 2, udaipur) + days("2025-03-11", 2, jodhpur)
        assertEquals(1, journeys(photos).size)
    }

    @Test
    fun aDayAtHomeBreaksTheJourney() {
        val photos = home() + days("2025-03-07", 2, udaipur) + day("2025-03-09", bengaluru) + days("2025-03-10", 2, jodhpur)
        assertEquals(2, trips(photos).size)
        assertTrue(journeys(photos).isEmpty())
    }

    @Test
    fun aTripWithNoNeighboursStaysAPlainTrip() {
        val photos = home() + days("2025-03-07", 3, bangkok) + days("2025-03-20", 2, udaipur)
        assertEquals(2, trips(photos).size)
        assertTrue(journeys(photos).isEmpty())
    }

    @Test
    fun countriesBackToBackAreOneJourneyAbroad() {
        val photos =
            home() + days("2025-06-01", 15, paris) + days("2025-06-16", 15, lyon) + days("2025-07-01", 15, rome) +
                days("2025-07-16", 15, florence) + days("2025-07-31", 15, madrid) + days("2025-08-15", 15, barcelona)
        val journey = journeys(photos).single()
        assertEquals(listOf("trip:2025-06-01:fr", "trip:2025-07-01:it", "trip:2025-07-31:es"), journey.chapters)
        assertEquals("3 countries", journey.stops)
        assertEquals("Jun–Aug ’25", journey.dateLabel)
        assertEquals(6, journeys(photos, byCity = true).single().chapters.size)
    }

    @Test
    fun aJourneyNameSurvivesRegrouping() {
        val photos = home() + days("2025-03-07", 2, udaipur) + days("2025-03-09", 2, jodhpur)
        val names = mapOf("journey:2025-03-07" to "Rajasthan with Ma")
        assertEquals("Rajasthan with Ma", AlbumNaming.customName(journeys(photos).single(), names))
        assertEquals("Rajasthan with Ma", AlbumNaming.customName(journeys(photos).single(), names))
        // Trip names stay on the trips.
        assertNull(AlbumNaming.customName(trips(photos).first(), names))
    }

    @Test
    fun unknownDatesStaySeparate() {
        val result = groups(home() + photo(0))
        assertEquals(1, result.single { it.kind == GroupKind.UNKNOWN }.photos.size)
    }

    @Test
    fun dateRangesReadNaturally() {
        assertEquals("16 Mar ’25", dateRange(at("2025-03-16"), at("2025-03-16", 20), utc))
        assertEquals("28 Mar–4 Apr ’25", dateRange(at("2025-03-28"), at("2025-04-04"), utc))
        assertEquals("30 Dec ’24–2 Jan ’25", dateRange(at("2024-12-30"), at("2025-01-02"), utc))
    }
}
