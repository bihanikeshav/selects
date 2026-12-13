package app.selects.mobile.faces

import java.util.PriorityQueue
import kotlin.math.sqrt

/**
 * A face as clustering sees it.
 *
 * - [good] faces are big, confidently detected and roughly frontal: only they shape people.
 * - [usable] is false for faces the identity model cannot read (blurry, tiny, or not a face at
 *   all): they never join anyone. Usable faces that are not good may join an established person.
 * - [photoId]: one person appears at most once per photo, so two faces of one photo never share a person.
 * - [rank]: bigger, more confident faces are placed first.
 */
data class ClusterFace(
    val id: Long,
    val personId: Long?,
    val locked: Boolean,
    val embedding: FloatArray,
    val good: Boolean,
    val photoId: Long = id,
    val usable: Boolean = true,
    val rank: Float = 1f,
)

/** An existing person. [named] people (named by the owner, or "me") are never merged automatically with each other. */
data class ClusterPerson(val id: Long, val named: Boolean)

/**
 * What changed. [assignments] face id to person id (null: no person); negative person ids are
 * new people listed in [newPeople]. [merges] are (keep, drop) pairs of existing people, applied first.
 */
data class ClusterResult(
    val assignments: Map<Long, Long?>,
    val newPeople: List<Long>,
    val merges: List<Pair<Long, Long>>,
)

/**
 * Groups face embeddings into people, preferring to split a person over mixing two.
 *
 * Built from the owner's library (12,272 faces, 30k photos), where the earlier loose grouping
 * made "people" out of blurry faces, shoes and animals, and mixed friends together:
 *
 * 1. Tight pass: good faces, biggest first, join the group whose average face is at least
 *    [TIGHT] alike, never a group that already has a face from the same photo.
 * 2. Average linkage: groups merge when their faces are on average [AVERAGE] alike (mean of all
 *    pairwise cosines, so a loose group cannot pull others in), again never across a shared photo.
 * 3. Fragments of one person (split by angle, light, sunglasses or years) merge when they are
 *    nearly as alike to each other as each is to itself, above a floor of [FRAGMENT_FLOOR].
 * 4. Groups whose faces hardly resemble each other (mean cosine below [COHESION]) are dissolved.
 * 5. Other usable faces (not good, or good but left alone or in a pair) join a person with
 *    [MIN_FACES]+ faces only at [WEAK] and a clear [MARGIN] over the next best person, or at
 *    [SIDE] when nobody else comes near ([SIDE_MARGIN]). They never change who a person looks like.
 * 6. The new groups take over the ids of the people they mostly came from, so names, "me", and
 *    P-numbers stay put. Two named people are never put together.
 *
 * Faces placed by the owner ([ClusterFace.locked]) stay where they are and anchor their person.
 */
object FaceClustering {
    /** Cosine thresholds for CavaFace (512-d, original + mirrored, L2-normalised). */
    const val TIGHT = 0.60f
    const val AVERAGE = 0.45f
    const val FRAGMENT_FLOOR = 0.36f
    const val FRAGMENT_RATIO = 0.75f
    const val COHESION = 0.45f
    const val WEAK = 0.55f
    const val MARGIN = 0.08f

    /**
     * Seen from the side, somebody looks less like themselves, but still far more like themselves
     * than like anybody else. On public photos of 150 people this named 0.07% of strangers, against
     * 0.06% for [WEAK] alone.
     */
    const val SIDE = 0.45f
    const val SIDE_MARGIN = 0.25f

    /** A face this close to the "unreadable face" direction cannot be told apart from others. */
    const val UNREADABLE = 0.30f

    /** A tiny face this like a clear one is that person, seen badly. */
    private const val SOMEBODY = 0.35f
    private const val SAMPLE = 1500

    /** A person needs this many faces to get a number (P1, P2...) and show up in People. */
    const val MIN_FACES = 3

    private class Group(val key: Int, dims: Int, val fixed: Long?) {
        val sum = FloatArray(dims)
        val members = ArrayList<ClusterFace>()
        val photos = HashSet<Long>()
        var version = 0
        private var cachedNorm = -1f

        val size get() = members.size

        val norm: Float
            get() {
                if (cachedNorm < 0f) cachedNorm = sqrt(dot(sum, sum))
                return cachedNorm
            }

        /** Mean pairwise cosine of the members. */
        val cohesion: Float
            get() = if (size < 2) 1f else (dot(sum, sum) - size) / (size.toFloat() * (size - 1))

        fun add(f: ClusterFace) {
            for (i in sum.indices) sum[i] += f.embedding[i]
            members += f
            photos += f.photoId
            cachedNorm = -1f
            version++
        }

        fun absorb(other: Group) {
            for (i in sum.indices) sum[i] += other.sum[i]
            members += other.members
            photos += other.photos
            other.members.clear()
            other.photos.clear()
            cachedNorm = -1f
            version++
            other.version++
        }

        fun similarity(e: FloatArray): Float = if (norm == 0f) -2f else dot(sum, e) / norm

        fun average(other: Group): Float = dot(sum, other.sum) / (size.toFloat() * other.size)
    }

    fun cluster(
        faces: List<ClusterFace>,
        people: List<ClusterPerson>,
        refine: Boolean = true,
    ): ClusterResult {
        if (faces.isEmpty()) return ClusterResult(emptyMap(), emptyList(), emptyList())
        return if (refine) full(faces, people) else incremental(faces, people)
    }

    /**
     * While photos are still being read: new good faces join an existing person they clearly
     * match. People are only formed or reshaped by the full pass.
     */
    private fun incremental(faces: List<ClusterFace>, people: List<ClusterPerson>): ClusterResult {
        val dims = faces.first().embedding.size
        val known = people.map { it.id }.toHashSet()
        val groups = HashMap<Long, Group>()
        for (f in faces) {
            val p = f.personId ?: continue
            if (p !in known || !(f.good || f.locked)) continue
            groups.getOrPut(p) { Group(groups.size, dims, p) }.add(f)
        }
        val photosOf = HashMap<Long, HashSet<Long>>()
        for (f in faces) f.personId?.let { photosOf.getOrPut(it) { HashSet() } += f.photoId }
        val list = groups.entries.filter { it.value.size >= MIN_FACES }
        val assignments = HashMap<Long, Long?>()
        for (f in faces) {
            if (f.locked || f.personId != null || !f.good || !f.usable) continue
            var best: Long? = null
            var bestSim = -2f
            var second = -2f
            for ((id, g) in list) {
                val s = g.similarity(f.embedding)
                if (s > bestSim) {
                    second = bestSim
                    bestSim = s
                    best = id
                } else if (s > second) second = s
            }
            if (best != null && bestSim >= TIGHT && bestSim - second >= MARGIN && f.photoId !in photosOf.getValue(best)) {
                assignments[f.id] = best
                photosOf.getValue(best) += f.photoId
            }
        }
        return ClusterResult(assignments, emptyList(), emptyList())
    }

    private fun full(faces: List<ClusterFace>, people: List<ClusterPerson>): ClusterResult {
        val dims = faces.first().embedding.size
        val named = people.filter { it.named }.map { it.id }.toHashSet()
        val known = people.map { it.id }.toHashSet()
        val groups = ArrayList<Group>()
        fun newGroup(fixed: Long?) = Group(groups.size, dims, fixed).also { groups += it }

        // Owner-placed faces anchor their person.
        val anchors = HashMap<Long, Group>()
        for (f in faces) if (f.locked && f.personId != null) anchors.getOrPut(f.personId) { newGroup(f.personId) }.add(f)

        // Named people a group mostly came from; two of them never share a group.
        fun namedOwner(g: Group): Long? {
            g.fixed?.let { return if (it in named) it else null }
            if (named.isEmpty()) return null
            val counts = HashMap<Long, Int>()
            for (m in g.members) m.personId?.takeIf { it in named }?.let { counts[it] = (counts[it] ?: 0) + 1 }
            val top = counts.maxByOrNull { it.value } ?: return null
            return if (top.value * 2 >= g.size) top.key else null
        }

        fun conflict(a: Group, b: Group): Boolean {
            if (a.fixed != null && b.fixed != null && a.fixed != b.fixed) return true
            val (small, big) = if (a.photos.size <= b.photos.size) a to b else b to a
            if (small.photos.any { it in big.photos }) return true
            val na = namedOwner(a)
            val nb = namedOwner(b)
            return na != null && nb != null && na != nb
        }

        // 1. Tight pass.
        val order = faces.filter { it.good && it.usable && !it.locked }.sortedByDescending { it.rank }
        val top = IntArray(3)
        val topSim = FloatArray(3)
        for (f in order) {
            top.fill(-1)
            topSim.fill(-2f)
            for (g in groups) {
                if (g.size == 0) continue
                val s = g.similarity(f.embedding)
                if (s < TIGHT || s <= topSim[2]) continue
                var k = 2
                while (k > 0 && s > topSim[k - 1]) {
                    topSim[k] = topSim[k - 1]
                    top[k] = top[k - 1]
                    k--
                }
                topSim[k] = s
                top[k] = g.key
            }
            val mine = f.personId?.takeIf { it in named }
            val home =
                top.firstOrNull {
                    it >= 0 && f.photoId !in groups[it].photos && (mine == null || namedOwner(groups[it]).let { o -> o == null || o == mine })
                }
            if (home != null) groups[home].add(f) else newGroup(null).add(f)
        }

        // 2. Average linkage, best pair first; stale pairs are skipped by version.
        data class Pair2(val sim: Float, val a: Int, val b: Int, val va: Int, val vb: Int)
        val queue = PriorityQueue<Pair2>(compareByDescending { it.sim })
        for (i in groups.indices) for (j in i + 1 until groups.size) {
            val s = groups[i].average(groups[j])
            if (s >= AVERAGE) queue += Pair2(s, i, j, groups[i].version, groups[j].version)
        }
        while (queue.isNotEmpty()) {
            val p = queue.poll()!!
            val a = groups[p.a]
            val b = groups[p.b]
            if (a.version != p.va || b.version != p.vb || a.size == 0 || b.size == 0) continue
            if (conflict(a, b)) continue
            val (keep, drop) = order(a, b)
            keep.absorb(drop)
            for (g in groups) {
                if (g === keep || g.size == 0) continue
                val s = keep.average(g)
                if (s >= AVERAGE) queue += Pair2(s, keep.key, g.key, keep.version, g.version)
            }
        }

        // An odd face the owner gave to someone anchors that person, but hardly looks like the rest
        // of them: the group they mostly are joins it, or it would be taken for somebody new.
        for ((p, anchor) in anchors) {
            val rest =
                groups.filter { g -> g.fixed == null && g.size > 0 && g.members.count { it.personId == p } * 2 >= g.size }
                    .maxWithOrNull(compareBy<Group> { it.size }.thenByDescending { it.key }) ?: continue
            val twice = rest.members.filter { it.photoId in anchor.photos }
            if (twice.isEmpty()) anchor.absorb(rest)
            else {
                // In a photo where the owner pointed them out, the other face is somebody else.
                rest.members.filter { it !in twice }.forEach(anchor::add)
                rest.members.clear()
                rest.photos.clear()
                rest.version++
                twice.forEach { newGroup(null).add(it) }
            }
        }

        // 3. Fragments of one person.
        while (true) {
            val live = groups.filter { it.size >= MIN_FACES }
            var best: kotlin.Pair<Group, Group>? = null
            var bestRatio = FRAGMENT_RATIO
            for (i in live.indices) for (j in i + 1 until live.size) {
                val a = live[i]
                val b = live[j]
                val s = a.average(b)
                if (s < FRAGMENT_FLOOR) continue
                val ratio = s / sqrt(maxOf(a.cohesion, 1e-3f) * maxOf(b.cohesion, 1e-3f))
                if (ratio >= bestRatio && !conflict(a, b)) {
                    bestRatio = ratio
                    best = a to b
                }
            }
            val (a, b) = best ?: break
            val (keep, drop) = order(a, b)
            keep.absorb(drop)
        }

        // 4. Loose groups are not people.
        for (g in groups) if (g.fixed == null && g.size >= 2 && g.cohesion < COHESION) {
            g.members.clear()
            g.photos.clear()
        }

        // 5. Weak faces, and good ones left on their own or in a pair, join established people.
        val established = groups.filter { it.size >= MIN_FACES || (it.fixed != null && it.size > 0) }
        // A stray that joins nobody stays on its own: a stranger, counted but not shown.
        val strays = HashMap<Long, Group>()
        for (g in groups) if (g.fixed == null && g.size in 1 until MIN_FACES) g.members.forEach { strays[it.id] = g }
        val weakOf = HashMap<Long, Group>()
        for (f in faces) {
            if (f.locked || !f.usable || (f.good && f.id !in strays)) continue
            var best: Group? = null
            var bestSim = -2f
            var second = -2f
            for (g in established) {
                val s = g.similarity(f.embedding)
                if (s > bestSim) {
                    second = bestSim
                    bestSim = s
                    best = g
                } else if (s > second) second = s
            }
            val sure = bestSim >= WEAK && bestSim - second >= MARGIN || bestSim >= SIDE && bestSim - second >= SIDE_MARGIN
            if (best != null && sure && f.photoId !in best.photos) {
                weakOf[f.id] = best
                best.photos += f.photoId
                strays[f.id]?.members?.removeAll { it.id == f.id }
            }
        }

        // 6. Groups take the ids of the people they mostly came from.
        val live = groups.filter { it.size > 0 }
        val idOf = HashMap<Group, Long>()
        val taken = HashSet<Long>()
        for (g in live) g.fixed?.let {
            idOf[g] = it
            taken += it
        }
        val candidates = ArrayList<Triple<Int, Group, Long>>()
        for (g in live) {
            if (g in idOf) continue
            val counts = HashMap<Long, Int>()
            for (m in g.members) m.personId?.takeIf { it in known }?.let { counts[it] = (counts[it] ?: 0) + 1 }
            for ((p, n) in counts) if (n * 3 >= g.size) candidates += Triple(n, g, p)
        }
        candidates.sortWith(
            compareByDescending<Triple<Int, Group, Long>> { it.first }.thenByDescending { it.third in named }.thenBy { it.second.key }
        )
        for ((_, g, p) in candidates) {
            if (g in idOf || p in taken) continue
            idOf[g] = p
            taken += p
        }
        var nextNew = -1L
        val newPeople = ArrayList<Long>()
        for (g in live) if (g !in idOf) {
            idOf[g] = nextNew
            newPeople += nextNew
            nextNew--
        }

        val target = HashMap<Long, Long?>()
        for (g in live) for (m in g.members) target[m.id] = idOf.getValue(g)
        for ((face, g) in weakOf) target[face] = idOf.getValue(g)

        // People whose faces mostly went to someone else's group are merged into it, so a name
        // or "me" follows the faces. Two named people are never merged.
        val merges = ArrayList<kotlin.Pair<Long, Long>>()
        val before = faces.filter { it.personId != null && it.personId in known }.groupBy { it.personId!! }
        for ((p, list) in before) {
            if (p in taken) continue
            val counts = list.mapNotNull { target[it.id] }.filter { it > 0 }.groupingBy { it }.eachCount()
            val (q, n) = counts.maxByOrNull { it.value } ?: continue
            if (n * 2 < list.size) continue
            if (p in named && q in named) continue
            merges += q to p
        }

        val assignments = HashMap<Long, Long?>()
        for (f in faces) {
            if (f.locked) continue
            val to = target[f.id]
            if (to != f.personId) assignments[f.id] = to
        }
        val used = assignments.values.filterNotNull().toHashSet()
        return ClusterResult(assignments, newPeople.filter { it in used }, merges)
    }

    /** The group to keep when two merge: the anchored one, else the bigger one. */
    private fun order(a: Group, b: Group): kotlin.Pair<Group, Group> =
        when {
            a.fixed != null -> a to b
            b.fixed != null -> b to a
            b.size > a.size -> b to a
            else -> a to b
        }

    /**
     * The direction unreadable faces share: the mean of the faces the detector was least sure of
     * or that were tiny. Faces close to it carry no identity (blur, back of a head, a shoe).
     * Null when there are too few such faces to tell.
     *
     * Whoever is in most photos is also most of the tiny faces. Their average looked like that
     * person, and their clear faces were taken for unreadable ones. So a tiny face that resembles
     * one of the [clear] faces is somebody, and is left out.
     */
    fun unreadableDirection(tiny: List<FloatArray>, clear: List<FloatArray> = emptyList()): FloatArray? {
        fun some(list: List<FloatArray>) = if (list.size <= SAMPLE) list else List(SAMPLE) { list[(it.toLong() * list.size / SAMPLE).toInt()] }
        val known = some(clear)
        val embeddings = some(tiny).filter { e -> known.none { it.size == e.size && dot(it, e) >= SOMEBODY } }
        if (embeddings.size < 20) return null
        val sum = FloatArray(embeddings.first().size)
        for (e in embeddings) for (i in sum.indices) sum[i] += e[i]
        return unit(sum)
    }

    /** Centroid of each person's good (or owner-placed) faces. */
    fun centroids(faces: List<ClusterFace>): Map<Long, FloatArray> =
        faces
            .filter { it.personId != null && (it.good || it.locked) }
            .groupBy { it.personId!! }
            .mapValues { (_, list) ->
                val sum = FloatArray(list.first().embedding.size)
                list.forEach { f -> for (i in sum.indices) sum[i] += f.embedding[i] }
                unit(sum)
            }

    fun dot(a: FloatArray, b: FloatArray): Float {
        var d = 0f
        for (i in a.indices) d += a[i] * b[i]
        return d
    }

    fun unit(v: FloatArray): FloatArray {
        var n = 0f
        for (x in v) n += x * x
        val s = if (n > 0f) 1f / sqrt(n) else 0f
        for (i in v.indices) v[i] *= s
        return v
    }
}
