package app.selects.mobile.media

import android.content.Context
import android.os.Build
import android.provider.MediaStore
import app.selects.mobile.db.Photo

/**
 * RAW (DNG) files, which are 3-6 times the size of a JPEG of the same shot. Two piles: RAW files
 * with a JPEG or HEIC of the same shot next to them (the RAW can simply go), and old RAW files on
 * their own (Samsung Expert RAW saves only the DNG), which can become high-quality JPEGs.
 */
object Raws {
    /** Untouched for this long: the edit it was shot for is not coming. */
    const val OLD_MS = 60L * 86_400_000

    fun isRaw(p: Photo) = p.name.lowercase().let { it.endsWith(".dng") || it.endsWith(".raw") }

    private fun stem(p: Photo) = p.name.substringBeforeLast('.').lowercase()

    data class Split(val withCopy: List<Photo>, val alone: List<Photo>)

    /**
     * RAW files that can go ([Split.withCopy]: a non-RAW of the same name exists) and old RAW files
     * worth converting ([Split.alone]). Never ones the owner kept, edited (an editor folder holds a
     * file of that name) or favourited ([favourites], MediaStore uris).
     */
    fun split(photos: List<Photo>, favourites: Set<String>, now: Long = System.currentTimeMillis(), protected: Set<Long> = emptySet()): Split {
        // A twin is the same shot saved alongside: same folder, same name, taken together. A file
        // of the same name elsewhere (another phone's 20240101_101010.jpg) is not.
        val others = photos.filter { !isRaw(it) }.groupBy { folder(it) to stem(it) }
        val edited = photos.filter { !isRaw(it) && editorPath(it) }.map { stem(it) }.toSet()
        val withCopy = ArrayList<Photo>()
        val alone = ArrayList<Photo>()
        for (p in photos) {
            if (!isRaw(p) || p.source != "gallery" || p.decision == "keep" || p.uri in favourites || p.id in protected) continue
            // An edited shot keeps its RAW: the owner may go back to it.
            if (stem(p) in edited) continue
            val twins = others[folder(p) to stem(p)].orEmpty().filter { sameShot(p, it) }
            when {
                twins.isNotEmpty() -> withCopy += p
                p.taken in 1 until now - OLD_MS -> alone += p
            }
        }
        return Split(withCopy.sortedByDescending { it.bytes }, alone.sortedBy { it.taken })
    }

    private fun folder(p: Photo) = p.relativePath.trimEnd('/').lowercase()

    /** Taken within 2 seconds of each other; an unknown date never counts. */
    internal fun sameShot(raw: Photo, other: Photo) = raw.taken > 0 && other.taken > 0 && kotlin.math.abs(raw.taken - other.taken) <= 2_000

    private fun editorPath(p: Photo): Boolean {
        val where = (p.relativePath + " " + p.album).lowercase()
        return listOf("lightroom", "snapseed", "photoshop", "picsart", "vsco", "editor", "edited").any { it in where }
    }

    /** Photos and videos the owner starred in the phone's gallery, by MediaStore uri. */
    fun favourites(context: Context): Set<String> {
        if (Build.VERSION.SDK_INT < 30) return emptySet()
        val out = HashSet<String>()
        for (collection in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI))
            runCatching {
                context.contentResolver.query(collection, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.IS_FAVORITE}=1", null, null)?.use { c ->
                    while (c.moveToNext()) out += android.content.ContentUris.withAppendedId(collection, c.getLong(0)).toString()
                }
            }
        return out
    }

    /** About what converting saves: a JPEG of the same shot is roughly a quarter of the DNG. */
    fun saving(raws: List<Photo>): Long = raws.sumOf { it.bytes * 3 / 4 }
}
