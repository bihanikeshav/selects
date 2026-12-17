package app.selects.mobile.cull

import app.selects.mobile.util.dot
import app.selects.mobile.ml.LearnedTaste
import kotlin.math.abs
import app.selects.mobile.db.Photo
import app.selects.mobile.library.TripCull

/** A handful of photos from one trip, shown together: "Tap the ones you like." */
data class TasteRound(val tripKey: String, val photos: List<Photo>, val title: String = "")

/** The owner's answer to one round: the photos they tapped; the rest were passed over. */
data class TasteAnswer(val round: TasteRound, val liked: Set<Long>)

/** What a session changed in one trip's Best. */
data class TasteChange(val title: String, val added: List<Photo>, val removed: List<Photo>)

/** What a session changed, in every trip, and how well the app knows the owner's taste by now. */
data class TasteOutcome(val changes: List<TasteChange>, val answers: Int, val weight: Double, val proof: LearnedTaste.Proof? = null) {
    val swapped: Int
        get() = changes.sumOf { maxOf(it.added.size, it.removed.size) }
}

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
     * siblings or documents). A round mixes photos near the Best cutoff, where an answer changes
     * something, with clearly stronger and weaker ones: all alike in rank, they would teach little. It
     * holds one kind of photo, all clearly different shots, and no photo comes up twice. Photos in
     * [seen] were answered before and wait until nothing else is left.
     */
    fun pick(tripKey: String, cull: TripCull, count: Int = SESSION, size: Int = SIZE, seen: Set<Long> = emptySet()): List<TasteRound> {
        val signals = cull.signals
        val siblings = cull.stacks.flatMap { st -> st.photos.filter { it.id != st.pick.id } }.mapTo(HashSet()) { it.id }
        val sorted = cull.verdicts.map { it.photo }.distinctBy { it.id }.sortedWith(Photo.BY_TIME)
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
        fun mixed(list: List<Int>): List<Int> {
            val near = list.sortedWith(compareBy<Int> { abs(model.g[it] - cutoff) }.thenBy { it })
            val top = list.sortedWith(compareByDescending<Int> { model.g[it] }.thenBy { it })
            return (near.indices).flatMap { listOf(near[it], top[it], top[top.size - 1 - it]) }.distinct()
        }
        val byKind =
            eligible.groupBy { sorted[it].id in seen }.toSortedMap().values.flatMap(::mixed)
                .groupBy { kindClass(Roles.kind(model.role[it], signals[sorted[it].id])) }
                .values.map { it.toMutableList() }
        fun alike(a: Int, b: Int): Boolean {
            val ea = signals[sorted[a].id]?.embedding
            val eb = signals[sorted[b].id]?.embedding
            return if (ea != null && eb != null && ea.size == eb.size) dot(ea, eb) >= NEAR_DUPLICATE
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

    /**
     * Rounds from as many trips as there are screens. Trips the owner was never asked about come
     * first, then those asked about least; among equals they are spread over the years rather than
     * taken from the newest. A trip with too little to choose from leaves its place to the next.
     */
    fun across(trips: List<Pair<String, TripCull>>, count: Int = SESSION, seen: Set<Long> = emptySet()): List<TasteRound> {
        val byTime = trips.sortedBy { (_, c) -> c.verdicts.maxOfOrNull { it.photo.taken } ?: 0L }
        fun asked(c: TripCull) = c.verdicts.count { it.photo.id in seen }
        val order = byTime.indices.sortedWith(compareBy<Int> { asked(byTime[it].second) }.thenBy { Integer.reverse(it).toUInt() }.thenBy { it })
        val rounds = HashMap<Int, List<TasteRound>>()
        val out = ArrayList<TasteRound>()
        var turn = 0
        while (out.size < count) {
            var any = false
            for (i in order) {
                if (out.size >= count) break
                val list = rounds.getOrPut(i) { byTime[i].let { (key, c) -> pick(key, c, count, seen = seen) } }
                if (turn < list.size) {
                    out += list[turn]
                    any = true
                }
            }
            if (!any) break
            turn++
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
            for (id in a.round.photos.map { it.id }.filter { it in a.liked }) repeat(minOf(AGAINST, others.size)) { out += LearnedTaste.Label(id, others[turn++ % others.size], LIKE_WEIGHT, screen = a.round.photos.minOf { it.id }) }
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

    /** Best before and after, as photos that moved in and out; null when nothing did. */
    fun change(title: String, before: TripCull?, after: TripCull?): TasteChange? {
        val was = before?.best.orEmpty().map { it.photo }
        val now = after?.best.orEmpty().map { it.photo }
        val wasIds = was.mapTo(HashSet()) { it.id }
        val nowIds = now.mapTo(HashSet()) { it.id }
        return TasteChange(title, now.filter { it.id !in wasIds }, was.filter { it.id !in nowIds }).takeIf { it.added.isNotEmpty() || it.removed.isNotEmpty() }
    }
}
