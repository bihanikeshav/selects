package app.selects.mobile.google

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.MediaStore
import androidx.activity.result.IntentSenderRequest
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.selects.mobile.util.formatBytes
import app.selects.mobile.db.Photo
import app.selects.mobile.gallery.MediaAccess
import app.selects.mobile.cull.Verdict
import app.selects.mobile.cleanup.Saved
import app.selects.mobile.trips.GroupKind
import app.selects.mobile.video.Video
import app.selects.mobile.video.Videos
import app.selects.mobile.library.UiState

/** What the Google Photos page shows. */
data class GoogleUi(
    val saved: GoogleBatches.Saved = GoogleBatches.Saved(),
    /** In Restored right now, from this batch (or, with no batch open, everything). */
    val arrived: Int = 0,
    val bytes: Long = 0,
    val videos: Int = 0,
    /** Arrived, but not read by Selects yet. */
    val unread: Int = 0,
    val free: Long = 0,
    val plan: GoogleBatches.Plan? = null,
    /** The batch, with its choices, that [plan] was made for. */
    val sorted: GoogleBatches.Batch? = null,
    /** Sorted photos so far, by mark: picked, fine, weak. */
    val marks: Map<String, Int> = emptyMap(),
    val videoBytes: Long = 0,
    /** Without this, videos are left alone. */
    val videosAllowed: Boolean = true,
    /** The batch's videos, to play. */
    val films: List<Video> = emptyList(),
    /** Finishing: Android is asking, or files are moving. */
    val finishing: Boolean = false,
    val message: String? = null,
) {
    /** The plan says what the owner chose last: only then may it be carried out. */
    val settled: Boolean
        get() = plan != null && sorted == saved.batch
}

/** Runs one batch of Google Photos: what arrives, how it is sorted, and the tidying at the end. */
class GoogleBatchModel(app: Application) : AndroidViewModel(app) {
    private val context: Context = app
    private val zone = ZoneId.systemDefault()
    private val mutable = MutableStateFlow(GoogleUi(GoogleBatches.read(app)))
    val state: StateFlow<GoogleUi> = mutable
    private var verdicts: Map<Long, Verdict> = emptyMap()
    private var lastCount = -1
    /** The count and time of the last reading asked for, so files that cannot be read are not asked for over and over. */
    private var asked = 0 to 0L
    private var kept = 0
    private var freed = 0L
    /** What Android is being asked right now, and what is still to ask. */
    private var asking: Step? = null
    private var steps: List<Step> = emptyList()

    /** The plan being carried out. */
    private var running: GoogleBatches.Plan = GoogleBatches.Plan()
    /** Changed since they were sorted, so left where they are. */
    private var skipped = 0
    /** Lines for the list of sorted photos that could not be written yet. */
    private val owed = ArrayList<() -> Unit>()

    private class Step(val move: Boolean, val photos: List<Photo>)

    private fun save(saved: GoogleBatches.Saved): Boolean {
        val written = runCatching { GoogleBatches.write(context, saved) }.isSuccess
        mutable.update { if (written) it.copy(saved = saved) else it.copy(message = "Could not save. Is the phone full?") }
        return written
    }

    private fun change(edit: (GoogleBatches.Batch) -> GoogleBatches.Batch) {
        val saved = mutable.value.saved
        saved.batch?.let { save(saved.copy(batch = edit(it))) }
    }

    private fun images() = MediaAccess.images(context, "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE '%Restored/'").filter { GoogleBatches.restored(it.relativePath) }

    private fun films() = Videos.all(context).filter { GoogleBatches.restored(it.relativePath) }

    /**
     * Starts a batch: [query] is what to search for, with its [month] when it is one whole month.
     * What Restored already holds stays out of it unless [include].
     */
    fun start(query: String?, month: YearMonth?, include: Boolean, scan: () -> Unit) =
        viewModelScope.launch {
            val saved = mutable.value.saved
            if (saved.batch != null || mutable.value.finishing) return@launch
            // With only some photos shared, older ones shared later would look newly downloaded.
            if (!MediaAccess.full(context)) {
                mutable.update { it.copy(message = "Allow Selects to see all photos first.") }
                return@launch
            }
            val videos = MediaAccess.videos(context)
            val held = withContext(Dispatchers.IO) { runCatching { images().map { it.uri } + (if (videos) films().map { it.uri } else emptyList()) }.getOrNull() }
            if (held == null) {
                mutable.update { it.copy(message = "Could not read the gallery. Try again.") }
                return@launch
            }
            val waiting = saved.waiting.intersect(held.toSet())
            // A trip that waits for the next month goes on waiting while a place or a year is sorted.
            val carried = if (month != null || include) waiting else emptySet()
            val before = if (include) emptySet() else held.toSet() - carried
            val begun = save(GoogleBatches.Saved(GoogleBatches.Batch(System.currentTimeMillis(), month, before, carried, query = query, videos = videos), waiting - carried, saved.months))
            if (!begun) return@launch
            lastCount = -1
            if (include || carried.isNotEmpty()) scan()
            if (query != null) openGooglePhotos(query)
        }

    /**
     * Opens Google Photos with [query] already searched for, by the link its own website uses for a
     * search. Its app takes that link once someone is signed in; when it does not, it opens as usual.
     * The words are copied as well, to paste if the search comes up empty.
     */
    fun openGooglePhotos(query: String?) {
        if (query != null) runCatching { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Search", query)) }
        val intent = context.packageManager.getLaunchIntentForPackage(GoogleBatches.PACKAGE)
        if (intent == null) mutable.update { it.copy(message = "Google Photos is not on this phone.") }
        else {
            val search = query?.let { android.content.Intent(android.content.Intent.ACTION_VIEW, GoogleBatches.searchLink(it)).setPackage(GoogleBatches.PACKAGE) }
            listOfNotNull(search, intent).any { runCatching { context.startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
        }
    }

    /**
     * Counts what is in Restored, and has new files read once they stop arriving. Called every few
     * seconds while the page is open.
     */
    suspend fun look(known: Set<String>, busy: Boolean, scan: () -> Unit) {
        val batch = mutable.value.saved.batch
        val allowed = MediaAccess.videos(context)
        val (photos, films, free) =
            withContext(Dispatchers.IO) {
                val all = runCatching { images() }.getOrDefault(emptyList()).filter { if (batch == null) it.uri !in mutable.value.saved.waiting else it.uri !in batch.before }
                val films = if (allowed && batch?.videos != false) runCatching { films() }.getOrDefault(emptyList()).filter { it.uri !in batch?.before.orEmpty() } else emptyList()
                Triple(all, films, runCatching { StatFs(context.getExternalFilesDir(null)!!.path).availableBytes }.getOrDefault(0L))
            }
        val unread = if (batch == null) 0 else photos.count { it.uri !in known }
        mutable.update { it.copy(arrived = photos.size, bytes = photos.sumOf { p -> p.bytes }, videos = films.size, videoBytes = films.sumOf { v -> v.bytes }, videosAllowed = allowed && batch?.videos != false, films = films, unread = unread, free = free) }
        val time = System.currentTimeMillis()
        if (unread > 0 && !busy && photos.size == lastCount && (asked.first != photos.size || time - asked.second > 60_000)) {
            asked = photos.size to time
            scan()
        }
        lastCount = photos.size
    }

    /** Sorts the batch again: after reading, a change of mind, or a trip sorted differently. */
    suspend fun sort(library: UiState, loose: suspend (List<Photo>) -> List<Verdict>) {
        val saved = mutable.value.saved
        val batch = saved.batch
        if (batch == null) {
            val marks = withContext(Dispatchers.IO) { GoogleBatches.marks(context) }
            return mutable.update { it.copy(plan = null, sorted = null, marks = marks) }
        }
        if (mutable.value.finishing) return
        val films = withContext(Dispatchers.IO) { if (batch.videos && MediaAccess.videos(context)) GoogleBatches.films(batch, runCatching { Videos.list(context) }.getOrDefault(emptyList())) else emptyList() }
        val (plan, all) =
            withContext(Dispatchers.Default) {
                val members = GoogleBatches.members(batch, library.albums.flatMap { it.photos }.distinctBy { it.id })
                val trips = library.albums.map { it.group }
                val fromTrips = library.albums.filter { it.group.kind == GroupKind.TRIP }.flatMap { library.culls[it.key]?.verdicts.orEmpty() }.associateBy { it.photo.id }
                val rest = members.filter { it.id !in fromTrips }
                val all = fromTrips + loose(rest).associateBy { it.photo.id }
                GoogleBatches.plan(batch, members + films, all, GoogleBatches.waiting(batch, members, trips, saved.months, zone, LocalDate.now(zone))) to all
            }
        val marks = withContext(Dispatchers.IO) { GoogleBatches.marks(context) }
        if (mutable.value.finishing) return
        verdicts = all
        mutable.update { it.copy(plan = plan, sorted = batch, marks = marks) }
    }

    fun setOnlyBest(on: Boolean) = change { it.copy(onlyBest = on) }

    fun dontWait() = change { it.copy(noWaiting = true) }

    /** The owner moved these to the other side. */
    fun choose(photos: List<Photo>, keep: Boolean) = change { b -> b.copy(choices = b.choices + photos.associate { it.uri to keep }) }

    /** Ends the batch without touching a file. */
    fun cancel() {
        stop(null)
        save(mutable.value.saved.copy(batch = null, waiting = mutable.value.saved.waiting + mutable.value.saved.batch?.carried.orEmpty()))
    }

    // ---- Finishing: Android asks before any file is moved or removed ----------------------------

    /** The first question to show, or null when there is nothing to ask. */
    suspend fun finish(): IntentSenderRequest? {
        val ui = mutable.value
        val batch = ui.saved.batch ?: return null
        val plan = ui.plan ?: return null
        if (ui.finishing) return null
        if (!ui.settled) {
            mutable.update { it.copy(message = "Still sorting. Try again in a moment.") }
            return null
        }
        mutable.update { it.copy(finishing = true) }
        val now = here() ?: return null
        // Something arrived while the owner was looking: it is sorted first, not left behind.
        val planned = (plan.keep + plan.remove + plan.waiting).mapTo(HashSet()) { it.uri }
        val late = now.count { (uri, f) -> GoogleBatches.restored(f.folder) && uri !in batch.before && uri !in planned && (batch.videos || "/video/" !in uri) }
        if (late > 0) {
            stop("%,d more arrived. Finish again once they are sorted.".format(late))
            return null
        }
        kept = 0
        freed = 0
        skipped = 0
        running = plan
        steps = plan.keep.chunked(CHUNK).map { Step(true, it) } + plan.remove.chunked(CHUNK).map { Step(false, it) }
        return next()
    }

    /** Every photo and video in the gallery now, by uri. */
    private fun present(): Map<String, GoogleBatches.Seen> =
        MediaAccess.images(context).associate { it.uri to GoogleBatches.Seen(it.relativePath, it.bytes, it.modified) } +
            (if (MediaAccess.videos(context)) Videos.all(context).associate { it.uri to GoogleBatches.Seen(it.relativePath, it.bytes, it.modified) } else emptyMap())

    /** [present], or null after stopping: without it nothing can be checked. */
    private suspend fun here(): Map<String, GoogleBatches.Seen>? =
        withContext(Dispatchers.IO) { runCatching { present() }.getOrNull() } ?: run {
            stop("Could not read the gallery. Nothing more was moved or removed.")
            null
        }

    /**
     * The next question, made from the files as they are now: the owner may have moved or edited
     * some since the sort, or since the last question. Null when the batch is done, or was stopped.
     */
    private suspend fun next(): IntentSenderRequest? {
        while (true) {
            if (Build.VERSION.SDK_INT < 30) {
                stop(null)
                return null
            }
            val now = here() ?: return null
            // Stopped while the gallery was read: nothing is asked any more.
            val batch = mutable.value.saved.batch
            if (batch == null || !mutable.value.finishing) return null
            val step = steps.firstOrNull()
            if (step == null) {
                done(batch)
                return null
            }
            steps = steps.drop(1)
            val photos =
                if (step.move) step.photos.filter { p -> now[p.uri]?.let { GoogleBatches.restored(it.folder) } == true }
                else GoogleBatches.removable(batch, running.copy(remove = step.photos), now)
            if (!step.move) skipped += step.photos.count { it.uri in now } - photos.size
            if (photos.isEmpty()) continue
            val uris = photos.map { Uri.parse(it.uri) }
            val request =
                runCatching {
                    val intent = if (step.move) MediaStore.createWriteRequest(context.contentResolver, uris) else MediaStore.createDeleteRequest(context.contentResolver, uris)
                    IntentSenderRequest.Builder(intent.intentSender).build()
                }.getOrNull()
            if (request == null) stop("Android could not prepare the request. Try again.") else asking = Step(step.move, photos)
            return request
        }
    }

    private fun stop(message: String?) {
        asking = null
        steps = emptyList()
        mutable.update { it.copy(finishing = false, message = message ?: it.message) }
    }

    /** Android's answer to the question on screen. Returns the next question, if any. */
    suspend fun answered(approved: Boolean): IntentSenderRequest? {
        val step = asking ?: return null
        asking = null
        if (!approved) {
            stop("Stopped. Nothing more was moved or removed.")
            return null
        }
        if (step.move) withContext(Dispatchers.IO) { move(step.photos) }
        // What really happened, not what was asked: Android can say yes and still leave a file.
        val now = here() ?: return null
        val (changed, left) = step.photos.partition { p -> if (step.move) now[p.uri]?.let { GoogleBatches.kept(it.folder) } == true else p.uri !in now }
        if (step.move) kept += changed.size else freed += changed.sumOf { it.bytes }
        record(changed, step.move)
        withContext(Dispatchers.IO) { if (step.move) Saved.google(context, kept = changed.size) else Saved.google(context, removed = changed.size) }
        // Picks the owner moved elsewhere are safe there; only those still in Restored are a problem.
        val stuck = if (step.move) left.count { p -> now[p.uri]?.let { GoogleBatches.restored(it.folder) } == true } else left.size
        if (stuck > 0) {
            // Nothing is removed until every pick is safe.
            stop(if (step.move) "%,d could not be moved to Selects. Nothing was removed.".format(stuck) else "%,d could not be removed and stay in Restored.".format(stuck))
            return null
        }
        return next()
    }

    private suspend fun record(photos: List<Photo>, kept: Boolean) {
        val batch = mutable.value.saved.batch ?: return
        val marks = verdicts
        owed += { GoogleBatches.record(context, batch, photos, kept, marks) }
        withContext(Dispatchers.IO) { owed.removeAll { runCatching(it).isSuccess } }
    }

    /** Into DCIM/Selects. The file itself is untouched, so its date and place stay. One that left Restored meanwhile is left alone. */
    private fun move(photos: List<Photo>) {
        val now = runCatching { present() }.getOrNull() ?: return
        photos.filter { p -> now[p.uri]?.let { GoogleBatches.restored(it.folder) } == true }
            .forEach { p -> runCatching { context.contentResolver.update(Uri.parse(p.uri), ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, GoogleBatches.KEPT_FOLDER) }, null, null) } }
    }

    private suspend fun done(batch: GoogleBatches.Batch) {
        asking = null
        withContext(Dispatchers.IO) { owed.removeAll { runCatching(it).isSuccess } }
        val saved = mutable.value.saved
        // Stopped, and perhaps another begun, while that was written: this one has no say any more.
        if (saved.batch?.id != batch.id || !mutable.value.finishing) return
        if (!save(GoogleBatches.Saved(null, saved.waiting + running.waiting.map { it.uri }, saved.months + GoogleBatches.covered(batch)))) return mutable.update { it.copy(finishing = false) }
        val marks = withContext(Dispatchers.IO) { GoogleBatches.marks(context) }
        mutable.update {
            it.copy(
                finishing = false,
                plan = null,
                sorted = null,
                marks = marks,
                message =
                    "Batch done: %,d moved to the Selects album, %s freed".format(kept, formatBytes(freed)) +
                        (if (skipped > 0) ". %,d changed meanwhile and stay".format(skipped) else "") +
                        (if (owed.isNotEmpty()) ". The list could not be saved" else ""),
            )
        }
    }

    fun clearMessage() = mutable.update { it.copy(message = null) }

    companion object {
        /** Photos in one of Android's questions. */
        private const val CHUNK = 1_000
    }
}
