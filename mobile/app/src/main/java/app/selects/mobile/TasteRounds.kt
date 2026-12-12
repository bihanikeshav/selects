package app.selects.mobile

import app.selects.mobile.ml.LearnedTaste
import kotlin.math.abs

/** A handful of photos from one trip, shown together: "Tap the ones you like." */
data class TasteRound(val tripKey: String, val photos: List<Photo>)

/** The owner's answer to one round: the photos they tapped; the rest were passed over. */
data class TasteAnswer(val round: TasteRound, val liked: Set<Long>)

/** What a session changed in a trip's Best: photos that moved in and out, and the new blend weight. */
data class TasteOutcome(val added: List<Photo>, val removed: List<Photo>, val answers: Int, val weight: Double)

/**
 * Picks the photos that teach the most, and turns answers and decisions into labels for
 * [LearnedTaste]. Pure: the view model supplies the trip's verdicts and signals.
 */
object TasteRounds {
    /** Photos on one screen, and screens in one session. */
    const val SIZE = 6
    const val SESSION = 8
    /** SigLIP cosine at or above which two photos are near-duplicates (nothing to learn). */
    private const val NEAR_DUPLICATE = 0.9
    /** A like is compared with this many photos that were passed over. */
    private const val AGAINST = 2
    private const val LIKE_WEIGHT = 0.75

    /** Portrait against portrait, scene against scene; other kinds only against their own. */
    private fun kindClass(kind: String) =
        when (kind) {
            "owner", "people" -> "portrait"
            "scene", "animal" -> "scene"
            else -> kind
        }

    /**
     * Up to [count] rounds from one trip. Every photo is decent (no rejects, failures, burst
     * siblings or documents) and near the Best cutoff, where an answer changes something. A round
     * holds one kind of photo, all clearly different shots, and no photo comes up twice. Photos in
     * [seen] were answered before and wait until nothing else is left.
     */
    fun pick(tripKey: String, cull: TripCull, count: Int = SESSION, size: Int = SIZE, seen: Set<Long> = emptySet()): List<TasteRound> {
        val signals = cull.signals
        val siblings = cull.stacks.flatMap { st -> st.photos.filter { it.id != st.pick.id } }.mapTo(HashSet()) { it.id }
        val sorted = cull.verdicts.map { it.photo }.distinctBy { it.id }.sortedWith(Culling.ORDER)
        val model = Selection.model(sorted, signals)
        val verdictOf = cull.verdicts.associateBy { it.photo.id }
        val bestIds = cull.best.map { it.photo.id }.toHashSet()
        val eligible =
            sorted.indices.filter { i ->
                val p = sorted[i]
                val v = verdictOf[p.id]
                v != null && v.pile != Pile.REJECTED && p.decision != "reject" && p.id !in siblings &&
                    signals[p.id]?.notATripPhoto != true && !Selection.soft(p, signals[p.id]) &&
                    Roles.kind(model.role[i], signals[p.id]) != "utility"
            }
        if (eligible.size < MIN) return emptyList()
        val cutoff = eligible.filter { sorted[it].id in bestIds && verdictOf[sorted[it].id]?.yours != true }.minOfOrNull { model.g[it] }
            ?: eligible.map { model.g[it] }.sorted()[eligible.size / 2]
        val byKind =
            eligible.sortedWith(compareBy<Int> { if (sorted[it].id in seen) 1 else 0 }.thenBy { abs(model.g[it] - cutoff) }.thenBy { it })
                .groupBy { kindClass(Roles.kind(model.role[it], signals[sorted[it].id])) }
                .values.map { it.toMutableList() }
        fun alike(a: Int, b: Int): Boolean {
            val ea = signals[sorted[a].id]?.embedding
            val eb = signals[sorted[b].id]?.embedding
            return if (ea != null && eb != null && ea.size == eb.size) Culling.cosine(ea, eb) >= NEAR_DUPLICATE
            else Culling.likeness(sorted[a], sorted[b], signals[sorted[a].id], signals[sorted[b].id]) >= 0.75
        }
        val out = ArrayList<TasteRound>()
        val served = IntArray(byKind.size)
        while (out.size < count) {
            // The kinds take turns, fullest first, so a trip of views still asks about its people.
            // A kind with enough new photos comes before one that would only repeat.
            fun fresh(k: Int) = byKind[k].count { sorted[it].id !in seen }
            val able = byKind.indices.filter { byKind[it].size >= MIN }
            val turn = (able.filter { fresh(it) >= MIN }.maxByOrNull { fresh(it) / (1.0 + served[it]) } ?: able.maxByOrNull { byKind[it].size / (1.0 + served[it]) }) ?: break
            val kind = byKind[turn]
            val round = ArrayList<Int>()
            for (i in kind) if (round.size < size && round.none { alike(it, i) }) round += i
            kind.removeAll(round.toSet())
            if (round.size < MIN) {
                kind.clear()
                continue
            }
            served[turn]++
            out += TasteRound(tripKey, round.sorted().map { sorted[it] })
        }
        return out
    }

    /** Fewer photos than this make no choice. */
    private const val MIN = 3

    /** Rounds drawn from several trips in turn (Settings: the most recent trips first). */
    fun across(trips: List<Pair<String, TripCull>>, count: Int = SESSION, seen: Set<Long> = emptySet()): List<TasteRound> {
        val per = trips.map { (key, cull) -> pick(key, cull, count, seen = seen) }.filter { it.isNotEmpty() }
        val out = ArrayList<TasteRound>()
        var i = 0
        while (out.size < count && per.any { i < it.size }) {
            per.forEach { list -> if (i < list.size && out.size < count) out += list[i] }
            i++
        }
        return out
    }

    /**
     * Answers as labels: each liked photo preferred to two that were passed over on the same screen.
     * When everything on a screen was liked, it is compared with what other screens passed over.
     */
    fun labels(answers: List<TasteAnswer>): List<LearnedTaste.Label> {
        val out = ArrayList<LearnedTaste.Label>()
        val passed = answers.flatMap { a -> a.round.photos.map { it.id }.filter { it !in a.liked } }
        var turn = 0
        for (a in answers) {
            val own = a.round.photos.map { it.id }.filter { it !in a.liked }
            val others = own.ifEmpty { passed }
            if (others.isEmpty()) continue
            for (id in a.round.photos.map { it.id }.filter { it in a.liked }) repeat(minOf(AGAINST, others.size)) { out += LearnedTaste.Label(id, others[turn++ % others.size], LIKE_WEIGHT) }
        }
        return out
    }

    /**
     * The owner's decisions in one trip as weak pairs: each photo they added to Best preferred to
     * up to three they took out of Best (or rejected), nearest in time first. Keeping a photo says
     * nothing about its looks, so it teaches nothing. Photos in [not] were taken off the taste list.
     */
    fun decisionLabels(photos: List<Photo>, marks: BestMarks, not: Set<Long> = emptySet()): List<LearnedTaste.Label> {
        val pos = photos.filter { it.id in marks.added && it.id !in not }.map { it to 0.5 }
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
