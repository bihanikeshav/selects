package app.selects.mobile.look

import android.content.Context
import android.os.Build
import android.util.Size
import androidx.core.net.toUri
import java.io.File
import app.selects.mobile.db.Photo
import app.selects.mobile.gallery.SmallCopy
import app.selects.mobile.cull.Horizon

/** How far the photos that may lead a trip lean. Read from thumbnails, once per version of a photo, and kept in a small file. */
object Levels {
    private const val SIDE = 256
    private val known = HashMap<String, Double>()
    private var loaded = false

    /** Straightening a photo in place keeps its id, so its size and time of change are part of the key. */
    private fun key(p: Photo) = "${p.id}:${p.bytes}:${p.modified}"

    private fun file(context: Context) = File(context.filesDir, "levels.tsv")

    /** Degrees for the [photos] that have a clear horizon. Reads only what was never read before. */
    @Synchronized
    fun of(context: Context, photos: List<Photo>): Map<Long, Double> {
        if (!loaded) {
            runCatching {
                file(context).takeIf { it.isFile }?.forEachLine { line -> line.split('\t').let { p -> known[p[0]] = p.getOrNull(1)?.toDoubleOrNull() ?: Double.NaN } }
            }
            loaded = true
        }
        val fresh = photos.filter { key(it) !in known }
        if (fresh.isNotEmpty()) {
            val lines = StringBuilder()
            for (p in fresh) {
                // A photo that cannot be read now is tried again another day.
                val lean = runCatching { read(context, p) }.getOrElse { continue } ?: Double.NaN
                known[key(p)] = lean
                lines.append(key(p)).append('\t').append(lean).append('\n')
            }
            runCatching { file(context).appendText(lines.toString()) }
        }
        return photos.mapNotNull { p -> known[key(p)]?.takeUnless { it.isNaN() }?.let { p.id to it } }.toMap()
    }

    private fun read(context: Context, photo: Photo): Double? {
        if (Build.VERSION.SDK_INT < 29) return null
        val thumb = context.contentResolver.loadThumbnail(photo.uri.toUri(), Size(SIDE, SIDE), null)
        val bitmap = SmallCopy.software(thumb)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return Horizon.degrees(bitmap.width, bitmap.height, pixels)
    }
}
