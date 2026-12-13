package app.selects.mobile

import app.selects.mobile.ml.ChipFiles
import app.selects.mobile.ml.ModelStore
import app.selects.mobile.ml.Taste
import app.selects.mobile.ml.LearnedTaste
import app.selects.mobile.ml.SmartsWorker
import app.selects.mobile.ui.PhotoWho
import app.selects.mobile.faces.FaceStore
import app.selects.mobile.faces.ArtPeople
import app.selects.mobile.faces.Person as FacePerson
import android.app.Application
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.result.IntentSenderRequest
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.selects.mobile.faces.Faces
import app.selects.mobile.faces.Questions
import app.selects.mobile.ml.AesHead
import app.selects.mobile.ml.Smarts
import app.selects.mobile.ml.SmartsStore
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One album card: the grouping result plus how it reads on screen. */
data class Album(
    val group: SmartGroup,
    val title: String,
    val subtitle: String,
    /** Detail-page subtitle: always includes the dates. */
    val detail: String,
    val covers: List<Photo>,
    val year: Int,
    val renamed: Boolean,
) {
    val key: String
        get() = group.key

    val photos: List<Photo>
        get() = group.photos
}

/**
 * A trip sorted into piles. The owner's own keep and reject decisions feed the culling (see
 * [Culling.trip]) and always win over the automatic verdict. [moments] is the coverage strip.
 */
data class TripCull(
    val verdicts: List<Verdict>,
    val signals: Map<Long, PhotoSignals> = emptyMap(),
    val stacks: List<Stack> = emptyList(),
    val moments: List<TripMoment> = emptyList(),
    /** How far the photos that may lead the trip lean, in degrees, where they have a clear horizon. */
    val tilt: Map<Long, Double> = emptyMap(),
    /** Photos from the way there and back: only for the cover, when the trip has nothing fit for one. */
    val way: List<Photo> = emptyList(),
) {
    val best = verdicts.filter { it.pile == Pile.BEST }.sortedWith(compareBy<Verdict> { it.photo.taken }.thenBy { it.photo.id })
    /** Runners-up that just missed Best, each with [Verdict.missed]. */
    val closeCalls = verdicts.filter { it.closeCall && it.pile != Pile.BEST }.sortedWith(compareBy<Verdict> { it.photo.taken }.thenBy { it.photo.id })
    /** The same photos, the one that should stand for the trip first; [best] is in trip order. */
    val covers: List<Photo> by lazy { Covers.withView(Covers.rank(best, signals, tilt), way, signals) }
    /** [best] in the order of [covers]: the most beautiful first. */
    val strongest: List<Verdict> by lazy { best.associateBy { it.photo.id }.let { by -> covers.mapNotNull { by[it.id] } } }
    val review = verdicts.filter { it.pile == Pile.REVIEW }
    val rejected = verdicts.filter { it.pile == Pile.REJECTED }
    val toReview: Int
        get() = review.size
    val rejectedBytes: Long
        get() = rejected.sumOf { it.photo.bytes }

    companion object {
        fun of(verdicts: List<Verdict>, signals: Map<Long, PhotoSignals> = emptyMap(), stacks: List<Stack> = emptyList(), moments: List<TripMoment> = emptyList()) =
            TripCull(
                verdicts.map { v ->
                    when (v.photo.decision) {
                        "keep" -> if (v.pile == Pile.REJECTED || v.pile == Pile.REVIEW) v.copy(pile = Pile.KEPT, reason = "You kept this") else v
                        "reject" -> v.copy(pile = Pile.REJECTED, reason = "You rejected this")
                        else -> v
                    }
                },
                signals,
                stacks,
                moments,
            )
    }
}

/** A person found in the photos, with the face used as their avatar. */
data class PersonCard(val person: app.selects.mobile.faces.Person, val cover: Photo?, val face: app.selects.mobile.faces.Face?)


/** A face seen once or twice that matched nobody well enough: [likely] are people it resembles, most alike first. */
data class StrayCard(val card: PersonCard, val photos: List<Photo>, val likely: List<Pair<Long, Float>>)


private data class LoadedPeople(
    val people: List<PersonCard>,
    val hidden: List<PersonCard>,
    val art: List<PersonCard>,
    val me: Long?,
    val confirmed: Boolean,
)

enum class CleanupScope {
    ALBUMS,
    DEEP,
}

/** What Clean up's Free up space section shows. */
data class Space(
    val loaded: Boolean = false,
    val videoAccess: Boolean = true,
    val bigVideos: List<Video> = emptyList(),
    /** Every video above 480p, for Big videos' own size and age filters. */
    val videos: List<Video> = emptyList(),
    val longVideos: List<Video> = emptyList(),
    val rawCopies: List<Photo> = emptyList(),
    val oldRaws: List<Photo> = emptyList(),
    val replaced: List<Replacements.Done> = emptyList(),
    /** Smaller copies that other apps list as new, see [GalleryDates]. */
    val late: List<GalleryDates.Late> = emptyList(),
    /** Videos the owner kept as they are over a smaller copy: not suggested for shrinking again. */
    val keptOriginals: Set<Long> = emptySet(),
    /** What Selects moved to the phone's trash, restorable for up to 30 days. */
    val cleared: List<ClearedItem> = emptyList(),
    /** Photos the owner told Clean up never to suggest. */
    val protectedPhotos: List<Photo> = emptyList(),
    /** Shrinking or converting right now: done of total, or null. */
    val working: Pair<Int, Int>? = null,
) {
    val videoSaving: Long
        get() = bigVideos.sumOf { Videos.saving(it) }
    val replacedSaving: Long
        get() = replaced.sumOf { it.saved }
    /** Originals whose copy is the whole thing (shrunk, or a JPEG of a RAW): the easy ones. */
    val replacedWhole: List<Replacements.Done>
        get() = replaced.filter { !it.isCut }
}

data class UiState(
    val loaded: Boolean = false,
    val hasAccess: Boolean = false,
    val fullAccess: Boolean = false,
    val locationAccess: Boolean = false,
    val folders: List<FolderInfo> = emptyList(),
    val albums: List<Album> = emptyList(),
    val trackedCount: Int = 0,
    val galleryCount: Int = 0,
    val scan: JobProgress? = null,
    val analysis: JobProgress? = null,
    /** Reading received images (WhatsApp, downloads) for Clean up. */
    val received: JobProgress? = null,
    val scanning: Boolean = false,
    val analyzing: Boolean = false,
    val paused: Boolean = false,
    val queued: Int = 0,
    val albumCleanup: List<CleanupGroup> = emptyList(),
    val deepCleanup: List<CleanupGroup> = emptyList(),
    val deepRequested: Boolean = false,
    val deepAvailable: Boolean = false,
    val culls: Map<String, TripCull> = emptyMap(),
    val homeTowns: List<HomeTown> = emptyList(),
    /** The home found from photo history, shown beside the ones the owner added. */
    val detectedHome: String? = null,
    /** False when no home town is set and none has 100+ days of photos: Trips asks for one. */
    val homeKnown: Boolean = true,
    /** What startup is doing right now, shown instead of a blank screen. */
    val stage: String? = null,
    val cleanupReady: Boolean = false,
    /** Results on screen are from before the latest photos; fresh ones are being worked out. */
    val cleanupUpdating: Boolean = false,
    /** Space freed through Clean up since the app opened, for the running total. */
    val freedBytes: Long = 0,
    val freedPhotos: Int = 0,
    /** Everything Selects has freed, ever. */
    val totals: Saved.Totals = Saved.Totals(),
    /** Free up space: videos worth shrinking, RAW files, and originals that now have a smaller copy. */
    val space: Space = Space(),
    /** Per trip: photos that repeat one of its best ("beyond the story"). */
    val storyPiles: List<CleanupGroup> = emptyList(),
    val people: List<PersonCard> = emptyList(),
    /** Photos where everyone is a marked stranger, offered for deleting from People. */
    val strangerPhotos: List<Photo> = emptyList(),
    /** False until the face list has been read once; the People tab shows placeholders. */
    val peopleLoaded: Boolean = false,
    val hiddenPeople: List<PersonCard> = emptyList(),
    /** Person to the number of faces that may be theirs. */
    val doubts: Map<Long, Int> = emptyMap(),
    /** People who look like statues, idols or paintings, suggested for moving out of People. */
    val artHints: List<PersonCard> = emptyList(),
    /** Saved card details per trip, shown until this session's sort is ready. */
    val glances: Map<String, TripGlance> = emptyMap(),
    /** Who the owner is; [meConfirmed] false while it is only the most frequent face. */
    val meId: Long? = null,
    val meConfirmed: Boolean = false,
    val message: String? = null,
) {
    val working: Boolean
        get() = scanning || analyzing

    /**
     * The progress line is for real work: a batch of new photos being prepared, or a pause. The
     * routine check for new photos on every open stays silent.
     */
    val showProgress: Boolean
        get() {
            if (paused) return true
            if (!analyzing) return false
            val job = analysis
            val left = if (job != null && job.status == "running") job.total - job.done else 0
            return queued >= PROGRESS_MIN || left >= PROGRESS_MIN
        }

    companion object {
        const val PROGRESS_MIN = 25
    }
}

class LibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application
    private val store = PhotoStore(application)
    /** All of this screen's background work; the store closes only once it has finished. */
    private val scopeJob: Job = viewModelScope.coroutineContext[Job]!!
    private val zone = ZoneId.systemDefault()
    private val mutable = MutableStateFlow(UiState())
    val state = mutable.asStateFlow()
    private val lock = Mutex()
    private val peopleLock = Mutex()
    private var catalog: List<Photo> = emptyList()
    private var groups: List<SmartGroup> = emptyList()
    private var groupsKey = 0
    private var homeKnown = true
    private var places: OfflinePlaces? = null
    private val cullCache = mutableMapOf<String, Pair<Int, TripCull>>()
    private var pendingTrash = emptyList<Photo>()
    private var lastFull = 0L
    private var progressLoop: Job? = null
    private var cleanupKey = 0
    private var cleanupJob: Job? = null
    private var cleanupNext: Pair<List<Photo>, List<Photo>>? = null
    private var lastGallery: List<Photo> = emptyList()
    private var lastKept = 0
    private var lastFailed = 0
    private var lastLeft = 0
    private var lastTracked: List<Photo> = emptyList()
    private var pendingReplaced: List<Replacements.Done> = emptyList()
    private val smartsCache = HashMap<Long, PhotoSignals>()
    /** The smarts table's (row count, latest change) when it was last read; see [refreshSmarts]. */
    private var smartsStamp: Pair<Int, Long>? = null
    private val smartsTried = HashSet<Long>()

    init {
        val work = WorkManager.getInstance(application)
        viewModelScope.launch {
            combine(
                    work.getWorkInfosForUniqueWorkFlow(SCAN_WORK),
                    work.getWorkInfosForUniqueWorkFlow(ANALYSIS_WORK),
                    work.getWorkInfosForUniqueWorkFlow(SMARTS_WORK),
                ) { scan, analysis, smarts -> active(scan) to (active(analysis) || active(smarts)) }
                .collect { (scanning, analyzing) ->
                    val wasWorking = mutable.value.working
                    mutable.update { it.copy(scanning = scanning, analyzing = analyzing) }
                    if (scanning || analyzing) watchProgress()
                    // Work finished: show the final albums and cleanup results.
                    if (wasWorking && !scanning && !analyzing) refresh(force = true)
                }
        }
        viewModelScope.launch {
            refresh(force = true)
            start()
        }
        // Focus and light measured: sort again with them.
        viewModelScope.launch {
            var was = false
            work.getWorkInfosForUniqueWorkFlow(LookWorker.WORK).collect { infos ->
                val now = infos.any { it.state == WorkInfo.State.RUNNING }
                if (was && !now) refresh(force = true)
                was = now
            }
        }
        // An update that no longer carries the AI chip's files, on a phone that uses them.
        viewModelScope.launch(Dispatchers.IO) {
            if (ModelStore(app).root.list()?.isNotEmpty() == true && ChipFiles.missing(app)) ChipFiles.start(app)
        }
        viewModelScope.launch {
            readTotals()
        }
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
                        if (kept > 0 && kept != lastKept) message("%,d video%s kept at full size: the copy lost HDR, sound or frames".format(kept, if (kept == 1) "" else "s"))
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
        // New text read from photos: Clean up's Done and Sensitive piles are worked out again.
        viewModelScope.launch {
            var wasReading = false
            work.getWorkInfosForUniqueWorkFlow(TextWorker.WORK).collect { infos ->
                val reading = infos.any { it.state == WorkInfo.State.RUNNING }
                if (wasReading && !reading && lastGallery.isNotEmpty()) cleanupLater(lastTracked, lastGallery)
                wasReading = reading
            }
        }
    }

    private fun active(infos: List<WorkInfo>) =
        infos.any {
            it.state == WorkInfo.State.RUNNING ||
                it.state == WorkInfo.State.ENQUEUED ||
                it.state == WorkInfo.State.BLOCKED
        }

    /** Light updates while working; the full catalog reloads at most every 15 seconds. */
    private fun watchProgress() {
        if (progressLoop?.isActive == true) return
        progressLoop =
            viewModelScope.launch {
                while (mutable.value.working) {
                    val jobs = withContext(Dispatchers.IO) { store.jobs() }
                    mutable.update { state ->
                        state.copy(
                            scan = jobs.firstOrNull { it.key == "scan" },
                            analysis = activeJob(jobs),
                            received = jobs.firstOrNull { it.key == SmartsWorker.RECEIVED_KEY },
                        )
                    }
                    // Reloading the whole library is heavy; while work runs, once a minute is plenty.
                    if (System.currentTimeMillis() - lastFull > 60_000) refresh()
                    delay(1_000)
                }
            }
    }

    /** Checks for new photos when the app opens. Unchanged photos are not read again. */
    fun start() {
        if (!MediaAccess.any(app) || Work.paused(app)) return
        if (!mutable.value.scanning) Work.scan(app)
    }

    fun onAccessChanged() {
        viewModelScope.launch {
            refresh(force = true)
            start()
        }
    }

    fun refresh(force: Boolean = false) =
        viewModelScope.launch {
            lock.withLock {
                if (!force && System.currentTimeMillis() - lastFull < 5_000) return@withLock
                lastFull = System.currentTimeMillis()
                val first = !mutable.value.loaded
                if (first && groupsKey == 0) {
                    if (!mutable.value.peopleLoaded) viewModelScope.launch { loadPeople(art = false) }
                    viewModelScope.launch { quickCleanup() }
                    quickStart()
                }
                val loaded =
                    withContext(Dispatchers.IO) {
                        Triple(store.catalog(), store.jobs(), store.albumNames())
                    }
                catalog = loaded.first
                val names = loaded.third
                val gallery = catalog.filter { it.source == "gallery" }
                val tracked = Folders.tracked(app) ?: Folders.defaults(gallery)
                // Photos of a trip cut off at the end of a Google batch stay out until the rest has come.
                val held = GoogleBatches.hidden(app)
                val trackedPhotos = withContext(Dispatchers.Default) { BorrowedPlaces.fill(gallery.filter { it.albumId in tracked && it.uri !in held }, gallery) }
                // Videos and RAW files need only the saved photo list, not the rescan below.
                if (!mutable.value.space.loaded || spaceSaved) loadSpace(gallery)
                // Open straight onto the last trip list; the fresh grouping below replaces it.
                if (first && groupsKey == 0) {
                    val saved = withContext(Dispatchers.IO) { TripsCache.read(app, trackedPhotos) }
                    if (saved != null) {
                        val albums = withContext(Dispatchers.Default) { saved.map { album(it, names) } }
                        mutable.update { state ->
                            state.copy(
                                loaded = true,
                                stage = null,
                                hasAccess = MediaAccess.any(app),
                                fullAccess = MediaAccess.full(app),
                                locationAccess = MediaAccess.location(app),
                                albums = albums,
                                trackedCount = trackedPhotos.size,
                                galleryCount = gallery.size,
                                paused = Work.paused(app),
                            )
                        }
                    }
                }
                val quiet = mutable.value.loaded
                fun stage(text: String) {
                    if (first && !quiet) mutable.update { it.copy(stage = text) }
                }
                stage("Finding your trips in %,d photos".format(trackedPhotos.size))
                val index = places ?: withContext(Dispatchers.IO) { runCatching { OfflinePlaces.load(app) }.getOrNull() }
                places = index
                val towns = AppSettings.homeTowns(app)
                val byCity = AppSettings.tripsAbroadByCity(app)
                val key = ((trackedPhotos.hashCode() * 31 + (index != null).hashCode()) * 31 + towns.hashCode()) * 31 + byCity.hashCode()
                if (key != groupsKey) {
                    groups =
                        withContext(Dispatchers.Default) {
                            val plan =
                                SmartGrouping.plan(
                                    trackedPhotos,
                                    zone,
                                    { lat, lon -> index?.lookup(lat, lon)?.place?.country },
                                    towns.map { it.latitude to it.longitude },
                                    { lat, lon -> index?.lookup(lat, lon)?.place?.name },
                                    byCity,
                                )
                            homeKnown = plan.homeKnown
                            val home = plan.homeCountries.firstOrNull() ?: index?.homeCountry(trackedPhotos)
                            val named =
                                plan.groups.map { group ->
                                    if (index == null) group
                                    else AlbumNaming.name(group) { index.labelFor(it, home) }
                                }
                            // A journey is named from its trips: their state, part of India, or part of the world.
                            val byKey = named.associateBy { it.key }
                            named.map { group ->
                                if (group.kind != GroupKind.JOURNEY) group
                                else {
                                    val stops = group.chapters.mapNotNull(byKey::get).map { trip -> JourneyNaming.stop(trip) { lat, lon -> index?.lookup(lat, lon)?.place } }
                                    group.copy(place = JourneyNaming.title(stops, plan.homeCountries))
                                }
                            }
                        }
                    groupsKey = key
                    withContext(Dispatchers.IO) { runCatching { TripsCache.write(app, groups) } }
                }
                val albums = withContext(Dispatchers.Default) { groups.map { album(it, names) } }
                // Trips show now; sorting and cleanup follow without holding the screen.
                mutable.update { state ->
                    state.copy(
                        loaded = true,
                        stage = null,
                        hasAccess = MediaAccess.any(app),
                        fullAccess = MediaAccess.full(app),
                        locationAccess = MediaAccess.location(app),
                        folders = Folders.list(gallery, tracked),
                        albums = albums,
                        trackedCount = trackedPhotos.size,
                        galleryCount = gallery.size,
                        scan = loaded.second.firstOrNull { it.key == "scan" },
                        analysis = activeJob(loaded.second),
                        received = loaded.second.firstOrNull { it.key == SmartsWorker.RECEIVED_KEY },
                        paused = Work.paused(app),
                        queued = catalog.count { it.status == "queued" },
                        deepRequested = Work.deepRequested(app),
                        deepAvailable = gallery.any { it.albumId !in tracked && it.status == "ready" },
                        homeTowns = towns,
                        homeKnown = homeKnown,
                    )
                }
                viewModelScope.launch {
                    loadPeople()
                    regroupAfterUpdate()
                }
                val culls = withContext(Dispatchers.Default) { culls(albums) }
                withContext(Dispatchers.IO) {
                    runCatching {
                        TripsCache.writeGlances(app, culls.mapValues { (_, c) -> TripGlance(c.best.size, c.toReview, c.covers.take(3).map { it.id }) })
                    }
                }
                val detected = withContext(Dispatchers.Default) { index?.let { detectedHome(it, trackedPhotos, groups) } }
                val story =
                    withContext(Dispatchers.Default) {
                        StoryBudget.piles(
                            albums.filter { it.group.kind == GroupKind.TRIP }.mapNotNull { a ->
                                val c = culls[a.key] ?: return@mapNotNull null
                                StoryBudget.Trip(a.key, a.title, a.photos, c.best.map { it.photo.id }.toSet(), c.review.map { it.photo.id }.toSet())
                            },
                            embedding = { id -> culls.values.firstNotNullOfOrNull { it.signals[id]?.embedding } },
                            people = { id -> culls.values.firstNotNullOfOrNull { it.signals[id] }?.let { sig -> sig.people?.toSet() ?: if (sig.faces == 0) emptySet() else null } },
                        )
                    }
                mutable.update { it.copy(culls = culls, detectedHome = detected, stage = null, storyPiles = story) }
                cleanupLater(trackedPhotos, gallery)
            }
        }

    /**
     * Opens onto the saved trips from a small read of just their photos, before the whole library
     * loads. Only the trips at the top are shown; everything else fills in moments later.
     */
    private suspend fun quickStart() {
        val shown =
            withContext(Dispatchers.IO) {
                runCatching {
                        val ids = TripsCache.firstIds(app) ?: return@runCatching null
                        val held = GoogleBatches.hidden(app)
                        val photos = store.photosById(ids).filter { it.uri !in held }
                        val names = store.albumNames()
                        val saved = TripsCache.read(app, photos)
                        val trips = saved?.filter { g -> g.kind == GroupKind.TRIP }
                        val keys = trips?.map { it.key }?.toSet().orEmpty()
                        // A journey shows from the start when all its trips are among the first ones read.
                        val groups = saved?.filter { g -> g.kind == GroupKind.TRIP || (g.kind == GroupKind.JOURNEY && g.chapters.all { it in keys }) }
                        groups?.map { album(it, names) }?.let { it to TripsCache.readGlances(app) }
                    }
                    .getOrNull()
            } ?: return
        if (shown.first.isEmpty() || mutable.value.loaded) return
        mutable.update {
            it.copy(
                loaded = true,
                stage = null,
                hasAccess = MediaAccess.any(app),
                locationAccess = MediaAccess.location(app),
                albums = shown.first,
                glances = shown.second,
                paused = Work.paused(app),
            )
        }
    }


    /** Free up space on screen is the saved one: RAW files and protected photos as of last time. */
    private var spaceSaved = false

    /**
     * Opens Clean up onto what it last found, from a read of just the photos in it. The fresh count
     * replaces it when it is done. What was starred or protected since is left out already.
     */
    private suspend fun quickCleanup() {
        val saved =
            withContext(Dispatchers.IO) {
                CleanupCache.load(app) { ids ->
                    val held = GoogleBatches.hidden(app)
                    store.photosById(ids).filter { it.uri !in held }
                }?.let { s ->
                    val all = ((s.albums + s.deep + s.story).flatMap { it.candidates } + s.rawCopies + s.oldRaws).distinctBy { it.id }
                    val kept = s.untouchable + favouriteIds(all) + CleanupSpared.protectedIn(CleanupSpared.read(app), all).map { it.id }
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
        if (!mutable.value.space.loaded) loadSpace(emptyList(), saved)
    }

    /**
     * Cleanup scans every photo (seconds on a big library). It runs in the background and only
     * when photos changed. Meanwhile the last results stay on screen: first from a saved copy, so
     * the tab opens instantly, then from the previous run, minus photos that are gone.
     */
    private fun cleanupLater(tracked: List<Photo>, gallery: List<Photo>) {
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
        val favourites = withContext(Dispatchers.IO) { favouriteIds(gallery) }
        val best = mutable.value.culls.values.flatMapTo(HashSet()) { c -> c.best.map { it.photo.id } }
        val protected = favourites + best + CleanupSpared.protectedIn(spared, gallery).map { it.id }
        protectedIds = protected
        mutable.update { it.copy(storyPiles = withoutProtected(it.storyPiles, protected + settled)) }
        // What each trip's photos show and who is in them: bursts are found by it.
        val seen = HashMap<Long, PhotoSignals>().also { map -> mutable.value.culls.values.forEach { map += it.signals } }
        val looks = withContext(Dispatchers.IO) { looksOf(gallery).mapNotNull { (id, r) -> r.look?.let { id to it } }.toMap() }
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
        loadSpace().join()
        TextWorker.start(app)
        withContext(Dispatchers.IO) { runCatching { mutable.value.let { s -> CleanupCache.write(app, CleanupCache.Saved(result.first, result.second, s.storyPiles, s.space.rawCopies, s.space.oldRaws, s.space.protectedPhotos, protectedIds)) } } }
    }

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

    /** Ids of the phone's favourites (starred in the gallery) among [gallery]. */
    private fun favouriteIds(gallery: List<Photo>): Set<Long> {
        val starred = Raws.favourites(app)
        return if (starred.isEmpty()) emptySet() else gallery.filter { it.uri in starred }.mapTo(HashSet()) { it.id }
    }

    /** Photos that may never be suggested, as of the last Clean up run. */
    private var protectedIds: Set<Long> = emptySet()

    private fun withoutProtected(groups: List<CleanupGroup>, protected: Set<Long>): List<CleanupGroup> =
        if (protected.isEmpty()) groups
        else groups.mapNotNull { g -> g.candidates.filter { it.id !in protected }.takeIf { it.isNotEmpty() }?.let { g.copy(candidates = it) } }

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
            message("%,d photo%s can be suggested again".format(photos.size, if (photos.size == 1) "" else "s"))
            loadSpace()
            cleanupKey = 0
            if (lastGallery.isNotEmpty()) cleanupLater(lastTracked, lastGallery)
        }

    private val opened = HashMap<Long, Photo>()

    /** Photos opened from a list outside the albums, so the viewer can find them by id. */
    fun show(photos: List<Photo>) = photos.forEach { opened[it.id] = it }

    fun shown(id: Long): Photo? = opened[id]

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

    /**
     * Asks Android to move the [chosen] originals that now have a smaller copy to the trash. Each
     * copy is checked again first: an original whose copy is gone or empty stays where it is.
     */
    suspend fun trashReplacedRequest(chosen: Set<String>): IntentSenderRequest? {
        if (Build.VERSION.SDK_INT < 30) {
            message("Needs Android 11 or later. Delete them in your gallery app.")
            return null
        }
        val all = state.value.space.replaced
        val batch = withContext(Dispatchers.IO) { Replacements.confirmed(all, chosen) { Replacements.copyInfo(app, it.copy) != null } }.take(500)
        val missing = all.count { it.key in chosen } - batch.size
        if (missing > 0) {
            message("%,d cop%s could not be read, so %s original%s stay%s".format(missing, if (missing == 1) "y" else "ies", if (missing == 1) "its" else "their", if (missing == 1) "" else "s", if (missing == 1) "s" else ""))
            loadSpace()
        }
        if (batch.isEmpty()) return null
        return try {
            val intent = MediaStore.createTrashRequest(app.contentResolver, batch.map { Uri.parse(it.originalUri) }, true)
            // Kept apart from [pendingTrash]: a video original's id is MediaStore's, not a photo row.
            pendingTrash = emptyList()
            pendingReplaced = batch
            IntentSenderRequest.Builder(intent.intentSender).build()
        } catch (_: Exception) {
            message("Android could not prepare the trash request. Try again.")
            null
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

    private fun album(group: SmartGroup, names: Map<String, String>): Album {
        val custom = AlbumNaming.customName(group, names)
        val count = "%,d photo%s".format(group.photos.size, if (group.photos.size == 1) "" else "s")
        val title =
            custom
                ?: when (group.kind) {
                    GroupKind.TRIP,
                    GroupKind.JOURNEY,
                    GroupKind.RUN -> group.place ?: group.dateLabel
                    else -> group.title
                }
        val dates =
            when (group.kind) {
                GroupKind.MONTH -> group.dateLabel
                GroupKind.MORE -> "Months with only a few photos"
                else -> group.dateLabel
            }
        val subtitle =
            when (group.kind) {
                GroupKind.MONTH -> listOfNotNull(group.place, count).joinToString(" · ")
                GroupKind.MORE,
                GroupKind.UNKNOWN -> count
                GroupKind.JOURNEY -> listOfNotNull(group.dateLabel, group.stops).joinToString(" · ")
                else -> if (title == group.dateLabel) count else "${group.dateLabel} · $count"
            }
        return Album(
            group,
            title,
            subtitle,
            listOfNotNull(dates.takeIf { it.isNotBlank() }, group.place?.takeIf { custom != null || group.kind == GroupKind.MONTH }, group.stops, count)
                .joinToString(" · "),
            covers(group.photos),
            Instant.ofEpochMilli(group.end.coerceAtLeast(0)).atZone(zone).year,
            custom != null,
        )
    }

    /** Four photos that show the whole album: the best one from each quarter of its timeline. */
    private fun covers(photos: List<Photo>): List<Photo> {
        if (photos.size <= 4) return photos
        val usable = photos.filter { (it.detail ?: 1.0) >= 0.0005 && (it.clipped ?: 0.0) < 0.35 }.ifEmpty { photos }
        return (0 until 4).map { quarter ->
            val slice =
                usable.subList(quarter * usable.size / 4, ((quarter + 1) * usable.size / 4).coerceAtLeast(quarter * usable.size / 4 + 1))
            slice.maxByOrNull { it.score ?: 0 }?.takeIf { it.score != null } ?: slice[slice.size / 2]
        }
    }

    /** Sorts every trip into piles. Unchanged trips reuse their last result. */
    private fun culls(albums: List<Album>): Map<String, TripCull> {
        val strictness = runCatching { Strictness.valueOf(AppSettings.strictness(app)) }.getOrDefault(Strictness.BALANCED)
        val blur = AppSettings.keepMotionBlur(app)
        val eyes = AppSettings.myEyesFirst(app)
        val settings = (strictness.ordinal * 2 + (if (blur) 1 else 0)) * 2 + (if (eyes) 1 else 0)
        // A journey is sorted as a whole too: its Best runs across every city with the usual variety caps.
        val trips = albums.filter { it.group.kind == GroupKind.TRIP || it.group.kind == GroupKind.JOURNEY }
        val marks = runCatching { BestEdits.read(app) }.getOrDefault(BestMarks())
        // Journey photos are all in its trips: read each photo once.
        val tripPhotos = trips.filter { it.group.kind == GroupKind.TRIP }.flatMap { it.photos }
        refreshSmarts(tripPhotos + trips.flatMap { it.group.onTheWay })
        val meId = runCatching { Faces.me(app)?.person?.id }.getOrNull()
        // Faces, once found, replace the tag-based guess: real counts, the owner, closed eyes.
        val faces = runCatching { Faces.faceSignals(app, tripPhotos.distinctBy { it.id }) }.getOrDefault(emptyMap())
        val looks = looksOf(tripPhotos + trips.flatMap { it.group.onTheWay })
        cullCache.keys.retainAll(trips.map { it.key }.toSet())
        // The owner's learned taste, once they have taught it enough.
        if (runCatching { TasteTeacher.outdated(app) }.getOrDefault(false)) runCatching { TasteTeacher.refit(app, tasteDecisions(), tasteFeatures()) }
        val learned = runCatching { TasteTeacher.model(app) }.getOrNull()
        val tasteStamp = runCatching { TasteTeacher.stamp(app) }.getOrDefault(0L)
        return trips.associate { album ->
            // Only the owner's own camera: photos received on WhatsApp and the like are never in a trip.
            val photos = album.photos
            val signals =
                smartsFor(photos + album.group.onTheWay).toMutableMap().also { map ->
                    photos.forEach { p ->
                        val f = faces[p.id] ?: return@forEach
                        map[p.id] =
                            (map[p.id] ?: PhotoSignals()).copy(
                                faces = f.faces,
                                hasMe = f.hasMe,
                                eyesClosed = f.eyesClosed,
                                myEyesClosed = f.myEyesClosed,
                                // Every clustered face, so bursts can compare who is in each take.
                                people = f.boxes.mapNotNull { b -> b.personId }.distinct(),
                                faceList = f.boxes.map { b -> FaceSig(b.personId, b.personId != null && b.personId == meId, b.x, b.y, b.w, b.h, b.eyesClosed, b.px) },
                            )
                    }
                    addLooks(photos, map, looks)
                    // A shaken photo from the way is no cover.
                    album.group.onTheWay.forEach { p -> looks[p.id]?.look?.let { look -> map[p.id] = (map[p.id] ?: PhotoSignals()).copy(look = look, subjectSharp = look.subjectSharp) } }
                }
            val ids = photos.mapTo(HashSet()) { it.id }
            val tripMarks = BestMarks(marks.added.filterTo(HashSet()) { it in ids }, marks.removed.filterTo(HashSet()) { it in ids })
            val hash = (((photos.hashCode() * 31 + album.group.onTheWay.hashCode() * 17 + settings) * 31 + signals.hashCode()) * 31 + tripMarks.hashCode()) * 31 + tasteStamp.hashCode()
            val cached = cullCache[album.key]?.takeIf { it.first == hash }?.second
            val cull =
                cached
                    ?: Culling.trip(photos, signals, strictness, blur, eyes, zone, tripMarks, taste = TasteTeacher.blend(learned, photos, signals))
                        .let { r -> TripCull.of(r.verdicts, signals, r.stacks, r.moments).copy(way = album.group.onTheWay) }
                        .let(::levelled)
            cullCache[album.key] = hash to cull
            album.key to cull
        }
    }

    /** Measures how level the leading photos are until the one in front has been measured itself. */
    private fun levelled(cull: TripCull): TripCull {
        val measured = HashSet<Long>()
        var c = cull
        while (true) {
            val lead = c.covers.take(Covers.MEASURED)
            if (lead.isEmpty() || lead[0].id in measured) return c
            measured += lead.map { it.id }
            c = c.copy(tilt = c.tilt + Levels.of(app, lead))
        }
    }

    /** Sorts photos that are in no trip, all together, by the same rules as a trip. */
    suspend fun sortLoose(photos: List<Photo>): List<Verdict> =
        if (photos.isEmpty()) emptyList()
        else
            lock.withLock {
                withContext(Dispatchers.Default) {
                    refreshSmarts(photos)
                    val signals = smartsFor(photos).toMutableMap().also { addLooks(photos, it, looksOf(photos)) }
                    val strictness = runCatching { Strictness.valueOf(AppSettings.strictness(app)) }.getOrDefault(Strictness.BALANCED)
                    val marks = runCatching { BestEdits.read(app) }.getOrDefault(BestMarks())
                    val learned = runCatching { TasteTeacher.model(app) }.getOrNull()
                    Culling.trip(photos, signals, strictness, AppSettings.keepMotionBlur(app), AppSettings.myEyesFirst(app), zone, marks, TasteTeacher.blend(learned, photos, signals)).verdicts
                }
            }

    /** New files arrived in the gallery: read them. */
    fun readNew() {
        if (!mutable.value.scanning) Work.scan(app)
    }


    /**
     * Loads model results for photos not read yet, and again for rows that changed since the last
     * look (new rows, REPLACE gap-fills, retags), found by the table's change stamp. Everything
     * else stays cached.
     */
    private fun refreshSmarts(photos: List<Photo>) = refreshSmarts(photos.mapTo(LinkedHashSet()) { it.id })

    private fun refreshSmarts(ids: Set<Long>) {
        runCatching {
            val smarts = SmartsStore(store)
            val stamp = smarts.stamp()
            val last = smartsStamp
            val stale = HashSet<Long>()
            if (last != null && stamp != last) {
                // Rows went away (files changed): read everything again rather than keep old scores.
                if (stamp.first < last.first) {
                    smartsCache.clear()
                    smartsTried.clear()
                } else stale += smarts.changedSince(last.second - 1)
            }
            // Also those nobody asks for now: the stamp moves on, so this is the only time they show as changed.
            smartsTried -= stale
            val want = ids.filter { it !in smartsTried }
            if (want.isNotEmpty()) {
                val head = AesHead.load(app)
                val taste = Taste.load(app)
                val loaded =
                    Smarts.signals(smarts.load(want)).mapValues { (_, s) ->
                        val e = s.embedding
                        val withHead = if (head == null || e == null) s else head.score(e).let { r -> s.copy(aes = r.aesthetic, comp = r.composition) }
                        if (taste == null || e == null) withHead else withHead.copy(taste = Taste.score(taste, e))
                    }
                want.forEach { id -> loaded[id]?.let { smartsCache[id] = it } ?: smartsCache.remove(id) }
                smartsTried += want
            }
            smartsStamp = stamp
        }
    }

    private fun looksOf(photos: List<Photo>): Map<Long, LookRow> = runCatching { LookStore(store).load(photos.map { it.id }) }.getOrDefault(emptyMap())

    /** Only whole sets: a trip measured in part would rank by which photos were reached first. */
    private fun addLooks(photos: List<Photo>, signals: MutableMap<Long, PhotoSignals>, looks: Map<Long, LookRow>) {
        if (photos.count { it.id in looks } < photos.size * 0.95) return
        for (p in photos) {
            val look = looks[p.id]?.look ?: continue
            signals[p.id] = (signals[p.id] ?: PhotoSignals()).copy(look = look, subjectSharp = look.subjectSharp)
        }
    }

    /** What the photo viewer says about a photo. */
    suspend fun notes(photo: Photo): List<LookNote> =
        withContext(Dispatchers.IO) {
            runCatching {
                val row = LookStore(store).load(listOf(photo.id))[photo.id]
                val me = Faces.me(app)?.person?.id
                val faces = Faces.faceSignals(app, listOf(photo))[photo.id]
                val smart = Smarts.signals(SmartsStore(store).load(listOf(photo.id)))[photo.id]
                if (row == null && smart == null && faces == null) emptyList()
                else LookNotes.of(
                    (smart ?: PhotoSignals()).copy(faces = faces?.faces, faceList = faces?.boxes?.map { b -> FaceSig(b.personId, b.personId != null && b.personId == me, b.x, b.y, b.w, b.h, b.eyesClosed, b.px) }),
                    row?.look,
                    row?.tilt,
                )
            }.getOrDefault(emptyList())
        }

    private fun smartsFor(photos: List<Photo>): Map<Long, PhotoSignals> {
        val out = HashMap<Long, PhotoSignals>(photos.size * 2)
        photos.forEach { p -> smartsCache[p.id]?.let { out[p.id] = it } }
        return out
    }

    /** The town most everyday (non-trip) photos were taken in. */
    private fun detectedHome(index: OfflinePlaces, photos: List<Photo>, groups: List<SmartGroup>): String? {
        val inTrips = groups.filter { it.kind == GroupKind.TRIP }.flatMap { it.photos }.map { it.id }.toHashSet()
        val everyday = photos.filter { it.id !in inTrips && it.latitude != null && it.longitude != null }
        if (everyday.isEmpty()) return null
        val step = (everyday.size / 400).coerceAtLeast(1)
        return everyday
            .filterIndexed { i, _ -> i % step == 0 }
            .mapNotNull { index.lookup(it.latitude!!, it.longitude!!)?.place?.name }
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key
    }

    /** City-level name for story captions. */
    fun placeOf(photo: Photo): String? {
        val lat = photo.latitude ?: return null
        val lon = photo.longitude ?: return null
        return places?.lookup(lat, lon)?.place?.name
    }

    fun searchPlaces(query: String): List<OfflinePlaces.Place> = places?.search(query).orEmpty()

    fun describePlace(place: OfflinePlaces.Place): String = places?.describe(place) ?: place.name

    fun addHomeTown(place: OfflinePlaces.Place) {
        AppSettings.setHomeTowns(app, AppSettings.homeTowns(app) + HomeTown(place.name, place.latitude, place.longitude, place.country))
        refresh(force = true)
    }

    fun removeHomeTown(town: HomeTown) {
        AppSettings.setHomeTowns(app, AppSettings.homeTowns(app) - town)
        refresh(force = true)
    }

    /** Picking settings changed: sort trips again. */
    fun settingsChanged() = refresh(force = true)

    /** The background job actually running now (photo check, or reading photos), not a stale one. */
    private fun activeJob(jobs: List<JobProgress>): JobProgress? =
        jobs.filter { it.key == "analysis" || it.key == "smarts" }.let { list ->
            list.firstOrNull { it.status == "running" } ?: list.maxByOrNull { it.done }
        }

    /** People found so far, biggest first, each with a face to show. Cheap: one small database. */
    /**
     * Reads the face list. Needs only the cover photos, so it works before the whole library has
     * loaded. The statue suggestions are slower and follow on their own when [art] is set.
     */
    private suspend fun loadPeople(art: Boolean = true) = peopleLock.withLock {
        val known = catalog
        val result =
            withContext(Dispatchers.IO) {
                runCatching {
                        val persons = Faces.people(app)
                        val hiddenPersons = Faces.hidden(app)
                        val covers = (persons + hiddenPersons).associate { it.id to Faces.cover(app, it.id) }
                        val byId =
                            if (known.isNotEmpty()) known.associateBy { it.id }
                            else store.photosById(covers.values.mapNotNull { it?.photoId }).associateBy { it.id }
                        fun card(person: app.selects.mobile.faces.Person): PersonCard {
                            val face = covers[person.id]
                            return PersonCard(person, face?.let { byId[it.photoId] }, face)
                        }
                        val people = persons.map(::card)
                        val hidden = hiddenPersons.map(::card)
                        val me = Faces.me(app)
                        LoadedPeople(people, hidden, emptyList(), me?.person?.id, me?.confirmed == true)
                    }
                    .getOrNull()
            }
        if (result == null) {
            mutable.update { it.copy(peopleLoaded = true) }
            return@withLock
        }
        mutable.update {
            it.copy(
                people = result.people,
                hiddenPeople = result.hidden,
                meId = result.me,
                meConfirmed = result.confirmed,
                peopleLoaded = true,
            )
        }
        if (known.isNotEmpty()) {
            val byId = known.associateBy { it.id }
            val strangers = withContext(Dispatchers.IO) { runCatching { unprotected(Faces.strangerPhotos(app).mapNotNull(byId::get)) }.getOrDefault(emptyList()) }
            mutable.update { it.copy(strangerPhotos = strangers.sortedByDescending { p -> p.taken }) }
        }
        if (art && known.isNotEmpty()) {
            val hints = withContext(Dispatchers.IO) { runCatching { artPeople(result.people, result.me) }.getOrDefault(emptyList()) }
            mutable.update { it.copy(artHints = hints) }
        }
    }

    /**
     * People whose photos are mostly tagged as statues or art (see [app.selects.mobile.faces.ArtPeople]).
     * Named people, the owner and ones the owner said to keep are never suggested.
     */
    private fun artPeople(people: List<PersonCard>, me: Long?): List<PersonCard> {
        val kept = AppSettings.keptAsPeople(app)
        val candidates = people.filter { !it.person.named && it.person.id != me && it.person.id !in kept }
        if (candidates.isEmpty()) return emptyList()
        val photos = candidates.associate { it.person.id to Faces.photosOf(app, it.person.id) }
        val byId = catalog.associateBy { it.id }
        val tags = Smarts.tags(app, photos.values.flatten().distinct().mapNotNull(byId::get))
        val probabilities =
            photos.mapValues { (_, ids) -> ids.mapNotNull { tags[it]?.get(ArtPeople.TAG) } }
        val flagged = ArtPeople.detect(probabilities).map { it.personId }
        val cards = candidates.associateBy { it.person.id }
        return flagged.mapNotNull(cards::get)
    }

    /** Moves the suggested statues out of People. */
    fun markArt(ids: List<Long>) {
        mutable.update { s -> s.copy(artHints = s.artHints.filterNot { it.person.id in ids }) }
        people { ids.forEach { Faces.setKind(app, it, FacePerson.ART) } }
    }

    /** "These are real people": never suggest them as art again. */
    fun keepAsPeople(ids: List<Long>) {
        mutable.update { s -> s.copy(artHints = s.artHints.filterNot { it.person.id in ids }) }
        AppSettings.setKeptAsPeople(app, AppSettings.keptAsPeople(app) + ids)
    }

    /** Photos where only this person is clearly there, newest first. */
    fun onlyPhotosOf(personId: Long): List<Photo> {
        val byId = catalog.associateBy { it.id }
        return runCatching { Faces.onlyPhotosOf(app, personId) }.getOrDefault(emptyList()).mapNotNull(byId::get).sortedByDescending { it.taken }
    }

    /** Photos of people without any of [chosen], newest first: (surely, perhaps). Photos the owner kept, starred or protected never appear. */
    suspend fun withoutPeople(chosen: Set<Long>): Pair<List<Photo>, List<Photo>> =
        withContext(Dispatchers.IO) {
            val byId = unprotected(catalog).associateBy { it.id }
            fun photos(ids: List<Long>) = ids.mapNotNull(byId::get).sortedByDescending { it.taken }
            runCatching { Faces.without(app, chosen).let { photos(it.sure) to photos(it.unsure) } }.getOrDefault(emptyList<Photo>() to emptyList())
        }

    /** [photos] without the ones the owner kept, starred or protected. */
    private fun unprotected(photos: List<Photo>): List<Photo> {
        val gallery = photos.filter { it.source == "gallery" && it.decision != "keep" }
        val starred = favouriteIds(gallery)
        val spared = CleanupSpared.read(app)
        return gallery.filter { it.id !in starred && !spared.has(it) }
    }

    /** [photos] of the people in [who], best first. */
    suspend fun bestOf(photos: List<Photo>, who: Set<Long>): List<Photo> =
        withContext(Dispatchers.IO) {
            val ids = photos.mapTo(HashSet()) { it.id }
            val signals = HashMap<Long, PhotoSignals>()
            state.value.culls.values.forEach { c -> c.signals.forEach { (id, s) -> if (id in ids) signals[id] = s } }
            runCatching { signals += Smarts.signals(app, photos.filter { it.id !in signals }) }
            val faces = runCatching { Faces.facesIn(app, ids) }.getOrDefault(emptyMap())
            PeoplePicks.best(photos, who, faces, signals)
        }

    /** Photos the owner took out of someone's flipbook. They stay in the library. */
    fun leftOut(personId: Long): Set<Long> = flipbooks.getStringSet("$personId", null).orEmpty().mapNotNullTo(HashSet()) { it.toLongOrNull() }

    fun leaveOut(personId: Long, photoIds: Set<Long>) = flipbooks.edit().putStringSet("$personId", photoIds.mapTo(HashSet()) { "$it" }).apply()

    private val flipbooks
        get() = app.getSharedPreferences("flipbooks", android.content.Context.MODE_PRIVATE)

    suspend fun flipbook(personId: Long): Flipbook.Book =
        withContext(Dispatchers.IO) {
            val photos = photosOf(personId)
            Flipbook.book(photos, runCatching { Faces.facesIn(app, photos.map { it.id }) }.getOrDefault(emptyMap()), personId)
        }

    fun setCover(personId: Long, photo: Photo) =
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { Faces.setCover(app, personId, photo.id) } }
            loadPeople(art = false)
            message("Cover photo changed")
        }

    /** Faces in [photos] that matched nobody, to ask who they are. */
    suspend fun straysIn(photos: List<Photo>): List<StrayCard> =
        withContext(Dispatchers.IO) {
            val byId = photos.associateBy { it.id }
            runCatching {
                    Faces.strays(app, byId.keys).map { s ->
                        val face = Faces.cover(app, s.person.id)
                        val shots = s.photos.mapNotNull(byId::get).sortedBy { it.taken }
                        StrayCard(PersonCard(s.person, face?.let { f -> byId[f.photoId] ?: catalog.firstOrNull { it.id == f.photoId } }, face), shots, s.likely)
                    }
                }
                .getOrDefault(emptyList())
        }

    /** Answers are written one after the other, in the order they were given. */
    private val naming = Mutex()
    private var namedSome = false

    /** Takes the last answer back. Only touched while [naming] is held. */
    private var takeBack: (() -> Unit)? = null

    /** [write] returns how to take the answer back. [people]: it changed who is on the People page. */
    private fun answer(people: Boolean = false, write: () -> (() -> Unit)) {
        namedSome = true
        viewModelScope.launch {
            naming.withLock {
                takeBack = null
                withContext(Dispatchers.IO) { runCatching(write) }.onSuccess { takeBack = it }.onFailure { message("Not saved. Try again.") }
                if (people) loadPeople(art = false)
            }
        }
    }

    private fun undoing(back: () -> Unit) = back

    private fun List<NamelessCard>.stacks() = mapNotNull { it.stack }

    private fun List<NamelessCard>.faces() = filter { it.stack == null }.flatMap { it.ids }

    val whoAnswers =
        WhoAnswers(
            them = { yes, no, id ->
                answer(people = yes.stacks().isNotEmpty()) {
                    // Faces that do not belong to a stack leave it before it is named.
                    val out = no.filter { it.outOf != null }
                    if (out.isNotEmpty()) Faces.unplace(app, out.flatMap { it.ids })
                    // Stacks first: when one is gone by now, nothing is written.
                    val joined = yes.stacks().takeIf { it.isNotEmpty() }?.let { Faces.join(app, it, id) }
                    if (yes.faces().isNotEmpty()) Faces.place(app, yes.faces(), id)
                    if (no.faces().isNotEmpty()) Faces.refuse(app, no.faces(), id)
                    no.stacks().forEach { Faces.notSame(app, it, id) }
                    undoing {
                        Faces.unplace(app, yes.faces())
                        joined?.let { Faces.unjoin(app, it) }
                        Faces.refuse(app, no.faces(), id, not = false)
                        no.stacks().forEach { Faces.maybeSame(app, it, id) }
                        out.forEach { n -> n.ids.forEach { f -> Faces.moveFace(app, f, n.outOf) } }
                    }
                }
            },
            someoneNew = { some, name ->
                answer(people = true) {
                    val stack = some.stacks().singleOrNull()
                    if (stack != null) {
                        Faces.rename(app, stack, name)
                        undoing { Faces.rename(app, stack, null) }
                    } else {
                        val added = Faces.placeNew(app, some.faces(), name)
                        undoing { Faces.unplace(app, some.faces(), added) }
                    }
                }
            },
            strangers = { some, one ->
                answer(people = some.stacks().isNotEmpty()) {
                    some.stacks().forEach { Faces.setKind(app, it, FacePerson.STRANGER) }
                    Faces.placeStrangers(app, some.faces(), sure = one)
                    undoing {
                        some.stacks().forEach { Faces.setKind(app, it, null) }
                        Faces.unplace(app, some.faces())
                    }
                }
            },
            undo = {
                viewModelScope.launch {
                    naming.withLock {
                        val back = takeBack
                        takeBack = null
                        withContext(Dispatchers.IO) { runCatching { back?.invoke() } }.onFailure { message("Not undone. Try again.") }
                        loadPeople(art = false)
                    }
                }
            },
        )

    /** Who is in one photo, for the viewer. */
    fun photoWho(state: UiState): PhotoWho? {
        if (!state.peopleLoaded) return null
        suspend fun say(write: () -> Unit) {
            namedSome = true
            naming.withLock {
                takeBack = null
                withContext(Dispatchers.IO) { runCatching(write) }.onFailure { message("Not saved. Try again.") }
            }
        }
        return PhotoWho(
            state.people,
            state.meId.takeIf { state.meConfirmed },
            load = { photo -> naming.withLock { withContext(Dispatchers.IO) { runCatching { Faces.inPhoto(app, photo.id) }.getOrDefault(emptyList()) } } },
            them = { face, id -> say { Faces.place(app, listOf(face.id), id) } },
            someoneNew = { face, name ->
                say { Faces.placeNew(app, listOf(face.id), name) }
                loadPeople(art = false)
            },
            nobody = { face -> say { Faces.placeStrangers(app, listOf(face.id), sure = true) } },
            add = { photo, id -> say { Faces.addTo(app, photo.id, id) } },
            remove = { photo, id -> say { Faces.takeFrom(app, photo.id, id) } },
            finished = ::doneNaming,
        )
    }

    /** Looks for faces to ask about, unless nothing has changed, and for whom there are any: only then is the owner asked to look. */
    suspend fun findDoubts() {
        val cards = looking.withLock { withContext(Dispatchers.IO) { runCatching { Questions.fresh(app) }.getOrDefault(emptyList()) } }.cards()
        mutable.update { s ->
            val ids = s.people.mapTo(HashSet()) { it.person.id }
            val doubts = ids.mapNotNull { id -> Asking().next(cards, ids, only = id)?.let { id to it.left } }.toMap()
            s.copy(doubts = doubts)
        }
    }

    private val looking = Mutex()

    /** Clear faces without a name; with [chosen], the faces that leave photos under "Not sure" when these are to be kept. What was found last time is shown at once. */
    suspend fun nameless(chosen: Set<Long> = emptySet()): List<NamelessCard> {
        val saved = withContext(Dispatchers.IO) { Questions.saved(app, chosen) }
        if (saved == null || (!saved.current && saved.list.isEmpty()))
            return looking.withLock { withContext(Dispatchers.IO) { runCatching { Questions.fresh(app, chosen) }.getOrDefault(emptyList()) } }.cards()
        // For the next time: the page does not change while it is being used.
        if (!saved.current) viewModelScope.launch { looking.withLock { withContext(Dispatchers.IO) { runCatching { Questions.fresh(app, chosen) } } } }
        return saved.list.cards()
    }

    private suspend fun List<app.selects.mobile.faces.Nameless>.cards(): List<NamelessCard> =
        withContext(Dispatchers.Default) {
            val byId = catalog.filter { it.source == "gallery" }.associateBy { it.id }
            mapNotNull { n ->
                val face = n.faces.firstOrNull { it.photoId in byId } ?: return@mapNotNull null
                NamelessCard(n.faces.map { it.id }, face, byId.getValue(face.photoId), n.faces.mapTo(HashSet()) { it.photoId }, n.likely, n.stack, n.faces.mapNotNull { f -> byId[f.photoId]?.let { f to it } })
            }
        }

    private var regrouped = false

    /** A better grouping is used at once. Reading photos may wait for the charger; this takes seconds. */
    private suspend fun regroupAfterUpdate() {
        if (regrouped) return
        regrouped = true
        if (withContext(Dispatchers.IO) { runCatching { Faces.outdated(app) }.getOrDefault(false) }) people { kotlinx.coroutines.runBlocking { naming.withLock { Faces.regroup(app) } } }
    }

    /** Done naming for now: people and trips follow from the new names. */
    fun doneNaming() {
        if (!namedSome) return
        namedSome = false
        viewModelScope.launch {
            people { kotlinx.coroutines.runBlocking { naming.withLock { Faces.regroup(app) } } }.join()
            // Ready for the next time the page is opened.
            findDoubts()
        }
    }

    /** Photo ids where this person appears, newest first. */
    fun photosOf(personId: Long): List<Photo> {
        val byId = catalog.associateBy { it.id }
        return runCatching { Faces.photosOf(app, personId) }.getOrDefault(emptyList()).mapNotNull(byId::get).sortedByDescending { it.taken }
    }

    private fun people(action: () -> Unit) =
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching(action) }
            loadPeople(art = false)
            cullCache.clear()
            refresh(force = true)
        }

    fun setMe(personId: Long?) = people { Faces.setMe(app, personId) }

    /** One take of a burst kept, the others go to Weak ones. */
    fun keepOnly(keep: Photo, others: List<Photo>) =
        viewModelScope.launch {
            deciding.withLock {
                withContext(Dispatchers.IO) {
                    store.decide(keep.id, "keep")
                    others.forEach { store.decide(it.id, "reject") }
                }
            }
            refresh(force = true)
        }

    fun keepAll(photos: List<Photo>) =
        viewModelScope.launch {
            deciding.withLock { withContext(Dispatchers.IO) { photos.forEach { store.decide(it.id, "keep") } } }
            refresh(force = true)
        }

    /**
     * "Add to Best": the photo goes into Best on top of the picks, and is kept (so Clean up and
     * Weak ones leave it alone). Culling reads both, see [Culling.trip].
     */
    fun addToBest(photo: Photo) =
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                BestEdits.add(app, photo.id)
                store.decide(photo.id, "keep")
            }
            refresh(force = true)
        }

    /** "Remove from Best": out of Best but not rejected; the next candidate takes its place. */
    fun removeFromBest(photo: Photo) =
        viewModelScope.launch {
            withContext(Dispatchers.IO) { BestEdits.remove(app, photo.id) }
            refresh(force = true)
        }

    /** Screens of photos to like, from one trip, or ([key] null) from the latest trips. */
    suspend fun tasteRounds(key: String?): List<TasteRound> =
        withContext(Dispatchers.Default) {
            val culls = state.value.culls
            val seen = runCatching { TasteTeacher.seen(app) }.getOrDefault(emptySet())
            val trips = state.value.albums.filter { it.key in culls && it.group.kind == GroupKind.TRIP }
            val titles = trips.associate { it.key to it.title }
            (if (key != null) culls[key]?.let { TasteRounds.pick(key, it, seen = seen) }.orEmpty() else TasteRounds.across(trips.map { it.key to culls.getValue(it.key) }, seen = seen))
                .map { it.copy(title = titles[it.tripKey].orEmpty()) }
        }

    /** What the taste is learned from, per photo id: also for photos that are no longer on the phone. */
    private fun tasteFeatures(): (Long) -> FloatArray? {
        val culls = state.value.culls.values
        val ids = LearnedTaste.readAnswers(TasteTeacher.answersFile(app)).flatMap { listOf(it.winner, it.loser) }.toSet()
        refreshSmarts(ids)
        return { id -> (smartsCache[id] ?: culls.firstNotNullOfOrNull { it.signals[id] })?.let { s -> LearnedTaste.features(s) } }
    }

    private fun tasteDecisions(): List<LearnedTaste.Label> {
        val marks = runCatching { BestEdits.read(app) }.getOrDefault(BestMarks())
        val not = TasteTeacher.not(app)
        return state.value.albums.filter { it.group.kind == GroupKind.TRIP }.flatMap { TasteRounds.decisionLabels(it.photos, marks, not) }
    }

    /** Saves the answers, refits the owner's taste and re-sorts; returns what moved in and out of Best, or null when they could not be saved. */
    suspend fun teach(key: String?, answers: List<TasteAnswer>): TasteOutcome? {
        val before = state.value.culls
        val learned =
            lock.withLock {
                withContext(Dispatchers.Default) {
                    // Without a copy of how it was there is no "Put back", so nothing is learned.
                    runCatching { TasteTeacher.snapshot(app) }.mapCatching { was ->
                        if (answers.isNotEmpty()) tasteBefore = was
                        // Half saved is put back, so answering again does not count twice.
                        runCatching { TasteTeacher.learn(app, answers, tasteDecisions()) { tasteFeatures() } }.onFailure { runCatching { TasteTeacher.restore(app, was) } }.getOrThrow()
                    }
                }
            }
        if (learned.isFailure) {
            tasteBefore = null
            message("Your answers could not be saved. Is the phone full?")
            return null
        }
        val model = learned.getOrNull()
        refresh(force = true).join()
        val after = state.value.culls
        // Taste works on every trip, so all of them are looked at, not only those on the screens.
        val changes = state.value.albums.filter { it.group.kind == GroupKind.TRIP && it.key in before }.mapNotNull { TasteRounds.change(it.title, before[it.key], after[it.key]) }
        return TasteOutcome(changes, model?.answers ?: 0, model?.weight ?: 0.0, model?.proof)
    }

    /** The owner left a session half way: what they answered still counts. */
    fun teachLater(key: String?, answers: List<TasteAnswer>) = viewModelScope.launch { teach(key, answers) }

    /** The photos the taste is learned from, newest first; ones no longer on the phone have nothing to show. */
    suspend fun likedPhotos(): List<Photo> =
        withContext(Dispatchers.IO) {
            val ids = TasteTeacher.liked(app)
            val byId = store.photosById(ids).associateBy { it.id }
            ids.mapNotNull(byId::get)
        }

    /** Files as they were before the last session, removal or clearing, so it can be undone. */
    private var tasteBefore: Map<String, ByteArray>? = null

    val canUndoTaste: Boolean
        get() = tasteBefore != null

    private suspend fun changeTaste(change: () -> Unit): Boolean {
        val ok = lock.withLock { withContext(Dispatchers.Default) { runCatching(change).isSuccess } }
        if (!ok) message("Your choices could not be saved. Use Undo.")
        refresh(force = true)
        return ok
    }

    suspend fun unlike(ids: Set<Long>) = changeTaste {
        tasteBefore = TasteTeacher.snapshot(app)
        TasteTeacher.unlike(app, ids)
        TasteTeacher.refit(app, tasteDecisions(), tasteFeatures(), forget = true)
    }

    suspend fun clearTaste() = changeTaste {
        tasteBefore = TasteTeacher.snapshot(app)
        TasteTeacher.clear(app)
    }

    suspend fun undoTaste() = changeTaste {
        tasteBefore?.let { TasteTeacher.restore(app, it) }
        tasteBefore = null
    }

    /** The same for a screen that closes at once: the work goes on without it. */
    fun putBackTaste() {
        viewModelScope.launch { undoTaste() }
    }

    fun renamePerson(personId: Long, name: String?) = people { Faces.rename(app, personId, name?.trim()?.takeIf { it.isNotEmpty() }) }

    fun mergePeople(keep: Long, drop: Long) = people { Faces.merge(app, keep, drop) }

    fun hidePerson(personId: Long) = people { Faces.hide(app, personId, true) }

    fun showPerson(personId: Long) = people { Faces.showAgain(app, personId) }

    /** Statue or artwork, a stranger, or (null) a real person again. */
    fun markPerson(personId: Long, kind: String?) = people { Faces.setKind(app, personId, kind) }

    fun markPeople(ids: List<Long>, kind: String) {
        mutable.update { s -> s.copy(people = s.people.filterNot { it.person.id in ids }) }
        people { ids.forEach { Faces.setKind(app, it, kind) } }
    }

    fun hidePeople(ids: List<Long>) {
        mutable.update { s -> s.copy(people = s.people.filterNot { it.person.id in ids }) }
        people { ids.forEach { Faces.hide(app, it, true) } }
    }

    fun message(text: String?) = mutable.update { it.copy(message = text) }

    fun setTracked(folder: String, tracked: Boolean) {
        val current = Folders.chosen(app) ?: Folders.defaults(catalog.filter { it.source == "gallery" })
        Folders.setTracked(app, if (tracked) current + folder else current - folder)
        refresh(force = true)
        // Newly added folders need their dates and locations read once.
        if (tracked) {
            Work.clearPause(app)
            Work.scan(app)
        }
    }

    fun rename(key: String, name: String?) =
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                // Clearing a trip's name also clears the one it inherited from an older trip key.
                if (name.isNullOrBlank()) AlbumNaming.aliases(key, store.albumNames().keys).forEach { store.renameAlbum(it, null) }
                store.renameAlbum(key, name)
            }
            refresh(force = true)
        }

    /** Keep and Reject are written in the order they were tapped, and all of them before anything is cleared. */
    private val deciding = Mutex()

    /** Which of [photos] the owner kept, as of this moment: the lists on screen may be older. */
    private suspend fun keptNow(photos: List<Photo>): Set<Long> =
        deciding.withLock { withContext(Dispatchers.IO) { store.photosById(photos.map { it.id }).filter { it.decision == "keep" }.mapTo(HashSet()) { it.id } } }

    fun decide(photo: Photo, decision: String) =
        viewModelScope.launch {
            deciding.withLock { withContext(Dispatchers.IO) { store.decide(photo.id, decision) } }
            refresh(force = true)
        }

    fun checkForNewPhotos() {
        Work.clearPause(app)
        Work.scan(app)
        message("Checking for new photos")
    }

    fun deepCleanup() {
        Work.clearPause(app)
        Work.setDeepRequested(app, true)
        Work.scan(app, deep = true)
        mutable.update { it.copy(deepRequested = true) }
    }

    fun pause() {
        Work.pause(app)
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                store.jobs().filter { it.status == "running" }.forEach {
                    store.progress(it.key, it.stage, it.done, it.total, "paused")
                }
            }
            refresh(force = true)
        }
    }

    fun resume() {
        Work.clearPause(app)
        if (mutable.value.queued > 0) Work.analyze(app) else Work.scan(app, Work.deepRequested(app))
        mutable.update { it.copy(paused = false) }
    }

    suspend fun trashRequest(selected: Set<Long>, scope: CleanupScope): IntentSenderRequest? {
        if (Build.VERSION.SDK_INT < 30) {
            message("Needs Android 11 or later. Delete them in your gallery app.")
            return null
        }
        val groups = (if (scope == CleanupScope.DEEP) state.value.deepCleanup else state.value.albumCleanup) + state.value.storyPiles
        // Checked again now: a photo starred or marked "never suggest" since the count stays.
        val asked = groups.flatMap { it.candidates + listOfNotNull(it.keeper) }.filter { it.id in selected }.distinctBy { it.id }
        val protected = withContext(Dispatchers.IO) { protectedIds + favouriteIds(asked) + CleanupSpared.protectedIn(CleanupSpared.read(app), asked).map { it.id } } + keptNow(asked)
        val batch =
            Cleanup.allowedSelection(groups, selected, protected)
                .filter { MediaAccess.direct(Uri.parse(it.uri)) }
                .take(500)
        if (batch.isEmpty()) return null
        return try {
            val intent =
                MediaStore.createTrashRequest(app.contentResolver, batch.map { Uri.parse(it.uri) }, true)
            pendingTrash = batch
            pendingReplaced = emptyList()
            IntentSenderRequest.Builder(intent.intentSender).build()
        } catch (_: Exception) {
            message("Android could not prepare the trash request. Try again.")
            null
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
        if (Build.VERSION.SDK_INT < 30) {
            message("Needs Android 11 or later. Delete them in your gallery app.")
            return null
        }
        val kept = keptNow(photos)
        val going = photos.filter { it.id !in kept }.let { if (suggested) withContext(Dispatchers.IO) { unprotected(it) } else it }
        if (going.size < photos.size) (photos.size - going.size).let { message("%,d photo%s you kept or protected stay%s".format(it, if (it == 1) "" else "s", if (it == 1) "s" else "")) }
        val batch = going.filter { MediaAccess.direct(Uri.parse(it.uri)) }.take(500)
        if (batch.isEmpty()) return null
        return try {
            val intent = MediaStore.createTrashRequest(app.contentResolver, batch.map { Uri.parse(it.uri) }, true)
            pendingTrash = batch
            pendingReplaced = emptyList()
            IntentSenderRequest.Builder(intent.intentSender).build()
        } catch (_: Exception) {
            message("Android could not prepare the trash request. Try again.")
            null
        }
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
            val count = moved.size + movedOriginals.size
            withContext(Dispatchers.IO) {
                store.markUnavailable(rows)
                // Recently cleared lists only what Selects put in the trash.
                ClearedLog.record(app, moved.map { it.uri } + movedOriginals.map { it.originalUri })
                Saved.add(app, moved.map { Saved.Entry(it.uri, Saved.Kind.CLEARED, it.bytes) } + movedOriginals.map { Saved.Entry(it.originalUri, Saved.kindOf(it), Saved.freedBy(it)) })
                Replacements.setAside(app, movedOriginals)
            }
            readTotals()
            if (count > 0)
                message(
                    "Cleared %,d %s · %s · in Recently cleared for %d days"
                        .format(
                            count,
                            if (movedOriginals.isNotEmpty() && moved.isEmpty()) if (count == 1) "original" else "originals" else if (count == 1) "item" else "items",
                            formatBytes(bytes),
                            Cleared.TRASH_DAYS,
                        )
                )
            // Gone from Clean up at once; the full recount follows in the background.
            val gone = rows.toHashSet()
            mutable.update {
                it.copy(
                    albumCleanup = CleanupCache.drop(it.albumCleanup, gone),
                    deepCleanup = CleanupCache.drop(it.deepCleanup, gone),
                    freedBytes = it.freedBytes + bytes,
                    freedPhotos = it.freedPhotos + count,
                )
            }
            loadSpace()
            refresh(force = true)
        }

    override fun onCleared() {
        // Reads already running finish first: closing under them crashed the app as it closed.
        scopeJob.invokeOnCompletion { store.close() }
    }
}
