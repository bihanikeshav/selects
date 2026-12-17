package app.selects.mobile

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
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

/** Text read from photos of information (screens, tickets, receipts, documents), by photo id. */
class TextStore(context: Context) : Store(context, "texts.db", 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE texts (photo_id INTEGER PRIMARY KEY, text TEXT NOT NULL, read_at INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun save(id: Long, text: String) {
        writableDatabase.insertWithOnConflict(
            "texts",
            null,
            ContentValues().apply {
                put("photo_id", id)
                put("text", text)
                put("read_at", System.currentTimeMillis())
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun readIds(): Set<Long> = readableDatabase.rawQuery("SELECT photo_id FROM texts", null).use { c -> HashSet<Long>().apply { while (c.moveToNext()) add(c.getLong(0)) } }

    /** Every photo with text in it (empty text is skipped). A few MB at most. */
    fun all(): Map<Long, String> =
        readableDatabase.rawQuery("SELECT photo_id, text FROM texts WHERE length(text) > 0", null).use { c ->
            HashMap<Long, String>().apply { while (c.moveToNext()) put(c.getLong(0), c.getString(1)) }
        }

    fun text(id: Long): String? =
        readableDatabase.rawQuery("SELECT text FROM texts WHERE photo_id = ?", arrayOf(id.toString())).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    /** Photos whose text contains every word of [query], newest read first. */
    fun search(query: String, limit: Int = 200): List<Long> {
        val words = query.trim().split(Regex("\\s+")).filter { it.length >= 2 }.take(5)
        if (words.isEmpty()) return emptyList()
        val where = words.joinToString(" AND ") { "text LIKE ? ESCAPE '\\'" }
        val args = words.map { "%" + it.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%" }.toTypedArray()
        return readableDatabase.rawQuery("SELECT photo_id FROM texts WHERE $where ORDER BY read_at DESC LIMIT $limit", args).use { c ->
            ArrayList<Long>().apply { while (c.moveToNext()) add(c.getLong(0)) }
        }
    }
}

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
