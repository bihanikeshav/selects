package app.selects.mobile.trips

import android.content.Context
import kotlin.math.PI
import kotlin.math.cosh
import kotlin.math.floor
import app.selects.mobile.util.count
import app.selects.mobile.db.Photo
import app.selects.mobile.library.Album

/** A country, or one of its states. [country] is its two-letter code, or its name where it has none. */
data class PlaceId(val country: String, val state: String? = null) {
    override fun toString() = if (state == null) country else "$country/$state"

    companion object {
        fun of(shape: WorldMap.Shape) = PlaceId(shape.code.takeIf { it.length == 2 && it.all(Char::isLetter) } ?: shape.name)

        /** [shape] is a state: its code is its country's. */
        fun ofState(shape: WorldMap.Shape) = PlaceId(of(shape).country, shape.name)

        fun parse(text: String) = PlaceId(text.substringBefore('/'), text.substringAfter('/', "").ifEmpty { null })
    }
}

/** Where the owner has been: what their photos show, and what they added by hand. All on this phone. */
object Visited {
    /** Fewer photos than this in a place is a stray GPS fix, or a glimpse from a window. */
    private const val ENOUGH = 3

    private const val OFF_KM = 30.0
    private const val EARTH_KM = 40_075.0

    private fun prefs(context: Context) = context.getSharedPreferences("visited", Context.MODE_PRIVATE)

    fun marked(context: Context): Set<PlaceId> = prefs(context).getStringSet("places", emptySet()).orEmpty().mapTo(HashSet(), PlaceId::parse)

    fun save(context: Context, places: Set<PlaceId>) = prefs(context).edit().putStringSet("places", places.mapTo(HashSet()) { it.toString() }).apply()

    /** Marks [place], or takes the mark off; a country's states go with it. */
    fun flip(marked: Set<PlaceId>, place: PlaceId): Set<PlaceId> =
        when {
            place !in withCountries(marked) -> marked + place
            place.state == null -> marked.filterTo(HashSet()) { it.country != place.country }
            else -> marked - place
        }

    /** Having been to a state is having been to its country. */
    fun withCountries(places: Set<PlaceId>): Set<PlaceId> = places + places.map { PlaceId(it.country) }

    /** Countries and states with enough photos from everyday life and trips; folders can hold other people's. */
    fun fromPhotos(map: WorldMap, albums: List<Album>): Set<PlaceId> {
        // Photos gather in about 5 km squares, so thousands of them need few lookups.
        val squares = HashMap<Pair<Int, Int>, Int>()
        val at = HashMap<Pair<Int, Int>, Photo>()
        albums
            .filter { it.group.kind != GroupKind.JOURNEY && it.group.kind != GroupKind.FOLDER }
            .flatMap { it.photos }
            .distinctBy { it.id }
            .forEach { p ->
                val lat = p.latitude ?: return@forEach
                val lon = p.longitude ?: return@forEach
                val square = floor(lat * 20).toInt() to floor(lon * 20).toInt()
                squares[square] = (squares[square] ?: 0) + 1
                at.putIfAbsent(square, p)
            }
        val counts = HashMap<PlaceId, Int>()
        val states = map.states.filter { it.name.isNotBlank() }.groupBy { PlaceId.of(it).country }
        squares.forEach { (square, n) ->
            val p = at.getValue(square)
            val x = WorldMap.x(p.longitude!!)
            val y = WorldMap.y(p.latitude!!)
            val country = find(map.countries, x, y)?.let(PlaceId::of) ?: return@forEach
            counts.merge(country, n, Int::plus)
            // Only that country's own states: where a border is disputed, the two layers overlap.
            states[country.country]?.let { find(it, x, y) }?.let { counts.merge(PlaceId.ofState(it), n, Int::plus) }
        }
        return counts.filterValues { it >= ENOUGH }.keys.toSet()
    }

    /**
     * The outline at a point, or the nearest one within [OFF_KM]: the outlines are simplified, and
     * leave out islands as big as Abu Dhabi's.
     */
    fun find(shapes: List<WorldMap.Shape>, x: Float, y: Float): WorldMap.Shape? {
        shapes.firstOrNull { it.contains(x, y) }?.let { return it }
        // On this map a kilometre grows towards the poles.
        val reach = (OFF_KM / (EARTH_KM / WorldMap.SIZE) * cosh(PI * (1 - 2 * y / WorldMap.SIZE))).toFloat()
        return shapes
            .filter { x > it.left - reach && x < it.right + reach && y > it.top - reach && y < it.bottom + reach }
            .map { it to it.distance(x, y) }
            .filter { it.second <= reach }
            .minByOrNull { it.second }
            ?.first
    }

    /** "3 countries · 14 states" */
    fun line(places: Set<PlaceId>): String {
        val all = withCountries(places)
        val states = all.count { it.state != null }
        return listOfNotNull(count(all.count { it.state == null }, "country", "countries"), if (states > 0) count(states, "state", "states") else null).joinToString(" · ")
    }
}
