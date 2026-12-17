package app.selects.mobile

import app.selects.mobile.util.writeWhole
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.container.Mp4TimestampData
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import java.io.RandomAccessFile
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import app.selects.mobile.work.JobLog
import app.selects.mobile.work.Work
import app.selects.mobile.work.begin
import app.selects.mobile.work.report
import app.selects.mobile.work.restReporting
import app.selects.mobile.gallery.GalleryDates
import app.selects.mobile.gallery.GallerySave
import app.selects.mobile.gallery.MediaAccess
import app.selects.mobile.cleanup.ClearedLog

/**
 * Makes smaller copies (1080p, 720p or 480p) of big videos with the phone's hardware encoder (HEVC), next to the originals
 * and dated the same. Originals are not touched here: the owner moves them to the trash afterwards,
 * from Clean up, once Android asks. A cut ([trim]) keeps only part of a video, same way.
 */
class VideoShrinkWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ids = inputData.getLongArray(IDS)?.toList().orEmpty()
        val cuts = inputData.getString(CUT)?.let { Replacements.decodeCut(it) }
        val to = ShrinkTo(inputData.getInt(SHORT, 720), inputData.getInt(BITRATE, ShrinkTo.P720.bitrate), inputData.getBoolean(FPS30, false))
        if (ids.isEmpty()) return Result.success()
        val title = if (cuts != null) "Cutting video" else "Shrinking videos"
        var foreground = begin(title, 0, ids.size, Work.VIDEO_NOTIFICATION)
        val log = withContext(Dispatchers.IO) {
            // Half-made copies of a job that was cut short.
            applicationContext.cacheDir.listFiles { f -> f.name.startsWith("video-") && f.name.endsWith(".mp4") }?.forEach { it.delete() }
            JobLog(applicationContext, WORK, id.toString())
        }
        val all = withContext(Dispatchers.IO) { Videos.list(applicationContext) }.associateBy { it.id }
        var done = 0
        suspend fun progress() {
            report(foreground, title, done, ids.size, Work.VIDEO_NOTIFICATION)
            setProgress(workDataOf(DONE to done, TOTAL to ids.size))
        }
        try {
            for (id in ids) {
                val video = all[id]
                if (isStopped) throw CancellationException("stopped")
                // Dealt with before the app was closed, or not on the phone any more.
                if (video == null || log.finished(id)) {
                    done++
                    continue
                }
                // The owner waits for this: it stops only when the phone is hot.
                restReporting(foreground, title, done, ids.size, 0, stop = { isStopped }, notification = Work.VIDEO_NOTIFICATION)
                if (!log.begin(id)) {
                    Log.w(TAG, "Gave up on ${video.name}: it stopped the app ${JobLog.TRIES} times")
                    log.end(id, FAILED)
                    done++
                    continue
                }
                // Started again in the background, Android may refuse this at first; without it the time is short.
                if (!foreground) foreground = begin(title, done, ids.size, Work.VIDEO_NOTIFICATION)
                progress()
                val out = File(applicationContext.cacheDir, "video-$id.mp4")
                log.end(id, shrinkOne(video, out, cuts, to, log))
                out.delete()
                done++
                progress()
            }
        } catch (stop: CancellationException) {
            log.paused()
            throw stop
        }
        log.close()
        return Result.success(workDataOf(KEPT to log.count(KEPT), FAILED to log.count(FAILED)))
    }

    /**
     * Makes [video]'s copy in [out], checks it and saves it beside the original. Returns how it
     * ended for the log: [KEPT] when the check kept the original, else null.
     */
    private suspend fun shrinkOne(video: Video, out: File, cuts: Triple<Long, Long, Long>?, to: ShrinkTo, log: JobLog): String? {
        out.delete()
        val clip = cuts?.takeIf { video.id == it.first }?.let { it.second to it.third }
        val source = withContext(Dispatchers.IO) { VideoCheck.info(applicationContext, video.uri) }
        val fps = source?.fps ?: 30f
        // A cut keeps the full size, so it gets the original's own bitrate.
        val bitrate = if (clip != null) maxOf(video.bitrate.toInt(), to.bitrateFor(fps)) else Videos.bitrate(video, to, fps)
        var ended: String? = null
        var ok = export(applicationContext, video, out, clip, to, bitrate)
        // Only a copy that kept HDR, 10-bit, frame rate, length and sound replaces anything.
        if (ok && clip == null) {
            val result = if (source != null) VideoCheck.check(source, out, to) else VideoCheck.Result(false, "unreadable original")
            if (!result.ok) {
                Log.w(TAG, "Kept ${video.name}: ${result.why}")
                ok = false
                ended = KEPT
            }
        }
        if (ok && out.length() > 0) {
            withContext(Dispatchers.IO) {
                VideoPlace.read(applicationContext, video.uri)?.let { place ->
                    val carried = runCatching { RandomAccessFile(out, "rw").use { VideoPlace.put(it.channel, it.channel, place) } }.getOrDefault(false)
                    if (!carried) Log.w(TAG, "${video.name}: the copy has no place")
                }
            }
            val name = if (cuts != null) video.name.substringBeforeLast('.') + " cut.mp4" else Videos.copyName(video.name, to)
            val copy = withContext(Dispatchers.IO) { publish(applicationContext, video, out, name, log::saving) }
            // A cut keeps only part of the video: recorded apart, so its original is never cleared with the shrunk ones.
            if (copy != null)
                Replacements.record(
                    applicationContext, video.id, video.uri, copy, video.bytes - out.length(),
                    if (clip != null) Replacements.CUT else Replacements.VIDEO,
                    originalBytes = video.bytes, copyBytes = out.length(),
                    fromMs = clip?.first ?: 0, toMs = clip?.second ?: 0, durationMs = video.durationMs,
                )
        } else Log.w(TAG, "Could not shrink ${video.name}")
        return ended
    }

    companion object {
        private const val TAG = "SelectsVideo"
        const val WORK = "video-shrink"
        const val IDS = "ids"
        const val CUT = "cut"
        const val SHORT = "short"
        const val BITRATE = "bitrate"
        const val FPS30 = "fps30"
        const val DONE = "done"
        const val TOTAL = "total"
        /** How many videos stayed as they were because their copy did not match. */
        const val KEPT = "kept"
        /** How many were left alone because the app stopped every time they were tried. */
        const val FAILED = "failed"

        fun shrink(context: Context, ids: List<Long>, to: ShrinkTo) {
            val request =
                OneTimeWorkRequestBuilder<VideoShrinkWorker>()
                    .setInputData(workDataOf(IDS to ids.toLongArray(), SHORT to to.shortSide, BITRATE to to.bitrate, FPS30 to to.fps30))
                    .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        /** Keeps [fromMs]..[toMs] of one video as a new file. */
        fun trim(context: Context, id: Long, fromMs: Long, toMs: Long) {
            val request =
                OneTimeWorkRequestBuilder<VideoShrinkWorker>()
                    .setInputData(workDataOf(IDS to longArrayOf(id), CUT to Replacements.encodeCut(id, fromMs, toMs)))
                    .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        /** Runs Transformer on the main thread (it needs a Looper) and waits for it. */
        internal suspend fun export(
            context: Context,
            video: Video,
            out: File,
            clip: Pair<Long, Long>?,
            to: ShrinkTo,
            bitrate: Int,
            keepHdr10Plus: Boolean = true,
        ): Boolean {
            val written = ArrayList<androidx.media3.common.Metadata.Entry>()
            val ok = withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    val transformer =
                        Transformer.Builder(context)
                            .setVideoMimeType(MimeTypes.VIDEO_H265)
                            .setEncoderFactory(
                                DefaultEncoderFactory.Builder(context)
                                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                                    .setEnableFallback(true)
                                    .build()
                            )
                            // The file carries the original's date: the stock writer stamps today's.
                            .setMuxerFactory(
                                InAppMp4Muxer.Factory { entries ->
                                    entries.removeAll { it is Mp4TimestampData }
                                    val t = Mp4TimestampData.unixTimeToMp4TimeSeconds(video.taken)
                                    entries.add(Mp4TimestampData(t, t))
                                    written.clear()
                                    written.addAll(entries)
                                }
                            )
                            .addListener(
                                object : Transformer.Listener {
                                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                        if (cont.isActive) cont.resume(true)
                                    }

                                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                                        Log.w(TAG, "Export failed: ${exportException.message}")
                                        if (cont.isActive) cont.resume(false)
                                    }
                                }
                            )
                            .build()
                    val media =
                        MediaItem.Builder().setUri(video.uri.toUri()).apply {
                            if (clip != null)
                                setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(clip.first).setEndPositionMs(clip.second).build())
                        }.build()
                    // A cut keeps the original quality; a shrink scales the short side (and can cap at 30 fps).
                    val effects =
                        if (clip != null) Effects.EMPTY
                        else
                            Effects(
                                emptyList(),
                                VideoScale.effects(to.shortSide) +
                                    listOfNotNull(if (to.fps30) androidx.media3.effect.FrameDropEffect.createDefaultFrameDropEffect(30f) else null),
                            )
                    // HDR stays HDR (10-bit) and the sound is copied as it is, never re-encoded.
                    val composition =
                        Composition.Builder(EditedMediaItemSequence.Builder(EditedMediaItem.Builder(media).setEffects(effects).build()).build())
                            .setHdrMode(Composition.HDR_MODE_KEEP_HDR)
                            .setTransmuxAudio(true)
                            .build()
                    transformer.start(composition, out.path)
                    cont.invokeOnCancellation { Handler(Looper.getMainLooper()).post { transformer.cancel() } }
                }
            }
            // HDR10+ scene data, which the encoder drops, goes back in frame by frame.
            if (ok && clip == null && keepHdr10Plus)
                withContext(Dispatchers.IO) {
                    Hdr10Plus.read(context, video.uri)?.let { seis ->
                        if (!Hdr10Plus.carry(out, seis, written)) Log.w(TAG, "${video.name}: copy stays HDR10")
                    }
                }
            return ok
        }

        /** Saves [file] into the original's folder when Android allows it there, else Movies/Selects. */
        private fun publish(context: Context, video: Video, file: File, name: String, saving: (Uri) -> Unit): Uri? {
            val resolver = context.contentResolver
            val collection =
                if (Build.VERSION.SDK_INT >= 29) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            val folders = listOf(video.relativePath, "Movies/Selects/").filter { it.startsWith("DCIM/") || it.startsWith("Movies/") }.distinct()
            for (folder in folders.ifEmpty { listOf("Movies/Selects/") }) {
                val values =
                    ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, name)
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                        put(MediaStore.Video.Media.DATE_TAKEN, video.taken)
                        GallerySave.place(this, folder)
                    }
                val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: continue
                saving(uri)
                val copied =
                    runCatching {
                            resolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } } ?: error("no stream")
                            GallerySave.finish(context, uri, GalleryDates.of(context, video.uri.toUri()))
                        }
                        .isSuccess
                if (copied) return uri
                runCatching { resolver.delete(uri, null, null) }
            }
            return null
        }
    }
}

/**
 * Originals that now have a smaller replacement (a 720p video, a cut, a JPEG of a RAW file),
 * waiting for the owner to move them to the trash. Kept in a small JSON file. An original that is
 * gone is set aside ([setAside]) and listed again if it is restored ([bringBack]).
 *
 * Ids: a video's [Done.original] is its MediaStore video id; a RAW file's is Selects' own photo row
 * id. The two never mix: see [photoRowIds].
 */
object Replacements {
    private const val FILE = "replacements.json"
    private const val AWAY = "replacements-away.json"
    /** Longer than any trash keeps a file. */
    private const val AWAY_MS = 40 * 86_400_000L
    /** A smaller copy of the whole video. */
    const val VIDEO = "video"
    /** Only part of the video was kept: the original holds more than the copy. */
    const val CUT = "cut"
    const val RAW = "raw"
    /** A photo saved again at the same resolution, smaller. */
    const val PHOTO = "photo"

    data class Done(
        val original: Long,
        val originalUri: String,
        val copy: String,
        val saved: Long,
        val kind: String,
        val originalBytes: Long = 0,
        val copyBytes: Long = 0,
        val fromMs: Long = 0,
        val toMs: Long = 0,
        val durationMs: Long = 0,
        /** When the original was photographed or filmed, looked up when shown; 0 when not known. */
        val taken: Long = 0,
    ) {
        /** Videos and photos are numbered apart, so the same number can be one of each. */
        val key: String
            get() = key(original, kind)
        val isCut: Boolean
            get() = kind == CUT
        val isVideo: Boolean
            get() = kind == VIDEO || kind == CUT
    }

    private fun isVideo(kind: String) = kind == VIDEO || kind == CUT

    private fun key(original: Long, kind: String) = if (isVideo(kind)) "$original" else "p$original"

    @Synchronized
    fun record(
        context: Context,
        original: Long,
        originalUri: String,
        copy: Uri,
        saved: Long,
        kind: String,
        originalBytes: Long = 0,
        copyBytes: Long = 0,
        fromMs: Long = 0,
        toMs: Long = 0,
        durationMs: Long = 0,
    ) {
        add(context, listOf(Done(original, originalUri, copy.toString(), saved, kind, originalBytes, copyBytes, fromMs, toMs, durationMs)))
    }

    private fun add(context: Context, done: List<Done>) {
        val json = read(context)
        done.forEach { json.put(it.key, write(it)) }
        writeWhole(File(context.filesDir, FILE), json.toString())
    }

    private fun write(d: Done) =
        JSONObject().put("uri", d.originalUri).put("copy", d.copy).put("saved", d.saved).put("kind", d.kind)
            .put("ob", d.originalBytes).put("cb", d.copyBytes).put("from", d.fromMs).put("to", d.toMs).put("dur", d.durationMs)

    /** These originals left the phone or went to the trash: not listed, but remembered for as long as they can come back. */
    @Synchronized
    fun setAside(context: Context, done: Collection<Done>, now: Long = System.currentTimeMillis()) {
        if (done.isEmpty()) return
        val away = read(context, AWAY)
        away.keys().asSequence().toList().forEach { k -> if (now - (away.optJSONObject(k)?.optLong("at") ?: 0) > AWAY_MS) away.remove(k) }
        done.forEach { away.put(it.key, write(it).put("at", now)) }
        // Noted there before it is forgotten here.
        writeWhole(File(context.filesDir, AWAY), away.toString())
        forget(context, done)
    }

    /**
     * Lists originals again that are back on the phone. [present] gives the size of each file that is
     * there and not in the trash; [row] the photo's row in Selects, which may be a new one.
     */
    @Synchronized
    fun bringBack(context: Context, present: (List<Done>) -> Map<String, Long>, row: (String) -> Long?) {
        val away = read(context, AWAY)
        val all = parse(away)
        if (all.isEmpty()) return
        val there = present(all)
        // The same address with another size is another file.
        val back = all.filter { d -> there[d.originalUri]?.let { d.originalBytes <= 0 || it == d.originalBytes } == true }
        if (back.isEmpty()) return
        val listed = all(context).mapTo(HashSet()) { it.originalUri }
        add(context, back.filter { it.originalUri !in listed }.mapNotNull { d -> if (d.isVideo) d else row(d.originalUri)?.let { d.copy(original = it) } })
        val still = back.filter { d -> d.isVideo || row(d.originalUri) != null }
        still.forEach { away.remove(it.key) }
        writeWhole(File(context.filesDir, AWAY), away.toString())
    }

    /** Sizes of the originals of [done] that are on the phone now. What is in the trash is left out by Android. */
    fun present(context: Context, done: List<Done>): Map<String, Long> {
        val out = HashMap<String, Long>()
        for ((video, some) in done.groupBy { it.isVideo }) {
            val collection = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val byId = some.mapNotNull { d -> Uri.parse(d.originalUri).lastPathSegment?.toLongOrNull()?.let { it to d.originalUri } }.toMap()
            byId.keys.chunked(500).forEach { ids ->
                runCatching {
                    context.contentResolver.query(collection, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.SIZE), "_id IN (${ids.joinToString(",")})", null, null)?.use { c ->
                        while (c.moveToNext()) byId[c.getLong(0)]?.let { out[it] = c.getLong(1) }
                    }
                }
            }
        }
        return out
    }

    private val COPY = Regex("""^ (1080p|720p|480p|cut)( \(\d+\))?\.mp4$""")

    /**
     * The copy made from [original], for videos cleared before links were remembered. Only one of
     * Selects' own files ([own]) with the copy's name and a fitting length, in the same folder or with
     * the same date, counts, and only when there is exactly one.
     */
    internal fun copyOf(original: Video, own: List<Video>): Done? {
        val stem = original.name.substringBeforeLast('.')
        val copy =
            own.filter { v ->
                val end = v.name.takeIf { it.startsWith(stem) }?.removePrefix(stem)?.let { COPY.find(it) } ?: return@filter false
                val length = if (end.groupValues[1] == "cut") v.durationMs < original.durationMs else abs(v.durationMs - original.durationMs) <= 1_000
                val place = v.relativePath == original.relativePath || abs(v.taken - original.taken) <= 2_000
                v.id != original.id && length && place && v.durationMs > 0 && v.bytes in 1 until original.bytes
            }.singleOrNull() ?: return null
        val cut = COPY.find(copy.name.removePrefix(stem))!!.groupValues[1] == "cut"
        return Done(original.id, original.uri, copy.uri, original.bytes - copy.bytes, if (cut) CUT else VIDEO, original.bytes, copy.bytes, durationMs = original.durationMs)
    }

    /** Lists restored [videos] again that were cleared before links were remembered. */
    @Synchronized
    fun relink(context: Context, videos: List<Video>) {
        val cleared = ClearedLog.keys(context)
        if (cleared.isEmpty()) return
        val listed = all(context)
        val known = listed.mapTo(HashSet()) { it.originalUri }
        val restored = videos.filter { it.uri !in known && ClearedLog.key(it.uri) in cleared }
        if (restored.isEmpty()) return
        val own = own(context)
        val taken = listed.mapTo(HashSet()) { ClearedLog.key(it.copy) }
        val copies = videos.filter { it.id in own && ClearedLog.key(it.uri) !in taken }
        add(context, restored.mapNotNull { copyOf(it, copies) })
    }

    /** Ids of the videos Selects saved itself. */
    private fun own(context: Context): Set<Long> {
        if (Build.VERSION.SDK_INT < 29) return emptySet()
        val out = HashSet<Long>()
        runCatching {
            context.contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME}=?", arrayOf(context.packageName), null)?.use { c ->
                while (c.moveToNext()) out += c.getLong(0)
            }
        }
        return out
    }

    @Synchronized
    fun all(context: Context): List<Done> = parse(read(context))

    internal fun parse(json: JSONObject): List<Done> =
        json.keys().asSequence().mapNotNull { k ->
            val o = json.optJSONObject(k) ?: return@mapNotNull null
            k.removePrefix("p").toLongOrNull()?.let {
                Done(
                    it, o.optString("uri"), o.optString("copy"), o.optLong("saved"), o.optString("kind", VIDEO),
                    o.optLong("ob"), o.optLong("cb"), o.optLong("from"), o.optLong("to"), o.optLong("dur"),
                )
            }
        }.toList()

    /** Forgets these for good: the copy is gone, so there is nothing to choose between. */
    @Synchronized
    fun forget(context: Context, done: Collection<Done>) {
        if (done.isEmpty()) return
        val json = read(context)
        done.forEach { d ->
            json.remove(d.key)
            // RAW files noted before photos had keys of their own.
            if (!d.isVideo && json.optJSONObject("${d.original}")?.let { !isVideo(it.optString("kind", VIDEO)) } == true) json.remove("${d.original}")
        }
        writeWhole(File(context.filesDir, FILE), json.toString())
    }

    private fun choices(context: Context) = context.getSharedPreferences("replacements", Context.MODE_PRIVATE)

    /** Videos (MediaStore ids) the owner wanted as they are after seeing a smaller copy. */
    fun keptOriginals(context: Context): Set<Long> = choices(context).getStringSet("kept", emptySet()).orEmpty().mapNotNullTo(HashSet()) { it.toLongOrNull() }

    fun keepOriginals(context: Context, ids: Collection<Long>) {
        if (ids.isNotEmpty()) choices(context).edit().putStringSet("kept", (keptOriginals(context) + ids).mapTo(HashSet()) { it.toString() }).apply()
    }

    private fun read(context: Context, name: String = FILE): JSONObject =
        runCatching { JSONObject(File(context.filesDir, name).readText()) }.getOrDefault(JSONObject())

    /** Selects' photo row ids among [done]: only photos have one; a video id is MediaStore's. */
    fun photoRowIds(done: Collection<Done>): List<Long> = done.filter { !it.isVideo }.map { it.original }

    /**
     * Records written before cuts had their own kind: a cut copy is named "<name> cut.mp4". [copyName]
     * is the copy's file name as MediaStore has it.
     */
    fun withKnownKind(done: Done, copyName: String?): Done =
        if (done.kind == VIDEO && copyName != null && copyName.endsWith(" cut.mp4", ignoreCase = true)) done.copy(kind = CUT) else done

    /** What can go in one confirmed batch: only the [chosen] originals, and only those whose copy was checked. */
    fun confirmed(all: List<Done>, chosen: Set<String>, copyOk: (Done) -> Boolean): List<Done> = all.filter { it.key in chosen && copyOk(it) }

    fun encodeCut(id: Long, from: Long, to: Long) = "$id:$from:$to"

    fun decodeCut(s: String): Triple<Long, Long, Long>? =
        s.split(':').mapNotNull { it.toLongOrNull() }.takeIf { it.size == 3 }?.let { Triple(it[0], it[1], it[2]) }

    /** Size of the replacement copy, or null when it is gone, empty or unreadable. */
    fun copyInfo(context: Context, copy: String): CopyInfo? {
        if (copy.isBlank()) return null
        val uri = Uri.parse(copy)
        // A copy that is in the trash itself is about to be gone.
        if (MediaAccess.isTrashed(context, uri)) return null
        val resolver = context.contentResolver
        return runCatching {
                var name: String? = null
                var size = 0L
                resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE), null, null, null)?.use { c ->
                    if (!c.moveToFirst()) return@runCatching null
                    name = c.getString(0)
                    size = c.getLong(1)
                } ?: return@runCatching null
                // Readable, and not empty: open it, not just its row.
                val length = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: return@runCatching null
                val bytes = if (length > 0) length else size
                if (bytes <= 0) null else CopyInfo(name, bytes)
            }
            .getOrNull()
    }

    data class CopyInfo(val name: String?, val bytes: Long)
}
