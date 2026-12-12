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

    /** Everything the tab shows that takes a while to work out. The RAW files and protected photos are those of Free up space. */
    data class Saved(
        val albums: List<CleanupGroup>,
        val deep: List<CleanupGroup>,
        val story: List<CleanupGroup> = emptyList(),
        val rawCopies: List<Photo> = emptyList(),
        val oldRaws: List<Photo> = emptyList(),
        val protectedPhotos: List<Photo> = emptyList(),
        /** Never to be cleared as of that count: favourites, photos in a Best, protected ones. */
        val untouchable: Set<Long> = emptySet(),
    )

    fun write(context: Context, saved: Saved) {
        fun ids(photos: List<Photo>) = JSONArray().apply { photos.forEach { put(it.id) } }
        val json =
            JSONObject().put("albums", encode(saved.albums)).put("deep", encode(saved.deep)).put("story", encode(saved.story))
                .put("rawCopies", ids(saved.rawCopies)).put("oldRaws", ids(saved.oldRaws)).put("protected", ids(saved.protectedPhotos))
                .put("untouchable", JSONArray(saved.untouchable.toList()))
        val file = File(context.filesDir, FILE)
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.toString())
        tmp.renameTo(file)
    }

    /** Saved results, with photos that are no longer on the phone left out. */
    fun read(context: Context, photos: List<Photo>): Saved? = load(context) { photos }

    /** The same, asking [find] for only the photos that are in the results: no need to read the whole library first. */
    fun load(context: Context, find: (List<Long>) -> List<Photo>): Saved? =
        runCatching {
                val file = File(context.filesDir, FILE)
                if (!file.isFile) return null
                val json = JSONObject(file.readText())
                val lists = listOf("rawCopies", "oldRaws", "protected").associateWith { k -> json.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getLong(it) } }.orEmpty() }
                val groups = listOf("albums", "deep", "story").associateWith { json.optJSONArray(it) ?: JSONArray() }
                val wanted = LinkedHashSet<Long>()
                lists.values.forEach { wanted += it }
                groups.values.forEach { a ->
                    for (i in 0 until a.length()) {
                        val o = a.getJSONObject(i)
                        if (!o.isNull("keep")) wanted += o.getLong("keep")
                        o.getJSONArray("c").let { c -> for (j in 0 until c.length()) wanted += c.getLong(j) }
                        o.optJSONObject("r")?.let { r -> r.keys().forEach { wanted += r.getLong(it) } }
                    }
                }
                val byId = find(wanted.toList()).associateBy { it.id }
                fun photos(k: String) = lists.getValue(k).mapNotNull { byId[it] }
                Saved(
                    decode(groups.getValue("albums"), byId), decode(groups.getValue("deep"), byId), decode(groups.getValue("story"), byId),
                    photos("rawCopies"), photos("oldRaws"), photos("protected"),
                    json.optJSONArray("untouchable")?.let { a -> (0 until a.length()).mapTo(HashSet()) { a.getLong(it) } }.orEmpty(),
                )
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
                        .put("r", JSONObject().apply { g.repeats.forEach { (id, best) -> put(id.toString(), best.id) } })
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
            val repeats = o.optJSONObject("r")?.let { r -> r.keys().asSequence().mapNotNull { k -> byId[r.getLong(k)]?.let { k.toLong() to it } }.toMap() }.orEmpty()
            groups += CleanupGroup(o.getString("k"), keeper, candidates, why, repeats)
        }
        return groups
    }
}
