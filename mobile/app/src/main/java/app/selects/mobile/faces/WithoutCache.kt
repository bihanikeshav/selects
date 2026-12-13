package app.selects.mobile.faces

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** The last few answers of [FaceStore.without], so that the page opens with its photos on it. */
internal object WithoutCache {
    private const val FILE = "without-cache.json"
    private const val KEPT = 6

    private fun key(chosen: Set<Long>) = chosen.sorted().joinToString(",")

    private fun entries(context: Context): List<JSONObject> =
        runCatching {
                val file = File(context.filesDir, FILE)
                if (!file.isFile) return emptyList()
                JSONArray(file.readText()).let { a -> (0 until a.length()).map(a::getJSONObject) }
            }
            .getOrDefault(emptyList())

    /** The answer for [chosen], with the state of the faces it was worked out from (see [FaceStore.state]). */
    fun read(context: Context, chosen: Set<Long>): Pair<String, Without>? =
        runCatching {
                entries(context).firstOrNull { it.getString("who") == key(chosen) }?.let { o ->
                    fun ids(name: String) = o.getJSONArray(name).let { a -> (0 until a.length()).map(a::getLong) }
                    o.getString("state") to Without(ids("sure"), ids("unsure"), ids("doubts"))
                }
            }
            .getOrNull()

    @Synchronized
    fun write(context: Context, chosen: Set<Long>, state: String, found: Without) {
        runCatching {
            val mine = JSONObject().put("who", key(chosen)).put("state", state).put("sure", JSONArray(found.sure)).put("unsure", JSONArray(found.unsure)).put("doubts", JSONArray(found.doubts))
            val all = listOf(mine) + entries(context).filter { it.getString("who") != key(chosen) }.take(KEPT - 1)
            val file = File(context.filesDir, FILE)
            val tmp = File(file.path + ".tmp")
            tmp.writeText(JSONArray(all).toString())
            if (!tmp.renameTo(file)) tmp.copyTo(file, overwrite = true)
        }
    }
}
