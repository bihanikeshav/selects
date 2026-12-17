package app.selects.mobile.cull

import app.selects.mobile.util.dot
import app.selects.mobile.util.distanceKm
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt
import app.selects.mobile.db.Photo
import app.selects.mobile.look.Look
import app.selects.mobile.look.LookNotes
import app.selects.mobile.cleanup.Cleanup

/** One face as culling sees it (from the face pipeline). Box x, y, w, h normalised 0..1, x/y top-left. */
data class FaceSig(
    val personId: Long?,
    val isMe: Boolean,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    /** Probability both eyes are closed; null when it cannot be judged. */
    val eyesClosed: Float?,
    /** Longer side in pixels of the 1024 px preview. */
    val px: Int,
)

/**
 * Optional per-photo signals from on-device models. Every field may be missing: culling works on
 * the heuristic fields of [Photo] alone and gets sharper as these arrive.
 *
 * [quality] TOPIQ technical quality, 0..1. [aesthetic] TOPIQ aesthetic, about 1..10 (ranked within
 * the trip, never used as an absolute). [embedding] L2-normalised SigLIP vector, so cosine is the
 * dot product. [faces] faces found, [hasMe] whether the owner is one of them, [eyesClosed] faces
 * with closed eyes (the owner included), [myEyesClosed] the owner's eyes, [subjectSharp] the main
 * subject is sharp even if the frame as a whole is not (panning, motion blur). [people] person ids
 * of the clustered faces (null: faces not analysed yet); [faceList] every face (null: not analysed).
 */
data class PhotoSignals(
    val quality: Float? = null,
    val aesthetic: Float? = null,
    val embedding: FloatArray? = null,
    val faces: Int? = null,
    val hasMe: Boolean? = null,
    val eyesClosed: Int? = null,
    val myEyesClosed: Boolean? = null,
    val subjectSharp: Boolean? = null,
    /** SigLIP content tags, 0..1: people, selfie, group, landscape, city, food, document, screen... */
    val tags: Map<String, Float> = emptyMap(),
    /** Consumer aesthetics and composition (AesHead on the SigLIP embedding), in z-units. */
    val aes: Float? = null,
    val comp: Float? = null,
    /** Light and composition from [app.selects.mobile.ml.Taste]: compared within a trip only. */
    val taste: Float? = null,
    val people: List<Long>? = null,
    val faceList: List<FaceSig>? = null,
    /** Focus, shake and exposure as measured; null until then. */
    val look: Look? = null,
) {
    fun has(tag: String): Boolean = (tags[tag] ?: 0f) >= 0.5f

    /** Paper, receipts, tickets, screens: kept, but never a trip's best or part of its story. */
    val notATripPhoto: Boolean
        get() = Roles.utility(this) >= Roles.UTILITY_GATE

    override fun equals(other: Any?): Boolean =
        other is PhotoSignals &&
            quality == other.quality &&
            aesthetic == other.aesthetic &&
            (embedding?.contentEquals(other.embedding) ?: (other.embedding == null)) &&
            faces == other.faces &&
            hasMe == other.hasMe &&
            eyesClosed == other.eyesClosed &&
            myEyesClosed == other.myEyesClosed &&
            subjectSharp == other.subjectSharp &&
            tags == other.tags && aes == other.aes && comp == other.comp && taste == other.taste &&
            people == other.people &&
            faceList == other.faceList &&
            look == other.look

    override fun hashCode(): Int =
        listOf(quality, aesthetic, faces, hasMe, eyesClosed, myEyesClosed, subjectSharp, tags, aes, comp, taste, people, faceList, look).hashCode() *
            31 + (embedding?.contentHashCode() ?: 0)
}

/** What a photo shows, for Best, stories and the UI. Without faces only the tag roles are used. */
enum class PhotoRole {
    /** The owner, alone. */
    OWNER,
    /** The owner with others. */
    OWNER_GROUP,
    /** Two or more people without the owner (or the owner is unknown). */
    GROUP,
    /** One known person who is not the owner. */
    FRIEND,
    /** Landscape, city, night, animals. */
    SCENE,
    FOOD,
    /** Close-ups and objects. */
    DETAIL,
    /** Documents, screens: information, not a memory. */
    UTILITY,
    UNKNOWN,
}

enum class Pile {
    /** The trip's standouts. */
    BEST,
    /** Could go either way: the person decides, one at a time. */
    REVIEW,
    /** Technical failures and redundant near-duplicates, trashed in bulk (recoverable). */
    REJECTED,
    /** Quietly kept, shown in no pile. */
    KEPT,
}

/**
 * [betterTake] is the id of a better near-duplicate the person can compare against. [stack] is the
 * index into [Culling.stacks] when the photo is one of a burst of 2+.
 */
data class Verdict(
    val photo: Photo,
    val pile: Pile,
    val reason: String,
    val betterTake: Long? = null,
    val stack: Int? = null,
    val role: PhotoRole = PhotoRole.UNKNOWN,
    /** Why a candidate is not in Best, one line ("A sharper take of this exists"); null for Best. */
    val missed: String? = null,
    /** A runner-up that just missed Best at a place that has picks: shown under Close calls. */
    val closeCall: Boolean = false,
    /** For Best: what stood out ("best light of the day", "best of 4 takes"). */
    val highlight: String? = null,
    /** In Best because of the owner: added by hand, or the take they chose in a burst. */
    val yours: Boolean = false,
)

/**
 * A burst: the same shot attempted several times, ranked best first. [pick] is the frame that
 * represents the burst (the owner's choice when [chosenByYou], else the suggestion);
 * [suggested] is the frame the ranking suggests; [why] holds short badges per photo id
 * ("Eyes open", "Sharpest", "Best light").
 */
data class Stack(
    val photos: List<Photo>,
    val pick: Photo,
    val why: Map<Long, List<String>>,
    val suggested: Photo = pick,
    val chosenByYou: Boolean = false,
)

/** The owner's own Best edits, kept apart from keep/reject (which Clean up also reads). */
data class BestMarks(val added: Set<Long> = emptySet(), val removed: Set<Long> = emptySet())

/**
 * One day at one place, for the trip's coverage strip. [best] its picks; [candidates] its strongest
 * other photos, best first (what to look at when the moment has no pick).
 */
data class TripMoment(val day: Long, val place: String, val photos: List<Long>, val best: List<Long>, val candidates: List<Long>)

/** Everything culling found for one trip. Stacks are indexed by [Verdict.stack]. */
class TripResult(val verdicts: List<Verdict>, val stacks: List<Stack>, val moments: List<TripMoment>)

enum class Strictness(val bestOneIn: Int) {
    GENTLE(8),
    BALANCED(12),
    RUTHLESS(20);

    /** Laplacian variance below this is blurry. BALANCED matches Cleanup's "Very low detail". */
    internal val blurDetail: Double
        get() = when (this) { GENTLE -> 0.00008; BALANCED -> 0.00015; RUTHLESS -> 0.0003 }

    /** TOPIQ technical quality below this is blurry or broken. */
    internal val blurQuality: Double
        get() = when (this) { GENTLE -> 0.15; BALANCED -> 0.22; RUTHLESS -> 0.30 }

    /** Share of near-black or near-white pixels. RUTHLESS matches Cleanup's exposure group. */
    internal val clippedLimit: Double
        get() = when (this) { GENTLE -> 0.85; BALANCED -> 0.75; RUTHLESS -> 0.60 }

    /** Composite-score gap under which two takes are a close call for the person. */
    internal val margin: Double
        get() = when (this) { GENTLE -> 0.05; BALANCED -> 0.03; RUTHLESS -> 0.015 }
}

/**
 * Culls one trip like a photographer: bursts are stacked behind their best frame, technical
 * failures go, a few standouts are picked across the whole trip (selection v2: goodness ranked
 * within the trip, then a constrained submodular pick), and only genuinely uncertain photos are
 * left for the person. Everything works without ML signals; see [PhotoSignals].
 *
 * Cost is near-linear in the trip: stacks and similarity only look at neighbours in time.
 */
object Culling {
    /** A moment: photos within half an hour and a kilometre of each other. */
    private const val MOMENT_MS = 30 * 60_000L
    private const val MOMENT_KM = 1.0
    private const val MOMENT_SCAN = 300
    /** Cosine of SigLIP embeddings above which two photos are the same shot (Cleanup-style test). */
    internal const val SAME_SHOT_COSINE = 0.95


    private class Analysis(val sorted: List<Photo>, val model: Selection.Model, val stacks: List<Stack>)

    private fun analyse(photos: List<Photo>, signals: Map<Long, PhotoSignals>, taste: TasteBlend? = null): Analysis {
        val sorted = photos.distinctBy { it.id }.sortedWith(Photo.BY_TIME)
        val model = Selection.model(sorted, signals, taste)
        val stacks =
            Selection.groups(sorted, signals).filter { it.size >= 2 }.map { g ->
                val ranked = Selection.rank(g, model)
                Stack(ranked.photos, ranked.photos.first(), ranked.why)
            }
        return Analysis(sorted, model, stacks)
    }

    /**
     * Bursts of 2+ frames, in trip order (by first frame); indices match [Verdict.stack]. The pick
     * does not depend on the culling settings, so this agrees with [cull] for any strictness.
     */
    fun stacks(
        photos: List<Photo>,
        signals: Map<Long, PhotoSignals>,
    ): List<Stack> = if (photos.isEmpty()) emptyList() else analyse(photos, signals).stacks

    fun cull(
        photos: List<Photo>,
        signals: Map<Long, PhotoSignals> = emptyMap(),
        strictness: Strictness = Strictness.BALANCED,
        keepMotionBlur: Boolean = true,
        myEyesFirst: Boolean = true,
        zone: ZoneId = ZoneId.systemDefault(),
        marks: BestMarks = BestMarks(),
    ): List<Verdict> = trip(photos, signals, strictness, keepMotionBlur, myEyesFirst, zone, marks).verdicts

    /**
     * Culls one trip. The owner's decisions feed in, they are not patched on afterwards: a
     * rejected photo is out and the next candidate takes its place; a kept photo skips every
     * gate and floor; a photo added to Best ([BestMarks.added]) is in Best, one taken out
     * ([BestMarks.removed]) is not; the take the owner chose in a burst stands for the burst and
     * inherits its place in Best. [taste] blends the owner's learned
     * preference into keepability (see [Selection.model]); null or weight 0 changes nothing.
     */
    fun trip(
        photos: List<Photo>,
        signals: Map<Long, PhotoSignals> = emptyMap(),
        strictness: Strictness = Strictness.BALANCED,
        keepMotionBlur: Boolean = true,
        myEyesFirst: Boolean = true,
        zone: ZoneId = ZoneId.systemDefault(),
        marks: BestMarks = BestMarks(),
        taste: TasteBlend? = null,
    ): TripResult {
        val unique = photos.distinctBy { it.id }
        if (unique.isEmpty()) return TripResult(emptyList(), emptyList(), emptyList())
        val analysis = analyse(unique, signals, taste)
        val sorted = analysis.sorted
        val model = analysis.model
        val hasAesthetic = sorted.any { signals[it.id]?.let { s -> s.taste != null || s.aesthetic != null } == true }

        val rejected = unique.filter { it.decision == "reject" }.mapTo(HashSet()) { it.id }
        val kept = unique.filter { it.decision == "keep" }.mapTo(HashSet()) { it.id }
        val added = marks.added.filterTo(HashSet()) { it !in rejected && it in model.index }
        val removed = marks.removed.filterTo(HashSet()) { it !in added }
        val owned = kept + added

        val failures = HashMap<Long, Failure>()
        for (p in sorted) if (p.id !in owned) failure(p, signals[p.id], strictness, keepMotionBlur)?.let { failures[p.id] = it }
        val trip = TripContext(sorted, model, signals, strictness, zone, added, kept, failures, HashMap(sorted.size * 2))
        val verdicts = trip.verdicts

        val resolved = resolveStacks(trip, analysis.stacks, rejected)
        val stacks = resolved.stacks
        resolveFailures(sorted, failures, scores(sorted, signals, myEyesFirst, eyes = false), resolved.siblings, verdicts, signals)

        val byId = unique.associateBy { it.id }
        rejected.forEach { id -> verdicts[id] = Verdict(byId.getValue(id), Pile.REJECTED, "You rejected this", missed = "You rejected this") }
        removed.forEach { id ->
            val p = byId[id] ?: return@forEach
            if (id !in rejected) verdicts[id] = Verdict(p, Pile.KEPT, TOOK_OUT, missed = TOOK_OUT)
        }

        // Closed eyes alone never demote a photo: it can be the shot. They only rank takes in a stack.
        // Technical failures stay candidates (ranked lower); only unusable frames are left out.
        fun unusable(id: Long) = failures[id]?.kind.let { it == FailureKind.GRAPHIC || it == FailureKind.POCKET }
        val candidates = sorted.filter { it.id !in resolved.siblings && it.id !in rejected && it.id !in removed && !unusable(it.id) }
        val utility = candidates.filter { it.id !in owned && signals[it.id]?.notATripPhoto == true }.mapTo(HashSet()) { it.id }
        candidates.filter { it.id in utility }.forEach { verdicts[it.id] = Verdict(it, Pile.KEPT, "Document or screen", missed = DOCUMENT) }
        val pool = candidates.filter { it.id !in utility }
        val technical = failures.keys.filterTo(HashSet()) { !unusable(it) }
        val tripSize = unique.size

        val picked = chooseBest(trip, pool, resolved, hasAesthetic, tripSize, technical)
        val best = picked?.ids.orEmpty()

        // Burst siblings say why the other take won.
        stacks.forEach { st ->
            val badges = st.why[st.pick.id].orEmpty()
            val line =
                when {
                    st.chosenByYou -> "You picked another take"
                    "Eyes open" in badges -> "Eyes are open in another take"
                    "Sharpest" in badges -> "A sharper take of this exists"
                    "Best light" in badges -> "Better light in another take"
                    else -> "Another take of this was picked"
                }
            st.photos.forEach { p -> if (p.id != st.pick.id && p.id !in rejected) verdicts[p.id]?.let { verdicts[p.id] = it.copy(missed = line) } }
        }

        val closeCalls = closeCalls(sorted, model, picked, stacks, best, verdicts, rejected)
        val out =
            unique.map { p ->
                (verdicts[p.id] ?: Verdict(p, Pile.KEPT, "Kept")).copy(
                    stack = resolved.stackOf[p.id],
                    role = model.role[model.index.getValue(p.id)],
                    closeCall = p.id in closeCalls,
                )
            }
        val moments = moments(sorted, model, zone, best, out.associateBy { it.photo.id }, picked)
        return TripResult(out, stacks, moments)
    }

    /**
     * Runners-up at each place with picks: the strongest one or two photos there that did not
     * make Best (burst siblings of a pick included), so the owner sees what nearly made it.
     */
    private fun closeCalls(
        sorted: List<Photo>,
        model: Selection.Model,
        picked: Selection.Picked?,
        stacks: List<Stack>,
        best: Set<Long>,
        verdicts: Map<Long, Verdict>,
        rejected: Set<Long>,
    ): Set<Long> {
        if (picked == null || best.isEmpty()) return emptySet()
        fun g(id: Long) = picked.g[id] ?: model.g[model.index.getValue(id)]
        val place = HashMap(picked.place)
        stacks.forEach { st -> picked.place[st.pick.id]?.let { l -> st.photos.forEach { place.putIfAbsent(it.id, l) } } }
        val bestPerPlace = best.mapNotNull { place[it] }.groupingBy { it }.eachCount()
        val sib = stacks.filter { it.pick.id in best }.flatMap { st -> st.photos.filter { it.id != st.pick.id } }.mapTo(HashSet()) { it.id }
        val out = HashSet<Long>()
        sorted
            .filter { p ->
                p.id !in best && p.id !in rejected && place[p.id] != null &&
                    (p.id in picked.missed || p.id in sib) &&
                    verdicts[p.id]?.pile != Pile.REJECTED && verdicts[p.id]?.missed != TOOK_OUT
            }
            .groupBy { place.getValue(it.id) }
            .forEach { (l, list) ->
                val n = bestPerPlace[l] ?: return@forEach
                // A place that hit its cap left good photos out for variety: show a few more.
                val shown = if (l in picked.full) 3 else if (n >= 3) 2 else 1
                list.sortedWith(compareByDescending<Photo> { g(it.id) }.thenBy { it.id }).take(shown).forEach { out += it.id }
            }
        return out
    }

    /** Day x place stretches of the trip, in time order, with their picks and strongest other photos. */
    private fun moments(
        sorted: List<Photo>,
        model: Selection.Model,
        zone: ZoneId,
        best: Set<Long>,
        verdicts: Map<Long, Verdict>,
        picked: Selection.Picked?,
    ): List<TripMoment> {
        val loc = Selection.locations(model.sorted, zone)
        val groups = LinkedHashMap<Pair<Long, String>, MutableList<Photo>>()
        model.sorted.forEachIndexed { i, p ->
            val v = verdicts[p.id] ?: return@forEachIndexed
            if (v.pile == Pile.REJECTED && p.id !in best) return@forEachIndexed
            groups.getOrPut(Selection.day(p, zone) to loc[i]) { mutableListOf() } += p
        }
        fun g(id: Long) = picked?.g?.get(id) ?: model.g[model.index.getValue(id)]
        return groups.entries
            .filter { (_, list) -> list.size >= 4 || list.any { it.id in best } }
            .map { (key, list) ->
                val others = list.filter { it.id !in best && verdicts[it.id]?.missed != DOCUMENT && verdicts[it.id]?.pile != Pile.REJECTED }
                TripMoment(
                    key.first,
                    key.second,
                    list.map { it.id },
                    list.filter { it.id in best }.map { it.id },
                    others.sortedWith(compareByDescending<Photo> { g(it.id) }.thenBy { it.id }).take(4).map { it.id },
                )
            }
            .let { list -> val at = sorted.associate { it.id to it.taken }; list.sortedBy { m -> m.photos.minOf { at[it] ?: 0L } } }
    }

    // ---- Scores -------------------------------------------------------------------------------

    /** 0..1 technical quality: TOPIQ when present, else the analyzer's sharpness and exposure. */
    internal fun technical(p: Photo, s: PhotoSignals?): Double {
        s?.quality?.toDouble()?.takeIf { it.isFinite() }?.let { return it.coerceIn(0.0, 1.0) }
        p.detail?.takeIf { it.isFinite() }?.let { d ->
            val sharp = (ln(1 + d.coerceAtLeast(0.0) * 1000) / ln(101.0)).coerceIn(0.0, 1.0)
            return 0.7 * sharp + 0.3 * (1 - (p.clipped ?: 0.0).coerceIn(0.0, 1.0))
        }
        return p.score?.let { it / 100.0 } ?: 0.5
    }

    /** Faces with closed eyes other than the owner's. */
    internal fun othersClosed(s: PhotoSignals?): Int? {
        val closed = s?.eyesClosed ?: return null
        return (closed - if (s.myEyesClosed == true) 1 else 0).coerceAtLeast(0)
    }

    /**
     * Composite 0..~1 ranking score. Aesthetic is ranked within the trip (TOPIQ aesthetic clusters
     * near 5, so its absolute value says little). Closed eyes cost more when they are the owner's.
     */
    internal fun scores(
        photos: List<Photo>,
        signals: Map<Long, PhotoSignals>,
        myEyesFirst: Boolean = true,
        eyes: Boolean = true,
    ): Map<Long, Double> {
        val rank = aestheticRanks(photos, signals)
        val result = HashMap<Long, Double>(photos.size * 2)
        for (p in photos) {
            val s = signals[p.id]
            val tech = technical(p, s)
            var value = rank[p.id]?.let { 0.55 * it + 0.45 * tech } ?: tech
            if (eyes) {
                if (s?.myEyesClosed == true) value -= if (myEyesFirst) 0.30 else 0.10
                othersClosed(s)?.let { value -= 0.05 * minOf(it, 2) }
            }
            if (s?.hasMe == true && s.myEyesClosed != true) value += 0.03
            result[p.id] = value
        }
        return result
    }

    /**
     * How good each photo looks, as a percentile within the trip, 0..1, ties sharing their average
     * rank. Light and composition ([PhotoSignals.taste], with a little of the head's composition)
     * when the photos have embeddings; TOPIQ aesthetics only as a fallback, since it rewards fog
     * and insect macros and marks down people against a sunset.
     */
    internal fun aestheticRanks(photos: List<Photo>, signals: Map<Long, PhotoSignals>): Map<Long, Double> {
        val tasted = photos.count { signals[it.id]?.taste != null }
        val rated =
            if (tasted * 2 >= photos.size && tasted > 0) {
                val comps = photos.mapNotNull { signals[it.id]?.comp }
                val tastes = photos.mapNotNull { signals[it.id]?.taste }
                fun z(v: Float, all: List<Float>): Float {
                    val mean = all.average()
                    val sd = kotlin.math.sqrt(all.sumOf { (it - mean) * (it - mean) } / all.size).coerceAtLeast(1e-6)
                    return ((v - mean) / sd).toFloat()
                }
                photos.mapNotNull { p ->
                    val s = signals[p.id] ?: return@mapNotNull null
                    val t = s.taste ?: return@mapNotNull null
                    p.id to (z(t, tastes) + if (s.comp != null && comps.isNotEmpty()) 0.3f * z(s.comp, comps) else 0f)
                }.sortedBy { it.second }
            } else photos.mapNotNull { p -> signals[p.id]?.aesthetic?.let { p.id to it } }.sortedBy { it.second }
        if (rated.isEmpty()) return emptyMap()
        if (rated.size == 1) return mapOf(rated[0].first to 0.5)
        val result = HashMap<Long, Double>(rated.size * 2)
        var i = 0
        while (i < rated.size) {
            var j = i
            while (j + 1 < rated.size && rated[j + 1].second == rated[i].second) j++
            val value = (i + j) / 2.0 / (rated.size - 1)
            for (k in i..j) result[rated[k].first] = value
            i = j + 1
        }
        return result
    }

    private fun byScore(score: Map<Long, Double>): Comparator<Photo> =
        compareByDescending<Photo> { score[it.id] ?: 0.0 }.thenBy { it.id }

    // ---- Similarity ---------------------------------------------------------------------------

    /**
     * The same shot taken twice: SigLIP cosine when both have embeddings, else the fingerprint
     * test Cleanup uses for similar photos (aspect within 3%, colour grid error under 0.009),
     * with the dHash distance as a fast pre-filter.
     */
    internal fun sameShot(a: Photo, b: Photo, sa: PhotoSignals?, sb: PhotoSignals?): Boolean {
        val ea = sa?.embedding
        val eb = sb?.embedding
        if (ea != null && eb != null && ea.size == eb.size) return dot(ea, eb) >= SAME_SHOT_COSINE
        if (a.aspect > 0 && b.aspect > 0 && abs(a.aspect - b.aspect) / a.aspect > 0.03) return false
        val hash = Cleanup.hashDistance(a, b)
        if (hash != null && hash > 16) return false
        val color = Cleanup.colorError(a, b)
        return when {
            color != null -> color < 0.009
            hash != null -> hash <= 6
            else -> false
        }
    }

    /** How alike two photos look, 0 (unrelated) to 1 (same). 0 when nothing can be compared. */
    internal fun likeness(a: Photo, b: Photo, sa: PhotoSignals?, sb: PhotoSignals?): Double {
        val ea = sa?.embedding
        val eb = sb?.embedding
        // Unrelated SigLIP photos still score ~0.3-0.5, so only the upper half means "alike".
        if (ea != null && eb != null && ea.size == eb.size)
            return ((dot(ea, eb) - 0.5) / 0.5).coerceIn(0.0, 1.0)
        val parts = mutableListOf<Double>()
        Cleanup.hashDistance(a, b)?.let { parts += (1 - it / 32.0).coerceIn(0.0, 1.0) }
        Cleanup.colorError(a, b)?.let { parts += (1 - it / 0.05).coerceIn(0.0, 1.0) }
        return if (parts.isEmpty()) 0.0 else parts.average()
    }

    /** Stacks (and singletons) in trip order: see [Selection.groups]. */
    internal fun bursts(sorted: List<Photo>, signals: Map<Long, PhotoSignals>): List<List<Photo>> =
        Selection.groups(sorted.sortedWith(Photo.BY_TIME), signals)

    // ---- Technical failures -------------------------------------------------------------------

    internal enum class FailureKind { GRAPHIC, POCKET, BLUR, EXPOSURE }

    internal class Failure(val kind: FailureKind, val severe: Boolean, val reason: String, val lone: String?)

    /** Why this photo fails technically, or null. [Failure.lone] is the reason used when it is
     * the only photo of its moment (and so goes to REVIEW instead). */
    internal fun failure(p: Photo, s: PhotoSignals?, strictness: Strictness, keepMotionBlur: Boolean): Failure? {
        if (Cleanup.graphic(p))
            return Failure(FailureKind.GRAPHIC, true, "Screenshot or graphic, not a trip photo", null)
        val detail = p.detail
        val clipped = p.clipped ?: 0.0
        val quality = s?.quality?.toDouble()
        val dark = clipped > strictness.clippedLimit
        // Nearly all black or white and no detail: a pocket, lens cap or floor.
        if (clipped >= 0.9 && (detail ?: 0.0) < strictness.blurDetail * 3)
            return Failure(FailureKind.POCKET, true, "Taken by accident", null)
        s?.look?.let { return measured(it, s, quality, strictness, keepMotionBlur) }
        val blurry =
            when {
                quality != null -> quality < strictness.blurQuality
                detail != null -> detail < strictness.blurDetail
                else -> false
            }
        // Panning, long exposures, silhouettes, bokeh: soft on purpose. The setting decides.
        val forgiven = keepMotionBlur && (s?.subjectSharp == true || Roles.art(s) >= 0.5)
        if (blurry && !forgiven) {
            val severe =
                if (quality != null) quality < strictness.blurQuality * 0.6
                else detail != null && detail < strictness.blurDetail * 0.4
            val faces = (s?.faces ?: 0) > 0
            return Failure(
                FailureKind.BLUR,
                severe,
                if (severe) "Very blurry" else if (faces) "Faces are blurred" else "Blurry",
                if (faces) "Faces are blurred. Only photo of this moment."
                else "Blurred. Only photo of this moment.",
            )
        }
        if (dark)
            return Failure(
                FailureKind.EXPOSURE,
                false,
                "Mostly too dark or too bright",
                "Too dark or bright. Only photo of this moment.",
            )
        return null
    }

    /**
     * The same, from what was measured. The quality model has a say where the measurements see no
     * fault: it knows a smear with one hard edge in it, and a sky that has nothing to be sharp.
     */
    private fun measured(look: Look, s: PhotoSignals, quality: Double?, strictness: Strictness, keepMotionBlur: Boolean): Failure? {
        val type = LookNotes.type(s)
        val limit = strictness.blurQuality
        // 1 at the usual setting; above 1 is stricter.
        val strict = (limit / Strictness.BALANCED.blurQuality).toFloat()
        val poor = quality != null && quality < limit * 0.8
        fun blur(reason: String, severe: Boolean) = Failure(FailureKind.BLUR, severe, reason, "$reason. Only photo of this moment.")
        if (LookNotes.faceBlurred(look.copy(face = look.face?.div(strict)))) return blur("Face is blurred", look.face!! < 0.12f * strict && (quality == null || quality < 0.5))
        if (look.motion * strict >= Look.SHAKEN && !look.subjectSharp && !(keepMotionBlur && Roles.art(s) >= 0.5)) return blur("Motion blur", poor)
        if (look.mainFace == null && look.focus < LookNotes.BLURRED * strict && (quality == null || quality < 0.5)) return blur(if (poor || look.focus < 0.1f) "Very blurry" else "Blurry", poor || (quality == null && look.focus < 0.1f))
        if (poor && !(look.mainFace != null && look.subjectSharp)) return blur(if (quality!! < limit * 0.6) "Very blurry" else "Blurry", quality < limit * 0.6)
        // A photo can be dark or bright on purpose: the owner decides.
        // Without tags a night photo cannot be told from a dark one.
        if (s.tags.isNotEmpty() || look.over > look.under) LookNotes.light(look, type, LookNotes.OFF / strict.coerceAtMost(1.3f))?.let { return Failure(FailureKind.EXPOSURE, false, it, "$it. Only photo of this moment.") }
        return null
    }

    /**
     * Failures are rejected, except a softer failure that is the only record of its moment (no
     * usable photo within half an hour and a kilometre): the best of those goes to REVIEW. Burst
     * siblings stay in their stack.
     */
    private fun resolveFailures(
        sorted: List<Photo>,
        failures: Map<Long, Failure>,
        score: Map<Long, Double>,
        siblings: Set<Long>,
        verdicts: MutableMap<Long, Verdict>,
        signals: Map<Long, PhotoSignals> = emptyMap(),
    ) {
        if (failures.isEmpty()) return
        fun sameMoment(a: Photo, b: Photo): Boolean {
            if (abs(a.taken - b.taken) > MOMENT_MS) return false
            val km = distanceKm(a, b) ?: return true
            return km <= MOMENT_KM
        }
        fun hasUsableNeighbour(i: Int): Boolean {
            val p = sorted[i]
            if (p.taken <= 0) return true // No time: no moment to protect.
            for (step in listOf(-1, 1)) {
                var j = i + step
                var looked = 0
                while (j in sorted.indices && looked < MOMENT_SCAN && abs(sorted[j].taken - p.taken) <= MOMENT_MS) {
                    val q = sorted[j]
                    if (q.id !in failures && q.taken > 0 && sameMoment(p, q)) return true
                    j += step
                    looked++
                }
            }
            return false
        }
        val lone = mutableListOf<Photo>()
        val aesthetic = aestheticRanks(sorted, signals)
        sorted.forEachIndexed { i, p ->
            val f = failures[p.id] ?: return@forEachIndexed
            // A burst sibling stays in its stack, kept, whatever its faults.
            if (p.id in siblings) return@forEachIndexed
            // Soft and dark shots can be the point (motion, night). Only clear failures and
            // blurrier copies of a sharper shot are rejected; the rest go to the owner.
            val promising = (aesthetic[p.id] ?: 0.0) >= 0.7
            verdicts[p.id] =
                when {
                    f.kind == FailureKind.GRAPHIC || f.kind == FailureKind.POCKET -> Verdict(p, Pile.REJECTED, f.reason)
                    f.severe && !promising -> Verdict(p, Pile.REJECTED, f.reason)
                    f.kind == FailureKind.BLUR ->
                        Verdict(p, Pile.REVIEW, if (signals[p.id]?.look != null || f.reason == "Faces are blurred") f.reason else "Blurred. May be motion blur.")
                    else -> Verdict(p, Pile.REVIEW, if (signals[p.id]?.look != null) f.reason else "Very dark or bright")
                }
            if (!f.severe && f.lone != null && !hasUsableNeighbour(i)) lone += p
        }
        val reviewed = mutableListOf<Photo>()
        for (p in lone.sortedWith(byScore(score))) {
            if (reviewed.any { sameMoment(it, p) }) continue
            reviewed += p
            verdicts[p.id] = Verdict(p, Pile.REVIEW, failures.getValue(p.id).lone!!)
        }
    }

    // ---- BEST and borderline ------------------------------------------------------------------

    /** Shown, and also read back: close calls and moments leave these photos out. */
    private const val TOOK_OUT = "You took this out of Best"
    private const val DOCUMENT = "Looks like a document or sign"

    /** What [trip] knows about one trip while it decides, shared by its steps. [verdicts] fill in as it goes. */
    private class TripContext(
        val sorted: List<Photo>,
        val model: Selection.Model,
        val signals: Map<Long, PhotoSignals>,
        val strictness: Strictness,
        val zone: ZoneId,
        val added: Set<Long>,
        val kept: Set<Long>,
        val failures: Map<Long, Failure>,
        val verdicts: HashMap<Long, Verdict>,
    ) {
        fun g(id: Long) = model.g[model.index.getValue(id)]
    }

    /** Stacks with the take that stands for each, and what that means for the rest of the trip. */
    private class ResolvedStacks(
        val stacks: List<Stack>,
        val stackOf: Map<Long, Int>,
        val stackSize: Map<Long, Int>,
        val siblings: Set<Long>,
        val lift: Map<Long, Double>,
        val chosenTakes: Set<Long>,
    )

    /**
     * Stacks: siblings are kept behind the frame that stands for the burst, never rejected.
     * The owner's choice stands for it and inherits the suggestion's score; a rejected
     * suggestion hands over to the next take.
     */
    private fun resolveStacks(trip: TripContext, found: List<Stack>, rejected: Set<Long>): ResolvedStacks {
        val verdicts = trip.verdicts
        val stackOf = HashMap<Long, Int>()
        val stackSize = HashMap<Long, Int>()
        val siblings = HashSet<Long>()
        val lift = HashMap<Long, Double>()
        val chosenTakes = HashSet<Long>()
        val stacks =
            found.mapIndexed { i, st ->
                st.photos.forEach { stackOf[it.id] = i }
                val keptHere = st.photos.filter { it.id in trip.kept && it.id !in rejected }
                val choice = st.photos.firstOrNull { it.id in trip.added } ?: keptHere.singleOrNull()
                val rep = choice ?: st.photos.firstOrNull { it.id !in rejected }
                if (rep != null) {
                    stackSize[rep.id] = st.photos.size
                    if (rep.id != st.pick.id) lift[rep.id] = trip.g(st.pick.id)
                    if (choice != null) chosenTakes += rep.id
                    st.photos.filter { it.id != rep.id }.forEach { p ->
                        siblings += p.id
                        if (p.id !in rejected) verdicts[p.id] = Verdict(p, Pile.KEPT, "In a burst", rep.id)
                    }
                } else st.photos.forEach { siblings += it.id }
                if (rep == null || rep.id == st.pick.id && choice == null) st
                else st.copy(pick = rep, suggested = st.pick, chosenByYou = choice != null)
            }
        return ResolvedStacks(stacks, stackOf, stackSize, siblings, lift, chosenTakes)
    }

    private fun chooseBest(
        trip: TripContext,
        pool: List<Photo>,
        resolved: ResolvedStacks,
        hasAesthetic: Boolean,
        tripSize: Int,
        technical: Set<Long>,
    ): Selection.Picked? {
        if (pool.isEmpty()) return null
        val sorted = trip.sorted
        val model = trip.model
        val strictness = trip.strictness
        val zone = trip.zone
        val verdicts = trip.verdicts
        val signals = trip.signals
        val added = trip.added
        val kept = trip.kept
        val failures = trip.failures
        val stackSize = resolved.stackSize
        val chosenTakes = resolved.chosenTakes
        val picked = Selection.best(pool, model, tripSize, strictness, zone, added, kept, resolved.lift, technical)
        val best = picked.ids
        fun g(p: Photo) = picked.g[p.id] ?: model.g[model.index.getValue(p.id)]
        val ranked = pool.sortedWith(compareByDescending<Photo> { g(it) }.thenBy { it.taken }.thenBy { it.id })
        val cutoff = ranked.filter { it.id in best && it.id !in added }.minOfOrNull { g(it) } ?: Double.MAX_VALUE
        val aesthetic = if (hasAesthetic) aestheticRanks(sorted, signals) else emptyMap()
        val number = sorted.filter { it.id in best }.withIndex().associate { (i, p) -> p.id to i + 1 }
        val byId = sorted.associateBy { it.id }
        val highlight = highlights(pool, model, picked, stackSize, chosenTakes, added, signals, zone)
        var borderline = max(1, ceil(best.size / 3.0).toInt())
        for (p in ranked) {
            if (p.id in best) {
                val n = stackSize[p.id] ?: 1
                val reason =
                    when {
                        p.id in added -> "You added this"
                        p.id in chosenTakes -> "Your pick of $n takes"
                        n > 1 -> "Best of $n similar shots"
                        else -> "One of the best of this trip"
                    }
                verdicts[p.id] = Verdict(p, Pile.BEST, reason, highlight = highlight[p.id], yours = p.id in added || p.id in chosenTakes)
                continue
            }
            val miss = picked.missed[p.id]?.let { missText(it, p, signals, failures, number, byId) }
            if (p.id !in failures && p.id !in kept) {
                val reason =
                    when {
                        (aesthetic[p.id] ?: 0.0) >= 0.85 && technical(p, signals[p.id]) < 0.4 -> "Hard to judge"
                        borderline > 0 && g(p) >= cutoff - strictness.margin * 2 -> {
                            borderline--
                            "Nearly one of the best"
                        }
                        else -> null
                    }
                if (reason != null) verdicts[p.id] = Verdict(p, Pile.REVIEW, reason)
            }
            verdicts[p.id] = (verdicts[p.id] ?: Verdict(p, Pile.KEPT, "Kept")).copy(missed = miss)
        }
        return picked
    }

    /** One line on why [p] missed Best, in the owner's words. */
    private fun missText(
        m: Selection.Miss,
        p: Photo,
        signals: Map<Long, PhotoSignals>,
        failures: Map<Long, Failure>,
        number: Map<Long, Int>,
        byId: Map<Long, Photo>,
    ): String {
        val s = signals[p.id]
        return when (m.kind) {
            Selection.MissKind.SIMILAR -> {
                val rival = m.rival?.let(byId::get)
                if (rival != null && technical(rival, signals[rival.id]) - technical(p, s) >= 0.1) "A sharper take of this is in Best"
                else "Similar to pick #${number[m.rival] ?: "?"}"
            }
            Selection.MissKind.TECHNICAL ->
                if (s?.look != null && failures[p.id] != null) failures.getValue(p.id).reason
                else when (failures[p.id]?.kind) {
                    FailureKind.EXPOSURE -> if (s?.has("night") == true || (p.clipped ?: 0.0) >= 0.75) "Low light" else "Too dark or too bright"
                    else -> if ((s?.faces ?: 0) > 0 || Roles.hasFaces(s)) "Faces are slightly blurred" else "Soft focus"
                }
            Selection.MissKind.FLOOR ->
                when (m.cellKind) {
                    "detail" -> "Few close-ups are added to Best"
                    "food" -> "Few food photos are added to Best"
                    else -> "Scored lower than the photos in Best"
                }
            Selection.MissKind.MOMENT_CAP -> "Already ${m.count} picks from this moment"
            Selection.MissKind.CELL_CAP -> "Already ${m.count} ${kindNoun(m.cellKind)} from this spot"
            Selection.MissKind.PLACE_CAP -> "Already ${m.count} picks from this place"
            Selection.MissKind.SECONDS -> "Taken seconds from pick #${number[m.rival] ?: "?"}"
            Selection.MissKind.STOP_CAP -> "Already ${m.count} picks from this stop"
            Selection.MissKind.BUDGET -> "Just below the limit for Best"
        }
    }

    private fun kindNoun(kind: String) =
        when (kind) {
            "owner" -> "picks of you"
            "people" -> "people shots"
            "scene" -> "views"
            "animal" -> "animal shots"
            "food" -> "food shots"
            "detail" -> "close-ups"
            else -> "picks"
        }

    /**
     * What stood out about each pick, for the small reason chip: the strongest of its day (light
     * and composition when the taste model has run, else sharpness), the best of its place, the
     * best of a burst, or the owner's own doing.
     */
    private fun highlights(
        pool: List<Photo>,
        model: Selection.Model,
        picked: Selection.Picked,
        stackSize: Map<Long, Int>,
        chosenTakes: Set<Long>,
        added: Set<Long>,
        signals: Map<Long, PhotoSignals>,
        zone: ZoneId,
    ): Map<Long, String> {
        fun k(p: Photo) = model.k[model.index.getValue(p.id)]
        fun g(p: Photo) = picked.g[p.id] ?: 0.0
        val tasted = pool.any { signals[it.id]?.taste != null || signals[it.id]?.aesthetic != null }
        val topOfDay = pool.groupBy { Selection.day(it, zone) }.filterValues { it.size >= 3 }.values
            .mapNotNullTo(HashSet()) { day -> day.maxWithOrNull(compareBy<Photo> { k(it) }.thenByDescending { it.id })?.id }
        val topOfPlace = pool.groupBy { picked.place[it.id] }.filterValues { it.size >= 3 }.values
            .mapNotNullTo(HashSet()) { list -> list.maxWithOrNull(compareBy<Photo> { g(it) }.thenByDescending { it.id })?.id }
        return pool.filter { it.id in picked.ids }.associate { p ->
            val n = stackSize[p.id] ?: 1
            p.id to when {
                p.id in added -> "you added this"
                p.id in chosenTakes -> "your pick of $n takes"
                p.id in topOfDay -> if (tasted) "best light of the day" else "sharpest of the day"
                p.id in topOfPlace -> "best of this spot"
                n > 1 -> "best of $n takes"
                else -> "one of the trip's best"
            }
        }
    }

    // ---- Wording ------------------------------------------------------------------------------

    private val framePattern = Regex("^[A-Za-z]{2,5}[_-]?(\\d{3,5})\\.[A-Za-z0-9]+$")

    /** "Frame 1986" for camera-style names such as IMG_1986.JPG, else null. */
    internal fun frameName(p: Photo): String? =
        framePattern.find(p.name)?.groupValues?.get(1)?.let { "Frame $it" }

    private fun frameRef(p: Photo): String = frameName(p) ?: "a similar shot"

    private val numbers =
        listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")

    /** "Frame 1986, two seconds earlier," or "A similar shot two seconds earlier". */
    private fun betterTake(p: Photo, better: Photo): String {
        val dt = better.taken - p.taken
        val seconds = ((abs(dt) + 500) / 1000).toInt()
        val timing =
            when {
                p.taken <= 0 || better.taken <= 0 -> null
                seconds == 0 -> "at the same moment"
                else -> {
                    val count = if (seconds <= 10) numbers[seconds] else seconds.toString()
                    "$count ${if (seconds == 1) "second" else "seconds"} ${if (dt < 0) "earlier" else "later"}"
                }
            }
        val frame = frameName(better)
        return when {
            frame != null && timing != null -> "$frame, $timing,"
            frame != null -> frame
            timing != null -> "A similar shot $timing"
            else -> "A similar shot"
        }
    }

    internal fun distanceKm(a: Photo, b: Photo): Double? {
        val lat1 = a.latitude ?: return null
        val lon1 = a.longitude ?: return null
        val lat2 = b.latitude ?: return null
        val lon2 = b.longitude ?: return null
        return distanceKm(lat1, lon1, lat2, lon2)
    }
}
