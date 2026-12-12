package app.selects.mobile

/**
 * "Keep the story, not every photo": for each trip, the photos that tell it (its Best and the ones
 * left to review) stay, and the others that look like one of them (extra takes, the same view
 * again) are offered for clearing. A photo unlike anything in the story is a moment of its own and
 * is never offered. Research on what people keep (Ceroni et al., ICMR 2015) found covering the
 * event matters more than any single photo's quality, which is what this keeps.
 */
object StoryBudget {
    const val PREFIX = "Story|"
    /** Image-embedding cosine at which a photo repeats one in the story (same people, same half hour). */
    const val LIKE = 0.88
    /** Without face data to compare, only a near-identical frame counts as a repeat. */
    const val LIKE_UNSURE = 0.92
    const val WITHIN_MS = 30 * 60_000L
    /** Fewer than this many and the pile is not worth a row. */
    const val MIN = 5

    fun kind(key: String, title: String) = "$PREFIX$key|$title"

    fun isStory(kind: String) = kind.startsWith(PREFIX)

    fun title(kind: String) = kind.substringAfterLast('|')

    /** The trip (album key) a pile belongs to. */
    fun key(kind: String) = kind.removePrefix(PREFIX).substringBeforeLast('|')

    data class Trip(val key: String, val title: String, val photos: List<Photo>, val story: Set<Long>, val keep: Set<Long>)

    /**
     * One pile per trip. [embedding] gives a photo's unit image embedding, [people] the people
     * found in it (null when faces were not read). A photo of different people is never a repeat.
     */
    fun piles(trips: List<Trip>, embedding: (Long) -> FloatArray?, people: (Long) -> Set<Long>? = { null }, protected: Set<Long> = emptySet()): List<CleanupGroup> =
        trips.mapNotNull { trip ->
            val story = trip.photos.filter { it.id in trip.story }.mapNotNull { p -> embedding(p.id)?.let { p to it } }
            if (story.isEmpty()) return@mapNotNull null
            /** The story photo [p] repeats, or null. */
            fun repeats(p: Photo, e: FloatArray) =
                story.firstOrNull { (s, se) ->
                    if (kotlin.math.abs(p.taken - s.taken) > WITHIN_MS) return@firstOrNull false
                    val a = people(p.id)
                    val b = people(s.id)
                    val sim = cosine(se, e)
                    if (a != null && b != null) a == b && sim >= LIKE else sim >= LIKE_UNSURE
                }?.first
            val why = HashMap<Long, String>()
            val matched = HashMap<Long, Photo>()
            val extra =
                trip.photos.filter { p ->
                    if (p.id in trip.story || p.id in trip.keep || p.id in protected || p.decision == "keep" || p.source != "gallery") return@filter false
                    val match = embedding(p.id)?.let { e -> repeats(p, e) } ?: return@filter false
                    val minutes = kotlin.math.abs(p.taken - match.taken) / 60_000
                    why[p.id] = if (minutes < 1) "Repeats a Best photo, same minute" else "Repeats a Best photo, $minutes min apart"
                    matched[p.id] = match
                    true
                }
            if (extra.size < MIN) null else CleanupGroup(kind(trip.key, trip.title), null, extra.sortedBy { it.taken }, why, matched)
        }

    private fun cosine(a: FloatArray, b: FloatArray): Double {
        if (a.size != b.size) return 0.0
        var dot = 0.0
        for (i in a.indices) dot += a[i] * b[i]
        return dot
    }
}
