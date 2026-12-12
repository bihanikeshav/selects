package app.selects.mobile

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

/**
 * Turns RAW files into JPEGs (quality 95, at most 4080 px long side) next to them, with the date,
 * place and camera copied over. The RAW files themselves go to the trash only when the owner says.
 */
class RawConvertWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ids = inputData.getLongArray(IDS)?.toList().orEmpty()
        if (ids.isEmpty()) return Result.success()
        val title = "Saving RAW photos as JPEG"
        val foreground = tryForeground(Work.progress(applicationContext, title, 0, ids.size, Work.VIDEO_NOTIFICATION))
        val photos = withContext(Dispatchers.IO) { PhotoStore(applicationContext).use { it.photosById(ids) } }
        val log = withContext(Dispatchers.IO) { JobLog(applicationContext, WORK, id.toString()) }
        var done = 0
        for (p in photos) {
            if (isStopped) return Result.retry()
            // Saved before the app was closed.
            if (log.finished(p.id)) {
                done++
                continue
            }
            // It stops the app every time.
            if (!log.begin(p.id)) {
                log.end(p.id)
                done++
                continue
            }
            withContext(Dispatchers.IO) { runCatching { convert(applicationContext, p, log::saving) }.onFailure { Log.w("SelectsRaw", "${p.name}: ${it.message}") } }
            log.end(p.id)
            done++
            if (foreground) setForeground(Work.progress(applicationContext, title, done, ids.size, Work.VIDEO_NOTIFICATION))
        }
        log.close()
        return Result.success()
    }

    companion object {
        const val WORK = "raw-convert"
        const val IDS = "ids"
        private const val LONG_SIDE = 4080
        private val COPIED =
            listOf(
                ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
                ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
                ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF, ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
                ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, ExifInterface.TAG_FOCAL_LENGTH,
            )

        fun convert(context: Context, ids: List<Long>) {
            val request = OneTimeWorkRequestBuilder<RawConvertWorker>().setInputData(workDataOf(IDS to ids.toLongArray())).build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        private fun convert(context: Context, raw: Photo, saving: (Uri) -> Unit) {
            val resolver = context.contentResolver
            val uri = raw.uri.toUri()
            val bitmap =
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val long = max(info.size.width, info.size.height)
                    if (long > LONG_SIDE) {
                        val s = LONG_SIDE.toDouble() / long
                        decoder.setTargetSize((info.size.width * s).toInt(), (info.size.height * s).toInt())
                    }
                }
            val tmp = File(context.cacheDir, "raw-${raw.id}.jpg")
            try {
                tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                bitmap.recycle()
                // Date, place and camera from the RAW; the pixels are already upright.
                runCatching {
                    val from = resolver.openInputStream(uri)?.use { ExifInterface(it) }
                    val to = ExifInterface(tmp)
                    if (from != null) COPIED.forEach { tag -> from.getAttribute(tag)?.let { to.setAttribute(tag, it) } }
                    to.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                    to.saveAttributes()
                }
                val copy = publish(context, raw, tmp, saving) ?: return
                Replacements.record(context, raw.id, raw.uri, copy, raw.bytes - tmp.length(), Replacements.RAW, originalBytes = raw.bytes, copyBytes = tmp.length())
            } finally {
                tmp.delete()
            }
        }

        private fun publish(context: Context, raw: Photo, file: File, saving: (Uri) -> Unit): Uri? {
            val resolver = context.contentResolver
            val collection =
                if (Build.VERSION.SDK_INT >= 29) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val folders = listOf(raw.relativePath, "Pictures/Selects/").filter { it.startsWith("DCIM/") || it.startsWith("Pictures/") }.distinct()
            for (folder in folders) {
                val values =
                    ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, raw.name.substringBeforeLast('.') + ".jpg")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                        if (raw.taken > 0) put(MediaStore.Images.Media.DATE_TAKEN, raw.taken)
                        GallerySave.place(this, folder)
                    }
                val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: continue
                saving(uri)
                val ok =
                    runCatching {
                            resolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } } ?: error("no stream")
                            GallerySave.finish(context, uri)
                        }
                        .isSuccess
                if (ok) return uri
                runCatching { resolver.delete(uri, null, null) }
            }
            return null
        }
    }
}
