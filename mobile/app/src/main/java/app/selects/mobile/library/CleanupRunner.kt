package app.selects.mobile.library

import app.selects.mobile.ml.SmartsStore
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.selects.mobile.util.count
import app.selects.mobile.work.Work
import app.selects.mobile.db.Photo
import app.selects.mobile.db.TextStore
import app.selects.mobile.gallery.AlbumSource
import app.selects.mobile.gallery.AlbumSources
import app.selects.mobile.media.PhotoShrink
import app.selects.mobile.cull.PhotoSignals
import app.selects.mobile.cleanup.Cleanup
import app.selects.mobile.cleanup.CleanupCache
import app.selects.mobile.cleanup.CleanupGroup
import app.selects.mobile.cleanup.CleanupSpared
import app.selects.mobile.google.GoogleBatches
import app.selects.mobile.TextWorker

/**
 * Clean up's piles: counted in the background whenever photos change, with the last count on
 * screen meanwhile. Owns what was last counted ([lastGallery], [lastTracked], [protectedIds]).
 */
internal class CleanupRunner(core: LibraryCore, private val sorter: TripSorter, private val space: SpaceController) : LibraryPart(core) {
    private var cleanupKey = 0
    private var cleanupJob: Job? = null
    private var cleanupNext: Pair<List<Photo>, List<Photo>>? = null
    var lastGallery: List<Photo> = emptyList()
        private set
    var lastTracked: List<Photo> = emptyList()
        private set
    /** Photos that may never be suggested, as of the last Clean up run. */
    var protectedIds: Set<Long> = emptySet()
        private set

    /**
     * Opens Clean up onto what it last found, from a read of just the photos in it. The fresh count
     * replaces it when it is done. What was starred or protected since is left out already.
     */
    suspend fun quickCleanup() {
        val saved =
            withContext(Dispatchers.IO) {
                CleanupCache.load(app) { ids ->
                    val held = GoogleBatches.hidden(app)
                    store.photosById(ids).filter { it.uri !in held }
                }?.let { s ->
                    val all = ((s.albums + s.deep + s.story).flatMap { it.candidates } + s.rawCopies + s.oldRaws).distinctBy { it.id }
                    val kept = s.untouchable + core.favouriteIds(all) + CleanupSpared.protectedIn(CleanupSpared.read(app), all).map { it.id }
                    val safe = kept + PhotoShrink.settled(app, all)
                    s.copy(
                        albums = withoutProtected(s.albums, safe), deep = withoutProtected(s.deep, safe), story = withoutProtected(s.story, safe),
                        rawCopies = s.rawCopies.filter { it.id !in kept }, oldRaws = s.oldRaws.filter { it.id !in kept },
                        untouchable = kept,
                    )
                }
            } ?: return
        // Until the fresh count says otherwise.
        if (cleanupKey == 0) protectedIds = protectedIds + saved.untouchable
        mutable.update {
            if (it.cleanupReady) it
            else
                it.copy(
                    albumCleanup = saved.albums,
                    deepCleanup = saved.deep,
                    storyPiles = it.storyPiles.ifEmpty { saved.story },
                    cleanupReady = true,
                    cleanupUpdating = true,
                    deepRequested = Work.deepRequested(app),
                    deepAvailable = it.deepAvailable || saved.deep.isNotEmpty(),
                )
        }
        if (!mutable.value.space.loaded) space.loadSpace(emptyList(), saved)
    }

    /**
     * Cleanup scans every photo (seconds on a big library). It runs in the background and only
     * when photos changed. Meanwhile the last results stay on screen: first from a saved copy, so
     * the tab opens instantly, then from the previous run, minus photos that are gone.
     */
    fun cleanupLater(tracked: List<Photo>, gallery: List<Photo>) {
        // One scan at a time. A scan cannot be stopped part way, so cancelling and starting
        // another left several running at once on a big library, until memory ran out.
        cleanupNext = tracked to gallery
        if (cleanupJob?.isActive == true) return
        cleanupJob =
            viewModelScope.launch {
                while (true) {
                    val (t, g) = cleanupNext ?: break
                    cleanupNext = null
                    cleanupOnce(t, g)
                }
            }
    }

    private suspend fun cleanupOnce(tracked: List<Photo>, gallery: List<Photo>) {
        // Bursts kept whole in less space: neither the originals nor the copies come up again.
        val settled = withContext(Dispatchers.IO) { PhotoShrink.settled(app, gallery) }
        // Tags of received images (WhatsApp, downloads) feed the junk piles; they arrive
        // in the background, so how many there are is part of what decides a rerun.
        val received = gallery.filter { AlbumSources.classify(it) != AlbumSource.PERSONAL }
        val tags = withContext(Dispatchers.IO) { runCatching { SmartsStore(store).tags(received.map { it.id }) }.getOrDefault(emptyMap()) }
        val spared = CleanupSpared.read(app)
        // Text read from screenshots, tickets and documents (by TextWorker, in the background).
        val texts = withContext(Dispatchers.IO) { runCatching { TextStore(app).use { it.all() } }.getOrDefault(emptyMap()) }
        // Never suggested: the phone's favourites, photos in a trip's Best, and "never suggest this".
        val favourites = withContext(Dispatchers.IO) { core.favouriteIds(gallery) }
        val best = mutable.value.culls.values.flatMapTo(HashSet()) { c -> c.best.map { it.photo.id } }
        val protected = favourites + best + CleanupSpared.protectedIn(spared, gallery).map { it.id }
        protectedIds = protected
        mutable.update { it.copy(storyPiles = withoutProtected(it.storyPiles, protected + settled)) }
        // What each trip's photos show and who is in them: bursts are found by it.
        val seen = HashMap<Long, PhotoSignals>().also { map -> mutable.value.culls.values.forEach { map += it.signals } }
        val looks = withContext(Dispatchers.IO) { sorter.looksOf(gallery).mapNotNull { (id, r) -> r.look?.let { id to it } }.toMap() }
        val key = (((((((gallery.hashCode() * 31 + tracked.size) * 31 + tags.size) * 31 + spared.ids.size) * 31 + texts.size) * 31 + protected.hashCode()) * 31 + seen.size) * 31 + settled.hashCode()) * 31 + looks.hashCode()
        if (key == cleanupKey) {
            mutable.update { it.copy(cleanupUpdating = false) }
            return
        }
        if (mutable.value.cleanupReady) {
            val present = gallery.mapTo(HashSet()) { it.id }
            mutable.update {
                it.copy(albumCleanup = CleanupCache.prune(it.albumCleanup, present), deepCleanup = CleanupCache.prune(it.deepCleanup, present))
            }
        }
        mutable.update { it.copy(cleanupUpdating = it.cleanupReady) }
        val result =
            withContext(Dispatchers.Default) {
                val junk = Cleanup.junk(received, tags, protected)
                // Tags of any other photo are read only when a rule asks, and kept for this run.
                val smarts = SmartsStore(store)
                val asked = HashMap<Long, Map<String, Float>?>()
                val tagsOf = { id: Long ->
                    if (id in asked) asked[id]
                    else (tags[id] ?: runCatching { smarts.tags(listOf(id))[id] }.getOrNull()).also { asked[id] = it }
                }
                // Junk from WhatsApp and downloads shows in both views: it is never in an album.
                val notes = Cleanup.notes(gallery, texts, tagsOf, protected = protected)
                // Notes, like junk, show in both views: tickets and IDs are rarely in an album.
                fun bursts(photos: List<Photo>): List<CleanupGroup> {
                    val open = if (settled.isEmpty()) photos else photos.filter { it.id !in settled }
                    return Cleanup.withBursts(Cleanup.suggestions(open, tagsOf = tagsOf, protected = protected, looks = looks), open, seen, protected)
                }
                val albums = Cleanup.withNotes(bursts(tracked) + junk, notes)
                val deep = Cleanup.withNotes(bursts(gallery) + junk, notes)
                // What the owner chose to keep ("photos like this") stays out.
                if (spared.ids.isEmpty()) albums to deep
                else {
                    val asking = (albums + deep).filter { it.keeper == null && it.kind in spared.examples }.flatMap { g -> g.candidates.map { it.id } }
                    val vectors = runCatching { embeddings(asking + spared.exampleIds) }.getOrDefault(emptyMap())
                    CleanupSpared.apply(albums, spared, vectors) to CleanupSpared.apply(deep, spared, vectors)
                }
            }
        cleanupKey = key
        mutable.update { it.copy(albumCleanup = result.first, deepCleanup = result.second, cleanupReady = true, cleanupUpdating = false) }
        lastGallery = gallery
        lastTracked = tracked
        // The RAW piles belong to these same photos: saved together.
        space.loadSpace().join()
        TextWorker.start(app)
        withContext(Dispatchers.IO) { runCatching { mutable.value.let { s -> CleanupCache.write(app, CleanupCache.Saved(result.first, result.second, s.storyPiles, s.space.rawCopies, s.space.oldRaws, s.space.protectedPhotos, protectedIds)) } } }
    }

    /**
     * "Never suggest this" ([on]) or take it back. Remembered at once; the piles on screen stay as
     * they are, so the photo can be ticked again, and the next count leaves it out.
     */
    fun protectPhoto(photo: Photo, on: Boolean) =
        viewModelScope.launch(Dispatchers.IO) {
            if (on) CleanupSpared.protect(app, listOf(photo)) else CleanupSpared.unprotect(app, listOf(photo))
        }

    /** From the Protected photos list: suggest these again from the next count. */
    fun unprotect(photos: List<Photo>) =
        viewModelScope.launch {
            withContext(Dispatchers.IO) { CleanupSpared.unprotect(app, photos) }
            message("${count(photos.size, "photo")} can be suggested again")
            space.loadSpace()
            cleanupKey = 0
            if (lastGallery.isNotEmpty()) cleanupLater(lastTracked, lastGallery)
        }

    /** Unit image embeddings of these photos; photos not read yet are absent. */
    private fun embeddings(ids: Collection<Long>): Map<Long, FloatArray> =
        SmartsStore(store).load(ids).mapNotNull { (id, s) -> s.embedding?.let { id to it } }.toMap()

    /** [pile] ordered by likeness to [example], or null when [example] has not been read yet. */
    suspend fun photosLike(example: Photo, pile: List<Photo>): List<Pair<Photo, Float>>? =
        withContext(Dispatchers.IO) {
            val vectors = runCatching { embeddings(pile.map { it.id } + example.id) }.getOrDefault(emptyMap())
            vectors[example.id]?.let { CleanupSpared.like(it, pile.filter { p -> p.id != example.id }, vectors) }
        }

    /** Leaves [ids] (and, from now on, photos like [example]) out of the [kind] pile. */
    fun spare(kind: String, example: Photo, ids: Set<Long>) {
        val all = ids + example.id
        val spared = CleanupSpared.Spared(all, emptyMap())
        mutable.update { it.copy(albumCleanup = CleanupSpared.apply(it.albumCleanup, spared, emptyMap()), deepCleanup = CleanupSpared.apply(it.deepCleanup, spared, emptyMap())) }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { CleanupSpared.add(app, kind, example.id, all) }
            message("Keeping %,d photo%s like this".format(all.size, if (all.size == 1) "" else "s"))
        }
    }

    /** Text read from photos in the background: the piles are counted again once it is done. */
    fun watchText() {
        val work = WorkManager.getInstance(app)
        viewModelScope.launch {
            var wasReading = false
            work.getWorkInfosForUniqueWorkFlow(TextWorker.WORK).collect { infos ->
                val reading = infos.any { it.state == WorkInfo.State.RUNNING }
                if (wasReading && !reading && lastGallery.isNotEmpty()) cleanupLater(lastTracked, lastGallery)
                wasReading = reading
            }
        }
    }
}
