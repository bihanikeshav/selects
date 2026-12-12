package app.selects.mobile.ml

import android.content.Context
import android.util.Log
import android.util.LruCache
import app.selects.mobile.PhotoStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Searching inside photos: the SigLIP 2 text model turns a query into the space of the stored
 * photo embeddings, and [PhotoSearch] ranks them.
 *
 * The text model opens on the first query and stays open while search is in use ([hold]); it closes
 * [IDLE_MS] after the last [release], so opening a photo and coming back does not reopen it. Query
 * vectors and the packed photo index are kept for the process, so a repeated query needs no model.
 */
object TextSearch {
    private const val TAG = "SelectsSearch"
    private const val IDLE_MS = 30_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val modelLock = Mutex()
    private val indexLock = Mutex()
    private var engine: Engine? = null
    private var tokenizer: SiglipTokenizer? = null
    private var users = 0
    private var closer: Job? = null
    private val vectors = LruCache<String, FloatArray>(256)
    private var index: PhotoIndex? = null
    private var indexKey: String? = null

    /** True while the text model is open, so a new query is quick. */
    @Volatile
    var warm: Boolean = false
        private set

    /** The installed text model and its file, or null when it is not downloaded. */
    fun installed(context: Context): Pair<ModelSpec, File>? {
        val store = ModelStore(context)
        val spec = store.catalog()?.models?.firstOrNull { it.id == Smarts.SIGLIP_TEXT } ?: return null
        return Smarts.installedModel(store, spec)
    }

    @Synchronized
    fun hold() {
        users++
        closer?.cancel()
        closer = null
    }

    @Synchronized
    fun release() {
        users = (users - 1).coerceAtLeast(0)
        if (users == 0) closeLater()
    }

    @Synchronized
    private fun closeLater() {
        closer?.cancel()
        closer =
            scope.launch {
                delay(IDLE_MS)
                modelLock.withLock { if (users == 0) closeModel() }
            }
    }

    /**
     * Frees the text model now, once any query running on it is done. Called when the app leaves
     * the screen: a frozen background app never runs the 30-second close, and would keep the NPU.
     */
    fun closeNow() {
        synchronized(this) {
            closer?.cancel()
            closer = null
        }
        scope.launch { modelLock.withLock { closeModel() } }
    }

    private fun closeModel() {
        runCatching { engine?.close() }
        engine = null
        tokenizer = null
        warm = false
    }

    /** Every stored photo embedding, packed. Reloaded only when photos were read since. */
    suspend fun index(context: Context): PhotoIndex =
        withContext(Dispatchers.IO) {
            indexLock.withLock {
                PhotoStore(context).use { store ->
                    val db = store.readableDatabase
                    val key =
                        db.rawQuery("SELECT COUNT(*),MAX(analyzed_at) FROM smarts WHERE embedding IS NOT NULL", null).use { c ->
                            if (c.moveToFirst()) "${c.getInt(0)}:${c.getLong(1)}" else ""
                        }
                    index?.takeIf { key == indexKey }?.let { return@withLock it }
                    val builder = PhotoIndex.Builder(DIM, 4096)
                    db.rawQuery("SELECT photo_id,embedding FROM smarts WHERE embedding IS NOT NULL", null).use { c ->
                        while (c.moveToNext()) builder.add(c.getLong(0), SmartsStore.unit(Float16.unpack(c.getBlob(1))))
                    }
                    builder.build().also {
                        index = it
                        indexKey = key
                    }
                }
            }
        }

    /**
     * What to score photos against for [content]: the query in two phrasings, averaged, plus a
     * content tag's own prompts when the query names one ("food", "selfies"). Null when the text
     * model is not installed. Throws when the model will not open.
     */
    suspend fun probes(context: Context, content: String): List<Probe>? =
        withContext(Dispatchers.IO) {
            val (spec, file) = installed(context) ?: return@withContext null
            val texts = PhotoSearch.texts(content)
            if (texts.isEmpty()) return@withContext emptyList()
            modelLock.withLock {
                val main = PhotoSearch.average(texts.map { vector(context, spec, file, it) })
                val probes = mutableListOf(Probe(main))
                PhotoSearch.tagFor(content)?.let { key ->
                    val tag = SmartTags.SPECS.firstOrNull { it.key == key }
                    val prompts =
                        SmartTags.promptEmbeddings(context, spec.version, null, null)
                            ?: open(context, spec, file).let { (e, t) -> SmartTags.promptEmbeddings(context, spec.version, e, t) }
                    if (tag != null) prompts?.get(key)?.forEach { probes += Probe(it, PhotoSearch.tagOffset(tag.shift)) }
                }
                probes
            }
        }

    private fun vector(context: Context, spec: ModelSpec, file: File, text: String): FloatArray {
        val cacheKey = spec.version + "|" + text.lowercase()
        vectors.get(cacheKey)?.let { return it }
        val (e, t) = open(context, spec, file)
        return SmartsStore.unit(e.runTokens(t.encode(text)).copyOf()).also { vectors.put(cacheKey, it) }
    }

    private fun open(context: Context, spec: ModelSpec, file: File): Pair<Engine, SiglipTokenizer> {
        val e = engine
        val t = tokenizer
        if (e != null && t != null) return e to t
        val started = System.nanoTime()
        val tok = SiglipTokenizer.fromFile(File(file.parentFile, "tokenizer.json"))
        val opened = Engines.open(context, spec, file)
        engine = opened
        tokenizer = tok
        warm = true
        Log.i(TAG, "Text model on ${opened.accelerator} in %.0f ms".format((System.nanoTime() - started) / 1e6))
        // Nobody may be searching any more by the time it opened.
        synchronized(this) { if (users == 0) closeLater() }
        return opened to tok
    }

    private const val DIM = 768
}
