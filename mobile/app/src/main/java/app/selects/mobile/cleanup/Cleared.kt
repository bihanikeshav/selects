package app.selects.mobile.cleanup

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import app.selects.mobile.db.Photo
import app.selects.mobile.gallery.MediaAccess
import app.selects.mobile.video.Video

/** A photo or video in the phone's trash: Android deletes it for good at [expires]. */
data class ClearedItem(val id: Long, val uri: String, val name: String, val bytes: Long, val expires: Long, val video: Boolean,
    /** When it was photographed or filmed, not when it was cleared; 0 when nobody knows. */
    val taken: Long = 0, val durationMs: Long = 0, val width: Int = 0, val height: Int = 0) {
    fun asPhoto() = Photo(id, uri, name, "ready", null, null, null, "unreviewed", null, bytes = bytes, taken = taken, source = "gallery")

    fun asVideo() = Video(id, uri, name, bytes, durationMs, width, height, taken, "", "")
}

/**
 * Recently cleared: what Selects moved to the phone's trash, so anything cleared by mistake comes
 * back in a tap. Android keeps trashed items about 30 days; their space is only freed when the
 * trash empties. Items other apps trashed are not ours to show.
 */
object Cleared {
    /** How long Android keeps trashed items. */
    const val TRASH_DAYS = 30

    fun list(context: Context): List<ClearedItem> = ours(everything(context), ClearedLog.keys(context)).map { if (it.taken > 0 || it.video) it else it.copy(taken = written(context, it)) }

    /**
     * The date inside the photo, for one Android has no date for (no time zone in it, say). 0 when
     * there is none: the file's own date may only be when it was copied, so it is not shown as this.
     */
    private fun written(context: Context, item: ClearedItem): Long =
        runCatching {
            context.contentResolver.openInputStream(android.net.Uri.parse(item.uri))?.use {
                val exif = ExifInterface(it)
                MediaAccess.exifTime(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL), exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
            }
        }.getOrNull() ?: 0

    /** Of the phone's trash, only what Selects put there. */
    fun ours(items: List<ClearedItem>, keys: Set<String>): List<ClearedItem> = items.filter { ClearedLog.key(it.uri) in keys }

    private fun everything(context: Context): List<ClearedItem> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        val out = ArrayList<ClearedItem>()
        for ((collection, video) in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI to false, MediaStore.Video.Media.EXTERNAL_CONTENT_URI to true)) {
            val args =
                Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
                    putStringArray(android.content.ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.MediaColumns.DATE_EXPIRES))
                }
            runCatching {
                context.contentResolver.query(
                    collection,
                    arrayOf(
                        MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_EXPIRES,
                        MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DURATION, MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT,
                    ),
                    args,
                    null,
                )?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        out += ClearedItem(id, ContentUris.withAppendedId(collection, id).toString(), c.getString(1).orEmpty(), c.getLong(2), c.getLong(3) * 1000, video,
                            taken = c.getLong(4).coerceAtLeast(0), durationMs = c.getLong(5), width = c.getInt(6), height = c.getInt(7))
                    }
                }
            }
        }
        return out.sortedByDescending { it.expires }
    }

    /** Whole days until Android deletes it for good. */
    fun daysLeft(item: ClearedItem, now: Long = System.currentTimeMillis()): Int = ((item.expires - now) / 86_400_000L).toInt().coerceAtLeast(0)
}

/**
 * What Selects itself moved to the trash: "image:123" / "video:123" with the time, written only
 * once Android confirms the item is in the trash. Entries older than the trash keeps drop out.
 */
object ClearedLog {
    private const val KEEP_MS = (Cleared.TRASH_DAYS + 2) * 86_400_000L

    private fun prefs(context: Context) = context.getSharedPreferences("cleared_log", Context.MODE_PRIVATE)

    /** "image:123" or "video:123" for a MediaStore uri, whichever volume it was read from. */
    fun key(uri: String): String? {
        val parsed = android.net.Uri.parse(uri)
        val id = parsed.lastPathSegment?.toLongOrNull() ?: return null
        val kind = if (parsed.pathSegments.any { it == "video" }) "video" else "image"
        return "$kind:$id"
    }

    @Synchronized
    fun record(context: Context, uris: Collection<String>, now: Long = System.currentTimeMillis()) {
        if (uris.isEmpty()) return
        val p = prefs(context)
        val kept = prune(p.getStringSet("items", emptySet()).orEmpty(), now)
        p.edit().putStringSet("items", kept + uris.mapNotNull { key(it)?.let { k -> "$k|$now" } }).apply()
    }

    fun keys(context: Context, now: Long = System.currentTimeMillis()): Set<String> =
        prune(prefs(context).getStringSet("items", emptySet()).orEmpty(), now).map { it.substringBeforeLast('|') }.toSet()

    internal fun prune(entries: Set<String>, now: Long): Set<String> =
        entries.filter { e -> e.substringAfterLast('|').toLongOrNull()?.let { now - it < KEEP_MS } == true }.toSet()
}
