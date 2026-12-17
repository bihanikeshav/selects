package app.selects.mobile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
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
import app.selects.mobile.work.JobLog
import app.selects.mobile.work.Work
import app.selects.mobile.work.begin
import app.selects.mobile.work.report
import app.selects.mobile.db.Photo
import app.selects.mobile.db.PhotoStore
import app.selects.mobile.media.PhotoCopies
import app.selects.mobile.video.Replacements

/**
 * Turns RAW files into JPEGs (quality 95, at most 4080 px long side) next to them, with the date,
 * place and camera copied over. The RAW files themselves go to the trash only when the owner says.
 */
class RawConvertWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ids = inputData.getLongArray(IDS)?.toList().orEmpty()
        if (ids.isEmpty()) return Result.success()
        val title = "Saving RAW photos as JPEG"
        val foreground = begin(title, 0, ids.size, Work.VIDEO_NOTIFICATION)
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
            report(foreground, title, done, ids.size, Work.VIDEO_NOTIFICATION)
        }
        log.close()
        return Result.success()
    }

    companion object {
        const val WORK = "raw-convert"
        const val IDS = "ids"
        private const val LONG_SIDE = 4080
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
                runCatching { PhotoCopies.copyDetails(context, uri, tmp) }
                val copy = PhotoCopies.publish(context, raw, tmp, raw.name.substringBeforeLast('.') + ".jpg", "image/jpeg", saving) ?: return
                Replacements.record(context, raw.id, raw.uri, copy, raw.bytes - tmp.length(), Replacements.RAW, originalBytes = raw.bytes, copyBytes = tmp.length())
            } finally {
                tmp.delete()
            }
        }
    }
}
