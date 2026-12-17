package app.selects.mobile.library

import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.result.IntentSenderRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.selects.mobile.util.count
import app.selects.mobile.util.formatBytes
import app.selects.mobile.db.Photo
import app.selects.mobile.gallery.GalleryDates
import app.selects.mobile.gallery.MediaAccess
import app.selects.mobile.media.PhotoShrink
import app.selects.mobile.media.Raws
import app.selects.mobile.cleanup.CleanupCache
import app.selects.mobile.cleanup.CleanupSpared
import app.selects.mobile.cleanup.Cleared
import app.selects.mobile.cleanup.ClearedItem
import app.selects.mobile.cleanup.ClearedLog
import app.selects.mobile.cleanup.Saved
import app.selects.mobile.video.FrameRates
import app.selects.mobile.video.Replacements
import app.selects.mobile.video.ShrinkTo
import app.selects.mobile.video.Video
import app.selects.mobile.video.VideoMoments
import app.selects.mobile.video.VideoPlace
import app.selects.mobile.video.Videos
import app.selects.mobile.PhotoShrinkWorker
import app.selects.mobile.RawConvertWorker
import app.selects.mobile.VideoShrinkWorker

/**
 * Free up space: big videos, RAW files, smaller copies and the trash, and the background work that
 * shrinks and converts. [lastGalleryNow] is the gallery as of Clean up's last count.
 */
internal class SpaceController(core: LibraryCore, private val lastGalleryNow: () -> List<Photo>) : LibraryPart(core) {
    private val lastGallery: List<Photo>
        get() = lastGalleryNow()

    private var lastKept = 0
    private var lastFailed = 0
    private var lastLeft = 0

    /** Free up space on screen is the saved one: RAW files and protected photos as of last time. */
    var spaceSaved = false
        private set

    /** Re-reads videos, RAW files and finished copies for Free up space. Cheap: a MediaStore query. */
    fun loadSpace(gallery: List<Photo> = lastGallery, saved: CleanupCache.Saved? = null) =
        viewModelScope.launch {
            val space =
                withContext(Dispatchers.IO) {
                    val access = MediaAccess.videos(app)
                    val videos = if (access) FrameRates.on(app, Videos.list(app)) else emptyList()
                    runCatching { VideoPlace.repair(app) }
                    if (!fixingDates) runCatching { GalleryDates.recover(app) }
                    runCatching {
                        listRestored()
                        Replacements.relink(app, videos)
                    }
                    val replaced = Replacements.all(app)
                    // Originals already gone (trashed here or elsewhere) are set aside. Video ids are
                    // MediaStore's, RAW ids are Selects' own photo rows: each is checked against its own list.
                    val presentVideos = videos.associateBy { it.id }
                    val presentPhotos = gallery.associateBy { it.id }
                    val originalGone = replaced.filter { r -> if (r.isVideo) access && r.original !in presentVideos else gallery.isNotEmpty() && r.original !in presentPhotos }
                    // A record whose smaller copy is gone or unreadable must never send its original to the trash.
                    val checked = (replaced - originalGone.toSet()).map { r -> r to Replacements.copyInfo(app, r.copy) }
                    val copyGone = checked.filter { it.second == null }.map { it.first }
                    Replacements.setAside(app, originalGone)
                    Replacements.forget(app, copyGone)
                    val waiting =
                        checked.mapNotNull { (r, copy) ->
                            copy ?: return@mapNotNull null
                            val before = if (r.isVideo) presentVideos[r.original]?.bytes else presentPhotos[r.original]?.bytes
                            Replacements.withKnownKind(r, copy.name).copy(
                                originalBytes = before ?: r.originalBytes.takeIf { it > 0 } ?: (r.saved + copy.bytes),
                                copyBytes = copy.bytes,
                                durationMs = r.durationMs.takeIf { it > 0 } ?: presentVideos[r.original]?.durationMs ?: 0,
                                taken = (if (r.isVideo) presentVideos[r.original]?.taken else presentPhotos[r.original]?.taken) ?: 0,
                            )
                        }
                    val doneVideos = waiting.filter { it.isVideo }.mapTo(HashSet()) { it.original }
                    val donePhotos = Replacements.photoRowIds(waiting).toHashSet()
                    val keptOriginals = Replacements.keptOriginals(app)
                    val spared = CleanupSpared.read(app)
                    val raws = Raws.split(gallery.filter { it.id !in donePhotos }, Raws.favourites(app), protected = CleanupSpared.protectedIn(spared, gallery).mapTo(HashSet()) { it.id })
                    Space(
                        loaded = true,
                        videoAccess = access,
                        bigVideos = Videos.shrinkable(videos).filter { it.id !in doneVideos && it.id !in keptOriginals },
                        videos = videos.filter { it.shortSide > 480 && it.id !in doneVideos },
                        longVideos = videos.filter { it.durationMs >= VideoMoments.MIN_LENGTH_MS && it.id !in doneVideos && !it.name.contains(" cut.") }.sortedByDescending { it.bytes },
                        rawCopies = (saved?.rawCopies ?: raws.withCopy).filter { it.id !in donePhotos },
                        oldRaws = (saved?.oldRaws ?: raws.alone).filter { it.id !in donePhotos },
                        replaced = waiting,
                        keptOriginals = keptOriginals,
                        late = GalleryDates.late(app, gallery.mapNotNull { p -> p.uri.substringAfterLast('/').toLongOrNull()?.let { it to p.taken } }.toMap()),
                        cleared = Cleared.list(app),
                        protectedPhotos = CleanupSpared.protectedIn(spared, saved?.protectedPhotos ?: gallery),
                    )
                }
            // The saved one never replaces a fresh one that was quicker.
            if (saved != null && mutable.value.space.loaded) return@launch
            spaceSaved = saved != null
            mutable.update { it.copy(space = space.copy(working = it.space.working)) }
            readFrameRates(space.videos)
        }

    /** The first time a video is seen its frame rate is read from the file, the biggest first; the sizes on show follow. */
    private suspend fun readFrameRates(videos: List<Video>) =
        withContext(Dispatchers.IO) {
            FrameRates.missing(app, videos).sortedByDescending { it.bytes }.chunked(50).forEach { some ->
                FrameRates.read(app, some)
                mutable.update { s -> s.copy(space = s.space.copy(videos = FrameRates.on(app, s.space.videos), bigVideos = FrameRates.on(app, s.space.bigVideos))) }
            }
        }

    fun shrinkVideos(ids: List<Long>, to: ShrinkTo) {
        VideoShrinkWorker.shrink(app, ids, to)
        message("Shrinking %,d video%s in the background".format(ids.size, if (ids.size == 1) "" else "s"))
    }

    /** Keeps every take of [photos]' bursts, in less space. */
    fun shrinkPhotos(photos: List<Photo>) =
        viewModelScope.launch {
            withContext(Dispatchers.IO) { PhotoShrink.start(app, photos) }
            // Kept, all of them: their stacks go from every list now, not only after the next count.
            val ids = photos.mapTo(HashSet()) { it.id }
            mutable.update { it.copy(albumCleanup = withoutProtected(it.albumCleanup, ids), deepCleanup = withoutProtected(it.deepCleanup, ids), storyPiles = withoutProtected(it.storyPiles, ids)) }
            message("Shrinking %,d photo%s in the background".format(photos.size, if (photos.size == 1) "" else "s"))
        }

    fun keepPart(video: Video, fromMs: Long, toMs: Long) {
        VideoShrinkWorker.trim(app, video.id, fromMs, toMs)
        message("Saving the part as a new video")
    }

    suspend fun findMoment(video: Video): VideoMoments.Moment? = withContext(Dispatchers.Default) { VideoMoments.find(app, video) }

    fun convertRaws(ids: List<Long>) {
        RawConvertWorker.convert(app, ids)
        message("Saving %,d RAW photo%s as JPEG in the background".format(ids.size, if (ids.size == 1) "" else "s"))
    }

    /** Everything freed so far, for the totals page. */
    suspend fun readTotals() {
        val totals = withContext(Dispatchers.IO) { Saved.totals(app) }
        mutable.update { it.copy(totals = totals) }
    }

    /** Asks Android to take these out of the trash again. */
    fun restoreRequest(items: List<ClearedItem>): IntentSenderRequest? {
        if (Build.VERSION.SDK_INT < 30 || items.isEmpty()) return null
        return try {
            comingBack = items.take(500)
            val intent = MediaStore.createTrashRequest(app.contentResolver, comingBack.map { Uri.parse(it.uri) }, false)
            IntentSenderRequest.Builder(intent.intentSender).build()
        } catch (_: Exception) {
            message("Android could not prepare the restore. Try again.")
            null
        }
    }

    private var comingBack: List<ClearedItem> = emptyList()
    private var forGood: List<ClearedItem> = emptyList()

    /** Asks Android to delete these from the trash now. Android says once more that it is for good. */
    fun deleteForGoodRequest(items: List<ClearedItem>): IntentSenderRequest? {
        if (Build.VERSION.SDK_INT < 30 || items.isEmpty()) return null
        return try {
            forGood = items.take(500)
            val intent = MediaStore.createDeleteRequest(app.contentResolver, forGood.map { Uri.parse(it.uri) })
            IntentSenderRequest.Builder(intent.intentSender).build()
        } catch (_: Exception) {
            message("Android could not prepare this. Try again.")
            null
        }
    }

    /** Back from that question: says what is really gone, not what was asked. */
    fun deletedForGood(ok: Boolean) {
        val asked = forGood
        forGood = emptyList()
        if (!ok || asked.isEmpty()) return
        viewModelScope.launch {
            val left = withContext(Dispatchers.IO) { Cleared.list(app).mapTo(HashSet()) { it.uri } }
            val gone = asked.filter { it.uri !in left }
            message(
                if (gone.isEmpty()) "Nothing was deleted. Try again."
                else "%,d deleted for good, %s freed".format(gone.size, formatBytes(gone.sumOf { it.bytes }))
            )
            loadSpace()
        }
    }

    /** Originals back from the trash go to Smaller copies again, where one of the two can be removed. */
    private fun listRestored() = Replacements.bringBack(app, { Replacements.present(app, it) }, { store.find(it)?.id })

    fun restored(ok: Boolean) {
        val asked = comingBack
        comingBack = emptyList()
        viewModelScope.launch {
            if (ok && asked.isNotEmpty()) {
                val twice =
                    withContext(Dispatchers.IO) {
                        val left = Cleared.list(app).mapTo(HashSet()) { it.uri }
                        val back = asked.filter { it.uri !in left }
                        Saved.restored(app, back)
                        val keys = back.mapTo(HashSet()) { ClearedLog.key(it.uri) }
                        runCatching {
                            listRestored()
                            if (back.any { it.video }) Replacements.relink(app, Videos.list(app))
                        }
                        Replacements.all(app).count { ClearedLog.key(it.originalUri) in keys }
                    }
                readTotals()
                message(if (twice == 0) "Restored" else "Restored. %,d %s a smaller copy. See Smaller copies.".format(twice, if (twice == 1) "has" else "have"))
            }
            loadSpace()
            refresh(force = true)
        }
    }

    @Volatile private var fixingDates = false

    /** Gives the smaller copies the dates of their photos. Stops at the first one Android refuses. */
    fun fixDates() {
        val late = state.value.space.late
        if (fixingDates || late.isEmpty()) return
        fixingDates = true
        viewModelScope.launch {
            message("Fixing the dates of %,d file%s".format(late.size, if (late.size == 1) "" else "s"))
            val done = withContext(Dispatchers.IO) { late.takeWhile { GalleryDates.fix(app, it) }.size }
            fixingDates = false
            message(if (done == late.size) "Fixed the dates of %,d file%s".format(done, if (done == 1) "" else "s") else "Fixed %,d of %,d. This phone refused the next one.".format(done, late.size))
            loadSpace()
        }
    }

    private var dropping: List<Replacements.Done> = emptyList()

    /**
     * The owner prefers these originals: their smaller copies go. A copy is only deleted while its
     * original is there and can be read. Selects made the copies, so Android lets it delete them;
     * ones from before the app was installed again need its question, which is returned.
     */
    suspend fun keepOriginals(chosen: Set<String>): IntentSenderRequest? {
        val all = state.value.space.replaced
        val batch = withContext(Dispatchers.IO) { Replacements.confirmed(all, chosen) { Replacements.copyInfo(app, it.originalUri) != null } }
        val left =
            withContext(Dispatchers.IO) {
                batch.filter { r ->
                    runCatching { app.contentResolver.delete(Uri.parse(r.copy), null, null) }
                    Replacements.copyInfo(app, r.copy) != null
                }
            }
        dropping = batch
        val request =
            if (left.isEmpty() || Build.VERSION.SDK_INT < 30) null
            else
                runCatching { IntentSenderRequest.Builder(MediaStore.createDeleteRequest(app.contentResolver, left.take(500).map { Uri.parse(it.copy) }).intentSender).build() }.getOrNull()
        if (request == null) copiesDropped()
        if (batch.size < all.count { it.key in chosen }) message("Some originals could not be read. Their copies stay.")
        return request
    }

    /** Notes which copies are really gone: those originals are settled. */
    fun copiesDropped() =
        viewModelScope.launch {
            val asked = dropping
            dropping = emptyList()
            val gone =
                withContext(Dispatchers.IO) {
                    val gone = asked.filter { Replacements.copyInfo(app, it.copy) == null }
                    Replacements.forget(app, gone)
                    Replacements.keepOriginals(app, gone.filter { it.kind == Replacements.VIDEO }.map { it.original })
                    store.markUnavailable(gone.mapNotNull { store.find(it.copy)?.id })
                    gone
                }
            if (gone.isNotEmpty()) message("Kept %,d original%s, deleted the smaller cop%s".format(gone.size, if (gone.size == 1) "" else "s", if (gone.size == 1) "y" else "ies"))
            loadSpace()
            refresh(force = true)
        }

    /** Shrinking and converting in the background: progress, and what came of it once done. */
    fun watchWork() {
        val work = WorkManager.getInstance(app)
        viewModelScope.launch {
            combine(work.getWorkInfosForUniqueWorkFlow(VideoShrinkWorker.WORK), work.getWorkInfosForUniqueWorkFlow(RawConvertWorker.WORK), work.getWorkInfosForUniqueWorkFlow(PhotoShrinkWorker.WORK)) { a, b, c -> a + b + c }
                .collect { infos ->
                    val running = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
                    val progress = running?.progress?.let { p -> p.getInt(VideoShrinkWorker.DONE, 0) to p.getInt(VideoShrinkWorker.TOTAL, 0) }
                    val busy = infos.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
                    val was = mutable.value.space.working != null
                    mutable.update { it.copy(space = it.space.copy(working = if (busy) progress ?: (0 to 0) else null)) }
                    if (was && !busy) {
                        loadSpace()
                        val kept = infos.filter { it.state == WorkInfo.State.SUCCEEDED }.sumOf { it.outputData.getInt(VideoShrinkWorker.KEPT, 0) }
                        if (kept > 0 && kept != lastKept) message("${count(kept, "video")} kept at full size: the copy lost HDR, sound or frames")
                        lastKept = kept
                        val failed = infos.filter { it.state == WorkInfo.State.SUCCEEDED }.sumOf { it.outputData.getInt(VideoShrinkWorker.FAILED, 0) }
                        if (failed > 0 && failed != lastFailed) message("%,d video%s could not be made smaller and stay%s as before".format(failed, if (failed == 1) "" else "s", if (failed == 1) "s" else ""))
                        lastFailed = failed
                        val left = infos.filter { it.state == WorkInfo.State.SUCCEEDED }.sumOf { it.outputData.getInt(PhotoShrinkWorker.LEFT, 0) }
                        if (left > 0 && left != lastLeft) message("%,d photo%s not changed. No clear saving.".format(left, if (left == 1) " stays" else "s stay"))
                        lastLeft = left
                    }
                }
        }
    }
}
