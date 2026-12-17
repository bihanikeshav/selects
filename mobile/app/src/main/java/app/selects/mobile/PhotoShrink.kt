package app.selects.mobile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.media.MediaCodecList
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import androidx.heifwriter.HeifWriter
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.selects.mobile.work.JobLog
import app.selects.mobile.work.Work
import app.selects.mobile.work.begin
import app.selects.mobile.work.report
import app.selects.mobile.work.restReporting
import app.selects.mobile.db.Photo
import app.selects.mobile.db.PhotoStore
import app.selects.mobile.gallery.GalleryDates
import app.selects.mobile.gallery.GallerySave

/**
 * Keeping every take of a burst in less space: each photo is saved again as HEIC, at its full
 * resolution, one by one. On 9 of the owner's bursts that took a third to half of the space with
 * no difference to the eye; storing a burst as a video saved little more and made its photos
 * unreadable to other apps.
 */
object PhotoShrink {
    /** Below this there is little to win. */
    private const val MIN_BYTES = 800_000L
    /** A copy is worth having when it is at most this much of its original. */
    const val WORTH = 0.7
    private const val MAX_PIXELS = 64_000_000L
    private const val PREFS = "photo_shrink"

    /** Whether this phone can write HEIC. */
    val possible: Boolean by lazy {
        Build.VERSION.SDK_INT >= 28 &&
            runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { c -> c.isEncoder && c.supportedTypes.any { it.equals("video/hevc", true) || it.equals("image/vnd.android.heic", true) } }
            }.getOrDefault(false)
    }

    /** The photos of [photos] worth shrinking. */
    fun worthwhile(photos: List<Photo>): List<Photo> =
        photos.filter { p ->
            val type = p.name.substringAfterLast('.', "").lowercase()
            p.source == "gallery" && p.decision != "reject" && p.bytes >= MIN_BYTES && type in setOf("jpg", "jpeg", "heic", "heif")
        }

    /** About what it saves: half, on the owner's own photos. */
    fun saving(photos: List<Photo>): Long = photos.sumOf { it.bytes / 2 }

    /** "IMG_1.heic"; a photo that is HEIC already gets a name of its own. */
    internal fun copyName(name: String): String {
        val stem = name.substringBeforeLast('.')
        return if (name.substringAfterLast('.', "").lowercase() in setOf("heic", "heif")) "$stem small.heic" else "$stem.heic"
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    private fun remember(context: Context, key: String, more: Collection<Long>) {
        val p = prefs(context)
        p.edit().putStringSet(key, p.getStringSet(key, emptySet()).orEmpty() + more.map { it.toString() }).apply()
    }

    internal fun copied(context: Context, copy: Uri) {
        copy.lastPathSegment?.toLongOrNull()?.let { remember(context, "copies", listOf(it)) }
    }

    /**
     * Photos that were shrunk, and their copies: the owner chose to keep every one of those takes,
     * so Clean up does not bring them up as a burst again.
     */
    fun settled(context: Context, photos: List<Photo>): Set<Long> {
        val p = prefs(context)
        val asked = p.getStringSet("asked", emptySet()).orEmpty()
        val copies = p.getStringSet("copies", emptySet()).orEmpty()
        if (asked.isEmpty() && copies.isEmpty()) return emptySet()
        return photos.filter { it.id.toString() in asked || it.uri.substringAfterLast('/') in copies }.mapTo(HashSet()) { it.id }
    }

    fun start(context: Context, photos: List<Photo>) {
        val ids = worthwhile(photos).map { it.id }
        remember(context, "asked", photos.map { it.id })
        // WorkManager takes 10 KB of input at most.
        ids.chunked(1_000).forEach { some ->
            val request = OneTimeWorkRequestBuilder<PhotoShrinkWorker>().setInputData(workDataOf(PhotoShrinkWorker.IDS to some.toLongArray())).build()
            WorkManager.getInstance(context).enqueueUniqueWork(PhotoShrinkWorker.WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }

    /** Saves [photo] again, smaller, beside it. False when a copy would not be clearly smaller or not look the same. */
    internal fun shrink(context: Context, photo: Photo, saving: (Uri) -> Unit): Boolean {
        val resolver = context.contentResolver
        val uri = photo.uri.toUri()
        val bitmap =
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                check(info.size.width.toLong() * info.size.height <= MAX_PIXELS) { "Too large to hold in memory" }
                // The writer takes the numbers as they are, for sRGB: wider colours are brought into it first.
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        val tmp = File(context.cacheDir, "photo-${photo.id}.heic")
        try {
            val exif = PhotoCopies.exifBlock(context, uri)
            // How a quality number turns into a size differs per phone: step down until it is worth it.
            for (quality in listOf(80, 65, 50)) {
                tmp.delete()
                write(bitmap, tmp, quality, exif)
                if (tmp.length() in 1..(photo.bytes * WORTH).toLong()) break
            }
            if (tmp.length() !in 1..(photo.bytes * WORTH).toLong() || !looksSame(bitmap, tmp)) return false
            val copy = PhotoCopies.publish(context, photo, tmp, copyName(photo.name), "image/heic", saving) ?: error("could not be saved")
            Replacements.record(context, photo.id, photo.uri, copy, photo.bytes - tmp.length(), Replacements.PHOTO, originalBytes = photo.bytes, copyBytes = tmp.length())
            copied(context, copy)
            return true
        } finally {
            bitmap.recycle()
            tmp.delete()
        }
    }

    private fun write(bitmap: Bitmap, file: File, quality: Int, exif: ByteArray?) {
        HeifWriter.Builder(file.path, bitmap.width, bitmap.height, HeifWriter.INPUT_MODE_BITMAP).setQuality(quality).setMaxImages(1).build().use { w ->
            w.start()
            w.addBitmap(bitmap)
            if (exif != null) w.addExifData(0, exif, 0, exif.size)
            w.stop(60_000)
        }
    }

    /** An encoder can fail without saying so: the copy is read back and held against the original. */
    private fun looksSame(original: Bitmap, copy: File): Boolean {
        val size = original.width to original.height
        val scale = minOf(1.0, 1024.0 / max(size.first, size.second))
        val w = (size.first * scale).toInt().coerceAtLeast(1)
        val h = (size.second * scale).toInt().coerceAtLeast(1)
        var whole = false
        val read =
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(copy)) { decoder, info, _ ->
                whole = info.size.width == size.first && info.size.height == size.second
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                decoder.setTargetSize(w, h)
            }
        val small = Bitmap.createScaledBitmap(original, w, h, true)
        val a = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }
        val b = IntArray(w * h).also { read.getPixels(it, 0, w, 0, 0, w, h) }
        if (small !== original) small.recycle()
        read.recycle()
        return whole && difference(a, b) <= 6.0
    }

    /** Mean difference of the colours of two pictures, 0 to 255. */
    internal fun difference(a: IntArray, b: IntArray): Double {
        if (a.size != b.size || a.isEmpty()) return 255.0
        var off = 0L
        for (i in a.indices) for (shift in intArrayOf(0, 8, 16)) off += abs((a[i] shr shift and 255) - (b[i] shr shift and 255))
        return off / (a.size * 3.0)
    }
}

/** Saving a new version of a photo beside it, with its date, place and camera. */
internal object PhotoCopies {
    private val COPIED =
        listOf(
            ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_DIGITIZED, ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
            ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
            ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF, ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
            ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        )

    /** The details of the photo at [uri]. Its place too, which Android leaves out unless asked for the file as it is. */
    private fun details(context: Context, uri: Uri): ExifInterface? {
        val resolver = context.contentResolver
        fun read(u: Uri) = resolver.openInputStream(u)?.use { ExifInterface(it) }
        val whole = if (Build.VERSION.SDK_INT >= 29 && uri.authority == MediaStore.AUTHORITY) runCatching { read(MediaStore.setRequireOriginal(uri)) }.getOrNull() else null
        return whole ?: runCatching { read(uri) }.getOrNull()
    }

    /** Writes the details of the photo at [from] into the JPEG [to], whose pixels are upright already. */
    fun copyDetails(context: Context, from: Uri, to: File) {
        val source = details(context, from)
        val target = ExifInterface(to)
        if (source != null) COPIED.forEach { tag -> source.getAttribute(tag)?.let { target.setAttribute(tag, it) } }
        target.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
        target.saveAttributes()
    }

    /** The same details as the block HEIC files hold, beginning with "Exif": written by way of a tiny JPEG. */
    fun exifBlock(context: Context, from: Uri): ByteArray? =
        runCatching {
            val tmp = File.createTempFile("exif", ".jpg", context.cacheDir)
            try {
                val dot = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                tmp.outputStream().use { dot.compress(Bitmap.CompressFormat.JPEG, 80, it) }
                copyDetails(context, from, tmp)
                exifOf(tmp.readBytes())
            } finally {
                tmp.delete()
            }
        }.getOrNull()

    /** The Exif block of a JPEG, from "Exif" on. */
    internal fun exifOf(jpeg: ByteArray): ByteArray? {
        var i = 2
        while (i + 10 <= jpeg.size && jpeg[i] == 0xFF.toByte()) {
            val marker = jpeg[i + 1].toInt() and 255
            val length = (jpeg[i + 2].toInt() and 255 shl 8) or (jpeg[i + 3].toInt() and 255)
            if (marker == 0xDA || i + 2 + length > jpeg.size) return null
            if (marker == 0xE1 && String(jpeg, i + 4, 4, Charsets.US_ASCII) == "Exif") return jpeg.copyOfRange(i + 4, i + 2 + length)
            i += 2 + length
        }
        return null
    }

    fun publish(context: Context, original: Photo, file: File, name: String, type: String, saving: (Uri) -> Unit): Uri? {
        val resolver = context.contentResolver
        val collection =
            if (Build.VERSION.SDK_INT >= 29) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val folders = listOf(original.relativePath, "Pictures/Selects/").filter { it.startsWith("DCIM/") || it.startsWith("Pictures/") }.distinct()
        for (folder in folders) {
            val values =
                android.content.ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, type)
                    if (original.taken > 0) put(MediaStore.Images.Media.DATE_TAKEN, original.taken)
                    GallerySave.place(this, folder)
                }
            val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: continue
            saving(uri)
            val ok =
                runCatching {
                        resolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } } ?: error("no stream")
                        GallerySave.finish(context, uri, GalleryDates.of(context, original.uri.toUri()))
                    }
                    .isSuccess
            if (ok) return uri
            runCatching { resolver.delete(uri, null, null) }
        }
        return null
    }
}

/** Makes the smaller copies, one photo at a time. Originals go only when the owner says, from "Smaller copies". */
class PhotoShrinkWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ids = inputData.getLongArray(IDS)?.toList().orEmpty()
        if (ids.isEmpty()) return Result.success()
        val title = "Shrinking photos"
        val foreground = begin(title, 0, ids.size, Work.VIDEO_NOTIFICATION)
        val photos = withContext(Dispatchers.IO) { PhotoStore(applicationContext).use { it.photosById(ids) } }
        val log =
            withContext(Dispatchers.IO) {
                applicationContext.cacheDir.listFiles { f -> f.name.startsWith("photo-") && f.name.endsWith(".heic") }?.forEach { it.delete() }
                JobLog(applicationContext, WORK, id.toString())
            }
        var done = 0
        for (p in photos) {
            if (isStopped) {
                log.paused()
                throw CancellationException("stopped")
            }
            if (!log.finished(p.id)) {
                // Started several times and never ended: it may be what stops the app.
                if (!log.begin(p.id)) log.end(p.id, LEFT)
                else {
                    val ok =
                        withContext(Dispatchers.IO) {
                            try {
                                PhotoShrink.shrink(applicationContext, p, log::saving)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Throwable) {
                                Log.w("SelectsShrink", "${p.name}: ${error.message}")
                                false
                            }
                        }
                    log.end(p.id, if (ok) null else LEFT)
                }
            }
            done++
            report(foreground, title, done, ids.size, Work.VIDEO_NOTIFICATION)
            setProgress(workDataOf(VideoShrinkWorker.DONE to done, VideoShrinkWorker.TOTAL to ids.size))
            // The owner waits for this: it stops only when the phone is hot.
            if (done < photos.size) restReporting(foreground, title, done, ids.size, 0, stop = { isStopped }, notification = Work.VIDEO_NOTIFICATION)
        }
        val left = log.count(LEFT)
        log.close()
        return Result.success(workDataOf(LEFT to left))
    }

    companion object {
        const val WORK = "photo-shrink"
        const val IDS = "ids"
        /** How many stay as they are: a copy would not have been smaller, or could not be made. */
        const val LEFT = "left"
    }
}
