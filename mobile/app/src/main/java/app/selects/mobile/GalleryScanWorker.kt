package app.selects.mobile

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Lists every photo (a cheap MediaStore query, needed for folders and deep cleanup) and reads
 * capture dates and locations for tracked folders, or for everything in a deep cleanup.
 * Photos whose size and modified time are unchanged are never opened again.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class GalleryScanWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            val deep = inputData.getBoolean("deep", false)
            val title = if (deep) "Deep cleanup: reading photos" else "Reading new photos"
            val foreground = tryForeground(Work.progress(applicationContext, title, 0, 0))
            PhotoStore(applicationContext).use { store ->
                try {
                    if (!MediaAccess.any(applicationContext)) {
                        store.progress("scan", "Photo access needed", 0, 0, "error")
                        return@withContext Result.failure()
                    }
                    store.progress("scan", title, 0, 0)
                    val entries = MediaAccess.images(applicationContext)
                    val chosen =
                        Folders.tracked(applicationContext)
                            ?: Folders.defaultsFor(entries).also {
                                Folders.setTracked(applicationContext, it)
                            }
                    val tracked = GoogleBatches.track(applicationContext, entries, chosen)
                    val seen = id.toString()
                    val version = MediaAccess.metadataVersion(MediaAccess.location(applicationContext))
                    val previous = store.scanSnapshot()
                    val read =
                        entries.filter { deep || it.albumId in tracked }.map { it.uri }.toHashSet()
                    // Only photos that are new or changed need their file opened.
                    val changed =
                        entries.count { entry ->
                            entry.uri in read &&
                                previous[entry.uri].let { old ->
                                    old == null ||
                                        old.bytes != entry.bytes ||
                                        old.modified != entry.modified ||
                                        old.metadataVersion < version
                                }
                        }
                    val metadata = Dispatchers.IO.limitedParallelism(6)
                    val deadline =
                        if (foreground) Long.MAX_VALUE else System.currentTimeMillis() + 540_000
                    var lastUpdate = 0L
                    var opened = 0
                    entries.chunked(256).forEach { batch ->
                        coroutineContext.ensureActive()
                        if (System.currentTimeMillis() > deadline) return@withContext Result.retry()
                        val enriched = coroutineScope {
                            batch
                                .map { entry ->
                                    async(metadata) {
                                        MediaAccess.metadata(
                                            applicationContext,
                                            entry,
                                            previous[entry.uri],
                                            locationAllowed = MediaAccess.hasLocation(version),
                                            readOriginal = entry.uri in read,
                                        )
                                    }
                                }
                                .awaitAll()
                        }
                        store.upsertBatch(enriched, seen, version, previous)
                        opened +=
                            batch.count { entry ->
                                entry.uri in read &&
                                    previous[entry.uri].let {
                                        it == null ||
                                            it.bytes != entry.bytes ||
                                            it.modified != entry.modified ||
                                            it.metadataVersion < version
                                    }
                            }
                        if (System.currentTimeMillis() - lastUpdate > 700) {
                            store.progress("scan", title, opened, changed)
                            if (foreground)
                                setForeground(Work.progress(applicationContext, title, opened, changed))
                            lastUpdate = System.currentTimeMillis()
                        }
                    }
                    store.finishScan(seen)
                    store.progress("scan", "Photos up to date", changed, changed, "complete")
                    // Analysis covers tracked folders always, and the whole phone when deep.
                    val catalog = store.catalog()
                    store.queueAnalysis(
                        catalog
                            .filter { it.source == "gallery" && (deep || it.albumId in tracked) }
                            .map { it.id }
                    )
                    if (deep) Work.setDeepRequested(applicationContext, true)
                    Work.analyze(applicationContext)
                    Result.success()
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (_: Exception) {
                    store.progress(
                        "scan",
                        "Could not read the gallery. Check photo access and try again.",
                        0,
                        0,
                        "error",
                    )
                    Result.failure()
                }
            }
        }
}
