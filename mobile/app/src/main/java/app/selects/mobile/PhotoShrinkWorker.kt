package app.selects.mobile

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.selects.mobile.work.JobLog
import app.selects.mobile.work.Work
import app.selects.mobile.work.begin
import app.selects.mobile.work.report
import app.selects.mobile.work.restReporting
import app.selects.mobile.db.PhotoStore
import app.selects.mobile.media.PhotoShrink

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
