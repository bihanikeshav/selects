package app.selects.mobile.ml

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.selects.mobile.begin
import app.selects.mobile.report
import app.selects.mobile.Folders
import app.selects.mobile.Heat
import app.selects.mobile.PhotoStore
import app.selects.mobile.Work
import app.selects.mobile.tryForeground
import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext

/**
 * Reads every tracked gallery photo once with the on-device models: TOPIQ technical quality and
 * aesthetics, a SigLIP 2 embedding, and zero-shot tags from that embedding.
 *
 * One 512 px MediaStore thumbnail per photo feeds all three image models. Thumbnails are decoded
 * on four threads ahead of a single inference thread (the NPU runs one model at a time). Models
 * load once per run. A model that is missing or will not open leaves its field empty and the rest
 * still run; the photo is read again for that field once the model is available.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SmartsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private class Prepared(val photo: PendingPhoto, val inputs: Map<InputSpec, FloatArray>?, val decodeNs: Long, val buffers: Buffers)

    /** One photo's model inputs, reused across photos so a long run does not churn memory. */
    private class Buffers(specs: List<InputSpec>) {
        val inputs: Map<InputSpec, FloatArray> = specs.associateWith { FloatArray(3 * it.width * it.height) }
        val argb: Map<InputSpec, IntArray> = specs.associateWith { IntArray(it.width * it.height) }
    }

    private class Loaded(val spec: ModelSpec, val engine: Engine)

    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            val context = applicationContext
            if (Work.paused(context)) return@withContext Result.success()
            // One heavy job at a time: the face pass starts this again when it is done.
            if (app.selects.mobile.faces.Faces.running(context)) {
                app.selects.mobile.faces.Faces.smartsWaiting.set(true)
                return@withContext Result.success()
            }
            PhotoStore(context).use { photos ->
                val smarts = SmartsStore(photos)
                val folders = Folders.tracked(context) ?: Folders.defaults(photos.catalog())
                val models = ModelStore(context)
                val catalog = models.catalog()
                fun installed(id: String) = catalog?.models?.firstOrNull { it.id == id }?.let { Smarts.installedModel(models, it) }
                val imageFiles = Smarts.IMAGE_MODELS.mapNotNull { id -> installed(id) }
                if (imageFiles.isEmpty()) {
                    // Focus and light need no model.
                    app.selects.mobile.faces.Faces.start(context)
                    return@withContext Result.success()
                }
                ChipFiles.fetch(applicationContext)
                val needsAny = SmartNeeds(
                    installed(Smarts.QUALITY) != null,
                    installed(Smarts.AESTHETIC) != null,
                    installed(Smarts.SIGLIP_IMAGE) != null,
                )
                val textInstalled = installed(Smarts.SIGLIP_TEXT)
                val tagsKey = textInstalled?.let { SmartTags.key(it.first.version) }
                val retagPending = tagsKey != null && smarts.retagCandidates(tagsKey, 1).isNotEmpty()
                // Received images (WhatsApp, downloads, screenshots) only need what Clean up uses:
                // the image embedding and its tags, not the quality scores.
                val received = Folders.received(photos.folderPaths(), folders)
                val receivedNeeds = SmartNeeds(false, false, needsAny.embedding)
                val receivedPending = needsAny.embedding && textInstalled != null && smarts.missingCount(received, receivedNeeds) > 0
                if (smarts.missingCount(folders, needsAny) == 0 && !retagPending && !receivedPending) {
                    app.selects.mobile.faces.Faces.start(context)
                    return@withContext Result.success()
                }

                val title = "Reading photos"
                val foreground = begin(title, 0, 0, Work.SMARTS_NOTIFICATION)
                val deadline = if (foreground) Long.MAX_VALUE else System.currentTimeMillis() + 540_000

                // Prompt embeddings first, then the text model is closed again to free memory.
                val prompts: Map<String, List<FloatArray>>? =
                    textInstalled?.let { (spec, file) ->
                        SmartTags.promptEmbeddings(context, spec.version, null, null)
                            ?: runCatching {
                                    val tokenizer = SiglipTokenizer.fromFile(File(file.parentFile, "tokenizer.json"))
                                    Engines.open(context, spec, file).use { engine ->
                                        SmartTags.promptEmbeddings(context, spec.version, engine, tokenizer)
                                    }
                                }
                                .onFailure { Log.w(TAG, "Text model failed: ${it.message}") }
                                .getOrNull()
                    }
                val key = tagsKey.takeIf { prompts != null }
                if (prompts != null && key != null) retag(smarts, prompts, key)

                val loaded = HashMap<String, Loaded>()
                var loadMs = 0.0
                for ((spec, file) in imageFiles) {
                    runCatching { Engines.open(context, spec, file) }
                        .onSuccess {
                            loaded[spec.id] = Loaded(spec, it)
                            loadMs += it.loadMs
                            Log.i(TAG, "${spec.id} ${spec.version} on ${it.accelerator} in %.0f ms".format(it.loadMs))
                        }
                        .onFailure { Log.w(TAG, "${spec.id} failed to open: ${it.message}") }
                }
                val inferExecutor = Executors.newSingleThreadExecutor(background("smarts-infer"))
                val inferThread = inferExecutor.asCoroutineDispatcher()
                val decodeThreads = Executors.newFixedThreadPool(DECODERS, background("smarts-decode")).asCoroutineDispatcher()
                try {
                    if (loaded.isEmpty()) return@withContext Result.success()
                    val needs = SmartNeeds(Smarts.QUALITY in loaded, Smarts.AESTHETIC in loaded, Smarts.SIGLIP_IMAGE in loaded)
                    val total = smarts.missingCount(folders, needs)
                    var done = 0
                    var lastUpdate = 0L
                    val skip = HashSet<Long>()
                    val stats = LongArray(5) // decode, siglip, quality, aesthetic, wall (ns)
                    val started = System.nanoTime()
                    photos.progress(KEY, title, 0, total)
                    while (true) {
                        coroutineContext.ensureActive()
                        if (System.currentTimeMillis() > deadline) return@withContext Result.retry()
                        val batch = smarts.missing(BATCH + skip.size, emptyList(), folders, needs).filter { it.id !in skip }.take(BATCH)
                        if (batch.isEmpty()) break
                        // While the owner is using the app, read gently: one photo at a time with a
                        // pause, so scrolling and swiping keep every frame.
                        val gentle = appVisible(context)
                        val began = System.currentTimeMillis()
                        val rows = runBatch(batch, loaded, prompts, key, inferThread, decodeThreads, gentle, stats)
                        smarts.save(rows)
                        // A photo that could not be read is stored as failed and not picked again;
                        // a model error leaves the field empty, so skip it for the rest of this run.
                        rows.filter { !it.failed && needsMore(it.smart, needs) }.forEach { skip += it.id }
                        done += batch.size
                        if ((done / BATCH) % 10 == 0) {
                            stats[4] = System.nanoTime() - started
                            report(context, loaded, loadMs, done, stats)
                        }
                        if (System.currentTimeMillis() - lastUpdate > 700) {
                            photos.progress(KEY, title, done, maxOf(total, done))
                            report(foreground, title, done, maxOf(total, done), Work.SMARTS_NOTIFICATION)
                            lastUpdate = System.currentTimeMillis()
                        }
                        Heat.rest(context, System.currentTimeMillis() - began, deadline) { hot -> report(foreground, if (hot) Heat.WAITING else title, done, maxOf(total, done), Work.SMARTS_NOTIFICATION) }
                    }
                    stats[4] = System.nanoTime() - started
                    photos.progress(KEY, "Photos read", done, maxOf(total, done), "complete")
                    app.selects.mobile.faces.Faces.start(context)
                    // Then received images, with the image model alone. Kept under its own job key
                    // so the trips screen does not show it as work in progress.
                    val siglip = loaded.filterKeys { it == Smarts.SIGLIP_IMAGE }
                    if (siglip.isNotEmpty() && prompts != null) {
                        val receivedTotal = smarts.missingCount(received, receivedNeeds)
                        var receivedDone = 0
                        val receivedSkip = HashSet<Long>()
                        if (receivedTotal > 0) photos.progress(RECEIVED_KEY, "Checking received images", 0, receivedTotal)
                        while (receivedTotal > 0) {
                            coroutineContext.ensureActive()
                            if (System.currentTimeMillis() > deadline) return@withContext Result.retry()
                            val batch =
                                smarts.missing(BATCH + receivedSkip.size, emptyList(), received, receivedNeeds).filter { it.id !in receivedSkip }.take(BATCH)
                            if (batch.isEmpty()) break
                            val began = System.currentTimeMillis()
                            val rows = runBatch(batch, siglip, prompts, key, inferThread, decodeThreads, appVisible(context), stats)
                            smarts.save(rows)
                            rows.filter { !it.failed && it.smart.embedding == null }.forEach { receivedSkip += it.id }
                            receivedDone += batch.size
                            if (System.currentTimeMillis() - lastUpdate > 700) {
                                photos.progress(RECEIVED_KEY, "Checking received images", receivedDone, maxOf(receivedTotal, receivedDone))
                                report(foreground, "Checking received images", receivedDone, maxOf(receivedTotal, receivedDone), Work.SMARTS_NOTIFICATION)
                                lastUpdate = System.currentTimeMillis()
                            }
                            Heat.rest(context, System.currentTimeMillis() - began, deadline) { hot -> report(foreground, if (hot) Heat.WAITING else "Checking received images", receivedDone, maxOf(receivedTotal, receivedDone), Work.SMARTS_NOTIFICATION) }
                        }
                        if (receivedTotal > 0) photos.progress(RECEIVED_KEY, "Received images checked", receivedDone, maxOf(receivedTotal, receivedDone), "complete")
                    }
                    report(context, loaded, loadMs, done, stats)
                    Result.success()
                } finally {
                    inferThread.close()
                    // A stopped job can leave a photo mid-inference: let the NPU finish it before
                    // the models are freed under it.
                    inferExecutor.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS)
                    decodeThreads.close()
                    loaded.values.forEach { runCatching { it.engine.close() } }
                }
            }
        }

    private fun needsMore(s: Smart, needs: SmartNeeds) =
        (needs.quality && s.quality == null) || (needs.aesthetic && s.aesthetic == null) || (needs.embedding && s.embedding == null)

    private suspend fun runBatch(
        batch: List<PendingPhoto>,
        loaded: Map<String, Loaded>,
        prompts: Map<String, List<FloatArray>>?,
        tagsKey: String?,
        inferThread: kotlinx.coroutines.CoroutineDispatcher,
        decodeThreads: kotlinx.coroutines.CoroutineDispatcher,
        gentle: Boolean,
        stats: LongArray,
    ): List<SmartRow> = coroutineScope {
        val specs = loaded.values.map { it.spec.input }.distinct()
        val ready = Channel<Prepared>(Channel.UNLIMITED)
        // A fixed set of input buffers bounds memory (each TOPIQ input is 2.4 MB) and is reused.
        val ahead = if (gentle) 1 else AHEAD
        val pool = Channel<Buffers>(ahead).also { p -> buffers(specs, ahead).forEach { p.trySend(it) } }
        val decode = decodeThreads.limitedParallelism(if (gentle) 1 else DECODERS)
        batch.forEach { photo ->
            launch(decode) {
                val buffers = pool.receive()
                val t = System.nanoTime()
                val inputs = prepare(photo, specs, buffers)
                ready.send(Prepared(photo, inputs, System.nanoTime() - t, buffers))
            }
        }
        val rows = ArrayList<SmartRow>(batch.size)
        withContext(inferThread) {
            repeat(batch.size) {
                val item = ready.receive()
                try {
                    stats[0] += item.decodeNs
                    val inputs = item.inputs
                    if (inputs == null) rows += SmartRow(item.photo.id, Smart(null, null, null, emptyMap()), null, failed = true)
                    else {
                        fun score(id: String, slot: Int): FloatArray? {
                            val model = loaded[id] ?: return null
                            val t = System.nanoTime()
                            return runCatching { model.engine.run(inputs.getValue(model.spec.input)) }
                                .onFailure { Log.w(TAG, "$id failed on ${item.photo.id}: ${it.message}") }
                                .getOrNull()
                                .also { stats[slot] += System.nanoTime() - t }
                        }
                        val embedding = score(Smarts.SIGLIP_IMAGE, 1)?.let { SmartsStore.unit(it.copyOf()) }
                        val quality = score(Smarts.QUALITY, 2)?.firstOrNull()?.takeIf { it.isFinite() }
                        val aesthetic = score(Smarts.AESTHETIC, 3)?.firstOrNull()?.takeIf { it.isFinite() }
                        val tags = if (embedding != null && prompts != null) SmartTags.tags(embedding, prompts) else emptyMap()
                        rows += SmartRow(item.photo.id, Smart(quality, aesthetic, embedding, tags), tagsKey)
                    }
                } finally {
                    pool.trySend(item.buffers)
                    if (gentle) kotlinx.coroutines.delay(GENTLE_PAUSE_MS)
                }
            }
        }
        rows
    }

    /** One thumbnail, turned into each distinct model input (TOPIQ quality and aesthetics share one). */
    private fun prepare(photo: PendingPhoto, specs: List<InputSpec>, buffers: Buffers): Map<InputSpec, FloatArray>? =
        try {
            val bitmap = thumbnail(photo.uri)
            try {
                specs.associateWith { ImageInput.pixels(bitmap, it, buffers.inputs[it], buffers.argb[it]) }
            } finally {
                bitmap.recycle()
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "Could not read ${photo.uri}: ${error.message}")
            null
        }

    private fun thumbnail(uri: String): Bitmap = app.selects.mobile.SmallCopy.load(applicationContext, uri.toUri(), THUMBNAIL)

    /** Tags from stored embeddings when the prompts or the text model changed: no photo is read. */
    private suspend fun retag(smarts: SmartsStore, prompts: Map<String, List<FloatArray>>, key: String) {
        while (true) {
            coroutineContext.ensureActive()
            val rows = smarts.retagCandidates(key, 500)
            if (rows.isEmpty()) return
            smarts.saveTags(rows.associate { (id, embedding) -> id to SmartTags.tags(embedding, prompts) }, key)
        }
    }

    private fun report(context: Context, loaded: Map<String, Loaded>, loadMs: Double, photos: Int, stats: LongArray) {
        if (photos == 0) return
        fun ms(ns: Long) = ns / 1e6 / photos
        val line =
            "photos=$photos wall=%.1fms/photo decode=%.1fms(cpu, %d threads) siglip=%.1fms quality=%.1fms aesthetic=%.1fms load=%.0fms %s".format(
                ms(stats[4]), ms(stats[0]), DECODERS, ms(stats[1]), ms(stats[2]), ms(stats[3]), loadMs,
                loaded.values.joinToString(",") { "${it.spec.id}:${it.engine.accelerator}" },
            )
        Log.i(TAG, line)
        context.getSharedPreferences("smarts", 0).edit().putString("last_run", line).putLong("last_run_at", System.currentTimeMillis()).apply()
    }

    private var pooled: List<Buffers> = emptyList()

    /** Allocated once per run and kept: the same arrays carry every photo. */
    private fun buffers(specs: List<InputSpec>, count: Int): List<Buffers> {
        if (pooled.size < count || pooled.firstOrNull()?.inputs?.keys != specs.toSet()) pooled = List(count) { Buffers(specs) }
        return pooled.take(count)
    }

    /** Threads that never compete with drawing the screen. */
    private fun background(name: String) = java.util.concurrent.ThreadFactory { task ->
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND + android.os.Process.THREAD_PRIORITY_LESS_FAVORABLE)
            task.run()
        }, name)
    }

    private fun appVisible(context: Context): Boolean {
        val info = android.app.ActivityManager.RunningAppProcessInfo()
        android.app.ActivityManager.getMyMemoryState(info)
        return info.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }

    companion object {
        const val GENTLE_PAUSE_MS = 60L
        const val TAG = "SelectsSmarts"
        const val KEY = "smarts"
        /** Progress of reading received images for Clean up. */
        const val RECEIVED_KEY = "received"
        const val THUMBNAIL = 512
        const val BATCH = 64
        const val DECODERS = 4
        const val AHEAD = 8
    }
}
