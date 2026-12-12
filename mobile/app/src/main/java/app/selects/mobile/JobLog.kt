package app.selects.mobile

import android.content.Context
import android.net.Uri
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONArray
import org.json.JSONObject

/**
 * What a long job has finished, on file, so a job cut short (the app force closed, a crash, the
 * phone off) goes on where it was. Android starts the job again by itself, from its first item:
 * this says which items to pass over, and clears away the copy that was being saved at that moment.
 *
 * [job] is the WorkManager id, which stays the same when the job is started again.
 */
class JobLog(private val context: Context, name: String, private val job: String) {
    private val file = File(context.filesDir, "job-$name.json")
    private val done = LinkedHashSet<Long>()
    private var item = NONE
    private var tries = 0
    private var copy = ""
    private val counts = HashMap<String, Int>()

    init {
        val o = runCatching { JSONObject(file.readText()) }.getOrNull()
        if (o != null) {
            val was = o.optLong("item", NONE)
            val left = o.optString("copy")
            // Saved but not noted as a copy: it may be half a file. The original is still there, so it is made again.
            val noted = left.isNotEmpty() && Replacements.all(context).any { it.copy == left }
            if (left.isNotEmpty() && !noted) runCatching { context.contentResolver.delete(Uri.parse(left), null, null) }
            if (o.optString("job") == job) {
                o.optJSONObject("counts")?.let { c -> c.keys().forEach { counts[it] = c.getInt(it) } }
                o.optJSONArray("done")?.let { a -> for (i in 0 until a.length()) done += a.getLong(i) }
                if (noted) done += was
                else {
                    item = was
                    tries = o.optInt("tries")
                }
            }
            write()
        }
    }

    fun finished(id: Long) = id in done

    /** Before work on [id]. False when it was started [TRIES] times and never ended: it may be what stops the app. */
    fun begin(id: Long): Boolean {
        tries = if (id == item) tries + 1 else 1
        item = id
        copy = ""
        write()
        return tries <= TRIES
    }

    /** The copy of the current item is being written to [uri]. */
    fun saving(uri: Uri) {
        copy = uri.toString()
        write()
    }

    /** How many items ended [how], also before the job was cut short. */
    fun count(how: String) = counts[how] ?: 0

    /** [id] is dealt with: a copy was noted, or there will be none, and [how] says why. */
    fun end(id: Long, how: String? = null) {
        done += id
        if (how != null) counts[how] = count(how) + 1
        item = NONE
        tries = 0
        copy = ""
        write()
    }

    /** The job was stopped in an orderly way: that try does not count against the item. */
    fun paused() {
        if (tries > 0) tries--
        write()
    }

    /** Every item is dealt with. */
    fun close() {
        file.delete()
    }

    /** Notes are a help, not a condition: a full phone must not stop the job itself. */
    private fun write() {
        runCatching { writeWhole(file, JSONObject().put("job", job).put("done", JSONArray(done.toList())).put("item", item).put("tries", tries).put("copy", copy).put("counts", JSONObject(counts.toMap())).toString()) }
    }

    companion object {
        const val TRIES = 4
        private const val NONE = -1L

        /** Writes [text] beside [file] and swaps it in, so a stop half way leaves the old file, never half a new one. Throws when it cannot. */
        fun writeWhole(file: File, text: String) {
            val tmp = File(file.path + ".tmp")
            tmp.outputStream().use {
                it.write(text.toByteArray())
                it.fd.sync()
            }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }
}
