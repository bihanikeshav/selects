package app.selects.mobile

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * The last Clean up results, saved as photo ids, so the tab shows them the moment the app opens
 * instead of waiting for a full recount.
 */
object CleanupCache {
    private const val FILE = "cleanup-cache.json"

    fun write(context: Context, albums: List<CleanupGroup>, deep: List<CleanupGroup>) {
        val json = JSONObject().put("albums", encode(albums)).put("deep", encode(deep))
        val file = File(context.filesDir, FILE)
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.toString())
        tmp.renameTo(file)
    }

    /** Saved results, with photos that are no longer on the phone left out. */
    fun read(context: Context, photos: List<Photo>): Pair<List<CleanupGroup>, List<CleanupGroup>>? =
        runCatching {
                val file = File(context.filesDir, FILE)
                if (!file.isFile) return null
                val json = JSONObject(file.readText())
                val byId = photos.associateBy { it.id }
                decode(json.getJSONArray("albums"), byId) to decode(json.getJSONArray("deep"), byId)
            }
            .getOrNull()

    /** Groups without the [gone] photos; groups with nothing left to clear are dropped. */
    fun drop(groups: List<CleanupGroup>, gone: Set<Long>): List<CleanupGroup> =
        groups.mapNotNull { g ->
            val keeper = g.keeper?.takeIf { it.id !in gone }
            val rest = g.candidates.filter { it.id !in gone }
            when {
                rest.isEmpty() -> null
                // The kept photo went: the best remaining one is kept instead.
                g.keeper != null && keeper == null -> if (rest.size > 1) g.copy(keeper = rest.first(), candidates = rest.drop(1)) else null
                else -> g.copy(keeper = keeper, candidates = rest)
            }
        }

    /** Groups limited to photos still [present]. */
    fun prune(groups: List<CleanupGroup>, present: Set<Long>): List<CleanupGroup> {
        val gone = groups.flatMap { listOfNotNull(it.keeper) + it.candidates }.map { it.id }.filterNot { it in present }.toSet()
        return if (gone.isEmpty()) groups else drop(groups, gone)
    }

    private fun encode(groups: List<CleanupGroup>) =
        JSONArray().apply {
            groups.forEach { g ->
                put(
                    JSONObject()
                        .put("k", g.kind)
                        .put("keep", g.keeper?.id ?: JSONObject.NULL)
                        .put("c", JSONArray().apply { g.candidates.forEach { put(it.id) } })
                        // Each photo's reason, so a pile from the cache still says why.
                        .put("w", JSONObject().apply { g.why.forEach { (id, why) -> put(id.toString(), why) } })
                )
            }
        }

    private fun decode(array: JSONArray, byId: Map<Long, Photo>): List<CleanupGroup> {
        val groups = ArrayList<CleanupGroup>()
        for (i in 0 until array.length()) {
            val o = array.getJSONObject(i)
            val keeper = if (o.isNull("keep")) null else byId[o.getLong("keep")]
            val ids = o.getJSONArray("c")
            val candidates = (0 until ids.length()).mapNotNull { byId[ids.getLong(it)] }
            if (candidates.isEmpty() || (!o.isNull("keep") && keeper == null)) continue
            val why = o.optJSONObject("w")?.let { w -> w.keys().asSequence().mapNotNull { k -> k.toLongOrNull()?.let { it to w.getString(k) } }.toMap() }.orEmpty()
            groups += CleanupGroup(o.getString("k"), keeper, candidates, why)
        }
        return groups
    }
}
