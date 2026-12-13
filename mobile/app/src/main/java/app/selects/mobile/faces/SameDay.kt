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

    /** The person [face] looks most like among the photos taken around it; [not] are out of the question. */
    fun of(face: Face, not: Set<Long> = emptySet()): Guess? {
        val at = taken[face.photoId]?.takeIf { it > 0L } ?: return null
        val look = face.embedding ?: return null
        val best = HashMap<Long, FloatArray>()
        var i = times.binarySearch(at - AROUND_MS).let { if (it < 0) -it - 1 else it }
        // The search may land on any of several photos of one moment.
        while (i > 0 && times[i - 1] >= at - AROUND_MS) i--
        while (i < times.size && times[i] - at <= AROUND_MS) {
            val f = faces[i++]
            val person = f.personId!!
            if (f.photoId == face.photoId || person in not || f.embedding!!.size != look.size) continue
            var s = FaceClustering.dot(look, f.embedding)
            val top = best.getOrPut(person) { FloatArray(FACES) { NONE } }
            for (k in top.indices) if (s > top[k]) top[k] = s.also { s = top[k] }
        }
        val people = best.map { (p, top) -> p to top.filter { it > NONE }.average().toFloat() }.sortedByDescending { it.second }
        val (person, alike) = people.firstOrNull() ?: return null
        // One photo alone proves little, but is enough to doubt somebody else.
        if (best.getValue(person).count { it > NONE } < 2) return null
        return Guess(person, alike, alike - (people.getOrNull(1)?.second ?: 0f))
    }

    companion object {
        const val AROUND_MS = 12 * 3_600_000L
        private const val FACES = 3
        private const val NONE = -2f

        /** This alike, and this far ahead of anybody else, a face gets the name without asking. */
        const val SURE = 0.35f
        const val SURE_LEAD = 0.20f

        /** This far ahead, the name is offered as a guess. */
        const val GUESS_LEAD = 0.10f
    }
}
