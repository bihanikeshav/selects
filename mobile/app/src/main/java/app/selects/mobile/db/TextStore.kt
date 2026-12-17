package app.selects.mobile.db

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase

/** Text read from photos of information (screens, tickets, receipts, documents), by photo id. */
class TextStore(context: Context) : Store(context, "texts.db", 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE texts (photo_id INTEGER PRIMARY KEY, text TEXT NOT NULL, read_at INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun save(id: Long, text: String) {
        writableDatabase.insertWithOnConflict(
            "texts",
            null,
            ContentValues().apply {
                put("photo_id", id)
                put("text", text)
                put("read_at", System.currentTimeMillis())
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun readIds(): Set<Long> = readableDatabase.rawQuery("SELECT photo_id FROM texts", null).use { c -> HashSet<Long>().apply { while (c.moveToNext()) add(c.getLong(0)) } }

    /** Every photo with text in it (empty text is skipped). A few MB at most. */
    fun all(): Map<Long, String> =
        readableDatabase.rawQuery("SELECT photo_id, text FROM texts WHERE length(text) > 0", null).use { c ->
            HashMap<Long, String>().apply { while (c.moveToNext()) put(c.getLong(0), c.getString(1)) }
        }

    fun text(id: Long): String? =
        readableDatabase.rawQuery("SELECT text FROM texts WHERE photo_id = ?", arrayOf(id.toString())).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    /** Photos whose text contains every word of [query], newest read first. */
    fun search(query: String, limit: Int = 200): List<Long> {
        val words = query.trim().split(Regex("\\s+")).filter { it.length >= 2 }.take(5)
        if (words.isEmpty()) return emptyList()
        val where = words.joinToString(" AND ") { "text LIKE ? ESCAPE '\\'" }
        val args = words.map { "%" + it.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%" }.toTypedArray()
        return readableDatabase.rawQuery("SELECT photo_id FROM texts WHERE $where ORDER BY read_at DESC LIMIT $limit", args).use { c ->
            ArrayList<Long>().apply { while (c.moveToNext()) add(c.getLong(0)) }
        }
    }
}
