package app.selects.mobile.library

import app.selects.mobile.db.JobProgress
import app.selects.mobile.db.Photo
import app.selects.mobile.gallery.FolderInfo
import app.selects.mobile.gallery.GalleryDates
import app.selects.mobile.cull.Covers
import app.selects.mobile.cull.FaceSig
import app.selects.mobile.cull.PhotoSignals
import app.selects.mobile.cull.Pile
import app.selects.mobile.cull.Stack
import app.selects.mobile.cull.Strictness
import app.selects.mobile.cull.TripMoment
import app.selects.mobile.cull.Verdict
import app.selects.mobile.cleanup.CleanupGroup
import app.selects.mobile.cleanup.ClearedItem
import app.selects.mobile.cleanup.Saved
import app.selects.mobile.trips.SmartGroup
import app.selects.mobile.trips.TripGlance
import app.selects.mobile.video.Replacements
import app.selects.mobile.video.Video
import app.selects.mobile.AppSettings
import app.selects.mobile.HomeTown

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

/** A face that is probably [card]: the owner says whether it is. */
data class IsThisPerson(val face: app.selects.mobile.faces.Face, val photo: Photo, val card: PersonCard)

/** What the owner can say about it: by face, and person. */
class IsThisAnswers(
    val yes: (Long, Long) -> Unit,
    val no: (Long, Long) -> Unit,
    /** Not asked about again. */
    val skip: (Long) -> Unit,
    /** Takes the last answer back. */
    val undo: () -> Unit,
)

/** A face seen once or twice that matched nobody well enough: [likely] are people it resembles, most alike first. */
data class StrayCard(val card: PersonCard, val photos: List<Photo>, val likely: List<Pair<Long, Float>>)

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
)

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
    /** Well seen people without a name, in the most photos first. */
    val guesses: List<IsThisPerson>? = null,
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

/** A photo's readings from whichever trip has it. */
fun Map<String, TripCull>.signalsOf(id: Long): PhotoSignals? = values.firstNotNullOfOrNull { it.signals[id] }

/** The picking settings a sort reads: how strict, motion blur kept, the owner's eyes first. */
internal class SortSettings(val strictness: Strictness, val blur: Boolean, val eyes: Boolean) {
    /** Changes whenever one of them does. */
    val key: Int
        get() = (strictness.ordinal * 2 + (if (blur) 1 else 0)) * 2 + (if (eyes) 1 else 0)

    companion object {
        fun read(context: android.content.Context) =
            SortSettings(
                runCatching { Strictness.valueOf(AppSettings.strictness(context)) }.getOrDefault(Strictness.BALANCED),
                AppSettings.keepMotionBlur(context),
                AppSettings.myEyesFirst(context),
            )
    }
}

/** Face boxes as the sort reads them; [meId] marks the owner's. */
internal fun faceSigs(boxes: List<app.selects.mobile.faces.FaceBox>, meId: Long?): List<FaceSig> =
    boxes.map { b -> FaceSig(b.personId, b.personId != null && b.personId == meId, b.x, b.y, b.w, b.h, b.eyesClosed, b.px) }
