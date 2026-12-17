package app.selects.mobile.cull

import app.selects.mobile.util.dot
import app.selects.mobile.util.distanceKm
import app.selects.mobile.util.epochDay
import java.time.ZoneId
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import app.selects.mobile.db.Photo
import app.selects.mobile.look.Look
import app.selects.mobile.look.LookNotes
import app.selects.mobile.cleanup.Cleanup

/**
 * The owner's learned taste ([app.selects.mobile.ml.LearnedTaste]) for one trip: a score per
 * photo (any scale; ranked within the trip) and how much of keepability it takes, 0..~0.35.
 */
class TasteBlend(val score: Map<Long, Double>, val weight: Double) {
    val active: Boolean
        get() = weight > 0 && score.isNotEmpty()
}

/**
 * Selection v2, phase 1 (docs/design/selection-v2.md): per-trip normalised goodness, stacks
 * (bursts) and the constrained submodular Best of a trip. Uses only signals that exist today.
 */
internal object Selection {
    // ---- Goodness (section 1) -----------------------------------------------------------------

    /** Rank 0..1 to a z-like score with unit variance (uniform: sd = 1/sqrt(12)). */
    private const val Z = 3.4641016

    /** Positive "memory" tags and negative "information" tags for the interim memory value. */
    private val MEMORY = listOf("people", "selfie", "group", "landscape", "city", "animal")
    private val INFO = listOf("document", "screen")

    /**
     * Per-photo scores for one trip, aligned with [sorted]. [k] keepability and [t] technical
     * (artistic exceptions applied) are within-trip ranks 0..1; [g] the goodness 0..1.
     */
    class Model(
        val sorted: List<Photo>,
        val signals: Array<PhotoSignals?>,
        val role: Array<PhotoRole>,
        val k: DoubleArray,
        val t: DoubleArray,
        val g: DoubleArray,
        val utility: DoubleArray,
    ) {
        val index: Map<Long, Int> = HashMap<Long, Int>(sorted.size * 2).also { m -> sorted.forEachIndexed { i, p -> m[p.id] = i } }
    }

    /** Average ranks 0..1 of [values] (NaN = missing, left NaN). */
    fun ranks(values: DoubleArray): DoubleArray {
        val out = DoubleArray(values.size) { Double.NaN }
        val present = values.indices.filter { !values[it].isNaN() }.sortedWith(compareBy<Int> { values[it] }.thenBy { it })
        if (present.isEmpty()) return out
        if (present.size == 1) {
            out[present[0]] = 0.5
            return out
        }
        var i = 0
        while (i < present.size) {
            var j = i
            while (j + 1 < present.size && values[present[j + 1]] == values[present[i]]) j++
            val r = (i + j) / 2.0 / (present.size - 1)
            for (x in i..j) out[present[x]] = r
            i = j + 1
        }
        return out
    }

    /** Raw technical value before ranking: TOPIQ quality, else sharpness from the detail heuristic. */
    internal fun rawTechnical(p: Photo, s: PhotoSignals?): Double {
        val quality = s?.quality?.toDouble()?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
        s?.look?.let { l -> return measured(l, s).let { if (quality == null) it else (it + quality) / 2 } }
        s?.quality?.toDouble()?.takeIf { it.isFinite() }?.let { return it.coerceIn(0.0, 1.0) }
        p.detail?.takeIf { it.isFinite() }?.let { d -> return (ln(1 + d.coerceAtLeast(0.0) * 1000) / ln(101.0)).coerceIn(0.0, 1.0) }
        return p.score?.let { it / 100.0 } ?: 0.5
    }

    /** 0..1: focus of what the photo is of, less for shake and for light that is off. What counts depends on the type. */
    internal fun measured(l: Look, s: PhotoSignals): Double {
        val face = l.mainFace
        val focus = if (face != null) 0.7 * max(face, (l.others ?: 0f) * 0.8f) + 0.3 * l.focus else l.focus.toDouble()
        val shake = if (face != null && l.subjectSharp) 0.0 else 0.5 * l.motion
        val under = if (s.tags.isEmpty() || LookNotes.type(s).darkIsFine) 0.0 else l.under.toDouble()
        val light = 1 / (1 + exp((max(under, l.over.toDouble()) - 2.0) / 0.35))
        return (focus * (1 - shake) * (0.6 + 0.4 * light)).coerceIn(0.0, 1.0)
    }

    /**
     * Measurably out of focus or shaken, whatever the picture is of. A "bokeh" or "panning" tag
     * only says what a photo looks like, and a plain miss looks the same; [PhotoSignals.subjectSharp]
     * is the one proof that the part that matters is sharp.
     */
    internal fun soft(p: Photo, s: PhotoSignals?, below: Double = SOFT): Boolean {
        if (s?.subjectSharp == true) return false
        s?.look?.let { l ->
            val poor = s.quality?.toDouble()?.let { it.isFinite() && it < below * 0.8 } == true
            return poor || LookNotes.faceBlurred(l) || (l.motion >= Look.SHAKEN && !l.subjectSharp) || (l.mainFace == null && l.focus < LookNotes.BLURRED && (s.quality ?: 0f) < 0.5f)
        }
        s?.quality?.toDouble()?.takeIf { it.isFinite() }?.let { return it < below }
        return p.detail?.let { it.isFinite() && it < Strictness.BALANCED.blurDetail } ?: false
    }

    /** Technical quality under which a photo gets no artistic credit and never leads a trip. */
    private const val SOFT = 0.30
    /** What is left of a blurred photo's goodness: it is picked only where there is nothing else. */
    private const val BLURRED = 0.35

    /** Face focus from which takes count as equally sharp. */
    private const val FACE_SHARP = 0.55

    /** NaN or infinite (a broken model output) reads as missing. */
    private fun Float?.finite(): Double = this?.toDouble()?.takeIf { it.isFinite() } ?: Double.NaN

    fun model(sorted: List<Photo>, signals: Map<Long, PhotoSignals>, taste: TasteBlend? = null): Model {
        val n = sorted.size
        val learned = if (taste?.active == true) ranks(DoubleArray(n) { taste.score[sorted[it].id] ?: Double.NaN }) else null
        val learnedWeight = taste?.weight?.coerceIn(0.0, 0.5) ?: 0.0
        val sig = Array(n) { signals[sorted[it].id] }
        val role = Array(n) { Roles.role(sig[it]) }
        val aesthetic = ranks(DoubleArray(n) { sig[it]?.aesthetic.finite() })
        // Consumer aesthetics and composition, when the head has scored the photos.
        val aes = ranks(DoubleArray(n) { sig[it]?.aes.finite() })
        val comp = ranks(DoubleArray(n) { sig[it]?.comp.finite() })
        // Light and composition from the taste direction: what the owner's favourites agree with.
        val taste = ranks(DoubleArray(n) { sig[it]?.taste.finite() })
        val memory =
            ranks(DoubleArray(n) { i ->
                sig[i]?.let { Roles.memoryValue(it) }?.takeIf { it.isFinite() } ?: Double.NaN
            })
        val clipped = DoubleArray(n) { (sorted[it].clipped?.takeIf { c -> c.isFinite() } ?: 0.0).coerceIn(0.0, 1.0) }
        // Exposure is never a reward: only a penalty past 25% clipped (lifted again for artistic shots).
        val rawT = DoubleArray(n) { i -> rawTechnical(sorted[i], sig[i]) - 0.5 * (clipped[i] - 0.25).coerceAtLeast(0.0) }
        val tRank = ranks(rawT)
        val rawTNoPenalty = ranks(DoubleArray(n) { i -> rawTechnical(sorted[i], sig[i]) })
        val k = DoubleArray(n)
        val t = DoubleArray(n)
        val g = DoubleArray(n)
        val u = DoubleArray(n)
        for (i in 0 until n) {
            val s = sig[i]
            val tech = tRank[i]
            val a = aesthetic[i].takeUnless { it.isNaN() } ?: tech
            val m = memory[i].takeUnless { it.isNaN() } ?: a
            // K: consumer aesthetics + composition + memory value when the head has run (composition
            // weighted equally, it is what keeps insect macros and product shots down); otherwise
            // the interim 0.6 rank(TOPIQ IAA) + 0.4 rank(memory value).
            val ha = aes[i]
            val hc = comp[i]
            val ht = taste[i]
            k[i] =
                when {
                    !ht.isNaN() && !hc.isNaN() -> 0.4 * ht + 0.35 * hc + 0.25 * m
                    !ha.isNaN() && !hc.isNaN() -> 0.35 * ha + 0.35 * hc + 0.3 * m
                    else -> 0.6 * a + 0.4 * m
                }
            // The owner's learned taste takes a share of K as they teach it. It only moves the
            // ranking: forced picks, rejects and every variety cap still apply in [best].
            val lt = learned?.get(i)
            if (lt != null && !lt.isNaN()) k[i] = (1 - learnedWeight) * k[i] + learnedWeight * lt
            val people = Roles.hasFaces(s)
            // Artistic exceptions: a strong frame with no people that is dark or at night on purpose
            // (silhouettes, low key) keeps a decent technical score. Softness is never excused.
            val artistic =
                !people && k[i] >= 0.6 && !soft(sorted[i], s) &&
                    (s?.has("night") == true || s?.subjectSharp == true || clipped[i] >= 0.4 || (s != null && Roles.art(s) >= 0.5))
            // People with soft focus: a strong memory of someone is worth more than its sharpness, so
            // softness is a smaller penalty there (it ranks lower, it is never removed).
            val softPeople = people && k[i] >= 0.6
            t[i] = when {
                artistic -> max(rawTNoPenalty[i], 0.6)
                softPeople -> max(tech, 0.35)
                else -> tech
            }
            u[i] = Roles.utility(s).takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0
            val p = if (people) Roles.people(s, eyes = false).takeIf { it.isFinite() } ?: 0.5 else 0.0
            val logit = (k[i] - 0.5) * Z + 0.5 * (t[i] - 0.5) * Z + 0.8 * p + Roles.bias(role[i], s)
            // People keep more leeway: a strong memory of someone may be a little soft, not a smear.
            val limit = Strictness.BALANCED.blurQuality * (if (people) 0.6 else 1.0)
            val blurred = if (soft(sorted[i], s, limit)) BLURRED else 1.0
            val value = 1 / (1 + exp(-logit)) * (1 - u[i]).pow(2) * blurred
            g[i] = if (value.isFinite()) value else 0.0
        }
        return Model(sorted, sig, role, k, t, g, u)
    }

    // ---- Stacks (section 3) -------------------------------------------------------------------

    private const val BURST_GAP_MS = 8_000L
    private const val BURST_GAP_FACES_MS = 20_000L
    private const val BURST_SPAN_MS = 45_000L
    private const val BURST_COSINE = 0.93
    private const val BURST_COSINE_NO_HASH = 0.95
    private const val BURST_HASH = 12
    /**
     * Colour-grid error under which two frames have the same composition. On the owner's library
     * dHash barely separates retakes (frames 1-3 s apart score 20-35 of 64), so the colour grid
     * carries composition: 0.025 is about the median for consecutive frames with cosine >= 0.95.
     */
    private const val BURST_COLOR = 0.025
    /**
     * A retake: the shutter pressed again within seconds, with the camera or the person a little
     * moved. Read by eye on 1,002 of the owner's photos: above these, neighbours were nearly all
     * the same shot; from 0.95 down they were mostly other poses and views.
     */
    private const val RETAKE_MS = 5_000L
    private const val RETAKE_COSINE = 0.955
    private const val RETAKE_COLOR = 0.06
    private const val BURST_RAPID_MS = 2_000L
    private const val BURST_RAPID_COSINE = 0.97
    private const val BURST_RAPID_COLOR = 0.04
    /** Up to this size a frame is checked against every member; above, against first, middle, last. */
    private const val FULL_LINK = 8

    private fun clearFaces(s: PhotoSignals): List<FaceSig>? = s.faceList?.filter { it.px >= Roles.COUNT_PX }

    /** The same important people (strangers ignored) and the same number of faces. */
    fun samePeople(sa: PhotoSignals?, sb: PhotoSignals?): Boolean {
        if (sa == null || sb == null) return true
        if (sa.hasMe != null && sb.hasMe != null && sa.hasMe != sb.hasMe) return false
        val fa = clearFaces(sa)
        val fb = clearFaces(sb)
        if (fa != null && fb != null) {
            if (fa.size != fb.size) return false
            return Roles.personIds(sa) == Roles.personIds(sb) && fa.any { it.isMe } == fb.any { it.isMe }
        }
        // Face counts are only trusted when the face pass ran (people known); tag guesses flicker.
        val pa = sa.people
        val pb = sb.people
        if (pa != null && pb != null) {
            if (pa.toSet() != pb.toSet()) return false
            if (sa.faces != null && sb.faces != null && sa.faces != sb.faces) return false
        } else if (sa.hasMe != null && sb.hasMe != null && sa.faces != null && sb.faces != null && sa.faces != sb.faces) {
            return false
        }
        return true
    }

    private fun knownPeople(s: PhotoSignals?): Boolean = s != null && (s.faceList != null || s.people != null) && Roles.hasFaces(s)

    /** Face boxes matched (by identity, else nearest): mean centre shift <= 0.08, size ratio 0.75..1.33; about double for a [retake]. */
    private fun boxesMatch(a: List<FaceSig>, b: List<FaceSig>, retake: Boolean): Boolean {
        if (a.isEmpty() || b.isEmpty()) return true
        val left = b.toMutableList()
        var shift = 0.0
        var count = 0
        for (f in a) {
            val g = left.firstOrNull { f.personId != null && it.personId == f.personId }
                ?: left.minByOrNull { centreDistance(f, it) }
                ?: break
            left.remove(g)
            val ratio = if (f.w > 0) g.w / f.w else 1f
            if (if (retake) ratio < 0.6f || ratio > 1.67f else ratio < 0.75f || ratio > 1.33f) return false
            shift += centreDistance(f, g)
            count++
        }
        return count == 0 || shift / count <= if (retake) 0.2 else 0.08
    }

    private fun centreDistance(a: FaceSig, b: FaceSig): Double {
        val dx = (a.x + a.w / 2) - (b.x + b.w / 2)
        val dy = (a.y + a.h / 2) - (b.y + b.h / 2)
        return sqrt((dx * dx + dy * dy).toDouble())
    }

    /** Two frames are the same shot attempted twice (time and people are checked by the caller). */
    fun compatible(a: Photo, b: Photo, sa: PhotoSignals?, sb: PhotoSignals?): Boolean {
        if (a.aspect > 0 && b.aspect > 0 && abs(a.aspect - b.aspect) / a.aspect > 0.03) return false
        if (!samePeople(sa, sb)) return false
        val ea = sa?.embedding
        val eb = sb?.embedding
        val hash = Cleanup.hashDistance(a, b)
        val color = Cleanup.colorError(a, b)
        if (ea != null && eb != null && ea.size == eb.size) {
            val cos = dot(ea, eb)
            if (cos < BURST_COSINE) return false
            val retake = a.taken > 0 && b.taken > 0 && abs(a.taken - b.taken) <= RETAKE_MS && cos >= RETAKE_COSINE && color != null && color < RETAKE_COLOR
            val fa = sa.faceList?.let { l -> l.filter { it.px >= Roles.COUNT_PX } }
            val fb = sb.faceList?.let { l -> l.filter { it.px >= Roles.COUNT_PX } }
            if (!fa.isNullOrEmpty() && !fb.isNullOrEmpty()) {
                if (!boxesMatch(fa, fb, retake)) return false
                return color == null || color < BURST_COLOR || retake
            }
            if (retake || (hash == null && color == null)) return true
            if (hash != null && hash <= BURST_HASH) return true
            if (color != null && color < BURST_COLOR && cos >= BURST_COSINE_NO_HASH) return true
            // Rapid fire: two frames within 2 s that SigLIP sees as the same picture.
            return color != null && abs(a.taken - b.taken) <= BURST_RAPID_MS && cos >= BURST_RAPID_COSINE && color < BURST_RAPID_COLOR
        }
        // No embeddings: Cleanup's similar-photo fingerprint test.
        if (hash != null && hash > 16) return false
        return when {
            color != null -> color < 0.009
            hash != null -> hash <= 6
            else -> false
        }
    }

    /**
     * Stacks in trip order, complete linkage: a frame joins a stack only when it is within
     * 8 s (20 s for the same known people) of the previous frame, within 45 s of the first, and
     * compatible with every member (first, middle and last for big stacks). Singletons included.
     * Photos without a time, graphics and near-black/white frames stay alone.
     *
     * Samsung bursts are exact: frames sharing a SEF [Photo.burstId] are always one stack, and
     * no other photo joins it. A burst id seen on one frame only is treated like any photo.
     */
    fun groups(sorted: List<Photo>, signals: Map<Long, PhotoSignals>): List<List<Photo>> {
        val bursts = sorted.filter { it.burstId != null }.groupBy { it.burstId!! }.filterValues { it.size >= 2 }
        if (bursts.isEmpty()) return heuristicGroups(sorted, signals)
        val inBurst = bursts.values.flatten().mapTo(HashSet()) { it.id }
        val order = HashMap<Long, Int>(sorted.size * 2).also { m -> sorted.forEachIndexed { i, p -> m[p.id] = i } }
        return (heuristicGroups(sorted.filter { it.id !in inBurst }, signals) + bursts.values)
            .sortedBy { g -> order.getValue(g.first().id) }
    }

    private fun heuristicGroups(sorted: List<Photo>, signals: Map<Long, PhotoSignals>): List<List<Photo>> {
        val open = ArrayList<MutableList<Photo>>()
        val all = ArrayList<MutableList<Photo>>()
        for (p in sorted) {
            val sp = signals[p.id]
            val eligible = p.taken > 0 && !Cleanup.graphic(p) && (p.clipped ?: 0.0) < 0.9
            if (!eligible) {
                all += mutableListOf(p)
                continue
            }
            open.removeAll { p.taken - it.last().taken > BURST_GAP_FACES_MS }
            var home: MutableList<Photo>? = null
            for (stack in open.asReversed()) {
                val last = stack.last()
                val sl = signals[last.id]
                val gap = p.taken - last.taken
                val limit = if (knownPeople(sp) && knownPeople(sl)) BURST_GAP_FACES_MS else BURST_GAP_MS
                if (gap > limit || p.taken - stack.first().taken > BURST_SPAN_MS) continue
                val probe = if (stack.size <= FULL_LINK) stack else listOf(stack.first(), stack[stack.size / 2], last)
                if (probe.all { compatible(p, it, sp, signals[it.id]) }) {
                    home = stack
                    break
                }
            }
            if (home != null) home += p
            else {
                val stack = mutableListOf(p)
                open += stack
                all += stack
            }
        }
        return all
    }

    /**
     * Rank bonus for the Samsung camera's chosen burst frame: as much as the whole eyes
     * term, so it wins unless another frame is clearly better on several counts.
     */
    private const val CAMERA_PICK = 1.0

    /** Rank bonus for the takes of a group in which the most people have their eyes open. */
    private const val GROUP_PICK = 1.0

    /** The owner is in the photo with eyes closed. */
    private fun ownerEyesClosed(s: PhotoSignals?): Boolean =
        s != null && (s.myEyesClosed == true || s.faceList?.any { it.isMe && (it.eyesClosed ?: 0f) >= 0.6f } == true)

    /** One stack of 2+ frames, ranked best first, with per-frame badges. */
    class Ranked(val photos: List<Photo>, val why: Map<Long, List<String>>)

    /**
     * Rank within a burst, Top Shot style (additive so the reason can be shown):
     * with faces r = 1.0 P + 0.6 sharp + 0.4 K + 0.3 T + 0.2 light;
     * without r = 0.8 sharp + 0.6 K + 0.4 T + 0.2 light. Sharpness is relative to the stack's
     * sharpest frame, P includes the eyes (this is where closed eyes matter), K and T are trip ranks.
     * The Samsung camera's own best frame ([Photo.burstBest]) gets a strong prior of
     * [CAMERA_PICK], dropped when the owner's eyes are closed in it, so the face rules decide then.
     */
    fun rank(group: List<Photo>, model: Model): Ranked {
        val idx = group.map { model.index.getValue(it.id) }
        // The two scales do not compare, so the measurements count only when every take has them.
        val measured = idx.all { model.signals[it]?.look != null }
        val sharpRaw = idx.map { i ->
            val p = model.sorted[i]
            val s = model.signals[i]
            if (measured) {
                val l = s!!.look!!
                // A face seen from the side has harder edges than one seen from the front, so past "sharp" more is not better.
                val focus = l.mainFace?.let { 0.85 * min(1.0, it / FACE_SHARP) + 0.15 * l.focus } ?: (l.focus * (1 + min(0.2, (p.detail ?: 0.0) * 20)))
                return@map focus * (1 - 0.5 * l.motion)
            }
            if (s?.subjectSharp == true) Double.MAX_VALUE else p.detail ?: s?.quality?.toDouble() ?: 1.0
        }
        val finite = sharpRaw.filter { it != Double.MAX_VALUE }
        val top = (finite.maxOrNull() ?: 1.0).coerceAtLeast(1e-12)
        val sharp = sharpRaw.map { if (it == Double.MAX_VALUE) 1.0 else (it / top).coerceIn(0.0, 1.0) }
        val faces = idx.any { Roles.hasFaces(model.signals[it]) }
        val eyes = idx.map { if (Roles.hasFaces(model.signals[it])) Roles.people(model.signals[it], eyes = true) else 1.0 }
        val light = idx.map { 1 - (model.sorted[it].clipped ?: 0.0).coerceIn(0.0, 1.0) }
        // In a group, the take in which the most people have their eyes open is the one everybody wants.
        val open = idx.map { PeoplePicks.eyes(model.signals[it]) }
        val most = open.maxOf { it.open }
        val crowd = open.maxOf { it.faces } >= PeoplePicks.GROUP && open.any { it.open < most }
        val cameraPick = group.indices.map { j -> group[j].burstBest && !ownerEyesClosed(model.signals[idx[j]]) && !(crowd && open[j].open < most) }
        val r = group.indices.map { j ->
            val i = idx[j]
            val prior = (if (cameraPick[j]) CAMERA_PICK else 0.0) + if (crowd && open[j].open == most) GROUP_PICK else 0.0
            prior + if (faces) 1.0 * eyes[j] + 0.6 * sharp[j] + 0.4 * model.k[i] + 0.3 * model.t[i] + 0.2 * light[j]
            else 0.8 * sharp[j] + 0.6 * model.k[i] + 0.4 * model.t[i] + 0.2 * light[j]
        }
        val order = group.indices.sortedWith(compareByDescending<Int> { r[it] }.thenBy { group[it].taken }.thenBy { group[it].id })
        val why = HashMap<Long, List<String>>()
        val maxSharp = sharp.max()
        val secondSharp = sharp.sortedDescending().getOrElse(1) { 0.0 }
        val worstEyes = eyes.min()
        val maxLight = light.max()
        val secondLight = light.sortedDescending().getOrElse(1) { 0.0 }
        for (j in group.indices) {
            val badges = mutableListOf<String>()
            if (crowd && open[j].open == most) badges += if (open[j].all) "Everyone's eyes open" else "Most eyes open"
            else if (faces && eyes[j] >= 0.85 && worstEyes < 0.6) badges += "Eyes open"
            if (sharp[j] == maxSharp && secondSharp < 0.9 * maxSharp) badges += "Sharpest"
            if (light[j] == maxLight && maxLight - secondLight >= 0.05) badges += "Best light"
            if (cameraPick[j]) badges += "Camera's pick"
            why[group[j].id] = badges
        }
        return Ranked(order.map { group[it] }, why)
    }

    // ---- Moments and places -------------------------------------------------------------------

    /** Moment ids for [pool] (trip order): up to 5 min apart, cosine >= 0.85, 150 m, people Jaccard >= 0.5. */
    fun moments(pool: List<Photo>, model: Model): IntArray {
        val out = IntArray(pool.size)
        var id = 0
        for (a in pool.indices) {
            if (a == 0) {
                out[a] = 0
                continue
            }
            val p = pool[a]
            val q = pool[a - 1]
            val sp = model.signals[model.index.getValue(p.id)]
            val sq = model.signals[model.index.getValue(q.id)]
            var same = p.taken > 0 && q.taken > 0 && p.taken - q.taken <= 5 * 60_000L
            if (same) Culling.distanceKm(p, q)?.let { if (it > 0.15) same = false }
            if (same) {
                val ep = sp?.embedding
                val eq = sq?.embedding
                same =
                    if (ep != null && eq != null && ep.size == eq.size) dot(ep, eq) >= 0.85
                    else Culling.likeness(p, q, sp, sq) >= 0.6
            }
            if (same) {
                val ip = Roles.personIds(sp)
                val iq = Roles.personIds(sq)
                if (ip.isNotEmpty() || iq.isNotEmpty()) {
                    val inter = ip.count { it in iq }
                    val union = (ip + iq).size
                    if (union > 0 && inter.toDouble() / union < 0.5) same = false
                }
            }
            if (!same) id++
            out[a] = id
        }
        return out
    }

    /** Location clusters for every photo of the trip (leader clustering, 5 km); no GPS inherits
     * the nearest located photo within 3 hours, else falls back to its day. */
    fun locations(sorted: List<Photo>, zone: ZoneId): Array<String> {
        val n = sorted.size
        val centers = ArrayList<DoubleArray>()
        val loc = arrayOfNulls<String>(n)
        for (i in 0 until n) {
            val lat = sorted[i].latitude ?: continue
            val lon = sorted[i].longitude ?: continue
            var c = -1
            for (j in centers.indices) if (distanceKm(centers[j][0], centers[j][1], lat, lon) <= 5.0) { c = j; break }
            if (c < 0) {
                centers += doubleArrayOf(lat, lon)
                c = centers.size - 1
            }
            loc[i] = "g$c"
        }
        val out = Array(n) { "" }
        var lastI = -1
        val prev = IntArray(n) { -1 }
        for (i in 0 until n) {
            if (loc[i] != null) lastI = i
            prev[i] = lastI
        }
        var nextI = -1
        for (i in n - 1 downTo 0) {
            if (loc[i] != null) nextI = i
            val own = loc[i]
            if (own != null) { out[i] = own; continue }
            val t = sorted[i].taken
            val cands = listOf(prev[i], nextI).filter { it >= 0 && t > 0 && sorted[it].taken > 0 && abs(sorted[it].taken - t) <= 3 * 3_600_000L }
            val near = cands.minByOrNull { abs(sorted[it].taken - t) }
            out[i] = if (near != null) loc[near]!! else "d${day(sorted[i], zone)}"
        }
        return out
    }

    /** The 8x8 colour grid of a fingerprint (192 bytes), or null. */
    private fun grid(visual: String?): IntArray? {
        if (visual == null || visual.length != 384) return null
        val out = IntArray(192)
        for (i in 0 until 192) {
            val hi = Character.digit(visual[2 * i], 16)
            val lo = Character.digit(visual[2 * i + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = hi * 16 + lo
        }
        return out
    }

    fun day(p: Photo, zone: ZoneId): Long =
        if (p.taken > 0) epochDay(p.taken, zone) else -1

    // ---- Best of trip (section 4) -------------------------------------------------------------

    private const val NEIGHBOURS = 15 // each side: a 31-photo window in time order
    private const val L_COV = 0.5
    private const val L_FAC = 1.0
    /** Likeness (cosine, or the fingerprint scale) above which a runner-up is "similar to" a pick. */
    private const val SIMILAR_LOOK = 0.85

    /** Why a candidate did not make Best, recorded as Best is chosen. */
    enum class MissKind { SIMILAR, TECHNICAL, FLOOR, MOMENT_CAP, SECONDS, STOP_CAP, CELL_CAP, PLACE_CAP, BUDGET }

    /** [rival] the pick it lost to (most alike, or one from the same moment or spot); [count] picks already there. */
    data class Miss(val kind: MissKind, val rival: Long? = null, val count: Int = 0, val cellKind: String = "")

    /**
     * Best ids in the order chosen, why each other candidate missed, and each candidate's place and
     * moment. [full] places that reached the per-place cap (their runners-up are close calls).
     */
    class Picked(
        val ids: Set<Long>,
        val missed: Map<Long, Miss>,
        val place: Map<Long, String>,
        val moment: Map<Long, Int>,
        val g: Map<Long, Double>,
        val full: Set<String> = emptySet(),
    )

    /**
     * Most picks one place may hold: max(3, 35% of Best), so filling the budget never piles into
     * one spot. Lifted when the trip is (nearly) all one place: then moments and cells give variety.
     */
    fun placeCap(k: Int, share: Double): Int = if (share >= SINGLE_PLACE) Int.MAX_VALUE else max(3, ceil(PLACE_SHARE * k).toInt())

    private const val PLACE_SHARE = 0.35
    /**
     * A stop: photos chained within half an hour and a kilometre, at most 90 minutes long (one
     * viewpoint, one visit). Without GPS on both, only 5 minutes chain and a stop lasts at most 30
     * minutes (time alone says little about where).
     */
    private const val STOP_MS = 30 * 60_000L
    private const val STOP_NO_GPS_MS = 5 * 60_000L
    private const val STOP_SPAN_MS = 90 * 60_000L
    private const val STOP_NO_GPS_SPAN_MS = 30 * 60_000L
    private const val STOP_KM = 1.0
    /** Two picks this close in time at one stop are the same shot (bursts the stacks missed). */
    private const val SECONDS_APART_MS = 20_000L

    /** Stop ids for [pool] (trip order). Moments split a stop by look; a stop is the visit itself. */
    fun stops(pool: List<Photo>): IntArray {
        val out = IntArray(pool.size)
        var id = 0
        var first = pool.firstOrNull()?.taken ?: 0L
        for (a in 1 until pool.size) {
            val p = pool[a]
            val q = pool[a - 1]
            val km = Culling.distanceKm(p, q)
            val gap = if (km == null) STOP_NO_GPS_MS else STOP_MS
            val span = if (km == null) STOP_NO_GPS_SPAN_MS else STOP_SPAN_MS
            if (p.taken <= 0 || q.taken <= 0 || p.taken - q.taken > gap || (km != null && km > STOP_KM) || p.taken - first > span) {
                id++
                first = p.taken
            }
            out[a] = id
        }
        return out
    }
    /** A place holding this share of the trip's photos is the whole trip. */
    private const val SINGLE_PLACE = 0.9

    /**
     * Constrained submodular Best. [pool] is in trip order: one representative per stack, no
     * unusable frames, no utility photos (unless the owner kept them). Technical failures are in
     * the pool, ranked by their lower g, and listed in [technical] so a miss can say so.
     *
     * The owner's decisions feed in: [forced] photos were put in Best by the owner and are taken
     * first, on top of the budget; [exempt] photos were kept by the owner and skip every floor;
     * [lift] replaces a photo's g (a burst frame the owner chose inherits its stack's pick).
     */
    fun best(
        pool: List<Photo>,
        model: Model,
        tripSize: Int,
        strictness: Strictness,
        zone: ZoneId,
        forced: Set<Long> = emptySet(),
        exempt: Set<Long> = emptySet(),
        lift: Map<Long, Double> = emptyMap(),
        technical: Set<Long> = emptySet(),
    ): Picked =
        if (pool.isEmpty()) Picked(emptySet(), emptyMap(), emptyMap(), emptyMap(), emptyMap())
        else BestSolver(pool, model, tripSize, strictness, zone, forced, exempt, lift, technical).solve()

    /** At most two picks from one moment, in every pass. */
    private const val MOMENT_CAP = 2

    /** [best] in steps: budget and caps, facets, the similarity window, seeds, greedy passes, misses. */
    private class BestSolver(
        private val pool: List<Photo>,
        private val model: Model,
        tripSize: Int,
        strictness: Strictness,
        zone: ZoneId,
        forced: Set<Long>,
        exempt: Set<Long>,
        lift: Map<Long, Double>,
        private val technical: Set<Long>,
    ) {
        private val m = pool.size
        private val gi = IntArray(m) { model.index.getValue(pool[it].id) }
        private val g = DoubleArray(m) { a -> max(model.g[gi[a]], lift[pool[a].id] ?: 0.0) }
        private val moment = moments(pool, model)
        private val forcedIdx = (0 until m).filter { pool[it].id in forced }
        private val k = run {
            val momentCount = (moment.maxOrNull() ?: 0) + 1
            val budget = max(1, (tripSize.toDouble() / strictness.bestOneIn).roundToInt())
            (min(budget, max(1, ceil(1.5 * momentCount).toInt())) + forcedIdx.size).coerceAtMost(m)
        }

        // Places and days are measured over the whole trip, not just the pool.
        private val allLoc = locations(model.sorted, zone)
        private val locSize = HashMap<String, Int>().also { sizes -> allLoc.forEach { sizes.merge(it, 1, Int::plus) } }
        private val daySize = HashMap<Long, Int>().also { sizes -> model.sorted.forEach { sizes.merge(day(it, zone), 1, Int::plus) } }
        private val loc = Array(m) { allLoc[gi[it]] }
        private val dayOf = LongArray(m) { day(pool[it], zone) }
        private val kind = Array(m) { Roles.kind(model.role[gi[it]], model.signals[gi[it]]) }
        private val stop = stops(pool)
        // At most three picks from one visit to one viewpoint (two in a small Best), in every pass.
        private val stopCap = if (k >= 15) 3 else 2
        // Only real places (GPS clusters) are capped; a day standing in for a place is not one.
        private val placeCapOf = HashMap<String, Int>().also { caps ->
            val tripN = model.sorted.size.coerceAtLeast(1)
            locSize.forEach { (l, n) -> caps[l] = if (l.startsWith("g")) placeCap(k, n.toDouble() / tripN) else Int.MAX_VALUE }
        }
        private fun capOf(l: String) = placeCapOf[l] ?: Int.MAX_VALUE

        // Location quota (damped by size) sets the per-cell cap.
        private val weights = locSize.mapValues { it.value.toDouble().pow(0.75) }
        private val weightSum = weights.values.sum().coerceAtLeast(1e-9)
        private fun quota(l: String) = k * (weights[l] ?: 1.0) / weightSum
        private fun strictCap(l: String) = max(2, ceil(0.3 * quota(l)).toInt())

        // Facets: location, day, kind, location x kind, important people. Small places and days
        // and minor kinds count less, so a two-photo layover or a plate of food is not a must.
        private val facetIds = HashMap<String, Int>()
        private val facetPsi = ArrayList<Double>()
        private fun facet(key: String, psi: Double): Int = facetIds.getOrPut(key) { facetPsi += psi; facetPsi.size - 1 }
        private fun kindPsi(kd: String) = when (kd) { "food" -> 0.5; "detail", "other", "utility" -> 0.3; else -> 1.0 }
        private val facets = Array(m) { a ->
            val i = gi[a]
            val s = model.signals[i]
            val list = ArrayList<Int>(6)
            list += facet("L:${loc[a]}", min(1.0, (locSize[loc[a]] ?: 1) / 15.0))
            list += facet("D:${dayOf[a]}", min(1.0, (daySize[dayOf[a]] ?: 1) / 15.0))
            list += facet("K:${kind[a]}", kindPsi(kind[a]))
            list += facet("LK:${loc[a]}|${kind[a]}", kindPsi(kind[a]))
            val role = model.role[i]
            if (Roles.isOwner(role) || s?.hasMe == true) list += facet("P:me", 2.0)
            val me = s?.faceList?.filter { it.isMe }?.mapNotNull { it.personId }?.toSet().orEmpty()
            Roles.personIds(s).filter { it !in me }.forEach { list += facet("P:$it", 0.7) }
            list.toIntArray()
        }
        private val facetSum = DoubleArray(facetPsi.size)

        // Sparse similarity: a 31-photo window in time order. Fingerprints are parsed once.
        private val hashes = Array(m) { pool[it].visualHash?.toULongOrNull(16)?.toLong() }
        private val grids = Array(m) { grid(pool[it].visual) }

        private fun look(a: Int, b: Int): Double {
            val ea = model.signals[gi[a]]?.embedding
            val eb = model.signals[gi[b]]?.embedding
            if (ea != null && eb != null && ea.size == eb.size) return dot(ea, eb)
            // Same scale as Culling.likeness without embeddings.
            var sum = 0.0
            var parts = 0
            val ha = hashes[a]
            val hb = hashes[b]
            if (ha != null && hb != null) {
                sum += (1 - java.lang.Long.bitCount(ha xor hb) / 32.0).coerceIn(0.0, 1.0)
                parts++
            }
            val ga = grids[a]
            val gb = grids[b]
            if (ga != null && gb != null) {
                var e = 0.0
                for (x in ga.indices) {
                    val d = ga[x] - gb[x]
                    e += d * d
                }
                sum += (1 - e / (192 * 255.0 * 255.0) / 0.05).coerceIn(0.0, 1.0)
                parts++
            }
            return if (parts == 0) 0.0 else sum / parts
        }

        private val nb = Array(m) { a -> IntArray(min(m, a + NEIGHBOURS + 1) - max(0, a - NEIGHBOURS)) { max(0, a - NEIGHBOURS) + it } }
        private val kv: Array<DoubleArray> = run {
            val rows = arrayOfNulls<DoubleArray>(m)
            for (a in 0 until m) {
                val p = pool[a]
                rows[a] = DoubleArray(nb[a].size) { x ->
                    val b = nb[a][x]
                    if (b == a) 1.0
                    else if (b < a) rows[b]!![a - nb[b][0]] // Symmetric: reuse b's row.
                    else {
                        val q = pool[b]
                        val look = look(a, b)
                        val km = Culling.distanceKm(p, q)
                        val place = if (km == null) 0.0 else exp(-km / 0.5)
                        val time = if (p.taken > 0 && q.taken > 0) exp(-abs(p.taken - q.taken) / (2 * 3_600_000.0)) else 0.0
                        0.55 * look + 0.25 * place + 0.20 * time
                    }
                }
            }
            Array(m) { rows[it]!! }
        }
        private val w = DoubleArray(m) { sqrt(g[it]) }
        private val cover = DoubleArray(m)

        private fun gain(a: Int): Double {
            var fl = 0.0
            val ns = nb[a]
            val ks = kv[a]
            for (x in ns.indices) {
                val b = ns[x]
                val d = ks[x] - cover[b]
                if (d > 0) fl += w[b] * d
            }
            // Averaged over the window so coverage sits on the same scale as g (see report).
            fl /= ns.size
            var fac = 0.0
            for (f in facets[a]) fac += facetPsi[f] * (sqrt(facetSum[f] + g[a]) - sqrt(facetSum[f]))
            return g[a] + L_COV * fl + L_FAC * fac
        }

        private val chosen = LinkedHashSet<Int>()
        private val perMoment = HashMap<Int, Int>()
        private val perCell = HashMap<String, Int>()
        private val perPlace = HashMap<String, Int>()
        private val perStop = HashMap<Int, Int>()
        private fun cell(a: Int) = "${loc[a]}|${kind[a]}"

        // The place cap holds in every pass: loosening relaxes cells, never the place.
        private fun fitsCaps(a: Int, cellCap: (String) -> Int): Boolean =
            a !in chosen && (perMoment[moment[a]] ?: 0) < MOMENT_CAP && (perCell[cell(a)] ?: 0) < cellCap(loc[a]) &&
                (perPlace[loc[a]] ?: 0) < capOf(loc[a]) && (perStop[stop[a]] ?: 0) < stopCap

        // The pick at the same stop taken within seconds of [a], if any.
        private fun secondsRival(a: Int): Int? {
            val t = pool[a].taken
            if (t <= 0) return null
            return chosen.firstOrNull { b -> b != a && stop[b] == stop[a] && pool[b].taken > 0 && abs(pool[b].taken - t) < SECONDS_APART_MS }
        }

        private fun fits(a: Int, cellCap: (String) -> Int): Boolean = fitsCaps(a, cellCap) && secondsRival(a) == null

        private fun take(a: Int) {
            chosen += a
            perStop.merge(stop[a], 1, Int::plus)
            perMoment.merge(moment[a], 1, Int::plus)
            perPlace.merge(loc[a], 1, Int::plus)
            perCell.merge(cell(a), 1, Int::plus)
            for (f in facets[a]) facetSum[f] += g[a]
            val ns = nb[a]
            val ks = kv[a]
            for (x in ns.indices) if (ks[x] > cover[ns[x]]) cover[ns[x]] = ks[x]
        }

        private val sortedG = g.sorted()
        private fun quantile(q: Double) = sortedG[((sortedG.size - 1) * q).toInt()]
        private val p20 = quantile(0.2)
        private val p40 = quantile(0.4)
        // Objects and close-ups are rarely what a trip is remembered by: only an exceptional one
        // competes (owner feedback). Food, and photos whose kind is unclear, need to be better
        // than the trip's typical photo. Photos the owner kept skip the floors.
        private val floorOf = mapOf("detail" to quantile(0.8), "other" to quantile(0.5), "food" to quantile(0.5))
        private val exemptIdx = (0 until m).filter { pool[it].id in exempt }.toHashSet()
        private fun floor(a: Int) = if (a in exemptIdx) Double.NEGATIVE_INFINITY else floorOf[kind[a]] ?: p20
        private fun minor(a: Int) = kind[a] in floorOf
        private val byG = compareByDescending<Int> { g[it] }.thenBy { it }

        /** Places with their members, the largest place first. */
        private val placesBySize: List<Pair<String, List<Int>>> =
            (0 until m).groupBy { loc[it] }.entries
                .sortedWith(compareByDescending<Map.Entry<String, List<Int>>> { locSize[it.key] ?: 0 }.thenBy { it.key })
                .map { it.key to it.value }

        fun solve(): Picked {
            // The owner's own Best picks come first, whatever the caps.
            forcedIdx.forEach(::take)
            seeds()
            greedy()
            val missed = misses()
            return Picked(
                chosen.mapTo(LinkedHashSet()) { pool[it].id },
                missed,
                (0 until m).associate { pool[it].id to loc[it] },
                (0 until m).associate { pool[it].id to moment[it] },
                (0 until m).associate { pool[it].id to g[it] },
                perPlace.filter { (l, n) -> n >= capOf(l) }.keys,
            )
        }

        /** Seeds, each through the strict constraints. */
        private fun seeds() {
            // 1. Every place with 15+ photos gets its best usable photo. Where the trip spent real
            //    time it is owed a photo even when the light there was poor (owner feedback).
            placesBySize
                .filter { (l, _) -> (locSize[l] ?: 0) >= 15 }
                .forEach { (_, members) ->
                    if (chosen.size >= k) return@forEach
                    if (members.any { it in chosen }) return@forEach
                    members.filter { fits(it, ::strictCap) && kind[it] != "utility" }
                        .sortedWith(compareBy<Int> { if (minor(it)) 1 else 0 }.then(byG))
                        .firstOrNull()?.let(::take)
                }
            // 2. The best owner photo at each place the owner appears, up to 35% of k.
            val ownerBudget = max(1, (0.35 * k).toInt())
            var ownerSeeds = 0
            placesBySize.forEach { (_, members) ->
                if (chosen.size >= k || ownerSeeds >= ownerBudget) return@forEach
                if (members.any { it in chosen && kind[it] == "owner" }) return@forEach
                members.filter { kind[it] == "owner" && g[it] >= p40 && fits(it, ::strictCap) }.minWithOrNull(byG)?.let {
                    take(it)
                    ownerSeeds++
                }
            }
            // 3. One group shot per day.
            (0 until m).groupBy { dayOf[it] }.toSortedMap().forEach { (_, members) ->
                if (chosen.size >= k) return@forEach
                val groups = members.filter { model.role[gi[it]] == PhotoRole.GROUP || model.role[gi[it]] == PhotoRole.OWNER_GROUP }
                if (groups.any { it in chosen }) return@forEach
                groups.filter { g[it] >= p40 && fits(it, ::strictCap) }.minWithOrNull(byG)?.let(::take)
            }
            // 4. One scene per place.
            placesBySize.forEach { (_, members) ->
                if (chosen.size >= k) return@forEach
                if (members.any { it in chosen && kind[it] == "scene" }) return@forEach
                members.filter { kind[it] == "scene" && g[it] >= p40 && fits(it, ::strictCap) }.minWithOrNull(byG)?.let(::take)
            }
        }

        /**
         * Lazy greedy: strict caps first; then, only if the budget is not met, relaxed cell caps
         * (a trip that lives in one place still gets its full share). The moment and place caps
         * never loosen: an under-filled Best is better than five picks from one spot, and the
         * runners-up there are shown as close calls.
         */
        private fun greedy() {
            val relaxedCap = { _: String -> max(2, ceil(0.3 * k).toInt()) }
            val passes = listOf<(String) -> Int>(::strictCap, relaxedCap, { Int.MAX_VALUE })
            for (cellCap in passes) {
                if (chosen.size >= k) break
                val heap = PriorityQueue<Pair<Double, Int>>(compareByDescending<Pair<Double, Int>> { it.first }.thenBy { it.second })
                for (a in 0 until m) if (g[a] >= floor(a) && fits(a, cellCap)) heap += gain(a) to a
                while (chosen.size < k && heap.isNotEmpty()) {
                    val (_, a) = heap.poll()
                    if (!fits(a, cellCap)) continue
                    val fresh = gain(a)
                    val next = heap.peek()
                    if (next == null || fresh >= next.first) take(a) else heap += fresh to a
                }
            }
        }

        /** Why each other candidate missed: the closest pick it resembles, else what stopped it. */
        private fun misses(): HashMap<Long, Miss> {
            val techIdx = (0 until m).filter { pool[it].id in technical }.toHashSet()
            val missed = HashMap<Long, Miss>(m * 2)
            for (a in 0 until m) {
                if (a in chosen) continue
                var rival = -1
                var alike = 0.0
                val ns = nb[a]
                val ks = kv[a]
                for (x in ns.indices) {
                    val b = ns[x]
                    // K = 0.55 look + at most 0.45: a pair below this cannot look alike enough to matter.
                    if (b == a || b !in chosen || ks[x] < 0.55 * SIMILAR_LOOK) continue
                    val l = look(a, b)
                    if (l > alike) { alike = l; rival = b }
                }
                val momentRival = chosen.firstOrNull { moment[it] == moment[a] }
                val cellRival = chosen.firstOrNull { cell(it) == cell(a) }
                val secondsRival = secondsRival(a)
                missed[pool[a].id] =
                    when {
                        rival >= 0 && alike >= SIMILAR_LOOK -> Miss(MissKind.SIMILAR, pool[rival].id)
                        a in techIdx -> Miss(MissKind.TECHNICAL)
                        g[a] < floor(a) -> Miss(MissKind.FLOOR, cellKind = kind[a])
                        (perPlace[loc[a]] ?: 0) >= capOf(loc[a]) ->
                            Miss(MissKind.PLACE_CAP, chosen.firstOrNull { loc[it] == loc[a] }?.let { pool[it].id }, perPlace[loc[a]] ?: 0, kind[a])
                        secondsRival != null -> Miss(MissKind.SECONDS, pool[secondsRival].id)
                        (perStop[stop[a]] ?: 0) >= stopCap ->
                            Miss(MissKind.STOP_CAP, chosen.firstOrNull { stop[it] == stop[a] }?.let { pool[it].id }, perStop[stop[a]] ?: 0)
                        momentRival != null && (perMoment[moment[a]] ?: 0) >= MOMENT_CAP ->
                            Miss(MissKind.MOMENT_CAP, pool[momentRival].id, perMoment[moment[a]] ?: 0)
                        cellRival != null && (perCell[cell(a)] ?: 0) >= strictCap(loc[a]) ->
                            Miss(MissKind.CELL_CAP, pool[cellRival].id, perCell[cell(a)] ?: 0, kind[a])
                        else -> Miss(MissKind.BUDGET, if (rival >= 0) pool[rival].id else null)
                    }
            }
            return missed
        }
    }
}
