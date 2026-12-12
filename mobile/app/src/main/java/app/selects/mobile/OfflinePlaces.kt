package app.selects.mobile

import android.content.Context
import java.io.InputStream
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.math.*

/** Public place data stays on-device. No platform geocoder or network requests are used. */
class OfflinePlaces private constructor(private val cells: Map<Int, List<Place>>) {
    data class Place(
        val id: Long,
        val name: String,
        val latitude: Double,
        val longitude: Double,
        val country: String,
        val population: Long,
        val regionKey: String = "",
        val region: String = "",
    )

    data class Match(val place: Place, val distanceKm: Double, val withinCity: Boolean = false) {
        // Town centers are points, not municipal boundaries. Do not imply an exact location.
        val label: String
            get() = if (withinCity || distanceKm <= 10) place.name else "Near ${place.name}"
    }

    fun lookup(latitude: Double, longitude: Double): Match? {
        if (!valid(latitude, longitude)) return null
        val latitudeRange = 60.0 / 111.0
        val longitudeRange =
            (latitudeRange / cos(Math.toRadians(latitude)).absoluteValue.coerceAtLeast(.001))
                .coerceAtMost(180.0)
        val matches = mutableListOf<Match>()
        val firstLat = floor((latitude - latitudeRange).coerceAtLeast(-90.0)).toInt()
        val lastLat = floor((latitude + latitudeRange).coerceAtMost(89.999999)).toInt()
        val firstLon = floor(longitude - longitudeRange).toInt()
        val lastLon = floor(longitude + longitudeRange).toInt()
        for (lat in firstLat..lastLat) {
            for (rawLon in firstLon..lastLon) {
                val lon = ((rawLon + 180) % 360 + 360) % 360 - 180
                cells[cell(lat, lon)]?.forEach { place ->
                    val distance = distance(latitude, longitude, place.latitude, place.longitude)
                    if (distance <= 60) matches.add(Match(place, distance))
                }
            }
        }
        // Inside a city, the nearest point is usually a neighbourhood (Dharavi rather than
        // Mumbai). A city of 300k+ people covers a radius that grows with its population.
        matches
            .filter { it.place.population >= 300_000 && it.distanceKm <= cityRadiusKm(it.place) }
            .maxByOrNull { it.place.population }
            ?.let { return it.copy(withinCity = true) }
        // Prefer recognizable city context to a suburb or tiny administrative settlement.
        // Otherwise use a genuinely nearby town, or explicitly say "Near" a larger city.
        return matches
            .filter { it.place.population >= 15_000 && it.distanceKm <= 20 }
            .minByOrNull { it.distanceKm }
            ?: matches.filter { it.distanceKm <= 15 }.minByOrNull { it.distanceKm }
            ?: matches.filter { it.place.population >= 15_000 }.minByOrNull { it.distanceKm }
    }

    /**
     * [home] is the library's home country. Trips abroad can be named by country; home trips
     * are named by city or region instead, since "India" says nothing to someone in India.
     */
    fun labelFor(photos: List<Photo>, home: String? = null): String? = explain(photos, home).first

    /** The label plus why it was chosen or withheld, for diagnostics and tests. */
    fun explain(photos: List<Photo>, home: String? = null): Pair<String?, String> {
        val located = photos.filter { valid(it.latitude, it.longitude) }.sortedBy { it.taken }
        // A group without GPS on most photos can still be named when many photos agree.
        if (located.size < 2 || (located.size.toDouble() / photos.size < .30 && located.size < 40))
            return null to "too few located (${located.size}/${photos.size})"
        if (located.last().taken - located.first().taken < 10 * 60_000L)
            return null to "under 10 minutes"
        // Bounded, evenly spaced lookups keep huge groups cheap.
        val sample =
            if (located.size <= MAX_LOOKUPS) located
            else (0 until MAX_LOOKUPS).map { located[it * (located.size - 1) / (MAX_LOOKUPS - 1)] }
        // Each day counts equally, so a burst of photos in one city cannot name a whole trip.
        val days = sample.groupBy { it.taken / 86_400_000L }.values
        val shares = mutableMapOf<Long, Double>()
        val nearest = mutableMapOf<Long, MutableList<Match>>()
        var unplaced = 0.0
        days.forEach { day ->
            val weight = 1.0 / days.size / day.size
            day.forEach { photo ->
                val match = lookup(photo.latitude!!, photo.longitude!!)
                if (match == null) unplaced += weight
                else {
                    shares.merge(match.place.id, weight, Double::plus)
                    nearest.getOrPut(match.place.id) { mutableListOf() }.add(match)
                }
            }
        }
        if (unplaced > .25) return null to "far from any town (${(unplaced * 100).roundToInt()}%)"
        // A stop holds at least 15% of the trip. Strays (an airport, one bad fix) are ignored.
        val stops =
            shares.entries
                .filter { it.value >= STOP_SHARE }
                .sortedByDescending { it.value }
                .map { nearest.getValue(it.key) }
        if (stops.isEmpty()) return regionOrCountry(nearest.values.toList(), home, "scattered")
        // A suburb or airport next to a much bigger city is part of that city's visit,
        // unless most photos were taken there (Kanyakumari, not nearby Nagercoil).
        if (stops.size == 2) {
            val (first, second) = stops.map { it.first().place }
            if (
                first.population >= 3 * second.population &&
                    distance(first.latitude, first.longitude, second.latitude, second.longitude) <= 40
            )
                return first.name to "city with nearby stop"
        }
        // A trip abroad with several stops is remembered by its country ("Sri Lanka"), even
        // when it began with a drive through the home country (Gorakhpur, then Nepal).
        val abroad = stops.filter { it.first().place.country != home }
        val foreign = abroad.map { it.first().place.country }.distinct()
        if (
            home != null &&
                stops.size >= 2 &&
                foreign.size == 1 &&
                abroad.sumOf { shares.getValue(it.first().place.id) } >
                    (stops - abroad.toSet()).sumOf { shares.getValue(it.first().place.id) }
        )
            countryName(foreign.single())?.let { return it to "abroad, ${stops.size} stops" }
        if (stops.size == 1) {
            val top = shares.getValue(stops.single().first().place.id)
            // A long tour with one favourite stop is still a tour (Kohima among six towns).
            val minor =
                shares.entries
                    .filter { it.value >= MINOR_SHARE }
                    .sortedByDescending { it.value }
                    .map { nearest.getValue(it.key) }
            if (top < .5 && minor.size >= 3) return regionOrCountry(minor, home, "long tour")
            val visits = stops.single()
            // Median distance, so a few photos on the outskirts do not add "Near".
            return visits.sortedBy { it.distanceKm }[visits.size / 2].label to "city"
        }
        if (stops.size == 2) {
            val (first, second) = stops.map { it.first().place }
            return "${first.name} & ${second.name}" to "two stops"
        }
        return regionOrCountry(stops, home, "${stops.size} stops")
    }

    private fun regionOrCountry(
        stops: List<List<Match>>,
        home: String?,
        why: String,
    ): Pair<String?, String> {
        val places = stops.map { it.first().place }
        val region = places.map { it.regionKey }.distinct().singleOrNull()
        if (region != null && places.first().region.isNotBlank())
            return places.first().region to "$why, one region"
        val country = places.map { it.country }.distinct().singleOrNull()
        if (country != null && country != home)
            countryName(country)?.let { return it to "$why, one country" }
        // A tour through several states at home: name where most photos were taken.
        if (country != null && places.size >= 3)
            return "${places[0].name}, ${places[1].name} & more" to "$why, tour"
        return null to "$why across regions"
    }

    private fun countryName(code: String): String? =
        Locale("", code).getDisplayCountry(Locale.ENGLISH).takeIf { it.isNotBlank() && it != code }

    /**
     * Towns whose name starts with [query] (then contains it), biggest first. Used to pick
     * home towns by name, fully offline.
     */
    fun search(query: String, limit: Int = 8): List<Place> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.length < 2) return emptyList()
        val all = cells.values.asSequence().flatten()
        val starts = all.filter { it.name.lowercase(Locale.ROOT).startsWith(q) }.sortedByDescending { it.population }.take(limit).toList()
        if (starts.size >= limit) return starts
        val contains =
            all.filter { it.name.lowercase(Locale.ROOT).contains(q) && it !in starts }
                .sortedByDescending { it.population }
                .take(limit - starts.size)
        return starts + contains
    }

    /** "Pune, Maharashtra, India". */
    fun describe(place: Place): String =
        listOfNotNull(place.name, place.region.takeIf { it.isNotBlank() && it != place.name }, countryName(place.country))
            .joinToString(", ")

    /** The country with the most located photos, sampled evenly. */
    fun homeCountry(photos: List<Photo>): String? {
        val located = photos.filter { valid(it.latitude, it.longitude) }
        if (located.isEmpty()) return null
        val step = (located.size / 500).coerceAtLeast(1)
        return located
            .filterIndexed { index, _ -> index % step == 0 }
            .mapNotNull { lookup(it.latitude!!, it.longitude!!)?.place?.country }
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key
    }

    companion object {
        private const val MAX_LOOKUPS = 300
        private const val STOP_SHARE = .15
        private const val MINOR_SHARE = .05

        @Volatile private var instance: OfflinePlaces? = null

        /** Call on an IO dispatcher once; subsequent calls reuse the immutable spatial index. */
        fun load(context: Context): OfflinePlaces =
            instance
                ?: synchronized(this) {
                    instance
                        ?: context.assets.open("places.bin").use { stream ->
                            GZIPInputStream(stream).use(::read).also { instance = it }
                        }
                }

        internal fun read(stream: InputStream): OfflinePlaces {
            val cells = mutableMapOf<Int, MutableList<Place>>()
            val countries = mutableMapOf<String, String>()
            val regions = mutableMapOf<String, Pair<String, String>>()
            stream.bufferedReader().forEachLine { line ->
                val fields = line.split('\t')
                require(fields.size == 8) { "Invalid bundled place record" }
                val country = countries.getOrPut(fields[4]) { fields[4] }
                val region = regions.getOrPut(fields[6]) { fields[6] to fields[7] }
                val place =
                    Place(
                        fields[0].toLong(),
                        fields[1],
                        fields[2].toDouble(),
                        fields[3].toDouble(),
                        country,
                        fields[5].toLong(),
                        region.first,
                        region.second,
                    )
                require(valid(place.latitude, place.longitude))
                cells
                    .getOrPut(cell(floor(place.latitude).toInt(), floor(place.longitude).toInt())) {
                        mutableListOf()
                    }
                    .add(place)
            }
            return OfflinePlaces(cells)
        }

        // About 26 km for Mumbai, 18 km for Chennai, 14 km for Tashkent, 11 km at 1M.
        private fun cityRadiusKm(place: Place) = 11 * cbrt(place.population / 1_000_000.0)

        private fun cell(lat: Int, lon: Int) = (lat + 90) * 360 + lon + 180

        private fun valid(lat: Double?, lon: Double?) =
            lat != null &&
                lon != null &&
                lat.isFinite() &&
                lon.isFinite() &&
                lat in -90.0..90.0 &&
                lon in -180.0..180.0

        private fun distance(a: Double, b: Double, c: Double, d: Double): Double {
            val latitude = Math.toRadians(c - a)
            val longitude = Math.toRadians(d - b)
            val h =
                sin(latitude / 2).pow(2) +
                    cos(Math.toRadians(a)) * cos(Math.toRadians(c)) * sin(longitude / 2).pow(2)
            return 6371 * 2 * asin(sqrt(h.coerceIn(0.0, 1.0)))
        }
    }
}
