package app.selects.mobile.story

import app.selects.mobile.util.dot
import app.selects.mobile.util.epochDay
import java.time.ZoneId
import kotlin.math.abs
import app.selects.mobile.db.Photo
import app.selects.mobile.cull.Culling
import app.selects.mobile.cull.PhotoRole
import app.selects.mobile.cull.PhotoSignals
import app.selects.mobile.cull.Pile
import app.selects.mobile.cull.Roles
import app.selects.mobile.cull.Selection
import app.selects.mobile.cull.Stack
import app.selects.mobile.cull.Verdict
import app.selects.mobile.cleanup.Cleanup

/**
 * Other photos that could stand in for one story frame, best first, so the owner can swap a frame
 * for another of the same day and place in one tap.
 *
 * Tiers, in order: other takes of the same shot (its burst, or the same shot by culling's burst
 * test), then the same day at the same place, the same place on other days, the same day at other
 * places. Within a tier: the same kind of photo as the frame first (the owner, people, a view,
 * food or a detail, from [Roles]), then the better photo ([Culling.scores], a Best pick a little
 * ahead). Never offered: photos already in the story, rejected ones, graphics and paperwork, and
 * near-duplicates of another frame (the same burst, or the same view minutes apart).
 */
object StoryAlternatives {
    const val LIMIT = 12
    /** Other takes of the shot are looked for this far either side of the frame. */
    private const val TAKES_MS = 2 * 60_000L
    /** Without place names, photos this close are at the same place (StoryPicker's cluster). */
    private const val NEAR_KM = 5.0
    /** StoryPicker's twin test: as alike as this, this close in time, the same people. */
    private const val TWIN = 0.92
    private const val TWIN_MS = 20 * 60_000L

    enum class Tier { MOMENT, DAY_PLACE, PLACE, DAY }

    /** One tier's photos under a one-line label ("Same moment", "Same day · Leh"). */
    data class Section(val tier: Tier, val label: String, val photos: List<Photo>)

    fun label(tier: Tier, place: String?): String =
        when (tier) {
            Tier.MOMENT -> "Same moment"
            Tier.DAY_PLACE -> if (place != null) "Same day · $place" else "Same day, same place"
            Tier.PLACE -> if (place != null) "$place, other days" else "Same place, other days"
            Tier.DAY -> "Same day"
        }

    fun find(
        current: Photo,
        story: List<Photo>,
        photos: List<Photo>,
        signals: Map<Long, PhotoSignals> = emptyMap(),
        verdicts: List<Verdict>? = null,
        stacks: List<Stack> = emptyList(),
        placeOf: (Photo) -> String? = { null },
        zone: ZoneId = ZoneId.systemDefault(),
        limit: Int = LIMIT,
    ): List<Section> {
        val inStory = story.mapTo(HashSet()) { it.id } + current.id
        val others = story.filter { it.id != current.id }
        val judged = verdicts?.associateBy { it.photo.id }.orEmpty()
        val sorted = photos.distinctBy { it.id }.sortedWith(Photo.BY_TIME)
        fun stackOf(p: Photo): Set<Long>? = stacks.firstOrNull { s -> s.photos.any { it.id == p.id } }?.photos?.mapTo(HashSet()) { it.id }
        fun takesOf(p: Photo): Set<Long> {
            stackOf(p)?.let { return it }
            val near = sorted.filter { abs(it.taken - p.taken) <= TAKES_MS }
            return Culling.bursts(near, signals).firstOrNull { g -> g.any { it.id == p.id } }?.mapTo(HashSet()) { it.id }.orEmpty()
        }
        val takes = takesOf(current) - current.id
        val otherTakes = others.flatMap { takesOf(it) }.toSet()
        fun twinOfOther(p: Photo): Boolean {
            if (p.id in otherTakes) return true
            val e = signals[p.id]?.embedding ?: return false
            return others.any { q ->
                val f = signals[q.id]?.embedding
                f != null && abs(p.taken - q.taken) <= TWIN_MS && dot(e, f) >= TWIN && Selection.samePeople(signals[p.id], signals[q.id])
            }
        }
        val place = placeOf(current)?.takeIf { it.isNotBlank() }
        fun samePlace(p: Photo): Boolean {
            val here = placeOf(p)?.takeIf { it.isNotBlank() }
            if (place != null && here != null) return here == place
            val km = Culling.distanceKm(current, p) ?: return false
            return km <= NEAR_KM
        }
        val day = epochDay(current.taken, zone)
        fun tier(p: Photo): Tier? {
            val sameDay = current.taken > 0 && p.taken > 0 && epochDay(p.taken, zone) == day
            val here = samePlace(p)
            return when {
                p.id in takes -> Tier.MOMENT
                sameDay && here -> Tier.DAY_PLACE
                here -> Tier.PLACE
                sameDay -> Tier.DAY
                else -> null
            }
        }
        val candidates =
            sorted.filter { p ->
                p.id !in inStory &&
                    p.decision != "reject" &&
                    judged[p.id]?.pile != Pile.REJECTED &&
                    !Cleanup.graphic(p) &&
                    signals[p.id]?.notATripPhoto != true &&
                    !twinOfOther(p)
            }
        if (candidates.isEmpty()) return emptyList()
        val score = Culling.scores(sorted, signals)
        fun goodness(p: Photo) = (score[p.id] ?: 0.0) + if (judged[p.id]?.pile == Pile.BEST) 0.1 else 0.0
        val kind = kindOf(current, signals)
        val byTier = candidates.mapNotNull { p -> tier(p)?.let { it to p } }.groupBy({ it.first }, { it.second })
        var left = limit
        return Tier.entries.mapNotNull { t ->
            if (left <= 0) return@mapNotNull null
            val list =
                byTier[t].orEmpty()
                    .sortedWith(
                        compareByDescending<Photo> { kind != null && kindOf(it, signals) == kind }
                            .thenByDescending { goodness(it) }
                            .thenBy { it.id }
                    )
                    .take(left)
            left -= list.size
            if (list.isEmpty()) null else Section(t, label(t, place), list)
        }
    }

    /**
     * The kind of photo a frame is, for like-for-like swaps: the owner, other people, a view,
     * or food and details. Null when the photo has not been read.
     */
    internal fun kindOf(p: Photo, signals: Map<Long, PhotoSignals>): String? {
        val s = signals[p.id] ?: return null
        return when (Roles.role(s)) {
            PhotoRole.OWNER -> "owner"
            PhotoRole.OWNER_GROUP, PhotoRole.GROUP, PhotoRole.FRIEND -> "people"
            PhotoRole.SCENE -> "view"
            PhotoRole.FOOD, PhotoRole.DETAIL -> "detail"
            PhotoRole.UTILITY -> "utility"
            PhotoRole.UNKNOWN -> if (Roles.hasFaces(s)) "people" else null
        }
    }

    /** A swapped-in frame's caption, as [StoryPicker] writes them: "Day 3, Leh". */
    fun caption(p: Photo, tripStart: Long?, placeOf: (Photo) -> String?, zone: ZoneId = ZoneId.systemDefault()): String {
        val n = if (p.taken <= 0 || tripStart == null || tripStart <= 0) 1 else (epochDay(p.taken, zone) - epochDay(tripStart, zone) + 1).toInt().coerceAtLeast(1)
        val place = placeOf(p)?.takeIf { it.isNotBlank() }
        return if (place != null) "Day $n, $place" else "Day $n"
    }

    /** Every photo of the frame's day in the trip, in order: "See all from this day". */
    fun sameDay(current: Photo, photos: List<Photo>, zone: ZoneId = ZoneId.systemDefault()): List<Photo> {
        if (current.taken <= 0) return listOf(current)
        val day = epochDay(current.taken, zone)
        return photos.filter { it.taken > 0 && epochDay(it.taken, zone) == day }.sortedWith(Photo.BY_TIME)
    }
}
