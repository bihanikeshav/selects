package app.selects.mobile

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
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    /** Sorted photos so far, by mark: picked, fine, weak. */
    val marks: Map<String, Int> = emptyMap(),
    /** The first photo ever removed: the owner checks it is still in Google Photos before the rest go. */
    val proof: String? = null,
    val proofTaken: Long = 0,
    /** A copy of that photo, kept by Selects until the owner has looked. */
    val proofFile: String? = null,
    /** The owner found that Google Photos loses what is removed here: nothing is removed any more. */
    val blocked: Boolean = false,
    /** Finishing: Android is asking, or files are moving. */
    val finishing: Boolean = false,
    val message: String? = null,
)

/** Runs one batch of Google Photos: what arrives, how it is sorted, and the tidying at the end. */
class GoogleBatchModel(app: Application) : AndroidViewModel(app) {
    private val context: Context = app
    private val zone = ZoneId.systemDefault()
    private val mutable = MutableStateFlow(GoogleUi(GoogleBatches.read(app), proof = prefs().getString(PROOF, null), proofTaken = prefs().getLong(PROOF_TAKEN, 0), proofFile = copyFile().path, blocked = prefs().getBoolean(BLOCKED, false)))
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

    private class Step(val move: Boolean, val photos: List<Photo>, val proof: Boolean = false)

    private fun prefs() = context.getSharedPreferences("google", Context.MODE_PRIVATE)

    private fun save(saved: GoogleBatches.Saved) {
        GoogleBatches.write(context, saved)
        mutable.update { it.copy(saved = saved) }
    }

    private fun change(edit: (GoogleBatches.Batch) -> GoogleBatches.Batch) {
        val saved = mutable.value.saved
        saved.batch?.let { save(saved.copy(batch = edit(it))) }
    }

    private fun images() = MediaAccess.images(context, "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE '%Restored/'").filter { GoogleBatches.restored(it.relativePath) }

    /** Starts a batch. What Restored already holds stays out of it unless [include]. */
    fun start(month: YearMonth?, include: Boolean, scan: () -> Unit) =
        viewModelScope.launch {
            val saved = mutable.value.saved
            val held = withContext(Dispatchers.IO) { runCatching { images().map { it.uri } }.getOrNull() }
            if (held == null) {
                mutable.update { it.copy(message = "Could not read the gallery. Try again.") }
                return@launch
            }
            val waiting = saved.waiting.intersect(held.toSet())
            val before = if (include) emptySet() else held.toSet() - waiting
            save(GoogleBatches.Saved(GoogleBatches.Batch(System.currentTimeMillis(), month, before, waiting), emptySet(), saved.months))
            lastCount = -1
            if (include || waiting.isNotEmpty()) scan()
            openGooglePhotos(month)
        }

    /** Opens Google Photos, with the month ready to paste in its search. */
    fun openGooglePhotos(month: YearMonth?) {
        if (month != null)
            runCatching { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Month", label(month))) }
        val intent = context.packageManager.getLaunchIntentForPackage(GoogleBatches.PACKAGE)
        if (intent == null) mutable.update { it.copy(message = "Google Photos is not on this phone.") }
        else runCatching { context.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /**
     * Counts what is in Restored, and has new files read once they stop arriving. Called every few
     * seconds while the page is open.
     */
    suspend fun look(known: Set<String>, busy: Boolean, scan: () -> Unit) {
        val batch = mutable.value.saved.batch
        val (photos, videos, free) =
            withContext(Dispatchers.IO) {
                val all = runCatching { images() }.getOrDefault(emptyList()).filter { if (batch == null) it.uri !in mutable.value.saved.waiting else it.uri !in batch.before }
                val films = if (MediaAccess.videos(context)) runCatching { Videos.list(context) }.getOrDefault(emptyList()).count { GoogleBatches.restored(it.relativePath) } else 0
                Triple(all, films, runCatching { StatFs(context.getExternalFilesDir(null)!!.path).availableBytes }.getOrDefault(0L))
            }
        val unread = if (batch == null) 0 else photos.count { it.uri !in known }
        mutable.update { it.copy(arrived = photos.size, bytes = photos.sumOf { p -> p.bytes }, videos = videos, unread = unread, free = free) }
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
        val batch = saved.batch ?: return mutable.update { it.copy(plan = null) }
        if (asking != null) return
        val (plan, all) =
            withContext(Dispatchers.Default) {
                val members = GoogleBatches.members(batch, library.albums.flatMap { it.photos }.distinctBy { it.id })
                val trips = library.albums.map { it.group }
                val fromTrips = library.albums.filter { it.group.kind == GroupKind.TRIP }.flatMap { library.culls[it.key]?.verdicts.orEmpty() }.associateBy { it.photo.id }
                val rest = members.filter { it.id !in fromTrips }
                val all = fromTrips + loose(rest).associateBy { it.photo.id }
                GoogleBatches.plan(batch, members, all, GoogleBatches.waiting(batch, members, trips, saved.months, zone, LocalDate.now(zone))) to all
            }
        verdicts = all
        mutable.update { it.copy(plan = plan, marks = withContext(Dispatchers.IO) { GoogleBatches.marks(context) }) }
    }

    fun setOnlyBest(on: Boolean) = change { it.copy(onlyBest = on) }

    fun dontWait() = change { it.copy(noWaiting = true) }

    /** The owner moved these to the other side. */
    fun choose(photos: List<Photo>, keep: Boolean) = change { b -> b.copy(choices = b.choices + photos.associate { it.uri to keep }) }

    /** Ends the batch without touching a file. */
    fun cancel() = save(mutable.value.saved.copy(batch = null, waiting = mutable.value.saved.batch?.carried.orEmpty()))

    // ---- Finishing: Android asks before any file is moved or removed ----------------------------

    /** The first question to show, or null when there is nothing to ask. */
    suspend fun finish(): IntentSenderRequest? {
        val batch = mutable.value.saved.batch ?: return null
        val plan = mutable.value.plan ?: return null
        val gone = if (prefs().getBoolean(BLOCKED, false)) emptyList() else removable(batch, plan)
        kept = 0
        freed = 0
        val proof = if (prefs().getBoolean(PROVEN, false)) null else gone.minByOrNull { it.bytes }
        steps = plan.keep.chunked(CHUNK).map { Step(true, it) } + (if (proof != null) listOf(Step(false, listOf(proof), proof = true)) else gone.chunked(CHUNK).map { Step(false, it) })
        mutable.update { it.copy(finishing = true) }
        return next() ?: run {
            done()
            null
        }
    }

    private suspend fun removable(batch: GoogleBatches.Batch, plan: GoogleBatches.Plan): List<Photo> =
        withContext(Dispatchers.IO) { GoogleBatches.removable(batch, plan, MediaAccess.images(context).associate { it.uri to (it.relativePath to it.bytes) }) }

    private fun next(): IntentSenderRequest? {
        if (Build.VERSION.SDK_INT < 30) return null
        val step = steps.firstOrNull() ?: return null
        steps = steps.drop(1)
        asking = step
        val uris = step.photos.map { Uri.parse(it.uri) }
        return runCatching {
            if (step.proof) keepCopy(step.photos[0])
            val intent = if (step.move) MediaStore.createWriteRequest(context.contentResolver, uris) else MediaStore.createDeleteRequest(context.contentResolver, uris)
            IntentSenderRequest.Builder(intent.intentSender).build()
        }.getOrElse {
            stop("Android could not prepare the request. Try again.")
            null
        }
    }

    private fun stop(message: String?) {
        asking = null
        steps = emptyList()
        mutable.update { it.copy(finishing = false, message = message) }
    }

    /** Android's answer to the question on screen. Returns the next question, if any. */
    suspend fun answered(approved: Boolean): IntentSenderRequest? {
        val step = asking ?: return null
        asking = null
        if (!approved) {
            stop("Stopped. Nothing more was moved or removed.")
            return null
        }
        if (step.move) {
            val left = withContext(Dispatchers.IO) { move(step.photos) }
            if (left > 0) {
                // A photo to keep that could not be moved: nothing is removed until it is safe.
                stop("%,d photo%s could not be moved. Nothing was removed.".format(left, if (left == 1) "" else "s"))
                return null
            }
            kept += step.photos.size
            record(step.photos, true)
        } else {
            freed += step.photos.sumOf { it.bytes }
            record(step.photos, false)
        }
        if (step.proof) {
            prefs().edit().putString(PROOF, step.photos[0].name).putLong(PROOF_TAKEN, step.photos[0].taken).apply()
            mutable.update { it.copy(proof = step.photos[0].name, proofTaken = step.photos[0].taken) }
            stop(null)
            return null
        }
        return next() ?: run {
            done()
            null
        }
    }

    private suspend fun record(photos: List<Photo>, kept: Boolean) {
        val batch = mutable.value.saved.batch ?: return
        withContext(Dispatchers.IO) { runCatching { GoogleBatches.record(context, batch, photos, kept, verdicts) } }
    }

    /** Into DCIM/Selects. The file itself is untouched, so its date and place stay. Returns how many did not move. */
    private fun move(photos: List<Photo>): Int {
        val resolver = context.contentResolver
        photos.forEach { p -> runCatching { resolver.update(Uri.parse(p.uri), ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, GoogleBatches.KEPT_FOLDER) }, null, null) } }
        val now = MediaAccess.images(context).associate { it.uri to it.relativePath }
        return photos.count { p -> now[p.uri]?.let(GoogleBatches::kept) != true }
    }

    private suspend fun done() {
        asking = null
        val saved = mutable.value.saved
        val batch = saved.batch ?: return
        val plan = mutable.value.plan ?: return
        save(GoogleBatches.Saved(null, plan.waiting.mapTo(HashSet()) { it.uri }, saved.months + listOfNotNull(batch.month)))
        mutable.update {
            it.copy(
                finishing = false,
                plan = null,
                marks = withContext(Dispatchers.IO) { GoogleBatches.marks(context) },
                message = "Batch done: %,d moved to the Selects album, %s freed".format(kept, formatBytes(freed)),
            )
        }
    }

    // ---- The first removal: does Google Photos still have it? ------------------------------------

    private fun copyFile() = File(context.filesDir, "google-proof")

    private fun keepCopy(p: Photo) {
        context.contentResolver.openInputStream(Uri.parse(p.uri))!!.use { input -> copyFile().outputStream().use { input.copyTo(it) } }
    }

    /** The owner looked: the photo is [there] (removing is safe from now on), or it is gone and comes back. */
    fun proved(there: Boolean) =
        viewModelScope.launch {
            val name = mutable.value.proof ?: return@launch
            if (there) prefs().edit().putBoolean(PROVEN, true).remove(PROOF).apply()
            else {
                val back =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name) }
                            GallerySave.place(values, "DCIM/Restored/")
                            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
                            context.contentResolver.openOutputStream(uri)!!.use { out -> copyFile().inputStream().use { it.copyTo(out) } }
                            GallerySave.finish(context, uri)
                        }.isSuccess
                    }
                if (!back) {
                    mutable.update { it.copy(message = "Could not put the photo back. Try again.") }
                    return@launch
                }
                prefs().edit().remove(PROOF).putBoolean(BLOCKED, true).apply()
            }
            withContext(Dispatchers.IO) { copyFile().delete() }
            mutable.update { it.copy(proof = null, blocked = !there, message = if (there) null else "The photo is back on your phone. Nothing more will be removed.") }
        }

    fun clearMessage() = mutable.update { it.copy(message = null) }

    companion object {
        /** Photos in one of Android's questions. */
        private const val CHUNK = 1_000
        private const val PROOF = "proof"
        private const val PROOF_TAKEN = "proof-taken"
        private const val PROVEN = "proven"
        private const val BLOCKED = "blocked"

        fun label(month: YearMonth): String = month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH))
    }
}
