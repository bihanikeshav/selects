package app.selects.mobile.gallery

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.annotation.RequiresApi
import androidx.core.net.toUri
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import app.selects.mobile.work.Gentle

/**
 * A small picture of a photo. Android's own copies are quick to load, but for files from cameras it
 * hands out the tiny one inside the file (160 x 120, in another shape and with black bars, or mirrored). Those
 * are not used: the photo is read instead.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
object SmallCopy {
    /** A copy smaller than this is the one from inside the file. */
    private const val TINY = 300

    /** [aspect]: the photo's width by its height, 0 when not known. */
    fun load(context: Context, uri: Uri, size: Int, aspect: Double = 0.0): Bitmap {
        if (Build.VERSION.SDK_INT < 29 || !MediaAccess.direct(uri)) return decode(context, uri, size)
        val quick = context.contentResolver.loadThumbnail(uri, Size(size, size), null)
        if (usable(quick.width, quick.height, size, aspect)) return quick
        // A format only the gallery can read still has its copy.
        return runCatching { decode(context, uri, size) }.getOrNull()?.also { quick.recycle() } ?: quick
    }

    /** What [tiny] found, and the photos it could not look at. */
    class Tiny(val found: List<Pair<Long, String>>, val failed: List<Pair<Long, String>>)

    /**
     * Of [photos] (id, uri), those of which the phone has only the tiny copy from inside the file. A few ms
     * each. Photos that are hardly larger themselves are left out: there is nothing more to see in them.
     * [next] is asked after every few hundred: false ends it, and then there is no answer.
     */
    @RequiresApi(29)
    suspend fun tiny(context: Context, photos: List<Pair<Long, String>>, next: suspend (Int) -> Boolean): Tiny? = coroutineScope {
        val found = ArrayList<Pair<Long, String>>()
        val failed = ArrayList<Pair<Long, String>>()
        var done = 0
        for (some in photos.chunked(200)) {
            val io = Dispatchers.IO.limitedParallelism(if (Gentle.appVisible()) 1 else 4)
            val seen = some.map { p -> async(io) { p to runCatching { hasOnlyTiny(context, p.second.toUri()) }.getOrNull() } }.awaitAll()
            seen.forEach { (p, tiny) -> if (tiny == null) failed += p else if (tiny) found += p }
            done += some.size
            if (!next(done)) return@coroutineScope null
        }
        Tiny(found, failed)
    }

    @RequiresApi(29)
    private fun hasOnlyTiny(context: Context, uri: Uri): Boolean {
        val quick = context.contentResolver.loadThumbnail(uri, Size(512, 512), null)
        return onlyTiny(quick.width, quick.height).also { quick.recycle() } && largerThan(context, uri, 2 * TINY)
    }

    internal fun onlyTiny(width: Int, height: Int) = max(width, height) < TINY

    private fun largerThan(context: Context, uri: Uri, side: Int): Boolean {
        val size = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, size) }
        return max(size.outWidth, size.outHeight) >= side
    }

    internal fun usable(width: Int, height: Int, size: Int, aspect: Double) = max(width, height) >= minOf(size, TINY) && sameShape(width, height, aspect)

    /** Some small copies show less than the photo, or have black bars. [aspect] is the photo's, 0 when not known. */
    fun sameShape(width: Int, height: Int, aspect: Double): Boolean = aspect <= 0 || height <= 0 || abs(width / (height * aspect) - 1) <= 0.03

    /** Read from the photo itself, [size] px on the longer side, the right way up. */
    fun decode(context: Context, uri: Uri, size: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = (size.toDouble() / max(info.size.width, info.size.height)).coerceAtMost(1.0)
            decoder.setTargetSize(max(3, (info.size.width * scale).toInt()), max(3, (info.size.height * scale).toInt()))
        }

    /**
     * Uri to the shape of each photo in the gallery, as it is shown. RAW files are left out: what
     * the gallery says about their size and turn differs from phone to phone.
     */
    @RequiresApi(29)
    fun shapes(context: Context): Map<String, Double> {
        val from = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT, MediaStore.MediaColumns.ORIENTATION, MediaStore.MediaColumns.MIME_TYPE)
        return context.contentResolver.query(from, columns, null, null, null)?.use { c ->
            HashMap<String, Double>(c.count * 2).also {
                while (c.moveToNext()) {
                    val (w, h) = c.getInt(1) to c.getInt(2)
                    if (w <= 0 || h <= 0 || c.getString(4).orEmpty().contains("dng")) continue
                    it[android.content.ContentUris.withAppendedId(from, c.getLong(0)).toString()] = if (c.getInt(3) % 180 == 0) w.toDouble() / h else h.toDouble() / w
                }
            }
        }.orEmpty()
    }

    /** [bitmap] as one whose pixels can be read: a hardware bitmap is copied, anything else returned as it is. */
    fun software(bitmap: Bitmap): Bitmap = if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
}
