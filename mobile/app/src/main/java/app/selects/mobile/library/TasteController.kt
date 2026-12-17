package app.selects.mobile.library

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import app.selects.mobile.db.Photo
import app.selects.mobile.cull.TasteAnswer
import app.selects.mobile.cull.TasteOutcome
import app.selects.mobile.cull.TasteRound
import app.selects.mobile.cull.TasteRounds
import app.selects.mobile.cull.TasteTeacher
import app.selects.mobile.trips.GroupKind

/** Teaching the owner's taste: the rounds of photos to like, what was learned, and taking it back. */
internal class TasteController(core: LibraryCore, private val sorter: TripSorter) : LibraryPart(core) {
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
                        runCatching { TasteTeacher.learn(app, answers, sorter.tasteDecisions()) { sorter.tasteFeatures() } }.onFailure { runCatching { TasteTeacher.restore(app, was) } }.getOrThrow()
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
        TasteTeacher.refit(app, sorter.tasteDecisions(), sorter.tasteFeatures(), forget = true)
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
}
