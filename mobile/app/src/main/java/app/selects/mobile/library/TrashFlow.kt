package app.selects.mobile.library

import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.result.IntentSenderRequest
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import app.selects.mobile.util.count
import app.selects.mobile.util.formatBytes
import app.selects.mobile.db.Photo
import app.selects.mobile.gallery.MediaAccess
import app.selects.mobile.media.Raws
import app.selects.mobile.cleanup.Cleanup
import app.selects.mobile.cleanup.CleanupCache
import app.selects.mobile.cleanup.CleanupSpared
import app.selects.mobile.cleanup.Cleared
import app.selects.mobile.cleanup.ClearedLog
import app.selects.mobile.cleanup.Saved
import app.selects.mobile.video.Replacements

/**
 * Android's trash questions: what is asked for, checked again just before, and what is noted once
 * the owner answers. [protectedNow] is Clean up's latest protected list.
 */
internal class TrashFlow(
    core: LibraryCore,
    private val protectedNow: () -> Set<Long>,
    private val loadSpace: () -> Job,
    private val readTotals: suspend () -> Unit,
) : LibraryPart(core) {
    private val protectedIds: Set<Long>
        get() = protectedNow()

    private var pendingTrash = emptyList<Photo>()
    /** Asked for together: each request clears the other's list. */
    private var pendingReplaced: List<Replacements.Done> = emptyList()

    /** Which of [photos] the owner kept, as of this moment: the lists on screen may be older. */
    private suspend fun keptNow(photos: List<Photo>): Set<Long> =
        core.deciding.withLock { withContext(Dispatchers.IO) { store.photosById(photos.map { it.id }).filter { it.decision == "keep" }.mapTo(HashSet()) { it.id } } }

    suspend fun trashRequest(selected: Set<Long>, scope: CleanupScope): IntentSenderRequest? {
        if (!canTrash()) return null
        val groups = (if (scope == CleanupScope.DEEP) state.value.deepCleanup else state.value.albumCleanup) + state.value.storyPiles
        // Checked again now: a photo starred or marked "never suggest" since the count stays.
        val asked = groups.flatMap { it.candidates + listOfNotNull(it.keeper) }.filter { it.id in selected }.distinctBy { it.id }
        val protected = withContext(Dispatchers.IO) { protectedIds + core.favouriteIds(asked) + CleanupSpared.protectedIn(CleanupSpared.read(app), asked).map { it.id } } + keptNow(asked)
        val batch =
            Cleanup.allowedSelection(groups, selected, protected)
                .filter { MediaAccess.direct(Uri.parse(it.uri)) }
                .take(500)
        if (batch.isEmpty()) return null
        return trashIntent(batch.map { it.uri }) {
            pendingTrash = batch
            pendingReplaced = emptyList()
        }
    }

    /**
     * RAW files that can go because their JPEG is there. Checked again now: the list may be a saved
     * one, and a RAW whose JPEG has gone since is the only copy.
     */
    suspend fun trashRawsRequest(chosen: List<Photo>): IntentSenderRequest? {
        val still =
            withContext(Dispatchers.IO) {
                fun stem(p: Photo) = p.name.substringBeforeLast('.').lowercase()
                val stems = chosen.mapTo(HashSet(), ::stem)
                // Only their own JPEGs are looked up.
                val gallery = store.catalog().filter { it.source == "gallery" && (stem(it) !in stems || !MediaAccess.isGone(app, it)) }
                val protected = protectedIds + CleanupSpared.protectedIn(CleanupSpared.read(app), gallery).map { it.id }
                Raws.split(gallery, Raws.favourites(app), protected = protected).withCopy.mapTo(HashSet()) { it.id }
            }
        val batch = chosen.filter { it.id in still }
        if (batch.size < chosen.size) message("%,d RAW file%s without a copy now, or protected, stay".format(chosen.size - batch.size, if (chosen.size - batch.size == 1) "" else "s"))
        return if (batch.isEmpty()) null else trashPhotosRequest(batch)
    }

    /**
     * Android's own trash prompt for these photos (recoverable for 30 days). What the owner has kept
     * since the list was made stays; [suggested] lists also leave what is starred or protected.
     */
    suspend fun trashPhotosRequest(photos: List<Photo>, suggested: Boolean = false): IntentSenderRequest? {
        if (!canTrash()) return null
        val kept = keptNow(photos)
        val going = photos.filter { it.id !in kept }.let { if (suggested) withContext(Dispatchers.IO) { core.unprotected(it) } else it }
        if (going.size < photos.size) (photos.size - going.size).let { message("%,d photo%s you kept or protected stay%s".format(it, if (it == 1) "" else "s", if (it == 1) "s" else "")) }
        val batch = going.filter { MediaAccess.direct(Uri.parse(it.uri)) }.take(500)
        if (batch.isEmpty()) return null
        return trashIntent(batch.map { it.uri }) {
            pendingTrash = batch
            pendingReplaced = emptyList()
        }
    }

    /**
     * Asks Android to move the [chosen] originals that now have a smaller copy to the trash. Each
     * copy is checked again first: an original whose copy is gone or empty stays where it is.
     */
    suspend fun trashReplacedRequest(chosen: Set<String>): IntentSenderRequest? {
        if (!canTrash()) return null
        val all = state.value.space.replaced
        val batch = withContext(Dispatchers.IO) { Replacements.confirmed(all, chosen) { Replacements.copyInfo(app, it.copy) != null } }.take(500)
        val missing = all.count { it.key in chosen } - batch.size
        if (missing > 0) {
            message("%,d cop%s could not be read, so %s original%s stay%s".format(missing, if (missing == 1) "y" else "ies", if (missing == 1) "its" else "their", if (missing == 1) "" else "s", if (missing == 1) "s" else ""))
            loadSpace()
        }
        if (batch.isEmpty()) return null
        return trashIntent(batch.map { it.originalUri }) {
            // Kept apart from [pendingTrash]: a video original's id is MediaStore's, not a photo row.
            pendingTrash = emptyList()
            pendingReplaced = batch
        }
    }

    /** Android 11 or later; otherwise says to use the gallery app. */
    @ChecksSdkIntAtLeast(api = 30)
    private fun canTrash(): Boolean {
        if (Build.VERSION.SDK_INT >= 30) return true
        message("Needs Android 11 or later. Delete them in your gallery app.")
        return false
    }

    /** Android's trash question for [uris]. [made] runs once it is made, before it is asked. */
    @RequiresApi(30)
    private fun trashIntent(uris: List<String>, made: () -> Unit): IntentSenderRequest? =
        try {
            val intent = MediaStore.createTrashRequest(app.contentResolver, uris.map { Uri.parse(it) }, true)
            made()
            IntentSenderRequest.Builder(intent.intentSender).build()
        } catch (_: Exception) {
            message("Android could not prepare the trash request. Try again.")
            null
        }

    fun trashResult(approved: Boolean) =
        viewModelScope.launch {
            val batch = pendingTrash
            val replacedNow = pendingReplaced
            // Cancelled or not, the request is over: nothing stays pending for the next one.
            pendingTrash = emptyList()
            pendingReplaced = emptyList()
            if (!approved) return@launch
            val moved = withContext(Dispatchers.IO) { batch.filter { MediaAccess.isTrashed(app, Uri.parse(it.uri)) } }
            val movedOriginals = withContext(Dispatchers.IO) { replacedNow.filter { MediaAccess.isTrashed(app, Uri.parse(it.originalUri)) } }
            // Only photo row ids go to the photo table; a video original has none there.
            val rows = moved.map { it.id } + Replacements.photoRowIds(movedOriginals)
            val bytes = moved.sumOf { it.bytes } + movedOriginals.sumOf { it.originalBytes.takeIf { b -> b > 0 } ?: it.saved }
            val cleared = moved.size + movedOriginals.size
            withContext(Dispatchers.IO) {
                store.markUnavailable(rows)
                // Recently cleared lists only what Selects put in the trash.
                ClearedLog.record(app, moved.map { it.uri } + movedOriginals.map { it.originalUri })
                Saved.add(app, moved.map { Saved.Entry(it.uri, Saved.Kind.CLEARED, it.bytes) } + movedOriginals.map { Saved.Entry(it.originalUri, Saved.kindOf(it), Saved.freedBy(it)) })
                Replacements.setAside(app, movedOriginals)
            }
            readTotals()
            if (cleared > 0) {
                val noun = if (movedOriginals.isNotEmpty() && moved.isEmpty()) "original" else "item"
                message("Cleared %s · %s · in Recently cleared for %d days".format(count(cleared, noun), formatBytes(bytes), Cleared.TRASH_DAYS))
            }
            // Gone from Clean up at once; the full recount follows in the background.
            val gone = rows.toHashSet()
            mutable.update {
                it.copy(
                    albumCleanup = CleanupCache.drop(it.albumCleanup, gone),
                    deepCleanup = CleanupCache.drop(it.deepCleanup, gone),
                    freedBytes = it.freedBytes + bytes,
                    freedPhotos = it.freedPhotos + cleared,
                )
            }
            loadSpace()
            refresh(force = true)
        }
}
