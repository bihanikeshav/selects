package app.selects.mobile

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.core.net.toUri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.selects.mobile.faces.Face
import app.selects.mobile.faces.FaceStore
import app.selects.mobile.faces.FaceWorker
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Measures focus, shake and exposure ([Looks]) in every tracked photo, once. Runs after the faces
 * are found, because the main face decides. Needs no model.
 */
class LookWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            val context = applicationContext
            if (Work.paused(context)) return@withContext Result.success()
            // Faces are measured once found: the face pass starts this again when it is done.
            if (app.selects.mobile.faces.Faces.running(context)) return@withContext Result.success()
            PhotoStore(context).use { store ->
                FaceStore(context).use { faces ->
                    val looks = LookStore(store)
                    val todo = looks.missing(Folders.tracked(context) ?: Folders.defaults(store.catalog())) { faces.readVersions(it) }
                    if (todo.isEmpty()) return@withContext Result.success()
                    val title = "Checking focus and light"
                    val foreground = begin(title, 0, todo.size, Work.LOOK_NOTIFICATION)
                    val deadline = if (foreground) Long.MAX_VALUE else System.currentTimeMillis() + 540_000
                    val pool = Executors.newFixedThreadPool(THREADS, Gentle.threads("looks"))
                    var done = 0
                    try {
                        pool.asCoroutineDispatcher().let { threads ->
                            while (done < todo.size) {
                                ensureActive()
                                if (Work.paused(context)) break
                                // Out of time: the rest is queued after this pass, under the charger rule as it is now.
                                if (System.currentTimeMillis() > deadline) return@withContext Result.success().also { start(context) }
                                // One at a time while the app is on the screen.
                                val some = todo.subList(done, minOf(todo.size, done + if (Gentle.appVisible(context)) 1 else THREADS * 4))
                                val began = System.currentTimeMillis()
                                val known = faces.readVersions(some.map { it.id })
                                val boxes = faces.faces(some.map { it.id })
                                looks.save(coroutineScope { some.map { t -> 
                                    async(threads) {
                                        // Faces found in an older version of the file are somewhere else now.
                                        val current = known[t.id] == t.modified
                                        measure(context, t, if (current) boxes[t.id].orEmpty() else emptyList(), current)
                                    }
                                 }.awaitAll() })
                                done += some.size
                                if (done / 20 != (done - some.size) / 20 || done == todo.size) report(foreground, title, done, todo.size, Work.LOOK_NOTIFICATION)
                                Heat.rest(context, System.currentTimeMillis() - began, deadline) { hot -> report(foreground, if (hot) Heat.WAITING else title, done, todo.size, Work.LOOK_NOTIFICATION) }
                            }
                        }
                    } finally {
                        pool.shutdown()
                    }
                    Result.success()
                }
            }
        }

    companion object {
        const val WORK = "selects-looks"
        private const val TAG = "SelectsLooks"
        private const val THREADS = 3

        fun start(context: Context) {
            if (Work.paused(context)) return
            WorkManager.getInstance(context)
                .enqueueUniqueWork(
                    WORK,
                    // Photos found while a pass runs get a pass of their own after it.
                    ExistingWorkPolicy.APPEND_OR_REPLACE,
                    OneTimeWorkRequestBuilder<LookWorker>().setConstraints(Constraints.Builder().setRequiresCharging(AppSettings.chargingOnly(context)).build()).build(),
                )
        }

        internal fun measure(context: Context, task: LookTask, faces: List<Face>, facesRead: Boolean): LookRow {
            val found =
                runCatching {
                    val preview = FaceWorker.preview(context, task.uri.toUri())
                    val bitmap = if (preview.config == Bitmap.Config.ARGB_8888) preview else preview.copy(Bitmap.Config.ARGB_8888, false).also { preview.recycle() }
                    try {
                        val pixels = IntArray(bitmap.width * bitmap.height)
                        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        val small = Bitmap.createScaledBitmap(bitmap, maxOf(3, bitmap.width * TILT / maxOf(bitmap.width, bitmap.height)), maxOf(3, bitmap.height * TILT / maxOf(bitmap.width, bitmap.height)), true)
                        val few = IntArray(small.width * small.height)
                        small.getPixels(few, 0, small.width, 0, 0, small.width, small.height)
                        val look = Looks.of(Gray.of(bitmap.width, bitmap.height, pixels), faces.filter { it.score >= SURE }.map { FaceBoxOf(it.x, it.y, it.w, it.h) })
                        look to Horizon.degrees(small.width, small.height, few)
                    } finally {
                        bitmap.recycle()
                    }
                }.onFailure { Log.w(TAG, "Could not measure ${task.uri}: ${it.message}") }.getOrNull()
            return LookRow(task.id, task.modified, found?.first, found?.second, facesRead)
        }

        /** A less certain face may be a pattern on a wall. */
        private const val SURE = 0.65f
        private const val TILT = 256
    }
}
