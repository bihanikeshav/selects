package app.selects.mobile.ml

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.io.File
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Qualcomm's files for the AI chip, fetched for the phone's own chip instead of carried in the app
 * for every one: they were two thirds of its size, and no use at all to phones with another chip.
 *
 * Their list (assets/chip-files.json, written by scripts/chip_files.py) goes with the version of
 * Qualcomm's libraries the app is built with. Until they are here, or should they not load, models
 * run on the main processor.
 */
object ChipFiles {
    const val WORK = "chip-files"
    private const val PREPARE = "libQnnHtpPrepare.so"
    private val lock = Mutex()
    @Volatile private var loaded = false

    /**
     * Which generation of AI chip is in which Snapdragon, by the names Android gives them. A chip that
     * is not here is too old for Qualcomm's library or newer than it, and runs models on its other
     * processors: fetching every generation's files to find out would cost 65 MB.
     */
    private val GENERATIONS =
        mapOf(
            "SM8350" to "V68", "SM7325" to "V68", "lahaina" to "V68",
            "SM8450" to "V69", "SM8475" to "V69", "SM7450" to "V69", "SM7475" to "V69", "taro" to "V69",
            "SM8550" to "V73", "SM8635" to "V73", "SM8735" to "V73", "SM7675" to "V73", "SM7750" to "V73", "kalama" to "V73",
            "SM8650" to "V75", "pineapple" to "V75",
            "SM8750" to "V79", "sun" to "V79",
            "SM8850" to "V81", "canoe" to "V81",
        )

    class Listed(val version: String, val files: List<ModelFile>, val unpacked: Map<String, Long>)

    internal fun parse(json: String): Listed {
        val o = JSONObject(json)
        val files = o.getJSONArray("files").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        return Listed(
            o.getString("version"),
            files.map { ModelFile(it.getString("name"), it.getString("url"), it.getString("sha256"), it.getLong("bytes")) },
            files.associate { it.getString("name") to it.getLong("unpacked") },
        )
    }

    internal fun generation(names: List<String>): String? = names.firstNotNullOfOrNull { n -> GENERATIONS.entries.firstOrNull { ModelCatalog.same(n, it.key) }?.value }

    private fun names() = listOf(Engines.socModel(), Build.BOARD.orEmpty()).filter { it.isNotBlank() }

    /** The files a phone whose chip has these [names] needs; none when it has no AI chip the app can use. */
    internal fun wanted(all: List<ModelFile>, names: List<String> = names()): List<ModelFile> {
        val generation = generation(names) ?: return emptyList()
        return all.filter { it.name == PREPARE || generation in it.name }
    }

    /** Whether models can run on this phone's AI chip, once its files are here. */
    fun usable(context: Context): Boolean = Engines.qualcomm() && android.os.Process.is64Bit() && (packaged(context) || generation(names()) != null)

    private fun listed(context: Context) = parse(context.assets.open("chip-files.json").use { it.readBytes().decodeToString() })

    private fun packaged(context: Context) = File(context.applicationInfo.nativeLibraryDir, PREPARE).isFile

    private fun dir(context: Context, version: String) = File(context.filesDir, "chip/$version")

    private fun whole(dir: File, list: Listed, file: ModelFile) = File(dir, file.name).let { it.isFile && it.length() == list.unpacked[file.name] }

    private fun ready(context: Context, list: Listed): Boolean = dir(context, list.version).let { d -> wanted(list.files).all { whole(d, list, it) } }

    /** Whether this phone has an AI chip the app can use and its files are still to come. */
    fun missing(context: Context): Boolean = usable(context) && !packaged(context) && runCatching { !ready(context, listed(context)) }.getOrDefault(false)

    /**
     * The folder Qualcomm's libraries are in, loaded and ready for use. Loaded by us, a library is
     * found by its name when Qualcomm's code asks Android for it. Throws when they are not here yet.
     */
    @Synchronized
    fun folder(context: Context): String {
        if (packaged(context)) return context.applicationInfo.nativeLibraryDir
        val list = listed(context)
        check(ready(context, list)) { "The files for this phone's AI chip are not here yet" }
        val dir = dir(context, list.version)
        if (!loaded) {
            load(File(dir, PREPARE))
            wanted(list.files).filter { it.name.endsWith("Stub.so") }.forEach { load(File(dir, it.name)) }
            loaded = true
        }
        return dir.path
    }

    @android.annotation.SuppressLint("UnsafeDynamicallyLoadedCode")
    internal fun load(file: File) = System.load(file.path)

    /** Fetches what is missing; quick when nothing is. False when it could not, and models run on the main processor. */
    suspend fun fetch(context: Context): Boolean =
        withContext(Dispatchers.IO) {
            if (!missing(context)) return@withContext true
            lock.withLock {
                try {
                    val list = listed(context)
                    val dir = dir(context, list.version).apply { mkdirs() }
                    for (file in wanted(list.files)) {
                        if (whole(dir, list, file)) continue
                        val part = File(dir, file.name + ".gz.part")
                        Fetch.download(file, part) {}
                        if (!Fetch.matches(part, file.sha256)) {
                            part.delete()
                            error("${file.name} did not match its checksum")
                        }
                        unpack(part, File(dir, file.name))
                        part.delete()
                    }
                    // Those of an older version of the app.
                    dir.parentFile?.listFiles()?.filter { it.name != list.version }?.forEach { it.deleteRecursively() }
                    true
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w("SelectsEngine", "Chip files: ${error.message}")
                    false
                }
            }
        }

    /** Written beside and moved into place, so a file there is a whole file; read-only, as Android wants of code. */
    internal fun unpack(from: File, to: File) {
        val tmp = File(to.path + ".tmp")
        tmp.delete()
        GZIPInputStream(from.inputStream().buffered(1 shl 16)).use { i -> tmp.outputStream().use { i.copyTo(it, 1 shl 16) } }
        tmp.setReadOnly()
        check(tmp.renameTo(to)) { "Could not save ${to.name}" }
    }

    /** For a phone that has models already and an app that no longer carries these files: fetched once, when online. */
    fun start(context: Context) {
        WorkManager.getInstance(context)
            .enqueueUniqueWork(
                WORK,
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ChipFilesWorker>().setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build(),
            )
    }
}

class ChipFilesWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = if (ChipFiles.fetch(applicationContext)) Result.success() else if (runAttemptCount < 5) Result.retry() else Result.failure()
}
