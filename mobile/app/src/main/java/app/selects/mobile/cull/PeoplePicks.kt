package app.selects.mobile.cull

import app.selects.mobile.faces.Face
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt
import app.selects.mobile.db.Photo

/** Which photos of someone to show first, and which take of a group is the one to keep. */
object PeoplePicks {
    /** Photos taken this close together are takes of one moment: only the best of them comes early. */
    private const val MOMENT_MS = 2 * 60_000L

    /** A face smaller than this in a 1024 preview says little about its eyes. */
    private const val CLEAR_PX = 32

    /** This many people make a group. */
    const val GROUP = 3

    /**
     * [photos] of the people in [who], best first: a good picture in which their faces are clear,
     * turned to the camera, with open eyes. Further takes of a moment come after everything else.
     */
    fun best(photos: List<Photo>, who: Set<Long>, faces: Map<Long, List<Face>>, signals: Map<Long, PhotoSignals>): List<Photo> {
        if (photos.size < 2) return photos
        fun values(of: (PhotoSignals) -> Float?) =
            Selection.ranks(DoubleArray(photos.size) { i -> signals[photos[i].id]?.let(of)?.toDouble()?.takeIf { it.isFinite() } ?: Double.NaN }).map { if (it.isNaN()) 0.5 else it }
        val aes = values { it.aes ?: it.aesthetic }
        val taste = values { it.taste }
        val comp = values { it.comp }
        val score =
            photos.indices.associate { i ->
                val p = photos[i]
                val s = signals[p.id]
                var v = 0.45 * aes[i] + 0.3 * taste[i] + 0.25 * comp[i]
                val theirs = faces[p.id].orEmpty()
                v += 0.9 * who.sumOf { id -> theirs.filter { it.personId == id }.maxOfOrNull(::face) ?: 0.0 } / who.size.coerceAtLeast(1)
                if (Selection.soft(p, s)) v -= 1.0
                if (s?.notATripPhoto == true) v -= 1.0
                p.id to v
            }
        val order = photos.sortedWith(compareByDescending<Photo> { score.getValue(it.id) }.thenByDescending { it.taken }.thenBy { it.id })
        val first = ArrayList<Photo>()
        val again = ArrayList<Photo>()
        val times = java.util.TreeSet<Long>()
        order.forEach { p ->
            val near = p.taken > 0 && listOfNotNull(times.floor(p.taken), times.ceiling(p.taken)).any { abs(it - p.taken) <= MOMENT_MS }
            if (near) again += p
            else {
                first += p
                if (p.taken > 0) times += p.taken
            }
        }
        return first + again
    }

    /** How well one face shows, 0..1. */
    private fun face(f: Face): Double {
        val size = min(1.0, sqrt(f.w.toDouble() * f.h) / 0.2)
        val cut = f.x <= 0.01f || f.y <= 0.01f || f.x + f.w >= 0.99f || f.y + f.h >= 0.99f
        return (0.45 * (1 - (f.eyesClosed ?: 0.2f)) + 0.35 * size + 0.2 * (1 - min(1f, f.yaw))) * if (cut) 0.6 else 1.0
    }

    /** Open eyes among the clear faces of a photo. */
    data class Eyes(val open: Int, val faces: Int) {
        val all
            get() = open == faces
    }

    fun eyes(s: PhotoSignals?): Eyes {
        val clear = s?.faceList.orEmpty().filter { it.px >= CLEAR_PX }
        return Eyes(clear.count { (it.eyesClosed ?: 0f) < app.selects.mobile.faces.Faces.CLOSED }, clear.size)
    }
}
