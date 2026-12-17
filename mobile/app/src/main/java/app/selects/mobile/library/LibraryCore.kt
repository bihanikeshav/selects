package app.selects.mobile.library

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import app.selects.mobile.db.Photo
import app.selects.mobile.db.PhotoStore
import app.selects.mobile.media.Raws
import app.selects.mobile.cleanup.CleanupGroup
import app.selects.mobile.cleanup.CleanupSpared

/**
 * What [LibraryViewModel] and its helpers share: the app, the photo store, the screen state, the
 * scope and the locks. The same Mutex instances everywhere, or the order of writes is lost.
 */
internal class LibraryCore(
    val app: Application,
    val store: PhotoStore,
    val mutable: MutableStateFlow<UiState>,
    val scope: CoroutineScope,
    /** Sorting: refresh, loose photos and taste changes. */
    val lock: Mutex,
    /** Keep and Reject, written in the order they were tapped. */
    val deciding: Mutex,
    /** Answers about faces, written in the order they were given. */
    val naming: Mutex,
    private val say: (String?) -> Unit,
    private val reload: (Boolean) -> Job,
) {
    fun message(text: String?) = say(text)

    fun refresh(force: Boolean = false): Job = reload(force)

    /** Ids of the phone's favourites (starred in the gallery) among [gallery]. */
    fun favouriteIds(gallery: List<Photo>): Set<Long> {
        val starred = Raws.favourites(app)
        return if (starred.isEmpty()) emptySet() else gallery.filter { it.uri in starred }.mapTo(HashSet()) { it.id }
    }

    /** [photos] without the ones the owner kept, starred or protected. */
    fun unprotected(photos: List<Photo>): List<Photo> {
        val gallery = photos.filter { it.source == "gallery" && it.decision != "keep" }
        val starred = favouriteIds(gallery)
        val spared = CleanupSpared.read(app)
        return gallery.filter { it.id !in starred && !spared.has(it) }
    }
}

/** A helper of [LibraryViewModel]: reads the shared parts under the names the view model uses. */
internal abstract class LibraryPart(protected val core: LibraryCore) {
    protected val app: Application
        get() = core.app

    protected val store: PhotoStore
        get() = core.store

    protected val mutable: MutableStateFlow<UiState>
        get() = core.mutable

    protected val state: MutableStateFlow<UiState>
        get() = core.mutable

    protected val viewModelScope: CoroutineScope
        get() = core.scope

    protected val lock: Mutex
        get() = core.lock

    protected fun message(text: String?) = core.message(text)

    protected fun refresh(force: Boolean = false): Job = core.refresh(force)
}

/** [groups] without the [protected] photos; a group left empty goes. */
internal fun withoutProtected(groups: List<CleanupGroup>, protected: Set<Long>): List<CleanupGroup> =
    if (protected.isEmpty()) groups
    else groups.mapNotNull { g -> g.candidates.filter { it.id !in protected }.takeIf { it.isNotEmpty() }?.let { g.copy(candidates = it) } }
