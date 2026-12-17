package app.selects.mobile.story

import app.selects.mobile.util.dot
import app.selects.mobile.util.distanceKm
import app.selects.mobile.util.epochDay
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import app.selects.mobile.db.Photo
import app.selects.mobile.cull.Culling
import app.selects.mobile.cull.PhotoRole
import app.selects.mobile.cull.PhotoSignals
import app.selects.mobile.cull.Pile
import app.selects.mobile.cull.Roles
import app.selects.mobile.cull.Selection
import app.selects.mobile.cull.Verdict
import app.selects.mobile.cleanup.Cleanup

/** What a story photo contributes. Without face signals only VIEW and MOMENT are used. */
enum class Role { VIEW, PEOPLE, DETAIL, MOMENT }

data class StoryPick(val photo: Photo, val caption: String, val role: Role)

/**
 * Picks 2 to 20 photos that tell a whole trip, for a carousel post.
 *
 * The trip is split into moments (a day at a place). Every place gets a photo before any place
 * gets a second, so a day with only weak photos still appears through its best one. Within a
 * moment, picks prefer a different role (the view, the people) over a second similar shot, and
 * across the story no two picks look alike. The cover is the single strongest image; the rest
 * follow the trip in order. Same input, same story.
 *
 * Whose story (selection v2): the owner, the owner with others, groups and scenes. Food and
 * details make up at most 10%. A photo of one friend alone is left out unless that friend is in
 * `include`; any photo with someone in `exclude` is dropped. When the trip has them, at least half
 * the people photos include the owner.
 */
object StoryPicker {
    private const val MIN = 2
    private const val MAX = 20
    private const val HOUR = 3_600_000L
    /** Photos without GPS inherit the last place for this long; past it a new stretch starts. */
    private const val INHERIT_MS = 3 * HOUR
    /** Fallback location clusters when no place name is available. */
    private const val CLUSTER_KM = 5.0
    /** Only the strongest photos of a moment (plus the best of each role) are compared. */
    private const val SHORTLIST = 40
    private const val MINOR_MIN = 4
    private const val MINOR_SHARE = 0.02
    /** Looks percentile a story photo must reach (see [pick]). */
    private const val FLOOR = 0.7
    private const val TWIN = 0.92
    private const val TWIN_MS = 20 * 60_000L

    private class Segment(val day: Int, val key: String, val photos: MutableList<Photo>) {
        val mid: Long
            get() = (photos.first().taken + photos.last().taken) / 2
    }

    fun pick(
        photos: List<Photo>,
        count: Int,
        signals: Map<Long, PhotoSignals> = emptyMap(),
        verdicts: List<Verdict>? = null,
        placeOf: (Photo) -> String? = { null },
        tripStart: Long? = null,
        zone: ZoneId = ZoneId.systemDefault(),
        include: Set<Long> = emptySet(),
        exclude: Set<Long> = emptySet(),
    ): List<StoryPick> {
        val unique = photos.distinctBy { it.id }
        if (unique.isEmpty()) return emptyList()
        val photoRole = HashMap<Long, PhotoRole>(unique.size * 2)
        val ids = HashMap<Long, Set<Long>>(unique.size * 2)
        unique.forEach { p ->
            photoRole[p.id] = Roles.role(signals[p.id])
            ids[p.id] = Roles.personIds(signals[p.id])
        }
        fun invited(p: Photo) = ids[p.id].orEmpty().any { it in include }
        val judged = (verdicts ?: Culling.cull(unique, signals, zone = zone)).associateBy { it.photo.id }
        val sorted = unique.sortedWith(Photo.BY_TIME)
        val rel = relevance(sorted, signals, judged, photoRole, ::invited)
        fun relOf(p: Photo) = rel[p.id] ?: 0.0
        val byRel = compareByDescending<Photo> { relOf(it) }.thenBy { it.id }

        val wanted = count.coerceIn(MIN, MAX)
        val pool = buildPool(sorted, signals, judged, photoRole, { p -> ids[p.id].orEmpty().none { it in exclude } }, ::invited, byRel, wanted) ?: return emptyList()
        val n = wanted.coerceAtMost(pool.size)

        val start = tripStart ?: pool.firstOrNull { it.taken > 0 }?.taken ?: 0L
        val startDay = epochDay(start, zone)
        fun dayOf(p: Photo): Int =
            if (p.taken <= 0) 1 else (epochDay(p.taken, zone) - startDay + 1).toInt().coerceAtLeast(1)
        val labels = HashMap<Long, String?>(pool.size * 2)
        pool.forEach { labels[it.id] = placeOf(it)?.takeIf { l -> l.isNotBlank() } }

        val segments = segment(pool, labels, ::dayOf)
        val roles = roles(pool, signals)
        val alloc = allocate(segments, n, roles, ::relOf)

        val segmentOf = HashMap<Long, Segment>()
        val picks = assign(segments, alloc, n, roles, photoRole, signals, byRel, ::relOf, segmentOf)

        ensureOwner(picks, pool, n, signals, segments, segmentOf, ::relOf)
        ownerShare(picks, pool, photoRole, signals, segmentOf, segments, ::relOf)

        val aesthetic = Culling.aestheticRanks(pool, signals)
        val cover =
            picks.maxWithOrNull(
                compareBy<Photo> { (aesthetic[it.id] ?: relOf(it)) + (if (roles[it.id] == Role.VIEW) 0.05 else 0.0) - if (Selection.soft(it, signals[it.id])) 1.0 else 0.0 }
                    .thenByDescending { it.id }
            )
        val ordered = listOfNotNull(cover) + picks.filter { it != cover }.sortedWith(Photo.BY_TIME)
        return ordered.map { p -> StoryPick(p, caption(p, segmentOf[p.id], labels, dayOf(p)), roles[p.id] ?: Role.MOMENT) }
    }

    /** How much each photo belongs in a story: its score, its verdict, the owner in it, its role, people asked for. */
    private fun relevance(
        sorted: List<Photo>,
        signals: Map<Long, PhotoSignals>,
        judged: Map<Long, Verdict>,
        photoRole: Map<Long, PhotoRole>,
        invited: (Photo) -> Boolean,
    ): HashMap<Long, Double> {
        val score = Culling.scores(sorted, signals)
        val rel = HashMap<Long, Double>(sorted.size * 2)
        for (p in sorted) {
            val s = signals[p.id]
            var value = score[p.id] ?: 0.0
            value += when (judged[p.id]?.pile) {
                Pile.BEST -> 0.10
                Pile.REVIEW -> -0.05
                else -> 0.0
            }
            if (s?.hasMe == true && s.myEyesClosed != true) value += 0.05
            value += when (photoRole[p.id]) {
                PhotoRole.OWNER, PhotoRole.OWNER_GROUP, PhotoRole.GROUP -> 0.03
                PhotoRole.FOOD, PhotoRole.DETAIL -> -0.05
                else -> 0.0
            }
            if (invited(p)) value += 0.1
            rel[p.id] = value
        }
        return rel
    }

    /**
     * The photos a story may hold, in trip order; null when there are none. [allowed]: no one the
     * owner left out.
     */
    private fun buildPool(
        sorted: List<Photo>,
        signals: Map<Long, PhotoSignals>,
        judged: Map<Long, Verdict>,
        photoRole: Map<Long, PhotoRole>,
        allowed: (Photo) -> Boolean,
        invited: (Photo) -> Boolean,
        byRel: Comparator<Photo>,
        wanted: Int,
    ): ArrayList<Photo>? {
        // Pool: no rejects, no graphics, no one the owner left out, no friend alone unless asked
        // for, one photo per burst.
        val allowedPhotos = sorted.filter(allowed)
        val alive =
            allowedPhotos
                .filter { judged[it.id]?.pile != Pile.REJECTED && !Cleanup.graphic(it) && signals[it.id]?.notATripPhoto != true }
                .filter { photoRole[it.id] != PhotoRole.FRIEND || invited(it) }
                .ifEmpty { allowedPhotos.filter { !Cleanup.graphic(it) } }
                .ifEmpty { allowedPhotos }
        if (alive.isEmpty()) return null
        val burstPicks = Culling.bursts(alive, signals).map { g -> g.sortedWith(byRel).first() }.sortedWith(Photo.BY_TIME)
        // Quality floor: only the trip's better-looking photos (top 30%, lowered only if too few)
        // can be in the story. A stretch of the trip with nothing good drops out rather than
        // giving the story a weak photo just to cover it.
        val look = Culling.aestheticRanks(alive, signals)
        val floored =
            if (look.isEmpty()) burstPicks
            else {
                var cut = FLOOR
                // The owner's own photos and people asked for skip the floor: a story should have them.
                fun mine(p: Photo) = photoRole[p.id] == PhotoRole.OWNER || photoRole[p.id] == PhotoRole.OWNER_GROUP || signals[p.id]?.hasMe == true
                fun above(c: Double) = burstPicks.filter { (look[it.id] ?: 1.0) >= c || invited(it) || mine(it) }
                // Food and details are capped later, so only the rest count towards "enough".
                fun enough(list: List<Photo>) = list.count { photoRole[it.id] != PhotoRole.FOOD && photoRole[it.id] != PhotoRole.DETAIL } >= wanted * 2
                var good = above(cut)
                while (!enough(good) && cut > 0.0) {
                    cut -= 0.1
                    good = above(cut)
                }
                good
            }
        // Near-identical frames outside a burst (the same view a minute apart) count once: the best.
        // Frames with different people in them are different photos, however alike they look.
        val pool = ArrayList<Photo>()
        for (p in floored.sortedWith(byRel)) {
            val e = signals[p.id]?.embedding
            val twin =
                e != null && pool.any { q ->
                    val f = signals[q.id]?.embedding
                    f != null && kotlin.math.abs(p.taken - q.taken) <= TWIN_MS && dot(e, f) >= TWIN &&
                        Selection.samePeople(signals[p.id], signals[q.id])
                }
            if (!twin) pool += p
        }
        pool.sortWith(Photo.BY_TIME)
        return pool
    }

    /**
     * Each moment's share of [alloc], filled one at a time with the photo that adds most next to
     * what is chosen. Food and details: at most 10% of the story (while anything else is left).
     */
    private fun assign(
        segments: List<Segment>,
        alloc: IntArray,
        n: Int,
        roles: Map<Long, Role>,
        photoRole: Map<Long, PhotoRole>,
        signals: Map<Long, PhotoSignals>,
        byRel: Comparator<Photo>,
        relOf: (Photo) -> Double,
        segmentOf: HashMap<Long, Segment>,
    ): MutableList<Photo> {
        val picks = mutableListOf<Photo>()
        val minorCap = maxOf(1, (n * 0.1).toInt())
        fun minor(p: Photo) = photoRole[p.id] == PhotoRole.FOOD || photoRole[p.id] == PhotoRole.DETAIL
        var minors = 0
        segments.forEachIndexed { i, seg ->
            val k = alloc[i]
            if (k == 0) return@forEachIndexed
            val shortlist = LinkedHashSet(seg.photos.sortedWith(byRel).take(SHORTLIST))
            Role.entries.forEach { r -> seg.photos.filter { roles[it.id] == r }.minWithOrNull(byRel)?.let(shortlist::add) }
            val mine = mutableListOf<Photo>()
            repeat(k) {
                val open = shortlist.filter { it !in mine && it !in picks }
                val chosen =
                    (if (minors >= minorCap) open.filterNot(::minor).ifEmpty { open } else open)
                        .maxWithOrNull(
                            compareBy<Photo> { mmr(it, mine, picks, roles, signals, relOf) }.thenByDescending { it.id }
                        ) ?: return@repeat
                mine += chosen
                picks += chosen
                if (minor(chosen)) minors++
                segmentOf[chosen.id] = seg
            }
        }
        return picks
    }

    /** "Day 3, Leh": the photo's place, else the place most of its moment has. */
    private fun caption(p: Photo, seg: Segment?, labels: Map<Long, String?>, dayNumber: Int): String {
        val place =
            labels[p.id]
                ?: seg?.photos?.mapNotNull { labels[it.id] }?.groupingBy { it }?.eachCount()
                    ?.entries?.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                    ?.firstOrNull()?.key
        val day = "Day $dayNumber"
        return if (place != null) "$day, $place" else day
    }

    /**
     * Consecutive photos sharing a day and a place form a moment. A place is the [placeOf]
     * label, else a ~5 km GPS cluster; photos without GPS inherit the last place for three hours,
     * then start a new stretch. A lone photo is folded into a neighbouring moment of its day.
     */
    private fun segment(pool: List<Photo>, labels: Map<Long, String?>, dayOf: (Photo) -> Int): List<Segment> {
        val centers = mutableListOf<Pair<Double, Double>>()
        var lastKey: String? = null
        var lastKnown = Long.MIN_VALUE
        var stretch = 0
        var previous = Long.MIN_VALUE
        val segments = mutableListOf<Segment>()
        for (p in pool) {
            if (previous != Long.MIN_VALUE && p.taken - previous > INHERIT_MS) stretch++
            previous = p.taken
            val lat = p.latitude
            val lon = p.longitude
            val key =
                labels[p.id]?.let { "p:$it" }
                    ?: if (lat != null && lon != null) {
                        var index = centers.indexOfFirst { distanceKm(it.first, it.second, lat, lon) <= CLUSTER_KM }
                        if (index < 0) {
                            centers += lat to lon
                            index = centers.size - 1
                        }
                        "c:$index"
                    } else if (lastKey != null && p.taken - lastKnown <= INHERIT_MS) lastKey
                    else "t:$stretch"
            if (labels[p.id] != null || (lat != null && lon != null)) {
                lastKey = key
                lastKnown = p.taken
            }
            val day = dayOf(p)
            val last = segments.lastOrNull()
            if (last != null && last.day == day && last.key == key) last.photos += p
            else segments += Segment(day, key, mutableListOf(p))
        }
        // Fold lone photos into a neighbour on the same day.
        var i = 0
        while (i < segments.size) {
            val seg = segments[i]
            val before = segments.getOrNull(i - 1)?.takeIf { it.day == seg.day }
            val after = segments.getOrNull(i + 1)?.takeIf { it.day == seg.day }
            val into = before ?: after
            if (seg.photos.size == 1 && into != null) {
                into.photos += seg.photos
                into.photos.sortWith(Photo.BY_TIME)
                segments.removeAt(i)
                if (into === before) {
                    // Rejoin a split moment: A, lone B, A becomes one A.
                    val next = segments.getOrNull(i)
                    if (next != null && next.day == before.day && next.key == before.key) {
                        before.photos += next.photos
                        segments.removeAt(i)
                    }
                    i = max(0, i - 1)
                }
            } else i++
        }
        return segments
    }

    private fun roles(pool: List<Photo>, signals: Map<Long, PhotoSignals>): Map<Long, Role> {
        val details = pool.mapNotNull { it.detail }.sorted()
        fun quantile(q: Double) = if (details.isEmpty()) Double.MAX_VALUE else details[((details.size - 1) * q).toInt()]
        val median = quantile(0.5)
        val high = quantile(0.75)
        return pool.associate { p ->
            val s = signals[p.id]
            if (s != null && s.tags.isNotEmpty()) {
                val role =
                    when {
                        s.has("people") || s.has("group") || s.has("selfie") -> Role.PEOPLE
                        s.has("landscape") || s.has("city") -> Role.VIEW
                        s.has("detail") || s.has("food") -> Role.DETAIL
                        else -> Role.MOMENT
                    }
                return@associate p.id to role
            }
            val faces = s?.faces
            val detail = p.detail ?: 0.0
            p.id to
                when {
                    faces != null && faces > 0 -> Role.PEOPLE
                    // A close-up: busy texture, no faces, not a wide frame. An approximation.
                    faces != null && detail >= high && p.aspect in 0.01..1.1 -> Role.DETAIL
                    faces != null -> Role.VIEW
                    // No face signal: only call a detailed landscape frame a view.
                    p.aspect >= 1.2 && detail >= median -> Role.VIEW
                    else -> Role.MOMENT
                }
        }
    }

    /**
     * Slots per moment. With slots to spare, each moment gets one, moments with both scenery and
     * people to show get a second, and the rest go by D'Hondt over size and quality.
     * With fewer slots than moments: the first and last moments, then moments at new places,
     * then the ones that fill the biggest gaps in time.
     */
    private fun allocate(
        segments: List<Segment>,
        n: Int,
        roles: Map<Long, Role>,
        rel: (Photo) -> Double,
    ): IntArray {
        // Brief stops (an airport on the way out, a layover) are not part of the story unless
        // the trip has nothing else. A stop is brief when it holds under 2% of the trip.
        val total = segments.sumOf { it.photos.size }
        val minor = max(MINOR_MIN, (total * MINOR_SHARE).toInt())
        val major = segments.indices.filter { segments[it].photos.size >= minor }
        if (major.isNotEmpty() && major.size < segments.size && major.sumOf { segments[it].photos.size } >= n) {
            val sub = allocateAll(major.map { segments[it] }, n, roles, rel)
            return IntArray(segments.size).also { out -> major.forEachIndexed { j, i -> out[i] = sub[j] } }
        }
        return allocateAll(segments, n, roles, rel)
    }

    private fun allocateAll(
        segments: List<Segment>,
        n: Int,
        roles: Map<Long, Role>,
        rel: (Photo) -> Double,
    ): IntArray {
        val alloc = IntArray(segments.size)
        if (n <= 0 || segments.isEmpty()) return alloc
        val weight = DoubleArray(segments.size) { i ->
            val seg = segments[i]
            seg.photos.size.toDouble().pow(0.6) * (0.5 + seg.photos.maxOf(rel).coerceAtLeast(0.0))
        }
        if (n >= segments.size) {
            alloc.fill(1)
            val mixed = BooleanArray(segments.size) { i ->
                val r = segments[i].photos.map { roles[it.id] }.toSet()
                Role.PEOPLE in r && (Role.VIEW in r || Role.DETAIL in r)
            }
            var total = segments.size
            // A moment with both scenery and people gets both before any moment gets a third.
            for (i in segments.indices.sortedWith(compareByDescending<Int> { weight[it] }.thenBy { it })) {
                if (total >= n) break
                if (mixed[i]) {
                    alloc[i]++
                    total++
                }
            }
            while (total < n) {
                var best = -1
                var bestQ = -1.0
                for (i in segments.indices) {
                    if (alloc[i] >= segments[i].photos.size) continue
                    val q = weight[i] / (alloc[i] + 1)
                    if (q > bestQ) {
                        bestQ = q
                        best = i
                    }
                }
                if (best < 0) break
                alloc[best]++
                total++
            }
            return alloc
        }
        val chosen = mutableListOf(0)
        if (n >= 2 && segments.size >= 2) chosen += segments.size - 1
        val covered = chosen.map { segments[it].key }.toMutableSet()
        val span = max(1L, segments.last().mid - segments.first().mid).toDouble()
        val maxWeight = weight.max().coerceAtLeast(1e-9)
        while (chosen.size < n) {
            var best = -1
            var bestNew = false
            var bestValue = -1.0
            for (i in segments.indices) {
                if (i in chosen) continue
                val fresh = segments[i].key !in covered
                val gap = chosen.minOf { abs(segments[it].mid - segments[i].mid) } / span
                val value = 0.6 * gap + 0.4 * weight[i] / maxWeight
                if (best < 0 || (fresh && !bestNew) || (fresh == bestNew && value > bestValue)) {
                    best = i
                    bestNew = fresh
                    bestValue = value
                }
            }
            if (best < 0) break
            chosen += best
            covered += segments[best].key
        }
        chosen.forEach { alloc[it] = 1 }
        return alloc
    }

    /** Maximal marginal relevance: good, unlike what is already picked, and a new role here. */
    private fun mmr(
        p: Photo,
        here: List<Photo>,
        picks: List<Photo>,
        roles: Map<Long, Role>,
        signals: Map<Long, PhotoSignals>,
        rel: (Photo) -> Double,
    ): Double {
        var penalty = 0.0
        for (q in picks) penalty = max(penalty, similarity(p, q, signals))
        val role = roles[p.id]
        val bonus =
            if (here.isEmpty() || here.any { roles[it.id] == role }) 0.0
            else when (role) {
                Role.PEOPLE, Role.VIEW -> 0.15
                Role.DETAIL -> 0.08
                else -> 0.0
            }
        return 0.7 * rel(p) - 0.3 * penalty + bonus
    }

    private fun similarity(a: Photo, b: Photo, signals: Map<Long, PhotoSignals>): Double {
        val look = Culling.likeness(a, b, signals[a.id], signals[b.id])
        val time =
            if (a.taken > 0 && b.taken > 0) exp(-abs(a.taken - b.taken) / (20 * 60_000.0)) else 0.0
        return max(look, 0.6 * time)
    }

    /**
     * At least half the people photos include the owner, when the trip has enough owner photos:
     * the weakest non-owner people picks give way to the best unused owner photos, preferring the
     * same moment and anything that does not look like a pick already made.
     */
    private fun ownerShare(
        picks: MutableList<Photo>,
        pool: List<Photo>,
        roles: Map<Long, PhotoRole>,
        signals: Map<Long, PhotoSignals>,
        segmentOf: MutableMap<Long, Segment>,
        segments: List<Segment>,
        rel: (Photo) -> Double,
    ) {
        // Only once the face pass knows who the owner is; tag guesses cannot tell people apart.
        if (pool.none { signals[it.id]?.hasMe != null }) return
        fun owner(p: Photo) = Roles.isOwner(roles[p.id] ?: PhotoRole.UNKNOWN)
        fun people(p: Photo) = Roles.isPeople(roles[p.id] ?: PhotoRole.UNKNOWN, signals[p.id])
        val spare = pool.filter { owner(it) && it !in picks }.sortedWith(compareByDescending<Photo> { rel(it) }.thenBy { it.id }).toMutableList()
        while (spare.isNotEmpty()) {
            val withPeople = picks.count(::people)
            val withOwner = picks.count(::owner)
            if (withPeople == 0 || withOwner * 2 >= withPeople) return
            val victim = picks.filter { people(it) && !owner(it) }.minWithOrNull(compareBy<Photo> { rel(it) }.thenBy { it.id }) ?: return
            val home = segmentOf[victim.id]
            val others = picks.filter { it != victim }
            val replacement =
                spare.minWithOrNull(
                    compareBy<Photo> { if (home != null && it in home.photos) 0 else 1 }
                        .thenBy { if (others.any { o -> similarity(it, o, signals) > 0.85 }) 1 else 0 }
                        .thenByDescending { rel(it) }
                        .thenBy { it.id }
                ) ?: return
            spare.remove(replacement)
            picks[picks.indexOf(victim)] = replacement
            segmentOf.remove(victim.id)
            (segments.firstOrNull { replacement in it.photos } ?: home)?.let { segmentOf[replacement.id] = it }
        }
    }

    /** With four or more slots, the owner should be in the story when any good photo has them. */
    private fun ensureOwner(
        picks: MutableList<Photo>,
        pool: List<Photo>,
        n: Int,
        signals: Map<Long, PhotoSignals>,
        segments: List<Segment>,
        segmentOf: MutableMap<Long, Segment>,
        rel: (Photo) -> Double,
    ) {
        if (n < 4 || picks.isEmpty() || picks.any { signals[it.id]?.hasMe == true }) return
        val me =
            pool
                .filter { signals[it.id]?.hasMe == true }
                .minWithOrNull(
                    compareBy<Photo> { signals[it.id]?.myEyesClosed == true }
                        .thenByDescending { rel(it) }
                        .thenBy { it.id }
                ) ?: return
        val home = segments.firstOrNull { me in it.photos }
        val count = picks.groupingBy { segmentOf[it.id] }.eachCount()
        val first = segments.first()
        val last = segments.last()
        val victim =
            picks.minWithOrNull(
                compareBy<Photo> {
                    val seg = segmentOf[it.id]
                    when {
                        seg === home -> 0
                        (count[seg] ?: 0) > 1 -> 1
                        seg !== first && seg !== last -> 2
                        else -> 3
                    }
                }
                    .thenBy { rel(it) }
                    .thenBy { it.id }
            ) ?: return
        picks[picks.indexOf(victim)] = me
        segmentOf.remove(victim.id)
        if (home != null) segmentOf[me.id] = home
    }
}
