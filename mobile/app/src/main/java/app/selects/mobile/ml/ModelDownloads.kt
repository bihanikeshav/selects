package app.selects.mobile.ml

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.selects.mobile.Work
import app.selects.mobile.tryForeground
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

object ModelDownloads {
    fun workName(id: String) = "model-$id"

    const val TAG = "model-download"

    fun start(context: Context, id: String) {
        WorkManager.getInstance(context)
            .enqueueUniqueWork(
                workName(id),
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ModelDownloadWorker>()
                    .addTag(TAG)
                    .addTag("model:$id")
                    .setInputData(workDataOf("id" to id))
                    .build(),
            )
    }

    fun cancel(context: Context, id: String) = WorkManager.getInstance(context).cancelUniqueWork(workName(id))

    /** Fetches the model list. Returns null on success, or a readable error. */
    suspend fun refreshCatalog(context: Context): String? =
        withContext(Dispatchers.IO) {
            val store = ModelStore(context)
            try {
                val connection = (URL(store.source).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 15_000
                }
                val body = connection.inputStream.use { it.readBytes().decodeToString() }
                if (connection.responseCode !in 200..299) return@withContext "Server answered ${connection.responseCode}"
                store.saveCatalog(body)
                store.lastChecked = System.currentTimeMillis()
                null
            } catch (error: Exception) {
                "Could not reach ${store.source}: ${error.message ?: error.javaClass.simpleName}"
            }
        }
}

/**
 * Downloads one model: every file resumes where it stopped, is checked against its SHA-256,
 * and only then becomes the installed version. A failed or partial download never replaces
 * a working model.
 */
class ModelDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            val store = ModelStore(applicationContext)
            val id = inputData.getString("id") ?: return@withContext Result.failure()
            val spec = store.catalog()?.models?.firstOrNull { it.id == id }
                ?: return@withContext Result.failure(workDataOf("error" to "Model is not in the list"))
            val target = store.dir(spec.id, spec.version).apply { mkdirs() }
            val total = spec.bytes
            var finished = 0L
            tryForeground(Work.progress(applicationContext, "Downloading ${spec.name}", 0, 100))
            try {
                for (file in spec.files) {
                    val out = File(target, file.name)
                    if (out.isFile && out.length() == file.bytes && verified(out, file.sha256)) {
                        finished += file.bytes
                        continue
                    }
                    val part = File(target, file.name + ".part")
                    Fetch.download(file, part) { bytes ->
                        val done = finished + bytes
                        setProgress(workDataOf("done" to done, "total" to total, "file" to file.name))
                        Work.progress(applicationContext, "Downloading ${spec.name}", (done * 100 / total).toInt(), 100)
                            .let { runCatching { setForeground(it) } }
                    }
                    setProgress(workDataOf("done" to finished + file.bytes, "total" to total, "file" to "Checking ${file.name}"))
                    if (!verified(part, file.sha256)) {
                        part.delete()
                        return@withContext Result.failure(workDataOf("error" to "${file.name} did not match its checksum. Try again."))
                    }
                    out.delete()
                    if (!part.renameTo(out)) return@withContext Result.failure(workDataOf("error" to "Could not save ${file.name}"))
                    File(out.path + ".ok").writeText(file.sha256)
                    finished += file.bytes
                }
                store.markInstalled(spec)
                // What the AI chip needs to run it, once for all models.
                ChipFiles.fetch(applicationContext)
                // Once the image models are all here, read the library with them.
                if (spec.id in Smarts.ALL_MODELS && Smarts.imageModelsReady(applicationContext)) Work.smarts(applicationContext)
                if (spec.id in app.selects.mobile.faces.FaceModels.ALL) app.selects.mobile.faces.Faces.start(applicationContext)
                Result.success()
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                // Partial files stay, so the next attempt resumes.
                Result.failure(workDataOf("error" to (error.message ?: error.javaClass.simpleName)))
            }
        }

    /** Checksums are cached in a .ok marker so verified files are not re-read every time. */
    private fun verified(file: File, sha256: String): Boolean {
        val marker = File(file.path + ".ok")
        if (marker.isFile && marker.readText() == sha256 && !file.name.endsWith(".part")) return true
        return Fetch.matches(file, sha256)
    }
}

/** Fetching one file: goes on where it stopped, and is checked by its SHA-256. */
internal object Fetch {
    fun matches(file: File, sha256: String): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }.equals(sha256, ignoreCase = true)
    }

    suspend fun download(file: ModelFile, part: File, progress: suspend (Long) -> Unit) {
        var have = if (part.isFile) part.length() else 0L
        if (have > file.bytes) {
            part.delete()
            have = 0
        }
        if (have == file.bytes) return
        val connection = (URL(file.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 30_000
            if (have > 0) setRequestProperty("Range", "bytes=$have-")
        }
        val code = connection.responseCode
        if (code !in 200..299) throw java.io.IOException("Server answered $code for ${file.name}")
        // A server that ignores Range sends the whole file again.
        if (have > 0 && code != HttpURLConnection.HTTP_PARTIAL) have = 0
        RandomAccessFile(part, "rw").use { out ->
            out.setLength(have)
            out.seek(have)
            connection.inputStream.use { input ->
                val buffer = ByteArray(1 shl 16)
                var written = have
                var lastReport = 0L
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    written += n
                    if (System.currentTimeMillis() - lastReport > 500) {
                        progress(written)
                        lastReport = System.currentTimeMillis()
                    }
                }
                progress(written)
            }
        }
    }
}
