package app.selects.mobile

import app.selects.mobile.ml.LearnedTaste
import java.time.ZoneId
import kotlin.math.abs

/** Two photos from one trip, shown side by side: "Which do you like more?" */
data class TastePair(val tripKey: String, val left: Photo, val right: Photo)

/** One answer. [choice]: the preferred photo's id, or null with [both] / [neither]; skipped pairs are not answers. */
data class TasteAnswer(val pair: TastePair, val choice: Long?, val both: Boolean = false, val neither: Boolean = false)

/** What a session changed in a trip's Best: photos that moved in and out, and the new blend weight. */
data class TasteOutcome(val added: List<Photo>, val removed: List<Photo>, val answers: Int, val weight: Double)

/**
 * Picks the pairs that teach the most, and turns answers and decisions into labels for
 * [LearnedTaste]. Pure: the view model supplies the trip's verdicts and signals.
 */
object TastePairs {
    const val SESSION = 20
    private const val BAND = 60
    /** SigLIP cosine at or above which two photos are near-duplicates (nothing to learn). */
    private const val NEAR_DUPLICATE = 0.9
    private const val APART_MS = 2 * 3_600_000L

    /** Portrait against portrait, scene against scene; other kinds only against their own. */
    private fun kindClass(kind: String) =
        when (kind) {
            "owner", "people" -> "portrait"
            "scene", "animal" -> "scene"
            else -> kind
        }

    /**
     * Up to [count] pairs from one trip. Both photos are decent (no rejects, failures, burst
     * siblings or documents), near the Best cutoff, of the same kind, from different places (or
     * hours apart at a one-place trip) and clearly different shots. Pairs that straddle the cutoff
     * come first, then pairs the current learned model ([learned]) is least sure about. Each photo
     * appears at most once while there are enough candidates.
     */
    fun pick(
        tripKey: String,
        cull: TripCull,
        count: Int = SESSION,
        zone: ZoneId = ZoneId.systemDefault(),
        learned: ((Long) -> Double?)? = null,
    ): List<TastePair> {
        val signals = cull.signals
        val siblings = cull.stacks.flatMap { st -> st.photos.filter { it.id != st.pick.id } }.mapTo(HashSet()) { it.id }
        val sorted = cull.verdicts.map { it.photo }.distinctBy { it.id }.sortedWith(Culling.ORDER)
        if (sorted.size < 4) return emptyList()
        val model = Selection.model(sorted, signals)
        val loc = Selection.locations(sorted, zone)
        val verdictOf = cull.verdicts.associateBy { it.photo.id }
        val bestIds = cull.best.map { it.photo.id }.toHashSet()
        val eligible =
            sorted.indices.filter { i ->
                val p = sorted[i]
                val v = verdictOf[p.id]
                v != null && v.pile != Pile.REJECTED && p.decision != "reject" && p.id !in siblings &&
                    signals[p.id]?.notATripPhoto != true && model.t[i] >= 0.25 &&
                    Roles.kind(model.role[i], signals[p.id]) != "utility"
            }
        if (eligible.size < 2) return emptyList()
        val cutoff = eligible.filter { sorted[it].id in bestIds && verdictOf[sorted[it].id]?.yours != true }.minOfOrNull { model.g[it] }
            ?: eligible.map { model.g[it] }.sorted()[eligible.size / 2]
        val band = eligible.sortedBy { abs(model.g[it] - cutoff) }.take(BAND)
        val onePlace = band.map { loc[it] }.distinct().size == 1
        class Cand(val a: Int, val b: Int, val score: Double)
        val cands = ArrayList<Cand>()
        for (x in band.indices) for (y in x + 1 until band.size) {
            val a = band[x]
            val b = band[y]
            val pa = sorted[a]
            val pb = sorted[b]
            if (kindClass(Roles.kind(model.role[a], signals[pa.id])) != kindClass(Roles.kind(model.role[b], signals[pb.id]))) continue
            if (onePlace) {
                if (pa.taken <= 0 || pb.taken <= 0 || abs(pa.taken - pb.taken) < APART_MS) continue
            } else if (loc[a] == loc[b]) continue
            val ea = signals[pa.id]?.embedding
            val eb = signals[pb.id]?.embedding
            val alike = if (ea != null && eb != null && ea.size == eb.size) Culling.cosine(ea, eb) >= NEAR_DUPLICATE else Culling.likeness(pa, pb, signals[pa.id], signals[pb.id]) >= 0.75
            if (alike) continue
            var score = -(abs(model.g[a] - cutoff) + abs(model.g[b] - cutoff))
            if ((pa.id in bestIds) != (pb.id in bestIds)) score += 0.15
            if (learned != null) {
                val la = learned(pa.id)
                val lb = learned(pb.id)
                if (la != null && lb != null) score -= 0.05 * abs(la - lb)
            }
            cands += Cand(a, b, score)
        }
        cands.sortWith(compareByDescending<Cand> { it.score }.thenBy { it.a }.thenBy { it.b })
        val out = ArrayList<TastePair>()
        val used = HashMap<Int, Int>()
        for (limit in 1..2) {
            for (c in cands) {
                if (out.size >= count) break
                if ((used[c.a] ?: 0) >= limit || (used[c.b] ?: 0) >= limit) continue
                if (out.any { (it.left.id == sorted[c.a].id && it.right.id == sorted[c.b].id) || (it.left.id == sorted[c.b].id && it.right.id == sorted[c.a].id) }) continue
                used.merge(c.a, 1, Int::plus)
                used.merge(c.b, 1, Int::plus)
                // Alternate sides so Best is not always on one side.
                out += if (out.size % 2 == 0) TastePair(tripKey, sorted[c.a], sorted[c.b]) else TastePair(tripKey, sorted[c.b], sorted[c.a])
            }
            if (out.size >= count) break
        }
        return out
    }

    /** Pairs drawn from several trips in turn (Settings: the most recent trips first). */
    fun across(trips: List<Pair<String, TripCull>>, count: Int = SESSION, learned: ((Long) -> Double?)? = null): List<TastePair> {
        val per = trips.map { (key, cull) -> pick(key, cull, count, learned = learned) }.filter { it.isNotEmpty() }
        val out = ArrayList<TastePair>()
        var i = 0
        while (out.size < count && per.any { i < it.size }) {
            per.forEach { list -> if (i < list.size && out.size < count) out += list[i] }
            i++
        }
        return out
    }

    /** Answers as labels: a choice is a full label, "Both" a tie, "Neither" a weaker tie. */
    fun labels(answers: List<TasteAnswer>): List<LearnedTaste.Label> =
        answers.mapNotNull { a ->
            val l = a.pair.left.id
            val r = a.pair.right.id
            when {
                a.choice == l -> LearnedTaste.Label(l, r)
                a.choice == r -> LearnedTaste.Label(r, l)
                a.both -> LearnedTaste.Label(l, r, 0.5, tie = true)
                a.neither -> LearnedTaste.Label(l, r, 0.25, tie = true)
                else -> null
            }
        }

    /**
     * The owner's decisions in one trip as weak pairs: each photo they added to Best (or kept)
     * preferred to up to three they took out of Best (or rejected), nearest in time first.
     */
    fun decisionLabels(photos: List<Photo>, marks: BestMarks): List<LearnedTaste.Label> {
        val pos = photos.mapNotNull { p ->
            when {
                p.id in marks.added -> p to 0.5
                p.decision == "keep" -> p to 0.25
                else -> null
            }
        }
        val neg = photos.mapNotNull { p ->
            when {
                p.id in marks.removed -> p to 0.5
                p.decision == "reject" -> p to 0.25
                else -> null
            }
        }
        if (pos.isEmpty() || neg.isEmpty()) return emptyList()
        return pos.flatMap { (p, wp) ->
            neg.filter { it.first.id != p.id }.sortedBy { abs(it.first.taken - p.taken) }.take(3).map { (q, wq) ->
                LearnedTaste.Label(p.id, q.id, (wp + wq) / 2)
            }
        }
    }

    /** Best before and after, as photos that moved in and out. */
    fun outcome(before: TripCull?, after: TripCull?, answers: Int, weight: Double): TasteOutcome {
        val was = before?.best.orEmpty().map { it.photo }
        val now = after?.best.orEmpty().map { it.photo }
        val wasIds = was.mapTo(HashSet()) { it.id }
        val nowIds = now.mapTo(HashSet()) { it.id }
        return TasteOutcome(now.filter { it.id !in wasIds }, was.filter { it.id !in nowIds }, answers, weight)
    }
}
