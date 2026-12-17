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
import app.selects.mobile.ml.AesHead
import app.selects.mobile.ml.Smarts
import app.selects.mobile.ml.SmartsStore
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

class LibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application
    private val store = PhotoStore(application)
    /** All of this screen's background work; the store closes only once it has finished. */
    private val scopeJob: Job = viewModelScope.coroutineContext[Job]!!
    private val zone = ZoneId.systemDefault()
    private val mutable = MutableStateFlow(UiState())
    val state = mutable.asStateFlow()
    private val lock = Mutex()
    /** Answers are written one after the other, in the order they were given. */
    private val naming = Mutex()
    /** Keep and Reject are written in the order they were tapped, and all of them before anything is cleared. */
    private val deciding = Mutex()

    /** What the helpers below share. Each owns its own fields; see their files. */
    private val core: LibraryCore = LibraryCore(app, store, mutable, viewModelScope, lock, deciding, naming, ::message) { refresh(force = it) }
    private val sorter: TripSorter = TripSorter(core, zone)
    private val persons: PeopleController = PeopleController(core, sorter) { catalog }
    private val trash: TrashFlow = TrashFlow(core, { cleanup.protectedIds }, { loadSpace() }, { readTotals() })
    private val places: PlacesHelper = PlacesHelper(core)
    private val taste: TasteController = TasteController(core, sorter)
    private val space: SpaceController = SpaceController(core) { cleanup.lastGallery }
    private val cleanup: CleanupRunner = CleanupRunner(core, sorter, space)

    private var catalog: List<Photo> = emptyList()
    private var groups: List<SmartGroup> = emptyList()
    private var groupsKey = 0
    private var homeKnown = true
    private var lastFull = 0L
    private var progressLoop: Job? = null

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
        space.watchWork()
        cleanup.watchText()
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
                    if (!mutable.value.peopleLoaded) viewModelScope.launch { persons.loadPeople(art = false) }
                    viewModelScope.launch { cleanup.quickCleanup() }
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
                if (!mutable.value.space.loaded || space.spaceSaved) space.loadSpace(gallery)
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
                val index = places.index ?: withContext(Dispatchers.IO) { runCatching { OfflinePlaces.load(app) }.getOrNull() }
                places.index = index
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
                    persons.loadPeople()
                    persons.regroupAfterUpdate()
                }
                val culls = withContext(Dispatchers.Default) { sorter.culls(albums) }
                withContext(Dispatchers.IO) {
                    runCatching {
                        TripsCache.writeGlances(app, culls.mapValues { (_, c) -> TripGlance(c.best.size, c.toReview, c.covers.take(3).map { it.id }) })
                    }
                }
                val detected = withContext(Dispatchers.Default) { index?.let { places.detectedHome(it, trackedPhotos, groups) } }
                val story =
                    withContext(Dispatchers.Default) {
                        StoryBudget.piles(
                            albums.filter { it.group.kind == GroupKind.TRIP }.mapNotNull { a ->
                                val c = culls[a.key] ?: return@mapNotNull null
                                StoryBudget.Trip(a.key, a.title, a.photos, c.best.map { it.photo.id }.toSet(), c.review.map { it.photo.id }.toSet())
                            },
                            embedding = { id -> culls.values.firstNotNullOfOrNull { it.signals[id]?.embedding } },
                            people = { id -> culls.signalsOf(id)?.let { sig -> sig.people?.toSet() ?: if (sig.faces == 0) emptySet() else null } },
                        )
                    }
                mutable.update { it.copy(culls = culls, detectedHome = detected, stage = null, storyPiles = story) }
                cleanup.cleanupLater(trackedPhotos, gallery)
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
                        val saved = TripsCache.read(app, photos, whole = true)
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


    // Free up space: see [SpaceController].
    /** Re-reads videos, RAW files and finished copies for Free up space. */
    fun loadSpace() = space.loadSpace()

    fun shrinkVideos(ids: List<Long>, to: ShrinkTo) = space.shrinkVideos(ids, to)

    fun shrinkPhotos(photos: List<Photo>) = space.shrinkPhotos(photos)

    fun keepPart(video: Video, fromMs: Long, toMs: Long) = space.keepPart(video, fromMs, toMs)

    suspend fun findMoment(video: Video): VideoMoments.Moment? = space.findMoment(video)

    // Clean up's piles: see [CleanupRunner].
    fun protectPhoto(photo: Photo, on: Boolean) = cleanup.protectPhoto(photo, on)

    fun unprotect(photos: List<Photo>) = cleanup.unprotect(photos)

    suspend fun photosLike(example: Photo, pile: List<Photo>): List<Pair<Photo, Float>>? = cleanup.photosLike(example, pile)

    fun spare(kind: String, example: Photo, ids: Set<Long>) = cleanup.spare(kind, example, ids)

    fun convertRaws(ids: List<Long>) = space.convertRaws(ids)

    suspend fun readTotals() = space.readTotals()

    fun restoreRequest(items: List<ClearedItem>): IntentSenderRequest? = space.restoreRequest(items)

    fun deleteForGoodRequest(items: List<ClearedItem>): IntentSenderRequest? = space.deleteForGoodRequest(items)

    fun deletedForGood(ok: Boolean) = space.deletedForGood(ok)

    fun restored(ok: Boolean) = space.restored(ok)

    fun fixDates() = space.fixDates()

    suspend fun keepOriginals(chosen: Set<String>): IntentSenderRequest? = space.keepOriginals(chosen)

    fun copiesDropped() = space.copiesDropped()

    private val opened = HashMap<Long, Photo>()

    /** Photos opened from a list outside the albums, so the viewer can find them by id. */
    fun show(photos: List<Photo>) = photos.forEach { opened[it.id] = it }

    fun shown(id: Long): Photo? = opened[id]

    private fun album(group: SmartGroup, names: Map<String, String>) = albumCard(group, names, zone)

    /** Sorts photos that are in no trip, all together, by the same rules as a trip. */
    suspend fun sortLoose(photos: List<Photo>): List<Verdict> = sorter.sortLoose(photos)

    /** What the photo viewer says about a photo. */
    suspend fun notes(photo: Photo): List<LookNote> = sorter.notes(photo)

    /** New files arrived in the gallery: read them. */
    fun readNew() {
        if (!mutable.value.scanning) Work.scan(app)
    }


    /** Picking settings changed: sort trips again. */
    fun settingsChanged() = refresh(force = true)

    /** The background job actually running now (photo check, or reading photos), not a stale one. */
    private fun activeJob(jobs: List<JobProgress>): JobProgress? =
        jobs.filter { it.key == "analysis" || it.key == "smarts" }.let { list ->
            list.firstOrNull { it.status == "running" } ?: list.maxByOrNull { it.done }
        }

    /** City-level name for story captions. */
    fun placeOf(photo: Photo): String? = places.placeOf(photo)

    fun searchPlaces(query: String): List<OfflinePlaces.Place> = places.searchPlaces(query)

    fun describePlace(place: OfflinePlaces.Place): String = places.describePlace(place)

    fun addHomeTown(place: OfflinePlaces.Place) = places.addHomeTown(place)

    fun removeHomeTown(town: HomeTown) = places.removeHomeTown(town)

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

    // People and faces: see [PeopleController].
    fun markArt(ids: List<Long>) = persons.markArt(ids)

    fun keepAsPeople(ids: List<Long>) = persons.keepAsPeople(ids)

    fun onlyPhotosOf(personId: Long): List<Photo> = persons.onlyPhotosOf(personId)

    suspend fun withoutPeople(chosen: Set<Long>): Pair<List<Photo>, List<Photo>> = persons.withoutPeople(chosen)

    suspend fun savedWithout(chosen: Set<Long>): Pair<List<Photo>, List<Photo>>? = persons.savedWithout(chosen)

    suspend fun bestOf(photos: List<Photo>, who: Set<Long>): List<Photo> = persons.bestOf(photos, who)

    fun leftOut(personId: Long): Set<Long> = persons.leftOut(personId)

    fun leaveOut(personId: Long, photoIds: Set<Long>) = persons.leaveOut(personId, photoIds)

    suspend fun flipbook(personId: Long): Flipbook.Book = persons.flipbook(personId)

    fun setCover(personId: Long, photo: Photo) = persons.setCover(personId, photo)

    suspend fun straysIn(photos: List<Photo>): List<StrayCard> = persons.straysIn(photos)

    val isThisAnswers: IsThisAnswers
        get() = persons.isThisAnswers

    fun photoWho(state: UiState): PhotoWho? = persons.photoWho(state)

    suspend fun findGuesses() = persons.findGuesses()

    fun doneNaming() = persons.doneNaming()

    fun together(personId: Long, me: Long?, photos: List<Photo>): Set<Long> = persons.together(personId, me, photos)

    fun photosOf(personId: Long): List<Photo> = persons.photosOf(personId)

    fun setMe(personId: Long?) = persons.setMe(personId)

    fun renamePerson(personId: Long, name: String?) = persons.renamePerson(personId, name)

    fun mergePeople(keep: Long, drop: Long) = persons.mergePeople(keep, drop)

    fun hidePerson(personId: Long) = persons.hidePerson(personId)

    fun showPerson(personId: Long) = persons.showPerson(personId)

    fun markPerson(personId: Long, kind: String?) = persons.markPerson(personId, kind)

    fun markPeople(ids: List<Long>, kind: String) = persons.markPeople(ids, kind)

    fun hidePeople(ids: List<Long>) = persons.hidePeople(ids)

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

    // The owner's taste: see [TasteController].
    suspend fun tasteRounds(key: String?): List<TasteRound> = taste.tasteRounds(key)

    suspend fun teach(key: String?, answers: List<TasteAnswer>): TasteOutcome? = taste.teach(key, answers)

    fun teachLater(key: String?, answers: List<TasteAnswer>) = taste.teachLater(key, answers)

    suspend fun likedPhotos(): List<Photo> = taste.likedPhotos()

    val canUndoTaste: Boolean
        get() = taste.canUndoTaste

    suspend fun unlike(ids: Set<Long>) = taste.unlike(ids)

    suspend fun clearTaste() = taste.clearTaste()

    suspend fun undoTaste() = taste.undoTaste()

    fun putBackTaste() = taste.putBackTaste()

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

    fun decide(photo: Photo, decision: String) =
        viewModelScope.launch {
            deciding.withLock { withContext(Dispatchers.IO) { store.decide(photo.id, decision) } }
            refresh(force = true)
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
        TextWorker.start(app)
        mutable.update { it.copy(paused = false) }
    }

    // Android's trash questions and what came of them: see [TrashFlow].
    suspend fun trashRequest(selected: Set<Long>, scope: CleanupScope): IntentSenderRequest? = trash.trashRequest(selected, scope)

    suspend fun trashRawsRequest(chosen: List<Photo>): IntentSenderRequest? = trash.trashRawsRequest(chosen)

    suspend fun trashPhotosRequest(photos: List<Photo>, suggested: Boolean = false): IntentSenderRequest? = trash.trashPhotosRequest(photos, suggested)

    suspend fun trashReplacedRequest(chosen: Set<String>): IntentSenderRequest? = trash.trashReplacedRequest(chosen)

    fun trashResult(approved: Boolean) = trash.trashResult(approved)

    override fun onCleared() {
        // Reads already running finish first: closing under them crashed the app as it closed.
        scopeJob.invokeOnCompletion { store.close() }
    }
}
