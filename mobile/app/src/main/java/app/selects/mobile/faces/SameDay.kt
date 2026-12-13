package app.selects.mobile.faces

/**
 * Who a face is, from the photos around it. Someone seen from the side, in sunglasses or in red
 * light hardly looks like their average face, but does look like themselves in other photos of the
 * same day. [known] are faces that have a person; [taken] is when each photo was taken.
 *
 * On one library of 12,777 faces, 845 known ones were judged this way with their own photo left out
 * and none got a wrong name. Of 951 faces marked as strangers 21 got a name; looked at one by one,
 * nearly all of those were that person.
 */
internal class SameDay(known: List<Face>, private val taken: Map<Long, Long>) {
    private val faces = known.filter { it.personId != null && it.embedding != null && (taken[it.photoId] ?: 0L) > 0L }.sortedBy { taken.getValue(it.photoId) }
    private val times = LongArray(faces.size) { taken.getValue(faces[it].photoId) }

    class Guess(val person: Long, val alike: Float, val lead: Float)

    /** Who [face] is among the people photographed within the hour, by their two photos most like it. See [MOMENT_SURE]. */
    fun moment(face: Face, not: Set<Long> = emptySet()): Guess? = of(face, not, MOMENT_MS, 2, 1)

    /** The person [face] looks most like among the photos taken around it; [not] are out of the question. */
    fun of(face: Face, not: Set<Long> = emptySet(), around: Long = AROUND_MS, count: Int = FACES, least: Int = 2): Guess? {
        val at = taken[face.photoId]?.takeIf { it > 0L } ?: return null
        val look = face.embedding ?: return null
        val best = HashMap<Long, FloatArray>()
        var i = times.binarySearch(at - around).let { if (it < 0) -it - 1 else it }
        // The search may land on any of several photos of one moment.
        while (i > 0 && times[i - 1] >= at - around) i--
        while (i < times.size && times[i] - at <= around) {
            val f = faces[i++]
            val person = f.personId!!
            if (f.photoId == face.photoId || person in not || f.embedding!!.size != look.size) continue
            var s = FaceClustering.dot(look, f.embedding)
            val top = best.getOrPut(person) { FloatArray(count) { NONE } }
            for (k in top.indices) if (s > top[k]) top[k] = s.also { s = top[k] }
        }
        val people = best.map { (p, top) -> p to top.filter { it > NONE }.average().toFloat() }.sortedByDescending { it.second }
        val (person, alike) = people.firstOrNull() ?: return null
        // Hours apart, one photo alone proves little, but is enough to doubt somebody else.
        if (best.getValue(person).count { it > NONE } < least) return null
        return Guess(person, alike, alike - (people.getOrNull(1)?.second ?: 0f))
    }

    companion object {
        const val AROUND_MS = 12 * 3_600_000L
        private const val FACES = 3
        private const val NONE = -2f

        /** This alike, and this far ahead of anybody else, a face gets the name without asking. */
        const val SURE = 0.35f
        const val SURE_LEAD = 0.20f

        /**
         * Few people are around in one hour, so a loose likeness to one of them says who it is. On one
         * library 1,548 of 1,576 named faces from the side or unclear got a name this way, all of them
         * the right one; with the real person taken out, 0.7% got somebody else's.
         */
        const val MOMENT_MS = 3_600_000L
        const val MOMENT_SURE = 0.30f
        const val MOMENT_LEAD = 0.08f

        /** Less alike, the owner is asked. Looked at one by one, nearly all of some 40 were right. */
        const val ASK = 0.22f
        const val ASK_LEAD = 0.05f

        /** This far ahead, the name is offered as a guess. */
        const val GUESS_LEAD = 0.10f
    }
}
