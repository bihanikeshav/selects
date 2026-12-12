package app.selects.mobile

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.*

/** What kind of evidence formed an album. The UI titles each kind differently. */
enum class GroupKind {
    /** A folder the person made (not a camera folder). Kept whole. */
    FOLDER,
    /** Consecutive days away from the places the person usually is. */
    TRIP,
    /** Two or more trips back to back with no day at home between them; its [SmartGroup.chapters] are the trips. */
    JOURNEY,
    /** Several busy consecutive days without location data. */
    RUN,
    /** Everyday photos from one month. */
    MONTH,
    /** Months with only a few photos, gathered per year. */
    MORE,
    UNKNOWN,
}

data class SmartGroup(
    /** Stable across rescans, so renames survive. */
    val key: String,
    val kind: GroupKind,
    val photos: List<Photo>,
    /** "17–26 Mar ’25", "March 2025", "2024". */
    val dateLabel: String,
    /** Folder name, or the date title for automatic albums. */
    val title: String,
    /** Offline place name, when the evidence supports one. */
    val place: String? = null,
    /** A journey's trips, in order, by key. Trip keys never change because of a journey. */
    val chapters: List<String> = emptyList(),
    /** A journey's stops: "11 cities", "3 countries", "4 places". */
    val stops: String? = null,
    /**
     * Photos from the days of this trip taken before arriving or after leaving (the airport at
     * home, the city the flight left from). Never part of [photos], so never a cover, Best or story.
     */
    val onTheWay: List<Photo> = emptyList(),
) {
    /** The middle of the trip's located photos (median, so one bad fix cannot move it). */
    val center: Pair<Double, Double>? by lazy {
        val at = photos.filter { it.latitude != null && it.longitude != null }
        if (at.isEmpty()) null else at.map { it.latitude!! }.sorted()[at.size / 2] to at.map { it.longitude!! }.sorted()[at.size / 2]
    }

    val id: Long
        get() = photos.minOf { it.id }

    val automatic: Boolean
        get() = kind != GroupKind.FOLDER

    val start: Long
        get() = photos.first().taken

    val end: Long
        get() = photos.last().taken
}

/** The albums, plus the homes they were measured from. */
data class Grouping(
    val groups: List<SmartGroup>,
    /** Owner-set home towns, then places with photos on 100+ days. Empty when no home is known. */
    val homes: List<Pair<Double, Double>>,
    /** Countries of the homes (or, with no home, the country with most photo days). */
    val homeCountries: Set<String>,
) {
    val homeKnown: Boolean
        get() = homes.isNotEmpty()
}

/**
 * Albums follow how people remember photos: trips, and everyday life by month.
 *
 * Home is a town the owner added, or a place with photos on [HOME_DAYS] or more days. A long stay
 * somewhere else is still a trip. A trip is a run of days away from home. At home in the country,
 * each city visited is its own trip ("Udaipur", then "Jodhpur"). Abroad, each country is one trip
 * with its cities inside, or each city its own trip when the owner prefers. Untagged photos join
 * the trip they were taken during. Without any location, busy runs of consecutive days still form
 * their own album, and sparse months gather into one album per year.
 */
object SmartGrouping {
    private const val DAY = 86_400_000L
    private const val BASE_KM = 40.0
    /** Airports and neighbouring towns of a home city are still home. */
    private const val HOME_KM = 60.0
    /** Distinct days with photos that make a place home without the owner saying so. */
    const val HOME_DAYS = 100
    /** A long jump after a day without photos is a new journey, not the same trip. */
    private const val NEW_JOURNEY_KM = 800.0
    /** Next-door stops (a city and its suburb, a hill station and its viewpoint) are one visit. */
    private const val CITY_KM = 25.0
    /**
     * At the ends of a city trip, photos farther than this were taken before a flight or after it.
     * Nearer stops are the road there, and part of the trip.
     */
    private const val WAY_KM = 300.0
    private const val TRIP_GAP_DAYS = 3
    private const val MIN_TRIP_PHOTOS = 25
    /** A stop with fewer photos than this is passed through, not visited. */
    const val MIN_SEGMENT_PHOTOS = 20
    private const val RUN_DAYS = 3
    private const val RUN_PHOTOS = 40
    private const val SPARSE_MONTH = 8

    fun suggest(
        photos: List<Photo>,
        zone: ZoneId = ZoneId.systemDefault(),
        countryOf: (Double, Double) -> String? = { _, _ -> null },
        /** Places the owner said they live. */
        homes: List<Pair<Double, Double>> = emptyList(),
        /** City-level place name (GeoNames); null falls back to distance clustering. */
        cityOf: (Double, Double) -> String? = { _, _ -> null },
        /** Trips abroad split per city instead of per country. */
        abroadByCity: Boolean = false,
    ): List<SmartGroup> = plan(photos, zone, countryOf, homes, cityOf, abroadByCity).groups

    fun plan(
        photos: List<Photo>,
        zone: ZoneId = ZoneId.systemDefault(),
        countryOf: (Double, Double) -> String? = { _, _ -> null },
        homes: List<Pair<Double, Double>> = emptyList(),
        cityOf: (Double, Double) -> String? = { _, _ -> null },
        abroadByCity: Boolean = false,
    ): Grouping {
        if (photos.isEmpty()) return Grouping(emptyList(), homes, emptySet())
        val sorted = photos.sortedWith(compareBy<Photo> { it.taken }.thenBy { it.id })
        val result = mutableListOf<SmartGroup>()
        sorted
            .filterNot(AlbumSources::camera)
            .groupBy { it.albumId.ifBlank { it.album } }
            .forEach { (folder, items) ->
                val dated = items.filter { it.taken > 0 }.ifEmpty { items }
                result.add(
                    SmartGroup(
                        "folder:$folder",
                        GroupKind.FOLDER,
                        items,
                        if (dated.first().taken > 0)
                            dateRange(dated.first().taken, dated.last().taken, zone)
                        else "",
                        items.first().album.ifBlank { "Selected photos" },
                    )
                )
            }
        val camera = sorted.filter(AlbumSources::camera)
        val unknown = camera.filter { it.taken <= 0 }
        if (unknown.isNotEmpty())
            result.add(SmartGroup("unknown", GroupKind.UNKNOWN, unknown, "", "Unknown date"))
        val timeline = Timeline(zone, countryOf, cityOf, abroadByCity)
        result.addAll(timeline.groups(camera.filter { it.taken > 0 }, homes))
        return Grouping(
            result.sortedWith(compareByDescending<SmartGroup> { it.end }.thenBy { it.key }),
            timeline.homes.ifEmpty { homes },
            timeline.homeCountries,
        )
    }

    private class Day(val date: LocalDate, val photos: MutableList<Photo> = mutableListOf()) {
        var center: Pair<Double, Double>? = null
        var base = false
        var country: String? = null
        var city: String? = null
        val away
            get() = center != null && !base
    }

    /** Consecutive days of a trip at one place: a city, or a whole country abroad. */
    private class Segment(val days: MutableList<Day>, var key: String, var name: String?) {
        /** A whole country abroad, not one city. */
        var country = false
        /** The country's code, when [country]. */
        var code: String? = null
        /** The trip's own photos once [settle] has run; until then, every photo of its days. */
        var own: List<Photo>? = null
        var way: List<Photo> = emptyList()

        val photos: Int
            get() = days.sumOf { it.photos.size }

        val photoDays: Int
            get() = days.count { it.photos.isNotEmpty() }

        /** Photo-weighted mean of the located days. */
        val center: Pair<Double, Double>?
            get() {
                val located = days.filter { it.center != null }
                if (located.isEmpty()) return null
                val weight = located.sumOf { it.photos.size }.toDouble()
                return located.sumOf { it.center!!.first * it.photos.size } / weight to
                    located.sumOf { it.center!!.second * it.photos.size } / weight
            }

        /** Enough photos to remember the place by; fewer is passing through. */
        val stands: Boolean
            get() = photos >= MIN_SEGMENT_PHOTOS
    }

    /** A finished trip and the days it covers, for finding journeys. */
    private class Placed(val group: SmartGroup, val first: LocalDate, val last: LocalDate, val place: String, val country: Boolean)

    private class Timeline(
        val zone: ZoneId,
        val countryOf: (Double, Double) -> String?,
        val cityOf: (Double, Double) -> String?,
        val abroadByCity: Boolean,
    ) {
        var homes: List<Pair<Double, Double>> = emptyList()
        var homeCountries: Set<String> = emptySet()

        fun groups(photos: List<Photo>, owned: List<Pair<Double, Double>>): List<SmartGroup> {
            if (photos.isEmpty()) return emptyList()
            val days = linkedMapOf<LocalDate, Day>()
            photos.forEach { photo ->
                val date = Instant.ofEpochMilli(photo.taken).atZone(zone).toLocalDate()
                days.getOrPut(date) { Day(date) }.photos.add(photo)
            }
            val ordered = days.values.toList()
            ordered.forEach { day ->
                val located = day.photos.filter(::located)
                if (located.isNotEmpty()) {
                    // Median, so one bad GPS fix cannot move the day.
                    day.center =
                        located.map { it.latitude!! }.sorted()[located.size / 2] to
                            located.map { it.longitude!! }.sorted()[located.size / 2]
                }
            }
            homes = markHomes(ordered, owned)
            ordered.filter { it.away }.forEach { day ->
                day.country = day.center!!.let { countryOf(it.first, it.second) }
            }
            homeCountries =
                homes.mapNotNull { countryOf(it.first, it.second) }.toSet().ifEmpty {
                    // No home yet: the country with most photo days is still where trips start from.
                    ordered.mapNotNull { it.country }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key?.let(::setOf).orEmpty()
                }

            // Trips: away days, with at most a few quiet days between them and no home day.
            val chains = mutableListOf<MutableList<Day>>()
            var current = mutableListOf<Day>()
            var lastAway: Day? = null
            val pendingQuiet = mutableListOf<Day>()
            fun closeTrip() {
                if (current.isNotEmpty()) chains.add(current)
                current = mutableListOf()
                lastAway = null
                pendingQuiet.clear()
            }
            ordered.forEach { day ->
                when {
                    day.away -> {
                        val previous = lastAway
                        if (
                            previous != null &&
                                (gapDays(previous.date, day.date) > TRIP_GAP_DAYS ||
                                    (gapDays(previous.date, day.date) >= 1 &&
                                        distanceKm(previous.center!!, day.center!!) > NEW_JOURNEY_KM))
                        )
                            closeTrip()
                        current.addAll(pendingQuiet)
                        pendingQuiet.clear()
                        current.add(day)
                        lastAway = day
                    }
                    day.center != null -> closeTrip()
                    lastAway != null -> pendingQuiet.add(day)
                }
            }
            closeTrip()

            val inTrip = mutableSetOf<LocalDate>()
            val result = mutableListOf<SmartGroup>()
            val placed = mutableListOf<Placed>()
            chains
                .filter { trip ->
                    val count = trip.sumOf { it.photos.size }
                    count >= MIN_TRIP_PHOTOS || (trip.count { it.photos.isNotEmpty() } >= 2 && count >= MIN_SEGMENT_PHOTOS)
                }
                .flatMap { chain -> split(chain).also(::settle) }
                .forEach { segment ->
                    val tripPhotos = segment.own ?: segment.days.flatMap { it.photos }
                    inTrip.addAll(segment.days.map { it.date })
                    val label = dateRange(tripPhotos.first().taken, tripPhotos.last().taken, zone)
                    val trip =
                        SmartGroup(
                            "trip:${segment.days.first().date}:${segment.key}",
                            GroupKind.TRIP,
                            tripPhotos,
                            label,
                            label,
                            segment.name,
                            onTheWay = segment.way,
                        )
                    result.add(trip)
                    placed.add(Placed(trip, segment.days.first().date, segment.days.last().date, segment.key, segment.country))
                }
            result.addAll(journeys(placed, ordered.filter { it.base }.map { it.date }.toSortedSet()))

            // Busy runs of consecutive days with no location at all.
            val everyday = ordered.filter { it.date !in inTrip }
            val inRun = mutableSetOf<LocalDate>()
            var run = mutableListOf<Day>()
            fun closeRun() {
                if (run.size >= RUN_DAYS && run.sumOf { it.photos.size } >= RUN_PHOTOS) {
                    val runPhotos = run.flatMap { it.photos }
                    inRun.addAll(run.map { it.date })
                    val label = dateRange(runPhotos.first().taken, runPhotos.last().taken, zone)
                    result.add(SmartGroup("run:${run.first().date}", GroupKind.RUN, runPhotos, label, label))
                }
                run = mutableListOf()
            }
            everyday.forEach { day ->
                if (day.center != null) closeRun()
                else {
                    if (run.isNotEmpty() && gapDays(run.last().date, day.date) > 1) closeRun()
                    run.add(day)
                }
            }
            closeRun()

            // Everything else is everyday life, by month. Sparse months gather per year.
            val months =
                everyday
                    .filter { it.date !in inRun }
                    .flatMap { it.photos }
                    .groupBy { YearMonth.from(Instant.ofEpochMilli(it.taken).atZone(zone)) }
            val sparse = mutableMapOf<Int, MutableList<Photo>>()
            months.forEach { (month, items) ->
                if (items.size < SPARSE_MONTH) sparse.getOrPut(month.year) { mutableListOf() }.addAll(items)
                else
                    result.add(
                        SmartGroup(
                            "month:$month",
                            GroupKind.MONTH,
                            items,
                            monthLabel(month),
                            month.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH),
                        )
                    )
            }
            sparse.forEach { (year, items) ->
                result.add(
                    SmartGroup(
                        "more:$year",
                        GroupKind.MORE,
                        items.sortedWith(compareBy<Photo> { it.taken }.thenBy { it.id }),
                        "$year",
                        "More from $year",
                    )
                )
            }
            return result
        }

        /**
         * Trips that follow each other with no day at home between them, and at most a few quiet
         * days, are one journey (Italy, France, Spain; or eleven towns across the Northeast).
         */
        private fun journeys(trips: List<Placed>, homeDays: java.util.SortedSet<LocalDate>): List<SmartGroup> {
            val runs = mutableListOf<MutableList<Placed>>()
            trips.sortedBy { it.first }.forEach { trip ->
                val last = runs.lastOrNull()?.last()
                val joined =
                    last != null &&
                        gapDays(last.last, trip.first) <= TRIP_GAP_DAYS &&
                        homeDays.subSet(last.last.plusDays(1), trip.first).isEmpty()
                if (joined) runs.last().add(trip) else runs.add(mutableListOf(trip))
            }
            return runs.filter { it.size >= 2 }.map { run ->
                val photos = run.flatMap { it.group.photos }
                val distinct = run.map { it.place }.distinct().size
                val stops =
                    when {
                        run.all { it.country } -> "$distinct countr${if (distinct == 1) "y" else "ies"}"
                        run.none { it.country } -> "$distinct cit${if (distinct == 1) "y" else "ies"}"
                        else -> "$distinct places"
                    }
                val label = monthRange(photos.first().taken, photos.last().taken, zone)
                SmartGroup("journey:${run.first().first}", GroupKind.JOURNEY, photos, label, label, null, run.map { it.group.key }, stops)
            }
        }

        /** One trip per country; at home (and abroad, when asked) one trip per city. */
        private fun split(trip: List<Day>): List<Segment> =
            byCountry(trip).flatMap { segment ->
                val country = segment.key
                val domestic = country.isEmpty() || country.uppercase(Locale.ROOT) in homeCountries
                if (domestic || abroadByCity) byCity(segment.days)
                else listOf(segment.also { it.key = country.lowercase(Locale.ROOT); it.name = countryName(country); it.country = true; it.code = country })
            }

        /**
         * Places each photo by where it was taken, not only by its day. A travel day belongs to one
         * trip, but its photos can be from two places: the airport at home in the morning, the new
         * country in the evening. Photos at the start or end of a trip that were taken somewhere
         * else go to the trip before or after when they are from there, and otherwise are
         * [Segment.way]: kept with the trip, but apart from it. The middle of a trip is never touched.
         */
        private fun settle(segments: List<Segment>) {
            val here = segments.map { s ->
                val at = s.days.flatMap { it.photos }.filter(::located)
                val middle = if (at.isEmpty()) null else at.map { it.latitude!! }.sorted()[at.size / 2] to at.map { it.longitude!! }.sorted()[at.size / 2]
                val test = { p: Photo ->
                    val c = p.latitude!! to p.longitude!!
                    if (homes.any { distanceKm(it, c) <= HOME_KM }) false
                    else if (s.country) countryAt(c).let { it == null || it.equals(s.code, true) }
                    else middle == null || distanceKm(middle, c) <= WAY_KM
                }
                test
            }
            val own = segments.map { it.days.flatMap { d -> d.photos }.toMutableList() }
            val way = segments.map { mutableListOf<Photo>() }
            segments.indices.forEach { i ->
                val belongs = here[i]
                if (own[i].none { located(it) && belongs(it) }) return@forEach
                // Up to the last photo taken elsewhere, before the first one taken here. Photos
                // without a place go with the located photo before them.
                val first = own[i].indexOfFirst { located(it) && belongs(it) }
                val lead = own[i].subList(0, first).indexOfLast(::located) + 1
                val before = own[i].take(lead)
                val last = own[i].indexOfLast { located(it) && belongs(it) }
                val tail = own[i].subList(last + 1, own[i].size).indexOfFirst(::located).let { if (it < 0) own[i].size else last + 1 + it }
                val after = own[i].drop(tail)
                val kept = own[i].subList(lead, tail).toMutableList()
                own[i].clear()
                own[i].addAll(kept)
                fun hand(photos: List<Photo>, to: Int) {
                    val (theirs, rest) = photos.partition { to in segments.indices && located(it) && here[to](it) }
                    if (theirs.isNotEmpty()) own[to].addAll(theirs)
                    way[i].addAll(rest)
                }
                hand(before, i - 1)
                hand(after, i + 1)
            }
            val order = compareBy<Photo> { it.taken }.thenBy { it.id }
            segments.forEachIndexed { i, s ->
                s.own = own[i].sortedWith(order)
                s.way = way[i].sortedWith(order)
            }
        }

        private val countries = HashMap<Long, String?>()

        /** [countryOf], looked up once per kilometre or so. */
        private fun countryAt(c: Pair<Double, Double>): String? {
            val key = (c.first * 100).roundToLong() * 100_000 + (c.second * 100).roundToLong()
            return countries.getOrPut(key) { countryOf(c.first, c.second) ?: "" }?.takeIf { it.isNotEmpty() }
        }

        /** A new country starts a new trip (Egypt, then Jordan). Short layovers stay with a neighbour. */
        private fun byCountry(trip: List<Day>): List<Segment> {
            val segments = mutableListOf<Segment>()
            var country: String? = null
            trip.forEach { day ->
                val changed = day.country != null && country != null && day.country != country
                if (segments.isEmpty() || changed) segments.add(Segment(mutableListOf(), day.country ?: "", null))
                segments.last().days.add(day)
                if (day.country != null) country = day.country
            }
            mergeSmall(segments) { it.photos >= MIN_SEGMENT_PHOTOS }
            segments.forEach { s ->
                s.key =
                    s.days.filter { it.country != null }.groupBy { it.country!! }.maxByOrNull { (_, d) -> d.sumOf { it.photos.size } }?.key ?: ""
            }
            return segments
        }

        /** Each city visited is its own trip; next-door stops and pass-throughs join a neighbour. */
        private fun byCity(days: List<Day>): List<Segment> {
            // Cities are named offline; without a name, nearby days share an unnamed place.
            val anchors = mutableListOf<Pair<String, Pair<Double, Double>>>()
            days.filter { it.center != null }.forEach { day ->
                val c = day.center!!
                val name = cityOf(c.first, c.second)?.trim()?.takeIf { it.isNotEmpty() }
                day.city =
                    name?.let { "city:$it" }
                        ?: anchors.filter { distanceKm(it.second, c) <= CITY_KM }.minByOrNull { distanceKm(it.second, c) }?.first
                        ?: "geo:%.2f,%.2f".format(Locale.ROOT, c.first, c.second)
                if (anchors.none { it.first == day.city }) anchors.add(day.city!! to c)
            }
            val segments = mutableListOf<Segment>()
            days.forEach { day ->
                val city = day.city
                if (segments.isEmpty() || (city != null && city != segments.last().key))
                    segments.add(Segment(mutableListOf(), city ?: "", city?.removePrefix("city:")?.takeIf { city.startsWith("city:") }))
                segments.last().days.add(day)
            }
            fun near(a: Segment, b: Segment): Boolean {
                if (a.key == b.key) return true
                val x = a.center ?: return true
                val y = b.center ?: return true
                return distanceKm(x, y) <= CITY_KM
            }
            coalesce(segments, ::near)
            mergeSmall(segments) { it.stands }
            coalesce(segments, ::near)
            // A one-day hop out and back (Dharamsala, Hamirpur, Dharamsala) is one visit.
            var i = 1
            while (i < segments.size - 1) {
                if (segments[i].photoDays == 1 && segments[i - 1].key == segments[i + 1].key) {
                    val back = segments.removeAt(i + 1)
                    val hop = segments.removeAt(i)
                    segments[i - 1].days.addAll(hop.days + back.days)
                } else i++
            }
            segments.forEach { it.key = slug(it.key) }
            return segments
        }

        /** Joins neighbours that are the same place; the bigger one names the result. */
        private fun coalesce(segments: MutableList<Segment>, same: (Segment, Segment) -> Boolean) {
            var i = 0
            while (i < segments.size - 1) {
                if (same(segments[i], segments[i + 1])) join(segments, i, i + 1) else i++
            }
        }

        /** The smallest segment that cannot stand on its own joins its bigger neighbour, until all stand. */
        private fun mergeSmall(segments: MutableList<Segment>, stands: (Segment) -> Boolean) {
            while (segments.size > 1) {
                val weak = segments.indices.filterNot { stands(segments[it]) }.minByOrNull { segments[it].photos } ?: return
                val neighbour =
                    listOfNotNull((weak - 1).takeIf { it >= 0 }, (weak + 1).takeIf { it < segments.size })
                        .maxBy { segments[it].photos }
                join(segments, minOf(weak, neighbour), maxOf(weak, neighbour))
            }
        }

        private fun join(segments: MutableList<Segment>, first: Int, second: Int) {
            val a = segments[first]
            val b = segments.removeAt(second)
            if (b.photos > a.photos) {
                a.key = b.key
                a.name = b.name
            }
            a.days.addAll(b.days)
        }
    }

    /** Owner-set homes, plus places with photos on [HOME_DAYS] or more distinct days. */
    private fun markHomes(days: List<Day>, owned: List<Pair<Double, Double>>): List<Pair<Double, Double>> {
        val centers = mutableListOf<Pair<Double, Double>>()
        val members = mutableListOf<MutableList<Day>>()
        days.filter { it.center != null }.forEach { day ->
            val nearest =
                centers.indices
                    .map { it to distanceKm(centers[it], day.center!!) }
                    .filter { it.second <= BASE_KM }
                    .minByOrNull { it.second }
                    ?.first
            if (nearest == null) {
                centers.add(day.center!!)
                members.add(mutableListOf(day))
            } else members[nearest].add(day)
        }
        val found = members.indices.filter { members[it].size >= HOME_DAYS }.sortedByDescending { members[it].size }.map { centers[it] }
        val homes = owned + found
        days.filter { it.center != null }.forEach { day ->
            if (homes.any { distanceKm(it, day.center!!) <= HOME_KM }) day.base = true
        }
        return homes
    }

    private fun countryName(code: String): String? =
        Locale("", code.uppercase(Locale.ROOT)).getDisplayCountry(Locale.ENGLISH).takeIf { it.isNotBlank() && !it.equals(code, true) }

    /** "city:Udaipur" -> "udaipur", "geo:12.97,77.59" -> "geo-12.97-77.59". */
    private fun slug(key: String): String =
        key.removePrefix("city:").lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}.]+"), "-").replace(".", "_").trim('-').ifEmpty { "place" }

    private fun gapDays(a: LocalDate, b: LocalDate) = b.toEpochDay() - a.toEpochDay() - 1

    private fun located(photo: Photo): Boolean =
        photo.latitude?.let { it.isFinite() && it in -90.0..90.0 } == true &&
            photo.longitude?.let { it.isFinite() && it in -180.0..180.0 } == true

    private val shortMonth = DateTimeFormatter.ofPattern("MMM", Locale.ENGLISH)

    private fun year(value: Int) = "’" + "%02d".format(Locale.ROOT, value % 100)

    fun monthLabel(month: YearMonth): String =
        month.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + month.year

    /** "Jun–Jul ’25", "Mar ’25", "Dec ’24–Jan ’25": a journey's months. */
    fun monthRange(from: Long, to: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val a = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
        val b = Instant.ofEpochMilli(to).atZone(zone).toLocalDate()
        return when {
            a.year != b.year -> "${a.format(shortMonth)} ${year(a.year)}–${b.format(shortMonth)} ${year(b.year)}"
            a.month != b.month -> "${a.format(shortMonth)}–${b.format(shortMonth)} ${year(b.year)}"
            else -> "${a.format(shortMonth)} ${year(a.year)}"
        }
    }

    /** "17–26 Mar ’25", "28 Mar–4 Apr ’25", "30 Dec ’24–2 Jan ’25", "Mar ’25" for one day. */
    fun dateRange(from: Long, to: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val a = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
        val b = Instant.ofEpochMilli(to).atZone(zone).toLocalDate()
        return when {
            a == b -> "${a.dayOfMonth} ${a.format(shortMonth)} ${year(a.year)}"
            a.year != b.year ->
                "${a.dayOfMonth} ${a.format(shortMonth)} ${year(a.year)}–${b.dayOfMonth} ${b.format(shortMonth)} ${year(b.year)}"
            a.month != b.month ->
                "${a.dayOfMonth} ${a.format(shortMonth)}–${b.dayOfMonth} ${b.format(shortMonth)} ${year(b.year)}"
            else -> "${a.dayOfMonth}–${b.dayOfMonth} ${a.format(shortMonth)} ${year(a.year)}"
        }
    }

    private fun distanceKm(a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
        val x = Math.toRadians(a.first)
        val y = Math.toRadians(b.first)
        val dLat = y - x
        val dLon = Math.toRadians(b.second - a.second)
        val h = sin(dLat / 2).pow(2) + cos(x) * cos(y) * sin(dLon / 2).pow(2)
        return 6371 * 2 * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }
}
