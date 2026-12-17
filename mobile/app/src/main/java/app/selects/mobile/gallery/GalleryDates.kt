package app.selects.mobile.gallery

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Log
import androidx.core.net.toUri
import java.io.File

/**
 * When a file came to the phone and when it was last changed. Instagram and some other apps order
 * photos by these, not by the date taken, so a smaller copy has to carry its original's.
 *
 * Android stamps a new file with the time now and lets an app set "added" on its own file only while
 * that file is still being saved (pending). A copy made earlier is therefore marked as being saved
 * for a moment, given its dates, and shown again ([fix]).
 */
object GalleryDates {
    private const val TAG = "SelectsDates"
    private const val OPEN = "open"
    private const val DAY = 86_400L

    /** In seconds, as Android keeps them; 0 when not known. */
    data class Dates(val added: Long, val modified: Long)

    /** A copy that sits among new photos: [taken] in seconds. */
    data class Late(val uri: String, val taken: Long)

    fun of(context: Context, uri: Uri): Dates? =
        runCatching {
            context.contentResolver.query(uri, arrayOf(MediaColumns.DATE_ADDED, MediaColumns.DATE_MODIFIED), null, null, null)?.use { c ->
                if (c.moveToFirst()) Dates(c.getLong(0), c.getLong(1)) else null
            }
        }.getOrNull()

    /** The file's own time, which Android reads when the file is shown. Android 10 keeps apps away from it. */
    internal fun setModified(context: Context, uri: Uri, modified: Long) {
        if (modified <= 0 || Build.VERSION.SDK_INT == 29) return
        runCatching {
            @Suppress("DEPRECATION")
            val path = context.contentResolver.query(uri, arrayOf(MediaColumns.DATA), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: return
            File(path).setLastModified(modified * 1000)
        }
    }

    /**
     * Smaller copies Selects saved that still carry the day they were made. [taken]: photo ids and when
     * they were taken (ms), read from the photo itself; Android leaves it out when no time zone is given.
     */
    fun late(context: Context, taken: Map<Long, Long>): List<Late> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        val images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val videos = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val out = ArrayList<Late>()
        for (collection in listOf(images, videos)) runCatching {
            context.contentResolver.query(
                collection,
                arrayOf(MediaColumns._ID, MediaColumns.DATE_TAKEN, MediaColumns.DATE_ADDED, MediaColumns.RELATIVE_PATH),
                "${MediaColumns.OWNER_PACKAGE_NAME}=?",
                arrayOf(context.packageName),
                null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val at = (c.getLong(1).takeIf { it > 0 } ?: taken[id].takeIf { collection == images } ?: 0) / 1000
                    if (isLate(at, c.getLong(2), c.getString(3).orEmpty())) out += Late(Uri.withAppendedPath(collection, id.toString()).toString(), at)
                }
            }
        }.onFailure { Log.w(TAG, "Copies not listed", it) }
        return out
    }

    /** Pictures made for Instagram are new, whatever they show: only copies beside their originals count. */
    internal fun isLate(taken: Long, added: Long, folder: String): Boolean =
        taken > 0 && added - taken > DAY && (!folder.contains("/Selects/") || folder == "Movies/Selects/" || folder == "Pictures/Selects/")

    /**
     * Gives one copy its dates. True when Android took them. While this runs the file is marked as
     * being saved; that is noted first, so [recover] can show it again if the app is stopped here.
     */
    fun fix(context: Context, late: Late): Boolean {
        val uri = late.uri.toUri()
        val before = size(context, uri) ?: return false
        note(context, late, true)
        return try {
            if (context.contentResolver.update(uri, ContentValues().apply { put(MediaColumns.IS_PENDING, 1) }, null, null) != 1) return false
            GallerySave.finish(context, uri, Dates(late.taken, late.taken))
            size(context, uri) == before && of(context, uri)?.added == late.taken
        } catch (e: Exception) {
            Log.w(TAG, "Dates not set", e)
            false
        } finally {
            if (show(context, uri)) note(context, late, false)
        }
    }

    /** Shows files again that were left marked as being saved. Android deletes such files after a week. */
    fun recover(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        for (line in prefs(context).getStringSet(OPEN, emptySet()).orEmpty()) {
            val late = Late(line.substringBefore('|'), line.substringAfter('|').toLongOrNull() ?: 0)
            if (show(context, late.uri.toUri())) note(context, late, false)
        }
    }

    /** True once the file is not pending (or is gone). */
    private fun show(context: Context, uri: Uri): Boolean {
        fun pending(): Boolean? =
            runCatching {
                context.contentResolver.query(uri, arrayOf(MediaColumns.IS_PENDING), null, null, null)?.use { if (it.moveToFirst()) it.getInt(0) == 1 else false }
            }.getOrNull()
        if (pending() == true) runCatching { context.contentResolver.update(uri, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null) }
        return pending() == false
    }

    private fun size(context: Context, uri: Uri): Long? =
        runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull()?.takeIf { it > 0 }

    private fun prefs(context: Context) = context.getSharedPreferences("gallery_dates", Context.MODE_PRIVATE)

    /** Written to the disk before anything else happens. */
    @Synchronized
    private fun note(context: Context, late: Late, on: Boolean) {
        val line = "${late.uri}|${late.taken}"
        val now = prefs(context).getStringSet(OPEN, emptySet()).orEmpty()
        prefs(context).edit().putStringSet(OPEN, if (on) now + line else now - line).commit()
    }
}
