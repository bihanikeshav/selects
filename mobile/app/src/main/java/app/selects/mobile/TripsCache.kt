package app.selects.mobile

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * The last trip list, saved as photo ids, so the app opens straight onto it instead of regrouping
 * every photo first. The fresh grouping replaces it in the background.
 */
/** What a trip card shows from its sort, saved so cards are complete from the first frame. */
data class TripGlance(val best: Int, val review: Int, val picks: List<Long>)

object TripsCache {
    private const val FILE = "trips-cache.json"
    private const val GLANCES = "trip-glances.json"

    fun writeGlances(context: Context, glances: Map<String, TripGlance>) {
        val json = JSONObject()
        glances.forEach { (key, g) ->
            json.put(key, JSONObject().put("b", g.best).put("r", g.review).put("p", JSONArray().apply { g.picks.forEach { put(it) } }))
        }
        val file = File(context.filesDir, GLANCES)
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.toString())
        tmp.renameTo(file)
    }

    fun readGlances(context: Context): Map<String, TripGlance> =
        runCatching {
                val file = File(context.filesDir, GLANCES)
                if (!file.isFile) return emptyMap()
                val json = JSONObject(file.readText())
                json.keys().asSequence().toList().associateWith { key ->
                    val o = json.getJSONObject(key)
                    val picks = o.getJSONArray("p")
                    TripGlance(o.getInt("b"), o.getInt("r"), (0 until picks.length()).map { picks.getLong(it) })
                }
            }
            .getOrDefault(emptyMap())

    fun write(context: Context, groups: List<SmartGroup>) {
        val array = JSONArray()
        groups.forEach { g ->
            array.put(
                JSONObject()
                    .put("key", g.key)
                    .put("kind", g.kind.name)
                    .put("date", g.dateLabel)
                    .put("title", g.title)
                    .put("place", g.place ?: JSONObject.NULL)
                    // A journey's photos are its trips' photos: saved once, under the trips.
                    .put("ids", JSONArray().apply { if (g.kind != GroupKind.JOURNEY) g.photos.forEach { put(it.id) } })
                    .apply {
                        if (g.chapters.isNotEmpty()) put("chapters", JSONArray().apply { g.chapters.forEach { put(it) } })
                        g.stops?.let { put("stops", it) }
                        if (g.onTheWay.isNotEmpty()) put("way", JSONArray().apply { g.onTheWay.forEach { put(it.id) } })
                    }
            )
        }
        val file = File(context.filesDir, FILE)
        val tmp = File(file.path + ".tmp")
        tmp.writeText(array.toString())
        tmp.renameTo(file)
    }

    /** Saved groups, without photos that are gone; null when nothing usable is saved. [whole]: no journeys of which a trip is missing. */
    fun read(context: Context, photos: List<Photo>, whole: Boolean = false): List<SmartGroup>? =
        runCatching {
                val file = File(context.filesDir, FILE)
                if (!file.isFile) return null
                decode(JSONArray(file.readText()), photos.associateBy { it.id }, whole)
            }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }

    /**
     * Photo ids of the trips that open the screen (trips come first), up to [limit] photos, so
     * the first screen needs only a small read.
     */
    fun firstIds(context: Context, limit: Int = 4000): Set<Long>? =
        runCatching {
                val file = File(context.filesDir, FILE)
                if (!file.isFile) return null
                val array = JSONArray(file.readText())
                val ids = LinkedHashSet<Long>()
                val glances = readGlances(context)
                for (i in 0 until array.length()) {
                    val o = array.getJSONObject(i)
                    if (o.getString("kind") != GroupKind.TRIP.name) continue
                    val list = o.getJSONArray("ids")
                    if (ids.isNotEmpty() && ids.size + list.length() > limit) break
                    for (j in 0 until list.length()) ids += list.getLong(j)
                    // The trip's picture may be one from the way there.
                    glances[o.getString("key")]?.let { ids += it.picks }
                }
                ids
            }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }

    internal fun decode(array: JSONArray, byId: Map<Long, Photo>, whole: Boolean = false): List<SmartGroup> {
        val groups = ArrayList<SmartGroup>(array.length())
        val journeys = mutableListOf<Pair<Int, JSONObject>>()
        for (i in 0 until array.length()) {
            val o = array.getJSONObject(i)
            val kind = runCatching { GroupKind.valueOf(o.getString("kind")) }.getOrDefault(GroupKind.UNKNOWN)
            if (kind == GroupKind.JOURNEY) {
                journeys += groups.size to o
                continue
            }
            val ids = o.getJSONArray("ids")
            val photos = (0 until ids.length()).mapNotNull { byId[ids.getLong(it)] }
            if (photos.isEmpty()) continue
            val way = o.optJSONArray("way")?.let { w -> (0 until w.length()).mapNotNull { byId[w.getLong(it)] } }.orEmpty()
            groups +=
                SmartGroup(
                    o.getString("key"),
                    kind,
                    photos,
                    o.getString("date"),
                    o.getString("title"),
                    if (o.isNull("place")) null else o.getString("place"),
                    onTheWay = way,
                )
        }
        // Journeys last, from their trips, back in their saved place in the list.
        val byKey = groups.associateBy { it.key }
        journeys.asReversed().forEach { (at, o) ->
            val list = o.optJSONArray("chapters") ?: return@forEach
            val chapters = (0 until list.length()).map { list.getString(it) }
            val trips = chapters.mapNotNull(byKey::get)
            if (trips.size < if (whole) chapters.size else 2) return@forEach
            val journey =
                SmartGroup(
                    o.getString("key"),
                    GroupKind.JOURNEY,
                    trips.flatMap { it.photos },
                    o.getString("date"),
                    o.getString("title"),
                    if (o.isNull("place")) null else o.getString("place"),
                    trips.map { it.key },
                    o.optString("stops").takeIf { it.isNotEmpty() },
                )
            groups.add(at, journey)
        }
        return groups
    }
}
