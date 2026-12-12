package app.selects.mobile.faces

/** A person whose faces look like statues, idols, paintings, posters or mannequins. */
data class ArtPerson(
    val personId: Long,
    /** Mean "art" tag probability over the person's photos, 0..1; higher is surer. */
    val score: Float,
    /** Photos with an art probability that were looked at. */
    val photos: Int,
    /** Photos whose art tag is on (probability >= 0.5). */
    val tagged: Int,
)

/**
 * Finds people that are probably art rather than living people, from the photo-level "art" tag
 * ([app.selects.mobile.ml.SmartTags], key "art"). A real person photographed beside a statue gets
 * the odd tagged photo; a statue's face is tagged in most of its photos. So a person is art when it
 * has at least [MIN_PHOTOS] photos, their mean art probability is at least [MIN_MEAN] and the
 * median at least [MIN_MEDIAN]; the median keeps one strongly tagged photo from carrying a small
 * real person.
 *
 * Tuned on the owner's library (147 people with 3+ faces): the 10 art people (Buddha statues,
 * temple idols, Egyptian statues, busts) score mean 0.44..0.97 and median 0.45..0.99, every other
 * person mean <= 0.12 and median <= 0.08 (at most 7% of any real person's photos tagged).
 * Face cohesion and detection score did not separate art from people, so they are not used.
 */
object ArtPeople {
    const val MIN_PHOTOS = 3
    const val MIN_MEAN = 0.35f
    const val MIN_MEDIAN = 0.3f
    const val TAG = "art"

    /**
     * [probabilities]: person id to the art probability of each distinct photo the person's faces
     * are in (one value per photo, not per face; photos not tagged yet are left out). Returns the
     * likely art people, surest first. The caller should skip named people and "me".
     */
    fun detect(probabilities: Map<Long, List<Float>>): List<ArtPerson> =
        probabilities.mapNotNull { (id, values) -> score(id, values) }.sortedByDescending { it.score }

    /** The person as an [ArtPerson] when it looks like art, else null. */
    fun score(personId: Long, probabilities: List<Float>): ArtPerson? {
        val p = probabilities.filter { !it.isNaN() }.map { it.coerceIn(0f, 1f) }.sorted()
        if (p.size < MIN_PHOTOS) return null
        val mean = p.sum() / p.size
        val median = if (p.size % 2 == 1) p[p.size / 2] else (p[p.size / 2 - 1] + p[p.size / 2]) / 2
        if (mean < MIN_MEAN || median < MIN_MEDIAN) return null
        return ArtPerson(personId, mean, p.size, p.count { it >= 0.5f })
    }
}
