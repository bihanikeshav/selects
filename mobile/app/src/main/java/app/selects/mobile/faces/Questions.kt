package app.selects.mobile.faces

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * The faces to ask about, kept from one time to the next: finding them compares thousands of faces
 * and takes seconds. Saved ones are shown at once, without those settled since; a new look is taken
 * in the background when anything about the faces has changed.
 *
 * Answers never lead to new questions. Each one makes the app look at the rest anew, and something
 * is always just short of clear: the owner would never be done. After the first look only faces of
 * photos that are new can be asked about, and no face twice.
 */
object Questions {
    private const val MATCH = "questions.json"
    /** Only the last choice of people is kept. */
    private const val UNKNOWN = "questions-unknown.json"
    /** Bump when other faces would be asked about. */
    private const val VERSION = 2

    class Saved(val list: List<Nameless>, /** Nothing changed since. */ val current: Boolean, /** The newest face at the first look. */ internal val from: Long = 0, /** Every face asked about so far. */ internal val asked: Set<Long> = emptySet())

    /** [chosen]: the faces that leave it open whether these people are in a photo; empty: the likely matches. */
    fun saved(context: Context, chosen: Set<Long> = emptySet()): Saved? =
        runCatching {
                val file = file(context, chosen).takeIf { it.isFile } ?: return null
                val json = JSONObject(file.readText())
                if (json.getInt("v") != VERSION || json.getString("for") != name(chosen)) return null
                FaceStore(context).use { store -> Saved(
                        store.stillOpen(read(json.getJSONArray("list")), once = chosen.isEmpty()),
                        json.getString("stamp") == store.stamp(),
                        json.getLong("from"),
                        json.getJSONArray("asked").let { a -> (0 until a.length()).mapTo(HashSet(), a::getLong) },
                    ) }
            }
            .getOrNull()

    /** Looks at the faces anew, unless nothing has changed, and keeps the result. */
    fun fresh(context: Context, chosen: Set<Long> = emptySet()): List<Nameless> {
        val before = saved(context, chosen)
        if (before?.current == true) return before.list
        return FaceStore(context).use { store ->
            // Taken first: a change while looking makes the result old, not new.
            val stamp = store.stamp()
            val from = before?.from ?: store.lastFace()
            val list =
                when {
                    chosen.isNotEmpty() -> store.nameless(these = store.without(chosen).doubts.toSet())
                    before == null -> store.nameless().filter(::worthIt)
                    else -> {
                        fun new(id: Long) = id > from && id !in before.asked
                        before.list.filter(::worthIt) + store.nameless().filter { n -> worthIt(n) && n.faces.filter { new(it.id) }.distinctBy { it.photoId }.size >= app.selects.mobile.Asking.WORTH && n.faces.none { it.id in before.asked } }
                    }
                }
            val asked = before?.asked.orEmpty() + if (chosen.isEmpty()) list.flatMap { n -> n.faces.map { it.id } } else emptyList()
            runCatching {
                val file = file(context, chosen)
                val tmp = File(file.path + ".tmp")
                tmp.writeText(JSONObject().put("v", VERSION).put("for", name(chosen)).put("stamp", stamp).put("from", from).put("asked", JSONArray().apply { asked.forEach { put(it) } }).put("list", write(list)).toString())
                java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
            list
        }
    }

    /** One answer settles several photos, and there is somebody it may be. */
    private fun worthIt(n: Nameless) = (n.likely.firstOrNull()?.second ?: -1f) >= app.selects.mobile.Asking.ASK && n.faces.distinctBy { it.photoId }.size >= app.selects.mobile.Asking.WORTH

    private fun file(context: Context, chosen: Set<Long>) = File(context.filesDir, if (chosen.isEmpty()) MATCH else UNKNOWN)

    private fun name(chosen: Set<Long>) = chosen.sorted().joinToString(",")

    private fun write(list: List<Nameless>) =
        JSONArray().apply {
            list.forEach { n ->
                val likely = JSONArray().apply { n.likely.forEach { (p, s) -> put(p).put(s.toDouble()) } }
                put(JSONObject().put("f", JSONArray().apply { n.faces.forEach { put(it.id) } }).put("l", likely).apply { n.stack?.let { put("s", it) } })
            }
        }

    /** What was saved: faces by id, likely people, the stack. */
    class Row(val faces: List<Long>, val likely: List<Pair<Long, Float>>, val stack: Long?)

    private fun read(list: JSONArray): List<Row> =
        (0 until list.length()).map { i ->
            val o = list.getJSONObject(i)
            val faces = o.getJSONArray("f")
            val likely = o.getJSONArray("l")
            Row((0 until faces.length()).map(faces::getLong), (0 until likely.length() step 2).map { likely.getLong(it) to likely.getDouble(it + 1).toFloat() }, if (o.has("s")) o.getLong("s") else null)
        }
}
