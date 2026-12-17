package app.selects.mobile

import android.content.Context
import android.os.Build
import android.util.Log
import android.util.Size
import androidx.core.net.toUri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.selects.mobile.ml.SmartsStore
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.selects.mobile.work.Work
import app.selects.mobile.work.begin
import app.selects.mobile.work.report
import app.selects.mobile.work.restReporting
import app.selects.mobile.db.PhotoStore
import app.selects.mobile.db.TextStore
import app.selects.mobile.gallery.AlbumSource
import app.selects.mobile.gallery.AlbumSources

/**
 * Reads the text in photos of information with ML Kit's on-device recogniser (about a tenth of a
 * second each): photos tagged as screens, tickets, receipts, documents and the like, and the
 * Screenshots folder. Clean up uses it for "Done its job" and "Sensitive"; search finds words in it.
 */
class TextWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            if (Work.paused(applicationContext)) return@withContext Result.success()
            val todo =
                PhotoStore(applicationContext).use { store ->
                    val texts = TextStore(applicationContext).use { it.readIds() }
                    val texty = HashSet<Long>()
                    SmartsStore(store).eachTags { id, tags -> if (TEXTY.any { (tags[it] ?: 0f) >= 0.5f }) texty += id }
                    store.catalog().filter { p ->
                        p.source == "gallery" && p.id !in texts && (p.id in texty || AlbumSources.classify(p) == AlbumSource.SCREENSHOTS)
                    }
                }
            if (todo.isEmpty()) return@withContext Result.success()
            val title = "Reading text in screenshots"
            val foreground = begin(title, 0, todo.size, Work.TEXT_NOTIFICATION)
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            try {
                TextStore(applicationContext).use { texts ->
                    todo.forEachIndexed { i, p ->
                        if (isStopped || Work.paused(applicationContext)) return@withContext Result.success()
                        val began = System.currentTimeMillis()
                        val text =
                            runCatching {
                                    val bitmap =
                                        if (Build.VERSION.SDK_INT >= 29) applicationContext.contentResolver.loadThumbnail(p.uri.toUri(), Size(1600, 1600), null)
                                        else error("old Android")
                                    try {
                                        Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0))).text
                                    } finally {
                                        bitmap.recycle()
                                    }
                                }
                                .onFailure { Log.w("SelectsText", "${p.name}: ${it.message}") }
                                .getOrDefault("")
                        texts.save(p.id, text)
                        if (i % 20 == 0 || i == todo.lastIndex) report(foreground, title, i + 1, todo.size, Work.TEXT_NOTIFICATION)
                        if (i < todo.lastIndex) restReporting(foreground, title, i + 1, todo.size, System.currentTimeMillis() - began, notification = Work.TEXT_NOTIFICATION)
                    }
                }
            } finally {
                recognizer.close()
            }
            Result.success()
        }

    companion object {
        const val WORK = "photo-text"
        /** Content tags that mean "a photo of information": worth reading. */
        val TEXTY = listOf("screen", "chatshot", "document", "receipt", "ticket", "menu", "qr", "payment", "idcard", "whiteboard", "sign", "map")

        fun start(context: Context) {
            if (Work.paused(context)) return
            val request = OneTimeWorkRequestBuilder<TextWorker>().setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request)
        }
    }
}
