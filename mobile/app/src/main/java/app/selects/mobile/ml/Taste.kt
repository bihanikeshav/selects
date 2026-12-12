package app.selects.mobile.ml

import android.content.Context
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * How good a photo looks, as one dot product with the SigLIP embedding the app already stores: the
 * direction from "a poorly composed photo, bad lighting" towards "a well-composed photo with
 * beautiful light" and "dramatic, golden-hour light", made once from the SigLIP 2 text tower.
 * Checked against the owner's 377 favourites (Oct 2026): it picks the favourite over another shot
 * of the same moment 59% of the time, where TOPIQ aesthetics managed 52-54%. Costs nothing to run.
 */
object Taste {
    private const val ASSET = "models/taste.bin"
    const val DIM = 768

    @Volatile private var direction: FloatArray? = null

    fun load(context: Context): FloatArray? =
        direction
            ?: synchronized(this) {
                direction ?: runCatching { context.assets.open(ASSET).use(::read) }.getOrNull()?.also { direction = it }
            }

    fun read(stream: InputStream): FloatArray {
        val floats = ByteBuffer.wrap(stream.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(DIM).also { floats.get(it) }
    }

    /** Higher is better; only meaningful compared with other photos. Embedding must be unit length. */
    fun score(direction: FloatArray, embedding: FloatArray): Float {
        if (embedding.size != direction.size) return 0f
        var dot = 0f
        for (i in direction.indices) dot += direction[i] * embedding[i]
        return dot
    }
}
