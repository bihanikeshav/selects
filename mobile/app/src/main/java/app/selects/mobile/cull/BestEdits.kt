package app.selects.mobile.cull

import android.content.Context

/**
 * The owner's "Add to Best" and "Remove from Best", per photo. Kept apart from the keep/reject
 * decision so taking a photo out of Best never sends it to Weak ones, and Clean up (which reads
 * keep/reject) is unaffected. Adding a photo also keeps it, so Clean up leaves it alone.
 */
object BestEdits {
    private const val PREFS = "best_edits"

    fun read(context: Context): BestMarks {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        fun ids(key: String) = prefs.getStringSet(key, emptySet()).orEmpty().mapNotNullTo(HashSet()) { it.toLongOrNull() }
        return BestMarks(ids("added"), ids("removed"))
    }

    fun add(context: Context, id: Long) = write(context, read(context).let { BestMarks(it.added + id, it.removed - id) })

    fun remove(context: Context, id: Long) = write(context, read(context).let { BestMarks(it.added - id, it.removed + id) })

    private fun write(context: Context, marks: BestMarks) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet("added", marks.added.map { it.toString() }.toSet())
            .putStringSet("removed", marks.removed.map { it.toString() }.toSet())
            .apply()
    }
}
