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
import app.selects.mobile.Gentle
import app.selects.mobile.Heat
import app.selects.mobile.PhotoStore
import app.selects.mobile.Work
import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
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

    /** Accumulated nanoseconds of one run, for its log. */
    private class SmartTimes {
        var decodeNs = 0L
        var siglipNs = 0L
        var qualityNs = 0L
        var aestheticNs = 0L
        var wallNs = 0L
    }

    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            val context = applicationContext
            if (Work.paused(context)) return@withContext Result.success()
            // One heavy job at a time: the face pass starts this again when it is done.
            if (app.selects.mobile.faces.Faces.running(context)) {
                app.selects.mobile.faces.Faces.smartsWait(context)
                // The face pass may have ended before it could see that. Then this pass reads now,
                // unless that pass already took the word and queued one.
                if (app.selects.mobile.faces.Faces.running(context) || !app.selects.mobile.faces.Faces.takeSmartsWaiting(context)) return@withContext Result.success()
            }
            PhotoStore(context).use { photos ->
                val smarts = SmartsStore(photos)
                val folders = Folders.tracked(context) ?: Folders.defaults(photos.catalog())
                val models = ModelStore(context)
                val catalog = models.catalog()
                fun installed(id: String) = models.installedModel(catalog, id)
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

                val prompts = loadPrompts(context, textInstalled)
                val key = tagsKey.takeIf { prompts != null }
                if (prompts != null && key != null) retag(smarts, prompts, key)

                val (loaded, loadMs) = openImageModels(context, imageFiles)
                val inferExecutor = Executors.newSingleThreadExecutor(Gentle.threads("smarts-infer"))
                val inferThread = inferExecutor.asCoroutineDispatcher()
                val decodeThreads = Executors.newFixedThreadPool(DECODERS, Gentle.threads("smarts-decode")).asCoroutineDispatcher()
                try {
                    if (loaded.isEmpty()) return@withContext Result.success()
                    val needs = SmartNeeds(Smarts.QUALITY in loaded, Smarts.AESTHETIC in loaded, Smarts.SIGLIP_IMAGE in loaded)
                    val total = smarts.missingCount(folders, needs)
                    val stats = SmartTimes()
                    val pass = Pass(photos, smarts, prompts, key, inferThread, decodeThreads, foreground, deadline, stats)
                    val started = System.nanoTime()
                    photos.progress(KEY, title, 0, total)
                    val done =
                        readAll(pass, KEY, title, total, folders, needs, loaded) { done ->
                            if ((done / BATCH) % 10 == 0) {
                                stats.wallNs = System.nanoTime() - started
                                logRun(context, loaded, loadMs, done, stats)
                            }
                        } ?: return@withContext Result.retry()
                    stats.wallNs = System.nanoTime() - started
                    photos.progress(KEY, "Photos read", done, maxOf(total, done), "complete")
                    app.selects.mobile.faces.Faces.start(context)
                    // Then received images, with the image model alone. Kept under its own job key
                    // so the trips screen does not show it as work in progress.
                    val siglip = loaded.filterKeys { it == Smarts.SIGLIP_IMAGE }
                    if (siglip.isNotEmpty() && prompts != null) {
                        val receivedTotal = smarts.missingCount(received, receivedNeeds)
                        if (receivedTotal > 0) {
                            photos.progress(RECEIVED_KEY, "Checking received images", 0, receivedTotal)
                            // Only the image model is open, so what is still needed is its embedding.
                            val receivedDone = readAll(pass, RECEIVED_KEY, "Checking received images", receivedTotal, received, receivedNeeds, siglip) ?: return@withContext Result.retry()
                            photos.progress(RECEIVED_KEY, "Received images checked", receivedDone, maxOf(receivedTotal, receivedDone), "complete")
                        }
                    }
                    logRun(context, loaded, loadMs, done, stats)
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

    /** Prompt embeddings, from the file or else from the text model, which is closed again to free memory. */
    private fun loadPrompts(context: Context, text: Pair<ModelSpec, File>?): Map<String, List<FloatArray>>? =
        text?.let { (spec, file) ->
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

    /** The image models that open, by id, and how long that took in all (ms). */
    private fun openImageModels(context: Context, files: List<Pair<ModelSpec, File>>): Pair<HashMap<String, Loaded>, Double> {
        val loaded = HashMap<String, Loaded>()
        var loadMs = 0.0
        for ((spec, file) in files) {
            runCatching { Engines.open(context, spec, file) }
                .onSuccess {
                    loaded[spec.id] = Loaded(spec, it)
                    loadMs += it.loadMs
                    Log.i(TAG, "${spec.id} ${spec.version} on ${it.accelerator} in %.0f ms".format(it.loadMs))
                }
                .onFailure { Log.w(TAG, "${spec.id} failed to open: ${it.message}") }
        }
        return loaded to loadMs
    }

    /** What the gallery pass and the received pass of one run share. */
    private class Pass(
        val photos: PhotoStore,
        val smarts: SmartsStore,
        val prompts: Map<String, List<FloatArray>>?,
        val tagsKey: String?,
        val inferThread: kotlinx.coroutines.CoroutineDispatcher,
        val decodeThreads: kotlinx.coroutines.CoroutineDispatcher,
        val foreground: Boolean,
        val deadline: Long,
        val stats: SmartTimes,
    ) {
        /** When progress was last shown, by either pass. */
        var lastUpdate = 0L
    }

    /**
     * Reads the photos in [folders] that [needs] more from, with [models], in batches until none are
     * left. Progress goes under [key] with [title]; [afterBatch] gets the count so far. The count read,
     * or null when the time ran out.
     */
    private suspend fun readAll(
        pass: Pass,
        key: String,
        title: String,
        total: Int,
        folders: Set<String>,
        needs: SmartNeeds,
        models: Map<String, Loaded>,
        afterBatch: (Int) -> Unit = {},
    ): Int? {
        val context = applicationContext
        var done = 0
        val skip = HashSet<Long>()
        while (true) {
            // This job's own context: inside the worker, a bare coroutineContext is its dispatcher, without the job.
            kotlin.coroutines.coroutineContext.ensureActive()
            if (System.currentTimeMillis() > pass.deadline) return null
            val batch = pass.smarts.missing(BATCH + skip.size, emptyList(), folders, needs).filter { it.id !in skip }.take(BATCH)
            if (batch.isEmpty()) break
            // While the owner is using the app, read gently: one photo at a time with a
            // pause, so scrolling and swiping keep every frame.
            val gentle = Gentle.appVisible(context)
            val began = System.currentTimeMillis()
            val rows = runBatch(batch, models, pass.prompts, pass.tagsKey, pass.inferThread, pass.decodeThreads, gentle, pass.stats)
            pass.smarts.save(rows)
            // A photo that could not be read is stored as failed and not picked again;
            // a model error leaves the field empty, so skip it for the rest of this run.
            rows.filter { !it.failed && needsMore(it.smart, needs) }.forEach { skip += it.id }
            done += batch.size
            afterBatch(done)
            if (System.currentTimeMillis() - pass.lastUpdate > 700) {
                pass.photos.progress(key, title, done, maxOf(total, done))
                report(pass.foreground, title, done, maxOf(total, done), Work.SMARTS_NOTIFICATION)
                pass.lastUpdate = System.currentTimeMillis()
            }
            Heat.rest(context, System.currentTimeMillis() - began, pass.deadline) { hot -> report(pass.foreground, if (hot) Heat.WAITING else title, done, maxOf(total, done), Work.SMARTS_NOTIFICATION) }
        }
        return done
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
        stats: SmartTimes,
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
                    stats.decodeNs += item.decodeNs
                    val inputs = item.inputs
                    if (inputs == null) rows += SmartRow(item.photo.id, Smart(null, null, null, emptyMap()), null, failed = true)
                    else {
                        fun score(id: String, took: (Long) -> Unit): FloatArray? {
                            val model = loaded[id] ?: return null
                            val t = System.nanoTime()
                            return runCatching { model.engine.run(inputs.getValue(model.spec.input)) }
                                .onFailure { Log.w(TAG, "$id failed on ${item.photo.id}: ${it.message}") }
                                .getOrNull()
                                .also { took(System.nanoTime() - t) }
                        }
                        val embedding = score(Smarts.SIGLIP_IMAGE) { stats.siglipNs += it }?.let { SmartsStore.unit(it.copyOf()) }
                        val quality = score(Smarts.QUALITY) { stats.qualityNs += it }?.firstOrNull()?.takeIf { it.isFinite() }
                        val aesthetic = score(Smarts.AESTHETIC) { stats.aestheticNs += it }?.firstOrNull()?.takeIf { it.isFinite() }
                        val tags = if (embedding != null && prompts != null) SmartTags.tags(embedding, prompts) else emptyMap()
                        rows += SmartRow(item.photo.id, Smart(quality, aesthetic, embedding, tags), tagsKey)
                    }
                } finally {
                    pool.trySend(item.buffers)
                    if (gentle) kotlinx.coroutines.delay(Gentle.PAUSE_MS)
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
            kotlin.coroutines.coroutineContext.ensureActive()
            val rows = smarts.retagCandidates(key, 500)
            if (rows.isEmpty()) return
            smarts.saveTags(rows.associate { (id, embedding) -> id to SmartTags.tags(embedding, prompts) }, key)
        }
    }

    private fun logRun(context: Context, loaded: Map<String, Loaded>, loadMs: Double, photos: Int, stats: SmartTimes) {
        if (photos == 0) return
        fun ms(ns: Long) = ns / 1e6 / photos
        val line =
            "photos=$photos wall=%.1fms/photo decode=%.1fms(cpu, %d threads) siglip=%.1fms quality=%.1fms aesthetic=%.1fms load=%.0fms %s".format(
                ms(stats.wallNs), ms(stats.decodeNs), DECODERS, ms(stats.siglipNs), ms(stats.qualityNs), ms(stats.aestheticNs), loadMs,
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

    companion object {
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
