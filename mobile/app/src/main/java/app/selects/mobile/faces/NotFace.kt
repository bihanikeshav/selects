package app.selects.mobile.faces

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ln

/**
 * Tells finds that are no face (lamps, signs, animals, plates) by the numbers the face model gives
 * them. Learned from public photos only (COCO): 3,395 faces and 278 finds that are none. Faces from
 * behind or in the dark can fall below [LEAST] too, so it only keeps a find from getting a name by
 * itself: never says that nobody is in a photo.
 */
internal class NotFace(private val weights: FloatArray) {
    fun of(face: Face): Float {
        val look = face.embedding
        if (look == null || look.size + 2 != weights.size) return 0f
        val s = face.score.coerceIn(0.01f, 0.999f)
        var sum = weights[look.size] * ln(s / (1 - s)) + weights[look.size + 1]
        for (i in look.indices) sum += weights[i] * look[i]
        return sum
    }

    /** [alike]: to the person it is taken for. One that looks like somebody is a face. */
    fun doubtful(face: Face, alike: Float) = alike < SOMEBODY && of(face) < LEAST

    companion object {
        /** On one library, 1 in 1,700 named faces is below this, and 1 in 7 of those nobody has a name for. */
        const val LEAST = -1f
        private const val SOMEBODY = 0.45f

        @Volatile private var loaded: NotFace? = null

        fun get(context: Context): NotFace =
            loaded
                ?: runCatching {
                        val bytes = ByteBuffer.wrap(context.assets.open("not-face.bin").use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                        NotFace(FloatArray(bytes.remaining()).also(bytes::get))
                    }
                    .getOrDefault(NotFace(FloatArray(0)))
                    .also { loaded = it }
    }
}
