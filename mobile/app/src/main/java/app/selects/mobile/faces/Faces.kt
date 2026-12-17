package app.selects.mobile.faces

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import app.selects.mobile.AppSettings
import app.selects.mobile.Photo
import app.selects.mobile.Work

/** One face in a photo, for avatars, "subject sharp" checks and per-person eye checks. */
data class FaceBox(
    val faceId: Long,
    /** Null for a face that belongs to no one yet (a stranger, or too small to tell). */
    val personId: Long?,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val score: Float,
    /** Probability both eyes are closed, null when it cannot be judged (sunglasses, too small, turned away). */
    val eyesClosed: Float?,
    /** Longer side in pixels of the 1024 px preview. */
    val px: Int,
)

/**
 * Face signals for one photo.
 *
 * [faces] counts clear faces (at least [Faces.COUNT_PX] px in a 1024 px preview), not tiny
 * passers-by. [people] are known people in the photo (P1, P2... or named). [hasMe] is null when no
 * owner is known yet (see [Faces.me]). [eyesClosed] counts clear faces with both eyes closed.
 * [myEyesClosed] is null when the owner is not in the photo or their eyes cannot be judged.
 */
data class FaceInfo(
    val faces: Int,
    val people: List<Long>,
    val hasMe: Boolean?,
    val eyesClosed: Int,
    val myEyesClosed: Boolean?,
    val boxes: List<FaceBox>,
)

/** The owner: confirmed by them, or else suggested (the most photographed person). */
data class Me(val person: Person, val confirmed: Boolean)

/**
 * Faces and people, for culling, stories and the People screen. Everything here reads faces.db;
 * photos the face pass has not read yet are absent from [faceSignals].
 */
object Faces {
    const val WORK = "selects-faces"
    const val NOTIFICATION = 6

    /** Faces smaller than this are passers-by: kept with a box, but not counted. */
    const val COUNT_PX = 28

    /**
     * Eyes count as closed at this probability. Checked by eye on 435 trip faces: above it are
     * closed eyes, laughing squints and faces looking down; just below 0.6 were mostly open.
     */
    const val CLOSED = 0.6f

    /**
     * Finds faces in photos the face pass has not read. Safe to call often: a queued or running
     * pass is kept. Waits for the charger when the owner asked for that; does nothing while paused
     * or until the face models are installed.
     */
    fun start(context: Context, after: Boolean = false) {
        if (Work.paused(context)) return
        // Without the models there are no faces to wait for: the rest of the photo can be measured now.
        if (!FaceModels.ready(context)) return app.selects.mobile.LookWorker.start(context)
        WorkManager.getInstance(context)
            .enqueueUniqueWork(
                WORK,
                // [after]: queued behind a pass that is running now.
                if (after) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<FaceWorker>()
                    .setConstraints(charging(context))
                    .build(),
            )
    }

    /**
     * Reads only the photos whose faces have to be found again ([FaceStore.readAgain]), at once: until
     * then their faces are shown in the wrong place. They are few, so the charger is not waited for.
     * False when there is nothing to read again, and nothing was queued.
     */
    fun again(context: Context): Boolean {
        if (Work.paused(context) || !FaceModels.ready(context)) return false
        if (FaceStore(context).use { it.waitingAgain() } == 0) return false
        WorkManager.getInstance(context)
            .beginUniqueWork(WORK, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<FaceWorker>().setInputData(androidx.work.workDataOf(FaceWorker.AGAIN to true)).addTag(AGAIN_TAG).build())
            // Then whatever was still to be read, as usual.
            .then(OneTimeWorkRequestBuilder<FaceWorker>().setConstraints(charging(context)).build())
            .enqueue()
        return true
    }

    /** Marks a repair pass, so a change of the charger rule leaves it as it is. */
    const val AGAIN_TAG = "faces-again"

    /** On the charger only, when the owner asked for that. */
    private fun charging(context: Context) = Constraints.Builder().setRequiresCharging(AppSettings.chargingOnly(context)).build()

    /** A face pass is reading photos now. The other heavy jobs wait for it, then it starts them. */
    @Suppress("UNUSED_PARAMETER")
    fun running(context: Context): Boolean = reading.get() > 0

    /** Face passes reading photos in this process; cleared before a pass starts the jobs that waited. */
    internal val reading = java.util.concurrent.atomic.AtomicInteger()

    /*
     * The photo models stood aside for a face pass, which starts them again when it ends. Only then:
     * the photo models start a face pass when they end, and the two would start each other for ever.
     * Saved, so a pass that is ended with the app and run again still starts them.
     */
    private const val SMARTS_WAITING = "smarts_waiting"
    private val waitingLock = Any()

    private fun tasks(context: Context) = context.applicationContext.getSharedPreferences("tasks", Context.MODE_PRIVATE)

    /** The photo models stood aside for a face pass. */
    internal fun smartsWait(context: Context) = synchronized(waitingLock) { tasks(context).edit().putBoolean(SMARTS_WAITING, true).commit() }

    /** Whether the photo models stood aside; the answer is given once. */
    internal fun takeSmartsWaiting(context: Context): Boolean =
        synchronized(waitingLock) {
            tasks(context).getBoolean(SMARTS_WAITING, false).also { if (it) tasks(context).edit().remove(SMARTS_WAITING).commit() }
        }

    fun stop(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
    }

    /** Face boxes per photo, biggest first. */
    fun facesIn(context: Context, photoIds: Collection<Long>): Map<Long, List<Face>> = FaceStore(context).use { it.faces(photoIds) }

    fun faceSignals(context: Context, photos: List<Photo>): Map<Long, FaceInfo> =
        FaceStore(context).use { store -> faceSignals(store, photos.map { it.id }) }

    fun faceSignals(store: FaceStore, photoIds: Collection<Long>): Map<Long, FaceInfo> {
        if (photoIds.isEmpty()) return emptyMap()
        val done = store.doneAmong(photoIds)
        val read = photoIds.filter { it in done }
        if (read.isEmpty()) return emptyMap()
        val faces = store.faces(read, added = true)
        val people = store.people(all = true).associateBy { it.id }
        val me = store.me()?.first?.id
        return read.associateWith { id ->
            // Statues and paintings have faces, but nobody is in the photo because of them.
            val list = faces[id].orEmpty().filter { f -> f.personId?.let { people[it]?.art } != true }
            val clear = list.filter { it.px >= COUNT_PX }
            val known = list.mapNotNull { it.personId }.filter { people[it]?.known == true }.distinct()
            val mine = if (me == null) emptyList() else list.filter { it.personId == me }
            FaceInfo(
                faces = clear.size,
                people = known,
                hasMe = if (me == null) null else mine.isNotEmpty(),
                eyesClosed = clear.count { (it.eyesClosed ?: 0f) >= CLOSED },
                myEyesClosed = mine.mapNotNull { it.eyesClosed }.maxOrNull()?.let { it >= CLOSED },
                boxes = list.filter { it.px > 0 }.map { FaceBox(it.id, it.personId, it.x, it.y, it.w, it.h, it.score, it.eyesClosed, it.px) },
            )
        }
    }

    /** People to show, most photographed first (the owner first once confirmed). */
    fun people(context: Context, all: Boolean = false): List<Person> = FaceStore(context).use { it.people(all) }

    /** Who is in each photo. */
    fun peopleIn(context: Context, photoIds: Collection<Long>): Map<Long, List<PersonRef>> = FaceStore(context).use { it.peopleIn(photoIds) }

    /** Photo ids this person is in. */
    fun photosOf(context: Context, personId: Long): List<Long> = FaceStore(context).use { it.photosOf(personId) }

    /** The owner, or the suggestion (P1) until they confirm. */
    fun me(context: Context): Me? = FaceStore(context).use { s -> s.me()?.let { (p, confirmed) -> Me(p, confirmed) } }

    fun setMe(context: Context, personId: Long?) = FaceStore(context).use { it.setMe(personId) }

    /** See [FaceStore.guesses]. */
    fun guesses(context: Context): List<FaceStore.Guess> = FaceStore(context).use { it.guesses() }

    fun rename(context: Context, personId: Long, name: String?) = FaceStore(context).use { it.rename(personId, name) }

    fun merge(context: Context, keep: Long, drop: Long) = FaceStore(context).use { it.merge(keep, drop) }

    fun hide(context: Context, personId: Long, hidden: Boolean = true) = FaceStore(context).use { it.hide(personId, hidden) }

    fun setKind(context: Context, personId: Long, kind: String?) = FaceStore(context).use { it.setKind(personId, kind) }

    fun showAgain(context: Context, personId: Long) = FaceStore(context).use { it.showAgain(personId) }

    /** Photos where this person is the only one clearly there. */
    fun onlyPhotosOf(context: Context, personId: Long): List<Long> = FaceStore(context).use { it.onlyPhotosOf(personId) }

    fun hidden(context: Context): List<Person> = FaceStore(context).use { it.hiddenPeople() }

    /** Photos with only people the owner marked strangers in them. See [FaceStore.strangerPhotos]. */
    fun strangerPhotos(context: Context): List<Long> = FaceStore(context).use { it.strangerPhotos() }

    fun setCover(context: Context, personId: Long, photoId: Long) = FaceStore(context).use { it.setCover(personId, photoId) }

    /** See [FaceStore.without]. Worked out once, and again only when faces or people have changed. */
    fun without(context: Context, chosen: Set<Long>): Without =
        FaceStore(context).use { s ->
            val state = s.state()
            WithoutCache.read(context, chosen)?.takeIf { it.first == state }?.second ?: s.without(chosen).also { WithoutCache.write(context, chosen, state, it) }
        }

    /** What [without] said last time, whatever has changed since. */
    fun savedWithout(context: Context, chosen: Set<Long>): Without? = WithoutCache.read(context, chosen)?.second

    /** Faces in [photoIds] too rare for People, with who they may be. */
    fun strays(context: Context, photoIds: Collection<Long>): List<Stray> = FaceStore(context).use { it.strays(photoIds) }

    /** Says who [faceIds] are: someone known. */
    fun place(context: Context, faceIds: Collection<Long>, personId: Long) = FaceStore(context).use { it.place(faceIds, personId) }

    /** Everyone in one photo, the largest face first, then those the owner added. Faces too small to tell are left out. */
    fun inPhoto(context: Context, photoId: Long): List<app.selects.mobile.ui.InPhoto> =
        FaceStore(context).use { store ->
            val people = store.people(all = true).associateBy { it.id }
            store.faces(listOf(photoId), added = true)[photoId].orEmpty().filter { it.px == 0 || it.px >= COUNT_PX }.map { f ->
                // Grouped with one other photo at most: nobody the owner has seen on the People page.
                val p = f.personId?.let(people::get)?.takeIf { it.known || it.kind != null || it.hidden }
                val name =
                    when {
                        p == null -> "No name"
                        p.isMe -> "You"
                        p.kind == Person.STRANGER -> "Nobody you know"
                        p.art -> "Statue or picture"
                        else -> p.name
                    }
                app.selects.mobile.ui.InPhoto(f.takeIf { it.px > 0 }, p?.id, name)
            }
        }

    /** Says someone is in a photo without pointing at a face, or takes that back. */
    fun addTo(context: Context, photoId: Long, personId: Long) = FaceStore(context).use { it.addTo(photoId, personId) }

    fun takeFrom(context: Context, photoId: Long, personId: Long) = FaceStore(context).use { it.takeFrom(photoId, personId) }

    fun placeNew(context: Context, faceIds: Collection<Long>, name: String) = FaceStore(context).use { it.placeNew(faceIds, name) }

    fun placeStrangers(context: Context, faceIds: Collection<Long>, sure: Boolean = false) = FaceStore(context).use { it.placeStrangers(faceIds, sure) }

    fun unplace(context: Context, faceIds: Collection<Long>, added: Long? = null) = FaceStore(context).use { it.unplace(faceIds, added) }

    /** Says [faceIds] are not [personId], or ([not] false) takes that back. */
    fun refuse(context: Context, faceIds: Collection<Long>, personId: Long, not: Boolean = true) = FaceStore(context).use { it.refuse(faceIds, personId, not) }

    /** Faces were grouped by an older version of the app. */
    fun outdated(context: Context): Boolean = FaceStore(context).use { FaceWorker.outdated(it) && it.people(all = true).isNotEmpty() }

    /** Groups every face again, with what the owner said since. */
    fun regroup(context: Context) = FaceStore(context).use { FaceWorker.cluster(it, refine = true) }

    fun tell(context: Context, faceId: Long, personId: Long) = FaceStore(context).use { it.tell(faceId, personId) }

    fun join(context: Context, stacks: Collection<Long>, into: Long) = FaceStore(context).use { it.join(stacks, into) }

    fun unjoin(context: Context, joined: FaceStore.Joined) = FaceStore(context).use { it.unjoin(joined) }

    fun maybeSame(context: Context, a: Long, b: Long) = FaceStore(context).use { it.maybeSame(a, b) }

    fun notSame(context: Context, a: Long, b: Long) = FaceStore(context).use { it.notSame(a, b) }

    /** Takes one face out of its person (null) or gives it to another; clustering leaves it there. */
    fun moveFace(context: Context, faceId: Long, personId: Long?) = FaceStore(context).use { it.moveFace(faceId, personId) }

    /** A face for an avatar: photo id plus box. */
    fun cover(context: Context, personId: Long): Face? =
        FaceStore(context).use { s -> s.person(personId)?.coverFaceId?.let { s.face(it) } }
}
