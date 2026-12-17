package app.selects.mobile.db

import android.content.ContentValues
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import app.selects.mobile.look.Look

/** What was measured in one photo, and how far its horizon tilts (degrees; null without a clear one). */
data class LookRow(val id: Long, val modified: Long, val look: Look?, val tilt: Double?, val facesRead: Boolean)

/** One photo still to be measured. */
class LookTask(val id: Long, val uri: String, val modified: Long)

/** The `looks` table, beside `photos` in selects.db. */
class LookStore(private val photos: PhotoStore) {
    fun load(ids: Collection<Long>): Map<Long, LookRow> {
        val out = HashMap<Long, LookRow>(ids.size * 2)
        ids.distinct().chunked(900).forEach { some ->
            photos.readableDatabase
                .rawQuery("SELECT l.photo_id,l.modified,l.focus,l.motion,l.under,l.over,l.face,l.area,l.others,l.tilt,l.faces FROM looks l JOIN photos p ON p.id=l.photo_id AND p.modified=l.modified WHERE l.photo_id IN (${some.joinToString(",")})", null)
                .use { c ->
                    fun f(i: Int) = if (c.isNull(i)) null else c.getFloat(i)
                    while (c.moveToNext()) {
                        val look = f(2)?.let { Look(it, c.getFloat(3), c.getFloat(4), c.getFloat(5), f(6), c.getFloat(7), f(8)) }
                        out[c.getLong(0)] = LookRow(c.getLong(0), c.getLong(1), look, if (c.isNull(9)) null else c.getDouble(9), c.getInt(10) == 1)
                    }
                }
        }
        return out
    }

    /** Photos in [folders] not measured yet, changed since, or measured before their faces were known. Newest first. */
    fun missing(folders: Set<String>, facesKnown: (Collection<Long>) -> Map<Long, Long>): List<LookTask> {
        if (folders.isEmpty()) return emptyList()
        val fresh = ArrayList<LookTask>()
        val faceless = ArrayList<LookTask>()
        photos.readableDatabase
            .rawQuery(
                "SELECT p.id,p.uri,p.modified,l.faces,l.version,l.modified FROM photos p LEFT JOIN looks l ON l.photo_id=p.id WHERE p.present=1 AND p.source='gallery' AND p.status='ready' " +
                    "AND p.album_id IN (${folders.joinToString(",") { DatabaseUtils.sqlEscapeString(it) }}) ORDER BY p.taken DESC,p.id DESC",
                null,
            )
            .use { c ->
                while (c.moveToNext()) {
                    val task = LookTask(c.getLong(0), c.getString(1), c.getLong(2))
                    if (c.isNull(3) || c.getInt(4) < Look.VERSION || c.getLong(5) != task.modified) fresh += task
                    else if (c.getInt(3) == 0) faceless += task
                }
            }
        if (faceless.isEmpty()) return fresh
        val known = facesKnown(faceless.map { it.id })
        return fresh + faceless.filter { known[it.id] == it.modified }
    }

    fun save(rows: Collection<LookRow>) {
        val db = photos.writableDatabase
        db.beginTransaction()
        try {
            for (r in rows) {
                // It could be read before and not now: what was measured then still holds.
                if (r.look == null) {
                    val seen = ContentValues().apply { put("version", Look.VERSION) }
                    if (db.update("looks", seen, "photo_id=? AND modified=? AND focus IS NOT NULL", arrayOf(r.id.toString(), r.modified.toString())) > 0) continue
                }
                db.insertWithOnConflict(
                    "looks",
                    null,
                    ContentValues().apply {
                        put("photo_id", r.id)
                        put("version", Look.VERSION)
                        put("modified", r.modified)
                        put("faces", if (r.facesRead) 1 else 0)
                        // A photo that cannot be read keeps an empty row, so it is not tried on every run.
                        put("focus", r.look?.focus)
                        put("motion", r.look?.motion ?: 0f)
                        put("under", r.look?.under ?: 0f)
                        put("over", r.look?.over ?: 0f)
                        put("face", r.look?.face)
                        put("area", r.look?.faceArea ?: 0f)
                        put("others", r.look?.others)
                        put("tilt", r.tilt)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        /** The file changed: what was measured no longer holds. */
        fun forget(db: SQLiteDatabase, id: Long) {
            db.delete("looks", "photo_id=?", arrayOf(id.toString()))
        }

        fun createTable(db: SQLiteDatabase) {
            db.execSQL(
                """CREATE TABLE IF NOT EXISTS looks (photo_id INTEGER PRIMARY KEY,version INTEGER NOT NULL,modified INTEGER NOT NULL,
                faces INTEGER NOT NULL DEFAULT 0,focus REAL,motion REAL NOT NULL DEFAULT 0,under REAL NOT NULL DEFAULT 0,over REAL NOT NULL DEFAULT 0,
                face REAL,area REAL NOT NULL DEFAULT 0,others REAL,tilt REAL)"""
            )
        }
    }
}
