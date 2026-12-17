package app.selects.mobile.ml

import android.content.ContentValues
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import app.selects.mobile.db.PhotoStore
import java.util.Locale

/**
 * What the on-device models saw in one photo. Any field may be missing: a model that is not
 * installed (or failed on this phone) leaves its field null, and [tags] is empty until both
 * SigLIP models are present.
 *
 * [quality] TOPIQ SPAQ, about 0..1. [aesthetic] TOPIQ IAA, AVA scale about 1..10.
 * [embedding] SigLIP 2, 768-d, L2-normalised. [tags] tag key to probability 0..1 (see [SmartTags]).
 */
data class Smart(
    val quality: Float?,
    val aesthetic: Float?,
    val embedding: FloatArray?,
    val tags: Map<String, Float>,
) {
    /** Probability for one of [SmartTags.KEYS], or null when tags were not computed. */
    fun tag(key: String): Float? = if (tags.isEmpty()) null else tags[key] ?: 0f

    /** Whether [key] is above its calibrated threshold. False when tags are missing. */
    fun has(key: String): Boolean = tags[key]?.let { it >= SmartTags.threshold(key) } ?: false

    override fun equals(other: Any?): Boolean =
        other is Smart &&
            quality == other.quality &&
            aesthetic == other.aesthetic &&
            (embedding?.contentEquals(other.embedding) ?: (other.embedding == null)) &&
            tags == other.tags

    override fun hashCode(): Int = listOf(quality, aesthetic, tags).hashCode() * 31 + (embedding?.contentHashCode() ?: 0)
}

/** One photo the worker still has to read. */
data class PendingPhoto(val id: Long, val uri: String)

/** A computed row. [failed] marks a photo that could not be read, so it is not retried every run. */
data class SmartRow(
    val id: Long,
    val smart: Smart,
    val tagsKey: String?,
    val failed: Boolean = false,
)

/** Which image models opened in this run; rows missing a field that could now be filled are redone. */
data class SmartNeeds(val quality: Boolean, val aesthetic: Boolean, val embedding: Boolean)

/**
 * The `smarts` table, beside `photos` in selects.db. One row per photo; rows are replaced, never
 * merged, and dropped when the photo file changes.
 */
class SmartsStore(private val photos: PhotoStore) {
    private val db: SQLiteDatabase
        get() = photos.writableDatabase

    /** Every photo's tags, one at a time, so a whole library is read without holding it in memory. */
    fun eachTags(each: (Long, Map<String, Float>) -> Unit) {
        photos.readableDatabase.rawQuery("SELECT photo_id,tags FROM smarts WHERE tags IS NOT NULL", null).use { c ->
            while (c.moveToNext()) each(c.getLong(0), decodeTags(c.getString(1)))
        }
    }

    /** Just the tags, for many photos at once (no embeddings read). Photos without tags are absent. */
    fun tags(ids: Collection<Long>): Map<Long, Map<String, Float>> {
        val result = HashMap<Long, Map<String, Float>>(ids.size * 2)
        ids.distinct().chunked(900).forEach { chunk ->
            photos.readableDatabase
                .rawQuery("SELECT photo_id,tags FROM smarts WHERE tags IS NOT NULL AND photo_id IN (${chunk.joinToString(",")})", null)
                .use { c -> while (c.moveToNext()) result[c.getLong(0)] = decodeTags(c.getString(1)) }
        }
        return result
    }

    /** Rows for these photos. Missing photos are absent from the map. Fast for a few thousand ids. */
    fun load(ids: Collection<Long>): Map<Long, Smart> {
        if (ids.isEmpty()) return emptyMap()
        val result = HashMap<Long, Smart>(ids.size * 2)
        ids.distinct().chunked(900).forEach { chunk ->
            photos.readableDatabase
                .rawQuery(
                    "SELECT photo_id,quality,aesthetic,embedding,tags FROM smarts WHERE photo_id IN (${chunk.joinToString(",")})",
                    null,
                )
                .use { c ->
                    while (c.moveToNext()) {
                        result[c.getLong(0)] =
                            Smart(
                                if (c.isNull(1)) null else c.getFloat(1),
                                if (c.isNull(2)) null else c.getFloat(2),
                                if (c.isNull(3)) null else unit(Float16.unpack(c.getBlob(3))),
                                if (c.isNull(4)) emptyMap() else decodeTags(c.getString(4)),
                            )
                    }
                }
        }
        return result
    }

    /**
     * Gallery photos in [folders] with finished analysis and no current row (or a row missing a
     * field that [needs] says can now be filled). [priorityIds] first, then newest first.
     */
    fun missing(
        limit: Int,
        priorityIds: Collection<Long> = emptyList(),
        folders: Set<String>? = null,
        needs: SmartNeeds = SmartNeeds(true, true, true),
    ): List<PendingPhoto> {
        val where = pendingWhere(folders, needs) ?: return emptyList()
        val priority =
            if (priorityIds.isEmpty()) "" else "p.id IN (${priorityIds.take(900).joinToString(",")}) DESC, "
        return photos.readableDatabase
            .rawQuery(
                "SELECT p.id,p.uri FROM photos p LEFT JOIN smarts s ON s.photo_id=p.id $where " +
                    "ORDER BY ${priority}p.taken DESC,p.id DESC LIMIT $limit",
                null,
            )
            .use { c -> buildList { while (c.moveToNext()) add(PendingPhoto(c.getLong(0), c.getString(1))) } }
    }

    /** How many photos [missing] would return without a limit. */
    fun missingCount(folders: Set<String>? = null, needs: SmartNeeds = SmartNeeds(true, true, true)): Int {
        val where = pendingWhere(folders, needs) ?: return 0
        return photos.readableDatabase
            .rawQuery("SELECT COUNT(*) FROM photos p LEFT JOIN smarts s ON s.photo_id=p.id $where", null)
            .use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    private fun pendingWhere(folders: Set<String>?, needs: SmartNeeds): String? {
        if (folders != null && folders.isEmpty()) return null
        val folder =
            folders?.let { set -> "AND p.album_id IN (" + set.joinToString(",") { DatabaseUtils.sqlEscapeString(it) } + ")" } ?: ""
        val gaps =
            listOfNotNull(
                    "s.quality IS NULL".takeIf { needs.quality },
                    "s.aesthetic IS NULL".takeIf { needs.aesthetic },
                    "s.embedding IS NULL".takeIf { needs.embedding },
                )
                .joinToString(" OR ")
        val stale = "s.photo_id IS NULL OR s.version<$VERSION" + if (gaps.isEmpty()) "" else " OR (s.failed=0 AND ($gaps))"
        return "WHERE p.present=1 AND p.source='gallery' AND p.status='ready' $folder AND ($stale)"
    }

    /** Rows with an embedding whose tags were made with other prompts or another text model. */
    fun retagCandidates(tagsKey: String, limit: Int): List<Pair<Long, FloatArray>> =
        photos.readableDatabase
            .rawQuery(
                "SELECT photo_id,embedding FROM smarts WHERE embedding IS NOT NULL AND (tags_key IS NULL OR tags_key!=?) LIMIT $limit",
                arrayOf(tagsKey),
            )
            .use { c -> buildList { while (c.moveToNext()) add(c.getLong(0) to unit(Float16.unpack(c.getBlob(1)))) } }

    fun saveTags(rows: Map<Long, Map<String, Float>>, tagsKey: String) = transaction {
        rows.forEach { (id, tags) ->
            db.update(
                "smarts",
                ContentValues().apply {
                    put("tags", encodeTags(tags))
                    put("tags_key", tagsKey)
                    // New tags are a change like any other: trips read the row again.
                    put("analyzed_at", System.currentTimeMillis())
                },
                "photo_id=?",
                arrayOf(id.toString()),
            )
        }
    }

    fun save(batch: Collection<SmartRow>) = transaction {
        val now = System.currentTimeMillis()
        batch.forEach { row ->
            db.insertWithOnConflict(
                "smarts",
                null,
                ContentValues().apply {
                    put("photo_id", row.id)
                    put("version", VERSION)
                    put("quality", row.smart.quality)
                    put("aesthetic", row.smart.aesthetic)
                    put("embedding", row.smart.embedding?.let { Float16.pack(it) })
                    put("tags", if (row.smart.tags.isEmpty()) null else encodeTags(row.smart.tags))
                    put("tags_key", row.tagsKey.takeIf { row.smart.tags.isNotEmpty() })
                    put("failed", if (row.failed) 1 else 0)
                    put("analyzed_at", now)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
    }

    fun count(): Int = DatabaseUtils.queryNumEntries(photos.readableDatabase, "smarts").toInt()

    /** Row count and the latest change (a new row, a REPLACE gap-fill or a retag): changes whenever any row does. */
    fun stamp(): Pair<Int, Long> =
        photos.readableDatabase.rawQuery("SELECT COUNT(*),COALESCE(MAX(analyzed_at),0) FROM smarts", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) to c.getLong(1) else 0 to 0L
        }

    /** Photos whose row changed after [since] (ms), so cached signals can be read again. */
    fun changedSince(since: Long): Set<Long> =
        photos.readableDatabase.rawQuery("SELECT photo_id FROM smarts WHERE analyzed_at>?", arrayOf(since.toString())).use { c ->
            buildSet { while (c.moveToNext()) add(c.getLong(0)) }
        }

    private fun <T> transaction(action: () -> T): T {
        db.beginTransaction()
        return try {
            action().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        /** Bump to recompute every photo (new preprocessing, new model family). */
        const val VERSION = 1

        fun createTable(db: SQLiteDatabase) {
            db.execSQL(
                """CREATE TABLE IF NOT EXISTS smarts (photo_id INTEGER PRIMARY KEY,
                version INTEGER NOT NULL,quality REAL,aesthetic REAL,embedding BLOB,tags TEXT,
                tags_key TEXT,failed INTEGER NOT NULL DEFAULT 0,analyzed_at INTEGER NOT NULL)"""
            )
        }

        /** A changed file needs reading again. */
        fun forget(db: SQLiteDatabase, photoId: Long) {
            db.delete("smarts", "photo_id=?", arrayOf(photoId.toString()))
        }

        /** Compact JSON, at most three decimals: {"people":0.93,"landscape":0.02}. */
        fun encodeTags(tags: Map<String, Float>): String =
            tags.entries.joinToString(",", "{", "}") { (k, v) -> "\"$k\":" + String.format(Locale.ROOT, "%.3f", v).trimEnd('0').trimEnd('.').ifEmpty { "0" } }

        /** Reads what [encodeTags] writes (flat object of numbers; keys never contain quotes). */
        fun decodeTags(json: String): Map<String, Float> {
            val body = json.trim().removePrefix("{").removeSuffix("}")
            if (body.isBlank()) return emptyMap()
            val out = LinkedHashMap<String, Float>()
            for (part in body.split(',')) {
                val colon = part.lastIndexOf(':')
                if (colon < 0) continue
                val key = part.substring(0, colon).trim().trim('"')
                part.substring(colon + 1).trim().toFloatOrNull()?.let { out[key] = it }
            }
            return out
        }

        /** Half precision loses a little length; cosine needs unit vectors. */
        fun unit(v: FloatArray): FloatArray {
            var sum = 0.0
            for (x in v) sum += x * x
            if (sum <= 0) return v
            val inv = (1 / kotlin.math.sqrt(sum)).toFloat()
            for (i in v.indices) v[i] *= inv
            return v
        }
    }
}
