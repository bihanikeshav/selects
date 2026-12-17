package app.selects.mobile.faces

/**
 * One detected face. Box is normalised to the photo as displayed (EXIF orientation applied):
 * [x], [y] top-left, [w], [h] size, all 0..1.
 *
 * [eyesClosed] is the probability that both eyes are closed, or null when it could not be judged
 * (sunglasses, a face too small or turned away). [px] is the face's longer side in pixels of the
 * 1024 px preview the detector saw; tiny faces are kept for counts but never used to form people.
 */
data class Face(
    val id: Long,
    val photoId: Long,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val score: Float,
    val px: Int,
    val yaw: Float,
    val eyesClosed: Float?,
    val sunglasses: Float?,
    val personId: Long?,
    val embedding: FloatArray? = null,
    val locked: Boolean = false,
) {
    override fun equals(other: Any?) =
        other is Face && id == other.id && photoId == other.photoId && personId == other.personId &&
            x == other.x && y == other.y && w == other.w && h == other.h && score == other.score && px == other.px &&
            yaw == other.yaw && eyesClosed == other.eyesClosed && sunglasses == other.sunglasses && locked == other.locked &&
            (embedding?.contentEquals(other.embedding) ?: (other.embedding == null))

    override fun hashCode() = listOf(id, photoId, personId, x, y, w, h, eyesClosed).hashCode()
}

/** A face the worker found, before it is saved. */
data class NewFace(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val score: Float,
    val px: Int,
    val yaw: Float,
    val embedding: FloatArray?,
    val leftOpen: Float?,
    val rightOpen: Float?,
    val sunglasses: Float?,
    val glasses: Float?,
    val mask: Float?,
) {
    /**
     * Eyes closed (mean of both eyes' closedness), or null when eyes cannot be judged: behind
     * sunglasses, or a head turned so far that one eye is hidden. The mask output is not used; it
     * fires on beards and profiles.
     */
    val eyesClosed: Float?
        get() {
            if (leftOpen == null || rightOpen == null) return null
            if ((sunglasses ?: 0f) >= 0.5f || yaw >= EYES_MAX_YAW) return null
            return 1f - (leftOpen + rightOpen) / 2f
        }

    companion object {
        const val EYES_MAX_YAW = 0.6f
    }
}

/** What the worker learned about one photo. [faces] is empty for a photo without faces. */
data class PhotoFaces(val photoId: Long, val modified: Long, val faces: List<NewFace>, val failed: Boolean = false)

/** A person as filters and stories refer to them. [known] people have enough faces to be shown. */
data class PersonRef(val id: Long, val name: String, val isMe: Boolean, val known: Boolean)

/** A person with counts, for the People screen. [named] is false while the name is the automatic "P3". */
data class Person(
    val id: Long,
    val name: String,
    val named: Boolean,
    val number: Int?,
    val isMe: Boolean,
    val hidden: Boolean,
    val coverFaceId: Long?,
    val faces: Int,
    val photos: Int,
    /** Set by the owner: [ART] for statues, paintings and printed faces; [STRANGER] for passers-by. */
    val kind: String? = null,
) {
    val known: Boolean
        get() = !hidden && kind == null && number != null

    val art: Boolean
        get() = kind == ART

    companion object {
        const val ART = "art"
        const val STRANGER = "stranger"
    }

    fun ref() = PersonRef(id, name, isMe, known)
}

/** Photo ids without the chosen people: certainly, and perhaps. */
class Without(val sure: List<Long>, val unsure: List<Long>, /** The faces that leave [unsure] open. */ val doubts: List<Long> = emptyList())

/**
 * A face or two that matched nobody well enough to join them: too few for People, but often someone
 * the owner knows, seen from the side or in bad light. [likely] are the people they resemble, most alike first.
 */
class Stray(val person: Person, val photos: List<Long>, val likely: List<Pair<Long, Float>>)
