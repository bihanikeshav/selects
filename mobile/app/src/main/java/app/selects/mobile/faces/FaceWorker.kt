package app.selects.mobile.faces

import android.content.Context
import android.database.DatabaseUtils
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.Log
import android.util.Size
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.selects.mobile.begin
import app.selects.mobile.report
import app.selects.mobile.Folders
import app.selects.mobile.Heat
import app.selects.mobile.MediaAccess
import app.selects.mobile.PhotoStore
import app.selects.mobile.SmallCopy
import app.selects.mobile.Work
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext

/**
 * Finds faces in tracked gallery photos and groups them into people.
 *
 * Reads each photo once (again only when its file changes) through [FacePipeline]: the cached
 * 512 px thumbnail, and a 2048 px preview only for photos with small faces (about a third of trip
 * photos). Previews are decoded
 * on two threads ahead of one inference thread; models load once per run. Faces are saved per batch; people are updated every few hundred photos and refined
 * at the end, so the People list fills in while the pass runs. Stops when paused; waits for the
 * charger when the owner asked for that (a constraint set by [Faces.start]).
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FaceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private class Pending(val id: Long, val uri: String, val modified: Long, val aspect: Double)

    /** A decoded photo; [found] and [foundLong] carry the thumbnail's faces into the sharper pass. */
    private class Prepared(
        val photo: Pending,
        val bitmap: Bitmap?,
        val decodeNs: Long,
        val found: List<Detection>? = null,
        val foundLong: Int = 0,
    ) {
        val detail: Boolean
            get() = found != null
    }

    /** Focus is judged on faces, so it is measured once they are found. */
    override suspend fun doWork(): Result =
        run {
            Faces.reading.incrementAndGet()
            try { find() } finally { Faces.reading.decrementAndGet() }
        }.also {
            // Focus, light and the photo models waited for this pass: one heavy job at a time.
            if (it != Result.retry()) {
                app.selects.mobile.LookWorker.start(applicationContext)
                // Queued after the pass that stood aside, which may not have ended yet.
                if (Faces.takeSmartsWaiting(applicationContext)) app.selects.mobile.Work.smarts(applicationContext, after = true)
            }
        }

    private suspend fun find(): Result =
        withContext(Dispatchers.IO) {
            val context = applicationContext
            if (Work.paused(context)) return@withContext Result.success()
            val installed = FaceModels.installed(context)
            if (FaceModels.DETECT !in installed || FaceModels.EMBED !in installed) return@withContext Result.success()
            app.selects.mobile.ml.ChipFiles.fetch(context)
            val photos = PhotoStore(context).use { store -> library(store) }
            FaceStore(context).use { faces ->
                // Photos that left the library are forgotten. Changed files are read again below, and
                // keep who is in them: the date alone may have changed.
                val present = PhotoStore(context).use { store -> library(store, waiting = true) }.mapTo(HashSet()) { it.id }
                val stale = faces.done().keys.filter { it !in present }
                if (stale.isNotEmpty()) faces.forget(stale)
                // Earlier versions read many faces from pictures too small for them: once more, sharper.
                if (faces.meta(CLOSER_KEY) == null) {
                    // Grouped first: most of them find their person without being read again.
                    if (outdated(faces)) cluster(faces, refine = true)
                    faces.readAgain(faces.unsurePhotos())
                    faces.setMeta(CLOSER_KEY, "1")
                }
                val done = faces.done()
                val todo = photos.filter { done[it.id] != it.modified && (!inputData.getBoolean(AGAIN, false) || done[it.id] == -1L) }
                if (todo.isEmpty()) {
                    if (stale.isNotEmpty() || outdated(faces)) cluster(faces, refine = true)
                    return@withContext Result.success()
                }

                val title = "Finding people"
                val foreground = begin(title, 0, todo.size, Faces.NOTIFICATION)
                val deadline = if (foreground) Long.MAX_VALUE else System.currentTimeMillis() + 540_000
                val pipeline = FacePipeline.open(context, installed) ?: return@withContext Result.success()
                val inferExecutor = Executors.newSingleThreadExecutor(app.selects.mobile.Gentle.threads("faces-infer"))
                val inferThread = inferExecutor.asCoroutineDispatcher()
                var decodeNs = 0L
                val started = System.nanoTime()
                var processed = 0
                var sinceCluster = 0
                var lastUpdate = 0L
                try {
                    for (batch in todo.chunked(BATCH)) {
                        coroutineContext.ensureActive()
                        if (Work.paused(context)) break
                        if (System.currentTimeMillis() > deadline) {
                            cluster(faces, refine = false)
                            return@withContext Result.retry()
                        }
                        val began = System.currentTimeMillis()
                        val (rows, ns) = runBatch(batch, pipeline, inferThread)
                        decodeNs += ns
                        faces.save(rows)
                        processed += batch.size
                        sinceCluster += batch.size
                        if (sinceCluster >= CLUSTER_EVERY) {
                            cluster(faces, refine = false)
                            sinceCluster = 0
                        }
                        if (System.currentTimeMillis() - lastUpdate > 700) {
                            report(foreground, title, processed, todo.size, Faces.NOTIFICATION)
                            lastUpdate = System.currentTimeMillis()
                        }
                        Heat.rest(context, System.currentTimeMillis() - began, deadline) { hot -> report(foreground, if (hot) Heat.WAITING else title, processed, todo.size, Faces.NOTIFICATION) }
                    }
                    val t = System.nanoTime()
                    cluster(faces, refine = true)
                    val clusterMs = (System.nanoTime() - t) / 1e6
                    logRun(context, processed, (System.nanoTime() - started), decodeNs, clusterMs, pipeline, faces)
                    Result.success()
                } finally {
                    inferThread.close()
                    // A stopped job can leave a photo mid-inference: let the NPU finish it before
                    // the models are freed under it.
                    inferExecutor.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS)
                    pipeline.close()
                }
            }
        }

    /** Tracked gallery photos whose regular analysis finished, newest first; [waiting]: also those still to be analysed. */
    private fun library(store: PhotoStore, waiting: Boolean = false): List<Pending> {
        val folders = Folders.tracked(applicationContext) ?: Folders.defaults(store.catalog())
        if (folders.isEmpty()) return emptyList()
        val inFolders = "AND album_id IN (" + folders.joinToString(",") { DatabaseUtils.sqlEscapeString(it) } + ")"
        return store.readableDatabase
            .rawQuery(
                "SELECT id,uri,modified,aspect FROM photos WHERE present=1 AND source='gallery' ${if (waiting) "" else "AND status='ready'"} $inFolders ORDER BY taken DESC,id DESC",
                null,
            )
            .use { c ->
                val list = ArrayList<Pending>(c.count)
                while (c.moveToNext()) list += Pending(c.getLong(0), c.getString(1), c.getLong(2), c.getDouble(3))
                list
            }
    }

    /**
     * Reads a batch: Android's cached thumbnail first (a few ms). Only photos whose thumbnail shows
     * faces too small to identify well are decoded again at 2048 px (about 0.5 s for a 12 MP HEIC),
     * on the decode threads, so the inference thread never waits on a slow decode.
     */
    private suspend fun runBatch(
        batch: List<Pending>,
        pipeline: FacePipeline,
        inferThread: kotlinx.coroutines.CoroutineDispatcher,
    ): Pair<List<PhotoFaces>, Long> = coroutineScope {
        val ready = Channel<Prepared>(Channel.UNLIMITED)
        // Bounds decoded previews held in memory (up to 12 MB each at 2048 px).
        // While the owner is using the app: one photo at a time, low priority, with a pause.
        val gentle = app.selects.mobile.Gentle.appVisible(applicationContext)
        val permits = Semaphore(if (gentle) 1 else AHEAD)
        val decode = Dispatchers.IO.limitedParallelism(if (gentle) 1 else DECODERS)
        fun load(photo: Pending, found: List<Detection>? = null, foundLong: Int = 0) =
            launch(decode) {
                permits.acquire()
                val t = System.nanoTime()
                // A photo whose small copy is only the tiny one from inside the file is read once, sharp.
                var sharp = false
                val bitmap =
                    try {
                        if (found != null) preview(applicationContext, photo.uri.toUri())
                        else firstLook(applicationContext, photo.uri.toUri(), photo.aspect).also { sharp = it.second }.first
                    } catch (error: kotlinx.coroutines.CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Log.w(TAG, "Could not read ${photo.uri}: ${error.message}")
                        null
                    }
                if (sharp) ready.send(Prepared(photo, bitmap, System.nanoTime() - t, emptyList(), 1))
                else ready.send(Prepared(photo, bitmap, System.nanoTime() - t, found, foundLong))
            }
        batch.forEach { load(it) }
        val rows = ArrayList<PhotoFaces>(batch.size)
        var decodeNs = 0L
        withContext(inferThread) {
            while (rows.size < batch.size) {
                val item = ready.receive()
                try {
                    decodeNs += item.decodeNs
                    val bitmap = item.bitmap
                    if (bitmap == null) {
                        rows += PhotoFaces(item.photo.id, item.photo.modified, emptyList(), failed = true)
                        continue
                    }
                    if (!item.detail && !SmallCopy.sameShape(bitmap.width, bitmap.height, item.photo.aspect)) {
                        // This small copy is cut or has bars: a place in it is another place in the photo.
                        pipeline.stats.sharper++
                        load(item.photo, emptyList(), 1)
                        continue
                    }
                    var thumbFaces: List<Detection>? = null
                    val result = runCatching {
                        // Found again in the sharper picture: eyes and mouth are placed better, and the crop with them.
                        // A face only the thumbnail showed is kept.
                        val now = pipeline.detect(bitmap)
                        val found = now + item.found.orEmpty().map { it.scaled(max(bitmap.width, bitmap.height).toFloat() / item.foundLong) }.filter { old -> now.none { it.overlaps(old) } }
                        if (!item.detail && pipeline.needsDetail(bitmap, found)) {
                            thumbFaces = found
                            null
                        } else pipeline.faces(bitmap, found)
                    }
                    val faces = result.getOrNull()
                    when {
                        result.isFailure -> {
                            Log.w(TAG, "Faces failed on ${item.photo.id}: ${result.exceptionOrNull()?.message}")
                            rows += PhotoFaces(item.photo.id, item.photo.modified, emptyList(), failed = true)
                        }
                        faces == null -> {
                            pipeline.stats.sharper++
                            load(item.photo, thumbFaces, max(bitmap.width, bitmap.height))
                        }
                        else -> rows += PhotoFaces(item.photo.id, item.photo.modified, faces)
                    }
                } finally {
                    item.bitmap?.recycle()
                    permits.release()
                }
            }
        }
        rows to decodeNs
    }

    private fun logRun(context: Context, photos: Int, wallNs: Long, decodeNs: Long, clusterMs: Double, pipeline: FacePipeline, store: FaceStore) {
        if (photos == 0) return
        val s = pipeline.stats
        val faces = s.faces.coerceAtLeast(1)
        val line =
            "photos=$photos faces=${s.faces} people=${store.people().size} sharper=${s.sharper} wall=%.1fms/photo decode=%.1fms/photo(%d threads) detect=%.1fms/photo embed=%.2fms/face attrib=%.2fms/face cluster=%.0fms %s".format(
                wallNs / 1e6 / photos, decodeNs / 1e6 / photos, DECODERS, s.detectNs / 1e6 / photos,
                s.embedNs / 1e6 / faces, s.attribNs / 1e6 / faces, clusterMs, pipeline.describe(),
            )
        Log.i(TAG, line)
        context.getSharedPreferences("faces", 0).edit().putString("last_run", line).putLong("last_run_at", System.currentTimeMillis()).apply()
    }

    companion object {
        /** Only the photos marked to be read again. */
        const val AGAIN = "again"

        const val TAG = "SelectsFaces"
        const val PREVIEW = FacePipeline.DETAIL_PREVIEW

        /** Android keeps thumbnails of this size cached: a few ms to load. */
        const val THUMBNAIL = 512
        const val BATCH = 32
        const val DECODERS = 2
        const val AHEAD = 4
        const val CLUSTER_EVERY = 400

        /** Faces at least this big (px in a 1024 preview), confident and frontal shape people. */
        const val GOOD_PX = 40
        const val GOOD_SCORE = 0.7f
        const val GOOD_YAW = 0.6f

        /** Faces this big, and good, show for certain what somebody looks like. */
        const val CLEAR_PX = 60

        /** Smaller or less certain faces are not grouped at all. */
        const val WEAK_PX = 24
        const val WEAK_SCORE = 0.6f

        /** Bump when the grouping changes: existing faces are then regrouped once. */
        const val CLUSTER_VERSION = 7
        private const val CLUSTER_KEY = "cluster_version"
        private const val CLOSER_KEY = "read_closer_2"

        fun good(f: Face) = f.px >= GOOD_PX && f.score >= GOOD_SCORE && f.yaw < GOOD_YAW

        /** Android's cached thumbnail (about 512 px), orientation applied. */
        fun thumbnail(context: Context, uri: Uri): Bitmap = SmallCopy.load(context, uri, THUMBNAIL)

        /**
         * The first picture of a photo, and whether it is already the sharp one. Android's small copy
         * when it is a real one; when it is only the tiny copy from inside the file (or another shape),
         * the photo itself read once at [PREVIEW] px, instead of at [THUMBNAIL] and then again at [PREVIEW].
         */
        fun firstLook(context: Context, uri: Uri, aspect: Double): Pair<Bitmap, Boolean> {
            if (Build.VERSION.SDK_INT >= 29 && MediaAccess.direct(uri)) {
                val quick = runCatching { context.contentResolver.loadThumbnail(uri, Size(THUMBNAIL, THUMBNAIL), null) }.getOrNull()
                if (quick != null && SmallCopy.usable(quick.width, quick.height, THUMBNAIL, aspect)) return quick to false
                quick?.recycle()
                runCatching { SmallCopy.decode(context, uri, PREVIEW) }.getOrNull()?.let { return it to true }
            }
            return thumbnail(context, uri) to false
        }

        /** A preview of about [PREVIEW] px on the longer side, orientation applied. */
        fun preview(context: Context, uri: Uri): Bitmap {
            if (Build.VERSION.SDK_INT >= 29 && MediaAccess.direct(uri)) {
                val thumb = context.contentResolver.loadThumbnail(uri, Size(PREVIEW, PREVIEW), null)
                if (max(thumb.width, thumb.height) >= PREVIEW * 3 / 4) return thumb
                thumb.recycle()
            }
            return SmallCopy.decode(context, uri, PREVIEW)
        }

        /** Runs clustering over every stored face and saves the result. */
        @Synchronized
        fun cluster(store: FaceStore, refine: Boolean) {
            val all = store.clusterFaces()
            // Strangers are many people under one entry: it looks like nobody, and draws nobody in.
            val strangers = store.strangers()
            val people = store.people(all = true).filter { it.id != strangers }.map { ClusterPerson(it.id, it.named || it.isMe || it.kind != null) }
            fun grouped(faces: List<Face>) = clusterInput(faces).filter { strangers == null || it.personId != strangers }
            val input = grouped(all)
            val result = FaceClustering.cluster(input, people, refine).without(store.refused(), all)
            if (result.assignments.isNotEmpty() || result.merges.isNotEmpty()) store.apply(result)
            if (refine) {
                val after = grouped(store.clusterFaces())
                store.saveCentroids(FaceClustering.centroids(after))
                // After the average looks are saved: odd views must not change them.
                store.applySameDay()
                store.setMeta(CLUSTER_KEY, CLUSTER_VERSION.toString())
            }
        }

        /** The owner said some faces are not someone ([refused]: face, person): they never go there by themselves. */
        private fun ClusterResult.without(refused: Set<Pair<Long, Long>>, faces: List<Face>): ClusterResult {
            if (refused.isEmpty()) return this
            val now = faces.associate { it.id to it.personId }
            val kept = HashMap<Long, Long?>()
            for ((face, to) in assignments) if (to == null || (face to to) !in refused) kept[face] = to else if (now[face] != null) kept[face] = null
            return copy(assignments = kept, merges = merges.filter { (keep, drop) -> faces.none { it.personId == drop && (it.id to keep) in refused } })
        }

        /** True when faces were grouped by an older version of the grouping and should be regrouped. */
        fun outdated(store: FaceStore): Boolean = store.meta(CLUSTER_KEY) != CLUSTER_VERSION.toString()

        /**
         * Faces as clustering sees them. Faces close to the "unreadable" direction (the average of
         * the tiniest and least certain detections) are not used: on the owner's library they were
         * blur, backs of heads, shoes and animals that the old grouping turned into "people".
         */
        internal fun clusterInput(all: List<Face>): List<ClusterFace> {
            val clear = all.filter { it.px >= CLEAR_PX && good(it) }.map { it.embedding!! }
            val unreadable = FaceClustering.unreadableDirection(all.filter { it.px < 30 || it.score < WEAK_SCORE }.map { it.embedding!! }, clear)
            return all.map { f ->
                val e = f.embedding!!
                val readable = unreadable == null || FaceClustering.dot(e, unreadable) < FaceClustering.UNREADABLE
                val usable = readable && f.px >= WEAK_PX && f.score >= WEAK_SCORE
                ClusterFace(f.id, f.personId, f.locked, e, usable && good(f), f.photoId, usable, f.px * f.score)
            }
        }
    }
}
