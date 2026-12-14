package app.selects.mobile

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Detail, exposure and similarity signals for cleanup and album covers.
 *
 * Reads Android's cached thumbnails rather than decoding full-size originals, four at a time,
 * and saves results in batches. Each photo is analyzed once; only changed files are redone.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AnalysisWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            val deep = Work.deepRequested(applicationContext)
            val title = if (deep) "Deep cleanup: checking photos" else "Checking photos"
            val foreground = begin(title, 0, 0)
            val deadline = if (foreground) Long.MAX_VALUE else System.currentTimeMillis() + 540_000
            val tracked = Folders.tracked(applicationContext).orEmpty()
            val decode = Dispatchers.IO.limitedParallelism(4)
            PhotoStore(applicationContext).use { store ->
                val shapes = if (Build.VERSION.SDK_INT >= 29) runCatching { SmallCopy.shapes(applicationContext) }.getOrDefault(emptyMap()) else emptyMap()
                rightShapes(store, shapes)
                if (!readTinyAgain(store, shapes, deadline, foreground)) return@withContext Result.retry()
                val previous = store.jobs().firstOrNull { it.key == "analysis" }
                val base =
                    if (previous != null && previous.status == "running" && previous.stage == title)
                        previous.done
                    else 0
                val total = base + store.queuedCount()
                var completed = base
                var lastUpdate = 0L
                store.progress("analysis", title, completed, total)
                while (true) {
                    coroutineContext.ensureActive()
                    if (System.currentTimeMillis() > deadline) return@withContext Result.retry()
                    val batch = store.nextQueuedBatch(48, tracked)
                    if (batch.isEmpty()) break
                    val began = System.currentTimeMillis()
                    val results = coroutineScope {
                        batch.map { photo -> async(decode) { photo to analyze(photo, shapes[photo.uri] ?: 0.0) } }.awaitAll()
                    }
                    store.completeBatch(
                        results.mapNotNull { (photo, result) ->
                            result?.let { Triple(photo.id, it.first, it.second) }
                        }
                    )
                    store.failBatch(
                        results.filter { it.second == null }.map { it.first.id },
                        "Could not read this photo.",
                    )
                    completed += batch.size
                    if (System.currentTimeMillis() - lastUpdate > 700) {
                        store.progress("analysis", title, completed, total)
                        report(foreground, title, completed, total)
                        lastUpdate = System.currentTimeMillis()
                    }
                    Heat.rest(applicationContext, System.currentTimeMillis() - began, deadline) { hot -> report(foreground, if (hot) Heat.WAITING else title, completed, total) }
                }
                hashSameSizePhotos(store, deadline, foreground)?.let { return@withContext it }
                store.progress("analysis", "Photos checked", completed, total, "complete")
                // On-device models read the checked photos next (no-op without models).
                Work.smarts(applicationContext)
                app.selects.mobile.faces.Faces.again(applicationContext)
                if (deep) {
                    Work.setDeepRequested(applicationContext, false)
                    val suggestions = Cleanup.suggestions(store.catalog())
                    val count = suggestions.sumOf { it.candidates.size }
                    val bytes = suggestions.flatMap { it.candidates }.sumOf { it.bytes }
                    Work.done(
                        applicationContext,
                        "Deep cleanup is ready",
                        if (count == 0) "No duplicates or blurry photos found."
                        else "%,d photos to review, %s".format(count, formatBytes(bytes)),
                    )
                }
                Result.success()
            }
        }

    /** Photos judged by a small copy of another shape are read again, with the faces in them. Once each. */
    private fun rightShapes(store: PhotoStore, shapes: Map<String, Double>) {
        if (shapes.isEmpty()) return
        val prefs = applicationContext.getSharedPreferences("small_copies", Context.MODE_PRIVATE)
        val before = prefs.getStringSet("righted", null).orEmpty()
        val wrong = store.wrongShapes(shapes).filter { it.second !in before }
        if (wrong.isEmpty()) return
        // Faces first: stopped in between, the shapes are still wrong and all of it is done again.
        app.selects.mobile.faces.FaceStore(applicationContext).use { it.readAgain(wrong.map { w -> w.first }) }
        store.rightShapes(wrong)
        prefs.edit().putStringSet("righted", before + wrong.map { it.second }).apply()
    }

    /**
     * Up to 0.3.16 photos were judged, and the faces in them read, by the tiny copy some cameras put
     * inside the file: 250 px wide, at times mirrored. Those photos are read again, once. Names stay.
     * Photos that could not be looked at are tried [TRIES] times. False when the time ran out.
     */
    private suspend fun readTinyAgain(store: PhotoStore, shapes: Map<String, Double>, deadline: Long, foreground: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < 29) return true
        val prefs = applicationContext.getSharedPreferences("small_copies", Context.MODE_PRIVATE)
        val tries = prefs.getInt(TINY_TRIES, 0)
        if (tries >= TRIES) return true
        val failed = prefs.getStringSet(TINY_FAILED, null)
        val photos = store.readPhotos().filter { failed == null || it.second in failed }
        val label = "Checking small copies"
        var began = System.currentTimeMillis()
        val tiny =
            SmallCopy.tiny(applicationContext, photos.map { it.first to it.second }) { done ->
                store.progress("analysis", label, done, photos.size)
                report(foreground, label, done, photos.size)
                Heat.rest(applicationContext, System.currentTimeMillis() - began, deadline) { hot -> report(foreground, if (hot) Heat.WAITING else label, done, photos.size) }
                began = System.currentTimeMillis()
                began <= deadline
            } ?: return false
        val aspects = photos.associate { it.first to it.third }
        if (tiny.found.isNotEmpty()) {
            app.selects.mobile.faces.FaceStore(applicationContext).use { faces -> faces.readAgain(tiny.found.map { it.first }) }
            store.rightShapes(tiny.found.map { (id, uri) -> Triple(id, uri, shapes[uri] ?: aspects.getValue(id)) })
        }
        prefs.edit().putInt(TINY_TRIES, if (tiny.failed.isEmpty()) TRIES else tries + 1).putStringSet(TINY_FAILED, tiny.failed.mapTo(HashSet()) { it.second }).apply()
        return true
    }

    private fun analyze(photo: Photo, aspect: Double): Pair<Quality, VisualSignature>? =
        try {
            // Android's thumbnail cache is far faster than decoding a 50 to 200 megapixel original.
            val bitmap = SmallCopy.load(applicationContext, photo.uri.toUri(), PREVIEW, aspect)
            try {
                PhotoAnalysis.analyze(bitmap)
            } finally {
                bitmap.recycle()
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }

    /**
     * Exact duplicates need byte-identical originals. Only photos sharing a file size are
     * hashed, and hashes are kept until the file changes.
     */
    private suspend fun hashSameSizePhotos(store: PhotoStore, deadline: Long, foreground: Boolean): Result? {
        // Unredacted originals need photo-location access; redacted copies are not identical.
        if (Build.VERSION.SDK_INT >= 29 && !MediaAccess.location(applicationContext)) return null
        val candidates = store.hashCandidates()
        var lastUpdate = 0L
        candidates.forEachIndexed { index, photo ->
            coroutineContext.ensureActive()
            if (System.currentTimeMillis() > deadline) return Result.retry()
            try {
                val uri =
                    if (Build.VERSION.SDK_INT >= 29) MediaStore.setRequireOriginal(photo.uri.toUri())
                    else photo.uri.toUri()
                val digest = MessageDigest.getInstance("SHA-256")
                applicationContext.contentResolver.openInputStream(uri)?.use { stream ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                } ?: throw java.io.IOException("Unavailable")
                val current = MediaAccess.selected(applicationContext, photo.uri.toUri())
                if (current.bytes == photo.bytes && current.modified == photo.modified)
                    store.saveHash(photo.id, digest.digest().joinToString("") { "%02x".format(it) })
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) {
                // Retried on the next run.
            }
            if (System.currentTimeMillis() - lastUpdate > 700 || index == candidates.lastIndex) {
                store.progress("analysis", "Finding exact copies", index + 1, candidates.size)
                report(foreground, "Finding exact copies", index + 1, candidates.size)
                lastUpdate = System.currentTimeMillis()
            }
        }
        return null
    }

    companion object {
        /** Matches the preview size the detail thresholds were calibrated on. */
        const val PREVIEW = 640
        private const val TINY_TRIES = "tiny_tries"
        private const val TINY_FAILED = "tiny_failed"
        private const val TRIES = 3
    }
}

/** Reads pixels from a bounded preview. Never writes to the original. */
internal object PhotoAnalysis {
    fun analyze(bitmap: Bitmap): Pair<Quality, VisualSignature> {
        val software =
            if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false)
            else bitmap
        try {
            val pixels = IntArray(software.width * software.height)
            software.getPixels(pixels, 0, software.width, 0, 0, software.width, software.height)
            return QualityAnalyzer.analyze(software.width, software.height, pixels) to
                VisualFingerprint.create(software.width, software.height, pixels)
        } finally {
            if (software !== bitmap) software.recycle()
        }
    }
}

fun formatBytes(bytes: Long): String =
    when {
        bytes >= 1_073_741_824 -> "%.1f GB".format(bytes / 1_073_741_824.0)
        bytes >= 1_048_576 -> "%.0f MB".format(bytes / 1_048_576.0)
        else -> "${bytes / 1024} KB"
    }
