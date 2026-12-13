package app.selects.mobile.faces

import java.util.stream.IntStream

/**
 * How alike a face is to each person in [known], by the faces of theirs most like it in any other
 * photo. A person's average face says little about them from the side or in a helmet; some other
 * photo of them like that mostly exists.
 *
 * On one library of 12,777 faces and 24 people: of 1,719 named faces none got another name. With one
 * person at a time left out, as if the app did not know them, 0.6% of their faces got a name that
 * was not theirs at [SURE] and [SURE_LEAD], and 1.7% of those from the side or unclear.
 */
internal class Everywhere(known: List<Face>) {
    private val faces = known.filter { it.personId != null && it.embedding != null }
    private val count = faces.groupingBy { it.personId!! }.eachCount()

    /** [sure]: there are enough photos of them to go by. One with fewer still casts doubt on the others. */
    class Like(val person: Long, val alike: Float, val sure: Boolean)

    /** Everyone [face] can be compared with, most alike first; [not] are out of the question. */
    fun of(face: Face, not: Set<Long> = emptySet()): List<Like> {
        val look = face.embedding ?: return emptyList()
        val best = HashMap<Long, FloatArray>()
        for (f in faces) {
            val person = f.personId!!
            if (f.photoId == face.photoId || f.embedding!!.size != look.size || person in not) continue
            var s = FaceClustering.dot(look, f.embedding)
            val top = best.getOrPut(person) { FloatArray(FACES) { NONE } }
            if (s > top[FACES - 1]) for (k in top.indices) if (s > top[k]) top[k] = s.also { s = top[k] }
        }
        return best.map { (p, top) -> top.filter { it > NONE }.let { Like(p, it.average().toFloat(), it.size == FACES) } }.sortedByDescending { it.alike }
    }

    /** [of] for many faces, on all cores: each is compared with thousands. */
    fun <T> all(list: List<Face>, what: (Face, (Set<Long>) -> List<Like>) -> T): List<T> =
        arrayOfNulls<Any?>(list.size).also { out -> IntStream.range(0, list.size).parallel().forEach { i -> out[i] = what(list[i]) { not -> of(list[i], not) } } }.let { @Suppress("UNCHECKED_CAST") (it.toList() as List<T>) }

    /** Enough photos of [person] are known for a face unlike all of them to be somebody else. */
    fun wellKnown(person: Long) = (count[person] ?: 0) >= MANY

    companion object {
        private const val FACES = 3
        private const val NONE = -2f
        private const val MANY = 100

        /** This alike and this far ahead of anybody else, a face gets the name without asking. */
        const val SURE = 0.40f
        const val SURE_LEAD = 0.12f

        /** Good enough to ask "is this them?". */
        const val ASK = 0.40f
        /** Good enough when the owner chose to go through the unknown faces. */
        const val GUESS = 0.30f
        const val GUESS_LEAD = 0.08f

        /**
         * Less alike than this to every photo of someone [wellKnown], it is not them. Their own faces
         * from the side fell below it once in 300, more often one that fills the photo ([CLOSE_PX]).
         */
        const val NOT_THEM = 0.20f
        const val CLOSE_PX = 300

        /** The lead of the first over the second. */
        fun lead(likes: List<Like>) = if (likes.isEmpty()) 0f else likes[0].alike - (likes.getOrNull(1)?.alike ?: 0f)
    }
}
